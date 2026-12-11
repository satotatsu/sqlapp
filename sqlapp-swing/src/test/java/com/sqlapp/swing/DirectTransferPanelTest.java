/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.swing;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import javax.swing.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.sqlapp.data.db.command.migration.transfer.*;
import com.sqlapp.data.db.command.migration.schema.MigrationPlan.DatabaseIdentity;

class DirectTransferPanelTest {
	@Test
	void binaryLinkageErrorDuringReviewShowsCallSitesAndRebuildGuidanceWithoutApprovingExecution() throws Exception {
		var ready = new CountDownLatch(1);
		var ref = new AtomicReference<DirectTransferPanel>();
		SwingUtilities.invokeAndWait(() -> {
			var panel = new DirectTransferPanel((action, request, from, to) -> {
				var failure = new IncompatibleClassChangeError("driver-secret jdbc:private password=secret");
				failure.setStackTrace(new StackTraceElement[] {
						new StackTraceElement("com.sqlapp.Example", "review", "Example.java", 123) });
				throw failure;
			}, ignored -> null);
			ref.set(panel);
			configure(panel);
			onEnabled(panel.review, ready);
			panel.review.doClick(0);
		});
		assertTrue(ready.await(5, TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> {
			var panel = ref.get();
			assertTrue(panel.summary.getText().contains("binary-compatible"));
			assertTrue(panel.summary.getText().contains("com.sqlapp.Example.review (line 123)"));
			assertTrue(panel.summary.getText().contains("Project > Clean"));
			assertFalse(panel.summary.getText().contains("driver-secret"));
			assertFalse(panel.execute.isEnabled());
		});
	}

	@Test
	void dataImpactReviewKeepsSqlVisibleButDisablesExecutionUntilPermissionIsSavedAndReviewed() throws Exception {
		var base = reviewed();
		var original = base.review().prepared();
		var configuration = new TransferJobConfiguration(1, "source", "target", List.of("PUBLIC.ITEMS"),
				TransferJobConfiguration.SchemaMode.APPLY_DIFFERENCES, null, null, null, null, null,
				TransferJobConfiguration.DataMode.SCHEMA_ONLY, null);
		var job = new TransferJobConfigurationIO.Snapshot(original.job().file(), "difference", HASH, configuration);
		var warnings = List
				.of(TransferSchemaChangeChecks.DATA_IMPACT + " Column removal requires explicit permission.");
		var schema = new TransferSchemaPreparation.Plan(HASH,
				List.of(new TransferSchemaPreparation.Statement("items", "ALTER TABLE ITEMS DROP COLUMN EXTRA")),
				warnings);
		var prepared = new TransferJobPreparationService.Prepared(directory, job, original.sourceSchemaFile(), null,
				HASH, List.of("items"), warnings, schema);
		var review = new DirectTransferDesktopService.Reviewed(
				new TransferJobExecutionService.Review(job.file(), prepared, base.review().sourceIdentity(),
						base.review().targetIdentity()),
				base.report(), "-- Review before use\nALTER TABLE ITEMS DROP COLUMN EXTRA\n;\n");
		var ready = new CountDownLatch(1);
		var ref = new AtomicReference<DirectTransferPanel>();
		var calls = new AtomicInteger();
		SwingUtilities.invokeAndWait(() -> {
			var panel = new DirectTransferPanel((action, request, from, to) -> {
				calls.incrementAndGet();
				return review;
			}, ignored -> null);
			ref.set(panel);
			configure(panel);
			onEnabled(panel.review, ready);
			panel.review.doClick(0);
		});
		assertTrue(ready.await(5, TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> {
			var panel = ref.get();
			assertFalse(panel.execute.isEnabled());
			assertTrue(panel.schemaDraft.save.isEnabled());
			assertTrue(panel.summary.getText().contains("EXECUTION BLOCKED"));
			assertTrue(panel.summary.getText().contains("CREATE/ALTER/DROP"));
			assertTrue(panel.schemaSql.editor.getText().contains("DROP COLUMN EXTRA"));
			panel.executeReviewed(() -> {
				fail("A blocked plan must not open execution confirmation");
				return true;
			});
			assertEquals(1, calls.get());
			assertTrue(panel.status.getText().contains("Execution blocked"));
		});
	}

	@Test
	void schemaOnlyReviewAndExecutionClearlyExcludeRowCopyAndVerification() throws Exception {
		var base = reviewed();
		var config = new TransferJobConfiguration(1, "source", "target", List.of("PUBLIC.ITEMS"),
				TransferJobConfiguration.SchemaMode.CREATE_MISSING, null, null, null, null, null,
				TransferJobConfiguration.DataMode.SCHEMA_ONLY, null);
		var original = base.review().prepared();
		var saved = new TransferJobConfigurationIO.Snapshot(original.job().file(), "schema-only", HASH, config);
		var prepared = new TransferJobPreparationService.Prepared(directory, saved, original.sourceSchemaFile(), null,
				HASH, original.taskIds(), original.warnings(), original.schemaPreparation());
		var review = new DirectTransferDesktopService.Reviewed(
				new TransferJobExecutionService.Review(saved.file(), prepared, base.review().sourceIdentity(),
						base.review().targetIdentity()),
				base.report(), "-- Review before use\nCREATE TABLE ITEMS(ID INTEGER)\n;\n");
		var outcome = new TransferJobExecutionService.Outcome(prepared, TransferJobExecutionService.Phase.COMPLETE,
				null, null, List.of(), Map.of(), null,
				new TransferSchemaPreparation.Progress(original.schemaPreparation().statements(), 1, null));
		var ref = new AtomicReference<DirectTransferPanel>();
		var ready = new CountDownLatch(1);
		var finished = new CountDownLatch(1);
		var executed = new AtomicBoolean();
		SwingUtilities.invokeAndWait(() -> {
			var panel = new DirectTransferPanel((action, request, from, to) -> {
				if (action == DirectTransferPanel.Action.REVIEW)
					return review;
				executed.set(true);
				return new DirectTransferDesktopService.Executed(outcome, directory.resolve("result.json"),
						review.schemaSqlDraft());
			}, ignored -> null);
			ref.set(panel);
			configure(panel);
			onEnabled(panel.review, ready);
			panel.review.doClick(0);
		});
		assertTrue(ready.await(5, TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> {
			var panel = ref.get();
			assertTrue(panel.summary.getText().startsWith("SCHEMA ONLY:"));
			assertFalse(panel.summary.getText().contains("Chunk rows:"));
			assertTrue(panel.gradle.editor.getText().contains("SCHEMA_ONLY"));
			panel.review.addPropertyChangeListener("enabled", event -> {
				if (Boolean.TRUE.equals(event.getNewValue()) && executed.get())
					finished.countDown();
			});
			panel.executeReviewed(() -> true);
		});
		assertTrue(finished.await(5, TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> {
			var text = ref.get().summary.getText();
			assertTrue(text.contains("Row copy: not requested"));
			assertTrue(text.contains("DDL statements completed: 1 / 1"));
			assertFalse(text.contains("Row verification was disabled"));
			assertFalse(text.contains("Completed tables: 0"));
			assertTrue(ref.get().schemaSql.editor.getText().startsWith("-- RECORDED EXECUTION: COMPLETE"));
			assertTrue(ref.get().schemaSql.editor.getText().contains("FULL planned SQL"));
			assertTrue(ref.get().schemaDraft.save.isEnabled());
		});
	}

	@Test
	void savedSchemaDraftOpensEditorAndInputChangesClearTheHandoffWithoutExecutingTransfer() throws Exception {
		var base = reviewed();
		var original = base.review().prepared();
		String draft = "-- 変更SQL: review before use\nCREATE TABLE ITEMS(ID INTEGER)\n;\n";
		var prepared = new TransferJobPreparationService.Prepared(directory, original.job(),
				original.sourceSchemaFile(), original.dataJob(), original.planFingerprint(), original.taskIds(),
				original.warnings(), original.schemaPreparation());
		var review = new DirectTransferDesktopService.Reviewed(
				new TransferJobExecutionService.Review(base.review().definitionFile(), prepared,
						base.review().sourceIdentity(), base.review().targetIdentity()),
				base.report(), draft);
		java.nio.file.Files.writeString(directory.resolve("dependent-views.sql"),
				"CREATE VIEW active_items AS SELECT id FROM items;\n");
		var ref = new AtomicReference<DirectTransferPanel>();
		var ready = new CountDownLatch(1);
		var saved = new CountDownLatch(1);
		var viewsSaved = new CountDownLatch(1);
		var viewFile = directory.resolve("views.sql");
		var calls = new AtomicInteger();
		var opened = new AtomicReference<Path>();
		var file = directory.resolve("draft.sql");
		SwingUtilities.invokeAndWait(() -> {
			var panel = new DirectTransferPanel((action, request, from, to) -> {
				assertEquals(DirectTransferPanel.Action.REVIEW, action);
				calls.incrementAndGet();
				return review;
			}, ignored -> null);
			ref.set(panel);
			configure(panel);
			panel.setSqlEditor(path -> {
				opened.set(path);
				return true;
			});
			onEnabled(panel.review, ready);
			panel.review.doClick(0);
		});
		assertTrue(ready.await(5, TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> {
			var panel = ref.get();
			assertEquals(draft, panel.schemaSql.editor.getText());
			// The proposed views of the prepared job are shown and can be saved.
			assertTrue(panel.results.indexOfComponent(panel.viewSql) >= 0);
			assertTrue(panel.viewSql.editor.getText().contains("CREATE VIEW active_items AS SELECT id FROM items;"));
			assertTrue(panel.viewSql.editor.getText().contains("The transfer does not run this script."));
			assertFalse(panel.viewSql.editor.isEditable());
			assertTrue(panel.viewDraft.save.isEnabled());
			onEnabled(panel.review, viewsSaved);
			panel.viewDraft.saveTo(viewFile);
		});
		assertTrue(viewsSaved.await(5, TimeUnit.SECONDS));
		assertTrue(java.nio.file.Files.readString(viewFile).contains("CREATE VIEW active_items"));
		SwingUtilities.invokeAndWait(() -> {
			var panel = ref.get();
			assertTrue(panel.viewDraft.edit.isEnabled());
			onEnabled(panel.review, saved);
			panel.schemaDraft.saveTo(file);
			assertTrue(panel.isBusy());
		});
		assertTrue(saved.await(5, TimeUnit.SECONDS));
		assertEquals(draft, java.nio.file.Files.readString(file));
		SwingUtilities.invokeAndWait(() -> {
			var panel = ref.get();
			assertTrue(panel.execute.isEnabled());
			assertTrue(panel.schemaDraft.edit.isEnabled());
			panel.schemaDraft.edit.doClick(0);
			assertEquals(file.toAbsolutePath(), opened.get());
			panel.target.jdbcUrl.setText("jdbc:changed");
			assertFalse(panel.schemaDraft.save.isEnabled());
			assertFalse(panel.schemaDraft.edit.isEnabled());
			assertEquals(-1, panel.results.indexOfComponent(panel.viewSql));
			assertFalse(panel.viewDraft.save.isEnabled());
		});
		assertEquals(1, calls.get());
	}

	@TempDir
	Path directory;
	private static final String HASH = "sha256:" + "a".repeat(64);

	@Test
	void repeatedFailuresReplaceSummaryAndRemoveStaleReviewDetails() throws Exception {
		final var calls = new AtomicInteger();
		final var ref = new AtomicReference<DirectTransferPanel>();
		final var ready = new CountDownLatch(1);
		SwingUtilities.invokeAndWait(() -> {
			final var panel = new DirectTransferPanel((action, request, from, to) -> {
				if (calls.getAndIncrement() == 0)
					return reviewed();
				throw new TransferActionFailure("opening target connection", "Database authentication failed.",
						"Check username/password and test the target connection.", "SQLState: 28P01; vendor code: 0");
			}, prepared -> null);
			ref.set(panel);
			configure(panel);
			onEnabled(panel.review, ready);
			panel.review.doClick(0);
		});
		assertTrue(ready.await(5, TimeUnit.SECONDS));
		String previous = null;
		for (int attempt = 0; attempt < 2; attempt++) {
			final var done = new CountDownLatch(1);
			SwingUtilities.invokeAndWait(() -> {
				final var panel = ref.get();
				panel.results.setSelectedIndex(1);
				onEnabled(panel.review, done);
				panel.review.doClick(0);
			});
			assertTrue(done.await(5, TimeUnit.SECONDS));
			final var text = new AtomicReference<String>();
			SwingUtilities.invokeAndWait(() -> {
				final var panel = ref.get();
				text.set(panel.summary.getText());
				assertEquals(0, panel.results.getSelectedIndex());
				assertFalse(panel.execute.isEnabled());
				assertTrue(panel.summary.getText().contains("opening target connection"));
				assertTrue(panel.summary.getText().contains("authentication failed"));
				assertTrue(panel.summary.getText().contains("28P01"));
				assertTrue(panel.summary.getText().contains("username/password"));
				assertEquals("", panel.result.editor.getText());
				assertEquals(-1, panel.results.indexOfComponent(panel.schemaSql));
				assertEquals(-1, panel.results.indexOfComponent(panel.gradle));
				assertEquals(panel.summary.getText(), panel.statusPanel.detailsText());
			});
			if (previous != null)
				assertEquals(previous, text.get());
			previous = text.get();
		}
	}

	@Test
	void missingSchemaFromRealReviewAppearsInSummaryWithoutOpeningTheDetailsJson() throws Exception {
		final var source = new PlanningJdbc.Spec("jdbc:hsqldb:mem:missing_schema_source_" + UUID.randomUUID(), "SA",
				"");
		final var target = new PlanningJdbc.Spec("jdbc:hsqldb:mem:missing_schema_target_" + UUID.randomUUID(), "SA",
				"");
		try (var connection = java.sql.DriverManager.getConnection(source.jdbcUrl(), "SA", "");
				var sql = connection.createStatement()) {
			sql.execute("CREATE TABLE ITEMS(ID INTEGER NOT NULL PRIMARY KEY)");
		}
		final var file = java.nio.file.Files.writeString(directory.resolve("missing-schema.yaml"),
				"formatVersion: 1\nsource: source\ntarget: target\ntables: [ITEMS]\nschemaMode: CREATE_MISSING\ntargetSchema: ARCHIVE\n");
		final var ready = new CountDownLatch(1);
		final var ref = new AtomicReference<DirectTransferPanel>();
		SwingUtilities.invokeAndWait(() -> {
			final var panel = new DirectTransferPanel();
			ref.set(panel);
			panel.source.jdbcUrl.setText(source.jdbcUrl());
			panel.source.username.setText("SA");
			panel.target.jdbcUrl.setText(target.jdbcUrl());
			panel.target.username.setText("SA");
			panel.job.setText(file.toString());
			panel.workspace.setText(directory.toString());
			onEnabled(panel.review, ready);
			panel.review.doClick(0);
		});
		assertTrue(ready.await(10, TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> {
			final var panel = ref.get();
			assertFalse(panel.execute.isEnabled());
			assertEquals(0, panel.results.getSelectedIndex());
			assertTrue(panel.summary.getText().contains("Target schema 'ARCHIVE'"), panel.summary.getText());
			assertTrue(panel.summary.getText().contains("'PUBLIC'"));
			assertFalse(panel.summary.getText().contains("jdbc:"));
		});
	}

	@Test
	void discoverySavesSharedJobWithoutAutomaticReviewOrExecution() throws Exception {
		final var done = new CountDownLatch(1);
		final var calls = new AtomicInteger();
		final var ref = new AtomicReference<DirectTransferPanel>();
		SwingUtilities.invokeAndWait(() -> {
			final var panel = new DirectTransferPanel((action, request, from, to) -> {
				assertFalse(SwingUtilities.isEventDispatchThread());
				assertEquals(DirectTransferPanel.Action.DISCOVER, action);
				assertNull(request.target());
				calls.incrementAndGet();
				return new DataMigrationDraftService.Prepared(directory, null);
			}, prepared -> {
				assertTrue(SwingUtilities.isEventDispatchThread());
				return directory.resolve("transfer.yaml");
			});
			ref.set(panel);
			panel.source.jdbcUrl.setText("jdbc:source");
			panel.workspace.setText(directory.toString());
			onEnabled(panel.create, done);
			panel.discover();
			assertTrue(panel.isBusy());
		});
		assertTrue(done.await(5, TimeUnit.SECONDS));
		assertEquals(1, calls.get());
		SwingUtilities.invokeAndWait(() -> {
			assertEquals(directory.resolve("transfer.yaml").toString(), ref.get().job.getText());
			assertFalse(ref.get().execute.isEnabled());
		});
	}

	@Test
	void confirmationRequiresFreshReviewAndExecutionConsumesItAndClearsSecrets() throws Exception {
		final var ref = new AtomicReference<DirectTransferPanel>();
		final var ready = new CountDownLatch(1);
		final var copies = new AtomicInteger();
		final var fromCopy = new AtomicReference<char[]>();
		final var toCopy = new AtomicReference<char[]>();
		SwingUtilities.invokeAndWait(() -> {
			final var panel = new DirectTransferPanel((action, request, from, to) -> {
				assertFalse(SwingUtilities.isEventDispatchThread());
				if (action == DirectTransferPanel.Action.REVIEW)
					return reviewed();
				assertEquals(DirectTransferPanel.Action.EXECUTE, action);
				assertNotNull(request.reviewed());
				copies.incrementAndGet();
				fromCopy.set(from);
				toCopy.set(to);
				return executed(TransferJobExecutionService.Phase.COMPLETE);
			}, prepared -> null);
			ref.set(panel);
			configure(panel);
			onEnabled(panel.review, ready);
			panel.review.doClick(0);
			assertFalse(panel.source.jdbcUrl.isEnabled());
		});
		assertTrue(ready.await(5, TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> {
			final var panel = ref.get();
			assertTrue(panel.execute.isEnabled());
			assertTrue(panel.status.getText().contains("warnings: 1"));
			assertTrue(java.util.stream.IntStream.range(0, panel.results.getTabCount())
					.anyMatch(index -> panel.results.getTitleAt(index).equals("Warnings (1)")));
			assertTrue(panel.summary.getText().contains("No rows have been copied"));
			assertTrue(panel.summary.getText().contains("Compatibility fixture warning"));
			assertFalse(panel.summary.isEditable());
			assertEquals(0, panel.results.getSelectedIndex());
			assertTrue(panel.schemaSql.editor.getText().contains("CREATE TABLE"));
			assertFalse(panel.schemaSql.editor.isEditable());
			assertTrue(panel.results.indexOfComponent(panel.schemaSql) >= 0);
			assertEquals(-1, panel.results.indexOfComponent(panel.viewSql));
			assertTrue(panel.results.indexOfComponent(panel.gradle) >= 0);
			assertFalse(panel.gradle.editor.isEditable());
			assertTrue(panel.gradle.editor.getText().contains("-PconfigurationFingerprint=" + HASH));
			assertFalse(panel.gradle.editor.getText().contains("jdbc:source"));
			assertFalse(panel.gradle.editor.getText().contains("jdbc:target"));
			panel.executeReviewed(() -> false);
			assertEquals(0, copies.get());
			assertTrue(panel.execute.isEnabled());
			panel.editSettings(path -> {
				assertTrue(panel.isBusy());
				return null;
			});
			assertTrue(panel.execute.isEnabled());
			panel.editSettings(path -> reviewed().review().prepared().job());
			assertFalse(panel.execute.isEnabled());
		});
		final var settingsReview = new CountDownLatch(1);
		SwingUtilities.invokeAndWait(() -> {
			onEnabled(ref.get().review, settingsReview);
			ref.get().review.doClick(0);
		});
		assertTrue(settingsReview.await(5, TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> {
			final var panel = ref.get();
			panel.executeReviewed(() -> {
				assertTrue(panel.isBusy());
				panel.target.username.setText("changed");
				return true;
			});
			assertEquals(0, copies.get());
			assertFalse(panel.execute.isEnabled());
			assertEquals(-1, panel.results.indexOfComponent(panel.schemaSql));
			assertEquals("", panel.schemaSql.editor.getText());
			assertEquals(-1, panel.results.indexOfComponent(panel.gradle));
			assertEquals("", panel.gradle.editor.getText());
		});
		final var refreshed = new CountDownLatch(1);
		SwingUtilities.invokeAndWait(() -> {
			onEnabled(ref.get().review, refreshed);
			ref.get().review.doClick(0);
		});
		assertTrue(refreshed.await(5, TimeUnit.SECONDS));
		final var finished = new CountDownLatch(1);
		SwingUtilities.invokeAndWait(() -> {
			final var panel = ref.get();
			panel.status.addPropertyChangeListener("text", event -> {
				if (event.getNewValue().toString().startsWith("Direct transfer finished"))
					finished.countDown();
			});
			panel.executeReviewed(() -> true);
			assertTrue(panel.isBusy());
			assertEquals(0, panel.source.password.getPassword().length);
			assertEquals(0, panel.target.password.getPassword().length);
		});
		assertTrue(finished.await(5, TimeUnit.SECONDS));
		assertEquals(1, copies.get());
		assertArrayEquals(new char[6], fromCopy.get());
		assertArrayEquals(new char[6], toCopy.get());
		SwingUtilities.invokeAndWait(() -> {
			assertFalse(ref.get().execute.isEnabled());
			assertFalse(ref.get().result.editor.isEditable());
			assertTrue(ref.get().result.editor.getText().contains("COMPLETE"));
			assertTrue(ref.get().summary.getText().startsWith("Transfer completed."));
			assertTrue(ref.get().result.editor.getLineCount() > 5);
			assertEquals(-1, ref.get().results.indexOfComponent(ref.get().gradle));
		});
	}

	@Test
	void changedInputsDiscardBackgroundReview() throws Exception {
		final var entered = new CountDownLatch(1);
		final var release = new CountDownLatch(1);
		final var done = new CountDownLatch(1);
		final var ref = new AtomicReference<DirectTransferPanel>();
		SwingUtilities.invokeAndWait(() -> {
			final var panel = new DirectTransferPanel((action, request, from, to) -> {
				entered.countDown();
				assertTrue(release.await(5, TimeUnit.SECONDS));
				return reviewed();
			}, prepared -> null);
			ref.set(panel);
			configure(panel);
			onEnabled(panel.review, done);
			panel.review.doClick(0);
			assertFalse(panel.selectDriverClass("driver.Test", true));
		});
		assertTrue(entered.await(5, TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> ref.get().job.setText("other.yaml"));
		release.countDown();
		assertTrue(done.await(5, TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> {
			assertFalse(ref.get().execute.isEnabled());
			assertTrue(ref.get().status.getText().contains("Inputs changed"));
		});
	}

	@Test
	void failedExecutionShowsRetainedOutcomeAndCannotRunAgainWithoutReview() throws Exception {
		final var ready = new CountDownLatch(1);
		final var failed = new CountDownLatch(1);
		final var ref = new AtomicReference<DirectTransferPanel>();
		SwingUtilities.invokeAndWait(() -> {
			final var panel = new DirectTransferPanel((action, request, from, to) -> {
				if (action == DirectTransferPanel.Action.REVIEW)
					return reviewed();
				throw new DirectTransferDesktopService.ExecutionFailure(
						executed(TransferJobExecutionService.Phase.COPY), "Committed work may remain.");
			}, prepared -> null);
			ref.set(panel);
			configure(panel);
			onEnabled(panel.review, ready);
			panel.review.doClick(0);
		});
		assertTrue(ready.await(5, TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> {
			final var panel = ref.get();
			panel.status.addPropertyChangeListener("text", event -> {
				if (event.getNewValue().toString().startsWith("Direct transfer action failed"))
					failed.countDown();
			});
			panel.executeReviewed(() -> true);
		});
		assertTrue(failed.await(5, TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> {
			assertFalse(ref.get().execute.isEnabled());
			assertTrue(ref.get().result.editor.getText().contains("COPY"));
			assertTrue(ref.get().summary.getText().contains("A primary key or unique constraint rejected a row."));
			assertTrue(ref.get().summary.getText().contains("SQLState: 23505; vendor code: 17"));
			assertTrue(ref.get().result.editor.getText().contains("failureDiagnostic"));
			assertTrue(ref.get().summary.getText().contains("Open Execution progress"));
			assertTrue(java.util.stream.IntStream.range(0, ref.get().results.getTabCount())
					.anyMatch(index -> ref.get().results.getTitleAt(index).startsWith("Execution progress (")));
			assertTrue(java.util.stream.IntStream.range(0, ref.get().results.getTabCount())
					.anyMatch(index -> ref.get().results.getTitleAt(index).equals("Verification (1)")));
			assertTrue(ref.get().result.editor.getText().contains("transfer-result.json"));
		});
	}

	@Test
	void uncertainCommitOffersTargetOnlyComparisonAndRetainsTheOutcome() throws Exception {
		var reviewResult = reviewed();
		var base = executed(TransferJobExecutionService.Phase.FINALIZATION).outcome();
		var table = new TransferStagedReplacement.Target("task", null, "PUBLIC", "ITEMS", "SQLAPP_STG_ITEMS");
		var staging = new TransferStagedReplacement.Status(TransferStagedReplacement.State.COMMIT_UNCERTAIN,
				List.of(table), null, Map.of(), List.of());
		var outcome = new TransferJobExecutionService.Outcome(base.prepared(), base.phase(), null,
				base.verificationResult(), List.of(), Map.of(), null, base.schemaPreparation(), null, staging);
		var ready = new CountDownLatch(1);
		var comparisonOffered = new CountDownLatch(1);
		var comparisonDone = new CountDownLatch(1);
		var ref = new AtomicReference<DirectTransferPanel>();
		SwingUtilities.invokeAndWait(() -> {
			var panel = new DirectTransferPanel((action, request, from, to) -> {
				if (action == DirectTransferPanel.Action.REVIEW)
					return reviewResult;
				if (action == DirectTransferPanel.Action.EXECUTE)
					throw new DirectTransferDesktopService.ExecutionFailure(
							new DirectTransferDesktopService.Executed(outcome, null), "Commit uncertain.");
				assertEquals(DirectTransferPanel.Action.COMPARE_STAGING, action);
				assertNull(request.source());
				assertEquals(0, from.length);
				assertSame(outcome, request.recovery().outcome());
				return new TransferStagedReplacement.Comparison(
						List.of(new TransferStagedReplacement.TableComparison(table, 2, 1, false, true)));
			}, ignored -> null);
			ref.set(panel);
			configure(panel);
			onEnabled(panel.review, ready);
			panel.review.doClick(0);
		});
		assertTrue(ready.await(5, TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> {
			var panel = ref.get();
			panel.status.addPropertyChangeListener("text", event -> {
				if (event.getNewValue().toString().startsWith("Direct transfer action failed"))
					comparisonOffered.countDown();
			});
			panel.executeReviewed(() -> true);
		});
		assertTrue(comparisonOffered.await(5, TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> {
			var panel = ref.get();
			assertTrue(panel.compareStaging.isVisible());
			onEnabled(panel.compareStaging, comparisonDone);
			panel.compareStaging.doClick(0);
		});
		assertTrue(comparisonDone.await(5, TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> {
			var panel = ref.get();
			assertEquals("Staging comparison", panel.results.getTitleAt(panel.results.getSelectedIndex()));
			assertTrue(panel.comparisonText.getText().contains("The target differs"));
			assertEquals(1, panel.comparisonTab.tasks.getRowCount());
			assertEquals("ITEMS", panel.comparisonTab.tasks.getValueAt(0, 1));
			assertEquals("Different", panel.comparisonTab.tasks.getValueAt(0, 5));
			assertTrue(panel.comparisonText.getText().contains("Saving requires a recorded transfer result"));
			assertFalse(panel.saveComparison.isEnabled());
			assertTrue(panel.result.editor.getText().contains("COMMIT_UNCERTAIN"));
			assertFalse(panel.execute.isEnabled());
			panel.target.jdbcUrl.setText("jdbc:another");
			assertFalse(panel.compareStaging.isVisible());
			assertEquals(-1, panel.results.indexOfTab("Staging comparison"));
			assertEquals(0, panel.comparisonTab.tasks.getRowCount());
		});
	}

	@Test
	void failedStagingComparisonAfterInputChangeDoesNotLeaveComparingStatus() throws Exception {
		var report = java.nio.file.Files.writeString(directory.resolve("transfer-result.json"), "{}");
		var started = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var finished = new CountDownLatch(1);
		var ref = new AtomicReference<DirectTransferPanel>();
		SwingUtilities.invokeAndWait(() -> {
			var panel = new DirectTransferPanel((action, request, from, to) -> {
				assertEquals(DirectTransferPanel.Action.COMPARE_STAGING, action);
				started.countDown();
				if (!release.await(5, TimeUnit.SECONDS))
					throw new IllegalStateException("Timeout");
				throw new IllegalStateException("target unavailable");
			}, ignored -> null);
			ref.set(panel);
			panel.target.jdbcUrl.setText("jdbc:target");
			panel.status.addPropertyChangeListener("text", event -> {
				if (event.getNewValue().toString().startsWith("Inputs changed during the staging comparison"))
					finished.countDown();
			});
			assertTrue(FileDropHandlerTest.drop(panel.compareSavedStaging, report));
		});
		assertTrue(started.await(5, TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> {
			assertTrue(ref.get().status.getText().startsWith("Comparing staging"));
			ref.get().target.jdbcUrl.setText("jdbc:changed");
		});
		release.countDown();
		assertTrue(finished.await(5, TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> assertFalse(ref.get().isBusy()));
	}

	@Test
	void savedStagingComparisonCanBeSavedAndOpenedWithoutAnActiveJobOrSourceConnection() throws Exception {
		var report = java.nio.file.Files.writeString(directory.resolve("transfer-result.json"), "{}");
		var done = new CountDownLatch(1);
		var compared = new CountDownLatch(2);
		var calls = new AtomicInteger();
		var saved = new CountDownLatch(1);
		var opened = new AtomicReference<Path>();
		var ref = new AtomicReference<DirectTransferPanel>();
		SwingUtilities.invokeAndWait(() -> {
			var panel = new DirectTransferPanel((action, request, from, to) -> {
				assertEquals(DirectTransferPanel.Action.COMPARE_STAGING, action);
				calls.incrementAndGet();
				assertEquals(report, request.savedResult());
				assertNull(request.recovery());
				assertNull(request.job());
				assertNull(request.source());
				assertEquals(0, from.length);
				var target = new TransferStagedReplacement.Target("task", null, "PUBLIC", "ITEMS", "SQLAPP_STG_ITEMS");
				long targetRows = calls.get() == 2 ? 3 : 2;
				return new TransferStagingComparisonReportIO.Report(
						1, HASH, TransferStagedReplacement.State.COMMIT_UNCERTAIN,
						new DatabaseIdentity("HSQL", "2.7", HASH), new TransferStagedReplacement.Comparison(
								List.of(new TransferStagedReplacement.TableComparison(target, 2, targetRows,
										targetRows == 2, true))));
			}, ignored -> null);
			ref.set(panel);
			panel.target.jdbcUrl.setText("jdbc:target");
			panel.savedComparison.setReceiver((file, type) -> {
				assertEquals(ReportReviewService.Type.STAGING_COMPARISON, type);
				opened.set(file);
				return true;
			});
			panel.status.addPropertyChangeListener("text", event -> {
				if (event.getNewValue().toString().startsWith("Read-only staging comparison finished")) {
					done.countDown();
					compared.countDown();
				}
			});
			assertTrue(FileDropHandlerTest.drop(panel.compareSavedStaging, report));
		});
		assertTrue(done.await(5, TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> {
			assertTrue(ref.get().compareAgain.isEnabled());
			ref.get().compareAgain.doClick(0);
		});
		assertTrue(compared.await(5, TimeUnit.SECONDS));
		assertEquals(2, calls.get());
		SwingUtilities.invokeAndWait(() -> {
			var panel = ref.get();
			assertEquals("3", panel.comparisonTab.tasks.getValueAt(0, 4));
			assertEquals("Different", panel.comparisonTab.tasks.getValueAt(0, 5));
			assertTrue(panel.comparisonTab.tabs.indexOfTab("Changes since previous comparison") >= 0);
			assertEquals("Staging comparison", panel.results.getTitleAt(panel.results.getSelectedIndex()));
			assertFalse(panel.execute.isEnabled());
			assertTrue(panel.saveComparison.isEnabled());
			panel.status.addPropertyChangeListener("text", event -> {
				if (event.getNewValue().toString().startsWith("Saved staging comparison:"))
					saved.countDown();
			});
			panel.saveComparisonTo(directory);
		});
		assertTrue(saved.await(5, TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> ref.get().savedComparison.doClick(0));
		assertNotNull(opened.get());
		assertEquals("staging-comparison.json", opened.get().getFileName().toString());
		assertEquals(HASH, new TransferStagingComparisonReportIO().read(opened.get()).sourceResultFingerprint());
		assertEquals("{}", java.nio.file.Files.readString(report));
		SwingUtilities.invokeAndWait(() -> {
			ref.get().target.jdbcUrl.setText("jdbc:changed");
			assertFalse(ref.get().compareAgain.isEnabled());
		});
	}

	private void configure(DirectTransferPanel panel) {
		panel.source.jdbcUrl.setText("jdbc:source");
		panel.target.jdbcUrl.setText("jdbc:target");
		panel.source.password.setText("source");
		panel.target.password.setText("target");
		panel.job.setText("transfer.yaml");
		panel.workspace.setText(directory.toString());
	}

	@Test
	void nameAdjustmentsAreHighlightedWithoutBlockingOrAutomaticallyExecutingReview() throws Exception {
		var base = reviewed();
		var original = base.review().prepared();
		var warnings = List
				.of(TransferSchemaChangeChecks.NAME_ADJUSTMENT + " PrimaryKey on ITEMS is generated as sqlapp_fixture");
		var prepared = new TransferJobPreparationService.Prepared(original.directory(), original.job(),
				original.sourceSchemaFile(), original.dataJob(), original.planFingerprint(), original.taskIds(),
				warnings,
				new TransferSchemaPreparation.Plan(HASH, original.schemaPreparation().statements(), warnings));
		var review = new DirectTransferDesktopService.Reviewed(
				new TransferJobExecutionService.Review(base.review().definitionFile(), prepared,
						base.review().sourceIdentity(), base.review().targetIdentity()),
				base.report());
		var calls = new java.util.concurrent.atomic.AtomicInteger();
		var ready = new CountDownLatch(1);
		var ref = new AtomicReference<DirectTransferPanel>();
		SwingUtilities.invokeAndWait(() -> {
			var panel = new DirectTransferPanel((action, request, from, to) -> {
				assertEquals(DirectTransferPanel.Action.REVIEW, action);
				calls.incrementAndGet();
				return review;
			}, ignored -> null);
			ref.set(panel);
			configure(panel);
			onEnabled(panel.review, ready);
			panel.review.doClick(0);
		});
		assertTrue(ready.await(5, TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> {
			var panel = ref.get();
			assertTrue(panel.summary.getText().contains("Object-name adjustment warnings: 1"));
			assertTrue(panel.result.editor.getText().contains(TransferSchemaChangeChecks.NAME_ADJUSTMENT));
			assertTrue(panel.execute.isEnabled());
		});
		assertEquals(1, calls.get());
	}

	private DirectTransferDesktopService.Reviewed reviewed() {
		final var cfg = new TransferJobConfiguration("source", "target", List.of("PUBLIC.ITEMS"),
				TransferJobConfiguration.SchemaMode.CREATE_MISSING);
		final var job = new TransferJobConfigurationIO.Snapshot(directory.resolve("transfer.yaml"), "formatVersion: 1",
				HASH, cfg);
		final var warnings = List.of("Compatibility fixture warning");
		final var prepared = new TransferJobPreparationService.Prepared(directory, job,
				directory.resolve("source-schema.xml"), null, HASH, List.of("task"), warnings,
				new TransferSchemaPreparation.Plan(HASH,
						List.of(new TransferSchemaPreparation.Statement("task", "CREATE TABLE ITEMS(ID INTEGER)")),
						warnings));
		return new DirectTransferDesktopService.Reviewed(new TransferJobExecutionService.Review(job.file(), prepared,
				new DatabaseIdentity("HSQL", "2.7", HASH), new DatabaseIdentity("HSQL", "2.7", HASH)),
				directory.resolve("transfer-review.json"));
	}

	private DirectTransferDesktopService.Executed executed(TransferJobExecutionService.Phase phase) {
		var prepared = reviewed().review().prepared();
		var verification = new com.sqlapp.jdbc.bulk.BulkMigrationJobVerificationResult(
				List.of(new com.sqlapp.jdbc.bulk.BulkMigrationJobTaskVerificationResult("task", List.of("ID"),
						new com.sqlapp.jdbc.bulk.BulkMigrationVerificationResult(1, 1, 1, List.of(
								new com.sqlapp.jdbc.bulk.BulkMigrationVerificationChunk(0, 1, 1, "same", "same"))))));
		return new DirectTransferDesktopService.Executed(new TransferJobExecutionService.Outcome(prepared, phase, null,
				verification, List.of(), Map.of(), null,
				new TransferSchemaPreparation.Progress(List.of(), 0, null, prepared.warnings()),
				phase == TransferJobExecutionService.Phase.COMPLETE ? null
						: new TransferFailureDiagnostic(TransferFailureDiagnostic.Kind.UNIQUE_CONSTRAINT, "23505", 17)),
				directory.resolve("transfer-result.json"));
	}

	private static void onEnabled(JButton button, CountDownLatch done) {
		button.addPropertyChangeListener("enabled", event -> {
			if (Boolean.TRUE.equals(event.getNewValue()))
				done.countDown();
		});
	}

	@Test
	void columnDefaultDecisionsAreSavedToTheSelectedJob() throws Exception {
		final var io = new TransferJobConfigurationIO();
		final var file = directory.resolve("transfer.yaml");
		java.nio.file.Files.writeString(file, """
				formatVersion: 1
				source: source
				target: target
				tables: [PUBLIC.ORDERS]
				schemaMode: CREATE_MISSING
				defaultConversion:
				  strict: true
				  columns:
				    - {table: ORDERS, column: CODE, remove: true}
				""");
		SwingUtilities.invokeAndWait(() -> {
			var panel = new DirectTransferPanel((action, request, from, to) -> reviewed(), ignored -> null);
			configure(panel);
			panel.job.setText(file.toString());
			panel.saveDefaultDecision("ORDERS", "CREATED", "LOCALTIMESTAMP");
			assertTrue(panel.status.getText().contains("Saved replace: LOCALTIMESTAMP for ORDERS.CREATED"),
					panel.status.getText());
			panel.saveDefaultDecision("ORDERS", "CODE", "'X'");
			panel.saveDefaultDecision("ORDERS", "NOTE", null);
			assertTrue(panel.status.getText().contains("remove: true"), panel.status.getText());
			panel.job.setText(directory.resolve("missing.yaml").toString());
			panel.saveDefaultDecision("ORDERS", "CREATED", "1");
			assertTrue(panel.status.getText().contains("was not saved"), panel.status.getText());
		});
		final var settings = io.read(file).configuration().defaultConversion();
		assertTrue(settings.strictConversion());
		assertEquals(List.of(new TransferJobConfiguration.ColumnDefault("ORDERS", "CODE", "'X'", null),
				new TransferJobConfiguration.ColumnDefault("ORDERS", "CREATED", "LOCALTIMESTAMP", null),
				new TransferJobConfiguration.ColumnDefault("ORDERS", "NOTE", null, true)), settings.columns());
	}
}
