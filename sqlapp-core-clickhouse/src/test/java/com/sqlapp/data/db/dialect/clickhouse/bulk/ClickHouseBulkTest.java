/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.bulk;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.Proxy;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.clickhouse.DialectHolder;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.bulk.*;

class ClickHouseBulkTest {
	@Test
	void providerDiscoveryAndUnsupportedAtomicOperations() {
		assertInstanceOf(ClickHouseBulkInsertExecutor.class, BulkInsertResolver.resolve(DialectHolder.defaultDialect));
		assertFalse(BulkInsertResolver.resolve(DialectHolder.defaultDialect).supportsCallerTransactionAtomicity());
		assertThrows(IllegalArgumentException.class, () -> BulkUpsertResolver.resolve(DialectHolder.defaultDialect));
		assertTrue(SetBasedMigrationSnapshotResolver.find(DialectHolder.defaultDialect).isEmpty());
	}

	@Test
	void preservesWideIntegersCollectionsNullsAndSkipsComputedColumns() throws Exception {
		Table table = table();
		BigInteger wide = new BigInteger("18446744073709551615");
		byte[] array = com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseNativeBinaryCodec.pack("Array(String)",
				new byte[] { 2, 1, 'a', 1, 'b' });
		for (int i = 0; i < 3; i++) {
			var row = table.newRow();
			row.put(table.getColumns().get(0), wide);
			row.put(table.getColumns().get(1), array);
			row.put(table.getColumns().get(3), i == 2 ? null : "optional");
			table.getRows().add(row);
		}
		RecordingConnection recording = new RecordingConnection();
		assertEquals(3, BulkInsertResolver.resolve(DialectHolder.defaultDialect).execute(recording.connection(), table,
				BulkOption.builder().batchSize(2).build()));
		assertTrue(recording.sql.contains("`db`.`events`"), recording.sql);
		assertFalse(recording.sql.contains("computed"), recording.sql);
		assertEquals(3, recording.rows.size());
		assertEquals(wide.toString(), recording.rows.get(0).get(1));
		assertEquals("0201610162", recording.rows.get(0).get(2));
		assertNull(recording.rows.get(2).get(3));
		assertEquals(2, recording.batches);
		assertTrue(recording.closed);
	}

	@Test
	void rejectsTransactionGuaranteesBeforePreparingStatements() {
		RecordingConnection recording = new RecordingConnection();
		var executor = new ClickHouseBulkInsertExecutor(DialectHolder.defaultDialect);
		recording.autoCommit = false;
		assertThrows(SQLException.class,
				() -> executor.execute(recording.connection(), table(), BulkOption.defaults()));
		recording.autoCommit = true;
		assertThrows(IllegalArgumentException.class, () -> executor.execute(recording.connection(), table(),
				BulkOption.builder().useTransaction(true).build()));
		assertNull(recording.sql);
	}

	@Test
	void propagatesBatchFailureAndClosesStatement() {
		Table table = table();
		var row = table.newRow();
		row.put(table.getColumns().get(0), BigInteger.ONE);
		row.put(table.getColumns().get(1), com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseNativeBinaryCodec
				.pack("Array(String)", new byte[] { 0 }));
		table.getRows().add(row);
		RecordingConnection recording = new RecordingConnection();
		recording.fail = true;
		assertThrows(SQLException.class, () -> new ClickHouseBulkInsertExecutor(DialectHolder.defaultDialect)
				.execute(recording.connection(), table, BulkOption.defaults()));
		assertTrue(recording.closed);
	}

	private static Table table() {
		Table table = new Table("events").setSchemaName("db");
		table.setDialect(DialectHolder.defaultDialect);
		for (String[] pair : new String[][] { { "id", "UInt64" }, { "tags", "Array(String)" },
				{ "computed", "UInt64" } }) {
			Column column = new Column(pair[0]);
			DialectHolder.defaultDialect.setDbType(pair[1], null, null, column);
			table.getColumns().add(column);
		}
		table.getColumns().get(2).setFormula("id + 1");
		table.getColumns().add(new Column("optional").setDataType(com.sqlapp.data.db.datatype.DataType.VARCHAR));
		return table;
	}

	private static final class RecordingConnection {
		final List<Map<Integer, Object>> rows = new ArrayList<>();
		final Map<Integer, Object> parameters = new HashMap<>();
		String sql;
		int batches;
		int pending;
		boolean closed;
		boolean fail;
		boolean autoCommit = true;

		Connection connection() {
			PreparedStatement statement = (PreparedStatement) Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { PreparedStatement.class }, (p, m, a) -> {
						switch (m.getName()) {
						case "setObject", "setBytes", "setString":
							parameters.put((Integer) a[0], a[1]);
							return null;
						case "addBatch":
							rows.add(new HashMap<>(parameters));
							pending++;
							return null;
						case "executeBatch":
							batches++;
							if (fail)
								throw new SQLException("injected batch failure");
							int[] result = new int[pending];
							java.util.Arrays.fill(result, Statement.SUCCESS_NO_INFO);
							pending = 0;
							return result;
						case "close":
							closed = true;
							return null;
						default:
							throw new AssertionError(m.getName());
						}
					});
			return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Connection.class },
					(p, m, a) -> switch (m.getName()) {
					case "getAutoCommit" -> autoCommit;
					case "prepareStatement" -> {
						sql = (String) a[0];
						yield statement;
					}
					default -> throw new AssertionError(m.getName());
					});
		}
	}
}
