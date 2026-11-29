package com.sqlapp.data.db.dialect.vertica;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.Dialect;

/**
 * String literal output of Vertica.
 */
class VerticaStringLiteralTest {
	private List<Dialect> dialects() {
		return List.of(new Vertica(() -> null));
	}

	@Test
	void backslashUsesExtendedStringLiteral() {
		Dialect dialect = dialects().get(0);
		assertEquals("'O''Reilly'", dialect.toStringLiteral("O'Reilly"));
		assertEquals("E'C:\\\\tmp'", dialect.toStringLiteral("C:\\tmp"));
		assertEquals("E'a\\\\'' OR 1=1 --'", dialect.toStringLiteral("a\\' OR 1=1 --"));
		assertThrows(IllegalArgumentException.class, () -> dialect.toStringLiteral("a\0b"));
	}
}
