/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.sql;

import java.util.*;
import com.sqlapp.data.db.sql.*;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksSqlBuilder;
import com.sqlapp.data.schemas.*;

/**
 * Schema comments and shared child-object differences, without namespace
 * replacement.
 */
public class DatabricksAlterSchemaFactory extends AbstractAlterSchemaFactory<DatabricksSqlBuilder> {
	@Override
	protected void initialize() {
		super.initialize();
		var order = new ArrayList<>(getAlterCollectionOrder());
		getAlterCollectionOrder().clear();
		for (String name : List.of("tables", "functions", "views", "mviews"))
			addCollectionOrder(name);
		for (String name : order)
			addCollectionOrder(name);
	}

	@Override
	public List<SqlOperation> createSql(Schema schema) {
		var factory = new DatabricksSetCommentFactory();
		factory.setSqlFactoryRegistry(getSqlFactoryRegistry());
		factory.setDialect(getDialect());
		factory.setOptions(getOptions());
		factory.setTableOptions(getTableOptions());
		return factory.createSql(schema);
	}

	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		Schema before = difference.getOriginal(Schema.class), after = difference.getTarget(Schema.class);
		if (!Objects.equals(before.getName(), after.getName())
				|| !Objects.equals(before.getCatalogName(), after.getCatalogName()))
			throw new UnsupportedOperationException("Databricks schema differences cannot rename or relocate a schema");
		if (after.getName() == null || after.getName().isBlank())
			throw new IllegalArgumentException("Databricks schema differences require a schema name");
		Map<String, Difference<?>> changes = difference.toDifference().getChangedProperties(getDialect());
		for (var entry : changes.entrySet()) {
			if (entry.getKey().equals("remarks"))
				continue;
			if (!(entry.getValue() instanceof DbObjectDifferenceCollection)
					|| !getAlterCollectionOrder().contains(entry.getKey()))
				throw new UnsupportedOperationException(
						"Databricks schema change requires explicit SQL: " + entry.getKey());
		}
		// Never silently execute an unqualified child operation in the current schema.
		if (!getOptions().isDecorateSchemaName()
				&& changes.values().stream().anyMatch(DbObjectDifferenceCollection.class::isInstance))
			throw new IllegalArgumentException("Databricks schema differences require decorateSchemaName=true");
		List<SqlOperation> result = new ArrayList<>();
		if (!Objects.equals(before.getRemarks(), after.getRemarks()))
			result.addAll(createSql(after));
		for (String name : getAlterCollectionOrder()) {
			if (changes.get(name) instanceof DbObjectDifferenceCollection collection)
				addAlterSchemaObjects(name, collection, result);
		}
		return result;
	}
}
