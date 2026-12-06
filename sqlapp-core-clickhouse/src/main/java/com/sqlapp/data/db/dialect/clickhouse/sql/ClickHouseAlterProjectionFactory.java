/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Objects;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import com.sqlapp.data.db.sql.SimpleSqlFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.DbObjectDifference;
import com.sqlapp.data.schemas.Projection;

/**
 * Rebuilds a modeled projection; existing parts are not materialized
 * automatically.
 */
public class ClickHouseAlterProjectionFactory extends SimpleSqlFactory<Projection, ClickHouseSqlBuilder> {

	@Override
	public List<SqlOperation> createSql(Projection projection) {
		throw new IllegalArgumentException("ClickHouse projection ALTER requires an original/target Schema difference");
	}

	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		var original = difference.getOriginal(Projection.class);
		var target = difference.getTarget(Projection.class);
		var changes = difference.toDifference().getChangedProperties(getDialect());
		if (changes.isEmpty())
			return List.of();
		for (String property : changes.keySet())
			if (!List.of("statement", "name", "clickhouse.name").contains(property))
				throw new UnsupportedOperationException("ClickHouse projection ALTER does not support property "
						+ property + "; use reviewed native SQL");
		var beforeSpecifics = new LinkedHashMap<>(original.getSpecifics());
		var afterSpecifics = new LinkedHashMap<>(target.getSpecifics());
		beforeSpecifics.remove("clickhouse.name");
		afterSpecifics.remove("clickhouse.name");
		if (!beforeSpecifics.equals(afterSpecifics))
			throw new UnsupportedOperationException(
					"ClickHouse projection ALTER only supports the clickhouse.name specific");
		if ((original.getDefinition() != null && !original.getDefinition().isEmpty())
				|| (target.getDefinition() != null && !target.getDefinition().isEmpty()))
			throw new IllegalArgumentException(
					"Clear complete projection definitions before altering a modeled SELECT");
		if (Objects.equals(original.getStatement(), target.getStatement())
				&& Objects.equals(original.getSpecifics().getOrDefault("clickhouse.name", original.getName()),
						target.getSpecifics().getOrDefault("clickhouse.name", target.getName())))
			return List.of(); // A scoped metadata ID change alone does not rename the physical object.
		var create = new ClickHouseCreateProjectionFactory();
		create.setDialect(getDialect());
		create.setOptions(getOptions());
		// Validate the replacement before returning any DROP operation.
		var replacement = create.createSql(target);
		var drop = new ClickHouseDropProjectionFactory();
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
