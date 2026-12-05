/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-command.
 *
 * sqlapp-command is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-command is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-command.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.command.generator;

import java.io.File;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;

import com.sqlapp.data.db.command.AbstractTableCommand;
import com.sqlapp.data.db.command.OutputFormatType;
import com.sqlapp.data.db.command.generator.config.FileGeneratorConfig;
import com.sqlapp.data.db.command.generator.config.QueryGeneratorConfig;
import com.sqlapp.data.db.command.generator.config.TableGeneratorConfig;
import com.sqlapp.data.db.command.generator.factory.TableGeneratorConfigFactory;
import com.sqlapp.data.db.command.generator.util.CachedMvelEvaluatorUtils;
import com.sqlapp.data.db.command.generator.util.GeneratorMvelUtils;
import com.sqlapp.data.db.command.properties.DirectoryProperty;
import com.sqlapp.data.db.command.properties.DmlBatchSizeProperty;
import com.sqlapp.data.db.command.properties.FetchSizeProperty;
import com.sqlapp.data.db.command.properties.FileFilterProperty;
import com.sqlapp.data.db.command.properties.FilesProperty;
import com.sqlapp.data.db.command.properties.ForeignKeyDefinitionDirectoryProperty;
import com.sqlapp.data.db.command.properties.GeneratorConfigFactoryProperty;
import com.sqlapp.data.db.command.properties.BatchesPerCommitProperty;
import com.sqlapp.data.db.command.properties.UseSchemaNameDirectoryProperty;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.util.SqlSplitter;
import com.sqlapp.data.db.dialect.util.SqlSplitter.SplitResult;
import com.sqlapp.data.db.metadata.SchemaReader;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.SchemaUtils;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.Table.TableOrder;
import com.sqlapp.data.schemas.VirtualForeignKeyLoader;
import com.sqlapp.iterable.CombinedIterable;
import com.sqlapp.iterable.IndexedConvertIterable;
import com.sqlapp.jdbc.bulk.BulkInsertExecutor;
import com.sqlapp.jdbc.bulk.BulkInsertMethod;
import com.sqlapp.jdbc.bulk.BulkInsertResolver;
import com.sqlapp.jdbc.bulk.BulkOption;
import com.sqlapp.jdbc.bulk.JdbcBatchBulkInsertExecutor;
import com.sqlapp.jdbc.function.SQLConsumer;
import com.sqlapp.jdbc.function.SQLRunnable;
import com.sqlapp.jdbc.sql.CommitCountHolder;
import com.sqlapp.jdbc.sql.GeneratedKeyInfo;
import com.sqlapp.jdbc.sql.JdbcBatchIterateHander;
import com.sqlapp.jdbc.sql.JdbcHandler;
import com.sqlapp.jdbc.sql.JdbcHandlerUtils;
import com.sqlapp.jdbc.sql.ResultSetConcurrency;
import com.sqlapp.jdbc.sql.ResultSetHoldability;
import com.sqlapp.jdbc.sql.ResultSetType;
import com.sqlapp.jdbc.sql.SqlConverter;
import com.sqlapp.jdbc.sql.SqlParameterCollection;
import com.sqlapp.jdbc.sql.node.SqlNode;
import com.sqlapp.util.CommonUtils;
import com.sqlapp.util.eval.mvel.CachedMvelEvaluator;
import com.sqlapp.util.eval.mvel.MvelUtils;

import lombok.Getter;
import lombok.Setter;

/**
 * Generate Data and Insert Command
 */
@Getter
@Setter
public class GenerateDataInsertCommand extends AbstractTableCommand implements FilesProperty, DirectoryProperty,
		BatchesPerCommitProperty, FileFilterProperty, UseSchemaNameDirectoryProperty, GeneratorConfigFactoryProperty,
		ForeignKeyDefinitionDirectoryProperty, FetchSizeProperty, DmlBatchSizeProperty {
	/** input files */
	private List<File> files;
	/** input file directory */
	private File directory;
	/** useSchemaNameDirectory */
	private boolean useSchemaNameDirectory = false;
	/** fetchSize */
	private int fetchSize = 10000;
	/** file filter */
	private Predicate<File> fileFilter = f -> true;
	/**
	 * Number of JDBC batch executions (or single INSERTs when dmlBatchSize is 1)
	 * between commits within a table. Each table is committed when it completes.
	 */
	private long batchesPerCommit = Long.MAX_VALUE;
	/** 式評価 */
	private CachedMvelEvaluator evaluator = CachedMvelEvaluatorUtils.getCachedMvelEvaluator();
	/** TableDataGeneratorConfigFactory */
	private TableGeneratorConfigFactory generatorConfigFactory = new TableGeneratorConfigFactory();
	/** Virtual foreign Key definitions */
	private File foreignKeyDefinitionDirectory = null;
	private RowMonitor rowMonitor = new RowMonitor();
	/**
	 * How rows are written: JDBC_BATCH (default) uses JDBC batches with insertSql;
	 * AUTO uses the database's bulk insert (such as PostgreSQL COPY or MySQL LOAD
	 * DATA) when it can write the same rows and falls back to JDBC batches
	 * otherwise; NATIVE requires the bulk insert. A bulk insert writes a table in
	 * one pass, so batchesPerCommit does not apply to it.
	 */
	private BulkInsertMethod insertMethod = BulkInsertMethod.JDBC_BATCH;

	public void setInsertMethod(BulkInsertMethod insertMethod) {
		this.insertMethod = insertMethod == null ? BulkInsertMethod.JDBC_BATCH : insertMethod;
	}

	public void setInsertMethod(String insertMethod) {
		if (CommonUtils.isBlank(insertMethod)) {
			setInsertMethod((BulkInsertMethod) null);
			return;
		}
		try {
			setInsertMethod(BulkInsertMethod.valueOf(insertMethod.trim().toUpperCase(java.util.Locale.ROOT)));
		} catch (IllegalArgumentException e) {
			throw new IllegalArgumentException(
					"Unknown insertMethod: " + insertMethod + ". Expected JDBC_BATCH, AUTO or NATIVE", e);
		}
	}

	/** Count source rows before inserting to report exact percentage progress. */
	private boolean countRowsBeforeInsert = true;
	/** Generate sample rows without executing INSERT or lifecycle SQL hooks. */
	private boolean preview = false;
	/** Maximum sample rows per table generator configuration. */
	private int previewLimit = 10;
	@Getter(lombok.AccessLevel.NONE)
	@Setter(lombok.AccessLevel.NONE)
	private final List<GeneratorPreviewRow> previewRows = CommonUtils.list();
	@Getter(lombok.AccessLevel.NONE)
	@Setter(lombok.AccessLevel.NONE)
	private final List<GeneratorPreviewDiagnostic> previewDiagnostics = CommonUtils.list();

	public List<GeneratorPreviewDiagnostic> getPreviewDiagnostics() {
		return List.copyOf(previewDiagnostics);
	}

	public List<GeneratorPreviewRow> getPreviewRows() {
		return List.copyOf(previewRows);
	}

	private Long randomSeed;
	private LocalDateTime baseTime;

	private Map<String, List<TableGeneratorConfig>> tableConfigs;

	public GenerateDataInsertCommand() {
		this.setDmlBatchSize(500);
	}

	private VirtualForeignKeyLoader createVirtualForeignKeyLoader() {
		VirtualForeignKeyLoader loader = new VirtualForeignKeyLoader();
		return loader;
	}

	@Override
	protected void doRun() {
		// Functions such as fileIterator(path, filterExpression) evaluate their
		// expressions with the thread's evaluator; use this command's evaluator.
		final CachedMvelEvaluator previousEvaluator = CachedMvelEvaluatorUtils.getCachedMvelEvaluator();
		if (this.evaluator != null) {
			CachedMvelEvaluatorUtils.setCachedMvelEvaluator(this.evaluator);
		}
		try {
			doRunInternal();
		} finally {
			CachedMvelEvaluatorUtils.setCachedMvelEvaluator(previousEvaluator);
		}
	}

	private void doRunInternal() {
		previewRows.clear();
		previewDiagnostics.clear();
		validatePreviewOptions();
		if (this.evaluator == null) {
			this.evaluator = CachedMvelEvaluatorUtils.getCachedMvelEvaluator();
		} else {
			this.evaluator.addAllStaticMethodsImport(GeneratorMvelUtils.class);
		}
		final Map<String, List<TableGeneratorConfig>> tableConfigs;
		if (this.tableConfigs != null) {
			tableConfigs = this.tableConfigs;
		} else {
			try {
				tableConfigs = readConfig();
			} catch (EncryptedDocumentException | InvalidFormatException | IOException e) {
				throw new RuntimeException(e);
			}
			if (tableConfigs.isEmpty()) {
				if (directory != null) {
					info("File not found. configDirectory=" + directory.getAbsolutePath());
				}
				return;
			}
		}
		executeGenerator(connection -> {
			final Dialect dialect = this.getDialect(connection);
			final SchemaReader schemaReader = getSchemaReader(connection, dialect);
			final Map<String, Schema> schemaMap = this.getSchemas(connection, dialect, schemaReader, s -> true);
			final Catalog catalog = new Catalog();
			catalog.setDialect(dialect);
			final List<Table> tables = CommonUtils.list();
			schemaMap.forEach((k, v) -> {
				catalog.getSchemas().add(v);
				v.getTables().forEach(t -> {
					tables.add(t);
				});
			});
			VirtualForeignKeyLoader loader = createVirtualForeignKeyLoader();
			loader.load(catalog, getForeignKeyDefinitionDirectory());
			final List<Table> sorted = SchemaUtils.getNewSortedTableList(tables, TableOrder.CREATE);
			if (tables.isEmpty()) {
				throw new TableNotFoundException("includeSchemas=" + Arrays.toString(this.getIncludeSchemas())
						+ ", excludeSchemas=" + Arrays.toString(this.getExcludeSchemas()) + ", includeTables="
						+ Arrays.toString(this.getIncludeTables()) + ", excludeTables="
						+ Arrays.toString(this.getExcludeTables()));
			}
			final Map<Table, List<TableGeneratorConfig>> resolved = resolveTableConfigs(sorted, tableConfigs);
			// Resolve and validate every selected configuration before executing generation
			// SQL.
			for (Table table : sorted) {
				if (resolved.containsKey(table)) {
					warn(TableGeneratorConfigFactory.getForeignKeyWarning(table));
				}
				for (TableGeneratorConfig config : resolved.getOrDefault(table, Collections.emptyList())) {
					config.setEvaluator(evaluator);
					config.check();
					config.validateExpressions();
					final List<String> unconfigured = config.getUnconfiguredRequiredColumns(table);
					if (!unconfigured.isEmpty()) {
						warn("Generator table=" + table.getSchemaName() + "." + table.getName() + ", file="
								+ config.getFile() + ": NOT NULL columns " + unconfigured
								+ " have no default and no generator setting. INSERT fails unless columnMappingExpression or insertSql supplies them.");
					}
					config.initializeTableColumnData(table);
				}
			}
			if (!preview) {
				connection.setAutoCommit(false);
			}
			for (final Table table : sorted) {
				for (TableGeneratorConfig config : resolved.getOrDefault(table, Collections.emptyList())) {
					info("");
					applyFromFileByRow(connection, dialect, table, config);
				}
			}
		});
	}

	private void validatePreviewOptions() {
		if (preview && previewLimit <= 0) {
			throw new IllegalArgumentException("previewLimit must be greater than zero");
		}
	}

	private void executeGenerator(com.sqlapp.jdbc.function.ExceptionConsumer<Connection> action) {
		if (preview) {
			executeNoTranAndClose(getDataSource(), action);
		} else {
			execute(getDataSource(), action);
		}
	}

	/**
	 * Resolve against selected Schema tables without mutating caller-owned
	 * configurations.
	 */
	Map<Table, List<TableGeneratorConfig>> resolveTableConfigs(List<Table> tables,
			Map<String, List<TableGeneratorConfig>> configs) {
		final Map<Table, List<TableGeneratorConfig>> resolved = new java.util.IdentityHashMap<>();
		for (List<TableGeneratorConfig> list : configs.values()) {
			for (TableGeneratorConfig config : list) {
				if (CommonUtils.isBlank(config.getName())) {
					throw new TableNotFoundException("Generator table name is required. file=" + config.getFile());
				}
				String schemaName = config.getSchemaName();
				if (isUseSchemaNameDirectory()) {
					File parent = config.getFile() == null ? null : config.getParentDirectory();
					if (parent != null) {
						if (!CommonUtils.isBlank(schemaName)
								&& !CommonUtils.eqIgnoreCase(schemaName, parent.getName())) {
							throw new IllegalArgumentException(
									"Generator schemaName=" + schemaName + " conflicts with schema directory="
											+ parent.getName() + ". file=" + config.getFile());
						}
						if (CommonUtils.isBlank(schemaName)) {
							schemaName = parent.getName();
						}
					} else if (CommonUtils.isBlank(schemaName)) {
						throw new IllegalArgumentException(
								"Generator requires schemaName or a file in a schema directory. table="
										+ config.getName());
					}
				}
				final String schema = schemaName;
				List<Table> candidates = tables.stream()
						.filter(t -> CommonUtils.eqIgnoreCase(t.getName(), config.getName()))
						.filter(t -> CommonUtils.isBlank(schema) || CommonUtils.eqIgnoreCase(t.getSchemaName(), schema))
						.collect(Collectors.toList());
				// Preserve literal identifier case where the metadata supplies an exact match.
				List<Table> exact = candidates.stream().filter(t -> CommonUtils.eq(t.getName(), config.getName()))
						.filter(t -> CommonUtils.isBlank(schema) || CommonUtils.eq(t.getSchemaName(), schema))
						.collect(Collectors.toList());
				if (!exact.isEmpty()) {
					candidates = exact;
				}
				if (candidates.isEmpty()) {
					Table target = new Table(config.getName());
					target.setSchemaName(schema);
					if (!getMetadataReaderFilter().test(target, null) || (!CommonUtils.isBlank(schema)
							&& !getMetadataReaderFilter().test(new Schema(schema), null))) {
						continue;
					}
					throw new TableNotFoundException("Generator target not found among selected tables. schemaName="
							+ schema + ", tableName=" + config.getName() + ", file=" + config.getFile()
							+ ". Check schemaName and table/schema selection filters.");
				}
				if (candidates.size() > 1) {
					String identities = candidates.stream().map(t -> "[catalog=" + t.getCatalogName() + ", schema="
							+ t.getSchemaName() + ", table=" + t.getName() + "]").collect(Collectors.joining(", "));
					throw new MultiTableFoundException("Ambiguous generator target. tableName=" + config.getName()
							+ ", file=" + config.getFile() + ", candidates=" + identities
							+ ". Specify schemaName or use schema directories; restrict the catalog if necessary.");
				}
				resolved.computeIfAbsent(candidates.get(0), t -> CommonUtils.list()).add(config);
			}
		}
		return resolved;
	}

	protected void applyFromFileByRow(final Connection connection, final Dialect dialect, final Table table,
			final TableGeneratorConfig tableConfig) throws SQLException {
		validatePreviewOptions();
		tableConfig.setEvaluator(evaluator);
		if (randomSeed != null) {
			tableConfig.setRandomSeed(randomSeed);
		}
		if (baseTime != null) {
			tableConfig.setBaseTime(baseTime);
		}
		final long start = System.currentTimeMillis();
		final LocalDateTime startLocalTime = LocalDateTime.now();
		final int batchSize = this.getTableOptions().getDmlBatchSize().apply(table);
		final long rowAmplificationFactor = !preview && countRowsBeforeInsert ? tableConfig.iterateCount() : -1;
		info(LOG_SEPARATOR_START, table.getName(), preview ? " Preview start." : " Insert start.", " batchSize=[",
				batchSize, "]. start=[", startLocalTime, "].", LOG_SEPARATOR_END);
		if (!preview && !CommonUtils.isBlank(tableConfig.getStartCountSql())) {
			executeSql(connection, dialect, table, "Start Select count", tableConfig.getStartCountSql());
		}
		info(MESSAGE_SEPARATOR_START,
				"rowAmplificationFactor=[" + (rowAmplificationFactor < 0 ? "unknown" : rowAmplificationFactor) + "]",
				MESSAGE_SEPARATOR_END);
		tableConfig.initializeTableColumnData(table);
		Map<String, QueryGeneratorConfig> cacheMap = CommonUtils.map();
		tableConfig.loadData(connection, (index, config) -> {
			execute(config.getGenerationGroup() + " SQL", () -> {
				info(config.getSelectSql());
				String key = config.getConditionKey();
				final QueryGeneratorConfig cache = cacheMap.get(key);
				if (cache != null) {
					config.copyData(cache);
					info(config.getValues().size() + " rows cache used.");
				} else {
					config.loadData(connection, fetchSize);
					cacheMap.put(key, config);
					info(config.getValues().size() + " rows selected.");
				}
			});
		});
		Map<String, FileGeneratorConfig> fileCacheMap = CommonUtils.map();
		tableConfig.loadFileData((index, config) -> {
			execute(config.getLookupGroup() + " File", () -> {
				info(config.getDataSourceExpression());
				String key = config.getConditionKey();
				FileGeneratorConfig cache = fileCacheMap.get(key);
				if (cache != null) {
					config.copyData(cache);
					info(config.getValues().size() + " rows cache used.");
				} else {
					config.loadData();
					fileCacheMap.put(key, config);
					info(config.getValues().size() + " rows selected.");
				}
			});
		});
		tableConfig.setEvaluator(evaluator);
		tableConfig.validateLoadedData();
		// Seeded expression functions (nextInt, nextAlphaNumeric, nextUUID and so on)
		// make generated values reproducible. Counting and lookups above do not
		// consume this random source, so the values do not depend on them.
		final Long seed = tableConfig.getRandomSeed();
		final java.util.Random previousRandom = seed == null ? null
				: MvelUtils.setRandom(tableConfig.createSelectionRandom("expressions"));
		try {
			generateAndInsert(connection, dialect, table, tableConfig, start, startLocalTime, rowAmplificationFactor);
		} finally {
			if (seed != null) {
				MvelUtils.setRandom(previousRandom);
			}
		}
	}

	private void generateAndInsert(final Connection connection, final Dialect dialect, final Table table,
			final TableGeneratorConfig tableConfig, final long start, final LocalDateTime startLocalTime,
			final long rowAmplificationFactor) throws SQLException {
		tableConfig.calculateInitialObjectValues();
		if (preview) {
			preview(connection, dialect, table, tableConfig);
			return;
		}
		final SqlConverter sqlConverter = getSqlConverter();
		final List<SqlNode> insertSqlNodes;
		final String insertSql;
		if (CommonUtils.isBlank(tableConfig.getInsertSql())) {
			insertSql = this.getGeneratorConfigFactory().createInsertSql(table, dialect, this.getTableOptions(),
					SqlType.INSERT, true);
			insertSqlNodes = createSqlNode(dialect, sqlConverter, insertSql);
		} else {
			insertSql = tableConfig.getInsertSql().trim();
			insertSqlNodes = createSqlNode(dialect, sqlConverter, insertSql);
		}
		final ParametersContext contextForStartValue = new ParametersContext();
		final SqlNode startValueSqlNode = sqlConverter.parseSql(dialect, contextForStartValue,
				tableConfig.getStartValueSql());
		final Table startTable = new Table();
		long[] startValueCounter = new long[1];
		final SqlParameterCollection sqlParameterCollection = startValueSqlNode.eval(contextForStartValue);
		sqlParameterCollection.setFetchSize(fetchSize);
		sqlParameterCollection.setResultSetType(ResultSetType.TYPE_FORWARD_ONLY);
		sqlParameterCollection.setResultSetConcurrency(ResultSetConcurrency.CONCUR_READ_ONLY);
		sqlParameterCollection.setResultSetHoldability(ResultSetHoldability.HOLD_CURSORS_OVER_COMMIT);
		if (countRowsBeforeInsert) {
			execute(table.getName() + " Start Value SQL", () -> {
				info(tableConfig.getStartValueSql());
				startValueCounter[0] = countStartRows(connection, dialect, sqlConverter, tableConfig.getStartValueSql(),
						sqlParameterCollection);
			});
		}
		final long total = countRowsBeforeInsert ? Math.multiplyExact(rowAmplificationFactor, startValueCounter[0])
				: -1;
		if (!CommonUtils.isBlank(tableConfig.getInitializeSql())) {
			executeSql(connection, dialect, table, "Initialize SQL", tableConfig.getInitializeSql());
		}
		final long[] processedRows = new long[1];
		insertedRowCounter = new InsertedRowCounter(insertSqlNodes.size() == 1);
		final BulkInsertExecutor bulkInsertExecutor = resolveBulkInsertExecutor(dialect, table, tableConfig,
				insertSqlNodes);
		execute(table.getName() + " Insert SQL", () -> {
			try {
				info(insertSql);
				if (rowAmplificationFactor == 0) {
					return;
				}
				if (bulkInsertExecutor != null) {
					processedRows[0] = bulkInsertAll(connection, dialect, sqlParameterCollection, startTable, table,
							insertSqlNodes, total, tableConfig, bulkInsertExecutor);
				} else if (rowAmplificationFactor != 1) {
					processedRows[0] = insertAll(connection, dialect, sqlParameterCollection, startTable, table,
							rowAmplificationFactor, insertSqlNodes, total, tableConfig);
				} else {
					processedRows[0] = copyInsertAll(connection, dialect, sqlParameterCollection, startTable, table,
							rowAmplificationFactor, insertSqlNodes, total, tableConfig);
				}
			} catch (SQLException e) {
				throw e;
			} finally {
				table.setRowIteratorHandler(null);
			}
		});
		if (!CommonUtils.isBlank(tableConfig.getFinalizeSql())) {
			executeSql(connection, dialect, table, "Finalize SQL", tableConfig.getFinalizeSql());
			commit(connection);
		}
		if (!CommonUtils.isBlank(tableConfig.getFinishCountSql())) {
			executeSql(connection, dialect, table, "Select count", tableConfig.getFinishCountSql());
		}
		final long end = System.currentTimeMillis();
		final LocalDateTime endLocalTime = LocalDateTime.now();
		reportInsertedRows(table, processedRows[0], insertedRowCounter);
		info(LOG_SEPARATOR_START, table.getName(), " Insert completed. numberOfRows=[", processedRows[0], "]. start=[",
				startLocalTime, "]. end=[", endLocalTime, "]. [", (end - start), " ms]. rowsPerSecond=[",
				String.format(java.util.Locale.ROOT, "%.1f", processedRows[0] * 1000.0 / Math.max(1, end - start)),
				"].", LOG_SEPARATOR_END);
	}

	/**
	 * Counts the rows of startValueSql. {@code SELECT COUNT(*)} over the query
	 * avoids transferring the rows; when the database rejects it (for example ORDER
	 * BY in a derived table), the work is rolled back to a savepoint and the rows
	 * are counted by reading them.
	 */
	private long countStartRows(final Connection connection, final Dialect dialect, final SqlConverter sqlConverter,
			final String startValueSql, final SqlParameterCollection sqlParameterCollection) throws SQLException {
		final Long counted = countStartRowsBySql(connection, dialect, sqlConverter, startValueSql);
		if (counted != null) {
			return counted;
		}
		long count = 0;
		try (final PreparedStatement statement = JdbcHandlerUtils.getStatement(connection, sqlParameterCollection)) {
			dialect.setFetchSizeForStream(statement, fetchSize);
			try (final ResultSet resultSet = statement.executeQuery()) {
				while (resultSet.next()) {
					count++;
				}
			}
		}
		return count;
	}

	private Long countStartRowsBySql(final Connection connection, final Dialect dialect,
			final SqlConverter sqlConverter, final String startValueSql) throws SQLException {
		String sql = startValueSql.trim();
		while (sql.endsWith(";")) {
			sql = sql.substring(0, sql.length() - 1).trim();
		}
		// The line break keeps a trailing line comment from hiding the parenthesis.
		final String countSql = "SELECT COUNT(*) FROM (" + sql + "\n) sqlapp_start_rows";
		java.sql.Savepoint savepoint = null;
		if (!connection.getAutoCommit()) {
			try {
				savepoint = connection.setSavepoint();
			} catch (SQLException e) {
				// Without a savepoint a failed statement could abort the transaction.
				debug("Savepoints are not available; counting startValueSql rows by reading them. " + e.getMessage());
				return null;
			}
		}
		try {
			final ParametersContext context = new ParametersContext();
			final SqlParameterCollection parameters = sqlConverter.parseSql(dialect, context, countSql).eval(context);
			final long count;
			try (final PreparedStatement statement = JdbcHandlerUtils.getStatement(connection, parameters);
					final ResultSet resultSet = statement.executeQuery()) {
				if (!resultSet.next()) {
					return null;
				}
				count = resultSet.getLong(1);
			}
			if (savepoint != null) {
				releaseSavepointQuietly(connection, savepoint);
			}
			return count;
		} catch (SQLException | RuntimeException e) {
			if (savepoint != null) {
				connection.rollback(savepoint);
				releaseSavepointQuietly(connection, savepoint);
			}
			debug("COUNT(*) over startValueSql failed; counting rows by reading them. " + e.getMessage());
			return null;
		}
	}

	private static void releaseSavepointQuietly(final Connection connection, final java.sql.Savepoint savepoint) {
		try {
			connection.releaseSavepoint(savepoint);
		} catch (SQLException e) {
			// Some drivers release savepoints implicitly or do not support releasing.
		}
	}

	private long insertAll(Connection connection, final Dialect dialect,
			final SqlParameterCollection sqlParameterCollection, final Table startTable, final Table table,
			final long rowAmplificationFactor, final List<SqlNode> insertSqlNodes, final long totalRows,
			final TableGeneratorConfig tableConfig) throws SQLException {
		int batchSize = this.getTableOptions().getDmlBatchSize().apply(table);
		info("rowAmplificationFactor=" + (rowAmplificationFactor < 0 ? "unknown" : rowAmplificationFactor)
				+ ", batchSize=" + batchSize);
		final long[] generatedCount = new long[1];
		try (final PreparedStatement statement = JdbcHandlerUtils.getStatement(connection, sqlParameterCollection)) {
			dialect.setFetchSizeForStream(statement, fetchSize);
			final long[] readRowCount = new long[1];
			final long[] updatedRowCount = new long[1];
			List<Map<String, Object>> resultSetValueMapList = CommonUtils.list();
			// One counter for the whole table so that batchesPerCommit counts JDBC batches
			// across start-row chunks, as in copyInsertAll.
			final CommitCountHolder commitCountHandler = new CommitCountHolder(this.getBatchesPerCommit(),
					conn -> commit(conn));
			try (final JdbcBatchIterateHander handler = createJdbcBatchIterateHander(connection, dialect, table,
					insertSqlNodes, totalRows, generatedCount, updatedRowCount, 1, o -> {
						@SuppressWarnings("unchecked")
						final Map<String, Object> vals = (Map<String, Object>) o;
						final ParametersContext context = new ParametersContext(table, vals);
						context.putAll(this.getContext());
						generatedCount[0]++;
						return context;
					}, conn -> {
						commitCountHandler.commit(conn);
					});) {
				try (final ResultSet resultSet = statement.executeQuery()) {
					startTable.readMetaData(resultSet);
					while (resultSet.next()) {
						final Map<String, Object> resultSetValueMap = CommonUtils.upperMap();
						for (int j = 0; j < startTable.getColumns().size(); j++) {
							final Object obj = resultSet.getObject(j + 1);
							final Column column = startTable.getColumns().get(j);
							resultSetValueMap.put(column.getName(), obj);
						}
						resultSetValueMapList.add(resultSetValueMap);
						if (resultSetValueMapList.size() >= batchSize) {
							List<Iterable<Map<String, Object>>> iterableList = CommonUtils.list();
							for (int j = 0; j < resultSetValueMapList.size(); j++) {
								final Map<String, Object> currentResultSetValueMap = resultSetValueMapList.get(j);
								final long startRowIndex = readRowCount[0] - resultSetValueMapList.size() + 1 + j;
								final IndexedConvertIterable<Map<String, Object>, Map<String, Object>> countConvertIterable = new IndexedConvertIterable<>(
										() -> {
											tableConfig.setSqlStartValue(currentResultSetValueMap);
											final Iterable<Map<String, Object>> dataSourceIterable = tableConfig
													.getDataSource();
											return dataSourceIterable;
										}, (i, map) -> {
											try {
												final GeneratedRow row = generateRow(tableConfig, map, startRowIndex,
														generatedCount[0]);
												final Map<String, Object> covertedColumnMapping = row.mapping();
												final Map<String, Object> generatedValue = row.values();
												getRowMonitor().handle(tableConfig, currentResultSetValueMap,
														readRowCount[0], i, generatedCount[0], updatedRowCount[0],
														covertedColumnMapping, generatedValue, startTable, table,
														insertSqlNodes);
												if (covertedColumnMapping != null) {
													generatedValue.putAll(covertedColumnMapping);
												}
												return generatedValue;
											} catch (RuntimeException e) {
												throw rowFailure(table, startRowIndex, i, generatedCount[0], e);
											}
										});
								iterableList.add(countConvertIterable);
							}
							final CombinedIterable<Map<String, Object>> combinedIterable = new CombinedIterable<Map<String, Object>>(
									iterableList);
							handler.execute(connection, combinedIterable);
							resultSetValueMapList.clear();
						}
						readRowCount[0]++;
					}
				}
				if (!CommonUtils.isEmpty(resultSetValueMapList)) {
					List<Iterable<Map<String, Object>>> iterableList = CommonUtils.list();
					for (int j = 0; j < resultSetValueMapList.size(); j++) {
						final Map<String, Object> currentResultSetValueMap = resultSetValueMapList.get(j);
						final long startRowIndex = readRowCount[0] - resultSetValueMapList.size() + j;
						final IndexedConvertIterable<Map<String, Object>, Map<String, Object>> countConvertIterable = new IndexedConvertIterable<>(
								() -> {
									tableConfig.setSqlStartValue(currentResultSetValueMap);
									final Iterable<Map<String, Object>> dataSourceIterable = tableConfig
											.getDataSource();
									return dataSourceIterable;
								}, (i, map) -> {
									try {
										final GeneratedRow row = generateRow(tableConfig, map, startRowIndex,
												generatedCount[0]);
										final Map<String, Object> covertedColumnMapping = row.mapping();
										final Map<String, Object> generatedValue = row.values();
										getRowMonitor().handle(tableConfig, currentResultSetValueMap, readRowCount[0],
												i, generatedCount[0], updatedRowCount[0], covertedColumnMapping,
												generatedValue, startTable, table, insertSqlNodes);
										if (covertedColumnMapping != null) {
											generatedValue.putAll(covertedColumnMapping);
										}
										return generatedValue;
									} catch (RuntimeException e) {
										throw rowFailure(table, startRowIndex, i, generatedCount[0], e);
									}
								});
						iterableList.add(countConvertIterable);
					}
					final CombinedIterable<Map<String, Object>> combinedIterable = new CombinedIterable<Map<String, Object>>(
							iterableList);
					handler.execute(connection, combinedIterable);
					resultSetValueMapList.clear();
				}
				commitCountHandler.finalCommit(connection);
			}
		} catch (SQLException e) {
			throw sqlFailure(table, generatedCount[0], e);
		}
		return generatedCount[0];
	}

	private long copyInsertAll(Connection connection, final Dialect dialect,
			final SqlParameterCollection sqlParameterCollection, final Table startTable, final Table table,
			final long rowAmplificationFactor, final List<SqlNode> insertSqlNodes, final long totalRows,
			final TableGeneratorConfig tableConfig) throws SQLException {
		final int batchSize = this.getTableOptions().getDmlBatchSize().apply(table);
		info("rowAmplificationFactor=" + (rowAmplificationFactor < 0 ? "unknown" : rowAmplificationFactor)
				+ ", batchSize=" + batchSize);
		final long[] generatedCount = new long[1];
		try (final PreparedStatement statement = JdbcHandlerUtils.getStatement(connection, sqlParameterCollection)) {
			dialect.setFetchSizeForStream(statement, fetchSize);
			long[] readRowCount = new long[1];
			final long[] updatedRowCount = new long[1];
			final List<Map<String, Object>> valueList = CommonUtils.list();
			final long batchesPerCommit = this.getBatchesPerCommit();
			final CommitCountHolder commitCountHandler = new CommitCountHolder(batchesPerCommit, conn -> commit(conn));
			try (final ResultSet resultSet = statement.executeQuery();
					final JdbcBatchIterateHander handler = createJdbcBatchIterateHander(connection, dialect, table,
							insertSqlNodes, totalRows, generatedCount, updatedRowCount, Long.MAX_VALUE, o -> {
								@SuppressWarnings("unchecked")
								final Map<String, Object> vals = (Map<String, Object>) o;
								final ParametersContext context = new ParametersContext(table, vals);
								context.putAll(this.getContext());
								generatedCount[0]++;
								return context;
							}, conn -> {
							});) {
				startTable.readMetaData(resultSet);
				while (resultSet.next()) {
					final Map<String, Object> resultSetValueMap = CommonUtils.upperMap();
					for (int j = 0; j < startTable.getColumns().size(); j++) {
						final Object obj = resultSet.getObject(j + 1);
						final Column column = startTable.getColumns().get(j);
						resultSetValueMap.put(column.getName(), obj);
					}
					final Map<String, Object> generatedValue;
					java.util.Iterator<Map<String, Object>> iterator = null;
					Throwable failure = null;
					try {
						tableConfig.setSqlStartValue(resultSetValueMap);
						iterator = tableConfig.getDataSource().iterator();
						final Map<String, Object> map = CommonUtils.first(iterator);
						final GeneratedRow row = generateRow(tableConfig, map, readRowCount[0], readRowCount[0]);
						final Map<String, Object> covertedColumnMapping = row.mapping();
						generatedValue = row.values();
						getRowMonitor().handle(tableConfig, resultSetValueMap, readRowCount[0], 0, 0,
								updatedRowCount[0], covertedColumnMapping, generatedValue, startTable, table,
								insertSqlNodes);
						if (covertedColumnMapping != null) {
							generatedValue.putAll(covertedColumnMapping);
						}
					} catch (RuntimeException e) {
						failure = e;
						throw rowFailure(table, readRowCount[0], 0, generatedCount[0], e);
					} catch (Error e) {
						failure = e;
						throw e;
					} finally {
						com.sqlapp.util.iterator.IteratorCloseUtils.close(failure, iterator);
					}
					valueList.add(generatedValue);
					if (valueList.size() >= batchSize) {
						handler.execute(connection, valueList);
						valueList.clear();
						commitCountHandler.commit(connection);
					}
					readRowCount[0]++;
				}
				if (!CommonUtils.isEmpty(valueList)) {
					handler.execute(connection, valueList);
					commitCountHandler.commit(connection);
					valueList.clear();
				}
				commitCountHandler.finalCommit(connection);
			}
		} catch (SQLException e) {
			throw sqlFailure(table, generatedCount[0], e);
		}
		return generatedCount[0];
	}

	private record GeneratedRow(Map<String, Object> mapping, Map<String, Object> values) {
	}

	private GeneratedRow generateRow(TableGeneratorConfig config, Map<String, Object> input, long rowNumber,
			long generationIndex) {
		final Map<String, Object> mapping = config.convertColumnMapping(input);
		return new GeneratedRow(mapping, config.generateValue(rowNumber, generationIndex));
	}

	private void preview(Connection connection, Dialect dialect, Table table, TableGeneratorConfig config)
			throws SQLException {
		final ParametersContext context = new ParametersContext();
		final SqlNode node = getSqlConverter().parseSql(dialect, context, config.getStartValueSql());
		final SqlParameterCollection parameters = node.eval(context);
		parameters.setFetchSize(fetchSize);
		parameters.setResultSetType(ResultSetType.TYPE_FORWARD_ONLY);
		parameters.setResultSetConcurrency(ResultSetConcurrency.CONCUR_READ_ONLY);
		long generated = 0;
		long startIndex = 0;
		try (final PreparedStatement statement = JdbcHandlerUtils.getStatement(connection, parameters)) {
			dialect.setFetchSizeForStream(statement, fetchSize);
			try (final ResultSet results = statement.executeQuery()) {
				final Table startTable = new Table();
				startTable.readMetaData(results);
				while (generated < previewLimit && results.next()) {
					final Map<String, Object> startValues = CommonUtils.upperMap();
					for (int j = 0; j < startTable.getColumns().size(); j++) {
						startValues.put(startTable.getColumns().get(j).getName(), results.getObject(j + 1));
					}
					config.setSqlStartValue(startValues);
					java.util.Iterator<Map<String, Object>> iterator = null;
					Throwable failure = null;
					long iterateIndex = 0;
					try {
						iterator = config.getDataSource().iterator();
						while (generated < previewLimit && iterator.hasNext()) {
							final GeneratedRow row = generateRow(config, iterator.next(), startIndex, generated);
							if (row.mapping() != null) {
								row.values().putAll(row.mapping());
							}
							final Map<String, Object> columnValues = CommonUtils.linkedMap();
							for (Column column : table.getColumns()) {
								if (row.values().containsKey(column.getName())) {
									columnValues.put(column.getName(), row.values().get(column.getName()));
								}
							}
							final GeneratorPreviewRow sample = new GeneratorPreviewRow(table.getCatalogName(),
									table.getSchemaName(), table.getName(), config.getFile(), startIndex, iterateIndex,
									columnValues);
							previewRows.add(sample);
							for (GeneratorPreviewDiagnostic diagnostic : GeneratorPreviewValidator.validate(table,
									sample)) {
								previewDiagnostics.add(diagnostic);
								info("Preview diagnostic table=", table.getSchemaName(), ".", table.getName(),
										", startRowIndex=", startIndex, ", iterateIndex=", iterateIndex, ", column=",
										diagnostic.columnName(), ", code=", diagnostic.code(), ", message=",
										diagnostic.message());
							}
							info("Preview table=", table.getSchemaName(), ".", table.getName(), ", startRowIndex=",
									startIndex, ", iterateIndex=", iterateIndex, ", values=", sample.values(),
									", types=", sample.valueTypes());
							generated++;
							iterateIndex++;
						}
					} catch (RuntimeException | Error e) {
						failure = e;
						if (e instanceof RuntimeException runtime) {
							throw rowFailure(table, startIndex, iterateIndex, generated, runtime);
						}
						throw e;
					} finally {
						com.sqlapp.util.iterator.IteratorCloseUtils.close(failure, iterator);
					}
					startIndex++;
				}
			}
		} catch (SQLException e) {
			throw new SQLException("Generator preview table=" + table.getSchemaName() + "." + table.getName()
					+ ", sampledRowCount=" + generated + ". " + e.getMessage(), e.getSQLState(), e.getErrorCode(), e);
		}
		info("Preview completed. table=", table.getSchemaName(), ".", table.getName(), ", sampledRowCount=", generated,
				", limit=", previewLimit);
	}

	/**
	 * Decides whether rows are written with a vendor bulk insert (COPY, LOAD DATA
	 * and so on) instead of JDBC batches. Returns null for the JDBC batch path.
	 */
	private BulkInsertExecutor resolveBulkInsertExecutor(final Dialect dialect, final Table table,
			final TableGeneratorConfig tableConfig, final List<SqlNode> insertSqlNodes) {
		final BulkInsertMethod method = getInsertMethod();
		if (method == BulkInsertMethod.JDBC_BATCH || preview) {
			return null;
		}
		final String reason = getBulkInsertIneligibility(dialect, table, tableConfig, insertSqlNodes);
		if (reason != null) {
			if (method == BulkInsertMethod.NATIVE) {
				throw new IllegalArgumentException("Generator table=" + table.getSchemaName() + "." + table.getName()
						+ ": insertMethod NATIVE is not available because " + reason + ".");
			}
			info("Generator table=", table.getSchemaName(), ".", table.getName(), ": using JDBC batches because ",
					reason, ".");
			return null;
		}
		final BulkInsertExecutor executor = createBulkInsertExecutor(dialect, method);
		if (method == BulkInsertMethod.AUTO) {
			if (executor instanceof JdbcBatchBulkInsertExecutor) {
				// No vendor bulk insert for this database: keep the regular path, which also
				// reports progress per batch and honors batchesPerCommit.
				return null;
			}
			if (!executor.supportsCallerTransactionAtomicity()) {
				info("Generator table=", table.getSchemaName(), ".", table.getName(),
						": using JDBC batches because the bulk insert does not join the command's transaction.");
				return null;
			}
		} else if (!executor.supportsCallerTransactionAtomicity()) {
			warn("Generator table=" + table.getSchemaName() + "." + table.getName()
					+ ": the NATIVE bulk insert does not join the command's transaction; rows may remain after a later failure.");
		}
		info("Generator table=", table.getSchemaName(), ".", table.getName(), ": insertMethod=", method, ", executor=",
				executor.getClass().getSimpleName());
		return executor;
	}

	/**
	 * @return why a vendor bulk insert cannot write the same rows as insertSql, or
	 *         null when it can
	 */
	private String getBulkInsertIneligibility(final Dialect dialect, final Table table,
			final TableGeneratorConfig tableConfig, final List<SqlNode> insertSqlNodes) {
		if (insertSqlNodes.size() != 1) {
			return "insertSql contains several statements";
		}
		if (table.getColumns().stream().anyMatch(Column::isIdentity)) {
			return "the table has an identity column";
		}
		if (getGeneratorConfigFactory().usesInsertSelectNotExists(table, SqlType.INSERT)) {
			return "the default INSERT skips rows that already exist (unique key), which a bulk insert cannot do";
		}
		if (!CommonUtils.isBlank(tableConfig.getInsertSql()) && !isDefaultInsertSql(dialect, table, tableConfig)) {
			return "insertSql is customized";
		}
		return null;
	}

	private boolean isDefaultInsertSql(final Dialect dialect, final Table table, final TableGeneratorConfig config) {
		final String actual = normalizeSql(config.getInsertSql());
		for (boolean withSchemaName : new boolean[] { false, true }) {
			final String expected = getGeneratorConfigFactory().createInsertSql(table, dialect, getTableOptions(),
					SqlType.INSERT, withSchemaName);
			if (actual.equals(normalizeSql(expected))) {
				return true;
			}
		}
		return false;
	}

	private static String normalizeSql(final String sql) {
		return sql == null ? "" : sql.trim().replaceAll("\\s+", " ");
	}

	/**
	 * Options that make the bulk insert behave like a regular INSERT. Executors
	 * reject options they do not support, so only the relevant ones are set:
	 * PostgreSQL COPY and MySQL LOAD DATA check constraints and fire triggers like
	 * INSERT and accept no extra options, while SQL Server bulk copy skips them and
	 * replaces NULL with column defaults unless told otherwise.
	 */
	protected BulkOption createBulkOption(final Dialect dialect, final BulkInsertExecutor executor, final Table table) {
		final BulkOption.BulkOptionBuilder builder = BulkOption.builder().insertMethod(getInsertMethod());
		final int batchSize = this.getTableOptions().getDmlBatchSize().apply(table);
		if (executor instanceof JdbcBatchBulkInsertExecutor) {
			return builder.batchSize(batchSize).build();
		}
		if ("Microsoft SQL Server".equals(dialect.getProductName())) {
			return builder.batchSize(batchSize).checkConstraints(true).fireTriggers(true).keepNulls(true).build();
		}
		return builder.build();
	}

	/**
	 * Creates the bulk insert executor. Tests may override this.
	 */
	protected BulkInsertExecutor createBulkInsertExecutor(final Dialect dialect, final BulkInsertMethod method) {
		return BulkInsertResolver.resolve(dialect, method);
	}

	private long bulkInsertAll(final Connection connection, final Dialect dialect,
			final SqlParameterCollection sqlParameterCollection, final Table startTable, final Table table,
			final List<SqlNode> insertSqlNodes, final long totalRows, final TableGeneratorConfig tableConfig,
			final BulkInsertExecutor executor) throws SQLException {
		final long[] generatedCount = new long[1];
		final BulkOption option = createBulkOption(dialect, executor, table);
		try (final PreparedStatement statement = JdbcHandlerUtils.getStatement(connection, sqlParameterCollection)) {
			if (allowsStatementsWhileStreaming(dialect)) {
				dialect.setFetchSizeForStream(statement, fetchSize);
			} else if (fetchSize > 0) {
				statement.setFetchSize(fetchSize);
			}
			try (final ResultSet resultSet = statement.executeQuery()) {
				startTable.readMetaData(resultSet);
				final GeneratedRowIterator rows = new GeneratedRowIterator(resultSet, startTable, table, tableConfig,
						insertSqlNodes, generatedCount, new GeneratorProgress(totalRows, System::nanoTime));
				table.setRowIteratorHandler(c -> rows);
				final long affected;
				try {
					affected = executor.execute(connection, table, option);
				} catch (GeneratorSqlException e) {
					throw e.getCause();
				}
				insertedRowCounter.setRows(affected);
			}
		} catch (SQLException e) {
			throw sqlFailure(table, generatedCount[0], e);
		}
		return generatedCount[0];
	}

	/**
	 * The bulk insert runs while startValueSql rows are still being read. MySQL and
	 * MariaDB Connector/J reject any statement on a connection with an open
	 * streaming result set, so their start rows are read without streaming.
	 */
	private static boolean allowsStatementsWhileStreaming(final Dialect dialect) {
		final String product = dialect.getProductName();
		return !"MySQL".equals(product) && !"MariaDB".equals(product);
	}

	/** Carries a SQLException through an Iterator. */
	private static final class GeneratorSqlException extends RuntimeException {
		private static final long serialVersionUID = 1L;

		GeneratorSqlException(SQLException cause) {
			super(cause);
		}

		@Override
		public synchronized SQLException getCause() {
			return (SQLException) super.getCause();
		}
	}

	/**
	 * Generates rows lazily from startValueSql rows and dataSourceExpression, so
	 * that a bulk insert can stream them.
	 */
	private final class GeneratedRowIterator implements java.util.Iterator<com.sqlapp.data.schemas.Row>, AutoCloseable {
		private final ResultSet resultSet;
		private final Table startTable;
		private final Table table;
		private final TableGeneratorConfig tableConfig;
		private final List<SqlNode> insertSqlNodes;
		private final long[] generatedCount;
		private final GeneratorProgress progress;
		private java.util.Iterator<Map<String, Object>> dataSource;
		private Map<String, Object> startValues;
		private long startRowIndex = -1;
		private long iterateIndex;
		private com.sqlapp.data.schemas.Row nextRow;
		private boolean finished;

		GeneratedRowIterator(ResultSet resultSet, Table startTable, Table table, TableGeneratorConfig tableConfig,
				List<SqlNode> insertSqlNodes, long[] generatedCount, GeneratorProgress progress) {
			this.resultSet = resultSet;
			this.startTable = startTable;
			this.table = table;
			this.tableConfig = tableConfig;
			this.insertSqlNodes = insertSqlNodes;
			this.generatedCount = generatedCount;
			this.progress = progress;
		}

		@Override
		public boolean hasNext() {
			if (nextRow == null && !finished) {
				nextRow = advance();
			}
			return nextRow != null;
		}

		@Override
		public com.sqlapp.data.schemas.Row next() {
			if (!hasNext()) {
				throw new java.util.NoSuchElementException();
			}
			final com.sqlapp.data.schemas.Row row = nextRow;
			nextRow = null;
			return row;
		}

		private com.sqlapp.data.schemas.Row advance() {
			try {
				while (true) {
					if (dataSource != null && dataSource.hasNext()) {
						return toRow(dataSource.next());
					}
					closeDataSource(null);
					if (!resultSet.next()) {
						finished = true;
						return null;
					}
					startValues = CommonUtils.upperMap();
					for (int j = 0; j < startTable.getColumns().size(); j++) {
						startValues.put(startTable.getColumns().get(j).getName(), resultSet.getObject(j + 1));
					}
					startRowIndex++;
					iterateIndex = 0;
					tableConfig.setSqlStartValue(startValues);
					dataSource = tableConfig.getDataSource().iterator();
				}
			} catch (SQLException e) {
				throw new GeneratorSqlException(e);
			}
		}

		private com.sqlapp.data.schemas.Row toRow(final Map<String, Object> input) {
			try {
				final GeneratedRow generated = generateRow(tableConfig, input, startRowIndex, generatedCount[0]);
				final Map<String, Object> values = generated.values();
				getRowMonitor().handle(tableConfig, startValues, startRowIndex, iterateIndex, generatedCount[0],
						generatedCount[0], generated.mapping(), values, startTable, table, insertSqlNodes);
				if (generated.mapping() != null) {
					values.putAll(generated.mapping());
				}
				final com.sqlapp.data.schemas.Row row = table.newRow();
				for (final Map.Entry<String, Object> entry : values.entrySet()) {
					final Column column = table.getColumns().get(entry.getKey());
					if (column != null) {
						row.put(column.getName(), entry.getValue());
					}
				}
				generatedCount[0]++;
				iterateIndex++;
				final String message = progress.update(generatedCount[0]);
				if (message != null) {
					info(message);
				}
				return row;
			} catch (RuntimeException e) {
				throw rowFailure(table, startRowIndex, iterateIndex, generatedCount[0], e);
			}
		}

		private void closeDataSource(Throwable failure) {
			final java.util.Iterator<Map<String, Object>> current = dataSource;
			dataSource = null;
			com.sqlapp.util.iterator.IteratorCloseUtils.close(failure, current);
		}

		@Override
		public void close() {
			closeDataSource(null);
		}
	}

	/** Inserted row count for the current table, from JDBC update counts. */
	@Getter(lombok.AccessLevel.NONE)
	@Setter(lombok.AccessLevel.NONE)
	private InsertedRowCounter insertedRowCounter = new InsertedRowCounter(false);

	/**
	 * Sums JDBC update counts. Drivers may return SUCCESS_NO_INFO for batches, and
	 * a custom insertSql may contain several statements; the count is then unknown.
	 */
	static final class InsertedRowCounter {
		private long rows;
		private boolean known;

		InsertedRowCounter(boolean known) {
			this.known = known;
		}

		void add(int[] counts) {
			if (!known || counts == null) {
				known = false;
				return;
			}
			for (int count : counts) {
				if (count < 0) {
					known = false;
					return;
				}
				rows += count;
			}
		}

		boolean isKnown() {
			return known;
		}

		/** Sets the exact count reported by a bulk insert. */
		void setRows(long rows) {
			this.rows = rows;
			this.known = true;
		}

		long getRows() {
			return rows;
		}
	}

	private void reportInsertedRows(Table table, long generatedRows, InsertedRowCounter counter) {
		if (!counter.isKnown()) {
			info(MESSAGE_SEPARATOR_START, table.getName(), " generatedRows=[", generatedRows,
					"]. insertedRows=[unknown] (the driver or insertSql does not report row counts).",
					MESSAGE_SEPARATOR_END);
			return;
		}
		info(MESSAGE_SEPARATOR_START, table.getName(), " generatedRows=[", generatedRows, "]. insertedRows=[",
				counter.getRows(), "].", MESSAGE_SEPARATOR_END);
		if (counter.getRows() < generatedRows) {
			warn("Generator table=" + table.getSchemaName() + "." + table.getName() + ": "
					+ (generatedRows - counter.getRows()) + " of " + generatedRows
					+ " generated rows were not inserted, for example because insertSql skips rows that already exist.");
		}
	}

	private SQLException sqlFailure(Table table, long convertedCount, SQLException cause) {
		final String message = "Generator table=" + table.getSchemaName() + "." + table.getName()
				+ ", phase=insert/startValueSql, convertedInputCount=" + convertedCount
				+ ". Exact failing row within a JDBC batch is unknown. " + cause.getMessage();
		if (cause instanceof java.sql.BatchUpdateException batch) {
			return new java.sql.BatchUpdateException(message, cause.getSQLState(), cause.getErrorCode(),
					batch.getLargeUpdateCounts(), cause);
		}
		return new SQLException(message, cause.getSQLState(), cause.getErrorCode(), cause);
	}

	private RuntimeException rowFailure(Table table, long startRow, long iterateIndex, long convertedCount,
			RuntimeException cause) {
		return new IllegalStateException("Generator table=" + table.getSchemaName() + "." + table.getName()
				+ ", startRowIndex=" + startRow + ", iterateIndex=" + iterateIndex + ", convertedInputCount="
				+ convertedCount + " (indexes are zero-based). " + cause.getMessage(), cause);
	}

	private List<SqlNode> createSqlNode(Dialect dialect, final SqlConverter sqlConverter, String sql) {
		final SqlSplitter splitter = dialect.createSqlSplitter();
		final List<SplitResult> splitResults = splitter.parse(sql);
		final List<SqlNode> nodes = splitResults.stream().map(c -> {
			final ParametersContext context = new ParametersContext();
			context.putAll(this.getContext());
			if (c.getTextType().isComment() || CommonUtils.isBlank(c.getText())) {
				return null;
			}
			final SqlNode sqlNode = sqlConverter.parseSql(dialect, context, c.getText());
			return sqlNode;
		}).filter(c -> c != null).collect(Collectors.toList());
		return nodes;
	}

	private JdbcBatchIterateHander createJdbcBatchIterateHander(final Connection connection, final Dialect dialect,
			final Table table, final List<SqlNode> nodes, final long total, long[] generatedCount,
			final long[] updatedRowCount, final long handlerCommitSize, Function<Object, Object> valueConverter,
			SQLConsumer<Connection> commitHandler) {
		final GeneratorProgress progress = new GeneratorProgress(total, System::nanoTime);
		final JdbcBatchIterateHander handler = new JdbcBatchIterateHander(nodes,
				this.getTableOptions().getDmlBatchSize().apply(table), handlerCommitSize);
		handler.setValueConverter(valueConverter);
		handler.setCommitHandler(commitHandler);
		handler.setBatchUpdateResultHandler(result -> {
			updatedRowCount[0] = updatedRowCount[0] + result.getValues().size();
			insertedRowCounter.add(result.getResult());
			// INSERTで生成されたキーを反映する
			final int max = result.getGeneratedKeys().size();
			for (int i = 0; i < max; i++) {
				final GeneratedKeyInfo gk = result.getGeneratedKeys().get(i);
				@SuppressWarnings("unchecked")
				final Map<String, Object> vals = (Map<String, Object>) result.getValues().get(i).value();
				vals.put(gk.getColumnName(), gk.getValue());
				vals.put(gk.getColumnLabel(), gk.getValue());
			}
			debug("execute query batch size=[", result.getResult().length, "]. [", result.getMillis(), " ms]");
			String message = progress.update(generatedCount[0]);
			if (message != null) {
				info(message);
			}
		});
		return handler;
	}

	private void executeSql(final Connection connection, final Dialect dialect, final Table table, String type,
			String sql) throws SQLException {
		execute(table.getName() + " " + type, () -> {
			final SqlSplitter sqlSplitter = dialect.createSqlSplitter();
			final SqlConverter sqlConverter = getSqlConverter();
			executeSql(sqlSplitter, sqlConverter, dialect, connection, sql);
		});
	}

	private void execute(String type, SQLRunnable run) throws SQLException {
		final long start = System.currentTimeMillis();
		final LocalDateTime startLocalTime = LocalDateTime.now();
		info(MESSAGE_SEPARATOR_START, type, " start. start=[", startLocalTime, "].", MESSAGE_SEPARATOR_END);
		try {
			run.run();
			LocalDateTime endLocalTime = LocalDateTime.now();
			long end = System.currentTimeMillis();
			info(MESSAGE_SEPARATOR_START, type, " completed. end=[", endLocalTime, "]. [", (end - start), " ms].",
					MESSAGE_SEPARATOR_END);
		} catch (RuntimeException e) {
			LocalDateTime endLocalTime = LocalDateTime.now();
			long end = System.currentTimeMillis();
			error(e, MESSAGE_SEPARATOR_START, type, " errored. end=[", endLocalTime, "]. [", (end - start), " ms].",
					MESSAGE_SEPARATOR_END);
			throw e;
		}
	}

	private void executeSql(final SqlSplitter sqlSplitter, final SqlConverter sqlConverter, final Dialect dialect,
			final Connection connection, final String sql) throws SQLException {
		final ParametersContext context = new ParametersContext();
		context.putAll(this.getContext());
		final List<SplitResult> sqls = sqlSplitter.parse(sql);
		for (final SplitResult splitResult : sqls) {
			if (!splitResult.getTextType().isComment()) {
				info(splitResult.getText());
				executeSql(sqlConverter, dialect, connection, splitResult);
			}
		}
	}

	private void executeSql(final SqlConverter sqlConverter, final Dialect dialect, final Connection connection,
			final SplitResult splitResult) throws SQLException {
		final ParametersContext context = new ParametersContext();
		context.putAll(this.getContext());
		final SqlNode sqlNode = sqlConverter.parseSql(dialect, context, splitResult.getText());
		final OutputFormatType outputFormatType = OutputFormatType.TSV;
		final Table table = new Table();
		table.setDialect(dialect);
		final JdbcHandler jdbcHandler = dialect.createJdbcHandler(sqlNode, rs -> {
			boolean first = false;
			if (table.getColumns().size() == 0) {
				table.readMetaData(rs);
				final StringBuilder builder = new StringBuilder();
				for (final Column column : table.getColumns()) {
					builder.append(column.getName());
					builder.append(outputFormatType.getSeparator());
				}
				this.info(builder.substring(0, builder.length() - 1));
				first = true;
			}
			final StringBuilder builder = new StringBuilder();
			final int size = table.getColumns().size();
			for (int i = 1; i <= size; i++) {
				final Object obj = rs.getObject(i);
				final Column column = table.getColumns().get(i - 1);
				final String text = dialect.getValueForDisplay(column, obj);
				builder.append(text);
				builder.append(outputFormatType.getSeparator());
			}
			String text = builder.substring(0, builder.length() - 1);
			if (first) {
				this.info(getCharText("-", 10));
			}
			this.info(text);
		});
		jdbcHandler.execute(connection, context);
	}

	private String getCharText(String text, int len) {
		final StringBuilder builder = new StringBuilder(len);
		for (int i = 0; i < len; i++) {
			builder.append(text);
		}
		return builder.toString();
	}

	private Map<String, List<TableGeneratorConfig>> readConfig()
			throws EncryptedDocumentException, InvalidFormatException, IOException {
		final Map<String, List<TableGeneratorConfig>> ret = CommonUtils.caseInsensitiveMap();
		if (this.files != null) {
			readConfig(files, ret);
			return ret;
		}
		if (this.getDirectory() == null) {
			return Collections.emptyMap();
		}
		final File[] files = this.getDirectory().listFiles();
		if (files == null) {
			return Collections.emptyMap();
		}
		readConfig(files, ret);
		return ret;
	}

	private void readConfig(File[] files, Map<String, List<TableGeneratorConfig>> ret)
			throws EncryptedDocumentException, InvalidFormatException, IOException {
		if (files == null) {
			return;
		}
		// Sort so that several configurations for one table run in a stable order.
		final File[] sorted = files.clone();
		Arrays.sort(sorted);
		List<File> fileList = List.of(sorted);
		readConfig(fileList, ret);
	}

	private void readConfig(List<File> files, Map<String, List<TableGeneratorConfig>> ret)
			throws EncryptedDocumentException, InvalidFormatException, IOException {
		for (File file : files) {
			if (isUseSchemaNameDirectory()) {
				if (!file.isDirectory()) {
					continue;
				}
				final File[] children = file.listFiles();
				if (children == null) {
					continue;
				}
				Arrays.sort(children);
				for (File child : children) {
					addTableGeneratorConfig(child, ret);
				}
			} else {
				addTableGeneratorConfig(file, ret);
			}
		}
	}

	protected void addTableGeneratorConfig(File file, final Map<String, List<TableGeneratorConfig>> map) {
		if (!this.getFileFilter().test(file)) {
			return;
		}
		final TableGeneratorConfig config = this.getGeneratorConfigFactory().fromFile(file);
		if (config != null) {
			addTableGeneratorConfig(config, map);
		}
	}

	protected void addTableGeneratorConfig(TableGeneratorConfig tableConfig,
			final Map<String, List<TableGeneratorConfig>> map) {
		List<TableGeneratorConfig> list = map.get(tableConfig.getName());
		if (list == null) {
			list = CommonUtils.list();
			map.put(tableConfig.getName(), list);
		}
		list.add(tableConfig);
	}

	protected SqlConverter getSqlConverter() {
		final SqlConverter sqlConverter = new SqlConverter();
		return sqlConverter;
	}

	/**
	 * JDBCのバッチ実行のサイズを設定します
	 * 
	 * @param batchSize JDBCのバッチ実行のサイズ
	 */
	@Override
	public void setDmlBatchSize(int batchSize) {
		this.getTableOptions().setDmlBatchSize(batchSize);
	}

	public static class RowMonitor {

		public RowMonitor() {
			this.internal = null;
		}

		protected final RowMonitor internal;

		public RowMonitor(RowMonitor internal) {
			this.internal = internal;
		}

		public void handle(final TableGeneratorConfig tableConfig, final Map<String, Object> resultSetValueMap,
				long readRowCount, long dataSourceRowNumber, long generatedCount, long updatedRowCount,
				Map<String, Object> covertedColumnMapping, Map<String, Object> generatedValue, final Table startTable,
				final Table table, final List<SqlNode> insertSqlNodes) {
		}
	}
}
