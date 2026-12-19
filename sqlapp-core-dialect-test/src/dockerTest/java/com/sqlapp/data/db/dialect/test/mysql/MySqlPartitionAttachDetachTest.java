/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.mysql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.Statement;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.mysql.MySQLContainer;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

/**
 * Real-engine verification of MySQL schema-diff partition membership reporting
 * ({@code DETACH PARTITION} reported as {@code UNSUPPORTED}, and remaining DDL
 * applied when {@code skipPartitionChanges} is set).
 */
class MySqlPartitionAttachDetachTest {

	private static MySQLContainer mysql;

	@BeforeAll
	static void start() {
		mysql = new MySQLContainer("mysql:8.4").withCommand("--default-time-zone=+00:00");
		mysql.start();
	}

	@AfterAll
	static void stop() {
		if (mysql != null) {
			mysql.stop();
		}
	}

	@Test
	void reportsDetachAsUnsupportedAndAppliesRemainingDdlWhenSkipped() throws Exception {
		try (Connection connection = mysql.createConnection(""); Statement sql = connection.createStatement()) {
			String schemaName = connection.getCatalog();
			Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			try {
				sql.execute("CREATE TABLE events (id INT NOT NULL, PRIMARY KEY (id))"
						+ " PARTITION BY RANGE (id) (PARTITION p1 VALUES LESS THAN (100))");
				sql.execute("CREATE TABLE events_p1 (id INT NOT NULL, PRIMARY KEY (id))");

				Schema original = readSchema(connection, dialect, schemaName, List.of("events", "events_p1"));
				original.getTables().get("events_p1")
						.setPartitionParent(new Table("events").setSchemaName(schemaName), null, "100");
				Schema target = original.clone();
				target.getTables().get("events_p1").setPartitionParent(null);
				target.getTables().get("events").getColumns().add("memo",
						c -> c.setDataType(DataType.VARCHAR).setLength(20));

				// Default (skipPartitionChanges = false): explicit UNSUPPORTED error
				UnsupportedOperationException ex = assertThrows(UnsupportedOperationException.class,
						() -> dialect.createSqlFactoryRegistry().createSql(
								original.diff(target, new DefaultSchemaEqualsHandler().setComparePartitions(true))));
				assertTrue(ex.getMessage().contains("UNSUPPORTED"), ex.getMessage());
				assertTrue(ex.getMessage().contains("DETACH PARTITION"), ex.getMessage());

				// With skipPartitionChanges = true: emits -- UNSUPPORTED comment and valid ALTER TABLE
				List<SqlOperation> ops = dialect.createSqlFactoryRegistry().createSql(original.diff(target,
						new DefaultSchemaEqualsHandler().setComparePartitions(true).setSkipPartitionChanges(true)));
				assertEquals(2, ops.size(), () -> ops.toString());
				assertEquals(SqlType.COMMENT, ops.get(0).getSqlType());
				assertTrue(ops.get(0).getSqlText().startsWith("-- UNSUPPORTED:"), ops.get(0).getSqlText());
				assertEquals(SqlType.ALTER, ops.get(1).getSqlType());

				sql.execute(ops.get(1).getSqlText());
				Schema reread = readSchema(connection, dialect, schemaName, List.of("events"));
				assertNotNull(reread.getTables().get("events").getColumns().get("memo"));
			} finally {
				sql.execute("DROP TABLE IF EXISTS events_p1");
				sql.execute("DROP TABLE IF EXISTS events");
			}
		}
	}

	private static Schema readSchema(Connection connection, Dialect dialect, String schemaName, List<String> tables)
			throws Exception {
		Schema schema = new Schema(schemaName);
		schema.setDialect(dialect);
		var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
		reader.setSchemaName(schemaName);
		for (String name : tables) {
			reader.setObjectName(name);
			Table table = reader.getAllFull(connection).getFirst();
			schema.getTables().add(table);
		}
		return schema;
	}
}
