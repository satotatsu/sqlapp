/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.mysql.model;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.mysql.model.MySqlModelCatalog.ColumnInfo;
import com.sqlapp.data.db.dialect.mysql.model.MySqlModelCatalog.Name;
import com.sqlapp.data.db.dialect.mysql.model.MySqlModelCatalog.Output;
import com.sqlapp.data.db.dialect.mysql.sql.MySqlCreateViewFactory;
import com.sqlapp.data.db.dialect.mysql.sql.MySqlCreateTableFactory;
import com.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.View;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModelUnitTest;
import com.sqlapp.jdbc.bulk.AbstractMigrationModelExecutor;
import com.sqlapp.jdbc.bulk.MigrationModelOutputColumns;
import com.sqlapp.jdbc.bulk.MigrationModelTransactions;
import com.sqlapp.jdbc.bulk.MigrationModelPublicationException;
import com.sqlapp.jdbc.sql.SqlParser;

/**
 * MySQL-compatible staging SQL shared by explicitly supported engine providers.
 */
public abstract class AbstractMySqlFamilyMigrationModelExecutor extends AbstractMigrationModelExecutor {
	static final String STATE = "_sqlapp_transform_state";
	private static final String OWNER = "owner_id", FINGERPRINT = "fingerprint";
	private static final Set<DataType> TYPES = EnumSet.of(DataType.TINYINT, DataType.SMALLINT, DataType.MEDIUMINT,
			DataType.INT, DataType.BIGINT, DataType.UTINYINT, DataType.USMALLINT, DataType.UMEDIUMINT, DataType.UINT,
			DataType.UBIGINT, DataType.DECIMAL, DataType.NUMERIC, DataType.REAL, DataType.DOUBLE, DataType.BOOLEAN,
			DataType.CHAR, DataType.VARCHAR, DataType.NCHAR, DataType.NVARCHAR, DataType.BINARY, DataType.VARBINARY,
			DataType.DATE, DataType.TIME, DataType.TIMESTAMP);
	private Connection validatedConnection;
	private String database;
	private boolean fold;
	private final Set<MigrationModel> validatedModels = new HashSet<>();
	private Map<Name, Output> outputs = new LinkedHashMap<>();
	private final Map<String, String> fingerprints = new HashMap<>();

	private record Stage(Table table, Map<String, String> types, List<ColumnInfo> columns) {
	}

	private final class ModelWarning extends SQLException {
		private static final long serialVersionUID = 1L;

		ModelWarning(java.sql.SQLWarning warning) {
			super(dialect.getProductName() + " model statement produced warnings (SQLSTATE " + warning.getSQLState()
					+ ", error code " + warning.getErrorCode()
					+ "); review types and convert values explicitly in the SELECT");
		}
	}

	protected AbstractMySqlFamilyMigrationModelExecutor(Dialect dialect) {
		super(dialect);
	}

	protected abstract String outputCollation();

	protected abstract String ownershipNamespace();

	protected abstract MigrationModelPublicationException publicationFailure(
			MigrationModelPublicationException.Outcome outcome, String target, Throwable cause);

	protected String columnDefaultExpression() {
		return "COLUMN_DEFAULT";
	}

	protected String connectionSettingsHint() {
		return "configure JDBC connectionTimeZone=UTC and forceConnectionTimeZoneToSession=true";
	}

	protected void validateSessionModes(Set<String> modes) {
	}

	/**
	 * Engine checks before preflight and each use of an already validated model.
	 */
	protected void validatePublicationConnection(Connection connection) throws SQLException {
	}

	protected String castBackType(String type) {
		return mysqlCastType(type);
	}

	protected MySqlCreateTableFactory tableFactory() {
		return new MySqlCreateTableFactory() {
			@Override
			protected MySqlSqlBuilder newSqlBuilder(Dialect dialect) {
				return new MySqlModelSqlBuilder(dialect);
			}
		};
	}

	@Override
	public boolean supportsTransactions() {
		return false;
	}

	@Override
	public String describeFailure(SQLException failure) {
		return failure instanceof MigrationModelPublicationException || failure instanceof ModelWarning
				? failure.getMessage()
				: super.describeFailure(failure);
	}

	@Override
	public String identifier(String name) {
		if (name.codePointCount(0, name.length()) > 64)
			throw new IllegalArgumentException(dialect.getProductName() + " model identifiers must fit 64 characters");
		return dialect.quoteIdentifier(name);
	}

	@Override
	public String relation(MigrationModel model) {
		return qualified(model.schemaName() == null ? database : model.schemaName(), model.name());
	}

	@Override
	public String fixtureRelation(MigrationModelUnitTest.Fixture fixture) {
		return unionFixtureRelation(fixture);
	}

	@Override
	protected String literal(Object value) {
		if (value instanceof byte[] bytes)
			return "X'" + HexFormat.of().formatHex(bytes) + "'";
		if (value instanceof String || value instanceof Character)
			return "CONVERT(X'" + HexFormat.of().formatHex(value.toString().getBytes(StandardCharsets.UTF_8))
					+ "' USING utf8mb4)";
		return super.literal(value);
	}

	@Override
	public void validateModels(Connection connection, List<MigrationModel> models) throws SQLException {
		validateStorage(models);
		validatedConnection = null;
		validatedModels.clear();
		outputs.clear();
		fingerprints.clear();
		if (!connection.getAutoCommit())
			throw new IllegalArgumentException(
					dialect.getProductName() + " models require auto-commit; DDL cannot be rolled back");
		database = connection.getCatalog();
		if (database == null || database.isBlank())
			throw new IllegalArgumentException(
					dialect.getProductName() + " models require a default database in the JDBC connection");
		if (database.indexOf('`') >= 0)
			throw new IllegalArgumentException(
					dialect.getProductName() + " model database names containing backticks are unsupported");
		for (var model : models) {
			identifier(model.name());
			if (model.schemaName() != null)
				identifier(model.schemaName());
			if (STATE.equalsIgnoreCase(model.name()))
				throw new IllegalArgumentException(
						"Reserved " + dialect.getProductName() + " Transform relation: " + STATE);
			if (model.materialization() == MigrationModel.Materialization.VIEW && !model.parameters().isEmpty())
				throw new IllegalArgumentException(dialect.getProductName()
						+ " VIEW models currently require parameter-free SQL: " + model.name());
			for (var column : model.columns()) {
				if (!TYPES.contains(column.dataType()))
					throw new IllegalArgumentException(
							"Unsupported " + dialect.getProductName() + " model type: " + column.typeText());
				if (column.dataType().isBinary() && column.length() == null)
					throw new IllegalArgumentException(dialect.getProductName()
							+ " binary model columns require an explicit length: " + column.name());
				long length = column.length() == null ? 0 : column.length();
				if ((column.dataType().isCharacter()
						&& length > (column.dataType() == DataType.CHAR || column.dataType() == DataType.NCHAR ? 255
								: 16383))
						|| (column.dataType() == DataType.BINARY && length > 255)
						|| (column.dataType() == DataType.VARBINARY && length > 65535))
					throw new IllegalArgumentException("Declared " + dialect.getProductName()
							+ " model column exceeds native scalar length limits: " + column.name());
				if ((column.dataType() == DataType.DECIMAL || column.dataType() == DataType.NUMERIC)
						&& (length == 0 || length > 65 || column.scale() != null && column.scale() > 30))
					throw new IllegalArgumentException(dialect.getProductName()
							+ " decimal model columns require precision 1..65 and scale 0..30: " + column.name());
				if ((column.dataType() == DataType.TIME || column.dataType() == DataType.TIMESTAMP) && length > 6)
					throw new IllegalArgumentException(
							dialect.getProductName() + " temporal model precision must be 0..6: " + column.name());
				if ((column.dataType() == DataType.REAL || column.dataType() == DataType.DOUBLE)
						&& model.primaryKey().stream().anyMatch(key -> key.equalsIgnoreCase(column.name())))
					throw new IllegalArgumentException(dialect.getProductName()
							+ " model primary keys require non-floating types: " + column.name());
			}
		}
		if (models.isEmpty())
			return;
		validatePublicationConnection(connection);
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT @@session.sql_mode,@@session.innodb_strict_mode,@@lower_case_table_names,@@session.time_zone,@@character_set_connection")) {
			rows.next();
			Set<String> modes = Set.of(rows.getString(1).toUpperCase(Locale.ROOT).split(","));
			if ((!modes.contains("STRICT_ALL_TABLES") && !modes.contains("STRICT_TRANS_TABLES"))
					|| !modes.contains("NO_ZERO_DATE") || !modes.contains("NO_ZERO_IN_DATE")
					|| !modes.contains("ERROR_FOR_DIVISION_BY_ZERO") || !modes.contains("NO_ENGINE_SUBSTITUTION")
					|| !rows.getBoolean(2))
				throw new IllegalArgumentException(dialect.getProductName()
						+ " models require strict SQL mode, NO_ZERO_DATE, NO_ZERO_IN_DATE, ERROR_FOR_DIVISION_BY_ZERO, NO_ENGINE_SUBSTITUTION and innodb_strict_mode");
			validateSessionModes(modes);
			fold = rows.getInt(3) != 0;
			if (!"+00:00".equals(rows.getString(4)) || !"utf8mb4".equalsIgnoreCase(rows.getString(5)))
				throw new IllegalArgumentException(dialect.getProductName()
						+ " models require session time_zone='+00:00' and character_set_connection=utf8mb4; "
						+ connectionSettingsHint());
		}
		List<Name> names = new ArrayList<>();
		for (var model : models) {
			names.add(name(model));
			if (model.materialization() != MigrationModel.Materialization.VIEW)
				names.add(new Name(name(model).database(), STATE));
		}
		names = names.stream().distinct().toList();
		outputs = MySqlModelCatalog.read(connection, names, fold, columnDefaultExpression());
		for (var model : models) {
			Output output = outputs.get(name(model));
			if (output == null)
				continue;
			boolean view = model.materialization() == MigrationModel.Materialization.VIEW;
			if (output.unsafe || (view ? !"VIEW".equals(output.type) || !ownedView(model, output.definition)
					: !"BASE TABLE".equals(output.type) || !ownedTable(model, output.comment)))
				throw new IllegalArgumentException(dialect.getProductName()
						+ " output is unmanaged, changed, non-InnoDB or has unsupported constraints/indexes, defaults, generated/invisible columns, triggers, partitions or referencing FKs: "
						+ relation(model));
		}
		List<String> queries = new ArrayList<>();
		for (var state : names.stream().filter(n -> STATE.equals(n.table())).toList()) {
			Output output = outputs.get(state);
			if (output == null)
				continue;
			if (!"BASE TABLE".equals(output.type) || output.unsafe || !stateMarker(state).equals(output.comment)
					|| !output.primaryKey.equals(List.of(OWNER)) || !output.columns.equals(stateColumns()))
				throw new IllegalArgumentException(dialect.getProductName()
						+ " Transform lineage table is unmanaged or changed: " + qualified(state.database(), STATE));
			queries.add("SELECT " + identifier(OWNER) + "," + identifier(FINGERPRINT) + " FROM "
					+ qualified(state.database(), STATE));
		}
		if (!queries.isEmpty())
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery(String.join(" UNION ALL ", queries))) {
				while (rows.next())
					fingerprints.put(rows.getString(1), rows.getString(2));
			}
		validatedConnection = connection;
		validatedModels.addAll(models);
	}

	private void ensureValidated(Connection connection, MigrationModel model) throws SQLException {
		if (validatedConnection != connection || !connection.getAutoCommit()
				|| !Objects.equals(database, connection.getCatalog()) || !validatedModels.contains(model))
			validateModels(connection, List.of(model));
		else
			validatePublicationConnection(connection);
	}

	@Override
	public IncrementalState incrementalState(Connection connection, MigrationModel model) throws SQLException {
		ensureValidated(connection, model);
		Output output = outputs.get(name(model));
		return output == null ? new IncrementalState(false, null)
				: new IncrementalState(true, fingerprints.get(output.comment));
	}

	@Override
	public void materialize(Connection connection, MigrationModel model, String selectSql) throws SQLException {
		if (model.isIncremental())
			throw new IllegalArgumentException("Use materializeIncremental with a lineage fingerprint");
		ensureValidated(connection, model);
		validatedModels.remove(model);
		if (model.materialization() == MigrationModel.Materialization.VIEW)
			buildView(connection, model, selectSql);
		else
			buildTable(connection, model, selectSql, false, null);
	}

	@Override
	public void materializeIncremental(Connection connection, MigrationModel model, String selectSql,
			boolean incremental, String fingerprint) throws SQLException {
		if (!model.isIncremental())
			throw new IllegalArgumentException("Incremental publication requires an INCREMENTAL model");
		if (fingerprint == null || fingerprint.isBlank() || fingerprint.length() > 256)
			throw new IllegalArgumentException(
					dialect.getProductName() + " lineage fingerprint must contain 1..256 characters");
		ensureValidated(connection, model);
		if (incremental && !fingerprint.equals(incrementalState(connection, model).fingerprint()))
			throw new IllegalArgumentException(dialect.getProductName()
					+ " incremental lineage is missing or changed; review and use fullRefresh: " + model.name());
		validatedModels.remove(model);
		buildTable(connection, model, selectSql, incremental, fingerprint);
	}

	private void buildView(Connection connection, MigrationModel model, String selectSql) throws SQLException {
		String stageName = stageName(), stage = qualified(name(model).database(), stageName);
		String marker = prefix("view", name(model)) + UUID.randomUUID();
		String query = "SELECT _sqlapp_view.* FROM (\n" + selectSql + "\n) AS _sqlapp_view WHERE '" + marker + "'='"
				+ marker + "'";
		boolean created = false;
		Throwable failure = null;
		try {
			try {
				createView(connection, stageName, name(model).database(), query, false);
				created = true;
			} catch (ModelWarning warning) {
				created = true;
				throw warning;
			}
			Output existing = outputs.get(name(model));
			if (existing != null
					&& !Set.copyOf(existing.columns).equals(Set.copyOf(readStage(connection, stage, null).columns())))
				throw new IllegalArgumentException("Existing " + dialect.getProductName()
						+ " VIEW columns changed; preserve or move the view aside: " + relation(model));
			try {
				createView(connection, model.name(), name(model).database(), query, existing != null);
			} catch (SQLException publication) {
				throw publicationFailure(MigrationModelPublicationException.Outcome.COMMIT_UNCERTAIN, relation(model),
						publication);
			}
		} catch (SQLException | RuntimeException e) {
			failure = e;
			throw e;
		} finally {
			if (created)
				try {
					execute(connection, "DROP VIEW " + stage, Map.of());
				} catch (SQLException cleanup) {
					if (failure != null)
						failure.addSuppressed(cleanup);
					else
						throw publicationFailure(MigrationModelPublicationException.Outcome.PUBLISHED_CLEANUP_FAILED,
								relation(model), cleanup);
				}
		}
	}

	private void createView(Connection connection, String name, String database, String query, boolean replace)
			throws SQLException {
		View view = new View(name);
		view.setSchemaName(database);
		view.setStatement(query);
		view.setDialect(dialect);
		view.getSpecifics().put(MySqlCreateViewFactory.SECURITY_TYPE, "INVOKER");
		var registry = dialect.createSqlFactoryRegistry();
		var factory = new MySqlCreateViewFactory() {
			@Override
			protected MySqlSqlBuilder newSqlBuilder(Dialect dialect) {
				return new MySqlModelSqlBuilder(dialect);
			}
		};
		factory.setDialect(dialect);
		factory.setSqlFactoryRegistry(registry);
		for (var operation : factory.createSql(view)) {
			String sql = operation.getSqlText();
			// The factory has no CREATE OR REPLACE option.
			if (replace)
				sql = "CREATE OR REPLACE " + sql.substring("CREATE ".length());
			execute(connection, sql, Map.of());
		}
	}

	private void buildTable(Connection connection, MigrationModel model, String selectSql, boolean incremental,
			String fingerprint) throws SQLException {
		List<String> stages = new ArrayList<>();
		Throwable failure = null;
		boolean published = false;
		try {
			String ordinal = "_sqlapp_row_" + UUID.randomUUID().toString().replace("-", "");
			String raw = qualified(database, stageName());
			Map<String, Object> parameters = new HashMap<>(model.parameters());
			if (model.isIncremental())
				parameters.put(MigrationModel.INCREMENTAL_PARAMETER, incremental);
			try {
				execute(connection,
						"CREATE TEMPORARY TABLE " + raw + " (" + identifier(ordinal)
								+ " BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY) ENGINE=InnoDB AS\n" + selectSql,
						parameters);
			} catch (ModelWarning warning) {
				stages.add(raw);
				throw warning;
			}
			stages.add(raw);
			Stage source = readStage(connection, raw, ordinal);
			MigrationModelOutputColumns.validate(model,
					source.table().getColumns().stream().map(Column::getName).toList(), false);
			Table desired = table(model.name(), name(model).database());
			if (model.hasDeclaredColumns())
				MigrationModelOutputColumns.populate(model, desired);
			else
				for (var column : source.table().getColumns())
					desired.getColumns().add(column.clone().setIdentity(false));
			for (var column : desired.getColumns()) {
				if (!MigrationModel.NAME_PATTERN.matcher(column.getName()).matches())
					throw new IllegalArgumentException(dialect.getProductName()
							+ " table models require simple output column aliases: " + column.getName());
				if (!TYPES.contains(column.getDataType()))
					throw new IllegalArgumentException("Unsupported inferred " + dialect.getProductName()
							+ " model type; cast it explicitly in the SELECT: " + column.getName());
				if (column.getDataType().isCharacter())
					column.setCharacterSet("utf8mb4").setCollation(outputCollation());
			}
			if (!model.primaryKey().isEmpty()) {
				desired.setPrimaryKey(
						model.primaryKey().stream().map(key -> find(desired, key)).toArray(Column[]::new));
				// Both engines always store this name; MariaDB warns for an ignored custom
				// name.
				desired.getConstraints().getPrimaryKeyConstraint().setName("PRIMARY");
			}
			String typedName = stageName(), typed = qualified(database, typedName);
			Table typedTable = desired.clone().setName(typedName).setSchemaName(database);
			typedTable.getColumns().add(new Column(ordinal).setDataType(DataType.BIGINT).setNullable(false));
			if (typedTable.getConstraints().getPrimaryKeyConstraint() != null)
				typedTable.getConstraints().getPrimaryKeyConstraint().setName("PRIMARY");
			createTable(connection, typedTable, true);
			stages.add(typed);
			String columns = columns(desired, null);
			String projection = desired.getColumns().stream()
					.map(column -> identifier(find(source.table(), column.getName()).getName()))
					.collect(Collectors.joining(","));
			execute(connection, "INSERT INTO " + typed + " (" + columns + "," + identifier(ordinal) + ") SELECT "
					+ projection + "," + identifier(ordinal) + " FROM " + raw, Map.of());
			validateRows(connection, model, desired, source, raw, typed, ordinal);
			Stage actual = readStage(connection, typed, ordinal);
			Output existing = outputs.get(name(model));
			if (existing != null && (!Set.copyOf(existing.columns).equals(Set.copyOf(actual.columns()))
					|| !existing.primaryKey.equals(model.primaryKey().stream()
							.map(key -> find(desired, key).getName().toLowerCase(Locale.ROOT)).toList())))
				throw new IllegalArgumentException("Existing " + dialect.getProductName()
						+ " model columns or primary key changed; fullRefresh does not alter schema. Preserve or move the output aside: "
						+ relation(model));
			if (fingerprint != null)
				ensureState(connection, name(model).database());
			String owner = existing == null ? prefix("table", name(model)) + UUID.randomUUID() : existing.comment;
			if (existing == null)
				createTable(connection, desired.setRemarks(owner), false);
			publish(connection, model, desired, typed, owner, incremental, fingerprint);
			published = true;
		} catch (SQLException | RuntimeException e) {
			failure = e;
			throw e;
		} finally {
			boolean safe = false;
			try {
				safe = connection.getAutoCommit();
			} catch (SQLException inspection) {
				if (failure != null)
					failure.addSuppressed(inspection);
				else
					failure = publicationFailure(MigrationModelPublicationException.Outcome.PUBLISHED_CLEANUP_FAILED,
							relation(model), inspection);
			}
			if (safe)
				for (int i = stages.size() - 1; i >= 0; i--)
					try {
						execute(connection, "DROP TEMPORARY TABLE " + stages.get(i), Map.of());
					} catch (SQLException cleanup) {
						if (failure != null)
							failure.addSuppressed(cleanup);
						else
							failure = publicationFailure(
									MigrationModelPublicationException.Outcome.PUBLISHED_CLEANUP_FAILED,
									relation(model), cleanup);
					}
			if (published && failure instanceof SQLException sql)
				throw sql;
		}
	}

	private void publish(Connection connection, MigrationModel model, Table table, String stage, String owner,
			boolean incremental, String fingerprint) throws SQLException {
		String target = relation(model), columns = columns(table, null);
		MigrationModelTransactions.publish(connection, () -> {
			if (incremental) {
				String on = model.primaryKey().stream().map(key -> "d." + identifier(find(table, key).getName()) + "=s."
						+ identifier(find(table, key).getName())).collect(Collectors.joining(" AND "));
				List<Column> updates = table.getColumns().stream()
						.filter(c -> model.primaryKey().stream().noneMatch(k -> k.equalsIgnoreCase(c.getName())))
						.toList();
				if (!updates.isEmpty())
					execute(connection,
							"UPDATE " + target + " AS d JOIN " + stage + " AS s ON " + on + " SET "
									+ updates.stream()
											.map(c -> "d." + identifier(c.getName()) + "=s." + identifier(c.getName()))
											.collect(Collectors.joining(",")),
							Map.of());
				execute(connection,
						"INSERT INTO " + target + " (" + columns + ") SELECT " + columns(table, "s") + " FROM " + stage
								+ " AS s LEFT JOIN " + target + " AS d ON " + on + " WHERE d."
								+ identifier(find(table, model.primaryKey().getFirst()).getName()) + " IS NULL",
						Map.of());
			} else {
				execute(connection, "DELETE FROM " + target, Map.of());
				execute(connection, "INSERT INTO " + target + " (" + columns + ") SELECT " + columns + " FROM " + stage,
						Map.of());
			}
			String state = qualified(name(model).database(), STATE);
			if (outputs.containsKey(new Name(name(model).database(), STATE))) {
				try (var statement = connection
						.prepareStatement("DELETE FROM " + state + " WHERE " + identifier(OWNER) + "=?")) {
					statement.setString(1, owner);
					statement.executeUpdate();
				}
				if (fingerprint != null)
					try (var statement = connection.prepareStatement("INSERT INTO " + state + " (" + identifier(OWNER)
							+ "," + identifier(FINGERPRINT) + ") VALUES (?,?)")) {
						statement.setString(1, owner);
						statement.setString(2, fingerprint);
						statement.executeUpdate();
					}
			}
		}, (outcome, cause) -> publicationFailure(MigrationModelPublicationException.Outcome.valueOf(outcome.name()),
				target, cause));
		if (fingerprint == null)
			fingerprints.remove(owner);
		else
			fingerprints.put(owner, fingerprint);
	}

	private void validateRows(Connection connection, MigrationModel model, Table desired, Stage source, String raw,
			String typed, String ordinal) throws SQLException {
		List<String> conditions = new ArrayList<>();
		for (var column : desired.getColumns()) {
			String original = find(source.table(), column.getName()).getName(),
					nativeType = source.types().get(original);
			String left = "r." + identifier(original), right = "t." + identifier(column.getName());
			String back = "CAST(" + right + " AS " + castBackType(nativeType) + ")";
			if (character(nativeType)) {
				left = "CAST(CONVERT(" + left + " USING utf8mb4) AS BINARY)";
				back = "CAST(" + back + " AS BINARY)";
			}
			conditions.add("NOT(" + left + " <=> " + back + ")");
			if (column.getDataType().isBinary())
				conditions.add("NOT(OCTET_LENGTH(r." + identifier(original) + ") <=> OCTET_LENGTH(" + right + "))");
			if (column.getDataType() == DataType.BOOLEAN)
				conditions.add(right + " NOT IN (0,1)");
		}
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT COUNT(*) FROM " + raw + " AS r JOIN " + typed + " AS t ON r." + identifier(ordinal)
								+ "=t." + identifier(ordinal) + " WHERE " + String.join(" OR ", conditions))) {
			rows.next();
			if (rows.getLong(1) != 0)
				throw new IllegalArgumentException("Model " + model.name()
						+ " has values changed by implicit conversion; convert values explicitly in the SELECT");
			if (statement.getWarnings() != null)
				throw new IllegalArgumentException(dialect.getProductName()
						+ " model conversion validation produced warnings; convert values explicitly in the SELECT");
		}
	}

	protected static String mysqlCastType(String type) {
		String lower = type.toLowerCase(Locale.ROOT);
		if (lower.matches("(tinyint|smallint|mediumint|int|bigint)(\\(\\d+\\))?( unsigned)?"))
			return lower.endsWith("unsigned") ? "UNSIGNED" : "SIGNED";
		if (lower.matches("(decimal|numeric)\\(\\d+,\\d+\\)( unsigned)?"))
			return lower.replace(" unsigned", "");
		if (lower.startsWith("double"))
			return "DOUBLE";
		if (lower.startsWith("float"))
			return "FLOAT";
		if (character(lower))
			return "CHAR CHARACTER SET utf8mb4";
		if (lower.matches("(varbinary|binary)\\(\\d+\\)") || lower.matches("(tiny|medium|long)?blob"))
			return "BINARY";
		if (lower.equals("date"))
			return "DATE";
		if (lower.matches("(datetime|timestamp)(\\([0-6]\\))?"))
			return lower.replace("timestamp", "datetime");
		if (lower.matches("time(\\([0-6]\\))?"))
			return lower;
		throw new IllegalArgumentException(
				"Unsupported MySQL-compatible SELECT type; cast it explicitly in the model SQL: " + type);
	}

	private static boolean character(String type) {
		return type.matches("(var)?char\\(\\d+\\)") || type.matches("(tiny|medium|long)?text");
	}

	private Stage readStage(Connection connection, String relation, String ordinal) throws SQLException {
		Map<String, String> types = new LinkedHashMap<>();
		List<ColumnInfo> columns = new ArrayList<>();
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SHOW FULL COLUMNS FROM " + relation)) {
			while (rows.next()) {
				String field = rows.getString("Field");
				if (field.equals(ordinal))
					continue;
				if (types.keySet().stream().anyMatch(key -> key.equalsIgnoreCase(field)))
					throw new IllegalArgumentException(
							"Ambiguous " + dialect.getProductName() + " SELECT column labels: " + field);
				types.put(field, rows.getString("Type"));
				columns.add(new ColumnInfo(field, rows.getString("Type"), rows.getString("Collation"),
						"YES".equals(rows.getString("Null"))));
			}
		}
		Table table = new Table();
		table.setDialect(dialect);
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT " + types.keySet().stream().map(this::identifier).collect(Collectors.joining(","))
								+ " FROM " + relation + " WHERE 1=0")) {
			com.sqlapp.util.DbUtils.setColumnMetadata(dialect, rows, table);
			for (var column : table.getColumns()) {
				String type = types.get(column.getName());
				if (type.startsWith("tinyint"))
					column.setDataType(type.contains("unsigned") ? DataType.UTINYINT : DataType.TINYINT)
							.setDataTypeName(null).setLength(null).setScale(null);
				if (type.startsWith("float"))
					column.setDataType(DataType.REAL).setDataTypeName(null).setLength(null).setScale(null);
				if (column.getDataType() == DataType.TIMESTAMP || column.getDataType() == DataType.TIME) {
					var precision = Pattern.compile("\\(([0-6])\\)").matcher(type);
					column.setLength(precision.find() ? Long.valueOf(precision.group(1)) : 0L).setScale(null);
				}
			}
		}
		return new Stage(table, types, columns);
	}

	private Table table(String name, String database) {
		Table table = new Table(name).setSchemaName(database);
		table.setDialect(dialect);
		table.setCharacterSet("utf8mb4").setCollation(outputCollation());
		table.getSpecifics().put("ENGINE", "InnoDB");
		return table;
	}

	private void createTable(Connection connection, Table table, boolean temporary) throws SQLException {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setCreateIfNotExists(false);
		var factory = tableFactory();
		factory.setDialect(dialect);
		factory.setSqlFactoryRegistry(registry);
		for (var operation : factory.createSql(table)) {
			String sql = operation.getSqlText();
			if (temporary) {
				if (!sql.startsWith("CREATE TABLE "))
					throw new IllegalArgumentException(
							"Unexpected " + dialect.getProductName() + " temporary-table DDL");
				sql = "CREATE TEMPORARY TABLE " + sql.substring("CREATE TABLE ".length());
			}
			try {
				execute(connection, sql, Map.of());
			} catch (ModelWarning warning) {
				if (temporary)
					try {
						execute(connection, "DROP TEMPORARY TABLE " + qualified(table.getSchemaName(), table.getName()),
								Map.of());
					} catch (SQLException cleanup) {
						warning.addSuppressed(cleanup);
					}
				throw warning;
			}
		}
	}

	private void ensureState(Connection connection, String database) throws SQLException {
		Name state = new Name(database, STATE);
		if (outputs.containsKey(state))
			return;
		Table table = table(STATE, database).setRemarks(stateMarker(state));
		table.getColumns().add(new Column(OWNER).setDataType(DataType.VARCHAR).setLength(192L).setNullable(false)
				.setCharacterSet("ascii").setCollation("ascii_bin"));
		table.getColumns().add(new Column(FINGERPRINT).setDataType(DataType.VARCHAR).setLength(256L).setNullable(false)
				.setCharacterSet("utf8mb4").setCollation(outputCollation()));
		table.setPrimaryKey("PRIMARY", table.getColumns().get(OWNER));
		createTable(connection, table, false);
		outputs.put(state, new Output("BASE TABLE", stateMarker(state), null));
	}

	private List<ColumnInfo> stateColumns() {
		return List.of(new ColumnInfo(OWNER, "varchar(192)", "ascii_bin", false),
				new ColumnInfo(FINGERPRINT, "varchar(256)", outputCollation(), false));
	}

	private static Column find(Table table, String name) {
		return table.getColumns().stream().filter(c -> c.getName().equalsIgnoreCase(name)).findFirst().orElseThrow();
	}

	private String columns(Table table, String alias) {
		return table.getColumns().stream().map(c -> (alias == null ? "" : alias + ".") + identifier(c.getName()))
				.collect(Collectors.joining(","));
	}

	private Name name(MigrationModel model) {
		return new Name(model.schemaName() == null ? database : model.schemaName(), model.name()).normalized(fold);
	}

	private String prefix(String kind, Name name) {
		return ownershipNamespace() + "-" + kind + ":1:" + digest(name.database() + "\u0000" + name.table()) + ":";
	}

	private String stateMarker(Name state) {
		return prefix("state", state).substring(0, prefix("state", state).length() - 1);
	}

	private boolean ownedTable(MigrationModel model, String comment) {
		String prefix = prefix("table", name(model));
		if (comment == null || !comment.startsWith(prefix))
			return false;
		try {
			return UUID.fromString(comment.substring(prefix.length())).toString()
					.equals(comment.substring(prefix.length()));
		} catch (IllegalArgumentException invalid) {
			return false;
		}
	}

	private boolean ownedView(MigrationModel model, String definition) {
		if (definition == null)
			return false;
		var matcher = Pattern.compile(Pattern.quote(prefix("view", name(model))) + "[0-9a-f-]{36}").matcher(definition);
		String marker = null;
		int count = 0;
		while (matcher.find()) {
			if (marker != null && !marker.equals(matcher.group()))
				return false;
			marker = matcher.group();
			count++;
		}
		if (count != 2)
			return false;
		String suffix = marker.substring(prefix("view", name(model)).length());
		try {
			return UUID.fromString(suffix).toString().equals(suffix);
		} catch (IllegalArgumentException invalid) {
			return false;
		}
	}

	private static String digest(String value) {
		try {
			return HexFormat.of().formatHex(
					java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
		} catch (java.security.NoSuchAlgorithmException impossible) {
			throw new IllegalStateException(impossible);
		}
	}

	private static String stageName() {
		return "_sqlapp_model_" + UUID.randomUUID().toString().replace("-", "");
	}

	@Override
	protected void execute(Connection connection, String sql, Map<String, Object> parameters) throws SQLException {
		ParametersContext context = new ParametersContext();
		context.putAll(parameters);
		try (var evaluated = SqlParser.getInstance().parse(dialect, sql).eval(context)) {
			prepareParameters(evaluated);
			try (var statement = evaluated.createStatement(connection)) {
				evaluated.setBind(statement);
				statement.execute();
				var warning = statement.getWarnings();
				if (warning != null)
					throw new ModelWarning(warning);
			}
		} catch (java.io.IOException failure) {
			throw new SQLException("Could not close model parameters", failure);
		}
	}
}
