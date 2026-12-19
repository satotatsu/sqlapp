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
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.*;

class HiRDBEnvironmentAssessmentTest {
	private static Map<String, Object> provider(String owner, String name, String kind) {
		return row("TYPE_SCHEMA", owner, "TYPE_NAME", name, "PLUGIN_NAME", "PROVIDER_" + name, "PLUGIN_TYPE", kind,
				"PLUGIN_VERSION", "10-00");
	}

	private static Table xml(Schema schema, String name) {
		var table = new Table(name);
		schema.getTables().add(table);
		table.getColumns().add(new Column("DOC").setDataType(DataType.SQLXML));
		table.getIndexes().add(new Index("IX").setIndexType(IndexType.Xml));
		return table;
	}

	@Test
	void allRequirementsUseOneCatalogQueryAndImmutableResults() throws Exception {
		var schema = new Schema("APP");
		for (int i = 0; i < 30; i++)
			xml(schema, "T" + i);
		var calls = new AtomicInteger();
		var queries = new ArrayList<String>();
		var connection = FakeJdbc.connection(calls, queries,
				sql -> List.of(provider("MASTER ", "XML ", "D "), provider("MASTER", "IXXML", "I")));
		var result = ((HiRDB) DialectHolder.defaultDialect).assessEnvironment(connection, schema);
		assertEquals(1, calls.get());
		assertTrue(queries.getFirst().contains("MASTER.SQL_PLUGINS"));
		assertEquals(2, result.providers().size());
		assertTrue(result.registrationsSatisfied());
		assertTrue(result.manualChecks().stream().anyMatch(s -> s.contains("no runtime binary")));
		assertThrows(UnsupportedOperationException.class, () -> result.providers().clear());
		assertThrows(UnsupportedOperationException.class, () -> result.manualChecks().clear());
	}

	@Test
	void partialXmlDoesNotRequireTheIxxmlProvider() throws Exception {
		var schema = new Schema("APP");
		var table = xml(schema, "T");
		table.getIndexes().getFirst().getSpecifics().put("hirdb.PARTIAL_PATH", "/root/value");
		var result = HiRDBEnvironmentAssessment.inspect(FakeJdbc.connection(new AtomicInteger(), new ArrayList<>(),
				sql -> List.of(provider("MASTER", "XML", "D"))), schema);
		assertTrue(result.registrationsSatisfied());
		assertEquals(1, result.providers().size());
	}

	@Test
	void missingOrWrongKindGenericProvidersRemainUnverified() throws Exception {
		var schema = new Schema("APP");
		var table = new Table("T");
		schema.getTables().add(table);
		var column = new Column("DOC").setDataType(DataType.OTHER);
		table.getColumns().add(column);
		column.getSpecifics().put("hirdb.PLUGIN_TYPE", "Y");
		column.getSpecifics().put("hirdb.UDT_OWNER", "APP");
		column.getSpecifics().put("hirdb.UDT_NAME", "OPAQUE");
		var index = new Index("IX").setIndexType(IndexType.Other);
		table.getIndexes().add(index);
		index.getSpecifics().put("hirdb.INDEX_TYPE_OWNER", "APP");
		index.getSpecifics().put("hirdb.INDEX_TYPE_NAME", "OPAQUE_IX");
		var result = HiRDBEnvironmentAssessment.inspect(FakeJdbc.connection(new AtomicInteger(), new ArrayList<>(),
				sql -> List.of(provider("APP", "OPAQUE", "I"))), schema);
		assertFalse(result.registrationsSatisfied());
		assertEquals(2, result.providers().size());
		assertFalse(result.providers().getFirst().registered());
		assertNull(result.providers().getLast().pluginName());
	}

	@Test
	void malformedModelFailsBeforeCatalogReadAndDuplicateCatalogFails() throws Exception {
		var schema = new Schema("APP");
		var t = new Table("T");
		schema.getTables().add(t);
		t.getIndexes().add(new Index("IX").setIndexType(IndexType.Other));
		var calls = new AtomicInteger();
		var c = FakeJdbc.connection(calls, new ArrayList<>(), sql -> List.of());
		assertThrows(IllegalArgumentException.class, () -> HiRDBEnvironmentAssessment.inspect(c, schema));
		assertEquals(0, calls.get());
		var other = new Schema("APP");
		xml(other, "X");
		var duplicate = FakeJdbc.connection(calls, new ArrayList<>(),
				sql -> List.of(provider("MASTER", "XML", "D"), provider("MASTER", "XML", "D")));
		assertThrows(java.sql.SQLException.class, () -> HiRDBEnvironmentAssessment.inspect(duplicate, other));
		var invalid = FakeJdbc.connection(calls, new ArrayList<>(), sql -> List.of(provider(null, "XML", "D")));
		assertThrows(java.sql.SQLException.class, () -> HiRDBEnvironmentAssessment.inspect(invalid, other));
	}

	@Test
	void runtimeCharsetAndHaAreExplicitManualChecksWithoutCatalogQueries() throws Exception {
		var schema = new Schema("APP");
		var table = HiRDBLargeTransferPartitionTest.range("A", "B");
		table.getPartitioning().setPartitioningType(PartitioningType.Hash)
				.setSubPartitioningType(PartitioningType.Range);
		schema.getTables().add(table);
		table.getColumns().add(new Column("V").setDataType(DataType.VARCHAR).setLength(20).setCharacterSet("UTF16"));
		var function = new com.sqlapp.data.schemas.Function("JF").setLanguage("JAVA");
		schema.getFunctions().add(function);
		function.getSpecifics().put("hirdb.EXTERNAL_NAME", "probe.jar:example.Probe.one() returns int");
		schema.getProcedures().add(new Procedure("SQL_ONLY").setLanguage("SQL"));
		var calls = new AtomicInteger();
		var result = HiRDBEnvironmentAssessment.inspect(FakeJdbc.connection(calls, new ArrayList<>(), sql -> List.of()),
				schema);
		assertEquals(0, calls.get());
		assertTrue(result.registrationsSatisfied());
		String checks = String.join("\n", result.manualChecks());
		assertTrue(checks.contains("UTF16"));
		assertTrue(checks.contains("Advanced High Availability"));
		assertTrue(checks.contains("probe.jar"));
		assertFalse(checks.contains("SQL_ONLY"));
	}
}
