/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.StringReader;
import java.io.StringWriter;

import org.junit.jupiter.api.Test;

/**
 * Partitions whose parent is kept by name.
 */
class SchemaPartitionParentTest {

	@Test
	void validatesWithoutTheParent() {
		final Schema schema = new Schema("public");
		schema.getTables().add(partition());
		final Schema clone = schema.clone();
		assertEquals("events", clone.getTables().get("events_2024").getPartitionParent().getTableName());
	}

	@Test
	void linksAParentInTheSameSchema() {
		final Schema schema = new Schema("public");
		schema.getTables().add(new Table("events"));
		schema.getTables().add(partition());
		final Schema clone = schema.clone();
		assertEquals(1, clone.getTables().get("events").getPartitioning().getPartitionTables().size());
	}

	@Test
	void keepsTheParentSchemaThroughXml() throws Exception {
		final Table table = partition();
		final StringWriter writer = new StringWriter();
		table.writeXml(writer);
		final Table read = SchemaUtils.readXml(new StringReader(writer.toString()));
		assertEquals("public", read.getPartitionParent().getSchemaName());
		assertEquals(table, read);
	}

	private static Table partition() {
		final Table table = new Table("events_2024");
		table.setSchemaName("public");
		table.setPartitionParent(new Table("events").setSchemaName("public"), "1", "2");
		return table;
	}
}
