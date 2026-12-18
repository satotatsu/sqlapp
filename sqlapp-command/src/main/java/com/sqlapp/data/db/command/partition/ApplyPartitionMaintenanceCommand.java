package com.sqlapp.data.db.command.partition;

import java.io.File;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.sql.DataSource;

import com.sqlapp.data.db.command.AbstractDataSourceCommand;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.partition.PartitionApplier;
import com.sqlapp.data.db.partition.PartitionApplyOptions;
import com.sqlapp.data.db.partition.PartitionApplyResult;
import com.sqlapp.data.db.partition.PartitionApprovedPlan;
import com.sqlapp.data.db.partition.PartitionExpiry;
import com.sqlapp.data.db.partition.PartitionExpiryResult;
import com.sqlapp.data.db.partition.PartitionParentApplyResult;
import com.sqlapp.data.db.partition.PartitionPolicy;
import com.sqlapp.exceptions.CommandException;

import lombok.Getter;
import lombok.Setter;

/**
 * Applies partition maintenance from a policy file: it creates the missing
 * partitions of the current and the coming periods. Expired partitions are
 * detached only when the policy has an {@code expiry} operation and
 * {@link #getAllowedExpiryOperations()} allows it; otherwise they are reported.
 * A policy operation that is not allowed fails the run. Rows of a new partition
 * are moved out of the default partition only when the policy asks for it and
 * {@link #isAllowDefaultRowMove()} allows it; otherwise the table is
 * {@code NOT_ALLOWED}.
 * <p>
 * The run is recorded under {@link #getRunDirectory()}, by default
 * {@code <directory of the policy file>/partition-maintenance/runs}. When the
 * record cannot be written, nothing is applied. The command fails unless every
 * table, and the expiry of every table, is APPLIED, NO_CHANGE or
 * VERIFIED_APPLIED and every record is written. Expired partitions left for
 * later runs by {@code maxPerRun} do not fail the run; their count is shown.
 * </p>
 */
@Getter
@Setter
public class ApplyPartitionMaintenanceCommand extends AbstractDataSourceCommand {

	/** Default directory of the records, under the directory of the policy file. */
	public static final String DEFAULT_RUN_DIRECTORY = "partition-maintenance/runs";

	/** YAML policy file. */
	private File policyFile;
	/** Approved plan, written by the plan command, or {@code null}. */
	private File approvedPlanFile;
	/** Directory of the records, or {@code null} for the default. */
	private File runDirectory;
	/** Longest wait for one lock. */
	private Duration lockTimeout = PartitionApplyOptions.DEFAULT_LOCK_TIMEOUT;
	/** Longest time of one statement. */
	private Duration statementTimeout = PartitionApplyOptions.DEFAULT_STATEMENT_TIMEOUT;
	/** Expiry operations the apply may run; none by default. */
	private Set<PartitionExpiry.Action> allowedExpiryOperations = Set.of();
	/**
	 * Largest difference of the clocks of the database and the apply for expiry
	 * operations to run.
	 */
	private Duration maxClockSkew = PartitionApplyOptions.DEFAULT_MAX_CLOCK_SKEW;
	/**
	 * Allows moving rows out of the default partition when a policy asks for it;
	 * false by default.
	 */
	private boolean allowDefaultRowMove;

	private Clock clock = Clock.systemUTC();

	private PartitionApplyResult result;

	private Path runRecordDirectory;

	@Override
	protected void doRun() {
		if (policyFile == null) {
			throw new CommandException("policyFile is required");
		}
		final List<PartitionPolicy> policies = PartitionPolicyFile.read(policyFile);
		final PartitionApprovedPlan approved = approvedPlanFile == null ? null
				: ApprovedPlanFile.read(approvedPlanFile);
		final PartitionApplyOptions options = new PartitionApplyOptions(null, lockTimeout, statementTimeout, null,
				approved, allowedExpiryOperations, maxClockSkew, allowDefaultRowMove);
		final FileRunRecorder recorder = new FileRunRecorder(runDirectory().toPath());
		final DataSource dataSource = getDataSource();
		Connection connection = null;
		try {
			connection = dataSource.getConnection();
			final Dialect dialect = this.getDialect(connection);
			this.result = new PartitionApplier(clock).apply(connection, dataSource::getConnection, dialect, policies,
					options, (c, p) -> PartitionCatalogReader.read(c, dialect, p), recorder);
		} catch (final SQLException e) {
			throw new CommandException("Partition maintenance could not be applied: " + e.getMessage(), e);
		} finally {
			this.runRecordDirectory = recorder.getRunDirectory();
			release(dataSource, connection);
		}
		info(summary(result));
		if (!result.isSuccessful()) {
			final Map<PartitionParentApplyResult.Status, Integer> summary = result.summary();
			throw new CommandException("Partition maintenance was not fully applied: " + summary + ", expiry "
					+ result.results().stream().map(r -> r.policyId() + "=" + r.expiry().status()).toList()
					+ ", finish of pending detaches "
					+ result.results().stream().map(r -> r.policyId() + "=" + r.recovery().status()).toList()
					+ ", archive "
					+ result.results().stream().map(r -> r.policyId() + "=" + r.archive().status()).toList() + ", drop "
					+ result.results().stream().map(r -> r.policyId() + "=" + r.drop().status()).toList()
					+ (result.recordFailed() ? ", the end of the run could not be recorded" : "") + "; see "
					+ runRecordDirectory);
		}
	}

	/**
	 * Gives the connection back and closes the data source when asked. A connection
	 * the apply discarded is not touched: it is closed already, or it may hold an
	 * open transaction that closing could commit. A failure to give the connection
	 * back is a warning; it does not hide the result.
	 */
	private void release(final DataSource dataSource, final Connection connection) {
		final boolean discarded = result != null
				&& result.connectionState() != PartitionApplyResult.ConnectionState.OPEN;
		if (connection != null && !discarded) {
			try {
				connection.close();
			} catch (final SQLException | RuntimeException e) {
				warn("The connection could not be closed: " + e.getMessage());
			}
		}
		if (result != null && result.connectionState() == PartitionApplyResult.ConnectionState.DISCARDED) {
			warn("The connection was discarded but could not be shown to be closed; it was left as it is");
		}
		if (isCloseDataSource()) {
			try {
				getReleaseConnectionAndCloseDataSourceHandler().accept(dataSource, null);
			} catch (final SQLException | RuntimeException e) {
				warn("The data source could not be closed: " + e.getMessage());
			}
		}
	}

	/**
	 * @return directory of the records: the one set, or the default under the
	 *         directory of the policy file
	 */
	public File runDirectory() {
		if (runDirectory != null) {
			return runDirectory;
		}
		final File parent = policyFile.getAbsoluteFile().getParentFile();
		return new File(parent, DEFAULT_RUN_DIRECTORY);
	}

	private static void retirement(final StringBuilder builder, final String kind, final PartitionExpiryResult retire) {
		if (retire.status() == PartitionExpiryResult.Status.NONE) {
			return;
		}
		builder.append("  ").append(kind).append(" [").append(retire.status()).append(']');
		if (retire.failureKind() != null) {
			builder.append(' ').append(retire.failureKind());
		}
		if (retire.sqlState() != null) {
			builder.append(" SQLSTATE ").append(retire.sqlState());
		}
		if (retire.message() != null) {
			builder.append(": ").append(retire.message());
		}
		builder.append('\n');
		retire.executedSql().forEach(sql -> builder.append("    ").append(sql).append('\n'));
		if (retire.deferredByLimit() > 0) {
			builder.append("  detached tables left for later runs (").append(kind).append("): ")
					.append(retire.deferredByLimit()).append('\n');
		}
	}

	private static String summary(final PartitionApplyResult result) {
		final StringBuilder builder = new StringBuilder();
		builder.append("Partition maintenance run ").append(result.run().runId()).append(" at ")
				.append(result.run().baseTime()).append('\n');
		for (final PartitionParentApplyResult table : result.results()) {
			builder.append('[').append(table.status()).append("] ").append(table.policyId());
			if (table.tableName() != null) {
				builder.append(" (").append(table.schemaName()).append('.').append(table.tableName()).append(')');
			}
			if (table.failureKind() != null) {
				builder.append(' ').append(table.failureKind());
			}
			if (table.sqlState() != null) {
				builder.append(" SQLSTATE ").append(table.sqlState());
			}
			if (table.message() != null) {
				builder.append(": ").append(table.message());
			}
			if (table.recordFailed()) {
				builder.append(" (the result could not be recorded)");
			}
			builder.append('\n');
			table.movedRows().forEach((partition, rows) -> builder.append("  moved ").append(rows)
					.append(" rows from the default partition into ").append(partition).append('\n'));
			final PartitionExpiryResult recovery = table.recovery();
			if (recovery.status() != PartitionExpiryResult.Status.NONE) {
				builder.append("  finish of a pending detach [").append(recovery.status()).append(']');
				if (recovery.message() != null) {
					builder.append(": ").append(recovery.message());
				}
				builder.append('\n');
				recovery.executedSql().forEach(sql -> builder.append("    ").append(sql).append('\n'));
			}
			table.executedSql().forEach(sql -> builder.append("  ").append(sql).append('\n'));
			final PartitionExpiryResult expiry = table.expiry();
			if (expiry.status() != PartitionExpiryResult.Status.NONE) {
				builder.append("  expiry [").append(expiry.status()).append(']');
				if (expiry.failureKind() != null) {
					builder.append(' ').append(expiry.failureKind());
				}
				if (expiry.sqlState() != null) {
					builder.append(" SQLSTATE ").append(expiry.sqlState());
				}
				if (expiry.message() != null) {
					builder.append(": ").append(expiry.message());
				}
				builder.append('\n');
				expiry.executedSql().forEach(sql -> builder.append("    ").append(sql).append('\n'));
			}
			if (expiry.deferredByLimit() > 0) {
				builder.append("  expired partitions left for later runs: ").append(expiry.deferredByLimit())
						.append('\n');
			}
			retirement(builder, "archive", table.archive());
			retirement(builder, "drop", table.drop());
		}
		return builder.toString();
	}
}
