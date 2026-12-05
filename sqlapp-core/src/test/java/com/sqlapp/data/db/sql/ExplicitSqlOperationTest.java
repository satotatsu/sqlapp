package com.sqlapp.data.db.sql;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.CopyResult;

class ExplicitSqlOperationTest {
	@Test
	void newOperationsParseWithoutImplicitSchemaChangesOrFallbacks() {
		for (var type : List.of(SqlType.CHECKPOINT, SqlType.VALIDATE_CONSTRAINT, SqlType.COPY_FROM, SqlType.COPY_TO)) {
			assertEquals(type, SqlType.parse(type.name().toLowerCase(java.util.Locale.ROOT)));
			assertNull(type.getState());
			assertEquals(0, type.getSurrogates().length);
			assertFalse(type.isSelect());
		}
		assertEquals(SqlMetaType.OTHER, SqlType.CHECKPOINT.getSqlMetaType());
		assertTrue(SqlType.VALIDATE_CONSTRAINT.isDdl());
		assertTrue(SqlType.COPY_FROM.isDml());
		assertTrue(SqlType.COPY_TO.isDml());
	}

	@Test
	void requiredOperationsFailWhileLegacyEmptyBehaviorRemains() {
		var registry = new EmptySqlFactoryRegistry();
		var table = new Table("events");
		assertTrue(registry.createSql(table, SqlType.COPY_FROM).isEmpty());
		assertTrue(registry.createSql(SqlType.CHECKPOINT).isEmpty());
		assertThrows(UnsupportedOperationException.class, () -> registry.createSqlRequired(table, SqlType.COPY_FROM));
		assertThrows(UnsupportedOperationException.class, () -> registry.createSqlRequired(SqlType.CHECKPOINT));
	}

	@Test
	void copyResultsKeepImmutableWarningDetailsAndRejectUnknownCounts() {
		var warnings = new java.util.ArrayList<CopyResult.Warning>();
		warnings.add(new CopyResult.Warning("changed one row", "00000", 0));
		var result = new CopyResult(3, warnings);
		warnings.clear();
		assertEquals(1, result.warnings().size());
		assertThrows(UnsupportedOperationException.class, () -> result.warnings().clear());
		assertThrows(IllegalArgumentException.class, () -> new CopyResult(-1, List.of()));
	}
}
