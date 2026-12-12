/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import java.time.Instant;
import java.util.Objects;

/**
 * Owner-fenced, expiring right to execute one migration plan.
 *
 * @param jobId           stable identifier of the logical migration job
 * @param planFingerprint fingerprint identifying the exact migration plan
 * @param ownerId         configured identifier of the process or worker holding
 *                        the lease
 * @param acquisitionId   unique fencing token generated for this acquisition
 * @param expiresAt       instant at which another owner may acquire the lease
 */
public record BulkMigrationJobLease(String jobId, String planFingerprint, String ownerId, String acquisitionId,
		Instant expiresAt) {
	public static final int ID_MAX_LENGTH = 256;

	public BulkMigrationJobLease {
		requireId(jobId, "jobId");
		requireId(planFingerprint, "planFingerprint");
		requireId(ownerId, "ownerId");
		requireId(acquisitionId, "acquisitionId");
		if (expiresAt == null) {
			throw new IllegalArgumentException("expiresAt must not be null");
		}
	}

	/** Creates a new acquisition with a generated fencing token. */
	public BulkMigrationJobLease(final String jobId, final String planFingerprint, final String ownerId,
			final Instant expiresAt) {
		this(jobId, planFingerprint, ownerId, java.util.UUID.randomUUID().toString(), expiresAt);
	}

	public boolean isExpiredAt(final Instant instant) {
		if (instant == null) {
			throw new IllegalArgumentException("instant must not be null");
		}
		return !expiresAt.isAfter(instant);
	}

	public BulkMigrationJobLease validateAgainst(final BulkMigrationJobPlan plan) {
		Objects.requireNonNull(plan, "plan").validateUnchanged();
		if (!plan.getJobId().equals(jobId) || !plan.getFingerprint().equals(planFingerprint)) {
			throw new IllegalArgumentException("Migration job lease does not match the migration plan");
		}
		return this;
	}

	private static void requireId(final String value, final String name) {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException(name + " must not be empty");
		}
		if (value.length() > ID_MAX_LENGTH) {
			throw new IllegalArgumentException(name + " must not exceed " + ID_MAX_LENGTH + " characters");
		}
	}
}
