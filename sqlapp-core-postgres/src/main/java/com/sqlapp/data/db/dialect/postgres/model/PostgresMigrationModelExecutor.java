/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-postgres.
 */
package com.sqlapp.data.db.dialect.postgres.model;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;

import com.sqlapp.data.db.datatype.DbDataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModelColumn;
import com.sqlapp.data.schemas.migration.MigrationTreeStep;
import com.sqlapp.jdbc.bulk.AbstractMigrationModelExecutor;
import com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings;
import com.sqlapp.jdbc.bulk.MigrationModelTransactionEvidence;

/**
 * PostgreSQL 10+ model materialization inside a Runner-owned transaction
 * (sqlapp Transform 1a).
 * <ul>
 * <li>Every output carries a management marker, written once when sqlapp
 * creates it: the model, its resolved schema and relation, and for incremental
 * models the lineage fingerprint. An existing relation without a matching
 * marker is never taken over.</li>
 * <li>A compatible existing table keeps the relation, its indexes, grants,
 * comments and dependent views; only its rows are replaced, by TRUNCATE
 * (default) or DELETE, from the result frozen in a temporary stage. A changed
 * structure, an incompatible view and a kind change are rejected unless
 * {@link MigrationModelExecutionSettings#rebuildStructure()} is set; unsupported
 * table features are always rejected.</li>
 * <li>A structural rebuild (Transform 1b) drops the output without CASCADE,
 * after dropping the selected managed views that depend on it, deepest first.
 * Every model is then built in plan order, so dropped views are recreated when
 * their turn comes. Any other dependent object refuses the rebuild; objects
 * sqlapp does not recreate are reported by {@link #reviewModels} and in
 * {@link #buildNote}.</li>
 * <li>{@link #beginRun} sets {@code lock_timeout} for the transaction (3
 * seconds by default) and takes a transaction advisory lock per output, so
 * sqlapp runs that write the same outputs exclude each other across connections
 * and machines. Other programs are not stopped.</li>
 * <li>{@link #transactionEvidence} reports the top-level transaction ID and the
 * query that looks up its outcome after a lost commit acknowledgement.</li>
 * </ul>
 * Create one executor per run, as the shared Runner does.
 */
public class PostgresMigrationModelExecutor extends AbstractMigrationModelExecutor {

	/** First key of the output locks, reserved for sqlapp Transform ("SQLT"). */
	public static final int LOCK_KEY = 0x53514C54;

	/** Default {@code lock_timeout} of a run. */
	public static final Duration DEFAULT_LOCK_TIMEOUT = Duration.ofSeconds(3);

	/** Prefix and format version of the management marker comment. */
	static final String MARKER_PREFIX = "sqlapp-transform:1";

	/** What the catalog says about an existing output relation. */
	private record Output(char kind, String schema, String name, String comment, List<String> unsafe,
			List<String> contract, List<String> columnTypes, List<String> primaryKey, boolean owner,
			boolean canTruncate, boolean canDelete, boolean canInsert) {
	}

	/** Parsed management marker. */
	record Marker(String model, String schema, String relation, String lineage) {
		String text() {
			return text(MARKER_PREFIX);
		}

		String text(String prefix) {
			return prefix + " model=" + encode(model) + " schema=" + encode(schema) + " relation=" + encode(relation)
					+ (lineage == null ? "" : " lineage=" + encode(lineage));
		}

		/** @return the marker, or null when the comment is not one of this format */
		static Marker parse(String comment) {
			return parse(comment, MARKER_PREFIX);
		}

		static Marker parse(String comment, String prefix) {
			if (comment == null || !comment.startsWith(prefix + " "))
				return null;
			Map<String, String> values = new HashMap<>();
			for (String part : comment.substring(prefix.length() + 1).split(" ")) {
				int eq = part.indexOf('=');
				if (eq <= 0 || values.put(part.substring(0, eq), decode(part.substring(eq + 1))) != null)
					return null;
			}
			if (!values.keySet().stream().allMatch(k -> List.of("model", "schema", "relation", "lineage").contains(k))
					|| values.get("model") == null || values.get("schema") == null || values.get("relation") == null)
				return null;
			return new Marker(values.get("model"), values.get("schema"), values.get("relation"), values.get("lineage"));
		}
	}

	private static String encode(String value) {
		return URLEncoder.encode(value, StandardCharsets.UTF_8);
	}

	private static String decode(String value) {
		try {
			return URLDecoder.decode(value, StandardCharsets.UTF_8);
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	private Connection catalogConnection;
	/** Existing outputs by relation expression; a mapped null means none exists. */
	private final Map<String, Output> outputs = new HashMap<>();
	private Connection runConnection;
	private MigrationModelExecutionSettings settings = MigrationModelExecutionSettings.DEFAULT;
	private long lockTimeoutMillis = DEFAULT_LOCK_TIMEOUT.toMillis();
	private String currentSchema;
	/** Whether this run, or this review, may rebuild outputs. */
	private boolean rebuildAllowed;
	/** Rebuilds known from the catalog: relation expression to reason. */
	private final Map<String, String> knownRebuilds = new LinkedHashMap<>();
	/** Selected models by resolved "schema\0name"; set by {@link #beginRun}. */
	private final Map<String, MigrationModel> selected = new HashMap<>();
	/** Relation expressions of the models built so far in this run. */
	private final java.util.Set<String> built = new HashSet<>();
	/** Written tables of each tree step, in delete order (children first). */
	private final Map<String, List<String>> stepTables = new HashMap<>();
	/** Notes of the builds that changed more than rows. */
	private final Map<String, String> notes = new HashMap<>();

	/** Holds the model result while it is checked, so the query runs once. */
	private final String stageName = "sqlapp_model_" + java.util.UUID.randomUUID().toString().replace("-", "");
	private final String stageRelation = "pg_temp." + stageName;

	public PostgresMigrationModelExecutor(final Dialect dialect) {
		super(dialect);
	}

	/** Product-specific ownership; PostgreSQL keeps its existing marker format. */
	protected String managementMarkerPrefix() {
		return MARKER_PREFIX;
	}

	/** Product-specific checks without changing caller transaction ownership. */
	protected void validateExecutionConnection(Connection connection) throws SQLException {
	}

	/**
	 * Engines without DDL savepoints rely on rollback of the entire Runner
	 * transaction.
	 */
	protected boolean useModelSavepoints() {
		return true;
	}

	/**
	 * Whether structural rebuilds are supported. Only PostgreSQL itself is
	 * verified; a product built on this executor must verify transactional DROP
	 * and CREATE on its engine before it overrides this.
	 */
	protected boolean supportsStructuralRebuild() {
		return getClass() == PostgresMigrationModelExecutor.class;
	}

	/** Safe default for AUTO; distributed descendants may require DELETE. */
	protected MigrationModelExecutionSettings.Replacement defaultReplacement() {
		return MigrationModelExecutionSettings.Replacement.TRUNCATE;
	}

	/** Output ownership comment expression for relation alias c. */
	protected String outputCommentSql() {
		return "pg_catalog.obj_description(c.oid, 'pg_class')";
	}

	/**
	 * Additional predicate for output attribute alias a, relation c and namespace
	 * n.
	 */
	protected String visibleOutputAttributePredicate() {
		return "";
	}

	/** Resolved settings, available to product-specific transaction evidence. */
	protected final MigrationModelExecutionSettings executionSettings() {
		return settings;
	}

	protected final long lockTimeoutMillis() {
		return lockTimeoutMillis;
	}

	protected final String currentSchema() {
		return currentSchema;
	}

	protected String stageRelation() {
		return stageRelation;
	}

	protected String createStageSql(String selectSql) {
		return "CREATE TEMP TABLE " + stageName + " ON COMMIT DROP AS\n" + selectSql;
	}

	/** Native stage column projection, excluding any engine-internal columns. */
	protected String stageColumnsSql() {
		return "SELECT attname, pg_catalog.format_type(atttypid, atttypmod) FROM pg_catalog.pg_attribute WHERE attrelid = '"
				+ stageRelation() + "'::regclass AND attnum > 0 AND NOT attisdropped ORDER BY attnum";
	}

	/** Override only when the engine cannot represent PostgreSQL output locking. */
	protected void lockOutput(Connection connection, int key) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("SELECT pg_advisory_xact_lock(?, ?)")) {
			statement.setInt(1, LOCK_KEY);
			statement.setInt(2, key);
			statement.executeQuery().close();
		}
	}

	/** Fixture text is independent of standard_conforming_strings. */
	@Override
	protected String literal(Object value) {
		if (value == null || value instanceof Number || value instanceof Boolean)
			return super.literal(value);
		return "E'" + value.toString().replace("\\", "\\\\").replace("'", "''") + "'";
	}

	@Override
	public String identifier(String name) {
		if (dialect.unQuote(name).getBytes(StandardCharsets.UTF_8).length > 63)
			throw new IllegalArgumentException("PostgreSQL model identifiers must fit 63 UTF-8 bytes: " + name);
		return super.identifier(name);
	}

	/**
	 * After {@link #beginRun}, a model without a schema is qualified with the
	 * current schema resolved there, the schema its lock key is derived from, so
	 * that no other relation on the search_path, such as a temporary table of the
	 * same name, is written instead.
	 */
	@Override
	public String relation(MigrationModel model) {
		if (model.schemaName() == null && currentSchema != null)
			return qualified(currentSchema, model.name());
		return super.relation(model);
	}

	// ---------------------------------------------------------------- run

	@Override
	public void beginRun(Connection connection, List<MigrationModel> models, MigrationModelExecutionSettings settings)
			throws SQLException {
		beginRun(connection, models, List.of(), settings);
	}

	/**
	 * Whether tree steps are supported. Only PostgreSQL itself is verified; a
	 * product built on this executor must verify it before it overrides this.
	 */
	@Override
	public boolean supportsTreeSteps() {
		return getClass() == PostgresMigrationModelExecutor.class;
	}

	@Override
	public void beginRun(Connection connection, List<MigrationModel> models, List<MigrationTreeStep> steps,
			MigrationModelExecutionSettings settings) throws SQLException {
		if (!steps.isEmpty() && !supportsTreeSteps())
			throw new IllegalArgumentException("Tree steps are not supported on " + dialect.getProductName() + " yet");
		if (connection.getAutoCommit())
			throw new IllegalArgumentException("PostgreSQL model execution requires a Runner-owned transaction");
		int major = connection.getMetaData().getDatabaseMajorVersion();
		if (major < 10)
			throw new IllegalArgumentException(
					"sqlapp Transform on PostgreSQL requires PostgreSQL 10 or later; the server is "
							+ connection.getMetaData().getDatabaseProductVersion());
		validateExecutionConnection(connection);
		if (settings.rebuildStructure() && !supportsStructuralRebuild())
			throw new IllegalArgumentException("Structural rebuilds (rebuildStructure) are not supported on "
					+ dialect.getProductName() + " yet");
		this.settings = settings.replacement() == MigrationModelExecutionSettings.Replacement.AUTO
				? new MigrationModelExecutionSettings(defaultReplacement(), settings.lockTimeout(),
						settings.rebuildStructure())
				: settings;
		rebuildAllowed = settings.rebuildStructure();
		selected.clear();
		built.clear();
		notes.clear();
		Duration timeout = settings.lockTimeout() == null ? DEFAULT_LOCK_TIMEOUT : settings.lockTimeout();
		lockTimeoutMillis = millis(timeout);
		try (PreparedStatement statement = connection
				.prepareStatement("SELECT set_config('lock_timeout', ?, true), current_schema()")) {
			statement.setString(1, lockTimeoutMillis + "ms");
			try (var rows = statement.executeQuery()) {
				rows.next();
				currentSchema = rows.getString(2);
			}
		}
		if (currentSchema == null && models.stream().anyMatch(m -> m.schemaName() == null))
			throw new IllegalArgumentException(
					"Models without a schema need a current schema; set search_path or give the model a schema");
		// One deterministic order for every run, so that two runs cannot deadlock.
		TreeSet<Integer> keys = new TreeSet<>();
		Map<Integer, List<String>> names = new HashMap<>();
		for (MigrationModel model : models) {
			String schema = model.schemaName() == null ? currentSchema : dialect.unQuote(model.schemaName());
			selected.put(schema + "\u0000" + dialect.unQuote(model.name()), model);
			int key = lockKey(schema, dialect.unQuote(model.name()));
			keys.add(key);
			names.computeIfAbsent(key, k -> new ArrayList<>()).add(qualified(schema, model.name()));
		}
		// The tables written by tree steps join the same locks, in the same order.
		for (MigrationTreeStep step : steps) {
			for (MigrationTreeStep.TableName table : step.writes()) {
				String schema = table.schemaName() == null ? currentSchema : dialect.unQuote(table.schemaName());
				if (schema == null)
					throw new IllegalArgumentException("Step " + step.name() + " writes " + table
							+ " without a schema and the connection has no current schema");
				int key = lockKey(schema, dialect.unQuote(table.tableName()));
				keys.add(key);
				names.computeIfAbsent(key, k -> new ArrayList<>()).add(qualified(schema, table.tableName()));
			}
		}
		for (int key : keys) {
			try {
				lockOutput(connection, key);
			} catch (SQLException e) {
				if ("55P03".equals(e.getSQLState()))
					throw new IllegalStateException("Another sqlapp Transform run writes " + names.get(key)
							+ "; its lock was not released within lock_timeout " + lockTimeoutMillis
							+ "ms. Run again after it ends.", e);
				throw e;
			}
		}
		// Check the outputs again under the locks, and plan every known rebuild before
		// the first change.
		catalogConnection = null;
		validateModels(connection, models);
		for (String relation : knownRebuilds.keySet())
			rebuildPlan(connection, relation, false).requireAllowed();
		stepTables.clear();
		for (MigrationTreeStep step : steps)
			stepTables.put(step.name(), checkStepTables(connection, step, models));
		runConnection = connection;
	}

	@Override
	public List<String> reviewModels(Connection connection, List<MigrationModel> models,
			MigrationModelExecutionSettings settings) throws SQLException {
		if (settings.rebuildStructure() && !supportsStructuralRebuild())
			throw new IllegalArgumentException("Structural rebuilds (rebuildStructure) are not supported on "
					+ dialect.getProductName() + " yet");
		boolean previous = rebuildAllowed;
		rebuildAllowed = settings.rebuildStructure();
		try {
			catalogConnection = null;
			validateModels(connection, models);
			List<String> lines = new ArrayList<>();
			for (var rebuild : knownRebuilds.entrySet()) {
				RebuildPlan plan = rebuildPlan(connection, rebuild.getKey(), true);
				plan.requireAllowed();
				lines.add(plan.describe(rebuild.getValue()));
			}
			return lines;
		} finally {
			rebuildAllowed = previous;
			catalogConnection = null;
			outputs.clear();
			knownRebuilds.clear();
		}
	}

	@Override
	public String buildNote(MigrationModel model) {
		return notes.get(relation(model));
	}

	/**
	 * Second key of an output lock: the first four bytes of the SHA-256 of the
	 * resolved schema and relation names. A collision only makes two runs wait for
	 * each other.
	 */
	static int lockKey(String schema, String name) {
		try {
			byte[] hash = MessageDigest.getInstance("SHA-256")
					.digest((schema + "\u0000" + name).getBytes(StandardCharsets.UTF_8));
			return ((hash[0] & 0xFF) << 24) | ((hash[1] & 0xFF) << 16) | ((hash[2] & 0xFF) << 8) | (hash[3] & 0xFF);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	/**
	 * Whole milliseconds rounded up, so that a positive time never becomes 0 (no
	 * limit).
	 */
	static long millis(Duration value) {
		long millis = value.toMillis();
		return value.minusMillis(millis).isZero() ? millis : millis + 1;
	}

	@Override
	public MigrationModelTransactionEvidence transactionEvidence(Connection connection) throws SQLException {
		int major = connection.getMetaData().getDatabaseMajorVersion();
		String sql = major >= 13 ? "SELECT pg_current_xact_id()::text, current_setting('server_version')"
				: "SELECT txid_current()::text, current_setting('server_version')";
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
			rows.next();
			String id = rows.getString(1);
			String type = major >= 13 ? "xid8" : "bigint";
			String query = major >= 13 ? "SELECT pg_xact_status('" + id + "'::xid8)"
					: "SELECT txid_status(" + id + "::bigint)";
			return new MigrationModelTransactionEvidence(dialect.getProductName(), rows.getString(2), id, type, query,
					settings.replacement(), lockTimeoutMillis);
		}
	}

	/**
	 * {@code pg_xact_status(xid8)} on PostgreSQL 13 or later, otherwise
	 * {@code txid_status(bigint)}. The ID is checked and bound, never spliced.
	 */
	@Override
	public String transactionStatus(Connection connection, MigrationModelTransactionEvidence evidence)
			throws SQLException {
		if (evidence == null || evidence.transactionId() == null || !evidence.transactionId().matches("\\d{1,20}")
				|| !("xid8".equals(evidence.transactionIdType()) || "bigint".equals(evidence.transactionIdType())))
			throw new UnsupportedOperationException("The evidence names no PostgreSQL top-level transaction ID.");
		boolean xid8 = "xid8".equals(evidence.transactionIdType());
		if (xid8 && connection.getMetaData().getDatabaseMajorVersion() < 13)
			throw new UnsupportedOperationException("An xid8 transaction ID needs PostgreSQL 13 or later to look up.");
		try (PreparedStatement statement = connection.prepareStatement(
				xid8 ? "SELECT pg_catalog.pg_xact_status(?::xid8)" : "SELECT pg_catalog.txid_status(?::bigint)")) {
			statement.setString(1, evidence.transactionId());
			try (var rows = statement.executeQuery()) {
				rows.next();
				return rows.getString(1);
			}
		}
	}

	private void requireRun(Connection connection) throws SQLException {
		if (connection.getAutoCommit())
			throw new IllegalArgumentException("PostgreSQL model execution requires a Runner-owned transaction");
		if (runConnection != connection)
			throw new IllegalStateException(
					"Call beginRun on this connection before building PostgreSQL models; it takes the output locks");
		validateExecutionConnection(connection);
	}

	// ---------------------------------------------------------------- catalog

	/** One catalog query for the selected set; read-only. */
	@Override
	public void validateModels(Connection connection, List<MigrationModel> models) throws SQLException {
		validateStorage(models);
		if (models.isEmpty())
			return;
		validateExecutionConnection(connection);
		for (var model : models) {
			relation(model);
			model.columns().forEach(c -> identifier(c.name()));
		}
		if (catalogConnection != connection) {
			outputs.clear();
			catalogConnection = connection;
		}
		for (var model : models)
			outputs.put(relation(model), null);
		String sql = outputCatalogSql(connection, models);
		readOutputs(connection, models, sql);
	}

	/**
	 * Native catalog projection; overrides must retain column order and safety
	 * checks. The last column is current_schema(), against which models without a
	 * schema are resolved.
	 */
	protected String outputCatalogSql(Connection connection, List<MigrationModel> models) throws SQLException {
		int major = connection.getMetaData().getDatabaseMajorVersion();
		// A model without a schema is created in current_schema(), and its lock key
		// is derived from that schema; look it up only there, never elsewhere on
		// the search_path.
		String names = models.stream()
				.map(m -> m.schemaName() == null
						? "pg_catalog.to_regclass(pg_catalog.quote_ident(pg_catalog.current_schema()) || '.' || '"
								+ identifier(m.name()).replace("'", "''") + "')"
						: "pg_catalog.to_regclass('" + relation(m).replace("'", "''") + "')")
				.collect(Collectors.joining(","));
		String sql = """
				SELECT c.relname, c.relkind::text, %s, n.nspname,
				pg_catalog.array_remove(ARRAY[
				    CASE WHEN EXISTS (SELECT 1 FROM pg_catalog.pg_constraint k WHERE k.confrelid=c.oid AND k.contype='f')
				        THEN 'a foreign key that references it' END,
				    CASE WHEN EXISTS (SELECT 1 FROM pg_catalog.pg_trigger t WHERE t.tgrelid=c.oid AND NOT t.tgisinternal)
				        THEN 'triggers' END,
				    CASE WHEN EXISTS (SELECT 1 FROM pg_catalog.pg_rewrite r WHERE r.ev_class=c.oid AND r.rulename <> '_RETURN')
				        THEN 'rules' END,
				    CASE WHEN c.relrowsecurity OR EXISTS (SELECT 1 FROM pg_catalog.pg_policy p WHERE p.polrelid=c.oid)
				        THEN 'row security or policies' END,
				    CASE WHEN c.relispartition OR EXISTS (SELECT 1 FROM pg_catalog.pg_inherits h WHERE h.inhrelid=c.oid OR h.inhparent=c.oid)
				        THEN 'inheritance or partitions' END,
				    CASE WHEN EXISTS (SELECT 1 FROM pg_catalog.pg_attribute a WHERE a.attrelid=c.oid AND a.attnum>0
				        AND NOT a.attisdropped AND (a.attidentity <> ''%s))
				        THEN 'identity or generated columns' END,
				    CASE WHEN EXISTS (SELECT 1 FROM pg_catalog.pg_depend d
				        JOIN pg_catalog.pg_class s ON s.oid=d.objid AND s.relkind='S'
				        WHERE d.classid='pg_catalog.pg_class'::regclass
				          AND d.refclassid='pg_catalog.pg_class'::regclass AND d.refobjid=c.oid)
				        THEN 'owned sequences' END
				]::text[], NULL),
				ARRAY(SELECT a.attname || ':' || pg_catalog.format_type(a.atttypid,a.atttypmod) || ':' || a.attnotnull::text
				      FROM pg_catalog.pg_attribute a
				      WHERE a.attrelid=c.oid AND a.attnum>0 AND NOT a.attisdropped %s ORDER BY a.attnum),
				ARRAY(SELECT a.attname::text FROM pg_catalog.pg_constraint k
				      JOIN pg_catalog.pg_attribute a ON a.attrelid=k.conrelid AND a.attnum=ANY(k.conkey)
				      WHERE k.conrelid=c.oid AND k.contype='p' %s ORDER BY a.attname),
				pg_catalog.pg_has_role(current_user, c.relowner, 'USAGE'),
				pg_catalog.has_table_privilege(c.oid, 'TRUNCATE'), pg_catalog.has_table_privilege(c.oid, 'DELETE'),
				pg_catalog.has_table_privilege(c.oid, 'INSERT'), pg_catalog.current_schema()
				FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid=c.relnamespace WHERE c.oid IN (%s)
				"""
				.formatted(outputCommentSql(), major >= 12 ? " OR a.attgenerated <> ''" : "",
						visibleOutputAttributePredicate(), visibleOutputAttributePredicate(), names);
		return sql;
	}

	private void readOutputs(Connection connection, List<MigrationModel> models, String sql) throws SQLException {
		List<String> problems = new ArrayList<>();
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
			while (rows.next()) {
				String name = rows.getString(1), schema = rows.getString(4);
				List<String> columns = List.of((String[]) rows.getArray(6).getArray());
				Output output = new Output(rows.getString(2).charAt(0), schema, name, rows.getString(3),
						List.of((String[]) rows.getArray(5).getArray()),
						columns.stream().map(this::canonicalType).toList(),
						columns.stream().map(c -> canonicalType(c.substring(0, c.lastIndexOf(':')))).toList(),
						List.of((String[]) rows.getArray(7).getArray()), rows.getBoolean(8), rows.getBoolean(9),
						rows.getBoolean(10), rows.getBoolean(11));
				for (var model : models) {
					if (model.name().equals(name) && (model.schemaName() == null ? schema.equals(rows.getString(12))
							: model.schemaName().equals(schema)))
						outputs.put(relation(model), output);
				}
			}
		}
		for (var model : models) {
			knownRebuilds.remove(relation(model));
			Output output = outputs.get(relation(model));
			if (output == null)
				continue;
			String problem = problem(model, output);
			if (problem != null)
				problems.add(problem);
		}
		if (!problems.isEmpty()) {
			outputs.clear();
			knownRebuilds.clear();
			catalogConnection = null;
			throw new IllegalArgumentException(
					"Existing outputs cannot be used by sqlapp Transform; nothing was changed:" + problems.stream()
							.map(p -> System.lineSeparator() + "  " + p).collect(Collectors.joining()));
		}
	}

	/** Why an existing output must not be changed, or null. */
	private String problem(MigrationModel model, Output output) {
		String where = qualified(output.schema(), output.name());
		if (output.kind() != 'r' && output.kind() != 'v')
			return where + " is not a plain table or view (relkind " + output.kind() + ")";
		Marker marker = Marker.parse(output.comment(), managementMarkerPrefix());
		if (marker == null)
			return where + " exists but was not created by sqlapp Transform (no management marker)."
					+ " Keep, move or drop it after review; it is never taken over automatically";
		if (!marker.model().equals(model.name()) || !marker.schema().equals(output.schema())
				|| !marker.relation().equals(output.name()))
			return where + " carries the marker of " + qualified(marker.schema(), marker.relation()) + " (model "
					+ marker.model() + "); a renamed or moved output is not taken over";
		if (!output.unsafe().isEmpty())
			return where + " has " + String.join(", ", output.unsafe())
					+ ", which sqlapp Transform does not support yet";
		boolean view = model.materialization() == MigrationModel.Materialization.VIEW;
		String rebuild = null;
		if (view != (output.kind() == 'v'))
			rebuild = "it is a " + (output.kind() == 'v' ? "view" : "table") + " but model " + model.name()
					+ " builds a " + (view ? "view" : "table");
		else if (!view && model.hasDeclaredColumns() && !sameStructure(model, output))
			rebuild = "its columns or primary key differ from the declaration of model " + model.name();
		if (rebuild == null)
			return null;
		if (rebuildAllowed) {
			knownRebuilds.put(relation(model), rebuild);
			return null;
		}
		return where + ": " + rebuild + "; " + REBUILD_HINT;
	}

	private static final String REBUILD_HINT = "set rebuildStructure to drop and recreate it, after reviewing what"
			+ " the rebuild loses";

	private boolean sameStructure(MigrationModel model, Output output) {
		return expectedContract(model).equals(output.contract())
				&& new java.util.HashSet<>(keyNames(model)).equals(new java.util.HashSet<>(output.primaryKey()));
	}

	private Output output(Connection connection, MigrationModel model) throws SQLException {
		if (catalogConnection != connection || !outputs.containsKey(relation(model)))
			validateModels(connection, List.of(model));
		return outputs.get(relation(model));
	}

	// ---------------------------------------------------------------- build

	@Override
	public void materialize(final Connection connection, final MigrationModel model, final String selectSql)
			throws SQLException {
		requireRun(connection);
		Output output = output(connection, model);
		atomic(connection, () -> {
			if (model.materialization() == MigrationModel.Materialization.VIEW) {
				if (model.hasDeclaredColumns())
					throw new IllegalArgumentException("VIEW models cannot declare columns");
				buildView(connection, model, output, selectSql);
			} else if (model.hasDeclaredColumns()) {
				stage(connection, model, selectSql, model.parameters());
				fill(connection, model, output, null);
			} else {
				execute(connection, createStageSql(selectSql), model.parameters());
				Map<String, String> types = resultTypes(connection);
				Output existing = output;
				if (existing != null && existing.kind() == 'v') {
					rebuild(connection, model, existing);
					existing = null;
				} else if (existing != null) {
					List<String> staged = types.entrySet().stream()
							.map(e -> canonicalType(e.getKey() + ":" + e.getValue())).toList();
					if (!staged.equals(existing.columnTypes())) {
						String reason = "model " + model.name() + " returns columns " + staged + " but its table has "
								+ existing.columnTypes();
						if (!rebuildAllowed)
							throw new IllegalArgumentException(relation(model) + ": " + reason + "; " + REBUILD_HINT);
						knownRebuilds.put(relation(model), reason);
						rebuild(connection, model, existing);
						existing = null;
					}
				}
				if (existing == null) {
					createSchema(connection, model);
					execute(connection, "CREATE TABLE " + relation(model) + " AS SELECT * FROM " + stageRelation(),
							Map.of());
					writeMarker(connection, model, "TABLE", null);
				} else {
					replaceRows(connection, model, existing, new ArrayList<>(types.keySet()));
				}
				dropStage(connection);
			}
		});
		outputs.remove(relation(model));
		built.add(relation(model));
	}

	@Override
	public IncrementalState incrementalState(final Connection connection, final MigrationModel model)
			throws SQLException {
		Output output = output(connection, model);
		if (output == null)
			return new IncrementalState(false, null);
		Marker marker = Marker.parse(output.comment(), managementMarkerPrefix());
		return new IncrementalState(true, output.kind() == 'r' && marker != null ? marker.lineage() : null);
	}

	@Override
	public void materializeIncremental(Connection connection, MigrationModel model, String selectSql,
			boolean incremental, String fingerprint) throws SQLException {
		requireRun(connection);
		Output output = output(connection, model);
		atomic(connection, () -> {
			final Map<String, Object> parameters = new HashMap<>(model.parameters());
			parameters.put(MigrationModel.INCREMENTAL_PARAMETER, incremental);
			stage(connection, model, selectSql, parameters);
			if (incremental) {
				if (output == null)
					throw new IllegalStateException(
							"Incremental model " + model.name() + " has no table to merge into");
				if (knownRebuilds.containsKey(relation(model)))
					throw new IllegalStateException("Incremental model " + model.name() + " needs a structural rebuild ("
							+ knownRebuilds.get(relation(model)) + "); run with fullRefresh to rebuild it from all rows");
				checkKeys(connection, model);
				execute(connection, upsert(model, relation(model)), Map.of());
				dropStage(connection);
			} else {
				fill(connection, model, output, fingerprint);
			}
		});
		outputs.remove(relation(model));
		built.add(relation(model));
	}

	/**
	 * Creates the table from the staged rows, or replaces the rows of the
	 * compatible existing table. The marker is written on creation and, for an
	 * incremental model, rewritten only when its lineage changes.
	 */
	private void fill(Connection connection, MigrationModel model, Output output, String lineage) throws SQLException {
		final List<String> columns = model.columns().stream().map(MigrationModelColumn::name).toList();
		if (output != null && knownRebuilds.containsKey(relation(model))) {
			rebuild(connection, model, output);
			output = null;
		}
		if (output == null) {
			createSchema(connection, model);
			createTable(connection, model);
			insertStaged(connection, model, columns);
			writeMarker(connection, model, "TABLE", lineage);
		} else {
			if (lineage != null) {
				Marker marker = Marker.parse(output.comment(), managementMarkerPrefix());
				if (!lineage.equals(marker.lineage()) && !output.owner())
					throw new IllegalArgumentException("Recording the new lineage of incremental model " + model.name()
							+ " updates the comment of " + relation(model) + ", which needs its owner's privileges"
							+ "; run as the owner or a member of the owning role");
				if (lineage.equals(marker.lineage()))
					lineage = null;
			}
			replaceRows(connection, model, output, columns);
			if (lineage != null)
				writeMarker(connection, model, "TABLE", lineage);
		}
		dropStage(connection);
	}

	private void replaceRows(Connection connection, MigrationModel model, Output output, List<String> columns)
			throws SQLException {
		boolean truncate = settings.replacement() == MigrationModelExecutionSettings.Replacement.TRUNCATE;
		if (truncate ? !output.canTruncate() : !output.canDelete())
			throw new IllegalArgumentException(
					"Replacing the rows of " + relation(model) + " needs the " + (truncate ? "TRUNCATE" : "DELETE")
							+ " privilege" + (truncate ? "; grant it or choose the DELETE replacement" : ""));
		if (!output.canInsert())
			throw new IllegalArgumentException(
					"Replacing the rows of " + relation(model) + " needs the INSERT privilege");
		requireNoReferencingForeignKey(connection, model);
		execute(connection, truncate ? "TRUNCATE TABLE ONLY " + relation(model) + " CONTINUE IDENTITY RESTRICT"
				: "DELETE FROM ONLY " + relation(model), Map.of());
		insertStaged(connection, model, columns);
	}

	/**
	 * Checks again, just before the rows are removed, that no foreign key
	 * references the table. The advisory lock does not stop other sessions from
	 * adding one after {@link #beginRun} checked, and DELETE would then cascade or
	 * fail on it.
	 */
	private void requireNoReferencingForeignKey(Connection connection, MigrationModel model) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT EXISTS (SELECT 1 FROM pg_catalog.pg_constraint WHERE confrelid = ?::regclass AND contype = 'f')")) {
			statement.setString(1, relation(model));
			try (var rows = statement.executeQuery()) {
				rows.next();
				if (rows.getBoolean(1))
					throw new IllegalArgumentException(relation(model) + " is now referenced by a foreign key, added"
							+ " after the run checked it; sqlapp Transform does not replace the rows of a referenced"
							+ " table, and the run is rolled back");
			}
		}
	}

	private void insertStaged(Connection connection, MigrationModel model, List<String> columns) throws SQLException {
		String list = columns.stream().map(this::identifier).collect(Collectors.joining(", "));
		execute(connection,
				"INSERT INTO " + relation(model) + " (" + list + ")\nSELECT " + list + " FROM " + stageRelation(),
				Map.of());
	}

	private void buildView(Connection connection, MigrationModel model, Output output, String selectSql)
			throws SQLException {
		if (output != null && output.kind() != 'v') {
			rebuild(connection, model, output);
			output = null;
		}
		if (output == null) {
			createSchema(connection, model);
			execute(connection, "CREATE VIEW " + relation(model) + " AS\n" + selectSql, model.parameters());
			writeMarker(connection, model, "VIEW", null);
			return;
		}
		if (!output.owner())
			throw new IllegalArgumentException("Replacing view " + relation(model) + " needs its owner's privileges");
		// A failed replacement aborts the transaction; keep it usable for a rebuild.
		var savepoint = rebuildAllowed ? connection.setSavepoint() : null;
		try {
			execute(connection, "CREATE OR REPLACE VIEW " + relation(model) + " AS\n" + selectSql, model.parameters());
		} catch (SQLException e) {
			boolean incompatible = "42P16".equals(e.getSQLState()) || "42804".equals(e.getSQLState());
			if (savepoint != null) {
				connection.rollback(savepoint);
				connection.releaseSavepoint(savepoint);
				savepoint = null;
			}
			if (!incompatible)
				throw e;
			String reason = "view model " + model.name() + " changes the names, types or order of existing columns";
			if (!rebuildAllowed)
				throw new IllegalArgumentException(relation(model) + ": " + reason + "; " + REBUILD_HINT, e);
			knownRebuilds.put(relation(model), reason);
			rebuild(connection, model, output);
			execute(connection, "CREATE VIEW " + relation(model) + " AS\n" + selectSql, model.parameters());
			writeMarker(connection, model, "VIEW", null);
			return;
		}
		if (savepoint != null)
			connection.releaseSavepoint(savepoint);
	}

	// ---------------------------------------------------------------- tree steps

	/**
	 * Checks the tables a step writes, under the run's locks and before any
	 * change: each must be an existing plain table that no selected model writes.
	 * For {@code REPLACE}, deleting their rows must not reach any other table: no
	 * foreign key from outside the written tables references them, they have no
	 * triggers, rules or row security, and their foreign keys form no cycle.
	 *
	 * @return the written tables as relation expressions, children first
	 */
	private List<String> checkStepTables(Connection connection, MigrationTreeStep step, List<MigrationModel> models)
			throws SQLException {
		Map<Long, String> tables = new LinkedHashMap<>();
		List<String> problems = new ArrayList<>();
		for (MigrationTreeStep.TableName table : step.writes()) {
			String schema = table.schemaName() == null ? currentSchema : dialect.unQuote(table.schemaName());
			String relation = qualified(schema, table.tableName());
			try (PreparedStatement statement = connection.prepareStatement(
					"SELECT c.oid::int8, c.relkind::text FROM pg_catalog.pg_class c WHERE c.oid = pg_catalog.to_regclass(?)")) {
				statement.setString(1, relation);
				try (var rows = statement.executeQuery()) {
					if (!rows.next()) {
						problems.add(relation + " does not exist; a tree step writes only existing tables");
						continue;
					}
					if (!"r".equals(rows.getString(2))) {
						problems.add(relation + " is not a plain table (relkind " + rows.getString(2) + ")");
						continue;
					}
					tables.put(rows.getLong(1), relation);
				}
			}
			for (MigrationModel model : models) {
				String modelSchema = model.schemaName() == null ? currentSchema : dialect.unQuote(model.schemaName());
				if (modelSchema.equals(schema) && dialect.unQuote(model.name()).equals(dialect.unQuote(table.tableName())))
					problems.add(relation + " is the output of model " + model.name() + "; a table has one writer");
			}
		}
		List<String> order = new ArrayList<>(tables.values());
		if (step.replacement() == MigrationTreeStep.Replacement.REPLACE && problems.isEmpty())
			order = replacementOrder(connection, tables, problems);
		if (!problems.isEmpty())
			throw new IllegalArgumentException("Tree step " + step.name() + " cannot run; nothing was changed:"
					+ problems.stream().map(p -> System.lineSeparator() + "  " + p).collect(Collectors.joining()));
		return order;
	}

	/**
	 * What would let deleting every row of the tables reach other tables, and the
	 * order that deletes children first.
	 */
	private List<String> replacementOrder(Connection connection, Map<Long, String> tables, List<String> problems)
			throws SQLException {
		String array = tables.keySet().stream().map(String::valueOf).collect(Collectors.joining(",", "{", "}"));
		try (PreparedStatement statement = connection.prepareStatement("""
				SELECT 'foreign key ' || k.conname || ' of ' || k.conrelid::regclass::text || ' references '
				    || k.confrelid::regclass::text || ', which is not written by the step'
				FROM pg_catalog.pg_constraint k
				WHERE k.contype = 'f' AND k.confrelid = ANY(?::oid[]) AND NOT k.conrelid = ANY(?::oid[])
				UNION ALL SELECT 'trigger ' || t.tgname || ' on ' || t.tgrelid::regclass::text
				FROM pg_catalog.pg_trigger t WHERE t.tgrelid = ANY(?::oid[]) AND NOT t.tgisinternal
				UNION ALL SELECT 'rule ' || r.rulename || ' on ' || r.ev_class::regclass::text
				FROM pg_catalog.pg_rewrite r WHERE r.ev_class = ANY(?::oid[])
				UNION ALL SELECT 'row security on ' || c.oid::regclass::text
				FROM pg_catalog.pg_class c WHERE c.oid = ANY(?::oid[]) AND c.relrowsecurity
				UNION ALL SELECT 'inheritance children of ' || h.inhparent::regclass::text
				FROM pg_catalog.pg_inherits h WHERE h.inhparent = ANY(?::oid[])
				ORDER BY 1
				""")) {
			for (int i = 1; i <= 6; i++)
				statement.setString(i, array);
			try (var rows = statement.executeQuery()) {
				while (rows.next())
					problems.add(rows.getString(1) + "; REPLACE deletes only the written tables, so it is refused");
			}
		}
		// Foreign keys among the written tables: child -> parents.
		Map<Long, java.util.Set<Long>> parents = new LinkedHashMap<>();
		tables.keySet().forEach(oid -> parents.put(oid, new java.util.LinkedHashSet<>()));
		try (PreparedStatement statement = connection.prepareStatement("""
				SELECT k.conrelid::int8, k.confrelid::int8 FROM pg_catalog.pg_constraint k
				WHERE k.contype = 'f' AND k.conrelid = ANY(?::oid[]) AND k.confrelid = ANY(?::oid[])
				AND k.conrelid <> k.confrelid
				""")) {
			statement.setString(1, array);
			statement.setString(2, array);
			try (var rows = statement.executeQuery()) {
				while (rows.next())
					parents.get(rows.getLong(1)).add(rows.getLong(2));
			}
		}
		// Children first: a table goes once no remaining table references it.
		List<String> order = new ArrayList<>();
		java.util.Set<Long> remaining = new java.util.LinkedHashSet<>(tables.keySet());
		while (!remaining.isEmpty()) {
			Long next = remaining.stream().filter(candidate -> remaining.stream()
					.noneMatch(other -> !other.equals(candidate) && parents.get(other).contains(candidate)))
					.findFirst().orElse(null);
			if (next == null) {
				problems.add("the foreign keys among " + remaining.stream().map(tables::get).toList()
						+ " form a cycle, which REPLACE does not support yet");
				break;
			}
			order.add(tables.get(next));
			remaining.remove(next);
		}
		return order;
	}

	@Override
	public com.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult buildTreeStep(Connection connection, MigrationTreeStep step,
			TreeStepWork work) throws SQLException {
		requireRun(connection);
		List<String> order = stepTables.get(step.name());
		if (order == null)
			throw new IllegalStateException("Tree step " + step.name() + " was not checked by beginRun");
		var result = new ArrayList<com.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult>(1);
		atomic(connection, () -> {
			if (step.replacement() == MigrationTreeStep.Replacement.REPLACE) {
				// Locks keep sqlapp runs apart, not DDL: check again just before deleting.
				List<String> problems = new ArrayList<>();
				Map<Long, String> tables = new LinkedHashMap<>();
				for (String relation : order) {
					try (PreparedStatement statement = connection
							.prepareStatement("SELECT pg_catalog.to_regclass(?)::oid::int8")) {
						statement.setString(1, relation);
						try (var rows = statement.executeQuery()) {
							rows.next();
							tables.put(rows.getLong(1), relation);
						}
					}
				}
				replacementOrder(connection, tables, problems);
				if (!problems.isEmpty())
					throw new IllegalArgumentException("Tree step " + step.name()
							+ " cannot replace its tables any more; the run is rolled back:" + problems.stream()
									.map(p -> System.lineSeparator() + "  " + p).collect(Collectors.joining()));
				for (String relation : order)
					execute(connection, "DELETE FROM ONLY " + relation, Map.of());
			}
			result.add(work.run());
		});
		return result.getFirst();
	}

	// ---------------------------------------------------------------- rebuild

	/** A relation dropped by a rebuild: the output itself (depth 0) or a view. */
	private record Dropped(String schema, String name, char kind, int depth, String relation) {
	}

	/**
	 * Every catalog change of one rebuild, planned before the first of them.
	 *
	 * @param dropped  the output and its dependent views, deepest first
	 * @param losses   objects that sqlapp does not recreate
	 * @param refusals reasons the rebuild must not run
	 */
	private record RebuildPlan(String relation, List<Dropped> dropped, List<String> losses, List<String> refusals) {
		void requireAllowed() {
			if (!refusals.isEmpty())
				throw new IllegalArgumentException("Structural rebuild of " + relation
						+ " is refused; nothing was changed:" + refusals.stream()
								.map(r -> System.lineSeparator() + "  " + r).collect(Collectors.joining()));
		}

		List<String> views() {
			return dropped.stream().filter(d -> d.depth() > 0).map(Dropped::relation).toList();
		}

		String describe(String reason) {
			return "rebuild " + relation + " (" + reason + "); recreates views " + views() + "; loses "
					+ (losses.isEmpty() ? "nothing sqlapp knows of" : losses.toString());
		}
	}

	/**
	 * Plans the rebuild of an existing output: the views that depend on it,
	 * directly or through other views, and what dropping them all loses. Each
	 * view must be a selected, sqlapp-managed view that this run has not built
	 * yet; any other dependent object refuses the rebuild. Read-only.
	 *
	 * @param review true before a run, when the selection is not known yet
	 */
	private RebuildPlan rebuildPlan(Connection connection, String relation, boolean review) throws SQLException {
		List<Dropped> dropped = new ArrayList<>();
		List<String> refusals = new ArrayList<>();
		List<Long> oids = new ArrayList<>();
		try (PreparedStatement statement = connection.prepareStatement("""
				WITH RECURSIVE dep(oid, depth) AS (
				    SELECT ?::regclass::oid, 0
				    UNION
				    SELECT r.ev_class, dep.depth + 1 FROM dep
				    JOIN pg_catalog.pg_depend d ON d.refclassid = 'pg_catalog.pg_class'::regclass
				        AND d.refobjid = dep.oid AND d.classid = 'pg_catalog.pg_rewrite'::regclass
				    JOIN pg_catalog.pg_rewrite r ON r.oid = d.objid
				    WHERE r.ev_class <> dep.oid
				)
				SELECT c.oid::int8, n.nspname, c.relname, c.relkind::text, %s,
				    pg_catalog.pg_has_role(current_user, c.relowner, 'USAGE'), max(dep.depth)
				FROM dep JOIN pg_catalog.pg_class c ON c.oid = dep.oid
				JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
				GROUP BY c.oid, n.nspname, c.relname, c.relkind, c.relowner
				ORDER BY max(dep.depth) DESC, n.nspname, c.relname
				""".formatted(outputCommentSql()))) {
			statement.setString(1, relation);
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					String schema = rows.getString(2), name = rows.getString(3);
					char kind = rows.getString(4).charAt(0);
					int depth = rows.getInt(7);
					String where = qualified(schema, name);
					oids.add(rows.getLong(1));
					if (!rows.getBoolean(6))
						refusals.add("dropping " + where + " needs its owner's privileges");
					if (depth > 0) {
						MigrationModel model = selected.get(schema + "\u0000" + name);
						Marker marker = Marker.parse(rows.getString(5), managementMarkerPrefix());
						if (kind != 'v')
							refusals.add(where + " depends on it and is not a view (relkind " + kind + ")");
						else if (marker == null || !marker.schema().equals(schema) || !marker.relation().equals(name))
							refusals.add(where + " depends on it and is not managed by sqlapp Transform");
						else if (!review && model == null)
							refusals.add(where + " depends on it but model " + marker.model()
									+ " is not selected in this run; select it too");
						else if (!review && built.contains(relation(model)))
							refusals.add(where + " depends on it but model " + model.name()
									+ " was already built in this run; declare its reference so that it is built later");
						if (model != null)
							where = relation(model);
					}
					dropped.add(new Dropped(schema, name, kind, depth, where));
				}
			}
		}
		String array = oids.stream().map(String::valueOf).collect(Collectors.joining(",", "{", "}"));
		try (PreparedStatement statement = connection.prepareStatement("""
				SELECT DISTINCT pg_catalog.pg_describe_object(d.classid, d.objid, d.objsubid)
				FROM pg_catalog.pg_depend d
				WHERE d.deptype = 'n'
				AND ((d.refclassid = 'pg_catalog.pg_class'::regclass AND d.refobjid = ANY(?::oid[]))
				  OR (d.refclassid = 'pg_catalog.pg_type'::regclass AND d.refobjid IN
				      (SELECT c.reltype FROM pg_catalog.pg_class c WHERE c.oid = ANY(?::oid[]))))
				AND NOT (d.classid = 'pg_catalog.pg_rewrite'::regclass AND EXISTS (SELECT 1 FROM pg_catalog.pg_rewrite r
				    WHERE r.oid = d.objid AND r.ev_class = ANY(?::oid[])))
				ORDER BY 1
				""")) {
			for (int i = 1; i <= 3; i++)
				statement.setString(i, array);
			try (var rows = statement.executeQuery()) {
				while (rows.next())
					refusals.add(rows.getString(1) + " depends on it; sqlapp Transform drops only selected managed views");
			}
		}
		List<String> losses = new ArrayList<>();
		try (PreparedStatement statement = connection.prepareStatement("""
				SELECT pg_catalog.pg_describe_object(d.classid, d.objid, d.objsubid)
				FROM pg_catalog.pg_depend d
				WHERE d.deptype = 'a' AND d.refclassid = 'pg_catalog.pg_class'::regclass AND d.refobjid = ANY(?::oid[])
				AND NOT (d.classid = 'pg_catalog.pg_constraint'::regclass AND EXISTS (SELECT 1
				    FROM pg_catalog.pg_constraint k WHERE k.oid = d.objid AND k.contype IN ('p', 'n')))
				UNION SELECT 'privileges on ' || c.oid::regclass::text || ' ' || c.relacl::text
				FROM pg_catalog.pg_class c WHERE c.oid = ANY(?::oid[]) AND c.relacl IS NOT NULL
				UNION SELECT 'comment on column ' || a.attname || ' of ' || c.oid::regclass::text
				FROM pg_catalog.pg_description s JOIN pg_catalog.pg_class c ON c.oid = s.objoid
				JOIN pg_catalog.pg_attribute a ON a.attrelid = c.oid AND a.attnum = s.objsubid
				WHERE s.classoid = 'pg_catalog.pg_class'::regclass AND s.objoid = ANY(?::oid[]) AND s.objsubid > 0
				UNION SELECT 'owner ' || c.relowner::regrole::text || ' of ' || c.oid::regclass::text
				FROM pg_catalog.pg_class c WHERE c.oid = ANY(?::oid[]) AND c.relowner <> (SELECT r.oid
				    FROM pg_catalog.pg_roles r WHERE r.rolname = current_user)
				UNION SELECT 'storage options of ' || c.oid::regclass::text || ' ' || c.reloptions::text
				FROM pg_catalog.pg_class c WHERE c.oid = ANY(?::oid[]) AND c.reloptions IS NOT NULL
				ORDER BY 1
				""")) {
			for (int i = 1; i <= 5; i++)
				statement.setString(i, array);
			try (var rows = statement.executeQuery()) {
				while (rows.next())
					losses.add(rows.getString(1));
			}
		}
		return new RebuildPlan(relation, dropped, losses, refusals);
	}

	/**
	 * Drops an output whose kind or structure changes, and the selected managed
	 * views that depend on it, deepest first and without CASCADE. The caller
	 * creates the output again; dropped views are created again when the run
	 * reaches them in plan order.
	 */
	private void rebuild(Connection connection, MigrationModel model, Output output) throws SQLException {
		String relation = relation(model);
		String reason = knownRebuilds.get(relation);
		if (!rebuildAllowed || reason == null)
			throw new IllegalStateException("No structural rebuild of " + relation + " was planned");
		if (!output.owner())
			throw new IllegalArgumentException("Rebuilding " + relation + " needs its owner's privileges");
		RebuildPlan plan = rebuildPlan(connection, relation, false);
		plan.requireAllowed();
		for (Dropped dropped : plan.dropped()) {
			String kind = dropped.kind() == 'v' ? "VIEW" : "TABLE";
			execute(connection, "DROP " + kind + " " + (dropped.depth() == 0 ? relation : dropped.relation())
					+ " RESTRICT", Map.of());
			if (dropped.depth() > 0) {
				outputs.put(dropped.relation(), null);
				knownRebuilds.remove(dropped.relation());
			}
		}
		knownRebuilds.remove(relation);
		notes.put(relation, plan.describe(reason).replaceFirst("^rebuild ", "rebuilt ").replace("; recreates views",
				"; dropped views to recreate in plan order"));
	}

	protected final String markerText(MigrationModel model, String lineage) {
		String schema = model.schemaName() == null ? currentSchema : dialect.unQuote(model.schemaName());
		return new Marker(model.name(), schema, dialect.unQuote(model.name()), lineage).text(managementMarkerPrefix());
	}

	protected void writeMarker(Connection connection, MigrationModel model, String kind, String lineage)
			throws SQLException {
		execute(connection, "COMMENT ON " + kind + " " + relation(model) + " IS '"
				+ markerText(model, lineage).replace("'", "''") + "'", Map.of());
	}

	/**
	 * Creates the schema only when it is missing: CREATE SCHEMA needs CREATE on the
	 * database even with IF NOT EXISTS.
	 */
	private void createSchema(Connection connection, MigrationModel model) throws SQLException {
		if (model.schemaName() == null)
			return;
		try (PreparedStatement statement = connection
				.prepareStatement("SELECT 1 FROM pg_catalog.pg_namespace WHERE nspname = ?")) {
			statement.setString(1, dialect.unQuote(model.schemaName()));
			try (var rows = statement.executeQuery()) {
				if (rows.next())
					return;
			}
		}
		execute(connection, "CREATE SCHEMA " + identifier(model.schemaName()), Map.of());
	}

	@FunctionalInterface
	private interface Work {
		void run() throws SQLException;
	}

	private void atomic(Connection connection, Work work) throws SQLException {
		if (!useModelSavepoints()) {
			work.run();
			return;
		}
		var savepoint = connection.setSavepoint();
		try {
			work.run();
		} catch (SQLException | RuntimeException failure) {
			try {
				connection.rollback(savepoint);
			} catch (SQLException cleanup) {
				failure.addSuppressed(cleanup);
			}
			try {
				connection.releaseSavepoint(savepoint);
			} catch (SQLException cleanup) {
				failure.addSuppressed(cleanup);
			}
			throw failure;
		}
		connection.releaseSavepoint(savepoint);
	}

	/**
	 * PostgreSQL utility statements (notably CREATE VIEW) need literal parameters.
	 * The JDBC driver's simple-query mode safely renders the existing typed binds.
	 */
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
		} catch (java.io.IOException failure) {
			throw new SQLException("Could not close model parameters", failure);
		}
	}

	/** Stages the query result once and checks its columns and conversions. */
	private void stage(final Connection connection, final MigrationModel model, final String selectSql,
			final Map<String, Object> parameters) throws SQLException {
		execute(connection, createStageSql("SELECT * FROM (\n" + selectSql + "\n) AS model_result"), parameters);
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
		final List<String> keys = model.primaryKey().stream().map(key -> model.columns().stream()
				.filter(c -> c.name().equalsIgnoreCase(key)).findFirst().orElseThrow().name()).map(this::identifier)
				.toList();
		final String keyList = String.join(", ", keys);
		final String sql = "SELECT (SELECT count(*) FROM " + stageRelation() + " WHERE "
				+ keys.stream().map(key -> key + " IS NULL").collect(Collectors.joining(" OR "))
				+ "), (SELECT count(*) FROM (SELECT " + keyList + " FROM " + stageRelation() + " WHERE "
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
		return "INSERT INTO " + relation + " (" + columns + ")\nSELECT " + columns + " FROM " + stageRelation()
				+ "\nON CONFLICT ("
				+ model.primaryKey().stream()
						.map(key -> model.columns().stream().filter(c -> c.name().equalsIgnoreCase(key)).findFirst()
								.orElseThrow().name())
						.map(this::identifier).collect(Collectors.joining(", "))
				+ ") DO " + (updates.isEmpty() ? "NOTHING" : "UPDATE SET " + String.join(", ", updates));
	}

	private void dropStageAfter(final Connection connection, final Exception failure) {
		// A failed statement can abort the transaction; keep the original error.
		try {
			dropStage(connection);
		} catch (final SQLException dropFailure) {
			failure.addSuppressed(dropFailure);
		}
	}

	private void dropStage(final Connection connection) throws SQLException {
		execute(connection, "DROP TABLE IF EXISTS " + stageRelation(), Map.of());
	}

	/** Column names and PostgreSQL types of the staged query result, in order. */
	private Map<String, String> resultTypes(final Connection connection) throws SQLException {
		final Map<String, String> types = new LinkedHashMap<>();
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(stageColumnsSql())) {
			while (rows.next())
				types.put(rows.getString(1), rows.getString(2));
		}
		// Before PostgreSQL 10, CTAS can persist untyped string/NULL expressions
		// as the pseudo-type unknown. Its ordinary cast to text is not executable.
		// Convert only these staged columns through their text I/O functions;
		// the original SELECT and its volatile expressions are never evaluated again.
		final List<String> unknown = types.entrySet().stream().filter(entry -> "unknown".equals(entry.getValue()))
				.map(Map.Entry::getKey).toList();
		if (!unknown.isEmpty()) {
			final String alterations = unknown.stream()
					.map(name -> "ALTER COLUMN " + identifier(name)
							+ " TYPE text USING pg_catalog.textin(pg_catalog.unknownout(" + identifier(name) + "))")
					.collect(Collectors.joining(", "));
			execute(connection, "ALTER TABLE " + stageRelation() + " " + alterations, Map.of());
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
					.filter(entry -> entry.getKey().equals(column.name())).map(Map.Entry::getValue).findFirst()
					.orElseThrow();
			final String declaredType = type(model, column);
			if (sourceType.equalsIgnoreCase(declaredType) && !column.dataType().isCharacter()
					&& !column.dataType().isBinary()) {
				continue;
			}
			final String name = identifier(column.name());
			final String cast = "CAST(" + name + " AS " + declaredType + ")";
			sql.append(checked.isEmpty() ? "" : ", ").append("count(*) FILTER (WHERE ").append(name)
					.append(" IS NOT NULL AND (")
					.append((column.dataType().isCharacter() || column.dataType().isBinary()) && column.length() != null
							? "length(" + name + ") > " + column.length() + " OR "
							: "")
					.append(cast).append(" IS NULL OR CAST(").append(cast).append(" AS ").append(sourceType)
					.append(") IS DISTINCT FROM ").append(name).append("))");
			checked.add(column);
			sourceTypes.add(sourceType);
		}
		if (checked.isEmpty()) {
			return;
		}
		sql.append(" FROM ").append(stageRelation());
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
				.replace("character(", "char(").replace("decimal", "numeric").replace("int4", "integer")
				.replaceAll("^int:", "integer:").replace("int8", "bigint").replace("int2", "smallint")
				.replace("float4", "real").replaceAll("timestamp(\\(\\d+\\))? without time zone", "timestamp$1")
				.replaceAll("time(\\(\\d+\\))? without time zone", "time$1")
				.replaceAll("timestamp(\\(\\d+\\))? with time zone", "timestamptz$1")
				.replaceAll("time(\\(\\d+\\))? with time zone", "timetz$1").replace(" ", "");
	}

	private List<String> expectedContract(MigrationModel model) {
		return model.columns().stream().map(c -> canonicalType(c.name() + ":" + type(model, c) + ":" + c.notNull()))
				.toList();
	}

	private void createTable(Connection connection, MigrationModel model) throws SQLException {
		var table = new com.sqlapp.data.schemas.Table(model.name()).setSchemaName(model.schemaName());
		table.setDialect(dialect);
		for (var column : model.columns()) {
			table.getColumns().add(new com.sqlapp.data.schemas.Column(column.name()).setDataType(column.dataType())
					.setLength(column.length()).setScale(column.scale()).setNullable(!column.notNull()));
		}
		if (!model.primaryKey().isEmpty())
			table.getConstraints().addPrimaryKeyConstraint(
					"sqlapp_model_pk_" + java.util.UUID.randomUUID().toString().replace("-", ""),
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
				.filter(label -> model.columns().stream().noneMatch(column -> column.name().equals(label))).toList();
		final List<String> duplicates = actual.stream()
				.filter(label -> actual.stream().filter(other -> other.equals(label)).count() > 1).distinct().toList();
		if (!missing.isEmpty() || !undeclared.isEmpty() || !duplicates.isEmpty()) {
			throw new IllegalArgumentException("Query columns of model " + model.name()
					+ " do not match the declared columns." + (missing.isEmpty() ? "" : " Missing: " + missing + ".")
					+ (undeclared.isEmpty() ? "" : " Not declared: " + undeclared + ".")
					+ (duplicates.isEmpty() ? "" : " Duplicated: " + duplicates + "."));
		}
	}

}
