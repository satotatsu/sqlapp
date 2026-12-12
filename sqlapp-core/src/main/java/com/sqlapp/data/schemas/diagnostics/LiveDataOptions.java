/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import java.util.Objects;

import javax.sql.DataSource;

/**
 * Opt-in live-data checks of {@link DdlRiskAnalyzer}. The data source must
 * point at the database that the change will be applied to, in its state
 * before the change. Only read-only counting queries are run; the transaction
 * is rolled back at the end.
 *
 * @param dataSource          connection to the database before the change
 * @param queryTimeoutSeconds query timeout per check, or {@code null} for the
 *                            driver default. A check that times out is
 *                            INDETERMINATE.
 */
public record LiveDataOptions(DataSource dataSource, Integer queryTimeoutSeconds) {
	public LiveDataOptions {
		Objects.requireNonNull(dataSource, "dataSource");
		if (queryTimeoutSeconds != null && queryTimeoutSeconds <= 0) {
			throw new com.sqlapp.data.diagnostics.DiagnosticConfigurationException(
					"queryTimeoutSeconds must be positive: " + queryTimeoutSeconds);
		}
	}

	public static LiveDataOptions of(final DataSource dataSource) {
		return new LiveDataOptions(dataSource, null);
	}
}
