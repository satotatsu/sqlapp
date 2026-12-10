/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-postgres.
 */
package com.sqlapp.data.db.dialect.postgres.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import com.sqlapp.data.db.datatype.DbDataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModelColumn;
import com.sqlapp.jdbc.bulk.AbstractMigrationModelExecutor;

/** PostgreSQL 9.5+ transactional model materialization. The Runner owns commits.
 * Results are frozen in a connection-local temporary table before validation.
 * Rebuilds use DROP RESTRICT, never table-name swaps or CASCADE.
 * Create one executor per run and call validateModels once with the selected set
 * before materializing it, as the shared Runner does.
 */
public final class PostgresMigrationModelExecutor extends AbstractMigrationModelExecutor {
	private Connection catalogConnection;
	private final Map<String, String> existingTypes = new java.util.HashMap<>();
	private final Map<String, String> fingerprints = new java.util.HashMap<>();
	private final Map<String, List<String>> contracts = new java.util.HashMap<>();
	private final Map<String, List<String>> primaryKeys = new java.util.HashMap<>();

	/**
	 * Table comment prefix and format version of the recorded lineage fingerprint.
	 */
	private static final String FINGERPRINT_PREFIX = "sqlapp-model:1:";

	/** Holds the model result while it is checked, so the query runs once. */
	private final String stageName = "sqlapp_model_" + java.util.UUID.randomUUID().toString().replace("-", "");
	private final String stageRelation = "pg_temp." + stageName;

	public PostgresMigrationModelExecutor(final Dialect dialect) {
		super(dialect);
	}

	/** Fixture text is independent of standard_conforming_strings. */
	@Override
	protected String literal(Object value) {
		if (value == null || value instanceof Number || value instanceof Boolean) return super.literal(value);
		return "E'" + value.toString().replace("\\", "\\\\").replace("'", "''") + "'";
	}

	@Override
	public String identifier(String name) {
		if (dialect.unQuote(name).getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 63)
			throw new IllegalArgumentException("PostgreSQL model identifiers must fit 63 UTF-8 bytes: " + name);
		return super.identifier(name);
	}

	@Override
	public void materialize(final Connection connection, final MigrationModel model, final String selectSql)
			throws SQLException {
		atomic(connection, () -> {
			existingType(connection, model);
			ensureSchema(connection, model);
			if (model.materialization() == MigrationModel.Materialization.VIEW) {
				if (model.hasDeclaredColumns()) throw new IllegalArgumentException("VIEW models cannot declare columns");
				dropOutput(connection, model);
				execute(connection, "CREATE VIEW " + relation(model) + " AS\n" + selectSql, model.parameters());
			} else if (model.hasDeclaredColumns()) {
				materializeDeclared(connection, model, relation(model), selectSql, model.parameters());
			} else {
				execute(connection, "CREATE TEMP TABLE " + stageName + " ON COMMIT DROP AS\n" + selectSql, model.parameters());
				resultTypes(connection);
				dropOutput(connection, model);
				execute(connection, "CREATE TABLE " + relation(model) + " AS SELECT * FROM " + stageRelation, Map.of());
				dropStage(connection);
			}
		});
		existingTypes.put(relation(model), model.materialization() == MigrationModel.Materialization.VIEW ? "VIEW" : "BASE TABLE");
		fingerprints.remove(relation(model));
		contracts.remove(relation(model));
		primaryKeys.remove(relation(model));
	}

	private void ensureSchema(Connection connection, MigrationModel model) throws SQLException {
		if (model.schemaName() != null)
			execute(connection, "CREATE SCHEMA IF NOT EXISTS " + identifier(model.schemaName()), Map.of());
	}

	@FunctionalInterface
	private interface Work { void run() throws SQLException; }

	private void atomic(Connection connection, Work work) throws SQLException {
		if (connection.getAutoCommit()) throw new IllegalArgumentException("PostgreSQL model execution requires a Runner-owned transaction");
		var savepoint = connection.setSavepoint();
		try {
			work.run();
		} catch (SQLException | RuntimeException failure) {
			try { connection.rollback(savepoint); } catch (SQLException cleanup) { failure.addSuppressed(cleanup); }
			try { connection.releaseSavepoint(savepoint); } catch (SQLException cleanup) { failure.addSuppressed(cleanup); }
			throw failure;
		}
		connection.releaseSavepoint(savepoint);
	}

	private void dropOutput(Connection connection, MigrationModel model) throws SQLException {
		String existing = existingType(connection, model);
		if (existing != null) {
			if (!existing.equals("VIEW") && !existing.equals("BASE TABLE"))
				throw new IllegalArgumentException("Unsupported model output relation: " + relation(model));
			execute(connection, "DROP " + (existing.equals("VIEW") ? "VIEW " : "TABLE ") + relation(model) + " RESTRICT", Map.of());
		}
	}

	/** One catalog query for the selected set; no per-column or per-index queries. */
	@Override
	public void validateModels(Connection connection, List<MigrationModel> models) throws SQLException {
		if (models.isEmpty()) return;
		for (var model : models) { relation(model); model.columns().forEach(c -> identifier(c.name())); }
		if (catalogConnection != connection) { existingTypes.clear(); fingerprints.clear(); contracts.clear(); primaryKeys.clear(); catalogConnection = connection; }
		for (var model : models) { existingTypes.put(relation(model), null); fingerprints.put(relation(model), null); }
		String names = models.stream().map(m -> "pg_catalog.to_regclass('" + relation(m).replace("'", "''") + "')")
				.collect(Collectors.joining(","));
		String sql = """
				SELECT c.relname, c.relkind, pg_catalog.obj_description(c.oid, 'pg_class'), (
				    c.relkind NOT IN ('r','v') OR c.relacl IS NOT NULL OR c.relrowsecurity
				    OR pg_catalog.pg_get_userbyid(c.relowner) <> current_user
				    OR EXISTS (SELECT 1 FROM pg_catalog.pg_depend d
				        WHERE d.refclassid='pg_catalog.pg_class'::regclass AND d.refobjid=c.oid
				          AND d.classid='pg_catalog.pg_rewrite'::regclass
				          AND d.objid NOT IN (SELECT oid FROM pg_catalog.pg_rewrite WHERE ev_class=c.oid))
				    OR EXISTS (SELECT 1 FROM pg_catalog.pg_constraint k
				        WHERE (k.confrelid=c.oid OR k.conrelid=c.oid) AND k.contype NOT IN ('p','n'))
				    OR EXISTS (SELECT 1 FROM pg_catalog.pg_index i WHERE i.indrelid=c.oid AND NOT i.indisprimary)
				    OR EXISTS (SELECT 1 FROM pg_catalog.pg_trigger t WHERE t.tgrelid=c.oid AND NOT t.tgisinternal)
				    OR EXISTS (SELECT 1 FROM pg_catalog.pg_attribute a WHERE a.attrelid=c.oid AND a.attacl IS NOT NULL)
				    OR EXISTS (SELECT 1 FROM pg_catalog.pg_attrdef a WHERE a.adrelid=c.oid)
				    OR EXISTS (SELECT 1 FROM pg_catalog.pg_policy p WHERE p.polrelid=c.oid)
				    OR EXISTS (SELECT 1 FROM pg_catalog.pg_depend d
				        JOIN pg_catalog.pg_class s ON s.oid=d.objid AND s.relkind='S'
				        WHERE d.classid='pg_catalog.pg_class'::regclass
				          AND d.refclassid='pg_catalog.pg_class'::regclass AND d.refobjid=c.oid)
				    OR EXISTS (SELECT 1 FROM pg_catalog.pg_rewrite r WHERE r.ev_class=c.oid AND r.rulename <> '_RETURN')
				    OR EXISTS (SELECT 1 FROM pg_catalog.pg_inherits h WHERE h.inhrelid=c.oid OR h.inhparent=c.oid)
				), (SELECT nspname FROM pg_catalog.pg_namespace WHERE oid=c.relnamespace),
				ARRAY(SELECT a.attname || ':' || pg_catalog.format_type(a.atttypid,a.atttypmod) || ':' || a.attnotnull::text
				      FROM pg_catalog.pg_attribute a
				      WHERE a.attrelid=c.oid AND a.attnum>0 AND NOT a.attisdropped ORDER BY a.attnum),
				ARRAY(SELECT a.attname::text FROM pg_catalog.pg_constraint k
				      JOIN pg_catalog.pg_attribute a ON a.attrelid=k.conrelid AND a.attnum=ANY(k.conkey)
				      WHERE k.conrelid=c.oid AND k.contype='p' ORDER BY a.attname)
				FROM pg_catalog.pg_class c WHERE c.oid IN (%s)
				""".formatted(names);

		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
			List<String> unsafe = new ArrayList<>();
			while (rows.next()) {
				String name = rows.getString(1), schema = rows.getString(5);
				if (rows.getBoolean(4)) unsafe.add(qualified(schema, name));
				for (var model : models) {
					if (model.name().equals(name) && (model.schemaName() == null || model.schemaName().equals(schema))) {
						existingTypes.put(relation(model), rows.getString(2).equals("v") ? "VIEW" : "BASE TABLE");
						fingerprints.put(relation(model), rows.getString(3));
						contracts.put(relation(model), java.util.Arrays.stream((String[]) rows.getArray(6).getArray()).map(this::canonicalType).toList());
						primaryKeys.put(relation(model), List.of((String[]) rows.getArray(7).getArray()));
					}
				}
			}
			if (!unsafe.isEmpty()) { existingTypes.clear(); fingerprints.clear(); contracts.clear(); primaryKeys.clear(); throw new IllegalArgumentException("Model outputs with dependencies, grants, extra constraints/indexes, triggers, rules, defaults/generated values, owned sequences, row policies/security, another owner or inheritance are unsupported: " + unsafe); }
		}
	}

	/** PostgreSQL utility statements (notably CREATE VIEW) need literal parameters.
	 * The JDBC driver's simple-query mode safely renders the existing typed binds. */
	@Override
	protected void execute(Connection connection, String sql, Map<String, Object> parameters) throws SQLException {
		var context = new com.sqlapp.data.parameter.ParametersContext();
		context.putAll(parameters);
		try (var evaluated = com.sqlapp.jdbc.sql.SqlParser.getInstance().parse(dialect, sql).eval(context)) {
			try (var statement = evaluated.createStatement(connection)) {
				evaluated.setBind(statement);
				statement.unwrap(org.postgresql.core.BaseStatement.class)
					.executeWithFlags(org.postgresql.core.QueryExecutor.QUERY_EXECUTE_AS_SIMPLE);
			}
		} catch (java.io.IOException failure) { throw new SQLException("Could not close model parameters", failure); }
	}

	@Override
	public IncrementalState incrementalState(final Connection connection, final MigrationModel model)
			throws SQLException {
		final String existing = existingType(connection, model);
		if (existing == null) {
			return new IncrementalState(false, null);
		}
		if (!"BASE TABLE".equalsIgnoreCase(existing)) {
			return new IncrementalState(true, null);
		}
		final String comment = fingerprints.get(relation(model));
		return new IncrementalState(true, comment != null && comment.startsWith(FINGERPRINT_PREFIX)
				&& comment.length() > FINGERPRINT_PREFIX.length() ? comment.substring(FINGERPRINT_PREFIX.length()) : null);
	}

	@Override
	public void materializeIncremental(Connection connection, MigrationModel model, String selectSql,
			boolean incremental, String fingerprint) throws SQLException {
		atomic(connection, () -> { existingType(connection, model); buildIncremental(connection, model, selectSql, incremental, fingerprint); });
		existingTypes.put(relation(model), "BASE TABLE");
		fingerprints.put(relation(model), FINGERPRINT_PREFIX + fingerprint);
		contracts.put(relation(model), expectedContract(model));
		primaryKeys.put(relation(model), keyNames(model).stream().sorted().toList());
	}

	/**
	 * Builds the table from all rows, or merges the new rows into it by primary
	 * key: NULL and duplicated keys and values that the declared types would change
	 * are rejected on the same staged rows that are merged. The lineage fingerprint
	 * is written as the table comment in the same transaction.
	 */
	private void buildIncremental(final Connection connection, final MigrationModel model, final String selectSql,
			final boolean incremental, final String fingerprint) throws SQLException {
		final String relation = relation(model);
		if (model.schemaName() != null) {
			execute(connection, "CREATE SCHEMA IF NOT EXISTS " + identifier(model.schemaName()), Map.of());
		}
		final Map<String, Object> parameters = new java.util.HashMap<>(model.parameters());
		parameters.put(MigrationModel.INCREMENTAL_PARAMETER, incremental);
		if (incremental) {
			if (!expectedContract(model).equals(contracts.get(relation)) || !new java.util.HashSet<>(keyNames(model)).equals(new java.util.HashSet<>(primaryKeys.getOrDefault(relation, List.of()))))
				throw new IllegalArgumentException("Existing PostgreSQL model columns or primary key changed; review and use fullRefresh: " + model.name());
			stage(connection, model, selectSql, parameters);
			try {
				checkKeys(connection, model);
				execute(connection, upsert(model, relation), Map.of());
			} catch (final SQLException | RuntimeException e) {
				dropStageAfter(connection, e);
				throw e;
			}
			dropStage(connection);
		} else {
			materializeDeclared(connection, model, relation, selectSql, parameters);
		}
		execute(connection,
				"COMMENT ON TABLE " + relation + " IS '" + (FINGERPRINT_PREFIX + fingerprint).replace("'", "''") + "'",
				Map.of());
	}

	/** Stages the query result once and checks its columns and conversions. */
	private void stage(final Connection connection, final MigrationModel model, final String selectSql,
			final Map<String, Object> parameters) throws SQLException {
		execute(connection,
				"CREATE TEMP TABLE " + stageName + " ON COMMIT DROP AS\nSELECT * FROM (\n" + selectSql + "\n) AS model_result",
				parameters);
		try {
			final Map<String, String> resultTypes = resultTypes(connection);
			checkResultColumns(model, new ArrayList<>(resultTypes.keySet()));
			checkLosslessConversion(connection, model, resultTypes);
		} catch (final SQLException | RuntimeException e) {
			dropStageAfter(connection, e);
			throw e;
		}
	}

	/** Rejects NULL and duplicated primary keys among the staged rows. */
	private void checkKeys(final Connection connection, final MigrationModel model) throws SQLException {
		final List<String> keys = model.primaryKey().stream().map(key -> model.columns().stream().filter(c -> c.name().equalsIgnoreCase(key)).findFirst().orElseThrow().name()).map(this::identifier).toList();
		final String keyList = String.join(", ", keys);
		final String sql = "SELECT (SELECT count(*) FROM " + stageRelation + " WHERE "
				+ keys.stream().map(key -> key + " IS NULL").collect(Collectors.joining(" OR "))
				+ "), (SELECT count(*) FROM (SELECT " + keyList + " FROM " + stageRelation + " WHERE "
				+ keys.stream().map(key -> key + " IS NOT NULL").collect(Collectors.joining(" AND ")) + " GROUP BY "
				+ keyList + " HAVING count(*) > 1) AS duplicated)";
		try (var statement = connection.createStatement(); var resultSet = statement.executeQuery(sql)) {
			resultSet.next();
			final long nulls = resultSet.getLong(1);
			final long duplicated = resultSet.getLong(2);
			if (nulls > 0 || duplicated > 0) {
				throw new IllegalArgumentException(
						"New rows of incremental model " + model.name() + " cannot be merged by primary key "
								+ model.primaryKey() + ": " + nulls + " rows with a NULL key, " + duplicated
								+ " duplicated keys. Make the model SQL return one row per key.");
			}
		}
	}

	private String upsert(final MigrationModel model, final String relation) {
		final String columns = model.columns().stream().map(column -> identifier(column.name()))
				.collect(Collectors.joining(", "));
		final List<String> updates = model.columns().stream()
				.filter(column -> model.primaryKey().stream().noneMatch(key -> key.equalsIgnoreCase(column.name())))
				.map(column -> identifier(column.name()) + " = EXCLUDED." + identifier(column.name())).toList();
		return "INSERT INTO " + relation + " (" + columns + ")\nSELECT " + columns + " FROM " + stageRelation
				+ "\nON CONFLICT ("
				+ model.primaryKey().stream().map(key -> model.columns().stream().filter(c -> c.name().equalsIgnoreCase(key)).findFirst().orElseThrow().name()).map(this::identifier).collect(Collectors.joining(", ")) + ") DO "
				+ (updates.isEmpty() ? "NOTHING" : "UPDATE SET " + String.join(", ", updates));
	}

	private void dropStageAfter(final Connection connection, final Exception failure) {
		// A failed statement can abort the transaction; keep the original error.
		try {
			dropStage(connection);
		} catch (final SQLException dropFailure) {
			failure.addSuppressed(dropFailure);
		}
	}

	private void materializeDeclared(final Connection connection, final MigrationModel model, final String relation,
			final String selectSql, final Map<String, Object> parameters) throws SQLException {
		// The query runs once; the checked rows are the inserted rows.
		stage(connection, model, selectSql, parameters);
		try {
			dropOutput(connection, model);
			createTable(connection, model);
			final String columns = model.columns().stream().map(column -> identifier(column.name()))
					.collect(Collectors.joining(", "));
			execute(connection, "INSERT INTO " + relation + " (" + columns + ")\nSELECT " + columns + " FROM " + stageRelation,
					Map.of());
		} catch (final SQLException | RuntimeException e) {
			dropStageAfter(connection, e);
			throw e;
		}
		dropStage(connection);
	}

	private void dropStage(final Connection connection) throws SQLException {
		execute(connection, "DROP TABLE IF EXISTS " + stageRelation, Map.of());
	}

	/** Column names and PostgreSQL types of the staged query result, in order. */
	private Map<String, String> resultTypes(final Connection connection) throws SQLException {
		final Map<String, String> types = new LinkedHashMap<>();
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(
				"SELECT attname, pg_catalog.format_type(atttypid, atttypmod) FROM pg_catalog.pg_attribute WHERE attrelid = '" + stageRelation + "'::regclass AND attnum > 0 AND NOT attisdropped ORDER BY attnum")) {
			while (rows.next()) types.put(rows.getString(1), rows.getString(2));
		}
		// Before PostgreSQL 10, CTAS can persist untyped string/NULL expressions
		// as the pseudo-type unknown. Its ordinary cast to text is not executable.
		// Convert only these staged columns through their text I/O functions;
		// the original SELECT and its volatile expressions are never evaluated again.
		final List<String> unknown = types.entrySet().stream()
				.filter(entry -> "unknown".equals(entry.getValue())).map(Map.Entry::getKey).toList();
		if (!unknown.isEmpty()) {
			final String alterations = unknown.stream().map(name -> "ALTER COLUMN " + identifier(name)
					+ " TYPE text USING pg_catalog.textin(pg_catalog.unknownout(" + identifier(name) + "))")
					.collect(Collectors.joining(", "));
			execute(connection, "ALTER TABLE " + stageRelation + " " + alterations, Map.of());
			unknown.forEach(name -> types.put(name, "text"));
		}
		return types;
	}

	/**
	 * Fails when casting a value to its declared type would change it: rounding,
	 * truncation, overflow or a failed conversion. A value is kept when casting it
	 * to the declared type and back gives the same value. Only counts are reported,
	 * never the values.
	 */
	private void checkLosslessConversion(final Connection connection, final MigrationModel model,
			final Map<String, String> resultTypes) throws SQLException {
		final List<MigrationModelColumn> checked = new ArrayList<>();
		final List<String> sourceTypes = new ArrayList<>();
		final StringBuilder sql = new StringBuilder("SELECT ");
		for (final MigrationModelColumn column : model.columns()) {
			final String sourceType = resultTypes.entrySet().stream()
					.filter(entry -> entry.getKey().equals(column.name())).map(Map.Entry::getValue)
					.findFirst().orElseThrow();
			final String declaredType = type(model, column);
			if (sourceType.equalsIgnoreCase(declaredType) && !column.dataType().isCharacter() && !column.dataType().isBinary()) {
				continue;
			}
			final String name = identifier(column.name());
			final String cast = "CAST(" + name + " AS " + declaredType + ")";
			sql.append(checked.isEmpty() ? "" : ", ").append("count(*) FILTER (WHERE ").append(name)
					.append(" IS NOT NULL AND (")
					.append((column.dataType().isCharacter() || column.dataType().isBinary()) && column.length() != null ? "length(" + name + ") > " + column.length() + " OR " : "").append(cast).append(" IS NULL OR CAST(").append(cast)
					.append(" AS ").append(sourceType).append(") IS DISTINCT FROM ").append(name).append("))");
			checked.add(column);
			sourceTypes.add(sourceType);
		}
		if (checked.isEmpty()) {
			return;
		}
		sql.append(" FROM ").append(stageRelation);
		final List<String> failures = new ArrayList<>();
		try (var statement = connection.createStatement(); var resultSet = statement.executeQuery(sql.toString())) {
			resultSet.next();
			for (int i = 0; i < checked.size(); i++) {
				final long count = resultSet.getLong(i + 1);
				if (count > 0) {
					failures.add(checked.get(i).name() + " (" + count + " rows, " + sourceTypes.get(i) + " to "
							+ checked.get(i).typeText() + ")");
				}
			}
		}
		if (!failures.isEmpty()) {
			throw new IllegalArgumentException("Model " + model.name()
					+ " has values that change or fail when cast to the declared type: " + String.join(", ", failures)
					+ ". Convert them explicitly in the model SQL, for example with ROUND or CAST.");
		}
	}

	private List<String> keyNames(MigrationModel model) {
		return model.primaryKey().stream().map(key -> model.columns().stream()
				.filter(c -> c.name().equalsIgnoreCase(key)).findFirst().orElseThrow().name()).toList();
	}

	private String canonicalType(String definition) {
		int separator = definition.indexOf(':');
		String name = separator < 0 ? "" : definition.substring(0, separator + 1);
		String value = separator < 0 ? definition : definition.substring(separator + 1);
		return name + value.toLowerCase(java.util.Locale.ROOT).replace("character varying", "varchar")
				.replace("character(", "char(").replace("decimal", "numeric")
				.replace("int4", "integer").replaceAll("^int:", "integer:")
				.replace("int8", "bigint").replace("int2", "smallint").replace("float4", "real")
				.replaceAll("timestamp(\\(\\d+\\))? without time zone", "timestamp$1").replaceAll("time(\\(\\d+\\))? without time zone", "time$1")
				.replaceAll("timestamp(\\(\\d+\\))? with time zone", "timestamptz$1").replaceAll("time(\\(\\d+\\))? with time zone", "timetz$1")
				.replace(" ", "");
	}

	private List<String> expectedContract(MigrationModel model) {
		return model.columns().stream().map(c -> canonicalType(c.name() + ":" + type(model, c) + ":" + c.notNull())).toList();
	}

	private void createTable(Connection connection, MigrationModel model) throws SQLException {
		var table = new com.sqlapp.data.schemas.Table(model.name()).setSchemaName(model.schemaName());
		table.setDialect(dialect);
		for (var column : model.columns()) {
			table.getColumns().add(new com.sqlapp.data.schemas.Column(column.name()).setDataType(column.dataType())
					.setLength(column.length()).setScale(column.scale()).setNullable(!column.notNull()));
		}
		if (!model.primaryKey().isEmpty())
			table.getConstraints().addPrimaryKeyConstraint("sqlapp_model_pk_" + java.util.UUID.randomUUID().toString().replace("-", ""),
					keyNames(model).toArray(String[]::new));
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setCreateIfNotExists(false);
		registry.getOptions().setSetSearchPathToSchema(false);
		for (var operation : registry.createSql(table, com.sqlapp.data.db.sql.SqlType.CREATE))
			execute(connection, operation.getSqlText(), Map.of());
	}

	private String type(final MigrationModel model, final MigrationModelColumn column) {
		final DbDataType<?> type = dialect.getDbDataTypes().getDbType(column.dataType(), column.length());
		if (type == null) {
			throw new IllegalArgumentException("PostgreSQL has no type for " + column.typeText() + " of column "
					+ column.name() + " in model " + model.name());
		}
		// Match the SQL factory's default length/precision/scale resolution exactly.
		Long size = column.length();
		if (type instanceof com.sqlapp.data.db.datatype.LengthProperties<?> lengths)
			size = lengths.getLength(size);
		else if (type instanceof com.sqlapp.data.db.datatype.PrecisionProperties<?> precision)
			size = precision.getPrecision(size).longValue();
		Integer scale = column.scale();
		if (type instanceof com.sqlapp.data.db.datatype.ScaleProperties<?> scales)
			scale = scales.getScale(scale);
		final String definition = type.getColumCreateDefinition(size, scale);
		if (definition.contains("$")) {
			throw new IllegalArgumentException("Specify the precision of " + column.typeText() + " for column "
					+ column.name() + " in model " + model.name());
		}
		return definition;
	}

	private static void checkResultColumns(final MigrationModel model, final List<String> actual) {
		final List<String> missing = new ArrayList<>();
		for (final MigrationModelColumn column : model.columns()) {
			if (actual.stream().noneMatch(label -> label.equals(column.name()))) {
				missing.add(column.name());
			}
		}
		final List<String> undeclared = actual.stream()
				.filter(label -> model.columns().stream().noneMatch(column -> column.name().equals(label)))
				.toList();
		final List<String> duplicates = actual.stream()
				.filter(label -> actual.stream().filter(other -> other.equals(label)).count() > 1).distinct()
				.toList();
		if (!missing.isEmpty() || !undeclared.isEmpty() || !duplicates.isEmpty()) {
			throw new IllegalArgumentException("Query columns of model " + model.name()
					+ " do not match the declared columns." + (missing.isEmpty() ? "" : " Missing: " + missing + ".")
					+ (undeclared.isEmpty() ? "" : " Not declared: " + undeclared + ".")
					+ (duplicates.isEmpty() ? "" : " Duplicated: " + duplicates + "."));
		}
	}

	private String existingType(final Connection connection, final MigrationModel model) throws SQLException {
		if (catalogConnection != connection || !existingTypes.containsKey(relation(model))) validateModels(connection, List.of(model));
		return existingTypes.get(relation(model));
	}

}
