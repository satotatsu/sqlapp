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
import java.io.ByteArrayInputStream;
import java.nio.charset.Charset;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class HiRDBLargeTransferPartitionTest {
	final HiRDB dialect = (HiRDB) DialectHolder.defaultDialect;

	@Test
	void binaryXmlUsesActualCharsetAndBoundedReadAndWrite() throws Exception {
		var h = new HiRDBXmlJdbcTypeHandler("Shift_JIS", 65536);
		var c = new Column("DOC").setDataType(DataType.SQLXML);
		assertEquals("XMLPARSE(DOCUMENT ? AS BINARY(65536) PRESERVE WHITESPACE)", h.writeExpression("?", c));
		assertEquals("XMLSERIALIZE(DOC AS BINARY(65536) INCLUDING XMLDECLARATION)", h.readExpression("DOC", c));
		var values = new ArrayList<Object>();
		var st = FakeJdbc.proxy(PreparedStatement.class, (p, m, a) -> {
			if (m.getName().equals("setBytes"))
				values.add(a[1]);
			return FakeJdbc.fallback(m.getReturnType());
		});
		h.setObject(st, 1, "<r>" + "日本語".repeat(6000) + "</r>");
		var bytes = (byte[]) values.getFirst();
		assertTrue(bytes.length > 32000);
		var rs = FakeJdbc.proxy(ResultSet.class,
				(p, m, a) -> m.getName().equals("getBinaryStream") ? new ByteArrayInputStream(bytes)
						: FakeJdbc.fallback(m.getReturnType()));
		assertTrue(((String) h.getObject(rs, 1)).contains("日本語".repeat(6000)));
		assertThrows(SQLException.class, () -> h.setObject(st, 1, "<r>" + "x".repeat(65536) + "</r>"));
		assertEquals(1, values.size());
		var tooLong = FakeJdbc.proxy(ResultSet.class, (p, m, a) -> new ByteArrayInputStream(new byte[65537]));
		assertThrows(SQLException.class, () -> h.getObject(tooLong, 1));
		var invalid = FakeJdbc.proxy(ResultSet.class,
				(p, m, a) -> new ByteArrayInputStream(new byte[] { (byte) 0x81 }));
		assertThrows(SQLException.class, () -> h.getObject(invalid, "DOC"));
		assertThrows(IllegalStateException.class,
				() -> new HiRDBXmlJdbcTypeHandler(null, 65536).readExpression("DOC", c));
		assertDoesNotThrow(() -> dialect.withOptions(Map.of(HiRDB.XML_JDBC_LIMIT_OPTION, "5000000")));
	}

	@Test
	void intervalExpressionsKeepDriverParametersDecimal() {
		for (var type : List.of(DataType.INTERVAL_YEAR_TO_DAY, DataType.INTERVAL_HOUR_TO_SECOND)) {
			var h = new HiRDBIntervalJdbcTypeHandler(type);
			int width = type == DataType.INTERVAL_YEAR_TO_DAY ? 8 : 6;
			String nativeType = type == DataType.INTERVAL_YEAR_TO_DAY ? "INTERVAL YEAR TO DAY"
					: "INTERVAL HOUR TO SECOND";
			assertEquals("CAST(V AS DECIMAL(" + width + ",0))", h.readExpression("V", new Column("V")));
			assertEquals("CAST(CAST(? AS DECIMAL(" + width + ",0)) AS " + nativeType + ")",
					h.writeExpression("?", new Column("V")));
		}
	}

	@Test
	void generatedJdbcSqlUsesTransportHooksAndLiteralsPreserveWhitespace() {
		var d = dialect.withOptions(
				Map.of(HiRDB.XML_JDBC_CHARSET_OPTION, "Shift_JIS", HiRDB.XML_JDBC_LIMIT_OPTION, "1000000"));
		var t = new Table("T").setSchemaName("APP");
		t.getColumns().add(new Column("Y").setDataType(DataType.INTERVAL_YEAR_TO_DAY));
		t.getColumns().add(new Column("DOC").setDataType(DataType.SQLXML));
		var registry = d.createSqlFactoryRegistry();
		registry.getOptions().setJdbcRead(true);
		String read = registry.createSql(t, SqlType.SELECT_TABLE).getFirst().getSqlText();
		assertTrue(read.contains("CAST("));
		assertTrue(read.contains("DECIMAL(8,0)"));
		assertTrue(read.contains("AS BINARY(1000000)"));
		String write = registry.createSql(t, SqlType.INSERT).getFirst().getSqlText();
		assertTrue(write.contains("CAST(CAST("));
		assertTrue(write.contains("AS INTERVAL YEAR TO DAY"));
		assertTrue(write.contains("PRESERVE WHITESPACE"));
		assertTrue(
				d.getSqlValueDefinition(t.getColumns().get("DOC"), "<r>  x  </r>").endsWith(" PRESERVE WHITESPACE)"));
	}

	@Test
	void rangeMaxSplitAndMergedTailKeepMaxSentinelAndRejectCombinedChanges() {
		var old = range("A", "B");
		var target = range("A", "X", "Y");
		var plan = dialect.planRangePartitionChange(old, target);
		assertTrue(plan.sql().contains("((MAX))"));
		assertEquals(List.of("B"), plan.purgedRdAreas());
		assertTrue(dialect.planRangePartitionChange(target, old).sql().contains("(MAX)"));
		target.setRemarks("unrelated change");
		assertThrows(IllegalArgumentException.class, () -> dialect.planRangePartitionChange(old, target));
	}

	static Table range(String... areas) {
		var t = new Table("T").setSchemaName("APP");
		t.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		var p = new Partitioning(PartitioningType.Range);
		p.getPartitioningColumns().add("ID");
		for (int n = 0; n < areas.length; n++)
			p.getPartitions()
					.add(new Partition("P" + (n + 1)).setTableSpaceName(areas[n])
							.setHighValue(n == areas.length - 1 ? "MAXVALUE" : Integer.toString((n + 1) * 100))
							.setHighValueInclusive(true));
		t.setPartitioning(p);
		return t;
	}

	@Test
	void rangePlansExposePurgedAreasAndPreserveOutsidePartitions() {
		var old = range("A", "B", "C");
		var split = range("X", "Y", "B", "C");
		split.getPartitioning().getPartitions().get(0).setHighValue("50");
		split.getPartitioning().getPartitions().get(1).setHighValue("100");
		split.getPartitioning().getPartitions().get(2).setHighValue("200");
		var plan = dialect.planRangePartitionChange(old, split);
		assertEquals("ALTERTABLEAPP.TCHANGERDAREA((100))INTO((X)50,(Y))", plan.sql().replaceAll("\\s+", ""));
		assertEquals(List.of("A"), plan.purgedRdAreas());
		assertEquals(List.of("X", "Y"), plan.destinationRdAreas());
		assertTrue(plan.requiresDataReload());
		assertTrue(plan.requiresAdvancedHighAvailability());
		var merge = dialect.planRangePartitionChange(split, old);
		assertTrue(merge.sql().replaceAll("\\s+", "").contains("((50),(100))INTOA"));
		assertEquals(List.of("X", "Y"), merge.purgedRdAreas());
		assertThrows(UnsupportedOperationException.class, () -> dialect.createSqlFactoryRegistry()
				.getSqlFactory(old, SqlType.ALTER).createDiffSql(old.diff(split)));
	}

	@Test
	void rangePlannerRejectsAmbiguousOrUnimplementedChanges() {
		var old = range("A", "B", "C");
		var target = range("X", "Y", "B", "C");
		assertThrows(UnsupportedOperationException.class, () -> dialect.planRangePartitionChange(old, target));
		target.getPartitioning().getPartitions().get(0).setTableSpaceName("B");
		assertThrows(IllegalArgumentException.class, () -> dialect.planRangePartitionChange(old, target));
		assertThrows(UnsupportedOperationException.class, () -> dialect.planRangePartitionChange(old, old));
		var withLob = old.clone();
		withLob.getColumns().add(new Column("BLOB").setDataType(DataType.BLOB));
		assertThrows(IllegalArgumentException.class, () -> dialect.planRangePartitionChange(withLob, target));
	}

	@Test
	void hashAppendPreservesPrefixAndRejectsRoutingChanges() {
		var old = range("A", "B");
		old.getPartitioning().setPartitioningType(PartitioningType.Hash);
		old.getPartitioning().getPartitions().forEach(p -> p.setHighValue((String) null));
		var target = old.clone();
		target.getPartitioning().getPartitions().add(new Partition("P3").setTableSpaceName("C"));
		var factory = dialect.createSqlFactoryRegistry().getSqlFactory(old, SqlType.ALTER);
		assertEquals("ALTER TABLE APP.T ADD RDAREA C", factory.createDiffSql(old.diff(target)).getFirst().getSqlText());
		target.getPartitioning().getPartitions().getFirst().setTableSpaceName("D");
		assertThrows(UnsupportedOperationException.class, () -> factory.createDiffSql(old.diff(target)));
		assertThrows(UnsupportedOperationException.class, () -> factory.createDiffSql(target.diff(old)));
	}
}
