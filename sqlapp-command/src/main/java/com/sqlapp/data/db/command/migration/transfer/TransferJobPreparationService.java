/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.transfer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import javax.sql.DataSource;

import com.sqlapp.data.db.command.migration.bulk.BulkMigrationJobConfigurationEditorIO;
import com.sqlapp.data.db.command.migration.bulk.BulkMigrationJobConfigurationResolver;
import com.sqlapp.data.db.command.migration.internal.AtomicMigrationFile;
import com.sqlapp.data.db.command.migration.internal.BoundedMigrationFile;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.SchemaUtils;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.YamlConverter;

/**
 * Shared read-only preparation of a direct copy and optional missing-table DDL.
 * Owns borrowed JDBC connections, never the caller's DataSources. Preparation
 * does not approve or execute a copy and does not create database objects.
 */
public final class TransferJobPreparationService {
	/**
	 * dataJob is null for SCHEMA_ONLY; schemaPreparation retains the planned Schema
	 * SQL.
	 */
	public record Prepared(Path directory, TransferJobConfigurationIO.Snapshot job, Path sourceSchemaFile,
			BulkMigrationJobConfigurationEditorIO.Snapshot dataJob, String planFingerprint, List<String> taskIds,
			List<String> warnings, TransferSchemaPreparation.Plan schemaPreparation) {
		public Prepared(Path directory, TransferJobConfigurationIO.Snapshot job, Path sourceSchemaFile,
				BulkMigrationJobConfigurationEditorIO.Snapshot dataJob, String planFingerprint, List<String> taskIds,
				List<String> warnings) {
			this(directory, job, sourceSchemaFile, dataJob, planFingerprint, taskIds, warnings,
					new TransferSchemaPreparation.Plan(planFingerprint, List.of(), warnings));
		}

		public Prepared(Path directory, TransferJobConfigurationIO.Snapshot job, Path sourceSchemaFile,
				BulkMigrationJobConfigurationEditorIO.Snapshot dataJob, String planFingerprint, List<String> taskIds) {
			this(directory, job, sourceSchemaFile, dataJob, planFingerprint, taskIds, List.of());
		}

		/**
		 * The proposed {@code CREATE VIEW} script for the source views that use the
		 * transferred tables, for review and for running after the copy; the transfer
		 * does not run it.
		 *
		 * @return the script in the prepared job directory, or {@code null} when none
		 *         was written
		 */
		public Path dependentViewScript() {
			if (directory == null) {
				return null;
			}
			final Path file = directory.resolve(TransferDependentObjects.VIEW_SCRIPT);
			return Files.isRegularFile(file) ? file : null;
		}

		public Prepared {
			taskIds = List.copyOf(taskIds);
			warnings = List.copyOf(warnings);
			Objects.requireNonNull(schemaPreparation, "schemaPreparation");
		}
	}

	/**
	 * Resolve both logical connections before borrowing either one, capture source
	 * metadata, and use the existing bulk planner/target validator. Output is
	 * placed in a new child of workspace; existing artifacts are never overwritten.
	 */
	public Prepared prepare(Path jobFile, Map<String, ? extends DataSource> connections, Path workspace)
			throws IOException {
		return prepare(jobFile, connections, workspace, null);
	}

	Prepared prepare(Path jobFile, Map<String, ? extends DataSource> connections, Path workspace,
			java.util.function.Consumer<String> draft) throws IOException {
		return prepare(jobFile, connections, workspace, draft, false);
	}

	Prepared prepare(Path jobFile, Map<String, ? extends DataSource> connections, Path workspace,
			java.util.function.Consumer<String> draft, boolean stagingBuffer) throws IOException {
		final var io = new TransferJobConfigurationIO();
		final var snapshot = io.read(jobFile);
		final var configuration = snapshot.configuration();
		if (configuration.dataMode() == TransferJobConfiguration.DataMode.FILE)
			throw new IllegalArgumentException("FILE transport requires separate export/import execution, which is not "
					+ "implemented in the direct-JDBC preparation path. No file export or database connection was started.");
		final var mapping = configuration.mappingFile() == null ? null
				: new TransferNameMappingIO().read(snapshot.mappingFile());
		Objects.requireNonNull(connections, "connections");
		final DataSource source = connections.get(configuration.source());
		final DataSource target = connections.get(configuration.target());
		if (source == null || target == null)
			throw new IllegalArgumentException("Supply runtime connections named " + configuration.source() + " and "
					+ configuration.target() + " before preparing this transfer job.");
		if (workspace == null || !Files.isDirectory(workspace) || !Files.isWritable(workspace))
			throw new IllegalArgumentException("Choose an existing writable workspace for transfer artifacts.");

		String phase = "opening runtime connections";
		try (var from = openConnection(source, "opening source connection");
				var to = openConnection(target, "opening target connection")) {
			phase = "configuring read-only source and target connections";
			TransferConnections.requestReadOnly(from);
			TransferConnections.requestReadOnly(to);
			phase = "checking supported database products";
			final Dialect sourceDialect = dialect(from);
			final Dialect targetDialect = dialect(to);
			final boolean nonTransactional = TransferConnections.nonTransactionalCopy(to);
			if (nonTransactional && configuration.dataMode() != TransferJobConfiguration.DataMode.SCHEMA_ONLY
					&& configuration
							.effectiveTargetPreparation() != TransferJobConfiguration.TargetPreparation.REQUIRE_EMPTY
					&& configuration
							.effectiveTargetPreparation() != TransferJobConfiguration.TargetPreparation.TABLE_REPLACE)
				throw new PreparationException(
						"Nontransactional targets support only REQUIRE_EMPTY initial copies or TABLE_REPLACE; STAGED_REPLACE and incremental LOAD require transactions.");
			if (configuration.dataMode() != TransferJobConfiguration.DataMode.SCHEMA_ONLY)
				validateInsertMethod(targetDialect, configuration);
			phase = "resolving source Schema metadata";
			final Schema originalSchema = readSchema(from, sourceDialect, configuration.sourceSchema());
			final Schema schema = TransferSourceOptions.project(originalSchema, sourceDialect, configuration);
			// Preflight reads update scan counters on PostgreSQL. These are observations,
			// not schema/data definitions, and must not invalidate the pinned transfer.
			schema.applyAll(object -> {
				if (object instanceof com.sqlapp.data.schemas.properties.StatisticsProperty<?> statistics)
					statistics.getStatistics().clear();
			});
			if (stagingBuffer)
				prepareStagingSchema(schema, snapshot.fingerprint());
			final String targetSchema = configuration.targetSchema() == null
					? targetDialect.getCatalogReader().getSchemaReader().getCurrentSchemaName(to)
					: configuration.targetSchema();
			if (targetSchema == null || targetSchema.isBlank())
				throw new PreparationException(
						"Set targetSchema explicitly; the target current schema is unavailable.");
			if (nonTransactional
					&& java.util.Objects.equals(sourceDialect.getProductName(), targetDialect.getProductName())
					&& configuration.schemaMode() != TransferJobConfiguration.SchemaMode.REQUIRE_EXISTING
					&& TransferSchemaOnlyPreparation.select(schema, configuration.tables()).stream()
							.anyMatch(table -> table.getDefinition() != null && !table.getDefinition().isEmpty()))
				throw new PreparationException(
						"Creating nontransactional targets from complete native DDL cannot safely rebind object identities. Prepare the target tables separately and use schemaMode: REQUIRE_EXISTING.");
			final String targetCatalog = to.getCatalog();
			phase = "capturing source Schema and resolving selected tables";
			final Path directory = Files.createTempDirectory(workspace.toAbsolutePath().normalize(), "transfer-");
			if (configuration.sourceOptions() != null)
				Files.writeString(directory.resolve("source-schema-original.xml"), originalSchema.asXml(),
						StandardCharsets.UTF_8);
			final Path xml = directory.resolve("source-schema.xml");
			AtomicMigrationFile.write(xml, temporary -> {
				try (var writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
					schema.writeXml(writer);
				} catch (javax.xml.stream.XMLStreamException failure) {
					throw new java.io.IOException("Unable to serialize source Schema metadata.");
				}
			});
			if (configuration.dataMode() == TransferJobConfiguration.DataMode.SCHEMA_ONLY) {
				phase = "planning schema-only target table creation";
				final var prepared = TransferSchemaOnlyPreparation.prepare(to, schema, snapshot, directory, xml,
						targetCatalog, targetSchema, mapping);
				return withDraft(prepared, targetDialect, draft);
			}
			final var definition = new LinkedHashMap<String, Object>();
			definition.put("schemaFile", "source-schema.xml");
			definition.put("schemaFingerprint",
					BoundedMigrationFile.sha256(xml, 16_777_216L, "maxSchemaBytes", "Schema"));
			final var tasks = new ArrayList<Map<String, Object>>();
			final var tasksById = new LinkedHashMap<String, Map<String, Object>>();
			final boolean incremental = configuration
					.effectiveTargetPreparation() == TransferJobConfiguration.TargetPreparation.INCREMENTAL;
			phase = "reading the incremental windows of the target";
			final Map<String, String> bounds;
			// The staging copy of an incremental replacement copies the reviewed windows.
			final Map<String, Map<String, String>> stagedWindows = stagingBuffer ? stagedWindows(jobFile) : Map.of();
			try {
				bounds = incremental ? TransferIncrementalWindow.bounds(to, targetDialect, targetSchema, configuration,
						mapping == null ? null : mapping.configuration()) : Map.of();
			} catch (IllegalArgumentException failure) {
				throw new PreparationException(failure.getMessage());
			}
			for (int index = 0; index < configuration.tables().size(); index++) {
				final var task = new LinkedHashMap<String, Object>();
				task.put("id", "transfer-table-" + (index + 1));
				task.put("table", configuration.tables().get(index));
				task.put("mode", incremental ? "UPSERT" : "INSERT");
				task.put("resume", false);
				if (nonTransactional) {
					task.put("fullScan", true);
					task.put("checkpointMode", "FILE");
					task.put("checkpointDirectory", "checkpoints");
				}
				// INCREMENTAL deletes the window of the target and refills it by key.
				task.put("requireEmptyTarget", !incremental);
				task.put("chunkSize", configuration.chunkSize());
				final String bound = bounds.get(configuration.tables().get(index));
				if (bound != null)
					task.put("rowFilter",
							Map.of("column", configuration.incrementalFor(configuration.tables().get(index)).cursor(),
									"lowerBound", bound));
				else if (stagedWindows.containsKey(task.get("id")))
					task.put("rowFilter", stagedWindows.get(task.get("id")));
				// Initial-copy jobs preserve source values, including identity keys used by
				// FKs.
				task.put("bulk",
						incremental
								|| configuration.effectiveInsertMethod() == com.sqlapp.jdbc.bulk.BulkInsertMethod.AUTO
										? Map.of("keepIdentity", true, "keepNulls", true)
										: Map.of("keepIdentity", true, "keepNulls", true, "insertMethod",
												configuration.effectiveInsertMethod().name()));
				final var selectedTable = TransferSchemaOnlyPreparation
						.select(schema, List.of(configuration.tables().get(index))).getFirst();
				final var cursor = configuration.incrementalFor(configuration.tables().get(index));
				if (cursor != null) {
					final var column = selectedTable.getColumns().get(cursor.cursor());
					if (column == null || !column.isNotNull())
						throw new PreparationException("The cursor " + cursor.cursor() + " of table "
								+ selectedTable.getName() + " must be a NOT NULL source column; rows with NULL"
								+ " would never be copied again.");
				}
				if (TransferKeylessChecks.requiresFullScan(selectedTable)) {
					if (incremental)
						throw new PreparationException("targetPreparation: INCREMENTAL copies by key; table "
								+ selectedTable.getName() + " has no usable NOT NULL primary key.");
					task.put("fullScan", true);
				}
				tasks.add(task);
				tasksById.put((String) task.get("id"), task);
			}
			definition.put("tasks", tasks);
			definition.put("verification", Map.of("enabled", configuration.verify()));
			final var bulkIO = new BulkMigrationJobConfigurationEditorIO();
			phase = "saving the generated bulk configuration";
			var bulk = bulkIO.write(directory.resolve("data-job.yaml"),
					TransferNameMappingIO.pinDataJob(new YamlConverter().toJsonString(definition), mapping), null);
			final var resolver = new BulkMigrationJobConfigurationResolver();
			phase = "resolving selected source tables and NOT NULL keys in the generated bulk configuration";
			final var selected = resolver.resolveJob(bulk.file().toFile(), from, bulk.fingerprint());
			phase = "projecting selected source names for transfer";
			final var projection = mapping == null ? null
					: TransferNameMappingProjection.project(schema,
							selected.plan().getTasks().stream().map(task -> task.getEffectiveSourceTable()).toList(),
							mapping.configuration());
			final var identities = new HashSet<String>();
			final var emptyStringWarnings = new ArrayList<String>();
			phase = "counting empty strings that the target stores as NULL";
			for (final var selectedTask : selected.plan().getTasks()) {
				final Table table = selectedTask.getEffectiveSourceTable();
				final String identity = identity(table.getCatalogName(), table.getSchemaName(), table.getName());
				if (!identities.add(identity))
					throw new PreparationException(
							"Multiple selections resolve to the same source table. Select each table once.");
				final var task = Objects.requireNonNull(tasksById.get(selectedTask.getTaskId()));
				task.put("table", identity);
				final var mapped = projection == null ? table : projection.bySourceName().get(table.getName());
				task.put("targetTable", targetIdentity(targetCatalog, targetSchema, mapped.getName()));
				// A computed column without a target translation is created as a regular
				// column; copy its source values instead of leaving it empty.
				if (configuration.schemaMode() != TransferJobConfiguration.SchemaMode.REQUIRE_EXISTING) {
					final var written = TransferCheckConversions.unresolvedComputed(table,
							TransferDefaultConversions.sourceDialect(schema, configuration.defaultConversion()),
							targetDialect, configuration.defaultConversion());
					if (!written.isEmpty())
						task.put("writeComputedColumns", written);
				}
				if (projection != null) {
					final var columns = new LinkedHashMap<String, String>();
					for (int column = 0; column < table.getColumns().size(); column++) {
						String sourceName = table.getColumns().get(column).getName();
						String targetName = mapped.getColumns().get(column).getName();
						if (!sourceName.equals(targetName))
							columns.put(sourceName, targetName);
					}
					task.put("columnMappings", columns);
					var conversions = projection.conversions(table.getName());
					if (!conversions.isEmpty())
						task.put("columnConversions", new LinkedHashMap<>(conversions));
					var copyTypes = projection.copyTypes(table.getName());
					if (!copyTypes.isEmpty())
						task.put("columnTypes", new LinkedHashMap<>(copyTypes));
				}
				// Oracle stores '' as NULL: count them, and copy them as NULL where the
				// column allows it, so verification compares what the target stores.
				@SuppressWarnings("unchecked")
				final var existing = (Map<String, String>) task.get("columnConversions");
				final var empty = TransferEmptyStrings.review(from, sourceDialect, targetDialect, table,
						existing == null ? List.of() : existing.keySet(), configuration.compatibilityPolicy());
				emptyStringWarnings.addAll(empty.warnings());
				if (!empty.conversions().isEmpty()) {
					final var conversions = existing == null ? new LinkedHashMap<String, String>()
							: new LinkedHashMap<>(existing);
					conversions.putAll(empty.conversions());
					task.put("columnConversions", conversions);
				}
			}
			bulk = bulkIO.write(bulk.file(),
					TransferNameMappingIO.pinDataJob(new YamlConverter().toJsonString(definition), mapping),
					bulk.fingerprint());
			phase = "resolving target table identities in the generated bulk configuration";
			var resolved = resolver.resolveJob(bulk.file().toFile(), from, bulk.fingerprint());
			var intervalPlan = TransferIntervalProjection.prepare(to, resolved.plan(), sourceDialect,
					configuration.schemaMode(), configuration
							.effectiveTargetPreparation() == TransferJobConfiguration.TargetPreparation.STAGED_REPLACE);
			if (TransferIntervalProjection.capture(schema, intervalPlan, to)) {
				AtomicMigrationFile.write(xml, temporary -> {
					try (var writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
						schema.writeXml(writer);
					} catch (javax.xml.stream.XMLStreamException failure) {
						throw new IOException("Unable to capture interval projection", failure);
					}
				});
				definition.put("schemaFingerprint",
						BoundedMigrationFile.sha256(xml, 16_777_216L, "maxSchemaBytes", "Schema"));
				bulk = bulkIO.write(bulk.file(),
						TransferNameMappingIO.pinDataJob(new YamlConverter().toJsonString(definition), mapping),
						bulk.fingerprint());
				resolved = resolver.resolveJob(bulk.file().toFile(), from, bulk.fingerprint());
				intervalPlan = TransferIntervalProjection.restore(resolved.plan());
			}
			phase = "validating target tables, columns, primary keys and empty-target conditions";
			final var compatibility = TransferSchemaPreparation.plan(to, schema, intervalPlan,
					configuration.schemaMode(), configuration.compatibilityPolicy(), projection,
					configuration.effectiveGeneratedKeyColumn(),
					configuration
							.effectiveTargetPreparation() == TransferJobConfiguration.TargetPreparation.STAGED_REPLACE
							|| configuration
									.effectiveTargetPreparation() == TransferJobConfiguration.TargetPreparation.TABLE_REPLACE,
					stagingBuffer, configuration.defaultConversion(), configuration.effectiveCreateForeignKeys(),
					configuration.targetConversion());
			final var copyWarnings = new ArrayList<>(compatibility.warnings());
			copyWarnings.addAll(TransferSourceOptions.warnings(schema, configuration));
			copyWarnings.addAll(emptyStringWarnings);
			phase = "listing source views and triggers that use the transferred tables";
			final var renamedTables = new java.util.HashMap<String, String>();
			for (var task : resolved.plan().getTasks())
				renamedTables.put(task.getEffectiveSourceTable().getName().toLowerCase(java.util.Locale.ROOT),
						task.getEffectiveTargetTable().getName());
			final var viewScript = new StringBuilder();
			copyWarnings.addAll(TransferDependentObjects.warnings(from, sourceDialect, schema,
					resolved.plan().getTasks().stream().map(task -> task.getEffectiveSourceTable().getName()).toList(),
					targetDialect, renamedTables, configuration.defaultConversion() == null ? List.of()
							: configuration.defaultConversion().mappings(),
					viewScript));
			if (!viewScript.isEmpty()) {
				// For review and for running after the copy; the transfer does not run it.
				Files.writeString(directory.resolve(TransferDependentObjects.VIEW_SCRIPT), viewScript.toString(),
						StandardCharsets.UTF_8);
				copyWarnings.add(TransferDependentObjects.CODE + " The proposed views are also written to "
						+ TransferDependentObjects.VIEW_SCRIPT + " in the prepared job directory.");
			}
			if (nonTransactional && configuration
					.effectiveTargetPreparation() == TransferJobConfiguration.TargetPreparation.TABLE_REPLACE)
				copyWarnings.add(
						"NON_TRANSACTIONAL_TARGET All stages are copied and verified before per-table publication. No cross-table rollback or shared snapshot; coordinate external writers. On failure inspect publication-state.json and retained table UUIDs before a fresh review.");
			else if (nonTransactional)
				copyWarnings.add(
						"NON_TRANSACTIONAL_TARGET Copy and verification have no shared target snapshot or rollback. Failed batches may remain; inspect and empty affected targets before a fresh copy. Automatic chunk resume/retry is disabled; coordinate external writers.");
			if (TransferConnections.nonTransactionalCopy(from))
				copyWarnings.add(
						"NON_TRANSACTIONAL_SOURCE Source reads have no shared snapshot; coordinate external writers. Target transaction guarantees do not provide a source snapshot.");
			if (incremental)
				copyWarnings.addAll(TransferIncrementalWindow.describe(configuration, bounds));
			// Counter state is independent of table creation and row-copy verification.
			if (intervalPlan != null)
				for (String check : TransferGeneratedKeyChecks.required(intervalPlan, targetDialect, configuration,
						TransferGeneratedKeySynchronization.synchronizes(configuration)))
					TransferSchemaPreparation.compatibility(configuration.compatibilityPolicy(), copyWarnings, check);
			for (String warning : TransferIntervalProjection.warnings(intervalPlan))
				TransferSchemaPreparation.compatibility(configuration.compatibilityPolicy(), copyWarnings, warning);
			for (var task : resolved.plan().getTasks())
				if (task.isFullScan())
					TransferSchemaPreparation.compatibility(configuration.compatibilityPolicy(), copyWarnings,
							TransferKeylessChecks.CODE + " Table " + task.getEffectiveSourceTable().getName()
									+ " uses full-scan INSERT without a usable NOT NULL primary key. Duplicate rows are preserved; verification compares externally sorted row hashes, including multiplicity. Verification chunk indexes are hash-sort positions, not source row positions. MERGE, resume and key-based repair are unavailable. Review the target key design; optional missing-table creation can add a target-only generated PK.");
			final var copyPlan = copyWarnings
					.equals(compatibility.warnings())
							? compatibility
							: TransferSchemaPreparation.withResults(TransferSchemaPreparation.withTables(
									TransferSchemaPreparation.result(compatibility.fingerprint(),
											compatibility.statements(), copyWarnings, configuration.schemaMode()),
									compatibility.tables()), compatibility);
			phase = "checking that the transfer definition has not changed";
			if (!io.read(jobFile).fingerprint().equals(snapshot.fingerprint()))
				throw new PreparationException("Transfer definition changed during preparation. Prepare it again.");
			TransferNameMappingIO.capture(mapping, directory);
			final var savedJob = io.write(directory.resolve("transfer.yaml"), snapshot.text(), null);
			return withDraft(new Prepared(directory, savedJob, xml, bulk, intervalPlan.getFingerprint(),
					resolved.plan().getTaskIds(), copyPlan.warnings(), copyPlan), targetDialect, draft);
		} catch (TransferSchemaPreparation.ValidationException failure) {
			throw failure;
		} catch (PreparationException failure) {
			throw new PreparationException(failure);
		} catch (Exception failure) {
			throw new PreparationException(phase, failure);
		}
	}

	private static Prepared withDraft(Prepared prepared, Dialect target, java.util.function.Consumer<String> draft) {
		if (draft != null)
			draft.accept(
					TransferSchemaSqlScript.render(prepared.schemaPreparation(), target, prepared.job().fingerprint()));
		return prepared;
	}

	private static Connection openConnection(DataSource source, String phase) throws java.sql.SQLException {
		try {
			return source.getConnection();
		} catch (java.sql.SQLException | RuntimeException failure) {
			throw new PreparationException(phase, failure);
		}
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Map<String, String>> stagedWindows(Path jobFile) throws java.io.IOException {
		final Path file = jobFile.resolveSibling(TransferStagedReplacement.WINDOWS_FILE);
		if (!Files.isRegularFile(file))
			return Map.of();
		return new com.sqlapp.util.JsonConverter()
				.fromJsonString(new String(BoundedMigrationFile.read(file, 1_048_576L, "maxWindowBytes", "Window"),
						StandardCharsets.UTF_8), Map.class);
	}

	static Dialect dialect(Connection connection) {
		final var dialect = DialectResolver.getInstance().getDialect(connection);
		if (dialect == null || dialect.getClass() == Dialect.class)
			throw new IllegalArgumentException("A supported database dialect is required.");
		return dialect;
	}

	static void validateInsertMethod(Dialect dialect, TransferJobConfiguration configuration) {
		try {
			com.sqlapp.jdbc.bulk.BulkInsertResolver.resolve(dialect, configuration.effectiveInsertMethod());
		} catch (IllegalArgumentException | IllegalStateException unavailable) {
			throw new TransferSchemaPreparation.ValidationException("Selected insertMethod "
					+ configuration.effectiveInsertMethod()
					+ " cannot be resolved for the target. Check registered bulk providers or choose JDBC_BATCH, then review again before execution.");
		}
	}

	static Schema readSchema(Connection connection, Dialect dialect, String requested) throws Exception {
		final var reader = dialect.getCatalogReader().getSchemaReader();
		String name = requested;
		if (name == null) {
			try {
				name = reader.getCurrentSchemaName(connection);
			} catch (java.sql.SQLFeatureNotSupportedException unavailable) {
				name = null;
			}
		}
		if (name != null)
			reader.setSchemaName(name);
		final String selected = name;
		final var schemas = reader.getAll(connection).stream()
				.filter(schema -> selected == null || selected.equals(schema.getName())).toList();
		if (schemas.size() != 1)
			throw new PreparationException(
					"Source schema must resolve uniquely. Set sourceSchema to an exact schema name.");
		final Schema schema = schemas.getFirst();
		final var tables = reader.getTableReader();
		tables.setCatalogName(schema.getCatalogName());
		tables.setSchemaName(schema.getName());
		tables.loadFull(connection, schema);
		TransferSequences.loadReferenced(connection, dialect, schema);
		SchemaUtils.validate(schema);
		return schema;
	}

	/**
	 * The target table of a task. A target connection without a catalog (Oracle)
	 * gives {@code .schema.table}: {@code schema.table} would keep the source
	 * table's catalog, such as a PostgreSQL database name, and the target table was
	 * then not found.
	 */
	private static String targetIdentity(String catalog, String schema, String table) {
		final String identity = identity(catalog, schema, table);
		return (catalog == null || catalog.isBlank()) && schema != null && !schema.isBlank() ? "." + identity
				: identity;
	}

	private static String identity(String catalog, String schema, String table) {
		final var parts = new ArrayList<String>();
		for (String part : new String[] { catalog, schema, table }) {
			if (part == null || part.isBlank())
				continue;
			if (part.contains("."))
				throw new PreparationException("Identifiers containing dots need explicit mapping support.");
			parts.add(part);
		}
		return String.join(".", parts);
	}

	/**
	 * Structured stage/SQL codes and selected library validation text. Raw driver
	 * messages, causes and suppressed cleanup exceptions are not retained.
	 */
	public static final class PreparationException extends IllegalArgumentException {
		private static final long serialVersionUID = 1L;
		private final String phase;
		private final String exceptionType;
		private final String sqlState;
		private final Integer vendorCode;
		private final String validationDetail;

		private PreparationException(String message) {
			super(message);
			phase = "checking transfer settings";
			exceptionType = "Validation";
			sqlState = null;
			vendorCode = null;
			validationDetail = message;
		}

		private PreparationException(PreparationException original) {
			super(original.getMessage());
			phase = original.phase;
			exceptionType = original.exceptionType;
			sqlState = original.sqlState;
			vendorCode = original.vendorCode;
			validationDetail = original.validationDetail;
		}

		private PreparationException(String phase, Throwable failure) {
			this(phase, failure.getClass().getSimpleName(), sql(failure), validation(failure));
		}

		private PreparationException(String phase, String type, java.sql.SQLException sql, String detail) {
			super("Transfer preparation failed while " + phase + " (" + type + "). "
					+ (detail == null ? "Check connection availability and the selected schemas/tables. "
							: detail + " ")
					+ (sql == null ? ""
							: "SQLState: " + (state(sql) == null ? "not provided" : state(sql)) + "; vendor code: "
									+ sql.getErrorCode() + ". ")
					+ "No copy or database DDL was executed.");
			this.phase = phase;
			exceptionType = type;
			sqlState = sql == null ? null : state(sql);
			vendorCode = sql == null ? null : sql.getErrorCode();
			validationDetail = detail;
		}

		public String phase() {
			return phase;
		}

		public String exceptionType() {
			return exceptionType;
		}

		public String sqlState() {
			return sqlState;
		}

		public Integer vendorCode() {
			return vendorCode;
		}

		public String validationDetail() {
			return validationDetail;
		}

		private static String state(java.sql.SQLException sql) {
			return sql.getSQLState() != null && sql.getSQLState().matches("[A-Za-z0-9]{5}") ? sql.getSQLState() : null;
		}

		private static java.sql.SQLException sql(Throwable failure) {
			final var seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Throwable, Boolean>());
			final var pending = new java.util.ArrayDeque<Throwable>();
			pending.add(failure);
			java.sql.SQLException fallback = null;
			while (!pending.isEmpty() && seen.size() < 64) {
				final var current = pending.removeFirst();
				if (!seen.add(current))
					continue;
				if (current instanceof java.sql.SQLException sql) {
					if (state(sql) != null)
						return sql;
					if (fallback == null)
						fallback = sql;
					if (sql.getNextException() != null)
						pending.add(sql.getNextException());
				}
				if (current.getCause() != null)
					pending.add(current.getCause());
			}
			return fallback;
		}

		private static String validation(Throwable failure) {
			final var frames = failure.getStackTrace();
			if (frames.length == 0)
				return null;
			final String owner = frames[0].getClassName();
			if (!owner.equals("com.sqlapp.jdbc.bulk.BulkMigrationTargetValidator")
					&& !owner.equals("com.sqlapp.data.db.command.migration.bulk.BulkMigrationJobConfigurationResolver"))
				return null;
			final String message = failure.getMessage();
			if (message == null)
				return null;
			final String safe = message.replaceAll("(?i)jdbc:[^\\s]*", "[JDBC URL]").replaceAll("\\p{Cntrl}", " ");
			return safe.length() > 2048 ? safe.substring(0, 2048) + "…" : safe;
		}
	}

	/**
	 * Keep a staging table's copy columns and primary key without target-side
	 * generation.
	 */
	static void prepareStagingSchema(Schema schema, String fingerprint) {
		for (var table : schema.getTables()) {
			for (var constraint : java.util.List.copyOf(table.getConstraints()))
				if (!(constraint instanceof com.sqlapp.data.schemas.UniqueConstraint unique && unique.isPrimaryKey()))
					table.getConstraints().remove(constraint);
			var primaryKey = table.getPrimaryKeyConstraint();
			if (primaryKey != null) {
				var keyIdentity = fingerprint + ":" + table.getName();
				primaryKey.setName("sqlapp_stage_pk_" + com.sqlapp.util.MessageDigests.SHA256
						.checksumAsString(keyIdentity.getBytes(StandardCharsets.UTF_8)).substring(0, 20));
			}
			table.getChildRelations().clear();
			table.getIndexes().clear();
			for (var column : table.getColumns()) {
				column.setIdentity(false).setDefaultValue(null).setFormula(null);
				if (column.getDataType().isAutoIncrementable())
					column.setDataType(column.getDataType().getSurrogate());
			}
		}
	}
}
