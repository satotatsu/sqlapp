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
		Column column = new Column("payload").setDataType(DataType.OTHER)
				.setTypeStructure(TypeStructure.struct(List.of(new TypeStructure.Field("x", TypeStructure.list(TypeStructure.scalar("INTEGER"))))));
		table.getColumns().add(column);
		String sql = dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).getFirst().getSqlText();
		assertTrue(sql.contains("STRUCT(\"x\" INTEGER[])"), sql);
		try (var connection = java.sql.DriverManager.getConnection("jdbc:duckdb:");
				var statement = connection.createStatement()) {
			statement.execute(sql);
			try (var result = statement.executeQuery("SELECT data_type FROM duckdb_columns() WHERE table_name='items'")) {
				assertTrue(result.next());
				assertEquals(column.getTypeStructure(), DuckDbTypeStructures.parse(result.getString(1)));
			}
		}
		column.setDataTypeName("INTEGER");
		assertThrows(IllegalArgumentException.class, () -> dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE));
		column.setDataTypeName(null); table.setFileFormat("PARQUET");
		assertThrows(UnsupportedOperationException.class, () -> dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE));
	}
}
