/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseTypeStructures;
import com.sqlapp.data.schemas.*;

class ClickHouseTypeStructureTest {
	@Test
	void nestedNativeTypesRetainStructureAndExactScalarLeaves() throws Exception {
		var dialect = DialectHolder.defaultDialect;
		for (String type : List.of("Array(Map(String, Tuple(`a``東京` Nullable(UInt64), b Array(Decimal(20, 5)))))",
				"Tuple(`a\\`b` LowCardinality(Nullable(String)), `a\\\\b` DateTime64(9, 'UTC'))",
				"Map(String, Array(Tuple(a Enum8('x,y' = 1, 'z' = -1), b UInt256)))", "Tuple()")) {
			var parsed = ClickHouseTypeStructures.parse(type);
			assertNotEquals(TypeStructure.Kind.SCALAR, parsed.kind());
			assertEquals(parsed, ClickHouseTypeStructures.parse(ClickHouseTypeStructures.render(parsed)));
			var column = new Column("payload");
			dialect.setDbType(type, null, null, column);
			assertEquals(parsed, column.getTypeStructure());
			assertEquals(parsed, column.clone().getTypeStructure());
			Column restored = SchemaUtils.readXml(new StringReader(column.asXml()));
			assertEquals(parsed, restored.getTypeStructure());
			assertEquals(type, dialect.createSqlBuilder().addTypeDefinition(restored).toString().strip());
		}
	}

	@Test
	void structureOnlyGenerationAndContradictoryModelsAreChecked() {
		var dialect = DialectHolder.defaultDialect;
		var type = TypeStructure.list(TypeStructure
				.struct(List.of(new TypeStructure.Field("東京`\\", TypeStructure.scalar("Nullable(UInt64)")))));
		var column = new Column("payload").setDataType(DataType.OTHER).setNullable(false).setTypeStructure(type);
		String sql = dialect.createSqlBuilder().addTypeDefinition(column).toString().strip();
		assertEquals(type, ClickHouseTypeStructures.parse(sql));
		column.setDataTypeName("Array(String)");
		assertThrows(IllegalArgumentException.class, () -> dialect.createSqlBuilder().addTypeDefinition(column));
		column.setDataTypeName(null).setDataType(DataType.INT);
		assertThrows(IllegalArgumentException.class, () -> dialect.createSqlBuilder().addTypeDefinition(column));
		column.setDataType(DataType.OTHER).setArrayDimension(1);
		assertThrows(IllegalArgumentException.class, () -> dialect.createSqlBuilder().addTypeDefinition(column));
	}

	@Test
	void opaqueNativeTypesAndUnsupportedSharedStructuresAreExplicit() {
		for (String type : List.of("Tuple(UInt64, String)", "Variant(String, UInt64)",
				"LowCardinality(Nullable(String))", "AggregateFunction(sum, UInt64)"))
			assertEquals(TypeStructure.scalar(type), ClickHouseTypeStructures.parse(type));
		assertThrows(UnsupportedOperationException.class,
				() -> ClickHouseTypeStructures.render(TypeStructure.array(TypeStructure.scalar("UInt64"), 3)));
		assertThrows(UnsupportedOperationException.class, () -> ClickHouseTypeStructures
				.render(TypeStructure.union(List.of(new TypeStructure.Field("a", TypeStructure.scalar("UInt64"))))));
		assertThrows(UnsupportedOperationException.class, () -> ClickHouseTypeStructures.render(
				TypeStructure.struct(List.of(new TypeStructure.Field("a", TypeStructure.scalar("String"), true)))));
		assertThrows(IllegalArgumentException.class, () -> ClickHouseTypeStructures.parse("Array(UInt64, String)"));
		assertThrows(IllegalArgumentException.class, () -> ClickHouseTypeStructures.parse("Map(String)"));
		assertThrows(IllegalArgumentException.class,
				() -> ClickHouseTypeStructures.render(TypeStructure.scalar("UInt64); DROP TABLE x")));
		assertThrows(IllegalArgumentException.class,
				() -> ClickHouseTypeStructures.parse("Array(".repeat(130) + "UInt64" + ")".repeat(130)));
		TypeStructure deep = TypeStructure.scalar("UInt64");
		for (int i = 0; i < 130; i++)
			deep = TypeStructure.list(deep);
		final TypeStructure tooDeep = deep;
		assertThrows(IllegalArgumentException.class, () -> ClickHouseTypeStructures.render(tooDeep));
		var column = new Column("value");
		var dialect = DialectHolder.defaultDialect;
		dialect.setDbType("Array(UInt64)", null, null, column);
		assertNotNull(column.getTypeStructure());
		dialect.setDbType("UInt64", null, null, column);
		assertNull(column.getTypeStructure());
	}
}
