/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseNativeBinaryCodec;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseTypes;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlSplitter;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.jdbc.sql.BindParameter;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModelColumn;
import com.sqlapp.data.schemas.migration.MigrationModelUnitTest;
import com.sqlapp.jdbc.bulk.AbstractMigrationModelExecutor;

/**
 * Builds isolated stages and publishes one relation at a time in an Atomic
 * database.
 */
public final class ClickHouseMigrationModelExecutor extends AbstractMigrationModelExecutor {
	private static final String FINGERPRINT_PREFIX = "sqlapp-clickhouse-model:1:";

	private record ObjectState(String uuid, String engine, String ddlFingerprint) {
	}

	private record Stage(String name, String qualified, String createdUuid) {
	}

	public ClickHouseMigrationModelExecutor(Dialect dialect) {
		super(dialect);
	}

	@Override
	public boolean supportsTransactions() {
		return false;
	}

	@Override
	public String describeFailure(SQLException failure) {
		return failure instanceof ClickHouseModelPublicationException ? failure.getMessage()
				: com.sqlapp.jdbc.bulk.MigrationModelFailures.category(failure, null);
	}

	@Override
	public String identifier(String name) {
		return dialect.quote(name);
	}

	@Override
	public void prepareParameters(com.sqlapp.jdbc.sql.SqlParameterCollection evaluated) {
		List<String> expressions = evaluated.getBindParameters().stream().flatMap(holder -> holder.stream())
				.map(this::parameterExpression).toList();
		if (!expressions.isEmpty())
			evaluated.setSqlHandler((table, kind, text) -> ClickHouseSqlSplitter.bindExpressions(text, expressions));
	}

	private String parameterExpression(BindParameter parameter) {
		Object value = parameter.getValue();
		DataType hint = parameter.getDataType();
		String expression;
		if (value instanceof java.math.BigDecimal decimal
				&& (hint == null || hint == DataType.DECIMAL || hint == DataType.NUMERIC)) {
			expression = "toDecimal256(?," + decimalScale(decimal) + ")";
			value = decimal.toPlainString();
		} else if (value instanceof java.math.BigInteger integer && hint == null) {
			expression = "CAST(? AS " + integerType(integer) + ")";
			value = integer.toString();
		} else if (value instanceof Float && (hint == null || hint == DataType.REAL)) {
			expression = "toFloat32(?)";
			value = value.toString();
		} else if (value instanceof Double && (hint == null || hint == DataType.DOUBLE)) {
			expression = "toFloat64(?)";
			value = value.toString();
		} else if (value instanceof byte[] bytes && (hint == null || hint.isBinary())) {
			expression = "unhex(?)";
			value = java.util.HexFormat.of().formatHex(bytes);
		} else
			return "?";
		parameter.setValue(value);
		parameter.setDataType(DataType.VARCHAR);
		return expression;
	}

	@Override
	public void validateModels(Connection connection, List<MigrationModel> models) throws SQLException {
		if (!connection.getAutoCommit())
			throw new IllegalArgumentException("ClickHouse models require auto-commit");
		Map<String, String> databases = new LinkedHashMap<>();
		String current = null;
		try (var statement = connection.createStatement();
				var rs = statement.executeQuery("SELECT name, engine, currentDatabase() FROM system.databases")) {
			while (rs.next()) {
				databases.put(rs.getString(1), rs.getString(2));
				current = rs.getString(3);
			}
		}
		for (MigrationModel model : models) {
			String database = model.schemaName() == null ? current : model.schemaName();
			String engine = databases.get(database);
			if (engine != null && !engine.equals("Atomic"))
				throw new IllegalArgumentException(
						"ClickHouse model publication requires an Atomic database: " + database + " uses " + engine);
			for (MigrationModelColumn column : model.columns())
				type(column);
		}
		if (models.isEmpty())
			return;
		var schemas = new LinkedHashSet<String>();
		var names = new LinkedHashSet<String>();
		for (var model : models) {
			schemas.add(model.schemaName() == null ? current : model.schemaName());
			names.add(model.name());
		}
		String sql = "SELECT database, name, engine, length(dependencies_table) FROM system.tables WHERE database IN ("
				+ placeholders(schemas.size()) + ") AND name IN (" + placeholders(names.size()) + ")";
		try (var statement = connection.prepareStatement(sql)) {
			int parameter = 1;
			for (String schema : schemas)
				statement.setString(parameter++, schema);
			for (String name : names)
				statement.setString(parameter++, name);
			try (var rs = statement.executeQuery()) {
				while (rs.next()) {
					String schema = rs.getString(1), name = rs.getString(2), engine = rs.getString(3);
					for (var model : models)
						if (model.name().equals(name)
								&& schema.equals(model.schemaName() == null ? current : model.schemaName())) {
							validateExisting(model, engine);
							if (rs.getLong(4) != 0)
								throw new IllegalArgumentException(
										"Model publication requires no dependent materialized views: " + schema + "."
												+ name + "; resolve dependencies explicitly before rebuilding");
						}
				}
			}
		}
		try (var statement = connection
				.prepareStatement("SELECT database,`table` FROM system.row_policies WHERE database IN ("
						+ placeholders(schemas.size()) + ") AND `table` IN (" + placeholders(names.size()) + ")")) {
			int parameter = 1;
			for (String schema : schemas)
				statement.setString(parameter++, schema);
			for (String name : names)
				statement.setString(parameter++, name);
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					String schema = rows.getString(1), name = rows.getString(2);
					for (var model : models)
						if (model.name().equals(name)
								&& schema.equals(model.schemaName() == null ? current : model.schemaName()))
							throw new IllegalArgumentException("Model publication does not support row policies: "
									+ schema + "." + name + "; review the policies explicitly before rebuilding");
				}
			}
		}
	}

	private static String placeholders(int size) {
		return String.join(",", java.util.Collections.nCopies(size, "?"));
	}

	private void validateExisting(MigrationModel model, String engine) {
		boolean view = model.materialization() == MigrationModel.Materialization.VIEW;
		if (view ? !engine.equals("View") : !engine.equals("MergeTree"))
			throw new IllegalArgumentException("Model " + model.name() + " cannot replace existing " + engine
					+ "; explicitly remove or rename the incompatible relation first");
	}

	@Override
	public void materialize(Connection connection, MigrationModel model, String selectSql) throws SQLException {
		if (model.isIncremental())
			throw new IllegalArgumentException(
					"Use materializeIncremental with a lineage fingerprint for " + model.name());
		materialize(connection, model, selectSql, false, null);
	}

	@Override
	public IncrementalState incrementalState(Connection connection, MigrationModel model) throws SQLException {
		try (var statement = connection.prepareStatement(
				"SELECT engine, comment FROM system.tables WHERE database = coalesce(?, currentDatabase()) AND name = ?")) {
			statement.setString(1, model.schemaName());
			statement.setString(2, model.name());
			try (var rs = statement.executeQuery()) {
				if (!rs.next())
					return new IncrementalState(false, null);
				String comment = rs.getString(2);
				return new IncrementalState(true,
						rs.getString(1).equals("MergeTree") && comment != null && comment.startsWith(FINGERPRINT_PREFIX)
								? comment.substring(FINGERPRINT_PREFIX.length())
								: null);
			}
		}
	}

	@Override
	public void materializeIncremental(Connection connection, MigrationModel model, String selectSql,
			boolean incremental, String fingerprint) throws SQLException {
		if (!model.isIncremental() || fingerprint == null || !fingerprint.matches("sha256:[0-9a-f]{64}"))
			throw new IllegalArgumentException(
					"ClickHouse incremental builds require an incremental model and a lineage fingerprint");
		IncrementalState state = incrementalState(connection, model);
		if (incremental && (!state.exists() || !fingerprint.equals(state.fingerprint())))
			throw new IllegalArgumentException(
					"ClickHouse model lineage changed; use fullRefresh to rebuild " + model.name());
		materialize(connection, model, selectSql, incremental, fingerprint);
	}

	private void materialize(Connection connection, MigrationModel model, String selectSql, boolean incremental,
			String fingerprint) throws SQLException {
		validateModels(connection, List.of(model));
		String database = model.schemaName();
		if (database == null) {
			try (var statement = connection.createStatement();
					var rs = statement.executeQuery("SELECT currentDatabase()")) {
				rs.next();
				database = rs.getString(1);
			}
		}
		Schema schema = new Schema(database);
		schema.getSpecifics().put("clickhouse.database.engine", "Atomic");
		for (var operation : dialect.createSqlFactoryRegistry().createSql(schema, SqlType.CREATE))
			execute(connection, operation.getSqlText(), Map.of());
		String target = qualified(database, model.name());
		ObjectState original = inspect(connection, database, List.of(model.name())).get(model.name());
		var stages = new LinkedHashMap<String, Stage>();
		String stage = registerStage(database, "_sqlapp_model_" + UUID.randomUUID().toString().replace("-", ""),
				stages);
		Throwable failure = null;
		boolean publicationAttempted = false, published = false;
		try {
			boolean view = model.materialization() == MigrationModel.Materialization.VIEW;
			Map<String, Object> parameters = new LinkedHashMap<>(model.parameters());
			if (model.isIncremental())
				parameters.put(MigrationModel.INCREMENTAL_PARAMETER, incremental);
			execute(connection, "CREATE " + (view ? "VIEW " : "TABLE ") + stage
					+ (view ? " AS\n" : " ENGINE = MergeTree ORDER BY tuple() AS\n") + selectSql, parameters);
			rememberStage(connection, database, stages, stage);
			if (model.hasDeclaredColumns()) {
				Map<String, String> sourceTypes = validateRows(connection, model, stage);
				String typedName = "_sqlapp_model_" + UUID.randomUUID().toString().replace("-", "");
				String typed = registerStage(database, typedName, stages);
				Table table = new Table(typedName).setSchemaName(database);
				table.setDialect(dialect);
				if (fingerprint != null)
					table.setRemarks(FINGERPRINT_PREFIX + fingerprint);
				for (var column : model.columns()) {
					table.getColumns().add(new Column(column.name()).setDataType(column.dataType())
							.setLength(column.length()).setScale(column.scale()).setNullable(!column.notNull()));
				}
				if (!model.primaryKey().isEmpty())
					table.getSpecifics().put("clickhouse.order_by", "tuple("
							+ keyNames(model).stream().map(this::identifier).collect(Collectors.joining(",")) + ")");
				var registry = dialect.createSqlFactoryRegistry();
				registry.getOptions().setCreateIfNotExists(false);
				for (var operation : registry.createSql(table, SqlType.CREATE))
					execute(connection, operation.getSqlText(), Map.of());
				rememberStage(connection, database, stages, typed);
				List<String> values = model
						.columns().stream().map(column -> "accurateCast("
								+ castInput(column, sourceTypes.get(column.name())) + ", " + text(type(column)) + ")")
						.toList();
				execute(connection, "INSERT INTO " + typed + " SELECT " + String.join(",", values) + " FROM " + stage,
						Map.of());
				stage = typed;
				if (incremental) {
					Map<String, String> existingTypes = validateRows(connection, model, target);
					for (var column : model.columns())
						if (!existingTypes.get(column.name()).replace(" ", "").equals(type(column).replace(" ", "")))
							throw new IllegalArgumentException(
									"Existing model schema changed; use fullRefresh: " + model.name());
					String mergedName = "_sqlapp_model_" + UUID.randomUUID().toString().replace("-", "");
					String merged = registerStage(database, mergedName, stages);
					// Native structure copying preserves indexes, projections and physical
					// clauses that the portable model column contract does not describe.
					execute(connection, "CREATE TABLE " + merged + " AS " + target, Map.of());
					rememberStage(connection, database, stages, merged);
					execute(connection,
							"ALTER TABLE " + merged + " MODIFY COMMENT " + text(FINGERPRINT_PREFIX + fingerprint),
							Map.of());
					String columns = model.columns().stream().map(column -> identifier(column.name()))
							.collect(Collectors.joining(","));
					String keys = keyNames(model).stream().map(this::identifier).collect(Collectors.joining(","));
					String left = model.primaryKey().size() == 1 ? keys : "(" + keys + ")";
					execute(connection,
							"INSERT INTO " + merged + " (" + columns + ") SELECT " + columns + " FROM " + target
									+ " WHERE " + left + " NOT IN (SELECT " + keys + " FROM " + typed
									+ ") UNION ALL SELECT " + columns + " FROM " + typed,
							Map.of());
					stage = merged;
				}
			}
			Stage prepared = stages.get(stage);
			// Dependencies and policies can appear while the SELECT is being built.
			validateModels(connection, List.of(model));
			var before = inspect(connection, database, List.of(model.name(), prepared.name()));
			if (!java.util.Objects.equals(original, before.get(model.name())))
				throw new IllegalStateException(
						"Model target identity or structure changed during build; review and rebuild " + model.name());
			if (before.get(prepared.name()) == null
					|| !java.util.Objects.equals(prepared.createdUuid(), before.get(prepared.name()).uuid()))
				throw new IllegalStateException("Model staging identity changed before publication: " + stage);
			boolean exists = original != null;
			if (exists)
				validateExisting(model, original.engine());
			publicationAttempted = true;
			execute(connection,
					exists ? "EXCHANGE TABLES " + stage + " AND " + target : "RENAME TABLE " + stage + " TO " + target,
					Map.of());
			var after = inspect(connection, database, List.of(model.name(), prepared.name()));
			if (after.get(model.name()) == null || !prepared.createdUuid().equals(after.get(model.name()).uuid())
					|| (exists
							? after.get(prepared.name()) == null
									|| !original.uuid().equals(after.get(prepared.name()).uuid())
							: after.containsKey(prepared.name())))
				throw new SQLException("Model publication ownership could not be verified");
			published = true;
		} catch (SQLException | RuntimeException | Error e) {
			failure = e;
			if (publicationAttempted && !published && !(e instanceof Error))
				throw new ClickHouseModelPublicationException(
						details(ClickHouseModelPublicationException.State.UNCERTAIN, target, original, stage, stages,
								retained(stages)),
						e);
			throw e;
		} finally {
			// An unacknowledged EXCHANGE can leave the old live model under the stage
			// name. Never clean any stage after an uncertain publication.
			if (!publicationAttempted || published) {
				var remaining = new ArrayList<ClickHouseModelPublicationException.RetainedStage>();
				SQLException cleanup = cleanupStages(connection, database, stages, stage, published ? original : null,
						remaining);
				if (cleanup != null) {
					var recovery = new ClickHouseModelPublicationException(
							details(published ? ClickHouseModelPublicationException.State.PUBLISHED_CLEANUP_FAILED
									: ClickHouseModelPublicationException.State.NOT_PUBLISHED_RETAINED, target,
									original, stage, stages, remaining),
							failure == null || failure instanceof Error ? cleanup : failure);
					if (failure != null)
						recovery.addSuppressed(cleanup);
					if (failure instanceof Error)
						failure.addSuppressed(recovery);
					else
						throw recovery;
				}
			}
		}
	}

	private String registerStage(String database, String name, Map<String, Stage> stages) {
		String sqlName = qualified(database, name);
		stages.put(sqlName, new Stage(name, sqlName, null));
		return sqlName;
	}

	private void rememberStage(Connection connection, String database, Map<String, Stage> stages, String name)
			throws SQLException {
		Stage stage = stages.get(name);
		ObjectState current = inspect(connection, database, List.of(stage.name())).get(stage.name());
		if (current == null)
			throw new SQLException("Created model stage could not be inspected");
		stages.put(name, new Stage(stage.name(), name, current.uuid()));
	}

	/**
	 * Inspects a set in one query. Per-DDL calls guard object ownership, not
	 * catalog-reader traversal.
	 */
	private Map<String, ObjectState> inspect(Connection connection, String database, List<String> names)
			throws SQLException {
		var result = new LinkedHashMap<String, ObjectState>();
		try (var statement = connection.prepareStatement(
				"SELECT name,toString(uuid),engine,create_table_query FROM system.tables WHERE database=? AND name IN ("
						+ placeholders(names.size()) + ")")) {
			statement.setString(1, database);
			for (int i = 0; i < names.size(); i++)
				statement.setString(i + 2, names.get(i));
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					String uuid = rows.getString(2);
					if (uuid == null || uuid.equals("00000000-0000-0000-0000-000000000000"))
						throw new SQLException("Model publication requires persistent Atomic table UUIDs");
					result.put(rows.getString(1),
							new ObjectState(uuid, rows.getString(3),
									com.sqlapp.util.MessageDigests.SHA256.checksumAsString(
											rows.getString(4).getBytes(java.nio.charset.StandardCharsets.UTF_8))));
				}
			}
		}
		return result;
	}

	private SQLException cleanupStages(Connection connection, String database, Map<String, Stage> stages,
			String publishingStage, ObjectState exchanged,
			List<ClickHouseModelPublicationException.RetainedStage> remaining) {
		Map<String, ObjectState> actual;
		try {
			actual = inspect(connection, database, stages.values().stream().map(Stage::name).toList());
		} catch (SQLException | RuntimeException failure) {
			remaining.addAll(retained(stages));
			return new SQLException("Cannot inspect model staging ownership before cleanup", failure);
		}
		SQLException problem = null;
		for (Stage stage : stages.values()) {
			ObjectState object = actual.get(stage.name());
			if (object == null)
				continue;
			String expected = exchanged != null && stage.qualified().equals(publishingStage) ? exchanged.uuid()
					: stage.createdUuid();
			try {
				if (expected == null || !expected.equals(object.uuid()))
					throw new SQLException("Model stage UUID changed; cleanup refused");
				execute(connection, "DROP TABLE " + stage.qualified() + " SYNC", Map.of());
			} catch (SQLException | RuntimeException failure) {
				remaining.add(new ClickHouseModelPublicationException.RetainedStage(stage.qualified(),
						stage.createdUuid(), object.uuid()));
				if (problem == null)
					problem = new SQLException("Some model stages were retained after cleanup failure", failure);
				else
					problem.addSuppressed(failure);
			}
		}
		return problem;
	}

	private List<ClickHouseModelPublicationException.RetainedStage> retained(Map<String, Stage> stages) {
		return stages.values().stream()
				.map(stage -> new ClickHouseModelPublicationException.RetainedStage(stage.qualified(),
						stage.createdUuid(), null))
				.toList();
	}

	private ClickHouseModelPublicationException.Details details(ClickHouseModelPublicationException.State state,
			String target, ObjectState original, String publishingStage, Map<String, Stage> stages,
			List<ClickHouseModelPublicationException.RetainedStage> retained) {
		boolean attempted = state != ClickHouseModelPublicationException.State.NOT_PUBLISHED_RETAINED;
		return new ClickHouseModelPublicationException.Details(state, target, original == null ? null : original.uuid(),
				attempted ? stages.get(publishingStage).createdUuid() : null, attempted ? publishingStage : null,
				retained);
	}

	private record Rule(String description, String condition) {
	}

	private Map<String, String> validateRows(Connection connection, MigrationModel model, String stage)
			throws SQLException {
		Map<String, String> sources = new LinkedHashMap<>();
		try (var statement = connection.createStatement(); var rs = statement.executeQuery("DESCRIBE TABLE " + stage)) {
			while (rs.next())
				sources.put(rs.getString(1), rs.getString(2));
		}
		if (!sources.keySet()
				.equals(new LinkedHashSet<>(model.columns().stream().map(MigrationModelColumn::name).toList())))
			throw new IllegalArgumentException(
					"Model " + model.name() + " SELECT columns must exactly match the declared column names");
		List<Rule> rules = new ArrayList<>();
		for (var column : model.columns()) {
			String name = identifier(column.name()), target = type(column), source = sources.get(column.name());
			boolean stringSource = stringSource(source);
			if (column.dataType().isBinary() && !stringSource)
				throw new IllegalArgumentException(
						"Binary model columns require a binary/string SELECT expression: " + column.name());
			String converted = "accurateCastOrNull(" + castInput(column, source) + "," + text(target) + ")";
			if (column.notNull())
				rules.add(new Rule(column.name() + " NOT NULL", "isNull(" + name + ")"));
			if (keyNames(model).contains(column.name())
					&& (column.dataType() == com.sqlapp.data.db.datatype.DataType.REAL
							|| column.dataType() == com.sqlapp.data.db.datatype.DataType.DOUBLE))
				rules.add(new Rule(column.name() + " finite key", "NOT isFinite(" + name + ")"));
			if (column.dataType().isCharacter())
				rules.add(new Rule(column.name() + " UTF-8", "NOT isValidUTF8(" + converted + ")"));
			if (stringSource && (column.dataType().isCharacter() || column.dataType().isBinary()))
				rules.add(
						new Rule(column.name() + " byte preservation", "hex(" + converted + ") != hex(" + name + ")"));
			if (column.length() != null && (column.dataType().isCharacter() || column.dataType().isBinary())) {
				String length = column.dataType().isCharacter() ? "lengthUTF8" : "length";
				rules.add(new Rule(column.name() + " length", length + "(" + converted + ") > " + column.length()));
			}
			if (!source.equals(target)) {
				String back = "accurateCastOrNull(" + converted + "," + text(source) + ")";
				rules.add(new Rule(column.name() + " lossless conversion",
						"isNotNull(" + name + ") AND (isNull(" + converted + ") OR isNull(" + back
								+ ") OR formatRow('RowBinary',assumeNotNull(" + back
								+ ")) != formatRow('RowBinary',assumeNotNull(" + name + ")) )"));
			}
		}
		if (!rules.isEmpty()) {
			String sql = "SELECT "
					+ rules.stream().map(rule -> "countIf(" + rule.condition() + ")").collect(Collectors.joining(","))
					+ " FROM " + stage;
			try (var statement = connection.createStatement(); var rs = statement.executeQuery(sql)) {
				rs.next();
				List<String> failures = new ArrayList<>();
				for (int i = 0; i < rules.size(); i++)
					if (rs.getLong(i + 1) != 0)
						failures.add(rules.get(i).description());
				if (!failures.isEmpty())
					throw new IllegalArgumentException("Model " + model.name() + " failed: "
							+ String.join(", ", failures) + ". Convert values explicitly in the model SELECT.");
			}
		}
		if (!model.primaryKey().isEmpty()) {
			String keys = keyNames(model).stream().map(this::identifier).collect(Collectors.joining(","));
			try (var statement = connection.createStatement();
					var rs = statement.executeQuery("SELECT count() FROM (SELECT " + keys + " FROM " + stage
							+ " GROUP BY " + keys + " HAVING count() > 1)")) {
				rs.next();
				if (rs.getLong(1) != 0)
					throw new IllegalArgumentException("Duplicate logical model keys: " + model.name());
			}
		}
		return sources;
	}

	private List<String> keyNames(MigrationModel model) {
		return model
				.primaryKey().stream().map(key -> model.columns().stream()
						.filter(column -> column.name().equalsIgnoreCase(key)).findFirst().orElseThrow().name())
				.toList();
	}

	private boolean stringSource(String type) {
		String base = ClickHouseTypes.scalarType(type);
		return base.equals("String") || base.equals("FixedString");
	}

	private String castInput(MigrationModelColumn column, String sourceType) {
		String name = identifier(column.name());
		// Casting FixedString directly to String strips its trailing zero bytes.
		return (column.dataType().isCharacter() || column.dataType().isBinary()) && stringSource(sourceType)
				? "unhex(hex(" + name + "))"
				: name;
	}

	private String type(MigrationModelColumn column) {
		var type = dialect.getDbDataTypes().getDbType(column.dataType(), column.length());
		if (type == null)
			throw new IllegalArgumentException("ClickHouse does not support model column type " + column.typeText());
		String nativeType = type.getColumCreateDefinition(column.length(), column.scale());
		if (nativeType.contains("$"))
			throw new IllegalArgumentException("Specify a complete model column type: " + column.typeText());
		return column.notNull() ? nativeType : "Nullable(" + nativeType + ")";
	}

	private static String text(String value) {
		return ClickHouseNativeBinaryCodec.literal(value);
	}

	private static int decimalScale(java.math.BigDecimal decimal) {
		int scale = Math.max(0, decimal.scale());
		if (scale > 76 || decimal.precision() + Math.max(0, -decimal.scale()) > 76)
			throw new IllegalArgumentException("ClickHouse decimal value exceeds Decimal256 precision");
		return scale;
	}

	private static String integerType(java.math.BigInteger integer) {
		if (integer.bitLength() > (integer.signum() < 0 ? 255 : 256))
			throw new IllegalArgumentException("ClickHouse integer value exceeds 256-bit range");
		return integer.bitLength() > 255 ? "UInt256" : "Int256";
	}

	@Override
	protected String literal(Object value) {
		if (value instanceof String || value instanceof Character)
			return text(value.toString());
		if (value instanceof java.math.BigDecimal decimal) {
			return "toDecimal256(" + text(decimal.toPlainString()) + "," + decimalScale(decimal) + ")";
		}
		if (value instanceof java.math.BigInteger integer) {
			return "CAST(" + text(integer.toString()) + " AS " + integerType(integer) + ")";
		}
		if (value instanceof Float || value instanceof Double)
			return (value instanceof Float ? "toFloat32(" : "toFloat64(") + text(value.toString()) + ")";
		return super.literal(value);
	}

	@Override
	public String fixtureRelation(MigrationModelUnitTest.Fixture fixture) {
		if (fixture.sql() != null)
			return "(" + fixture.sql().strip() + ")";
		List<String> rows = new ArrayList<>();
		for (var row : fixture.rows()) {
			List<String> values = new ArrayList<>();
			for (int i = 0; i < fixture.columns().size(); i++)
				values.add(literal(row.get(i)) + " AS " + identifier(fixture.columns().get(i)));
			rows.add("SELECT " + String.join(",", values));
		}
		if (rows.isEmpty())
			rows.add("SELECT " + fixture.columns().stream().map(name -> "NULL AS " + identifier(name))
					.collect(Collectors.joining(",")) + " WHERE 0");
		return "(" + String.join(" UNION ALL ", rows) + ")";
	}
}
