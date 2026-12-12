/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;

/** The scale takes part in the comparison of types that have a scale. */
class ColumnScaleDifferenceTest {
	@Test
	void decimalScaleChangeIsADifference() {
		final Column before = new Column("amount").setDataType(DataType.DECIMAL).setLength(10).setScale(2);
		final Column after = new Column("amount").setDataType(DataType.DECIMAL).setLength(10).setScale(1);
		assertFalse(before.equals(after, new DefaultSchemaEqualsHandler()));
		final DbObjectDifference difference = before.diff(after);
		assertEquals(State.Modified, difference.getState());
		assertTrue(difference.getChangedProperties().containsKey(SchemaProperties.SCALE.getLabel()));
	}

	@Test
	void scaleIsIgnoredForTypesWithoutAScale() {
		final Column before = new Column("id").setDataType(DataType.INT).setScale(0);
		final Column after = new Column("id").setDataType(DataType.INT);
		assertTrue(before.equals(after, new DefaultSchemaEqualsHandler()));
	}

	@Test
	void numericScaleChangeIsADifference() {
		final Column before = new Column("rate").setDataType(DataType.NUMERIC).setLength(5).setScale(3);
		final Column after = new Column("rate").setDataType(DataType.NUMERIC).setLength(5).setScale(2);
		assertFalse(before.equals(after, new DefaultSchemaEqualsHandler()));
	}
}
