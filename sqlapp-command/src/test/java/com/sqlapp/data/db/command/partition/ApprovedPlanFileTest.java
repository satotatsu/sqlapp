package com.sqlapp.data.db.command.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.Period;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.postgres.DialectHolder;
import com.sqlapp.data.db.partition.DatabaseIdentity;
import com.sqlapp.data.db.partition.IdentifierLimit;
import com.sqlapp.data.db.partition.ParentTableIdentity;
import com.sqlapp.data.db.partition.PartitionApprovedPlan;
import com.sqlapp.data.db.partition.PartitionApprovedPlan.ApprovedParent;
import com.sqlapp.data.db.partition.PartitionEnvironment;
import com.sqlapp.data.db.partition.PartitionInterval;
import com.sqlapp.data.db.partition.PartitionMaintenance;
import com.sqlapp.data.db.partition.PartitionMaintenanceResult;
import com.sqlapp.data.db.partition.PartitionPlanOptions;
import com.sqlapp.data.db.partition.PartitionPlanReport;
import com.sqlapp.data.db.partition.PartitionPlanTargets;
import com.sqlapp.data.db.partition.PartitionPolicy;
import com.sqlapp.data.db.partition.PartitionPolicyResult;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ReferenceColumn;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.exceptions.CommandException;

class ApprovedPlanFileTest {

	private static final DatabaseIdentity IDENTITY = new DatabaseIdentity("7300000000000000001", "16384", "app");

	private static PartitionMaintenanceResult plan() {
		Table parent = new Table("events");
		parent.setSchemaName("public");
		parent.getColumns().add(new Column("created_at").setDataType(DataType.TIMESTAMP_WITH_TIMEZONE));
		parent.toPartitioning();
		parent.getPartitioning().setPartitioningType("RANGE");
		parent.getPartitioning().getPartitioningColumns().add(new ReferenceColumn("created_at"));
		Catalog catalog = new Catalog();
		Schema schema = new Schema("public");
		schema.getTables().add(parent);
		catalog.getSchemas().add(schema);
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "public", "events", PartitionInterval.MONTH,
				ZoneId.of("Asia/Tokyo"), 1, Period.ofMonths(12), null);
		return PartitionMaintenance.plan(catalog, List.of(policy),
				new PartitionPlanOptions(DialectHolder.postgreSQL170,
						new PartitionEnvironment("PostgreSQL", "18.4",
								IdentifierLimit.bytes(63, StandardCharsets.UTF_8)),
						Instant.parse("2026-12-05T01:00:00Z")));
	}

	@Test
	void readsBackTheApprovedPartsOfAPlan() {
		PartitionMaintenanceResult result = plan();
		ParentTableIdentity parent = new ParentTableIdentity(4294967295L, "public", "events");
		String json = PartitionPlanReport.toJson(result,
				new PartitionPlanTargets(IDENTITY, Map.of("events-monthly", parent)));
		PartitionApprovedPlan approved = ApprovedPlanFile.read(json);
		assertEquals(IDENTITY, approved.identity());
		PartitionPolicyResult policyResult = result.results().getFirst();
		ApprovedParent approvedParent = approved.parent("events-monthly");
		assertEquals(parent, approvedParent.parent());
		assertEquals(policyResult.policyFingerprint(), approvedParent.policyFingerprint());
		assertEquals(policyResult.stateFingerprint(), approvedParent.stateFingerprint());
		assertEquals(PartitionApprovedPlan.operations(policyResult.plan()), approvedParent.operations());
		assertEquals(2, approvedParent.operations().size());
		assertEquals("2026-12-01T00:00+09:00", approvedParent.operations().getFirst().lower());
	}

	@Test
	void refusesAPlanThatDoesNotIdentifyItsDatabase() {
		String json = PartitionPlanReport.toJson(plan(),
				new PartitionPlanTargets(new DatabaseIdentity(null, "16384", "app"), Map.of()));
		CommandException e = assertThrows(CommandException.class, () -> ApprovedPlanFile.read(json));
		assertTrue(e.getMessage().contains("does not identify its database"), e.getMessage());
	}

	@Test
	void refusesOtherFiles() {
		assertThrows(CommandException.class, () -> ApprovedPlanFile.read("{\"formatVersion\": 2}"));
		assertThrows(CommandException.class, () -> ApprovedPlanFile.read("not json"));
		assertThrows(CommandException.class, () -> ApprovedPlanFile.read("[]"));
	}
}
