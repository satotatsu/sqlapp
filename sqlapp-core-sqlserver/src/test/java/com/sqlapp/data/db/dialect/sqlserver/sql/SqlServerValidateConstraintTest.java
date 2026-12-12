package com.sqlapp.data.db.dialect.sqlserver.sql;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.sqlserver.DialectHolder;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class SqlServerValidateConstraintTest {
	@Test
	void validatesNamedEnabledConstraintsAcrossVersionsWithoutMutatingModel() throws Exception {
		for (var dialect = DialectHolder.defaultDialect2000; dialect != null; dialect = dialect
				.getNextVersionDialect()) {
			var registry = dialect.createSqlFactoryRegistry();
			var table = new Table("Order Items").setSchemaName("Sales Data");
			var check = new CheckConstraint("Check Name", "id > 0");
			var fk = new ForeignKeyConstraint();
			fk.setName("FK Name");
			table.getConstraints().add(check);
			table.getConstraints().add(fk);
			check.getSpecifics().put("is_not_trusted", "true");
			String before = table.asXml();
			for (var constraint : table.getConstraints()) {
				var sql = registry.createSqlRequired(constraint, SqlType.VALIDATE_CONSTRAINT).getFirst();
				assertEquals(
						"ALTER TABLE " + dialect.quote("Sales Data") + "." + dialect.quote("Order Items")
								+ " WITH CHECK CHECK CONSTRAINT " + dialect.quote(constraint.getName()),
						sql.getSqlText());
				assertEquals(SqlType.VALIDATE_CONSTRAINT, sql.getSqlType());
			}
			assertEquals(before, table.asXml());
			registry.getOptions().setDecorateSchemaName(false);
			assertEquals(
					"ALTER TABLE " + dialect.quote("Order Items") + " WITH CHECK CHECK CONSTRAINT "
							+ dialect.quote(check.getName()),
					registry.createSqlRequired(check, SqlType.VALIDATE_CONSTRAINT).getFirst().getSqlText());
		}
	}

	@Test
	void rejectsDisabledUnenforcedUnnamedAndUnattachedConstraints() {
		var registry = DialectHolder.defaultDialect2000.createSqlFactoryRegistry();
		var check = new CheckConstraint("c", "id > 0");
		assertThrows(IllegalArgumentException.class,
				() -> registry.createSqlRequired(check, SqlType.VALIDATE_CONSTRAINT));
		var table = new Table("t");
		table.getConstraints().add(check);
		check.setEnable(false);
		assertThrows(IllegalArgumentException.class,
				() -> registry.createSqlRequired(check, SqlType.VALIDATE_CONSTRAINT));
		check.setEnable(true);
		check.setEnforced(false);
		assertThrows(IllegalArgumentException.class,
				() -> registry.createSqlRequired(check, SqlType.VALIDATE_CONSTRAINT));
		check.setEnforced(null);
		check.setName(" ");
		assertThrows(IllegalArgumentException.class,
				() -> registry.createSqlRequired(check, SqlType.VALIDATE_CONSTRAINT));
		check.setName("c");
		table.setName(" ");
		assertThrows(IllegalArgumentException.class,
				() -> registry.createSqlRequired(check, SqlType.VALIDATE_CONSTRAINT));
	}

	@Test
	void escapesIdentifiersUsingDialectRules() {
		var dialect = DialectHolder.defaultDialect2025;
		var table = new Table("Order \" ] Items").setSchemaName("Sales \" ] Data");
		var check = new CheckConstraint("Check \" ] Name", "id > 0");
		table.getConstraints().add(check);
		assertEquals(
				"ALTER TABLE " + dialect.quote(table.getSchemaName()) + "." + dialect.quote(table.getName())
						+ " WITH CHECK CHECK CONSTRAINT " + dialect.quote(check.getName()),
				dialect.createSqlFactoryRegistry().createSqlRequired(check, SqlType.VALIDATE_CONSTRAINT).getFirst()
						.getSqlText());
	}

	@Test
	void leavesUniqueAndNotNullValidationUnsupported() {
		var registry = DialectHolder.defaultDialect2025.createSqlFactoryRegistry();
		var table = new Table("t");
		var unique = new UniqueConstraint("uk", false);
		var notNull = new NotNullConstraint("nn", new Column("id"));
		table.getConstraints().add(unique);
		table.getConstraints().add(notNull);
		assertThrows(UnsupportedOperationException.class,
				() -> registry.createSqlRequired(unique, SqlType.VALIDATE_CONSTRAINT));
		assertThrows(UnsupportedOperationException.class,
				() -> registry.createSqlRequired(notNull, SqlType.VALIDATE_CONSTRAINT));
	}
}
