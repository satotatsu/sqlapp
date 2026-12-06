package com.sqlapp.data.db.command.partition;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.sqlapp.data.db.partition.DatabaseIdentity;
import com.sqlapp.data.db.partition.ParentTableIdentity;
import com.sqlapp.data.db.partition.PartitionApplyResult;
import com.sqlapp.data.db.partition.PartitionParentApplyResult;
import com.sqlapp.data.db.partition.PartitionPolicyResult;
import com.sqlapp.data.db.partition.PartitionRunInfo;
import com.sqlapp.data.db.partition.PartitionRunRecorder;
import com.sqlapp.data.db.partition.PlannedPartition;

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
 * The run directory is created new; an existing one is never written. Each file
 * is written to a temporary file and moved over the old one in one step. The
 * records hold no password or connection URL.
 */
public class FileRunRecorder implements PartitionRunRecorder {

	private static final DateTimeFormatter DIRECTORY_TIME = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss'Z'")
			.withZone(ZoneOffset.UTC);

	private static final JsonMapper MAPPER = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

	private final Path runsDirectory;

	private Path runDirectory;

	private final Map<String, String> fileNames = new LinkedHashMap<>();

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
		write(fileName(result.policyId(), plan == null ? null : plan.planId()), map);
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

	/** The file of a table keeps the name it got first, so its later records replace it. */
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
