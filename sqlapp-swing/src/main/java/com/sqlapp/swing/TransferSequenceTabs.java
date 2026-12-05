/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.swing;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import javax.swing.JTabbedPane;
import com.sqlapp.data.db.command.migration.transfer.*;
import com.sqlapp.jdbc.bulk.GeneratedKeyCounters;

/**
 * Sequences that planned column DEFAULTs use, with the synchronization result
 * after a copy; read-only.
 */
final class TransferSequenceTabs {
	private ReportDetailTablePanel panel;

	void clear(JTabbedPane tabs) {
		if (panel != null)
			tabs.remove(panel);
		panel = null;
	}

	void show(JTabbedPane tabs, Object value) {
		clear(tabs);
		final var rows = rows(sequences(value), counters(value));
		if (rows.isEmpty())
			return;
		panel = new ReportDetailTablePanel(new ReportReviewService.DetailTable("Sequences",
				"Sequences that column DEFAULTs use. Create: CREATE SEQUENCE runs before the tables, starting at the source's next value. Use existing: a target sequence of the same name is used as is; Differences lists where its increment, limit or CYCLE differs from the source. After the copy each sequence is raised past the copied keys and the source's next value, never moved back.",
				List.of("Sequence", "Plan", "Increment", "Source next", "Used by", "After copy", "Next value",
						"Differences"),
				rows));
		panel.table.setAutoResizeMode(javax.swing.JTable.AUTO_RESIZE_LAST_COLUMN);
		final int[] widths = { 200, 130, 80, 110, 300, 200, 110, 300 };
		for (int column = 0; column < widths.length; column++) {
			panel.table.getColumnModel().getColumn(column).setPreferredWidth(widths[column]);
			panel.table.getColumnModel().getColumn(column).setWidth(widths[column]);
		}
		final long created = rows.stream().filter(row -> CREATE.equals(row.get(1))).count();
		final long differing = rows.stream().filter(row -> USE_EXISTING_DIFFERS.equals(row.get(1))).count();
		tabs.addTab("Sequences (" + (differing > 0 ? differing + " differ / " : "")
				+ (created > 0 ? created + " to create / " : "") + rows.size() + ")", panel);
	}

	static final String CREATE = "Create";
	static final String USE_EXISTING = "Use existing";
	static final String USE_EXISTING_DIFFERS = "Use existing (differs)";

	static List<TransferSequence> sequences(Object value) {
		final TransferSchemaPreparation.Plan plan = TransferDefaultConversionTabs.plan(value);
		return plan == null ? List.of() : plan.sequences();
	}

	/**
	 * Sequence synchronization results; identity counters (which have a column) are
	 * left out.
	 */
	static List<GeneratedKeyCounters.Result> counters(Object value) {
		final List<GeneratedKeyCounters.Result> all;
		if (value instanceof DirectTransferDesktopService.Executed execution)
			all = execution.outcome().generatedKeyCounters();
		else if (value instanceof TransferFileImportService.Outcome outcome)
			all = outcome.generatedKeyCounters();
		else
			all = List.of();
		return all.stream().filter(result -> result.column() == null || result.column().isEmpty()).toList();
	}

	static List<List<String>> rows(List<TransferSequence> sequences, List<GeneratedKeyCounters.Result> counters) {
		final Map<String, GeneratedKeyCounters.Result> results = new LinkedHashMap<>();
		counters.forEach(result -> results.put(result.table(), result));
		final var rows = new ArrayList<List<String>>();
		for (final TransferSequence sequence : sequences) {
			final String label = label(sequence);
			final var result = results.remove(label);
			rows.add(List.of(label,
					sequence.action() == TransferSequence.Action.CREATE ? CREATE
							: sequence.differences().isEmpty() ? USE_EXISTING : USE_EXISTING_DIFFERS,
					sequence.incrementBy().toString(), Objects.toString(sequence.sourceNext(), ""),
					sequence.columns().stream().map(column -> column.table() + "." + column.column())
							.collect(Collectors.joining(", ")),
					result == null ? "" : actionLabel(result.action()),
					result == null || result.next() == null ? "" : result.next().toString(),
					String.join("; ", sequence.differences())));
		}
		// Results without the plan, such as an import outcome.
		for (final var result : results.values())
			rows.add(List.of(result.table(), "", "", "", "", actionLabel(result.action()),
					result.next() == null ? "" : result.next().toString(), ""));
		return rows;
	}

	static String label(TransferSequence sequence) {
		return (sequence.schema() == null ? "" : sequence.schema() + ".") + sequence.name();
	}

	private static String actionLabel(GeneratedKeyCounters.Action action) {
		return switch (action) {
		case RESTARTED -> "Raised past copied keys";
		case ALREADY_SAFE -> "Already past copied keys";
		case FOLLOWS_INSERTED_KEYS -> "Follows inserted keys";
		case NO_GENERATOR -> "Sequence not found";
		case UNSUPPORTED -> "Not synchronized (unsupported)";
		};
	}
}
