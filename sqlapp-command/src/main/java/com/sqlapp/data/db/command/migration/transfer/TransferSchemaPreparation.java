/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.transfer;

import java.sql.Connection;
import java.util.*;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.bulk.*;

/**
 * Read-only planning of missing tables and optional selected-table differences.
 * Schema SQL comes exclusively from the target dialect.
 */
public final class TransferSchemaPreparation {
	/**
	 * Controlled diagnostic without JDBC errors, connection strings or raw driver
	 * causes.
	 */
	public static final class ValidationException extends IllegalArgumentException {
		private static final long serialVersionUID = 1L;

		ValidationException(String message) {
			super(message);
		}
	}

	public record Statement(String taskId, String sql) {
	}

	/**
	 * Recorded target preparation intent, not execution status or schema
	 * equivalence.
	 */
	public enum TableAction {
		CREATE, USE_EXISTING, SKIP_EXISTING, APPLY_DIFFERENCES
	}

	public record TablePreparation(String taskId, String targetCatalog, String targetSchema, String targetTable,
			TableAction action) {
	}

	/**
	 * Planned Schema SQL.
	 *
	 * @param defaults structured results of column DEFAULT conversion for the
	 *                 planned SQL; warnings carry the same findings as text
	 */
	public record Plan(String fingerprint, List<Statement> statements, List<String> warnings,
			List<TablePreparation> tables, List<TransferDefaultConversion> defaults, List<TransferSequence> sequences,
			List<TableConversion> conversions, Boolean applicable) {
		public Plan(String fingerprint, List<Statement> statements, List<String> warnings,
				List<TablePreparation> tables, List<TransferDefaultConversion> defaults,
				List<TransferSequence> sequences) {
			this(fingerprint, statements, warnings, tables, defaults, sequences, List.of(), true);
		}

		public Plan(String fingerprint, List<Statement> statements, List<String> warnings,
				List<TablePreparation> tables, List<TransferDefaultConversion> defaults) {
			this(fingerprint, statements, warnings, tables, defaults, List.of());
		}

		public Plan(String fingerprint, List<Statement> statements, List<String> warnings,
				List<TablePreparation> tables) {
			this(fingerprint, statements, warnings, tables, List.of());
		}

		public Plan(String fingerprint, List<Statement> statements, List<String> warnings) {
			this(fingerprint, statements, warnings, List.of());
		}

		public Plan(String fingerprint, List<Statement> statements) {
			this(fingerprint, statements, List.of());
		}

		public Plan {
			statements = List.copyOf(statements);
			warnings = List.copyOf(warnings);
			tables = tables == null ? List.of() : List.copyOf(tables);
			defaults = defaults == null ? List.of() : List.copyOf(defaults);
			sequences = sequences == null ? List.of() : List.copyOf(sequences);
			conversions = conversions == null ? List.of() : List.copyOf(conversions);
			applicable = applicable == null ? Boolean.TRUE : applicable;
		}
	}

	/**
	 * XML snapshots make both inputs reviewable without mutable model ownership.
	 */
	public record TableConversion(String taskId, String originalXml, String candidateXml,
			List<com.sqlapp.data.db.dialect.TableMigration.Diagnostic> diagnostics) {
		public TableConversion {
			diagnostics = List.copyOf(diagnostics);
		}
	}

	/**
	 * A failed statement may have taken effect even when it did not return
	 * successfully.
	 */
	public record Progress(List<Statement> planned, int completedStatements, Integer attemptedStatement,
			List<String> warnings) {
		public Progress(List<Statement> planned, int completedStatements, Integer attemptedStatement) {
			this(planned, completedStatements, attemptedStatement, List.of());
		}

		public Progress {
			planned = List.copyOf(planned);
			warnings = List.copyOf(warnings);
		}
	}

	private TransferSchemaPreparation() {
	}

	/**
	 * Shared Schema SQL boundary; observers retain an uncertain attempt even when
	 * execute or close fails.
	 */
	static Progress execute(Connection target, Plan plan, java.util.function.Consumer<Progress> observer)
			throws java.sql.SQLException {
		if (!plan.applicable())
			throw new ValidationException("Target table conversions require review; plan is not applicable");
		int completed = 0;
		Progress progress = new Progress(plan.statements(), 0, null, plan.warnings());
		observer.accept(progress);
		for (int index = 0; index < plan.statements().size(); index++) {
			progress = new Progress(plan.statements(), completed, index + 1, plan.warnings());
			observer.accept(progress);
			try (var statement = target.createStatement()) {
				statement.execute(plan.statements().get(index).sql());
			}
			progress = new Progress(plan.statements(), ++completed, null, plan.warnings());
			observer.accept(progress);
		}
		return progress;
	}

	static Plan plan(Connection connection, Schema sourceSchema, BulkMigrationJobPlan data,
			TransferJobConfiguration.SchemaMode mode, TransferJobConfiguration.CompatibilityPolicy policy)
			throws Exception {
		return plan(connection, sourceSchema, data, mode, policy, null);
	}

	static Plan plan(Connection connection, Schema sourceSchema, BulkMigrationJobPlan data,
			TransferJobConfiguration.SchemaMode mode, TransferJobConfiguration.CompatibilityPolicy policy,
			TransferNameMappingProjection.Projection projection) throws Exception {
		return plan(connection, sourceSchema, data, mode, policy, projection, TransferKeylessChecks.GENERATED_COLUMN);
	}

	static Plan plan(Connection connection, Schema sourceSchema, BulkMigrationJobPlan data,
			TransferJobConfiguration.SchemaMode mode, TransferJobConfiguration.CompatibilityPolicy policy,
			TransferNameMappingProjection.Projection projection, String generatedKeyColumn) throws Exception {
		return plan(connection, sourceSchema, data, mode, policy, projection, generatedKeyColumn, false);
	}

	static Plan plan(Connection connection, Schema sourceSchema, BulkMigrationJobPlan data,
			TransferJobConfiguration.SchemaMode mode, TransferJobConfiguration.CompatibilityPolicy policy,
			TransferNameMappingProjection.Projection projection, String generatedKeyColumn, boolean structuralOnly)
			throws Exception {
		return plan(connection, sourceSchema, data, mode, policy, projection, generatedKeyColumn, structuralOnly,
				false);
	}

	static Plan plan(Connection connection, Schema sourceSchema, BulkMigrationJobPlan data,
			TransferJobConfiguration.SchemaMode mode, TransferJobConfiguration.CompatibilityPolicy policy,
			TransferNameMappingProjection.Projection projection, String generatedKeyColumn, boolean structuralOnly,
			boolean stagingBuffer) throws Exception {
		return plan(connection, sourceSchema, data, mode, policy, projection, generatedKeyColumn, structuralOnly,
				stagingBuffer, null);
	}

	static Plan plan(Connection connection, Schema sourceSchema, BulkMigrationJobPlan data,
			TransferJobConfiguration.SchemaMode mode, TransferJobConfiguration.CompatibilityPolicy policy,
			TransferNameMappingProjection.Projection projection, String generatedKeyColumn, boolean structuralOnly,
			boolean stagingBuffer, TransferJobConfiguration.DefaultConversion defaultConversion) throws Exception {
		return plan(connection, sourceSchema, data, mode, policy, projection, generatedKeyColumn, structuralOnly,
				stagingBuffer, defaultConversion, true);
	}

	/**
	 * @param createForeignKeys whether created tables get the foreign keys of their
	 *                          source tables; see
	 *                          {@link TransferJobConfiguration#effectiveCreateForeignKeys()}
	 */
	static Plan plan(Connection connection, Schema sourceSchema, BulkMigrationJobPlan data,
			TransferJobConfiguration.SchemaMode mode, TransferJobConfiguration.CompatibilityPolicy policy,
			TransferNameMappingProjection.Projection projection, String generatedKeyColumn, boolean structuralOnly,
			boolean stagingBuffer, TransferJobConfiguration.DefaultConversion defaultConversion,
			boolean createForeignKeys) throws Exception {
		return plan(connection, sourceSchema, data, mode, policy, projection, generatedKeyColumn, structuralOnly,
				stagingBuffer, defaultConversion, createForeignKeys, null);
	}

	static Plan plan(Connection connection, Schema sourceSchema, BulkMigrationJobPlan data,
			TransferJobConfiguration.SchemaMode mode, TransferJobConfiguration.CompatibilityPolicy policy,
			TransferNameMappingProjection.Projection projection, String generatedKeyColumn, boolean structuralOnly,
			boolean stagingBuffer, TransferJobConfiguration.DefaultConversion defaultConversion,
			boolean createForeignKeys, TransferJobConfiguration.TargetConversion targetConversion) throws Exception {
		if (projection != null) {
			final var warnings = new ArrayList<String>();
			if (projection.renamedIdentifiers() && !stagingBuffer
					&& mode != TransferJobConfiguration.SchemaMode.REQUIRE_EXISTING)
				mappingExpressions(policy, warnings);
			final var selections = data.getTasks().stream()
					.map(task -> new Selection(task.getTaskId(),
							projection.bySourceName().get(task.getEffectiveSourceTable().getName()),
							task.getEffectiveTargetTable(), task.getEffectiveSourceTable()))
					.toList();
			final var base = plan(connection, projection.schema(), selections, data.getFingerprint(), mode, policy,
					data, generatedKeyColumn, structuralOnly, defaultConversion, createForeignKeys, targetConversion);
			checkContracts(connection, projection, data, base.tables());
			warnings.addAll(base.warnings());
			return withResults(withTables(result(base.fingerprint(), base.statements(), warnings, mode), base.tables()),
					base);
		}
		return plan(connection, sourceSchema,
				data.getTasks().stream()
						.map(task -> new Selection(task.getTaskId(), task.getEffectiveSourceTable(),
								task.getEffectiveTargetTable()))
						.toList(),
				data.getFingerprint(), mode, policy, data, generatedKeyColumn, structuralOnly, defaultConversion,
				createForeignKeys, targetConversion);
	}

	/**
	 * Stops before any write when an existing target table cannot accept every row
	 * of a declared contract unchanged. New tables are created from the contract
	 * and need no check; APPLY_DIFFERENCES changes the table to the contract.
	 */
	private static void checkContracts(Connection connection, TransferNameMappingProjection.Projection projection,
			BulkMigrationJobPlan data, List<TablePreparation> tables) throws Exception {
		final var existing = new HashSet<String>();
		tables.stream().filter(table -> table.action() == TableAction.USE_EXISTING)
				.forEach(table -> existing.add(table.taskId()));
		final var checked = data.getTasks().stream().filter(task -> existing.contains(task.getTaskId())
				&& projection.contract(task.getEffectiveSourceTable().getName())).toList();
		if (checked.isEmpty())
			return;
		final var dialect = TransferJobPreparationService.dialect(connection);
		final var schemas = new HashMap<String, Schema>();
		final var problems = new ArrayList<String>();
		for (var task : checked) {
			final var target = task.getEffectiveTargetTable();
			final var schema = schemas.computeIfAbsent(Objects.toString(target.getSchemaName(), ""), name -> {
				try {
					return TransferJobPreparationService.readSchema(connection, dialect, target.getSchemaName());
				} catch (Exception e) {
					throw new IllegalStateException(e);
				}
			});
			final var actual = schema.getTables().stream().filter(table -> table.getName().equals(target.getName()))
					.findFirst()
					.or(() -> schema.getTables().stream()
							.filter(table -> table.getName().equalsIgnoreCase(target.getName())).findFirst())
					.orElse(null);
			if (actual == null)
				continue;
			final var declared = projection.bySourceName().get(task.getEffectiveSourceTable().getName());
			for (var problem : TransferTargetContract.violations(declared, actual))
				problems.add(diagnosticName(target.getName()) + "." + problem);
		}
		if (!problems.isEmpty())
			throw new ValidationException(
					"Existing target tables do not accept every row of their declared contract unchanged: "
							+ String.join("; ", problems)
							+ ". Nothing was written. Change the target tables or the declared columns, or load into a new table.");
	}

	/**
	 * Canonical table inputs shared by schema-only and data-transfer preparation.
	 */
	static record Selection(String getTaskId, Table getEffectiveSourceTable, Table getEffectiveTargetTable,
			Table originalSourceTable) {
		Selection(String id, Table source, Table target) {
			this(id, source, target, source);
		}
	}

	static Plan schemaOnly(Connection connection, Schema sourceSchema, List<Selection> tasks, String fingerprint,
			TransferJobConfiguration.CompatibilityPolicy policy) throws Exception {
		return plan(connection, sourceSchema, tasks, fingerprint, TransferJobConfiguration.SchemaMode.CREATE_MISSING,
				policy, null);
	}

	static Plan schemaOnly(Connection connection, Schema sourceSchema, List<Selection> tasks, String fingerprint,
			TransferJobConfiguration.CompatibilityPolicy policy, TransferJobConfiguration.SchemaMode mode)
			throws Exception {
		return plan(connection, sourceSchema, tasks, fingerprint, mode, policy, null);
	}

	private static Plan plan(Connection connection, Schema sourceSchema, List<Selection> tasks, String fingerprint,
			TransferJobConfiguration.SchemaMode mode, TransferJobConfiguration.CompatibilityPolicy policy,
			BulkMigrationJobPlan data) throws Exception {
		return plan(connection, sourceSchema, tasks, fingerprint, mode, policy, data,
				TransferKeylessChecks.GENERATED_COLUMN);
	}

	static Plan schemaOnly(Connection connection, Schema sourceSchema, List<Selection> tasks, String fingerprint,
			TransferJobConfiguration.CompatibilityPolicy policy, TransferJobConfiguration.SchemaMode mode,
			String generatedKeyColumn) throws Exception {
		return plan(connection, sourceSchema, tasks, fingerprint, mode, policy, null, generatedKeyColumn);
	}

	static Plan schemaOnly(Connection connection, Schema sourceSchema, List<Selection> tasks, String fingerprint,
			TransferJobConfiguration.CompatibilityPolicy policy, TransferJobConfiguration.SchemaMode mode,
			String generatedKeyColumn, TransferJobConfiguration.DefaultConversion defaultConversion) throws Exception {
		return plan(connection, sourceSchema, tasks, fingerprint, mode, policy, null, generatedKeyColumn, false,
				defaultConversion);
	}

	private static Plan plan(Connection connection, Schema sourceSchema, List<Selection> tasks, String fingerprint,
			TransferJobConfiguration.SchemaMode mode, TransferJobConfiguration.CompatibilityPolicy policy,
			BulkMigrationJobPlan data, String generatedKeyColumn) throws Exception {
		return plan(connection, sourceSchema, tasks, fingerprint, mode, policy, data, generatedKeyColumn, false);
	}

	private static Plan plan(Connection connection, Schema sourceSchema, List<Selection> tasks, String fingerprint,
			TransferJobConfiguration.SchemaMode mode, TransferJobConfiguration.CompatibilityPolicy policy,
			BulkMigrationJobPlan data, String generatedKeyColumn, boolean structuralOnly) throws Exception {
		return plan(connection, sourceSchema, tasks, fingerprint, mode, policy, data, generatedKeyColumn,
				structuralOnly, null);
	}

	private static Plan plan(Connection connection, Schema sourceSchema, List<Selection> tasks, String fingerprint,
			TransferJobConfiguration.SchemaMode mode, TransferJobConfiguration.CompatibilityPolicy policy,
			BulkMigrationJobPlan data, String generatedKeyColumn, boolean structuralOnly,
			TransferJobConfiguration.DefaultConversion defaultConversion) throws Exception {
		return plan(connection, sourceSchema, tasks, fingerprint, mode, policy, data, generatedKeyColumn,
				structuralOnly, defaultConversion, true);
	}

	private static Plan plan(Connection connection, Schema sourceSchema, List<Selection> tasks, String fingerprint,
			TransferJobConfiguration.SchemaMode mode, TransferJobConfiguration.CompatibilityPolicy policy,
			BulkMigrationJobPlan data, String generatedKeyColumn, boolean structuralOnly,
			TransferJobConfiguration.DefaultConversion defaultConversion, boolean createForeignKeys) throws Exception {
		return plan(connection, sourceSchema, tasks, fingerprint, mode, policy, data, generatedKeyColumn,
				structuralOnly, defaultConversion, createForeignKeys, null);
	}

	static Plan schemaOnly(Connection connection, Schema sourceSchema, List<Selection> tasks, String fingerprint,
			TransferJobConfiguration configuration) throws Exception {
		return plan(connection, sourceSchema, tasks, fingerprint, configuration.schemaMode(),
				configuration.compatibilityPolicy(), null, configuration.effectiveGeneratedKeyColumn(), false,
				configuration.defaultConversion(), configuration.effectiveCreateForeignKeys(),
				configuration.targetConversion());
	}

	private static Plan plan(Connection connection, Schema sourceSchema, List<Selection> tasks, String fingerprint,
			TransferJobConfiguration.SchemaMode mode, TransferJobConfiguration.CompatibilityPolicy policy,
			BulkMigrationJobPlan data, String generatedKeyColumn, boolean structuralOnly,
			TransferJobConfiguration.DefaultConversion defaultConversion, boolean createForeignKeys,
			TransferJobConfiguration.TargetConversion targetConversion) throws Exception {
		final var warnings = new ArrayList<String>();
		if (!Objects.equals(sourceSchema.getProductName(), connection.getMetaData().getDatabaseProductName()))
			compatibility(policy, warnings,
					"Source and target products differ. DDL/types are generated from the shared Schema with the target dialect; vendor semantics require review and testing.");
		// Generated-key counter checks depend on the transfer path and are added by
		// the callers (TransferGeneratedKeyChecks).
		if (mode == TransferJobConfiguration.SchemaMode.REQUIRE_EXISTING) {
			if (structuralOnly)
				BulkMigrationTargetValidator.validateStructure(connection, data);
			else
				BulkMigrationTargetValidator.validate(connection, data);
			return withTables(result(fingerprint, List.of(), warnings, mode),
					tablePreparations(tasks,
							tasks.stream().map(Selection::getTaskId).collect(java.util.stream.Collectors.toSet()), mode,
							data != null));
		}
		final Table first = tasks.getFirst().getEffectiveTargetTable();
		boolean schemaExists = false;
		final var availableSchemas = new java.util.TreeSet<String>();
		final var metadata = connection.getMetaData();
		// MySQL and MariaDB drivers report databases as catalogs, which sqlapp models
		// as schemas.
		final boolean catalogSchemas = com.sqlapp.jdbc.JdbcUtils.catalogsAreSchemas(metadata);
		final boolean nativeMetadata = !TransferJobPreparationService.dialect(connection).supportsJdbcTableMetadata();
		final var nativeSchema = nativeMetadata ? BulkMigrationTargetValidator.readNativeTargetSchema(connection, first)
				: null;
		if (nativeMetadata) {
			schemaExists = nativeSchema != null;
			if (schemaExists)
				availableSchemas.add(nativeSchema.getName());
		} else if (catalogSchemas)
			try (var catalogs = metadata.getCatalogs()) {
				while (catalogs.next()) {
					final String name = catalogs.getString("TABLE_CAT");
					if (name != null) {
						availableSchemas.add(name);
						if (availableSchemas.size() > 10)
							availableSchemas.pollLast();
					}
					if (Objects.equals(first.getSchemaName(), name))
						schemaExists = true;
				}
			}
		else
			try (var schemas = metadata.getSchemas()) {
				while (schemas.next()) {
					if (schemas.getString("TABLE_CATALOG") != null && first.getCatalogName() != null
							&& !Objects.equals(first.getCatalogName(), schemas.getString("TABLE_CATALOG")))
						continue;
					final String name = schemas.getString("TABLE_SCHEM");
					if (name != null) {
						availableSchemas.add(name);
						if (availableSchemas.size() > 10)
							availableSchemas.pollLast();
					}
					if (Objects.equals(first.getSchemaName(), name))
						schemaExists = true;
				}
			}
		if (!schemaExists)
			throw new ValidationException("Target schema " + diagnosticName(first.getSchemaName())
					+ " was not found in the selected catalog. "
					+ "CREATE_MISSING prepares tables inside an existing schema. Set targetSchema to an existing schema "
					+ "with its exact name/case, or create the schema separately with the intended owner and privileges, then review again. "
					+ "Existing schemas (up to 10): "
					+ (availableSchemas.isEmpty() ? "none reported by JDBC metadata"
							: availableSchemas.stream().limit(10).map(TransferSchemaPreparation::diagnosticName)
									.collect(java.util.stream.Collectors.joining(", ")))
					+ ".");
		final var names = new ArrayList<String>();
		if (nativeMetadata) {
			nativeSchema.getTables().forEach(table -> names.add(table.getName()));
			nativeSchema.getViews().forEach(view -> names.add(view.getName()));
		} else
			try (var objects = catalogSchemas ? metadata.getTables(first.getSchemaName(), null, "%", null)
					: metadata.getTables(first.getCatalogName(), null, "%", null)) {
				while (objects.next())
					if (Objects.equals(first.getSchemaName(),
							objects.getString(catalogSchemas ? "TABLE_CAT" : "TABLE_SCHEM")))
						names.add(objects.getString("TABLE_NAME"));
			}
		final var existing = new LinkedHashSet<String>();
		final var missing = new ArrayList<Selection>();
		for (var task : tasks) {
			final String name = task.getEffectiveTargetTable().getName();
			final var matches = names.stream().filter(actual -> actual.equalsIgnoreCase(name)).toList();
			if (matches.isEmpty())
				missing.add(task);
			else if (matches.size() == 1 && matches.getFirst().equals(name))
				existing.add(task.getTaskId());
			else
				throw new ValidationException(
						"Target identifier collides by case or is ambiguous. Resolve it before Schema preparation.");
		}
		if (!existing.isEmpty() && data != null) {
			if (structuralOnly)
				BulkMigrationTargetValidator.validateStructure(connection, data.selectTasks(existing));
			else
				BulkMigrationTargetValidator.validate(connection, data.selectTasks(existing));
		}
		if (data == null) {
			compatibility(policy, warnings,
					"Schema-only scope: selected tables, constraints and indexes only. Views, independent sequences (other than those column DEFAULTs use), routines, triggers and other schema objects are not copied. Review vendor-specific properties in generated DDL.");
			for (var task : tasks)
				if (existing.contains(task.getTaskId())
						&& mode != TransferJobConfiguration.SchemaMode.APPLY_DIFFERENCES)
					compatibility(policy, warnings,
							"Existing target table " + diagnosticName(task.getEffectiveTargetTable().getName())
									+ " is skipped without comparison or modification. Existing rows are untouched.");
		}
		final var dialect = TransferJobPreparationService.dialect(connection);
		final var registry = dialect.createSqlFactoryRegistry();
		if (mode == TransferJobConfiguration.SchemaMode.CREATE_MISSING_WITH_IDENTITY && !dialect.supportsIdentity())
			throw new ValidationException("Target dialect does not support CREATE_MISSING_WITH_IDENTITY");
		if (targetConversion != null && (!"ClickHouse".equals(dialect.getProductName())
				|| mode != TransferJobConfiguration.SchemaMode.CREATE_MISSING))
			throw new ValidationException("targetConversion.clickhouse requires ClickHouse CREATE_MISSING");
		registry.getOptions().setCreateIfNotExists(false);
		registry.getOptions().setDecorateSchemaName(true);
		registry.getOptions().setOutputCommit(false);
		final var remapped = new LinkedHashMap<String, Table>();
		for (var task : tasks)
			remapped.put(task.getEffectiveSourceTable().getName(), task.getEffectiveSourceTable().clone()
					.setCatalogName(first.getCatalogName()).setSchemaName(first.getSchemaName()));
		for (var task : tasks)
			for (var column : remapped.get(task.getEffectiveSourceTable().getName()).getColumns()) {
				var targetColumn = task.getEffectiveTargetTable().getColumns().get(column.getName());
				if (targetColumn != null && column.getDataType() != null
						&& column.getDataType().getMetaTtype() == com.sqlapp.data.db.datatype.MetaType.INTERVAL)
					TransferIntervalProjection.copyType(targetColumn, column);
			}
		final var statements = new ArrayList<Statement>();
		final var preparedTasks = mode == TransferJobConfiguration.SchemaMode.APPLY_DIFFERENCES ? tasks : missing;
		for (var task : preparedTasks) {
			final var source = task.getEffectiveSourceTable();
			ordinary(source, policy, warnings);
			final var target = remapped.get(source.getName());
			target.getSpecifics().remove(TransferIntervalProjection.SNAPSHOT);
			if (mode == TransferJobConfiguration.SchemaMode.CREATE_MISSING_WITH_IDENTITY
					&& (target.getPrimaryKeyConstraint() == null
							|| target.getPrimaryKeyConstraint().getColumns().isEmpty())) {
				if (target.getColumns().stream()
						.anyMatch(column -> column.getName().equalsIgnoreCase(generatedKeyColumn)))
					throw new ValidationException("Generated target key " + diagnosticName(generatedKeyColumn)
							+ " collides with a source/mapped column. Set generatedKeyColumn to an unused name, or prepare the target separately and use REQUIRE_EXISTING.");
				final var column = new com.sqlapp.data.schemas.Column(generatedKeyColumn)
						.setDataType(com.sqlapp.data.db.datatype.DataType.BIGINT).setIdentity(true).setNotNull(true);
				target.getColumns().add(column);
				String name = "sqlapp_pk_"
						+ com.sqlapp.util.MessageDigests.SHA256.checksumAsString(java.util.List
								.of(Objects.toString(target.getCatalogName(), ""),
										Objects.toString(target.getSchemaName(), ""), target.getName())
								.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)).substring(0, 20);
				if (target.getConstraints().get(name) != null)
					throw new ValidationException(
							"Generated target primary-key constraint name collides. Prepare the target separately and use REQUIRE_EXISTING.");
				target.setPrimaryKey(name, column);
				compatibility(policy, warnings, TransferKeylessChecks.GENERATED_TARGET_KEY + " Target table "
						+ target.getName() + " will add BIGINT identity primary key "
						+ diagnosticName(generatedKeyColumn)
						+ ". Values are generated only in the target, excluded from source copy/verification and are not business keys or inferred FK mappings. Review dialect CREATE SQL.");
			}
			if (!createForeignKeys)
				for (var fk : List.copyOf(target.getConstraints().getForeignKeyConstraints()))
					target.getConstraints().remove(fk);
			for (var fk : target.getConstraints().getForeignKeyConstraints()) {
				if (dialect.supportsTableMigration()
						&& !Objects.equals(sourceSchema.getProductName(), dialect.getProductName()))
					continue;
				if (fk.getRelatedTableSchemaName() != null
						&& !Objects.equals(fk.getRelatedTableSchemaName(), sourceSchema.getName())
						|| tasks.stream().noneMatch(candidate -> candidate.getEffectiveSourceTable().getName()
								.equals(fk.getRelatedTableName())))
					throw new ValidationException(
							"Select every referenced table from the same source schema before creating missing tables.");
				fk.setRelatedTableSchemaName(first.getSchemaName());
				final var parent = remapped.get(fk.getRelatedTableName());
				final var columns = fk.getRelatedColumns().stream().map(ref -> parent.getColumns().get(ref.getName()))
						.toArray(com.sqlapp.data.schemas.Column[]::new);
				// addAll retains explicit referenced columns; add(Column) may resolve against
				// the child table.
				fk.getRelatedColumns().clear();
				fk.getRelatedColumns().addAll(columns);
			}
		}
		final var sequences = TransferSequences.plan(connection, dialect, sourceSchema, first.getSchemaName());
		final var defaults = TransferDefaultConversions.apply(
				TransferDefaultConversions.sourceDialect(sourceSchema, defaultConversion), dialect, tasks,
				preparedTasks, remapped, data != null, policy, defaultConversion, sequences, warnings);
		TransferCheckConversions.apply(TransferDefaultConversions.sourceDialect(sourceSchema, defaultConversion),
				dialect, remapped, policy, defaultConversion, warnings);
		TransferCharacterLengths.apply(TransferDefaultConversions.sourceDialect(sourceSchema, defaultConversion),
				dialect, preparedTasks, remapped, policy, warnings);
		final var conversions = new ArrayList<TableConversion>();
		if (targetConversion != null && targetConversion.clickhouse() != null)
			for (String name : targetConversion.clickhouse().tables().keySet())
				if (!remapped.containsKey(name))
					throw new ValidationException("targetConversion names an unselected table: " + name);
		if (mode == TransferJobConfiguration.SchemaMode.CREATE_MISSING) {
			var sourceDialect = TransferDefaultConversions.sourceDialect(sourceSchema, defaultConversion);
			for (var task : missing) {
				var working = task.getEffectiveSourceTable();
				var original = task.originalSourceTable();
				var settings = targetConversion == null || targetConversion.clickhouse() == null
						? Map.<String, String>of()
						: targetConversion.clickhouse().settings(working.getName());
				var converted = com.sqlapp.data.db.dialect.TableMigration.convert(original,
						remapped.get(working.getName()), sourceDialect, dialect, settings);
				remapped.put(working.getName(), converted.candidate());
				if (!converted.diagnostics().isEmpty() || dialect.supportsTableMigration()
						&& !Objects.equals(sourceSchema.getProductName(), dialect.getProductName())) {
					var diagnostics = converted.diagnostics().stream()
							.map(d -> new com.sqlapp.data.db.dialect.TableMigration.Diagnostic(d.ruleId(), d.category(),
									task.getTaskId() + "/" + converted.candidate().getName() + "/" + d.definition(),
									d.source(), d.target(), d.definition(), d.columns(), d.treatment(), d.reason(),
									d.action(), d.staticCheck()))
							.toList();
					conversions.add(new TableConversion(task.getTaskId(), original.asXml(),
							converted.candidate().asXml(), diagnostics));
					for (var diagnostic : converted.diagnostics())
						warnings.add("[" + diagnostic.ruleId() + "] " + diagnostic.category() + ": "
								+ diagnostic.reason() + "; " + diagnostic.treatment());
				}
			}
		}
		TransferCheckConversions.collations(TransferDefaultConversions.sourceDialect(sourceSchema, defaultConversion),
				dialect, remapped, policy, warnings);
		// After apply: a computed column without a translation is a regular column.
		TransferCheckConversions.unboundedDecimals(dialect, remapped, policy, warnings);
		final var plannedSequences = sequences.planned();
		for (final var sequence : plannedSequences)
			if (sequence.action() == TransferSequence.Action.USE_EXISTING)
				compatibility(policy, warnings, TransferSchemaChangeChecks.SEQUENCE_EXISTING + " Target sequence "
						+ diagnosticName(sequence.name()) + " already exists and is used by column DEFAULTs as is"
						+ (sequence.differences().isEmpty() ? "; its increment, limit and CYCLE match the source"
								: ", but differs from the source: " + String.join(", ", sequence.differences())
										+ ". Generated keys will not continue the source's series; alter or drop the target sequence before cutover")
						+ (data != null ? ", and it is raised past the copied keys after the copy." : "."));
		final var sequenceStatements = sequences.statements(registry);
		if (mode == TransferJobConfiguration.SchemaMode.APPLY_DIFFERENCES)
			return withSequences(
					withDefaults(
							withTables(prepend(
									TransferSchemaDifferencePreparation.plan(connection, tasks, remapped, registry,
											fingerprint, warnings, policy,
											!Objects.equals(sourceSchema.getProductName(),
													connection.getMetaData().getDatabaseProductName())),
									sequenceStatements), tablePreparations(tasks, existing, mode, data != null)),
							defaults),
					plannedSequences);
		statements.addAll(sequenceStatements);
		// Access and other table-local namespaces may repeat a constraint name.
		// Give repeated names stable target identities; retain source metadata.
		final var constraintNames = new HashMap<String, Integer>();
		final var indexNames = new HashMap<String, Integer>();
		for (var table : remapped.values())
			for (var constraint : table.getConstraints())
				if (constraint.getName() != null)
					constraintNames.merge(constraint.getName().toUpperCase(Locale.ROOT), 1, Integer::sum);
		for (var table : remapped.values())
			for (var index : table.getIndexes())
				if (index.getName() != null)
					indexNames.merge(index.getName().toUpperCase(Locale.ROOT), 1, Integer::sum);
		final var reservedNames = new HashSet<>(constraintNames.keySet());
		reservedNames.addAll(indexNames.keySet());
		for (var task : missing) {
			final var target = remapped.get(task.getEffectiveSourceTable().getName());
			for (var constraint : target.getConstraints())
				if (constraint.getName() != null
						&& constraintNames.get(constraint.getName().toUpperCase(Locale.ROOT)) > 1) {
					final String originalName = constraint.getName();
					final String name = targetObjectName(target, originalName, "sqlapp_", reservedNames);
					compatibility(policy, warnings,
							TransferSchemaChangeChecks.NAME_ADJUSTMENT + " Repeated source constraint name "
									+ diagnosticName(originalName) + " on table " + diagnosticName(target.getName())
									+ " is generated as " + name
									+ " in CREATE SQL. Constraint columns and rules are retained.");
					constraint.setName(name);
				}
			for (var index : target.getIndexes())
				if (index.getName() != null && indexNames.get(index.getName().toUpperCase(Locale.ROOT)) > 1) {
					final String originalName = index.getName();
					final String name = targetObjectName(target, originalName, "sqlapp_i_", reservedNames);
					compatibility(policy, warnings,
							TransferSchemaChangeChecks.NAME_ADJUSTMENT + " Repeated source index name "
									+ diagnosticName(originalName) + " on table " + diagnosticName(target.getName())
									+ " is generated as " + name
									+ " in CREATE SQL. Index columns, ordering and uniqueness are retained.");
					index.setName(name);
				}
			if (!Objects.equals(sourceSchema.getProductName(), connection.getMetaData().getDatabaseProductName()))
				dropForeignIndexTypes(target, dialect, policy, warnings);
			final var operations = registry.createSql(target, SqlType.CREATE);
			if (operations.isEmpty())
				throw new ValidationException(
						"Target dialect cannot generate CREATE TABLE. Prepare tables separately and use REQUIRE_EXISTING.");
			for (var operation : operations) {
				if (operation.getSqlText() == null || operation.getSqlText().isBlank()
						|| operation.getSqlType() != SqlType.CREATE)
					throw new ValidationException(
							"Missing-table preparation requires executable CREATE operations only. Prepare tables separately and use REQUIRE_EXISTING.");
				statements.add(new Statement(task.getTaskId(), operation.getSqlText()));
			}
		}
		var planned = withSequences(withDefaults(withTables(result(fingerprint, statements, warnings, mode),
				tablePreparations(tasks, existing, mode, data != null)), defaults), plannedSequences);
		boolean applicable = policy != TransferJobConfiguration.CompatibilityPolicy.ERROR
				|| conversions.stream().flatMap(c -> c.diagnostics().stream())
						.allMatch(d -> d.category() == com.sqlapp.data.db.dialect.TableMigration.Category.CONVERSION);
		return withConversions(planned, conversions, applicable);
	}

	private static List<TablePreparation> tablePreparations(List<Selection> tasks, Set<String> existing,
			TransferJobConfiguration.SchemaMode mode, boolean copiesRows) {
		return tasks.stream().map(task -> {
			var target = task.getEffectiveTargetTable();
			TableAction action = !existing.contains(task.getTaskId()) ? TableAction.CREATE
					: mode == TransferJobConfiguration.SchemaMode.APPLY_DIFFERENCES ? TableAction.APPLY_DIFFERENCES
							: copiesRows ? TableAction.USE_EXISTING : TableAction.SKIP_EXISTING;
			return new TablePreparation(task.getTaskId(), target.getCatalogName(), target.getSchemaName(),
					target.getName(), action);
		}).toList();
	}

	static Plan withTables(Plan plan, List<TablePreparation> tables) {
		if (tables.isEmpty())
			return plan;
		String canonical = new com.sqlapp.util.JsonConverter().toJsonString(List.of(plan.fingerprint(), tables));
		return new Plan(
				"sha256:" + com.sqlapp.util.MessageDigests.SHA256
						.checksumAsString(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
				plan.statements(), plan.warnings(), tables, plan.defaults(), plan.sequences(), plan.conversions(),
				plan.applicable());
	}

	/**
	 * Attaches default conversion results. The fingerprint is unchanged: the
	 * conversions are already reflected in the planned SQL and warnings.
	 */
	static Plan withDefaults(Plan plan, List<TransferDefaultConversion> defaults) {
		if (defaults.isEmpty() && plan.defaults().isEmpty())
			return plan;
		return new Plan(plan.fingerprint(), plan.statements(), plan.warnings(), plan.tables(), defaults,
				plan.sequences(), plan.conversions(), plan.applicable());
	}

	/**
	 * Attaches the sequences the planned defaults use. The fingerprint is
	 * unchanged: created sequences are already in the planned SQL.
	 */
	static Plan withSequences(Plan plan, List<TransferSequence> sequences) {
		if (sequences.isEmpty() && plan.sequences().isEmpty())
			return plan;
		return new Plan(plan.fingerprint(), plan.statements(), plan.warnings(), plan.tables(), plan.defaults(),
				sequences, plan.conversions(), plan.applicable());
	}

	/**
	 * Clears index types of another product that the target dialect does not keep,
	 * such as SQL Server CLUSTERED for MySQL, so CREATE uses the target's default
	 * type. B-tree, the usual default, is cleared without a warning.
	 */
	static void dropForeignIndexTypes(Table target, com.sqlapp.data.db.dialect.Dialect dialect,
			TransferJobConfiguration.CompatibilityPolicy policy, List<String> warnings) {
		final var dropped = new ArrayList<String>();
		final var indexes = new java.util.LinkedHashMap<com.sqlapp.data.schemas.Index, String>();
		for (final var index : target.getIndexes())
			indexes.put(index, index.getName());
		for (final var constraint : target.getConstraints().getUniqueConstraints())
			if (constraint.getIndex() != null)
				indexes.put(constraint.getIndex(), constraint.getName());
		for (final var entry : indexes.entrySet()) {
			final var index = entry.getKey();
			final var type = index.getIndexType();
			if (type == null || dialect.keepsIndexType(target, index, type))
				continue;
			index.setIndexType((com.sqlapp.data.schemas.IndexType) null);
			if (type != com.sqlapp.data.schemas.IndexType.BTree)
				dropped.add(diagnosticName(entry.getValue()) + " (" + type.name() + ")");
		}
		if (!dialect.supportsIndexNullsOrder())
			for (final var entry : indexes.entrySet())
				for (final var column : entry.getKey().getColumns()) {
					final var order = column.getNullsOrder();
					if (order == null)
						continue;
					column.setNullsOrder((com.sqlapp.data.schemas.NullsOrder) null);
					// Keys without NULLs, and the common ASC NULLS LAST / DESC NULLS FIRST
					// default, lose nothing worth reporting.
					final var tableColumn = column.getName() == null ? null : target.getColumns().get(column.getName());
					final boolean descending = column.getOrder() == com.sqlapp.data.schemas.Order.Desc;
					if ((tableColumn == null || !tableColumn.isNotNull())
							&& order != (descending ? com.sqlapp.data.schemas.NullsOrder.NullsFirst
									: com.sqlapp.data.schemas.NullsOrder.NullsLast))
						dropped.add(diagnosticName(entry.getValue()) + " (" + column.getName() + " "
								+ (descending ? "DESC " : "") + order.getDisplayName() + ")");
				}
		if (!dropped.isEmpty())
			compatibility(policy, warnings,
					TransferSchemaChangeChecks.INDEX_TYPE + " Table " + diagnosticName(target.getName())
							+ ": index types not used by " + dialect.getProductName()
							+ " (or NULLS FIRST/LAST it cannot state) are dropped and the target default is used: "
							+ String.join(", ", dropped) + ". Index columns, ordering and uniqueness are retained.");
	}

	/** Runs {@code first} before the planned statements. */
	static Plan prepend(Plan plan, List<Statement> first) {
		if (first.isEmpty())
			return plan;
		final var statements = new ArrayList<Statement>(first);
		statements.addAll(plan.statements());
		final String canonical = new com.sqlapp.util.JsonConverter().toJsonString(List.of(plan.fingerprint(), first));
		return new Plan(
				"sha256:" + com.sqlapp.util.MessageDigests.SHA256
						.checksumAsString(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
				statements, plan.warnings(), plan.tables(), plan.defaults(), plan.sequences(), plan.conversions(),
				plan.applicable());
	}

	/** Attaches the default conversions and sequences of {@code from}. */
	static Plan withConversions(Plan plan, List<TableConversion> conversions, boolean applicable) {
		String canonical = new com.sqlapp.util.JsonConverter()
				.toJsonString(List.of(plan.fingerprint(), conversions, applicable));
		String fingerprint = conversions.isEmpty() && applicable ? plan.fingerprint()
				: "sha256:" + com.sqlapp.util.MessageDigests.SHA256
						.checksumAsString(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8));
		return new Plan(fingerprint, plan.statements(), plan.warnings(), plan.tables(), plan.defaults(),
				plan.sequences(), conversions, applicable);
	}

	static Plan withResults(Plan plan, Plan from) {
		return withConversions(withSequences(withDefaults(plan, from.defaults()), from.sequences()), from.conversions(),
				from.applicable());
	}

	private static String targetObjectName(Table table, String originalName, String prefix, Set<String> reserved)
			throws Exception {
		final String identity = String.join("\u0000", Objects.toString(table.getCatalogName(), ""),
				Objects.toString(table.getSchemaName(), ""), table.getName(), originalName);
		final String name = prefix + HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
				.digest(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8))).substring(0, 20);
		if (!reserved.add(name.toUpperCase(Locale.ROOT)))
			throw new ValidationException(
					"Generated target object name collides. Rename the source constraint or index, or prepare the target table separately.");
		return name;
	}

	static Plan result(String fingerprint, List<Statement> statements, List<String> warnings,
			TransferJobConfiguration.SchemaMode mode) {
		if (mode == TransferJobConfiguration.SchemaMode.REQUIRE_EXISTING && warnings.isEmpty())
			return new Plan(fingerprint, statements);
		final String canonical = new com.sqlapp.util.JsonConverter()
				.toJsonString(List.of(mode.name(), fingerprint, statements, warnings));
		return new Plan(
				"sha256:" + com.sqlapp.util.MessageDigests.SHA256
						.checksumAsString(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
				statements, warnings);
	}

	private static String diagnosticName(String name) {
		if (name == null)
			return "(unspecified)";
		final String printable = name.replaceAll("\\p{Cntrl}", " ");
		return "'" + (printable.length() > 128 ? printable.substring(0, 128) + "…" : printable).replace("'", "''")
				+ "'";
	}

	static void compatibility(TransferJobConfiguration.CompatibilityPolicy policy, List<String> warnings,
			String message) {
		if (policy == TransferJobConfiguration.CompatibilityPolicy.ERROR)
			throw new ValidationException(message);
		warnings.add(message);
	}

	static void mappingExpressions(TransferJobConfiguration.CompatibilityPolicy policy, List<String> warnings) {
		compatibility(policy, warnings, TransferSchemaChangeChecks.MAPPING_EXPRESSIONS
				+ " Table/column names are mapped; column names in CHECK conditions, computed columns and index predicates are renamed token by token, other SQL text is kept, and defaults keep their source text except where translated for another product. Review Schema SQL and adjust source expressions where necessary.");
	}

	private static void ordinary(Table table, TransferJobConfiguration.CompatibilityPolicy policy,
			List<String> warnings) {
		if (table.getTableType() == Table.TableType.Temporary || table.getPartitioning() != null
				|| table.getPartitionParent() != null || !table.getInherits().isEmpty())
			compatibility(policy, warnings, "Table " + table.getName()
					+ ": temporary, partitioned or inherited structure; inspect generated DDL for retained and omitted vendor properties.");
		for (var column : table.getColumns())
			if (column.isIdentity() || column.getDefaultValue() != null || column.getFormula() != null
					|| column.getDomainName() != null)
				compatibility(policy, warnings, "Table " + table.getName() + ", column " + column.getName()
						+ ": identity/default/generated/domain semantics require testing of DDL, dependencies and subsequent inserts.");
	}
}
