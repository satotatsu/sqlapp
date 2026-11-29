package com.sqlapp.data.db.dialect.sqlserver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.Dialect;

/**
 * String literal output of SqlServer.
 */
class SqlServerStringLiteralTest {
	private List<Dialect> dialects() {
		return List.of(new SqlServer2000(() -> null));
	}

	@Test
	void backslashIsAnOrdinaryCharacter() {
		for (Dialect dialect : dialects()) {
			assertEquals("'C:\\tmp'", dialect.toStringLiteral("C:\\tmp"), dialect.toString());
			// a\' OR 1=1 -- stays inside the literal
			assertEquals("'a\\'' OR 1=1 --'", dialect.toStringLiteral("a\\' OR 1=1 --"), dialect.toString());
			assertEquals("'O''Reilly'", dialect.toStringLiteral("O'Reilly"), dialect.toString());
			assertThrows(IllegalArgumentException.class, () -> dialect.toStringLiteral("a\0b"));
		}
	}
}
