/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.h2.model;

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
import com.sqlapp.data.db.dialect.h2.model.H2ModelCatalog.Name;
import com.sqlapp.data.db.dialect.h2.model.H2ModelCatalog.Output;
import com.sqlapp.data.db.dialect.h2.util.H2SqlBuilder;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.jdbc.bulk.AbstractMigrationModelExecutor;
import com.sqlapp.jdbc.bulk.MigrationModelOutputColumns;

/**
 * H2 2.x models. Existing tables retain identity and schema. Rows and lineage
 * are published in one model-owned DML transaction. DDL is not transactional;
 * the Runner uses auto-commit and cannot roll back a whole run. Callers must
 * exclusively coordinate output writers and schema changes.
 */
public final class H2MigrationModelExecutor extends AbstractMigrationModelExecutor {
	static final String STATE = "_sqlapp_transform_state";
	private static final String OWNER = "owner_id", FINGERPRINT = "fingerprint";
	private static final Set<DataType> TYPES = EnumSet.of(DataType.TINYINT, DataType.SMALLINT, DataType.INT,
			DataType.BIGINT, DataType.DECIMAL, DataType.NUMERIC, DataType.REAL, DataType.DOUBLE, DataType.BOOLEAN,
			DataType.CHAR, DataType.VARCHAR, DataType.NCHAR, DataType.NVARCHAR, DataType.BINARY, DataType.VARBINARY,
			DataType.DATE, DataType.TIME, DataType.TIMESTAMP, DataType.TIME_WITH_TIMEZONE, DataType.TIMESTAMP_WITH_TIMEZONE);
	private Connection validatedConnection;
	private String validatedCatalog, validatedSchema;
	private final Set<MigrationModel> validatedModels = new HashSet<>();
	private Map<Name, Output> outputs = new LinkedHashMap<>();
	private final Map<String, String> fingerprints = new HashMap<>();

	public H2MigrationModelExecutor(Dialect dialect) { super(dialect); }
	@Override
	public boolean supportsTransactions() { return false; }
	@Override
	public String describeFailure(SQLException failure) {
		return failure instanceof H2ModelPublicationException ? failure.getMessage() : super.describeFailure(failure);
	}
	@Override
	public String relation(MigrationModel model) {
		return qualified(model.schemaName() == null ? validatedSchema : model.schemaName(), model.name());
	}

	@Override
	public void validateModels(Connection connection, List<MigrationModel> models) throws SQLException {
		validatedConnection = null;
		validatedModels.clear(); fingerprints.clear(); outputs.clear();
		if (!connection.getAutoCommit()) throw new IllegalArgumentException("H2 model execution requires auto-commit; DDL cannot be rolled back");
		for (var model : models) {
			if (STATE.equals(model.name())) throw new IllegalArgumentException("Reserved H2 Transform relation: " + STATE);
			if (model.materialization() == MigrationModel.Materialization.VIEW && !model.parameters().isEmpty())
				throw new IllegalArgumentException("H2 VIEW models currently require parameter-free SQL: " + model.name());
			for (var column : model.columns()) {
				if (!TYPES.contains(column.dataType())) throw new IllegalArgumentException("Unsupported H2 model type: " + column.typeText());
				if (column.dataType().isBinary() && column.length() == null)
					throw new IllegalArgumentException("H2 binary model columns require an explicit length: " + column.name());
				type(new Column(column.name()).setDataType(column.dataType()).setLength(column.length()).setScale(column.scale()));
				if ((column.dataType() == DataType.REAL || column.dataType() == DataType.DOUBLE)
						&& model.primaryKey().stream().anyMatch(key -> key.equalsIgnoreCase(column.name())))
					throw new IllegalArgumentException("H2 model primary keys require non-floating types: " + column.name());
			}
		}
		if (models.isEmpty()) return;
		try (var statement = connection.createStatement(); var settings = statement.executeQuery(
				"SELECT SETTING_NAME, SETTING_VALUE FROM INFORMATION_SCHEMA.SETTINGS WHERE SETTING_NAME IN ('CASE_INSENSITIVE_IDENTIFIERS','IGNORECASE')")) {
			boolean identifiersKnown = false;
			while (settings.next()) {
				identifiersKnown |= "CASE_INSENSITIVE_IDENTIFIERS".equals(settings.getString(1));
				String value = settings.getString(2);
				if (!"false".equalsIgnoreCase(value) && !"0".equals(value))
					throw new IllegalArgumentException("H2 Transform requires CASE_INSENSITIVE_IDENTIFIERS=false and IGNORECASE=false");
			}
			// H2 omits IGNORECASE from SETTINGS until explicitly configured (default false).
			if (!identifiersKnown) throw new IllegalArgumentException("H2 Transform cannot establish identifier settings");
		}
		List<Name> names = new ArrayList<>();
		for (var model : models) {
			names.add(name(connection, model));
			if (model.materialization() != MigrationModel.Materialization.VIEW) names.add(new Name(schema(connection, model), STATE));
		}
		names = names.stream().distinct().toList();
		outputs = H2ModelCatalog.read(connection, names);
		for (var model : models) {
			Output output = outputs.get(name(connection, model));
			if (output == null) continue;
			boolean view = model.materialization() == MigrationModel.Materialization.VIEW;
			if (view ? !"VIEW".equals(output.type) || !viewMarker(connection, model).equals(output.remarks)
					: !"BASE TABLE".equals(output.type) || !ownedTable(connection, model, output.remarks))
				throw new IllegalArgumentException("Existing H2 output is not a matching managed " + (view ? "VIEW: " : "TABLE: ")
						+ model.name() + ". Preserve or move it aside before building this model.");
			if (!view && output.unsafe) throw new IllegalArgumentException("H2 output has unsupported constraints, indexes, defaults, identities, domains, triggers or referencing FKs: " + model.name());
		}
		List<String> stateQueries = new ArrayList<>();
		for (var state : names.stream().filter(n -> n.table().equals(STATE)).toList()) {
			Output existing = outputs.get(state);
			if (existing == null) continue;
			validateState(connection, state, existing);
			stateQueries.add("SELECT " + identifier(OWNER) + "," + identifier(FINGERPRINT) + " FROM " + qualified(state.schema(), STATE));
		}
		if (!stateQueries.isEmpty()) try (var statement = connection.createStatement(); var rows = statement.executeQuery(String.join(" UNION ALL ", stateQueries))) {
			while (rows.next()) fingerprints.put(rows.getString(1), rows.getString(2));
		}
		validatedConnection = connection; validatedCatalog = connection.getCatalog(); validatedSchema = connection.getSchema();
		validatedModels.addAll(models);
	}

	private void ensureValidated(Connection connection, MigrationModel model) throws SQLException {
		if (!connection.getAutoCommit() || validatedConnection != connection || !validatedModels.contains(model)
				|| !Objects.equals(validatedCatalog, connection.getCatalog()) || !Objects.equals(validatedSchema, connection.getSchema()))
			validateModels(connection, List.of(model));
	}
	@Override
	public IncrementalState incrementalState(Connection connection, MigrationModel model) throws SQLException {
		ensureValidated(connection, model);
		Output output = outputs.get(name(connection, model));
		return output == null ? new IncrementalState(false, null) : new IncrementalState(true, fingerprints.get(output.remarks));
	}
	@Override
	public void materialize(Connection connection, MigrationModel model, String selectSql) throws SQLException {
		if (model.isIncremental()) throw new IllegalArgumentException("Use materializeIncremental with a lineage fingerprint: " + model.name());
		ensureValidated(connection, model);
		if (model.materialization() == MigrationModel.Materialization.VIEW) {
			validatedModels.remove(model);
			// H2CreateViewFactory has no OR REPLACE option; keep vendor SQL here.
			execute(connection, "CREATE OR REPLACE VIEW " + target(connection, model) + " AS\n" + selectSql, Map.of());
			execute(connection, "COMMENT ON TABLE " + target(connection, model) + " IS '" + viewMarker(connection, model) + "'", Map.of());
		} else buildTable(connection, model, selectSql, false, null);
	}
	@Override
	public void materializeIncremental(Connection connection, MigrationModel model, String selectSql, boolean incremental, String fingerprint) throws SQLException {
		if (!model.isIncremental()) throw new IllegalArgumentException("Incremental materialization requires an INCREMENTAL model");
		if (fingerprint == null || fingerprint.isBlank() || fingerprint.length() > 256) throw new IllegalArgumentException("H2 lineage fingerprint must contain 1 to 256 characters");
		ensureValidated(connection, model);
		if (incremental && !fingerprint.equals(incrementalState(connection, model).fingerprint()))
			throw new IllegalArgumentException("H2 incremental lineage is missing or changed; review and use fullRefresh: " + model.name());
		buildTable(connection, model, selectSql, incremental, fingerprint);
	}

	private void buildTable(Connection connection, MigrationModel model, String selectSql, boolean incremental, String fingerprint) throws SQLException {
		validatedModels.remove(model);
		List<String> stages = new ArrayList<>();
		Throwable failure = null;
		boolean published = false;
		try {
			String rawName = stageName(), raw = qualified(connection.getSchema(), rawName);
			Map<String, Object> parameters = new HashMap<>(model.parameters());
			if (model.isIncremental()) parameters.put(MigrationModel.INCREMENTAL_PARAMETER, incremental);
			execute(connection, "CREATE LOCAL TEMPORARY TABLE " + raw + " AS\n" + selectSql, parameters);
			stages.add(raw);
			Table source = readStage(connection, raw);
			MigrationModelOutputColumns.validate(model, source.getColumns().stream().map(Column::getName).toList(), false);
			Table desired = new Table(model.name()).setSchemaName(schema(connection, model));
			desired.setDialect(dialect);
			if (model.hasDeclaredColumns()) MigrationModelOutputColumns.populate(model, desired);
			else for (var column : source.getColumns()) desired.getColumns().add(column.clone());
			for (var column : desired.getColumns()) if (!TYPES.contains(column.getDataType()))
				throw new IllegalArgumentException("Unsupported inferred H2 model type: " + column.getDataType());
			if (!model.primaryKey().isEmpty()) desired.setPrimaryKey(model.primaryKey().stream()
					.map(key -> desired.getColumns().stream().filter(c -> c.getName().equalsIgnoreCase(key)).findFirst().orElseThrow()).toArray(Column[]::new));
			String typedName = stageName(), typed = qualified(connection.getSchema(), typedName);
			Table typedTable = desired.clone().setName(typedName).setSchemaName(connection.getSchema());
			if (typedTable.getConstraints().getPrimaryKeyConstraint() != null) typedTable.getConstraints().getPrimaryKeyConstraint().setName("PK_" + typedName);
			createTable(connection, typedTable, true);
			stages.add(typed);
			if (model.hasDeclaredColumns()) validateConversions(connection, model, source, desired, raw);
			String columns = desired.getColumns().stream().map(c -> identifier(c.getName())).collect(Collectors.joining(","));
			List<String> values = new ArrayList<>();
			for (var column : desired.getColumns()) {
				Column original = find(source, column.getName());
				values.add("CAST(" + identifier(original.getName()) + " AS " + type(column) + ")");
			}
			execute(connection, "INSERT INTO " + typed + " (" + columns + ") SELECT " + String.join(",", values) + " FROM " + raw, Map.of());
			Output existing = outputs.get(name(connection, model));
			if (existing != null && (!Set.copyOf(existing.columns).equals(Set.copyOf(H2ModelCatalog.stageColumns(connection, new Name(connection.getSchema(), typedName))))
					|| !existing.primaryKey.equals(desired.getConstraints().getPrimaryKeyConstraint() == null ? List.of()
							: desired.getConstraints().getPrimaryKeyConstraint().getColumns().stream().map(c -> c.getName()).toList())))
				throw new IllegalArgumentException("Existing H2 columns or primary key changed; fullRefresh does not alter schema. Preserve or move the output aside: " + model.name());
			if (fingerprint != null) ensureStateTable(connection, schema(connection, model));
			String owner = existing == null ? tablePrefix(connection, model) + UUID.randomUUID() : existing.remarks;
			if (existing == null) createTable(connection, desired.setRemarks(owner), false);
			publish(connection, model, typed, columns, owner, incremental, fingerprint);
			published = true;
		} catch (SQLException | RuntimeException e) { failure = e; throw e; }
		finally {
			// DROP is DDL and could commit pending writes: never clean up while
			// rollback is unconfirmed. Closing the session removes local temp tables.
			boolean safeToDrop = false;
			try { safeToDrop = connection.getAutoCommit(); }
			catch (SQLException inspection) {
				if (failure != null) failure.addSuppressed(inspection);
				else failure = new H2ModelPublicationException(H2ModelPublicationException.Outcome.PUBLISHED_CLEANUP_FAILED, model.name(), inspection);
			}
			if (safeToDrop) for (int i = stages.size() - 1; i >= 0; i--) {
				try { execute(connection, "DROP TABLE IF EXISTS " + stages.get(i), Map.of()); }
				catch (SQLException cleanup) {
					if (failure != null) failure.addSuppressed(cleanup);
					else failure = published ? new H2ModelPublicationException(H2ModelPublicationException.Outcome.PUBLISHED_CLEANUP_FAILED, model.name(), cleanup) : cleanup;
				}
			}
			if (published && failure instanceof SQLException sql) throw sql;
		}
	}

	private void publish(Connection connection, MigrationModel model, String stage, String columns, String owner,
			boolean incremental, String fingerprint) throws SQLException {
		String relation = target(connection, model);
		com.sqlapp.jdbc.bulk.MigrationModelTransactions.publish(connection, () -> {
			if (incremental) {
				String keys = model.primaryKey().stream().map(key -> model.columns().stream().filter(c -> c.name().equalsIgnoreCase(key)).findFirst().orElseThrow().name())
						.map(this::identifier).collect(Collectors.joining(","));
				execute(connection, "MERGE INTO " + relation + " (" + columns + ") KEY (" + keys + ") SELECT " + columns + " FROM " + stage, Map.of());
			} else {
				execute(connection, "DELETE FROM " + relation, Map.of());
				execute(connection, "INSERT INTO " + relation + " (" + columns + ") SELECT " + columns + " FROM " + stage, Map.of());
			}
			Name state = new Name(schema(connection, model), STATE);
			if (outputs.containsKey(state)) {
				try (var statement = connection.prepareStatement("DELETE FROM " + qualified(state.schema(), STATE) + " WHERE " + identifier(OWNER) + "=?")) {
					statement.setString(1, owner); statement.executeUpdate();
				}
				if (fingerprint != null) try (var statement = connection.prepareStatement("INSERT INTO " + qualified(state.schema(), STATE) + " (" + identifier(OWNER) + "," + identifier(FINGERPRINT) + ") VALUES (?,?)")) {
					statement.setString(1, owner); statement.setString(2, fingerprint); statement.executeUpdate();
				}
			}
		}, (outcome, cause) -> new H2ModelPublicationException(
				H2ModelPublicationException.Outcome.valueOf(outcome.name()), relation, cause));
		if (fingerprint == null) fingerprints.remove(owner); else fingerprints.put(owner, fingerprint);
	}

	private Table readStage(Connection connection, String relation) throws SQLException {
		Table table = new Table(); table.setDialect(dialect);
		try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT * FROM " + relation + " WHERE 1=0")) {
			var labels = new ArrayList<String>();
			for (int i = 1; i <= rows.getMetaData().getColumnCount(); i++) {
				String label = rows.getMetaData().getColumnLabel(i);
				if (labels.stream().anyMatch(previous -> previous.equalsIgnoreCase(label)))
					throw new IllegalArgumentException("Ambiguous H2 result column labels: " + label);
				labels.add(label);
			}
			com.sqlapp.util.DbUtils.setColumnMetadata(dialect, rows, table);
			var metadata = rows.getMetaData();
			for (int i = 1; i <= metadata.getColumnCount(); i++) {
				Column column = table.getColumns().get(i - 1);
				if ("NULL".equals(metadata.getColumnTypeName(i))) column.setDataType(DataType.NULL);
				if (column.getDataType() == DataType.TIME || column.getDataType() == DataType.TIMESTAMP
						|| column.getDataType() == DataType.TIME_WITH_TIMEZONE || column.getDataType() == DataType.TIMESTAMP_WITH_TIMEZONE)
					column.setLength((long) metadata.getScale(i)).setScale(null);
			}
		}
		return table;
	}
	private static Column find(Table table, String name) {
		return table.getColumns().stream().filter(c -> c.getName().equalsIgnoreCase(name)).findFirst().orElseThrow();
	}
	private void validateConversions(Connection connection, MigrationModel model, Table source, Table desired, String stage) throws SQLException {
		List<String> rules = new ArrayList<>();
		for (var column : desired.getColumns()) {
			Column original = find(source, column.getName());
			if (original.getDataType() == DataType.NULL) { rules.add("0"); continue; }
			if (!TYPES.contains(original.getDataType())) throw new IllegalArgumentException("Unsupported H2 source conversion type: " + original.getDataType());
			String name = identifier(original.getName()), back = "CAST(CAST(" + name + " AS " + type(column) + ") AS " + type(original) + ")";
			String comparison = back + " IS DISTINCT FROM " + name;
			if (original.getDataType().isCharacter()) comparison = "STRINGTOUTF8(CAST(" + back + " AS VARCHAR)) IS DISTINCT FROM STRINGTOUTF8(CAST(" + name + " AS VARCHAR))";
			// Casting back to fixed BINARY can restore zero padding that was lost.
			// Compare actual variable-width bytes as well, before that padding occurs.
			if (original.getDataType().isBinary()) comparison = "CAST(CAST(" + name + " AS " + type(column)
					+ ") AS VARBINARY) IS DISTINCT FROM CAST(" + name + " AS VARBINARY)";
			if (column.getDataType().isBinary()) comparison += " OR OCTET_LENGTH(CAST(" + name + " AS " + type(column)
					+ ")) IS DISTINCT FROM OCTET_LENGTH(" + name + ")";
			if (original.getDataType() == DataType.TIME_WITH_TIMEZONE || original.getDataType() == DataType.TIMESTAMP_WITH_TIMEZONE)
				comparison += " OR CAST(" + back + " AS VARCHAR) IS DISTINCT FROM CAST(" + name + " AS VARCHAR)";
			if (column.getLength() != null && (column.getDataType().isCharacter() || column.getDataType().isBinary()))
				comparison += " OR " + (column.getDataType().isBinary() ? "OCTET_LENGTH" : "CHAR_LENGTH") + "(" + name + ")>" + column.getLength();
			rules.add("SUM(CASE WHEN " + name + " IS NOT NULL AND (" + comparison + ") THEN 1 ELSE 0 END)");
		}
		try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT " + String.join(",", rules) + " FROM " + stage)) {
			rows.next();
			for (int i = 0; i < desired.getColumns().size(); i++) if (rows.getLong(i + 1) != 0)
				throw new IllegalArgumentException("Model " + model.name() + " has values that change when cast to declared column " + desired.getColumns().get(i).getName() + "; convert them explicitly in the model SELECT");
		}
	}
	private String type(Column column) {
		String sql = new H2SqlBuilder(dialect).typeDefinition(column.getDataType(), column.getDataTypeName(), column.getLength(), column.getScale()).toString().trim();
		if (sql.isBlank() || sql.contains("$")) throw new IllegalArgumentException("H2 model type requires explicit precision: " + column.getName());
		return sql;
	}
	private void createTable(Connection connection, Table table, boolean temporary) throws SQLException {
		var registry = dialect.createSqlFactoryRegistry(); registry.getOptions().setCreateIfNotExists(false);
		for (var operation : registry.createSqlRequired(table, SqlType.CREATE)) {
			String sql = operation.getSqlText();
			if (temporary) {
				// The shared temporary-table factory does not model H2 LOCAL lifetime.
				if (!sql.startsWith("CREATE TABLE ")) throw new IllegalArgumentException("Unexpected H2 temporary table DDL");
				sql = "CREATE LOCAL TEMPORARY TABLE " + sql.substring("CREATE TABLE ".length());
			}
			execute(connection, sql, Map.of());
		}
		if (!temporary && table.getRemarks() != null && !table.getRemarks().isEmpty()) {
			for (var operation : registry.createSqlRequired(table, SqlType.SET_COMMENT))
				execute(connection, operation.getSqlText(), Map.of());
		}
	}
	private Table stateTable(String schema) {
		Table table = new Table(STATE).setSchemaName(schema); table.setDialect(dialect);
		table.getColumns().add(new Column(OWNER).setDataType(DataType.VARCHAR).setLength(2048L).setNullable(false));
		table.getColumns().add(new Column(FINGERPRINT).setDataType(DataType.VARCHAR).setLength(256L).setNullable(false));
		table.setPrimaryKey(table.getColumns().get(OWNER)); return table;
	}
	private void ensureStateTable(Connection connection, String schema) throws SQLException {
		Name state = new Name(schema, STATE);
		if (outputs.containsKey(state)) return;
		String marker = stateMarker(connection, state);
		createTable(connection, stateTable(schema).setRemarks(marker), false);
		outputs.put(state, new Output("BASE TABLE", marker));
	}
	private void validateState(Connection connection, Name state, Output output) throws SQLException {
		if (!"BASE TABLE".equals(output.type) || !stateMarker(connection, state).equals(output.remarks) || output.unsafe
				|| !output.primaryKey.equals(List.of(OWNER)) || output.columns.size() != 2
				|| !stateColumn(output.columns.get(0), OWNER, 2048L) || !stateColumn(output.columns.get(1), FINGERPRINT, 256L))
			throw new IllegalArgumentException("H2 Transform lineage table is unmanaged or changed: " + qualified(state.schema(), STATE));
	}
	private boolean stateColumn(H2ModelCatalog.ColumnInfo column, String name, long length) {
		return column.name().equals(name) && column.type().equals("CHARACTER VARYING") && Objects.equals(column.length(), length) && !column.nullable();
	}
	private boolean ownedTable(Connection connection, MigrationModel model, String marker) throws SQLException {
		String prefix = tablePrefix(connection, model);
		if (marker == null || !marker.startsWith(prefix)) return false;
		try { return UUID.fromString(marker.substring(prefix.length())).toString().equals(marker.substring(prefix.length())); }
		catch (IllegalArgumentException invalid) { return false; }
	}
	private String tablePrefix(Connection connection, MigrationModel model) throws SQLException { return "sqlapp-h2-table:1:" + identity(connection, name(connection, model)) + ":"; }
	private String viewMarker(Connection connection, MigrationModel model) throws SQLException { return "sqlapp-h2-view:1:" + identity(connection, name(connection, model)); }
	private String stateMarker(Connection connection, Name state) throws SQLException { return "sqlapp-h2-state:1:" + identity(connection, state); }
	private String identity(Connection connection, Name name) throws SQLException {
		return Base64.getUrlEncoder().withoutPadding().encodeToString((connection.getCatalog() + "\u0000" + name.schema() + "\u0000" + name.table()).getBytes(StandardCharsets.UTF_8));
	}
	private static String stageName() { return "_sqlapp_model_" + UUID.randomUUID().toString().replace("-", ""); }
	private static String schema(Connection connection, MigrationModel model) throws SQLException { return model.schemaName() == null ? connection.getSchema() : model.schemaName(); }
	private static Name name(Connection connection, MigrationModel model) throws SQLException { return new Name(schema(connection, model), model.name()); }
	private String target(Connection connection, MigrationModel model) throws SQLException { return qualified(schema(connection, model), model.name()); }
}
