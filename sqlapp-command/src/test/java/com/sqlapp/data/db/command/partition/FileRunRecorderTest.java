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
import com.sqlapp.data.db.partition.PartitionExpiryResult;
import com.sqlapp.data.db.partition.PartitionParentApplyResult;
import com.sqlapp.data.db.partition.PartitionRunInfo;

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
}
