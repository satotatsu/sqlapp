package com.sqlapp.data.db.dialect.databricks.util;

import java.util.*;
import com.sqlapp.data.db.dialect.databricks.*;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.schemas.properties.DefinitionProperty;
import com.sqlapp.data.schemas.properties.StatementProperty;

/**
 * Prepares an independent Schema for deployment; never connects or executes
 * SQL.
 */
public final class DatabricksDeployment {
	private DatabricksDeployment() {
	}

	/**
	 * Keeps a resolved Databricks profile, or uses the conservative target profile.
	 */
	public static Schema prepare(Schema source, String catalog, String schema) {
		Objects.requireNonNull(source, "source");
		return prepare(source, source.getDialect() instanceof Databricks d ? d : DialectHolder.defaultDialect, catalog,
				schema, Map.of());
	}

	/** Explicit target capabilities and optional exact LOCATION mappings. */
	public static Schema prepare(Schema source, Databricks target, String catalog, String schema,
			Map<String, String> locations) {
		Objects.requireNonNull(source, "source");
		Objects.requireNonNull(target, "target");
		String targetCatalog = name(catalog), targetSchema = name(schema);
		Map<String, String> paths = Map.copyOf(Objects.requireNonNull(locations, "locations"));
		paths.forEach((from, to) -> {
			if (from.isBlank() || to.isBlank())
				throw new IllegalArgumentException("LOCATION mapping must contain nonblank paths");
		});
		for (var entry : source.getChildObjectCollectionMap().entrySet())
			if (!Set.of("tables", "views", "mviews", "functions").contains(entry.getKey())
					&& !entry.getValue().isEmpty())
				throw new UnsupportedOperationException("Databricks deployment does not relocate " + entry.getKey());
		Set<String> relations = new HashSet<>(), functions = new HashSet<>();
		for (Table table : relations(source))
			unique(relations, table.getName());
		for (Function function : source.getFunctions())
			unique(functions, function.getName());
		var rewriter = new DatabricksDeploymentSql(source.getCatalogName(), source.getName(), targetCatalog,
				targetSchema, relations, functions, paths, target);
		Schema result = source.clone();
		result.setDialect(target);
		target.applyProductInfo(result);
		List<Reference> references = new ArrayList<>();
		for (Table table : result.getTables())
			for (ForeignKeyConstraint fk : table.getConstraints().getForeignKeyConstraints()) {
				Table parent = fk.getRelatedTable();
				String parentCatalog = parent != null && parent.getCatalogName() != null ? parent.getCatalogName()
						: source.getCatalogName();
				references.add(new Reference(fk, parentCatalog, fk.getRelatedTableSchemaName(),
						fk.getRelatedTableName(), fk.getRelatedColumns().stream().map(c -> c.getName()).toList()));
			}
		for (Table table : relations(result)) {
			String original = table.getName();
			rewrite(table, original, source.getDialect() instanceof Databricks, rewriter);
			if (table.getStorageLocation() != null)
				table.setStorageLocation(rewriter.location(table.getStorageLocation()));
			if (!(source.getDialect() instanceof Databricks)
					&& (!table.getConstraints().getCheckConstraints().isEmpty() || table.getColumns().stream().anyMatch(
							c -> c.getDefaultValue() != null || c.getFormula() != null || c.getCheck() != null)))
				throw new UnsupportedOperationException(
						"Foreign SQL expressions require explicit Databricks translation: " + original);
			for (Column column : table.getColumns()) {
				if (column.getDefaultValue() != null)
					column.setDefaultValue(rewriter.expression(column.getDefaultValue()));
				if (column.getFormula() != null)
					column.setFormula(rewriter.expression(column.getFormula()));
				if (column.getCheck() != null)
					column.setCheck(rewriter.expression(column.getCheck()));
			}
			for (CheckConstraint check : table.getConstraints().getCheckConstraints())
				check.setExpression(rewriter.expression(check.getExpression()));
			table.setDialect(target).setName(name(original)).setCatalogName(targetCatalog).setSchemaName(targetSchema);
		}
		for (Function function : result.getFunctions()) {
			if (!"SQL".equalsIgnoreCase(function.getSpecifics().getOrDefault("databricks.language", "SQL")))
				throw new UnsupportedOperationException("Deploy non-SQL routines using reviewed native source");
			rewrite(function, function.getName(), source.getDialect() instanceof Databricks, rewriter);
			for (NamedArgument argument : function.getArguments())
				if (argument.getDefaultValue() != null)
					argument.setDefaultValue(rewriter.expression(argument.getDefaultValue()));
			function.setDialect(target).setName(name(function.getName())).setCatalogName(targetCatalog)
					.setSchemaName(targetSchema);
		}
		result.setCatalogName(targetCatalog).setName(targetSchema);
		for (Reference reference : references) {
			boolean internal = equal(reference.catalog(), source.getCatalogName())
					&& equal(reference.schema(), source.getName());
			Table parent;
			if (internal) {
				parent = result.getTables().get(name(reference.table()));
				if (parent == null)
					throw new IllegalArgumentException("Referenced source table is not included: " + reference.table());
			} else {
				parent = new Table(reference.table()).setDialect(target).setCatalogName(reference.catalog())
						.setSchemaName(reference.schema());
				for (String column : reference.columns())
					parent.getColumns().add(new Column(column));
			}
			List<Column> columns = new ArrayList<>();
			for (String column : reference.columns()) {
				var matches = parent.getColumns().stream().filter(c -> c.getName().equalsIgnoreCase(column)).toList();
				if (matches.size() != 1)
					throw new IllegalArgumentException("Referenced column does not resolve uniquely: " + column);
				columns.add(matches.getFirst());
			}
			reference.key().setRelatedColumns(columns.toArray(Column[]::new));
			reference.key().setRelatedTableSchemaName(parent.getSchemaName());
		}
		rewriter.validateLocations();
		// Compose existing factories so ordinary and prepared paths share validation.
		target.createSqlFactoryRegistry().createSql(result, SqlType.CREATE);
		return result;
	}

	private record Reference(ForeignKeyConstraint key, String catalog, String schema, String table,
			List<String> columns) {
	}

	private static void rewrite(Object object, String owner, boolean nativeDialect, DatabricksDeploymentSql sql) {
		if (object instanceof DefinitionProperty<?> definition && definition.getDefinition() != null
				&& !definition.getDefinition().isEmpty()) {
			if (!nativeDialect)
				throw new UnsupportedOperationException(
						"Foreign complete DDL cannot be deployed as Databricks SQL: " + owner);
			definition.setDefinition(
					sql.definition(String.join(System.lineSeparator(), definition.getDefinition()), owner,
							object instanceof Function ? "FUNCTION"
									: object instanceof View ? "VIEW"
											: object instanceof Mview ? "MATERIALIZED VIEW" : "TABLE"));
		}
		if (object instanceof StatementProperty<?> statement && statement.getStatement() != null
				&& !statement.getStatement().isEmpty()) {
			if (!nativeDialect)
				throw new UnsupportedOperationException(
						"Foreign SQL statements need explicit Databricks translation: " + owner);
			statement.setStatement(sql.expression(String.join(System.lineSeparator(), statement.getStatement())));
		}
	}

	private static List<Table> relations(Schema schema) {
		List<Table> result = new ArrayList<>(schema.getTables());
		result.addAll(schema.getViews());
		result.addAll(schema.getMviews());
		return result;
	}

	private static void unique(Set<String> names, String value) {
		if (!names.add(name(value)))
			throw new IllegalArgumentException("Databricks object names collide after case normalization: " + value);
	}

	private static String name(String value) {
		if (value == null || value.isBlank())
			throw new IllegalArgumentException(
					"Databricks catalog, schema and object names must be explicit and nonblank");
		return value.toLowerCase(Locale.ROOT);
	}

	private static boolean equal(String left, String right) {
		return left == null ? right == null : right != null && left.equalsIgnoreCase(right);
	}
}
