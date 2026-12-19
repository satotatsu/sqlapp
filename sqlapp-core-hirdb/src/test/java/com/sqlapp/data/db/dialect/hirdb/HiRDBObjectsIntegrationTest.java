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
import java.util.HashMap;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

/** Local trial tests, excluded from ordinary test/check. */
class HiRDBObjectsIntegrationTest {

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
	void generatedDmlPreservesCompositeKeysNullsAndRollback() throws Exception {
		try (var f = new Fixture()) {
			var t = f.table("STABLE_DML");
			t.getColumns().add(new Column("K").setDataType(DataType.INT).setNotNull(true));
			t.getColumns().add(new Column("V").setDataType(DataType.VARCHAR).setLength(40));
			var pk = new UniqueConstraint("PK").setPrimaryKey(true);
			pk.getColumns().add("ID");
			pk.getColumns().add("K");
			t.getConstraints().add(pk);
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			f.connection.setAutoCommit(false);
			var registry = f.dialect.createSqlFactoryRegistry();
			var converter = new com.sqlapp.jdbc.sql.SqlConverter();
			var execute = (java.util.function.BiConsumer<SqlType, Map<String, Object>>) (type, values) -> {
				for (var op : registry.createSql(t, type))
					try {
						new com.sqlapp.jdbc.sql.JdbcHandler(converter.parseSql(f.dialect,
								new com.sqlapp.data.parameter.ParametersContext(), op.getSqlText()))
								.execute(f.connection, values);
					} catch (SQLException e) {
						throw new IllegalStateException("Generated " + type + " failed: " + op.getSqlText(), e);
					}
			};
			execute.accept(SqlType.INSERT, Map.of("ID", 1, "K", 1, "V", "O'Reilly"));
			execute.accept(SqlType.INSERT, Map.of("ID", 1, "K", 2, "V", "日本語"));
			f.connection.commit();
			var update = new HashMap<String, Object>();
			update.put("ID", 1);
			update.put("K", 2);
			update.put("V", null);
			execute.accept(SqlType.UPDATE, update);
			assertEquals(1, f.scalar("SELECT COUNT(*) FROM " + f.name("STABLE_DML") + " WHERE K=2 AND V IS NULL"));
			assertEquals(1, f.scalar("SELECT COUNT(*) FROM " + f.name("STABLE_DML") + " WHERE K=1 AND V='O''Reilly'"));
			execute.accept(SqlType.DELETE, Map.of("ID", 1, "K", 1));
			assertEquals(1, f.scalar("SELECT COUNT(*) FROM " + f.name("STABLE_DML")));
			f.connection.rollback();
			try (var st = f.connection.createStatement();
					var rs = st.executeQuery(registry.createSql(t, SqlType.SELECT_TABLE).getFirst().getSqlText())) {
				var values = new HashMap<Integer, String>();
				while (rs.next())
					values.put(rs.getInt("K"), rs.getString("V"));
				assertEquals(Map.of(1, "O'Reilly", 2, "日本語"), values);
			}
			f.connection.rollback();
		}
	}

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
	void bomXmlJdbcTransportPreservesValuesAndRollback() throws Exception {
		try (var f = new Fixture()) {
			var t = f.table("STABLE_XML_BOM");
			var doc = new Column("DOC").setDataType(DataType.SQLXML);
			t.getColumns().add(doc);
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			f.connection.setAutoCommit(false);
			for (int limit : List.of(32000, 64000)) {
				var d = f.dialect.withOptions(Map.of(HiRDB.XML_JDBC_CHARSET_OPTION, required("HIRDB_XML_ENCODING"),
						HiRDB.XML_JDBC_LIMIT_OPTION, Integer.toString(limit)));
				var handler = d.getDbDataTypes().getDbType(DataType.SQLXML).getJdbcTypeHandler();
				try (var st = f.connection.prepareStatement("INSERT INTO " + f.name("STABLE_XML_BOM") + " VALUES(?,"
						+ handler.writeExpression("?", doc) + ")")) {
					int id = 0;
					for (String input : List.of("\uFEFF<root>日本語 &amp; value</root>",
							"\uFEFF<?xml version=\"1.0\" encoding=\"UTF-16\"?><root>日本語 &amp; value</root>")) {
						st.setInt(1, ++id);
						handler.setObject(st, 2, input, doc);
						st.addBatch();
					}
					assertEquals(2, st.executeBatch().length);
				}
				try (var st = f.connection.createStatement();
						var rs = st.executeQuery("SELECT " + handler.readExpression("DOC", doc) + " FROM "
								+ f.name("STABLE_XML_BOM") + " ORDER BY ID")) {
					for (int n = 0; n < 2; n++) {
						assertTrue(rs.next());
						String xml = (String) handler.getObject(rs, 1, doc);
						var parsed = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
								.parse(new org.xml.sax.InputSource(new java.io.StringReader(xml)));
						assertEquals("日本語 & value", parsed.getDocumentElement().getTextContent());
					}
					assertFalse(rs.next());
				}
				f.connection.rollback();
				assertEquals(0, f.scalar("SELECT COUNT(*) FROM " + f.name("STABLE_XML_BOM")));
				f.connection.rollback();
			}
		}
	}

	@Test
	void remainingColumnAttributesAndInsertOnlyRecreateAndEnforceUpdates() throws Exception {
		try (var f = new Fixture()) {
			var t = f.table("ATTRIBUTES_TX");
			t.getSpecifics().put("hirdb.INSERT_ONLY", "Y");
			var defaulted = new Column("DF").setDataType(DataType.INT).setNotNull(true).setDefaultValue("7");
			defaulted.getSpecifics().put("hirdb.UPDATABLE", "U");
			t.getColumns().add(defaulted);
			var mutable = new Column("V").setDataType(DataType.VARCHAR).setLength(20);
			mutable.getSpecifics().put("hirdb.UPDATABLE", "U");
			t.getColumns().add(mutable);
			var once = new Column("W").setDataType(DataType.VARCHAR).setLength(20);
			once.getSpecifics().put("hirdb.UPDATABLE", "N");
			t.getColumns().add(once);
			t.getColumns().add(new Column("C").setDataType(DataType.CHAR).setLength(10).setCharacterSet("EBCDIK"));
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(t.getName());
			var loaded = reader.getAllFull(f.connection).getFirst();
			assertEquals("Y", loaded.getSpecifics().get("hirdb.INSERT_ONLY"));
			assertEquals("EBCDIK", loaded.getColumns().get("C").getCharacterSet());
			assertEquals("N", loaded.getColumns().get("W").getSpecifics().get("hirdb.UPDATABLE"));
			f.execute(f.sql(t, SqlType.DROP));
			f.execute(f.sql(loaded, SqlType.CREATE));
			f.connection.setAutoCommit(false);
			// Never commit permanent INSERT ONLY test rows: populated tables cannot be
			// dropped.
			for (int scenario = 0; scenario < 3; scenario++) {
				f.execute("INSERT INTO " + f.name("ATTRIBUTES_TX") + "(ID,V,W) VALUES(1,'first',NULL)");
				f.execute("UPDATE " + f.name("ATTRIBUTES_TX") + " SET V='next',W='once' WHERE ID=1");
				String rejected = scenario == 0 ? "UPDATE " + f.name("ATTRIBUTES_TX") + " SET W='again' WHERE ID=1"
						: scenario == 1 ? "UPDATE " + f.name("ATTRIBUTES_TX") + " SET ID=2 WHERE ID=1"
								: "DELETE FROM " + f.name("ATTRIBUTES_TX");
				assertThrows(SQLException.class, () -> f.execute(rejected));
				f.connection.rollback();
				assertEquals(0, f.scalar("SELECT COUNT(*) FROM " + f.name("ATTRIBUTES_TX")));
			}
			f.connection.rollback();
			var fixed = f.table("RESERVED");
			fixed.getSpecifics().put("hirdb.FIX_TABLE", "F");
			var reserve = new Column("R").setDataType(DataType.CHAR).setLength(20).setNotNull(true);
			reserve.getSpecifics().put("hirdb.RESERVED_COLUMN", "R");
			fixed.getColumns().add(reserve);
			f.create(f.sql(fixed, SqlType.CREATE), f.sql(fixed, SqlType.DROP));
			reader.setObjectName(fixed.getName());
			var fixedLoaded = reader.getAllFull(f.connection).getFirst();
			assertEquals("R", fixedLoaded.getColumns().get("R").getSpecifics().get("hirdb.RESERVED_COLUMN"));
			f.connection.rollback();
			f.execute(f.sql(fixed, SqlType.DROP));
			f.execute(f.sql(fixedLoaded, SqlType.CREATE));
		}
	}

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
	void remainingUpdateAttributeAlterIsExecutable() throws Exception {
		try (var f = new Fixture()) {
			var t = f.table("UPDATE_ATTR");
			t.getColumns().add(new Column("V").setDataType(DataType.VARCHAR).setLength(20));
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			var target = t.clone();
			target.getColumns().get("V").getSpecifics().put("hirdb.UPDATABLE", "N");
			var factory = f.dialect.createSqlFactoryRegistry().getSqlFactory(t, SqlType.ALTER);
			var operations = factory.createDiffSql(t.diff(target));
			assertFalse(operations.isEmpty());
			for (var operation : operations)
				f.execute(operation.getSqlText());
			assertEquals(1, f.scalar("SELECT COUNT(*) FROM MASTER.SQL_COLUMNS WHERE TABLE_SCHEMA='" + f.schema
					+ "' AND TABLE_NAME='" + t.getName() + "' AND COLUMN_NAME='V' AND UPDATABLE='N'"));
		}
	}

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
	void remainingRebuildPreservesValuesAndChangesClusterOrder() throws Exception {
		try (var f = new Fixture()) {
			var t = f.table("REBUILD");
			t.getColumns().add(new Column("V").setDataType(DataType.VARCHAR).setLength(20));
			var cluster = new Index("CLUSTER").setIndexType(IndexType.Clustered);
			cluster.getColumns().add("ID");
			t.getIndexes().add(cluster);
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			f.execute("INSERT INTO " + f.name("REBUILD") + " VALUES(1,'first')");
			f.execute("INSERT INTO " + f.name("REBUILD") + " VALUES(2,'second')");
			f.connection.commit();
			var target = t.clone();
			target.getColumns().get("ID").setDataType(DataType.VARCHAR).setLength(10);
			target.getColumns().get("V").setLength(40);
			target.getIndexes().getFirst().getColumns().clear();
			target.getIndexes().getFirst().getColumns().add(new ReferenceColumn("V").setOrder(Order.Desc));
			var plan = f.dialect.planTableRebuild(t, target, "SQLAPP_HIRDB_REBUILD_STAGE", "SQLAPP_HIRDB_REBUILD_BACK",
					Map.of("ID", "CAST(ID AS VARCHAR(10))", "V", "CAST(V AS VARCHAR(40))"));
			String stageDrop = "DROP TABLE " + f.name("REBUILD_STAGE");
			for (var ddl : plan.prepareSql())
				f.execute(ddl);
			f.cleanup.push(stageDrop);
			f.execute(plan.copySql());
			assertEquals(2, f.scalar(plan.verificationSql().getFirst()));
			assertEquals(2, f.scalar(plan.verificationSql().getLast()));
			f.connection.commit();
			for (String ddl : plan.cutoverSql())
				f.execute(ddl);
			f.cleanup.remove(stageDrop);
			f.cleanup.push("DROP TABLE " + f.name("REBUILD_BACK"));
			assertEquals(2, f.scalar("SELECT COUNT(*) FROM " + f.name("REBUILD")));
			assertEquals(2, f.scalar("SELECT COUNT(*) FROM " + plan.backupTable()));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(t.getName());
			var actual = reader.getAllFull(f.connection).getFirst();
			assertEquals(DataType.VARCHAR, actual.getColumns().get("ID").getDataType());
			assertEquals(40, actual.getColumns().get("V").getLength());
			var key = actual.getIndexes().getFirst();
			assertEquals("V", key.getColumns().getFirst().getName());
			assertEquals(Order.Desc, key.getColumns().getFirst().getOrder());
			try (var st = f.connection.createStatement();
					var rs = st.executeQuery("SELECT ID,V FROM " + f.name("REBUILD") + " ORDER BY ID")) {
				assertTrue(rs.next());
				assertEquals("first", rs.getString(2));
				assertTrue(rs.next());
				assertEquals("second", rs.getString(2));
				assertFalse(rs.next());
			}
		}
	}

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
	void remainingPublicViewRecreatesAndSupportsExplicitGrants() throws Exception {
		try (var f = new Fixture()) {
			var t = f.table("PUBLIC_BASE");
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			f.execute("INSERT INTO " + f.name("PUBLIC_BASE") + " VALUES(7)");
			f.connection.commit();
			var view = new View("SQLAPP_HIRDB_PUBLIC_V").setSchemaName("PUBLIC")
					.setStatement("SELECT ID FROM " + f.name("PUBLIC_BASE"));
			f.create(f.sql(view, SqlType.CREATE), f.sql(view, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getViewReader();
			reader.setSchemaName("PUBLIC");
			reader.setObjectName(view.getName());
			var actual = reader.getAllFull(f.connection).getFirst();
			f.execute(f.sql(view, SqlType.DROP));
			f.execute(f.sql(actual, SqlType.CREATE));
			var user = new User("SQLAPPHIRDBPUBLIC").setPassword("SQLAPP" + java.util.UUID.randomUUID().toString()
					.replace("-", "").substring(0, 12).toUpperCase(java.util.Locale.ROOT));
			f.create(f.sql(user, SqlType.CREATE), f.sql(user, SqlType.DROP));
			var right = f.dialect.createTablePrivilege("PUBLIC", view.getName(), user.getName(), "SELECT");
			f.execute(f.sql(right, SqlType.GRANT));
			try (var c = DriverManager.getConnection(required("HIRDB_JDBC_URL"), user.getName(), user.getPassword());
					var st = c.createStatement();
					var rs = st.executeQuery("SELECT ID FROM PUBLIC." + view.getName())) {
				assertTrue(rs.next());
				assertEquals(7, rs.getInt(1));
			}
			f.execute(f.sql(right, SqlType.REVOKE));
			try (var c = DriverManager.getConnection(required("HIRDB_JDBC_URL"), user.getName(), user.getPassword());
					var st = c.createStatement()) {
				assertThrows(SQLException.class, () -> st.executeQuery("SELECT ID FROM PUBLIC." + view.getName()));
			}
		}
	}

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
	void remainingJapaneseIdentifiersRemarksAndByteBoundariesRecreate() throws Exception {
		try (var f = new Fixture()) {
			var t = f.table("検証表");
			t.getColumns().add(new Column("列 一").setDataType(DataType.VARCHAR).setLength(10));
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			t.setRemarks("備考: 日本語 & O'Reilly");
			f.execute(f.sql(t, SqlType.SET_COMMENT));
			String tableName = f.dialect.createSqlBuilder().name(t, true).toString();
			try (var st = f.connection.prepareStatement("INSERT INTO " + tableName + " VALUES(?,?)")) {
				st.setInt(1, 1);
				st.setString(2, "日本語日本");
				assertEquals(1, st.executeUpdate());
				f.connection.commit();
				st.setInt(1, 2);
				st.setString(2, "日本語日本語");
				assertThrows(SQLException.class, st::executeUpdate);
				f.connection.rollback();
			}
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(t.getName());
			var actual = reader.getAllFull(f.connection).getFirst();
			assertEquals(t.getName(), actual.getName());
			assertEquals(t.getRemarks(), actual.getRemarks());
			assertEquals("列 一", actual.getColumns().get(1).getName());
			try (var st = f.connection.createStatement();
					var rs = st.executeQuery(
							"SELECT " + f.dialect.createSqlBuilder().name("列 一") + " FROM " + tableName)) {
				assertTrue(rs.next());
				assertEquals("日本語日本", rs.getString(1));
				assertFalse(rs.next());
			}
			f.connection.rollback();
			var view = new View("SQLAPP_HIRDB_検証_V").setSchemaName(f.schema)
					.setStatement("SELECT " + f.dialect.createSqlBuilder().name("列 一") + " AS "
							+ f.dialect.createSqlBuilder().name("値") + " FROM " + tableName);
			f.create(f.sql(view, SqlType.CREATE), f.sql(view, SqlType.DROP));
			var vr = f.dialect.getCatalogReader().getSchemaReader().getViewReader();
			vr.setSchemaName(f.schema);
			vr.setObjectName(view.getName());
			var read = vr.getAllFull(f.connection).getFirst();
			assertEquals("値", read.getColumns().getFirst().getName());
			assertTrue(read.getDefinition().getFirst().contains("列 一"));
			f.connection.rollback();
			f.execute(f.sql(view, SqlType.DROP));
			f.execute(f.sql(read, SqlType.CREATE));

		}
	}

	@Test
	void remainingUdtCopyPreservesNestedNullsLobsAndRollsBackDuplicates() throws Exception {
		try (var f = new Fixture();
				var targetConnection = DriverManager.getConnection(required("HIRDB_JDBC_URL"), required("HIRDB_USER"),
						required("HIRDB_PASSWORD"))) {
			var inner = new Type("SQLAPP_HIRDB_COPY_IN").setSchemaName(f.schema);
			inner.getSpecifics().put("hirdb.CONSTRUCTOR_VISIBILITY", "PUBLIC");
			for (var a : List.of(new TypeColumn("X").setDataType(DataType.INT),
					new TypeColumn("B").setDataType(DataType.BLOB).setLength(65536))) {
				a.getSpecifics().put("hirdb.ENCAPSULATION_LEVEL", "PUBLIC");
				inner.getColumns().add(a);
			}
			var outer = new Type("SQLAPP_HIRDB_COPY_OUT").setSchemaName(f.schema);
			outer.getSpecifics().put("hirdb.CONSTRUCTOR_VISIBILITY", "PUBLIC");
			var nested = new TypeColumn("A").setDataType(DataType.OTHER);
			nested.getSpecifics().putAll(Map.of("hirdb.UDT_OWNER", f.schema, "hirdb.UDT_NAME", inner.getName(),
					"hirdb.ENCAPSULATION_LEVEL", "PUBLIC"));
			outer.getColumns().add(nested);
			f.create(f.sql(inner, SqlType.CREATE), f.sql(inner, SqlType.DROP));
			f.create(f.sql(outer, SqlType.CREATE), f.sql(outer, SqlType.DROP));
			var source = f.table("UDT_COPY_SOURCE");
			var udt = new Column("V").setDataType(DataType.OTHER);
			udt.getSpecifics().putAll(Map.of("hirdb.UDT_OWNER", f.schema, "hirdb.UDT_NAME", outer.getName(),
					"hirdb.LOB_ATTRIBUTE.A..B", "RLOB1"));
			source.getColumns().add(udt);
			var pk = new UniqueConstraint("PK").setPrimaryKey(true);
			pk.getColumns().add("ID");
			source.getConstraints().add(pk);
			var target = source.clone().setName("SQLAPP_HIRDB_UDT_COPY_TARGET");
			target.getColumns().get("V").getSpecifics().put("hirdb.LOB_ATTRIBUTE.A..B", "SQLAPP_HIRDB_LOB2");
			f.create(f.sql(source, SqlType.CREATE), f.sql(source, SqlType.DROP));
			f.create(f.sql(target, SqlType.CREATE), f.sql(target, SqlType.DROP));
			f.execute("INSERT INTO " + f.name("UDT_COPY_SOURCE") + " VALUES(1,NULL)");
			for (int id = 2; id <= 4; id++)
				f.execute("INSERT INTO " + f.name("UDT_COPY_SOURCE") + " VALUES(" + id + "," + f.name("COPY_OUT")
						+ "())");
			for (int id = 3; id <= 4; id++)
				f.execute(
						"UPDATE " + f.name("UDT_COPY_SOURCE") + " SET V..A=" + f.name("COPY_IN") + "() WHERE ID=" + id);
			byte[] bytes = new byte[40000];
			for (int n = 0; n < bytes.length; n++)
				bytes[n] = (byte) n;
			try (var st = f.connection
					.prepareStatement("UPDATE " + f.name("UDT_COPY_SOURCE") + " SET V..A..X=?,V..A..B=? WHERE ID=4")) {
				st.setInt(1, 7);
				st.setBytes(2, bytes);
				assertEquals(1, st.executeUpdate());
			}
			f.connection.commit();
			targetConnection.setAutoCommit(true);
			var result = f.dialect.copyUdtRows(f.connection, targetConnection, source, target, List.of(inner, outer));
			assertEquals(4, result.copiedRows());
			assertTrue(targetConnection.getAutoCommit());
			try (var st = targetConnection.createStatement();
					var rs = st.executeQuery(
							"SELECT ID,CASE WHEN V IS NULL THEN 1 ELSE 0 END,CASE WHEN V..A IS NULL THEN 1 ELSE 0 END,V..A..X,V..A..B FROM "
									+ f.name("UDT_COPY_TARGET") + " ORDER BY ID")) {
				for (int id = 1; id <= 4; id++) {
					assertTrue(rs.next());
					assertEquals(id, rs.getInt(1));
					assertEquals(id == 1 ? 1 : 0, rs.getInt(2));
					assertEquals(id <= 2 ? 1 : 0, rs.getInt(3));
					if (id == 4) {
						assertEquals(7, rs.getInt(4));
						assertArrayEquals(bytes, rs.getBytes(5));
					} else {
						assertNull(rs.getObject(4));
						assertNull(rs.getBytes(5));
					}
				}
				assertFalse(rs.next());
			}
			try (var st = targetConnection.createStatement()) {
				st.executeUpdate("DELETE FROM " + f.name("UDT_COPY_TARGET") + " WHERE ID<>4");
			}
			assertThrows(SQLException.class,
					() -> f.dialect.copyUdtRows(f.connection, targetConnection, source, target, List.of(inner, outer)));
			assertTrue(targetConnection.getAutoCommit());
			assertEquals(1, f.scalar("SELECT COUNT(*) FROM " + f.name("UDT_COPY_TARGET")));
			f.connection.commit();
			var hidden = inner.clone();
			hidden.getColumns().get("X").getSpecifics().put("hirdb.ENCAPSULATION_LEVEL", "PRIVATE");
			assertThrows(UnsupportedOperationException.class, () -> f.dialect.copyUdtRows(f.connection,
					targetConnection, source, target, List.of(hidden, outer)));
			assertTrue(targetConnection.getAutoCommit());
		}
	}

	@Test
	void remainingSpecialTableOptionsRecreateWithoutPermanentTestData() throws Exception {
		try (var f = new Fixture()) {
			for (String periodType : List.of("I", "D")) {
				var t = f.table("RETENTION_" + periodType);
				var date = new Column("D").setDataType(DataType.DATE).setNotNull(true);
				date.getSpecifics().putAll(Map.of("hirdb.DEFAULT_COLUMN", "Y", "hirdb.SYSTEM_GENERATED", "Y"));
				t.getColumns().add(date);
				t.getSpecifics()
						.putAll(Map.of("hirdb.INSERT_ONLY", "Y", "hirdb.DELETE_PROHIBIT_TERM_TYPE", periodType,
								"hirdb.DELETE_PROHIBIT_TERM", periodType.equals("I") ? "00010000." : "1",
								"hirdb.SYSGEN_COLUMN_NAME", "D"));
				f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
				var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
				reader.setSchemaName(f.schema);
				reader.setObjectName(t.getName());
				var read = reader.getAllFull(f.connection).getFirst();
				assertEquals(periodType, read.getSpecifics().get("hirdb.DELETE_PROHIBIT_TERM_TYPE"));
				f.execute(f.sql(t, SqlType.DROP));
				f.execute(f.sql(read, SqlType.CREATE));
			}
			var t = f.table("WITHOUT_ROLLBACK");
			t.getSpecifics().putAll(Map.of("hirdb.FIX_TABLE", "F", "hirdb.WITHOUT_ROLLBACK", "Y"));
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(t.getName());
			var actual = reader.getAllFull(f.connection).getFirst();
			assertEquals("Y", actual.getSpecifics().get("hirdb.WITHOUT_ROLLBACK"));
			f.execute(f.sql(t, SqlType.DROP));
			f.execute(f.sql(actual, SqlType.CREATE));
			f.execute("INSERT INTO " + f.name("WITHOUT_ROLLBACK") + " VALUES(1)");
			f.connection.commit();
			f.execute("UPDATE " + f.name("WITHOUT_ROLLBACK") + " SET ID=2");
			f.connection.rollback();
			assertEquals(2, f.scalar("SELECT ID FROM " + f.name("WITHOUT_ROLLBACK")));
			f.connection.rollback();
		}
	}

	@Test
	void remainingArrayRoutineParameterIsRejectedByNativeGrammar() throws Exception {
		try (var f = new Fixture()) {
			assertThrows(SQLException.class,
					() -> f.create(
							"CREATE FUNCTION " + f.name("ARRAY_ROUTINE")
									+ "(A INTEGER ARRAY[3]) RETURNS INTEGER LANGUAGE SQL BEGIN RETURN 1; END",
							"DROP FUNCTION " + f.name("ARRAY_ROUTINE") + "(INTEGER ARRAY[3])"));
			assertEquals(0, f.scalar("SELECT COUNT(*) FROM MASTER.SQL_ROUTINES WHERE ROUTINE_SCHEMA='" + f.schema
					+ "' AND ROUTINE_NAME='SQLAPP_HIRDB_ARRAY_ROUTINE'"));
		}
	}

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
	void remainingRebuildConversionFailureKeepsOriginal() throws Exception {
		try (var f = new Fixture()) {
			var t = f.table("REBUILD_FAIL");
			t.getColumns().add(new Column("V").setDataType(DataType.VARCHAR).setLength(20));
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			f.execute("INSERT INTO " + f.name("REBUILD_FAIL") + " VALUES(1,'not-an-integer')");
			f.connection.commit();
			var target = t.clone();
			target.getColumns().get("V").setDataType(DataType.INT).setLength((Long) null);
			var plan = f.dialect.planTableRebuild(t, target, "SQLAPP_HIRDB_FAIL_STAGE", "SQLAPP_HIRDB_FAIL_BACK",
					Map.of("V", "CAST(V AS INTEGER)"));
			for (String ddl : plan.prepareSql())
				f.execute(ddl);
			f.cleanup.push("DROP TABLE " + f.name("FAIL_STAGE"));
			f.connection.setAutoCommit(false);
			assertThrows(SQLException.class, () -> f.execute(plan.copySql()));
			f.connection.rollback();
			assertEquals(1, f.scalar(plan.verificationSql().getFirst()));
			assertEquals(0, f.scalar(plan.verificationSql().getLast()));
			f.connection.rollback();
		}
	}

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
	void explicitBtreeWithNullExclusionRecreatesFromMetadata() throws Exception {
		try (var f = new Fixture()) {
			var t = f.table("BTREE_EXPLICIT");
			t.getColumns().add(new Column("V").setDataType(DataType.INT));
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			var ix = new Index("SQLAPP_HIRDB_BTREE_EXPLICIT_IX").setIndexType(IndexType.BTree);
			ix.getColumns().add("V");
			ix.getSpecifics()
					.putAll(Map.of("hirdb.EXCEPT_VALUES", "Y", "hirdb.N_EXCEPT_VALUES", "1", "hirdb.FREE_AREA", "10"));
			t.getIndexes().add(ix);
			f.execute(f.sql(ix, SqlType.CREATE));
			f.execute("INSERT INTO " + f.name("BTREE_EXPLICIT") + " VALUES(1,NULL)");
			f.execute("INSERT INTO " + f.name("BTREE_EXPLICIT") + " VALUES(2,7)");
			f.connection.commit();
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(t.getName());
			var actual = reader.getAllFull(f.connection).getFirst().getIndexes().getFirst();
			assertEquals("Y", actual.getSpecifics().get("hirdb.EXCEPT_VALUES"));
			String ddl = f.sql(actual, SqlType.CREATE);
			f.execute(f.sql(actual, SqlType.DROP));
			f.execute(ddl);
			assertEquals(2, f.scalar("SELECT COUNT(*) FROM " + f.name("BTREE_EXPLICIT")));
		}
	}

	@Test
	void partialXmlIndexesRecreateFromBulkMetadata() throws Exception {
		try (var f = new Fixture()) {
			var t = f.table("PARTIAL_XML");
			t.getColumns().add(new Column("DOC").setDataType(DataType.SQLXML));
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			for (int n = 0; n < 3; n++) {
				var ix = new Index("SQLAPP_HIRDB_PARTIAL_" + n).setIndexType(IndexType.Xml).setUnique(n == 0);
				ix.getColumns().add(new ReferenceColumn("DOC").setOrder(n == 2 ? Order.Desc : Order.Asc));
				ix.getSpecifics()
						.putAll(Map.of("hirdb.PARTIAL_PATH", n == 0 ? "/r/@id" : n == 1 ? "/r/amount" : "/r/name",
								"hirdb.PARTIAL_TYPE", n == 0 ? "INTEGER" : n == 1 ? "DECIMAL(10,2)" : "VARCHAR(40)"));
				if (n == 1)
					ix.getSpecifics().put("hirdb.PARTIAL_UNIQUE_TAG", "Y");
				t.getIndexes().add(ix);
				f.execute(f.sql(ix, SqlType.CREATE));
			}
			f.execute("INSERT INTO " + f.name("PARTIAL_XML")
					+ " VALUES(1,XMLPARSE(DOCUMENT '<?xml version=\"1.0\" encoding=\"Shift_JIS\"?><r id=\"1\"><amount>12.34</amount><name>first</name></r>' PRESERVE WHITESPACE))");
			f.connection.commit();
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(t.getName());
			var read = reader.getAllFull(f.connection).getFirst();
			assertEquals(3, read.getIndexes().size());
			for (var ix : read.getIndexes()) {
				assertEquals(IndexType.Xml, ix.getIndexType());
				assertNotNull(ix.getSpecifics().get("hirdb.PARTIAL_PATH"));
				assertEquals(t.getIndexes().get(ix.getName()).getColumns().getFirst().getOrder(),
						ix.getColumns().getFirst().getOrder());
				String ddl = f.sql(ix, SqlType.CREATE);
				assertTrue(ddl.contains(" KEY "), ddl);
				f.execute(f.sql(ix, SqlType.DROP));
				f.execute(ddl);
			}
			assertThrows(SQLException.class, () -> f.execute("INSERT INTO " + f.name("PARTIAL_XML")
					+ " VALUES(2,XMLPARSE(DOCUMENT '<?xml version=\"1.0\" encoding=\"Shift_JIS\"?><r id=\"1\"/>' PRESERVE WHITESPACE))"));
			f.connection.rollback();
			assertEquals(1, f.scalar("SELECT COUNT(*) FROM " + f.name("PARTIAL_XML")));
		}
	}

	@Test
	void nativeExpandedScalarAndArrayTypesPreserveValues() throws Exception {
		String home = nativeHome();
		try (var f = new Fixture()) {
			var t = f.table("TYPE_LOAD");
			for (var col : List.of(new Column("D").setDataType(DataType.DATE),
					new Column("TM").setDataType(DataType.TIME),
					new Column("TS").setDataType(DataType.TIMESTAMP).setLength(6),
					new Column("F").setDataType(DataType.REAL), new Column("DB").setDataType(DataType.DOUBLE),
					new Column("N").setDataType(DataType.NVARCHAR).setLength(10),
					new Column("B").setDataType(DataType.VARBINARY).setLength(256),
					new Column("IY").setDataType(DataType.INTERVAL_YEAR_TO_DAY),
					new Column("IH").setDataType(DataType.INTERVAL_HOUR_TO_SECOND),
					new Column("DA").setDataType(DataType.DATE).setArrayDimension(1).setArrayDimensionLowerBound(1)
							.setArrayDimensionUpperBound(4)))
				t.getColumns().add(col);
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			byte[] bytes = new byte[256];
			for (int n = 0; n < 256; n++)
				bytes[n] = (byte) n;
			var values = new java.util.LinkedHashMap<String, Object>();
			values.put("ID", 1);
			values.put("D", java.time.LocalDate.of(2024, 2, 29));
			values.put("TM", java.time.LocalTime.of(23, 59, 59));
			values.put("TS", java.time.LocalDateTime.of(2024, 2, 29, 12, 34, 56, 123456000));
			values.put("F", 1.25f);
			values.put("DB", 1.25e100);
			values.put("N", "日本語");
			values.put("B", bytes);
			values.put("IY", "P1Y2M3D");
			values.put("IH", "PT-12H-34M-56S");
			values.put("DA",
					new Object[] { java.time.LocalDate.of(2024, 2, 29), null, java.time.LocalDate.of(2000, 1, 1) });
			var nil = new java.util.LinkedHashMap<String, Object>();
			for (var col : t.getColumns())
				nil.put(col.getName(), null);
			nil.put("ID", 2);
			var plan = f.dialect.prepareNativeLoad(t, List.of(values, nil),
					java.nio.file.Path.of(required("HIRDB_NATIVE_WORK_DIR"))
							.resolve("types-" + java.util.UUID.randomUUID()),
					java.nio.charset.Charset.forName(required("HIRDB_XML_ENCODING")));
			var result = plan.execute(java.nio.file.Path.of(home, "BIN", "pdload.exe"), nativeEnvironment(f, home),
					java.time.Duration.ofSeconds(90));
			assertTrue(result.completed(), "Inspect " + result.log());
			try (var st = f.connection.createStatement();
					var rs = st.executeQuery(
							"SELECT D,TM,TS,F,DB,N,B,CAST(IY AS DECIMAL(8,0)),CAST(IH AS DECIMAL(6,0)),DA FROM "
									+ f.name("TYPE_LOAD") + " ORDER BY ID")) {
				assertTrue(rs.next());
				assertEquals("2024-02-29", rs.getDate(1).toString());
				assertEquals("23:59:59", rs.getTime(2).toString());
				assertEquals(java.sql.Timestamp.valueOf("2024-02-29 12:34:56.123456"), rs.getTimestamp(3));
				assertEquals(1.25f, rs.getFloat(4));
				assertEquals(1.25e100, rs.getDouble(5));
				assertEquals("日本語", rs.getString(6));
				assertArrayEquals(bytes, rs.getBytes(7));
				assertEquals(new java.math.BigDecimal("10203"), rs.getBigDecimal(8));
				assertEquals(new java.math.BigDecimal("-123456"), rs.getBigDecimal(9));
				var array = rs.getArray(10);
				assertArrayEquals(
						new Object[] { java.sql.Date.valueOf("2024-02-29"), null, java.sql.Date.valueOf("2000-01-01") },
						(Object[]) array.getArray());
				try {
					array.free();
				} catch (SQLFeatureNotSupportedException unsupported) {
					// The installed driver materializes arrays and does not implement free().
				}
				assertTrue(rs.next());
				for (int n = 1; n <= 10; n++) {
					assertNull(rs.getObject(n));
				}
				assertFalse(rs.next());
			}
		}
	}

	@Test
	void nativeFloatingBoundariesPreserveFiniteValues() throws Exception {
		String home = nativeHome();
		try (var f = new Fixture()) {
			var t = f.table("FLOAT_LOAD");
			t.getColumns().add(new Column("F").setDataType(DataType.REAL));
			t.getColumns().add(new Column("D").setDataType(DataType.DOUBLE));
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			float[] small = { 0f, Float.MIN_NORMAL, Float.MAX_VALUE, -Float.MAX_VALUE };
			double[] large = { 0d, Double.MIN_NORMAL, Double.MAX_VALUE, -Double.MAX_VALUE };
			var rows = new java.util.ArrayList<Map<String, ?>>();
			for (int n = 0; n < small.length; n++)
				rows.add(Map.of("ID", n, "F", small[n], "D", large[n]));
			var plan = f.dialect.prepareNativeLoad(t, rows,
					java.nio.file.Path.of(required("HIRDB_NATIVE_WORK_DIR"))
							.resolve("float-" + java.util.UUID.randomUUID()),
					java.nio.charset.Charset.forName(required("HIRDB_XML_ENCODING")));
			var result = plan.execute(java.nio.file.Path.of(home, "BIN", "pdload.exe"), nativeEnvironment(f, home),
					java.time.Duration.ofSeconds(90));
			assertTrue(result.completed(), "Inspect " + result.log());
			try (var st = f.connection.createStatement();
					var rs = st.executeQuery("SELECT F,D FROM " + f.name("FLOAT_LOAD") + " ORDER BY ID")) {
				for (int n = 0; n < small.length; n++) {
					assertTrue(rs.next());
					assertEquals(small[n], rs.getFloat(1));
					assertEquals(large[n], rs.getDouble(2));
				}
				assertFalse(rs.next());
			}
		}
	}

	@Test
	void nativeExpandedArraysPreserveValuesAndNullElements() throws Exception {
		String home = nativeHome();
		try (var f = new Fixture()) {
			var t = f.table("ARRAY_TYPES_LOAD");
			for (var col : List.of(new Column("D").setDataType(DataType.DATE),
					new Column("TM").setDataType(DataType.TIME),
					new Column("TS").setDataType(DataType.TIMESTAMP).setLength(6),
					new Column("F").setDataType(DataType.REAL), new Column("DB").setDataType(DataType.DOUBLE),
					new Column("N").setDataType(DataType.NVARCHAR).setLength(10),
					new Column("NC").setDataType(DataType.NCHAR).setLength(2),
					new Column("IY").setDataType(DataType.INTERVAL_YEAR_TO_DAY),
					new Column("IH").setDataType(DataType.INTERVAL_HOUR_TO_SECOND))) {
				col.setArrayDimension(1).setArrayDimensionLowerBound(1).setArrayDimensionUpperBound(4);
				t.getColumns().add(col);
			}
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			var input = Map.<String, Object>of("D", java.time.LocalDate.of(2024, 2, 29), "TM",
					java.time.LocalTime.of(23, 59, 59), "TS",
					java.time.LocalDateTime.of(2024, 2, 29, 12, 34, 56, 123456000), "F", 1.25f, "DB", 1.25e100, "N",
					"日本語", "NC", "日本", "IY", "P-1Y-2M-3D", "IH", "PT12H34M56S");
			var row = new java.util.LinkedHashMap<String, Object>();
			row.put("ID", 1);
			input.forEach((name, value) -> row.put(name, new Object[] { value, null, value }));
			var plan = f.dialect.prepareNativeLoad(t, List.of(row),
					java.nio.file.Path.of(required("HIRDB_NATIVE_WORK_DIR"))
							.resolve("array-types-" + java.util.UUID.randomUUID()),
					java.nio.charset.Charset.forName(required("HIRDB_XML_ENCODING")));
			var result = plan.execute(java.nio.file.Path.of(home, "BIN", "pdload.exe"), nativeEnvironment(f, home),
					java.time.Duration.ofSeconds(90));
			assertTrue(result.completed(), "Inspect " + result.log());
			String projection = "D[%d],TM[%d],TS[%d],F[%d],DB[%d],N[%d],NC[%d],CAST(IY[%d] AS DECIMAL(8,0)),CAST(IH[%d] AS DECIMAL(6,0))";
			for (int element = 1; element <= 3; element++) {
				String fields = projection.formatted(element, element, element, element, element, element, element,
						element, element);
				try (var st = f.connection.createStatement();
						var rs = st.executeQuery("SELECT " + fields + " FROM " + f.name("ARRAY_TYPES_LOAD"))) {
					assertTrue(rs.next());
					if (element == 2) {
						for (int n = 1; n <= 9; n++)
							assertNull(rs.getObject(n));
					} else {
						assertEquals("2024-02-29", rs.getDate(1).toString());
						assertEquals("23:59:59", rs.getTime(2).toString());
						assertEquals(java.sql.Timestamp.valueOf("2024-02-29 12:34:56.123456"), rs.getTimestamp(3));
						assertEquals(1.25f, rs.getFloat(4));
						assertEquals(1.25e100, rs.getDouble(5));
						assertEquals("日本語", rs.getString(6));
						assertEquals("日本", rs.getString(7));
						assertEquals(new java.math.BigDecimal("-10203"), rs.getBigDecimal(8));
						assertEquals(new java.math.BigDecimal("123456"), rs.getBigDecimal(9));
					}
					assertFalse(rs.next());
				}
			}
		}
	}

	@Test
	void nativeStreamingBlobAndXmlPreserveBytesAndRollback() throws Exception {
		String home = nativeHome();
		try (var f = new Fixture()) {
			var t = f.table("STREAM_LOAD");
			var blob = new Column("B").setDataType(DataType.BLOB).setLength(1048576);
			blob.getSpecifics().put("hirdb.LOB_RDAREA", "RLOB1");
			t.getColumns().add(blob);
			t.getColumns().add(new Column("DOC").setDataType(DataType.SQLXML));
			var pk = new UniqueConstraint("PK").setPrimaryKey(true);
			pk.getColumns().add("ID");
			t.getConstraints().add(pk);
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			byte[] bytes = new byte[524288];
			for (int n = 0; n < bytes.length; n++)
				bytes[n] = (byte) n;
			String xml = "<r>" + "abc".repeat(120000) + "</r>";
			var directory = java.nio.file.Path.of(required("HIRDB_NATIVE_WORK_DIR"))
					.resolve("stream-" + java.util.UUID.randomUUID());
			java.nio.file.Files.createDirectory(directory);
			var blobPath = directory.resolve("source.bin");
			java.nio.file.Files.write(blobPath, bytes);
			var xmlPath = directory.resolve("source.xml");
			java.nio.file.Files.writeString(xmlPath,
					HiRDBXmlJdbcTypeHandler.withEncoding(xml,
							java.nio.charset.Charset.forName(required("HIRDB_XML_ENCODING"))),
					java.nio.charset.Charset.forName(required("HIRDB_XML_ENCODING")));
			var rows = List.of(
					Map.<String, Object>of("ID", 1, "B", new java.io.ByteArrayInputStream(bytes), "DOC",
							new java.io.StringReader(xml)),
					Map.<String, Object>of("ID", 2, "B", blobPath, "DOC", xmlPath));
			var plan = f.dialect.prepareNativeLoad(t, rows, directory.resolve("load"),
					java.nio.charset.Charset.forName(required("HIRDB_XML_ENCODING")));
			var result = plan.execute(java.nio.file.Path.of(home, "BIN", "pdload.exe"), nativeEnvironment(f, home),
					java.time.Duration.ofSeconds(90));
			assertTrue(result.completed(), "Inspect " + result.log());
			try (var st = f.connection.createStatement();
					var rs = st
							.executeQuery("SELECT B,XMLSERIALIZE(DOC AS BINARY(1000000) INCLUDING XMLDECLARATION) FROM "
									+ f.name("STREAM_LOAD") + " ORDER BY ID")) {
				for (int n = 0; n < 2; n++) {
					assertTrue(rs.next());
					assertArrayEquals(bytes, rs.getBytes(1));
					String actual = new String(rs.getBytes(2),
							java.nio.charset.Charset.forName(required("HIRDB_XML_ENCODING")));
					assertTrue(actual.endsWith(xml), actual.substring(0, Math.min(100, actual.length())));
				}
				assertFalse(rs.next());
			}
			f.connection.commit();
			var bad = f.dialect.prepareNativeLoad(t,
					List.of(Map.<String, Object>of("ID", 3, "B", blobPath, "DOC", new java.io.StringReader("<r/>")),
							Map.<String, Object>of("ID", 1, "B", blobPath, "DOC", new java.io.StringReader("<r/>"))),
					directory.resolve("bad"), java.nio.charset.Charset.forName(required("HIRDB_XML_ENCODING")));
			var rejected = bad.execute(java.nio.file.Path.of(home, "BIN", "pdload.exe"), nativeEnvironment(f, home),
					java.time.Duration.ofSeconds(90));
			assertEquals(8, rejected.exitCode());
			assertFalse(rejected.timedOut());
			assertEquals(2, f.scalar("SELECT COUNT(*) FROM " + f.name("STREAM_LOAD")));
			assertEquals(0, f.scalar("SELECT COUNT(*) FROM " + f.name("STREAM_LOAD") + " WHERE ID=3"));
		}
	}

	@Test
	void nativeXmlLoadPreservesContentNullsAndRollsBackRejectedBatch() throws Exception {
		String home = nativeHome();
		Assumptions.assumeTrue("true".equals(System.getenv("HIRDB_PLUGIN_NATIVE")));
		try (var f = new Fixture()) {
			var t = f.table("NATIVE_XML");
			var doc = new Column("DOC").setDataType(DataType.SQLXML);
			t.getColumns().add(doc);
			var key = new UniqueConstraint("PK").setPrimaryKey(true);
			key.getColumns().add("ID");
			t.getConstraints().add(key);
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			var ix = new Index("SQLAPP_HIRDB_NATIVE_XML_IX").setIndexType(IndexType.Other)
					.setTableSpaceName(required("HIRDB_XML_INDEX_RDAREA"));
			ix.getColumns().add("DOC");
			ix.getSpecifics().putAll(Map.of("hirdb.INDEX_TYPE_OWNER", "MASTER", "hirdb.INDEX_TYPE_NAME", "IXXML"));
			t.getIndexes().add(ix);
			f.execute(f.sql(ix, SqlType.CREATE));
			String content = "日本語 &amp; O'Reilly\n".repeat(8000);
			Object[] documents = { "<r>" + content + "</r>", null,
					"<?xml version='1.0' encoding='Shift_JIS'?><r>別の符号化</r>"
							.getBytes(java.nio.charset.Charset.forName("Shift_JIS")),
					"<r/>" };
			for (int n = 0; n < documents.length; n++) {
				var row = t.getRows().newElement();
				row.put("ID", n + 1);
				row.put("DOC", documents[n]);
				t.getRows().add(row);
			}
			var plan = f.dialect.prepareNativeLoad(t, java.nio.file.Path.of(required("HIRDB_NATIVE_WORK_DIR"))
					.resolve("xml-load-" + java.util.UUID.randomUUID()), java.nio.charset.Charset.forName("Shift_JIS"));
			var result = plan.execute(java.nio.file.Path.of(home, "BIN", "pdload.exe"), nativeEnvironment(f, home),
					java.time.Duration.ofSeconds(60));
			assertTrue(result.completed(), "Inspect " + result.log());
			assertEquals(4, f.scalar("SELECT COUNT(*) FROM " + f.name("NATIVE_XML")));
			var d = f.dialect.withOptions(Map.of(HiRDB.XML_JDBC_CHARSET_OPTION, required("HIRDB_XML_ENCODING"),
					HiRDB.XML_JDBC_LIMIT_OPTION, "1048576"));
			var h = d.getDbDataTypes().getDbType(DataType.SQLXML).getJdbcTypeHandler();
			try (var st = f.connection.createStatement();
					var rs = st.executeQuery("SELECT " + h.readExpression("DOC", doc) + " FROM " + f.name("NATIVE_XML")
							+ " ORDER BY ID")) {
				for (String expected : new String[] { "日本語 & O'Reilly\n".repeat(8000), null, "別の符号化", "" }) {
					assertTrue(rs.next());
					String xml = (String) h.getObject(rs, 1, doc);
					if (expected == null)
						assertNull(xml);
					else {
						var parser = javax.xml.parsers.DocumentBuilderFactory.newInstance();
						parser.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
						var parsed = parser.newDocumentBuilder()
								.parse(new org.xml.sax.InputSource(new java.io.StringReader(xml)));
						String actual = parsed.getDocumentElement().getTextContent();
						assertTrue(expected.equals(actual), "XML content mismatch: expected length=" + expected.length()
								+ ", actual length=" + actual.length());
					}
				}
				assertFalse(rs.next());
			}
			f.connection.rollback();
			for (boolean malformed : new boolean[] { false, true }) {
				var rejected = t.clone();
				rejected.getRows().clear();
				for (int n = 0; n < 2; n++) {
					var row = rejected.getRows().newElement();
					row.put("ID", n == 0 ? 10 : malformed ? 11 : 1);
					row.put("DOC", malformed && n == 1 ? "<r>" : "<r>valid</r>");
					rejected.getRows().add(row);
				}
				var bad = f.dialect.prepareNativeLoad(rejected,
						java.nio.file.Path.of(required("HIRDB_NATIVE_WORK_DIR"))
								.resolve("xml-reject-" + java.util.UUID.randomUUID()),
						java.nio.charset.Charset.forName("Shift_JIS"));
				var failed = bad.execute(java.nio.file.Path.of(home, "BIN", "pdload.exe"), nativeEnvironment(f, home),
						java.time.Duration.ofSeconds(60));
				assertEquals(8, failed.exitCode(), "Inspect " + failed.log());
				assertFalse(failed.timedOut());
				assertEquals(4, f.scalar("SELECT COUNT(*) FROM " + f.name("NATIVE_XML")));
				assertEquals(0, f.scalar("SELECT COUNT(*) FROM " + f.name("NATIVE_XML") + " WHERE ID=10"));
				f.connection.rollback();
			}
		}
	}

	@Test
	void fixHashXmlPluginRebalanceMovesRowsAndPreservesSearch() throws Exception {
		String home = nativeHome();
		Assumptions.assumeTrue("true".equals(System.getenv("HIRDB_PLUGIN_NATIVE")));
		try (var f = new Fixture()) {
			var t = f.table("PLUGIN_REBAL");
			var doc = new Column("DOC").setDataType(DataType.SQLXML);
			t.getColumns().add(doc);
			var p = new Partitioning(PartitioningType.Hash);
			p.getPartitioningColumns().add("ID");
			for (int n = 1; n <= 2; n++)
				p.getPartitions().add(new Partition("P" + n).setTableSpaceName("SQLAPP_HIRDB_HD" + n));
			t.setPartitioning(p);
			t.getSpecifics().putAll(Map.of("hirdb.HASH_NAME", "HASHF", "hirdb.FIX_HASH", "Y"));
			var ix = new Index("SQLAPP_HIRDB_PLUGIN_REBAL_IX").setIndexType(IndexType.Other);
			ix.getColumns().add("DOC");
			ix.getSpecifics().putAll(Map.of("hirdb.INDEX_TYPE_OWNER", "MASTER", "hirdb.INDEX_TYPE_NAME", "IXXML"));
			ix.setPartitioning(new Partitioning());
			for (int n = 1; n <= 2; n++)
				ix.getPartitioning().getPartitions()
						.add(new Partition("I" + n).setTableSpaceName("SQLAPP_HIRDB_EXTLOB" + n));
			t.getIndexes().add(ix);
			f.cleanup.push(f.sql(t, SqlType.DROP));
			for (var op : f.dialect.createSqlFactoryRegistry().createSql(t, SqlType.CREATE))
				f.execute(op.getSqlText());
			var d = f.dialect.withOptions(Map.of(HiRDB.XML_JDBC_CHARSET_OPTION, required("HIRDB_XML_ENCODING")));
			var h = d.getDbDataTypes().getDbType(DataType.SQLXML).getJdbcTypeHandler();
			try (var st = f.connection.prepareStatement(
					"INSERT INTO " + f.name("PLUGIN_REBAL") + " VALUES(?," + h.writeExpression("?", doc) + ")")) {
				for (int n = 0; n < 512; n++) {
					st.setInt(1, n * 104729);
					h.setObject(st, 2, "<r><id>" + (n * 104729) + "</id></r>", doc);
					st.addBatch();
					if (n % 16 == 15) {
						assertEquals(16, st.executeBatch().length);
						st.clearBatch();
						f.connection.commit();
					}
				}
			}
			f.connection.commit();
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(t.getName());
			var original = reader.getAllFull(f.connection).getFirst();
			f.connection.rollback();
			assertEquals(IndexType.Xml, original.getIndexes().getFirst().getIndexType());
			var target = original.clone();
			target.getPartitioning().getPartitions().add(new Partition("P3").setTableSpaceName("SQLAPP_HIRDB_HD3"));
			target.getIndexes().getFirst().getPartitioning().getPartitions()
					.add(new Partition("I3").setTableSpaceName("SQLAPP_HIRDB_EXTLOB3"));
			for (String sql : f.dialect.planHashPartitionChange(original, target).sql())
				f.execute(sql);
			f.connection.commit();
			var nativePlan = f.dialect.prepareNativeRebalance(target, java.nio.file.Path
					.of(required("HIRDB_NATIVE_WORK_DIR")).resolve("xml-rebalance-" + java.util.UUID.randomUUID()));
			var result = nativePlan.execute(java.nio.file.Path.of(home, "BIN", "pdrbal.exe"),
					nativeEnvironment(f, home), java.time.Duration.ofSeconds(90));
			assertTrue(result.completed(), "Inspect " + result.log());
			var moved = java.util.regex.Pattern.compile("Total\\s+([0-9,]+)\\s+([0-9,]+)")
					.matcher(java.nio.file.Files.readString(nativePlan.report()));
			assertTrue(moved.find());
			assertTrue(Long.parseLong(moved.group(1).replace(",", "")) > 0);
			assertEquals(moved.group(1), moved.group(2));
			try (var st = f.connection.createStatement();
					var rs = st.executeQuery("SELECT ID," + h.readExpression("DOC", doc) + " FROM "
							+ f.name("PLUGIN_REBAL") + " ORDER BY ID")) {
				for (int n = 0; n < 512; n++) {
					assertTrue(rs.next());
					assertEquals(n * 104729, rs.getInt(1));
					String xml = (String) h.getObject(rs, 2, doc);
					assertTrue(xml.contains("<id>" + (n * 104729) + "</id>"), xml);
				}
				assertFalse(rs.next());
			}
			try (var insert = f.connection.prepareStatement("INSERT INTO " + f.name("PLUGIN_REBAL")
					+ " VALUES(2000000000," + h.writeExpression("?", doc) + ")")) {
				h.setObject(insert, 1, "<r><id>2000000000</id></r>", doc);
				assertEquals(1, insert.executeUpdate());
			}
			f.connection.commit();
			assertEquals(513, f.scalar("SELECT COUNT(*) FROM " + f.name("PLUGIN_REBAL")
					+ " WHERE XMLEXISTS('/r/id' PASSING BY VALUE DOC)"));
			assertEquals(3, reader.getAllFull(f.connection).getFirst().getIndexes().getFirst().getPartitioning()
					.getPartitions().size());
		}
	}

	@Test
	void nativeRebalanceRejectsSqlDefinedUdtOnInstalledServer() throws Exception {
		String home = nativeHome();
		Assumptions.assumeTrue("true".equals(System.getenv("HIRDB_PLUGIN_NATIVE")));
		try (var f = new Fixture()) {
			var type = new Type("SQLAPP_HIRDB_REBAL_UDT").setSchemaName(f.schema);
			type.getSpecifics().put("hirdb.CONSTRUCTOR_VISIBILITY", "PUBLIC");
			var attribute = new TypeColumn("N").setDataType(DataType.INT);
			attribute.getSpecifics().put("hirdb.ENCAPSULATION_LEVEL", "PUBLIC");
			type.getColumns().add(attribute);
			f.create(f.sql(type, SqlType.CREATE), f.sql(type, SqlType.DROP));
			var t = f.table("USER_UDT_REBAL");
			var v = new Column("V").setDataType(DataType.STRUCT);
			v.getSpecifics().putAll(Map.of("hirdb.UDT_OWNER", f.schema, "hirdb.UDT_NAME", type.getName()));
			t.getColumns().add(v);
			var p = new Partitioning(PartitioningType.Hash);
			p.getPartitioningColumns().add("ID");
			for (int n = 1; n <= 2; n++)
				p.getPartitions().add(new Partition("P" + n).setTableSpaceName("SQLAPP_HIRDB_HD" + n));
			t.setPartitioning(p);
			t.getSpecifics().putAll(Map.of("hirdb.HASH_NAME", "HASHF", "hirdb.FIX_HASH", "Y"));
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			f.execute("INSERT INTO " + f.name("USER_UDT_REBAL") + " VALUES(1," + f.name("REBAL_UDT") + "())");
			f.connection.commit();
			var target = t.clone();
			target.getPartitioning().getPartitions().add(new Partition("P3").setTableSpaceName("SQLAPP_HIRDB_HD3"));
			for (String sql : f.dialect.planHashPartitionChange(t, target).sql())
				f.execute(sql);
			f.connection.commit();
			var directory = java.nio.file.Path.of(required("HIRDB_NATIVE_WORK_DIR"))
					.resolve("user-udt-reject-" + java.util.UUID.randomUUID());
			java.nio.file.Files.createDirectory(directory);
			assertThrows(UnsupportedOperationException.class,
					() -> f.dialect.prepareNativeRebalance(target, directory.resolve("must-not-prepare")));
			var control = directory.resolve("native-rejection.ctl");
			java.nio.file.Files.writeString(control, "report \"" + directory.resolve("result.txt") + "\"\n");
			var result = HiRDBNativeProcess.execute(
					List.of(java.nio.file.Path.of(home, "BIN", "pdrbal.exe").toString(), "-k", "exclusive", "-t",
							f.name("USER_UDT_REBAL"), "-i", "s", "-l", "a", "-c", "100000", control.toString()),
					directory, directory.resolve("native-rejection.log"), nativeEnvironment(f, home),
					java.time.Duration.ofSeconds(60));
			assertEquals(8, result.exitCode(), "Inspect " + result.log());
			assertFalse(result.timedOut());
			assertEquals(1, f.scalar("SELECT COUNT(*) FROM " + f.name("USER_UDT_REBAL")));
		}
	}

	@Test
	void hashAppendNestedUdtLobPreservesBytesAndReadsNewPlacement() throws Exception {
		Assumptions.assumeTrue("true".equals(System.getenv("HIRDB_EXTENSION_RDAREAS")));
		String area = "SQLAPP_HIRDB_EXTLOB2";

		try (var f = new Fixture()) {
			var inner = new Type("SQLAPP_HIRDB_PART_IN").setSchemaName(f.schema);
			inner.getSpecifics().put("hirdb.CONSTRUCTOR_VISIBILITY", "PUBLIC");
			var blob = new TypeColumn("B").setDataType(DataType.BLOB).setLength(1024);
			blob.getSpecifics().put("hirdb.ENCAPSULATION_LEVEL", "PUBLIC");
			inner.getColumns().add(blob);
			var outer = new Type("SQLAPP_HIRDB_PART_OUT").setSchemaName(f.schema);
			outer.getSpecifics().put("hirdb.CONSTRUCTOR_VISIBILITY", "PUBLIC");
			var a = new TypeColumn("A").setDataType(DataType.OTHER);
			a.getSpecifics().putAll(Map.of("hirdb.UDT_OWNER", f.schema, "hirdb.UDT_NAME", inner.getName(),
					"hirdb.ENCAPSULATION_LEVEL", "PUBLIC"));
			outer.getColumns().add(a);
			f.create(f.sql(inner, SqlType.CREATE), f.sql(inner, SqlType.DROP));
			f.create(f.sql(outer, SqlType.CREATE), f.sql(outer, SqlType.DROP));
			var t = f.table("PART_UDT");
			var layout = new Partitioning(PartitioningType.Hash);
			layout.getPartitioningColumns().add("ID");
			layout.getPartitions().add(new Partition("P1").setTableSpaceName("RDDATA10"));
			layout.getPartitions().add(new Partition("P2").setTableSpaceName("SIUSER11"));
			t.setPartitioning(layout);
			var v = new Column("V").setDataType(DataType.STRUCT).setDataTypeName(outer.getName());
			v.getSpecifics()
					.putAll(Map.of("hirdb.UDT_OWNER", f.schema, "hirdb.UDT_NAME", outer.getName(),
							"hirdb.LOB_ATTRIBUTE_PARTITION.A..B.1", "SQLAPP_HIRDB_EXTLOB1",
							"hirdb.LOB_ATTRIBUTE_PARTITION.A..B.2", area));
			t.getColumns().add(v);
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(t.getName());
			var loaded = reader.getAllFull(f.connection).getFirst();
			assertEquals(area, loaded.getColumns().get("V").getSpecifics().get("hirdb.LOB_ATTRIBUTE_PARTITION.A..B.2"));
			f.execute(f.sql(t, SqlType.DROP));
			f.execute(f.sql(loaded, SqlType.CREATE));
			for (int id : new int[] { 99, 100, 101 }) {
				f.execute("INSERT INTO " + f.name("PART_UDT") + " VALUES (" + id + "," + f.name("PART_OUT") + "())");
				f.execute("UPDATE " + f.name("PART_UDT") + " SET V..A=" + f.name("PART_IN") + "() WHERE ID=" + id);
				try (var st = f.connection
						.prepareStatement("UPDATE " + f.name("PART_UDT") + " SET V..A..B=? WHERE ID=?")) {
					st.setBytes(1, new byte[] { 0, (byte) id, -1 });
					st.setInt(2, id);
					assertEquals(1, st.executeUpdate());
				}
			}
			f.connection.commit();
			var target = loaded.clone();
			target.getPartitioning().getPartitions().add(new Partition("P3").setTableSpaceName("RDINDX10"));
			target.getColumns().get("V").getSpecifics().put("hirdb.LOB_ATTRIBUTE_PARTITION.A..B.3",
					"SQLAPP_HIRDB_EXTLOB3");
			var plan = f.dialect.planHashPartitionChange(loaded, target);
			assertFalse(plan.requiresRebalance());
			var operations = f.dialect.createSqlFactoryRegistry().getSqlFactory(loaded, SqlType.ALTER)
					.createDiffSql(loaded.diff(target));
			assertEquals(plan.sql(), operations.stream().map(op -> op.getSqlText()).toList());
			for (var operation : operations)
				f.execute(operation.getSqlText());
			f.execute("INSERT INTO " + f.name("PART_UDT") + " VALUES (200," + f.name("PART_OUT") + "())");
			f.execute("UPDATE " + f.name("PART_UDT") + " SET V..A=" + f.name("PART_IN") + "() WHERE ID=200");
			try (var st = f.connection
					.prepareStatement("UPDATE " + f.name("PART_UDT") + " SET V..A..B=? WHERE ID=200")) {
				st.setBytes(1, new byte[] { 0, (byte) 200, -1 });
				assertEquals(1, st.executeUpdate());
			}
			f.connection.commit();
			assertEquals("SQLAPP_HIRDB_EXTLOB3", reader.getAllFull(f.connection).getFirst().getColumns().get("V")
					.getSpecifics().get("hirdb.LOB_ATTRIBUTE_PARTITION.A..B.3"));
			try (var st = f.connection.createStatement();
					var rs = st.executeQuery("SELECT ID,V..A..B FROM " + f.name("PART_UDT") + " ORDER BY ID")) {
				for (int id : new int[] { 99, 100, 101, 200 }) {
					assertTrue(rs.next());
					assertEquals(id, rs.getInt(1));
					assertArrayEquals(new byte[] { 0, (byte) id, -1 }, rs.getBytes(2));
				}
				assertFalse(rs.next());
			}
		}
	}

	@Test
	void hashAppendXmlPluginIndexPreservesSearchAndReadsNewPlacement() throws Exception {
		Assumptions.assumeTrue("true".equals(System.getenv("HIRDB_EXTENSION_RDAREAS")));
		String first = "SQLAPP_HIRDB_EXTLOB1", area = "SQLAPP_HIRDB_EXTLOB2";
		assertTrue(first.matches("SQLAPP_HIRDB_[A-Z0-9_]+"));
		assertTrue(area.matches("SQLAPP_HIRDB_[A-Z0-9_]+"));
		assertNotEquals(first, area);
		try (var f = new Fixture()) {
			var t = f.table("DIV_XML");
			t.getColumns().add(new Column("DOC").setDataType(DataType.SQLXML));
			var p = new Partitioning(PartitioningType.Hash);
			p.getPartitioningColumns().add("ID");
			p.getPartitions().add(new Partition("P1").setTableSpaceName("RDDATA10"));
			p.getPartitions().add(new Partition("P2").setTableSpaceName("SIUSER11"));
			t.setPartitioning(p);
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			var index = new Index("SQLAPP_HIRDB_DIV_XML_IX").setIndexType(IndexType.Xml);
			index.getColumns().add("DOC");
			index.getSpecifics().put("hirdb.PLUGIN_DESCRIPTION", "SAMECASE=ON");
			index.setPartitioning(new Partitioning());
			index.getPartitioning().getPartitions().add(new Partition("P1").setTableSpaceName(first));
			index.getPartitioning().getPartitions().add(new Partition("P2").setTableSpaceName(area));
			t.getIndexes().add(index);
			f.execute(f.sql(index, SqlType.CREATE));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(t.getName());
			var loaded = reader.getAllFull(f.connection).getFirst().getIndexes().getFirst();
			assertEquals(IndexType.Xml, loaded.getIndexType());
			assertEquals(area, loaded.getPartitioning().getPartitions().getLast().getTableSpaceName());
			f.execute(f.sql(loaded, SqlType.DROP));
			f.execute(f.sql(loaded, SqlType.CREATE));
			String xml = "<?xml version=\"1.0\" encoding=\"" + required("HIRDB_XML_ENCODING")
					+ "\"?><root><item>hello</item></root>";
			for (int id : new int[] { 99, 100, 101 })
				f.execute("INSERT INTO " + f.name("DIV_XML") + " VALUES (" + id + ","
						+ f.dialect.getSqlValueDefinition(t.getColumns().get("DOC"), xml) + ")");

			f.connection.commit();
			var original = reader.getAllFull(f.connection).getFirst();
			f.connection.rollback();
			var target = original.clone();
			target.getPartitioning().getPartitions().add(new Partition("P3").setTableSpaceName("RDINDX10"));
			target.getIndexes().getFirst().getPartitioning().getPartitions()
					.add(new Partition("P3").setTableSpaceName("SQLAPP_HIRDB_EXTLOB3"));
			for (String sql : f.dialect.planHashPartitionChange(original, target).sql())
				f.execute(sql);
			f.execute("INSERT INTO " + f.name("DIV_XML") + " VALUES (200,"
					+ f.dialect.getSqlValueDefinition(t.getColumns().get("DOC"), xml) + ")");
			assertEquals("SQLAPP_HIRDB_EXTLOB3", reader.getAllFull(f.connection).getFirst().getIndexes().getFirst()
					.getPartitioning().getPartitions().getLast().getTableSpaceName());
			assertEquals(4, f.scalar("SELECT COUNT(*) FROM " + f.name("DIV_XML")
					+ " WHERE XMLEXISTS('/root/item' PASSING BY VALUE DOC)"));
			f.connection.commit();
		}
	}

	@Test
	void hashAppendCoordinatesIndexAndLobWithoutLosingRows() throws Exception {
		Assumptions.assumeTrue(System.getenv("HIRDB_HASH_LOB_RDAREA") != null,
				"Prepare dedicated HD1..3/HI1..3/LOB3 areas and set HIRDB_HASH_LOB_RDAREA");
		try (var f = new Fixture()) {
			var t = f.table("HASH_DEP");
			var p = new Partitioning(PartitioningType.Hash);
			p.getPartitioningColumns().add("ID");
			for (int n = 1; n <= 2; n++)
				p.getPartitions().add(new Partition("P" + n).setTableSpaceName("SQLAPP_HIRDB_HD" + n));
			t.setPartitioning(p);
			var b = new Column("B").setDataType(DataType.BLOB).setLength(1024);
			b.getSpecifics().putAll(Map.of("hirdb.LOB_PARTITION.1", "RLOB1", "hirdb.LOB_PARTITION.2",
					required("HIRDB_PARTITION_LOB_RDAREA")));
			t.getColumns().add(b);
			var ix = new Index("SQLAPP_HIRDB_HASH_DEP_I");
			ix.getColumns().add("ID");
			var ip = new Partitioning();
			for (int n = 1; n <= 2; n++)
				ip.getPartitions().add(new Partition("I" + n).setTableSpaceName("SQLAPP_HIRDB_HI" + n));
			ix.setPartitioning(ip);
			t.getIndexes().add(ix);
			f.cleanup.push(f.sql(t, SqlType.DROP));
			for (var op : f.dialect.createSqlFactoryRegistry().createSql(t, SqlType.CREATE))
				f.execute(op.getSqlText());
			try (var st = f.connection.prepareStatement("INSERT INTO " + f.name("HASH_DEP") + " VALUES(?,?)")) {
				for (int n = 0; n < 12; n++) {
					st.setInt(1, n);
					st.setBytes(2, new byte[] { (byte) n, 0, -1 });
					st.addBatch();
				}
				assertEquals(12, st.executeBatch().length);
			}
			f.connection.commit();
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(t.getName());
			var original = reader.getAllFull(f.connection).getFirst();
			f.connection.rollback();
			var target = original.clone();
			target.getPartitioning().getPartitions().add(new Partition("P3").setTableSpaceName("SQLAPP_HIRDB_HD3"));
			target.getIndexes().getFirst().getPartitioning().getPartitions()
					.add(new Partition("I3").setTableSpaceName("SQLAPP_HIRDB_HI3"));
			target.getColumns().get("B").getSpecifics().put("hirdb.LOB_PARTITION.3", required("HIRDB_HASH_LOB_RDAREA"));
			var ops = f.dialect.createSqlFactoryRegistry().getSqlFactory(original, SqlType.ALTER)
					.createDiffSql(original.diff(target));
			assertEquals(1, ops.size());
			f.execute(ops.getFirst().getSqlText());
			try (var st = f.connection.prepareStatement("INSERT INTO " + f.name("HASH_DEP") + " VALUES(99,?)")) {
				st.setBytes(1, new byte[] { 99, 0, -1 });
				st.executeUpdate();
			}
			f.connection.commit();
			try (var st = f.connection.createStatement();
					var rs = st.executeQuery("SELECT ID,B FROM " + f.name("HASH_DEP") + " ORDER BY ID")) {
				for (int n = 0; n < 12; n++) {
					assertTrue(rs.next());
					assertEquals(n, rs.getInt(1));
					assertArrayEquals(new byte[] { (byte) n, 0, -1 }, rs.getBytes(2));
				}
				assertTrue(rs.next());
				assertEquals(99, rs.getInt(1));
				assertArrayEquals(new byte[] { 99, 0, -1 }, rs.getBytes(2));
				assertFalse(rs.next());
			}
			var actual = reader.getAllFull(f.connection).getFirst();
			assertEquals(3, actual.getPartitioning().getPartitions().size());
			assertEquals(3, actual.getIndexes().getFirst().getPartitioning().getPartitions().size());
			assertEquals(required("HIRDB_HASH_LOB_RDAREA"),
					actual.getColumns().get("B").getSpecifics().get("hirdb.LOB_PARTITION.3"));
		}
	}

	@Test
	void fixHashNativeRebalancePreservesRowsAndNewInsert() throws Exception {
		String home = nativeHome();
		Assumptions.assumeTrue(System.getenv("HIRDB_HASH_LOB_RDAREA") != null,
				"Prepare dedicated HD1..3/HI1..3 areas before native rebalance tests");
		try (var f = new Fixture()) {
			var t = f.table("REBALANCE");
			var p = new Partitioning(PartitioningType.Hash);
			p.getPartitioningColumns().add("ID");
			for (int n = 1; n <= 2; n++)
				p.getPartitions().add(new Partition("P" + n).setTableSpaceName("SQLAPP_HIRDB_HD" + n));
			t.setPartitioning(p);
			t.getSpecifics().putAll(Map.of("hirdb.HASH_NAME", "HASHF", "hirdb.FIX_HASH", "Y"));
			var ix = new Index("SQLAPP_HIRDB_REBAL_I");
			ix.getColumns().add("ID");
			var ip = new Partitioning();
			for (int n = 1; n <= 2; n++)
				ip.getPartitions().add(new Partition("I" + n).setTableSpaceName("SQLAPP_HIRDB_HI" + n));
			ix.setPartitioning(ip);
			t.getIndexes().add(ix);
			f.cleanup.push(f.sql(t, SqlType.DROP));
			for (var op : f.dialect.createSqlFactoryRegistry().createSql(t, SqlType.CREATE))
				f.execute(op.getSqlText());
			try (var st = f.connection.prepareStatement("INSERT INTO " + f.name("REBALANCE") + " VALUES(?)")) {
				for (int n = 0; n < 4096; n++) {
					st.setInt(1, n * 104729);
					st.addBatch();
				}
				assertEquals(4096, st.executeBatch().length);
			}
			f.connection.commit();
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(t.getName());
			var original = reader.getAllFull(f.connection).getFirst();
			assertEquals("HASHF", original.getSpecifics().get("hirdb.HASH_NAME"));
			assertEquals("Y", original.getSpecifics().get("hirdb.FIX_HASH"));
			f.connection.rollback();
			var target = original.clone();
			target.getPartitioning().getPartitions().add(new Partition("P3").setTableSpaceName("SQLAPP_HIRDB_HD3"));
			target.getIndexes().getFirst().getPartitioning().getPartitions()
					.add(new Partition("I3").setTableSpaceName("SQLAPP_HIRDB_HI3"));
			var plan = f.dialect.planHashPartitionChange(original, target);
			assertTrue(plan.requiresRebalance());
			for (String sql : plan.sql())
				f.execute(sql);
			f.connection.commit();
			var nativePlan = f.dialect.prepareNativeRebalance(target, java.nio.file.Path
					.of(required("HIRDB_NATIVE_WORK_DIR")).resolve("rebalance-" + java.util.UUID.randomUUID()));
			var result = nativePlan.execute(java.nio.file.Path.of(home, "BIN", "pdrbal.exe"),
					nativeEnvironment(f, home), java.time.Duration.ofSeconds(60));
			assertTrue(result.completed(), "pdrbal failed; inspect " + result.log());
			String report = java.nio.file.Files.readString(nativePlan.report());
			var moved = java.util.regex.Pattern.compile("Total\\s+([0-9,]+)\\s+([0-9,]+)").matcher(report);
			assertTrue(moved.find());
			assertTrue(Long.parseLong(moved.group(1).replace(",", "")) > 0,
					"Rebalance must actually move populated groups");
			assertEquals(moved.group(1), moved.group(2));
			try (var st = f.connection.createStatement();
					var rs = st.executeQuery("SELECT ID FROM " + f.name("REBALANCE") + " ORDER BY ID")) {
				for (int n = 0; n < 4096; n++) {
					assertTrue(rs.next());
					assertEquals(n * 104729, rs.getInt(1));
				}
				assertFalse(rs.next());
			}
			f.execute("INSERT INTO " + f.name("REBALANCE") + " VALUES(2000000000)");
			f.connection.commit();
			assertEquals(4097, f.scalar("SELECT COUNT(*) FROM " + f.name("REBALANCE")));
			assertEquals(3, reader.getAllFull(f.connection).getFirst().getPartitioning().getPartitions().size());
		}
	}

	@Test
	void nativeBlobArrayLoadPreservesBytesNullsAndElementCounts() throws Exception {
		String home = nativeHome();
		try (var f = new Fixture()) {
			var t = f.table("BLOB_ARRAY_LOAD");
			var b = new Column("B").setDataType(DataType.BLOB).setLength(131072);
			b.getSpecifics().put("hirdb.LOB_RDAREA", "RLOB1");
			t.getColumns().add(b);
			for (var col : List.of(new Column("A").setDataType(DataType.INT),
					new Column("TXT").setDataType(DataType.VARCHAR).setLength(40))) {
				col.setArrayDimension(1).setArrayDimensionLowerBound(1).setArrayDimensionUpperBound(4);
				t.getColumns().add(col);
			}
			var key = new UniqueConstraint("PK").setPrimaryKey(true);
			key.getColumns().add("ID");
			t.getConstraints().add(key);
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			byte[] large = new byte[70000];
			for (int n = 0; n < large.length; n++)
				large[n] = (byte) (n % 251);
			Object[][] input = {
					{ new byte[] { 0, 1, 127, -128, -1 }, new Integer[] { 1, null, 3, null },
							new String[] { "日本語, \"引用\"", null, "O'Reilly" } },
					{ new byte[0], new Integer[0], null },
					{ null, new Integer[] { null, null }, new String[] { null, "abc", null } },
					{ large, new Integer[] { -7, 8 }, new String[] { "last" } } };
			for (int n = 0; n < input.length; n++) {
				var row = t.getRows().newElement();
				row.put("ID", n + 1);
				row.put("B", input[n][0]);
				row.put("A", input[n][1]);
				row.put("TXT", input[n][2]);
				t.getRows().add(row);
			}
			var load = f.dialect.prepareNativeLoad(t,
					java.nio.file.Path.of(required("HIRDB_NATIVE_WORK_DIR"))
							.resolve("blob-array-" + java.util.UUID.randomUUID()),
					java.nio.charset.Charset.forName(required("HIRDB_XML_ENCODING")));
			var result = load.execute(java.nio.file.Path.of(home, "BIN", "pdload.exe"), nativeEnvironment(f, home),
					java.time.Duration.ofSeconds(60));
			assertTrue(result.completed(), "pdload failed; inspect " + result.log());
			try (var st = f.connection.createStatement();
					var rs = st.executeQuery("SELECT B,A,TXT FROM " + f.name("BLOB_ARRAY_LOAD") + " ORDER BY ID")) {
				for (int n = 0; n < input.length; n++) {
					assertTrue(rs.next());
					assertArrayEquals((byte[]) input[n][0], rs.getBytes(1));
					for (int c = 1; c <= 2; c++) {
						var col = t.getColumns().get(c + 1);
						var value = f.dialect.getDbDataTypes().getDbType(col.getDataType()).getJdbcTypeHandler()
								.getObject(rs, c + 1, col);
						Object[] expected = (Object[]) input[n][c];
						if (expected == null || expected.length == 0)
							assertNull(value);
						else
							assertArrayEquals(expected, (Object[]) value);
					}
				}
			}
			f.connection.commit();
			assertEquals(4, f.scalar("SELECT COUNT(*) FROM " + f.name("BLOB_ARRAY_LOAD")));
			f.connection.commit();
			t.getRows().clear();
			for (int id : new int[] { 10, 1 }) {
				var row = t.getRows().newElement();
				row.put("ID", id);
				row.put("B", new byte[] { 9, 8, 7 });
				row.put("A", new Integer[] { id, null });
				row.put("TXT", new String[] { "rollback" });
				t.getRows().add(row);
			}
			var bad = f.dialect.prepareNativeLoad(t,
					java.nio.file.Path.of(required("HIRDB_NATIVE_WORK_DIR"))
							.resolve("blob-array-duplicate-" + java.util.UUID.randomUUID()),
					java.nio.charset.Charset.forName(required("HIRDB_XML_ENCODING")));
			var rejected = bad.execute(java.nio.file.Path.of(home, "BIN", "pdload.exe"), nativeEnvironment(f, home),
					java.time.Duration.ofSeconds(60));
			assertEquals(8, rejected.exitCode());
			assertFalse(rejected.timedOut());
			assertEquals(4, f.scalar("SELECT COUNT(*) FROM " + f.name("BLOB_ARRAY_LOAD")));
			assertEquals(0, f.scalar("SELECT COUNT(*) FROM " + f.name("BLOB_ARRAY_LOAD") + " WHERE ID=10"));
		}
	}

	private static String nativeHome() {
		String home = System.getenv("HIRDB_NATIVE_HOME");
		Assumptions.assumeTrue(home != null && !home.isBlank(),
				"Native utility execution must be explicitly configured");
		return home;
	}

	private static Map<String, String> nativeEnvironment(Fixture f, String home) {
		return Map.of("PDDIR", home, "PDCONFPATH", java.nio.file.Path.of(home, "CONF").toString(), "PDUSER",
				required("HIRDB_USER") + "/" + required("HIRDB_PASSWORD"), "PATH",
				java.nio.file.Path.of(home, "BIN") + java.io.File.pathSeparator + System.getenv("PATH"));
	}

	@Test
	void nativePdloadAppendsJapaneseNullsAndRejectsDuplicateBatch() throws Exception {
		String home = System.getenv("HIRDB_NATIVE_HOME");
		Assumptions.assumeTrue(home != null && !home.isBlank(),
				"Native utility execution must be explicitly configured");
		var directory = java.nio.file.Path.of(required("HIRDB_NATIVE_WORK_DIR"));
		try (var f = new Fixture()) {
			var t = f.table("PDLOAD");
			t.getColumns().add(new Column("TXT").setDataType(DataType.VARCHAR).setLength(100));
			t.getColumns().add(new Column("N").setDataType(DataType.DECIMAL).setLength(12).setScale(2));
			var pk = new UniqueConstraint("PK").setPrimaryKey(true);
			pk.getColumns().add("ID");
			t.getConstraints().add(pk);
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			f.execute("INSERT INTO " + f.name("PDLOAD") + " VALUES (0,'existing',0.00)");
			f.connection.commit();
			for (int n = 1; n <= 3; n++) {
				var row = t.getRows().newElement();
				row.put("ID", n);
				row.put("TXT", n == 3 ? null : n == 1 ? "日本語, \"quoted\"" : "  O'Reilly  ");
				row.put("N", n == 3 ? null : new java.math.BigDecimal(n == 1 ? "12.34" : "-56.78"));
				t.getRows().add(row);
			}
			var load = f.dialect.prepareNativeLoad(t, directory.resolve("success-" + java.util.UUID.randomUUID()),
					java.nio.charset.Charset.forName(required("HIRDB_XML_ENCODING")));
			var env = Map.of("PDDIR", home, "PDCONFPATH", java.nio.file.Path.of(home, "CONF").toString(), "PDUSER",
					required("HIRDB_USER") + "/" + required("HIRDB_PASSWORD"), "PATH",
					java.nio.file.Path.of(home, "BIN") + java.io.File.pathSeparator + System.getenv("PATH"));
			var executable = java.nio.file.Path.of(home, "BIN", "pdload.exe");
			HiRDBNativeLoad.Result result;
			try {
				result = load.execute(executable, env, java.time.Duration.ofSeconds(60));
			} catch (java.io.IOException ex) {
				if (ex.getMessage().contains("error=740"))
					Assumptions.assumeTrue(false, "Windows administrator token required by pdload executable");
				throw ex;
			}
			assertTrue(result.completed(), "pdload failed; inspect " + result.log());
			assertEquals(4, f.scalar("SELECT COUNT(*) FROM " + f.name("PDLOAD")));
			try (var st = f.connection.createStatement();
					var rs = st.executeQuery("SELECT ID,TXT,N FROM " + f.name("PDLOAD") + " ORDER BY ID")) {
				assertTrue(rs.next());
				assertEquals("existing", rs.getString(2));
				for (int n = 1; n <= 3; n++) {
					assertTrue(rs.next());
					var expected = t.getRows().get(n - 1);
					assertEquals(expected.get("TXT"), rs.getString(2));
					assertEquals(expected.get("N"), rs.getBigDecimal(3));
				}
			}
			f.connection.commit();
			t.getRows().clear();
			for (int id : new int[] { 10, 1 }) {
				var row = t.getRows().newElement();
				row.put("ID", id);
				row.put("TXT", "duplicate test");
				row.put("N", java.math.BigDecimal.ZERO.setScale(2));
				t.getRows().add(row);
			}
			var bad = f.dialect.prepareNativeLoad(t, directory.resolve("duplicate-" + java.util.UUID.randomUUID()),
					java.nio.charset.Charset.forName(required("HIRDB_XML_ENCODING")));
			var rejected = bad.execute(executable, env, java.time.Duration.ofSeconds(60));
			assertFalse(rejected.timedOut());
			assertFalse(rejected.completed());
			assertEquals(4, f.scalar("SELECT COUNT(*) FROM " + f.name("PDLOAD")));
			assertEquals(0, f.scalar("SELECT COUNT(*) FROM " + f.name("PDLOAD") + " WHERE ID=10"));
		}
	}

	@Test
	void indexedLobRangeMaintenanceKeepsSourceUnchangedUntilExplicitExecution() throws Exception {
		try (var f = new Fixture()) {
			var t = f.table("RANGE_DEP");
			var p = new Partitioning(PartitioningType.Range);
			p.getPartitioningColumns().add("ID");
			p.getPartitions().add(
					new Partition("P1").setTableSpaceName("RDDATA10").setHighValue("100").setHighValueInclusive(true));
			p.getPartitions().add(new Partition("P2").setTableSpaceName("RDINDX10").setHighValue("MAXVALUE")
					.setHighValueInclusive(true));
			t.setPartitioning(p);
			var b = new Column("B").setDataType(DataType.BLOB).setLength(1024);
			b.getSpecifics().putAll(Map.of("hirdb.LOB_PARTITION.1", "RLOB1", "hirdb.LOB_PARTITION.2",
					required("HIRDB_PARTITION_LOB_RDAREA")));
			t.getColumns().add(b);
			var index = new Index("SQLAPP_HIRDB_RANGE_DEP_I");
			index.getColumns().add("ID");
			var ip = new Partitioning();
			ip.getPartitions().add(new Partition("P1").setTableSpaceName("RDDATA10"));
			ip.getPartitions().add(new Partition("P2").setTableSpaceName("RDINDX10"));
			index.setPartitioning(ip);
			t.getIndexes().add(index);
			f.cleanup.push(f.sql(t, SqlType.DROP));
			for (var operation : f.dialect.createSqlFactoryRegistry().createSql(t, SqlType.CREATE))
				f.execute(operation.getSqlText());
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(t.getName());
			var source = reader.getAllFull(f.connection).getFirst();
			var target = source.clone();
			var parts = target.getPartitioning().getPartitions();
			parts.getFirst().setHighValue("50");
			parts.add(1, new Partition("PNEW").setTableSpaceName("SIUSER11").setHighValue("100")
					.setHighValueInclusive(true));
			var cells = target.getIndexes().getFirst().getPartitioning().getPartitions();
			cells.add(1, new Partition("PNEW").setTableSpaceName("SIUSER11"));
			var placement = target.getColumns().get("B").getSpecifics();
			placement.put("hirdb.LOB_PARTITION.3", placement.get("hirdb.LOB_PARTITION.2"));
			placement.put("hirdb.LOB_PARTITION.2", "DOCUMENT_ONLY_LOB3");
			var plan = f.dialect.planRangePartitionChange(source, target);
			assertEquals(List.of("RLOB1"), plan.purgedDependentRdAreas().get("COLUMN:B"));
			assertTrue(plan.sql().contains("FOR INDEX SQLAPP_HIRDB_RANGE_DEP_I"));
			assertEquals(0, f.scalar("SELECT COUNT(*) FROM " + f.name("RANGE_DEP")));
			var actual = reader.getAllFull(f.connection).getFirst();
			assertEquals(2, actual.getPartitioning().getPartitions().size());
			assertEquals("RLOB1", actual.getColumns().get("B").getSpecifics().get("hirdb.LOB_PARTITION.1"));
			assertEquals(2, actual.getIndexes().getFirst().getPartitioning().getPartitions().size());
			// No CHANGE RDAREA execution: this trial lacks the product option and a third
			// dedicated LOB area.

		}
	}

	@Test
	void largeBinaryXmlJdbcBatchPreservesContentNullAndRollback() throws Exception {
		try (var f = new Fixture()) {
			var d = f.dialect.withOptions(Map.of(HiRDB.XML_JDBC_CHARSET_OPTION, required("HIRDB_XML_ENCODING"),
					HiRDB.XML_JDBC_LIMIT_OPTION, "1048576"));
			var t = f.table("LARGE_XML_JDBC");
			var col = new Column("DOC").setDataType(DataType.SQLXML);
			t.getColumns().add(col);
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			f.connection.setAutoCommit(false);
			var h = d.getDbDataTypes().getDbType(DataType.SQLXML).getJdbcTypeHandler();
			String content = "日本語 &amp; O'Reilly ".repeat(16000);
			try (var st = f.connection.prepareStatement(
					"INSERT INTO " + f.name("LARGE_XML_JDBC") + " VALUES(?," + h.writeExpression("?", col) + ")")) {
				st.setInt(1, 1);
				h.setObject(st, 2, "<r>" + content + "</r>", col);
				st.addBatch();
				st.setInt(1, 2);
				h.setObject(st, 2, null, col);
				st.addBatch();
				assertEquals(2, st.executeBatch().length);
			}
			f.connection.commit();
			try (var st = f.connection.createStatement();
					var rs = st.executeQuery("SELECT " + h.readExpression("DOC", col) + " FROM "
							+ f.name("LARGE_XML_JDBC") + " ORDER BY ID")) {
				assertTrue(rs.next());
				String xml = (String) h.getObject(rs, 1, col);
				var factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
				factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
				var parsed = factory.newDocumentBuilder()
						.parse(new org.xml.sax.InputSource(new java.io.StringReader(xml)));
				assertEquals("日本語 & O'Reilly ".repeat(16000), parsed.getDocumentElement().getTextContent());
				assertTrue(rs.next());
				assertNull(h.getObject(rs, 1, col));
			}
			f.execute("DELETE FROM " + f.name("LARGE_XML_JDBC"));
			f.connection.rollback();
			assertEquals(2, f.scalar("SELECT COUNT(*) FROM " + f.name("LARGE_XML_JDBC")));
		}
	}

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
	void intervalJdbcExpressionsBatchRoundTripBothSignsBoundsAndNull() throws Exception {
		try (var f = new Fixture()) {
			var t = f.table("INTERVAL_JDBC");
			var y = new Column("Y").setDataType(DataType.INTERVAL_YEAR_TO_DAY);
			var h = new Column("H").setDataType(DataType.INTERVAL_HOUR_TO_SECOND);
			t.getColumns().add(y);
			t.getColumns().add(h);
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			f.connection.setAutoCommit(false);
			var yh = (HiRDBIntervalJdbcTypeHandler) f.dialect.getDbDataTypes().getDbType(y.getDataType())
					.getJdbcTypeHandler();
			var hh = (HiRDBIntervalJdbcTypeHandler) f.dialect.getDbDataTypes().getDbType(h.getDataType())
					.getJdbcTypeHandler();
			String[][] values = { { "P1Y2M3D", "PT26H4M5S" }, { "P-9999Y-11M-99D", "PT-99H-59M-59S" },
					{ "P0D", "PT0S" }, { null, null } };
			try (var st = f.connection.prepareStatement("INSERT INTO " + f.name("INTERVAL_JDBC") + " VALUES(?,"
					+ yh.writeExpression("?", y) + "," + hh.writeExpression("?", h) + ")")) {
				for (int n = 0; n < values.length; n++) {
					st.setInt(1, n + 1);
					yh.setObject(st, 2, values[n][0]);
					hh.setObject(st, 3, values[n][1]);
					st.addBatch();
				}
				assertEquals(values.length, st.executeBatch().length);
			}
			f.connection.commit();
			try (var st = f.connection.createStatement();
					var rs = st.executeQuery("SELECT " + yh.readExpression("Y", y) + "," + hh.readExpression("H", h)
							+ " FROM " + f.name("INTERVAL_JDBC") + " ORDER BY ID")) {
				for (var row : values) {
					assertTrue(rs.next());
					var yy = yh.getObject(rs, 1);
					var hv = hh.getObject(rs, 2);
					if (row[0] == null) {
						assertNull(yy);
						assertNull(hv);
					} else {
						assertEquals(yh.encode(row[0]), yh.encode(yy));
						assertEquals(hh.encode(row[1]), hh.encode(hv));
					}
				}
			}
			f.execute("DELETE FROM " + f.name("INTERVAL_JDBC"));
			f.connection.rollback();
			assertEquals(values.length, f.scalar("SELECT COUNT(*) FROM " + f.name("INTERVAL_JDBC")));
		}
	}

	@Test
	void hashRdAreaAppendPreservesExistingAndNewRows() throws Exception {
		try (var f = new Fixture()) {
			var t = f.table("HASH_ALTER");
			var p = new Partitioning(PartitioningType.Hash);
			p.getPartitioningColumns().add("ID");
			p.getPartitions().add(new Partition("P1").setTableSpaceName("RDDATA10"));
			p.getPartitions().add(new Partition("P2").setTableSpaceName("RDINDX10"));
			t.setPartitioning(p);
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			f.execute("INSERT INTO " + f.name("HASH_ALTER") + " VALUES(7)");
			f.execute("INSERT INTO " + f.name("HASH_ALTER") + " VALUES(107)");
			f.connection.commit();
			var target = t.clone();
			target.getPartitioning().getPartitions().add(new Partition("P3").setTableSpaceName("SIUSER11"));
			var factory = f.dialect.createSqlFactoryRegistry().getSqlFactory(t, SqlType.ALTER);
			for (var op : factory.createDiffSql(t.diff(target)))
				f.execute(op.getSqlText());
			assertEquals(2, f.scalar("SELECT COUNT(*) FROM " + f.name("HASH_ALTER")));
			f.execute("INSERT INTO " + f.name("HASH_ALTER") + " VALUES(207)");
			f.connection.commit();
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(t.getName());
			var loaded = reader.getAllFull(f.connection).getFirst();
			assertEquals(List.of("RDDATA10", "RDINDX10", "SIUSER11"),
					loaded.getPartitioning().getPartitions().stream().map(Partition::getTableSpaceName).toList());
			assertEquals(3, f.scalar("SELECT COUNT(*) FROM " + f.name("HASH_ALTER")));
		}
	}

	@Test
	void rangeMaintenancePlanExecutesOnlyWithRequiredProductOption() throws Exception {
		try (var f = new Fixture()) {
			var t = f.table("RANGE_ALTER");
			var p = new Partitioning(PartitioningType.Range);
			p.getPartitioningColumns().add("ID");
			p.getPartitions().add(
					new Partition("P1").setTableSpaceName("RDDATA10").setHighValue("100").setHighValueInclusive(true));
			p.getPartitions().add(new Partition("P2").setTableSpaceName("RDINDX10").setHighValue("MAXVALUE")
					.setHighValueInclusive(true));
			t.setPartitioning(p);
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			var target = t.clone();
			var parts = target.getPartitioning().getPartitions();
			parts.clear();
			parts.add(new Partition("P1").setTableSpaceName("RDDATA10").setHighValue("50").setHighValueInclusive(true));
			parts.add(
					new Partition("P2").setTableSpaceName("SIUSER11").setHighValue("100").setHighValueInclusive(true));
			parts.add(new Partition("P3").setTableSpaceName("RDINDX10").setHighValue("MAXVALUE")
					.setHighValueInclusive(true));
			var plan = f.dialect.planRangePartitionChange(t, target);
			try {
				f.execute(plan.sql());
			} catch (SQLException ex) {
				if (ex.getMessage().contains("KFPA11948-E"))
					Assumptions.assumeTrue(false, "Advanced High Availability is not installed: " + ex.getMessage());
				throw ex;
			}
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(t.getName());
			assertEquals(3, reader.getAllFull(f.connection).getFirst().getPartitioning().getPartitions().size());
		}
	}

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
	void repeatingColumnJdbcBatchPreservesNullElementsAndRollback() throws Exception {
		try (var f = new Fixture()) {
			var t = f.table("ARRAY_JDBC");
			for (var c : List.of(new Column("A").setDataType(DataType.INT),
					new Column("TXT").setDataType(DataType.VARCHAR).setLength(20),
					new Column("N").setDataType(DataType.DECIMAL).setLength(8).setScale(2))) {
				c.setArrayDimension(1).setArrayDimensionLowerBound(1).setArrayDimensionUpperBound(4);
				t.getColumns().add(c);
			}
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			f.connection.setAutoCommit(false);
			Object[][] values = {
					{ new Integer[] { 7, null, 9 }, new String[] { "日本語", null, "O'Reilly" },
							new java.math.BigDecimal[] { new java.math.BigDecimal("12.34"), null,
									new java.math.BigDecimal("-5.67") } },
					{ new Integer[0], null, new java.math.BigDecimal[0] } };
			try (var st = f.connection.prepareStatement("INSERT INTO " + f.name("ARRAY_JDBC") + " VALUES (?,?,?,?)")) {
				for (int r = 0; r < values.length; r++) {
					st.setInt(1, r + 1);
					for (int n = 0; n < 3; n++) {
						var c = t.getColumns().get(n + 1);
						f.dialect.getDbDataTypes().getDbType(c.getDataType()).getJdbcTypeHandler().setObject(st, n + 2,
								values[r][n], c);
					}
					st.addBatch();
				}
				assertEquals(2, st.executeBatch().length);
			}
			f.connection.commit();
			try (var st = f.connection.createStatement();
					var rs = st.executeQuery("SELECT A,TXT,N FROM " + f.name("ARRAY_JDBC") + " ORDER BY ID")) {
				assertTrue(rs.next());
				for (int n = 0; n < 3; n++) {
					var c = t.getColumns().get(n + 1);
					assertArrayEquals((Object[]) values[0][n], (Object[]) f.dialect.getDbDataTypes()
							.getDbType(c.getDataType()).getJdbcTypeHandler().getObject(rs, n + 1, c));
				}
				assertTrue(rs.next());
				for (int n = 0; n < 3; n++) {
					var c = t.getColumns().get(n + 1);
					assertNull(f.dialect.getDbDataTypes().getDbType(c.getDataType()).getJdbcTypeHandler().getObject(rs,
							n + 1, c));
				}
			}
			f.execute("DELETE FROM " + f.name("ARRAY_JDBC"));
			f.connection.rollback();
			assertEquals(2, f.scalar("SELECT COUNT(*) FROM " + f.name("ARRAY_JDBC")));
		}
	}

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
	void xmlJdbcExpressionsPreserveJapaneseAndNulls() throws Exception {
		try (var f = new Fixture()) {
			var dialect = f.dialect.withOptions(Map.of(HiRDB.XML_JDBC_CHARSET_OPTION, required("HIRDB_XML_ENCODING")));
			var t = f.table("XML_JDBC");
			var doc = new Column("DOC").setDataType(DataType.SQLXML);
			t.getColumns().add(doc);
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			f.connection.setAutoCommit(false);
			var handler = dialect.getDbDataTypes().getDbType(DataType.SQLXML).getJdbcTypeHandler();
			try (var st = f.connection.prepareStatement(
					"INSERT INTO " + f.name("XML_JDBC") + " VALUES (?," + handler.writeExpression("?", doc) + ")")) {
				st.setInt(1, 1);
				handler.setObject(st, 2, "<?xml version=\"1.0\" encoding=\"UTF-8\"?><root>日本語 &amp; O'Reilly</root>",
						doc);
				st.addBatch();
				st.setInt(1, 2);
				handler.setObject(st, 2, null, doc);
				st.addBatch();
				assertEquals(2, st.executeBatch().length);
			}
			f.connection.commit();
			try (var st = f.connection.createStatement();
					var rs = st.executeQuery("SELECT " + handler.readExpression("DOC", doc) + " FROM "
							+ f.name("XML_JDBC") + " ORDER BY ID")) {
				assertTrue(rs.next());
				String xml = (String) handler.getObject(rs, 1, doc);
				assertTrue(xml.contains("日本語"));
				assertTrue(xml.contains("&amp;"));
				assertTrue(rs.next());
				assertNull(handler.getObject(rs, 1, doc));
			}
			f.execute("DELETE FROM " + f.name("XML_JDBC"));
			f.connection.rollback();
			assertEquals(2, f.scalar("SELECT COUNT(*) FROM " + f.name("XML_JDBC")));
		}
	}

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
	void lockRecoveryAndNativeDefaultAlterPreserveRows() throws Exception {
		try (var f = new Fixture()) {
			var t = f.table("ALTER_NATIVE");
			t.getSpecifics().put("hirdb.ENQ_RESOURCE_SIZE", "P");
			t.getColumns().add(new Column("N").setDataType(DataType.INT).setNotNull(true));
			var b = new Column("B").setDataType(DataType.BLOB).setLength(1024);
			b.getSpecifics().put("hirdb.LOB_RDAREA", "RLOB1");
			t.getColumns().add(b);
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			f.connection.setAutoCommit(false);
			f.execute("INSERT INTO " + f.name("ALTER_NATIVE") + " (ID,N) VALUES (1,7)");
			f.connection.commit();
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(t.getName());
			var original = reader.getAllFull(f.connection).getFirst();
			var target = original.clone();
			target.getSpecifics().put("hirdb.ENQ_RESOURCE_SIZE", "R");
			target.getColumns().get("N").getSpecifics().put("hirdb.DEFAULT_COLUMN", "Y");
			target.getColumns().get("B").getSpecifics().put("hirdb.RECOVERY_TYPE", "P");
			f.connection.rollback();
			for (var op : f.dialect.createSqlFactoryRegistry().getSqlFactory(original, SqlType.ALTER)
					.createDiffSql(original.diff(target)))
				f.execute(op.getSqlText());
			var loaded = reader.getAllFull(f.connection).getFirst();
			assertEquals("R", loaded.getSpecifics().get("hirdb.ENQ_RESOURCE_SIZE"));
			assertEquals("P", loaded.getColumns().get("B").getSpecifics().get("hirdb.RECOVERY_TYPE"));
			assertEquals("Y", loaded.getColumns().get("N").getSpecifics().get("hirdb.DEFAULT_COLUMN"));
			f.execute("INSERT INTO " + f.name("ALTER_NATIVE") + " (ID) VALUES (2)");
			assertEquals(7, f.scalar("SELECT N FROM " + f.name("ALTER_NATIVE") + " WHERE ID=1"));
			assertEquals(0, f.scalar("SELECT N FROM " + f.name("ALTER_NATIVE") + " WHERE ID=2"));
			f.connection.commit();
			var page = loaded.clone();
			page.getSpecifics().put("hirdb.ENQ_RESOURCE_SIZE", "P");
			for (var op : f.dialect.createSqlFactoryRegistry().getSqlFactory(loaded, SqlType.ALTER)
					.createDiffSql(loaded.diff(page)))
				f.execute(op.getSqlText());
			assertEquals("P", reader.getAllFull(f.connection).getFirst().getSpecifics().get("hirdb.ENQ_RESOURCE_SIZE"));
		}
	}

	@Test
	void dividedClusterAndPrimaryClusterLayoutsRecreateAndEnforceKeys() throws Exception {
		try (var f = new Fixture()) {
			for (int kind = 0; kind < 3; kind++) {
				var t = f.table("DIV_CLUSTER_" + kind);
				t.getColumns().add(new Column("V").setDataType(DataType.INT).setNotNull(true));
				var layout = new Partitioning(PartitioningType.Range);
				layout.getPartitioningColumns().add("ID");
				layout.getPartitions().add(new Partition("P1").setTableSpaceName("RDDATA10").setHighValue("100")
						.setHighValueInclusive(true));
				layout.getPartitions().add(new Partition("P2").setTableSpaceName("SIUSER11").setHighValue("MAXVALUE"));
				t.setPartitioning(layout);
				if (kind == 2) {
					var key = new UniqueConstraint("PK").setPrimaryKey(true).setIndexType(IndexType.Clustered);
					key.getColumns().add("ID");
					key.getColumns().add("V");
					key.getSpecifics().putAll(
							Map.of("hirdb.RDAREA_PARTITION.1", "RDDATA10", "hirdb.RDAREA_PARTITION.2", "SIUSER11"));
					t.getConstraints().add(key);
				} else {
					var index = new Index("CLUSTER").setIndexType(IndexType.Clustered).setUnique(kind == 1);
					index.getColumns().add("ID");
					index.getColumns().add("V");
					index.setPartitioning(new Partitioning());
					index.getPartitioning().getPartitions().add(new Partition("P1").setTableSpaceName("RDDATA10"));
					index.getPartitioning().getPartitions().add(new Partition("P2").setTableSpaceName("SIUSER11"));
					t.getIndexes().add(index);
				}
				f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
				var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
				reader.setSchemaName(f.schema);
				reader.setObjectName(t.getName());
				var loaded = reader.getAllFull(f.connection).getFirst();
				if (kind == 2)
					assertEquals("SIUSER11", loaded.getConstraints().getPrimaryKeyConstraint().getSpecifics()
							.get("hirdb.RDAREA_PARTITION.2"));
				else
					assertEquals("SIUSER11", loaded.getIndexes().getFirst().getPartitioning().getPartitions().getLast()
							.getTableSpaceName());
				f.execute(f.sql(t, SqlType.DROP));
				f.execute(f.sql(loaded, SqlType.CREATE));
				String name = f.schema + "." + t.getName();
				for (int id : new int[] { 99, 100, 101 })
					f.execute("INSERT INTO " + name + " VALUES (" + id + ",7)");
				f.connection.commit();
				if (kind > 0) {
					assertThrows(SQLException.class, () -> f.execute("INSERT INTO " + name + " VALUES (100,7)"));
					f.connection.rollback();
				} else
					f.execute("INSERT INTO " + name + " VALUES (100,7)");
				assertEquals(kind == 0 ? 4 : 3, f.scalar("SELECT COUNT(*) FROM " + name));
				f.connection.rollback();
			}
		}
	}

	@Test
	void dividedXmlPluginIndexRecreatesAndSearchesBothLobAreas() throws Exception {
		Assumptions.assumeTrue(
				System.getenv("HIRDB_XML_PARTITION_RDAREA_1") != null
						&& System.getenv("HIRDB_XML_PARTITION_RDAREA_2") != null,
				"Requires two sufficiently sized dedicated XML index LOB areas");

		String first = required("HIRDB_XML_PARTITION_RDAREA_1"), area = required("HIRDB_XML_PARTITION_RDAREA_2");
		assertTrue(first.matches("SQLAPP_HIRDB_[A-Z0-9_]+"));
		assertTrue(area.matches("SQLAPP_HIRDB_[A-Z0-9_]+"));
		assertNotEquals(first, area);
		try (var f = new Fixture()) {
			var t = f.table("DIV_XML");
			t.getColumns().add(new Column("DOC").setDataType(DataType.SQLXML));
			var p = new Partitioning(PartitioningType.Range);
			p.getPartitioningColumns().add("ID");
			p.getPartitions().add(
					new Partition("P1").setTableSpaceName("RDDATA10").setHighValue("100").setHighValueInclusive(true));
			p.getPartitions().add(new Partition("P2").setTableSpaceName("SIUSER11").setHighValue("MAXVALUE"));
			t.setPartitioning(p);
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			var index = new Index("SQLAPP_HIRDB_DIV_XML_IX").setIndexType(IndexType.Xml);
			index.getColumns().add("DOC");
			index.getSpecifics().put("hirdb.PLUGIN_DESCRIPTION", "SAMECASE=ON");
			index.setPartitioning(new Partitioning());
			index.getPartitioning().getPartitions().add(new Partition("P1").setTableSpaceName(first));
			index.getPartitioning().getPartitions().add(new Partition("P2").setTableSpaceName(area));
			t.getIndexes().add(index);
			f.execute(f.sql(index, SqlType.CREATE));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(t.getName());
			var loaded = reader.getAllFull(f.connection).getFirst().getIndexes().getFirst();
			assertEquals(IndexType.Xml, loaded.getIndexType());
			assertEquals(area, loaded.getPartitioning().getPartitions().getLast().getTableSpaceName());
			f.execute(f.sql(loaded, SqlType.DROP));
			f.execute(f.sql(loaded, SqlType.CREATE));
			String xml = "<?xml version=\"1.0\" encoding=\"" + required("HIRDB_XML_ENCODING")
					+ "\"?><root><item>hello</item></root>";
			for (int id : new int[] { 99, 100, 101 })
				f.execute("INSERT INTO " + f.name("DIV_XML") + " VALUES (" + id + ","
						+ f.dialect.getSqlValueDefinition(t.getColumns().get("DOC"), xml) + ")");
			assertEquals(3, f.scalar("SELECT COUNT(*) FROM " + f.name("DIV_XML")
					+ " WHERE XMLEXISTS('/root/item' PASSING BY VALUE DOC)"));
			f.connection.commit();
		}
	}

	@Test
	void partitionedNestedUdtLobRecreatesAndPreservesBoundaryBytes() throws Exception {
		Assumptions.assumeTrue(System.getenv("HIRDB_PARTITION_LOB_RDAREA") != null);
		String area = required("HIRDB_PARTITION_LOB_RDAREA");
		assertEquals("SQLAPP_HIRDB_LOB2", area);
		try (var f = new Fixture()) {
			var inner = new Type("SQLAPP_HIRDB_PART_IN").setSchemaName(f.schema);
			inner.getSpecifics().put("hirdb.CONSTRUCTOR_VISIBILITY", "PUBLIC");
			var blob = new TypeColumn("B").setDataType(DataType.BLOB).setLength(1024);
			blob.getSpecifics().put("hirdb.ENCAPSULATION_LEVEL", "PUBLIC");
			inner.getColumns().add(blob);
			var outer = new Type("SQLAPP_HIRDB_PART_OUT").setSchemaName(f.schema);
			outer.getSpecifics().put("hirdb.CONSTRUCTOR_VISIBILITY", "PUBLIC");
			var a = new TypeColumn("A").setDataType(DataType.OTHER);
			a.getSpecifics().putAll(Map.of("hirdb.UDT_OWNER", f.schema, "hirdb.UDT_NAME", inner.getName(),
					"hirdb.ENCAPSULATION_LEVEL", "PUBLIC"));
			outer.getColumns().add(a);
			f.create(f.sql(inner, SqlType.CREATE), f.sql(inner, SqlType.DROP));
			f.create(f.sql(outer, SqlType.CREATE), f.sql(outer, SqlType.DROP));
			var t = f.table("PART_UDT");
			var layout = new Partitioning(PartitioningType.Range);
			layout.getPartitioningColumns().add("ID");
			layout.getPartitions().add(
					new Partition("P1").setTableSpaceName("RDDATA10").setHighValue("100").setHighValueInclusive(true));
			layout.getPartitions().add(new Partition("P2").setTableSpaceName("SIUSER11").setHighValue("MAXVALUE"));
			t.setPartitioning(layout);
			var v = new Column("V").setDataType(DataType.STRUCT).setDataTypeName(outer.getName());
			v.getSpecifics().putAll(Map.of("hirdb.UDT_OWNER", f.schema, "hirdb.UDT_NAME", outer.getName(),
					"hirdb.LOB_ATTRIBUTE_PARTITION.A..B.1", "RLOB1", "hirdb.LOB_ATTRIBUTE_PARTITION.A..B.2", area));
			t.getColumns().add(v);
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(t.getName());
			var loaded = reader.getAllFull(f.connection).getFirst();
			assertEquals(area, loaded.getColumns().get("V").getSpecifics().get("hirdb.LOB_ATTRIBUTE_PARTITION.A..B.2"));
			f.execute(f.sql(t, SqlType.DROP));
			f.execute(f.sql(loaded, SqlType.CREATE));
			for (int id : new int[] { 99, 100, 101 }) {
				f.execute("INSERT INTO " + f.name("PART_UDT") + " VALUES (" + id + "," + f.name("PART_OUT") + "())");
				f.execute("UPDATE " + f.name("PART_UDT") + " SET V..A=" + f.name("PART_IN") + "() WHERE ID=" + id);
				try (var st = f.connection
						.prepareStatement("UPDATE " + f.name("PART_UDT") + " SET V..A..B=? WHERE ID=?")) {
					st.setBytes(1, new byte[] { 0, (byte) id, -1 });
					st.setInt(2, id);
					assertEquals(1, st.executeUpdate());
				}
			}
			f.connection.commit();
			try (var st = f.connection.createStatement();
					var rs = st.executeQuery("SELECT ID,V..A..B FROM " + f.name("PART_UDT") + " ORDER BY ID")) {
				for (int id : new int[] { 99, 100, 101 }) {
					assertTrue(rs.next());
					assertEquals(id, rs.getInt(1));
					assertArrayEquals(new byte[] { 0, (byte) id, -1 }, rs.getBytes(2));
				}
				assertFalse(rs.next());
			}
		}
	}

	@Test
	void dividedBlobAndRangePrimaryKeyRecreateWithBoundaryBytes() throws Exception {
		Assumptions.assumeTrue(System.getenv("HIRDB_PARTITION_LOB_RDAREA") != null);
		String area = required("HIRDB_PARTITION_LOB_RDAREA");
		assertEquals("SQLAPP_HIRDB_LOB2", area);
		try (var f = new Fixture()) {
			var t = f.table("DIV_LOB");
			var layout = new Partitioning(PartitioningType.Range);
			layout.getPartitioningColumns().add("ID");
			layout.getPartitions().add(
					new Partition("P1").setTableSpaceName("RDDATA10").setHighValue("100").setHighValueInclusive(true));
			layout.getPartitions().add(new Partition("P2").setTableSpaceName("SIUSER11").setHighValue("MAXVALUE"));
			t.setPartitioning(layout);
			var b = new Column("B").setDataType(DataType.BLOB).setLength(1024);
			b.getSpecifics().putAll(Map.of("hirdb.LOB_PARTITION.1", "RLOB1", "hirdb.LOB_PARTITION.2", area));
			t.getColumns().add(b);
			var key = new UniqueConstraint("PK").setPrimaryKey(true);
			key.getColumns().add("ID");
			key.getSpecifics()
					.putAll(Map.of("hirdb.RDAREA_PARTITION.1", "RDDATA10", "hirdb.RDAREA_PARTITION.2", "SIUSER11"));
			t.getConstraints().add(key);
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(t.getName());
			var actual = reader.getAllFull(f.connection).getFirst();
			assertEquals(area, actual.getColumns().get("B").getSpecifics().get("hirdb.LOB_PARTITION.2"));
			f.execute(f.sql(t, SqlType.DROP));
			f.execute(f.sql(actual, SqlType.CREATE));
			for (int id : new int[] { 99, 100, 101 })
				try (var st = f.connection.prepareStatement("INSERT INTO " + f.name("DIV_LOB") + " VALUES (?,?)")) {
					st.setInt(1, id);
					st.setBytes(2, new byte[] { (byte) id, 0, -1 });
					assertEquals(1, st.executeUpdate());
				}
			f.connection.commit();
			try (var st = f.connection.createStatement();
					var rs = st.executeQuery("SELECT ID,B FROM " + f.name("DIV_LOB") + " ORDER BY ID")) {
				for (int id : new int[] { 99, 100, 101 }) {
					assertTrue(rs.next());
					assertEquals(id, rs.getInt(1));
					assertArrayEquals(new byte[] { (byte) id, 0, -1 }, rs.getBytes(2));
				}
				assertFalse(rs.next());
			}
			assertThrows(SQLException.class,
					() -> f.execute("INSERT INTO " + f.name("DIV_LOB") + " (ID) VALUES (100)"));
		}
	}

	@Test
	void privateRdAreaPrivilegesGrantReadAndRevoke() throws Exception {
		Assumptions.assumeTrue(System.getenv("HIRDB_PRIVATE_RDAREA") != null);
		String area = required("HIRDB_PRIVATE_RDAREA");
		assertEquals("SQLAPP_HIRDB_LOB2", area);
		try (var f = new Fixture()) {
			var user = new User("SQLAPPHIRDBRD").setPassword("SQLAPP" + java.util.UUID.randomUUID().toString()
					.replace("-", "").substring(0, 12).toUpperCase(java.util.Locale.ROOT));
			assertEquals(0, f.scalar("SELECT COUNT(*) FROM MASTER.SQL_USERS WHERE USER_ID='SQLAPPHIRDBRD'"));
			f.create(f.sql(user, SqlType.CREATE), f.sql(user, SqlType.DROP));
			var areaRight = f.dialect.createRdAreaPrivilege(area, user.getName());
			f.execute(f.sql(areaRight, SqlType.GRANT));
			var areaReader = f.dialect.getCatalogReader().getObjectPrivilegeReader();
			assertTrue(areaReader.getAll(f.connection).stream().anyMatch(v -> "RDAREA".equals(v.getPrivilege())
					&& area.equals(v.getObjectName()) && user.getName().equals(v.getGranteeName())));
			f.execute(f.sql(areaRight, SqlType.REVOKE));
			assertFalse(areaReader.getAll(f.connection).stream().anyMatch(v -> "RDAREA".equals(v.getPrivilege())
					&& area.equals(v.getObjectName()) && user.getName().equals(v.getGranteeName())));
		}
	}

	@Test
	void compositeHashAndDividedPrimaryKeyRecreateAndEnforceUniqueness() throws Exception {
		try (var f = new Fixture()) {
			var t = f.table("MULTI_HASH");
			t.getSpecifics().put("hirdb.FIX_HASH", "Y");
			t.getColumns().add(new Column("V").setDataType(DataType.INT).setNotNull(true));
			var p = new Partitioning(PartitioningType.Hash);
			p.getPartitioningColumns().add("ID");
			p.getPartitioningColumns().add("V");
			p.getPartitions().add(new Partition("P1").setTableSpaceName("RDDATA10"));
			p.getPartitions().add(new Partition("P2").setTableSpaceName("SIUSER11"));
			t.setPartitioning(p);
			var key = new UniqueConstraint("PK").setPrimaryKey(true);
			key.getColumns().add("ID");
			key.getColumns().add("V");
			key.getSpecifics()
					.putAll(Map.of("hirdb.RDAREA_PARTITION.1", "RDDATA10", "hirdb.RDAREA_PARTITION.2", "SIUSER11"));
			t.getConstraints().add(key);
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(t.getName());
			var actual = reader.getAllFull(f.connection).getFirst();
			assertEquals(List.of("ID", "V"),
					actual.getPartitioning().getPartitioningColumns().stream().map(ReferenceColumn::getName).toList());
			assertEquals("SIUSER11",
					actual.getConstraints().getPrimaryKeyConstraint().getSpecifics().get("hirdb.RDAREA_PARTITION.2"));
			f.execute(f.sql(t, SqlType.DROP));
			f.execute(f.sql(actual, SqlType.CREATE));
			f.execute("INSERT INTO " + f.name("MULTI_HASH") + " VALUES (1,2)");
			f.connection.commit();
			assertThrows(SQLException.class, () -> f.execute("INSERT INTO " + f.name("MULTI_HASH") + " VALUES (1,2)"));
			f.connection.rollback();
			f.execute("INSERT INTO " + f.name("MULTI_HASH") + " VALUES (1,3)");
			assertEquals(2, f.scalar("SELECT COUNT(*) FROM " + f.name("MULTI_HASH")));
		}
	}

	@Test
	void nestedLobAttributePathsRecreateAndPreserveBytes() throws Exception {
		try (var f = new Fixture()) {
			var inner = new Type("SQLAPP_HIRDB_NEST_IN").setSchemaName(f.schema);
			inner.getSpecifics().put("hirdb.CONSTRUCTOR_VISIBILITY", "PUBLIC");
			var blob = new TypeColumn("B").setDataType(DataType.BLOB).setLength(1024);
			blob.getSpecifics().put("hirdb.ENCAPSULATION_LEVEL", "PUBLIC");
			inner.getColumns().add(blob);
			var outer = new Type("SQLAPP_HIRDB_NEST_OUT").setSchemaName(f.schema);
			outer.getSpecifics().put("hirdb.CONSTRUCTOR_VISIBILITY", "PUBLIC");
			var a = new TypeColumn("A").setDataType(DataType.OTHER);
			a.getSpecifics().putAll(Map.of("hirdb.UDT_OWNER", f.schema, "hirdb.UDT_NAME", inner.getName(),
					"hirdb.ENCAPSULATION_LEVEL", "PUBLIC"));
			outer.getColumns().add(a);
			f.create(f.sql(inner, SqlType.CREATE), f.sql(inner, SqlType.DROP));
			f.create(f.sql(outer, SqlType.CREATE), f.sql(outer, SqlType.DROP));
			var t = f.table("NEST_LOB");
			var v = new Column("V").setDataType(DataType.STRUCT).setDataTypeName(outer.getName());
			v.getSpecifics().putAll(Map.of("hirdb.UDT_OWNER", f.schema, "hirdb.UDT_NAME", outer.getName(),
					"hirdb.LOB_ATTRIBUTE.A..B", "RLOB1"));
			t.getColumns().add(v);
			f.create(f.sql(t, SqlType.CREATE), f.sql(t, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(t.getName());
			var loaded = reader.getAllFull(f.connection).getFirst();
			assertEquals("RLOB1", loaded.getColumns().get("V").getSpecifics().get("hirdb.LOB_ATTRIBUTE.A..B"));
			f.execute(f.sql(t, SqlType.DROP));
			f.execute(f.sql(loaded, SqlType.CREATE));
			f.execute("INSERT INTO " + f.name("NEST_LOB") + " VALUES (1," + f.name("NEST_OUT") + "())");
			f.execute("UPDATE " + f.name("NEST_LOB") + " SET V..A=" + f.name("NEST_IN") + "() WHERE ID=1");
			byte[] bytes = { 0, 7, -1 };
			try (var st = f.connection.prepareStatement("UPDATE " + f.name("NEST_LOB") + " SET V..A..B=? WHERE ID=1")) {
				st.setBytes(1, bytes);
				assertEquals(1, st.executeUpdate());
			}
			try (var st = f.connection.createStatement();
					var rs = st.executeQuery("SELECT V..A..B FROM " + f.name("NEST_LOB"))) {
				assertTrue(rs.next());
				assertArrayEquals(bytes, rs.getBytes(1));
			}
		}
	}

	@Test
	void rangeAndHashPartitionedIndexesRecreate() throws Exception {
		try (var f = new Fixture()) {
			for (var kind : List.of(PartitioningType.Range, PartitioningType.Hash)) {
				var table = f.table("DIV_" + kind.name().toUpperCase(java.util.Locale.ROOT));
				var layout = new Partitioning(kind);
				layout.getPartitioningColumns().add("ID");
				layout.getPartitions().add(new Partition("P1").setTableSpaceName("RDDATA10")
						.setHighValue(kind == PartitioningType.Range ? "100" : null).setHighValueInclusive(true));
				layout.getPartitions().add(new Partition("P2").setTableSpaceName("SIUSER11")
						.setHighValue(kind == PartitioningType.Range ? "MAXVALUE" : null));
				table.setPartitioning(layout);
				f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
				var index = new Index("SQLAPP_HIRDB_DIV_IX_" + kind.name().toUpperCase(java.util.Locale.ROOT));
				index.getColumns().add("ID");
				index.setPartitioning(new Partitioning());
				index.getPartitioning().getPartitions().add(new Partition("P1").setTableSpaceName("RDDATA10"));
				index.getPartitioning().getPartitions().add(new Partition("P2").setTableSpaceName("SIUSER11"));
				table.getIndexes().add(index);
				f.execute(f.sql(index, SqlType.CREATE));
				var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
				reader.setSchemaName(f.schema);
				reader.setObjectName(table.getName());
				var actual = reader.getAllFull(f.connection).getFirst();
				assertEquals(kind, actual.getPartitioning().getPartitioningType());
				var loaded = actual.getIndexes().getFirst();
				assertEquals(List.of("RDDATA10", "SIUSER11"),
						loaded.getPartitioning().getPartitions().stream().map(Partition::getTableSpaceName).toList());
				f.execute(f.sql(loaded, SqlType.DROP));
				f.execute(f.sql(loaded, SqlType.CREATE));
				for (int value : new int[] { 99, 100, 101, 999 })
					f.execute("INSERT INTO " + f.schema + "." + table.getName() + " VALUES (" + value + ")");
				assertEquals(4, f.scalar("SELECT COUNT(*) FROM " + f.schema + "." + table.getName()));
				f.connection.rollback();
			}
		}
	}

	@Test
	void inheritedAndLobAttributeTypesRecreateAndStoreBytes() throws Exception {
		try (var f = new Fixture()) {
			var parent = new Type("SQLAPP_HIRDB_PARENT_T").setSchemaName(f.schema);
			parent.getSpecifics().put("hirdb.CONSTRUCTOR_VISIBILITY", "PUBLIC");
			var a = new TypeColumn("A").setDataType(DataType.INT);
			a.getSpecifics().put("hirdb.ENCAPSULATION_LEVEL", "PUBLIC");
			parent.getColumns().add(a);
			var child = new Type("SQLAPP_HIRDB_CHILD_T").setSchemaName(f.schema);
			child.getSpecifics().putAll(Map.of("hirdb.SOURCE_SCHEMA", f.schema, "hirdb.SOURCE_NAME", parent.getName(),
					"hirdb.CONSTRUCTOR_VISIBILITY", "PUBLIC"));
			var b = new TypeColumn("B").setDataType(DataType.BLOB).setLength(1024);
			b.getSpecifics().put("hirdb.ENCAPSULATION_LEVEL", "PUBLIC");
			child.getColumns().add(b);
			f.create(f.sql(parent, SqlType.CREATE), f.sql(parent, SqlType.DROP));
			f.create(f.sql(child, SqlType.CREATE), f.sql(child, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTypeReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(child.getName());
			var actual = reader.getAllFull(f.connection).getFirst();
			assertEquals(parent.getName(), actual.getSpecifics().get("hirdb.SOURCE_NAME"));
			assertEquals(1, actual.getColumns().size());
			assertEquals(DataType.BLOB, actual.getColumns().getFirst().getDataType());
			f.execute(f.sql(child, SqlType.DROP));
			f.execute(f.sql(actual, SqlType.CREATE));
			var table = f.table("LOB_UDT");
			var v = new Column("V").setDataType(DataType.STRUCT).setDataTypeName(child.getName());
			v.getSpecifics().putAll(Map.of("hirdb.UDT_OWNER", f.schema, "hirdb.UDT_NAME", child.getName(),
					"hirdb.LOB_ATTRIBUTE.B", "RLOB1", "hirdb.RECOVERY_TYPE", "A"));
			table.getColumns().add(v);
			f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
			var tr = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			tr.setSchemaName(f.schema);
			tr.setObjectName(table.getName());
			var loaded = tr.getAllFull(f.connection).getFirst();
			assertEquals("RLOB1", loaded.getColumns().get("V").getSpecifics().get("hirdb.LOB_ATTRIBUTE.B"));
			f.execute(f.sql(table, SqlType.DROP));
			f.execute(f.sql(loaded, SqlType.CREATE));
			f.execute("INSERT INTO " + f.name("LOB_UDT") + " VALUES (1," + f.name("CHILD_T") + "())");
			byte[] bytes = new byte[] { 0, 1, 2, 127, -1 };
			try (var st = f.connection.prepareStatement("UPDATE " + f.name("LOB_UDT") + " SET V..B=? WHERE ID=1")) {
				st.setBytes(1, bytes);
				assertEquals(1, st.executeUpdate());
			}
			try (var st = f.connection.createStatement();
					var rs = st.executeQuery("SELECT V..B FROM " + f.name("LOB_UDT"))) {
				assertTrue(rs.next());
				assertArrayEquals(bytes, rs.getBytes(1));
			}
			f.connection.commit();
		}
	}

	@Test
	void dedicatedUserRightsAndTableAccessAreEnforced() throws Exception {
		try (var f = new Fixture()) {
			var user = new User("SQLAPPHIRDBAUTH").setPassword("SQLAPP" + java.util.UUID.randomUUID().toString()
					.replace("-", "").substring(0, 12).toUpperCase(java.util.Locale.ROOT));
			assertEquals(0, f.scalar("SELECT COUNT(*) FROM MASTER.SQL_USERS WHERE USER_ID='SQLAPPHIRDBAUTH'"));
			f.create(f.sql(user, SqlType.CREATE), f.sql(user, SqlType.DROP));
			f.cleanup.push("REVOKE DBA FROM SQLAPPHIRDBAUTH");
			for (String right : List.of("SCHEMA", "DBA")) {
				var grant = new UserPrivilege().setGranteeName(user.getName()).setPrivilege(right)
						.setState(PrivilegeState.Grant);
				f.execute(f.sql(grant, SqlType.GRANT));
				var reader = f.dialect.getCatalogReader().getUserPrivilegeReader();
				reader.setUserName(user.getName());
				assertTrue(reader.getAll(f.connection).stream().anyMatch(p -> right.equals(p.getPrivilege())));
				var ur = f.dialect.getCatalogReader().getUserReader();
				ur.setObjectName(user.getName());
				var metadata = ur.getAll(f.connection);
				assertEquals(1, metadata.size());
				assertNull(metadata.getFirst().getPassword());
				assertEquals(right.equals("DBA"), metadata.getFirst().isAdmin());
				f.execute(f.sql(grant, SqlType.REVOKE));
				assertFalse(reader.getAll(f.connection).stream().anyMatch(p -> right.equals(p.getPrivilege())));
			}
			var table = f.table("AUTH_T");
			f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
			f.execute("INSERT INTO " + f.name("AUTH_T") + " VALUES (7)");
			f.connection.commit();
			var grant = f.dialect.createTablePrivilege(f.schema, table.getName(), user.getName(), "SELECT");
			f.execute(f.sql(grant, SqlType.GRANT));
			try (var c = DriverManager.getConnection(required("HIRDB_JDBC_URL"), user.getName(), user.getPassword());
					var st = c.createStatement();
					var rs = st.executeQuery("SELECT ID FROM " + f.name("AUTH_T"))) {
				assertTrue(rs.next());
				assertEquals(7, rs.getInt(1));
			}
			f.execute(f.sql(grant, SqlType.REVOKE));
			try (var c = DriverManager.getConnection(required("HIRDB_JDBC_URL"), user.getName(), user.getPassword());
					var st = c.createStatement()) {
				assertThrows(SQLException.class, () -> st.executeQuery("SELECT ID FROM " + f.name("AUTH_T")));
			}
		}
	}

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
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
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
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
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
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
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
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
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
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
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
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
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
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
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
					+ f.dialect.getSqlValueDefinition(array, new int[] { 10, 20, 30 }) + ")");
			assertEquals(20, f.scalar("SELECT VALS[2] FROM " + f.name("ARRAY_T")));
			f.connection.commit();
			var widened = actual.clone();
			widened.getColumns().get("VALS").setArrayDimensionUpperBound(5);
			for (var operation : f.dialect.createSqlFactoryRegistry().getSqlFactory(actual, SqlType.ALTER)
					.createDiffSql(actual.diff(widened)))
				f.execute(operation.getSqlText());
			f.execute("INSERT INTO " + f.name("ARRAY_T") + " VALUES(2," + f.dialect
					.getSqlValueDefinition(widened.getColumns().get("VALS"), new int[] { 10, 20, 30, 40, 50 }) + ")");
			assertEquals(50, f.scalar("SELECT VALS[5] FROM " + f.name("ARRAY_T") + " WHERE ID=2"));
			f.connection.commit();
		}
	}

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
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
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
	void temporaryTablesRecreateWithBothLifetimes() throws Exception {
		verifyTemporaryTables(false);
	}

	@Test
	void excludedValueIndexesRecreateAndPreserveNullQueries() throws Exception {
		try (var f = new Fixture()) {
			var table = f.table("EXCEPT_T");
			table.getColumns().add(new Column("A").setDataType(DataType.INT));
			table.getColumns().add(new Column("B").setDataType(DataType.INT));
			f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
			var index = new Index("SQLAPP_HIRDB_EXCEPT_IX");
			index.getColumns().add("A");
			index.getColumns().add("B");
			index.getSpecifics().put("hirdb.EXCEPT_VALUES", "Y");
			table.getIndexes().add(index);
			f.execute(f.sql(index, SqlType.CREATE));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(table.getName());
			var actual = reader.getAllFull(f.connection).getFirst();
			var loaded = actual.getIndexes().get(index.getName());
			assertEquals("Y", loaded.getSpecifics().get("hirdb.EXCEPT_VALUES"));
			assertEquals("1", loaded.getSpecifics().get("hirdb.N_EXCEPT_VALUES"));
			f.connection.rollback();
			f.execute(f.sql(loaded, SqlType.DROP));
			f.execute(f.sql(loaded, SqlType.CREATE));
			f.execute("INSERT INTO " + f.name("EXCEPT_T") + " VALUES(1,NULL,NULL)");
			f.execute("INSERT INTO " + f.name("EXCEPT_T") + " VALUES(2,10,NULL)");
			assertEquals(1, f.scalar("SELECT COUNT(*) FROM " + f.name("EXCEPT_T") + " WHERE A IS NULL AND B IS NULL"));
			assertEquals(1, f.scalar("SELECT COUNT(*) FROM " + f.name("EXCEPT_T") + " WHERE A=10"));
			f.connection.commit();
		}
	}

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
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
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
	void temporaryTablesRespectCommitLifetime() throws Exception {
		Assumptions.assumeTrue("true".equals(System.getenv("HIRDB_ALLOW_TEMPORARY_DATA")),
				"Requires an existing temporary-table RD area; DDL alone does not require one");
		verifyTemporaryTables(true);
	}

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
	void temporaryIndexesRecreateAndEnforceUniqueness() throws Exception {
		Assumptions.assumeTrue("true".equals(System.getenv("HIRDB_ALLOW_TEMPORARY_DATA")));
		try (var f = new Fixture()) {
			var table = f.table("TMP_INDEX").setTableType(Table.TableType.Temporary);
			table.getSpecifics().put("hirdb.TMP_COMMIT_ROWS", "P");
			table.getColumns().add(new Column("V").setDataType(DataType.INT));
			var unique = new Index("SQLAPP_HIRDB_TMP_UNQ").setUnique(true);
			unique.getColumns().add(new ReferenceColumn("ID").setOrder(Order.Desc));
			unique.getColumns().add("V");
			table.getIndexes().add(unique);
			var nullable = new Index("SQLAPP_HIRDB_TMP_NULL");
			nullable.getColumns().add("V");
			nullable.getSpecifics().put("hirdb.EXCEPT_VALUES", "Y");
			table.getIndexes().add(nullable);
			var registry = f.dialect.createSqlFactoryRegistry();
			var operations = registry.createSql(table, SqlType.CREATE);
			f.create(operations.getFirst().getSqlText(), f.sql(table, SqlType.DROP));
			for (var operation : operations.subList(1, operations.size()))
				f.execute(operation.getSqlText());
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(table.getName());
			var actual = reader.getAllFull(f.connection).getFirst();
			assertEquals(2, actual.getIndexes().size());
			assertTrue(actual.getIndexes().get(unique.getName()).isUnique());
			assertNull(actual.getIndexes().get(unique.getName()).getTableSpaceName());
			assertEquals(Order.Desc, actual.getIndexes().get(unique.getName()).getColumns().getFirst().getOrder());
			assertEquals("Y", actual.getIndexes().get(nullable.getName()).getSpecifics().get("hirdb.EXCEPT_VALUES"));
			f.connection.rollback();
			f.execute(f.sql(table, SqlType.DROP));
			for (var operation : registry.createSql(actual, SqlType.CREATE))
				f.execute(operation.getSqlText());
			try (var data = new Fixture()) {
				data.connection.setAutoCommit(false);
				data.execute("INSERT INTO " + f.name("TMP_INDEX") + " VALUES(1,10)");
				assertThrows(SQLException.class,
						() -> data.execute("INSERT INTO " + f.name("TMP_INDEX") + " VALUES(1,10)"));
				data.connection.rollback();
				data.execute("INSERT INTO " + f.name("TMP_INDEX") + " VALUES(2,20)");
				data.connection.commit();
				assertEquals(20, data.scalar("SELECT V FROM " + f.name("TMP_INDEX") + " WHERE ID=2"));
				data.connection.rollback();
			}
		}
	}

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
	void temporaryPrimaryKeysRecreateAndRejectDuplicateRows() throws Exception {
		Assumptions.assumeTrue("true".equals(System.getenv("HIRDB_ALLOW_TEMPORARY_DATA")));
		try (var f = new Fixture()) {
			var table = f.table("TMP_PK").setTableType(Table.TableType.Temporary);
			table.getSpecifics().put("hirdb.TMP_COMMIT_ROWS", "P");
			var key = new UniqueConstraint("IGNORED").setPrimaryKey(true);
			key.getColumns().add("ID");
			table.getConstraints().add(key);
			f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(table.getName());
			var actual = reader.getAllFull(f.connection).getFirst();
			var loaded = actual.getConstraints().getPrimaryKeyConstraint();
			assertNotNull(loaded);
			assertEquals("ID", loaded.getColumns().getFirst().getName());
			assertNull(loaded.getSpecifics().get("hirdb.RDAREA_NAME"));
			f.connection.rollback();
			f.execute(f.sql(table, SqlType.DROP));
			f.execute(f.sql(actual, SqlType.CREATE));
			try (var data = new Fixture()) {
				data.connection.setAutoCommit(false);
				data.execute("INSERT INTO " + f.name("TMP_PK") + " VALUES(1)");
				data.connection.commit();
				assertThrows(SQLException.class, () -> data.execute("INSERT INTO " + f.name("TMP_PK") + " VALUES(1)"));
				data.connection.rollback();
				assertEquals(1, data.scalar("SELECT COUNT(*) FROM " + f.name("TMP_PK")));
				data.connection.rollback();
			}
		}
	}

	@Test
	void physicalTableOptionsRecreateAndPreserveValues() throws Exception {
		Assumptions.assumeTrue("true".equals(System.getenv("HIRDB_ALLOW_TEMPORARY_DATA")));
		try (var f = new Fixture()) {
			for (String mode : List.of("FIX", "FREE", "LOCK", "SUP", "TMP")) {
				var table = f.table("PHY_" + mode);
				table.getColumns()
						.add(new Column("D").setDataType(DataType.DECIMAL).setLength(12).setScale(2).setNotNull(true));
				if (mode.equals("FIX") || mode.equals("TMP")) {
					table.getSpecifics().put("hirdb.FIX_TABLE", "F");
					table.getSpecifics().put("hirdb.FREE_AREA", "0");
					table.getSpecifics().put("hirdb.FREE_PAGE", "0");
				}
				if (mode.equals("TMP")) {
					table.setTableType(Table.TableType.Temporary);
					table.getSpecifics().put("hirdb.TMP_COMMIT_ROWS", "P");
				}
				if (mode.equals("FREE")) {
					table.getSpecifics().put("hirdb.FREE_AREA", "20");
					table.getSpecifics().put("hirdb.FREE_PAGE", "7");
				}
				if (mode.equals("LOCK"))
					table.getSpecifics().put("hirdb.ENQ_RESOURCE_SIZE", "P");
				if (mode.equals("SUP"))
					table.setCompression(true).setCompressionType("SUPPRESS DECIMAL");
				f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
				var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
				reader.setSchemaName(f.schema);
				reader.setObjectName(table.getName());
				var actual = reader.getAllFull(f.connection).getFirst();
				for (String field : table.getSpecifics().keySet())
					assertEquals(table.getSpecifics().get(field), actual.getSpecifics().get(field),
							mode + ": " + field);
				assertEquals(table.isCompression(), actual.isCompression());
				assertEquals(table.getCompressionType(), actual.getCompressionType());
				f.connection.rollback();
				f.execute(f.sql(table, SqlType.DROP));
				f.execute(f.sql(actual, SqlType.CREATE));
				try (var data = new Fixture()) {
					data.connection.setAutoCommit(false);
					data.execute("INSERT INTO " + f.name("PHY_" + mode) + " VALUES(1,12.50)");
					data.connection.commit();
					try (var statement = data.connection.createStatement();
							var rows = statement.executeQuery("SELECT D FROM " + f.name("PHY_" + mode))) {
						assertTrue(rows.next());
						assertEquals(0, new java.math.BigDecimal("12.50").compareTo(rows.getBigDecimal(1)));
					}
					data.connection.rollback();
				}
			}
		}
	}

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
	void physicalIndexOptionsRecreate() throws Exception {
		try (var f = new Fixture()) {
			var table = f.table("PHY_INDEX");
			f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
			var index = new Index("SQLAPP_HIRDB_PHY_IX").setUnique(true);
			index.getColumns().add("ID");
			table.getIndexes().add(index);
			index.getSpecifics().put("hirdb.FREE_AREA", "17");
			index.getSpecifics().put("hirdb.SPLIT_OPT", "U");
			f.execute(f.sql(index, SqlType.CREATE));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(table.getName());
			var loaded = reader.getAllFull(f.connection).getFirst().getIndexes().get(index.getName());
			assertEquals("17", loaded.getSpecifics().get("hirdb.FREE_AREA"));
			assertEquals("U", loaded.getSpecifics().get("hirdb.SPLIT_OPT"));
			f.connection.rollback();
			f.execute(f.sql(loaded, SqlType.DROP));
			f.execute(f.sql(loaded, SqlType.CREATE));
			f.execute("INSERT INTO " + f.name("PHY_INDEX") + " VALUES(1)");
			f.connection.commit();
			assertThrows(SQLException.class, () -> f.execute("INSERT INTO " + f.name("PHY_INDEX") + " VALUES(1)"));
			f.connection.rollback();
			assertEquals(1, f.scalar("SELECT COUNT(*) FROM " + f.name("PHY_INDEX")));
			f.connection.rollback();
		}
	}

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
	void typedJdbcBatchPreservesValuesAndRollback() throws Exception {
		try (var f = new Fixture()) {
			var table = f.table("JDBC_BATCH");
			table.getColumns().add(new Column("TXT").setDataType(DataType.VARCHAR).setLength(100));
			table.getColumns().add(new Column("N").setDataType(DataType.DECIMAL).setLength(38).setScale(12));
			table.getColumns().add(new Column("TS").setDataType(DataType.TIMESTAMP).setLength(6));
			table.getColumns().add(new Column("B").setDataType(DataType.BINARY).setLength(20));
			var primary = new UniqueConstraint("PK").setPrimaryKey(true);
			primary.getColumns().add("ID");
			table.getConstraints().add(primary);
			f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
			f.connection.setAutoCommit(false);
			var number = new java.math.BigDecimal("12345678901234567890.123456789012");
			var time = Timestamp.valueOf("2026-12-12 12:34:56.123456");
			byte[] bytes = { 0, 1, (byte) 255 };
			Object[][] values = { { 1, "日本語 O'Reilly", number, time, bytes }, { 2, null, null, null, null } };
			try (var statement = f.connection
					.prepareStatement("INSERT INTO " + f.name("JDBC_BATCH") + " VALUES(?,?,?,?,?)")) {
				for (var row : values) {
					for (int i = 0; i < table.getColumns().size(); i++) {
						var column = table.getColumns().get(i);
						f.dialect.getDbDataTypes().getDbType(column.getDataType()).getJdbcTypeHandler()
								.setObject(statement, i + 1, row[i], column);
					}
					statement.addBatch();
				}
				var counts = statement.executeBatch();
				assertEquals(2, counts.length);
				for (int count : counts)
					assertTrue(count == 1 || count == Statement.SUCCESS_NO_INFO);
				assertNull(statement.getWarnings());
			}
			f.connection.commit();
			try (var statement = f.connection.createStatement();
					var rows = statement
							.executeQuery("SELECT ID,TXT,N,TS,B FROM " + f.name("JDBC_BATCH") + " ORDER BY ID")) {
				for (var row : values) {
					assertTrue(rows.next());
					for (int i = 0; i < table.getColumns().size(); i++) {
						var column = table.getColumns().get(i);
						var actual = f.dialect.getDbDataTypes().getDbType(column.getDataType()).getJdbcTypeHandler()
								.getObject(rows, i + 1, column);
						if (row[i] instanceof byte[] expected)
							assertArrayEquals(expected, (byte[]) actual);
						else if (row[i] instanceof java.math.BigDecimal expected)
							assertEquals(0, expected.compareTo((java.math.BigDecimal) actual));
						else
							assertEquals(row[i], actual);
					}
				}
				assertFalse(rows.next());
			}
			try (var statement = f.connection
					.prepareStatement("INSERT INTO " + f.name("JDBC_BATCH") + "(ID) VALUES(?)")) {
				statement.setInt(1, 3);
				statement.addBatch();
				statement.setInt(1, 1);
				statement.addBatch();
				assertThrows(SQLException.class, statement::executeBatch);
			}
			f.connection.rollback();
			assertEquals(2, f.scalar("SELECT COUNT(*) FROM " + f.name("JDBC_BATCH")));
			f.connection.rollback();
		}
	}

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
	void nativeColumnDefaultsRecreateAndGenerateCurrentValues() throws Exception {
		try (var f = new Fixture()) {
			var table = f.table("COL_DEFAULT");
			for (var column : List.of(new Column("N").setDataType(DataType.INT),
					new Column("TXT").setDataType(DataType.VARCHAR).setLength(20),
					new Column("D").setDataType(DataType.DATE), new Column("T").setDataType(DataType.TIME))) {
				column.setNotNull(true);
				column.getSpecifics().put("hirdb.DEFAULT_COLUMN", "Y");
				if (column.getDataType() == DataType.DATE || column.getDataType() == DataType.TIME)
					column.getSpecifics().put("hirdb.SYSTEM_GENERATED", "Y");
				table.getColumns().add(column);
			}
			f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(table.getName());
			var actual = reader.getAllFull(f.connection).getFirst();
			assertEquals("Y", actual.getColumns().get("D").getSpecifics().get("hirdb.SYSTEM_GENERATED"));
			assertFalse(actual.getColumns().get("D").isIdentity());
			assertNull(actual.getColumns().get("N").getDefaultValue());
			f.connection.rollback();
			f.execute(f.sql(table, SqlType.DROP));
			f.execute(f.sql(actual, SqlType.CREATE));
			f.execute(
					"INSERT INTO " + f.name("COL_DEFAULT") + "(ID,D,T) VALUES(1,DATE('2000-01-01'),TIME('00:00:00'))");
			try (var statement = f.connection.createStatement();
					var rows = statement
							.executeQuery("SELECT N,TXT,D,CURRENT_DATE,T,CURRENT_TIME FROM " + f.name("COL_DEFAULT"))) {
				assertTrue(rows.next());
				assertEquals(0, rows.getInt(1));
				assertEquals(" ", rows.getString(2));
				assertEquals(rows.getDate(4), rows.getDate(3));
				long difference = Math.abs(
						rows.getTime(5).toLocalTime().toSecondOfDay() - rows.getTime(6).toLocalTime().toSecondOfDay());
				assertTrue(Math.min(difference, 86400 - difference) <= 5);
			}
			f.connection.commit();
			var target = actual.clone();
			var added = new Column("ADDED").setDataType(DataType.INT).setNotNull(true);
			added.getSpecifics().put("hirdb.DEFAULT_COLUMN", "Y");
			target.getColumns().add(added);
			var operations = f.dialect.createSqlFactoryRegistry().getSqlFactory(actual, SqlType.ALTER)
					.createDiffSql(actual.diff(target));
			assertThrows(SQLException.class, () -> f.execute(operations.getFirst().getSqlText()));
			f.connection.rollback();
			f.execute(f.sql(actual, SqlType.TRUNCATE));
			for (var operation : operations)
				f.execute(operation.getSqlText());
			f.execute("INSERT INTO " + f.name("COL_DEFAULT") + "(ID) VALUES(2)");
			assertEquals(0, f.scalar("SELECT ADDED FROM " + f.name("COL_DEFAULT")));
			f.connection.rollback();
		}
	}

	@Test
	void suppressedCharactersAndCompressedBinaryRecreate() throws Exception {
		try (var f = new Fixture()) {
			var table = f.table("COL_STORE");
			var text = new Column("TXT").setDataType(DataType.CHAR).setLength(40);
			text.getSpecifics().put("hirdb.SUPPRESS_INF", "Y");
			table.getColumns().add(text);
			var binary = new Column("B").setDataType(DataType.BINARY).setLength(1024);
			binary.getSpecifics().put("hirdb.COMPRESS_COLUMN", "Y");
			binary.getSpecifics().put("hirdb.COMPRESS_PARTITION_BYTES", "32000");
			table.getColumns().add(binary);
			f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(table.getName());
			var actual = reader.getAllFull(f.connection).getFirst();
			assertEquals("Y", actual.getColumns().get("TXT").getSpecifics().get("hirdb.SUPPRESS_INF"));
			assertEquals("32000", actual.getColumns().get("B").getSpecifics().get("hirdb.COMPRESS_PARTITION_BYTES"));
			f.connection.rollback();
			f.execute(f.sql(table, SqlType.DROP));
			f.execute(f.sql(actual, SqlType.CREATE));
			byte[] value = { 0, 1, (byte) 255 };
			try (var statement = f.connection
					.prepareStatement("INSERT INTO " + f.name("COL_STORE") + " VALUES(1,?,?)")) {
				statement.setString(1, "ABC");
				statement.setBytes(2, value);
				statement.executeUpdate();
			}
			try (var statement = f.connection.createStatement();
					var rows = statement.executeQuery("SELECT TXT,B FROM " + f.name("COL_STORE"))) {
				assertTrue(rows.next());
				assertEquals("ABC" + " ".repeat(37), rows.getString(1));
				assertArrayEquals(value, rows.getBytes(2));
			}
			f.connection.commit();
		}
	}

	@Test
	void blobPlacementAndRecoveryRecreateWithBytes() throws Exception {
		try (var f = new Fixture()) {
			var table = f.table("LOB_COL");
			var blob = new Column("B").setDataType(DataType.BLOB).setLength(1024);
			blob.getSpecifics().put("hirdb.LOB_RDAREA", "RLOB1");
			blob.getSpecifics().put("hirdb.RECOVERY_TYPE", "A");
			table.getColumns().add(blob);
			f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(table.getName());
			var actual = reader.getAllFull(f.connection).getFirst();
			var loaded = actual.getColumns().get("B");
			assertEquals("RLOB1", loaded.getSpecifics().get("hirdb.LOB_RDAREA"));
			assertEquals("A", loaded.getSpecifics().get("hirdb.RECOVERY_TYPE"));
			assertEquals(1024L, loaded.getLength());
			f.connection.rollback();
			f.execute(f.sql(table, SqlType.DROP));
			f.execute(f.sql(actual, SqlType.CREATE));
			byte[] bytes = { 0, 1, 2, (byte) 255 };
			var handler = f.dialect.getDbDataTypes().getDbType(DataType.BLOB).getJdbcTypeHandler();
			try (var statement = f.connection.prepareStatement("INSERT INTO " + f.name("LOB_COL") + " VALUES(1,?)")) {
				handler.setObject(statement, 1, bytes, loaded);
				statement.executeUpdate();
			}
			try (var statement = f.connection.createStatement();
					var rows = statement.executeQuery("SELECT B FROM " + f.name("LOB_COL"))) {
				assertTrue(rows.next());
				assertArrayEquals(bytes, (byte[]) handler.getObject(rows, 1, loaded));
			}
			f.connection.commit();
			var function = new Function("SQLAPP_HIRDB_BLOB_FN").setSchemaName(f.schema);
			function.getArguments().add(new NamedArgument("X").setDataType(DataType.BLOB).setLength(1024));
			function.setDefinition("CREATE FUNCTION " + f.name("BLOB_FN")
					+ "(X BLOB(1024)) RETURNS INT LANGUAGE SQL BEGIN RETURN 1; END");
			f.create(f.sql(function, SqlType.CREATE), f.sql(function, SqlType.DROP));
			var functions = f.dialect.getCatalogReader().getSchemaReader().getFunctionReader();
			functions.setSchemaName(f.schema);
			functions.setObjectName(function.getName());
			var actualFunction = functions.getAll(f.connection).getFirst();
			f.connection.rollback();
			f.execute(f.sql(actualFunction, SqlType.DROP));
			f.execute(f.sql(actualFunction, SqlType.CREATE));
			assertEquals(1, f.scalar("SELECT " + f.name("BLOB_FN") + "(B) FROM " + f.name("LOB_COL")));
			f.connection.rollback();
		}
	}

	@Test
	void ddlCreateAndDropRemainAfterRollback() throws Exception {
		try (var f = new Fixture()) {
			assertFalse(f.dialect.isDdlRollbackable());
			f.connection.setAutoCommit(false);
			var table = f.table("DDL_TX");
			f.execute(f.sql(table, SqlType.CREATE));
			f.connection.rollback();
			String count = "SELECT COUNT(*) FROM MASTER.SQL_TABLES WHERE TABLE_SCHEMA='" + f.schema
					+ "' AND TABLE_NAME='SQLAPP_HIRDB_DDL_TX'";
			int created = f.scalar(count);
			f.connection.rollback();
			if (created == 1)
				f.cleanup.push(f.sql(table, SqlType.DROP));
			assertEquals(1, created);
			f.execute(f.sql(table, SqlType.DROP));
			f.connection.rollback();
			assertEquals(0, f.scalar(count));
			f.connection.rollback();
			f.cleanup.pop();
		}
	}

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
	void rangePartitionsRecreateAndPreserveBoundaryRows() throws Exception {
		try (var f = new Fixture()) {
			var table = f.table("RANGE_T");
			var layout = new Partitioning(PartitioningType.Range);
			layout.getPartitioningColumns().add("ID");
			layout.getPartitions().add(new Partition("FIRST").setTableSpaceName("RDDATA10").setHighValue("100")
					.setHighValueInclusive(true));
			layout.getPartitions().add(new Partition("LAST").setTableSpaceName("SIUSER11").setHighValue("MAXVALUE")
					.setHighValueInclusive(true));
			table.setPartitioning(layout);
			f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(table.getName());
			var actual = reader.getAllFull(f.connection).getFirst();
			assertEquals(2, actual.getPartitioning().getPartitions().size());
			assertEquals("100", actual.getPartitioning().getPartitions().getFirst().getHighValue());
			assertTrue(actual.getPartitioning().getPartitions().getFirst().isHighValueInclusive());
			f.connection.rollback();
			f.execute(f.sql(table, SqlType.DROP));
			f.execute(f.sql(actual, SqlType.CREATE));
			for (int id : new int[] { 99, 100, 101 })
				f.execute("INSERT INTO " + f.name("RANGE_T") + " VALUES(" + id + ")");
			f.connection.commit();
			assertEquals(2, f.scalar("SELECT COUNT(*) FROM " + f.name("RANGE_T") + " WHERE ID<=100"));
			assertEquals(1, f.scalar("SELECT COUNT(*) FROM " + f.name("RANGE_T") + " WHERE ID>100"));
			f.connection.rollback();
		}
	}

	@Test
	void userDefinedTypesAndColumnsRecreateWithConstructorVisibility() throws Exception {
		try (var f = new Fixture()) {
			var type = new Type("SQLAPP_HIRDB_UDT");
			type.setSchemaName(f.schema);
			type.getSpecifics().put("hirdb.CONSTRUCTOR_VISIBILITY", "PUBLIC");
			var x = new TypeColumn("X").setDataType(DataType.INT);
			x.getSpecifics().put("hirdb.ENCAPSULATION_LEVEL", "PUBLIC");
			type.getColumns().add(x);
			var y = new TypeColumn("Y").setDataType(DataType.VARCHAR).setLength(20);
			y.getSpecifics().put("hirdb.ENCAPSULATION_LEVEL", "PRIVATE");
			type.getColumns().add(y);
			f.create(f.sql(type, SqlType.CREATE), f.sql(type, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTypeReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(type.getName());
			var actual = reader.getAllFull(f.connection).getFirst();
			assertEquals(2, actual.getColumns().size());
			assertEquals("PUBLIC", actual.getSpecifics().get("hirdb.CONSTRUCTOR_VISIBILITY"));
			assertEquals("PRIVATE", actual.getColumns().get("Y").getSpecifics().get("hirdb.ENCAPSULATION_LEVEL"));
			f.connection.rollback();
			f.execute(f.sql(type, SqlType.DROP));
			f.execute(f.sql(actual, SqlType.CREATE));
			var table = f.table("UDT_T");
			var column = new Column("V").setDataType(DataType.OTHER).setDataTypeName(type.getName());
			column.getSpecifics().put("hirdb.UDT_OWNER", f.schema);
			column.getSpecifics().put("hirdb.UDT_NAME", type.getName());
			table.getColumns().add(column);
			f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
			var tables = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			tables.setSchemaName(f.schema);
			tables.setObjectName(table.getName());
			var actualTable = tables.getAllFull(f.connection).getFirst();
			assertEquals(type.getName(), actualTable.getColumns().get("V").getSpecifics().get("hirdb.UDT_NAME"));
			f.connection.rollback();
			f.execute(f.sql(table, SqlType.DROP));
			f.execute(f.sql(actualTable, SqlType.CREATE));
			f.execute("INSERT INTO " + f.name("UDT_T") + " VALUES(1," + f.name("UDT") + "())");
			f.connection.commit();
			assertEquals(1, f.scalar("SELECT COUNT(*) FROM " + f.name("UDT_T") + " WHERE V IS NOT NULL"));
			f.connection.rollback();
		}
	}

	@Test
	void tablePrivilegesGrantReadAndRevokeOnlyDedicatedTable() throws Exception {
		try (var f = new Fixture()) {
			var table = f.table("PRIV_T");
			f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getObjectPrivilegeReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(table.getName());
			for (String operation : List.of("SELECT", "INSERT", "UPDATE", "DELETE")) {
				var privilege = f.dialect.createTablePrivilege(f.schema, table.getName(), "PUBLIC", operation);
				f.execute(f.sql(privilege, SqlType.GRANT));
				var values = reader.getAll(f.connection);
				assertTrue(values.stream()
						.anyMatch(p -> p.getGranteeName().equals("PUBLIC") && p.getPrivilege().equals(operation)));
				f.connection.rollback();
				f.execute(f.sql(privilege, SqlType.REVOKE));
				assertFalse(reader.getAll(f.connection).stream()
						.anyMatch(p -> p.getGranteeName().equals("PUBLIC") && p.getPrivilege().equals(operation)));
				f.connection.rollback();
			}
		}
	}

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
	void memberFunctionTypeRecreatesAndExecutes() throws Exception {
		try (var f = new Fixture()) {
			var type = new Type("SQLAPP_HIRDB_METHOD_T");
			type.setSchemaName(f.schema);
			type.setDefinition("CREATE TYPE " + f.name("METHOD_T")
					+ " CONSTRUCTOR PUBLIC (PUBLIC X INT, PUBLIC FUNCTION SQLAPP_HIRDB_METHOD_F() RETURNS INT LANGUAGE SQL BEGIN RETURN 7; END)");
			f.create(f.sql(type, SqlType.CREATE), f.sql(type, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTypeReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(type.getName());
			var actual = reader.getAllFull(f.connection).getFirst();
			assertTrue(actual.getDefinition().getFirst().contains("SQLAPP_HIRDB_METHOD_F"));
			f.connection.rollback();
			f.execute(f.sql(type, SqlType.DROP));
			f.execute(f.sql(actual, SqlType.CREATE));
			var table = f.table("METHOD_Q");
			f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
			f.execute("INSERT INTO " + f.name("METHOD_Q") + " VALUES(1)");
			f.connection.commit();
			assertEquals(7, f.scalar("SELECT " + f.name("METHOD_F") + "() FROM " + f.name("METHOD_Q")));
			f.connection.rollback();
		}
	}

	@Test
	void sharedFixedTableRecreatesOnSingleServer() throws Exception {
		try (var f = new Fixture()) {
			var table = f.table("SHARE_FIX");
			table.getSpecifics().put("hirdb.FIX_TABLE", "F");
			table.getSpecifics().put("hirdb.SHARED", "S");
			f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(table.getName());
			var actual = reader.getAllFull(f.connection).getFirst();
			assertEquals("S", actual.getSpecifics().get("hirdb.SHARED"));
			f.connection.rollback();
			f.execute(f.sql(table, SqlType.DROP));
			f.execute(f.sql(actual, SqlType.CREATE));
		}
	}

	@Test
	void compressedXmlColumnRecreatesAndSearches() throws Exception {
		Assumptions.assumeTrue(System.getenv("HIRDB_XML_ENCODING") != null);
		try (var f = new Fixture()) {
			var table = f.table("XML_COMP");
			var xml = new Column("DOC").setDataType(DataType.SQLXML);
			xml.getSpecifics().put("hirdb.COMPRESS_COLUMN", "Y");
			xml.getSpecifics().put("hirdb.COMPRESS_PARTITION_BYTES", "1048576");
			table.getColumns().add(xml);
			f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
			var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.schema);
			reader.setObjectName(table.getName());
			var actual = reader.getAllFull(f.connection).getFirst();
			assertEquals("1048576",
					actual.getColumns().get("DOC").getSpecifics().get("hirdb.COMPRESS_PARTITION_BYTES"));
			f.connection.rollback();
			f.execute(f.sql(table, SqlType.DROP));
			f.execute(f.sql(actual, SqlType.CREATE));
			String encoding = required("HIRDB_XML_ENCODING");
			assertTrue(encoding.matches("[A-Za-z][A-Za-z0-9._-]*"));
			f.execute("INSERT INTO " + f.name("XML_COMP") + " VALUES(1,"
					+ f.dialect.getSqlValueDefinition(xml,
							"<?xml version=\"1.0\" encoding=\"" + encoding + "\"?><root><item>compressed</item></root>")
					+ ")");
			assertEquals(1, f.scalar("SELECT COUNT(*) FROM " + f.name("XML_COMP")
					+ " WHERE XMLEXISTS('/root/item' PASSING BY VALUE DOC)"));
			f.connection.commit();
		}
	}

	@Test
	void primaryAndClusterPhysicalOptionsRecreate() throws Exception {
		try (var f = new Fixture()) {
			for (String mode : List.of("PK", "CLS", "PCLS")) {
				var table = f.table("PH_" + mode);
				table.getColumns().add(new Column("V").setDataType(DataType.INT).setNotNull(true));
				if (mode.equals("CLS")) {
					var index = new Index("CLUSTER").setIndexType(IndexType.Clustered);
					index.getColumns().add("ID");
					index.getColumns().add("V");
					index.getSpecifics().put("hirdb.FREE_AREA", "23");
					index.getSpecifics().put("hirdb.SPLIT_OPT", "U");
					table.getIndexes().add(index);
				} else {
					var primary = new UniqueConstraint("IGNORED").setPrimaryKey(true);
					primary.getColumns().add("ID");
					primary.getColumns().add("V");
					if (mode.equals("PCLS"))
						primary.setIndexType(IndexType.Clustered);
					primary.getSpecifics().put("hirdb.FREE_AREA", "23");
					primary.getSpecifics().put("hirdb.SPLIT_OPT", "U");
					table.getConstraints().add(primary);
				}
				f.create(f.sql(table, SqlType.CREATE), f.sql(table, SqlType.DROP));
				var reader = f.dialect.getCatalogReader().getSchemaReader().getTableReader();
				reader.setSchemaName(f.schema);
				reader.setObjectName(table.getName());
				var actual = reader.getAllFull(f.connection).getFirst();
				var options = mode.equals("CLS") ? actual.getIndexes().getFirst().getSpecifics()
						: actual.getConstraints().getPrimaryKeyConstraint().getSpecifics();
				assertEquals("23", options.get("hirdb.FREE_AREA"));
				assertEquals("U", options.get("hirdb.SPLIT_OPT"));
				f.connection.rollback();
				f.execute(f.sql(table, SqlType.DROP));
				f.execute(f.sql(actual, SqlType.CREATE));
				f.execute("INSERT INTO " + f.name("PH_" + mode) + " VALUES(1,2)");
				f.connection.commit();
				assertEquals(2, f.scalar("SELECT V FROM " + f.name("PH_" + mode)));
				f.connection.rollback();
			}
		}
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
				try (var data = new Fixture()) {
					data.connection.setAutoCommit(false);
					data.execute("INSERT INTO " + f.name("TMP_" + lifetime) + " VALUES(1)");
					assertEquals(1, data.scalar("SELECT COUNT(*) FROM " + f.name("TMP_" + lifetime)));
					data.connection.commit();
					assertEquals("P".equals(lifetime) ? 1 : 0,
							data.scalar("SELECT COUNT(*) FROM " + f.name("TMP_" + lifetime)));
					data.connection.rollback();
					data.execute("INSERT INTO " + f.name("TMP_" + lifetime) + " VALUES(3)");
					data.connection.rollback();
					assertEquals("P".equals(lifetime) ? 1 : 0,
							data.scalar("SELECT COUNT(*) FROM " + f.name("TMP_" + lifetime)));
					try (var other = DriverManager.getConnection(required("HIRDB_JDBC_URL"), required("HIRDB_USER"),
							required("HIRDB_PASSWORD")); var statement = other.createStatement()) {
						other.setAutoCommit(false);
						try (var rows = statement.executeQuery("SELECT COUNT(*) FROM " + f.name("TMP_" + lifetime))) {
							assertTrue(rows.next());
							assertEquals(0, rows.getInt(1));
						}
						statement.execute("INSERT INTO " + f.name("TMP_" + lifetime) + " VALUES(2)");
						other.commit();
					}
					try (var reopened = DriverManager.getConnection(required("HIRDB_JDBC_URL"), required("HIRDB_USER"),
							required("HIRDB_PASSWORD"));
							var statement = reopened.createStatement();
							var rows = statement.executeQuery("SELECT COUNT(*) FROM " + f.name("TMP_" + lifetime))) {
						assertTrue(rows.next());
						assertEquals(0, rows.getInt(1));
					}
					assertEquals("P".equals(lifetime) ? 1 : 0,
							data.scalar("SELECT COUNT(*) FROM " + f.name("TMP_" + lifetime)));
					data.connection.rollback();
				}
			}
		}
	}

	@Test
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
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
	@org.junit.jupiter.api.Tag("hirdb-ordinary")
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
