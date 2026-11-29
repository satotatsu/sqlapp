/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.swing;

import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import javax.swing.JTabbedPane;
import com.sqlapp.data.db.command.migration.transfer.*;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration;

/**
 * Recorded column DEFAULT conversions from the shared planner; read-only.
 */
final class TransferDefaultConversionTabs {
	static final String OPEN = "Open";
	static final String REVIEW = "Review";
	static final String OK = "OK";

	private ReportDetailTablePanel panel;

	private record StatusChoice(String status, long count) {
		@Override
		public String toString() {
			return (status == null ? "All defaults" : status) + " (" + count + ")";
		}
	}

	javax.swing.JComboBox<StatusChoice> statusSelector;

	void clear(JTabbedPane tabs) {
		if (panel != null)
			tabs.remove(panel);
		panel = null;
		statusSelector = null;
	}

	void show(JTabbedPane tabs, Object value) {
		clear(tabs);
		final TransferSchemaPreparation.Plan plan = plan(value);
		if (plan == null || plan.defaults().isEmpty())
			return;
		final var rows = rows(plan);
		panel = new ReportDetailTablePanel(new ReportReviewService.DetailTable("Column defaults",
				"Recorded DEFAULT conversion for the planned target SQL. Open: omitted from the target and to be corrected or accepted before cutover. Review: translated with differences or set by an override. Copied rows always supply these columns.",
				List.of("Status", "Task", "Table", "Column", "Outcome", "Source DEFAULT", "Target DEFAULT",
						"Differences", "Copy impact", "Findings"),
				rows));
		panel.table.setAutoResizeMode(javax.swing.JTable.AUTO_RESIZE_LAST_COLUMN);
		final int[] widths = { 70, 120, 140, 120, 160, 200, 200, 180, 110, 360 };
		for (int column = 0; column < widths.length; column++) {
			panel.table.getColumnModel().getColumn(column).setPreferredWidth(widths[column]);
			panel.table.getColumnModel().getColumn(column).setWidth(widths[column]);
		}
		statusSelector = new javax.swing.JComboBox<>();
		statusSelector.addItem(new StatusChoice(null, rows.size()));
		final var counts = rows.stream().collect(Collectors.groupingBy(row -> row.getFirst(), Collectors.counting()));
		for (final var status : List.of(OPEN, REVIEW, OK))
			if (counts.containsKey(status))
				statusSelector.addItem(new StatusChoice(status, counts.get(status)));
		statusSelector.setToolTipText("Filter the recorded report only. This does not change the planned SQL.");
		final var label = new javax.swing.JLabel("Status");
		label.setLabelFor(statusSelector);
		final var controls = new javax.swing.JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT));
		controls.add(label);
		controls.add(statusSelector);
		panel.setScopeControls(controls);
		final var currentPanel = panel;
		final var currentSelector = statusSelector;
		statusSelector.addActionListener(event -> {
			if (panel != currentPanel || statusSelector != currentSelector)
				return;
			panel.setExactFilter(0, ((StatusChoice) currentSelector.getSelectedItem()).status());
		});
		final long open = counts.getOrDefault(OPEN, 0L);
		tabs.addTab("Column defaults (" + (open > 0 ? open + " open / " : "") + rows.size() + ")", panel);
	}

	static TransferSchemaPreparation.Plan plan(Object value) {
		if (value instanceof DirectTransferDesktopService.Reviewed review)
			return review.review().prepared().schemaPreparation();
		if (value instanceof DirectTransferDesktopService.Executed execution)
			return execution.outcome().prepared().schemaPreparation();
		if (value instanceof FileTransferDesktopService.Reviewed review)
			return review.review().schemaPreparation();
		return null;
	}

	static List<List<String>> rows(TransferSchemaPreparation.Plan plan) {
		return plan.defaults().stream().map(conversion -> List.of(status(conversion), conversion.taskId(),
				conversion.table(), conversion.column(), outcomeLabel(conversion.outcome()),
				Objects.toString(conversion.sourceExpression(), ""),
				conversion.targetExpression() == null ? "(omitted)" : conversion.targetExpression(),
				conversion.differences().stream().map(Enum::name).collect(Collectors.joining(", ")),
				impactLabel(conversion.transferImpact()),
				conversion.diagnostics().stream().map(
						diagnostic -> diagnostic.severity() + " " + diagnostic.code() + ": " + diagnostic.message())
						.collect(Collectors.joining("\n"))))
				.toList();
	}

	static String status(TransferDefaultConversion conversion) {
		if (conversion.isOpen())
			return OPEN;
		return switch (conversion.outcome()) {
		case CONVERTED_APPROXIMATE, REPLACED, REMOVED -> REVIEW;
		default -> conversion.differences().isEmpty() ? OK : REVIEW;
		};
	}

	private static String outcomeLabel(DefaultValueMigration.Outcome outcome) {
		return switch (outcome) {
		case NO_DEFAULT -> "No default";
		case PRESERVED -> "Preserved (same product)";
		case CONVERTED_EXACT -> "Converted";
		case CONVERTED_APPROXIMATE -> "Converted (approximate)";
		case REPLACED -> "Replaced by override";
		case REMOVED -> "Removed by override";
		case GENERATOR -> "Generator (identity)";
		case REQUIRES_ACTION -> "Requires action";
		};
	}

	private static String impactLabel(TransferDefaultConversion.TransferImpact impact) {
		return switch (impact) {
		case NOT_APPLICABLE -> "Schema only";
		case INDEPENDENT -> "Not used by copy";
		case REQUIRES_DEFAULT -> "Copy relies on it";
		};
	}
}
