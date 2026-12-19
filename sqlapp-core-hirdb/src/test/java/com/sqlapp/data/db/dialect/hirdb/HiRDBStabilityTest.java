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
import static com.sqlapp.data.db.dialect.hirdb.FakeJdbc.row;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.nio.charset.StandardCharsets;
import javax.xml.parsers.DocumentBuilderFactory;
import org.xml.sax.InputSource;
import java.io.StringReader;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class HiRDBStabilityTest {
	private final HiRDB dialect = (HiRDB) DialectHolder.defaultDialect;

	@Test
	void xmlTransportConfigurationParticipatesInDialectIdentity() {
		var utf8 = dialect.withOptions(Map.of(HiRDB.XML_JDBC_CHARSET_OPTION, "UTF-8"));
		var sjis = dialect.withOptions(Map.of(HiRDB.XML_JDBC_CHARSET_OPTION, "Shift_JIS"));
		var binary = utf8.withOptions(Map.of(HiRDB.XML_JDBC_LIMIT_OPTION, "1000000"));
		assertNotEquals(utf8, sjis);
		assertNotEquals(utf8, binary);
		assertNotEquals(dialect, utf8);
		var canonical = dialect.withOptions(Map.of(HiRDB.XML_JDBC_CHARSET_OPTION, "UTF8"));
		assertEquals(utf8, canonical);
		assertEquals(utf8.hashCode(), canonical.hashCode());
		assertEquals(4, new HashSet<>(List.of(dialect, utf8, sjis, binary)).size());
	}

	@Test
	void bomXmlIsNormalizedOnceAndRemainsParseable() throws Exception {
		for (String declaration : List.of("", "<?xml version=\"1.0\" encoding=\"UTF-16\"?>")) {
			String result = HiRDBXmlJdbcTypeHandler.withEncoding("\uFEFF" + declaration + "<root>日本語</root>",
					StandardCharsets.UTF_8);
			assertFalse(result.contains("\uFEFF"));
			assertEquals(result.indexOf("<?xml"), result.lastIndexOf("<?xml"));
			var document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
					.parse(new InputSource(new StringReader(result)));
			assertEquals("日本語", document.getDocumentElement().getTextContent());
		}
	}

	private Map<String, Object> index(boolean primary, int count, int ordinal, String name) {
		return row("TABLE_SCHEMA", "APP", "TABLE_NAME", "T", "INDEX_NAME", "IX", "COLUMN_NAME", name, "PRIMARY_KEY",
				primary ? "Y" : "N", "UNIQUE_TYPE", "U", "RDAREA_NAME", "INDEX01", "CLUSTER_KEY", "N",
				"INDEX_TYPE_NAME", null, "EXCEPT_VALUES", "N", "ASC_DESC", "A", "COLUMN_COUNT", count, "INDEX_ORDER",
				ordinal);
	}

	private List<?> read(boolean primary, List<Map<String, Object>> rows, AtomicInteger calls) {
		var c = FakeJdbc.connection(calls, new ArrayList<>(), sql -> rows);
		var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
		var indexes = new com.sqlapp.data.db.dialect.hirdb.metadata.HiRDBIndexReader(dialect);
		indexes.setReaderOptions(new com.sqlapp.data.db.metadata.ReaderOptions());
		return primary ? reader.getUniqueConstraintReader().getAll(c) : indexes.getAll(c);
	}

	@Test
	void compositeIndexAndPrimaryKeyRemainBatchedAndOrdered() {
		for (boolean primary : List.of(false, true)) {
			var calls = new AtomicInteger();
			var result = read(primary, List.of(index(primary, 2, 1, "A"), index(primary, 2, 2, "B")), calls);
			assertEquals(1, calls.get());
			assertEquals(1, result.size());
			var columns = primary ? ((UniqueConstraint) result.getFirst()).getColumns()
					: ((Index) result.getFirst()).getColumns();
			assertEquals(List.of("A", "B"), columns.stream().map(ReferenceColumn::getName).toList());
		}
	}

	@Test
	void incompleteIndexAndPrimaryKeyNeverBecomeShorterKeys() {
		for (boolean primary : List.of(false, true))
			assertThrows(RuntimeException.class,
					() -> read(primary, List.of(index(primary, 2, 1, "A")), new AtomicInteger()));
	}

	@Test
	void duplicateSkippedOrInconsistentIndexOrdinalsAreRejected() {
		for (boolean primary : List.of(false, true)) {
			for (var rows : List.of(List.of(index(primary, 2, 1, "A"), index(primary, 2, 1, "B")),
					List.of(index(primary, 3, 1, "A"), index(primary, 3, 3, "C")),
					List.of(index(primary, 2, 1, "A"), index(primary, 3, 2, "B")),
					List.of(index(primary, 2, 1, "A"), index(primary, 2, 2, "A"))))
				assertThrows(RuntimeException.class, () -> read(primary, rows, new AtomicInteger()));
			var invalid = index(primary, 1, 1, "A");
			invalid.put("ASC_DESC", "UNKNOWN");
			assertThrows(RuntimeException.class, () -> read(primary, List.of(invalid), new AtomicInteger()));
		}
	}

	@Test
	void ordinaryDmlAndAlterBoundariesRemainExplicit() {
		var table = new Table("T").setSchemaName("APP");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		var key = new UniqueConstraint("PK").setPrimaryKey(true);
		key.getColumns().add("ID");
		table.getConstraints().add(key);
		var registry = dialect.createSqlFactoryRegistry();
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.UPDATE));
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(table, SqlType.MERGE));
		table.getColumns().add(new Column("V").setDataType(DataType.VARCHAR).setLength(20));
		for (var type : List.of(SqlType.INSERT, SqlType.SELECT_TABLE, SqlType.UPDATE, SqlType.DELETE))
			assertFalse(registry.createSql(table, type).isEmpty());
		assertTrue(registry.getSqlFactory(table, SqlType.ALTER).createDiffSql(table.diff(table.clone())).isEmpty());
		var smaller = table.clone();
		smaller.getColumns().get("V").setLength(10);
		assertThrows(UnsupportedOperationException.class,
				() -> registry.getSqlFactory(table, SqlType.ALTER).createDiffSql(table.diff(smaller)));
	}
}
