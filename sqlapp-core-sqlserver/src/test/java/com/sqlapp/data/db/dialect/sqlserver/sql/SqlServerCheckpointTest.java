package com.sqlapp.data.db.dialect.sqlserver.sql;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.sqlserver.DialectHolder;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Catalog;

class SqlServerCheckpointTest {
	@Test
	void generatesExplicitConnectedDatabaseCheckpointAcrossVersions() {
		for (var dialect = DialectHolder.defaultDialect2000; dialect != null; dialect = dialect
				.getNextVersionDialect()) {
			var registry = dialect.createSqlFactoryRegistry();
			var operations = registry.createSqlRequired(SqlType.CHECKPOINT);
			assertEquals(1, operations.size());
			assertEquals("CHECKPOINT", operations.getFirst().getSqlText());
			assertEquals(SqlType.CHECKPOINT, operations.getFirst().getSqlType());
			assertThrows(UnsupportedOperationException.class,
					() -> registry.createSqlRequired(new Catalog("other"), SqlType.CHECKPOINT));
		}
	}
}
