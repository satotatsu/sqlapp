/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.sql;

import java.util.*;
import com.sqlapp.data.db.sql.*;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksSqlBuilder;

/**
 * Delta ALTER operations; feature prerequisites are never enabled implicitly.
 */
public class DatabricksAlterTableFactory extends AbstractAlterTableFactory<DatabricksSqlBuilder> {
	@Override
	protected void validateSchemaExtensionChanges(Table old, Table table, Map<String, Difference<?>> changes) {
		if (changes.containsKey(SchemaObjectProperties.CLUSTERING.getLabel())
				&& changes.containsKey(SchemaObjectProperties.COLUMNS.getLabel()))
			throw new UnsupportedOperationException(
					"Apply column changes and clustering changes in separate reviewed steps");
		var remaining = new LinkedHashMap<>(changes);
		remaining.remove(SchemaObjectProperties.CLUSTERING.getLabel());
		super.validateSchemaExtensionChanges(old, table, remaining);
	}

	@Override
	protected void addRenameTable(Table old, Table table, List<SqlOperation> result) {
		var b = createSqlBuilder();
		b._add("ALTER TABLE ").name(old, true)._add(" RENAME TO ").name(table, true);
		add(result, createOperation(b.toString(), SqlType.ALTER, old, table));
	}

	@Override
	protected void addAddColumn(Table old, Table table, DbObjectDifference diff, List<SqlOperation> result) {
		Column c = diff.getTarget(Column.class);
		if (c.isIdentity() || c.getFormula() != null)
			throw new UnsupportedOperationException(
					"Databricks cannot add identity/generated columns through automatic ALTER");
		var b = createSqlBuilder();
		b._add("ALTER TABLE ").name(table, true)._add(" ADD COLUMN ").name(c).space().definition(c, true);
		add(result, createOperation(b.toString(), SqlType.ALTER, c));
	}

	@Override
	protected void addAlterColumn(Table old, Table table, Column before, Column c, DbObjectDifference diff,
			List<SqlOperation> result) {
		if (before.isIdentity() != c.isIdentity() || !Objects.equals(before.getFormula(), c.getFormula())
				|| !Objects.equals(before.getIdentityStartValue(), c.getIdentityStartValue())
				|| !Objects.equals(before.getIdentityStep(), c.getIdentityStep())
				|| !Objects.equals(before.getIdentityGenerationType(), c.getIdentityGenerationType()))
			throw new UnsupportedOperationException(
					"Identity/generated column changes require explicit Databricks DDL");
		if (!Objects.equals(before.getCollation(), c.getCollation())
				|| !Objects.equals(before.getCharacterSet(), c.getCharacterSet())
				|| !Objects.equals(before.getCheck(), c.getCheck())
				|| !Objects.equals(before.getOnUpdate(), c.getOnUpdate()))
			throw new UnsupportedOperationException("Unsupported Databricks column option change");
		String a = createSqlBuilder().addTypeDefinition(before).toString(),
				z = createSqlBuilder().addTypeDefinition(c).toString();
		if (!a.equals(z))
			add(result, alter(table, before, "TYPE " + z, c));
		if (before.isNotNull() != c.isNotNull())
			add(result, alter(table, before, c.isNotNull() ? "SET NOT NULL" : "DROP NOT NULL", c));
		if (!Objects.equals(before.getDefaultValue(), c.getDefaultValue()))
			add(result, alter(table, before,
					c.getDefaultValue() == null ? "DROP DEFAULT" : "SET DEFAULT " + c.getDefaultValue(), c));
		if (!Objects.equals(before.getRemarks(), c.getRemarks()))
			add(result, alter(table, before,
					"COMMENT " + getDialect().toStringLiteral(c.getRemarks() == null ? "" : c.getRemarks()), c));
	}

	@Override
	protected void addRenameColumn(Table old, Table table, Column before, Column c, DbObjectDifference diff,
			List<SqlOperation> result) {
		var b = createSqlBuilder();
		b._add("ALTER TABLE ").name(table, true)._add(" RENAME COLUMN ").name(before)._add(" TO ").name(c);
		add(result, createOperation(b.toString(), SqlType.ALTER, before, c));
	}

	private SqlOperation alter(Table table, Column before, String action, Column target) {
		var b = createSqlBuilder();
		b._add("ALTER TABLE ").name(table, true)._add(" ALTER COLUMN ").name(target).space()._add(action);
		return createOperation(b.toString(), SqlType.ALTER, before, target);
	}

	@Override
	protected void addCreateConstraintDefinition(Table old, Table table, Constraint before, Constraint c,
			DbObjectDifference diff, List<SqlOperation> result) {
		if (c instanceof ForeignKeyConstraint f && f.isVirtual())
			return;
		var b = createSqlBuilder();
		b._add("ALTER TABLE ").name(table, true)._add(" ADD ");
		DatabricksConstraintSql.definition(c, b);
		add(result, createOperation(b.toString(), SqlType.ALTER, c));
	}

	@Override
	protected void addOtherDefinitions(Map<String, Difference<?>> diff, Table old, Table table,
			List<SqlOperation> result) {
		for (String key : diff.keySet())
			if (!Set.of("name", "columns", "constraints", "remarks", "specifics", "definition", "statement",
					"catalogName", "schemaName", "indexes", "partitioning", "clustering").contains(key))
				throw new UnsupportedOperationException("Unsupported Databricks table change: " + key);
		addClustering(old, table, result);
		if (!Objects.equals(old.getRemarks(), table.getRemarks())) {
			var b = createSqlBuilder();
			b._add("COMMENT ON TABLE ").name(table, true)._add(" IS ")
					.sqlChar(table.getRemarks() == null ? "" : table.getRemarks());
			add(result, createOperation(b.toString(), SqlType.SET_COMMENT, table));
		}
		if (!old.getSpecifics().equals(table.getSpecifics()) || !sameDefinition(old, table)
				|| !Objects.equals(old.getStatement(), table.getStatement())
				|| !Objects.equals(old.getCatalogName(), table.getCatalogName())
				|| !Objects.equals(old.getSchemaName(), table.getSchemaName()))
			throw new UnsupportedOperationException(
					"Native DDL, storage or namespace changes require explicit Databricks SQL");
	}

	private void addClustering(Table old, Table table, List<SqlOperation> result) {
		Clustering before = old.getClustering(), after = table.getClustering();
		if (after != null && after.getClusteringMode() != ClusteringMode.EXPLICIT
				&& (!after.getColumns().isEmpty() || after.getExpression() != null))
			throw new IllegalArgumentException("AUTO/NONE clustering does not specify explicit keys");
		if (after != null && after.getClusteringMethod() != null
				&& after.getClusteringMethod() != ClusteringMethod.LIQUID)
			throw new UnsupportedOperationException("Databricks supports LIQUID clustering");
		if (Objects.equals(before, after) || inactive(before) && inactive(after))
			return;
		String type = table.getStorageManagement();
		String legacyType = table.getSpecifics().get("databricks.table_type");
		if (type != null && legacyType != null && !type.equals(legacyType))
			throw new IllegalArgumentException("storageManagement conflicts with databricks.table_type");
		if (type == null)
			type = legacyType == null ? "MANAGED" : legacyType;
		if (table instanceof View || table instanceof Mview || !Set.of("MANAGED", "EXTERNAL").contains(type))
			throw new UnsupportedOperationException("ALTER CLUSTER BY supports ordinary Delta tables only");
		Table checked = after == null ? table.clone().setClustering(Clustering.none()) : table;
		var validator = new DatabricksCreateTableFactory();
		validator.setDialect(getDialect());
		validator.validatePhysicalLayout(checked);
		var b = createSqlBuilder();
		b._add("ALTER TABLE ").name(table, true)._add(" CLUSTER BY ");
		if (inactive(after))
			b._add("NONE");
		else if (after.getClusteringMode() == ClusteringMode.AUTO)
			b._add("AUTO");
		else {
			b.setAppendAutoSpace(false);
			b._add("(");
			int i = 0;
			for (var key : after.getColumns()) {
				if (i++ > 0)
					b._add(", ");
				b.name(key.getName());
			}
			b._add(")");
		}
		add(result, createOperation(b.toString(), SqlType.ALTER, old, table));
	}

	private boolean sameDefinition(Table old, Table table) {
		if (Objects.equals(old.getDefinition(), table.getDefinition()))
			return true;
		String before = old.getDefinition() == null ? "" : String.join("\n", old.getDefinition());
		String after = table.getDefinition() == null ? "" : String.join("\n", table.getDefinition());
		if (!Objects.equals(old.getClustering(), table.getClustering())) {
			before = withoutClustering(old.getDefinition());
			after = withoutClustering(table.getDefinition());
		}
		if (before.equals(after))
			return true;
		return com.sqlapp.data.db.dialect.databricks.util.DatabricksDdlParser.sameOptionsForColumnSetChange(old, table,
				before, after, column -> {
					var builder = createSqlBuilder();
					builder.name(column).space().definition(column, true);
					return builder.toString();
				});
	}

	private static String withoutClustering(List<String> definition) {
		String sql = definition == null ? "" : String.join("\n", definition);
		int start = com.sqlapp.data.db.dialect.databricks.util.DatabricksDdlParser.keyword(sql, "CLUSTER");
		if (start >= 0) {
			int end = start + 7;
			while (end < sql.length() && Character.isWhitespace(sql.charAt(end)))
				end++;
			if (!sql.regionMatches(true, end, "BY", 0, 2))
				throw new IllegalArgumentException("Invalid CLUSTER BY clause");
			end += 2;
			while (end < sql.length() && Character.isWhitespace(sql.charAt(end)))
				end++;
			if (end < sql.length() && sql.charAt(end) == '(')
				end = com.sqlapp.data.db.dialect.databricks.util.DatabricksDdlParser.matching(sql, end) + 1;
			else if (sql.regionMatches(true, end, "AUTO", 0, 4) || sql.regionMatches(true, end, "NONE", 0, 4))
				end += 4;
			else
				throw new IllegalArgumentException("Unsupported CLUSTER BY clause");
			sql = sql.substring(0, start) + " " + sql.substring(end);
		}
		StringBuilder result = new StringBuilder();
		for (int i = 0; i < sql.length();) {
			char c = sql.charAt(i);
			if (c == '\'' || c == '`' || c == '"') {
				int end = com.sqlapp.data.db.dialect.databricks.util.DatabricksDdlParser.quotedEnd(sql, i);
				result.append(sql, i, end);
				i = end;
			} else if (Character.isWhitespace(c)) {
				while (i < sql.length() && Character.isWhitespace(sql.charAt(i)))
					i++;
				result.append(' ');
			} else {
				result.append(c);
				i++;
			}
		}
		return result.toString().strip();
	}

	private static boolean inactive(Clustering value) {
		return value == null || value.getClusteringMode() == ClusteringMode.NONE;
	}

	@Override
	protected void addCreateIndexDefinition(Table old, Table table, Index before, Index index, DbObjectDifference diff,
			List<SqlOperation> result) {
		throw new UnsupportedOperationException("Databricks has no ordinary relational indexes");
	}

	@Override
	protected void addDropIndexDefinition(Table old, Table table, Index before, Index index, DbObjectDifference diff,
			List<SqlOperation> result) {
		throw new UnsupportedOperationException("Databricks has no ordinary relational indexes");
	}

	@Override
	protected void addPartitionDefinition(Map<String, Difference<?>> diff, Table old, Table table,
			DbObjectDifference partition, List<SqlOperation> result) {
		throw new UnsupportedOperationException("Partition changes require explicit Databricks DDL");
	}

}
