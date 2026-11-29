package com.sqlapp.data.db.dialect.spanner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.Dialect;

/**
 * String literal output of Spanner.
 */
class SpannerStringLiteralTest {
	private List<Dialect> dialects() {
		return List.of(new Spanner(() -> null));
	}

	@Test
	void googleSqlEscapes() {
		Dialect dialect = dialects().get(0);
		assertEquals("'O\\'Reilly'", dialect.toStringLiteral("O'Reilly"));
		assertEquals("'C:\\\\tmp'", dialect.toStringLiteral("C:\\tmp"));
		assertEquals("'a\\\\\\' OR 1=1 --'", dialect.toStringLiteral("a\\' OR 1=1 --"));
		assertEquals("'a\\nb\\r\\tc'", dialect.toStringLiteral("a\nb\r\tc"));
		assertEquals("'\\u0001'", dialect.toStringLiteral("\u0001"));
		assertThrows(IllegalArgumentException.class, () -> dialect.toStringLiteral("a\0b"));
	}
}
