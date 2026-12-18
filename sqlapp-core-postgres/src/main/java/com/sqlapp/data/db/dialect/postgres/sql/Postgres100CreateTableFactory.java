/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.postgres.sql;

import java.util.List;

import com.sqlapp.data.db.dialect.postgres.DialectHolder;
import com.sqlapp.data.db.dialect.postgres.metadata.Postgres100TableReader;
import com.sqlapp.data.db.dialect.postgres.partition.PostgresPartitionBoundParser;
import com.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import com.sqlapp.data.db.partition.PartitionBound;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Constraint;
import com.sqlapp.data.schemas.DbCommonObject;
import com.sqlapp.data.schemas.Index;
import com.sqlapp.data.schemas.PartitionParent;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.TableSpace;
import com.sqlapp.util.CommonUtils;

/**
 * Declarative partitioning was introduced in PostgreSQL 10.
 * <p>
 * A table with a {@link PartitionParent} is created with
 * {@code CREATE TABLE child PARTITION OF parent [ ( ... ) ] FOR VALUES ...}.
 * Columns always come from the parent. Constraints and indexes the reader
 * marked as inherited ({@value Postgres100TableReader#INHERITED_SPECIFIC}) are
 * created by PostgreSQL with the partition, so they are not written.
 * Constraints of the partition alone go inside the parentheses, and its own
 * indexes are separate statements.
 * </p>
 */
public class Postgres100CreateTableFactory extends Postgres82CreateTableFactory {

	@Override
	public List<SqlOperation> createSql(final Table table) {
		if (!isPartition(table)) {
			return super.createSql(table);
		}
		validateTableDefinition(table);
		final List<SqlOperation> sqlList = CommonUtils.list();
		final PostgresSqlBuilder builder = createSqlBuilder();
		addCreateObject(table, builder);
		builder._add(" PARTITION OF ").name(partitionParentTable(table), this.getOptions().isDecorateSchemaName());
		addPartitionElements(table, builder);
		builder.lineBreak()._add(partitionBound(table));
		addOption(table, builder);
		if (!CommonUtils.isEmpty(table.getTableSpaceName())) {
			builder.lineBreak()._add("TABLESPACE ").name(new TableSpace(table.getTableSpaceName()));
		}
		addSql(sqlList, builder, SqlType.CREATE, table);
		addDropDefaults(table, sqlList);
		addIndexDefinitions(table, sqlList);
		addOtherDefinitions(table, sqlList);
		return sqlList;
	}

	/**
	 * @param table table
	 * @return {@code true} when the table is a partition of another table
	 */
	protected static boolean isPartition(final Table table) {
		final PartitionParent parent = table.getPartitionParent();
		return parent != null && !CommonUtils.isEmpty(parent.getTableName());
	}

	/**
	 * @param object a column, constraint or index of a partition
	 * @return {@code true} when it comes from the partition parent
	 */
	protected static boolean isInherited(final DbCommonObject<?> object) {
		final String value;
		if (object instanceof Column column) {
			value = column.getSpecifics().get(Postgres100TableReader.INHERITED_SPECIFIC);
		} else if (object instanceof Constraint constraint) {
			value = constraint.getSpecifics().get(Postgres100TableReader.INHERITED_SPECIFIC);
		} else if (object instanceof Index index) {
			value = index.getSpecifics().get(Postgres100TableReader.INHERITED_SPECIFIC);
		} else {
			value = null;
		}
		return "true".equalsIgnoreCase(value);
	}

	private static Table partitionParentTable(final Table table) {
		final PartitionParent parent = table.getPartitionParent();
		return new Table(parent.getTableName()).setSchemaName(parent.getSchemaName());
	}

	/**
	 * Writes the column options and the constraints of the partition alone inside
	 * parentheses. Nothing is written when there are none.
	 */
	protected void addPartitionElements(final Table table, final PostgresSqlBuilder builder) {
		final PostgresSqlBuilder elements = createSqlBuilder();
		for (final Column column : table.getColumns()) {
			final boolean notNull = isTrue(column, Postgres100TableReader.PARTITION_LOCAL_NOT_NULL_SPECIFIC);
			final boolean withDefault = isTrue(column, Postgres100TableReader.PARTITION_LOCAL_DEFAULT_SPECIFIC)
					&& !CommonUtils.isEmpty(column.getDefaultValue()) && column.getFormula() == null;
			if (!notNull && !withDefault) {
				continue;
			}
			elements.lineBreak().comma().name(column)._add(" WITH OPTIONS");
			if (notNull) {
				elements._add(" NOT NULL");
			}
			if (withDefault) {
				elements._add(" DEFAULT ")._add(column.getDefaultValue());
			}
		}
		addConstraintDefinitions(table, elements);
		final List<String> lines = elements.toString().lines().filter(line -> !line.isBlank()).toList();
		if (lines.isEmpty()) {
			return;
		}
		builder.lineBreak().brackets(() -> {
			builder.indent(() -> {
				for (int i = 0; i < lines.size(); i++) {
					String line = lines.get(i);
					if (i == 0) {
						line = line.replaceFirst("^\\s*,\\s?", "  ");
					}
					builder.lineBreak()._add(line);
				}
			});
			builder.lineBreak();
		});
	}

	private static boolean isTrue(final Column column, final String key) {
		return "true".equalsIgnoreCase(column.getSpecifics().get(key));
	}

	/**
	 * Drops the default of an inherited column whose partition has none while the
	 * parent has one. {@code WITH OPTIONS} cannot remove a default.
	 */
	protected void addDropDefaults(final Table table, final List<SqlOperation> sqlList) {
		for (final Column column : table.getColumns()) {
			if (!isTrue(column, Postgres100TableReader.PARTITION_LOCAL_DEFAULT_SPECIFIC)
					|| !CommonUtils.isEmpty(column.getDefaultValue()) || column.getFormula() != null) {
				continue;
			}
			final PostgresSqlBuilder builder = createSqlBuilder();
			builder.alter().table().space().name(table, this.getOptions().isDecorateSchemaName())._add(" ALTER COLUMN ")
					.name(column)._add(" DROP DEFAULT");
			addSql(sqlList, builder, SqlType.ALTER, table);
		}
	}

	/**
	 * Returns the bound of a partition. The expression the reader kept
	 * ({@value Postgres100TableReader#PARTITION_BOUND_SPECIFIC}) comes first, then
	 * the low and high values: both mean {@code FOR VALUES FROM (low) TO (high)},
	 * the high value alone {@code FOR VALUES IN (high)}.
	 *
	 * @param table partition
	 * @return the bound, such as {@code FOR VALUES IN ('JP')} or {@code DEFAULT}
	 */
	protected String partitionBound(final Table table) {
		final String bound = PostgresPartitionChanges.boundExpression(table);
		if (bound == null) {
			throw new IllegalArgumentException(
					"Partition bound is required (a RANGE bound needs both the low and high values): "
							+ table.getName());
		}
		final PartitionBound parsed = PostgresPartitionBoundParser.parse(bound);
		if (parsed != null
				&& (parsed.type() == PartitionBound.Type.DEFAULT || parsed.type() == PartitionBound.Type.HASH)
				&& getDialect().compareTo(DialectHolder.postgreSQL110) < 0) {
			throw new IllegalArgumentException(
					parsed.type() + " partitions require PostgreSQL 11 or later: " + table.getName());
		}
		return bound;
	}

	@Override
	protected void addConstraintDefinition(final Constraint constraint, final PostgresSqlBuilder builder) {
		if (isInherited(constraint) && constraint.getParent() != null
				&& isPartition(constraint.getParent().getTable())) {
			return;
		}
		super.addConstraintDefinition(constraint, builder);
	}

	@Override
	protected void addIndexDefinitions(final Table table, final List<SqlOperation> result) {
		if (!isPartition(table)) {
			super.addIndexDefinitions(table, result);
			return;
		}
		for (final Index index : table.getIndexes()) {
			if (isInherited(index) || isConstraintIndex(table, index)) {
				continue;
			}
			addCreateIndexDefinition(table, index, result);
		}
	}

	/**
	 * The identity or serial sequence of a partition belongs to its parent.
	 */
	@Override
	protected void addIdentityRestarts(final Table table, final List<SqlOperation> result) {
		if (!isPartition(table)) {
			super.addIdentityRestarts(table, result);
		}
	}

	@Override
	protected void addOption(Table table, PostgresSqlBuilder builder) {
		if (table.getPartitioning() != null) {
			var partitioning = table.getPartitioning();
			var type = partitioning.getPartitioningType();
			if (type == null || !java.util.List.of("RANGE", "LIST", "HASH").contains(type.getSqlValue())) {
				throw new IllegalArgumentException(
						"PostgreSQL partitioning requires RANGE, LIST or HASH: " + table.getName());
			}
			if (type.getSqlValue().equals("HASH") && getDialect().compareTo(DialectHolder.postgreSQL110) < 0) {
				throw new IllegalArgumentException("HASH partitioning requires PostgreSQL 11 or later.");
			}
			builder.lineBreak().partitionBy().space();
			String deparsed = table.getSpecifics().get("postgres.partitionBy");
			if (deparsed != null)
				builder._add(deparsed);
			else {
				if (partitioning.getPartitioningColumns().isEmpty())
					throw new IllegalArgumentException("Partition key columns are required: " + table.getName());
				builder._add(type.getSqlValue()).space().brackets(() -> {
					int index = 0;
					for (var column : partitioning.getPartitioningColumns()) {
						builder.comma(index++ > 0);
						if (column.isExpression())
							// an expression element is written in parentheses, which any expression accepts
							builder._add("(" + column.getExpression() + ")");
						else
							builder.name(column.getName());
					}
				});
			}
		}
		super.addOption(table, builder);
	}
}
