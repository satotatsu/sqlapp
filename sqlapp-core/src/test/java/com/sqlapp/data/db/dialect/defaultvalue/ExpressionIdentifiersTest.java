/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core.
 */
package com.sqlapp.data.db.dialect.defaultvalue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.Map;
import java.util.function.UnaryOperator;

import org.junit.jupiter.api.Test;

class ExpressionIdentifiersTest {
	private static final UnaryOperator<String> QUOTE = name -> name.matches("[A-Za-z_][A-Za-z0-9_]*") ? name
			: "\"" + name + "\"";

	@Test
	void renamesColumnReferencesOnly() {
		final var renames = Map.of("QTY", "quantity", "status", "状態", "len", "length_cm");
		assertEquals("(quantity > 0 AND \"状態\" IN ('qty', 'status'))",
				ExpressionIdentifiers.rename("(qty > 0 AND [status] IN ('qty', 'status'))", renames, QUOTE));
		// Functions and qualifiers keep their names; the column part of t.col is
		// renamed.
		assertEquals("len(\"状態\") = 3 AND items.quantity > 0",
				ExpressionIdentifiers.rename("len(status) = 3 AND items.qty > 0", renames, QUOTE));
	}

	@Test
	void keepsTextWithoutRenames() {
		final String sql = "qty > 0";
		assertSame(sql, ExpressionIdentifiers.rename(sql, Map.of("qty", "qty"), QUOTE));
		assertSame(sql, ExpressionIdentifiers.rename(sql, Map.of("other", "x"), QUOTE));
		assertNull(ExpressionIdentifiers.rename(null, Map.of("qty", "x"), QUOTE));
		assertNull(ExpressionIdentifiers.rename("'unterminated", Map.of("qty", "x"), QUOTE));
	}
}
