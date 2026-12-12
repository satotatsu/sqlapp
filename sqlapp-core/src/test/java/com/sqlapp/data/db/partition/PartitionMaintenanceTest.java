package com.sqlapp.data.db.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.Period;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.partition.PartitionPlanIssue.Code;
import com.sqlapp.data.db.partition.PartitionPolicyResult.Status;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ReferenceColumn;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

class PartitionMaintenanceTest {

	private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
	private static final Instant NOW = Instant.parse("2026-12-05T01:00:00Z");

	private static Table table(String name) {
		Table table = new Table(name);
		table.getColumns().add(new Column("created").setDataType(DataType.DATE));
		table.toPartitioning();
		table.getPartitioning().setPartitioningType("RANGE");
		table.getPartitioning().getPartitioningColumns().add(new ReferenceColumn("created"));
		return table;
	}

	private static Catalog catalog() {
		Catalog catalog = new Catalog();
		Schema sales = new Schema("sales");
		sales.getTables().add(table("events"));
		sales.getTables().add(table("orders"));
		Schema audit = new Schema("audit");
		audit.getTables().add(table("orders"));
		catalog.getSchemas().add(sales);
		catalog.getSchemas().add(audit);
		return catalog;
	}

	private static PartitionPolicy policy(String id, String schema, String table) {
		return new PartitionPolicy(id, schema, table, PartitionInterval.MONTH, TOKYO, null, Period.ofMonths(12), null);
	}

	private static PartitionPlanOptions options() {
		return new PartitionPlanOptions(null, null, NOW);
	}

	private static Status status(PartitionMaintenanceResult result, int index) {
		return result.results().get(index).status();
	}

	private static Code firstCode(PartitionMaintenanceResult result, int index) {
		return result.results().get(index).issues().getFirst().code();
	}

	@Test
	void resolvesTablesAndReportsWhatCannotBeResolved() {
		PartitionMaintenanceResult result = PartitionMaintenance
				.plan(catalog(),
						List.of(policy("events", null, "events"), policy("orders", null, "orders"),
								policy("missing", "sales", "missing"), policy("audit-orders", "audit", "orders")),
						options());
		// events is resolved; without a dialect it is not supported
		assertEquals(Status.UNSUPPORTED, status(result, 0));
		assertEquals("sales", result.results().get(0).schemaName());
		assertEquals(Code.UNSUPPORTED_OPERATION, firstCode(result, 0));
		assertEquals(Status.VALIDATION_FAILED, status(result, 1));
		assertEquals(Code.AMBIGUOUS_TABLE, firstCode(result, 1));
		assertEquals(Status.VALIDATION_FAILED, status(result, 2));
		assertEquals(Code.TABLE_NOT_FOUND, firstCode(result, 2));
		assertEquals(Status.UNSUPPORTED, status(result, 3));
		assertFalse(result.isSuccessful());
		assertEquals(Map.of(Status.NO_CHANGE, 0, Status.CHANGES, 0, Status.UNSUPPORTED, 2, Status.VALIDATION_FAILED, 2),
				result.summary());
	}

	@Test
	void reportsDuplicatePolicies() {
		PartitionMaintenanceResult result = PartitionMaintenance.plan(catalog(),
				List.of(policy("a", "sales", "events"), policy("a", "sales", "orders"), policy("c", null, "events")),
				options());
		assertEquals(Code.DUPLICATE_POLICY_ID, firstCode(result, 0));
		assertTrue(result.results().get(0).issues().stream().anyMatch(i -> i.code() == Code.DUPLICATE_POLICY_TABLE));
		assertEquals(Code.DUPLICATE_POLICY_ID, firstCode(result, 1));
		assertEquals(Code.DUPLICATE_POLICY_TABLE, firstCode(result, 2));
		result.results().forEach(r -> assertEquals(Status.VALIDATION_FAILED, r.status()));
	}

	@Test
	void takesTheBaseTimeOnceForAllPolicies() {
		PartitionMaintenanceResult result = PartitionMaintenance.plan(catalog(),
				List.of(policy("events", "sales", "events"), policy("orders", "sales", "orders")),
				PartitionPlanOptions.defaults());
		assertTrue(result.baseTime() != null);
	}

	@Test
	void separatesPolicyFingerprints() {
		PartitionPolicy a = policy("events", "sales", "events");
		PartitionPolicy defaulted = new PartitionPolicy("events", "sales", "events", PartitionInterval.MONTH, TOKYO, 1,
				Period.ofMonths(12), "{table}_p{start:yyyyMM}");
		assertEquals(PartitionMaintenance.policyFingerprint(a), PartitionMaintenance.policyFingerprint(defaulted));
		PartitionPolicy other = new PartitionPolicy("events", "sales", "events", PartitionInterval.MONTH, TOKYO, 2,
				Period.ofMonths(12), null);
		assertNotEquals(PartitionMaintenance.policyFingerprint(a), PartitionMaintenance.policyFingerprint(other));
		PartitionMaintenanceResult result = PartitionMaintenance.plan(catalog(), List.of(policy("x", null, "missing")),
				options());
		assertNull(result.results().getFirst().stateFingerprint());
		assertNull(result.results().getFirst().planId());
	}

	@Test
	void writesJsonAndText() {
		PartitionMaintenanceResult result = PartitionMaintenance.plan(catalog(),
				List.of(policy("events", "sales", "events"), policy("missing", "sales", "missing")), options());
		String json = PartitionPlanReport.toJson(result);
		assertTrue(json.contains("\"formatVersion\" : 1"), json);
		assertTrue(json.contains("\"baseTime\" : \"2026-12-05T01:00:00Z\""), json);
		assertTrue(json.contains("\"VALIDATION_FAILED\" : 1"), json);
		assertTrue(json.contains("\"code\" : \"TABLE_NOT_FOUND\""), json);
		String text = PartitionPlanReport.toText(result);
		assertTrue(text.contains("[UNSUPPORTED] events (sales.events)"), text);
		assertTrue(text.contains("[VALIDATION_FAILED] missing"), text);
		assertTrue(text.contains("validation failed: 1"), text);
	}
}
