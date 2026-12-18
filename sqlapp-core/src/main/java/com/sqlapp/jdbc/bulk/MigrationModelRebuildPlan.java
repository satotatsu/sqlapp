/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import java.util.List;

/** Read-only explanation and safety checks shared by structural model rebuilds. */
public record MigrationModelRebuildPlan(String relation, List<String> dependentViews,
		List<String> losses, List<String> refusals) {
	public MigrationModelRebuildPlan {
		java.util.Objects.requireNonNull(relation);
		dependentViews = List.copyOf(dependentViews);
		losses = List.copyOf(losses);
		refusals = List.copyOf(refusals);
	}

	public void requireAllowed() {
		if (!refusals.isEmpty())
			throw new IllegalArgumentException("Structural rebuild of " + relation
					+ " is refused; nothing was changed:" + refusals.stream()
							.map(reason -> System.lineSeparator() + "  " + reason)
							.collect(java.util.stream.Collectors.joining()));
	}

	public String describe(String reason) {
		return "rebuild " + relation + " (" + reason + "); recreates views " + dependentViews
				+ "; loses " + (losses.isEmpty() ? "nothing sqlapp knows of" : losses.toString());
	}
}
