/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.sqlapp.data.db.dialect.hirdb;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.DriverManager;
import java.util.HashMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;

/** Opt-in server tests. DDL additionally requires explicit HIRDB_ALLOW_DDL. */
class HiRDBIntegrationTest {
	@Test
	void assessesXmlProviderRegistrationsWithoutChangingTheServer() throws Exception {
		Class.forName("JP.co.Hitachi.soft.HiRDB.JDBC.HiRDBDriver");
		try (var connection = DriverManager.getConnection(required("HIRDB_JDBC_URL"), required("HIRDB_USER"),
				required("HIRDB_PASSWORD"))) {
			var schema = new com.sqlapp.data.schemas.Schema(required("HIRDB_SCHEMA"));
			var table = new Table("SQLAPP_HIRDB_ASSESSMENT");
			schema.getTables().add(table);
			table.getColumns().add(new Column("DOC").setDataType(DataType.SQLXML));
			table.getIndexes()
					.add(new com.sqlapp.data.schemas.Index("IX").setIndexType(com.sqlapp.data.schemas.IndexType.Xml));
			var dialect = (HiRDB) DialectResolver.getInstance().getDialect(connection.getMetaData());
			var result = dialect.assessEnvironment(connection, schema);
			assertEquals(2, result.providers().size());
			assertTrue(result.registrationsSatisfied(), "This test requires installed XML and IXXML providers");
			assertFalse(result.manualChecks().isEmpty(), "Registration is not execution validation");
			System.out.println("HiRDB environment assessment: " + result);
		}
	}

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
	void createsAltersReadsAndDropsOnlyDedicatedTable() throws Exception {
		Assumptions.assumeTrue("true".equals(System.getenv("HIRDB_ALLOW_DDL")),
				"Dedicated-table DDL requires HIRDB_ALLOW_DDL=true");
		Class.forName("JP.co.Hitachi.soft.HiRDB.JDBC.HiRDBDriver");
		try (var connection = DriverManager.getConnection(required("HIRDB_JDBC_URL"), required("HIRDB_USER"),
				required("HIRDB_PASSWORD"))) {
			var dialect = DialectResolver.getInstance().getDialect(connection.getMetaData());
			var registry = dialect.createSqlFactoryRegistry();
			var table = new Table("SQLAPP_HIRDB_LIVE").setSchemaName(required("HIRDB_SCHEMA"));
			table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
			table.getColumns().add(new Column("LABEL").setDataType(DataType.VARCHAR).setLength(20));
			table.getColumns().add(new Column("SPAN").setDataType(DataType.INTERVAL_HOUR_TO_SECOND));
			boolean created = false;
			try (var statement = connection.createStatement()) {
				try {
					for (var operation : registry.createSql(table, SqlType.CREATE))
						statement.execute(operation.getSqlText());
					created = true;
					var target = table.clone();
					target.getColumns().get("LABEL").setLength(40);
					target.getColumns().add(new Column("N").setDataType(DataType.INT));
					for (var operation : registry.getSqlFactory(table, SqlType.ALTER).createDiffSql(table.diff(target)))
						statement.execute(operation.getSqlText());
					var handler = new HiRDBIntervalJdbcTypeHandler(DataType.INTERVAL_HOUR_TO_SECOND);
					assertEquals(1, statement.executeUpdate("INSERT INTO " + table.getSchemaName()
							+ ".SQLAPP_HIRDB_LIVE (ID, SPAN) VALUES (1, " + handler.literal("PT1H2M3S") + ")"));
					try (var rows = statement
							.executeQuery("SELECT ID FROM " + table.getSchemaName() + ".SQLAPP_HIRDB_LIVE")) {
						assertTrue(rows.next());
						assertEquals(1, rows.getInt(1));
					}
					var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
					reader.setSchemaName(table.getSchemaName());
					reader.setObjectName(table.getName());
					var actual = reader.getAllFull(connection);
					assertEquals(1, actual.size());
					assertEquals(4, actual.getFirst().getColumns().size());
					assertEquals(40L, actual.getFirst().getColumns().get("LABEL").getLength());
					assertEquals(DataType.INTERVAL_HOUR_TO_SECOND,
							actual.getFirst().getColumns().get("SPAN").getDataType());
					connection.commit();
					for (var operation : registry.createSql(target, SqlType.TRUNCATE))
						statement.execute(operation.getSqlText());
				} finally {
					connection.rollback();
					if (created)
						for (var operation : registry.createSql(table, SqlType.DROP))
							statement.execute(operation.getSqlText());
				}
			}
		}
	}

	private String required(String name) {
		String value = System.getenv(name);
		if (value == null || value.isBlank())
			throw new IllegalStateException("Set " + name + " for the local evaluation database");
		return value;
	}

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
	void readsEvaluationSchemaWithoutExecutingDdlOrDml() throws Exception {
		String url = required("HIRDB_JDBC_URL"), schema = required("HIRDB_SCHEMA");
		String user = required("HIRDB_USER"), password = required("HIRDB_PASSWORD");
		Class.forName("JP.co.Hitachi.soft.HiRDB.JDBC.HiRDBDriver");
		try (var connection = DriverManager.getConnection(url, user, password)) {
			var options = new HashMap<String, String>();
			if (System.getenv("HIRDB_METADATA_CHARSET") != null)
				options.put(HiRDB.METADATA_CHARSET_OPTION, System.getenv("HIRDB_METADATA_CHARSET"));
			if (System.getenv("HIRDB_CONSTRAINT_NAME_POSITION") != null)
				options.put(HiRDB.CONSTRAINT_NAME_POSITION_OPTION, System.getenv("HIRDB_CONSTRAINT_NAME_POSITION"));
			var dialect = DialectResolver.getInstance().getDialect(connection.getMetaData(), options);
			assertInstanceOf(HiRDB.class, dialect);
			var reader = dialect.getCatalogReader().getSchemaReader();
			reader.setSchemaName(schema);
			var schemas = reader.getAllFull(connection);
			assertEquals(1, schemas.size(), "Use a dedicated schema containing the evaluation fixtures");
			assertFalse(schemas.getFirst().getTables().isEmpty(), "Create the documented evaluation fixtures first");
			for (var table : schemas.getFirst().getTables())
				assertFalse(table.getColumns().isEmpty(), table.getName());
		}
	}
}
