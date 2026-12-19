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
import java.util.*;
import java.math.BigInteger;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.db.dialect.hirdb.sql.HiRDBTableRebuildPlan.Dependencies;

class HiRDBAlterRebuildTest {
	final HiRDB d = (HiRDB) DialectHolder.defaultDialect;

	Table table() {
		var t = new Table("T").setSchemaName("APP");
		t.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		return t;
	}

	@Test
	void nativeCharacterConversionsKeepLengthAndRejectReverseOrShrinking() {
		for (var type : List.of(DataType.CHAR, DataType.VARCHAR)) {
			var old = table();
			old.getColumns().add(new Column("V").setDataType(type).setLength(10));
			var next = old.clone();
			next.getColumns().get("V").setDataTypeName(type == DataType.CHAR ? "MCHAR" : "MVARCHAR");
			var factory = d.createSqlFactoryRegistry().getSqlFactory(old, SqlType.ALTER);
			assertTrue(factory.createDiffSql(old.diff(next)).getFirst().getSqlText()
					.contains(type == DataType.CHAR ? "MCHAR(10)" : "MVARCHAR(10)"));
			assertThrows(UnsupportedOperationException.class, () -> factory.createDiffSql(next.diff(old)));
			next.getColumns().get("V").setLength(9);
			assertThrows(UnsupportedOperationException.class, () -> factory.createDiffSql(old.diff(next)));
		}
	}

	@Test
	void rebuildDelaysNamedIndexesAndDetachesViewsInReverseOrder() {
		var old = table();
		var ix = new Index("IX");
		ix.getColumns().add("ID");
		old.getIndexes().add(ix);
		var next = old.clone();
		var views = List.of((View) new View("V1").setSchemaName("APP").setStatement("SELECT ID FROM APP.T"),
				(View) new View("V2").setSchemaName("APP").setStatement("SELECT ID FROM APP.V1"));
		var grant = d.createTablePrivilege("APP", "V2", "PUBLIC", "SELECT");
		var plan = d.planTableRebuild(old, next, "STAGE", "BACKUP", Map.of(), new Dependencies(views, List.of(grant)));
		assertTrue(plan.prepareSql().stream().anyMatch(s -> s.contains("CREATE INDEX") && s.contains("STAGE_I1")));
		var sql = plan.cutoverSql();
		assertEquals("DROP VIEW APP.V2", sql.get(0));
		assertEquals("DROP VIEW APP.V1", sql.get(1));
		assertEquals("DROP INDEX APP.STAGE_I1", sql.get(2));
		assertEquals("DROP INDEX APP.IX", sql.get(3));
		assertTrue(sql.get(4).contains("RENAME TABLE TO BACKUP"));
		assertTrue(sql.get(5).contains("RENAME TABLE TO T"));
		assertTrue(sql.get(6).contains("CREATE INDEX"));
		assertTrue(sql.getLast().contains("GRANT SELECT ON APP.V2 TO PUBLIC"));
		assertEquals(1, old.getIndexes().size());
		assertThrows(UnsupportedOperationException.class, () -> sql.clear());
	}

	@Test
	void constraintsNeedFreshNamesAndValidateBeforeCutover() {
		var old = table();
		old.getConstraints().add(new CheckConstraint("CK", "ID>0"));
		var next = old.clone();
		assertTrue(d.planTableRebuild(old, next, "S", "B").cutoverSql().stream()
				.anyMatch(sql -> sql.contains("DROP TABLE")));
		next.getConstraints().get("CK").setName("CK_REPLACEMENT");
		assertTrue(d.planTableRebuild(old, next, "S", "B").cutoverSql().stream()
				.anyMatch(sql -> sql.contains("CK_REPLACEMENT")));
		var invalidGrant = d.createTablePrivilege("APP", "UNRELATED", "PUBLIC", "SELECT");
		assertThrows(IllegalArgumentException.class, () -> d.planTableRebuild(old, next, "S", "B", Map.of(),
				new Dependencies(List.of(), List.of(invalidGrant))));
	}

	@Test
	void incomingForeignKeysFailWithCoordinatedRebuildExplanation() {
		var schema = new Schema("APP");
		var parent = table();
		schema.getTables().add(parent);
		var child = new Table("C");
		schema.getTables().add(child);
		child.getColumns().add(new Column("ID").setDataType(DataType.INT));
		var pk = new UniqueConstraint("PK").setPrimaryKey(true);
		pk.getColumns().add("ID");
		parent.getConstraints().add(pk);
		var fk = new ForeignKeyConstraint("FK");
		fk.getColumns().add(child.getColumns().getFirst());
		fk.setRelatedColumns(parent.getColumns().getFirst());
		child.getConstraints().add(fk);
		var e = assertThrows(UnsupportedOperationException.class,
				() -> d.planTableRebuild(parent, parent.clone(), "S", "B"));
		assertTrue(e.getMessage().contains("coordinated"));
	}

	@Test
	void sequenceSynchronizationRejectsCallerTransactionsAndInvalidBudget() {
		var c = FakeJdbc.connection(new java.util.concurrent.atomic.AtomicInteger(), new ArrayList<>(), s -> List.of());
		var seq = new Sequence("S").setSchemaName("APP");
		assertThrows(IllegalArgumentException.class, () -> d.synchronizeSequence(c, seq, BigInteger.TEN, 0));
		assertThrows(IllegalArgumentException.class, () -> d.synchronizeSequence(c, seq, BigInteger.TEN));
	}
}
