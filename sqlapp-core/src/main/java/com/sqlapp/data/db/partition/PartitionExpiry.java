package com.sqlapp.data.db.partition;

import java.time.Period;
import java.util.Objects;

/**
 * What a policy does with expired partitions. Without it, expired partitions are
 * only reported. An expiry operation also needs to be allowed by the apply
 * ({@link PartitionApplyOptions#allowedExpiryOperations()}).
 *
 * @param action    operation
 * @param mode      how to detach
 * @param maxPerRun most expired partitions of one table to start in one run,
 *                  1 or more; {@code null} means 1. A finish of a pending detach
 *                  counts as one.
 * @param finalizePending {@code true} to finish, before anything else, a
 *                  concurrent detach of this table that sqlapp started and that
 *                  was interrupted: the apply must allow
 *                  {@link Action#FINALIZE} and a start record of the run must
 *                  match the database, the table and the partition
 * @param archive   moves tables that sqlapp detached in earlier runs to another
 *                  schema, or {@code null}; the apply must allow
 *                  {@link Action#ARCHIVE}
 * @param drop      drops tables that sqlapp detached in earlier runs, or
 *                  {@code null}; the apply must allow {@link Action#DROP}. With
 *                  {@code archive}, only archived tables are dropped.
 */
public record PartitionExpiry(Action action, Mode mode, Integer maxPerRun, boolean finalizePending, Archive archive,
		Drop drop) {

	/** Operation on an expired partition. */
	public enum Action {
		/** Detach the partition; it stays as an ordinary table. */
		DETACH,
		/**
		 * Finish a pending concurrent detach with {@code DETACH PARTITION ...
		 * FINALIZE}. Only the apply allows it; a policy asks for it with
		 * {@link PartitionExpiry#finalizePending()}.
		 */
		FINALIZE,
		/**
		 * Move a table that sqlapp detached to the archive schema with
		 * {@code ALTER TABLE ... SET SCHEMA}. Only the apply allows it; a policy asks
		 * for it with {@link PartitionExpiry#archive()}.
		 */
		ARCHIVE,
		/**
		 * Drop a table that sqlapp detached with {@code DROP TABLE ... RESTRICT}. Only
		 * the apply allows it; a policy asks for it with {@link PartitionExpiry#drop()}.
		 */
		DROP
	}

	/**
	 * Moves detached tables to another schema.
	 *
	 * @param schemaName schema to move them to; it must exist
	 * @param maxPerRun  most tables of one partitioned table to move in one run, 1
	 *                   or more; {@code null} means 1
	 */
	public record Archive(String schemaName, Integer maxPerRun) {
		public Archive {
			if (schemaName == null || schemaName.isBlank()) {
				throw new IllegalArgumentException("The archive schema is required");
			}
			maxPerRun = limit(maxPerRun);
		}
	}

	/**
	 * Drops detached tables.
	 *
	 * @param after     time from the detach, as sqlapp first confirmed it, to the
	 *                  drop: a positive number of days or of months
	 * @param maxPerRun most tables of one partitioned table to drop in one run, 1
	 *                  or more; {@code null} means 1
	 */
	public record Drop(Period after, Integer maxPerRun) {
		public Drop {
			Objects.requireNonNull(after, "after");
			boolean days = after.getYears() == 0 && after.getMonths() == 0 && after.getDays() > 0;
			boolean months = after.getYears() == 0 && after.getDays() == 0 && after.getMonths() > 0;
			if (!days && !months) {
				throw new IllegalArgumentException("drop.after must be a positive number of days or of months: " + after);
			}
			maxPerRun = limit(maxPerRun);
		}
	}

	private static int limit(Integer value) {
		if (value == null) {
			return DEFAULT_MAX_PER_RUN;
		}
		if (value < 1) {
			throw new IllegalArgumentException("maxPerRun must be 1 or more: " + value);
		}
		return value;
	}

	/** How a partition is detached. */
	public enum Mode {
		/** {@code DETACH PARTITION} in a transaction. */
		NORMAL,
		/**
		 * {@code DETACH PARTITION ... CONCURRENTLY}, outside a transaction
		 * (PostgreSQL 14 or later). It is not used while the table has a default
		 * partition, and it never falls back to {@link #NORMAL}. An interrupted
		 * detach stays pending and needs {@code FINALIZE}.
		 */
		CONCURRENTLY
	}

	/** Default of {@link #maxPerRun()}. */
	public static final int DEFAULT_MAX_PER_RUN = 1;

	/** @return the mode of the DDL */
	public PartitionDdlFactory.DetachMode detachMode() {
		return mode == Mode.CONCURRENTLY ? PartitionDdlFactory.DetachMode.CONCURRENTLY
				: PartitionDdlFactory.DetachMode.NORMAL;
	}

	/**
	 * An expiry that does not finish pending detaches.
	 */
	public PartitionExpiry(Action action, Mode mode, Integer maxPerRun) {
		this(action, mode, maxPerRun, false);
	}

	/**
	 * An expiry that neither archives nor drops.
	 */
	public PartitionExpiry(Action action, Mode mode, Integer maxPerRun, boolean finalizePending) {
		this(action, mode, maxPerRun, finalizePending, null, null);
	}

	/**
	 * @return {@code true} when detached tables are archived or dropped
	 */
	public boolean retires() {
		return archive != null || drop != null;
	}

	public PartitionExpiry {
		Objects.requireNonNull(action, "action");
		if (action != Action.DETACH) {
			throw new IllegalArgumentException("The action of a policy must be DETACH: " + action);
		}
		Objects.requireNonNull(mode, "mode");
		if (maxPerRun == null) {
			maxPerRun = DEFAULT_MAX_PER_RUN;
		}
		if (maxPerRun < 1) {
			throw new IllegalArgumentException("maxPerRun must be 1 or more: " + maxPerRun);
		}
	}
}
