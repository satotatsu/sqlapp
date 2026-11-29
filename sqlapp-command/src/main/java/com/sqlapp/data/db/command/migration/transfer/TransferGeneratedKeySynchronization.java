/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.transfer;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import javax.sql.DataSource;

import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.jdbc.bulk.BulkMigrationJobPlan;
import com.sqlapp.jdbc.bulk.GeneratedKeyCounters;

/**
 * Raises target identity/serial generators after a verified copy that kept the
 * source keys, so later automatic inserts cannot collide with imported rows.
 */
final class TransferGeneratedKeySynchronization {
	private TransferGeneratedKeySynchronization() {
	}

	/**
	 * Whether this configuration copies rows, after which counters are
	 * synchronized: direct copies, file imports and staged replacement alike.
	 */
	static boolean synchronizes(final TransferJobConfiguration configuration) {
		return configuration.dataMode() != TransferJobConfiguration.DataMode.SCHEMA_ONLY;
	}

	static List<GeneratedKeyCounters.Result> synchronize(final TransferJobConfiguration configuration,
			final BulkMigrationJobPlan plan, final DataSource target) throws SQLException {
		return synchronize(configuration, plan, List.of(), target);
	}

	/**
	 * Also raises the sequences that planned column defaults use, past the copied
	 * keys and the source's next value.
	 */
	static List<GeneratedKeyCounters.Result> synchronize(final TransferJobConfiguration configuration,
			final BulkMigrationJobPlan plan, final List<TransferSequence> sequences, final DataSource target)
			throws SQLException {
		final var results = new ArrayList<GeneratedKeyCounters.Result>(identity(configuration, plan, target));
		if (plan == null || sequences.isEmpty() || !synchronizes(configuration) || configuration
				.effectiveGeneratedKeyCounters() != TransferJobConfiguration.GeneratedKeyCounterMode.SYNCHRONIZE)
			return List.copyOf(results);
		try (var connection = target.getConnection()) {
			connection.setReadOnly(false);
			connection.setAutoCommit(true);
			for (final TransferSequence sequence : sequences) {
				final var columns = new ArrayList<java.util.Map.Entry<com.sqlapp.data.schemas.Table, com.sqlapp.data.schemas.Column>>();
				for (final var column : sequence.columns())
					columns.add(java.util.Map.entry(
							new com.sqlapp.data.schemas.Table(column.table()).setSchemaName(sequence.schema()),
							new com.sqlapp.data.schemas.Column(column.column())));
				results.add(GeneratedKeyCounters.synchronizeSequence(connection, sequence.schema(), sequence.name(),
						sequence.incrementBy(), sequence.sourceNext(), columns));
			}
		}
		return List.copyOf(results);
	}

	private static List<GeneratedKeyCounters.Result> identity(final TransferJobConfiguration configuration,
			final BulkMigrationJobPlan plan, final DataSource target) throws SQLException {
		if (plan == null || !synchronizes(configuration) || configuration
				.effectiveGeneratedKeyCounters() != TransferJobConfiguration.GeneratedKeyCounterMode.SYNCHRONIZE)
			return List.of();
		final boolean explicit = configuration.explicitGeneratedKeyCounters();
		final var results = new ArrayList<GeneratedKeyCounters.Result>();
		try (var connection = target.getConnection()) {
			if (!GeneratedKeyCounters.supported(DialectResolver.getInstance().getDialect(connection), explicit))
				return List.of();
			connection.setReadOnly(false);
			connection.setAutoCommit(true);
			for (var task : plan.getTasks()) {
				final var targetTable = task.getEffectiveTargetTable();
				for (var column : task.getEffectiveSourceTable().getColumns()) {
					if (!column.isIdentity()
							&& (column.getDataType() == null || !column.getDataType().isAutoIncrementable()))
						continue;
					final var targetColumn = targetTable.getColumns().get(task.getTargetColumnName(column.getName()));
					if (targetColumn == null)
						continue;
					final var keyed = targetColumn.clone();
					if (keyed.getIdentityStep() == null && column.getIdentityStep() != null)
						keyed.setIdentityStep(column.getIdentityStep());
					results.add(GeneratedKeyCounters.synchronize(connection, targetTable, keyed,
							column.getIdentityLastValue(), explicit));
				}
			}
		}
		return List.copyOf(results);
	}
}
