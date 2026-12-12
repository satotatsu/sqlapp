package com.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class CrossCatalogForeignKeyXmlTest {
	private Schema schema(String owner, String target) {
		Schema schema = new Schema("APP").setCatalogName(owner);
		Table local = new Table("T");
		local.getColumns().add(new Column("ID"));
		local.getColumns().add(new Column("REF_ID"));
		schema.getTables().add(local);
		Table remote = new Table("T").setSchemaName("APP").setCatalogName(target);
		remote.getColumns().add(new Column("ID"));
		local.getConstraints()
				.add(new ForeignKeyConstraint("FK", local.getColumns().get("REF_ID"), remote.getColumns().getFirst()));
		return schema;
	}

	private ForeignKeyConstraint key(Schema schema) {
		return schema.getTables().getFirst().getConstraints().getForeignKeyConstraints().getFirst();
	}

	@Test
	void retainsCrossCatalogReferenceInsteadOfSameNamedLocalTable() throws Exception {
		Schema schema = schema("A", "B");
		assertEquals("B", key(schema).getRelatedTable().getCatalogName());
		String xml = schema.asXml();
		assertTrue(xml.contains("catalogName=\"B\""), xml);
		Schema restored = SchemaUtils.readXml(new java.io.StringReader(xml));
		ForeignKeyConstraint key = key(restored);
		assertEquals("B", key.getRelatedTable().getCatalogName());
		assertEquals("APP", key.getRelatedTableSchemaName());
		assertEquals("B", key.getRelatedColumns().getFirst().getColumn().getCatalogName());
		assertNotSame(restored.getTables().getFirst(), key.getRelatedTable());
		assertNotSame(restored.getTables().getFirst().getColumns().get("ID"),
				key.getRelatedColumns().getFirst().getColumn());
		assertEquals("B", key(restored.clone()).getRelatedTable().getCatalogName());
	}

	@Test
	void sameCatalogReferencesRetainLegacyXmlAndRelativeComparison() throws Exception {
		Schema schema = schema("A", "A");
		String xml = schema.asXml();
		String reference = xml.substring(xml.indexOf("<relatedTable"), xml.indexOf("</relatedTable>"));
		assertFalse(reference.contains("catalogName="), reference);
		Schema restored = SchemaUtils.readXml(new java.io.StringReader(xml));
		assertSame(restored.getTables().getFirst(), key(restored).getRelatedTable());
		assertTrue(key(schema).like(key(schema("C", "C"))));
	}

	@Test
	void distinguishesForeignCatalogsInEqualityAndDiffMatching() {
		ForeignKeyConstraint a = key(schema("A", "B"));
		ForeignKeyConstraint b = key(schema("A", "C"));
		assertNotEquals(a, b);
		assertFalse(a.like(b));
		assertEquals(State.Modified, a.diff(b).getProperties().get("relatedTableCatalogName").getState());
		assertEquals("B", new DummyTable("T").setCatalogName("B").toTable().getCatalogName());
	}

	@Test
	void explicitCatalogReferenceWithoutOwnerIdentityFailsClearly() throws Exception {
		String xml = schema("A", "B").asXml().replace("catalogName=\"A\"", "");
		Throwable error = assertThrows(Exception.class, () -> SchemaUtils.readXml(new java.io.StringReader(xml)));
		StringBuilder messages = new StringBuilder();
		for (Throwable cause = error; cause != null; cause = cause.getCause())
			messages.append(cause.getMessage());
		assertTrue(messages.toString().contains("owner catalog identity"), messages.toString());
	}

	@Test
	void rebindingAnAttachedKeyKeepsTheExplicitTargetOwner() {
		Schema schema = schema("A", "B");
		ForeignKeyConstraint before = key(schema);
		ForeignKeyConstraint after = (ForeignKeyConstraint) before.clone();
		Table remote = new Table("T").setCatalogName("C").setSchemaName("APP");
		remote.getColumns().add(new Column("ID"));
		after.setRelatedColumns(remote.getColumns().getFirst());
		assertEquals("C", after.getRelatedTable().getCatalogName());
		assertEquals("C", after.getRelatedTableCatalogName());
		assertEquals(State.Modified, before.diff(after).getProperties().get("relatedTableCatalogName").getState());
		before.getRelatedColumns().clear();
		before.addRelatedColumn(remote.getColumns().getFirst());
		assertSame(remote, before.getRelatedTable());
	}
}
