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
import java.sql.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class HiRDBTransferAlterTest {
	final HiRDB dialect = (HiRDB) DialectHolder.defaultDialect;

	@Test
	void xmlOptionsAreIsolatedAndRequireAnActualCharsetForWrites() {
		var column = new Column("DOC").setDataType(DataType.SQLXML);
		var plain = dialect.getDbDataTypes().getDbType(DataType.SQLXML).getJdbcTypeHandler();
		assertThrows(IllegalStateException.class, () -> plain.writeExpression("?", column));
		var configured = dialect
				.withOptions(Map.of(HiRDB.XML_JDBC_CHARSET_OPTION, "Shift_JIS", HiRDB.XML_JDBC_LIMIT_OPTION, "1024"));
		var handler = configured.getDbDataTypes().getDbType(DataType.SQLXML).getJdbcTypeHandler();
		assertEquals("XMLPARSE(DOCUMENT CAST(? AS VARCHAR(1024)) PRESERVE WHITESPACE)",
				handler.writeExpression("?", column));
		assertEquals("XMLSERIALIZE(DOC AS VARCHAR(1024) INCLUDING XMLDECLARATION)",
				handler.readExpression("DOC", column));
		assertThrows(IllegalStateException.class, () -> plain.writeExpression("?", column));
		assertThrows(IllegalArgumentException.class,
				() -> dialect.withOptions(Map.of(HiRDB.XML_JDBC_LIMIT_OPTION, "5000001")));
		assertThrows(IllegalArgumentException.class,
				() -> dialect.withOptions(Map.of(HiRDB.XML_JDBC_CHARSET_OPTION, "UTF-16")));
	}

	@Test
	void xmlBindingPreservesTextAndRejectsLossyEncodingAndOversize() throws Exception {
		var bound = new ArrayList<Object>();
		var stmt = FakeJdbc.proxy(PreparedStatement.class, (p, m, a) -> {
			if (m.getName().equals("setString"))
				bound.add(a[1]);
			return FakeJdbc.fallback(m.getReturnType());
		});
		var handler = new HiRDBXmlJdbcTypeHandler("Shift_JIS", 200);
		handler.setObject(stmt, 1, "<?xml version='1.0' encoding='UTF-8'?><root>日本語</root>");
		assertTrue(bound.getFirst().toString().contains("encoding=\"Shift_JIS\""));
		assertTrue(bound.getFirst().toString().contains("日本語"));
		assertThrows(SQLException.class, () -> handler.setObject(stmt, 1, "<r>😀</r>"));
		assertThrows(SQLException.class, () -> handler.setObject(stmt, 1, "<r>" + "x".repeat(201) + "</r>"));
		assertThrows(SQLException.class, () -> handler.setObject(stmt, 1, new byte[] { 1 }));
		assertEquals(1, bound.size());
	}

	@Test
	void arrayBindingUsesTypedElementsAndRejectsUnknownBounds() throws Exception {
		var bound = new ArrayList<Object>();
		var stmt = FakeJdbc.proxy(PreparedStatement.class, (p, m, a) -> {
			if (m.getName().equals("setObject")) {
				bound.add(a[1]);
				assertEquals(Types.INTEGER, a[2]);
			}
			return FakeJdbc.fallback(m.getReturnType());
		});
		var column = new Column("A").setDataType(DataType.INT).setArrayDimension(1).setArrayDimensionLowerBound(1)
				.setArrayDimensionUpperBound(3);
		var handler = dialect.getDbDataTypes().getDbType(DataType.INT).getJdbcTypeHandler();
		handler.setObject(stmt, 1, Arrays.asList(1, null, 3), column);
		assertInstanceOf(Integer[].class, bound.getFirst());
		assertArrayEquals(new Integer[] { 1, null, 3 }, (Integer[]) bound.getFirst());
		assertThrows(SQLException.class, () -> handler.setObject(stmt, 1, new int[] { 1, 2, 3, 4 }, column));
		assertThrows(SQLException.class, () -> handler.setObject(stmt, 1, List.of(List.of(1)), column));
		column.setArrayDimensionLowerBound(0);
		assertThrows(SQLException.class, () -> handler.setObject(stmt, 1, new int[] { 1 }, column));
		assertEquals(1, bound.size());
	}

	private Table original() {
		var t = new Table("T").setSchemaName("APP");
		t.getSpecifics().put("hirdb.ENQ_RESOURCE_SIZE", "P");
		t.getColumns().add(new Column("N").setDataType(DataType.INT).setNotNull(true));
		var blob = new Column("B").setDataType(DataType.BLOB).setLength(1024);
		blob.getSpecifics().putAll(Map.of("hirdb.LOB_RDAREA", "L1", "hirdb.RECOVERY_TYPE", "A"));
		t.getColumns().add(blob);
		return t;
	}

	@Test
	void alterLockRecoveryAndNativeDefaultUseNativeClauses() {
		var t = original();
		var target = t.clone();
		target.getSpecifics().put("hirdb.ENQ_RESOURCE_SIZE", "R");
		target.getColumns().get("B").getSpecifics().put("hirdb.RECOVERY_TYPE", "P");
		target.getColumns().get("N").getSpecifics().put("hirdb.DEFAULT_COLUMN", "Y");
		var ops = dialect.createSqlFactoryRegistry().getSqlFactory(t, SqlType.ALTER).createDiffSql(t.diff(target));
		String sql = ops.stream().map(o -> o.getSqlText()).collect(java.util.stream.Collectors.joining(";"));
		assertTrue(sql.contains("CHANGE LOCK ROW"));
		assertTrue(sql.contains("CHANGE B RECOVERY PARTIAL"));
		assertTrue(sql.contains("CHANGE N WITH DEFAULT"));
	}

	@Test
	void alterDoesNotDropUnsupportedPlacementOrDefaultRemoval() {
		var t = original();
		var target = t.clone();
		target.getColumns().get("B").getSpecifics().put("hirdb.LOB_RDAREA", "L2");
		assertThrows(UnsupportedOperationException.class,
				() -> dialect.createSqlFactoryRegistry().getSqlFactory(t, SqlType.ALTER).createDiffSql(t.diff(target)));
		var withDefault = original();
		withDefault.getColumns().get("N").getSpecifics().put("hirdb.DEFAULT_COLUMN", "Y");
		var removed = withDefault.clone();
		removed.getColumns().get("N").getSpecifics().remove("hirdb.DEFAULT_COLUMN");
		assertThrows(UnsupportedOperationException.class, () -> dialect.createSqlFactoryRegistry()
				.getSqlFactory(withDefault, SqlType.ALTER).createDiffSql(withDefault.diff(removed)));
	}
}
