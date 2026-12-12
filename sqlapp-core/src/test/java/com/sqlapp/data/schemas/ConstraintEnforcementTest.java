package com.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import org.junit.jupiter.api.Test;

class ConstraintEnforcementTest {
	@Test
	void preservesUnknownTrueAndFalseThroughXmlCloneAndDifference() throws Exception {
		for (Boolean enforced : new Boolean[] { null, true, false }) {
			for (boolean primary : new boolean[] { true, false }) {
				Table table = new Table("items");
				table.getColumns().add(new Column("id"));
				UniqueConstraint key = new UniqueConstraint("pk", primary);
				key.addColumn("id");
				key.setEnforced(enforced);
				table.getConstraints().add(key);
				Table restored = SchemaUtils.readXml(new StringReader(table.asXml()));
				assertEquals(enforced, restored.getConstraints().get("pk").getEnforced());
				assertEquals(table, restored);
				assertEquals(enforced, table.clone().getConstraints().get("pk").getEnforced());
				UniqueConstraint changed = (UniqueConstraint) key.clone();
				changed.setEnforced(Boolean.TRUE.equals(enforced) ? false : true);
				assertNotEquals(key, changed);
				assertTrue(key.diff(changed).toString().contains("enforced"));
				if (enforced == null)
					assertFalse(table.asXml().contains("enforced="));
			}
		}
	}

	@Test
	void rejectsInvalidEnforcementConfiguration() {
		UniqueConstraint key = new UniqueConstraint("pk", true);
		assertThrows(IllegalArgumentException.class, () -> SchemaProperties.ENFORCED.setValue(key, "maybe"));
		assertNull(key.getEnforced());
	}

	@Test
	void preservesCheckAndForeignKeyStates() throws Exception {
		Table table = new Table("items");
		table.getColumns().add(new Column("id"));
		CheckConstraint check = new CheckConstraint();
		check.setName("ck");
		check.setExpression("id > 0");
		check.setEnforced(false);
		table.getConstraints().add(check);
		ForeignKeyConstraint fk = new ForeignKeyConstraint("fk");
		fk.setRelatedTableName("parent");
		fk.getColumns().add(table.getColumns().get("id"));
		fk.getRelatedColumns().add("id");
		fk.setEnforced(false);
		table.getConstraints().add(fk);
		Table restored = SchemaUtils.readXml(new StringReader(table.asXml()));
		assertEquals(Boolean.FALSE, restored.getConstraints().get("ck").getEnforced());
		assertEquals(Boolean.FALSE, restored.getConstraints().get("fk").getEnforced());
	}
}
