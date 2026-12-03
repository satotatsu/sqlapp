/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import com.sqlapp.data.db.sql.SimpleSqlFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

/**
 * Column and CHECK changes. Unknown physical changes fail instead of being
 * omitted.
 */
public class ClickHouseAlterTableFactory extends SimpleSqlFactory<Table, ClickHouseSqlBuilder> {
	private static final Set<String> TABLE_PROPERTIES = Set.of("name", "schemaName", "columns", "remarks",
			"constraints", "indexes");
	private static final Set<String> COLUMN_PROPERTIES = Set.of("name", "dataType", "dataTypeName", "length", "scale",
			"notNull", "nullable", "defaultValue", "formula", "remarks", "ordinal", "typeStructure");

	@Override
	public List<SqlOperation> createSql(Table table) {
		throw new IllegalArgumentException("ClickHouse ALTER requires an original/target Schema difference");
	}

	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		Table original = difference.getOriginal(Table.class);
		Table target = difference.getTarget(Table.class);
		var changes = difference.toDifference().getChangedProperties(getDialect());
		rejectUnknown(changes, TABLE_PROPERTIES, "table");
		List<SqlOperation> result = new ArrayList<>();
		// Validate and build the entire plan before the caller executes any SQL.
		if (!Objects.equals(original.getName(), target.getName())
				|| !Objects.equals(original.getSchemaName(), target.getSchemaName())) {
			var builder = createSqlBuilder()._add("RENAME TABLE ").name(original, getOptions().isDecorateSchemaName())
					._add(" TO ").name(target, getOptions().isDecorateSchemaName());
			result.add(createOperation(builder.toString(), SqlType.ALTER, original, target));
		}
		if (changes.get("columns") instanceof DbObjectDifferenceCollection columns) {
			// An index may reference a column that this plan drops or changes.
			if (changes.get("indexes") instanceof DbObjectDifferenceCollection indexes)
				for (var diff : indexes.getList(State.Deleted, State.Modified))
					add(result, target,
							alter(target)._add(" DROP INDEX ").name(diff.getOriginal(Index.class).getName()));
			for (var diff : columns.getList(State.Deleted)) {
				Column column = diff.getOriginal(Column.class);
				add(result, target, alter(target)._add(" DROP COLUMN ").name(column));
			}
			for (var diff : columns.getList(State.Added, State.Modified)) {
				Column column = diff.getTarget(Column.class);
				if (diff.getState() == State.Added) {
					var builder = alter(target)._add(" ADD COLUMN ").name(column).space().definition(column, true);
					position(target, column, builder);
					add(result, target, builder);
				} else {
					Column before = diff.getOriginal(Column.class);
					rejectUnknown(diff.toDifference().getChangedProperties(getDialect()), COLUMN_PROPERTIES,
							"column " + column.getName());
					if (!Objects.equals(before.getName(), column.getName()))
						add(result, target,
								alter(target)._add(" RENAME COLUMN ").name(before)._add(" TO ").name(column));
					// Changing generation kind or a codec needs an explicit native
					// plan; those differences are rejected by the whitelist above.
					if (before.getDefaultValue() != null && column.getDefaultValue() == null)
						add(result, target, alter(target)._add(" MODIFY COLUMN ").name(column)._add(" REMOVE DEFAULT"));
					if (before.getFormula() != null && column.getFormula() == null) {
						String kind = before.getSpecifics().getOrDefault("clickhouse.default_kind", "MATERIALIZED");
						if (!kind.equals("ALIAS") && !kind.equals("MATERIALIZED"))
							throw new IllegalArgumentException("Invalid generation kind: " + kind);
						add(result, target,
								alter(target)._add(" MODIFY COLUMN ").name(column)._add(" REMOVE ")._add(kind));
					}
					var builder = alter(target)._add(" MODIFY COLUMN ").name(column).space().definition(column, true);
					position(target, column, builder);
					add(result, target, builder);
					if (!Objects.equals(before.getRemarks(), column.getRemarks()))
						add(result, target, alter(target)._add(" COMMENT COLUMN ").name(column).space()
								.sqlChar(column.getRemarks() == null ? "" : column.getRemarks()));
				}
			}
		}
		if (changes.get("indexes") instanceof DbObjectDifferenceCollection indexes) {
			if (!(changes.get("columns") instanceof DbObjectDifferenceCollection))
				for (var diff : indexes.getList(State.Deleted, State.Modified))
					add(result, target,
							alter(target)._add(" DROP INDEX ").name(diff.getOriginal(Index.class).getName()));
			for (var diff : indexes.getList(State.Added, State.Modified)) {
				var builder = alter(target)._add(" ADD ");
				ClickHouseIndexSql.definition(diff.getTarget(Index.class), builder);
				add(result, target, builder);
			}
		}
		if (changes.get("constraints") instanceof DbObjectDifferenceCollection constraints) {
			for (var diff : constraints.getList(State.Deleted, State.Modified)) {
				if (!(diff.getOriginal() instanceof CheckConstraint check))
					throw unsupported("relational constraint");
				add(result, target, alter(target)._add(" DROP CONSTRAINT ").name(check.getName()));
			}
			for (var diff : constraints.getList(State.Added, State.Modified)) {
				if (!(diff.getTarget() instanceof CheckConstraint check))
					throw unsupported("relational constraint");
				if (check.getExpression() == null || check.getExpression().isBlank())
					throw new IllegalArgumentException("CHECK expression is required");
				add(result, target, alter(target)._add(" ADD CONSTRAINT ").name(check.getName())._add(" CHECK (")
						._add(check.getExpression())._add(")"));
			}
		}
		if (!Objects.equals(original.getRemarks(), target.getRemarks()))
			add(result, target, alter(target)._add(" MODIFY COMMENT ")
					.sqlChar(target.getRemarks() == null ? "" : target.getRemarks()));
		return result;
	}

	private ClickHouseSqlBuilder alter(Table table) {
		return createSqlBuilder()._add("ALTER TABLE ").name(table, getOptions().isDecorateSchemaName());
	}

	private void position(Table table, Column column, ClickHouseSqlBuilder builder) {
		int index = table.getColumns().indexOf(column);
		if (index == 0)
			builder._add(" FIRST");
		else if (index > 0)
			builder._add(" AFTER ").name(table.getColumns().get(index - 1));
	}

	private void add(List<SqlOperation> operations, Table table, ClickHouseSqlBuilder builder) {
		operations.add(createOperation(builder.toString(), SqlType.ALTER, table));
	}

	private void rejectUnknown(Map<String, ?> changes, Set<String> supported, String kind) {
		for (String property : changes.keySet())
			if (!supported.contains(property))
				throw unsupported(kind + " property " + property);
	}

	private UnsupportedOperationException unsupported(String detail) {
		return new UnsupportedOperationException(
				"ClickHouse automatic ALTER does not support " + detail + "; supply reviewed native SQL");
	}
}
