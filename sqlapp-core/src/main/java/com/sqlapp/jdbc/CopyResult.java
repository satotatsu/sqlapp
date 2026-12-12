package com.sqlapp.jdbc;

import java.util.List;

/**
 * Successful COPY count and new server warnings. Affected fields/ignored rows
 * are described by the server notices.
 */
public record CopyResult(long rowCount, List<Warning> warnings) {
	public CopyResult {
		if (rowCount < 0)
			throw new IllegalArgumentException("COPY rowCount must be non-negative.");
		warnings = List.copyOf(warnings);
	}

	public record Warning(String message, String sqlState, int errorCode) {
	}
}
