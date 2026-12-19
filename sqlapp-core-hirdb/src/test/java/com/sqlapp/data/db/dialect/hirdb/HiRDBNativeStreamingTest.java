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
import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.*;

class HiRDBNativeStreamingTest {
	@TempDir
	Path temporary;

	private Table table(DataType type, long length) {
		var t = new Table("T").setSchemaName("APP");
		t.getColumns().add(new Column("V").setDataType(type).setLength(length));
		return t;
	}

	private String prepare(Table t, Object value) throws Exception {
		var p = HiRDBNativeLoad.prepare(t, List.of(Collections.singletonMap("V", value)),
				temporary.resolve(UUID.randomUUID().toString()), StandardCharsets.UTF_8);
		return Files.readString(p.input());
	}

	@Test
	void streamsLargeGeneratedXmlAndClosesFailingSources() throws Exception {
		class Generated extends Reader {
			int remaining = 8 * 1024 * 1024;
			boolean closed;

			public int read(char[] chars, int offset, int length) {
				assertTrue(length <= 8192);
				if (remaining == 0)
					return -1;
				int count = Math.min(length, remaining);
				Arrays.fill(chars, offset, offset + count, 'x');
				remaining -= count;
				return count;
			}

			public void close() {
				closed = true;
			}
		}
		var reader = new Generated();
		var plan = HiRDBNativeLoad.prepare(table(DataType.SQLXML, 1), List.of(Map.of("V", reader)),
				temporary.resolve("generated-xml"), StandardCharsets.UTF_8);
		assertTrue(reader.closed);
		assertTrue(Files.size(plan.input().resolveSibling("xml-0-0.xml")) > 8 * 1024 * 1024);
		class Failing extends ByteArrayInputStream {
			boolean closed;

			Failing() {
				super(new byte[3]);
			}

			public void close() {
				closed = true;
			}
		}
		var bad = new Failing();
		assertThrows(IOException.class, () -> prepare(table(DataType.BLOB, 2), bad));
		assertTrue(bad.closed);
		assertThrows(IOException.class, () -> prepare(table(DataType.REAL, 1), "1e-999"));
	}

	@Test
	void partialXmlDdlSupportsUniqueDescendingAndEscapedNamespaces() {
		var t = table(DataType.SQLXML, 1);
		var ix = new Index("IX").setIndexType(IndexType.Xml).setUnique(true);
		ix.getColumns().add(new ReferenceColumn("V").setOrder(Order.Desc));
		t.getIndexes().add(ix);
		ix.getSpecifics().putAll(Map.of("hirdb.PARTIAL_PATH", "declare namespace p='urn:sample';/p:r/@id",
				"hirdb.PARTIAL_TYPE", "DECIMAL(10,2)"));
		var factory = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		String ddl = factory.createSql(ix, com.sqlapp.data.db.sql.SqlType.CREATE).getFirst().getSqlText();
		assertTrue(ddl.contains("UNIQUE INDEX"), ddl);
		assertTrue(ddl.contains("V DESC"), ddl);
		assertTrue(ddl.contains("p=''urn:sample''"), ddl);
		assertTrue(ddl.endsWith("AS DECIMAL(10,2)"), ddl);
		ix.getSpecifics().put("hirdb.PARTIAL_TYPE", "VARCHAR(10);DROP TABLE T");
		assertThrows(IllegalArgumentException.class,
				() -> factory.createSql(ix, com.sqlapp.data.db.sql.SqlType.CREATE));
		ix.getSpecifics().put("hirdb.PARTIAL_TYPE", "INTEGER");
		ix.getSpecifics().put("hirdb.PARTIAL_UNIQUE_TAG", "N");
		assertThrows(IllegalArgumentException.class,
				() -> factory.createSql(ix, com.sqlapp.data.db.sql.SqlType.CREATE));
	}

	@Test
	void explicitBtreeUsesNativeBasicSyntax() {
		var t = table(DataType.INT, 1);
		var ix = new Index("IX").setIndexType(IndexType.BTree);
		ix.getColumns().add("V");
		t.getIndexes().add(ix);
		String ddl = DialectHolder.defaultDialect.createSqlFactoryRegistry()
				.createSql(ix, com.sqlapp.data.db.sql.SqlType.CREATE).getFirst().getSqlText();
		assertTrue(ddl.contains("ON"), ddl);
		assertFalse(ddl.contains("BTree"), ddl);
		assertFalse(ddl.contains("BTREE"), ddl);
	}

	@Test
	void consumesLargeBlobInBoundedReadsAndClosesIt() throws Exception {
		class Generated extends InputStream {
			int remaining = 8 * 1024 * 1024;
			boolean closed;

			public int read() {
				if (remaining == 0)
					return -1;
				remaining--;
				return 65;
			}

			public int read(byte[] b, int off, int len) {
				assertTrue(len <= 8192);
				if (remaining == 0)
					return -1;
				int count = Math.min(len, remaining);
				Arrays.fill(b, off, off + count, (byte) 65);
				remaining -= count;
				return count;
			}

			public byte[] readAllBytes() {
				throw new AssertionError("Materialized stream");
			}

			public void close() {
				closed = true;
			}
		}
		var source = new Generated();
		var t = table(DataType.BLOB, 8 * 1024 * 1024);
		var plan = HiRDBNativeLoad.prepare(t, List.of(Map.of("V", source)), temporary.resolve("blob"),
				StandardCharsets.UTF_8);
		assertTrue(source.closed);
		assertEquals(8 * 1024 * 1024, Files.size(plan.input().resolveSibling("lob-0-0.bin")));
		Files.writeString(plan.input().resolveSibling("lob-0-0.bin"), "changed");
		assertThrows(IOException.class, () -> plan.execute(Path.of("never"), Map.of(), Duration.ofSeconds(1)));
	}

	@Test
	void normalizesXmlReaderDeclarationAndPreservesEncodedPath() throws Exception {
		class Source extends StringReader {
			boolean closed;

			Source(String text) {
				super(text);
			}

			public void close() {
				closed = true;
				super.close();
			}
		}
		var source = new Source("\ufeff<?xml version=\"1.0\" encoding=\"UTF-16\"?><r>" + "x".repeat(100000) + "</r>");
		var plan = HiRDBNativeLoad.prepare(table(DataType.SQLXML, 1), List.of(Map.of("V", source)),
				temporary.resolve("reader"), StandardCharsets.UTF_8);
		assertTrue(source.closed);
		var text = Files.readString(plan.input().resolveSibling("xml-0-0.xml"));
		assertTrue(text.contains("encoding=\"UTF-8\""));
		assertTrue(text.endsWith("</r>"));
		assertFalse(text.contains("UTF-16"));
		var path = temporary.resolve("source.xml");
		Files.writeString(path, "<r/>");
		var raw = HiRDBNativeLoad.prepare(table(DataType.SQLXML, 1), List.of(Map.of("V", path)),
				temporary.resolve("path"), StandardCharsets.UTF_8);
		assertArrayEquals(Files.readAllBytes(path), Files.readAllBytes(raw.input().resolveSibling("xml-0-0.xml")));
	}

	@Test
	void rejectsOverlengthStreamsEmptyXmlAndMissingOrUnknownColumns() {
		assertThrows(IOException.class, () -> prepare(table(DataType.BLOB, 2), new ByteArrayInputStream(new byte[3])));
		assertThrows(IOException.class, () -> prepare(table(DataType.SQLXML, 1), new StringReader("")));
		assertThrows(IOException.class, () -> HiRDBNativeLoad.prepare(table(DataType.INT, 1), List.of(Map.of()),
				temporary.resolve("missing"), StandardCharsets.UTF_8));
		assertThrows(IllegalArgumentException.class, () -> HiRDBNativeLoad.prepare(table(DataType.INT, 1),
				List.of(Map.of("OTHER", 1)), temporary.resolve("unknown"), StandardCharsets.UTF_8));
	}

	@Test
	void lazilyConsumesRowsExactlyOnce() throws Exception {
		int[] consumed = { 0 };
		Iterable<Map<String, ?>> rows = () -> new Iterator<>() {
			int count;

			public boolean hasNext() {
				return count < 10000;
			}

			public Map<String, ?> next() {
				count++;
				consumed[0]++;
				return Map.of("V", count);
			}
		};
		var plan = HiRDBNativeLoad.prepare(table(DataType.INT, 1), rows, temporary.resolve("lazy"),
				StandardCharsets.UTF_8);
		assertEquals(10000, plan.suppliedRows());
		assertEquals(10000, consumed[0]);
	}

	@Test
	void formatsTemporalNationalFloatingAndIntervalValuesExactly() throws Exception {
		assertEquals("\"2024-02-29\"\n", prepare(table(DataType.DATE, 1), LocalDate.of(2024, 2, 29)));
		assertEquals("\"23:59:59\"\n", prepare(table(DataType.TIME, 1), LocalTime.of(23, 59, 59)));
		assertEquals("\"2024-02-29 12:34:56.123456\"\n",
				prepare(table(DataType.TIMESTAMP, 6), LocalDateTime.of(2024, 2, 29, 12, 34, 56, 123456000)));
		assertThrows(IOException.class,
				() -> prepare(table(DataType.TIMESTAMP, 4), LocalDateTime.of(2024, 2, 29, 12, 34, 56, 123456000)));
		assertThrows(IOException.class, () -> prepare(table(DataType.TIME, 1), LocalTime.of(1, 2, 3, 1)));
		assertEquals("\"日本\"\n", prepare(table(DataType.NVARCHAR, 2), "日本"));
		assertEquals("1.25\n", prepare(table(DataType.REAL, 1), 1.25f));
		assertThrows(IOException.class, () -> prepare(table(DataType.DOUBLE, 1), Double.NaN));
		assertThrows(IOException.class, () -> prepare(table(DataType.REAL, 1), Float.MIN_VALUE));
		assertTrue(prepare(table(DataType.INTERVAL_HOUR_TO_SECOND, 1), "PT1H2M3S").contains("010203."));
	}

	@Test
	void binaryEscapesQuotesWithoutTranscodingAndRejectsEmpty() throws Exception {
		byte[] bytes = new byte[256];
		for (int n = 0; n < 256; n++)
			bytes[n] = (byte) n;
		var p = HiRDBNativeLoad.prepare(table(DataType.VARBINARY, 256), List.of(Map.of("V", bytes)),
				temporary.resolve("binary"), StandardCharsets.UTF_8);
		byte[] actual = Files.readAllBytes(p.input());
		assertEquals(260, actual.length);
		assertEquals('"', actual[0]);
		assertEquals('\n', actual[259]);
		assertThrows(IOException.class, () -> prepare(table(DataType.VARBINARY, 1), new byte[0]));
	}
}
