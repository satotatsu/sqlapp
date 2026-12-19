package com.sqlapp.data.db.command.partition;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.sqlapp.data.db.partition.DatabaseIdentity;
import com.sqlapp.data.db.partition.DefaultRowMove;
import com.sqlapp.data.db.partition.ParentTableIdentity;
import com.sqlapp.data.db.partition.PartitionApplyResult;
import com.sqlapp.data.db.partition.PartitionApprovedPlan;
import com.sqlapp.data.db.partition.PartitionDetachRecords;
import com.sqlapp.data.db.partition.PartitionExpiry;
import com.sqlapp.data.db.partition.PartitionExpiryResult;
import com.sqlapp.data.db.partition.PartitionParentApplyResult;
import com.sqlapp.data.db.partition.PartitionPolicyResult;
import com.sqlapp.data.db.partition.PartitionRetirement;
import com.sqlapp.data.db.partition.PartitionRunInfo;
import com.sqlapp.data.db.partition.PartitionRunRecorder;
import com.sqlapp.data.db.partition.PlannedPartition;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Keeps the records of apply runs in files:
 *
 * <pre>
 * &lt;runs&gt;/&lt;UTC start&gt;-&lt;run id&gt;/run.json
 * &lt;runs&gt;/&lt;UTC start&gt;-&lt;run id&gt;/&lt;plan id or policy id&gt;.json
 * </pre>
 *
 * The file of a table holds its expiry operations too: the partitions about to
 * be detached, with their identifiers and bounds, are written before the DDL
 * runs, and the result replaces them when the table finishes.
 * <p>
 * The start records are read back by {@link #find}: a pending concurrent detach
 * is finished automatically only when a record of the same database, table,
 * partition and bound is found under the same runs directory, and every record
 * there can be read. Runs that did not finish, or whose result is not known,
 * are read as well.
 * <p>
 * {@link #history} reads them back for archive and drop: the tables whose
 * detach, or the finish of whose pending detach, a run confirmed, with the time
 * of the confirmation ({@code outcomes[].confirmedAt}), and the archives and
 * drops started.
 * <p>
 * The run directory is created new; an existing one is never written. Each file
 * is written to a temporary file and moved over the old one in one step. The
 * records hold no password or connection URL.
 */
public class FileRunRecorder implements PartitionRunRecorder, PartitionDetachRecords {

	private static final DateTimeFormatter DIRECTORY_TIME = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss'Z'")
			.withZone(ZoneOffset.UTC);

	private static final JsonMapper MAPPER = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

	private final Path runsDirectory;

	private Path runDirectory;

	private final Map<String, String> fileNames = new LinkedHashMap<>();

	private final Map<String, Map<String, Object>> expiryStarts = new LinkedHashMap<>();

	private final Map<String, Map<String, Object>> recoveryStarts = new LinkedHashMap<>();

	/** Archives and drops started, by policy and then by operation. */
	private final Map<String, Map<String, Map<String, Object>>> retireStarts = new LinkedHashMap<>();

	public FileRunRecorder(Path runsDirectory) {
		this.runsDirectory = runsDirectory;
	}

	/**
	 * @return directory of the run, or {@code null} before the run starts
	 */
	public Path getRunDirectory() {
		return runDirectory;
	}

	@Override
	public void start(PartitionRunInfo run) throws IOException {
		Files.createDirectories(runsDirectory);
		Path directory = runsDirectory.resolve(DIRECTORY_TIME.format(run.startedAt()) + "-" + run.runId());
		Files.createDirectory(directory);
		this.runDirectory = directory;
		Map<String, Object> map = runMap(run);
		map.put("status", "STARTED");
		write("run.json", map);
	}

	@Override
	public void parentStarted(PartitionRunInfo run, PartitionPolicyResult plan, ParentTableIdentity parent)
			throws IOException {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("runId", run.runId());
		map.put("status", "STARTED");
		map.put("policyId", plan.policy().id());
		map.put("table", plan.schemaName() + "." + plan.tableName());
		map.put("parentId", parent.id());
		map.put("planId", plan.planId());
		map.put("policyFingerprint", plan.policyFingerprint());
		map.put("stateFingerprint", plan.stateFingerprint());
		map.put("sql", plan.plan().creates().stream().flatMap(c -> c.sql().stream()).map(o -> o.getSqlText()).toList());
		List<Map<String, Object>> moves = new ArrayList<>();
		for (PlannedPartition create : plan.plan().creates()) {
			DefaultRowMove move = create.defaultRowMove();
			if (move == null) {
				continue;
			}
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("partition", create.schemaName() + "." + create.name());
			m.put("lowerTyped", PartitionApprovedPlan.canonical(create.bound().lower()));
			m.put("upperTyped", PartitionApprovedPlan.canonical(create.bound().upper()));
			m.put("defaultPartition", move.qualifiedName());
			m.put("defaultPartitionId", move.id());
			m.put("countedRows", move.rows());
			m.put("maxRows", move.maxRows());
			moves.add(m);
		}
		if (!moves.isEmpty()) {
			map.put("defaultRowMoves", moves);
		}
		write(fileName(plan.policy().id(), plan.planId()), map);
	}

	@Override
	public void parentFinished(PartitionRunInfo run, PartitionParentApplyResult result) throws IOException {
		PartitionPolicyResult plan = result.plan();
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("runId", run.runId());
		map.put("status", result.status().name());
		map.put("policyId", result.policyId());
		map.put("table", result.tableName() == null ? null : result.schemaName() + "." + result.tableName());
		map.put("parentId", result.parent() == null ? null : result.parent().id());
		map.put("planId", plan == null ? null : plan.planId());
		map.put("policyFingerprint", plan == null ? null : plan.policyFingerprint());
		map.put("stateFingerprint", plan == null ? null : plan.stateFingerprint());
		map.put("failureKind", result.failureKind() == null ? null : result.failureKind().name());
		map.put("sqlState", result.sqlState());
		map.put("message", result.message());
		map.put("executedSql", result.executedSql());
		map.put("partitions", plan == null || plan.plan() == null ? List.of()
				: plan.plan().creates().stream().map(PlannedPartition::name).toList());
		if (!result.movedRows().isEmpty()) {
			map.put("movedRows", result.movedRows());
		}
		map.put("expiry", expiryMap(result));
		map.put("recovery", recoveryMap(result));
		map.put("archive", retireMap(result, PartitionExpiry.Action.ARCHIVE, result.archive()));
		map.put("drop", retireMap(result, PartitionExpiry.Action.DROP, result.drop()));
		write(fileName(result.policyId(), plan == null ? null : plan.planId()), map);
	}

	@Override
	public void recoveryStarted(PartitionRunInfo run, PartitionPolicyResult plan, ParentTableIdentity parent,
			DetachTarget target, List<PartitionDetachRecords.StartedDetach> matched) throws IOException {
		Map<String, Object> recovery = new LinkedHashMap<>();
		recovery.put("operation", "FINALIZE");
		recovery.put("parentId", parent.id());
		Map<String, Object> partition = new LinkedHashMap<>();
		partition.put("schemaName", target.schemaName());
		partition.put("name", target.name());
		partition.put("id", target.id());
		partition.put("lowerTyped", target.lower());
		partition.put("upperTyped", target.upper());
		partition.put("stateBefore", "DETACH_PENDING");
		recovery.put("target", partition);
		recovery.put("matchedRecords", matched.stream().map(m -> {
			Map<String, Object> r = new LinkedHashMap<>();
			r.put("source", m.source());
			r.put("runId", m.runId());
			r.put("status", m.status());
			return r;
		}).toList());
		recoveryStarts.put(plan.policy().id(), recovery);
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("runId", run.runId());
		map.put("status", "RECOVERY_STARTED");
		map.put("policyId", plan.policy().id());
		map.put("table", plan.schemaName() + "." + plan.tableName());
		map.put("parentId", parent.id());
		map.put("planId", plan.planId());
		map.put("policyFingerprint", plan.policyFingerprint());
		map.put("stateFingerprint", plan.stateFingerprint());
		Map<String, Object> started = new LinkedHashMap<>(recovery);
		started.put("status", "STARTED");
		started.put("sql",
				plan.plan().finalizes().stream().flatMap(d -> d.sql().stream()).map(o -> o.getSqlText()).toList());
		map.put("recovery", started);
		write(fileName(plan.policy().id(), plan.planId()), map);
	}

	private Map<String, Object> recoveryMap(PartitionParentApplyResult result) {
		PartitionExpiryResult recovery = result.recovery();
		if (recovery.status() == PartitionExpiryResult.Status.NONE) {
			return null;
		}
		Map<String, Object> map = new LinkedHashMap<>();
		Map<String, Object> started = recoveryStarts.get(result.policyId());
		if (started != null) {
			map.putAll(started);
		}
		map.put("status", recovery.status().name());
		map.put("failureKind", recovery.failureKind() == null ? null : recovery.failureKind().name());
		map.put("sqlState", recovery.sqlState());
		map.put("message", recovery.message());
		map.put("executedSql", recovery.executedSql());
		map.put("partitions", recovery.partitions());
		map.put("outcomes", outcomes(recovery));
		return map;
	}

	private static List<Map<String, Object>> outcomes(PartitionExpiryResult result) {
		return result.outcomes().stream().map(o -> {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("id", o.id());
			m.put("schemaName", o.schemaName());
			m.put("name", o.name());
			m.put("status", o.status().name());
			m.put("confirmedAt", o.confirmedAt().toString());
			return m;
		}).toList();
	}

	@Override
	public void retireStarted(PartitionRunInfo run, PartitionParentApplyResult result, ParentTableIdentity parent,
			PartitionRetirement.Operation operation) throws IOException {
		PartitionPolicyResult plan = result.plan();
		Map<String, Map<String, Object>> byOperation = retireStarts.computeIfAbsent(plan.policy().id(),
				k -> new LinkedHashMap<>());
		Map<String, Object> retire = byOperation.computeIfAbsent(operation.action().name(), k -> {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("operation", operation.action().name());
			m.put("parentId", parent.id());
			m.put("archiveSchema", operation.archiveSchemaName());
			m.put("targets", new ArrayList<Map<String, Object>>());
			return m;
		});
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> targets = (List<Map<String, Object>>) retire.get("targets");
		Map<String, Object> target = new LinkedHashMap<>();
		target.put("order", operation.order());
		target.put("id", operation.tableId());
		target.put("schemaName", operation.schemaName());
		target.put("name", operation.name());
		target.put("originalSchemaName", operation.originalSchemaName());
		target.put("lowerTyped", operation.lower());
		target.put("upperTyped", operation.upper());
		target.put("detachedAt", operation.detachedAt() == null ? null : operation.detachedAt().toString());
		target.put("detachRecord", operation.source());
		target.put("sql", operation.sql().stream().map(o -> o.getSqlText()).toList());
		targets.add(target);
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("runId", run.runId());
		map.put("status", operation.action().name() + "_STARTED");
		map.put("policyId", plan.policy().id());
		map.put("table", plan.schemaName() + "." + plan.tableName());
		map.put("parentId", parent.id());
		map.put("planId", plan.planId());
		map.put("policyFingerprint", plan.policyFingerprint());
		map.put("stateFingerprint", plan.stateFingerprint());
		map.put("message", result.message());
		map.put("executedSql", result.executedSql());
		// the results before the archive and drop, so that a record left by a run
		// that ends here still shows the detaches it confirmed
		map.put("expiry", expiryMap(result));
		map.put("recovery", recoveryMap(result));
		for (PartitionExpiry.Action action : List.of(PartitionExpiry.Action.ARCHIVE, PartitionExpiry.Action.DROP)) {
			PartitionExpiryResult done = action == PartitionExpiry.Action.ARCHIVE ? result.archive() : result.drop();
			Map<String, Object> block;
			if (action != operation.action() && done.status() != PartitionExpiryResult.Status.NONE) {
				block = retireMap(result, action, done);
			} else if (byOperation.containsKey(action.name())) {
				block = new LinkedHashMap<>(byOperation.get(action.name()));
				block.put("status", "STARTED");
			} else {
				block = null;
			}
			map.put(action.name().toLowerCase(java.util.Locale.ROOT), block);
		}
		write(fileName(plan.policy().id(), plan.planId()), map);
	}

	private Map<String, Object> retireMap(PartitionParentApplyResult result, PartitionExpiry.Action action,
			PartitionExpiryResult retire) {
		if (retire.status() == PartitionExpiryResult.Status.NONE) {
			return null;
		}
		Map<String, Object> map = new LinkedHashMap<>();
		Map<String, Map<String, Object>> byOperation = retireStarts.get(result.policyId());
		Map<String, Object> started = byOperation == null ? null : byOperation.get(action.name());
		if (started != null) {
			map.putAll(started);
		} else {
			map.put("operation", action.name());
			map.put("targets", List.of());
		}
		map.put("status", retire.status().name());
		map.put("failureKind", retire.failureKind() == null ? null : retire.failureKind().name());
		map.put("sqlState", retire.sqlState());
		map.put("message", retire.message());
		map.put("executedSql", retire.executedSql());
		map.put("tables", retire.partitions());
		map.put("deferredByLimit", retire.deferredByLimit());
		map.put("outcomes", outcomes(retire));
		return map;
	}

	/** A table record of a run of the same database. */
	private record RecordFile(String runId, Path file, JsonNode node) {
	}

	/**
	 * Reads the table records under the runs directory of runs of the same
	 * database, of any outcome.
	 */
	private List<RecordFile> records(DatabaseIdentity identity, List<String> problems) throws IOException {
		List<RecordFile> result = new ArrayList<>();
		if (!Files.isDirectory(runsDirectory)) {
			return result;
		}
		List<Path> runs;
		try (java.util.stream.Stream<Path> list = Files.list(runsDirectory)) {
			runs = list.filter(Files::isDirectory).sorted().toList();
		}
		for (Path run : runs) {
			JsonNode runRecord;
			try {
				runRecord = MAPPER.readTree(Files.readString(run.resolve("run.json"), StandardCharsets.UTF_8));
			} catch (IOException | JacksonException e) {
				problems.add(run.resolve("run.json") + ": " + e.getMessage());
				continue;
			}
			JsonNode database = runRecord.path("database");
			if (!identity.systemIdentifier().equals(database.path("systemIdentifier").asString(null))
					|| !identity.databaseId().equals(database.path("databaseId").asString(null))
					|| !identity.databaseName().equals(database.path("databaseName").asString(null))) {
				continue;
			}
			String runId = runRecord.path("runId").asString(null);
			List<Path> files;
			try (java.util.stream.Stream<Path> list = Files.list(run)) {
				files = list.filter(f -> f.getFileName().toString().endsWith(".json")
						&& !f.getFileName().toString().equals("run.json")).sorted().toList();
			}
			for (Path file : files) {
				try {
					result.add(new RecordFile(runId, file,
							MAPPER.readTree(Files.readString(file, StandardCharsets.UTF_8))));
				} catch (IOException | JacksonException e) {
					problems.add(file + ": " + e.getMessage());
				}
			}
		}
		return result;
	}

	/**
	 * Reads the start records of detaches under the runs directory: of the same
	 * database and table, from runs of any outcome.
	 */
	@Override
	public Lookup find(DatabaseIdentity identity, ParentTableIdentity parent) throws IOException {
		List<StartedDetach> detaches = new ArrayList<>();
		List<String> problems = new ArrayList<>();
		for (RecordFile recordFile : records(identity, problems)) {
			Path file = recordFile.file();
			JsonNode expiry = recordFile.node().path("expiry");
			if (!expiry.isObject() || !expiry.path("targets").isArray()) {
				continue;
			}
			if (!expiry.path("parentId").canConvertToLong()) {
				problems.add(file + ": the expiry record has no parentId");
				continue;
			}
			long parentId = expiry.path("parentId").asLong();
			if (parentId != parent.id()) {
				continue;
			}
			for (JsonNode target : expiry.path("targets")) {
				if (!target.path("id").canConvertToLong() || target.path("name").asString(null) == null) {
					problems.add(file + ": a target of the expiry record has no id or name");
					continue;
				}
				detaches.add(new StartedDetach(file.toString(), recordFile.runId(), expiry.path("mode").asString(null),
						expiry.path("status").asString(null), parentId, target(target)));
			}
		}
		return new Lookup(detaches, problems);
	}

	private static DetachTarget target(JsonNode target) {
		return new DetachTarget(target.path("schemaName").asString(null), target.path("name").asString(null),
				target.path("id").asLong(), target.path("lowerTyped").asString(null),
				target.path("upperTyped").asString(null));
	}

	/** Statuses of a record whose operations were all committed. */
	private static final java.util.Set<String> DONE = java.util.Set.of(PartitionExpiryResult.Status.APPLIED.name(),
			PartitionExpiryResult.Status.VERIFIED_APPLIED.name());

	/**
	 * Reads, for archive and drop, the detaches and finishes of pending detaches
	 * that runs confirmed, and the archives and drops they started, of the same
	 * database and table, from runs of any outcome. A detach counts only by its
	 * confirmed outcomes; a record written before outcomes were recorded counts
	 * when its status is APPLIED or VERIFIED_APPLIED, without a detach time.
	 */
	@Override
	public History history(DatabaseIdentity identity, ParentTableIdentity parent) throws IOException {
		List<DetachedTable> detached = new ArrayList<>();
		List<RetireEvent> events = new ArrayList<>();
		List<String> problems = new ArrayList<>();
		for (RecordFile recordFile : records(identity, problems)) {
			String source = recordFile.file().toString();
			JsonNode node = recordFile.node();
			JsonNode expiry = node.path("expiry");
			if (expiry.isObject() && expiry.path("targets").isArray()) {
				if (!expiry.path("parentId").canConvertToLong()) {
					problems.add(source + ": the expiry record has no parentId");
				} else if (expiry.path("parentId").asLong() == parent.id()) {
					List<JsonNode> targets = new ArrayList<>();
					expiry.path("targets").forEach(targets::add);
					confirmed(source, recordFile.runId(), parent.id(), expiry, targets, detached, problems);
				}
			}
			JsonNode recovery = node.path("recovery");
			if (recovery.isObject() && recovery.path("target").isObject()) {
				if (!recovery.path("parentId").canConvertToLong()) {
					problems.add(source + ": the recovery record has no parentId");
				} else if (recovery.path("parentId").asLong() == parent.id()) {
					confirmed(source, recordFile.runId(), parent.id(), recovery, List.of(recovery.path("target")),
							detached, problems);
				}
			}
			for (String key : List.of("archive", "drop")) {
				JsonNode retire = node.path(key);
				if (!retire.isObject() || !retire.path("targets").isArray() || retire.path("targets").isEmpty()) {
					continue;
				}
				if (!retire.path("parentId").canConvertToLong()) {
					problems.add(source + ": the " + key + " record has no parentId");
					continue;
				}
				if (retire.path("parentId").asLong() != parent.id()) {
					continue;
				}
				Map<Long, String> outcomes = new LinkedHashMap<>();
				for (JsonNode outcome : retire.path("outcomes")) {
					outcomes.put(outcome.path("id").asLong(), outcome.path("status").asString(null));
				}
				String status = retire.path("status").asString(null);
				for (JsonNode target : retire.path("targets")) {
					if (!target.path("id").canConvertToLong()) {
						problems.add(source + ": a target of the " + key + " record has no id");
						continue;
					}
					long id = target.path("id").asLong();
					events.add(new RetireEvent(source, recordFile.runId(), key.toUpperCase(java.util.Locale.ROOT),
							outcomes.getOrDefault(id, status), id));
				}
			}
		}
		return new History(detached, events, problems);
	}

	/**
	 * Adds the targets of a detach or finish record whose detach was confirmed.
	 */
	private static void confirmed(String source, String runId, long parentId, JsonNode block, List<JsonNode> targets,
			List<DetachedTable> detached, List<String> problems) {
		Map<Long, JsonNode> byId = new LinkedHashMap<>();
		Map<String, JsonNode> zeroByName = new LinkedHashMap<>();
		for (JsonNode target : targets) {
			if (!target.path("id").canConvertToLong() || target.path("name").asString(null) == null) {
				problems.add(source + ": a target of the record has no id or name");
				return;
			}
			long id = target.path("id").asLong();
			if (id == 0L) {
				zeroByName.put(target.path("schema").asString("") + "\0" + target.path("name").asString(""), target);
			} else {
				byId.put(id, target);
			}
		}
		JsonNode outcomes = block.path("outcomes");
		if (!outcomes.isArray()) {
			if (DONE.contains(block.path("status").asString(""))) {
				byId.values().forEach(t -> detached.add(new DetachedTable(source, runId, parentId, target(t), null)));
			}
			return;
		}
		for (JsonNode outcome : outcomes) {
			if (!DONE.contains(outcome.path("status").asString(""))) {
				continue;
			}
			long outcomeId = outcome.path("id").asLong(-1);
			JsonNode target = byId.get(outcomeId);
			boolean assignedOnFinish = false;
			if (target == null && outcomeId != 0L) {
				target = zeroByName.get(outcome.path("schema").asString("") + "\0" + outcome.path("name").asString(""));
				assignedOnFinish = target != null;
			}
			if (target == null) {
				problems.add(source + ": an outcome of the record has no target: " + outcome.path("id"));
				continue;
			}
			Instant confirmedAt;
			try {
				confirmedAt = Instant.parse(outcome.path("confirmedAt").asString(""));
			} catch (java.time.format.DateTimeParseException e) {
				problems.add(source + ": an outcome of the record has no confirmedAt: " + outcome.path("id"));
				continue;
			}
			DetachTarget base = target(target);
			DetachTarget resolved = assignedOnFinish
					? new DetachTarget(base.schemaName(), base.name(), outcomeId, base.lower(), base.upper())
					: base;
			detached.add(new DetachedTable(source, runId, parentId, resolved, confirmedAt));
		}
	}

	@Override
	public void expiryStarted(PartitionRunInfo run, PartitionPolicyResult plan, ParentTableIdentity parent,
			List<DetachTarget> targets) throws IOException {
		Map<String, Object> expiry = new LinkedHashMap<>();
		expiry.put("operation", plan.policy().expiry().action().name());
		expiry.put("mode", plan.policy().expiry().mode().name());
		expiry.put("maxPerRun", plan.policy().expiry().maxPerRun());
		expiry.put("retention", String.valueOf(plan.policy().retentionText()));
		expiry.put("retentionBoundary",
				plan.plan().retentionBoundary() == null ? null : plan.plan().retentionBoundary().toString());
		expiry.put("parentId", parent.id());
		expiry.put("targets", targets.stream().map(t -> {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("order", targets.indexOf(t) + 1);
			m.put("schemaName", t.schemaName());
			m.put("name", t.name());
			m.put("id", t.id());
			m.put("lowerTyped", t.lower());
			m.put("upperTyped", t.upper());
			m.put("stateBefore", "ATTACHED");
			return m;
		}).toList());
		expiryStarts.put(plan.policy().id(), expiry);
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("runId", run.runId());
		map.put("status", "EXPIRY_STARTED");
		map.put("policyId", plan.policy().id());
		map.put("table", plan.schemaName() + "." + plan.tableName());
		map.put("parentId", parent.id());
		map.put("planId", plan.planId());
		map.put("policyFingerprint", plan.policyFingerprint());
		map.put("stateFingerprint", plan.stateFingerprint());
		Map<String, Object> started = new LinkedHashMap<>(expiry);
		started.put("status", "STARTED");
		started.put("sql",
				plan.plan().detaches().stream().flatMap(d -> d.sql().stream()).map(o -> o.getSqlText()).toList());
		map.put("expiry", started);
		write(fileName(plan.policy().id(), plan.planId()), map);
	}

	private Map<String, Object> expiryMap(PartitionParentApplyResult result) {
		PartitionExpiryResult expiry = result.expiry();
		if (expiry.status() == PartitionExpiryResult.Status.NONE) {
			return null;
		}
		Map<String, Object> map = new LinkedHashMap<>();
		Map<String, Object> started = expiryStarts.get(result.policyId());
		if (started != null) {
			map.putAll(started);
		}
		map.put("status", expiry.status().name());
		map.put("failureKind", expiry.failureKind() == null ? null : expiry.failureKind().name());
		map.put("sqlState", expiry.sqlState());
		map.put("message", expiry.message());
		map.put("executedSql", expiry.executedSql());
		map.put("partitions", expiry.partitions());
		map.put("deferredByLimit", expiry.deferredByLimit());
		map.put("outcomes", outcomes(expiry));
		return map;
	}

	@Override
	public void finish(PartitionApplyResult result) throws IOException {
		Map<String, Object> map = runMap(result.run());
		map.put("status", "FINISHED");
		map.put("successful", result.isSuccessful());
		map.put("connectionState", result.connectionState().name());
		Map<String, Object> summary = new LinkedHashMap<>();
		result.summary().forEach((k, v) -> summary.put(k.name(), v));
		map.put("summary", summary);
		map.put("tables", result.results().stream().map(r -> {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("policyId", r.policyId());
			m.put("status", r.status().name());
			m.put("recoveryStatus", r.recovery().status().name());
			m.put("expiryStatus", r.expiry().status().name());
			m.put("expiryDeferredByLimit", r.expiry().deferredByLimit());
			m.put("archiveStatus", r.archive().status().name());
			m.put("dropStatus", r.drop().status().name());
			m.put("recordFailed", r.recordFailed());
			m.put("file", fileNames.get(r.policyId()));
			return m;
		}).toList());
		write("run.json", map);
	}

	private Map<String, Object> runMap(PartitionRunInfo run) {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("runId", run.runId());
		map.put("startedAt", run.startedAt().toString());
		map.put("baseTime", run.baseTime().toString());
		DatabaseIdentity identity = run.identity();
		Map<String, Object> database = new LinkedHashMap<>();
		database.put("systemIdentifier", identity.systemIdentifier());
		database.put("databaseId", identity.databaseId());
		database.put("databaseName", identity.databaseName());
		map.put("database", database);
		return map;
	}

	/**
	 * The file of a table keeps the name it got first, so its later records replace
	 * it.
	 */
	private String fileName(String policyId, String planId) {
		return fileNames.computeIfAbsent(policyId,
				id -> (planId != null ? planId : "policy-" + id.replaceAll("[^A-Za-z0-9._-]", "_")) + ".json");
	}

	private void write(String name, Map<String, Object> map) throws IOException {
		if (runDirectory == null) {
			throw new IOException("The run has not started");
		}
		Path target = runDirectory.resolve(name);
		Path temporary = Files.createTempFile(runDirectory, name, ".tmp");
		try {
			Files.writeString(temporary, MAPPER.writeValueAsString(map), StandardCharsets.UTF_8);
			try {
				Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (AtomicMoveNotSupportedException e) {
				throw new IOException("The record cannot be replaced in one step: " + target, e);
			}
		} finally {
			Files.deleteIfExists(temporary);
		}
	}
}
