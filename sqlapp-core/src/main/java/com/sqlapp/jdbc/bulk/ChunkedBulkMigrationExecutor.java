/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Row;
import com.sqlapp.data.schemas.Table;

/** Executes a table's rows in restartable chunks through the bulk providers. */
public final class ChunkedBulkMigrationExecutor {
	private ChunkedBulkMigrationExecutor() {
	}

	/** Uses the target-database checkpoint table, which is the default mode. */
	public static ChunkedBulkMigrationResult execute(final Connection targetConnection,
			final Table sourceTable, final ChunkedBulkMigrationOption options) throws SQLException {
		return executeWithListener(targetConnection, sourceTable, options,
				ChunkedBulkMigrationListener.NO_OP);
	}

	public static ChunkedBulkMigrationResult executeWithListener(final Connection targetConnection,
			final Table sourceTable, final ChunkedBulkMigrationOption options,
			final ChunkedBulkMigrationListener listener) throws SQLException {
		Objects.requireNonNull(options, "options");
		if (options.getCheckpointMode() != BulkMigrationCheckpointMode.DATABASE) {
			throw new IllegalArgumentException("A checkpoint store is required for checkpointMode="
					+ options.getCheckpointMode());
		}
		if (!targetConnection.getAutoCommit()) {
			throw new IllegalStateException("Database checkpoint mode requires an auto-commit connection so the "
					+ "chunk executor can own transaction boundaries");
		}
		return execute(targetConnection, sourceTable, options,
				new JdbcBulkMigrationCheckpointStore(targetConnection,
						options.getCheckpointTableName()), listener);
	}

	/** Executes a keyset source using the default target-database checkpoint. */
	public static ChunkedBulkMigrationResult execute(final Connection targetConnection,
			final BulkMigrationKeysetSource source, final ChunkedBulkMigrationOption options)
			throws SQLException {
		return executeWithListener(targetConnection, source, options,
				ChunkedBulkMigrationListener.NO_OP);
	}

	public static ChunkedBulkMigrationResult executeWithListener(final Connection targetConnection,
			final BulkMigrationKeysetSource source, final ChunkedBulkMigrationOption options,
			final ChunkedBulkMigrationListener listener) throws SQLException {
		Objects.requireNonNull(options, "options");
		if (options.getCheckpointMode() != BulkMigrationCheckpointMode.DATABASE) {
			throw new IllegalArgumentException("A checkpoint store is required for checkpointMode="
					+ options.getCheckpointMode());
		}
		if (!targetConnection.getAutoCommit()) {
			throw new IllegalStateException("Database checkpoint mode requires an auto-commit connection so the "
					+ "chunk executor can own transaction boundaries");
		}
		return execute(targetConnection, source, options,
				new JdbcBulkMigrationCheckpointStore(targetConnection,
						options.getCheckpointTableName()), listener);
	}

	public static ChunkedBulkMigrationResult executeWithListener(final Connection targetConnection,
			final BulkMigrationKeysetSource source, final Table targetTable,
			final ChunkedBulkMigrationOption options,
			final ChunkedBulkMigrationListener listener) throws SQLException {
		Objects.requireNonNull(options, "options");
		if (options.getCheckpointMode() != BulkMigrationCheckpointMode.DATABASE) {
			throw new IllegalArgumentException("A checkpoint store is required for checkpointMode="
					+ options.getCheckpointMode());
		}
		if (!targetConnection.getAutoCommit()) {
			throw new IllegalStateException("Database checkpoint mode requires an auto-commit connection");
		}
		return execute(targetConnection, source, targetTable, options,
				new JdbcBulkMigrationCheckpointStore(targetConnection, options.getCheckpointTableName()), listener);
	}

	public static ChunkedBulkMigrationResult executeWithListener(final Connection targetConnection,
			final BulkMigrationKeysetSource source, final Table targetTable,
			final Map<String, String> columnMappings, final ChunkedBulkMigrationOption options,
			final ChunkedBulkMigrationListener listener) throws SQLException {
		Objects.requireNonNull(options, "options");
		if (options.getCheckpointMode() != BulkMigrationCheckpointMode.DATABASE) {
			throw new IllegalArgumentException("A checkpoint store is required for checkpointMode="
					+ options.getCheckpointMode());
		}
		if (!targetConnection.getAutoCommit()) {
			throw new IllegalStateException("Database checkpoint mode requires an auto-commit connection");
		}
		return execute(targetConnection, source, targetTable, columnMappings, options,
				new JdbcBulkMigrationCheckpointStore(targetConnection, options.getCheckpointTableName()), listener);
	}

	public static ChunkedBulkMigrationResult execute(final Connection targetConnection,
			final Table sourceTable, final ChunkedBulkMigrationOption options,
			final BulkMigrationCheckpointStore checkpointStore) throws SQLException {
		return execute(targetConnection, sourceTable, options, checkpointStore,
				ChunkedBulkMigrationListener.NO_OP);
	}

	public static ChunkedBulkMigrationResult execute(final Connection targetConnection,
			final Table sourceTable, final ChunkedBulkMigrationOption options,
			final BulkMigrationCheckpointStore checkpointStore,
			final ChunkedBulkMigrationListener listener) throws SQLException {
		return executeInternal(targetConnection, sourceTable, sourceTable, Map.of(), null, options, checkpointStore, listener);
	}

	/** Streams a Table's rows to a separately named/mapped target. */
	public static ChunkedBulkMigrationResult execute(final Connection targetConnection,
			final Table sourceTable, final Table targetTable, final Map<String, String> columnMappings,
			final ChunkedBulkMigrationOption options, final BulkMigrationCheckpointStore checkpointStore,
			final ChunkedBulkMigrationListener listener) throws SQLException {
		return executeInternal(targetConnection, sourceTable, targetTable, columnMappings, null, options,
				checkpointStore, listener);
	}

	/** Executes a source that resumes by its unique ordered key rather than row count. */
	public static ChunkedBulkMigrationResult execute(final Connection targetConnection,
			final BulkMigrationKeysetSource source, final ChunkedBulkMigrationOption options,
			final BulkMigrationCheckpointStore checkpointStore) throws SQLException {
		return execute(targetConnection, source, options, checkpointStore,
				ChunkedBulkMigrationListener.NO_OP);
	}

	public static ChunkedBulkMigrationResult execute(final Connection targetConnection,
			final BulkMigrationKeysetSource source, final ChunkedBulkMigrationOption options,
			final BulkMigrationCheckpointStore checkpointStore,
			final ChunkedBulkMigrationListener listener) throws SQLException {
		Objects.requireNonNull(source, "source");
		return executeInternal(targetConnection, source.getTable(), source.getTable(), Map.of(), source, options, checkpointStore, listener);
	}

	public static ChunkedBulkMigrationResult execute(final Connection targetConnection,
			final BulkMigrationKeysetSource source, final Table targetTable,
			final ChunkedBulkMigrationOption options,
			final BulkMigrationCheckpointStore checkpointStore,
			final ChunkedBulkMigrationListener listener) throws SQLException {
		Objects.requireNonNull(source, "source");
		return execute(targetConnection, source, targetTable, Map.of(), options, checkpointStore, listener);
	}

	public static ChunkedBulkMigrationResult execute(final Connection targetConnection,
			final BulkMigrationKeysetSource source, final Table targetTable,
			final Map<String, String> columnMappings, final ChunkedBulkMigrationOption options,
			final BulkMigrationCheckpointStore checkpointStore,
			final ChunkedBulkMigrationListener listener) throws SQLException {
		Objects.requireNonNull(source, "source");
		return executeInternal(targetConnection, source.getTable(), targetTable, columnMappings, source, options,
				checkpointStore, listener);
	}

	private static ChunkedBulkMigrationResult executeInternal(final Connection targetConnection,
			final Table sourceTable, final Table targetTable, final Map<String, String> columnMappings,
			final BulkMigrationKeysetSource keysetSource,
			final ChunkedBulkMigrationOption options,
			final BulkMigrationCheckpointStore checkpointStore,
			final ChunkedBulkMigrationListener listener) throws SQLException {
		Objects.requireNonNull(targetConnection, "targetConnection");
		Objects.requireNonNull(sourceTable, "sourceTable");
		Objects.requireNonNull(targetTable, "targetTable");
		validateCompatibleColumns(sourceTable, targetTable, columnMappings);
		Objects.requireNonNull(options, "options");
		Objects.requireNonNull(checkpointStore, "checkpointStore");
		Objects.requireNonNull(listener, "listener");
		options.validate();
		final boolean transactional = checkpointStore instanceof TransactionalBulkMigrationCheckpointStore store
				&& store.participatesIn(targetConnection);
		validateCheckpointMode(options.getCheckpointMode(), transactional);
		if (options.getRetryOption().getMaxRetries() > 0 && !transactional) {
			throw new IllegalArgumentException("Chunk retries require DATABASE checkpoint mode "
					+ "with data and checkpoint in the same target transaction");
		}

		BulkMigrationCheckpoint checkpoint = options.isResume()
				? checkpointStore.load(options.getMigrationId()).orElse(null) : null;
		if (checkpoint != null) {
			checkpoint.validate();
			validateCheckpoint(checkpoint, options);
			validateResumeStyle(checkpoint, keysetSource != null);
			if (checkpoint.isComplete()) {
				return new ChunkedBulkMigrationResult(checkpoint.getProcessedRows(), 0,
						checkpoint.getCompletedChunks(), true);
			}
		} else {
			checkpoint = BulkMigrationCheckpoint.builder()
					.migrationId(options.getMigrationId())
					.sourceFingerprint(options.getSourceFingerprint())
					.targetFingerprint(options.getTargetFingerprint())
					.chunkSize(options.getChunkSize()).build();
		}

		if (transactional && !targetConnection.getAutoCommit()) {
			throw new IllegalStateException("Database checkpoint mode requires an auto-commit connection so the "
					+ "chunk executor can own transaction boundaries");
		}
		final long previouslyProcessed = checkpoint.getProcessedRows();
		long processed = 0;
		long chunks = checkpoint.getCompletedChunks();
		final BulkUpsertDuplicateTracker duplicateTracker = duplicateTracker(sourceTable,
				targetTable, columnMappings, options, keysetSource != null, checkpoint);
		final Iterator<Row> iterator = keysetSource == null
				? sourceTable.getRows().iterator()
				: keysetSource.iterator(checkpoint.getResumeToken());
		Throwable failure = null;
		try {
			if (keysetSource == null) {
				skipAndValidateBoundary(iterator, checkpoint, sourceTable,
						options.getChunkSize(), duplicateTracker);
			}
			while (true) {
				final List<Row> rows = nextChunk(iterator, options.getChunkSize());
				if (rows.isEmpty()) {
					break;
				}
				final List<Row> writeRows = duplicateTracker == null
						? rows : duplicateTracker.filter(rows);
				final Table chunk = chunkTable(targetTable, sourceTable, columnMappings, writeRows);
				final String nextToken = keysetSource == null ? null
						: keysetSource.resumeToken(rows.get(rows.size() - 1));
				if (keysetSource != null && (nextToken == null || nextToken.isBlank())) {
					throw new IllegalStateException("A keyset source must return a non-empty resume token");
				}
				if (keysetSource != null && Objects.equals(checkpoint.getResumeToken(), nextToken)) {
					throw new IllegalStateException("A keyset source did not advance its resume token");
				}
				final long nextProcessed = addProgress(previouslyProcessed, processed,
						rows.size());
				final long nextChunks = addProgress(chunks, 1);
				final BulkMigrationCheckpoint nextCheckpoint = checkpoint.toBuilder()
						.processedRows(nextProcessed)
						.completedChunks(nextChunks)
						.lastChunkHash(BulkMigrationHash.rows(rows,
								sourceTable.getColumns()))
						.resumeToken(nextToken).complete(false).build();
				final ChunkedBulkMigrationProgress progress = new ChunkedBulkMigrationProgress(
						options.getMigrationId(), chunks, rows.size(),
						addProgress(previouslyProcessed, processed),
						nextCheckpoint.getProcessedRows());
				listener.onChunkStarted(progress);
				try {
					executeChunkWithRetry(targetConnection, chunk, targetTable, options,
							checkpointStore, nextCheckpoint, transactional, listener, progress);
				} catch (SQLException | RuntimeException e) {
					try {
						listener.onChunkFailed(progress, e);
					} catch (RuntimeException listenerFailure) {
						e.addSuppressed(listenerFailure);
					}
					throw e;
				}
				processed = addProgress(processed, rows.size());
				chunks = nextChunks;
				checkpoint = nextCheckpoint;
				listener.onChunkCompleted(progress);
				if (listener.pauseAfterChunk(progress)) {
					throw new ChunkedBulkMigrationPausedException(progress);
				}
			}
			final BulkMigrationCheckpoint complete = checkpoint.toBuilder().complete(true).build();
			if (transactional) {
				saveCompletionWithRetry(targetConnection, checkpointStore, complete,
						options, listener);
			} else {
				listener.beforeCheckpointCommit(complete.getMigrationId());
				checkpointStore.save(complete);
			}
			return new ChunkedBulkMigrationResult(previouslyProcessed, processed,
					chunks, false);
		} catch (final SQLException | RuntimeException | Error e) {
			failure = e;
			throw e;
		} finally {
			try {
				BulkMigrationIteratorSupport.close(failure, iterator);
			} catch (final RuntimeException closeFailure) {
				throw new SQLException("Failed to close chunked migration rows", closeFailure);
			}
		}
	}

	private static long addProgress(final long... values) {
		long result = 0;
		try {
			for (final long value : values) {
				result = Math.addExact(result, value);
			}
			return result;
		} catch (ArithmeticException e) {
			throw new IllegalStateException("Migration progress exceeds the supported range", e);
		}
	}

	private static void saveCompletionWithRetry(final Connection connection,
			final BulkMigrationCheckpointStore checkpointStore,
			final BulkMigrationCheckpoint complete,
			final ChunkedBulkMigrationOption options,
			final ChunkedBulkMigrationListener listener) throws SQLException {
		int retries = 0;
		while (true) {
			try {
				try (var transaction = BulkUpsertTransaction.begin(connection, true)) {
					try {
						checkpointStore.save(complete);
						listener.beforeCheckpointCommit(complete.getMigrationId(), connection);
						transaction.commit();
					} catch (SQLException | RuntimeException | Error failure) {
						transaction.rollback(failure);
						throw failure;
					}
				}
				return;
			} catch (SQLException failure) {
				final BulkMigrationRetryOption retry = options.getRetryOption();
				if (!retry.shouldRetry(failure, retries)) throw failure;
				retries++;
				final long backoff = retry.backoffMillis(retries);
				listener.onCompletionCheckpointRetry(options.getMigrationId(), failure, retries, backoff);
				sleepBeforeRetry(backoff, failure);
			}
		}
	}

	private static void executeChunkWithRetry(final Connection connection,
			final Table chunk, final Table source,
			final ChunkedBulkMigrationOption options,
			final BulkMigrationCheckpointStore checkpointStore,
			final BulkMigrationCheckpoint checkpoint, final boolean transactional,
			final ChunkedBulkMigrationListener listener,
			final ChunkedBulkMigrationProgress progress) throws SQLException {
		int retries = 0;
		while (true) {
			try {
				executeChunkAttempt(connection, chunk, source, options, checkpointStore,
						checkpoint, transactional, listener);
				return;
			} catch (SQLException failure) {
				final BulkMigrationRetryOption retry = options.getRetryOption();
				if (!retry.shouldRetry(failure, retries)) {
					throw failure;
				}
				retries++;
				final long backoff = retry.backoffMillis(retries);
				listener.onChunkRetry(progress, failure, retries, backoff);
				sleepBeforeRetry(backoff, failure);
			}
		}
	}

	private static void sleepBeforeRetry(final long backoff,
			final SQLException failure) throws SQLException {
		if (backoff <= 0) {
			return;
		}
		try {
			Thread.sleep(backoff);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			final SQLException interrupted = new SQLException(
					"Interrupted during migration retry backoff", e);
			interrupted.addSuppressed(failure);
			throw interrupted;
		}
	}

	private static void executeChunkAttempt(final Connection connection,
			final Table chunk, final Table source,
			final ChunkedBulkMigrationOption options,
			final BulkMigrationCheckpointStore checkpointStore,
			final BulkMigrationCheckpoint checkpoint, final boolean transactional,
			final ChunkedBulkMigrationListener listener)
			throws SQLException {
		if (transactional) {
			try (var transaction = BulkUpsertTransaction.begin(connection, true)) {
				try {
					if (!chunk.getRows().isEmpty()) write(connection, chunk, source, options, true);
					checkpointStore.save(checkpoint);
					listener.beforeCheckpointCommit(checkpoint.getMigrationId(), connection);
					transaction.commit();
				} catch (SQLException | RuntimeException | Error failure) {
					transaction.rollback(failure);
					throw failure;
				}
			}
		} else {
			if (!chunk.getRows().isEmpty()) {
				write(connection, chunk, source, options, false);
			}
			listener.beforeCheckpointCommit(checkpoint.getMigrationId());
			checkpointStore.save(checkpoint);
		}
	}

	private static void validateCheckpointMode(final BulkMigrationCheckpointMode mode,
			final boolean transactional) {
		if (mode == BulkMigrationCheckpointMode.DATABASE && !transactional) {
			throw new IllegalArgumentException("DATABASE checkpoint mode requires a transactional store "
					+ "using the target connection");
		}
		if (mode == BulkMigrationCheckpointMode.FILE && transactional) {
			throw new IllegalArgumentException("FILE checkpoint mode requires an external checkpoint store");
		}
	}

	private static void write(final Connection connection, final Table chunk,
			final Table source, final ChunkedBulkMigrationOption options,
			final boolean requireAtomicity) throws SQLException {
		if (options.getMode() == BulkMigrationMode.INSERT) {
			final BulkInsertExecutor executor = BulkInsertResolver.resolve(connection, options.getBulkOption());
			if (requireAtomicity && !executor.supportsCallerTransactionAtomicity()) {
				throw new IllegalStateException("The selected bulk insert provider does not participate in the "
						+ "caller transaction; use FILE checkpoint mode");
			}
			executor.execute(connection, chunk, options.getBulkOption());
			return;
		}
		final BulkUpsertOption sourceOption = options.getBulkUpsertOption() == null
				? BulkUpsertOption.defaults() : options.getBulkUpsertOption();
		final BulkUpsertOption effective = sourceOption.getKeyColumns().isEmpty()
				? copyWithKeys(sourceOption, primaryKeyNames(source)) : sourceOption;
		final BulkUpsertExecutor executor = BulkUpsertResolver.resolve(connection);
		if (requireAtomicity && !executor.supportsCallerTransactionAtomicity()) {
			throw new IllegalStateException("The selected bulk upsert provider uses transaction-breaking staging DDL; "
					+ "use FILE checkpoint mode or a provider with externally managed staging");
		}
		executor.execute(connection, chunk, effective);
	}

	static BulkUpsertOption copyWithKeys(final BulkUpsertOption option,
			final List<String> keys) {
		final var builder = BulkUpsertOption.builder().keyColumns(keys)
				.updateColumns(option.getUpdateColumns())
				.updateWhenMatched(option.isUpdateWhenMatched())
				.insertWhenNotMatched(option.isInsertWhenNotMatched())
				.useTransaction(option.isUseTransaction())
				.duplicateKeyStrategy(option.getDuplicateKeyStrategy())
				.duplicateRowSelector(option.getDuplicateRowSelector())
				.duplicateRowSelectorFingerprint(option.getDuplicateRowSelectorFingerprint())
				.stagingTableName(option.getStagingTableName())
				.bulkOption(option.getBulkOption());
		return builder.build();
	}

	static List<String> primaryKeyNames(final Table table) {
		if (table.getPrimaryKeyConstraint() == null) {
			return List.of();
		}
		return table.getPrimaryKeyConstraint().getColumns().stream()
				.map(column -> column.getName()).toList();
	}

	static Table chunkTable(final Table source, final List<Row> rows) {
		return chunkTable(source, source, rows);
	}

	static Table chunkTable(final Table target, final Table source, final List<Row> rows) {
		return chunkTable(target, source, Map.of(), rows);
	}

	static Table chunkTable(final Table target, final Table source,
			final Map<String, String> columnMappings, final List<Row> rows) {
		validateCompatibleColumns(source, target, columnMappings);
		final Table chunk = new Table(target.getName()).setCatalogName(target.getCatalogName())
				.setSchemaName(target.getSchemaName());
		for (final Column column : target.getColumns()) {
			chunk.getColumns().add(column.clone());
		}
		for (final Row row : rows) {
			final Row copy = chunk.newRow();
			for (final Column sourceColumn : source.getColumns()) {
				copy.put(chunk.getColumns().get(mappedColumnName(columnMappings, sourceColumn.getName())),
						row.get(sourceColumn));
			}
			chunk.getRows().add(copy);
		}
		return chunk;
	}

	private static void validateCompatibleColumns(final Table source, final Table target,
			final Map<String, String> columnMappings) {
		Objects.requireNonNull(columnMappings, "columnMappings");
		if (source.getColumns().size() != target.getColumns().size()
				|| source.getColumns().stream().anyMatch(column -> target.getColumns()
						.get(mappedColumnName(columnMappings, column.getName())) == null)
				|| columnMappings.keySet().stream().anyMatch(name -> source.getColumns().get(name) == null)
				|| source.getColumns().stream()
						.map(column -> mappedColumnName(columnMappings, column.getName())
								.toLowerCase(java.util.Locale.ROOT))
						.collect(java.util.stream.Collectors.toSet()).size() != source.getColumns().size()) {
			throw new IllegalArgumentException("Source and target tables require a complete one-to-one column mapping");
		}
	}

	private static String mappedColumnName(final Map<String, String> columnMappings,
			final String sourceName) {
		return columnMappings.entrySet().stream()
				.filter(entry -> entry.getKey().equalsIgnoreCase(sourceName))
				.map(Map.Entry::getValue).findFirst().orElse(sourceName);
	}

	private static List<Row> nextChunk(final Iterator<Row> iterator, final int size) {
		final List<Row> rows = new ArrayList<>(size);
		while (rows.size() < size && iterator.hasNext()) {
			rows.add(iterator.next());
		}
		return rows;
	}

	private static void skipAndValidateBoundary(final Iterator<Row> iterator,
			final BulkMigrationCheckpoint checkpoint, final Table source,
			final int chunkSize, final BulkUpsertDuplicateTracker duplicateTracker) {
		final long count = checkpoint.getProcessedRows();
		final int boundarySize = boundarySize(checkpoint, chunkSize);
		final Deque<Row> boundary = new ArrayDeque<>(Math.max(1, boundarySize));
		for (long i = 0; i < count; i++) {
			if (!iterator.hasNext()) {
				throw new IllegalStateException("Checkpoint is beyond the end of the source at row " + (i + 1));
			}
			final Row row = iterator.next();
			if (duplicateTracker != null) {
				duplicateTracker.skip(row);
			}
			if (boundarySize > 0) {
				if (boundary.size() == boundarySize) {
					boundary.removeFirst();
				}
				boundary.addLast(row);
			}
		}
		if (boundarySize > 0) {
			final String actual = BulkMigrationHash.rows(new ArrayList<>(boundary),
					source.getColumns());
			if (!actual.equals(checkpoint.getLastChunkHash())) {
				throw new IllegalStateException("The source rows at the checkpoint boundary "
						+ "no longer match lastChunkHash");
			}
		}
	}

	private static int boundarySize(final BulkMigrationCheckpoint checkpoint,
			final int chunkSize) {
		if (checkpoint.getProcessedRows() == 0) {
			return 0;
		}
		if (checkpoint.getCompletedChunks() <= 0) {
			throw new IllegalStateException("A checkpoint with processed rows must contain "
					+ "at least one completed chunk");
		}
		if (checkpoint.getLastChunkHash() == null
				|| checkpoint.getLastChunkHash().isBlank()) {
			throw new IllegalStateException("A count-based resume checkpoint with processed "
					+ "rows must contain lastChunkHash");
		}
		final long preceding;
		try {
			preceding = Math.multiplyExact(checkpoint.getCompletedChunks() - 1L,
					(long) chunkSize);
		} catch (ArithmeticException e) {
			throw new IllegalStateException("Checkpoint chunk progress exceeds the supported range", e);
		}
		final long size = checkpoint.getProcessedRows() - preceding;
		if (size <= 0 || size > chunkSize) {
			throw new IllegalStateException("Checkpoint progress is inconsistent with chunkSize="
					+ chunkSize);
		}
		return (int) size;
	}

	static BulkUpsertDuplicateTracker duplicateTracker(final Table source, final Table target,
			final Map<String, String> columnMappings,
			final ChunkedBulkMigrationOption options, final boolean keyset,
			final BulkMigrationCheckpoint checkpoint) {
		if (options.getMode() != BulkMigrationMode.UPSERT) {
			return null;
		}
		final BulkUpsertOption configured = options.getBulkUpsertOption() == null
				? BulkUpsertOption.defaults() : options.getBulkUpsertOption();
		final BulkUpsertOption targetOption = configured.getKeyColumns().isEmpty()
				? copyWithKeys(configured, primaryKeyNames(target)) : configured;
		final List<String> sourceKeys = targetOption.getKeyColumns().stream()
				.map(name -> sourceColumnName(source, target, columnMappings, name)).toList();
		final BulkUpsertOption effective = copyWithKeys(targetOption, sourceKeys);
		final BulkUpsertPlan plan = BulkUpsertPlan.resolve(source, effective);
		// Sequential upserts already give KEEP_LAST global semantics, including after
		// resume. Avoid retaining every source key for this common migration mode.
		if (effective.getDuplicateKeyStrategy() == BulkUpsertDuplicateKeyStrategy.KEEP_LAST) {
			return null;
		}
		if (keyset && checkpoint.getProcessedRows() > 0) {
			throw new IllegalStateException("A resumed keyset migration cannot reconstruct "
					+ "duplicate-key history for " + effective.getDuplicateKeyStrategy()
					+ "; use KEEP_LAST or restart without a checkpoint");
		}
		return new BulkUpsertDuplicateTracker(plan);
	}

	private static String sourceColumnName(final Table source, final Table target,
			final Map<String, String> columnMappings, final String targetName) {
		final Column targetColumn = target.getColumns().get(targetName);
		if (targetColumn == null) {
			throw new IllegalArgumentException("Unknown target key column: " + targetName);
		}
		for (final Column sourceColumn : source.getColumns()) {
			final String mapped = mappedColumnName(columnMappings, sourceColumn.getName());
			if (targetColumn.getName().equalsIgnoreCase(mapped)) {
				return sourceColumn.getName();
			}
		}
		throw new IllegalArgumentException("Target key column has no source mapping: " + targetName);
	}

	private static void validateCheckpoint(final BulkMigrationCheckpoint checkpoint,
			final ChunkedBulkMigrationOption options) {
		if (!Objects.equals(checkpoint.getSourceFingerprint(), options.getSourceFingerprint())
				|| !Objects.equals(checkpoint.getTargetFingerprint(), options.getTargetFingerprint())) {
			throw new IllegalArgumentException("Checkpoint fingerprints do not match the migration options");
		}
		if (checkpoint.getChunkSize() != options.getChunkSize()) {
			throw new IllegalArgumentException("Checkpoint chunkSize=" + checkpoint.getChunkSize()
					+ " does not match migration chunkSize=" + options.getChunkSize());
		}
	}

	private static void validateResumeStyle(final BulkMigrationCheckpoint checkpoint,
			final boolean keyset) {
		if (checkpoint.getProcessedRows() == 0) {
			return;
		}
		if (keyset && checkpoint.getResumeToken() == null) {
			throw new IllegalArgumentException("The checkpoint was created by count-based resume and cannot "
					+ "be resumed as a keyset source");
		}
		if (!keyset && checkpoint.getResumeToken() != null) {
			throw new IllegalArgumentException("The checkpoint was created by keyset resume and requires "
					+ "a BulkMigrationKeysetSource");
		}
	}

}
