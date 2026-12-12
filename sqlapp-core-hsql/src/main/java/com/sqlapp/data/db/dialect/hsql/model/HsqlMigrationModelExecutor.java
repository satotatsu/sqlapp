/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.hsql.model;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.hsql.model.HsqlModelCatalog.Name;
import com.sqlapp.data.db.dialect.hsql.model.HsqlModelCatalog.Output;
import com.sqlapp.data.db.dialect.hsql.util.HsqlSqlBuilder;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.jdbc.bulk.AbstractMigrationModelExecutor;
import com.sqlapp.jdbc.bulk.MigrationModelOutputColumns;

/**
 * HSQLDB 2.7+ models. Existing tables retain identity and schema. Rows and
 * lineage are published in one model-owned DML transaction. DDL is not
 * transactional; the Runner uses auto-commit and cannot roll back a whole run.
 * Callers must exclusively coordinate output writers and schema changes.
 */
public final class HsqlMigrationModelExecutor extends AbstractMigrationModelExecutor {
	static final String STATE = "_sqlapp_transform_state";
	private static final String OWNER = "owner_id", FINGERPRINT = "fingerprint";
	private static final Set<DataType> TYPES = EnumSet.of(DataType.TINYINT, DataType.SMALLINT, DataType.INT,
			DataType.BIGINT, DataType.DECIMAL, DataType.NUMERIC, DataType.REAL, DataType.DOUBLE, DataType.BOOLEAN,
			DataType.CHAR, DataType.VARCHAR, DataType.NCHAR, DataType.NVARCHAR, DataType.BINARY, DataType.VARBINARY,
			DataType.DATE, DataType.TIME, DataType.TIMESTAMP, DataType.TIME_WITH_TIMEZONE,
			DataType.TIMESTAMP_WITH_TIMEZONE);
	private Connection validatedConnection;
	private String validatedCatalog, validatedSchema;
	private final Set<MigrationModel> validatedModels = new HashSet<>();
	private Map<Name, Output> outputs = new LinkedHashMap<>();
	private final Map<String, String> fingerprints = new HashMap<>();

	public HsqlMigrationModelExecutor(Dialect dialect) {
		super(dialect);
	}

	@Override
	public boolean supportsTransactions() {
		return false;
	}

	@Override
	public String describeFailure(SQLException failure) {
		return failure instanceof HsqlModelPublicationException ? failure.getMessage() : super.describeFailure(failure);
	}

	@Override
	public String relation(MigrationModel model) {
		return qualified(model.schemaName() == null ? validatedSchema : model.schemaName(), model.name());
	}

	@Override
	public void validateModels(Connection connection, List<MigrationModel> models) throws SQLException {
		validatedConnection = null;
		validatedModels.clear();
		fingerprints.clear();
		outputs.clear();
		if (!connection.getAutoCommit())
			throw new IllegalArgumentException(
					"HSQLDB model execution requires auto-commit; DDL cannot be rolled back");
		for (var model : models) {
			if (STATE.equals(dialect.unQuote(model.name())))
				throw new IllegalArgumentException("Reserved HSQLDB Transform relation: " + STATE);
			if (model.materialization() == MigrationModel.Materialization.VIEW && !model.parameters().isEmpty())
				throw new IllegalArgumentException(
						"HSQLDB VIEW models currently require parameter-free SQL: " + model.name());
			for (var column : model.columns()) {
				if (!TYPES.contains(column.dataType()))
					throw new IllegalArgumentException("Unsupported HSQLDB model type: " + column.typeText());
				if (column.dataType().isBinary() && column.length() == null)
					throw new IllegalArgumentException(
							"HSQLDB binary model columns require an explicit length: " + column.name());
				type(new Column(column.name()).setDataType(column.dataType()).setLength(column.length())
						.setScale(column.scale()));
				if ((column.dataType() == DataType.REAL || column.dataType() == DataType.DOUBLE)
						&& model.primaryKey().stream().anyMatch(key -> key.equalsIgnoreCase(column.name())))
					throw new IllegalArgumentException(
							"HSQLDB model primary keys require non-floating types: " + column.name());
			}
		}
		if (models.isEmpty())
			return;
		validateSettings(connection);
		List<Name> names = new ArrayList<>();
		for (var model : models) {
			names.add(name(connection, model));
			if (model.materialization() != MigrationModel.Materialization.VIEW)
				names.add(new Name(schema(connection, model), STATE));
		}
		names = names.stream().distinct().toList();
		outputs = HsqlModelCatalog.read(connection, names);
		for (var model : models) {
			Output output = outputs.get(name(connection, model));
			if (output == null)
				continue;
			boolean view = model.materialization() == MigrationModel.Materialization.VIEW;
			if (view ? !"VIEW".equals(output.type) || !viewMarker(connection, model).equals(output.remarks)
					: !"BASE TABLE".equals(output.type) || !ownedTable(connection, model, output.remarks))
				throw new IllegalArgumentException(
						"Existing HSQLDB output is not a matching managed " + (view ? "VIEW: " : "TABLE: ")
								+ model.name() + ". Preserve or move it aside before building this model.");
			if (!view && output.unsafe)
				throw new IllegalArgumentException(
						"HSQLDB output has unsupported constraints, indexes, defaults, identities, domains, triggers or referencing FKs: "
								+ model.name());
		}
		List<String> stateQueries = new ArrayList<>();
		for (var state : names.stream().filter(n -> n.table().equals(STATE)).toList()) {
			Output existing = outputs.get(state);
			if (existing == null)
				continue;
			validateState(connection, state, existing);
			stateQueries.add("SELECT " + identifier(OWNER) + "," + identifier(FINGERPRINT) + " FROM "
					+ qualified(state.schema(), STATE));
		}
		if (!stateQueries.isEmpty())
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery(String.join(" UNION ALL ", stateQueries))) {
				while (rows.next())
					fingerprints.put(rows.getString(1), rows.getString(2));
			}
		validatedConnection = connection;
		validatedCatalog = connection.getCatalog();
		validatedSchema = connection.getSchema();
		validatedModels.addAll(models);
	}

	@Override
	public void beginRun(Connection connection, List<MigrationModel> models,
			com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings settings) throws SQLException {
		if (settings.replacement() == com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings.Replacement.TRUNCATE
				|| settings.lockTimeout() != null)
			throw new IllegalArgumentException(
					"HSQLDB Transform supports AUTO/DELETE replacement and the native default lock wait only");
		if (!connection.getAutoCommit())
			throw new IllegalArgumentException("HSQLDB Transform requires auto-commit; DDL is not transactional");
	}

	@Override
	public String fixtureRelation(com.sqlapp.data.schemas.migration.MigrationModelUnitTest.Fixture fixture) {
		if (fixture.sql() != null || !fixture.rows().isEmpty())
			return super.fixtureRelation(fixture);
		return "(SELECT "
				+ fixture.columns().stream().map(name -> "NULL AS " + identifier(name)).collect(Collectors.joining(","))
				+ " FROM (VALUES(0)) WHERE 1=0)";
	}

	private void validateSettings(Connection connection) throws SQLException {
		var metadata = connection.getMetaData();
		if (metadata.getDatabaseMajorVersion() < 2
				|| (metadata.getDatabaseMajorVersion() == 2 && metadata.getDatabaseMinorVersion() < 7))
			throw new IllegalArgumentException(
					"HSQLDB Transform requires HSQLDB 2.7 or later; older dialect metadata and SQL support remains available");
		if (connection.isReadOnly())
			throw new IllegalArgumentException("HSQLDB Transform requires a writable connection");
		Map<String, String> settings = new HashMap<>();
		try (var sql = connection.createStatement();
				var rows = sql.executeQuery(
						"SELECT PROPERTY_NAME,PROPERTY_VALUE FROM INFORMATION_SCHEMA.SYSTEM_PROPERTIES WHERE PROPERTY_NAME IN('sql.default_collation','sql.ignore_case')")) {
			while (rows.next())
				settings.put(rows.getString(1), rows.getString(2));
		}
		if (!"SQL_TEXT".equals(settings.get("sql.default_collation"))
				|| !"false".equals(settings.get("sql.ignore_case")))
			throw new IllegalArgumentException(
					"HSQLDB Transform requires sql.default_collation=SQL_TEXT and sql.ignore_case=false for lossless value checks");
	}

	private String mergeSql(MigrationModel model, String target, String stage, String columns) {
		var keys = model.primaryKey().stream().map(key -> model.columns().stream()
				.filter(c -> c.name().equalsIgnoreCase(key)).findFirst().orElseThrow().name()).toList();
		String match = keys.stream().map(key -> "t." + identifier(key) + "=s." + identifier(key))
				.collect(Collectors.joining(" AND "));
		String update = model.columns().stream().filter(c -> !keys.contains(c.name()))
				.map(c -> "t." + identifier(c.name()) + "=s." + identifier(c.name())).collect(Collectors.joining(","));
		String values = model.columns().stream().map(c -> "s." + identifier(c.name())).collect(Collectors.joining(","));
		return "MERGE INTO " + target + " t USING " + stage + " s ON (" + match + ") "
				+ (update.isEmpty() ? "" : "WHEN MATCHED THEN UPDATE SET " + update + " ")
				+ "WHEN NOT MATCHED THEN INSERT (" + columns + ") VALUES (" + values + ")";
	}

	private void ensureValidated(Connection connection, MigrationModel model) throws SQLException {
		if (!connection.getAutoCommit() || validatedConnection != connection || !validatedModels.contains(model)
				|| !Objects.equals(validatedCatalog, connection.getCatalog())
				|| !Objects.equals(validatedSchema, connection.getSchema()))
			validateModels(connection, List.of(model));
	}

	@Override
	public IncrementalState incrementalState(Connection connection, MigrationModel model) throws SQLException {
		ensureValidated(connection, model);
		Output output = outputs.get(name(connection, model));
		return output == null ? new IncrementalState(false, null)
				: new IncrementalState(true, fingerprints.get(output.remarks));
	}

	@Override
	public void materialize(Connection connection, MigrationModel model, String selectSql) throws SQLException {
		if (model.isIncremental())
			throw new IllegalArgumentException(
					"Use materializeIncremental with a lineage fingerprint: " + model.name());
		ensureValidated(connection, model);
		if (model.materialization() == MigrationModel.Materialization.VIEW) {
			validatedModels.remove(model);
			// ALTER VIEW preserves the existing view and its dependents.
			execute(connection, (outputs.get(name(connection, model)) == null ? "CREATE VIEW " : "ALTER VIEW ")
					+ target(connection, model) + " AS\n" + selectSql, Map.of());
			execute(connection,
					"COMMENT ON VIEW " + target(connection, model) + " IS '" + viewMarker(connection, model) + "'",
					Map.of());
		} else
			buildTable(connection, model, selectSql, false, null);
	}

	@Override
	public void materializeIncremental(Connection connection, MigrationModel model, String selectSql,
			boolean incremental, String fingerprint) throws SQLException {
		if (!model.isIncremental())
			throw new IllegalArgumentException("Incremental materialization requires an INCREMENTAL model");
		if (fingerprint == null || fingerprint.isBlank() || fingerprint.length() > 256)
			throw new IllegalArgumentException("HSQLDB lineage fingerprint must contain 1 to 256 characters");
		ensureValidated(connection, model);
		if (incremental && !fingerprint.equals(incrementalState(connection, model).fingerprint()))
			throw new IllegalArgumentException(
					"HSQLDB incremental lineage is missing or changed; review and use fullRefresh: " + model.name());
		buildTable(connection, model, selectSql, incremental, fingerprint);
	}

	private void buildTable(Connection connection, MigrationModel model, String selectSql, boolean incremental,
			String fingerprint) throws SQLException {
		validatedModels.remove(model);
		List<String> stages = new ArrayList<>();
		Throwable failure = null;
		boolean published = false;
		try {
			String rawName = stageName(), raw = qualified("SESSION", rawName);
			Map<String, Object> parameters = new HashMap<>(model.parameters());
			if (model.isIncremental())
				parameters.put(MigrationModel.INCREMENTAL_PARAMETER, incremental);
			stages.add(raw);
			Table source = declareStage(connection, rawName, selectSql, parameters);
			execute(connection, "INSERT INTO " + raw + "\n" + selectSql, parameters);
			MigrationModelOutputColumns.validate(model, source.getColumns().stream().map(Column::getName).toList(),
					false);
			Table desired = new Table(dialect.unQuote(model.name())).setSchemaName(schema(connection, model));
			desired.setDialect(dialect);
			if (model.hasDeclaredColumns())
				MigrationModelOutputColumns.populate(model, desired);
			else
				for (var column : source.getColumns())
					desired.getColumns().add(column.clone());
			for (var column : desired.getColumns())
				if (!TYPES.contains(column.getDataType()))
					throw new IllegalArgumentException(
							"Unsupported inferred HSQLDB model type: " + column.getDataType());
			if (!model.primaryKey().isEmpty())
				desired.setPrimaryKey(model
						.primaryKey().stream().map(key -> desired.getColumns().stream()
								.filter(c -> c.getName().equalsIgnoreCase(key)).findFirst().orElseThrow())
						.toArray(Column[]::new));
			String typedName = stageName(), typed = qualified("SESSION", typedName);
			Table typedTable = desired.clone().setName(typedName).setSchemaName("SESSION");
			if (typedTable.getConstraints().getPrimaryKeyConstraint() != null)
				typedTable.getConstraints().getPrimaryKeyConstraint().setName("PK_" + typedName);
			createTable(connection, typedTable, true);
			stages.add(typed);
			Table conversionSource = source.clone();
			for (var column : conversionSource.getColumns()) {
				if (column.getDataType() == DataType.VARCHAR || column.getDataType() == DataType.NVARCHAR
						|| column.getDataType() == DataType.VARBINARY)
					column.setLength((long) Integer.MAX_VALUE);
			}
			validateConversions(connection, model, conversionSource, desired, raw);
			String columns = desired.getColumns().stream().map(c -> identifier(c.getName()))
					.collect(Collectors.joining(","));
			List<String> values = new ArrayList<>();
			for (var column : desired.getColumns()) {
				Column original = find(source, column.getName());
				values.add("CAST(" + identifier(original.getName()) + " AS " + type(column) + ")");
			}
			execute(connection,
					"INSERT INTO " + typed + " (" + columns + ") SELECT " + String.join(",", values) + " FROM " + raw,
					Map.of());
			Output existing = outputs.get(name(connection, model));
			if (existing != null && (!Set.copyOf(existing.columns)
					.equals(Set.copyOf(HsqlModelCatalog.stageColumns(connection, typed)))
					|| !existing.primaryKey
							.equals(desired.getConstraints().getPrimaryKeyConstraint() == null ? List.of()
									: desired.getConstraints().getPrimaryKeyConstraint().getColumns().stream()
											.map(c -> c.getName()).toList())))
				throw new IllegalArgumentException(
						"Existing HSQLDB columns or primary key changed; fullRefresh does not alter schema. Preserve or move the output aside: "
								+ model.name());
			if (fingerprint != null)
				ensureStateTable(connection, schema(connection, model));
			String owner = existing == null ? tablePrefix(connection, model) + UUID.randomUUID() : existing.remarks;
			if (existing == null)
				createTable(connection, desired.setRemarks(owner), false);
			publish(connection, model, typed, columns, owner, incremental, fingerprint);
			published = true;
		} catch (SQLException | RuntimeException e) {
			failure = e;
			throw e;
		} finally {
			// DROP is DDL and could commit pending writes: never clean up while
			// rollback is unconfirmed. Closing the session removes local temp tables.
			boolean safeToDrop = false;
			try {
				safeToDrop = connection.getAutoCommit();
			} catch (SQLException inspection) {
				if (failure != null)
					failure.addSuppressed(inspection);
				else
					failure = new HsqlModelPublicationException(
							HsqlModelPublicationException.Outcome.PUBLISHED_CLEANUP_FAILED, model.name(), inspection);
			}
			if (safeToDrop)
				for (int i = stages.size() - 1; i >= 0; i--) {
					try {
						execute(connection, "DROP TABLE IF EXISTS " + stages.get(i), Map.of());
					} catch (SQLException cleanup) {
						if (failure != null)
							failure.addSuppressed(cleanup);
						else
							failure = published
									? new HsqlModelPublicationException(
											HsqlModelPublicationException.Outcome.PUBLISHED_CLEANUP_FAILED,
											model.name(), cleanup)
									: cleanup;
					}
				}
			if (published && failure instanceof SQLException sql)
				throw sql;
		}
	}

	private void publish(Connection connection, MigrationModel model, String stage, String columns, String owner,
			boolean incremental, String fingerprint) throws SQLException {
		String relation = target(connection, model);
		com.sqlapp.jdbc.bulk.MigrationModelTransactions.publish(connection, () -> {
			if (incremental) {
				execute(connection, mergeSql(model, relation, stage, columns), Map.of());
			} else {
				execute(connection, "DELETE FROM " + relation, Map.of());
				execute(connection,
						"INSERT INTO " + relation + " (" + columns + ") SELECT " + columns + " FROM " + stage,
						Map.of());
			}
			Name state = new Name(schema(connection, model), STATE);
			if (outputs.containsKey(state)) {
				try (var statement = connection.prepareStatement(
						"DELETE FROM " + qualified(state.schema(), STATE) + " WHERE " + identifier(OWNER) + "=?")) {
					statement.setString(1, owner);
					statement.executeUpdate();
				}
				if (fingerprint != null)
					try (var statement = connection.prepareStatement("INSERT INTO " + qualified(state.schema(), STATE)
							+ " (" + identifier(OWNER) + "," + identifier(FINGERPRINT) + ") VALUES (?,?)")) {
						statement.setString(1, owner);
						statement.setString(2, fingerprint);
						statement.executeUpdate();
					}
			}
		}, (outcome, cause) -> new HsqlModelPublicationException(
				HsqlModelPublicationException.Outcome.valueOf(outcome.name()), relation, cause));
		if (fingerprint == null)
			fingerprints.remove(owner);
		else
			fingerprints.put(owner, fingerprint);
	}

	private Table declareStage(Connection connection, String name, String query, Map<String, Object> parameters)
			throws SQLException {
		var context = new com.sqlapp.data.parameter.ParametersContext();
		context.putAll(parameters);
		try (var evaluated = com.sqlapp.jdbc.sql.SqlParser.getInstance().parse(dialect, query).eval(context)) {
			try (var statement = evaluated.createStatement(connection)) {
				// Metadata is independent of bound values; do not consume stream parameters
				// here.
				var table = com.sqlapp.jdbc.bulk.MigrationModelStages.describe(dialect, statement.getMetaData());
				table.setName(name).setSchemaName("SESSION");
				for (var column : table.getColumns()) {
					column.setNullable(true).setIdentity(false).setDefaultValue(null);
					if (column.getDataType() == DataType.NULL)
						column.setDataType(DataType.VARCHAR).setLength(1L);
				}
				Table rawTable = table.clone();
				for (var column : rawTable.getColumns()) {
					// JDBC reports VARCHAR(32768) for an uncast parameter even when its
					// actual value is longer. Keep raw values intact before contract checks.
					if (column.getDataType().isCharacter())
						column.setDataType(DataType.VARCHAR).setDataTypeName(null).setLength((long) Integer.MAX_VALUE);
					else if (column.getDataType().isBinary())
						column.setDataType(DataType.VARBINARY).setDataTypeName(null)
								.setLength((long) Integer.MAX_VALUE);
				}
				createTable(connection, rawTable, true);
				return table;
			}
		} catch (java.io.IOException failure) {
			throw new SQLException("Could not close model parameters", failure);
		}
	}

	private static Column find(Table table, String name) {
		return com.sqlapp.jdbc.bulk.MigrationModelStages.find(table, name);
	}

	private void validateConversions(Connection connection, MigrationModel model, Table source, Table desired,
			String stage) throws SQLException {
		com.sqlapp.jdbc.bulk.MigrationModelStages.validateConversions(connection, model, source, desired, stage, TYPES,
				this::type, this::identifier,
				(back, name) -> "CAST(" + back + " AS VARCHAR(2147483647)) IS DISTINCT FROM CAST(" + name
						+ " AS VARCHAR(2147483647)) OR CHAR_LENGTH(" + back + ") IS DISTINCT FROM CHAR_LENGTH(" + name
						+ ")");
	}

	private String type(Column column) {
		String sql = new HsqlSqlBuilder(dialect)
				.typeDefinition(column.getDataType(), column.getDataTypeName(), column.getLength(), column.getScale())
				.toString().trim();
		if (sql.isBlank() || sql.contains("$"))
			throw new IllegalArgumentException("HSQLDB model type requires explicit precision: " + column.getName());
		return sql;
	}

	private void createTable(Connection connection, Table table, boolean temporary) throws SQLException {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setCreateIfNotExists(false);
		registry.getOptions().setSetSearchPathToSchema(false);
		registry.getOptions().setDecorateSchemaName(true);
		for (var operation : registry.createSqlRequired(table, SqlType.CREATE)) {
			String sql = operation.getSqlText();
			if (temporary) {
				// Session declarations keep definitions local and preserve staged rows across
				// bootstrap DDL commits.
				if (!sql.startsWith("CREATE TABLE "))
					throw new IllegalArgumentException("Unexpected HSQLDB temporary table DDL");
				sql = "DECLARE LOCAL TEMPORARY TABLE " + sql.substring("CREATE TABLE ".length())
						+ " ON COMMIT PRESERVE ROWS";
			}
			execute(connection, sql, Map.of());
		}
		if (!temporary && table.getRemarks() != null && !table.getRemarks().isEmpty())
			execute(connection, "COMMENT ON TABLE " + qualified(table.getSchemaName(), table.getName()) + " IS '"
					+ table.getRemarks().replace("'", "''") + "'", Map.of());
	}

	private Table stateTable(String schema) {
		Table table = new Table(STATE).setSchemaName(schema);
		table.setDialect(dialect);
		table.getColumns().add(new Column(OWNER).setDataType(DataType.VARCHAR).setLength(2048L).setNullable(false));
		table.getColumns()
				.add(new Column(FINGERPRINT).setDataType(DataType.VARCHAR).setLength(256L).setNullable(false));
		table.setPrimaryKey(table.getColumns().get(OWNER));
		return table;
	}

	private void ensureStateTable(Connection connection, String schema) throws SQLException {
		Name state = new Name(schema, STATE);
		if (outputs.containsKey(state))
			return;
		String marker = stateMarker(connection, state);
		createTable(connection, stateTable(schema).setRemarks(marker), false);
		outputs.put(state, new Output("BASE TABLE", marker));
	}

	private void validateState(Connection connection, Name state, Output output) throws SQLException {
		if (!"BASE TABLE".equals(output.type) || !stateMarker(connection, state).equals(output.remarks) || output.unsafe
				|| !output.primaryKey.equals(List.of(OWNER)) || output.columns.size() != 2
				|| !stateColumn(output.columns.get(0), OWNER, 2048L)
				|| !stateColumn(output.columns.get(1), FINGERPRINT, 256L))
			throw new IllegalArgumentException(
					"HSQLDB Transform lineage table is unmanaged or changed: " + qualified(state.schema(), STATE));
	}

	private boolean stateColumn(HsqlModelCatalog.ColumnInfo column, String name, long length) {
		return column.name().equals(name) && column.type().equals("CHARACTER VARYING")
				&& Objects.equals(column.length(), length) && !column.nullable();
	}

	private boolean ownedTable(Connection connection, MigrationModel model, String marker) throws SQLException {
		String prefix = tablePrefix(connection, model);
		if (marker == null || !marker.startsWith(prefix))
			return false;
		try {
			return UUID.fromString(marker.substring(prefix.length())).toString()
					.equals(marker.substring(prefix.length()));
		} catch (IllegalArgumentException invalid) {
			return false;
		}
	}

	private String tablePrefix(Connection connection, MigrationModel model) throws SQLException {
		return "sqlapp-hsql-table:1:" + identity(connection, name(connection, model)) + ":";
	}

	private String viewMarker(Connection connection, MigrationModel model) throws SQLException {
		return "sqlapp-hsql-view:1:" + identity(connection, name(connection, model));
	}

	private String stateMarker(Connection connection, Name state) throws SQLException {
		return "sqlapp-hsql-state:1:" + identity(connection, state);
	}

	private String identity(Connection connection, Name name) throws SQLException {
		return Base64.getUrlEncoder().withoutPadding()
				.encodeToString((connection.getCatalog() + "\u0000" + name.schema() + "\u0000" + name.table())
						.getBytes(StandardCharsets.UTF_8));
	}

	private static String stageName() {
		return "_sqlapp_model_" + UUID.randomUUID().toString().replace("-", "");
	}

	private String schema(Connection connection, MigrationModel model) throws SQLException {
		return model.schemaName() == null ? connection.getSchema() : dialect.unQuote(model.schemaName());
	}

	private Name name(Connection connection, MigrationModel model) throws SQLException {
		return new Name(schema(connection, model), dialect.unQuote(model.name()));
	}

	private String target(Connection connection, MigrationModel model) throws SQLException {
		return qualified(schema(connection, model), model.name());
	}
}
