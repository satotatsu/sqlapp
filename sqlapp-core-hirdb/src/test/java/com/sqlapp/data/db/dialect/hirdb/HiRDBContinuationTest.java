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
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;
import com.sqlapp.jdbc.sql.ParameterDirection;

class HiRDBContinuationTest {
	private final HiRDB dialect = (HiRDB) DialectHolder.defaultDialect;

	private Table arrayTable(int lower, int upper) {
		var table = new Table("A");
		table.getColumns().add(new Column("V").setDataType(DataType.INT).setArrayDimension(1)
				.setArrayDimensionLowerBound(lower).setArrayDimensionUpperBound(upper));
		return table;
	}

	@Test
	void createsBoundedArrayAndRejectsLossyShapes() {
		var registry = dialect.createSqlFactoryRegistry();
		var table = arrayTable(1, 3);
		assertTrue(registry.createSql(table, SqlType.CREATE).getFirst().getSqlText().contains("INT ARRAY[3]"));
		for (var invalid : List.of(arrayTable(0, 3), arrayTable(1, 1), arrayTable(1, 30001)))
			assertThrows(IllegalArgumentException.class, () -> registry.createSql(invalid, SqlType.CREATE));
		table.getColumns().getFirst().setArrayDimension(2);
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.CREATE));
		table.getColumns().getFirst().setArrayDimension(1).setNotNull(true);
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(table, SqlType.CREATE));
		table.getColumns().getFirst().setNotNull(false).setDataType(DataType.BLOB);
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(table, SqlType.CREATE));
	}

	@Test
	void buildsNativePaginationAndValidatesBeforeAppending() {
		assertTrue(dialect.supportsLimit());
		assertTrue(dialect.supportsLimitOffset());
		assertEquals("SELECT X LIMIT 0", dialect.createSqlBuilder()._add("SELECT X").limit(0).toString());
		assertEquals("SELECT X LIMIT 2 OFFSET 3", dialect.createSqlBuilder()._add("SELECT X").limit(2, 3).toString());
		assertEquals("SELECT X LIMIT ALL OFFSET 3", dialect.createSqlBuilder()._add("SELECT X").offset(3).toString());
		var builder = dialect.createSqlBuilder()._add("SELECT X");
		assertThrows(IllegalArgumentException.class, () -> builder.limit(3, -1));
		assertEquals("SELECT X", builder.toString());
		assertThrows(IllegalArgumentException.class, () -> builder.limit((long) Integer.MAX_VALUE + 1));
	}

	@Test
	void createsTemporaryTableAndRejectsInvalidLifetime() {
		var table = arrayTable(1, 3).setTableType(Table.TableType.Temporary);
		var registry = dialect.createSqlFactoryRegistry();
		assertTrue(registry.createSql(table, SqlType.CREATE).getFirst().getSqlText()
				.startsWith("CREATE GLOBAL TEMPORARY TABLE"));
		assertTrue(registry.createSql(table, SqlType.CREATE).getFirst().getSqlText().endsWith("ON COMMIT DELETE ROWS"));
		table.getSpecifics().put("hirdb.TMP_COMMIT_ROWS", "P");
		assertTrue(
				registry.createSql(table, SqlType.CREATE).getFirst().getSqlText().endsWith("ON COMMIT PRESERVE ROWS"));
		table.getSpecifics().put("hirdb.TMP_COMMIT_ROWS", "INVALID");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.CREATE));
		table.getSpecifics().put("hirdb.TMP_COMMIT_ROWS", "P");
		table.setTableSpaceName("AREA");
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(table, SqlType.CREATE));
		table.setTableSpaceName(null);
		var target = table.clone();
		target.getSpecifics().put("hirdb.TMP_COMMIT_ROWS", "D");
		assertThrows(UnsupportedOperationException.class,
				() -> registry.getSqlFactory(table, SqlType.ALTER).createDiffSql(table.diff(target)));
		table.setTableType(Table.TableType.File);
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.CREATE));
	}

	@Test
	void readsTemporaryLifetimeInTheTableQuery() {
		var calls = new AtomicInteger();
		var queries = new ArrayList<String>();
		var connection = FakeJdbc.connection(calls, queries, sql -> List.of(row("TABLE_SCHEMA", "APP", "TABLE_NAME",
				"T", "TABLE_TYPE", "GLOBAL TEMPORARY", "TMP_COMMIT_ROWS", "P", "N_CHECK", 0)));
		var tables = dialect.getCatalogReader().getSchemaReader().getTableReader().getAll(connection);
		assertEquals(1, calls.get());
		assertEquals(Table.TableType.Temporary, tables.getFirst().getTableType());
		assertEquals("P", tables.getFirst().getSpecifics().get("hirdb.TMP_COMMIT_ROWS"));
	}

	@Test
	void excludedValueIndexesValidateNullableScalarColumns() {
		var table = new Table("T");
		table.getColumns().add(new Column("A").setDataType(DataType.INT));
		table.getColumns().add(new Column("B").setDataType(DataType.INT));
		var index = new Index("IX");
		index.getColumns().add("A");
		index.getColumns().add("B");
		index.getSpecifics().put("hirdb.EXCEPT_VALUES", "Y");
		table.getIndexes().add(index);
		var registry = dialect.createSqlFactoryRegistry();
		var sql = registry.createSql(index, SqlType.CREATE).getFirst().getSqlText();
		assertTrue(sql.matches("(?s).*EXCEPT VALUES \\(NULL,\\s*NULL\\)"), sql);
		table.getColumns().getFirst().setNotNull(true);
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(index, SqlType.CREATE));
		table.getColumns().getFirst().setNotNull(false);
		index.getSpecifics().put("hirdb.N_EXCEPT_VALUES", "0");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(index, SqlType.CREATE));
	}

	@Test
	void temporaryTableCreatesBasicIndexesButRejectsExplicitAreas() {
		var table = new Table("T").setTableType(Table.TableType.Temporary);
		table.getColumns().add(new Column("ID").setDataType(DataType.INT));
		var index = new Index("IX").setUnique(true);
		index.getColumns().add("ID");
		table.getIndexes().add(index);
		var registry = dialect.createSqlFactoryRegistry();
		assertEquals(2, registry.createSql(table, SqlType.CREATE).size());
		index.setTableSpaceName("AREA");
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(table, SqlType.CREATE));
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(index, SqlType.CREATE));
	}

	@Test
	void temporaryPrimaryKeyIsOnlyAllowedInsideCreateTable() {
		var table = new Table("T").setTableType(Table.TableType.Temporary);
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		var key = new UniqueConstraint("PK").setPrimaryKey(true);
		key.getColumns().add("ID");
		table.getConstraints().add(key);
		var registry = dialect.createSqlFactoryRegistry();
		assertTrue(registry.createSql(table, SqlType.CREATE).getFirst().getSqlText().contains("PRIMARY KEY"));
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(key, SqlType.CREATE));
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(key, SqlType.DROP));
		key.getSpecifics().put("hirdb.RDAREA_NAME", "AREA");
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(table, SqlType.CREATE));
	}

	@Test
	void physicalOptionsValidateRangesAndLossyCombinations() {
		var table = new Table("T");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		var registry = dialect.createSqlFactoryRegistry();
		table.getSpecifics().put("hirdb.FREE_AREA", "20");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.CREATE));
		table.getSpecifics().put("hirdb.FREE_PAGE", "51");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.CREATE));
		table.getSpecifics().put("hirdb.FREE_PAGE", "7");
		table.getSpecifics().put("hirdb.ENQ_RESOURCE_SIZE", "P");
		assertTrue(
				registry.createSql(table, SqlType.CREATE).getFirst().getSqlText().contains("PCTFREE=(20,7) LOCK PAGE"));
		table.getSpecifics().put("hirdb.FIX_TABLE", "F");
		assertTrue(registry.createSql(table, SqlType.CREATE).getFirst().getSqlText().startsWith("CREATE FIX TABLE"));
		table.getColumns().getFirst().setNotNull(false);
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.CREATE));
		table.getColumns().getFirst().setNotNull(true);
		table.setCompression(true).setCompressionType("SUPPRESS DECIMAL");
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(table, SqlType.CREATE));
		table.getSpecifics().put("hirdb.FIX_TABLE", "N");
		assertTrue(registry.createSql(table, SqlType.CREATE).getFirst().getSqlText().endsWith("SUPPRESS DECIMAL"));
	}

	@Test
	void physicalIndexOptionsRejectMalformedAndPluginValues() {
		var table = new Table("T");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT));
		var index = new Index("IX");
		index.getColumns().add("ID");
		table.getIndexes().add(index);
		var registry = dialect.createSqlFactoryRegistry();
		index.getSpecifics().put("hirdb.FREE_AREA", "17");
		index.getSpecifics().put("hirdb.SPLIT_OPT", "U");
		assertTrue(registry.createSql(index, SqlType.CREATE).getFirst().getSqlText()
				.endsWith("PCTFREE=17 UNBALANCED SPLIT"));
		index.getSpecifics().put("hirdb.FREE_AREA", "17;DROP TABLE T");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(index, SqlType.CREATE));
		index.getSpecifics().put("hirdb.FREE_AREA", "17");
		index.setIndexType(IndexType.Xml);
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(index, SqlType.CREATE));
	}

	@Test
	void tablePhysicalMetadataIsBatchedAndRejectsUnknownCompression() {
		var calls = new AtomicInteger();
		var queries = new ArrayList<String>();
		var data = row("TABLE_SCHEMA", "APP", "TABLE_NAME", "T", "N_CHECK", 0, "FIX_TABLE", "N", "FREE_AREA", 20,
				"FREE_PAGE", 7, "ENQ_RESOURCE_SIZE", "P", "COMPRESS_TYPE", "SD");
		var connection = FakeJdbc.connection(calls, queries, sql -> List.of(data));
		var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
		var table = reader.getAll(connection).getFirst();
		assertEquals(1, calls.get());
		assertEquals("20", table.getSpecifics().get("hirdb.FREE_AREA"));
		assertEquals("7", table.getSpecifics().get("hirdb.FREE_PAGE"));
		assertTrue(table.isCompression());
		assertEquals("SUPPRESS DECIMAL", table.getCompressionType());
		data.put("COMPRESS_TYPE", "UNKNOWN");
		assertThrows(RuntimeException.class, () -> reader.getAll(connection));
	}

	@Test
	void permanentForeignKeyCannotReferenceTemporaryPrimaryKey() {
		var schema = new Schema("APP");
		var parent = new Table("P").setTableType(Table.TableType.Temporary);
		schema.getTables().add(parent);
		parent.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		var primary = new UniqueConstraint("PK").setPrimaryKey(true);
		primary.getColumns().add("ID");
		parent.getConstraints().add(primary);
		var child = new Table("C");
		schema.getTables().add(child);
		child.getColumns().add(new Column("ID").setDataType(DataType.INT));
		var key = new ForeignKeyConstraint("FK");
		key.getColumns().add(child.getColumns().get("ID"));
		key.setRelatedColumns(parent.getColumns().get("ID"));
		child.getConstraints().add(key);
		assertThrows(UnsupportedOperationException.class,
				() -> dialect.createSqlFactoryRegistry().createSql(child, SqlType.CREATE));
	}

	@Test
	void excludedValueIndexMetadataUsesOneQueryAndChecksCompleteness() {
		var calls = new AtomicInteger();
		var queries = new ArrayList<String>();
		var values = new ArrayList<Map<String, Object>>();
		for (String column : List.of("A", "B"))
			values.add(row("TABLE_SCHEMA", "APP", "TABLE_NAME", "T", "INDEX_NAME", "IX", "PRIMARY_KEY", "N",
					"UNIQUE_TYPE", "N", "CLUSTER_KEY", "N", "EXCEPT_VALUES", "Y", "N_EXCEPT_VALUES", 1, "COLUMN_COUNT",
					2, "INDEX_ORDER", values.size() + 1, "ASC_DESC", "A", "COLUMN_NAME", column));
		var connection = FakeJdbc.connection(calls, queries, sql -> values);
		var reader = new com.sqlapp.data.db.dialect.hirdb.metadata.HiRDBIndexReader(dialect);
		reader.setReaderOptions(new com.sqlapp.data.db.metadata.ReaderOptions());
		var indexes = reader.getAll(connection);
		assertEquals(1, calls.get());
		assertEquals("Y", indexes.getFirst().getSpecifics().get("hirdb.EXCEPT_VALUES"));
		values.removeLast();
		assertThrows(RuntimeException.class, () -> reader.getAll(connection));
	}

	@Test
	void arrayLiteralsPreserveElementsAndRejectOverflowOrNesting() {
		var column = arrayTable(1, 3).getColumns().getFirst();
		assertEquals("ARRAY[1,2,3]", dialect.getSqlValueDefinition(column, new int[] { 1, 2, 3 }));
		assertEquals("ARRAY[1,NULL]", dialect.getSqlValueDefinition(column, Arrays.asList(1, null)));
		assertEquals("NULL", dialect.getSqlValueDefinition(column, List.of()));
		assertThrows(IllegalArgumentException.class,
				() -> dialect.getSqlValueDefinition(column, new int[] { 1, 2, 3, 4 }));
		assertThrows(IllegalArgumentException.class,
				() -> dialect.getSqlValueDefinition(column, new int[][] { { 1, 2 } }));
	}

	@Test
	void altersOnlyGrowingArrayBounds() {
		var table = arrayTable(1, 3);
		var widened = table.clone();
		widened.getColumns().getFirst().setArrayDimensionUpperBound(5);
		var factory = dialect.createSqlFactoryRegistry().getSqlFactory(table, SqlType.ALTER);
		assertEquals("ALTER TABLE A CHANGE V ARRAY[5]",
				factory.createDiffSql(table.diff(widened)).getFirst().getSqlText());
		assertThrows(UnsupportedOperationException.class, () -> factory.createDiffSql(widened.diff(table)));
	}

	@Test
	void nativeColumnDefaultValidationKeepsGeneratedDatesDistinctFromIdentity() {
		var table = new Table("T");
		var column = new Column("D").setDataType(DataType.DATE).setNotNull(true);
		table.getColumns().add(column);
		column.getSpecifics().put("hirdb.DEFAULT_COLUMN", "Y");
		column.getSpecifics().put("hirdb.SYSTEM_GENERATED", "Y");
		var registry = dialect.createSqlFactoryRegistry();
		assertTrue(registry.createSql(table, SqlType.CREATE).getFirst().getSqlText()
				.contains("NOT NULL WITH DEFAULT SYSTEM GENERATED"));
		column.setDefaultValue("CURRENT_DATE");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.CREATE));
		column.setDefaultValue(null).setDataType(DataType.INT);
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.CREATE));
		column.getSpecifics().put("hirdb.SYSTEM_GENERATED", "N");
		column.setNotNull(false);
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.CREATE));
	}

	@Test
	void lobColumnRequiresPlacementAndKeepsDeclaredLength() {
		var table = new Table("T");
		var column = new Column("B").setDataType(DataType.BLOB).setLength(1024);
		table.getColumns().add(column);
		var registry = dialect.createSqlFactoryRegistry();
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.CREATE));
		column.getSpecifics().put("hirdb.LOB_RDAREA", "LOB");
		column.getSpecifics().put("hirdb.RECOVERY_TYPE", "A");
		assertTrue(registry.createSql(table, SqlType.CREATE).getFirst().getSqlText()
				.contains("BLOB(1024) RECOVERY ALL IN LOB"));
		column.setDataType(DataType.INT);
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(table, SqlType.CREATE));
	}

	@Test
	void columnCompressionAndSuppressionRejectIneffectiveOrInvalidSettings() {
		var table = new Table("T");
		var column = new Column("B").setDataType(DataType.BINARY).setLength(1024);
		table.getColumns().add(column);
		column.getSpecifics().put("hirdb.COMPRESS_COLUMN", "Y");
		column.getSpecifics().put("hirdb.COMPRESS_PARTITION_BYTES", "31999");
		var registry = dialect.createSqlFactoryRegistry();
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.CREATE));
		column.getSpecifics().put("hirdb.COMPRESS_PARTITION_BYTES", "32000");
		assertTrue(registry.createSql(table, SqlType.CREATE).getFirst().getSqlText().contains("COMPRESSED BY 32000"));
		column.setLength(255);
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.CREATE));
		column.getSpecifics().clear();
		column.setDataType(DataType.CHAR).setLength(4);
		column.getSpecifics().put("hirdb.SUPPRESS_INF", "Y");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.CREATE));
	}

	@Test
	void sharedTableRequiresPermanentFixedLayout() {
		var table = new Table("T");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		table.getSpecifics().put("hirdb.SHARED", "S");
		var registry = dialect.createSqlFactoryRegistry();
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.CREATE));
		table.getSpecifics().put("hirdb.FIX_TABLE", "F");
		assertTrue(
				registry.createSql(table, SqlType.CREATE).getFirst().getSqlText().startsWith("CREATE SHARE FIX TABLE"));
		table.setTableType(Table.TableType.Temporary);
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.CREATE));
	}

	@Test
	void blobFunctionSignatureDoesNotRequireColumnStorage() {
		var function = new Function("F");
		function.getArguments().add(new NamedArgument("X").setDataType(DataType.BLOB).setLength(1024));
		assertTrue(dialect.createSqlFactoryRegistry().createSql(function, SqlType.DROP).getFirst().getSqlText()
				.contains("BLOB(1024)"));
	}

	private Map<String, Object> parameter(int number, String mode) {
		byte[] source = "CREATE PROCEDURE APP.P(IN A INT,OUT B INT,INOUT C INT) BEGIN SET B=A; SET C=C+1; END"
				.getBytes(StandardCharsets.UTF_8);
		return row("ROUTINE_SCHEMA", "APP", "ROUTINE_NAME", "P", "SPECIFIC_NAME", "P1", "N_PARAM", 3, "DEF_SOURCE",
				source, "SOURCE_SIZE", source.length, "ROUTINE_VALID", "Y", "ROUTINE_COMMENT", null, "PARAMETER_NO",
				number, "PARAMETER_NAME", "P" + number, "PARAMETER_MODE", mode, "PARAM_DATA_TYPE",
				"INTEGER                 ", "PARAM_DATA_LENGTH", "4", "PARAM_LOB_LENGTH", null, "PARAM_LOB_LENGTH_TYPE",
				null, "UDT_OWNER", null, "UDT_NAME", null, "MAX_ELM", null, "PARMCSET_SCHEMA", null, "PARMCSET_NAME",
				null);
	}

	@Test
	void readsProcedureDirectionsInOneQueryAndKeepsExecutableDefinition() {
		var calls = new AtomicInteger();
		var queries = new ArrayList<String>();
		var connection = FakeJdbc.connection(calls, queries,
				sql -> List.of(parameter(1, "IN"), parameter(2, "OUT"), parameter(3, "INOUT")));
		var configured = dialect.withOptions(Map.of(HiRDB.METADATA_CHARSET_OPTION, "UTF-8"));
		var procedures = configured.getCatalogReader().getSchemaReader().getProcedureReader().getAllFull(connection);
		assertEquals(1, calls.get());
		assertTrue(queries.getFirst().contains("LEFT JOIN MASTER.SQL_ROUTINE_PARAMS"));
		assertEquals(List.of(ParameterDirection.Input, ParameterDirection.Output, ParameterDirection.Inout),
				procedures.getFirst().getArguments().stream().map(NamedArgument::getDirection).toList());
		assertEquals(procedures.getFirst().getDefinition().getFirst(), configured.createSqlFactoryRegistry()
				.createSql(procedures.getFirst(), SqlType.CREATE).getFirst().getSqlText());
	}

	@Test
	void refusesUnknownProcedureDirectionAndMissingParameters() {
		var configured = dialect.withOptions(Map.of(HiRDB.METADATA_CHARSET_OPTION, "UTF-8"));
		for (var values : List.of(List.of(parameter(1, "UNKNOWN")),
				List.of(parameter(1, "IN"), parameter(3, "INOUT")))) {
			var connection = FakeJdbc.connection(new AtomicInteger(), new ArrayList<>(), sql -> values);
			assertThrows(RuntimeException.class,
					() -> configured.getCatalogReader().getSchemaReader().getProcedureReader().getAll(connection));
		}
	}
}
