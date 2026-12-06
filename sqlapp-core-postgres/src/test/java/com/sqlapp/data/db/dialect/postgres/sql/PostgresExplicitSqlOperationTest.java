package com.sqlapp.data.db.dialect.postgres.sql;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.postgres.DialectHolder;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class PostgresExplicitSqlOperationTest {
	@Test
	void checkpointIsGlobalAndTaggedExplicitly() {
		var registry = DialectHolder.postgreSQL190.createSqlFactoryRegistry();
		var sql = registry.createSqlRequired(SqlType.CHECKPOINT).getFirst();
		assertEquals("CHECKPOINT", sql.getSqlText());
		assertEquals(SqlType.CHECKPOINT, sql.getSqlType());
		assertThrows(UnsupportedOperationException.class,
				() -> registry.createSqlRequired(new Catalog("db"), SqlType.CHECKPOINT));
	}

	@Test
	void validationUsesSchemaIdentityAndVersionSpecificRegistration() {
		var table = new Table("Order Items").setSchemaName("Sales Data");
		var check = new CheckConstraint("Positive Amount", "amount > 0");
		table.getConstraints().add(check);
		assertThrows(UnsupportedOperationException.class, () -> DialectHolder.postgreSQL91.createSqlFactoryRegistry()
				.createSqlRequired(check, SqlType.VALIDATE_CONSTRAINT));
		for (int version : new int[] { 9, 18, 19 }) {
			var dialect = DialectResolver.getInstance().getDialect("postgres", version, version == 9 ? 2 : 0, null);
			String sql = dialect.createSqlFactoryRegistry().createSqlRequired(check, SqlType.VALIDATE_CONSTRAINT)
					.getFirst().getSqlText();
			assertEquals("ALTER TABLE \"Sales Data\".\"Order Items\" VALIDATE CONSTRAINT \"Positive Amount\"", sql);
		}
		var orphan = new CheckConstraint("orphan", "id > 0");
		assertThrows(IllegalArgumentException.class, () -> DialectHolder.postgreSQL190.createSqlFactoryRegistry()
				.createSqlRequired(orphan, SqlType.VALIDATE_CONSTRAINT));
		var foreignKey = new ForeignKeyConstraint();
		foreignKey.setName("fk");
		table.getConstraints().add(foreignKey);
		assertThrows(UnsupportedOperationException.class, () -> DialectHolder.postgreSQL90.createSqlFactoryRegistry()
				.createSqlRequired(foreignKey, SqlType.VALIDATE_CONSTRAINT));
		assertEquals(SqlType.VALIDATE_CONSTRAINT, DialectHolder.postgreSQL91.createSqlFactoryRegistry()
				.createSqlRequired(foreignKey, SqlType.VALIDATE_CONSTRAINT).getFirst().getSqlType());
		var nn = new NotNullConstraint("nn", new Column("id"));
		table.getConstraints().add(nn);
		assertThrows(UnsupportedOperationException.class, () -> DialectHolder.postgreSQL170.createSqlFactoryRegistry()
				.createSqlRequired(nn, SqlType.VALIDATE_CONSTRAINT));
		assertEquals(SqlType.VALIDATE_CONSTRAINT, DialectHolder.postgreSQL180.createSqlFactoryRegistry()
				.createSqlRequired(nn, SqlType.VALIDATE_CONSTRAINT).getFirst().getSqlType());
	}

	@Test
	void copyDefaultProjectionExcludesGeneratedColumnsAndKeepsDirection() {
		var table = new Table("events").setSchemaName("public");
		table.getColumns().add(new Column("id"));
		table.getColumns().add(new Column("derived").setFormula("id + 1"));
		var registry = DialectHolder.postgreSQL190.createSqlFactoryRegistry();
		assertEquals("COPY public.events (id) FROM STDIN",
				registry.createSqlRequired(table, SqlType.COPY_FROM).getFirst().getSqlText());
		assertEquals("COPY public.events (id) TO STDOUT",
				registry.createSqlRequired(table, SqlType.COPY_TO).getFirst().getSqlText());
	}

	@Test
	void advancedCopyRejectsWrongDirectionAndMultipleStatementsBeforeAccessingConnection() {
		var executor = DialectHolder.postgreSQL190.getCopyExecutor();
		assertThrows(IllegalArgumentException.class, () -> executor.copyFrom(null,
				new SqlOperation("COPY t TO STDOUT", SqlType.COPY_FROM), new java.io.StringReader("")));
		assertThrows(IllegalArgumentException.class, () -> executor.copyFrom(null,
				new SqlOperation("COPY t FROM STDIN; DELETE FROM t", SqlType.COPY_FROM), new java.io.StringReader("")));
		assertThrows(IllegalArgumentException.class, () -> executor.copyTo(null,
				new SqlOperation("COPY t FROM STDIN", SqlType.COPY_FROM), new java.io.StringWriter()));
		assertThrows(IllegalArgumentException.class,
				() -> executor.copyTo(null, new SqlOperation("COPY t TO STDOUT WITH (FORMAT binary)", SqlType.COPY_TO),
						new java.io.StringWriter()));
		assertThrows(IllegalArgumentException.class, () -> executor.copyTo(null,
				new SqlOperation("COPY t TO STDOUT (FORMAT binary)", SqlType.COPY_TO), new java.io.StringWriter()));
		assertThrows(IllegalArgumentException.class, () -> executor.copyTo(null,
				new SqlOperation("COPY BINARY t TO STDOUT", SqlType.COPY_TO), new java.io.StringWriter()));
		assertThrows(IllegalArgumentException.class,
				() -> executor.copyTo(null,
						new SqlOperation("COPY t TO STDOUT WITH (FORMAT E'binary')", SqlType.COPY_TO),
						new java.io.StringWriter()));
	}
}
