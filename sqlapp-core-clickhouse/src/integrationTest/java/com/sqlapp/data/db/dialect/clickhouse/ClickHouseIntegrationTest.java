/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.math.BigInteger;
import java.sql.DriverManager;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.SchemaUtils;
import com.sqlapp.jdbc.bulk.BulkInsertResolver;
import com.sqlapp.jdbc.bulk.BulkOption;

/**
 * Requires explicit task authorization; only the random database is modified.
 */
class ClickHouseIntegrationTest {
	@Test
	void metadataXmlRecreationAndNativeBatchRoundTrip() throws Exception {
		Properties credentials = new Properties();
		credentials.setProperty("user", System.getProperty("sqlapp.test.clickhouse.user", "default"));
		credentials.setProperty("password", System.getProperty("sqlapp.test.clickhouse.password", ""));
		String database = "sqlapp_test_" + UUID.randomUUID().toString().replace("-", "");
		try (var connection = DriverManager.getConnection(System.getProperty("sqlapp.test.clickhouse.url"),
				credentials); var statement = connection.createStatement()) {
			ClickHouse dialect = assertInstanceOf(ClickHouse.class,
					DialectResolver.getInstance().getDialect(connection));
			String qualified = dialect.quote(database) + ".`events`";
			statement.execute("CREATE DATABASE " + dialect.quote(database));
			try {
				statement.execute("CREATE TABLE " + qualified
						+ " (id UInt64, payload FixedString(3), tags Array(String), amount Decimal(38,9), twice UInt64 ALIAS id * 2) ENGINE = MergeTree ORDER BY id COMMENT 'round trip'");
				statement.execute("CREATE VIEW " + dialect.quote(database) + ".v AS SELECT id FROM " + qualified);
				Schema schema = dialect.readSchema(connection, database);
				assertEquals(1, schema.getTables().size());
				assertEquals(1, schema.getViews().size());
				var table = schema.getTables().get("events");
				assertTrue(table.getConstraints().isEmpty());
				assertEquals("id", table.getSpecifics().get("clickhouse.primary_key"));
				assertEquals("ALIAS", table.getColumns().get("twice").getSpecifics().get("clickhouse.default_kind"));
				Schema restored = SchemaUtils.readXml(new StringReader(schema.asXml()));
				var restoredTable = restored.getTables().get("events");
				statement.execute("DROP VIEW " + dialect.quote(database) + ".v");
				statement.execute("DROP TABLE " + qualified);
				for (var sql : dialect.createSqlFactoryRegistry().createSql(restoredTable, SqlType.CREATE))
					statement.execute(sql.getSqlText());
				var row = restoredTable.newRow();
				row.put(restoredTable.getColumns().get("id"), new BigInteger("18446744073709551615"));
				row.put(restoredTable.getColumns().get("payload"), new byte[] { 0, -1, 32 });
				row.put(restoredTable.getColumns().get("tags"), List.of("a", "b"));
				row.put(restoredTable.getColumns().get("amount"), new java.math.BigDecimal("123456789.123456789"));
				restoredTable.getRows().add(row);
				assertEquals(1,
						BulkInsertResolver.resolve(dialect).execute(connection, restoredTable, BulkOption.defaults()));
				try (var rs = statement
						.executeQuery("SELECT toString(id), hex(payload), tags, toString(amount) FROM " + qualified)) {
					assertTrue(rs.next());
					assertEquals("18446744073709551615", rs.getString(1));
					assertEquals("00FF20", rs.getString(2));
					assertEquals("123456789.123456789", rs.getString(4));
					assertFalse(rs.next());
				}
			} finally {
				statement.execute("DROP DATABASE " + dialect.quote(database) + " SYNC");
			}
		}
	}
}
