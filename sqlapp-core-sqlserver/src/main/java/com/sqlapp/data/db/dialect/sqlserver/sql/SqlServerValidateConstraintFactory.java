package com.sqlapp.data.db.dialect.sqlserver.sql;

import java.util.List;
import com.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import com.sqlapp.data.db.sql.AbstractSqlFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Constraint;
import com.sqlapp.data.schemas.Table;

/**
 * Validate existing rows for an enabled constraint without altering the model.
 */
public class SqlServerValidateConstraintFactory extends AbstractSqlFactory<Constraint, SqlServerSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Constraint constraint) {
		Table table = constraint == null ? null : constraint.getAncestor(Table.class);
		if (table == null || table.getName() == null || table.getName().isBlank() || constraint.getName() == null
				|| constraint.getName().isBlank())
			throw new IllegalArgumentException(
					"VALIDATE_CONSTRAINT requires a named constraint owned by a named Schema table.");
		if (!constraint.isEnable() || Boolean.FALSE.equals(constraint.getEnforced()))
			throw new IllegalArgumentException("Enable constraint enforcement explicitly before validating it.");
		var builder = createSqlBuilder(getDialect());
		builder.alter().table().space().name(table, getOptions().isDecorateSchemaName()).space()
				._add("WITH CHECK CHECK CONSTRAINT").space().name(constraint, false);
		return List.of(new SqlOperation(builder.toString(), SqlType.VALIDATE_CONSTRAINT, constraint));
	}
}
