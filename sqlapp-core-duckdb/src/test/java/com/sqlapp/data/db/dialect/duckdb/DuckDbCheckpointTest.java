package com.sqlapp.data.db.dialect.duckdb;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Catalog;

class DuckDbCheckpointTest {
	@Test
	void explicitCheckpointPreservesHistoricalDefragSqlAndTags() {
		var registry = DialectHolder.duckdb14.createSqlFactoryRegistry();
		var catalog = new Catalog("Data File");
		var legacy = registry.createSqlRequired(catalog, SqlType.DEFRAG).getFirst();
		var explicit = registry.createSqlRequired(catalog, SqlType.CHECKPOINT).getFirst();
		assertEquals(legacy.getSqlText(), explicit.getSqlText());
		assertEquals("CHECKPOINT \"Data File\"", explicit.getSqlText());
		assertEquals(SqlType.DEFRAG, legacy.getSqlType());
		assertEquals(SqlType.CHECKPOINT, explicit.getSqlType());
		assertEquals("CHECKPOINT", registry.createSqlRequired(SqlType.CHECKPOINT).getFirst().getSqlText());
		assertThrows(UnsupportedOperationException.class, () -> DialectHolder.duckdb14.getCopyExecutor());
	}

	@Test
	void executesOrdinaryCheckpointInAnOwnedEmbeddedDatabase() throws Exception {
		try (var connection = java.sql.DriverManager.getConnection("jdbc:duckdb:");
				var statement = connection.createStatement()) {
			var dialect = com.sqlapp.data.db.dialect.DialectResolver.getInstance().getDialect(connection);
			statement.execute(
					dialect.createSqlFactoryRegistry().createSqlRequired(SqlType.CHECKPOINT).getFirst().getSqlText());
			assertTrue(connection.getAutoCommit());
		}
	}
}
