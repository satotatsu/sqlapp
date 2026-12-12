/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import java.util.List;
import java.util.Objects;

import com.sqlapp.data.diagnostics.LiveDataCheck;

/**
 * Live-data part of a {@link DdlRiskResult}.
 *
 * @param performed  whether a connection was given and the checks ran
 * @param conditions conditions of the check, or {@code null} when not performed
 * @param checks     every executed or skipped check
 */
public record DdlRiskLiveData(boolean performed, Conditions conditions, List<LiveDataCheck> checks) {
	/** No connection was given. */
	public static final DdlRiskLiveData NOT_PERFORMED = new DdlRiskLiveData(false, null, List.of());

	public DdlRiskLiveData {
		checks = List.copyOf(checks);
		if (performed != (conditions != null)) {
			throw new IllegalArgumentException("Conditions are recorded exactly when the checks were performed.");
		}
	}

	/**
	 * Conditions of the check. The JDBC URL and the user name are not recorded.
	 *
	 * @param productName      product name reported by the connection
	 * @param productVersion   product version reported by the connection
	 * @param checkedAt        UTC time the checks started, ISO-8601
	 * @param isolationLevel   transaction isolation level of the connection
	 * @param readOnlyAccepted whether the connection accepted read-only mode
	 * @param warnings         differences from the diagnosed conditions, such as
	 *                         another version
	 */
	public record Conditions(String productName, String productVersion, String checkedAt, String isolationLevel,
			boolean readOnlyAccepted, List<String> warnings) {
		public Conditions {
			Objects.requireNonNull(productName, "productName");
			Objects.requireNonNull(checkedAt, "checkedAt");
			warnings = List.copyOf(warnings);
		}
	}
}
