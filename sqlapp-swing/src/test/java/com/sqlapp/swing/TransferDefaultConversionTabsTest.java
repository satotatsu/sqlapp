/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.swing;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.swing.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.command.migration.schema.MigrationPlan.DatabaseIdentity;
import com.sqlapp.data.db.command.migration.transfer.*;
import com.sqlapp.data.db.dialect.MigrationDiagnostic;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration;

class TransferDefaultConversionTabsTest {
	private static TransferDefaultConversion conversion(String column, DefaultValueMigration.Outcome outcome,
			String source, String target, List<DefaultValueMigration.Difference> differences,
			List<MigrationDiagnostic> diagnostics) {
		return new TransferDefaultConversion("orders", "ORDERS", column, outcome, source, target, differences,
				DefaultValueMigration.Verification.STATICALLY_CHECKED,
				TransferDefaultConversion.TransferImpact.INDEPENDENT, diagnostics);
	}

	private static TransferSchemaPreparation.Plan plan() {
		return new TransferSchemaPreparation.Plan("hash", List.of(), List.of(), List.of(),
				List.of(conversion("CREATED", DefaultValueMigration.Outcome.CONVERTED_EXACT, "getdate()",
						"LOCALTIMESTAMP", List.of(), List.of()),
						conversion("UPDATED", DefaultValueMigration.Outcome.CONVERTED_APPROXIMATE, "sysdatetime()",
								"LOCALTIMESTAMP(3)", List.of(DefaultValueMigration.Difference.PRECISION),
								List.of(new MigrationDiagnostic(MigrationDiagnostic.Severity.INFO, "PRECISION",
										"Fractional seconds 7 -> 3"))),
						conversion("CODE", DefaultValueMigration.Outcome.REQUIRES_ACTION, "dbo.next_code()", null,
								List.of(), List.of(new MigrationDiagnostic(MigrationDiagnostic.Severity.UNRESOLVED,
										"DEFAULT_UNRECOGNIZED", "Unrecognized function dbo.next_code")))));
	}

	@Test
	void rowsClassifyOpenReviewAndOkWithoutChangingThePlan() {
		var rows = TransferDefaultConversionTabs.rows(plan());
		assertEquals(List.of("OK", "Review", "Open"), rows.stream().map(List::getFirst).toList());
		assertEquals(
				List.of("Open", "orders", "ORDERS", "CODE", "Requires action", "dbo.next_code()", "(omitted)", "", "",
						"Not used by copy", "UNRESOLVED DEFAULT_UNRECOGNIZED: Unrecognized function dbo.next_code"),
				rows.get(2));
		assertEquals("PRECISION", rows.get(1).get(8));
		assertEquals("Converted (approximate)", rows.get(1).get(4));
	}

	@Test
	void tabShowsOpenCountFiltersByStatusAndClearsStaleEvidence() throws Exception {
		SwingUtilities.invokeAndWait(() -> {
			var tabs = new JTabbedPane();
			tabs.addTab("Summary", new JPanel());
			var view = new TransferDefaultConversionTabs();
			var review = new TransferFileImportService.Review(Path.of("manifest.yaml"), "hash",
					new DatabaseIdentity("PostgreSQL", "17", "hash"), "hash", plan());
			view.show(tabs, new FileTransferDesktopService.Reviewed(review, null));
			assertEquals("Column defaults (1 open / 3)", tabs.getTitleAt(1));
			var panel = (ReportDetailTablePanel) tabs.getComponentAt(1);
			assertEquals(4, view.statusSelector.getItemCount());
			assertEquals("All defaults (3)", String.valueOf((Object) view.statusSelector.getItemAt(0)));
			view.statusSelector.setSelectedIndex(1);
			assertEquals(1, panel.table.getRowCount());
			assertEquals("CODE", panel.table.getValueAt(0, 3));
			view.statusSelector.setSelectedIndex(0);
			assertEquals(3, panel.table.getRowCount());
			assertFalse(panel.table.isCellEditable(0, 6));
			var old = view.statusSelector;
			view.clear(tabs);
			old.setSelectedIndex(1);
			assertNull(view.statusSelector);
			assertEquals(1, tabs.getTabCount());
			view.show(tabs, new Object());
			assertEquals(1, tabs.getTabCount());
			view.show(tabs,
					new FileTransferDesktopService.Reviewed(
							new TransferFileImportService.Review(Path.of("manifest.yaml"), "hash", null, "hash",
									new TransferSchemaPreparation.Plan("hash", List.of(), List.of())),
							null));
			assertEquals(1, tabs.getTabCount());
		});
	}

	@Test
	void warningsAndSummaryExplainOpenAndConvertedDefaults() {
		String hash = "sha256:" + "a".repeat(64);
		var outcome = new TransferFileImportService.Outcome(hash, hash, TransferJobExecutionService.Phase.COMPLETE,
				null, false, Map.of(), Map.of(), null, null,
				new TransferSchemaPreparation.Progress(List.of(), 0, null,
						List.of(TransferSchemaChangeChecks.DEFAULT_UNRESOLVED
								+ " UNRESOLVED DEFAULT_UNRECOGNIZED fixture",
								TransferSchemaChangeChecks.DEFAULT_CONVERTED + " WARNING TIME_BASIS fixture")));
		var rows = TransferWarningTabs.rows(outcome);
		assertEquals(List.of("Target / Column defaults", "Target / Converted defaults"),
				rows.stream().map(List::getFirst).toList());
		assertTrue(rows.getFirst().get(4).contains("defaultConversion.columns"));
		assertTrue(rows.getFirst().get(4).contains("transfer is unaffected"));
		var text = FileTransferSummary.text(outcome);
		assertTrue(text.contains("Column DEFAULT findings: 1 open, 1 converted with notes."));
		assertTrue(text.contains("before cutover"));
		var none = new StringBuilder("Existing");
		TransferDefaultConversionNotice.append(none, List.of("[OTHER] DEFAULT text"));
		assertEquals("Existing", none.toString());
		var converted = new StringBuilder();
		TransferDefaultConversionNotice.append(converted,
				List.of(TransferSchemaChangeChecks.DEFAULT_CONVERTED + " INFO PRECISION fixture"));
		assertTrue(converted.toString().contains("0 open, 1 converted"));
		assertFalse(converted.toString().contains("omitted"));
	}

	@Test
	void reviewedDirectTransferOffersColumnDecisions(@org.junit.jupiter.api.io.TempDir Path directory)
			throws Exception {
		final String hash = "sha256:" + "a".repeat(64);
		final var withheld = new TransferDefaultConversion("orders", "ORDERS", "CREATED",
				DefaultValueMigration.Outcome.REQUIRES_ACTION, "getdate()", null,
				List.of(DefaultValueMigration.Difference.TIME_BASIS),
				DefaultValueMigration.Verification.STATICALLY_CHECKED,
				TransferDefaultConversion.TransferImpact.INDEPENDENT,
				List.of(new MigrationDiagnostic(MigrationDiagnostic.Severity.UNRESOLVED, "DEFAULT_CANDIDATE_WITHHELD",
						"candidate LOCALTIMESTAMP")),
				"LOCALTIMESTAMP");
		final var unknown = plan().defaults().get(2);
		final var schema = new TransferSchemaPreparation.Plan(hash, List.of(), List.of(), List.of(),
				List.of(withheld, unknown));
		final var cfg = new TransferJobConfiguration("source", "target", List.of("PUBLIC.ORDERS"),
				TransferJobConfiguration.SchemaMode.CREATE_MISSING);
		final var job = new TransferJobConfigurationIO.Snapshot(directory.resolve("transfer.yaml"), "formatVersion: 1",
				hash, cfg);
		final var prepared = new TransferJobPreparationService.Prepared(directory, job,
				directory.resolve("source-schema.xml"), null, hash, List.of("orders"), List.of(), schema);
		final var reviewed = new DirectTransferDesktopService.Reviewed(new TransferJobExecutionService.Review(
				job.file(), prepared, new DatabaseIdentity("Microsoft SQL Server", "16", hash),
				new DatabaseIdentity("PostgreSQL", "17", hash)), directory.resolve("transfer-review.json"));
		final var decisions = new java.util.ArrayList<List<String>>();
		SwingUtilities.invokeAndWait(() -> {
			final var tabs = new JTabbedPane();
			final var view = new TransferDefaultConversionTabs();
			view.show(tabs, reviewed);
			assertNull(view.useCandidate, "read-only without a decision sink");
			view.setDecisions(
					(table, column, replace) -> decisions.add(java.util.Arrays.asList(table, column, replace)));
			view.prompt = (owner, initial) -> initial + " -- edited";
			view.show(tabs, reviewed);
			final var panel = (ReportDetailTablePanel) tabs.getComponentAt(0);
			assertEquals("LOCALTIMESTAMP", panel.table.getValueAt(0, 7));
			assertFalse(view.useCandidate.isEnabled());
			assertFalse(view.remove.isEnabled());
			panel.table.setRowSelectionInterval(0, 0);
			assertTrue(view.useCandidate.isEnabled());
			view.useCandidate.doClick(0);
			view.replace.doClick(0);
			panel.table.setRowSelectionInterval(1, 1);
			assertFalse(view.useCandidate.isEnabled());
			view.replace.doClick(0);
			view.remove.doClick(0);
			view.prompt = (owner, initial) -> null;
			view.replace.doClick(0);
			view.show(tabs, new FileTransferDesktopService.Reviewed(
					new TransferFileImportService.Review(Path.of("manifest.yaml"), "hash", null, "hash", plan()),
					null));
			assertNull(view.useCandidate, "file imports keep the report read-only");
		});
		assertEquals(List.of(List.of("ORDERS", "CREATED", "LOCALTIMESTAMP"),
				List.of("ORDERS", "CREATED", "LOCALTIMESTAMP -- edited"),
				List.of("ORDERS", "CODE", "dbo.next_code() -- edited"),
				java.util.Arrays.asList("ORDERS", "CODE", null)), decisions);
	}
}
