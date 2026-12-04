package com.sqlapp.data.db.dialect.oracle.sql;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.oracle.DialectHolder;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class OracleValidateConstraintTest {
	@Test
	void validatesNamedEnabledConstraintsAcrossVersionsWithoutMutatingModel() throws Exception {
		for (var dialect = DialectHolder.defaultDialect; dialect != null; dialect = dialect.getNextVersionDialect()) {
			var registry = dialect.createSqlFactoryRegistry();
			var table = new Table("Order Items").setSchemaName("Sales Data");
			var check = new CheckConstraint("Check Name", "id > 0");
			var fk = new ForeignKeyConstraint();
			fk.setName("FK Name");
			table.getConstraints().add(check);
			table.getConstraints().add(fk);
			table.getConstraints().add(new UniqueConstraint("Unique Name", false));
			table.getConstraints().add(new UniqueConstraint("Primary Name", true));
			table.getConstraints().add(new NotNullConstraint("Not Null Name", new Column("id")));
			check.getSpecifics().put("VALIDATED", "NOT VALIDATED");
			String before = table.asXml();
			for (var constraint : table.getConstraints()) {
				var sql = registry.createSqlRequired(constraint, SqlType.VALIDATE_CONSTRAINT).getFirst();
				assertEquals(
						"ALTER TABLE " + dialect.quote("Sales Data") + "." + dialect.quote("Order Items")
								+ " ENABLE VALIDATE CONSTRAINT " + dialect.quote(constraint.getName()),
						sql.getSqlText());
				assertEquals(SqlType.VALIDATE_CONSTRAINT, sql.getSqlType());
			}
			assertEquals(before, table.asXml());
			registry.getOptions().setDecorateSchemaName(false);
			assertEquals(
					"ALTER TABLE " + dialect.quote("Order Items") + " ENABLE VALIDATE CONSTRAINT "
							+ dialect.quote(check.getName()),
					registry.createSqlRequired(check, SqlType.VALIDATE_CONSTRAINT).getFirst().getSqlText());
		}
	}

	@Test
	void rejectsDisabledUnenforcedUnnamedAndUnattachedConstraints() {
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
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
		var dialect = DialectHolder.oracle26aiDialect;
		var table = new Table("Order \" ] Items").setSchemaName("Sales \" ] Data");
		var check = new CheckConstraint("Check \" ] Name", "id > 0");
		table.getConstraints().add(check);
		assertEquals(
				"ALTER TABLE " + dialect.quote(table.getSchemaName()) + "." + dialect.quote(table.getName())
						+ " ENABLE VALIDATE CONSTRAINT " + dialect.quote(check.getName()),
				dialect.createSqlFactoryRegistry().createSqlRequired(check, SqlType.VALIDATE_CONSTRAINT).getFirst()
						.getSqlText());
	}
}
