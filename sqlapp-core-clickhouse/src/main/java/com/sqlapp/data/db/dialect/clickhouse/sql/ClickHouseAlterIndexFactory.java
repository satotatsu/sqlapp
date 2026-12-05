/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.Objects;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import com.sqlapp.data.db.sql.SimpleSqlFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.DbObjectDifference;
import com.sqlapp.data.schemas.Index;
import com.sqlapp.data.schemas.Order;

/**
 * Validates a modeled replacement before returning independent DROP/ADD
 * statements.
 */
public class ClickHouseAlterIndexFactory extends SimpleSqlFactory<Index, ClickHouseSqlBuilder> {
	private static final Set<String> PROPERTIES = Set.of("name", "statement", "columns", "clickhouse.type",
			"clickhouse.granularity");

	@Override
	public List<SqlOperation> createSql(Index index) {
		throw new IllegalArgumentException("ClickHouse index ALTER requires an original/target Schema difference");
	}

	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		var original = difference.getOriginal(Index.class);
		var target = difference.getTarget(Index.class);
		if (!Objects.equals(original.getTableName(), target.getTableName())
				|| !Objects.equals(original.getSchemaName(), target.getSchemaName()))
			throw new UnsupportedOperationException(
					"ClickHouse index ALTER cannot move an index to another table or schema");
		var changes = difference.toDifference().getChangedProperties(getDialect());
		if (changes.isEmpty())
			return List.of();
		for (String property : changes.keySet())
			if (!PROPERTIES.contains(property))
				throw new UnsupportedOperationException(
						"ClickHouse index ALTER does not support property " + property + "; use reviewed native SQL");
		if ((original.getDefinition() != null && !original.getDefinition().isEmpty())
				|| (target.getDefinition() != null && !target.getDefinition().isEmpty()))
			throw new IllegalArgumentException("Clear complete index definitions before altering a modeled index");
		if (changes.containsKey("columns") && target.getStatement() != null && !target.getStatement().isEmpty())
			throw new IllegalArgumentException("Clear the index statement before changing modeled index columns");
		for (var column : target.getColumns())
			if ((column.getOrder() != null && column.getOrder() != Order.Asc) || column.getLength() != null
					|| column.getNullsOrder() != null || column.isIncludedColumn() || column.getWith() != null)
				throw new UnsupportedOperationException(
						"ClickHouse skipping index columns do not support ordering, length, INCLUDE or WITH options");
		var create = new ClickHouseCreateIndexFactory();
		create.setDialect(getDialect());
		create.setOptions(getOptions());
		var replacement = create.createSql(target);
		var drop = new ClickHouseDropIndexFactory();
		drop.setDialect(getDialect());
		drop.setOptions(getOptions());
		var result = new ArrayList<SqlOperation>();
		for (var operation : drop.createSql(original))
			result.add(createOperation(operation.getSqlText(), SqlType.ALTER, original, target));
		for (var operation : replacement)
			result.add(createOperation(operation.getSqlText(), SqlType.ALTER, original, target));
		return result;
	}
}
