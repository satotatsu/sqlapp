/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.swing;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.swing.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.sqlapp.data.db.command.migration.transfer.*;

class TransferWarningTabsTest {
	private static final String HASH = "sha256:" + "a".repeat(64);

	private TransferFilePackageIO.Snapshot snapshot() {
		return new TransferFilePackageIO.Snapshot(Path.of("manifest.json"), HASH, new TransferFilePackageIO.Manifest(1,
				HASH, HASH, new TransferJobConfiguration.FileTransfer("packages", null, null, "__NULL__"),
				List.of(new TransferFilePackageIO.TableFile("customers", null, "PUBLIC", "CUSTOMERS", List.of("ID"),
						"table-1.csv", 0, 0, HASH)),
				List.of(new TransferFilePackageIO.Warning("customers", "ID", "Review precision\nFull detail"))));
	}

	private FileTransferDesktopService.Reviewed review(String manifestFingerprint, String planFingerprint) {
		return new FileTransferDesktopService.Reviewed(
				new TransferFileImportService.Review(snapshot().file(), manifestFingerprint, null, planFingerprint),
				snapshot().manifest());
	}

	@ParameterizedTest
	@ValueSource(strings = { "COMPLETE", "COPY", "VERIFICATION" })
	void importResultsRetainMatchingExportWarningsWithOriginalOriginAndDuplicates(String phase) {
		var outcome = new TransferFileImportService.Outcome(HASH, HASH,
				TransferJobExecutionService.Phase.valueOf(phase), null, true, Map.of(), Map.of(), null, null,
				new TransferSchemaPreparation.Progress(List.of(), 0, null,
						List.of("Target warning", "Target warning")));
		var rows = TransferWarningTabs.rows(outcome, review(HASH, HASH));
		assertEquals(3, rows.size());
		assertEquals(List.of("Package export", "customers", "ID", "Review precision\nFull detail"),
				rows.getFirst().subList(0, 4));
		assertEquals(rows.get(1), rows.get(2));
		assertEquals(2, TransferWarningTabs.rows(outcome).size());
		assertEquals(2, TransferWarningTabs.rows(outcome, review("other", HASH)).size());
		assertEquals(2, TransferWarningTabs.rows(outcome, review(HASH, "other")).size());
		assertEquals(2, TransferWarningTabs
				.rows(outcome,
						new FileTransferDesktopService.Reviewed(
								new TransferFileImportService.Review(Path.of("missing.json"), HASH, null, HASH), null))
				.size());
	}

	@Test
	void fileInsertGuidanceExplainsPermittedImportAndDoesNotParseOrdinaryMessages() {
		var packageWarning = new TransferFilePackageIO.Manifest(1, HASH, HASH, snapshot().manifest().files(),
				snapshot().manifest().tables(),
				List.of(new TransferFilePackageIO.Warning("customers", "ID", "[FILE_FULL_SCAN_INSERT] fixture")));
		var outcome = new TransferFileImportService.Outcome(HASH, HASH, TransferJobExecutionService.Phase.COMPLETE,
				null, true, Map.of(), Map.of(), null, null,
				new TransferSchemaPreparation.Progress(List.of(), 0, null, List.of("[FILE_FULL_SCAN_INSERT] fixture",
						"This file INSERT mentions customers without a stable code")));
		var prior = new FileTransferDesktopService.Reviewed(review(HASH, HASH).review(), packageWarning);
		var rows = TransferWarningTabs.rows(outcome, prior);
		assertEquals(List.of("Package export / File INSERT", "Import / File INSERT", "Target compatibility"),
				rows.stream().map(row -> row.getFirst()).toList());
		assertTrue(rows.getFirst().get(4).contains("WARN permits this route"));
		assertTrue(rows.get(1).get(4).contains("ERROR stops target review before writes"));
		assertTrue(rows.get(1).get(4).contains("hash positions are not source row numbers"));
		assertEquals("", rows.get(1).get(1));
	}

	@Test
	void categoryAndTaskFiltersCombineWithLiteralSearchAndClearWithoutChangingEvidence() throws Exception {
		SwingUtilities.invokeAndWait(() -> {
			var outcome = new TransferFileImportService.Outcome(HASH, HASH, TransferJobExecutionService.Phase.COPY,
					null, true, Map.of(), Map.of(), null, null,
					new TransferSchemaPreparation.Progress(List.of(), 0, null,
							List.of(TransferSchemaChangeChecks.DATA_IMPACT + " fixture", "Other target warning")));
			var warnings = new TransferWarningTabs();
			var tabs = new JTabbedPane();
			warnings.show(tabs, outcome, review(HASH, HASH));
			var panel = (ReportDetailTablePanel) tabs.getComponentAt(0);
			assertEquals(4, warnings.categorySelector.getItemCount());
			assertEquals(3, warnings.taskSelector.getItemCount());
			assertEquals("All categories (3)", warnings.categorySelector.getSelectedItem().toString());
			warnings.categorySelector.setSelectedIndex(1);
			assertEquals(1, panel.table.getRowCount());
			warnings.taskSelector.setSelectedIndex(2);
			assertEquals(0, panel.table.getRowCount());
			warnings.showAll.doClick(0);
			assertEquals(3, panel.table.getRowCount());
			warnings.taskSelector.setSelectedIndex(1);
			assertEquals(1, panel.table.getRowCount());
			panel.filter.setText("Full detail");
			panel.table.moveColumn(1, 4);
			panel.table.setRowSelectionInterval(0, 0);
			assertTrue(panel.selected.getText().contains("Full detail"));
			warnings.showAll.doClick(0);
			assertEquals("", panel.filter.getText());
			assertEquals(3, panel.table.getRowCount());
			assertEquals("All categories (3)", warnings.categorySelector.getSelectedItem().toString());
			var category = warnings.categorySelector;
			var task = warnings.taskSelector;
			var all = warnings.showAll;
			warnings.clear(tabs);
			category.setSelectedIndex(1);
			task.setSelectedIndex(1);
			all.doClick(0);
			assertEquals(0, tabs.getTabCount());
		});
	}

	@Test
	void nameMappingWarningExplainsUnchangedExpressionsAndDraftLimits() {
		var outcome = new TransferFileImportService.Outcome(HASH, HASH, TransferJobExecutionService.Phase.COMPLETE,
				null, false, Map.of(), Map.of(), null, null, new TransferSchemaPreparation.Progress(List.of(), 0, null,
						List.of(TransferSchemaChangeChecks.MAPPING_EXPRESSIONS + " fixture")));
		var row = TransferWarningTabs.rows(outcome).getFirst();
		assertEquals("Target / Name mapping", row.getFirst());
		assertTrue(row.get(4).contains("retain source identifiers verbatim"));
		assertTrue(row.get(4).contains("does not change the reviewed job"));
	}

	@Test
	void emptyStringWarningHasItsOwnCategory() {
		var outcome = new TransferFileImportService.Outcome(HASH, HASH, TransferJobExecutionService.Phase.COMPLETE,
				null, false, Map.of(), Map.of(), null, null, new TransferSchemaPreparation.Progress(List.of(), 0, null,
						List.of("[DATA_EMPTY_STRING] fixture")));
		var row = TransferWarningTabs.rows(outcome).getFirst();
		assertEquals("Source / Empty strings", row.getFirst());
		assertTrue(row.get(4).contains("stores an empty string as NULL"));
	}

	@Test
	void collationWarningHasItsOwnCategory() {
		var outcome = new TransferFileImportService.Outcome(HASH, HASH, TransferJobExecutionService.Phase.COMPLETE,
				null, false, Map.of(), Map.of(), null, null, new TransferSchemaPreparation.Progress(List.of(), 0, null,
						List.of(TransferSchemaChangeChecks.COLLATION + " fixture")));
		var row = TransferWarningTabs.rows(outcome).getFirst();
		assertEquals("Target / Collations", row.getFirst());
		assertTrue(row.get(4).contains("target database default"));
	}

	@Test
	void exportIdentityAndMessageArePreservedWithoutParsing() {
		var row = TransferWarningTabs.rows(snapshot()).getFirst();
		assertEquals(List.of("Package export", "customers", "ID", "Review precision\nFull detail"), row.subList(0, 4));
		assertTrue(row.get(4).contains("before importing"));
	}

	@Test
	void reviewCombinesExportAndTargetWarningsWithoutDroppingDuplicates() {
		var saved = snapshot();
		var review = new FileTransferDesktopService.Reviewed(new TransferFileImportService.Review(saved.file(), HASH,
				new com.sqlapp.data.db.command.migration.schema.MigrationPlan.DatabaseIdentity("DB", "1", HASH), HASH,
				new TransferSchemaPreparation.Plan(HASH, List.of(), List.of("Target warning", "Target warning"))),
				saved.manifest());
		var rows = TransferWarningTabs.rows(review);
		assertEquals(3, rows.size());
		assertEquals("Package export", rows.get(0).get(0));
		assertEquals(List.of("Target compatibility", "", "", "Target warning"), rows.get(1).subList(0, 4));
		assertEquals(rows.get(1), rows.get(2));
	}

	@Test
	void tableSupportsLiteralSearchReadOnlyDetailsAndClearingStaleResults() throws Exception {
		SwingUtilities.invokeAndWait(() -> {
			var tabs = new JTabbedPane();
			tabs.addTab("Summary", new JPanel());
			var warnings = new TransferWarningTabs();
			warnings.show(tabs, snapshot());
			assertEquals("Warnings (1)", tabs.getTitleAt(1));
			var panel = (ReportDetailTablePanel) tabs.getComponentAt(1);
			assertFalse(panel.table.isCellEditable(0, 3));
			panel.filter.setText("precision");
			assertEquals(1, panel.table.getRowCount());
			panel.table.setRowSelectionInterval(0, 0);
			assertTrue(panel.selected.getText().contains("Full detail"));
			assertTrue(panel.selected.getText().contains("Next action:"));
			assertTrue(panel.selected.getText().contains("before importing"));
			panel.filter.setText("no matching warning");
			assertEquals(0, panel.table.getRowCount());
			warnings.clear(tabs);
			assertEquals(1, tabs.getTabCount());
			warnings.show(tabs, new TransferFileImportService.Outcome(HASH, HASH,
					TransferJobExecutionService.Phase.COMPLETE, null, false, Map.of(), Map.of(), null, null));
			assertEquals(1, tabs.getTabCount());
		});
	}

	@Test
	void stableCodesSelectGuidanceWithoutGuessingCategoriesFromEnglishMessages() {
		var warnings = List.of(TransferSchemaChangeChecks.DATA_IMPACT + " fixture",
				TransferSchemaChangeChecks.UNRESOLVED + " fixture", TransferGeneratedKeyChecks.CODE + " fixture",
				TransferSchemaChangeChecks.NAME_ADJUSTMENT + " fixture",
				"Repeated source constraint name without a category code",
				"Column removal and generated keys require manual work", "[FUTURE_WARNING] fixture");
		var outcome = new TransferFileImportService.Outcome(HASH, HASH, TransferJobExecutionService.Phase.COMPLETE,
				null, false, Map.of(), Map.of(), null, null,
				new TransferSchemaPreparation.Progress(List.of(), 0, null, warnings));
		var rows = TransferWarningTabs.rows(outcome);
		assertEquals(List.of("Target / Data impact", "Target / Manual work", "Target / Generated keys",
				"Target / Object names", "Target compatibility", "Target compatibility", "Target compatibility"),
				rows.stream().map(row -> row.getFirst()).toList());
		assertTrue(rows.get(0).get(4).contains("save and review again"));
		assertTrue(rows.get(1).get(4).contains("does not resolve"));
		assertTrue(rows.get(2).get(4).contains("not checked or synchronized"));
		assertTrue(rows.get(3).get(4).contains("source and target names"));
		assertTrue(rows.get(3).get(4).contains("does not confirm SQL execution"));
		assertEquals(warnings, rows.stream().map(row -> row.get(3)).toList());
	}
}
