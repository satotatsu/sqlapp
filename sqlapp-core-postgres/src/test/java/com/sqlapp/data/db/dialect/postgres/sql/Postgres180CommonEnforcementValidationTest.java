package com.sqlapp.data.db.dialect.postgres.sql;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.db.sql.SqlFactory;
import com.sqlapp.data.schemas.*;

class Postgres180CommonEnforcementValidationTest extends AbstractPostgresSqlFactoryTest {
	@Override
	protected int getMajorVersion() {
		return 18;
	}

	private Table table(String name) {
		Table table = new Table(name).setDialect(dialect);
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		return table;
	}

	@Test
	void standaloneUniqueValidationCannotBeBypassedByTheVersionSpecificDetailFactory() {
		Table table = table("items");
		UniqueConstraint key = new UniqueConstraint("uq", false);
		key.addColumn("id");
		table.getConstraints().add(key);
		SqlFactory<UniqueConstraint> factory = sqlFactoryRegistry.getSqlFactory(key, SqlType.CREATE);
		key.setEnforced(false);
		assertThrows(UnsupportedOperationException.class, () -> factory.createSql(key));
		assertThrows(UnsupportedOperationException.class, () -> sqlFactoryRegistry.createSql(key, SqlType.CREATE));
		key.setEnforced(null);
		assertTrue(factory.createSql(key).getFirst().getSqlText().contains("UNIQUE"));
		key.setEnforced(true);
		assertDoesNotThrow(() -> factory.createSql(key));
	}

	@Test
	void standaloneForeignKeyAlsoValidatesCommonEnforcementBeforeDetailDispatch() {
		Table parent = table("parent"), child = table("child");
		var foreignKey = child.getConstraints().addForeignKeyConstraint("fk", child.getColumns().get("id"),
				parent.getColumns().get("id"));
		SqlFactory<ForeignKeyConstraint> factory = sqlFactoryRegistry.getSqlFactory(foreignKey, SqlType.CREATE);
		foreignKey.setEnforced(false);
		assertThrows(UnsupportedOperationException.class, () -> factory.createSql(foreignKey));
		foreignKey.setEnforced(null);
		assertDoesNotThrow(() -> factory.createSql(foreignKey));
	}

	@Test
	void standaloneNamedNotNullDoesNotIgnoreCommonEnforcement() {
		Table table = table("items");
		NotNullConstraint constraint = table.getConstraints().addNotNullConstraint("nn", table.getColumns().get("id"));
		SqlFactory<NotNullConstraint> factory = sqlFactoryRegistry.getSqlFactory(constraint, SqlType.CREATE);
		constraint.setEnforced(false);
		assertThrows(UnsupportedOperationException.class, () -> factory.createSql(constraint));
		constraint.setEnforced(null);
		assertDoesNotThrow(() -> factory.createSql(constraint));
	}

}
