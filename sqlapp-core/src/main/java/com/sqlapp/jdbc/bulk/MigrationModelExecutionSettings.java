/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import java.time.Duration;
import java.util.Objects;

/**
 * Optional execution settings of a model run. The defaults suit ordinary use;
 * an engine that cannot honour a non-default setting rejects it before any
 * model is changed instead of ignoring it.
 *
 * @param replacement how a compatible existing table is refilled when it is
 *                    rebuilt from all rows
 * @param lockTimeout longest wait for one lock inside the run transaction, or
 *                    null for the engine default
 */
public record MigrationModelExecutionSettings(Replacement replacement, Duration lockTimeout) {

	/** The engine's safe replacement and default lock timeout. */
	public static final MigrationModelExecutionSettings DEFAULT = new MigrationModelExecutionSettings(Replacement.AUTO,
			null);

	/** How the rows of an existing table are replaced; the table itself is kept. */
	public enum Replacement {
		/**
		 * Resolve to the engine's safe default; execution evidence records the resolved
		 * operation.
		 */
		AUTO,
		/**
		 * Fast and reclaims space, but blocks every other access to the table,
		 * including reads through dependent views, until the run ends.
		 */
		TRUNCATE,
		/**
		 * Slower and leaves dead rows to vacuum, but snapshot reads keep seeing the
		 * previous committed rows until the run commits.
		 */
		DELETE
	}

	public MigrationModelExecutionSettings {
		Objects.requireNonNull(replacement, "replacement");
		if (lockTimeout != null && (lockTimeout.isNegative() || lockTimeout.isZero())) {
			throw new IllegalArgumentException("lockTimeout must be positive: " + lockTimeout);
		}
	}

	/** Whether every value is the default. */
	public boolean isDefault() {
		return equals(DEFAULT);
	}
}
