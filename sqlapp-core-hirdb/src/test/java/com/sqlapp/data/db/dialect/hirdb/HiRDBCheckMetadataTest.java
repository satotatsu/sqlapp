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

import static com.sqlapp.data.db.dialect.hirdb.FakeJdbc.row;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.hirdb.metadata.HiRDBCheckConstraintReader;
import com.sqlapp.data.db.metadata.ReaderOptions;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.CheckConstraint;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;

/** Binary catalog source decoding, batching and recreation tests. */
class HiRDBCheckMetadataTest {
	private final HiRDB baseline = (HiRDB) DialectHolder.defaultDialect;
	private final AtomicInteger calls = new AtomicInteger();
	private final List<String> queries = new ArrayList<>();

	private List<CheckConstraint> read(HiRDB dialect, List<Map<String, Object>> rows) {
		var reader = new HiRDBCheckConstraintReader(dialect);
		reader.setReaderOptions(new ReaderOptions());
		return reader.getAll(FakeJdbc.connection(calls, queries, sql -> rows));
	}

	private Map<String, Object> source(String schema, String table, String name, byte[] bytes, int length,
			String pending) {
		return row("TABLE_SCHEMA", schema, "TABLE_NAME", table, "CONSTRAINT_NAME", name, "CHK_SOURCE", bytes,
				"CHK_SOURCE_LEN", length, "CHECK_PEND2", pending);
	}

	private Map<String, Object> source(String schema, String expression, Charset charset) {
		byte[] bytes = expression.getBytes(charset);
		return source(schema, "T", "CK", bytes, bytes.length, null);
	}

	@Test
	void readsMultipleSchemasWithOneQueryAndPreservesExpressionExactly() {
		HiRDB configured = baseline.withOptions(Map.of(HiRDB.METADATA_CHARSET_OPTION, "UTF-8"));
		String expression = "LABEL <> '禁止' AND\n ID > 0 ";
		var checks = read(configured, List.of(source("A", expression, StandardCharsets.UTF_8),
				source("B", "ID <> 5", StandardCharsets.UTF_8)));
		assertEquals(1, calls.get());
		assertEquals(2, checks.size());
		assertEquals(expression, checks.getFirst().getExpression());
		assertEquals("B", checks.get(1).getSchemaName());
		assertTrue(queries.getFirst().contains("MASTER.SQL_CHECKS"));
		Table table = new Table("T").setSchemaName("A");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT));
		table.getColumns().add(new Column("LABEL").setDataType(DataType.VARCHAR).setLength(20));
		table.getConstraints().add(checks.getFirst());
		String ddl = configured.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).getFirst().getSqlText();
		assertTrue(ddl.contains("CONSTRAINT CK CHECK (" + expression + ")"), ddl);
	}

	@Test
	void supportsExplicitWindowsJapaneseEncoding() {
		Charset charset = Charset.forName("windows-31j");
		String expression = "LABEL <> '禁止'";
		var checks = read(baseline.withOptions(Map.of(HiRDB.METADATA_CHARSET_OPTION, charset.name())),
				List.of(source("A", expression, charset)));
		assertEquals(expression, checks.getFirst().getExpression());
	}

	@Test
	void permitsUnspecifiedEncodingOnlyWhenThereAreNoChecks() {
		assertTrue(read(baseline, List.of()).isEmpty());
		RuntimeException error = assertThrows(RuntimeException.class,
				() -> read(baseline, List.of(source("A", "ID > 0", StandardCharsets.UTF_8))));
		assertTrue(causes(error).contains(HiRDB.METADATA_CHARSET_OPTION));
	}

	@Test
	void rejectsMalformedBytesInsteadOfReplacingCharacters() {
		var configured = baseline.withOptions(Map.of(HiRDB.METADATA_CHARSET_OPTION, "UTF-8"));
		RuntimeException error = assertThrows(RuntimeException.class,
				() -> read(configured, List.of(source("A", "T", "CK", new byte[] { (byte) 0xc3, 0x28 }, 2, null))));
		assertTrue(causes(error).contains("Cannot decode HiRDB CHECK source"));
	}

	@Test
	void rejectsTruncatedOrMissingSource() {
		var configured = baseline.withOptions(Map.of(HiRDB.METADATA_CHARSET_OPTION, "UTF-8"));
		for (var row : List.of(source("A", "T", "CK", new byte[] { 65 }, 2, null),
				source("A", "T", "CK", null, 1, null)))
			assertThrows(RuntimeException.class, () -> read(configured, List.of(row)));
	}

	@Test
	void rejectsDuplicateIdentityAndInvalidText() {
		var configured = baseline.withOptions(Map.of(HiRDB.METADATA_CHARSET_OPTION, "UTF-8"));
		var row = source("A", "ID > 0", StandardCharsets.UTF_8);
		assertThrows(RuntimeException.class, () -> read(configured, List.of(row, row)));
		for (String text : List.of(" ", "ID >\0 0"))
			assertThrows(RuntimeException.class,
					() -> read(configured, List.of(source("A", text, StandardCharsets.UTF_8))));
	}

	@Test
	void retainsPendingStateAndRefusesValidatedRecreation() {
		var configured = baseline.withOptions(Map.of(HiRDB.METADATA_CHARSET_OPTION, "UTF-8"));
		byte[] bytes = "ID > 0".getBytes(StandardCharsets.UTF_8);
		var check = read(configured, List.of(source("A", "T", "CK", bytes, bytes.length, "C"))).getFirst();
		assertEquals("C", check.getSpecifics().get("hirdb.CHECK_PEND2"));
		Table table = new Table("T");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT));
		table.getConstraints().add(check);
		assertThrows(UnsupportedOperationException.class,
				() -> configured.createSqlFactoryRegistry().createSql(table, SqlType.CREATE));
	}

	private String causes(Throwable error) {
		StringBuilder text = new StringBuilder();
		for (Throwable cause = error; cause != null; cause = cause.getCause())
			text.append(cause.getMessage()).append('\n');
		return text.toString();
	}
}
