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
import java.io.IOException;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

/** Document-based fixtures do not load a provider or execute external code. */
class HiRDBDocumentedEnvironmentTest {
	@TempDir
	Path directory;

	private Table text(String charset, long length) {
		var t = new Table("T").setSchemaName("APP");
		t.getColumns().add(new Column("V").setDataType(DataType.VARCHAR).setLength(length).setCharacterSet(charset));
		return t;
	}

	@Test
	void utf16ColumnLengthCountsDestinationBytesRatherThanDatFileBytes() throws Exception {
		var t = text("UTF16", 8);
		String value = "漢字🙂";
		var p = HiRDBNativeLoad.prepare(t, List.of(Map.<String, Object>of("V", value)), directory.resolve("ok"),
				StandardCharsets.UTF_8);
		assertEquals("\"" + value + "\"\n", Files.readString(p.input(), StandardCharsets.UTF_8));
		t.getColumns().getFirst().setLength(6);
		assertThrows(IOException.class, () -> HiRDBNativeLoad.prepare(t, List.of(Map.<String, Object>of("V", value)),
				directory.resolve("too-long"), StandardCharsets.UTF_8));
	}

	@Test
	void incompatibleNativeCharsetsFailBeforeCreatingPackage() {
		var t = text("UTF16", 8);
		var dir = directory.resolve("bad");
		assertThrows(IllegalArgumentException.class,
				() -> HiRDBNativeLoad.prepare(t, List.of(), dir, Charset.forName("Shift_JIS")));
		assertFalse(Files.exists(dir));
		assertThrows(IllegalArgumentException.class,
				() -> HiRDBNativeLoad.prepare(t, List.of(), dir, StandardCharsets.UTF_16BE));
		t.getColumns().getFirst().setCharacterSet("EBCDIK");
		assertThrows(IllegalArgumentException.class,
				() -> HiRDBNativeLoad.prepare(t, List.of(), dir, StandardCharsets.UTF_8));
		t.getColumns().getFirst().setCharacterSet("UNKNOWN");
		assertThrows(UnsupportedOperationException.class,
				() -> HiRDBNativeLoad.prepare(t, List.of(), dir, StandardCharsets.UTF_8));
		t.getColumns().getFirst().setCharacterSet("UTF16").setDataTypeName("MVARCHAR");
		assertThrows(UnsupportedOperationException.class,
				() -> HiRDBNativeLoad.prepare(t, List.of(), dir, StandardCharsets.UTF_8));
	}

	@Test
	void invalidUtf16SurrogateIsRejectedRatherThanReplaced() {
		var t = text("UTF16", 8);
		assertThrows(IOException.class, () -> HiRDBNativeLoad.prepare(t, List.of(Map.<String, Object>of("V", "\uD800")),
				directory.resolve("invalid"), StandardCharsets.UTF_8));
	}

	private Map<String, Object> routine(String name, String language, String kind) {
		String external = language.equals("JAVA")
				? "probe.jar:example.Probe.one() returns " + (kind.equals("FUNCTION") ? "int" : "void")
				: "probe.dll!one";
		String source = "CREATE " + kind + " APP." + name + "() " + (kind.equals("FUNCTION") ? "RETURNS INTEGER " : "")
				+ "LANGUAGE " + language + " EXTERNAL NAME '" + external + "' PARAMETER STYLE "
				+ (language.equals("JAVA") ? "JAVA" : "RDSQL");
		byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
		return row("ROUTINE_SCHEMA", "APP", "ROUTINE_NAME", name, "SPECIFIC_NAME", name, "DEF_SOURCE", bytes,
				"SOURCE_SIZE", bytes.length, "ROUTINE_VALID", "Y", "N_PARAM", 0, "PARAMETER_NO", null,
				"EXTERNAL_LANGUAGE", language + " ", "EXTERNAL_NAME", external, "PARAMETER_STYLE",
				language.equals("JAVA") ? "JAVA" : "RDSQL", "ROUTINE_BODY", "E", "CLASS_NAME",
				language.equals("JAVA") ? "example.Probe" : null, "JAR_NAME",
				language.equals("JAVA") ? "probe.jar" : null, "DYNAMIC_RESULT_SETS", 0);
	}

	@Test
	void externalJavaAndCFunctionMetadataPreservesExecutableSourceInOneQuery() {
		var d = ((HiRDB) DialectHolder.defaultDialect).withOptions(Map.of(HiRDB.METADATA_CHARSET_OPTION, "UTF-8"));
		var calls = new AtomicInteger();
		var functions = d.getCatalogReader().getSchemaReader().getFunctionReader().getAllFull(FakeJdbc.connection(calls,
				new ArrayList<>(), sql -> List.of(routine("JF", "JAVA", "FUNCTION"), routine("CF", "C", "FUNCTION"))));
		assertEquals(1, calls.get());
		assertEquals(2, functions.size());
		for (var f : functions) {
			assertEquals(f.getName().equals("JF") ? "JAVA" : "C", f.getLanguage());
			assertTrue(f.getSpecifics().get("hirdb.EXTERNAL_NAME")
					.contains(f.getName().equals("JF") ? "probe.jar:" : "probe.dll!"));
			assertEquals(f.getDefinition().getFirst(),
					d.createSqlFactoryRegistry().createSql(f, SqlType.CREATE).getFirst().getSqlText());
		}
		assertEquals("example.Probe", functions.getFirst().getClassName());
	}

	@Test
	void externalProcedurePreservesJarAndParameterStyle() {
		var d = ((HiRDB) DialectHolder.defaultDialect).withOptions(Map.of(HiRDB.METADATA_CHARSET_OPTION, "UTF-8"));
		var calls = new AtomicInteger();
		var p = d.getCatalogReader().getSchemaReader().getProcedureReader().getAllFull(
				FakeJdbc.connection(calls, new ArrayList<>(), sql -> List.of(routine("JP", "JAVA", "PROCEDURE"))))
				.getFirst();
		assertEquals(1, calls.get());
		assertEquals("JAVA", p.getLanguage());
		assertEquals("probe.jar", p.getSpecifics().get("hirdb.JAR_NAME"));
		assertEquals(p.getDefinition().getFirst(),
				d.createSqlFactoryRegistry().createSql(p, SqlType.CREATE).getFirst().getSqlText());
	}

	@Test
	void externalTypeMemberMetadataIsBatchedWithCompleteDeclaration() {
		var attribute = row("TYPE_SCHEMA", "APP", "TYPE_NAME", "T", "N_ATTR", 1, "N_METHODS", 1, "N_LOB_ATTR", 0,
				"CONSTRUCTOR_VISIBILITY", "PUBLIC", "OBJECT_NAME", "X", "PARAMETER_NAME", "X", "ORDINAL_POSITION", 1,
				"ENCAPSULATION_LEVEL", "PUBLIC", "PARAM_DATA_TYPE", "INTEGER", "PARAM_DATA_LENGTH", "4", "MAX_ELM",
				null, "PARMCSET_NAME", null, "PARAMETER_MODE", null);
		String source = "FUNCTION F() RETURNS INTEGER LANGUAGE C EXTERNAL NAME 'probe.dll!one' PARAMETER STYLE RDSQL";
		var method = row("ROUTINE_SCHEMA", "APP", "ROUTINE_ADT_NAME", "T", "SPECIFIC_NAME", "TF", "ENCAPSULATION_LEVEL",
				"PUBLIC", "DEF_SOURCE", source.getBytes(StandardCharsets.UTF_8), "SOURCE_SIZE", source.length(),
				"ROUTINE_VALID", "Y", "EXTERNAL_LANGUAGE", "C", "EXTERNAL_NAME", "probe.dll!one", "PARAMETER_STYLE",
				"RDSQL");
		var calls = new AtomicInteger();
		var d = ((HiRDB) DialectHolder.defaultDialect).withOptions(Map.of(HiRDB.METADATA_CHARSET_OPTION, "UTF-8"));
		var type = d.getCatalogReader().getSchemaReader().getTypeReader()
				.getAllFull(FakeJdbc.connection(calls, new ArrayList<>(),
						sql -> sql.startsWith("SELECT ROUTINE_SCHEMA") ? List.of(method) : List.of(attribute)))
				.getFirst();
		assertEquals(2, calls.get());
		assertEquals("probe.dll!one", type.getSpecifics().get("hirdb.EXTERNAL_METHOD.1.EXTERNAL_NAME"));
		assertTrue(type.getDefinition().getFirst().contains(source));
		assertEquals(type.getDefinition().getFirst(),
				d.createSqlFactoryRegistry().createSql(type, SqlType.CREATE).getFirst().getSqlText());
	}

	private Table split(int ways) {
		var t = HiRDBLargeTransferPartitionTest.range("A", "B");
		var parts = t.getPartitioning().getPartitions();
		parts.clear();
		for (int n = 1; n <= ways; n++)
			parts.add(new Partition("P" + n).setTableSpaceName("X" + n)
					.setHighValue(n == ways ? "100" : Integer.toString(n)).setHighValueInclusive(true));
		parts.add(new Partition("TAIL").setTableSpaceName("B").setHighValue("MAXVALUE").setHighValueInclusive(true));
		return t;
	}

	@Test
	void documentedSixteenWayRangeSplitAndMergeExposeDestructiveScope() {
		var d = ((HiRDB) DialectHolder.defaultDialect);
		var old = HiRDBLargeTransferPartitionTest.range("A", "B");
		var split = split(16);
		var plan = d.planRangePartitionChange(old, split);
		assertTrue(plan.requiresDataReload());
		assertTrue(plan.requiresAdvancedHighAvailability());
		assertEquals(List.of("A"), plan.purgedRdAreas());
		assertEquals(16, plan.destinationRdAreas().size());
		assertFalse(plan.destinationRdAreas().contains("B"));
		var merge = d.planRangePartitionChange(split, old);
		assertEquals(16, merge.purgedRdAreas().size());
		assertEquals(List.of("A"), merge.destinationRdAreas());
		assertThrows(UnsupportedOperationException.class, () -> d.planRangePartitionChange(old, split(17)));
	}
}
