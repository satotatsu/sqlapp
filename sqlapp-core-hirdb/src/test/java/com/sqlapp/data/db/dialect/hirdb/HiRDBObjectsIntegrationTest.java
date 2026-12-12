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
			var revert = registry.getSqlFactory(table, SqlType.ALTER).createDiffSql(target.diff(table));
			assertThrows(SQLException.class, () -> f.execute(revert.getFirst().getSqlText()),
					"HiRDB must reject cluster uniqueness changes on a nonempty table");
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
			String xmlEncoding = required("HIRDB_XML_ENCODING");
			assertTrue(xmlEncoding.matches("[A-Za-z][A-Za-z0-9._-]*"));
			f.execute("INSERT INTO " + f.name("XML_T") + " VALUES (1, "
					+ f.dialect.getSqlValueDefinition(table.getColumns().get("DOC"),
							"<?xml version=\"1.0\" encoding=\"" + xmlEncoding + "\"?><root><item>hello</item></root>")
					+ ")");
			assertEquals(1, f.scalar(
					"SELECT COUNT(*) FROM " + f.name("XML_T") + " WHERE XMLEXISTS('/root/item' PASSING BY VALUE DOC)"));
			assertEquals(1, f.scalar("SELECT COUNT(*) FROM " + f.name("XML_T")));
			f.connection.commit();
		}
	}

	@Test
	void checkAndForeignKeysRecreateAndEnforceRules() throws Exception {
		try (var f = new Fixture()) {
			var schema = new Schema(f.schema);
			var parent = f.table("CON_P");
			var child = f.table("CON_C");
			schema.getTables().add(parent);
			schema.getTables().add(child);
			var pk = new UniqueConstraint("PK").setPrimaryKey(true);
			pk.getColumns().add("ID");
			parent.getConstraints().add(pk);
			parent.getConstraints().add(new CheckConstraint("SQLAPP_HIRDB_CHECK", "ID > 0"));
			var fk = new ForeignKeyConstraint("SQLAPP_HIRDB_FKEY");
			fk.getColumns().add(child.getColumns().get("ID"));
			fk.setRelatedColumns(parent.getColumns().get("ID"));
			fk.setDeleteRule(CascadeRule.Cascade).setUpdateRule(CascadeRule.Restrict);
			child.getConstraints().add(fk);
			f.create(f.sql(parent, SqlType.CREATE), f.sql(parent, SqlType.DROP));
			f.create(f.sql(child, SqlType.CREATE), f.sql(child, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			var context = new com.sqlapp.data.parameter.ParametersContext();
			context.put("schemaName", f.schema);
			context.put("tableName", List.of(parent.getName(), child.getName()));
			var loaded = reader.getAllFull(f.connection, context);
			assertEquals(2, loaded.size());
			var restored = new Schema(f.schema);
			for (var table : loaded)
				restored.getTables().add(table);
			var loadedParent = restored.getTables().get(parent.getName());
			var loadedChild = restored.getTables().get(child.getName());
			assertEquals(1, loadedParent.getConstraints().getCheckConstraints().size());
			assertEquals(CascadeRule.Cascade,
					loadedChild.getConstraints().getForeignKeyConstraints().getFirst().getDeleteRule());
			String parentDdl = f.sql(loadedParent, SqlType.CREATE), childDdl = f.sql(loadedChild, SqlType.CREATE);
			f.connection.rollback();
			f.execute(f.sql(child, SqlType.DROP));
			f.execute(f.sql(parent, SqlType.DROP));
			f.execute(parentDdl);
			f.execute(childDdl);
			f.execute("INSERT INTO " + f.name("CON_P") + " VALUES(1)");
			f.execute("INSERT INTO " + f.name("CON_C") + " VALUES(1)");
			f.connection.commit();
			assertThrows(SQLException.class, () -> f.execute("INSERT INTO " + f.name("CON_P") + " VALUES(-1)"));
			f.connection.rollback();
			assertThrows(SQLException.class, () -> f.execute("INSERT INTO " + f.name("CON_C") + " VALUES(99)"));
			f.connection.rollback();
			f.execute("DELETE FROM " + f.name("CON_P") + " WHERE ID=1");
			assertEquals(0, f.scalar("SELECT COUNT(*) FROM " + f.name("CON_C")));
			f.connection.commit();
		}
	}

	@Test
	void procedureArgumentsPreserveDirectionsAndCallableOutputs() throws Exception {
		try (var f = new Fixture()) {
			var table = f.table("ARG_T");
			f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
			var procedure = new Procedure("SQLAPP_HIRDB_ARGS").setSchemaName(f.schema);
			procedure.setDefinition("CREATE PROCEDURE " + f.name("ARGS")
					+ "(IN X INTEGER, OUT Y INTEGER, INOUT Z INTEGER) LANGUAGE SQL BEGIN SET Y=X+1; SET Z=Z+2; INSERT INTO "
					+ f.name("ARG_T") + " VALUES(X+1+Z); END");
			f.create(f.sql(procedure, SqlType.CREATE), f.sql(procedure, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getProcedureReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(procedure.getName());
			var actual = reader.getAllFull(f.connection).getFirst();
			assertEquals(3, actual.getArguments().size());
			assertEquals(
					List.of(com.sqlapp.jdbc.sql.ParameterDirection.Input, com.sqlapp.jdbc.sql.ParameterDirection.Output,
							com.sqlapp.jdbc.sql.ParameterDirection.Inout),
					actual.getArguments().stream().map(NamedArgument::getDirection).toList());
			f.connection.rollback();
			f.execute(f.sql(procedure, SqlType.DROP));
			f.execute(f.sql(actual, SqlType.CREATE));
			try (var call = f.connection.prepareCall("CALL " + f.name("ARGS") + "(?,?,?)")) {
				call.setInt(1, 10);
				call.registerOutParameter(2, Types.INTEGER);
				call.setInt(3, 20);
				call.registerOutParameter(3, Types.INTEGER);
				call.execute();
				assertEquals(11, call.getInt(2));
				assertEquals(22, call.getInt(3));
			}
			assertEquals(33, f.scalar("SELECT ID FROM " + f.name("ARG_T")));
			f.connection.commit();
		}
	}

	@Test
	void arrayColumnsRecreateWithBoundsAndElementValues() throws Exception {
		try (var f = new Fixture()) {
			var table = f.table("ARRAY_T");
			table.getColumns().add(new Column("VALS").setDataType(DataType.INT).setArrayDimension(1)
					.setArrayDimensionLowerBound(1).setArrayDimensionUpperBound(3));
			f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(table.getName());
			var actual = reader.getAllFull(f.connection).getFirst();
			var array = actual.getColumns().get("VALS");
			assertEquals(1, array.getArrayDimension());
			assertEquals(1, array.getArrayDimensionLowerBound());
			assertEquals(3, array.getArrayDimensionUpperBound());
			String ddl = f.sql(actual, SqlType.CREATE);
			f.connection.rollback();
			f.execute(f.sql(table, SqlType.DROP));
			f.execute(ddl);
			f.execute("INSERT INTO " + f.name("ARRAY_T") + " VALUES(1,"
					+f.dialect.getSqlValueDefinition(array,new int[]{10,20,30})+")");
			assertEquals(20, f.scalar("SELECT VALS[2] FROM " + f.name("ARRAY_T")));
			f.connection.commit();
			var widened=actual.clone(); widened.getColumns().get("VALS").setArrayDimensionUpperBound(5);
			for(var operation:f.dialect.createSqlFactoryRegistry().getSqlFactory(actual,SqlType.ALTER).createDiffSql(actual.diff(widened))) f.execute(operation.getSqlText());
			f.execute("INSERT INTO "+f.name("ARRAY_T")+" VALUES(2,"+f.dialect.getSqlValueDefinition(widened.getColumns().get("VALS"),new int[]{10,20,30,40,50})+")");
			assertEquals(50,f.scalar("SELECT VALS[5] FROM "+f.name("ARRAY_T")+" WHERE ID=2")); f.connection.commit();
		}
	}

	@Test
	void nativePaginationPreservesOrderAndOffset() throws Exception {
		try (var f = new Fixture()) {
			var table = f.table("PAGE_T");
			f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
			for (int i = 1; i <= 5; i++)
				f.execute("INSERT INTO " + f.name("PAGE_T") + " VALUES(" + i + ")");
			String prefix = "SELECT ID FROM " + f.name("PAGE_T") + " ORDER BY ID";
			for (String query : List.of(f.dialect.createSqlBuilder()._add(prefix).limit(2, 1).toString(),
					f.dialect.createSqlBuilder()._add(prefix).offset(1).toString())) {
				try (var statement = f.connection.createStatement(); var rows = statement.executeQuery(query)) {
					assertTrue(rows.next());
					assertEquals(2, rows.getInt(1));
					assertTrue(rows.next());
					assertEquals(3, rows.getInt(1));
					if (query.contains("LIMIT 2"))
						assertFalse(rows.next());
				}
			}
			try (var statement = f.connection.createStatement();
					var rows = statement.executeQuery(f.dialect.createSqlBuilder()._add(prefix).limit(0).toString())) {
				assertFalse(rows.next());
			}
			f.connection.commit();
		}
	}

	@Test
	void temporaryTablesRecreateWithBothLifetimes() throws Exception {
		verifyTemporaryTables(false);
	}

	@Test
	void viewsRecreateWithColumnAliases() throws Exception {
		try (var f = new Fixture()) {
			var table = f.table("VIEW_T");
			f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
			var view = new View("SQLAPP_HIRDB_VIEW_V");
			view.setSchemaName(f.schema);
			view.setStatement("SELECT ID FROM " + f.name("VIEW_T") + " WHERE ID > 0");
			view.getColumns().add(new Column("VALUE_ID").setDataType(DataType.INT));
			f.create(f.sql(view, SqlType.CREATE), f.sql(view, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getViewReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(view.getName());
			var actual = reader.getAllFull(f.connection).getFirst();
			assertEquals("VALUE_ID", actual.getColumns().getFirst().getName());
			f.connection.rollback();
			f.execute(f.sql(view, SqlType.DROP));
			f.execute(f.sql(actual, SqlType.CREATE));
			f.execute("INSERT INTO " + f.name("VIEW_T") + " VALUES(7)");
			assertEquals(7, f.scalar("SELECT VALUE_ID FROM " + f.name("VIEW_V")));
			f.connection.commit();
		}
	}

	@Test
	void temporaryTablesRespectCommitLifetime() throws Exception {
		Assumptions.assumeTrue("true".equals(System.getenv("HIRDB_ALLOW_TEMPORARY_DATA")),
				"Requires an existing temporary-table RD area; DDL alone does not require one");
		verifyTemporaryTables(true);
	}

	private void verifyTemporaryTables(boolean verifyData) throws Exception {
		try (var f = new Fixture()) {
			for (String lifetime : List.of("D", "P")) {
				var table = f.table("TMP_" + lifetime).setTableType(Table.TableType.Temporary);
				table.getSpecifics().put("hirdb.TMP_COMMIT_ROWS", lifetime);
				f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
				var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
				reader.setSchemaName(f.schema);
				reader.setObjectName(table.getName());
				var actual = reader.getAllFull(f.connection).getFirst();
				assertEquals(Table.TableType.Temporary, actual.getTableType());
				assertEquals(lifetime, actual.getSpecifics().get("hirdb.TMP_COMMIT_ROWS"));
				f.connection.rollback();
				f.execute(f.sql(table, SqlType.DROP));
				f.execute(f.sql(actual, SqlType.CREATE));
				if (!verifyData)
					continue;
				f.execute("INSERT INTO " + f.name("TMP_" + lifetime) + " VALUES(1)");
				assertEquals(1, f.scalar("SELECT COUNT(*) FROM " + f.name("TMP_" + lifetime)));
				f.connection.commit();
				assertEquals("P".equals(lifetime) ? 1 : 0,
						f.scalar("SELECT COUNT(*) FROM " + f.name("TMP_" + lifetime)));
				f.connection.rollback();
			}
		}
	}

	@Test
	void genericFunctionDropDistinguishesOverloadsAndEmptySignature() throws Exception {
		try (var f = new Fixture()) {
			for (DataType type : List.of(DataType.INT, DataType.VARCHAR)) {
				var function = new Function("SQLAPP_HIRDB_OV_FN").setSchemaName(f.schema);
				var argument = new NamedArgument("X").setDataType(type);
				if (type == DataType.VARCHAR)
					argument.setLength(20);
				function.getArguments().add(argument);
				String typeSql = type == DataType.INT ? "INTEGER" : "VARCHAR(20)";
				function.setDefinition("CREATE FUNCTION " + f.name("OV_FN") + "(X " + typeSql
						+ ") RETURNS INTEGER LANGUAGE SQL BEGIN RETURN 1; END");
				f.create(f.sql(function, SqlType.CREATE), f.sql(function, SqlType.DROP));
			}
			var reader = f.dialect.getCatalogReader().getSchemaReader().getFunctionReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName("SQLAPP_HIRDB_OV_FN");
			var functions = reader.getAll(f.connection);
			assertEquals(2, functions.size());
			for (var function : functions) {
				f.connection.rollback();
				f.execute(f.sql(function, SqlType.DROP));
				assertEquals(1, f.scalar("SELECT COUNT(*) FROM MASTER.SQL_ROUTINES WHERE ROUTINE_SCHEMA='" + f.schema
						+ "' AND ROUTINE_NAME='SQLAPP_HIRDB_OV_FN'"));
				f.connection.rollback();
				f.execute(f.sql(function, SqlType.CREATE));
			}
			var empty = new Function("SQLAPP_HIRDB_EMPTY_FN").setSchemaName(f.schema);
			empty.setDefinition(
					"CREATE FUNCTION " + f.name("EMPTY_FN") + "() RETURNS INTEGER LANGUAGE SQL BEGIN RETURN 1; END");
			empty.getSpecifics().put("hirdb.parameterCount", "0");
			f.create(f.sql(empty, SqlType.CREATE), f.sql(empty, SqlType.DROP));
			reader.setObjectName(empty.getName());
			var actual = reader.getAll(f.connection).getFirst();
			assertTrue(actual.getArguments().isEmpty());
			f.connection.rollback();
			f.execute(f.sql(actual, SqlType.DROP));
			f.execute(f.sql(actual, SqlType.CREATE));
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
