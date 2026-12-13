/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;

/**
 * {@link DbObjectDifferenceCollection#toMap()} with added and removed objects.
 * An added object has no original, which used to cause a NullPointerException.
 */
class DbObjectDifferenceCollectionToMapTest {

	private static Table table(final String index, final String column) {
		final Table table = new Table("customer");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		table.getColumns().add(new Column("name").setDataType(DataType.VARCHAR).setLength(10));
		table.getIndexes().add(index, table.getColumns().get(column));
		return table;
	}

	@Test
	void addedAndRemovedObjectsAreKeyedByTheirNames() {
		final DbObjectDifference difference = table("ix_removed", "id").diff(table("ix_added", "name"));
		final DbObjectDifferenceCollection indexes = (DbObjectDifferenceCollection) difference.getProperties()
				.get(SchemaObjectProperties.INDEXES.getLabel());
		final Map<String, DbObjectDifference> map = indexes.toMap();
		assertEquals(State.Added, map.get("ix_added").getState());
		assertEquals(State.Deleted, map.get("ix_removed").getState());
	}
}
