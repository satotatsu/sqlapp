/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.AbstractDbTest;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ReferenceColumn;
import com.sqlapp.data.schemas.Row;
import com.sqlapp.data.schemas.Table;

class JdbcBulkMigrationKeysetSourceTest extends AbstractDbTest {
	@Test
	void exportProjectionCanReadDriverTextWithoutLosingFractionalTime() throws Exception {
		testDb(connection -> {
			execute(connection, "CREATE TABLE TEMPORAL_EXPORT(ID INTEGER NOT NULL PRIMARY KEY, T TIME(6))",
					"INSERT INTO TEMPORAL_EXPORT VALUES(1,TIME '12:34:56.123456')");
			final var table = new Table("TEMPORAL_EXPORT");
			final var id = new Column("ID").setDataType(DataType.INT).setNotNull(true);
			table.getColumns().add(id);
			table.setPrimaryKey(id);
			table.getColumns().add(new Column("T").setDataType(DataType.VARCHAR));
			final var source = new JdbcBulkMigrationKeysetSource(connection, table) {
				@Override
				protected Object readColumn(java.sql.ResultSet rows, int index, Column column,
						com.sqlapp.data.db.datatype.DbDataType<?> type) throws java.sql.SQLException {
					return column.getName().equals("T") ? rows.getString(index)
							: super.readColumn(rows, index, column, type);
				}
			};
			final var rows = source.iterator(null);
			try {
				assertEquals("12:34:56.123456", rows.next().get("T"));
			} finally {
				com.sqlapp.util.iterator.IteratorCloseUtils.close(null, rows);
			}
		});
	}

	@Test
	void readsAndResumesACompositeKeyThroughSelectByRowFactory() throws Exception {
		testDb(connection -> {
			execute(connection, "CREATE TABLE SQLAPP_KEYSET_FACTORY_TEST ("
					+ "KEY1 INTEGER NOT NULL, KEY2 INTEGER NOT NULL, VALUE VARCHAR(32), " + "PRIMARY KEY (KEY1, KEY2))",
					"INSERT INTO SQLAPP_KEYSET_FACTORY_TEST VALUES "
							+ "(2, 1, 'third'), (1, 2, 'second'), (1, 1, 'first')");
			final Table table = table();
			final var source = new JdbcBulkMigrationKeysetSource(connection, table);

			assertEquals(List.of("first", "second", "third"), values(source.iterator(null)));

			final Row checkpointRow = table.newRow();
			checkpointRow.put("KEY1", 1);
			checkpointRow.put("KEY2", 1);
			assertEquals(List.of("second", "third"), values(source.iterator(source.resumeToken(checkpointRow))));
		});
	}

	@Test
	void rowFilterReadsOnlyRowsAtOrAboveTheBoundAndResumes() throws Exception {
		testDb(connection -> {
			execute(connection,
					"CREATE TABLE SQLAPP_KEYSET_FILTER (ID INTEGER NOT NULL PRIMARY KEY,"
							+ " UPDATED_AT TIMESTAMP NOT NULL, VALUE VARCHAR(32), N INTEGER NOT NULL)",
					"INSERT INTO SQLAPP_KEYSET_FILTER VALUES (1, TIMESTAMP '2026-01-01 00:00:00', 'old', 1),"
							+ " (2, TIMESTAMP '2026-03-01 10:00:00', 'edge', 5),"
							+ " (3, TIMESTAMP '2026-03-02 00:00:00', 'new', 9)");
			final Table table = new Table("SQLAPP_KEYSET_FILTER");
			final Column id = new Column("ID").setDataType(DataType.INT).setNotNull(true);
			table.getColumns().add(id);
			table.getColumns().add(new Column("UPDATED_AT").setDataType(DataType.TIMESTAMP).setNotNull(true));
			table.getColumns().add(new Column("VALUE").setDataType(DataType.VARCHAR).setLength(32));
			table.getColumns().add(new Column("N").setDataType(DataType.INT).setNotNull(true));
			table.setPrimaryKey(id);
			final var source = new JdbcBulkMigrationKeysetSource(connection, table)
					.rowFilter(new BulkMigrationRowFilter("UPDATED_AT", "2026-03-01T10:00:00"));
			assertEquals(List.of("edge", "new"), values(source.iterator(null)));
			final Row checkpoint = table.newRow();
			checkpoint.put("ID", 2);
			assertEquals(List.of("new"), values(source.iterator(source.resumeToken(checkpoint))));
			final var numeric = new JdbcBulkMigrationKeysetSource(connection, table)
					.rowFilter(new BulkMigrationRowFilter("N", "5"));
			assertEquals(List.of("edge", "new"), values(numeric.iterator(null)));
			assertNotEquals(numeric.getConfigurationFingerprint(),
					new JdbcBulkMigrationKeysetSource(connection, table).getConfigurationFingerprint());
			assertThrows(IllegalArgumentException.class, () -> new JdbcBulkMigrationKeysetSource(connection, table)
					.rowFilter(new BulkMigrationRowFilter("VALUE", "x")));
		});
	}

	@Test
	void acceptsOnlyCompleteNonNullUniqueKeys() throws Exception {
		testDb(connection -> {
			final Table table = new Table("KEYSET_VALIDATION");
			final Column key1 = new Column("KEY1").setDataType(DataType.INT).setNotNull(true);
			final Column key2 = new Column("KEY2").setDataType(DataType.INT).setNotNull(true);
			final Column value = new Column("VALUE").setDataType(DataType.VARCHAR);
			table.getColumns().add(key1);
			table.getColumns().add(key2);
			table.getColumns().add(value);
			table.getConstraints().addUniqueConstraint("UK_KEYSET", key1, key2);

			new JdbcBulkMigrationKeysetSource(connection, table, List.of("KEY1", "KEY2"));
			assertThrows(IllegalArgumentException.class,
					() -> new JdbcBulkMigrationKeysetSource(connection, table, List.of("KEY1")));
			assertThrows(IllegalArgumentException.class,
					() -> new JdbcBulkMigrationKeysetSource(connection, table, List.of("VALUE")));

			final Table indexed = new Table("KEYSET_INDEX_VALIDATION");
			final Column indexKey1 = new Column("KEY1").setDataType(DataType.INT).setNotNull(true);
			final Column indexKey2 = new Column("KEY2").setDataType(DataType.INT).setNotNull(true);
			indexed.getColumns().add(indexKey1);
			indexed.getColumns().add(indexKey2);
			indexed.getIndexes().add("UIX_KEYSET", indexKey1, indexKey2).setUnique(true);
			final var indexOrder = new JdbcBulkMigrationKeysetSource(connection, indexed, List.of("KEY2", "KEY1"));
			final var reverseIndexOrder = new JdbcBulkMigrationKeysetSource(connection, indexed,
					List.of("KEY1", "KEY2"));
			assertNotEquals(indexOrder.getConfigurationFingerprint(), reverseIndexOrder.getConfigurationFingerprint());

			final Table caseInsensitive = new Table("KEYSET_CASE_VALIDATION").setCaseSensitive(false);
			final Column caseKey = new Column("KEY_ID").setDataType(DataType.INT).setNotNull(true);
			caseInsensitive.getColumns().add(caseKey);
			caseInsensitive.getConstraints().addUniqueConstraint("UK_CASE_KEY", new ReferenceColumn("key_id"));
			new JdbcBulkMigrationKeysetSource(connection, caseInsensitive, List.of("KEY_ID"));
		});
	}

	@Test
	void rejectsPartialUniqueIndexesUnlessAnotherKeyGuaranteesUniqueness() throws Exception {
		testDb(connection -> {
			final Table table = new Table("PARTIAL_KEY");
			final Column key = new Column("ID").setDataType(DataType.INT).setNotNull(true);
			table.getColumns().add(key);
			table.getIndexes().add("PARTIAL_UK", key).setUnique(true).setWhere("ACTIVE = TRUE");
			assertThrows(IllegalArgumentException.class,
					() -> new JdbcBulkMigrationKeysetSource(connection, table, List.of("ID")));
			table.setPrimaryKey(key);
			new JdbcBulkMigrationKeysetSource(connection, table, List.of("ID"));
		});
	}

	@Test
	void rejectsInvalidCustomCodecResultsBeforeExecutingSql() throws Exception {
		testDb(connection -> {
			final Table table = table();
			assertThrows(IllegalArgumentException.class, () -> source(connection, table, null).iterator("token"));
			assertThrows(IllegalArgumentException.class, () -> source(connection, table, List.of(1)).iterator("token"));
			assertThrows(IllegalArgumentException.class,
					() -> source(connection, table, java.util.Arrays.asList(1, null)).iterator("token"));
			assertThrows(IllegalArgumentException.class,
					() -> source(connection, table, List.of(1, 2, 3)).iterator("token"));
			assertThrows(IllegalStateException.class,
					() -> source(connection, table, List.of(1, 2), " ").getConfigurationFingerprint());
		});
	}

	private static JdbcBulkMigrationKeysetSource source(final java.sql.Connection connection, final Table table,
			final List<Object> decoded) {
		return source(connection, table, decoded, "test-codec-v1");
	}

	private static JdbcBulkMigrationKeysetSource source(final java.sql.Connection connection, final Table table,
			final List<Object> decoded, final String configurationFingerprint) {
		final BulkMigrationKeysetCodec codec = new BulkMigrationKeysetCodec() {
			@Override
			public String getConfigurationFingerprint() {
				return configurationFingerprint;
			}

			@Override
			public String encode(final List<Column> keyColumns, final Row row) {
				return "token";
			}

			@Override
			public List<Object> decode(final List<Column> keyColumns, final String token) {
				return decoded;
			}
		};
		return new JdbcBulkMigrationKeysetSource(connection, table, List.of("KEY1", "KEY2"), codec, 100);
	}

	private static List<String> values(final java.util.Iterator<Row> rows) {
		final List<String> values = new ArrayList<>();
		while (rows.hasNext()) {
			values.add((String) rows.next().get("VALUE"));
		}
		return values;
	}

	private static Table table() {
		final Table table = new Table("SQLAPP_KEYSET_FACTORY_TEST");
		final Column key1 = new Column("KEY1").setDataType(DataType.INT).setNotNull(true);
		final Column key2 = new Column("KEY2").setDataType(DataType.INT).setNotNull(true);
		table.getColumns().add(key1);
		table.getColumns().add(key2);
		table.getColumns().add(new Column("VALUE").setDataType(DataType.VARCHAR).setLength(32));
		table.setPrimaryKey((String) null, key1, key2);
		return table;
	}
}
