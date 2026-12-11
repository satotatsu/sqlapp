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
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.hirdb.resolver.HiRDBDialectResolver;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

/**
 * Document-based tests only; these do not prove server/driver compatibility.
 */
class HiRDBSqlTest {
	private final com.sqlapp.data.db.dialect.Dialect dialect = DialectHolder.defaultDialect;

	private List<String> sql(Object obj, SqlType type) {
		return dialect.createSqlFactoryRegistry().createSql(obj, type).stream().map(SqlOperation::getSqlText).toList();
	}

	private Table table(DataType type, Long length) {
		Table table = new Table("T");
		table.getColumns().add(new Column("C").setDataType(type).setLength(length));
		return table;
	}

	@Test
	void resolvesSupportedVersionAndServiceLoader() {
		var resolver = new HiRDBDialectResolver();
		assertInstanceOf(HiRDB.class, resolver.getDialect("HiRDB", 10, 8));
		assertInstanceOf(HiRDB.class, resolver.getDialect("hirdb", 0, 0));
		assertNull(resolver.getDialect("HiRDB", 9, 0));
		assertNull(resolver.getDialect("HiRDB", 11, 0));
		assertNull(resolver.getDialect("HiRDBX", 10, 0));
		assertNull(resolver.getDialect("Oracle", 10, 0));
		assertInstanceOf(HiRDB.class, DialectResolver.getInstance().getDialect(FakeJdbc.metadata("HiRDB", "10.08")));
	}

	@Test
	void generatesNativeTypesAndPrimaryKey() {
		Table table = new Table("T");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("AMOUNT").setDataType(DataType.DECIMAL).setLength(38).setScale(10));
		table.getColumns().add(new Column("LABEL").setDataType(DataType.VARCHAR).setLength(32000));
		table.getColumns().add(new Column("TS").setDataType(DataType.TIMESTAMP).setLength(6));
		table.getColumns().add(new Column("DATA").setDataType(DataType.VARBINARY).setLength(50000));
		UniqueConstraint pk = new UniqueConstraint("BACKING_INDEX").setPrimaryKey(true);
		pk.getColumns().add("ID");
		table.getConstraints().add(pk);
		String ddl = sql(table, SqlType.CREATE).getFirst().replaceAll("\\s+", " ").replace("( ", "(");
		for (String expected : List.of("ID INT", "DECIMAL(38,10)", "VARCHAR(32000)", "TIMESTAMP(6)", "BINARY(50000)",
				"PRIMARY KEY (ID"))
			assertTrue(ddl.contains(expected), expected + ": " + ddl);
		assertFalse(ddl.contains("CONSTRAINT BACKING_INDEX"));
		assertFalse(ddl.contains("MVARCHAR"));
	}

	@Test
	void acceptsOnlyEvenTimestampPrecision() {
		for (long length : new long[] { 0, 2, 4, 6 })
			assertFalse(sql(table(DataType.TIMESTAMP, length), SqlType.CREATE).isEmpty());
		for (long length : new long[] { -1, 1, 3, 5, 7 })
			assertThrows(IllegalArgumentException.class, () -> sql(table(DataType.TIMESTAMP, length), SqlType.CREATE));
	}

	@Test
	void rejectsLengthOverflowAndLossyMappings() {
		assertThrows(IllegalArgumentException.class, () -> sql(table(DataType.VARCHAR, 32001L), SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> sql(table(DataType.NVARCHAR, 16001L), SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> sql(table(DataType.CHAR, 30001L), SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> sql(table(DataType.TIME, 2L), SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> sql(table(DataType.VARBINARY, null), SqlType.CREATE));
		assertThrows(UnsupportedOperationException.class, () -> sql(table(DataType.BOOLEAN, null), SqlType.CREATE));
		assertThrows(UnsupportedOperationException.class, () -> sql(table(DataType.BIGINT, null), SqlType.CREATE));
	}

	@Test
	void createsUniqueIndexAndSeparateEscapedComments() {
		Table table = table(DataType.INT, null).setSchemaName("APP").setTableSpaceName("DATA01");
		table.setRemarks("customer's data");
		table.getColumns().getFirst().setRemarks("value");
		Index index = new Index("IX_T").setUnique(true).setTableSpaceName("INDEX01");
		index.getColumns().add("C");
		table.getIndexes().add(index);
		List<String> ddl = sql(table, SqlType.CREATE);
		assertEquals(4, ddl.size());
		assertTrue(ddl.get(0).contains("IN DATA01"));
		assertTrue(ddl.get(1).contains("CREATE UNIQUE INDEX"));
		assertTrue(ddl.get(1).contains("IN INDEX01"));
		assertTrue(ddl.get(2).contains("IS 'customer''s data'"));
		assertTrue(ddl.get(3).contains("COMMENT ON COLUMN"));
	}

	@Test
	void rejectsUnsupportedOperations() {
		Table table = table(DataType.INT, null);
		assertThrows(UnsupportedOperationException.class, () -> sql(table, SqlType.TRUNCATE));
		assertThrows(UnsupportedOperationException.class, () -> sql(table, SqlType.ALTER));
		UniqueConstraint uk = new UniqueConstraint("UK");
		uk.getColumns().add("C");
		table.getConstraints().add(uk);
		assertThrows(UnsupportedOperationException.class, () -> sql(table, SqlType.CREATE));
	}

	@Test
	void reconstructsCompleteViewDefinition() {
		View view = new View("V");
		view.setDefinition("CREATE VIEW V (X) AS SELECT C FROM T");
		assertEquals(view.getDefinition(), sql(view, SqlType.CREATE));
	}

	@Test
	void emitsViewColumnAliasesAndRejectsEmptyDefinition() {
		View view = new View("V");
		view.setStatement("SELECT C FROM T");
		view.getColumns().add(new Column("ALIAS"));
		String ddl = sql(view, SqlType.CREATE).getFirst().replaceAll("\\s+", " ").replace("( ", "(");
		assertTrue(ddl.contains("V (ALIAS) AS SELECT C FROM T"), ddl);
		assertThrows(IllegalArgumentException.class, () -> sql(new View("EMPTY"), SqlType.CREATE));
	}

	@Test
	void failsForUnregisteredSqlInsteadOfReturningAnEmptyScript() {
		assertThrows(UnsupportedOperationException.class, () -> sql(new Sequence("S"), SqlType.CREATE));
	}

	@Test
	void preservesMixedCharacterLiteralQuotes() {
		Column column = new Column("C");
		dialect.setDbType("MVARCHAR", 50L, null, column);
		assertEquals("M'customer''s data'", dialect.getSqlValueDefinition(column, "customer's data"));
	}

	@Test
	void preservesNativeMixedCharacterType() {
		Column column = new Column("C");
		assertTrue(dialect.setDbType("MVARCHAR", 50L, null, column));
		Table table = new Table("T");
		table.getColumns().add(column);
		assertTrue(sql(table, SqlType.CREATE).getFirst().contains("MVARCHAR(50)"));
	}
}
