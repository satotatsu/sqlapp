/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.diagnostics;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * One live-data check of a finding. Only counts are kept: no row values,
 * minimum or maximum values are stored. The evidence of a check is always
 * {@link EvidenceMethod#LIVE_DATA}; the finding itself keeps its static
 * evidence.
 *
 * @param findingId finding that the check verifies
 * @param ruleId    rule of the finding
 * @param changeId  change of the finding
 * @param kind      kind of check, for example NULL_COUNT or DUPLICATE_COUNT
 * @param status    PASSED, FAILED or INDETERMINATE
 * @param counts    measured counts by name, empty when the check did not run
 * @param sql       SQL text that was run, or {@code null} when nothing ran
 * @param reason    explanation of the status
 */
public record LiveDataCheck(String findingId, String ruleId, String changeId, String kind, VerificationStatus status,
		Map<String, Long> counts, String sql, String reason) {
	public LiveDataCheck {
		Objects.requireNonNull(findingId, "findingId");
		Objects.requireNonNull(ruleId, "ruleId");
		Objects.requireNonNull(kind, "kind");
		Objects.requireNonNull(status, "status");
		Objects.requireNonNull(reason, "reason");
		if (status == VerificationStatus.NOT_PERFORMED) {
			throw new IllegalArgumentException("A recorded check is never NOT_PERFORMED: " + findingId + " " + kind);
		}
		counts = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(counts));
	}

	/** @return {@link EvidenceMethod#LIVE_DATA} */
	public EvidenceMethod evidence() {
		return EvidenceMethod.LIVE_DATA;
	}

	/**
	 * Combines statuses: FAILED wins over INDETERMINATE, which wins over PASSED.
	 * An empty input is NOT_PERFORMED.
	 */
	public static VerificationStatus combine(final Iterable<VerificationStatus> statuses) {
		VerificationStatus combined = VerificationStatus.NOT_PERFORMED;
		for (final VerificationStatus status : statuses) {
			if (status == VerificationStatus.FAILED) {
				return VerificationStatus.FAILED;
			}
			if (status == VerificationStatus.INDETERMINATE) {
				combined = VerificationStatus.INDETERMINATE;
			} else if (status == VerificationStatus.PASSED && combined == VerificationStatus.NOT_PERFORMED) {
				combined = VerificationStatus.PASSED;
			}
		}
		return combined;
	}
}
