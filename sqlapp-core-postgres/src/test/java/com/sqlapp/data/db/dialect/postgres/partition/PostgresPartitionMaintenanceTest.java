package com.sqlapp.data.db.dialect.postgres.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.time.Period;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.postgres.DialectHolder;
import com.sqlapp.data.db.dialect.postgres.metadata.Postgres100TableReader;
import com.sqlapp.data.db.partition.IdentifierLimit;
import com.sqlapp.data.db.partition.PartitionEnvironment;
import com.sqlapp.data.db.partition.PartitionInterval;
import com.sqlapp.data.db.partition.PartitionMaintenance;
import com.sqlapp.data.db.partition.PartitionMaintenanceResult;
import com.sqlapp.data.db.partition.PartitionPlanIssue.Code;
import com.sqlapp.data.db.partition.PartitionPlanOptions;
import com.sqlapp.data.db.partition.PartitionPlanReport;
import com.sqlapp.data.db.partition.PartitionPolicy;
import com.sqlapp.data.db.partition.PartitionPolicyResult;
import com.sqlapp.data.db.partition.PartitionPolicyResult.Status;
import com.sqlapp.data.db.partition.PartitionPrecondition;
import com.sqlapp.data.db.partition.PlannedPartition;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ReferenceColumn;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

/**
 * Policy to SQL through the PostgreSQL dialect, with tables as the table reader
 * gives them.
 */
class PostgresPartitionMaintenanceTest {

	private static final Instant NOW = Instant.parse("2026-12-05T01:00:00Z");
	private static final PartitionEnvironment ENVIRONMENT = new PartitionEnvironment("PostgreSQL", "17.2",
			IdentifierLimit.bytes(63, StandardCharsets.UTF_8));

	private static Table parent() {
		Table table = new Table("events");
		table.setSchemaName("public");
		table.getColumns().add(new Column("created_at").setDataType(DataType.TIMESTAMP_WITH_TIMEZONE));
		table.toPartitioning();
		table.getPartitioning().setPartitioningType("RANGE");
		table.getPartitioning().getPartitioningColumns().add(new ReferenceColumn("created_at"));
		return table;
	}

	/**
	 * A partition as read in a UTC session: low and high values keep the quotes.
	 */
	private static Table child(String name, String low, String high) {
		Table parentRef = new Table("events");
		parentRef.setSchemaName("public");
		Table table = new Table(name);
		table.setSchemaName("public");
		table.setPartitionParent(parentRef, low, high);
		return table;
	}

	private static Catalog catalog(Table... tables) {
		Catalog catalog = new Catalog();
		Schema schema = new Schema("public");
		schema.getTables().add(parent());
		for (Table table : tables) {
			schema.getTables().add(table);
		}
		catalog.getSchemas().add(schema);
		return catalog;
	}

	private static PartitionPolicy policy() {
		return new PartitionPolicy("events-monthly", "public", "events", PartitionInterval.MONTH,
				ZoneId.of("Asia/Tokyo"), 2, Period.ofMonths(3), null);
	}

	private static PartitionMaintenanceResult plan(Catalog catalog) {
		return PartitionMaintenance.plan(catalog, List.of(policy()),
				new PartitionPlanOptions(DialectHolder.postgreSQL170, ENVIRONMENT, NOW));
	}

	@Test
	void plansMissingPartitionsWithSql() {
		PartitionMaintenanceResult result = plan(
				catalog(child("events_p202612", "'2026-11-30 15:00:00+00'", "'2026-12-31 15:00:00+00'"),
						child("events_p202608", "'2026-07-31 15:00:00+00'", "'2026-08-31 15:00:00+00'")));
		PartitionPolicyResult policyResult = result.results().getFirst();
		assertEquals(Status.CHANGES, policyResult.status());
		List<PlannedPartition> creates = policyResult.plan().creates();
		assertEquals(List.of("events_p202701", "events_p202702"),
				creates.stream().map(PlannedPartition::name).toList());
		assertEquals(
				"CREATE TABLE public.events_p202701 PARTITION OF public.events FOR VALUES FROM "
						+ "('2027-01-01 00:00:00+09:00') TO ('2027-02-01 00:00:00+09:00')",
				creates.getFirst().sql().getFirst().getSqlText());
		assertTrue(creates.getFirst().isReady());
		assertTrue(creates.getFirst().transactional());
		// retention of 3 months back from December: September 1st in Tokyo
		assertEquals(List.of("events_p202608"),
				policyResult.plan().expired().stream().map(PlannedPartition::name).toList());
		String json = PartitionPlanReport.toJson(result);
		assertTrue(json.contains("\"CHANGES\" : 1"), json);
		assertTrue(json.contains("\"productName\" : \"PostgreSQL\""), json);
		assertTrue(json.contains("\"ready\" : true"), json);
	}

	@Test
	void reportsNoChange() {
		PartitionMaintenanceResult result = plan(
				catalog(child("a", "'2026-11-30 15:00:00+00'", "'2026-12-31 15:00:00+00'"),
						child("b", "'2026-12-31 15:00:00+00'", "'2027-01-31 15:00:00+00'"),
						child("c", "'2027-01-31 15:00:00+00'", "'2027-02-28 15:00:00+00'")));
		assertEquals(Status.NO_CHANGE, result.results().getFirst().status());
		assertTrue(result.isSuccessful());
	}

	@Test
	void findsPartitionsInAnotherSchema() {
		Table december = child("december", "'2026-11-30 15:00:00+00'", "'2026-12-31 15:00:00+00'");
		december.setSchemaName("children");
		Catalog catalog = catalog();
		Schema children = new Schema("children");
		children.getTables().add(december);
		catalog.getSchemas().add(children);
		PartitionPolicyResult policyResult = PartitionMaintenance.plan(catalog, List.of(policy()),
				new PartitionPlanOptions(DialectHolder.postgreSQL170, ENVIRONMENT, NOW)).results().getFirst();
		assertEquals(List.of("events_p202701", "events_p202702"),
				policyResult.plan().creates().stream().map(PlannedPartition::name).toList());
	}

	@Test
	void leavesTheDefaultPartitionCheckToTheDdl() {
		Table fallback = child("events_default", null, null);
		fallback.getSpecifics().put(Postgres100TableReader.PARTITION_BOUND_SPECIFIC, "DEFAULT");
		PartitionPolicyResult policyResult = plan(catalog(fallback)).results().getFirst();
		assertEquals(Status.CHANGES, policyResult.status());
		PlannedPartition create = policyResult.plan().creates().getFirst();
		assertEquals(PartitionPrecondition.Status.ENFORCED_BY_DDL, create.preconditions().getFirst().status());
		assertTrue(create.isReady());
		assertTrue(policyResult.issues().stream().anyMatch(i -> i.code() == Code.DEFAULT_PARTITION_PRESENT));
	}

	@Test
	void leavesOperationsNotReadyWhileTheIdentifierLimitIsUnknown() {
		PartitionPolicyResult policyResult = PartitionMaintenance
				.plan(catalog(), List.of(policy()),
						new PartitionPlanOptions(DialectHolder.postgreSQL170, PartitionEnvironment.UNKNOWN, NOW))
				.results().getFirst();
		assertFalse(policyResult.plan().creates().getFirst().isReady());
	}

	@Test
	void stopsOnAnOverlap() {
		PartitionPolicyResult policyResult = plan(
				catalog(child("odd", "'2027-01-15 00:00:00+00'", "'2027-02-15 00:00:00+00'"))).results().getFirst();
		assertEquals(Status.VALIDATION_FAILED, policyResult.status());
		assertTrue(policyResult.plan().stopped());
		assertTrue(policyResult.issues().stream().anyMatch(i -> i.code() == Code.OVERLAPPING_PARTITION));
	}

	@Test
	void reportsAnUnsupportedProduct() {
		PartitionMaintenanceResult result = PartitionMaintenance.plan(catalog(), List.of(policy()),
				new PartitionPlanOptions(DialectHolder.postgreSQL96,
						new PartitionEnvironment("PostgreSQL", "9.6.24", null), NOW));
		PartitionPolicyResult policyResult = result.results().getFirst();
		assertEquals(Status.UNSUPPORTED, policyResult.status());
		assertTrue(policyResult.issues().getFirst().message().contains("PostgreSQL 9.6.24"));
	}

	@Test
	void separatesStateFingerprintAndPlanId() {
		Table december = child("events_p202612", "'2026-11-30 15:00:00+00'", "'2026-12-31 15:00:00+00'");
		PartitionPolicyResult a = plan(catalog(december)).results().getFirst();
		PartitionPolicyResult sameState = PartitionMaintenance
				.plan(catalog(december), List.of(policy()),
						new PartitionPlanOptions(DialectHolder.postgreSQL170, ENVIRONMENT, NOW.plusSeconds(60)))
				.results().getFirst();
		PartitionPolicyResult otherState = plan(catalog()).results().getFirst();
		PartitionPolicyResult otherVersion = PartitionMaintenance
				.plan(catalog(december), List.of(policy()),
						new PartitionPlanOptions(DialectHolder.postgreSQL170,
								new PartitionEnvironment("PostgreSQL", "17.3", ENVIRONMENT.identifierLimit()), NOW))
				.results().getFirst();
		assertEquals(a.policyFingerprint(), sameState.policyFingerprint());
		assertEquals(a.stateFingerprint(), sameState.stateFingerprint());
		// the base time is part of the plan id
		assertNotEquals(a.planId(), sameState.planId());
		assertNotEquals(a.stateFingerprint(), otherState.stateFingerprint());
		assertNotEquals(a.stateFingerprint(), otherVersion.stateFingerprint());
	}

	@Test
	void observesTheIdentifierLimitInBytesOfTheServerEncoding() throws Exception {
		PartitionEnvironment environment = new PostgresPartitionInspector().observe(connection("63", "UTF8"));
		assertEquals("PostgreSQL", environment.productName());
		assertEquals("17.2", environment.productVersion());
		assertEquals(63, environment.identifierLimit().maxBytes());
		assertNull(environment.identifierLimit().maxCharacters());
		assertEquals(StandardCharsets.UTF_8, environment.identifierLimit().charset());
		PartitionEnvironment ascii = new PostgresPartitionInspector().observe(connection("63", "SQL_ASCII"));
		assertNull(ascii.identifierLimit().charset());
		assertEquals(IdentifierLimit.Result.UNKNOWN, ascii.identifierLimit().check("events_p202612"));
		assertEquals("EUC-JP", PostgresPartitionInspector.charset("EUC_JP").name());
	}

	private static Connection connection(String maxIdentifierLength, String serverEncoding) {
		AtomicBoolean read = new AtomicBoolean();
		ResultSet rs = (ResultSet) Proxy.newProxyInstance(PostgresPartitionMaintenanceTest.class.getClassLoader(),
				new Class<?>[] { ResultSet.class }, (proxy, method, args) -> switch (method.getName()) {
				case "next" -> !read.getAndSet(true);
				case "getString" -> (Integer) args[0] == 1 ? maxIdentifierLength : serverEncoding;
				case "close" -> null;
				default -> throw new UnsupportedOperationException(method.getName());
				});
		Statement statement = (Statement) Proxy.newProxyInstance(
				PostgresPartitionMaintenanceTest.class.getClassLoader(), new Class<?>[] { Statement.class },
				(proxy, method, args) -> switch (method.getName()) {
				case "executeQuery" -> rs;
				case "close" -> null;
				default -> throw new UnsupportedOperationException(method.getName());
				});
		DatabaseMetaData metaData = (DatabaseMetaData) Proxy.newProxyInstance(
				PostgresPartitionMaintenanceTest.class.getClassLoader(), new Class<?>[] { DatabaseMetaData.class },
				(proxy, method, args) -> switch (method.getName()) {
				case "getDatabaseProductName" -> "PostgreSQL";
				case "getDatabaseProductVersion" -> "17.2";
				default -> throw new UnsupportedOperationException(method.getName());
				});
		return (Connection) Proxy.newProxyInstance(PostgresPartitionMaintenanceTest.class.getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> switch (method.getName()) {
				case "getMetaData" -> metaData;
				case "createStatement" -> statement;
				default -> throw new UnsupportedOperationException(method.getName());
				});
	}

	@Test
	void tellsForeignAndPartitionedPartitionsApart() {
		Table foreign = child("events_f", "'2026-01-01 00:00:00+00'", "'2026-02-01 00:00:00+00'");
		foreign.getSpecifics()
				.put(com.sqlapp.data.db.dialect.postgres.metadata.PostgresTableReader.FOREIGN_TABLE_SPECIFIC, "true");
		Table partitioned = child("events_p", "'2026-02-01 00:00:00+00'", "'2026-03-01 00:00:00+00'");
		partitioned.toPartitioning();
		partitioned.getPartitioning().setPartitioningType("LIST");
		Table ordinary = child("events_o", "'2026-03-01 00:00:00+00'", "'2026-04-01 00:00:00+00'");
		ordinary.getSpecifics()
				.put(com.sqlapp.data.db.dialect.postgres.metadata.PostgresTableReader.DETACH_PENDING_SPECIFIC, "true");
		java.util.List<com.sqlapp.data.db.partition.ExistingPartition> found = new PostgresPartitionInspector()
				.partitionsOf(parent(), java.util.List.of(foreign, partitioned, ordinary));
		org.junit.jupiter.api.Assertions.assertEquals(
				java.util.List.of(com.sqlapp.data.db.partition.ExistingPartition.Kind.FOREIGN_TABLE,
						com.sqlapp.data.db.partition.ExistingPartition.Kind.PARTITIONED_TABLE,
						com.sqlapp.data.db.partition.ExistingPartition.Kind.TABLE),
				found.stream().map(com.sqlapp.data.db.partition.ExistingPartition::kind).toList());
		org.junit.jupiter.api.Assertions.assertEquals(java.util.List.of(false, false, true),
				found.stream().map(com.sqlapp.data.db.partition.ExistingPartition::detachPending).toList());
	}
}
