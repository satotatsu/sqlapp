/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.migration;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import com.sqlapp.jdbc.bulk.MigrationModelExecutor;

class MigrationModelStorageTest {
	private MigrationModel model(MigrationModel.Storage storage) {
		return new MigrationModel("sales", null, "SELECT 1 AS id", MigrationModel.Materialization.TABLE, Map.of(),
				List.of(), List.of(), storage);
	}

	@Test
	void defaultsKeepExistingFingerprints() {
		var old = new MigrationModel("sales", "SELECT 1 AS id", MigrationModel.Materialization.TABLE);
		assertEquals(MigrationModel.Storage.DEFAULT, old.storage());
		assertEquals(MigrationModelPlan.of(List.of(old), List.of()).fingerprint(),
				MigrationModelPlan.of(List.of(model(null)), List.of()).fingerprint());
	}

	@Test
	void explicitStorageIsIncludedInLineage() {
		assertNotEquals(
				MigrationModelPlan.of(List.of(model(MigrationModel.Storage.ROWSTORE)), List.of())
						.lineageFingerprint("sales"),
				MigrationModelPlan.of(List.of(model(MigrationModel.Storage.COLUMNSTORE)), List.of())
						.lineageFingerprint("sales"));
	}

	@Test
	void viewsRejectPhysicalStorage() {
		assertThrows(IllegalArgumentException.class,
				() -> new MigrationModel("sales", null, "SELECT 1 AS id", MigrationModel.Materialization.VIEW, Map.of(),
						List.of(), List.of(), MigrationModel.Storage.COLUMNSTORE));
	}

	@Test
	void unsupportedEnginesDoNotIgnoreStorage() throws Exception {
		MigrationModelExecutor executor = new MigrationModelExecutor() {
			public String identifier(String name) {
				return name;
			}

			public String relation(MigrationModel model) {
				return model.name();
			}

			public String sourceRelation(MigrationModelSource source) {
				return source.tableName();
			}

			public String fixtureRelation(MigrationModelUnitTest.Fixture fixture) {
				return fixture.sql();
			}

			public void materialize(java.sql.Connection connection, MigrationModel model, String sql) {
			}
		};
		executor.validateModels(null, List.of(model(MigrationModel.Storage.DEFAULT)));
		assertThrows(IllegalArgumentException.class,
				() -> executor.validateModels(null, List.of(model(MigrationModel.Storage.COLUMNSTORE))));
	}
}
