/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.LinkedHashMap;
import java.util.Collections;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import com.sqlapp.data.db.sql.SimpleSqlFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.schemas.*;

/**
 * Composes existing object ALTER generators without guessing dependency order.
 */
public class ClickHouseAlterSchemaFactory extends SimpleSqlFactory<Schema, ClickHouseSqlBuilder> {
	private static final List<String> COLLECTIONS = List.of("functions", "tables", "views", "mviews", "projections");

	@Override
	public List<SqlOperation> createSql(Schema schema) {
		throw new IllegalArgumentException("ClickHouse Schema ALTER requires an original/target Schema difference");
	}

	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		var original = difference.getOriginal(Schema.class);
		var target = difference.getTarget(Schema.class);
		if (!Objects.equals(original.getName(), target.getName()))
			throw new UnsupportedOperationException("ClickHouse Schema ALTER cannot rename a database");
		var changes = difference.toDifference().getChangedProperties(getDialect());
		for (String property : changes.keySet())
			if (!COLLECTIONS.contains(property))
				throw new UnsupportedOperationException(
						"ClickHouse Schema ALTER does not support property " + property);
		var objects = new ArrayList<DbObjectDifference>();
		var changedTables = new LinkedHashSet<String>();
		for (String property : COLLECTIONS) {
			if (!(changes.get(property) instanceof DbObjectDifferenceCollection collection))
				continue;
			for (var object : collection.getList()) {
				if (object.getState() == State.Unchanged)
					continue;
				if (property.equals("tables") && object.getState() == State.Modified) {
					var before = object.getOriginal(Table.class);
					var after = object.getTarget(Table.class);
					if (!Objects.equals(before.getName(), after.getName())
							|| !Objects.equals(before.getSchemaName(), after.getSchemaName()))
						throw new UnsupportedOperationException(
								"Use a separate reviewed plan for table renames or moves");
					changedTables.add(before.getName());
				}
				objects.add(object);
			}
		}
		for (var object : objects)
			if (object.getState() == State.Modified && object.getOriginal() instanceof Projection projection
					&& changedTables.contains(projection.getTableName()))
				throw new UnsupportedOperationException(
						"Use separate reviewed plans for a table and its projection changes: "
								+ projection.getTableName());
		// Shared argument collections compare without order. SQL lambdas bind by
		// position, so include otherwise unchanged functions whose order changed.
		for (var before : original.getFunctions()) {
			var after = target.getFunctions().get(before.getName());
			if (after != null
					&& !before.getArguments().stream().map(argument -> argument.getName()).toList()
							.equals(after.getArguments().stream().map(argument -> argument.getName()).toList())
					&& objects.stream().noneMatch(object -> object.getOriginal() == before))
				objects.add(before.diff(after, new DefaultSchemaEqualsHandler()));
		}
		var result = new ArrayList<SqlOperation>();
		if (objects.stream().anyMatch(object -> object.getState() == State.Added || object.getState() == State.Deleted))
			return lifecycle(original, target, objects);
		// Generate and validate every child before exposing any operation to callers.
		for (var object : objects)
			result.addAll(getSqlFactoryRegistry().createSql(object));
		return result;
	}

	private List<SqlOperation> lifecycle(Schema original, Schema target, List<DbObjectDifference> differences) {
		var before = new ClickHouseSchemaDependencies(original, target, getSqlFactoryRegistry());
		var after = new ClickHouseSchemaDependencies(target, original, getSqlFactoryRegistry());
		var deleted = new LinkedHashMap<ClickHouseSchemaDependencies.Id, AbstractSchemaObject<?>>();
		var added = new LinkedHashMap<ClickHouseSchemaDependencies.Id, AbstractSchemaObject<?>>();
		for (var difference : differences) {
			if (difference.getState() == State.Deleted) {
				var object = (AbstractSchemaObject<?>) difference.getOriginal();
				deleted.put(before.id(object), object);
			} else if (difference.getState() == State.Added) {
				var object = (AbstractSchemaObject<?>) difference.getTarget();
				added.put(after.id(object), object);
			}
		}
		for (var id : added.keySet())
			if (deleted.containsKey(id))
				throw new UnsupportedOperationException(
						"Use a separate reviewed plan for object kind replacement: " + id);
		before.validateDrops(deleted.keySet());
		var drops = new ArrayList<>(before.order());
		Collections.reverse(drops);
		var creates = after.order();
		var modified = new LinkedHashMap<ClickHouseSchemaDependencies.Id, DbObjectDifference>();
		for (var difference : differences)
			if (difference.getState() != State.Added && difference.getState() != State.Deleted) {
				if (difference.getOriginal().getClass() == Table.class) {
					var previous = difference.getOriginal(Table.class);
					var next = difference.getTarget(Table.class);
					if ((previous.getDefinition() != null && !previous.getDefinition().isEmpty())
							|| (next.getDefinition() != null && !next.getDefinition().isEmpty()))
						throw new IllegalArgumentException(
								"Clear both complete table definitions before modeled changes in a lifecycle plan: "
										+ next.getName());
				}
				modified.put(after.id((AbstractSchemaObject<?>) difference.getTarget()), difference);
			}
		var result = new ArrayList<SqlOperation>();
		// Materialize the complete plan first. No SQL is executed by this factory.
		for (var id : drops)
			if (deleted.containsKey(id))
				result.addAll(getSqlFactoryRegistry().createSql(deleted.get(id), SqlType.DROP));
		for (var id : creates) {
			if (added.containsKey(id) && !embeddedProjection(added.get(id), added.values()))
				result.add(createOperation(after.createStatement(id), SqlType.CREATE, added.get(id)));
			if (modified.containsKey(id)) {
				var difference = modified.get(id);
				for (var operation : getSqlFactoryRegistry().createSql(difference))
					result.add(createOperation(after.qualifyAlter(operation.getSqlText()), operation.getSqlType(),
							difference.getOriginal(), difference.getTarget()));
			}
		}
		return result;
	}

	private boolean embeddedProjection(AbstractSchemaObject<?> object,
			java.util.Collection<AbstractSchemaObject<?>> added) {
		if (!(object instanceof Projection projection))
			return false;
		for (var candidate : added) {
			if (candidate.getClass() != Table.class || !candidate.getName().equals(projection.getTableName())
					|| candidate.getDefinition() == null || candidate.getDefinition().isEmpty())
				continue;
			for (var declaration : com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseDdlParser
					.projections(String.join("\n", candidate.getDefinition())))
				if (declaration.name()
						.equals(projection.getSpecifics().getOrDefault("clickhouse.name", projection.getName()))) {
					if ((projection.getDefinition() != null && !projection.getDefinition().isEmpty())
							|| !declaration.body().strip().equals(String.join("\n", projection.getStatement()).strip()))
						throw new IllegalArgumentException(
								"Projection metadata contradicts the authoritative table definition: "
										+ projection.getName());
					return true;
				}
		}
		return false;
	}
}
