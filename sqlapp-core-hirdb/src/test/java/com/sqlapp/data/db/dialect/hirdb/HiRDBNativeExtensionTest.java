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
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class HiRDBNativeExtensionTest {
	private final HiRDB dialect = ((HiRDB) DialectHolder.defaultDialect)
			.withOptions(Map.of(HiRDB.METADATA_CHARSET_OPTION, "UTF-8"));

	private String sql(Object object, SqlType type) {
		return dialect.createSqlFactoryRegistry().createSql(object, type).getFirst().getSqlText()
				.replaceAll("\\s+", " ").replace("( ", "(").trim();
	}

	private Table table() {
		var table = new Table("T").setSchemaName("APP");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT));
		return table;
	}

	@Test
	void clusterAlterTogglesOnlyUniquenessAndRejectsOtherDifferences() {
		var original = table();
		var index = new Index("CL").setIndexType(IndexType.Clustered);
		index.getColumns().add("ID");
		original.getIndexes().add(index);
		var target = original.clone();
		target.getIndexes().getFirst().setUnique(true);
		var factory = dialect.createSqlFactoryRegistry().getSqlFactory(original, SqlType.ALTER);
		assertEquals("ALTER TABLE APP.T CHANGE CLUSTER KEY UNIQUE",
				factory.createDiffSql(original.diff(target)).getFirst().getSqlText());
		assertEquals("ALTER TABLE APP.T CHANGE CLUSTER KEY",
				factory.createDiffSql(target.diff(original)).getFirst().getSqlText());
		target.getIndexes().getFirst().setTableSpaceName("RD1");
		assertThrows(UnsupportedOperationException.class, () -> factory.createDiffSql(original.diff(target)));
	}

	@Test
	void xmlIndexRequiresAreaAndPreservesEscapedPluginOptions() {
		var table = table();
		table.getColumns().add(new Column("DOC").setDataType(DataType.SQLXML));
		var index = new Index("IX").setIndexType(IndexType.Xml);
		index.getColumns().add("DOC");
		table.getIndexes().add(index);
		assertThrows(IllegalArgumentException.class, () -> sql(index, SqlType.CREATE));
		index.setTableSpaceName("LOB1");
		index.getSpecifics().put("hirdb.PLUGIN_DESCRIPTION", "X='a'");
		assertEquals("CREATE INDEX APP.IX USING TYPE MASTER.IXXML ON APP.T (DOC) IN LOB1 PLUGIN 'X=''a'''",
				sql(index, SqlType.CREATE));
		index.setUnique(true);
		assertThrows(IllegalArgumentException.class, () -> sql(index, SqlType.CREATE));
	}

	@Test
	void readsXmlAndGenericPluginIndexesInOneQuery() {
		var record = row("TABLE_SCHEMA", "APP", "TABLE_NAME", "T", "INDEX_NAME", "IX", "COLUMN_NAME", "DOC",
				"PRIMARY_KEY", null, "UNIQUE_TYPE", "N", "CLUSTER_KEY", "N", "EXCEPT_VALUES", "N", "INDEX_TYPE_OWNER",
				"MASTER", "INDEX_TYPE_NAME", "IXXML", "PLUGIN_DESCRIPTION", "SAMECASE=ON", "RDAREA_NAME", "LOB1",
				"ASC_DESC", "A", "N_PARTIAL_STRUCTURE_PATHS", null, "COLUMN_COUNT", 1, "INDEX_ORDER", 1);
		var calls = new AtomicInteger();
		var connection = FakeJdbc.connection(calls, new ArrayList<>(), query -> List.of(record));
		var reader = new com.sqlapp.data.db.dialect.hirdb.metadata.HiRDBIndexReader(dialect);
		reader.setReaderOptions(new com.sqlapp.data.db.metadata.ReaderOptions());
		var indexes = reader.getAll(connection);
		assertEquals(1, calls.get());
		table().getIndexes().add(indexes.getFirst());
		assertEquals(IndexType.Xml, indexes.getFirst().getIndexType());
		assertTrue(sql(indexes.getFirst(), SqlType.CREATE).contains("PLUGIN 'SAMECASE=ON'"));
		record.put("INDEX_TYPE_NAME", "OTHER_PLUGIN");
		var generic = reader.getAll(connection).getFirst();
		assertEquals(IndexType.Other, generic.getIndexType());
		table().getIndexes().add(generic);
		assertTrue(sql(generic, SqlType.CREATE).contains("USING TYPE MASTER.OTHER_PLUGIN"));
		record.put("N_PARTIAL_STRUCTURE_PATHS", 1);
		assertThrows(RuntimeException.class, () -> reader.getAll(connection));
	}

	private Map<String, Object> parameter(int ordinal, String name, String type, String length) {
		byte[] source = "CREATE FUNCTION APP.F(A VARCHAR(20), B DECIMAL(12,3)) RETURNS INTEGER BEGIN RETURN 1; END"
				.getBytes(StandardCharsets.UTF_8);
		return row("ROUTINE_SCHEMA", "APP", "ROUTINE_NAME", "F", "SPECIFIC_NAME", "F001", "DEF_SOURCE", source,
				"SOURCE_SIZE", source.length, "N_PARAM", 2, "ROUTINE_COMMENT", null, "ROUTINE_VALID", "Y",
				"PARAMETER_NO", ordinal, "PARAMETER_NAME", name, "PARAM_DATA_TYPE", type, "PARAM_DATA_LENGTH", length,
				"PARAM_LOB_LENGTH", null, "PARAM_LOB_LENGTH_TYPE", null, "UDT_OWNER", null, "UDT_NAME", null, "MAX_ELM",
				null, "PARMCSET_SCHEMA", null, "PARMCSET_NAME", null);
	}

	@Test
	void functionSignatureComesFromOrderedBatchedCatalogParameters() {
		var calls = new AtomicInteger();
		var queries = new ArrayList<String>();
		var connection = FakeJdbc.connection(calls, queries, query -> List
				.of(parameter(1, "A", "VARCHAR                 ", "20"), parameter(2, "B", "DECIMAL", "(12, 3)")));
		var functions = dialect.getCatalogReader().getSchemaReader().getFunctionReader().getAllFull(connection);
		assertEquals(1, calls.get());
		assertTrue(queries.getFirst().contains("LEFT JOIN MASTER.SQL_ROUTINE_PARAMS"));
		assertEquals(1, functions.size());
		assertEquals(2, functions.getFirst().getArguments().size());
		assertEquals("DROP FUNCTION APP.F(VARCHAR(20), DECIMAL(12,3))", sql(functions.getFirst(), SqlType.DROP));
	}

	@Test
	void rejectsMissingDuplicateAndArrayFunctionArguments() {
		for (var records : List.of(List.of(parameter(1, "A", "INTEGER", null)),
				List.of(parameter(1, "A", "INTEGER", null), parameter(1, "B", "INTEGER", null)))) {
			var connection = FakeJdbc.connection(new AtomicInteger(), new ArrayList<>(), query -> records);
			assertThrows(RuntimeException.class,
					() -> dialect.getCatalogReader().getSchemaReader().getFunctionReader().getAll(connection));
		}
		var function = new Function("F");
		function.getArguments().add(new NamedArgument("A").setDataType(DataType.INT).setArrayDimension(1));
		assertThrows(UnsupportedOperationException.class, () -> sql(function, SqlType.DROP));
	}

	@Test
	void dropsVerifiedEmptyAndPublicSignaturesAndQualifiedUdt() {
		var function = new Function("F").setSchemaName("PUBLIC");
		function.getSpecifics().put("hirdb.parameterCount", "0");
		assertEquals("DROP PUBLIC FUNCTION F()", sql(function, SqlType.DROP));
		function.getSpecifics().remove("hirdb.parameterCount");
		var argument = new NamedArgument("A").setDataType(DataType.OTHER);
		argument.getSpecifics().put("hirdb.UDT_OWNER", "Owner x");
		argument.getSpecifics().put("hirdb.UDT_NAME", "Type x");
		function.getArguments().add(argument);
		assertEquals("DROP PUBLIC FUNCTION F(\"Owner x\".\"Type x\")", sql(function, SqlType.DROP));
	}
}
