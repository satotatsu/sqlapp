/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect;

import static org.junit.jupiter.api.Assertions.*;
import java.util.Map;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.schemas.Table;

class TableMigrationTest {
	@Test
	void defaultHookCopiesWithoutChangingEitherInput() {
		Dialect dialect = new Dialect(() -> null) {
		};
		var source = new Table("before");
		var remapped = new Table("after");
		var result = TableMigration.convert(source, remapped, null, dialect, Map.of());
		assertNotSame(remapped, result.candidate());
		assertEquals("after", result.candidate().getName());
		assertEquals("before", source.getName());
		assertTrue(result.diagnostics().isEmpty());
		assertThrows(IllegalArgumentException.class,
				() -> TableMigration.convert(source, remapped, null, dialect, Map.of("unknown", "x")));
	}
}
