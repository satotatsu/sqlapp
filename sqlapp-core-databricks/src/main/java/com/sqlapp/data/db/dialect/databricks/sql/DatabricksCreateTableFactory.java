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
		validateStorage(table);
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
	protected void validatePhysicalLayout(Table table) {
		if (table.getDistribution() != null)
			throw new UnsupportedOperationException("Databricks table distribution requires native DDL");
		var clustering = table.getClustering();
		if (clustering == null)
			return;
		clustering.validateDefinition(table);
		var dialect = (com.sqlapp.data.db.dialect.databricks.Databricks) getDialect();
		if (!dialect.supportsClustering())
			throw new UnsupportedOperationException("Databricks clustering requires Runtime 13.3+");
		if (clustering.getClusteringMethod() != null
				&& clustering.getClusteringMethod() != com.sqlapp.data.schemas.ClusteringMethod.LIQUID)
			throw new UnsupportedOperationException("Databricks supports LIQUID clustering");
		if (clustering.getExpression() != null)
			throw new UnsupportedOperationException("Databricks clustering requires column keys");
		if (clustering.getColumns().size() > 4)
			throw new IllegalArgumentException("Databricks supports at most four clustering keys");
		if (clustering.getClusteringMode() == com.sqlapp.data.schemas.ClusteringMode.AUTO
				&& !dialect.supportsAutomaticClustering())
			throw new UnsupportedOperationException(
					"Automatic clustering requires verified Runtime 15.4+ capabilities");
		if (table.getPartitioning() != null)
			throw new IllegalArgumentException("Databricks cannot combine partitioning and liquid clustering");
		if (!"DELTA".equals(storageFormat(table)))
			throw new UnsupportedOperationException("Clustering non-Delta tables requires native DDL");
		for (var key : clustering.getColumns()) {
			if (key.getOrder() != null && key.getOrder() != com.sqlapp.data.schemas.Order.Asc
					|| key.getNullsOrder() != null || key.getLength() != null)
				throw new UnsupportedOperationException(
						"Databricks liquid clustering does not specify ordering, null ordering or prefix length");
		}
	}

	@Override
	protected void validateTableStorage(Table table) {
		validateStorage(table);
	}

	@Override
	protected void validateConstraintEnforcement(com.sqlapp.data.schemas.Constraint constraint) {
		// DatabricksConstraintSql validates the CHECK versus PK/FK semantics.
	}

	private static String storageFormat(Table table) {
		if (table.getTableFormat() != null && table.getFileFormat() != null)
			throw new UnsupportedOperationException("Databricks USING cannot specify both tableFormat and fileFormat");
		String value = table.getTableFormat() != null ? table.getTableFormat() : table.getFileFormat();
		String legacy = table.getSpecifics().get("databricks.data_source_format");
		if (value != null && legacy != null && !value.equalsIgnoreCase(legacy))
			throw new IllegalArgumentException("Common storage format conflicts with databricks.data_source_format");
		return (value != null ? value : legacy != null ? legacy : "DELTA").toUpperCase(java.util.Locale.ROOT);
	}

	private static void validateStorage(Table table) {
		String management = table.getStorageManagement();
		String legacy = table.getSpecifics().get("databricks.table_type");
		if (management != null && legacy != null && !management.equals(legacy))
			throw new IllegalArgumentException("storageManagement conflicts with databricks.table_type");
		management = management != null ? management : legacy != null ? legacy : "MANAGED";
		if (!java.util.Set.of("MANAGED", "EXTERNAL").contains(management))
			throw new UnsupportedOperationException("Specialized tables require complete Databricks DDL");
		if ("EXTERNAL".equals(management) && table.getStorageLocation() == null)
			throw new IllegalArgumentException("External Databricks table requires storageLocation");
		if (table.getStorageLocation() != null && !"EXTERNAL".equals(management))
			throw new IllegalArgumentException("storageLocation requires explicit EXTERNAL storageManagement");
		String format = storageFormat(table);
		if (table.getTableFormat() != null && !"DELTA".equals(format))
			throw new UnsupportedOperationException(
					"This Databricks version requires complete DDL for table format " + format);
		if (!java.util.Set.of("DELTA", "PARQUET", "ORC", "CSV", "JSON", "AVRO", "TEXT", "BINARYFILE").contains(format))
			throw new UnsupportedOperationException("Unsupported Databricks storage format: " + format);
		if (!"DELTA".equals(format) && (!table.getConstraints().isEmpty() || table.getColumns().stream()
				.anyMatch(c -> c.isIdentity() || c.getFormula() != null || c.getDefaultValue() != null)))
			throw new UnsupportedOperationException(
					"Constraints, identity, generated columns and defaults require Delta or complete native DDL");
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
		builder.lineBreak()._add("USING ")._add(storageFormat(table));
		var clustering = table.getClustering();
		if (clustering != null && clustering.getClusteringMode() != com.sqlapp.data.schemas.ClusteringMode.NONE) {
			builder.lineBreak()._add("CLUSTER BY ");
			if (clustering.getClusteringMode() == com.sqlapp.data.schemas.ClusteringMode.AUTO)
				builder._add("AUTO");
			else {
				builder._add("(");
				int i = 0;
				for (var key : clustering.getColumns()) {
					if (i++ > 0)
						builder._add(", ");
					builder.name(key.getName());
				}
				builder._add(")");
			}
		}
		if (table.getStorageLocation() != null)
			builder.lineBreak()._add("LOCATION ").sqlChar(table.getStorageLocation());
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
