package com.sqlapp.data.db.partition;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.sqlapp.data.db.partition.PartitionApplySupport.ArchiveCheck;
import com.sqlapp.data.db.partition.PartitionApplySupport.TableState;
import com.sqlapp.data.db.partition.PartitionDetachRecords.DetachedTable;
import com.sqlapp.data.db.partition.PartitionDetachRecords.History;
import com.sqlapp.data.db.partition.PartitionDetachRecords.RetireEvent;
import com.sqlapp.data.db.partition.PartitionPlanIssue.Code;
import com.sqlapp.data.db.partition.PartitionPlanIssue.Severity;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.schemas.Table;

/**
 * Plans the archive and the drop of tables that sqlapp detached from a
 * partitioned table in earlier runs, from the run records and the tables as
 * they are now. See {@code docs/development/partition-retirement.md}.
 * <p>
 * A table is a candidate only when a record of an earlier run confirms that
 * sqlapp detached it, and the table, looked up by its identifier, still has the
 * recorded name, is in the recorded schema or the archive schema, and is an
 * ordinary table on its own. Records of the run itself never count, so a table
 * is archived in a later run than its detach, and dropped in a later run than
 * its archive.
 * </p>
 */
public final class PartitionRetirement {

	private PartitionRetirement() {
	}

	/** Statuses of a record that show the operation was committed. */
	private static final Set<String> DONE = Set.of(PartitionExpiryResult.Status.APPLIED.name(),
			PartitionExpiryResult.Status.VERIFIED_APPLIED.name());

	/** Statuses of a record that leave the result of the DDL unknown. */
	private static final Set<String> UNFINISHED = Set.of("STARTED", PartitionExpiryResult.Status.COMMIT_UNCERTAIN.name(),
			PartitionExpiryResult.Status.NEEDS_REVIEW.name());

	/**
	 * An archive or a drop of one table.
	 *
	 * @param action             {@link PartitionExpiry.Action#ARCHIVE} or
	 *                           {@link PartitionExpiry.Action#DROP}
	 * @param order              order in its kind, from 1
	 * @param tableId            identifier of the table (PostgreSQL OID)
	 * @param schemaName         schema of the table now
	 * @param name               table name
	 * @param archiveSchemaName  schema to move it to, for an archive
	 * @param originalSchemaName schema it had as a partition
	 * @param lower              typed lower bound it had as a partition, as
	 *                           recorded
	 * @param upper              typed upper bound it had as a partition, as
	 *                           recorded
	 * @param detachedAt         time sqlapp first confirmed its detach, or
	 *                           {@code null}
	 * @param sql                the SQL
	 * @param source             the record that confirmed the detach
	 */
	public record Operation(PartitionExpiry.Action action, int order, long tableId, String schemaName, String name,
			String archiveSchemaName, String originalSchemaName, String lower, String upper, Instant detachedAt,
			List<SqlOperation> sql, String source) {
		public Operation {
			Objects.requireNonNull(action, "action");
			sql = sql == null ? List.of() : List.copyOf(sql);
		}

		/**
		 * @return {@code schema.name} of the table now
		 */
		public String qualifiedName() {
			return PartitionMaintenance.qualified(schemaName, name);
		}
	}

	/**
	 * The archive and drop of one partitioned table.
	 *
	 * @param archives        tables to archive, in order
	 * @param drops           tables to drop, in order
	 * @param archiveDeferred tables left for later runs by the archive limit
	 * @param dropDeferred    tables left for later runs by the drop limit
	 * @param issues          problems found
	 * @param archiveStopped  {@code true} when an error stops the archive
	 * @param dropStopped     {@code true} when an error stops the drop
	 */
	public record Plan(List<Operation> archives, List<Operation> drops, int archiveDeferred, int dropDeferred,
			List<PartitionPlanIssue> issues, boolean archiveStopped, boolean dropStopped) {
		/** Nothing to archive or drop. */
		public static final Plan EMPTY = new Plan(List.of(), List.of(), 0, 0, List.of(), false, false);

		public Plan {
			archives = archives == null ? List.of() : List.copyOf(archives);
			drops = drops == null ? List.of() : List.copyOf(drops);
			issues = issues == null ? List.of() : List.copyOf(issues);
		}

		/**
		 * @return {@code true} when an error stopped some operations
		 */
		public boolean hasErrors() {
			return issues.stream().anyMatch(PartitionPlanIssue::isError);
		}

		/**
		 * @return the operations in the order they run: archives, then drops
		 */
		public List<Operation> operations() {
			List<Operation> result = new ArrayList<>(archives);
			result.addAll(drops);
			return result;
		}

		/**
		 * @return a plan that stops both operations for a reason
		 */
		static Plan stopped(Code code, String message) {
			return new Plan(List.of(), List.of(), 0, 0,
					List.of(new PartitionPlanIssue(Severity.ERROR, code, null, null, message)), true, true);
		}
	}

	/**
	 * Plans the archive and the drop of the detached tables of one partitioned
	 * table. It reads the database through {@code support} and changes nothing.
	 *
	 * @param connection   connection, in a transaction or not
	 * @param support      database operations of the dialect
	 * @param ddlFactory   SQL factory of the dialect
	 * @param policy       policy of the table
	 * @param parent       the partitioned table
	 * @param identity     database
	 * @param records      run records, or {@code null}
	 * @param now          current time of the apply clock, for the drop delay
	 * @param currentRunId run whose records do not count, or {@code null}
	 * @return the plan; {@link Plan#EMPTY} when the policy neither archives nor
	 *         drops
	 * @throws SQLException when the database cannot be read
	 */
	public static Plan plan(Connection connection, PartitionApplySupport support, PartitionDdlFactory ddlFactory,
			PartitionPolicy policy, ParentTableIdentity parent, DatabaseIdentity identity,
			PartitionDetachRecords records, Instant now, String currentRunId) throws SQLException {
		PartitionExpiry expiry = policy.expiry();
		if (expiry == null || !expiry.retires()) {
			return Plan.EMPTY;
		}
		if (records == null) {
			return Plan.stopped(Code.RETIRE_RECORDS_UNREADABLE,
					"There are no run records, so no detached table is archived or dropped");
		}
		if (identity == null || !identity.isComplete()) {
			return Plan.stopped(Code.RETIRE_RECORDS_UNREADABLE,
					"The database is not fully identified, so the run records cannot be matched");
		}
		History history;
		try {
			history = records.history(identity, parent);
		} catch (IOException | RuntimeException e) {
			return Plan.stopped(Code.RETIRE_RECORDS_UNREADABLE, "The run records cannot be read: " + e.getMessage());
		}
		if (!history.problems().isEmpty()) {
			return Plan.stopped(Code.RETIRE_RECORDS_UNREADABLE,
					"Some run records cannot be read, so no detached table is archived or dropped: "
							+ history.problems());
		}
		List<PartitionPlanIssue> issues = new ArrayList<>();
		Map<Long, DetachedTable> detached = new LinkedHashMap<>();
		Set<Long> conflicting = new HashSet<>();
		for (DetachedTable table : history.detached()) {
			if (Objects.equals(table.runId(), currentRunId) || table.parentId() != parent.id()) {
				continue;
			}
			long id = table.target().id();
			DetachedTable known = detached.get(id);
			if (known == null) {
				detached.put(id, table);
				continue;
			}
			PartitionRunRecorder.DetachTarget a = known.target();
			PartitionRunRecorder.DetachTarget b = table.target();
			if (!Objects.equals(a.schemaName(), b.schemaName()) || !Objects.equals(a.name(), b.name())
					|| !Objects.equals(a.lower(), b.lower()) || !Objects.equals(a.upper(), b.upper())) {
				conflicting.add(id);
			}
			if (known.detachedAt() == null
					|| table.detachedAt() != null && table.detachedAt().isBefore(known.detachedAt())) {
				// the earliest confirmation counts
				detached.put(id, table.detachedAt() == null ? known : table);
			}
		}
		Set<Long> dropped = new HashSet<>();
		Set<Long> unfinished = new HashSet<>();
		for (RetireEvent event : history.events()) {
			if (Objects.equals(event.runId(), currentRunId)) {
				continue;
			}
			if (PartitionExpiry.Action.DROP.name().equals(event.operation()) && DONE.contains(event.status())) {
				dropped.add(event.tableId());
			} else if (UNFINISHED.contains(event.status())) {
				unfinished.add(event.tableId());
			}
		}
		if (detached.isEmpty()) {
			return new Plan(List.of(), List.of(), 0, 0, issues, false, false);
		}
		Map<Long, TableState> states = support.tablesById(connection, detached.keySet());
		String archiveSchema = expiry.archive() == null ? null : expiry.archive().schemaName();
		List<DetachedTable> archiveCandidates = new ArrayList<>();
		List<DetachedTable> dropCandidates = new ArrayList<>();
		for (DetachedTable table : sorted(detached.values())) {
			long id = table.target().id();
			PartitionRunRecorder.DetachTarget target = table.target();
			TableState state = states.get(id);
			if (dropped.contains(id)) {
				if (state != null) {
					issues.add(review(target, "The table " + target.name() + " was dropped by an earlier run, and its identifier "
							+ id + " is used again by " + PartitionMaintenance.qualified(state.schemaName(), state.name())
							+ "; it is not archived or dropped"));
				}
				continue;
			}
			if (state == null) {
				// dropped or replaced by someone else; nothing to do
				continue;
			}
			if (unfinished.contains(id)) {
				issues.add(review(target, "An archive or drop of " + target.name()
						+ " ended unfinished or with an unknown result in an earlier run; check the table and the run records by hand"));
				continue;
			}
			if (conflicting.contains(id)) {
				issues.add(review(target,
						"The run records of the table identifier " + id + " do not agree; check them by hand"));
				continue;
			}
			boolean recordedSchema = Objects.equals(state.schemaName(), target.schemaName());
			boolean inArchive = archiveSchema != null && archiveSchema.equals(state.schemaName());
			if (!state.name().equals(target.name()) || !recordedSchema && !inArchive || !state.isStandalone()) {
				issues.add(review(target, "The table " + target.name() + " (identifier " + id + ") detached by sqlapp is now "
						+ describe(state) + "; it is not archived or dropped"));
				continue;
			}
			if (archiveSchema != null && !inArchive) {
				archiveCandidates.add(table);
			} else if (expiry.drop() != null) {
				if (table.detachedAt() == null) {
					issues.add(new PartitionPlanIssue(Severity.WARNING, Code.DROP_TIME_UNKNOWN, target.name(), null,
							"The record of " + target.name() + " has no detach time, so it is not dropped"));
				} else if (isDue(table.detachedAt(), expiry.drop(), policy.timeZone(), now)) {
					dropCandidates.add(table);
				}
			}
		}
		Set<PartitionOperation> supported = ddlFactory == null ? Set.of() : ddlFactory.supportedOperations();
		boolean archiveStopped = false;
		List<Operation> archives = new ArrayList<>();
		int archiveDeferred = 0;
		if (!archiveCandidates.isEmpty()) {
			if (!supported.contains(PartitionOperation.ARCHIVE_TABLE)) {
				archiveStopped = true;
				issues.add(error(Code.UNSUPPORTED_OPERATION, null, "The dialect cannot archive detached tables"));
			} else {
				int limit = expiry.archive().maxPerRun();
				for (DetachedTable table : archiveCandidates) {
					if (archives.size() >= limit) {
						archiveDeferred++;
						continue;
					}
					ArchiveCheck check = support.checkArchive(connection, table.target().id(), archiveSchema);
					if (!check.schemaExists()) {
						archiveStopped = true;
						archives.clear();
						archiveDeferred = 0;
						issues.add(error(Code.ARCHIVE_SCHEMA_MISSING, null,
								"The archive schema " + archiveSchema + " does not exist; nothing is archived"));
						break;
					}
					if (!check.conflicts().isEmpty()) {
						archiveStopped = true;
						issues.add(error(Code.ARCHIVE_NAME_IN_USE, table.target().name(),
								"Names that moving " + table.target().name() + " takes along are used in the schema "
										+ archiveSchema + ": " + check.conflicts()));
						continue;
					}
					archives.add(operation(PartitionExpiry.Action.ARCHIVE, archives.size() + 1, table, archiveSchema,
							ddlFactory));
				}
			}
		}
		boolean dropStopped = false;
		List<Operation> drops = new ArrayList<>();
		int dropDeferred = 0;
		if (!dropCandidates.isEmpty()) {
			if (!supported.contains(PartitionOperation.DROP_TABLE)) {
				dropStopped = true;
				issues.add(error(Code.UNSUPPORTED_OPERATION, null, "The dialect cannot drop detached tables"));
			} else {
				int limit = expiry.drop().maxPerRun();
				for (DetachedTable table : dropCandidates) {
					if (drops.size() >= limit) {
						dropDeferred++;
						continue;
					}
					TableState state = states.get(table.target().id());
					drops.add(operation(PartitionExpiry.Action.DROP, drops.size() + 1, table, state.schemaName(),
							ddlFactory));
				}
			}
		}
		return new Plan(archives, drops, archiveDeferred, dropDeferred, issues, archiveStopped, dropStopped);
	}

	private static Operation operation(PartitionExpiry.Action action, int order, DetachedTable table, String schema,
			PartitionDdlFactory ddlFactory) {
		PartitionRunRecorder.DetachTarget target = table.target();
		String current = action == PartitionExpiry.Action.ARCHIVE ? target.schemaName() : schema;
		Table sqlTable = new Table(target.name());
		sqlTable.setSchemaName(current);
		List<SqlOperation> sql = action == PartitionExpiry.Action.ARCHIVE ? ddlFactory.archiveTable(sqlTable, schema)
				: ddlFactory.dropTable(sqlTable);
		return new Operation(action, order, target.id(), current, target.name(),
				action == PartitionExpiry.Action.ARCHIVE ? schema : null, target.schemaName(), target.lower(),
				target.upper(), table.detachedAt(), sql, table.source());
	}

	/** Oldest detach first; a table without a detach time last; then bound, schema and name. */
	private static List<DetachedTable> sorted(java.util.Collection<DetachedTable> tables) {
		List<DetachedTable> result = new ArrayList<>(tables);
		result.sort(Comparator
				.comparing(DetachedTable::detachedAt, Comparator.nullsLast(Comparator.naturalOrder()))
				.thenComparing(t -> String.valueOf(t.target().upper()))
				.thenComparing(t -> String.valueOf(t.target().schemaName()))
				.thenComparing(t -> t.target().name()));
		return result;
	}

	/**
	 * @return {@code true} when the drop delay, counted in the policy time zone
	 *         from the detach, has passed
	 */
	static boolean isDue(Instant detachedAt, PartitionExpiry.Drop drop, ZoneId zone, Instant now) {
		return !detachedAt.atZone(zone).plus(drop.after()).toInstant().isAfter(now);
	}

	private static String describe(TableState state) {
		StringBuilder builder = new StringBuilder(PartitionMaintenance.qualified(state.schemaName(), state.name()));
		if (!state.ordinary()) {
			builder.append(", not an ordinary table");
		}
		if (state.partition()) {
			builder.append(", a partition");
		}
		if (state.inheritance()) {
			builder.append(", in an inheritance tree");
		}
		return builder.toString();
	}

	private static PartitionPlanIssue review(PartitionRunRecorder.DetachTarget target, String message) {
		return new PartitionPlanIssue(Severity.WARNING, Code.RETIRE_NEEDS_REVIEW, target.name(), null, message);
	}

	private static PartitionPlanIssue error(Code code, String name, String message) {
		return new PartitionPlanIssue(Severity.ERROR, code, name, null, message);
	}
}
