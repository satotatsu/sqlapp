package com.sqlapp.data.db.dialect.databricks.sql;

import com.sqlapp.data.schemas.*;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksSqlBuilder;

final class DatabricksConstraintSql {
	private DatabricksConstraintSql() {
	}

	static void definition(Constraint c, DatabricksSqlBuilder b) {
		if (c.getName() == null || c.getName().isBlank())
			throw new IllegalArgumentException("Databricks constraints require a name");
		if (c instanceof CheckConstraint check && (check.getExpression() == null || check.getExpression().isBlank()))
			throw new IllegalArgumentException("Databricks CHECK requires an expression");
		if (c instanceof UniqueConstraint u && u.getColumns().isEmpty())
			throw new IllegalArgumentException("Databricks key requires columns");
		if (c instanceof ForeignKeyConstraint f
				&& (f.getColumns().isEmpty() || f.getColumns().size() != f.getRelatedColumns().size()
						|| f.getRelatedTableName() == null || f.getRelatedTableName().isBlank()))
			throw new IllegalArgumentException(
					"Databricks foreign key requires matching local/referenced columns and a referenced table");
		if (!c.isEnable() || c.getDeferrability() != null)
			throw new UnsupportedOperationException("Disabled/deferrable constraints require explicit Databricks DDL");
		if (!(c instanceof CheckConstraint)
				&& !((com.sqlapp.data.db.dialect.databricks.Databricks) b.getDialect()).supportsKeyConstraints())
			throw new UnsupportedOperationException(
					"Databricks PK/FK require Runtime 13.3 LTS+ or a compatible SQL Warehouse");
		b._add("CONSTRAINT ").name(c.getName()).space();
		if (c instanceof UniqueConstraint u) {
			if (!u.isPrimaryKey())
				throw new UnsupportedOperationException(
						"Databricks UNIQUE requires a newer engine; supply explicit reviewed DDL");
			b._add("PRIMARY KEY (");
			int i = 0;
			for (var col : u.getColumns()) {
				if (i++ > 0)
					b._add(", ");
				b.name(col.getName());
			}
			b._add(") NOT ENFORCED");
		} else if (c instanceof ForeignKeyConstraint f) {
			if ((f.getDeleteRule() != null && f.getDeleteRule() != CascadeRule.None)
					|| (f.getUpdateRule() != null && f.getUpdateRule() != CascadeRule.None))
				throw new UnsupportedOperationException("Databricks foreign keys support NO ACTION only");
			b._add("FOREIGN KEY (");
			int i = 0;
			for (var col : f.getColumns()) {
				if (i++ > 0)
					b._add(", ");
				b.name(col.getName());
			}
			if (f.getRelatedColumns().isEmpty())
				throw new IllegalArgumentException("Foreign key requires referenced columns");
			var r = f.getRelatedColumns().getFirst();
			b._add(") REFERENCES ")
					._add(b.getDialect().getObjectFullName(
							r.getColumn() != null ? r.getColumn().getCatalogName() : f.getCatalogName(),
							f.getRelatedTableSchemaName(), f.getRelatedTableName()))
					._add(" (");
			i = 0;
			for (var col : f.getRelatedColumns()) {
				if (i++ > 0)
					b._add(", ");
				b.name(col.getName());
			}
			b._add(") NOT ENFORCED");
		} else if (c instanceof CheckConstraint check) {
			b._add("CHECK (")._add(check.getExpression())._add(")");
		} else
			throw new UnsupportedOperationException(
					"Unsupported Databricks constraint " + c.getClass().getSimpleName());
	}
}
