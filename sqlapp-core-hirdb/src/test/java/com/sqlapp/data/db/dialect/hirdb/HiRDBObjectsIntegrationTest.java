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
import java.math.BigInteger;
import java.sql.*;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

/** Local trial tests, excluded from ordinary test/check. */
class HiRDBObjectsIntegrationTest {
	private static final class Fixture implements AutoCloseable {
		final Connection connection;
		final HiRDB dialect;
		final String schema = required("HIRDB_SCHEMA");
		final ArrayDeque<String> cleanup = new ArrayDeque<>();

		Fixture() throws Exception {
			Assumptions.assumeTrue("true".equals(System.getenv("HIRDB_ALLOW_DDL")));
			assertTrue(schema.matches("[A-Z][A-Z0-9_]{0,29}"), "Test schema must be an unquoted uppercase identifier");
			Class.forName("JP.co.Hitachi.soft.HiRDB.JDBC.HiRDBDriver");
			connection = DriverManager.getConnection(required("HIRDB_JDBC_URL"), required("HIRDB_USER"),
					required("HIRDB_PASSWORD"));
			dialect = ((HiRDB) DialectHolder.defaultDialect)
					.withOptions(Map.of(HiRDB.METADATA_CHARSET_OPTION, "UTF-8"));
		}

		String name(String suffix) {
			return schema + ".SQLAPP_HIRDB_" + suffix;
		}

		void execute(String sql) throws SQLException {
			try (var statement = connection.createStatement()) {
				statement.execute(sql);
			}
		}

		void create(String sql, String drop) throws SQLException {
			execute(sql);
			cleanup.push(drop);
		}

		String sql(Object object, SqlType type) {
			var operations = dialect.createSqlFactoryRegistry().createSql(object, type);
			assertEquals(1, operations.size());
			return operations.getFirst().getSqlText();
		}

		Table table(String suffix) {
			var table = new Table("SQLAPP_HIRDB_" + suffix).setSchemaName(schema);
			table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
			return table;
		}

		int scalar(String sql) throws SQLException {
			try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
				assertTrue(rows.next());
				return rows.getInt(1);
			}
		}

		@Override
		public void close() throws SQLException {
			SQLException failure = null;
			try {
				while (!cleanup.isEmpty()) {
					try {
						connection.rollback();
						execute(cleanup.pop());
					} catch (SQLException ex) {
						if (failure == null)
							failure = ex;
						else
							failure.addSuppressed(ex);
					}
				}
			} finally {
				connection.close();
			}
			if (failure != null)
				throw failure;
		}
	}

	private static String required(String name) {
		var value = System.getenv(name);
		if (value == null || value.isBlank())
			throw new IllegalStateException("Set " + name);
		return value;
	}

	@Test
	void clusterKeysRecreateWithUniquenessOrderAndArea() throws Exception {
		try (var f = new Fixture()) {
			for (String mode : List.of("NORMAL", "UNIQUE", "PRIMARY")) {
				var table = f.table("CL_" + mode);
				table.getColumns().add(new Column("V").setDataType(DataType.INT));
				if (mode.equals("PRIMARY")) {
					var key = new UniqueConstraint("IGNORED").setPrimaryKey(true).setIndexType(IndexType.Clustered);
					key.getColumns().add("ID");
					table.getConstraints().add(key);
				} else {
					var index = new Index("GENERATED").setIndexType(IndexType.Clustered)
							.setUnique(mode.equals("UNIQUE"));
					index.getColumns().add(new ReferenceColumn("ID").setOrder(Order.Desc));
					table.getIndexes().add(index);
				}
				f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
				var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
				reader.setSchemaName(f.schema);
				reader.setObjectName(table.getName());
				var actual = reader.getAllFull(f.connection).getFirst();
				if (mode.equals("PRIMARY"))
					assertEquals(IndexType.Clustered, actual.getConstraints().getPrimaryKeyConstraint().getIndexType());
				else {
					assertEquals(IndexType.Clustered, actual.getIndexes().getFirst().getIndexType());
					assertEquals(mode.equals("UNIQUE"), actual.getIndexes().getFirst().isUnique());
					assertEquals(Order.Desc, actual.getIndexes().getFirst().getColumns().getFirst().getOrder());
					assertNotNull(actual.getIndexes().getFirst().getTableSpaceName());
				}
				String recreated = f.sql(actual, SqlType.CREATE);
				f.connection.rollback();
				f.execute(f.sql(table, SqlType.DROP));
				f.execute(recreated);
				f.execute("INSERT INTO " + f.name("CL_" + mode) + " VALUES (1, 10)");
				assertEquals(1, f.scalar("SELECT COUNT(*) FROM " + f.name("CL_" + mode)));
				f.connection.commit();
			}
		}
	}

	@Test
	void sequencesRecreateAndIssueValues() throws Exception {
		try (var f = new Fixture()) {
			var table = f.table("SEQ_T");
			f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
			for (DataType type : List.of(DataType.INT, DataType.SMALLINT, DataType.DECIMAL)) {
				var sequence = new Sequence("SQLAPP_HIRDB_SEQ_" + type.name()).setSchemaName(f.schema)
						.setDataType(type);
				if (type == DataType.DECIMAL)
					sequence.setPrecision(18).setScale(0);
				sequence.setStartValue(BigInteger.valueOf(7)).setIncrementBy(BigInteger.valueOf(3))
						.setMinValue(BigInteger.ONE).setMaxValue(BigInteger.valueOf(1000));
				sequence.getSpecifics().put("hirdb.LOGINTERVAL", "1");
				f.create(f.sql(sequence, SqlType.CREATE), f.sql(sequence, SqlType.DROP));
				var reader = f.dialect.getCatalogReader().getSchemaReader().getSequenceReader();
				reader.setSchemaName(f.schema);
				reader.setObjectName(sequence.getName());
				var actual = reader.getAll(f.connection).getFirst();
				assertEquals(type, actual.getDataType());
				assertEquals(BigInteger.valueOf(7), actual.getStartValue());
				assertNull(actual.getLastValue());
				String ddl = f.sql(actual, SqlType.CREATE);
				f.connection.rollback();
				f.execute(f.sql(sequence, SqlType.DROP));
				f.execute(ddl);
				f.execute("INSERT INTO " + f.name("SEQ_T") + " VALUES (NEXT VALUE FOR " + f.schema + "."
						+ sequence.getName() + ")");
				assertEquals(7, f.scalar("SELECT MAX(ID) FROM " + f.name("SEQ_T")));
				f.execute("INSERT INTO " + f.name("SEQ_T") + " VALUES (NEXT VALUE FOR " + f.schema + "."
						+ sequence.getName() + ")");
				assertEquals(10, f.scalar("SELECT MAX(ID) FROM " + f.name("SEQ_T")));
				f.connection.commit();
				f.execute("PURGE TABLE " + f.name("SEQ_T"));
			}
		}
	}

	@Test
	void functionsRecreateAndReturnValues() throws Exception {
		try (var f = new Fixture()) {
			var table = f.table("FN_T");
			f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
			var function = new Function("SQLAPP_HIRDB_FN").setSchemaName(f.schema);
			function.setDefinition("CREATE FUNCTION " + f.name("FN")
					+ "(X INTEGER) RETURNS INTEGER LANGUAGE SQL BEGIN RETURN X + 1; END");
			function.getArguments().add(new NamedArgument("X").setDataType(DataType.INT));
			String drop = f.sql(function, SqlType.DROP);
			f.create(f.sql(function, SqlType.CREATE), drop);
			var reader = f.dialect.getCatalogReader().getSchemaReader().getFunctionReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(function.getName());
			var actual = reader.getAll(f.connection).getFirst();
			assertEquals(1, actual.getArguments().size());
			assertFalse(actual.getDefinition().isEmpty());
			String ddl = f.sql(actual, SqlType.CREATE);
			f.connection.rollback();
			f.execute(f.sql(actual, SqlType.DROP));
			f.execute(ddl);
			f.execute("INSERT INTO " + f.name("FN_T") + " VALUES (1)");
			assertEquals(23, f.scalar("SELECT " + f.name("FN") + "(22) FROM " + f.name("FN_T")));
			f.connection.commit();
		}
	}

	@Test
	void changesClusterUniquenessOnEmptyTable() throws Exception {
		try (var f = new Fixture()) {
			var table = f.table("CL_ALT");
			var cluster = new Index("CL").setIndexType(IndexType.Clustered);
			cluster.getColumns().add("ID");
			table.getIndexes().add(cluster);
			f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
			var target = table.clone();
			target.getIndexes().getFirst().setUnique(true);
			var registry = f.dialect.createSqlFactoryRegistry();
			for (var operation : registry.getSqlFactory(table, SqlType.ALTER).createDiffSql(table.diff(target)))
				f.execute(operation.getSqlText());
			f.execute("INSERT INTO " + f.name("CL_ALT") + " VALUES (1)");
			f.connection.commit();
			assertThrows(SQLException.class, () -> f.execute("INSERT INTO " + f.name("CL_ALT") + " VALUES (1)"));
			f.connection.rollback();
			f.execute("PURGE TABLE " + f.name("CL_ALT"));
			for (var operation : registry.getSqlFactory(table, SqlType.ALTER).createDiffSql(target.diff(table)))
				f.execute(operation.getSqlText());
			f.execute("INSERT INTO " + f.name("CL_ALT") + " VALUES (1)");
			f.execute("INSERT INTO " + f.name("CL_ALT") + " VALUES (1)");
			assertEquals(2, f.scalar("SELECT COUNT(*) FROM " + f.name("CL_ALT")));
			f.connection.commit();
		}
	}

	@Test
	void xmlPluginIndexRecreatesFromMetadata() throws Exception {
		try (var f = new Fixture()) {
			var table = f.table("XML_T");
			table.getColumns().add(new Column("DOC").setDataType(DataType.SQLXML));
			f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
			var index = new Index("SQLAPP_HIRDB_XML_IX").setIndexType(IndexType.Xml)
					.setTableSpaceName(required("HIRDB_XML_INDEX_RDAREA"));
			index.getSpecifics().put("hirdb.PLUGIN_DESCRIPTION", "SAMECASE=ON");
			index.getColumns().add("DOC");
			table.getIndexes().add(index);
			f.create(f.sql(index, SqlType.CREATE), f.sql(index, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(table.getName());
			var actual = reader.getAllFull(f.connection).getFirst();
			assertEquals(DataType.SQLXML, actual.getColumns().get("DOC").getDataType());
			var loaded = actual.getIndexes().getFirst();
			assertEquals(IndexType.Xml, loaded.getIndexType());
			assertEquals("IXXML", loaded.getSpecifics().get("hirdb.INDEX_TYPE_NAME"));
			assertEquals("SAMECASE=ON", loaded.getSpecifics().get("hirdb.PLUGIN_DESCRIPTION"));
			String ddl = f.sql(loaded, SqlType.CREATE);
			f.connection.rollback();
			f.execute(f.sql(loaded, SqlType.DROP));
			f.execute(ddl);
			f.execute("INSERT INTO " + f.name("XML_T") + " VALUES (1, NULL)");
			assertEquals(1, f.scalar("SELECT COUNT(*) FROM " + f.name("XML_T")));
			f.connection.commit();
		}
	}

	@Test
	void proceduresAndTriggersRecreateAndExecute() throws Exception {
		try (var f = new Fixture()) {
			var input = f.table("RT_T");
			var log = f.table("RT_LOG");
			f.create(f.sql(input, SqlType.CREATE), f.sql(input, SqlType.DROP));
			f.create(f.sql(log, SqlType.CREATE), f.sql(log, SqlType.DROP));
			var procedure = new Procedure("SQLAPP_HIRDB_PROC").setSchemaName(f.schema);
			procedure.setDefinition("CREATE PROCEDURE " + f.name("PROC")
					+ "(IN X INTEGER) LANGUAGE SQL BEGIN INSERT INTO " + f.name("RT_T") + " VALUES (X); END");
			var trigger = new Trigger("SQLAPP_HIRDB_TRIG").setSchemaName(f.schema);
			trigger.setDefinition("CREATE TRIGGER " + f.name("TRIG") + " AFTER INSERT ON " + f.name("RT_T")
					+ " REFERENCING NEW ROW N FOR EACH ROW INSERT INTO " + f.name("RT_LOG") + " VALUES (N.ID)");
			f.create(f.sql(trigger, SqlType.CREATE), f.sql(trigger, SqlType.DROP));
			f.create(f.sql(procedure, SqlType.CREATE), f.sql(procedure, SqlType.DROP));
			var schemas = f.dialect.getCatalogReader().getSchemaReader();
			var procedures = schemas.getProcedureReader();
			procedures.setSchemaName(f.schema);
			procedures.setObjectName(procedure.getName());
			var actualProcedure = procedures.getAll(f.connection).getFirst();
			var triggers = schemas.getTriggerReader();
			triggers.setSchemaName(f.schema);
			triggers.setObjectName(trigger.getName());
			var actualTrigger = triggers.getAll(f.connection).getFirst();
			assertFalse(actualProcedure.getDefinition().isEmpty());
			assertFalse(actualTrigger.getDefinition().isEmpty());
			f.connection.rollback();
			f.execute(f.sql(procedure, SqlType.DROP));
			f.execute(f.sql(trigger, SqlType.DROP));
			f.execute(f.sql(actualTrigger, SqlType.CREATE));
			f.execute(f.sql(actualProcedure, SqlType.CREATE));
			f.execute("CALL " + f.name("PROC") + "(17)");
			assertEquals(17, f.scalar("SELECT ID FROM " + f.name("RT_LOG")));
			f.connection.commit();
		}
	}
}
