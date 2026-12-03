package com.sqlapp.data.db.dialect.duckdb;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.db.dialect.duckdb.util.DuckDbTypeStructures;

class DuckDbTypeStructureTest {
	@Test
	void nestedTypesPreserveFixedAndVariableDimensionsAndQuotedNames() {
		for (String text : List.of("STRUCT(\"a\"\"東京\" MAP(VARCHAR, DECIMAL(10,2)[3][]))",
				"UNION(a INTEGER, b STRUCT(x VARCHAR[]))", "STRUCT()")) {
			TypeStructure type = DuckDbTypeStructures.parse(text);
			assertEquals(type, DuckDbTypeStructures.parse(DuckDbTypeStructures.render(type)));
			assertEquals(type, TypeStructure.parse(type.toString()));
		}
		TypeStructure type = DuckDbTypeStructures.parse("INTEGER[3][]");
		assertEquals(TypeStructure.Kind.LIST, type.kind());
		assertEquals(3, type.elementType().cardinality());
	}

	@Test
	void generatesStructuredTypesAndRejectsConflictingNativeNamesAndUnsupportedStorage() throws Exception {
		var dialect = DialectHolder.defaultDialect;
		Table table = new Table("items");
		Column column = new Column("payload").setDataType(DataType.OTHER).setTypeStructure(TypeStructure
				.struct(List.of(new TypeStructure.Field("x", TypeStructure.list(TypeStructure.scalar("INTEGER"))))));
		table.getColumns().add(column);
		String sql = dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).getFirst().getSqlText();
		assertTrue(sql.contains("STRUCT(\"x\" INTEGER[])"), sql);
		try (var connection = java.sql.DriverManager.getConnection("jdbc:duckdb:");
				var statement = connection.createStatement()) {
			statement.execute(sql);
			try (var result = statement
					.executeQuery("SELECT data_type FROM duckdb_columns() WHERE table_name='items'")) {
				assertTrue(result.next());
				assertEquals(column.getTypeStructure(), DuckDbTypeStructures.parse(result.getString(1)));
			}
		}
		column.setDataTypeName("INTEGER");
		assertThrows(IllegalArgumentException.class,
				() -> dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE));
		column.setDataTypeName(null);
		table.setFileFormat("PARQUET");
		assertThrows(UnsupportedOperationException.class,
				() -> dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE));
	}

	@Test
	void structuredDdlCannotDisagreeWithTheScalarJdbcModel() {
		var dialect = DialectHolder.defaultDialect;
		Column column = new Column("payload").setDataType(DataType.INT)
				.setTypeStructure(TypeStructure.list(TypeStructure.scalar("INTEGER")));
		assertThrows(IllegalArgumentException.class, () -> dialect.createSqlBuilder().addTypeDefinition(column));
		column.setDataTypeName("INTEGER[]");
		assertThrows(IllegalArgumentException.class, () -> dialect.createSqlBuilder().addTypeDefinition(column));
		column.setDataTypeName(null).setTypeStructure(TypeStructure.scalar("BIGINT"));
		assertThrows(IllegalArgumentException.class, () -> dialect.createSqlBuilder().addTypeDefinition(column));
		column.setTypeStructure(TypeStructure.scalar("INTEGER"));
		assertEquals("INTEGER", dialect.createSqlBuilder().addTypeDefinition(column).toString().strip());
		column.setTypeStructure(TypeStructure.list(TypeStructure.scalar("INTEGER"))).setDataType(DataType.OTHER);
		assertEquals("INTEGER[]", dialect.createSqlBuilder().addTypeDefinition(column).toString().strip());
	}

	@Test
	void exactIntervalArrayMetadataKeepsItsLegacyDimensionsAndRejectsConflicts() {
		var dialect = DialectHolder.defaultDialect;
		Column column = new Column("periods").setDataType(DataType.INTERVAL).setArrayDimension(2)
				.setTypeStructure(TypeStructure.list(TypeStructure.list(TypeStructure.scalar("INTERVAL"))));
		assertEquals("INTERVAL[][]", dialect.createSqlBuilder().addTypeDefinition(column).toString().strip());
		column.setTypeStructure(TypeStructure.list(TypeStructure.list(TypeStructure.scalar("interval"))));
		assertEquals("interval[][]", dialect.createSqlBuilder().addTypeDefinition(column).toString().strip());
		column.setArrayDimension(1);
		assertThrows(IllegalArgumentException.class, () -> dialect.createSqlBuilder().addTypeDefinition(column));
		column.setTypeStructure(TypeStructure.array(TypeStructure.scalar("INTERVAL"), 3));
		assertThrows(IllegalArgumentException.class, () -> dialect.createSqlBuilder().addTypeDefinition(column));
	}

	@Test
	void aMatchingScalarNativeDefinitionDoesNotNeedTheRestrictedStructureRenderer() {
		String nativeType = "ENUM('x', 'y')";
		Column column = new Column("state").setDataType(DataType.ENUM).setDataTypeName(nativeType);
		column.setTypeStructure(DuckDbTypeStructures.parse(column.getDataTypeName()));
		assertEquals(column.getDataTypeName(),
				DialectHolder.defaultDialect.createSqlBuilder().addTypeDefinition(column).toString().strip());
	}

}
