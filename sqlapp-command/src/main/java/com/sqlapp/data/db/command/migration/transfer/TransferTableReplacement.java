/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.transfer;

import java.nio.file.*;
import java.sql.Connection;
import java.util.*;
import javax.sql.DataSource;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.db.command.migration.bulk.BulkMigrationJobConfigurationEditorIO;
import com.sqlapp.jdbc.bulk.*;
import static com.sqlapp.data.db.command.migration.transfer.TransferJobExecutionService.*;

/**
 * Uses shared review/copy/verification; the dialect owns each physical
 * publication.
 */
public final class TransferTableReplacement {
	private TransferTableReplacement() {
	}

	public enum State {
		NOT_STARTED, CREATING, STAGED, VERIFIED, PUBLISHING, PUBLISHED, UNCERTAIN, CLEANED
	}

	public record Target(String taskId, String catalog, String schema, String name, String stage,
			TablePublicationProvider.Snapshot original) {
		Table table() {
			return new Table(name).setCatalogName(catalog).setSchemaName(schema);
		}

		Table stageTable() {
			return new Table(stage).setCatalogName(catalog).setSchemaName(schema);
		}
	}

	public record Plan(List<Target> targets, Path copyFile, String copyFingerprint, String mappingFingerprint) {
		public Plan {
			targets = List.copyOf(targets);
		}
	}

	public record TableStatus(Target target, State state, String stageObjectId) {
	}

	public record Status(List<TableStatus> tables, Outcome stageOutcome, String journalFile, boolean journalCurrent) {
		public Status {
			tables = List.copyOf(tables);
		}
	}

	static Plan prepare(Review review, Map<String, ? extends DataSource> connections) throws java.io.IOException {
		var cfg = review.prepared().job().configuration();
		var bindings = bindings(cfg, connections, review.sourceIdentity(), review.targetIdentity());
		try (var source = bindings.source().getConnection(); var target = bindings.target().getConnection()) {
			var plan = TransferStagedReplacement.resolve(review.prepared().dataJob(), source);
			var provider = TablePublicationProvider.resolve(TransferJobPreparationService.dialect(target));
			var snapshots = provider.inspect(target,
					plan.getTasks().stream().map(BulkMigrationJobTask::getEffectiveTargetTable).toList());
			var definitions = new BulkMigrationJobConfigurationEditorIO().validate(review.prepared().dataJob().text())
					.getTasks();
			var targets = new ArrayList<Target>();
			var mappings = new LinkedHashMap<String, TransferNameMappingIO.TableMapping>();
			for (var task : plan.getTasks()) {
				var table = task.getEffectiveTargetTable();
				if (!targets.isEmpty() && !Objects.equals(targets.getFirst().schema(), table.getSchemaName()))
					throw new IllegalArgumentException(
							"TABLE_REPLACE requires one target schema per job; split the selected tables into separate jobs.");
				var snapshot = snapshots.get(TablePublicationProvider.identity(table));
				if (snapshot == null)
					throw new IllegalArgumentException("TABLE_REPLACE requires existing targets: " + table.getName());
				String stage = "SQLAPP_PUB_" + UUID.randomUUID().toString().replace("-", "");
				targets.add(new Target(task.getTaskId(), table.getCatalogName(), table.getSchemaName(), table.getName(),
						stage, snapshot));
				var definition = definitions.stream().filter(value -> value.getId().equals(task.getTaskId()))
						.findFirst().orElseThrow();
				mappings.put(definition.getTable(), TransferStagedReplacement.stageMapping(stage, definition));
			}
			var directory = Files.createDirectory(review.prepared().directory().resolve("table-replacement"));
			var mappingIO = new TransferNameMappingIO();
			var mapping = mappingIO.write(directory.resolve("mapping.yaml"),
					mappingIO.format(new TransferNameMappingIO.Configuration(1, mappings)), null);
			var copy = new TransferJobConfiguration(1, cfg.source(), cfg.target(), cfg.tables(),
					TransferJobConfiguration.SchemaMode.REQUIRE_EXISTING, cfg.sourceSchema(),
					targets.getFirst().schema(), "mapping.yaml", cfg.chunkSize(), true,
					TransferJobConfiguration.DataMode.JDBC_DIRECT, null, cfg.compatibilityPolicy(), false, null,
					cfg.insertMethod(), TransferJobConfiguration.TargetPreparation.REQUIRE_EMPTY,
					cfg.generatedKeyCounters(), cfg.defaultConversion(), null, null, null, cfg.sourceOptions());
			var io = new TransferJobConfigurationIO();
			var saved = io.write(directory.resolve("copy.yaml"), io.format(copy), null);
			return new Plan(targets, saved.file(), saved.fingerprint(), mapping.fingerprint());
		} catch (java.io.IOException failure) {
			throw failure;
		} catch (IllegalArgumentException failure) {
			throw failure;
		} catch (Exception failure) {
			throw new IllegalArgumentException(
					"Cannot prepare TABLE_REPLACE. Inspect target storage, permissions and database connectivity.");
		}
	}

	static Outcome execute(Review review, Map<String, ? extends DataSource> connections) {
		var plan = review.tableReplacement();
		var statuses = new ArrayList<TableStatus>();
		for (var target : plan.targets())
			statuses.add(new TableStatus(target, State.NOT_STARTED, null));
		var stageSnapshots = new LinkedHashMap<String, TablePublicationProvider.Snapshot>();
		Outcome copied = null;
		Phase phase = Phase.REVALIDATION;
		String active = null;
		var current = review.prepared();
		Path journal = plan.copyFile().getParent().resolve("publication-state.json");
		try {
			Files.createFile(journal);
			journal(journal, statuses);
			checkArtifacts(review);
			var bindings = bindings(current.job().configuration(), connections, review.sourceIdentity(),
					review.targetIdentity());
			current = revalidate(review, bindings);
			checkCopy(plan);
			try (var target = bindings.target().getConnection()) {
				var provider = TablePublicationProvider.resolve(TransferJobPreparationService.dialect(target));
				checkTargets(provider, target, plan);
				var existingStages = provider.inspect(target, plan.targets().stream().map(Target::stageTable).toList());
				if (!existingStages.isEmpty())
					throw new IllegalStateException("A planned staging name is occupied; review again.");
				phase = Phase.SCHEMA_PREPARATION;
				for (int i = 0; i < statuses.size(); i++) {
					var item = statuses.get(i);
					active = item.target().taskId();
					statuses.set(i, new TableStatus(item.target(), State.CREATING, null));
					journal(journal, statuses);
					provider.createStage(target, item.target().table(), item.target().stageTable());
					var stage = provider.inspect(target, List.of(item.target().stageTable()))
							.get(TablePublicationProvider.identity(item.target().stageTable()));
					stageSnapshots.put(item.target().taskId(), Objects.requireNonNull(stage));
					statuses.set(i,
							new TableStatus(item.target(), State.STAGED, Objects.requireNonNull(stage).objectId()));
					journal(journal, statuses);
				}
				phase = Phase.COPY;
				var service = new TransferJobExecutionService();
				var copyReview = service.review(plan.copyFile(), bindings.connections(), plan.copyFile().getParent());
				try {
					copied = service.execute(copyReview, bindings.connections());
				} catch (ExecutionException failure) {
					copied = failure.outcome();
					throw failure;
				}
				if (copied.verificationResult() == null || !copied.verificationResult().isMatch())
					throw new IllegalStateException("Stage verification failed.");
				phase = Phase.VERIFICATION;
				active = null;
				checkArtifacts(review);
				checkCopy(plan);
				revalidate(review, bindings);
				checkTargets(provider, target, plan);
				var stages = provider.inspect(target, plan.targets().stream().map(Target::stageTable).toList());
				for (int i = 0; i < statuses.size(); i++) {
					var item = statuses.get(i);
					var stage = stages.get(TablePublicationProvider.identity(item.target().stageTable()));
					if (!stageSnapshots.get(item.target().taskId()).equals(stage))
						throw new IllegalStateException("Staging identity or structure changed before publication.");
					statuses.set(i, new TableStatus(item.target(), State.VERIFIED, item.stageObjectId()));
				}
				journal(journal, statuses);
				phase = Phase.FINALIZATION;
				for (int i = 0; i < statuses.size(); i++) {
					var item = statuses.get(i);
					active = item.target().taskId();
					statuses.set(i, new TableStatus(item.target(), State.PUBLISHING, item.stageObjectId()));
					journal(journal, statuses);
					try {
						provider.publish(target, item.target().table(), item.target().stageTable(),
								item.target().original(),
								stages.get(TablePublicationProvider.identity(item.target().stageTable())));
					} catch (Exception failure) {
						statuses.set(i, new TableStatus(item.target(), State.UNCERTAIN, item.stageObjectId()));
						throw failure;
					}
					statuses.set(i, new TableStatus(item.target(), State.PUBLISHED, item.stageObjectId()));
					journal(journal, statuses);
				}
				for (int i = 0; i < statuses.size(); i++) {
					var item = statuses.get(i);
					active = item.target().taskId();
					provider.dropStage(target, item.target().stageTable(), item.target().original().objectId());
					statuses.set(i, new TableStatus(item.target(), State.CLEANED, item.stageObjectId()));
					journal(journal, statuses);
				}
			}
			return outcome(current, Phase.COMPLETE, statuses, copied, null, null, journal, true);
		} catch (Exception failure) {
			boolean journalCurrent = false;
			// A pre-existing journal belongs to an earlier execution; never overwrite it.
			if (!(failure instanceof FileAlreadyExistsException)) {
				try {
					journal(journal, statuses);
					journalCurrent = true;
				} catch (Exception journalFailure) {
					failure.addSuppressed(journalFailure);
				}
			}
			throw failed(outcome(current, phase, statuses, copied, active,
					TransferFailureDiagnostic.capture(failure, false), journal, journalCurrent));
		}
	}

	private static void journal(Path file, List<TableStatus> statuses) throws java.io.IOException {
		String json = new com.sqlapp.util.JsonConverter().getObjectMapper()
				.writeValueAsString(Map.of("formatVersion", 1, "tables", statuses));
		com.sqlapp.data.db.command.migration.internal.AtomicMigrationFile.write(file,
				temporary -> Files.writeString(temporary, json, java.nio.charset.StandardCharsets.UTF_8));
	}

	private static void checkTargets(TablePublicationProvider provider, Connection connection, Plan plan)
			throws Exception {
		var snapshots = provider.inspect(connection, plan.targets().stream().map(Target::table).toList());
		for (var target : plan.targets())
			if (!target.original().equals(snapshots.get(TablePublicationProvider.identity(target.table()))))
				throw new IllegalStateException("Target identity or structure changed; review again: " + target.name());
	}

	private static void checkCopy(Plan plan) throws Exception {
		if (!new TransferJobConfigurationIO().read(plan.copyFile()).fingerprint().equals(plan.copyFingerprint())
				|| !new TransferNameMappingIO().read(plan.copyFile().getParent().resolve("mapping.yaml")).fingerprint()
						.equals(plan.mappingFingerprint()))
			throw new IllegalArgumentException("Derived TABLE_REPLACE artifacts changed; review again.");
	}

	private static Outcome outcome(TransferJobPreparationService.Prepared prepared, Phase phase,
			List<TableStatus> tables, Outcome copied, String active, TransferFailureDiagnostic failure, Path journal,
			boolean journalCurrent) {
		var published = tables.stream()
				.filter(table -> table.state() == State.PUBLISHED || table.state() == State.CLEANED)
				.map(table -> table.target().taskId()).toList();
		var verified = copied == null || copied.verificationResult() == null ? null
				: new BulkMigrationJobVerificationResult(prepared.planFingerprint(),
						copied.verificationResult().getTasks());
		return new Outcome(prepared, phase, null, verified, published, Map.of(), active,
				new TransferSchemaPreparation.Progress(List.of(), 0, null, prepared.warnings()), failure, null,
				List.of(), new Status(tables, copied, journal.toString(), journalCurrent));
	}
}
