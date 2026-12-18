/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.mysql.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.schemas.Partitioning;
import com.sqlapp.data.schemas.PartitioningType;
import com.sqlapp.data.schemas.Table;

/** Key elements read from {@code PARTITION_EXPRESSION}. */
class MySqlPartitionKeyElementsTest {

	private static Partitioning partitioning(PartitioningType type) {
		Table table = new Table("orders");
		table.toPartitioning();
		table.getPartitioning().setPartitioningType(type);
		return table.getPartitioning();
	}

	@Test
	void columnsOfRangeColumns() {
		Partitioning partitioning = partitioning(PartitioningType.RangeColumns);
		MySqlTableReader.addKeyElements(partitioning, "`created`,`a``b`", "created,a`b");
		assertEquals(2, partitioning.getPartitioningColumns().size());
		assertEquals("created", partitioning.getPartitioningColumns().get(0).getName());
		assertEquals("a`b", partitioning.getPartitioningColumns().get(1).getName());
		assertFalse(partitioning.getPartitioningColumns().get(0).isExpression());
	}

	@Test
	void aColumnOfRange() {
		Partitioning partitioning = partitioning(PartitioningType.Range);
		MySqlTableReader.addKeyElements(partitioning, "`id`", "id");
		assertEquals("id", partitioning.getPartitioningColumns().get(0).getName());
		assertFalse(partitioning.getPartitioningColumns().get(0).isExpression());
	}

	@Test
	void anExpressionKeepsItsQuotes() {
		Partitioning partitioning = partitioning(PartitioningType.Range);
		MySqlTableReader.addKeyElements(partitioning, "to_days(`created`)", "to_days(created)");
		assertEquals(1, partitioning.getPartitioningColumns().size());
		assertTrue(partitioning.getPartitioningColumns().get(0).isExpression());
		assertEquals("to_days(`created`)", partitioning.getPartitioningColumns().get(0).getExpression());
	}
}
