/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.sqlserver.model;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.sqlserver.model.SqlServerModelCatalog.Output;
import com.sqlapp.data.db.sql.SqlFactory;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.IndexType;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.jdbc.bulk.AbstractMigrationModelExecutor;
import com.sqlapp.jdbc.bulk.MigrationModelExecutionSettings;
import com.sqlapp.jdbc.bulk.MigrationModelOutputColumns;
import com.sqlapp.jdbc.bulk.MigrationModelStages;
import com.sqlapp.jdbc.bulk.MigrationModelTransactionEvidence;
import com.sqlapp.jdbc.sql.SqlParser;

/** SQL Server 2016+ model builds inside a caller-owned transaction. */
public final class SqlServerMigrationModelExecutor extends AbstractMigrationModelExecutor {
	private static final Set<DataType> TYPES = EnumSet.of(DataType.BOOLEAN, DataType.BIT, DataType.TINYINT,
			DataType.SMALLINT, DataType.INT, DataType.BIGINT, DataType.REAL, DataType.DOUBLE, DataType.DECIMAL,
			DataType.NUMERIC, DataType.CHAR, DataType.VARCHAR, DataType.NCHAR, DataType.NVARCHAR, DataType.BINARY,
			DataType.VARBINARY, DataType.DATE, DataType.TIME, DataType.TIMESTAMP, DataType.TIMESTAMP_WITH_TIMEZONE,
			DataType.DATETIME, DataType.SMALLDATETIME, DataType.UUID);
	private static final Map<String, Integer> FLAGS = Map.of("ANSI_WARNINGS", 8, "ANSI_PADDING", 16, "ANSI_NULLS", 32,
			"ARITHABORT", 64, "QUOTED_IDENTIFIER", 256, "CONCAT_NULL_YIELDS_NULL", 4096, "NUMERIC_ROUNDABORT", 8192,
			"XACT_ABORT", 16384);

	private record Context(String database, String schema, String collation, String version, int major) {
	}

	private record Marker(String identity, String token, String contract, String fingerprint) {
		String text() {
			return "sqlapp-sqlserver-transform:1:" + encode(identity) + ":" + token + ":" + contract + ":"
					+ (fingerprint == null ? "-" : encode(fingerprint));
		}

		static Marker parse(String text) {
			if (text == null)
				return null;
			try {
				var parts = text.split(":", -1);
				if (parts.length != 6 || !parts[0].equals("sqlapp-sqlserver-transform") || !parts[1].equals("1"))
					return null;
				UUID.fromString(parts[3]);
				return new Marker(decode(parts[2]), parts[3], parts[4], parts[5].equals("-") ? null : decode(parts[5]));
			} catch (IllegalArgumentException invalid) {
				return null;
			}
		}
	}

	private Context context;
	private Map<MigrationModel, Output> outputs = Map.of();
	private Connection active, session;
	private int originalOptions, originalTimeout, timeout;
	private MigrationModelExecutionSettings.Replacement replacement;
	private boolean rebuildAllowed;
	private final Map<MigrationModel, String> knownRebuilds = new java.util.LinkedHashMap<>();
	private final Map<MigrationModel, String> notes = new HashMap<>();
	private final Set<MigrationModel> built = new java.util.HashSet<>();

	public SqlServerMigrationModelExecutor(Dialect dialect) {
		super(dialect);
	}

	@Override
	public boolean supportsStorage(MigrationModel.Storage storage) {
		return true;
	}

	@Override
	public String relation(MigrationModel model) {
		return qualified(model.schemaName() == null && context != null ? context.schema() : model.schemaName(),
				model.name());
	}

	@Override
	protected String literal(Object value) {
		if (value instanceof Boolean flag)
			return flag ? "CAST(1 AS bit)" : "CAST(0 AS bit)";
		if (value instanceof CharSequence || value instanceof Character)
			return "N'" + value.toString().replace("'", "''") + "'";
		return super.literal(value);
	}

	@Override
	public String dataTestLiteral(Object value) {
		return literal(value);
	}

	@Override
	public String predicateNotTrue(String expression) {
		return "CASE WHEN (" + expression + ") THEN 0 ELSE 1 END=1";
	}

	@Override
	public void validateModels(Connection connection, List<MigrationModel> models) throws SQLException {
		validateStorage(models);
		context = readContext(connection);
		for (var model : models) {
			if (model.name().length() > 128 || model.schemaName() != null && model.schemaName().length() > 128)
				throw new IllegalArgumentException("SQL Server model identifiers must fit sysname (128 UTF-16 units)");
			if (model.materialization() == MigrationModel.Materialization.VIEW && !model.parameters().isEmpty())
				throw new IllegalArgumentException(
						"SQL Server VIEW models require parameter-free SQL: " + model.name());
			for (var column : model.columns())
				validateType(new Column(column.name()).setDataType(column.dataType()).setLength(column.length())
						.setScale(column.scale()));
		}
		outputs = SqlServerModelCatalog.read(connection, models, context.schema(), context.major());
		knownRebuilds.clear();
		for (var entry : outputs.entrySet()) {
			var model = entry.getKey();
			var output = entry.getValue();
			if (output.id == 0)
				continue;
			var marker = Marker.parse(output.marker);
			if (marker == null || !marker.identity().equals(identity(output))
					|| !Set.of("V", "U").contains(output.kind))
				throw new IllegalArgumentException(
						"Existing SQL Server output is unmanaged, renamed or has a different kind: " + model.name());
			if (output.unsafe)
				throw new IllegalArgumentException(
						"SQL Server output has unsupported columns, constraints, triggers or table features: "
								+ model.name());
			String reason = null;
			if (!output.kind.equals(model.materialization() == MigrationModel.Materialization.VIEW ? "V" : "U"))
				reason = "output kind changed";
			else if (!output.kind.equals("V")) {
				if (output.columnstore != columnstore(model))
					reason = "storage changed";
				else if (model.hasDeclaredColumns()
						&& !marker.contract().equals(contract(model, desired(model, output, new Table()))))
					reason = "declared columns or keys changed";
			}
			if (reason != null) {
				if (!rebuildAllowed)
					throw new IllegalArgumentException("SQL Server " + reason + ": " + model.name()
							+ "; set rebuildStructure to drop and recreate it after reviewing losses");
				knownRebuilds.put(model, reason);
			}
		}
	}

	@Override
	public List<String> reviewModels(Connection connection, List<MigrationModel> models,
			MigrationModelExecutionSettings settings) throws SQLException {
		checkSettings(settings);
		boolean previous = rebuildAllowed;
		var previousBuilt = Set.copyOf(built);
		built.clear();
		rebuildAllowed = settings.rebuildStructure();
		try {
			validateModels(connection, models);
			if (knownRebuilds.isEmpty())
				return List.of();
			var snapshot = SqlServerModelRebuild.read(connection);
			var lines = new ArrayList<String>();
			for (var entry : knownRebuilds.entrySet()) {
				var plan = rebuildPlan(snapshot, entry.getKey());
				plan.summary().requireAllowed();
				lines.add(plan.summary().describe(entry.getValue()));
			}
			return List.copyOf(lines);
		} finally {
			rebuildAllowed = previous;
			built.addAll(previousBuilt);
		}
	}

	private Context readContext(Connection connection) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT DB_NAME(),SCHEMA_NAME(),CONVERT(nvarchar(128),DATABASEPROPERTYEX(DB_NAME(),'Collation')),CONVERT(nvarchar(128),SERVERPROPERTY('ProductVersion')),CONVERT(int,SERVERPROPERTY('ProductMajorVersion')),HAS_PERMS_BY_NAME(DB_NAME(),'DATABASE','VIEW DEFINITION'),CONVERT(nvarchar(128),DATABASEPROPERTYEX(DB_NAME(),'Updateability'))")) {
			rows.next();
			int major = rows.getInt(5);
			if (major < 13)
				throw new IllegalArgumentException("SQL Server Transform requires SQL Server 2016 or later");
			if (rows.getInt(6) != 1)
				throw new IllegalArgumentException(
						"SQL Server Transform requires database VIEW DEFINITION to validate all dependencies");
			if (!"READ_WRITE".equals(rows.getString(7)) || connection.isReadOnly())
				throw new IllegalArgumentException("SQL Server Transform requires a writable database connection");
			return new Context(rows.getString(1), rows.getString(2), rows.getString(3), rows.getString(4), major);
		}
	}

	private record Rebuild(List<SqlServerModelRebuild.Node> dropped,
			com.sqlapp.jdbc.bulk.MigrationModelRebuildPlan summary) {
	}

	private Rebuild rebuildPlan(SqlServerModelRebuild snapshot, MigrationModel model) {
		var output = outputs.get(model);
		var dropped = snapshot.dependentsFirst(output.id);
		var refusals = new ArrayList<String>();
		var losses = new ArrayList<String>();
		var views = new ArrayList<String>();
		var selected = new ArrayList<>(outputs.keySet());
		for (var node : dropped) {
			String relation = qualified(node.schema(), node.name());
			if (!node.canDrop())
				refusals.add("dropping " + relation + " needs ALTER on its schema or CONTROL on the object");
			if (node.restricted())
				refusals.add(relation + " is schema-bound or encrypted");
			if (node.id() != output.id) {
				MigrationModel dependent = outputs.entrySet().stream()
						.filter(entry -> identity(entry.getValue()).equals(node.schema() + "\0" + node.name()))
						.map(Map.Entry::getKey).findFirst().orElse(null);
				if (!node.kind().equals("V") || dependent == null
						|| dependent.materialization() != MigrationModel.Materialization.VIEW)
					refusals.add(relation
							+ " depends on it but is not a selected managed VIEW; select every managed dependent view");
				else if (built.contains(dependent) || selected.indexOf(dependent) <= selected.indexOf(model))
					refusals.add(relation + " must be built after " + target(output) + "; declare its model reference");
				views.add(relation);
			}
			for (String loss : snapshot.losses(node))
				losses.add(relation + ": " + loss);
		}
		return new Rebuild(dropped,
				new com.sqlapp.jdbc.bulk.MigrationModelRebuildPlan(target(output), views, losses, refusals));
	}

	private void rebuild(Connection connection, MigrationModel model, String reason) throws SQLException {
		if (!rebuildAllowed || built.contains(model))
			throw new IllegalStateException("SQL Server rebuild is not allowed at this point: " + model.name());
		var plan = rebuildPlan(SqlServerModelRebuild.read(connection), model);
		plan.summary().requireAllowed();
		for (var node : plan.dropped()) {
			execute(connection,
					"DROP " + (node.kind().equals("V") ? "VIEW " : "TABLE ") + qualified(node.schema(), node.name()),
					Map.of());
			for (var entry : outputs.entrySet()) {
				var output = entry.getValue();
				if (output.schema.equals(node.schema()) && output.name.equals(node.name())) {
					output.id = 0;
					output.kind = null;
					output.marker = null;
					output.columns.clear();
					output.keys.clear();
					output.columnstore = false;
					knownRebuilds.remove(entry.getKey());
				}
			}
		}
		notes.put(model, plan.summary().describe(reason).replaceFirst("^rebuild ", "rebuilt "));
	}

	@Override
	public String buildNote(MigrationModel model) {
		return notes.get(model);
	}

	private void checkSettings(MigrationModelExecutionSettings settings) {
		Duration requested = settings.lockTimeout() == null ? Duration.ofSeconds(3) : settings.lockTimeout();
		if (requested.compareTo(Duration.ofMillis(1)) < 0
				|| requested.compareTo(Duration.ofMillis(Integer.MAX_VALUE)) > 0
				|| requested.getNano() % 1_000_000 != 0)
			throw new IllegalArgumentException(
					"SQL Server lockTimeout must be a whole number of milliseconds between 1 and 2147483647");
	}

	@Override
	public void beginRun(Connection connection, List<MigrationModel> models, MigrationModelExecutionSettings settings)
			throws SQLException {
		active = null;
		rebuildAllowed = settings.rebuildStructure();
		notes.clear();
		built.clear();
		checkSettings(settings);
		if (connection.getAutoCommit())
			throw new IllegalArgumentException("SQL Server Transform requires a caller-owned transaction");
		validateModels(connection, models);
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT @@OPTIONS,@@LOCK_TIMEOUT")) {
			rows.next();
			originalOptions = rows.getInt(1);
			originalTimeout = rows.getInt(2);
			session = connection;
		}
		timeout = Math.toIntExact(
				(settings.lockTimeout() == null ? Duration.ofSeconds(3) : settings.lockTimeout()).toMillis());
		replacement = settings.replacement() == MigrationModelExecutionSettings.Replacement.AUTO
				? MigrationModelExecutionSettings.Replacement.DELETE
				: settings.replacement();
		sessionExecute(connection, sessionSql(true));
		for (int schemaId : outputs.values().stream().map(o -> o.schemaId).distinct().sorted().toList())
			try (var statement = connection.prepareStatement(
					"DECLARE @result int; EXEC @result=sys.sp_getapplock @Resource=?,@LockMode='Exclusive',@LockOwner='Transaction',@LockTimeout=?; SELECT @result")) {
				statement.setString(1, "sqlapp-transform-schema:" + schemaId);
				statement.setInt(2, timeout);
				try (var rows = statement.executeQuery()) {
					rows.next();
					if (rows.getInt(1) < 0)
						throw new java.sql.SQLTimeoutException(
								"SQL Server Transform schema lock could not be acquired");
				}
			}
		validateModels(connection, models);
		for (var output : outputs.values())
			if (output.id != 0 && output.kind.equals("U"))
				execute(connection,
						"SELECT TOP(1) 1 FROM " + qualified(output.schema, output.name) + " WITH(TABLOCKX,HOLDLOCK)",
						Map.of());
		// Recheck features and ownership after acquiring locks against external DDL.
		validateModels(connection, models);
		if (!knownRebuilds.isEmpty()) {
			var snapshot = SqlServerModelRebuild.read(connection);
			for (var model : knownRebuilds.keySet())
				rebuildPlan(snapshot, model).summary().requireAllowed();
		}
		active = connection;
	}

	private String sessionSql(boolean configure) {
		var sql = new StringBuilder();
		FLAGS.entrySet().stream().sorted(Map.Entry.comparingByKey())
				.forEach(entry -> sql.append("SET ").append(entry.getKey()).append(' ')
						.append((configure ? !entry.getKey().equals("NUMERIC_ROUNDABORT")
								: (originalOptions & entry.getValue()) != 0) ? "ON;" : "OFF;"));
		return sql.append("SET LOCK_TIMEOUT ").append(configure ? timeout : originalTimeout).append(';').toString();
	}

	@Override
	public void endRun(Connection connection) throws SQLException {
		if (session == connection) {
			sessionExecute(connection, sessionSql(false));
			session = null;
			active = null;
		}
	}

	@Override
	public MigrationModelTransactionEvidence transactionEvidence(Connection connection) {
		return new MigrationModelTransactionEvidence("Microsoft SQL Server", context.version(), null, null, null,
				replacement, timeout);
	}

	private Output requireRun(Connection connection, MigrationModel model) throws SQLException {
		if (active != connection || connection.getAutoCommit() || !outputs.containsKey(model)
				|| !Objects.equals(context.database(), connection.getCatalog()))
			throw new IllegalStateException(
					"Call beginRun in the owning transaction before building SQL Server models");
		return outputs.get(model);
	}

	@Override
	public IncrementalState incrementalState(Connection connection, MigrationModel model) throws SQLException {
		var output = requireRun(connection, model);
		var marker = Marker.parse(output.marker);
		return new IncrementalState(output.id != 0, marker == null ? null : marker.fingerprint());
	}

	@Override
	public void materialize(Connection connection, MigrationModel model, String selectSql) throws SQLException {
		var output = requireRun(connection, model);
		if (model.isIncremental())
			throw new IllegalArgumentException(
					"Use materializeIncremental with lineage for SQL Server incremental models");
		if (model.materialization() == MigrationModel.Materialization.VIEW) {
			var context = new ParametersContext();
			try (var evaluated = SqlParser.getInstance().parse(dialect, selectSql).eval(context)) {
				String query = SqlServerModelQuery.select(dialect, evaluated.getSql());
				if (knownRebuilds.containsKey(model))
					rebuild(connection, model, knownRebuilds.get(model));
				execute(connection, (output.id == 0 ? "CREATE" : "ALTER") + " VIEW " + target(output) + " AS\n" + query,
						Map.of());
			} catch (java.io.IOException failure) {
				throw new SQLException("Could not close SQL Server query parameters", failure);
			}
			output.kind = "V";
			writeMarker(connection, output, "VIEW", null);
			built.add(model);
		} else
			buildTable(connection, model, selectSql, false, null);
	}

	@Override
	public void materializeIncremental(Connection connection, MigrationModel model, String selectSql,
			boolean incremental, String fingerprint) throws SQLException {
		if (!model.isIncremental())
			throw new IllegalArgumentException("Expected a SQL Server incremental model");
		if (fingerprint == null || fingerprint.isBlank() || fingerprint.length() > 256)
			throw new IllegalArgumentException("SQL Server lineage must contain 1 to 256 characters");
		if (incremental && !fingerprint.equals(incrementalState(connection, model).fingerprint()))
			throw new IllegalArgumentException(
					"SQL Server incremental lineage is missing or changed; use fullRefresh: " + model.name());
		buildTable(connection, model, selectSql, incremental, fingerprint);
	}

	private void buildTable(Connection connection, MigrationModel model, String selectSql, boolean incremental,
			String fingerprint) throws SQLException {
		var output = requireRun(connection, model);
		if (incremental && knownRebuilds.containsKey(model))
			throw new IllegalArgumentException("SQL Server structural rebuild requires fullRefresh: " + model.name());
		String rawName = stageName(), typedName = stageName(), raw = identifier(rawName), typed = identifier(typedName);
		var stages = new ArrayList<String>();
		Throwable failure = null;
		try {
			var parameters = new HashMap<>(model.parameters());
			if (model.isIncremental())
				parameters.put(MigrationModel.INCREMENTAL_PARAMETER, incremental);
			var values = new ParametersContext();
			values.putAll(parameters);
			Table source;
			try (var evaluated = SqlParser.getInstance().parse(dialect, selectSql).eval(values)) {
				var parameterTypes = evaluated.getBindParameters().stream().flatMap(holder -> holder.stream())
						.map(parameter -> parameterType(parameter.getValue())).toList();
				String query = SqlServerModelQuery.select(dialect,
						SqlServerModelQuery.parameterCasts(evaluated.getSql(), parameterTypes));
				source = describe(connection, SqlServerModelQuery.metadataQuery(query));
				var rawTable = new Table(rawName);
				for (var column : source.getColumns()) {
					var rawColumn = column.clone().setIdentity(false).setNotNull(false);
					if (rawColumn.getDataType().isCharacter())
						rawColumn.setDataType(DataType.NVARCHAR).setDataTypeName(null).setLength((1L << 30) - 1)
								.setScale(null);
					if (rawColumn.getDataType().isBinary())
						rawColumn.setDataType(DataType.VARBINARY).setDataTypeName(null)
								.setLength((long) Integer.MAX_VALUE).setScale(null);
					rawTable.getColumns().add(rawColumn);
				}
				createTable(connection, rawTable);
				stages.add(raw);
				query = SqlServerModelQuery.stage(dialect, query, raw);
				try (var statement = connection.prepareStatement(query)) {
					prepareParameters(evaluated);
					evaluated.setBind(statement);
					statement.execute();
				}
			} catch (java.io.IOException problem) {
				throw new SQLException("Could not close SQL Server stage parameters", problem);
			}
			MigrationModelOutputColumns.validate(model, source.getColumns().stream().map(Column::getName).toList(),
					false);
			var desired = desired(model, output, source);
			String contract = contract(model, desired);
			var old = Marker.parse(output.marker);
			boolean changed = old != null && !old.contract().equals(contract);
			if (changed && !rebuildAllowed)
				throw new IllegalArgumentException(
						"SQL Server output columns or keys changed; fullRefresh does not alter schema: "
								+ model.name());
			var binaryCross = new ArrayList<String>();
			for (var column : desired.getColumns()) {
				var original = MigrationModelStages.find(source, column.getName());
				if (original.getDataType().isBinary() != column.getDataType().isBinary())
					binaryCross.add(identifier(original.getName()) + " IS NOT NULL");
			}
			if (!binaryCross.isEmpty())
				try (var statement = connection.createStatement();
						var rows = statement.executeQuery(
								"SELECT TOP(1) 1 FROM " + raw + " WHERE " + String.join(" OR ", binaryCross))) {
					if (rows.next())
						throw new IllegalArgumentException(
								"Project binary/nonbinary conversions explicitly in SQL Server model SELECT");
				}
			var sql = new MigrationModelStages.SqlExpressions(this::cast, SqlServerMigrationModelExecutor::different,
					expression -> "DATALENGTH(" + expression + ")",
					expression -> "CONVERT(nvarchar(64)," + expression + ",127)", this::exceedsLength);
			MigrationModelStages.validateConversions(connection, model, source, desired, raw, TYPES, this::identifier,
					(back, name) -> different("CONVERT(varbinary(max),CAST(" + back + " AS nvarchar(max)))",
							"CONVERT(varbinary(max),CAST(" + name + " AS nvarchar(max)))"),
					sql);
			var stage = desired.clone().setName(typedName).setSchemaName(null);
			if (stage.getConstraints().getPrimaryKeyConstraint() != null)
				stage.getConstraints().getPrimaryKeyConstraint()
						.setName("PK_" + UUID.randomUUID().toString().replace("-", ""));
			createTable(connection, stage);
			stages.add(typed);
			String columns = names(desired.getColumns().stream().map(Column::getName).toList());
			String casts = desired.getColumns().stream().map(
					column -> cast(column, identifier(MigrationModelStages.find(source, column.getName()).getName())))
					.collect(Collectors.joining(","));
			execute(connection, "INSERT INTO " + typed + " (" + columns + ") SELECT " + casts + " FROM " + raw,
					Map.of());
			var shape = SqlServerModelCatalog.stageColumns(connection, typedName);
			var keys = keys(desired);
			changed |= output.id != 0
					&& (!Set.copyOf(output.columns).equals(Set.copyOf(shape)) || !output.keys.equals(keys)
							|| !"U".equals(output.kind) || output.columnstore != columnstore(model));
			if (changed) {
				if (!rebuildAllowed || incremental)
					throw new IllegalArgumentException(
							"SQL Server output structure changed; use rebuildStructure and fullRefresh: "
									+ model.name());
				rebuild(connection, model, "output columns, keys, kind or storage changed");
			}
			if (output.id == 0) {
				if (columnstore(model))
					desired.getIndexes().add("CCI_" + UUID.randomUUID().toString().replace("-", ""))
							.setIndexType(IndexType.ClusteredColumnStore);
				createTable(connection, desired);
				output.kind = "U";
			}
			String target = target(output);
			if (incremental) {
				String on = keys.stream().map(key -> "t." + identifier(key) + "=s." + identifier(key))
						.collect(Collectors.joining(" AND "));
				var updates = desired.getColumns().stream().map(Column::getName).filter(name -> !keys.contains(name))
						.toList();
				if (!updates.isEmpty())
					execute(connection,
							"UPDATE t SET "
									+ updates.stream().map(name -> identifier(name) + "=s." + identifier(name))
											.collect(Collectors.joining(","))
									+ " FROM " + target + " t JOIN " + typed + " s ON " + on,
							Map.of());
				execute(connection,
						"INSERT INTO " + target + " (" + columns + ") SELECT "
								+ desired.getColumns().stream().map(c -> "s." + identifier(c.getName()))
										.collect(Collectors.joining(","))
								+ " FROM " + typed + " s WHERE NOT EXISTS(SELECT 1 FROM " + target + " t WHERE " + on
								+ ")",
						Map.of());
			} else {
				execute(connection,
						(replacement == MigrationModelExecutionSettings.Replacement.TRUNCATE ? "TRUNCATE TABLE "
								: "DELETE FROM ") + target,
						Map.of());
				execute(connection, "INSERT INTO " + target + " WITH(TABLOCK) (" + columns + ") SELECT " + columns
						+ " FROM " + typed, Map.of());
			}
			writeMarker(connection, output, contract, fingerprint);
			// Keep one run's cache consistent if the caller builds a model again.
			output.columns.clear();
			output.columns.addAll(shape);
			output.keys.clear();
			output.keys.addAll(keys);
			output.columnstore = columnstore(model);
			built.add(model);
		} catch (SQLException | RuntimeException problem) {
			failure = problem;
			throw problem;
		} finally {
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT XACT_STATE()")) {
				rows.next();
				if (rows.getInt(1) == 1)
					for (int i = stages.size() - 1; i >= 0; i--)
						execute(connection, "DROP TABLE " + stages.get(i), Map.of());
			} catch (SQLException cleanup) {
				if (failure != null)
					failure.addSuppressed(cleanup);
				else
					throw cleanup;
			}
		}
	}

	private Table desired(MigrationModel model, Output output, Table source) {
		var table = new Table(output.name).setSchemaName(output.schema);
		MigrationModelOutputColumns.populate(model, table);
		if (!model.hasDeclaredColumns())
			for (var column : source.getColumns())
				table.getColumns().add(column.clone().setIdentity(false));
		for (var column : table.getColumns()) {
			validateType(column);
			if (column.getDataType().isCharacter() && column.getCollation() == null)
				column.setCollation(context.collation());
			if (columnstore(model) && context.major() < 14 && column.getLength() != null
					&& (column.getDataType().isCharacter() || column.getDataType().isBinary())
					&& type(column).toLowerCase(java.util.Locale.ROOT).contains("max"))
				throw new IllegalArgumentException(
						"SQL Server 2016 columnstore does not support max-length character/binary columns");
		}
		if (!model.primaryKey().isEmpty()) {
			table.setPrimaryKey(model.primaryKey().stream().map(key -> MigrationModelStages.find(table, key))
					.toArray(Column[]::new));
			var key = table.getConstraints().getPrimaryKeyConstraint();
			key.setName("PK_" + UUID.randomUUID().toString().replace("-", ""));
			if (columnstore(model))
				key.setIndexType(IndexType.BTree);
			for (var column : key.getColumns())
				if (column.getColumn().getDataType() == DataType.REAL
						|| column.getColumn().getDataType() == DataType.DOUBLE)
					throw new IllegalArgumentException(
							"SQL Server Transform does not support floating-point primary keys");
		}
		return table;
	}

	private void validateType(Column column) {
		if (!TYPES.contains(column.getDataType()))
			throw new IllegalArgumentException("Unsupported SQL Server Transform type: " + column.getDataType());
		if (column.getName() != null && column.getName().length() > 128)
			throw new IllegalArgumentException("SQL Server output column name exceeds 128 UTF-16 units");
		if (column.getDataType().isBinary() && column.getLength() == null)
			throw new IllegalArgumentException(
					"SQL Server binary output needs an explicit length: " + column.getName());
		Long length = column.getLength();
		if (length != null) {
			long maximum = switch (column.getDataType()) {
			case DECIMAL, NUMERIC -> 38;
			case CHAR, BINARY -> 8000;
			case NCHAR -> 4000;
			case NVARCHAR -> (1L << 30) - 1;
			case VARCHAR, VARBINARY -> Integer.MAX_VALUE;
			case TIME, TIMESTAMP, TIMESTAMP_WITH_TIMEZONE -> 7;
			default -> Long.MAX_VALUE;
			};
			if (length > maximum || length < 0)
				throw new IllegalArgumentException(
						"SQL Server output length/precision exceeds the type range: " + column.getName());
		}
		type(column);
	}

	private String type(Column column) {
		return dialect.createSqlBuilder().addTypeDefinition(column.clone().setCollation(null)).toString();
	}

	private String cast(Column column, String expression) {
		if (column.getDataType().isCharacter())
			expression = "CAST(" + expression + " AS nvarchar(max)) COLLATE " + collation(column);
		return "CAST(" + expression + " AS " + type(column) + ")";
	}

	private String exceedsLength(Column column, String expression) {
		if (column.getDataType().isBinary())
			return "DATALENGTH(" + expression + ")>" + column.getLength();
		boolean national = column.getDataType() == DataType.NCHAR || column.getDataType() == DataType.NVARCHAR;
		String converted = "CAST(" + expression + " AS nvarchar(max)) COLLATE " + collation(column);
		if (!national)
			converted = "CAST(" + converted + " AS varchar(max))";
		return "DATALENGTH(" + converted + ")>" + column.getLength() * (national ? 2 : 1);
	}

	private String collation(Column column) {
		String name = column.getCollation() == null ? context.collation() : column.getCollation();
		// COLLATE accepts a bare collation name, not a delimited identifier.
		// Names originate in server metadata; retain an explicit token check.
		if (name == null || !name.matches("[A-Za-z0-9_]+"))
			throw new IllegalArgumentException("Unsupported SQL Server collation name");
		return name;
	}

	private static String different(String left, String right) {
		return "(" + left + "<>" + right + " OR (" + left + " IS NULL AND " + right + " IS NOT NULL) OR (" + left
				+ " IS NOT NULL AND " + right + " IS NULL))";
	}

	private List<String> keys(Table table) {
		var key = table.getConstraints().getPrimaryKeyConstraint();
		return key == null ? List.of() : key.getColumns().stream().map(c -> c.getName()).toList();
	}

	private String contract(MigrationModel model, Table table) {
		String value = (columnstore(model) ? "COLUMNSTORE" : "ROWSTORE")
				+ table.getColumns().stream().sorted(java.util.Comparator.comparing(Column::getName))
						.map(c -> c.getName() + ":" + c.getDataType() + ":" + c.getLength() + ":" + c.getScale() + ":"
								+ c.isNotNull() + ":" + c.getCollation())
						.collect(Collectors.joining("|"))
				+ keys(table);
		try {
			return java.util.HexFormat.of().formatHex(
					java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
		} catch (java.security.NoSuchAlgorithmException impossible) {
			throw new IllegalStateException(impossible);
		}
	}

	private void createTable(Connection connection, Table table) throws SQLException {
		SqlFactory<Table> factory = dialect.createSqlFactoryRegistry().getSqlFactory(table, SqlType.CREATE);
		factory.getOptions().setCreateIfNotExists(false);
		factory.getOptions().setSetSearchPathToSchema(false);
		factory.getOptions().setDecorateSchemaName(table.getSchemaName() != null);
		factory.getOptions().setForceQuoteNames(true);
		for (var operation : factory.createSql(table))
			sessionExecute(connection, operation.getSqlText());
	}

	private void sessionExecute(Connection connection, String sql) throws SQLException {
		// Local temp DDL and SET options must survive the sp_executesql RPC scope.
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	private Table describe(Connection connection, String sql) throws SQLException {
		var table = new Table();
		var names = new java.util.HashSet<String>();
		try (var statement = connection.prepareStatement(
				"EXEC sys.sp_describe_first_result_set @tsql=?,@params=NULL,@browse_information_mode=0")) {
			statement.setNString(1, sql);
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					String name = rows.getString("name"), nativeType = rows.getString("system_type_name");
					if (name == null || name.isEmpty() || !names.add(name.toLowerCase(java.util.Locale.ROOT)))
						throw new IllegalArgumentException("SQL Server model columns need nonempty, unique aliases");
					var column = new Column(name).setNotNull(!rows.getBoolean("is_nullable"));
					String base = nativeType == null ? "" : nativeType.split("\\(", 2)[0];
					if (!dialect.setDbType(base, null, null, column))
						throw new IllegalArgumentException("Unsupported SQL Server model source type: " + base);
					if (base.equalsIgnoreCase("timestamp") || base.equalsIgnoreCase("rowversion"))
						column.setDataType(DataType.BINARY).setDataTypeName(null).setLength(8L);
					if (column.getDataType().isCharacter() || column.getDataType().isBinary()) {
						int width = rows.getInt("max_length");
						column.setLength(width < 0
								? (base.equalsIgnoreCase("nvarchar") ? (1L << 30) - 1 : (long) Integer.MAX_VALUE)
								: (long) width
										/ (base.equalsIgnoreCase("nvarchar") || base.equalsIgnoreCase("nchar") ? 2
												: 1));
					} else if (column.getDataType() == DataType.DECIMAL || column.getDataType() == DataType.NUMERIC)
						column.setLength((long) rows.getInt("precision")).setScale(rows.getInt("scale"));
					else if (Set.of(DataType.TIME, DataType.TIMESTAMP, DataType.TIMESTAMP_WITH_TIMEZONE)
							.contains(column.getDataType()))
						column.setLength((long) rows.getInt("scale")).setScale(null);
					column.setCollation(rows.getString("collation_name"));
					validateType(column);
					table.getColumns().add(column);
				}
			}
		}
		if (table.getColumns().isEmpty())
			throw new IllegalArgumentException("SQL Server model query has no result columns");
		return table;
	}

	private String parameterType(Object value) {
		if (value == null || value instanceof String || value instanceof Character || value instanceof java.io.Reader)
			return "nvarchar(max)";
		if (value instanceof byte[] || value instanceof java.io.InputStream)
			return "varbinary(max)";
		if (value instanceof Boolean)
			return "bit";
		if (value instanceof Byte || value instanceof Short)
			return "smallint";
		if (value instanceof Integer)
			return "int";
		if (value instanceof Long)
			return "bigint";
		if (value instanceof Float)
			return "real";
		if (value instanceof Double)
			return "float(53)";
		if (value instanceof java.math.BigDecimal decimal) {
			int scale = Math.max(0, decimal.scale());
			if (scale > 38 || decimal.precision() - decimal.scale() > 38 - scale)
				throw new IllegalArgumentException("SQL Server decimal parameter exceeds precision 38");
			return "decimal(38," + scale + ")";
		}
		if (value instanceof java.time.OffsetDateTime || value instanceof microsoft.sql.DateTimeOffset)
			return "datetimeoffset(7)";
		if (value instanceof java.sql.Timestamp || value instanceof java.time.LocalDateTime
				|| value instanceof java.util.Date && !(value instanceof java.sql.Date)
						&& !(value instanceof java.sql.Time))
			return "datetime2(7)";
		if (value instanceof java.sql.Date || value instanceof java.time.LocalDate)
			return "date";
		if (value instanceof java.sql.Time || value instanceof java.time.LocalTime)
			return "time(7)";
		throw new IllegalArgumentException(
				"Unsupported SQL Server model parameter type: " + value.getClass().getSimpleName());
	}

	private void writeMarker(Connection connection, Output output, String contract, String fingerprint)
			throws SQLException {
		var old = Marker.parse(output.marker);
		var marker = new Marker(identity(output), old == null ? UUID.randomUUID().toString() : old.token(), contract,
				fingerprint);
		try (var statement = connection.prepareStatement("EXEC sys."
				+ (old == null ? "sp_addextendedproperty" : "sp_updateextendedproperty")
				+ " @name=N'sqlapp.transform',@value=?,@level0type=N'SCHEMA',@level0name=?,@level1type=?,@level1name=?")) {
			statement.setString(1, marker.text());
			statement.setString(2, output.schema);
			statement.setString(3, output.kind == null ? "TABLE" : output.kind.equals("V") ? "VIEW" : "TABLE");
			statement.setString(4, output.name);
			statement.execute();
		}
		output.marker = marker.text();
		if (output.id == 0)
			output.id = -1;
	}

	private static boolean columnstore(MigrationModel model) {
		return model.storage() == MigrationModel.Storage.COLUMNSTORE;
	}

	private String target(Output output) {
		return qualified(output.schema, output.name);
	}

	private static String identity(Output output) {
		return output.schema + "\0" + output.name;
	}

	private static String stageName() {
		return "#sqlapp_model_" + UUID.randomUUID().toString().replace("-", "");
	}

	private String names(List<String> names) {
		return names.stream().map(this::identifier).collect(Collectors.joining(","));
	}

	private static String encode(String value) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
	}

	private static String decode(String value) {
		return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
	}
}
