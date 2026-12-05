/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.transfer;

import java.util.List;

/**
 * Connection-free intent for an initial RDB transfer. Connection names refer to
 * runtime-supplied connections, not URLs or persisted credentials. This
 * definition alone is neither an executable plan nor an execution approval.
 */
@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
public record TransferJobConfiguration(int formatVersion, String source, String target, List<String> tables,
		SchemaMode schemaMode, String sourceSchema, String targetSchema, String mappingFile, Integer chunkSize,
		Boolean verify, DataMode dataMode, FileTransfer files, CompatibilityPolicy compatibilityPolicy,
		@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT) Boolean allowDestructiveSchemaChanges,
		String generatedKeyColumn, com.sqlapp.jdbc.bulk.BulkInsertMethod insertMethod,
		TargetPreparation targetPreparation, GeneratedKeyCounterMode generatedKeyCounters,
		DefaultConversion defaultConversion,
		@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Boolean createForeignKeys,
		@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY) java.util.Map<String, Incremental> incremental,
		TargetConversion targetConversion, SourceOptions sourceOptions) {

	/** Retains the constructor predating explicit dialect conversion settings. */
	public TransferJobConfiguration(int formatVersion, String source, String target, List<String> tables,
			SchemaMode schemaMode, String sourceSchema, String targetSchema, String mappingFile, Integer chunkSize,
			Boolean verify, DataMode dataMode, FileTransfer files, CompatibilityPolicy compatibilityPolicy,
			Boolean allowDestructiveSchemaChanges, String generatedKeyColumn,
			com.sqlapp.jdbc.bulk.BulkInsertMethod insertMethod, TargetPreparation targetPreparation,
			GeneratedKeyCounterMode generatedKeyCounters, DefaultConversion defaultConversion,
			Boolean createForeignKeys, java.util.Map<String, Incremental> incremental) {
		this(formatVersion, source, target, tables, schemaMode, sourceSchema, targetSchema, mappingFile, chunkSize,
				verify, dataMode, files, compatibilityPolicy, allowDestructiveSchemaChanges, generatedKeyColumn,
				insertMethod, targetPreparation, generatedKeyCounters, defaultConversion, createForeignKeys,
				incremental, null, null);
	}

	public record TargetConversion(ClickHouseConversion clickhouse) {
		public TargetConversion {
			if (clickhouse == null)
				throw new IllegalArgumentException("targetConversion needs clickhouse settings");
		}
	}

	public record ClickHouseConversion(SkipIndexes indexes, java.util.Map<String, TableLayout> tables) {
		public ClickHouseConversion {
			tables = tables == null ? java.util.Map.of() : java.util.Map.copyOf(tables);
		}

		public java.util.Map<String, String> settings(String table) {
			var result = new java.util.LinkedHashMap<String, String>();
			if (indexes != null) {
				result.put("indexMode", indexes.mode().name());
				if (indexes.type() != null)
					result.put("indexType", indexes.type());
				result.put("granularity", indexes.granularity().toString());
			}
			var layout = tables.get(table);
			if (layout != null) {
				if (layout.orderBy() != null)
					result.put("orderBy", layout.orderBy());
				if (layout.partitionBy() != null)
					result.put("partitionBy", layout.partitionBy());
			}
			return result;
		}
	}

	public enum IndexConversionMode {
		OMIT, SKIP_INDEX
	}

	public record SkipIndexes(IndexConversionMode mode, String type, Integer granularity) {
		public SkipIndexes {
			mode = mode == null ? IndexConversionMode.OMIT : mode;
			granularity = granularity == null ? 1 : granularity;
			if (granularity < 1 || mode == IndexConversionMode.SKIP_INDEX && (type == null || type.isBlank()))
				throw new IllegalArgumentException("SKIP_INDEX needs a type and positive granularity");
			if (mode == IndexConversionMode.OMIT && type != null)
				throw new IllegalArgumentException("index type requires SKIP_INDEX");
		}
	}

	public record TableLayout(String partitionBy, String orderBy) {
	}

	public record SourceOptions(ClickHouseSource clickhouse) {
		public SourceOptions {
			if (clickhouse == null)
				throw new IllegalArgumentException("sourceOptions needs clickhouse settings");
		}
	}

	public enum StringType {
		BINARY, TEXT
	}

	public record ClickHouseSource(StringType stringType) {
		public ClickHouseSource {
			stringType = stringType == null ? StringType.BINARY : stringType;
		}
	}

	/**
	 * How an {@link TargetPreparation#INCREMENTAL} job finds the rows to copy again
	 * for one table.
	 *
	 * @param cursor   NOT NULL source column that only grows when a row is inserted
	 *                 or updated, such as an update time or an ascending key
	 * @param lookback how far below the largest cursor value of the target the
	 *                 window starts: an ISO-8601 duration such as {@code PT10M} for
	 *                 a date-time cursor, a non-negative number for a numeric
	 *                 cursor; omitted means 0
	 */
	public record Incremental(String cursor, String lookback) {
		public Incremental {
			if (cursor == null || cursor.isBlank())
				throw new IllegalArgumentException("An incremental table needs a cursor column.");
			if (lookback != null && lookback.isBlank())
				lookback = null;
			if (lookback != null)
				try {
					if (lookback.startsWith("P") || lookback.startsWith("p")) {
						if (java.time.Duration.parse(lookback).isNegative())
							throw new IllegalArgumentException();
					} else if (new java.math.BigDecimal(lookback).signum() < 0)
						throw new IllegalArgumentException();
				} catch (RuntimeException e) {
					throw new IllegalArgumentException("lookback must be a non-negative ISO-8601 duration, such as"
							+ " PT10M, or a non-negative number: " + lookback);
				}
		}
	}

	/** Retains the constructor without {@code incremental}. */
	public TransferJobConfiguration(int formatVersion, String source, String target, List<String> tables,
			SchemaMode schemaMode, String sourceSchema, String targetSchema, String mappingFile, Integer chunkSize,
			Boolean verify, DataMode dataMode, FileTransfer files, CompatibilityPolicy compatibilityPolicy,
			Boolean allowDestructiveSchemaChanges, String generatedKeyColumn,
			com.sqlapp.jdbc.bulk.BulkInsertMethod insertMethod, TargetPreparation targetPreparation,
			GeneratedKeyCounterMode generatedKeyCounters, DefaultConversion defaultConversion,
			Boolean createForeignKeys) {
		this(formatVersion, source, target, tables, schemaMode, sourceSchema, targetSchema, mappingFile, chunkSize,
				verify, dataMode, files, compatibilityPolicy, allowDestructiveSchemaChanges, generatedKeyColumn,
				insertMethod, targetPreparation, generatedKeyCounters, defaultConversion, createForeignKeys, null);
	}

	/**
	 * The cursor settings of a selected table, or null when the whole table is the
	 * window.
	 */
	public Incremental incrementalFor(final String table) {
		return incremental == null ? null : incremental.get(table);
	}

	/**
	 * Retains the constructor without {@code createForeignKeys}: created tables get
	 * the foreign keys of their source tables.
	 */
	public TransferJobConfiguration(int formatVersion, String source, String target, List<String> tables,
			SchemaMode schemaMode, String sourceSchema, String targetSchema, String mappingFile, Integer chunkSize,
			Boolean verify, DataMode dataMode, FileTransfer files, CompatibilityPolicy compatibilityPolicy,
			Boolean allowDestructiveSchemaChanges, String generatedKeyColumn,
			com.sqlapp.jdbc.bulk.BulkInsertMethod insertMethod, TargetPreparation targetPreparation,
			GeneratedKeyCounterMode generatedKeyCounters, DefaultConversion defaultConversion) {
		this(formatVersion, source, target, tables, schemaMode, sourceSchema, targetSchema, mappingFile, chunkSize,
				verify, dataMode, files, compatibilityPolicy, allowDestructiveSchemaChanges, generatedKeyColumn,
				insertMethod, targetPreparation, generatedKeyCounters, defaultConversion, null);
	}

	/**
	 * Whether tables that the job creates get the foreign keys of their source
	 * tables. {@code createForeignKeys: false} creates them without, for a target
	 * such as an analytical engine where foreign keys get in the way: DuckDB, for
	 * example, cannot replace rows that a foreign key references. Existing tables
	 * are not changed.
	 */
	public boolean effectiveCreateForeignKeys() {
		return !Boolean.FALSE.equals(createForeignKeys);
	}

	/**
	 * Optional control of column DEFAULT conversion in target Schema SQL.
	 *
	 * @param sourceProductName         product that produced the source Schema;
	 *                                  overrides the Schema metadata, for example
	 *                                  for hand-written XML without it
	 * @param sourceProductMajorVersion major version of that product
	 * @param strict                    when {@code true}, any approximate or
	 *                                  unresolved conversion stops preparation
	 *                                  after all defaults are analyzed
	 * @param columns                   per-column decisions, by target table and
	 *                                  column name after name mapping
	 * @param expressions               whole-DEFAULT rewrites applied to every
	 *                                  column when the products differ
	 * @param functions                 function renames applied to every column
	 *                                  whose DEFAULT is one call of the function
	 * @param differences               severity per difference kind (INFO, WARNING
	 *                                  or UNRESOLVED); takes precedence over
	 *                                  {@code strict}. UNRESOLVED leaves such
	 *                                  defaults out of the target
	 */
	@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
	public record DefaultConversion(String sourceProductName, Integer sourceProductMajorVersion, Boolean strict,
			List<ColumnDefault> columns, List<DefaultMapping> expressions, List<DefaultMapping> functions,
			java.util.Map<com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration.Difference, com.sqlapp.data.db.dialect.MigrationDiagnostic.Severity> differences) {
		/** Retains the constructor without mappings. */
		public DefaultConversion(final String sourceProductName, final Integer sourceProductMajorVersion,
				final Boolean strict, final List<ColumnDefault> columns) {
			this(sourceProductName, sourceProductMajorVersion, strict, columns, null, null, null);
		}

		/** Retains the constructor without difference severities. */
		public DefaultConversion(final String sourceProductName, final Integer sourceProductMajorVersion,
				final Boolean strict, final List<ColumnDefault> columns, final List<DefaultMapping> expressions,
				final List<DefaultMapping> functions) {
			this(sourceProductName, sourceProductMajorVersion, strict, columns, expressions, functions, null);
		}

		public DefaultConversion {
			if (differences != null && differences.entrySet().stream()
					.anyMatch(entry -> entry.getKey() == null || entry.getValue() == null))
				throw new IllegalArgumentException(
						"defaultConversion.differences maps a difference to INFO, WARNING or UNRESOLVED.");
			differences = differences == null || differences.isEmpty() ? java.util.Map.of()
					: java.util.Collections.unmodifiableMap(new java.util.EnumMap<>(differences));
			expressions = expressions == null ? List.of() : List.copyOf(expressions);
			functions = functions == null ? List.of() : List.copyOf(functions);
			unique("expressions", expressions);
			unique("functions", functions);
			for (final var mapping : expressions)
				try {
					mapping.toExpression();
				} catch (final IllegalArgumentException e) {
					throw new IllegalArgumentException("defaultConversion.expressions: " + e.getMessage(), e);
				}
			for (final var mapping : functions)
				try {
					mapping.toFunction();
				} catch (final IllegalArgumentException e) {
					throw new IllegalArgumentException("defaultConversion.functions: " + e.getMessage(), e);
				}
			if (sourceProductName != null
					&& (sourceProductName.isBlank() || !sourceProductName.equals(sourceProductName.strip())))
				throw new IllegalArgumentException(
						"defaultConversion.sourceProductName must be a product name without surrounding whitespace.");
			if (sourceProductMajorVersion != null && (sourceProductName == null || sourceProductMajorVersion < 0))
				throw new IllegalArgumentException(
						"defaultConversion.sourceProductMajorVersion requires sourceProductName and must not be negative.");
			columns = columns == null ? List.of() : List.copyOf(columns);
			final var seen = new java.util.HashSet<List<String>>();
			for (final var column : columns)
				if (!seen.add(List.of(column.table(), column.column())))
					throw new IllegalArgumentException("defaultConversion.columns names " + column.table() + "."
							+ column.column() + " more than once.");
		}

		/** Whether strict conversion was requested. */
		public boolean strictConversion() {
			return Boolean.TRUE.equals(strict);
		}

		/**
		 * Conversion mappings: expressions first, then functions, each in listed order.
		 */
		public List<com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration.Mapping> mappings() {
			final var mappings = new java.util.ArrayList<com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration.Mapping>();
			expressions.forEach(mapping -> mappings.add(mapping.toExpression()));
			functions.forEach(mapping -> mappings.add(mapping.toFunction()));
			return mappings;
		}

		/**
		 * Returns a copy whose column decision for {@code decision.table()} and
		 * {@code decision.column()} is replaced by {@code decision}, or added.
		 */
		public DefaultConversion withColumn(final ColumnDefault decision) {
			final var updated = new java.util.ArrayList<ColumnDefault>();
			boolean replaced = false;
			for (final var column : columns)
				if (column.table().equals(decision.table()) && column.column().equals(decision.column())) {
					if (!replaced)
						updated.add(decision);
					replaced = true;
				} else
					updated.add(column);
			if (!replaced)
				updated.add(decision);
			return new DefaultConversion(sourceProductName, sourceProductMajorVersion, strict, updated, expressions,
					functions, differences);
		}

		private static void unique(final String name, final List<DefaultMapping> mappings) {
			final var seen = new java.util.HashSet<String>();
			for (final var mapping : mappings)
				if (!seen.add(mapping.source().strip().toLowerCase(java.util.Locale.ROOT)))
					throw new IllegalArgumentException(
							"defaultConversion." + name + " names source " + mapping.source() + " more than once.");
		}
	}

	/**
	 * A source to target rewrite: target SQL for an expression mapping, a target
	 * function name for a function mapping.
	 */
	public record DefaultMapping(String source, String target) {
		public DefaultMapping {
			if (source == null || source.isBlank() || target == null || target.isBlank())
				throw new IllegalArgumentException("defaultConversion mappings require source and target.");
		}

		com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration.Mapping.Expression toExpression() {
			return new com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration.Mapping.Expression(source, target);
		}

		com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration.Mapping.Function toFunction() {
			return new com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration.Mapping.Function(source.strip(),
					target.strip());
		}
	}

	/**
	 * Explicit DEFAULT for one target column: either {@code replace} with target
	 * SQL or {@code remove: true}. It takes precedence over conversion.
	 */
	public record ColumnDefault(String table, String column, String replace, Boolean remove) {
		public ColumnDefault {
			if (table == null || table.isBlank() || column == null || column.isBlank())
				throw new IllegalArgumentException("defaultConversion.columns entries require table and column.");
			final boolean removal = Boolean.TRUE.equals(remove);
			if (remove != null && !removal)
				throw new IllegalArgumentException(
						"defaultConversion.columns remove must be true; omit it to replace the DEFAULT.");
			if (removal == (replace != null))
				throw new IllegalArgumentException("defaultConversion.columns entry " + table + "." + column
						+ " requires exactly one of replace or remove: true.");
			if (replace != null && replace.isBlank())
				throw new IllegalArgumentException("defaultConversion.columns entry " + table + "." + column
						+ " has a blank replace; use remove: true to omit the DEFAULT.");
		}

		/** The corresponding conversion override. */
		public com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration.Override toOverride() {
			return replace != null
					? new com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration.Override.Replace(replace)
					: new com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration.Override.Remove();
		}
	}

	/** Returns a copy with other DEFAULT conversion settings. */
	public TransferJobConfiguration withDefaultConversion(final DefaultConversion defaultConversion) {
		return new TransferJobConfiguration(formatVersion, source, target, tables, schemaMode, sourceSchema,
				targetSchema, mappingFile, chunkSize, verify, dataMode, files, compatibilityPolicy,
				allowDestructiveSchemaChanges, generatedKeyColumn, insertMethod, targetPreparation,
				generatedKeyCounters, defaultConversion, createForeignKeys, incremental, targetConversion,
				sourceOptions);
	}

	/**
	 * Adds or replaces one column DEFAULT decision, keeping other conversion
	 * settings.
	 */
	public TransferJobConfiguration withColumnDefault(final ColumnDefault decision) {
		final DefaultConversion current = defaultConversion == null ? new DefaultConversion(null, null, null, null)
				: defaultConversion;
		return withDefaultConversion(current.withColumn(decision));
	}

	/** Retains the constructor without DEFAULT conversion settings. */
	public TransferJobConfiguration(int formatVersion, String source, String target, List<String> tables,
			SchemaMode schemaMode, String sourceSchema, String targetSchema, String mappingFile, Integer chunkSize,
			Boolean verify, DataMode dataMode, FileTransfer files, CompatibilityPolicy compatibilityPolicy,
			Boolean allowDestructiveSchemaChanges, String generatedKeyColumn,
			com.sqlapp.jdbc.bulk.BulkInsertMethod insertMethod, TargetPreparation targetPreparation,
			GeneratedKeyCounterMode generatedKeyCounters) {
		this(formatVersion, source, target, tables, schemaMode, sourceSchema, targetSchema, mappingFile, chunkSize,
				verify, dataMode, files, compatibilityPolicy, allowDestructiveSchemaChanges, generatedKeyColumn,
				insertMethod, targetPreparation, generatedKeyCounters, null);
	}

	public enum TargetPreparation {
		REQUIRE_EMPTY, STAGED_REPLACE,
		/**
		 * Copies again only a window of each table: the rows whose cursor is at or
		 * above the largest cursor value of the target minus the lookback, or the whole
		 * table when it has no cursor or the target is empty. The window of the target
		 * is deleted and refilled from the source by key, then verified against the
		 * same window of the source. Rows deleted from the source below the window stay
		 * in the target.
		 */
		INCREMENTAL,
		/** Verified table-by-table publication; not one multi-table transaction. */
		TABLE_REPLACE
	}

	/**
	 * What happens to identity/serial generators after keys are copied with their
	 * values. SYNCHRONIZE raises each generator past the imported keys (never
	 * back); WARN only reports the columns. Omitted means SYNCHRONIZE on databases
	 * that allow it implicitly; Db2 is synchronized only when SYNCHRONIZE is set
	 * explicitly.
	 */
	public enum GeneratedKeyCounterMode {
		SYNCHRONIZE, WARN
	}

	public TransferJobConfiguration(int formatVersion, String source, String target, List<String> tables,
			SchemaMode schemaMode, String sourceSchema, String targetSchema, String mappingFile, Integer chunkSize,
			Boolean verify, DataMode dataMode, FileTransfer files, CompatibilityPolicy compatibilityPolicy,
			Boolean allowDestructiveSchemaChanges, String generatedKeyColumn,
			com.sqlapp.jdbc.bulk.BulkInsertMethod insertMethod, TargetPreparation targetPreparation) {
		this(formatVersion, source, target, tables, schemaMode, sourceSchema, targetSchema, mappingFile, chunkSize,
				verify, dataMode, files, compatibilityPolicy, allowDestructiveSchemaChanges, generatedKeyColumn,
				insertMethod, targetPreparation, null);
	}

	@com.fasterxml.jackson.annotation.JsonIgnore
	public GeneratedKeyCounterMode effectiveGeneratedKeyCounters() {
		return generatedKeyCounters == null ? GeneratedKeyCounterMode.SYNCHRONIZE : generatedKeyCounters;
	}

	/**
	 * Whether SYNCHRONIZE was set explicitly, which databases such as Db2 require.
	 */
	@com.fasterxml.jackson.annotation.JsonIgnore
	public boolean explicitGeneratedKeyCounters() {
		return generatedKeyCounters == GeneratedKeyCounterMode.SYNCHRONIZE;
	}

	public TransferJobConfiguration(int formatVersion, String source, String target, List<String> tables,
			SchemaMode schemaMode, String sourceSchema, String targetSchema, String mappingFile, Integer chunkSize,
			Boolean verify, DataMode dataMode, FileTransfer files, CompatibilityPolicy compatibilityPolicy,
			Boolean allowDestructiveSchemaChanges, String generatedKeyColumn,
			com.sqlapp.jdbc.bulk.BulkInsertMethod insertMethod) {
		this(formatVersion, source, target, tables, schemaMode, sourceSchema, targetSchema, mappingFile, chunkSize,
				verify, dataMode, files, compatibilityPolicy, allowDestructiveSchemaChanges, generatedKeyColumn,
				insertMethod, null);
	}

	@com.fasterxml.jackson.annotation.JsonIgnore
	public TargetPreparation effectiveTargetPreparation() {
		return targetPreparation == null ? TargetPreparation.REQUIRE_EMPTY : targetPreparation;
	}

	public TransferJobConfiguration(int formatVersion, String source, String target, List<String> tables,
			SchemaMode schemaMode, String sourceSchema, String targetSchema, String mappingFile, Integer chunkSize,
			Boolean verify, DataMode dataMode, FileTransfer files, CompatibilityPolicy compatibilityPolicy,
			Boolean allowDestructiveSchemaChanges, String generatedKeyColumn) {
		this(formatVersion, source, target, tables, schemaMode, sourceSchema, targetSchema, mappingFile, chunkSize,
				verify, dataMode, files, compatibilityPolicy, allowDestructiveSchemaChanges, generatedKeyColumn, null);
	}

	@com.fasterxml.jackson.annotation.JsonIgnore
	public com.sqlapp.jdbc.bulk.BulkInsertMethod effectiveInsertMethod() {
		return insertMethod == null ? com.sqlapp.jdbc.bulk.BulkInsertMethod.AUTO : insertMethod;
	}

	/**
	 * Retains the previous constructor; an omitted generated key name defaults to
	 * ID.
	 */
	public TransferJobConfiguration(int formatVersion, String source, String target, List<String> tables,
			SchemaMode schemaMode, String sourceSchema, String targetSchema, String mappingFile, Integer chunkSize,
			Boolean verify, DataMode dataMode, FileTransfer files, CompatibilityPolicy compatibilityPolicy,
			Boolean allowDestructiveSchemaChanges) {
		this(formatVersion, source, target, tables, schemaMode, sourceSchema, targetSchema, mappingFile, chunkSize,
				verify, dataMode, files, compatibilityPolicy, allowDestructiveSchemaChanges, null);
	}

	@com.fasterxml.jackson.annotation.JsonIgnore
	public String effectiveGeneratedKeyColumn() {
		return generatedKeyColumn == null ? TransferKeylessChecks.GENERATED_COLUMN : generatedKeyColumn;
	}

	/**
	 * Retains the existing construction API; data-impacting changes are not
	 * authorized by default.
	 */
	public TransferJobConfiguration(int formatVersion, String source, String target, List<String> tables,
			SchemaMode schemaMode, String sourceSchema, String targetSchema, String mappingFile, Integer chunkSize,
			Boolean verify, DataMode dataMode, FileTransfer files, CompatibilityPolicy compatibilityPolicy) {
		this(formatVersion, source, target, tables, schemaMode, sourceSchema, targetSchema, mappingFile, chunkSize,
				verify, dataMode, files, compatibilityPolicy, false);
	}

	public enum CompatibilityPolicy {
		WARN, ERROR
	}

	public TransferJobConfiguration(int formatVersion, String source, String target, List<String> tables,
			SchemaMode schemaMode, String sourceSchema, String targetSchema, String mappingFile, Integer chunkSize,
			Boolean verify, DataMode dataMode, FileTransfer files) {
		this(formatVersion, source, target, tables, schemaMode, sourceSchema, targetSchema, mappingFile, chunkSize,
				verify, dataMode, files, CompatibilityPolicy.WARN);
	}

	/**
	 * Transfer intent; SCHEMA_ONLY prepares definitions without a source row-copy
	 * job.
	 */
	public enum DataMode {
		JDBC_DIRECT, FILE, SCHEMA_ONLY
	}

	public enum FileFormat {
		CSV, JSONL, TSV
	}

	public enum TemporalPolicy {
		WARN, ERROR
	}

	/** A header is one parsed record, including any quoted line breaks. */
	public enum HeaderMode {
		VALIDATE, SKIP, NONE
	}

	public enum EmptyFieldMode {
		NULL, EMPTY_STRING
	}

	/**
	 * Saved file-transport intent, not a claim that export/import is implemented.
	 * CSV/TSV exporters must reject literal null-token collisions rather than lose
	 * data.
	 */
	@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
	public record FileTransfer(String directory, FileFormat format, String encoding, String nullValue,
			TemporalPolicy unsupportedTemporalPolicy, HeaderMode headerMode, EmptyFieldMode emptyFieldMode) {
		public FileTransfer(String directory, FileFormat format, String encoding, String nullValue) {
			this(directory, format, encoding, nullValue, TemporalPolicy.WARN, null);
		}

		public FileTransfer(String directory, FileFormat format, String encoding, String nullValue,
				TemporalPolicy unsupportedTemporalPolicy) {
			this(directory, format, encoding, nullValue, unsupportedTemporalPolicy, null);
		}

		public FileTransfer(String directory, FileFormat format, String encoding, String nullValue,
				TemporalPolicy unsupportedTemporalPolicy, HeaderMode headerMode) {
			this(directory, format, encoding, nullValue, unsupportedTemporalPolicy, headerMode, null);
		}

		public FileTransfer {
			unsupportedTemporalPolicy = unsupportedTemporalPolicy == null ? TemporalPolicy.WARN
					: unsupportedTemporalPolicy;
			if (directory == null || directory.isBlank())
				throw new IllegalArgumentException("files.directory is required for file transport.");
			format = format == null ? FileFormat.CSV : format;
			emptyFieldMode = emptyFieldMode == null ? EmptyFieldMode.NULL : emptyFieldMode;
			if (format == FileFormat.JSONL && emptyFieldMode != EmptyFieldMode.NULL)
				throw new IllegalArgumentException("JSONL uses native JSON values; omit files.emptyFieldMode.");
			headerMode = headerMode == null ? format == FileFormat.JSONL ? HeaderMode.NONE : HeaderMode.VALIDATE
					: headerMode;
			if (format == FileFormat.JSONL && headerMode != HeaderMode.NONE)
				throw new IllegalArgumentException("JSONL has no header row; omit files.headerMode or use NONE.");
			encoding = encoding == null ? "UTF-8" : encoding;
			final java.nio.charset.Charset charset = java.nio.charset.Charset.forName(encoding);
			encoding = charset.name();
			if (format != FileFormat.JSONL) {
				final char delimiter = format == FileFormat.TSV ? '\t' : ',';
				if (nullValue != null && (nullValue.isBlank()
						|| nullValue.chars().anyMatch(c -> c == delimiter || c == '"' || c == '\r' || c == '\n')))
					throw new IllegalArgumentException(format
							+ " files require an explicit nonblank nullValue without delimiters, quotes or line breaks.");
				if (nullValue != null && !charset.newEncoder().canEncode(nullValue))
					throw new IllegalArgumentException(format + " nullValue must be representable in files.encoding.");
				if (emptyFieldMode != EmptyFieldMode.NULL && nullValue == null)
					throw new IllegalArgumentException(
							"Empty text mode requires files.nullValue to distinguish exported SQL NULL.");
			} else if (nullValue != null) {
				throw new IllegalArgumentException("JSONL uses JSON null; omit files.nullValue.");
			}
		}
	}

	/** Target preparation; differences are opt-in and limited to SCHEMA_ONLY. */
	public enum SchemaMode {
		CREATE_MISSING, REQUIRE_EXISTING, APPLY_DIFFERENCES, CREATE_MISSING_WITH_IDENTITY
	}

	/** Common initial-copy intent with verification and default chunk sizing. */
	public TransferJobConfiguration(String source, String target, List<String> tables, SchemaMode schemaMode) {
		this(1, source, target, tables, schemaMode, null, null, null, null, null);
	}

	/** Retains the original direct-JDBC construction API and defaults. */
	public TransferJobConfiguration(int formatVersion, String source, String target, List<String> tables,
			SchemaMode schemaMode, String sourceSchema, String targetSchema, String mappingFile, Integer chunkSize,
			Boolean verify) {
		this(formatVersion, source, target, tables, schemaMode, sourceSchema, targetSchema, mappingFile, chunkSize,
				verify, null, null);
	}

	public TransferJobConfiguration {
		if (targetConversion != null && schemaMode != SchemaMode.CREATE_MISSING)
			throw new IllegalArgumentException("targetConversion requires CREATE_MISSING");
		if (generatedKeyColumn != null) {
			if (schemaMode != SchemaMode.CREATE_MISSING_WITH_IDENTITY)
				throw new IllegalArgumentException("generatedKeyColumn requires CREATE_MISSING_WITH_IDENTITY.");
			if (generatedKeyColumn.isBlank() || !generatedKeyColumn.equals(generatedKeyColumn.strip())
					|| generatedKeyColumn.codePoints().anyMatch(Character::isISOControl)
					|| !java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(generatedKeyColumn))
				throw new IllegalArgumentException(
						"generatedKeyColumn must be a nonblank Unicode column name without control or surrounding whitespace.");
		}
		allowDestructiveSchemaChanges = Boolean.TRUE.equals(allowDestructiveSchemaChanges);
		compatibilityPolicy = compatibilityPolicy == null ? CompatibilityPolicy.WARN : compatibilityPolicy;
		if (formatVersion != 1)
			throw new IllegalArgumentException("Transfer job formatVersion must be 1.");
		source = connectionName(source, "source");
		target = connectionName(target, "target");
		if (tables == null || tables.isEmpty() || tables.stream().anyMatch(value -> value == null || value.isBlank()))
			throw new IllegalArgumentException("Select at least one source table with a nonblank identity.");
		tables = List.copyOf(tables);
		if (tables.stream().distinct().count() != tables.size())
			throw new IllegalArgumentException("Select each source table only once.");
		if (schemaMode == null)
			throw new IllegalArgumentException("Choose schemaMode: CREATE_MISSING or REQUIRE_EXISTING.");
		if ((sourceSchema != null && sourceSchema.isBlank()) || (targetSchema != null && targetSchema.isBlank()))
			throw new IllegalArgumentException("Omit unspecified schema names rather than using blank names.");
		if (mappingFile != null && mappingFile.isBlank())
			throw new IllegalArgumentException("Omit mappingFile when no explicit mapping is needed.");
		chunkSize = chunkSize == null ? 10_000 : chunkSize;
		if (chunkSize < 1 || chunkSize > 1_000_000)
			throw new IllegalArgumentException("chunkSize must be between 1 and 1000000.");
		dataMode = dataMode == null ? DataMode.JDBC_DIRECT : dataMode;
		if (dataMode == DataMode.SCHEMA_ONLY && insertMethod != null)
			throw new IllegalArgumentException("insertMethod requires a data-copy job.");
		verify = verify == null ? dataMode != DataMode.SCHEMA_ONLY : verify;
		if (targetPreparation == TargetPreparation.TABLE_REPLACE
				&& (dataMode != DataMode.JDBC_DIRECT || !verify || schemaMode != SchemaMode.REQUIRE_EXISTING))
			throw new IllegalArgumentException(
					"TABLE_REPLACE requires verified JDBC_DIRECT and schemaMode: REQUIRE_EXISTING.");
		if (targetPreparation == TargetPreparation.STAGED_REPLACE && (dataMode == DataMode.SCHEMA_ONLY || !verify))
			throw new IllegalArgumentException("STAGED_REPLACE requires a data-copy job and verify: true.");
		if (dataMode == DataMode.SCHEMA_ONLY && targetPreparation != null)
			throw new IllegalArgumentException("targetPreparation requires a data-copy job.");
		if (dataMode == DataMode.SCHEMA_ONLY && (schemaMode == SchemaMode.REQUIRE_EXISTING || verify || files != null))
			throw new IllegalArgumentException(
					"SCHEMA_ONLY requires CREATE_MISSING, CREATE_MISSING_WITH_IDENTITY or APPLY_DIFFERENCES, verify: false and no files settings.");
		if (schemaMode == SchemaMode.APPLY_DIFFERENCES && dataMode != DataMode.SCHEMA_ONLY)
			throw new IllegalArgumentException("APPLY_DIFFERENCES is available only for SCHEMA_ONLY jobs.");
		if (allowDestructiveSchemaChanges
				&& (dataMode != DataMode.SCHEMA_ONLY || schemaMode != SchemaMode.APPLY_DIFFERENCES))
			throw new IllegalArgumentException(
					"allowDestructiveSchemaChanges requires SCHEMA_ONLY and APPLY_DIFFERENCES.");
		if (dataMode == DataMode.FILE && files == null)
			throw new IllegalArgumentException("FILE dataMode requires files settings.");
		if (dataMode == DataMode.JDBC_DIRECT && files != null)
			throw new IllegalArgumentException(
					"files settings require FILE dataMode; they cannot be ignored in JDBC_DIRECT mode.");
		if (incremental != null && !incremental.isEmpty()) {
			if (targetPreparation != TargetPreparation.INCREMENTAL)
				throw new IllegalArgumentException("incremental settings require targetPreparation: INCREMENTAL.");
			for (var entry : incremental.entrySet()) {
				if (!tables.contains(entry.getKey()))
					throw new IllegalArgumentException(
							"incremental names a table that is not selected: " + entry.getKey());
				if (entry.getValue() == null)
					throw new IllegalArgumentException("incremental table needs a cursor: " + entry.getKey());
			}
			incremental = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(incremental));
		}
		if (targetPreparation == TargetPreparation.INCREMENTAL
				&& (dataMode != DataMode.JDBC_DIRECT || !Boolean.TRUE.equals(verify)
						|| insertMethod != null && insertMethod != com.sqlapp.jdbc.bulk.BulkInsertMethod.AUTO))
			throw new IllegalArgumentException("targetPreparation: INCREMENTAL requires a verified JDBC_DIRECT job"
					+ " without an explicit insertMethod.");
		if (Boolean.FALSE.equals(createForeignKeys) && (dataMode != DataMode.JDBC_DIRECT
				|| schemaMode == SchemaMode.REQUIRE_EXISTING || schemaMode == SchemaMode.APPLY_DIFFERENCES))
			throw new IllegalArgumentException(
					"createForeignKeys: false requires a JDBC_DIRECT job that creates missing tables.");
	}

	private static String connectionName(String value, String field) {
		if (value == null || !value.matches("[A-Za-z][A-Za-z0-9_.-]{0,127}"))
			throw new IllegalArgumentException(
					field + " must name a runtime connection, not a JDBC URL or credentials.");
		return value;
	}
}
