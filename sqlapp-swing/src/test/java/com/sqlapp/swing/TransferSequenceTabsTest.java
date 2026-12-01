/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.swing;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigInteger;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.swing.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.command.migration.transfer.*;
import com.sqlapp.jdbc.bulk.GeneratedKeyCounters;

class TransferSequenceTabsTest {
	private static final String HASH = "sha256:" + "a".repeat(64);

	private static List<TransferSequence> sequences() {
		return List.of(
				new TransferSequence("orders", "public", "order_seq", TransferSequence.Action.CREATE, BigInteger.ONE,
						BigInteger.valueOf(105),
						List.of(new TransferSequence.SequenceColumn("orders", "orders", "id"),
								new TransferSequence.SequenceColumn("archive", "orders_archive", "id"))),
				new TransferSequence("items", "public", "item_seq", TransferSequence.Action.USE_EXISTING,
						BigInteger.TEN, null, List.of(new TransferSequence.SequenceColumn("items", "items", "id")),
						List.of("INCREMENT BY 1 (source 10)", "CYCLE (source NO CYCLE)")));
	}

	private static GeneratedKeyCounters.Result counter(String table, String column, GeneratedKeyCounters.Action action,
			long next) {
		return new GeneratedKeyCounters.Result(table, column, action, BigInteger.ONE, BigInteger.valueOf(next),
				List.of());
	}

	@Test
	void rowsJoinThePlanWithSynchronizationResults() {
		var rows = TransferSequenceTabs.rows(sequences(),
				List.of(counter("public.order_seq", "", GeneratedKeyCounters.Action.RESTARTED, 501),
						counter("public.other_seq", "", GeneratedKeyCounters.Action.NO_GENERATOR, 0)));
		assertEquals(List.of("public.order_seq", "Create", "1", "105", "orders.id, orders_archive.id",
				"Raised past copied keys", "501", ""), rows.get(0));
		assertEquals(List.of("public.item_seq", "Use existing (differs)", "10", "", "items.id", "", "",
				"INCREMENT BY 1 (source 10); CYCLE (source NO CYCLE)"), rows.get(1));
		assertEquals("Sequence not found", rows.get(2).get(5));
		assertEquals(3, rows.size());
	}

	@Test
	void tabAppearsForReviewsAndImportResultsOnly() throws Exception {
		var plan = new TransferSchemaPreparation.Plan(HASH, List.of(), List.of(), List.of(), List.of(), sequences());
		var reviewed = new FileTransferDesktopService.Reviewed(
				new TransferFileImportService.Review(Path.of("manifest.yaml"), "hash", null, "hash", plan), null);
		var imported = new TransferFileImportService.Outcome(HASH, HASH, TransferJobExecutionService.Phase.COMPLETE,
				null, false, Map.of(), Map.of(), null, null, null, null, null,
				List.of(counter("public.order_seq", "", GeneratedKeyCounters.Action.ALREADY_SAFE, 105),
						counter("orders", "id", GeneratedKeyCounters.Action.RESTARTED, 9)));
		SwingUtilities.invokeAndWait(() -> {
			var tabs = new JTabbedPane();
			var view = new TransferSequenceTabs();
			view.show(tabs, reviewed);
			assertEquals("Sequences (1 differ / 1 to create / 2)", tabs.getTitleAt(0));
			var panel = (ReportDetailTablePanel) tabs.getComponentAt(0);
			assertEquals(2, panel.table.getRowCount());
			assertFalse(panel.table.isCellEditable(0, 0));
			view.show(tabs, imported);
			assertEquals(1, tabs.getTabCount());
			assertEquals("Sequences (1)", tabs.getTitleAt(0));
			assertEquals("Already past copied keys",
					((ReportDetailTablePanel) tabs.getComponentAt(0)).table.getValueAt(0, 5));
			view.show(tabs, new Object());
			assertEquals(0, tabs.getTabCount());
			view.show(tabs,
					new FileTransferDesktopService.Reviewed(
							new TransferFileImportService.Review(Path.of("manifest.yaml"), "hash", null, "hash",
									new TransferSchemaPreparation.Plan(HASH, List.of(), List.of())),
							null));
			assertEquals(0, tabs.getTabCount());
		});
	}

	@Test
	void warningsAndSummaryExplainSequencesAndIndexTypes() {
		var outcome = new TransferFileImportService.Outcome(HASH, HASH, TransferJobExecutionService.Phase.COMPLETE,
				null, false, Map.of(), Map.of(), null, null,
				new TransferSchemaPreparation.Progress(List.of(), 0, null,
						List.of(TransferSchemaChangeChecks.SEQUENCE_EXISTING + " Target sequence 'item_seq' fixture",
								TransferSchemaChangeChecks.INDEX_TYPE + " Table 'orders': fixture")));
		var rows = TransferWarningTabs.rows(outcome);
		assertEquals(List.of("Target / Sequences", "Target / Index types"), rows.stream().map(List::getFirst).toList());
		assertTrue(rows.get(0).get(4).contains("raised past the copied keys"));
		assertTrue(rows.get(1).get(4).contains("default type"));
		var text = new StringBuilder();
		TransferSequenceNotice.append(text, sequences());
		assertTrue(text.toString().contains("1 to create, 1 existing"), text.toString());
		var none = new StringBuilder("x");
		TransferSequenceNotice.append(none, List.of());
		assertEquals("x", none.toString());
	}
}
