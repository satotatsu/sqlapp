/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-virtica.
 */
package com.sqlapp.data.db.dialect.vertica.sql;

import com.sqlapp.data.db.dialect.vertica.util.VerticaSqlBuilder;
import com.sqlapp.data.db.sql.AbstractCreateTableFactory;
import com.sqlapp.data.schemas.Table;

/**
 * Vertica CREATE TABLE.
 */
public class VerticaCreateTableFactory extends AbstractCreateTableFactory<VerticaSqlBuilder> {
	@Override
	protected void addCreateIndexDefinition(com.sqlapp.data.schemas.Index index, VerticaSqlBuilder builder) {
		if (index.getDefinition() != null && !index.getDefinition().isEmpty()) {
			builder._add(getSqlFactoryRegistry().createSql(index, com.sqlapp.data.db.sql.SqlType.CREATE).get(0)
					.getSqlText());
			return;
		}
		super.addCreateIndexDefinition(index, builder);
	}

	/**
	 * A complete CREATE definition is authoritative; catalog components are
	 * supplemental.
	 */
	@Override
	public java.util.List<com.sqlapp.data.db.sql.SqlOperation> createSql(Table table) {
		if (table.getDefinition() == null || table.getDefinition().isEmpty())
			return super.createSql(table);
		if (table.getDefinition().stream().allMatch(s -> s == null || s.isBlank()))
			throw new IllegalArgumentException("Vertica table CREATE definition must not be blank: " + table.getName());
		if (table.getTableType() == Table.TableType.Temporary
				|| Boolean.TRUE.equals(table.getSpecifics().get("IS_TEMP_TABLE", Boolean.class)))
			throw new IllegalArgumentException(
					"Vertica temporary definitions require explicit session semantics: " + table.getName());
		var result = new java.util.ArrayList<com.sqlapp.data.db.sql.SqlOperation>();
		var builder = createSqlBuilder();
		builder._add(table.getDefinition());
		addSql(result, builder, com.sqlapp.data.db.sql.SqlType.CREATE, table);
		return result;
	}

	@Override
	protected void addCreateObject(final Table table, final VerticaSqlBuilder builder) {
		if (table.getTableType() == Table.TableType.Temporary
				|| Boolean.TRUE.equals(table.getSpecifics().get("IS_TEMP_TABLE", Boolean.class)))
			throw new IllegalArgumentException(
					"Vertica temporary tables require CREATE_TEMPORARY with explicit session semantics: "
							+ table.getName());
		String external = table.getSpecifics().get("TABLE_DEFINITION", String.class);
		if (external != null && !external.isBlank())
			throw new IllegalArgumentException(
					"Vertica external table COPY definition requires vendor DDL; ordinary CREATE TABLE would lose it: "
							+ table.getName());
		builder.create();
		if (table.getTableType() == Table.TableType.Flex
				|| Boolean.TRUE.equals(table.getSpecifics().get("IS_FLEXTABLE", Boolean.class))) {
			if (table.getColumns().contains("__raw__") || table.getColumns().contains("__identity__"))
				throw new IllegalArgumentException(
						"Vertica Flex automatic columns require vendor DDL for faithful recreation: "
								+ table.getName());
			builder.space()._add("FLEX");
		}
		builder.table().ifNotExists(getOptions().isCreateIfNotExists()).space().name(table,
				getOptions().isDecorateSchemaName());
	}

	@Override
	protected void validatePhysicalLayout(Table table) {
		var clustering = table.getClustering();
		if (clustering != null) {
			clustering.validateDefinition(table);
			if (clustering.getClusteringMethod() != null
					&& clustering.getClusteringMethod() != com.sqlapp.data.schemas.ClusteringMethod.SORTED
					|| clustering.getClusteringMode() != com.sqlapp.data.schemas.ClusteringMode.EXPLICIT)
				throw new UnsupportedOperationException("Vertica model creation supports explicit SORTED clustering");
			if (clustering.getExpression() != null)
				throw new UnsupportedOperationException("Vertica CREATE TABLE sorting requires ascending column keys");
			for (var key : clustering.getColumns()) {
				if (key.getOrder() != null && key.getOrder() != com.sqlapp.data.schemas.Order.Asc
						|| key.getNullsOrder() != null || key.getLength() != null)
					throw new UnsupportedOperationException(
							"Vertica CREATE TABLE sorting supports ascending columns without null ordering or prefix length");
			}
		}
		var distribution = table.getDistribution();
		if (distribution != null) {
			distribution.validateDefinition(table);
			if (distribution.getBucketCount() != null)
				throw new UnsupportedOperationException("Vertica segmentation does not support bucketCount");
			if (!java.util.Set
					.of(com.sqlapp.data.schemas.DistributionType.HASH,
							com.sqlapp.data.schemas.DistributionType.EXPRESSION,
							com.sqlapp.data.schemas.DistributionType.REPLICATED)
					.contains(distribution.getDistributionType()))
				throw new UnsupportedOperationException(
						"Unsupported Vertica distribution type: " + distribution.getDistributionType());
			for (var key : distribution.getColumns()) {
				if (key.getOrder() != null && key.getOrder() != com.sqlapp.data.schemas.Order.Asc
						|| key.getNullsOrder() != null || key.getLength() != null)
					throw new UnsupportedOperationException("Vertica segmentation keys do not specify sort modifiers");
			}
		}
		var partitioning = table.getPartitioning();
		if (partitioning != null) {
			partitioning.validateExpression();
			if (partitioning.getExpression() == null || !partitioning.getPartitions().isEmpty()
					|| !partitioning.getSubPartitioningColumns().isEmpty()
					|| partitioning.getSubPartitioningType() != null || partitioning.getPartitionScheme() != null
					|| partitioning.getPartitionSize() != null || partitioning.getSubPartitionSize() != null)
				throw new UnsupportedOperationException("Vertica model creation supports a partition expression only");
		}
	}

	@Override
	protected void addOption(final Table table, final VerticaSqlBuilder builder) {
		var clustering = table.getClustering();
		if (clustering != null) {
			builder.lineBreak()._add("ORDER BY ");
			if (clustering.getExpression() != null)
				builder._add(clustering.getExpression());
			else {
				int i = 0;
				for (var key : clustering.getColumns()) {
					if (i++ > 0)
						builder._add(", ");
					builder.name(key.getName());
				}
			}
		}
		var distribution = table.getDistribution();
		if (distribution != null) {
			if (distribution.getDistributionType() == com.sqlapp.data.schemas.DistributionType.REPLICATED)
				builder.lineBreak()._add("UNSEGMENTED ALL NODES");
			else {
				builder.lineBreak()._add("SEGMENTED BY ");
				if (distribution.getExpression() != null)
					builder._add(distribution.getExpression());
				else {
					builder._add("HASH(");
					int i = 0;
					for (var key : distribution.getColumns()) {
						if (i++ > 0)
							builder._add(", ");
						builder.name(key.getName());
					}
					builder._add(")");
				}
				builder._add(" ALL NODES");
			}
		}
		String expression = table.getPartitioning() == null ? null : table.getPartitioning().getExpression();
		String legacy = table.getSpecifics().get("PARTITION_EXPRESSION", String.class);
		if (expression != null && legacy != null && !legacy.isBlank() && !expression.equals(legacy))
			throw new IllegalArgumentException("Partition expression conflicts with PARTITION_EXPRESSION specifics");
		if (expression == null)
			expression = legacy;
		if (expression != null && !expression.isBlank())
			builder.lineBreak()._add("PARTITION BY ")._add(expression);
	}
}
