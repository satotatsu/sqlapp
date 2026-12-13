/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.sqlite.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.sqlite.SqliteSpecifics;
import com.sqlapp.data.db.dialect.sqlite.model.SqliteModelCatalog.Ownership;
import com.sqlapp.data.db.dialect.sqlite.model.SqliteModelCatalog.Relation;
import com.sqlapp.data.db.dialect.sqlite.util.SqliteDdl;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.CheckConstraint;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModelSource;
import com.sqlapp.data.schemas.migration.MigrationModelUnitTest;
import com.sqlapp.jdbc.bulk.AbstractMigrationModelExecutor;
import com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings;
import com.sqlapp.jdbc.bulk.MigrationModelOutputColumns;
import com.sqlapp.jdbc.sql.SqlParser;

/**
 * SQLite 3.37+ Transform. The caller owns the transaction, including DDL and
 * lineage. STRICT ANY stages retain native storage classes without coercion.
 */
public final class SqliteMigrationModelExecutor extends AbstractMigrationModelExecutor {
	static final String STATE = "_sqlapp_transform_state";
	private static final String STATE_MARKER = "/*sqlapp-transform-state:1*/";
	private Connection active;
	private Set<MigrationModel> selected = Set.of();
	private SqliteModelCatalog catalog;

	public SqliteMigrationModelExecutor(Dialect dialect) {
		super(dialect);
	}

	@Override
	public String relation(MigrationModel model) {
		return qualified("main", model.name());
	}

	@Override
	public String sourceRelation(MigrationModelSource source) {
		return !source.isFile() && source.schemaName() == null ? qualified("main", source.tableName())
				: super.sourceRelation(source);
	}

	@Override
	public String fixtureRelation(MigrationModelUnitTest.Fixture fixture) {
		return unionFixtureRelation(fixture);
	}

	@Override
	public void validateModels(Connection connection, List<MigrationModel> models) throws SQLException {
		preflight(connection, models);
	}

	private SqliteModelCatalog preflight(Connection connection, List<MigrationModel> models) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT sqlite_version()")) {
			rows.next();
			String[] version = rows.getString(1).split("\\.");
			if (Integer.parseInt(version[0]) < 3
					|| Integer.parseInt(version[0]) == 3 && Integer.parseInt(version[1]) < 37)
				throw new IllegalArgumentException("SQLite Transform requires SQLite 3.37 or later (STRICT ANY)");
		}
		if (connection.isReadOnly() || pragma(connection, "query_only") != 0)
			throw new IllegalArgumentException("SQLite Transform requires a writable connection");
		if (pragma(connection, "ignore_check_constraints") != 0)
			throw new IllegalArgumentException("SQLite Transform requires ignore_check_constraints=OFF");
		var names = new HashSet<String>();
		for (var model : models) {
			if (model.schemaName() != null && !SqliteModelCatalog.key(model.schemaName()).equals("main"))
				throw new IllegalArgumentException(
						"SQLite Transform outputs must use the main database: " + model.name());
			String key = SqliteModelCatalog.key(model.name());
			if (key.equals(STATE) || key.startsWith("sqlite_") || !names.add(key))
				throw new IllegalArgumentException("Reserved or duplicate SQLite Transform output: " + model.name());
			if (model.materialization() == MigrationModel.Materialization.VIEW && !model.parameters().isEmpty())
				throw new IllegalArgumentException("SQLite VIEW models require parameter-free SQL: " + model.name());
			for (var column : model.columns()) {
				String type = nativeType(column.dataType());
				if (column.length() != null && !type.equals("TEXT") && !type.equals("BLOB"))
					throw new IllegalArgumentException(
							"SQLite Transform lengths apply only to text and blobs: " + column.name());
				if (column.scale() != null)
					throw new IllegalArgumentException(
							"SQLite Transform does not support scaled output types: " + column.name());
			}
			for (String keyColumn : model.primaryKey()) {
				var column = model.columns().stream().filter(c -> c.name().equalsIgnoreCase(keyColumn)).findFirst()
						.orElseThrow();
				if (column.dataType() == DataType.DOUBLE)
					throw new IllegalArgumentException(
							"SQLite Transform does not support floating-point primary keys: " + keyColumn);
			}
		}
		var snapshot = SqliteModelCatalog.read(connection);
		var state = snapshot.relations.get(STATE);
		if (state != null) {
			if (!state.type().equals("table") || snapshot.unsafe.contains(STATE)
					|| !canonical(state.definition(), "TABLE", STATE).equals(canonical(stateSql(), "TABLE", STATE)))
				throw new IllegalArgumentException("SQLite Transform state table is unmanaged or structurally changed");
			snapshot.readOwnership(connection);
		}
		for (var model : models)
			validateOwnership(snapshot, model);
		return snapshot;
	}

	private void validateOwnership(SqliteModelCatalog snapshot, MigrationModel model) {
		String key = SqliteModelCatalog.key(model.name());
		var output = snapshot.relations.get(key);
		var owner = snapshot.ownership.get(key);
		if (output == null) {
			if (owner != null)
				throw new IllegalArgumentException("Managed SQLite output was removed or renamed: " + model.name());
			return;
		}
		String kind = model.materialization() == MigrationModel.Materialization.VIEW ? "view" : "table";
		if (owner == null || !output.type().equals(kind) || output.definition() == null
				|| !output.definition().contains(marker(owner.token()))
				|| !output.definition().equals(owner.definition()))
			throw new IllegalArgumentException(
					"Existing SQLite output is unmanaged, renamed or structurally changed: " + model.name());
		if (snapshot.unsafe.contains(key))
			throw new IllegalArgumentException(
					"SQLite Transform outputs cannot have triggers or incoming/outgoing foreign keys: " + model.name());
	}

	@Override
	public void beginRun(Connection connection, List<MigrationModel> models, MigrationModelExecutionSettings settings)
			throws SQLException {
		active = null;
		if (connection.getAutoCommit())
			throw new IllegalArgumentException("SQLite Transform requires a caller-owned transaction");
		if (settings.replacement() == MigrationModelExecutionSettings.Replacement.TRUNCATE
				|| settings.lockTimeout() != null)
			throw new IllegalArgumentException(
					"SQLite Transform supports AUTO/DELETE and the connection's default lock timeout");
		var snapshot = preflight(connection, models);
		if (models.isEmpty()) {
			catalog = snapshot;
			active = connection;
			selected = Set.of();
			return;
		}
		if (!snapshot.relations.containsKey(STATE))
			execute(connection, stateSql(), Map.of());
		// Obtain SQLite's database writer lock before evaluating any model. A stale
		// read snapshot fails to upgrade with SQLITE_BUSY rather than overwriting it.
		execute(connection, "UPDATE main." + identifier(STATE) + " SET output_name=output_name WHERE 0", Map.of());
		catalog = preflight(connection, models);
		active = connection;
		selected = Set.copyOf(models);
	}

	private void requireRun(Connection connection, MigrationModel model) throws SQLException {
		if (active != connection || connection.getAutoCommit() || !selected.contains(model))
			throw new IllegalStateException(
					"Call beginRun inside the owning transaction before building SQLite models");
	}

	@Override
	public IncrementalState incrementalState(Connection connection, MigrationModel model) throws SQLException {
		requireRun(connection, model);
		var owner = catalog.ownership.get(SqliteModelCatalog.key(model.name()));
		return new IncrementalState(owner != null, owner == null ? null : owner.fingerprint());
	}

	@Override
	public void materialize(Connection connection, MigrationModel model, String selectSql) throws SQLException {
		requireRun(connection, model);
		if (model.isIncremental())
			throw new IllegalArgumentException("Use materializeIncremental with lineage for SQLite incremental models");
		if (model.materialization() == MigrationModel.Materialization.VIEW)
			buildView(connection, model, selectSql);
		else
			buildTable(connection, model, selectSql, false, null);
	}

	@Override
	public void materializeIncremental(Connection connection, MigrationModel model, String selectSql,
			boolean incremental, String fingerprint) throws SQLException {
		requireRun(connection, model);
		if (!model.isIncremental())
			throw new IllegalArgumentException("Expected a SQLite incremental model");
		Objects.requireNonNull(fingerprint, "lineage fingerprint");
		var owner = catalog.ownership.get(SqliteModelCatalog.key(model.name()));
		if (incremental && (owner == null || !fingerprint.equals(owner.fingerprint())))
			throw new IllegalArgumentException(
					"SQLite lineage changed or is missing; use fullRefresh: " + model.name());
		buildTable(connection, model, selectSql, incremental, fingerprint);
	}

	private void buildView(Connection connection, MigrationModel model, String selectSql) throws SQLException {
		labels(connection, selectSql, Map.of()); // Compile, without executing user expressions.
		String key = SqliteModelCatalog.key(model.name());
		var old = catalog.ownership.get(key);
		String token = old == null ? UUID.randomUUID().toString() : old.token();
		if (old != null)
			execute(connection, "DROP VIEW " + relation(model), Map.of());
		execute(connection, "CREATE VIEW " + relation(model) + " " + marker(token) + " AS\n" + selectSql, Map.of());
		recordOwnership(connection, model, token, "VIEW", null);
	}

	private void buildTable(Connection connection, MigrationModel model, String selectSql, boolean incremental,
			String fingerprint) throws SQLException {
		var parameters = new java.util.HashMap<>(model.parameters());
		if (model.isIncremental())
			parameters.put(MigrationModel.INCREMENTAL_PARAMETER, incremental);
		var context = new ParametersContext();
		context.putAll(parameters);
		try (var evaluated = SqlParser.getInstance().parse(dialect, selectSql).eval(context)) {
			List<String> labels = labels(connection, evaluated);
			MigrationModelOutputColumns.validate(model, labels, false);
			for (var column : model.columns())
				if (labels.stream().noneMatch(
						label -> SqliteModelCatalog.key(label).equals(SqliteModelCatalog.key(column.name()))))
					throw new IllegalArgumentException(
							"SQLite output label does not match declared column: " + column.name());
			String stageName = "_sqlapp_stage_" + UUID.randomUUID().toString().replace("-", "");
			String stage = qualified("temp", stageName);
			var raw = table(stageName, "temp");
			for (String label : labels)
				raw.getColumns().add(new Column(label).setDataType(DataType.ANY_DATA));
			Throwable failure = null;
			try {
				execute(connection, createSql(raw, null), Map.of());
				try (var statement = connection.prepareStatement("INSERT INTO " + stage + " " + evaluated.getSql())) {
					prepareParameters(evaluated);
					evaluated.setBind(statement);
					statement.execute();
				}
				Table desired = outputTable(model, labels);
				List<String> invalid = new ArrayList<>();
				for (var column : model.columns())
					invalid.add("NOT (" + valid(column.dataType(), column.length(), identifier(column.name())) + ")"
							+ (column.notNull() ? " OR " + identifier(column.name()) + " IS NULL" : ""));
				for (String key : model.primaryKey())
					invalid.add("typeof(" + identifier(key) + ")='real'");
				if (!invalid.isEmpty())
					rejectRows(connection,
							"SELECT 1 FROM " + stage + " WHERE " + String.join(" OR ", invalid) + " LIMIT 1", model);
				if (!model.primaryKey().isEmpty())
					rejectRows(connection, "SELECT 1 FROM " + stage + " GROUP BY " + names(model.primaryKey())
							+ " HAVING COUNT(*)>1 LIMIT 1", model);
				String contract = contract(model, desired);
				var old = catalog.ownership.get(SqliteModelCatalog.key(model.name()));
				if (old != null && !old.contract().equals(contract))
					throw new IllegalArgumentException(
							"SQLite output columns, types or keys changed; fullRefresh does not alter schema: "
									+ model.name());
				String token = old == null ? UUID.randomUUID().toString() : old.token();
				if (old == null)
					execute(connection, createSql(desired, marker(token)), Map.of());
				if (!incremental)
					execute(connection, "DELETE FROM " + relation(model), Map.of());
				String columns = names(desired.getColumns().stream().map(Column::getName).toList());
				String insert = "INSERT INTO " + relation(model) + " (" + columns + ") SELECT " + columns + " FROM "
						+ stage + " WHERE 1";
				if (incremental) {
					var updates = desired.getColumns().stream().map(Column::getName)
							.filter(name -> model.primaryKey().stream()
									.noneMatch(key -> SqliteModelCatalog.key(key).equals(SqliteModelCatalog.key(name))))
							.toList();
					insert += " ON CONFLICT (" + names(model.primaryKey()) + ") DO "
							+ (updates.isEmpty() ? "NOTHING"
									: "UPDATE SET " + updates.stream()
											.map(name -> identifier(name) + "=excluded." + identifier(name))
											.collect(Collectors.joining(",")));
				}
				execute(connection, insert, Map.of());
				recordOwnership(connection, model, token, contract, fingerprint);
			} catch (SQLException | RuntimeException problem) {
				failure = problem;
				throw problem;
			} finally {
				try {
					execute(connection, "DROP TABLE IF EXISTS " + stage, Map.of());
				} catch (SQLException cleanup) {
					if (failure != null)
						failure.addSuppressed(cleanup);
					else
						throw cleanup;
				}
			}
		} catch (java.io.IOException e) {
			throw new SQLException("Could not close evaluated SQLite parameters", e);
		}
	}

	private List<String> labels(Connection connection, String sql, Map<String, Object> parameters) throws SQLException {
		var context = new ParametersContext();
		context.putAll(parameters);
		try (var evaluated = SqlParser.getInstance().parse(dialect, sql).eval(context)) {
			return labels(connection, evaluated);
		} catch (java.io.IOException e) {
			throw new SQLException("Could not close evaluated SQLite parameters", e);
		}
	}

	private List<String> labels(Connection connection, com.sqlapp.jdbc.sql.SqlParameterCollection evaluated)
			throws SQLException {
		var statements = dialect.createSqlSplitter().parse(evaluated.getSql()).stream()
				.filter(part -> part.getTextType() == com.sqlapp.data.db.dialect.util.SqlSplitter.TextType.SQL)
				.toList();
		if (statements.size() != 1
				|| !statements.getFirst().getText().stripLeading().matches("(?is)^(SELECT|WITH|VALUES)\\b.*"))
			throw new IllegalArgumentException("SQLite model query must be one SELECT, WITH or VALUES statement");
		try (var statement = evaluated.createStatement(connection)) {
			// Do not bind here: stream parameters are consumed only by the INSERT.
			var metadata = statement.getMetaData();
			var labels = new ArrayList<String>();
			var unique = new HashSet<String>();
			for (int i = 1; i <= metadata.getColumnCount(); i++) {
				String label = metadata.getColumnLabel(i);
				if (label == null || label.isEmpty() || !dialect.unQuote(label).equals(label)
						|| !unique.add(SqliteModelCatalog.key(label)))
					throw new IllegalArgumentException(
							"SQLite model output labels must be nonempty, unique and not include surrounding identifier quotes; use explicit aliases");
				labels.add(label);
			}
			if (labels.isEmpty())
				throw new IllegalArgumentException("SQLite model query must return columns");
			return labels;
		}
	}

	private Table outputTable(MigrationModel model, List<String> labels) {
		var table = table(model.name(), "main");
		MigrationModelOutputColumns.populate(model, table);
		if (!model.hasDeclaredColumns())
			for (String label : labels)
				table.getColumns().add(new Column(label).setDataType(DataType.ANY_DATA));
		for (var column : table.getColumns()) {
			DataType type = column.getDataType();
			column.setDataType(switch (nativeType(type)) {
			case "INTEGER" -> DataType.BIGINT;
			case "REAL" -> DataType.DOUBLE;
			case "TEXT" -> DataType.VARCHAR;
			case "BLOB" -> DataType.BLOB;
			default -> DataType.ANY_DATA;
			});
			if (model.hasDeclaredColumns())
				table.getConstraints().add(new CheckConstraint("_sqlapp_check_" + table.getConstraints().size(),
						valid(type, column.getLength(), identifier(column.getName()))));
		}
		if (!model.primaryKey().isEmpty())
			table.setPrimaryKey(model.primaryKey().stream()
					.map(name -> table.getColumns().stream()
							.filter(c -> SqliteModelCatalog.key(c.getName()).equals(SqliteModelCatalog.key(name)))
							.findFirst().orElseThrow())
					.toArray(Column[]::new));
		return table;
	}

	private String contract(MigrationModel model, Table table) {
		return "TABLE:"
				+ table.getColumns().stream().sorted(Comparator.comparing(c -> SqliteModelCatalog.key(c.getName())))
						.map(c -> SqliteModelCatalog.key(c.getName()) + ":"
								+ (model.hasDeclaredColumns()
										? model.columns().stream()
												.filter(declared -> declared.name().equals(c.getName())).findFirst()
												.orElseThrow().typeText()
										: "ANY")
								+ ":" + !c.isNotNull())
						.collect(Collectors.joining("|"))
				+ ":" + model.primaryKey().stream().map(SqliteModelCatalog::key).toList();
	}

	private static String nativeType(DataType type) {
		return switch (type) {
		case BOOLEAN, TINYINT, SMALLINT, INT, BIGINT -> "INTEGER";
		case DOUBLE -> "REAL";
		case VARCHAR, NVARCHAR, CLOB, NCLOB -> "TEXT";
		case BLOB, VARBINARY -> "BLOB";
		case ANY_DATA -> "ANY";
		default -> throw new IllegalArgumentException("SQLite Transform cannot faithfully store " + type
				+ "; project to INTEGER, DOUBLE, VARCHAR, BLOB or ANYDATA");
		};
	}

	private String valid(DataType type, Long length, String column) {
		String nativeType = nativeType(type);
		String rule = switch (nativeType) {
		case "INTEGER" -> "typeof(" + column + ")='integer'";
		case "REAL" -> "(typeof(" + column + ")='real' OR (typeof(" + column + ")='integer' AND " + column
				+ " BETWEEN -9007199254740992 AND 9007199254740992))";
		case "TEXT" -> "typeof(" + column + ")='text'";
		case "BLOB" -> "typeof(" + column + ")='blob'";
		default -> "1";
		};
		String range = switch (type) {
		case BOOLEAN -> "0 AND 1";
		case TINYINT -> "-128 AND 127";
		case SMALLINT -> "-32768 AND 32767";
		case INT -> "-2147483648 AND 2147483647";
		default -> null;
		};
		if (range != null)
			rule += " AND " + column + " BETWEEN " + range;
		// SQLite length(TEXT) stops at NUL. Reject bounded text containing NUL
		// instead of accepting an unchecked suffix; ANY/unbounded TEXT preserve it.
		if (length != null && nativeType.equals("TEXT"))
			rule += " AND instr(" + column + ",char(0))=0 AND length(" + column + ")<=" + length;
		if (length != null && nativeType.equals("BLOB"))
			rule += " AND length(" + column + ")<=" + length;
		return "(" + column + " IS NULL OR (" + rule + "))";
	}

	private Table table(String name, String schema) {
		var table = new Table(name).setSchemaName(schema);
		table.getSpecifics().put(SqliteSpecifics.STRICT, "true");
		return table;
	}

	private String createSql(Table table, String marker) {
		com.sqlapp.data.db.sql.SqlFactory<Table> factory = dialect.createSqlFactoryRegistry().getSqlFactory(table,
				SqlType.CREATE);
		factory.getOptions().setCreateIfNotExists(false);
		factory.getOptions().setSetSearchPathToSchema(false);
		factory.getOptions().setDecorateSchemaName(true);
		var operations = factory.createSql(table);
		if (operations.size() != 1)
			throw new IllegalArgumentException("SQLite Transform table must have one CREATE operation");
		String sql = operations.get(0).getSqlText();
		if (marker != null) {
			int start = sql.indexOf('(');
			sql = sql.substring(0, start) + marker + " " + sql.substring(start);
		}
		return sql;
	}

	private String stateSql() {
		var table = table(STATE, "main");
		for (String name : List.of("output_name", "owner_token", "definition", "contract", "fingerprint"))
			table.getColumns()
					.add(new Column(name).setDataType(DataType.VARCHAR).setNullable(name.equals("fingerprint")));
		table.setPrimaryKey(table.getColumns().get("output_name"));
		return createSql(table, STATE_MARKER);
	}

	private String canonical(String definition, String kind, String name) {
		return definition == null ? ""
				: SqliteDdl.withIdentity(definition, kind, null, name).strip().replaceFirst(";\\s*$", "");
	}

	private void recordOwnership(Connection connection, MigrationModel model, String token, String contract,
			String fingerprint) throws SQLException {
		String key = SqliteModelCatalog.key(model.name());
		String definition, type;
		try (var statement = connection
				.prepareStatement("SELECT sql,type FROM main.sqlite_schema WHERE name=? COLLATE NOCASE")) {
			statement.setString(1, model.name());
			try (var rows = statement.executeQuery()) {
				if (!rows.next())
					throw new SQLException("SQLite output disappeared");
				definition = rows.getString(1);
				type = rows.getString(2);
			}
		}
		try (var statement = connection.prepareStatement("INSERT INTO main." + identifier(STATE)
				+ "(output_name,owner_token,definition,contract,fingerprint) VALUES(?,?,?,?,?) ON CONFLICT(output_name) DO UPDATE SET owner_token=excluded.owner_token,definition=excluded.definition,contract=excluded.contract,fingerprint=excluded.fingerprint")) {
			statement.setString(1, key);
			statement.setString(2, token);
			statement.setString(3, definition);
			statement.setString(4, contract);
			statement.setString(5, fingerprint);
			statement.executeUpdate();
		}
		catalog.ownership.put(key, new Ownership(token, definition, contract, fingerprint));
		catalog.relations.put(key, new Relation(model.name(), type, definition));
	}

	private void rejectRows(Connection connection, String query, MigrationModel model) throws SQLException {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(query)) {
			if (rows.next())
				throw new IllegalArgumentException(
						"SQLite model has invalid storage types, out-of-range values, lengths, null or duplicate keys: "
								+ model.name());
		}
	}

	private int pragma(Connection connection, String name) throws SQLException {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery("PRAGMA " + name)) {
			if (!rows.next())
				throw new SQLException("Cannot establish SQLite setting: " + name);
			return rows.getInt(1);
		}
	}

	private String names(List<String> names) {
		return names.stream().map(this::identifier).collect(Collectors.joining(","));
	}

	private String marker(String token) {
		return "/*sqlapp-transform:1:" + token + "*/";
	}
}
