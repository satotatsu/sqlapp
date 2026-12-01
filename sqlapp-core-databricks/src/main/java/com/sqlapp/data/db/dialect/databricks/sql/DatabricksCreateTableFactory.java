/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.sql;

import java.util.List;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksSqlBuilder;
import com.sqlapp.data.db.sql.*;
import com.sqlapp.data.schemas.Table;

/**
 * Full read definitions preserve Delta properties, identity and generated
 * columns.
 */
public class DatabricksCreateTableFactory extends AbstractCreateTableFactory<DatabricksSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Table table) {
		if (table.getDefinition() != null && !table.getDefinition().isEmpty())
			return List.of(
					createOperation(String.join(System.lineSeparator(), table.getDefinition()), SqlType.CREATE, table));
		if (table.getColumns().isEmpty())
			throw new IllegalArgumentException("Databricks table requires columns");
		if (!table.getIndexes().isEmpty() || table.getPartitioning() != null
				|| table.getTableType() == Table.TableType.Temporary || table.getSpecifics().keySet().stream().anyMatch(
						k -> !java.util.Set.of("databricks.table_type", "databricks.data_source_format").contains(k)))
			throw new UnsupportedOperationException(
					"Constraints, indexes, partitioning and native options require a complete Databricks definition");
		if (table.getStatement() != null && !table.getStatement().isEmpty())
			throw new UnsupportedOperationException("Use a complete definition for Databricks CTAS statements");
		if (!"MANAGED".equals(table.getSpecifics().getOrDefault("databricks.table_type", "MANAGED")) || !"DELTA"
				.equalsIgnoreCase(table.getSpecifics().getOrDefault("databricks.data_source_format", "DELTA")))
			throw new UnsupportedOperationException(
					"External, streaming and non-Delta tables require a complete native definition");
		var operations = new java.util.ArrayList<>(super.createSql(table));
		// Delta CHECK constraints use ALTER TABLE ADD CONSTRAINT, not inline CREATE
		// syntax.
		for (var constraint : table.getConstraints()) {
			if (!(constraint instanceof com.sqlapp.data.schemas.CheckConstraint))
				continue;
			var factory = new DatabricksCreateConstraintFactory();
			factory.setSqlFactoryRegistry(getSqlFactoryRegistry());
			factory.setDialect(getDialect());
			factory.setOptions(getOptions());
			factory.setTableOptions(getTableOptions());
			operations.addAll(factory.createSql(constraint));
		}
		return operations;
	}

	@Override
	protected void addConstraintDefinitions(Table table, DatabricksSqlBuilder builder) {
		for (var constraint : table.getConstraints()) {
			if (constraint instanceof com.sqlapp.data.schemas.CheckConstraint)
				continue;
			if (constraint instanceof com.sqlapp.data.schemas.ForeignKeyConstraint f && f.isVirtual())
				continue;
			builder.lineBreak().comma().space();
			DatabricksConstraintSql.definition(constraint, builder);
		}
	}

	@Override
	protected void addOption(Table table, DatabricksSqlBuilder builder) {
		builder.lineBreak()._add("USING DELTA");
		if (table.getColumns().stream().anyMatch(c -> c.getDefaultValue() != null)) {
			if (!((com.sqlapp.data.db.dialect.databricks.Databricks) getDialect()).supportsConstraintMetadata())
				throw new UnsupportedOperationException(
						"Databricks column defaults require Runtime 11.3+ or a compatible SQL Warehouse");
			builder.lineBreak()._add("TBLPROPERTIES ('delta.feature.allowColumnDefaults'='supported')");
		}
		if (table.getRemarks() != null)
			builder.lineBreak()._add("COMMENT ").sqlChar(table.getRemarks());
	}
}
