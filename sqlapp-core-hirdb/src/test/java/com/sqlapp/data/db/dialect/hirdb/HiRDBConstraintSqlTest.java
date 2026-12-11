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
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.CascadeRule;
import com.sqlapp.data.schemas.CheckConstraint;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ForeignKeyConstraint;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.UniqueConstraint;

/** Constraint syntax and loss-prevention tests; no server is used. */
class HiRDBConstraintSqlTest {
	private final HiRDB dialect = (HiRDB) DialectHolder.defaultDialect;

	private record Fixture(Table parent, Table child, ForeignKeyConstraint key) {
	}

	private Fixture fixture() {
		Schema schema = new Schema("APP");
		Table parent = new Table("PARENT"), child = new Table("CHILD");
		schema.getTables().add(parent);
		schema.getTables().add(child);
		for (String name : List.of("A", "B")) {
			parent.getColumns().add(new Column(name).setDataType(DataType.INT));
			child.getColumns().add(new Column(name).setDataType(DataType.INT));
		}
		UniqueConstraint primary = new UniqueConstraint("PK_PARENT").setPrimaryKey(true);
		primary.getColumns().add("A");
		primary.getColumns().add("B");
		parent.getConstraints().add(primary);
		ForeignKeyConstraint key = new ForeignKeyConstraint("FK_PARENT");
		key.getColumns().add(child.getColumns().get("A"));
		key.getColumns().add(child.getColumns().get("B"));
		key.setRelatedColumns(parent.getColumns().get("A"), parent.getColumns().get("B"));
		child.getConstraints().add(key);
		return new Fixture(parent, child, key);
	}

	private String sql(Dialect dialect, Object obj, SqlType type) {
		return dialect.createSqlFactoryRegistry().createSql(obj, type).stream().map(SqlOperation::getSqlText)
				.reduce((a, b) -> a + "\n" + b).orElseThrow().replaceAll("\\s+", " ").replace("( ", "(")
				.replace(" ,", ",");
	}

	@Test
	void createsNamedCheckAndCompositeForeignKeyUsingReferencedPrimaryKey() {
		Fixture f = fixture();
		f.child().getConstraints().add(new CheckConstraint("CK_POSITIVE", "A > 0 AND B >= 0"));
		f.key().setDeleteRule(CascadeRule.Cascade).setUpdateRule(CascadeRule.Restrict);
		String ddl = sql(dialect, f.child(), SqlType.CREATE);
		assertTrue(ddl.contains("CONSTRAINT CK_POSITIVE CHECK (A > 0 AND B >= 0)"), ddl);
		assertTrue(ddl.contains(
				"CONSTRAINT FK_PARENT FOREIGN KEY (A, B) REFERENCES APP.PARENT ON DELETE CASCADE ON UPDATE RESTRICT"),
				ddl);
		assertFalse(ddl.contains("REFERENCES APP.PARENT ("));
	}

	@Test
	void supportsTrailingConstraintNamesWithoutChangingTheSharedDialect() {
		HiRDB configured = dialect.withOptions(Map.of(HiRDB.CONSTRAINT_NAME_POSITION_OPTION, "trailing"));
		Fixture f = fixture();
		f.child().getConstraints().add(new CheckConstraint("CK_POSITIVE", "A > 0"));
		String ddl = sql(configured, f.child(), SqlType.CREATE);
		assertTrue(ddl.contains("CHECK (A > 0) CONSTRAINT CK_POSITIVE"), ddl);
		assertTrue(ddl.contains("REFERENCES APP.PARENT CONSTRAINT FK_PARENT"), ddl);
		assertEquals(HiRDB.ConstraintNamePosition.LEADING, dialect.getConstraintNamePosition());
		assertNotEquals(dialect, configured);
		assertEquals(configured, dialect.withOptions(Map.of(HiRDB.CONSTRAINT_NAME_POSITION_OPTION, "TRAILING")));
	}

	@Test
	void generatesStandalonePrimaryKeyAddAndDropWithoutIndexName() {
		Fixture f = fixture();
		UniqueConstraint primary = f.parent().getConstraints().getPrimaryKeyConstraint();
		primary.getSpecifics().put("hirdb.RDAREA_NAME", "INDEX01");
		String ddl = sql(dialect, primary, SqlType.CREATE);
		assertTrue(ddl.contains("ALTER TABLE APP.PARENT ADD PRIMARY KEY (A, B) IN INDEX01"), ddl);
		assertEquals("ALTER TABLE APP.PARENT DROP PRIMARY KEY", sql(dialect, primary, SqlType.DROP).strip());
		assertThrows(IllegalArgumentException.class,
				() -> sql(dialect, new UniqueConstraint("PK").setPrimaryKey(true), SqlType.CREATE));
	}

	@Test
	void rejectsStandaloneForeignKeyAndCheckCreation() {
		Fixture f = fixture();
		CheckConstraint check = new CheckConstraint("CK", "A > 0");
		f.child().getConstraints().add(check);
		assertThrows(UnsupportedOperationException.class, () -> sql(dialect, f.key(), SqlType.CREATE));
		assertThrows(UnsupportedOperationException.class, () -> sql(dialect, check, SqlType.CREATE));
		assertThrows(UnsupportedOperationException.class, () -> sql(dialect, check, SqlType.DROP));
	}

	@Test
	void refusesToDiscardReorderedOrNonPrimaryReferencedColumns() {
		Fixture f = fixture();
		f.key().setRelatedColumns(f.parent().getColumns().get("B"), f.parent().getColumns().get("A"));
		assertThrows(IllegalArgumentException.class, () -> sql(dialect, f.child(), SqlType.CREATE));
		f.key().setRelatedColumns(f.parent().getColumns().get("A"));
		assertThrows(IllegalArgumentException.class, () -> sql(dialect, f.child(), SqlType.CREATE));
	}

	@Test
	void requiresReferencedPrimaryKeyToBeAvailableInSchema() {
		Fixture f = fixture();
		f.parent().getConstraints().clear();
		assertThrows(IllegalArgumentException.class, () -> sql(dialect, f.child(), SqlType.CREATE));
	}

	@Test
	void omitsOptionalReferencedColumnsWhenPrimaryKeyIsUnambiguous() {
		Fixture f = fixture();
		f.key().getRelatedColumns().clear();
		f.key().setRelatedTableName("PARENT").setRelatedTableSchemaName("APP");
		assertTrue(sql(dialect, f.child(), SqlType.CREATE).contains("REFERENCES APP.PARENT"));
	}

	@Test
	void rejectsUnsupportedRulesAndConstraintState() {
		Fixture f = fixture();
		f.key().setDeleteRule(CascadeRule.SetNull);
		assertThrows(UnsupportedOperationException.class, () -> sql(dialect, f.child(), SqlType.CREATE));
		f.key().setDeleteRule(CascadeRule.Cascade);
		f.key().getSpecifics().put("hirdb.CHECK_PEND", "C");
		assertThrows(UnsupportedOperationException.class, () -> sql(dialect, f.child(), SqlType.CREATE));
		f.key().getSpecifics().clear();
		f.key().setEnable(false);
		assertThrows(UnsupportedOperationException.class, () -> sql(dialect, f.child(), SqlType.CREATE));
	}

	@Test
	void skipsVirtualRelationsAndRejectsEmptyCheckExpression() {
		Fixture f = fixture();
		f.key().setVirtual(true);
		assertFalse(sql(dialect, f.child(), SqlType.CREATE).contains("FOREIGN KEY"));
		f.child().getConstraints().add(new CheckConstraint("CK", " "));
		assertThrows(IllegalArgumentException.class, () -> sql(dialect, f.child(), SqlType.CREATE));
	}

	@Test
	void supportsColumnChecksThroughTheSameConstraintFactory() {
		Fixture f = fixture();
		f.key().setVirtual(true);
		f.child().getColumns().get("A").setCheck("A > 0");
		assertTrue(sql(dialect, f.child(), SqlType.CREATE).contains("A INT CHECK (A > 0)"));
		f.child().getColumns().get("A").getCheckConstraint().getSpecifics().put("hirdb.CHECK_PEND2", "C");
		assertThrows(UnsupportedOperationException.class, () -> sql(dialect, f.child(), SqlType.CREATE));
	}

	@Test
	void resolverAppliesOptionsWithoutMutatingDefaultsAndRejectsInvalidValues() {
		var configured = (HiRDB) DialectResolver.getInstance().getDialect(FakeJdbc.metadata("HiRDB", "10.00"),
				Map.of(HiRDB.METADATA_CHARSET_OPTION, "utf8", HiRDB.CONSTRAINT_NAME_POSITION_OPTION, "TRAILING"));
		assertEquals("UTF-8", configured.getMetadataCharset().name());
		assertNull(dialect.getMetadataCharset());
		assertEquals(configured, dialect.withOptions(
				Map.of(HiRDB.METADATA_CHARSET_OPTION, "UTF-8", HiRDB.CONSTRAINT_NAME_POSITION_OPTION, "TRAILING")));
		assertEquals(configured.hashCode(), dialect.withOptions(
				Map.of(HiRDB.METADATA_CHARSET_OPTION, "utf8", HiRDB.CONSTRAINT_NAME_POSITION_OPTION, "TRAILING"))
				.hashCode());
		for (var options : List.of(Map.of("hirdb.unknown", "x"), Map.of(HiRDB.METADATA_CHARSET_OPTION, " "),
				Map.of(HiRDB.METADATA_CHARSET_OPTION, "invalid-charset"),
				Map.of(HiRDB.CONSTRAINT_NAME_POSITION_OPTION, "MIDDLE")))
			assertThrows(IllegalArgumentException.class, () -> dialect.withOptions(options));
	}
}
