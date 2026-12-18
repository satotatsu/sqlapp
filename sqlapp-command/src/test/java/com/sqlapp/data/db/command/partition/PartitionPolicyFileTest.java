package com.sqlapp.data.db.command.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Period;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.partition.DefaultRowMovePolicy;
import com.sqlapp.data.db.partition.PartitionExpiry;
import com.sqlapp.data.db.partition.PartitionInterval;
import com.sqlapp.data.db.partition.PartitionPolicy;
import com.sqlapp.exceptions.CommandException;

class PartitionPolicyFileTest {

	@Test
	void readsThePoliciesOfTheSpecification() {
		List<PartitionPolicy> policies = PartitionPolicyFile.read("""
				policies:
				  - id: events-monthly
				    table: public.events
				    interval: MONTH
				    timeZone: Asia/Tokyo
				    ahead: 3
				    retention:
				      months: 12
				  - id: logs-daily
				    table: logs
				    interval: day
				    timeZone: UTC
				    nameTemplate: "{table}_{start:yyyy_MM_dd}"
				""");
		assertEquals(2, policies.size());
		PartitionPolicy events = policies.get(0);
		assertEquals("events-monthly", events.id());
		assertEquals("public", events.schemaName());
		assertEquals("events", events.tableName());
		assertEquals(PartitionInterval.MONTH, events.interval());
		assertEquals(ZoneId.of("Asia/Tokyo"), events.timeZone());
		assertEquals(3, events.ahead());
		assertEquals(12, events.retention());
		assertEquals("P12M", events.retentionText());
		PartitionPolicy logs = policies.get(1);
		assertNull(logs.schemaName());
		assertEquals(PartitionInterval.DAY, logs.interval());
		assertEquals(1, logs.ahead());
		assertNull(logs.retention());
		assertEquals("{table}_{start:yyyy_MM_dd}", logs.nameTemplate());
	}

	@Test
	void reportsEveryErrorWithItsPlace() {
		CommandException e = assertThrows(CommandException.class, () -> PartitionPolicyFile.read("""
				policies:
				  - id: a
				    table: a.b.c
				    interval: WEEK
				    timeZone: Mars/Base
				    ahead: -1
				    retentoin:
				      months: 1
				  - id: b
				    table: events
				    interval: MONTH
				    timeZone: UTC
				    retention:
				      days: 30
				  - table: events
				    interval: DAY
				    timeZone: UTC
				    retention:
				      days: 0
				"""));
		String message = e.getMessage();
		for (String expected : List.of("policies[0].table", "policies[0].interval", "policies[0].timeZone",
				"policies[0].ahead", "policies[0].retentoin: unknown key", "policies[1].retention",
				"policies[2].id: required", "policies[2].retention.days")) {
			assertTrue(message.contains(expected), expected + " in " + message);
		}
	}

	@Test
	void rejectsFilesWithoutPolicies() {
		assertThrows(CommandException.class, () -> PartitionPolicyFile.read("policies: []"));
		assertThrows(CommandException.class, () -> PartitionPolicyFile.read("other: 1"));
		assertThrows(CommandException.class, () -> PartitionPolicyFile.read(""));
		assertThrows(CommandException.class, () -> PartitionPolicyFile.read("policies: [ {"));
	}

	@Test
	void rejectsValuesOfTheWrongType() {
		CommandException e = assertThrows(CommandException.class, () -> PartitionPolicyFile.read("""
				policies:
				  - id: 1
				    table: events
				    interval: MONTH
				    timeZone: UTC
				    ahead: "3"
				    retention:
				      months: 1
				      days: 1
				"""));
		assertTrue(e.getMessage().contains("policies[0].id"), e.getMessage());
		assertTrue(e.getMessage().contains("policies[0].ahead"), e.getMessage());
		assertTrue(e.getMessage().contains("policies[0].retention"), e.getMessage());
	}

	@Test
	void readsAnExpiryOperation() {
		List<PartitionPolicy> policies = PartitionPolicyFile.read("""
				policies:
				  - id: events
				    table: public.events
				    interval: MONTH
				    timeZone: Asia/Tokyo
				    retention:
				      months: 12
				    expiry:
				      action: DETACH
				      mode: NORMAL
				  - id: logs
				    table: public.logs
				    interval: DAY
				    timeZone: UTC
				    retention:
				      days: 30
				    expiry:
				      action: DETACH
				      mode: CONCURRENTLY
				      maxPerRun: 3
				      finalizePending: true
				""");
		assertEquals(new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.NORMAL, 1),
				policies.get(0).expiry());
		assertEquals(new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.CONCURRENTLY, 3, true),
				policies.get(1).expiry());
		assertEquals(false, policies.get(0).expiry().finalizePending());
	}

	@Test
	void rejectsExpiryErrors() {
		CommandException e = assertThrows(CommandException.class, () -> PartitionPolicyFile.read("""
				policies:
				  - id: a
				    table: a
				    interval: MONTH
				    timeZone: UTC
				    expiry:
				      action: DETACH
				      mode: NORMAL
				  - id: b
				    table: b
				    interval: MONTH
				    timeZone: UTC
				    retention:
				      months: 1
				    expiry:
				      action: DROP
				      mode: NORMAL
				      maxPerRun: 0
				      when: now
				      finalizePending: "yes"
				  - id: c
				    table: c
				    interval: MONTH
				    timeZone: UTC
				    retention:
				      months: 1
				    expiry:
				      action: DETACH
				      mode: LATER
				"""));
		String message = e.getMessage();
		assertTrue(message.contains("policies[0].expiry: an expiry operation needs a retention"), message);
		assertTrue(message.contains("policies[1].expiry.action"), message);
		assertTrue(message.contains("policies[1].expiry.maxPerRun"), message);
		assertTrue(message.contains("policies[1].expiry.when: unknown key"), message);
		assertTrue(message.contains("policies[1].expiry.finalizePending"), message);
		assertTrue(message.contains("policies[2].expiry.mode: one of [NORMAL, CONCURRENTLY]"), message);
	}

	@Test
	void readsArchiveAndDrop() {
		List<PartitionPolicy> policies = PartitionPolicyFile.read("""
				policies:
				  - id: events
				    table: public.events
				    interval: MONTH
				    timeZone: Asia/Tokyo
				    retention:
				      months: 12
				    expiry:
				      action: DETACH
				      mode: NORMAL
				      archive:
				        schema: archive
				        maxPerRun: 2
				      drop:
				        after:
				          months: 3
				""");
		PartitionExpiry expiry = policies.getFirst().expiry();
		assertEquals(new PartitionExpiry.Archive("archive", 2), expiry.archive());
		assertEquals(new PartitionExpiry.Drop(java.time.Period.ofMonths(3), 1), expiry.drop());
		assertTrue(expiry.retires());
	}

	@Test
	void rejectsArchiveAndDropErrors() {
		CommandException e = assertThrows(CommandException.class, () -> PartitionPolicyFile.read("""
				policies:
				  - id: a
				    table: a
				    interval: MONTH
				    timeZone: UTC
				    retention:
				      months: 1
				    expiry:
				      action: DETACH
				      mode: NORMAL
				      archive:
				        maxPerRun: 0
				        into: x
				      drop:
				        after:
				          weeks: 2
				  - id: b
				    table: b
				    interval: MONTH
				    timeZone: UTC
				    retention:
				      months: 1
				    expiry:
				      action: ARCHIVE
				      mode: NORMAL
				      drop: {}
				"""));
		String message = e.getMessage();
		assertTrue(message.contains("policies[0].expiry.archive.schema: required"), message);
		assertTrue(message.contains("policies[0].expiry.archive.maxPerRun"), message);
		assertTrue(message.contains("policies[0].expiry.archive.into: unknown key"), message);
		assertTrue(message.contains("policies[0].expiry.drop.after.weeks: unknown key"), message);
		assertTrue(message.contains("policies[1].expiry.action: ARCHIVE is allowed by the apply only"), message);
		assertTrue(message.contains("policies[1].expiry.drop.after: required"), message);
	}

	@Test
	void readsTheMoveOfDefaultRows() {
		PartitionPolicy policy = PartitionPolicyFile.read("""
				policies:
				  - id: events
				    table: public.events
				    interval: MONTH
				    timeZone: UTC
				    defaultPartition:
				      moveRows: true
				      maxRows: 100000
				""").getFirst();
		assertEquals(new DefaultRowMovePolicy(true, 100000L), policy.defaultPartition());
		assertTrue(policy.movesDefaultRows());
	}

	@Test
	void requiresMaxRowsToMoveDefaultRows() {
		CommandException e = assertThrows(CommandException.class, () -> PartitionPolicyFile.read("""
				policies:
				  - id: a
				    table: events
				    interval: MONTH
				    timeZone: UTC
				    defaultPartition:
				      moveRows: true
				  - id: b
				    table: other
				    interval: MONTH
				    timeZone: UTC
				    defaultPartition:
				      moveRows: yes please
				      maxRows: 0
				      limit: 3
				"""));
		String message = e.getMessage();
		for (String expected : List.of("policies[0].defaultPartition.maxRows: required with moveRows",
				"policies[1].defaultPartition.moveRows: true or false", "policies[1].defaultPartition.maxRows",
				"policies[1].defaultPartition.limit: unknown key")) {
			assertTrue(message.contains(expected), expected + " in " + message);
		}
	}

	@Test
	void readsHourAndYearPolicies() {
		List<PartitionPolicy> policies = PartitionPolicyFile.read("""
				policies:
				  - id: log-hourly
				    table: access_log
				    interval: HOUR
				    timeZone: UTC
				    ahead: 24
				    retention:
				      hours: 168
				    maxPartitions: 500
				  - id: ledger
				    table: ledger
				    interval: YEAR
				    yearStartMonth: 4
				    timeZone: Asia/Tokyo
				    retention:
				      years: 7
				""");
		PartitionPolicy hourly = policies.get(0);
		assertEquals(PartitionInterval.HOUR, hourly.interval());
		assertEquals(168, hourly.retention());
		assertEquals("PT168H", hourly.retentionText());
		assertEquals(500, hourly.maxPartitions());
		assertEquals("{table}_p{start:yyyyMMddHH}", hourly.nameTemplate());
		PartitionPolicy ledger = policies.get(1);
		assertEquals(PartitionInterval.year(4), ledger.interval());
		assertEquals("P7Y", ledger.retentionText());
		assertEquals("{table}_p{start:yyyy}", ledger.nameTemplate());
		assertNull(ledger.maxPartitions());
	}

	@Test
	void reportsErrorsOfHourAndYearPolicies() {
		CommandException e = assertThrows(CommandException.class, () -> PartitionPolicyFile.read("""
				policies:
				  - id: a
				    table: a
				    interval: MONTH
				    yearStartMonth: 4
				    timeZone: UTC
				  - id: b
				    table: b
				    interval: YEAR
				    yearStartMonth: 13
				    timeZone: UTC
				  - id: c
				    table: c
				    interval: HOUR
				    timeZone: UTC
				    retention:
				      days: 7
				  - id: d
				    table: d
				    interval: HOUR
				    timeZone: UTC
				    maxPartitions: 0
				"""));
		String message = e.getMessage();
		for (String expected : List.of("policies[0].yearStartMonth: only a YEAR policy",
				"policies[1].yearStartMonth: a month of 1 to 12",
				"policies[2].retention: a HOUR policy keeps its partitions in hours", "policies[3].maxPartitions")) {
			assertTrue(message.contains(expected), expected + " in " + message);
		}
	}
}
