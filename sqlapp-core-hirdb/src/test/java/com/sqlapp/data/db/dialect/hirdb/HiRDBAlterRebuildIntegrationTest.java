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
import java.sql.*;
import java.util.*;
import java.math.BigInteger;
import org.junit.jupiter.api.*;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.db.dialect.hirdb.sql.HiRDBTableRebuildPlan.Dependencies;

@Tag("hirdb-ordinary")
class HiRDBAlterRebuildIntegrationTest {
	static String required(String key) {
		var value = System.getenv(key);
		if (value == null || value.isBlank())
			throw new IllegalStateException("Set " + key);
		return value;
	}

	static class Fixture implements AutoCloseable {
		final String owner = required("HIRDB_SCHEMA");
		final HiRDB d = ((HiRDB) DialectHolder.defaultDialect)
				.withOptions(Map.of(HiRDB.METADATA_CHARSET_OPTION, "UTF-8"));
		final Connection c;
		final ArrayDeque<String> drops = new ArrayDeque<>();

		Fixture() throws Exception {
			Assumptions.assumeTrue("true".equals(System.getenv("HIRDB_ALLOW_DDL")));
			Class.forName("JP.co.Hitachi.soft.HiRDB.JDBC.HiRDBDriver");
			c = DriverManager.getConnection(required("HIRDB_JDBC_URL"), required("HIRDB_USER"),
					required("HIRDB_PASSWORD"));
		}

		String name(String suffix) {
			return owner + ".SQLAPP_HIRDB_AR_" + suffix;
		}

		Table table(String suffix) {
			var t = new Table("SQLAPP_HIRDB_AR_" + suffix).setSchemaName(owner);
			t.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
			return t;
		}

		void sql(String sql) throws SQLException {
			try (var s = c.createStatement()) {
				s.execute(sql);
			}
		}

		void create(Object object) throws SQLException {
			var registry = d.createSqlFactoryRegistry();
			for (var op : registry.createSql(object, SqlType.CREATE))
				sql(op.getSqlText());
			drops.push(registry.createSql(object, SqlType.DROP).getFirst().getSqlText());
		}

		int count(String sql) throws SQLException {
			try (var s = c.createStatement(); var r = s.executeQuery(sql)) {
				assertTrue(r.next());
				return r.getInt(1);
			}
		}

		public void close() throws SQLException {
			SQLException failure = null;
			while (!drops.isEmpty())
				try {
					c.rollback();
					sql(drops.pop());
				} catch (SQLException e) {
					if (failure == null)
						failure = e;
					else
						failure.addSuppressed(e);
				}
			try {
				c.close();
			} catch (SQLException e) {
				if (failure == null)
					failure = e;
				else
					failure.addSuppressed(e);
			}
			if (failure != null)
				throw failure;
		}
	}

	@Test
	void charAndVarcharConvertNativelyWithValuesPreserved() throws Exception {
		try (var f = new Fixture()) {
			var t = f.table("CHAR");
			t.getColumns().add(new Column("C").setDataType(DataType.CHAR).setLength(10));
			t.getColumns().add(new Column("V").setDataType(DataType.VARCHAR).setLength(10));
			f.create(t);
			f.sql("INSERT INTO " + f.name("CHAR") + " VALUES(1,'abc','value')");
			f.c.commit();
			var next = t.clone();
			next.getColumns().get("C").setDataTypeName("MCHAR");
			next.getColumns().get("V").setDataTypeName("MVARCHAR").setLength(20);
			for (var op : f.d.createSqlFactoryRegistry().getSqlFactory(t, SqlType.ALTER).createDiffSql(t.diff(next)))
				f.sql(op.getSqlText());
			assertEquals(1, f.count("SELECT COUNT(*) FROM " + f.name("CHAR") + " WHERE C=M'abc' AND V=M'value'"));
			f.c.rollback();
			var reader = f.d.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.owner);
			reader.setObjectName(t.getName());
			var actual = reader.getAllFull(f.c).getFirst();
			assertEquals("MCHAR", actual.getColumns().get("C").getDataTypeName());
			assertEquals("MVARCHAR", actual.getColumns().get("V").getDataTypeName());
			assertEquals(20L, actual.getColumns().get("V").getLength());
		}
	}

	@Test
	void rebuildRestoresIndexCheckViewsTriggerAndPublicGrant() throws Exception {
		try (var f = new Fixture()) {
			var schema = new Schema(f.owner);
			var old = f.table("DEP");
			schema.getTables().add(old);
			old.getColumns().add(new Column("V").setDataType(DataType.VARCHAR).setLength(20));
			old.getConstraints().add(new CheckConstraint("SQLAPP_HIRDB_AR_CK_OLD", "ID>0"));
			f.create(old);
			var index = new Index("SQLAPP_HIRDB_AR_IX").setUnique(true);
			index.getColumns().add("V");
			old.getIndexes().add(index);
			f.create(index);
			var log = f.table("LOG");
			f.create(log);
			var trigger = new Trigger("SQLAPP_HIRDB_AR_TR").setSchemaName(f.owner).setTableName(old.getName());
			trigger.setDefinition(
					"CREATE TRIGGER " + f.owner + "." + trigger.getName() + " AFTER INSERT ON " + f.name("DEP")
							+ " REFERENCING NEW ROW N FOR EACH ROW INSERT INTO " + f.name("LOG") + " VALUES(N.ID)");
			schema.getTriggers().add(trigger);
			f.create(trigger);
			var v1 = (View) new View("SQLAPP_HIRDB_AR_V1").setSchemaName(f.owner)
					.setStatement("SELECT ID,V FROM " + f.name("DEP"));
			var v2 = (View) new View("SQLAPP_HIRDB_AR_V2").setSchemaName(f.owner)
					.setStatement("SELECT ID,V FROM " + f.owner + "." + v1.getName());
			f.create(v1);
			f.create(v2);
			var grant = f.d.createTablePrivilege(f.owner, old.getName(), "PUBLIC", "SELECT");
			for (var op : f.d.createSqlFactoryRegistry().createSql(grant, SqlType.GRANT))
				f.sql(op.getSqlText());
			f.sql("INSERT INTO " + f.name("DEP") + " VALUES(1,'12')");
			f.sql("INSERT INTO " + f.name("DEP") + " VALUES(2,'012')");
			f.c.commit();
			var next = old.clone();
			next.getColumns().get("V").setDataType(DataType.INT).setLength((Long) null);
			next.getConstraints().get("SQLAPP_HIRDB_AR_CK_OLD").setName("SQLAPP_HIRDB_AR_CK_NEW");
			var plan = f.d.planTableRebuild(old, next, "SQLAPP_HIRDB_AR_STAGE", "SQLAPP_HIRDB_AR_BACK",
					Map.of("V", "CAST(V AS INTEGER)"), new Dependencies(List.of(v1, v2), List.of(grant)));
			for (var sql : plan.prepareSql()) {
				f.sql(sql);
				if (sql.startsWith("CREATE TABLE " + f.name("STAGE")))
					f.drops.push("DROP TABLE " + f.name("STAGE"));
				if (sql.startsWith("CREATE TABLE " + f.name("BACK")))
					f.drops.push("DROP TABLE " + f.name("BACK"));
			}
			f.c.setAutoCommit(false);
			assertThrows(SQLException.class, () -> f.sql(plan.copySql()));
			f.c.rollback();
			assertEquals(0, f.count("SELECT COUNT(*) FROM " + f.name("STAGE")));
			assertEquals(2, f.count("SELECT COUNT(*) FROM " + f.name("DEP")));
			f.c.rollback();
			f.sql("DELETE FROM " + f.name("DEP") + " WHERE ID=2");
			f.sql("DELETE FROM " + f.name("BACK") + " WHERE ID=2");
			f.c.commit();
			f.sql(plan.copySql());
			assertEquals(1, f.count("SELECT COUNT(*) FROM " + f.name("STAGE") + " WHERE V=12"));
			assertEquals(2, f.count("SELECT COUNT(*) FROM " + f.name("LOG")));
			f.c.commit();
			f.c.setAutoCommit(true);
			assertEquals(plan.cutoverSql().size(), plan.executeCutover(f.c).completedSql().size());
			assertEquals(12, f.count("SELECT V FROM " + f.owner + "." + v2.getName()));
			assertThrows(SQLException.class, () -> f.sql("INSERT INTO " + f.name("DEP") + " VALUES(-1,13)"));
			f.c.rollback();
			assertThrows(SQLException.class, () -> f.sql("INSERT INTO " + f.name("DEP") + " VALUES(2,12)"));
			f.c.rollback();
			f.sql("INSERT INTO " + f.name("DEP") + " VALUES(2,13)");
			assertEquals(3, f.count("SELECT COUNT(*) FROM " + f.name("LOG")));
			f.c.commit();
			assertEquals(1, f.count("SELECT COUNT(*) FROM MASTER.SQL_TABLE_PRIVILEGES WHERE TABLE_SCHEMA='" + f.owner
					+ "' AND TABLE_NAME='" + old.getName() + "' AND GRANTEE='PUBLIC'"));
			assertEquals(0, f.count("SELECT COUNT(*) FROM MASTER.SQL_TABLE_PRIVILEGES WHERE TABLE_SCHEMA='" + f.owner
					+ "' AND TABLE_NAME='SQLAPP_HIRDB_AR_BACK' AND GRANTEE='PUBLIC'"));
			// Remove explicit index cleanup entry: it belongs to the new table and is
			// dropped with it.
			f.drops.remove("DROP INDEX " + f.owner + ".SQLAPP_HIRDB_AR_IX");
		}
	}

	@Test
	void rebuildChangesNullabilityLengthAndDecimalScaleAndRollsBackInvalidCopy() throws Exception {
		try (var f = new Fixture()) {
			var old = f.table("LOGICAL");
			old.getColumns().add(new Column("V").setDataType(DataType.VARCHAR).setLength(20));
			old.getColumns().add(new Column("N").setDataType(DataType.DECIMAL).setLength(10).setScale(2));
			f.create(old);
			f.sql("INSERT INTO " + f.name("LOGICAL") + " VALUES(1,'abc',12.30)");
			f.sql("INSERT INTO " + f.name("LOGICAL") + " VALUES(2,NULL,99.00)");
			f.c.commit();
			var next = old.clone();
			next.getColumns().get("V").setLength(5).setNotNull(true);
			next.getColumns().get("N").setLength(6).setScale(1);
			var plan = f.d.planTableRebuild(old, next, "SQLAPP_HIRDB_AR_LOG_STAGE", "SQLAPP_HIRDB_AR_LOG_BACK",
					Map.of("V", "CAST(V AS VARCHAR(5))", "N", "CAST(N AS DECIMAL(6,1))"));
			for (var sql : plan.prepareSql())
				f.sql(sql);
			f.drops.push("DROP TABLE " + f.name("LOG_STAGE"));
			f.c.setAutoCommit(false);
			assertThrows(SQLException.class, () -> f.sql(plan.copySql()));
			f.c.rollback();
			assertEquals(0, f.count("SELECT COUNT(*) FROM " + f.name("LOG_STAGE")));
			assertEquals(2, f.count("SELECT COUNT(*) FROM " + f.name("LOGICAL")));
			f.c.rollback();
			f.sql("DELETE FROM " + f.name("LOGICAL") + " WHERE ID=2");
			f.c.commit();
			f.sql(plan.copySql());
			assertEquals(1, f.count("SELECT COUNT(*) FROM " + f.name("LOG_STAGE") + " WHERE V='abc' AND N=12.3"));
			f.c.commit();
			for (var sql : plan.cutoverSql()) {
				f.sql(sql);
				if (sql.contains("RENAME TABLE TO SQLAPP_HIRDB_AR_LOG_BACK"))
					f.drops.push("DROP TABLE " + f.name("LOG_BACK"));
				if (sql.contains("RENAME TABLE TO SQLAPP_HIRDB_AR_LOGICAL"))
					f.drops.remove("DROP TABLE " + f.name("LOG_STAGE"));
			}
			var reader = f.d.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(f.owner);
			reader.setObjectName(old.getName());
			var actual = reader.getAllFull(f.c).getFirst();
			assertTrue(actual.getColumns().get("V").isNotNull());
			assertEquals(5L, actual.getColumns().get("V").getLength());
			assertEquals(6L, actual.getColumns().get("N").getLength());
			assertEquals(1, actual.getColumns().get("N").getScale());
		}
	}

	@Test
	void rebuildRetainsOutgoingForeignKeyAndRejectsInvalidRows() throws Exception {
		try (var f = new Fixture()) {
			var schema = new Schema(f.owner);
			var parent = f.table("PARENT");
			schema.getTables().add(parent);
			var pk = new UniqueConstraint("PK").setPrimaryKey(true);
			pk.getColumns().add("ID");
			parent.getConstraints().add(pk);
			f.create(parent);
			var child = f.table("CHILD");
			schema.getTables().add(child);
			child.getColumns().add(new Column("P").setDataType(DataType.INT));
			var fk = new ForeignKeyConstraint("SQLAPP_HIRDB_AR_FK_OLD");
			fk.getColumns().add(child.getColumns().get("P"));
			fk.setRelatedColumns(parent.getColumns().get("ID"));
			child.getConstraints().add(fk);
			f.create(child);
			f.sql("INSERT INTO " + f.name("PARENT") + " VALUES(10)");
			f.sql("INSERT INTO " + f.name("CHILD") + " VALUES(1,10)");
			f.c.commit();
			var next = schema.clone().getTables().get(child.getName());
			next.getConstraints().get("SQLAPP_HIRDB_AR_FK_OLD").setName("SQLAPP_HIRDB_AR_FK_NEW");
			var plan = f.d.planTableRebuild(child, next, "SQLAPP_HIRDB_AR_FK_STAGE", "SQLAPP_HIRDB_AR_FK_BACK");
			for (var sql : plan.prepareSql()) {
				f.sql(sql);
				if (sql.startsWith("CREATE TABLE " + f.name("FK_STAGE")))
					f.drops.push("DROP TABLE " + f.name("FK_STAGE"));
				if (sql.startsWith("CREATE TABLE " + f.name("FK_BACK")))
					f.drops.push("DROP TABLE " + f.name("FK_BACK"));
			}
			f.c.setAutoCommit(false);
			f.sql(plan.copySql());
			assertEquals(1, f.count("SELECT COUNT(*) FROM " + f.name("FK_STAGE")));
			f.c.commit();
			f.c.setAutoCommit(true);
			plan.executeCutover(f.c);
			assertThrows(SQLException.class, () -> f.sql("INSERT INTO " + f.name("CHILD") + " VALUES(2,999)"));
			f.c.rollback();
			assertEquals(1, f.count("SELECT COUNT(*) FROM " + f.name("CHILD") + " WHERE P=10"));
		}
	}

	@Test
	void synchronizationAdvancesBothDirectionsAndDoesNotRewind() throws Exception {
		try (var f = new Fixture()) {
			var values = f.table("SEQ_VALUES");
			f.create(values);
			for (int direction : List.of(1, -1)) {
				var seq = new Sequence("SQLAPP_HIRDB_AR_SEQ_" + (direction > 0 ? "UP" : "DOWN")).setSchemaName(f.owner)
						.setDataType(DataType.INT).setStartValue(BigInteger.valueOf(direction * 10))
						.setIncrementBy(BigInteger.valueOf(direction * 3)).setMinValue(BigInteger.valueOf(-1000))
						.setMaxValue(BigInteger.valueOf(1000));
				seq.getSpecifics().put("hirdb.LOGINTERVAL", "1");
				f.create(seq);
				f.c.commit();
				var result = f.d.synchronizeSequence(f.c, seq, BigInteger.valueOf(direction * 21));
				assertEquals(BigInteger.valueOf(direction * 22), result.nextValue());
				assertEquals(4, result.consumed());
				assertTrue(f.c.getAutoCommit());
				f.sql("INSERT INTO " + f.name("SEQ_VALUES") + " VALUES(NEXT VALUE FOR " + f.owner + "." + seq.getName()
						+ ")");
				assertEquals(1,
						f.count("SELECT COUNT(*) FROM " + f.name("SEQ_VALUES") + " WHERE ID=" + result.nextValue()));
				f.c.commit();
				var ahead = f.d.synchronizeSequence(f.c, seq, BigInteger.valueOf(direction * 5));
				assertEquals(1, ahead.consumed());
				assertEquals(BigInteger.valueOf(direction * 28), ahead.nextValue());
			}
		}
	}

	@Test
	void synchronizationBudgetAndCycleFailuresAreExplicitAndCleaned() throws Exception {
		try (var f = new Fixture()) {
			var seq = new Sequence("SQLAPP_HIRDB_AR_LIMIT").setSchemaName(f.owner).setDataType(DataType.INT)
					.setStartValue(BigInteger.ONE).setIncrementBy(BigInteger.ONE).setMinValue(BigInteger.ONE)
					.setMaxValue(BigInteger.valueOf(1000));
			seq.getSpecifics().put("hirdb.LOGINTERVAL", "1");
			f.create(seq);
			f.c.commit();
			var failure = assertThrows(HiRDBSequenceSynchronization.LimitExceededException.class,
					() -> f.d.synchronizeSequence(f.c, seq, BigInteger.valueOf(100), 2));
			assertEquals(2, failure.progress().consumed());
			assertEquals(BigInteger.valueOf(3), failure.progress().nextValue());
			assertTrue(f.c.getAutoCommit());
			var afterFailure = f.d.synchronizeSequence(f.c, seq, BigInteger.ONE, 1);
			assertEquals(BigInteger.valueOf(3), afterFailure.firstConsumed());
			assertEquals(0, f.count("SELECT COUNT(*) FROM MASTER.SQL_TABLES WHERE TABLE_SCHEMA='" + f.owner
					+ "' AND TABLE_NAME LIKE 'SQLAPP_HIRDB_SS%'"));
			f.c.commit();
			var cycle = new Sequence("SQLAPP_HIRDB_AR_CYCLE").setSchemaName(f.owner).setDataType(DataType.INT)
					.setStartValue(BigInteger.ONE).setIncrementBy(BigInteger.ONE).setMinValue(BigInteger.ONE)
					.setMaxValue(BigInteger.valueOf(100)).setCycle(true);
			cycle.getSpecifics().put("hirdb.LOGINTERVAL", "1");
			f.create(cycle);
			f.c.commit();
			assertThrows(UnsupportedOperationException.class,
					() -> f.d.synchronizeSequence(f.c, cycle, BigInteger.TEN));
		}
	}
}
