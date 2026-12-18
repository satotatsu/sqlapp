package com.sqlapp.data.db.command.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.data.db.partition.DatabaseIdentity;
import com.sqlapp.data.db.partition.PartitionApplyResult;
import com.sqlapp.data.db.partition.ParentTableIdentity;
import com.sqlapp.data.db.partition.PartitionDetachRecords;
import com.sqlapp.data.db.partition.PartitionExpiryResult;
import com.sqlapp.data.db.partition.PartitionRunRecorder;
import com.sqlapp.data.db.partition.PartitionParentApplyResult;
import com.sqlapp.data.db.partition.PartitionRunInfo;
import com.sqlapp.data.db.partition.PartitionExpiry;
import com.sqlapp.data.db.partition.PartitionInterval;
import com.sqlapp.data.db.partition.PartitionPolicy;
import com.sqlapp.data.db.partition.PartitionPolicyResult;
import com.sqlapp.data.db.partition.PartitionRetirement;

class FileRunRecorderTest {

	@TempDir
	Path directory;

	private static final PartitionRunInfo RUN = new PartitionRunInfo("3f1c", Instant.parse("2026-12-06T10:15:30Z"),
			Instant.parse("2026-12-06T10:15:30Z"), new DatabaseIdentity("1", "2", "app"));

	private static List<String> files(Path path) throws IOException {
		try (Stream<Path> list = Files.list(path)) {
			return list.map(p -> p.getFileName().toString()).sorted().toList();
		}
	}

	@Test
	void writesTheRunInANewDirectoryAndReplacesItsFiles() throws IOException {
		Path runs = directory.resolve("partition-maintenance/runs");
		FileRunRecorder recorder = new FileRunRecorder(runs);
		recorder.start(RUN);
		Path run = runs.resolve("20261206T101530Z-3f1c");
		assertEquals(run, recorder.getRunDirectory());
		assertTrue(Files.readString(run.resolve("run.json"), StandardCharsets.UTF_8).contains("\"STARTED\""));
		PartitionParentApplyResult table = new PartitionParentApplyResult("events", "public", "events", null,
				PartitionParentApplyResult.Status.NOT_APPLIED, null, null, "not supported", List.of(), null, false);
		recorder.parentFinished(RUN, table);
		recorder.finish(new PartitionApplyResult(RUN, List.of(table), false));
		assertEquals(List.of("policy-events.json", "run.json"), files(run));
		String json = Files.readString(run.resolve("run.json"), StandardCharsets.UTF_8);
		assertTrue(json.contains("\"FINISHED\""), json);
		assertTrue(json.contains("\"NOT_APPLIED\" : 1"), json);
		assertTrue(json.contains("\"successful\" : false"), json);
		assertTrue(json.contains("\"connectionState\" : \"OPEN\""), json);
	}

	@Test
	void neverWritesAnExistingRun() throws IOException {
		Path runs = directory.resolve("runs");
		new FileRunRecorder(runs).start(RUN);
		assertThrows(IOException.class, () -> new FileRunRecorder(runs).start(RUN));
	}

	@Test
	void failsWhenTheDirectoryCannotBeWritten() throws IOException {
		Path file = directory.resolve("runs");
		Files.writeString(file, "not a directory");
		assertThrows(IOException.class, () -> new FileRunRecorder(file).start(RUN));
		FileRunRecorder notStarted = new FileRunRecorder(directory);
		assertThrows(IOException.class, () -> notStarted.finish(new PartitionApplyResult(RUN, List.of(), false)));
	}

	@Test
	void recordsTheExpiryResultOfATable() throws IOException {
		Path runs = directory.resolve("runs");
		FileRunRecorder recorder = new FileRunRecorder(runs);
		recorder.start(RUN);
		PartitionParentApplyResult table = new PartitionParentApplyResult("events", "public", "events", null,
				PartitionParentApplyResult.Status.NO_CHANGE, null, null, null, List.of(), null, false,
				new PartitionExpiryResult(PartitionExpiryResult.Status.NOT_ALLOWED, null, null, "not allowed",
						List.of(), List.of(), 2));
		recorder.parentFinished(RUN, table);
		recorder.finish(new PartitionApplyResult(RUN, List.of(table), false));
		Path run = recorder.getRunDirectory();
		String json = Files.readString(run.resolve("policy-events.json"), StandardCharsets.UTF_8);
		assertTrue(json.contains("\"status\" : \"NOT_ALLOWED\""), json);
		assertTrue(json.contains("\"deferredByLimit\" : 2"), json);
		String summary = Files.readString(run.resolve("run.json"), StandardCharsets.UTF_8);
		assertTrue(summary.contains("\"expiryStatus\" : \"NOT_ALLOWED\""), summary);
		assertTrue(summary.contains("\"successful\" : false"), summary);
	}

	private static void write(Path file, String json) throws IOException {
		Files.createDirectories(file.getParent());
		Files.writeString(file, json, StandardCharsets.UTF_8);
	}

	private static String run(String system) {
		return "{\"runId\":\"r\",\"database\":{\"systemIdentifier\":\"" + system
				+ "\",\"databaseId\":\"2\",\"databaseName\":\"app\"}}";
	}

	private static final String STARTED = """
			{"status":"EXPIRY_STARTED","expiry":{"operation":"DETACH","mode":"CONCURRENTLY","parentId":100,
			"status":"STARTED","targets":[{"order":1,"schemaName":"public","name":"events_p202608","id":1000,
			"lowerTyped":"2026-08-01","upperTyped":"2026-09-01"}]}}""";

	@Test
	void findsTheStartedDetachesOfTheDatabaseAndTheTable() throws IOException {
		Path runs = directory.resolve("runs");
		write(runs.resolve("a/run.json"), run("1"));
		write(runs.resolve("a/events.json"), STARTED);
		write(runs.resolve("b/run.json"), run("9"));
		write(runs.resolve("b/events.json"), STARTED);
		write(runs.resolve("c/run.json"), run("1"));
		write(runs.resolve("c/other.json"), STARTED.replace("\"parentId\":100", "\"parentId\":200"));
		write(runs.resolve("c/plain.json"), "{\"status\":\"APPLIED\"}");
		PartitionDetachRecords.Lookup lookup = new FileRunRecorder(runs).find(new DatabaseIdentity("1", "2", "app"),
				new ParentTableIdentity(100, "public", "events"));
		assertEquals(List.of(), lookup.problems());
		assertEquals(1, lookup.detaches().size());
		PartitionDetachRecords.StartedDetach started = lookup.detaches().getFirst();
		assertEquals("CONCURRENTLY", started.mode());
		assertEquals("STARTED", started.status());
		assertEquals(
				new PartitionRunRecorder.DetachTarget("public", "events_p202608", 1000, "2026-08-01", "2026-09-01"),
				started.target());
	}

	@Test
	void reportsRecordsThatCannotBeRead() throws IOException {
		Path runs = directory.resolve("runs");
		write(runs.resolve("a/run.json"), run("1"));
		write(runs.resolve("a/events.json"), "{\"expiry\":");
		write(runs.resolve("b/run.json"), "not json");
		PartitionDetachRecords.Lookup lookup = new FileRunRecorder(runs).find(new DatabaseIdentity("1", "2", "app"),
				new ParentTableIdentity(100, "public", "events"));
		assertEquals(2, lookup.problems().size(), lookup.problems().toString());
		assertTrue(lookup.detaches().isEmpty());
	}

	private static final String RETIRED = """
			{"status":"APPLIED",
			"expiry":{"operation":"DETACH","mode":"NORMAL","parentId":100,"status":"APPLIED",
			"targets":[{"order":1,"schemaName":"public","name":"events_p202601","id":1001,"lowerTyped":"2026-01-01","upperTyped":"2026-02-01"},
			{"order":2,"schemaName":"public","name":"events_p202602","id":1002,"lowerTyped":"2026-02-01","upperTyped":"2026-03-01"}],
			"outcomes":[{"id":1001,"schemaName":"public","name":"events_p202601","status":"APPLIED","confirmedAt":"2026-03-01T00:00:00Z"}]},
			"recovery":{"operation":"FINALIZE","parentId":100,"status":"APPLIED",
			"target":{"schemaName":"public","name":"events_p202512","id":1000,"lowerTyped":"2025-12-01","upperTyped":"2026-01-01"},
			"outcomes":[{"id":1000,"schemaName":"public","name":"events_p202512","status":"VERIFIED_APPLIED","confirmedAt":"2026-02-01T00:00:00Z"}]},
			"archive":{"operation":"ARCHIVE","parentId":100,"status":"COMMIT_UNCERTAIN",
			"targets":[{"order":1,"id":900,"schemaName":"public","name":"events_p202510"},{"order":2,"id":901,"schemaName":"public","name":"events_p202511"}],
			"outcomes":[{"id":900,"schemaName":"public","name":"events_p202510","status":"APPLIED","confirmedAt":"2026-02-01T00:00:00Z"}]}}""";

	@Test
	void readsTheHistoryOfDetachedTables() throws IOException {
		Path runs = directory.resolve("runs");
		write(runs.resolve("a/run.json"), run("1"));
		write(runs.resolve("a/events.json"), RETIRED);
		// written before outcomes were recorded: counts without a detach time
		write(runs.resolve("b/run.json"), run("1"));
		write(runs.resolve("b/events.json"), STARTED.replace("\"status\":\"STARTED\"", "\"status\":\"APPLIED\""));
		// started only: does not count
		write(runs.resolve("c/run.json"), run("1"));
		write(runs.resolve("c/events.json"), STARTED);
		PartitionDetachRecords.History history = new FileRunRecorder(runs)
				.history(new DatabaseIdentity("1", "2", "app"), new ParentTableIdentity(100, "public", "events"));
		assertEquals(List.of(), history.problems());
		assertEquals(
				List.of("events_p202601@2026-03-01T00:00:00Z", "events_p202512@2026-02-01T00:00:00Z",
						"events_p202608@null"),
				history.detached().stream().map(d -> d.target().name() + "@" + d.detachedAt()).toList());
		assertEquals(List.of("ARCHIVE 900 APPLIED", "ARCHIVE 901 COMMIT_UNCERTAIN"),
				history.events().stream().map(e -> e.operation() + " " + e.tableId() + " " + e.status()).toList());
	}

	@Test
	void reportsAnOutcomeWithoutATime() throws IOException {
		Path runs = directory.resolve("runs");
		write(runs.resolve("a/run.json"), run("1"));
		write(runs.resolve("a/events.json"),
				RETIRED.replace("\"confirmedAt\":\"2026-03-01T00:00:00Z\"", "\"confirmedAt\":null"));
		PartitionDetachRecords.History history = new FileRunRecorder(runs)
				.history(new DatabaseIdentity("1", "2", "app"), new ParentTableIdentity(100, "public", "events"));
		assertEquals(1, history.problems().size(), history.problems().toString());
	}

	@Test
	void recordsWhatTheHistoryReadsBack() throws IOException {
		Path runs = directory.resolve("runs");
		FileRunRecorder recorder = new FileRunRecorder(runs);
		recorder.start(RUN);
		Instant at = Instant.parse("2026-12-06T10:16:00Z");
		PartitionExpiryResult archive = new PartitionExpiryResult(PartitionExpiryResult.Status.APPLIED, null, null,
				null, List.of("ALTER TABLE ..."), List.of("public.events_p202601"), 0,
				List.of(new PartitionExpiryResult.Outcome(1001, "public", "events_p202601",
						PartitionExpiryResult.Status.APPLIED, at)));
		ParentTableIdentity parent = new ParentTableIdentity(100, "public", "events");
		PartitionPolicy policy = new PartitionPolicy("events", "public", "events", PartitionInterval.MONTH,
				java.time.ZoneId.of("UTC"), 1, 1, null);
		PartitionPolicyResult plan = new PartitionPolicyResult(policy, PartitionPolicyResult.Status.NO_CHANGE, "public",
				"events", null, List.of(), "fp", "sf", "plan1");
		PartitionParentApplyResult before = new PartitionParentApplyResult("events", "public", "events", parent,
				PartitionParentApplyResult.Status.NO_CHANGE, null, null, null, List.of(), plan, false);
		recorder.retireStarted(RUN, before, parent,
				new PartitionRetirement.Operation(PartitionExpiry.Action.ARCHIVE, 1, 1001, "public", "events_p202601",
						"archive", "public", "2026-01-01", "2026-02-01", at, List.of(), "runs/old/events.json"));
		// a run that ends here leaves the archive started, which needs review
		assertEquals(List.of("ARCHIVE 1001 STARTED"), new FileRunRecorder(runs).history(RUN.identity(), parent).events()
				.stream().map(e -> e.operation() + " " + e.tableId() + " " + e.status()).toList());
		PartitionParentApplyResult table = new PartitionParentApplyResult("events", "public", "events", parent,
				PartitionParentApplyResult.Status.NO_CHANGE, null, null, null, List.of(), plan, false,
				PartitionExpiryResult.NONE, PartitionExpiryResult.NONE, archive, null);
		recorder.parentFinished(RUN, table);
		assertEquals(List.of("ARCHIVE 1001 APPLIED"), new FileRunRecorder(runs).history(RUN.identity(), parent).events()
				.stream().map(e -> e.operation() + " " + e.tableId() + " " + e.status()).toList());
		String json = Files.readString(recorder.getRunDirectory().resolve("plan1.json"), StandardCharsets.UTF_8);
		assertTrue(json.contains("\"confirmedAt\" : \"2026-12-06T10:16:00Z\""), json);
		recorder.finish(new PartitionApplyResult(RUN, List.of(table), false));
		String summary = Files.readString(recorder.getRunDirectory().resolve("run.json"), StandardCharsets.UTF_8);
		assertTrue(summary.contains("\"archiveStatus\" : \"APPLIED\""), summary);
		assertTrue(summary.contains("\"dropStatus\" : \"NONE\""), summary);
	}
}
