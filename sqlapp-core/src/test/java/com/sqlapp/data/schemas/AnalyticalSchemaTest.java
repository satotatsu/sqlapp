package com.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.util.List;
import org.junit.jupiter.api.Test;

class AnalyticalSchemaTest {
	@Test
	void preservesNestedStructureAndStorageThroughXmlCloneAndDifference() throws Exception {
		TypeStructure type = TypeStructure
				.struct(List.of(
						new TypeStructure.Field("a\"<>譚ｱ莠ｬ",
								TypeStructure.map(TypeStructure.scalar("VARCHAR"),
										TypeStructure
												.list(TypeStructure.array(TypeStructure.scalar("DECIMAL(10,2)"), 3))),
								false),
						new TypeStructure.Field("choice",
								TypeStructure.union(
										List.of(new TypeStructure.Field("number", TypeStructure.scalar("INTEGER")),
												new TypeStructure.Field("text", TypeStructure.scalar("VARCHAR")))),
								true)));
		assertEquals(type, TypeStructure.parse(type.toString()));
		Table table = new Table("items").setStorageManagement("EXTERNAL").setTableFormat("DELTA")
				.setFileFormat("PARQUET").setStorageLocation("s3://bucket/a'b");
		table.getColumns().add(new Column("payload").setTypeStructure(type));
		Table restored = SchemaUtils.readXml(new StringReader(table.asXml()));
		assertEquals(table, restored);
		assertEquals(type, restored.getColumns().get("payload").getTypeStructure());
		assertEquals(table, table.clone());
		Table changed = table.clone().setStorageLocation("s3://other/path");
		assertNotEquals(table, changed);
		assertTrue(table.diff(changed).toString().contains("storageLocation"));
		changed = table.clone();
		changed.getColumns().get("payload").setTypeStructure(TypeStructure.list(TypeStructure.scalar("INT")));
		assertNotEquals(table, changed);
		assertTrue(table.diff(changed).toString().contains("typeStructure"));
	}

	@Test
	void defaultsAreOmittedAndInvalidStructuresFail() throws Exception {
		String xml = new Table("items").asXml();
		assertFalse(xml.contains("storageManagement="));
		assertFalse(xml.contains("tableFormat="));
		assertFalse(xml.contains("fileFormat="));
		assertFalse(xml.contains("storageLocation="));
		assertThrows(IllegalArgumentException.class, () -> new Table().setStorageManagement("guess"));
		assertThrows(IllegalArgumentException.class, () -> TypeStructure.array(TypeStructure.scalar("INT"), 0));
		assertThrows(IllegalArgumentException.class, () -> TypeStructure.parse("LIST<\"INT\"> junk"));
		assertThrows(IllegalArgumentException.class,
				() -> TypeStructure.struct(List.of(new TypeStructure.Field("a", TypeStructure.scalar("INT")),
						new TypeStructure.Field("a", TypeStructure.scalar("INT")))));
	}
}
