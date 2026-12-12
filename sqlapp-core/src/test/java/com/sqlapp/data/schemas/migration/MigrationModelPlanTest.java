/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core.
 */
package com.sqlapp.data.schemas.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.schemas.migration.MigrationModel.Materialization;

class MigrationModelPlanTest {

	private static MigrationModel model(final String name, final String sql) {
		return new MigrationModel(name, sql, Materialization.VIEW);
	}

	private static List<String> names(final List<MigrationModel> models) {
		return models.stream().map(MigrationModel::name).toList();
	}

	private static final MigrationModelSource RAW = MigrationModelSource.table("raw_customer", "main", "customer");

	@Test
	void ordersByDependencyAndKeepsDeclarationOrderOtherwise() {
		final var plan = MigrationModelPlan.of(List.of(
				model("report", "SELECT * FROM /*$ref('customer')*/customer JOIN /*$ref('region')*/region USING (id)"),
				model("region", "SELECT 1 AS id"),
				model("customer", "SELECT * FROM /*$ref('STG_CUSTOMER')*/stg_customer"),
				model("stg_customer", "SELECT * FROM /*$source('raw_customer')*/customer")), List.of(RAW));

		assertEquals(List.of("region", "stg_customer", "customer", "report"), names(plan.models()));
		assertEquals(List.of("customer", "region"), plan.dependencies("report"));
		assertEquals(List.of("stg_customer"), plan.dependencies("customer"));
		assertEquals(List.of("raw_customer"), plan.sourceDependencies("stg_customer"));
		assertEquals(List.of("stg_customer", "report"), names(plan.select(Set.of("report", "STG_CUSTOMER"))));
	}

	@Test
	void rejectsInvalidDefinitions() {
		final var cycle = assertThrows(IllegalArgumentException.class,
				() -> MigrationModelPlan.of(
						List.of(model("a", "SELECT * FROM /*$ref('b')*/b"), model("b", "SELECT * FROM /*$ref('c')*/c"),
								model("c", "SELECT * FROM /*$ref('a')*/a"), model("d", "SELECT 1")),
						List.of()));
		assertTrue(cycle.getMessage().contains("a -> b -> c -> a"), cycle.getMessage());

		assertThrows(IllegalArgumentException.class,
				() -> MigrationModelPlan.of(List.of(model("a", "SELECT * FROM /*$ref('a')*/a")), List.of()));
		assertThrows(IllegalArgumentException.class,
				() -> MigrationModelPlan.of(List.of(model("a", "SELECT 1"), model("A", "SELECT 2")), List.of()));
		assertThrows(IllegalArgumentException.class,
				() -> MigrationModelPlan.of(List.of(model("raw_customer", "SELECT 1")), List.of(RAW)));
		assertThrows(IllegalArgumentException.class, () -> model("bad name", "SELECT 1"));
		assertThrows(IllegalArgumentException.class, () -> new MigrationModelSource("s", null, "t", "f.csv", null));

		final var unknown = assertThrows(IllegalArgumentException.class, () -> MigrationModelPlan
				.of(List.of(model("a", "SELECT * FROM /*$ref('raw_customer')*/customer")), List.of(RAW)));
		assertTrue(unknown.getMessage().contains("source('raw_customer')"), unknown.getMessage());
		assertThrows(IllegalArgumentException.class, () -> MigrationModelPlan
				.of(List.of(model("a", "SELECT * FROM /*$source('missing')*/missing")), List.of(RAW)));
	}

	@Test
	void selectsModifiedModelsAndTheirDownstream() {
		final List<MigrationModel> before = List.of(model("stg", "SELECT * FROM /*$source('raw_customer')*/c"),
				model("customer", "SELECT * FROM /*$ref('stg')*/stg"), model("other", "SELECT 1 AS id"));
		final var previous = MigrationModelPlan.of(before, List.of(RAW));

		assertEquals(previous.fingerprint(), MigrationModelPlan.of(before, List.of(RAW)).fingerprint());
		assertTrue(
				MigrationModelPlan.of(before, List.of(RAW)).modifiedAndDownstream(previous.nodeManifest()).isEmpty());

		final var sqlChanged = MigrationModelPlan
				.of(List.of(model("stg", "SELECT id FROM /*$source('raw_customer')*/c"),
						model("customer", "SELECT * FROM /*$ref('stg')*/stg"), model("other", "SELECT 1 AS id"),
						model("added", "SELECT 2 AS id")), List.of(RAW));
		assertEquals(Set.of("stg", "customer", "added"), sqlChanged.modifiedAndDownstream(previous.nodeManifest()));
		assertNotEquals(previous.fingerprint(), sqlChanged.fingerprint());

		final var sourceChanged = MigrationModelPlan.of(before,
				List.of(MigrationModelSource.table("raw_customer", "main", "customer_v2")));
		assertEquals(Set.of("stg", "customer"), sourceChanged.modifiedAndDownstream(previous.nodeManifest()));

		final var materializationChanged = MigrationModelPlan.of(List.of(before.get(0), before.get(1),
				new MigrationModel("other", "SELECT 1 AS id", Materialization.TABLE)), List.of(RAW));
		assertEquals(Set.of("other"), materializationChanged.modifiedAndDownstream(previous.nodeManifest()));
	}

	@Test
	void validatesDeclaredColumns() {
		final var name = new MigrationModelColumn("NAME", com.sqlapp.data.db.datatype.DataType.VARCHAR, 50L, null,
				false);
		final var id = new MigrationModelColumn("ID", com.sqlapp.data.db.datatype.DataType.INT, null, null, false);
		final var model = new MigrationModel("customer", null, "SELECT 1 AS ID, 'a' AS NAME", Materialization.TABLE,
				null, List.of(id, name), List.of("id"));
		assertTrue(model.columns().get(0).notNull(), "primary key columns are NOT NULL");
		assertEquals("VARCHAR(50)", model.columns().get(1).typeText());

		assertThrows(IllegalArgumentException.class,
				() -> new MigrationModel("v", null, "SELECT 1", Materialization.VIEW, null, List.of(id), List.of()));
		assertThrows(IllegalArgumentException.class, () -> new MigrationModel("t", null, "SELECT 1",
				Materialization.TABLE, null, List.of(id), List.of("NAME")));
		assertThrows(IllegalArgumentException.class, () -> new MigrationModel("t", null, "SELECT 1",
				Materialization.TABLE, null, List.of(id, id), List.of()));
		assertThrows(IllegalArgumentException.class,
				() -> new MigrationModel("t", null, "SELECT 1", Materialization.TABLE, null, List.of(), List.of("ID")));
		final var noLength = assertThrows(IllegalArgumentException.class, () -> new MigrationModelColumn("NAME",
				com.sqlapp.data.db.datatype.DataType.VARCHAR, null, null, false));
		assertTrue(noLength.getMessage().contains("VARCHAR(50)"), noLength.getMessage());
		assertThrows(IllegalArgumentException.class,
				() -> new MigrationModelColumn("D", com.sqlapp.data.db.datatype.DataType.DECIMAL, 5L, 6, false));

		// Declared columns are part of the definition fingerprint.
		final var before = MigrationModelPlan.of(List.of(model), List.of());
		final var wider = new MigrationModel("customer", null, model.sql(), Materialization.TABLE, null, List.of(id,
				new MigrationModelColumn("NAME", com.sqlapp.data.db.datatype.DataType.VARCHAR, 60L, null, false)),
				List.of("ID"));
		assertEquals(Set.of("customer"),
				MigrationModelPlan.of(List.of(wider), List.of()).modifiedAndDownstream(before.nodeManifest()));
		// Models without declared columns keep their previous fingerprint.
		assertEquals(MigrationModelPlan.of(List.of(model("a", "SELECT 1")), List.of()).fingerprint(),
				MigrationModelPlan
						.of(List.of(new MigrationModel("a", null, "SELECT 1", Materialization.VIEW, null)), List.of())
						.fingerprint());
	}

	@Test
	void resolvesShortReferences() {
		final var plan = MigrationModelPlan.of(List.of(
				new MigrationModel("stg_customer", "staging", "SELECT * FROM /*$source*/main.customer",
						Materialization.VIEW, null),
				model("orders", "SELECT * FROM /*$source*/raw_orders"),
				model("report", "SELECT * FROM /*$ref*/staging.stg_customer c JOIN /*$ref*/\"ORDERS\" o USING (id)")),
				List.of(RAW, MigrationModelSource.table("raw_orders", "erp", "orders_v2")));

		assertEquals(List.of("stg_customer", "orders"), plan.dependencies("report"));
		assertEquals(List.of("raw_customer"), plan.sourceDependencies("stg_customer"));
		assertEquals(List.of("raw_orders"), plan.sourceDependencies("orders"));
		plan.checkReferences("SELECT * FROM /*$ref*/report WHERE id NOT IN (SELECT id FROM /*$source*/customer)",
				"test");
		assertThrows(IllegalArgumentException.class,
				() -> plan.checkReferences("SELECT * FROM /*$ref*/missing", "test"));
	}

	@Test
	void rejectsShortReferencesThatDoNotIdentifyOneRelation() {
		final var wrongSchema = assertThrows(IllegalArgumentException.class,
				() -> MigrationModelPlan
						.of(List.of(new MigrationModel("stg", "staging", "SELECT 1 AS id", Materialization.VIEW, null),
								model("report", "SELECT * FROM /*$ref*/main.stg")), List.of()));
		assertTrue(wrongSchema.getMessage().contains("schema staging"), wrongSchema.getMessage());

		final var ambiguous = assertThrows(IllegalArgumentException.class,
				() -> MigrationModelPlan.of(List.of(model("report", "SELECT * FROM /*$source*/customer")),
						List.of(RAW, MigrationModelSource.table("crm_customer", "crm", "customer"))));
		assertTrue(ambiguous.getMessage().contains("several sources"), ambiguous.getMessage());

		final var undeclared = assertThrows(IllegalArgumentException.class, () -> MigrationModelPlan
				.of(List.of(model("report", "SELECT * FROM /*$source*/erp.customer")), List.of(RAW)));
		assertTrue(undeclared.getMessage().contains("undeclared source"), undeclared.getMessage());

		assertThrows(IllegalArgumentException.class,
				() -> new MigrationModel("m", null, "SELECT 1", Materialization.VIEW, java.util.Map.of("ref", 1)));
	}

	@Test
	void fingerprintsFileSourcesByTheirConfiguredPath() {
		final java.util.function.Function<String, MigrationModelPlan> plan = directory -> MigrationModelPlan.of(
				List.of(model("report", "SELECT * FROM /*$source('raw')*/raw")), List.of(new MigrationModelSource("raw",
						null, null, directory + "/data/raw.csv", null, "data/raw.csv")));

		assertEquals(plan.apply("/home/a/project").lineageFingerprint("report"),
				plan.apply("C:/work/project").lineageFingerprint("report"));
		assertEquals(plan.apply("/home/a/project").nodeManifest(), plan.apply("/ci/checkout").nodeManifest());
	}

	@Test
	void warnsAboutRelationsReadWithoutReferences() {
		final var plan = MigrationModelPlan.of(List.of(model("stg_order", "SELECT * FROM /*$source*/raw_customer"),
				model("report",
						"SELECT * FROM stg_order o JOIN main.customer c USING (id) JOIN /*$ref*/stg_order x USING (id)"),
				model("clean", "SELECT * FROM /*$ref*/stg_order")), List.of(RAW));

		assertEquals(List.of(
				"Model report reads model stg_order as stg_order without a reference, so it is not a dependency"
						+ " and may be built later. Write /*$ref*/stg_order.",
				"Model report reads the table of source raw_customer as main.customer without a reference, so the"
						+ " lineage misses it. Write /*$source*/main.customer."),
				plan.warnings());
	}
}
