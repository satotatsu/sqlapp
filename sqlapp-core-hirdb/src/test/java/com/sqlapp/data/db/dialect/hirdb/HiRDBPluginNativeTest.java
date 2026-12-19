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
import java.nio.file.*;
import java.nio.charset.*;
import java.time.Duration;
import java.io.IOException;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class HiRDBPluginNativeTest {
	@TempDir
	Path temporary;
	final HiRDB dialect = (HiRDB) DialectHolder.defaultDialect;

	@Test
	void nativeXmlSidecarsKeepServerEncodingNullsAndFingerprints() throws Exception {
		var t = new Table("T").setSchemaName("APP");
		t.getColumns().add(new Column("DOC").setDataType(DataType.SQLXML));
		var row = t.getRows().newElement();
		row.put("DOC", "<root>text</root>");
		t.getRows().add(row);
		var nil = t.getRows().newElement();
		nil.put("DOC", null);
		t.getRows().add(nil);
		var plan = dialect.prepareNativeLoad(t, temporary.resolve("xml"), Charset.forName("Shift_JIS"));
		assertTrue(Files.readString(plan.input().resolveSibling("xml-0-0.xml")).endsWith("<root>text</root>"));
		assertTrue(Files.readString(plan.input().resolveSibling("xml-0-0.xml")).contains("encoding=\"Shift_JIS\""));
		assertTrue(Files.readString(plan.input()).endsWith("\n\n"));
		assertTrue(plan.command(Path.of("pdload.exe")).containsAll(List.of("-K", "f", "-G", "xml")));
		assertTrue(Files.readString(plan.control()).contains("whitespace=preserve"));
		Files.writeString(plan.input().resolveSibling("xml-0-0.xml"), "tampered");
		assertThrows(IOException.class, () -> plan.execute(Path.of("must-not-run"), Map.of("PDDIR", "x", "PDUSER", "x"),
				Duration.ofSeconds(1)));
	}

	@Test
	void nativeXmlRejectsEmptyAndNonTextValues() throws Exception {
		for (Object value : List.of("", 42)) {
			var t = new Table("T").setSchemaName("APP");
			t.getColumns().add(new Column("DOC").setDataType(DataType.SQLXML));
			var row = t.getRows().newElement();
			row.put("DOC", value);
			t.getRows().add(row);
			assertThrows(IOException.class, () -> dialect.prepareNativeLoad(t,
					temporary.resolve(UUID.randomUUID().toString()), StandardCharsets.UTF_8));
		}
	}

	@Test
	void genericPluginDdlUsesQualifiedIdentityAndEscapesOptions() {
		var t = new Table("T").setSchemaName("APP");
		var c = new Column("DOC").setDataType(DataType.OTHER);
		c.getSpecifics().putAll(Map.of("hirdb.UDT_OWNER", "MASTER", "hirdb.UDT_NAME", "SGMLTEXT", "hirdb.PLUGIN_TYPE",
				"Y", "hirdb.PLUGIN_DESCRIPTION", "DTD='news'"));
		t.getColumns().add(c);
		String ddl = dialect.createSqlFactoryRegistry().createSql(t, SqlType.CREATE).getFirst().getSqlText();
		assertTrue(ddl.contains("MASTER.SGMLTEXT PLUGIN 'DTD=''news'''"), ddl);
		var index = new Index("IX").setIndexType(IndexType.Other).setTableSpaceName("LOB1");
		index.getColumns().add("DOC");
		t.getIndexes().add(index);
		assertThrows(IllegalArgumentException.class,
				() -> dialect.createSqlFactoryRegistry().createSql(index, SqlType.CREATE));
		index.getSpecifics().putAll(Map.of("hirdb.INDEX_TYPE_OWNER", "MASTER", "hirdb.INDEX_TYPE_NAME", "NGRAM",
				"hirdb.PLUGIN_DESCRIPTION", "X='v'"));
		ddl = dialect.createSqlFactoryRegistry().createSql(index, SqlType.CREATE).getFirst().getSqlText();
		assertTrue(ddl.contains("USING TYPE MASTER.NGRAM"));
		assertTrue(ddl.contains("PLUGIN 'X=''v'''"));
	}

	@Test
	void rebalanceRejectsUserUdtAndDeduplicatesValidatedPluginFunctions() throws Exception {
		var t = HiRDBHashNativeExtensionTest.hash(true);
		t.getColumns().add(new Column("DOC").setDataType(DataType.SQLXML));
		var c = new Column("V").setDataType(DataType.STRUCT);
		c.getSpecifics().putAll(Map.of("hirdb.UDT_OWNER", "MASTER", "hirdb.UDT_NAME", "SGMLTEXT"));
		t.getColumns().add(c);
		assertThrows(UnsupportedOperationException.class,
				() -> dialect.prepareNativeRebalance(t, temporary.resolve("user")));
		c.getSpecifics().put("hirdb.PLUGIN_TYPE", "Y");
		assertThrows(IllegalArgumentException.class,
				() -> dialect.prepareNativeRebalance(t, temporary.resolve("missing")));
		c.getSpecifics().putAll(Map.of("hirdb.REBALANCE_UNLOAD_FUNCTION", "UNSGMLTEXT(SGMLTEXT)",
				"hirdb.REBALANCE_RELOAD_FUNCTION", "SGMLTEXT(BLOB)"));
		t.getColumns().add(c.clone().setName("W"));
		var plan = dialect.prepareNativeRebalance(t, temporary.resolve("plugin"));
		String control = Files.readString(plan.manifest().resolveSibling("rebalance.ctl"));
		assertEquals(2, control.split("unld_func", -1).length - 1);
		assertTrue(control.contains("unld_func type=MASTER.XML,func=EXTRACTS(XML)"));
		assertTrue(control.contains("reld_func type=MASTER.XML,func=XML(binary)"));
		assertTrue(control.contains("reld_func type=MASTER.SGMLTEXT,func=SGMLTEXT(blob)"));
		c.getSpecifics().put("hirdb.REBALANCE_UNLOAD_FUNCTION", "BAD(X)\nreport other");
		assertThrows(IllegalArgumentException.class, () -> dialect.prepareNativeRebalance(t, temporary.resolve("bad")));
	}
}
