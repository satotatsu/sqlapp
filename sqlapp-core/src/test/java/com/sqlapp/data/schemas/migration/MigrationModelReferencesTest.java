/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core.
 */
package com.sqlapp.data.schemas.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.schemas.migration.MigrationModelReferences.Kind;
import com.sqlapp.data.schemas.migration.MigrationModelReferences.Reference;

class MigrationModelReferencesTest {

	@Test
	void findsDistinctReferencesInOrder() {
		final String sql = """
				SELECT c.id, o.total
				FROM /*$ref('stg_customer')*/stg_customer c
				JOIN (SELECT * FROM /*$source("raw_orders")*/main.raw_orders) o ON o.customer_id = c.id
				LEFT JOIN /*$ ref( 'stg_customer' ) */"Stg Customer" c2 ON c2.id = c.parent_id
				""";

		assertEquals(
				List.of(new Reference(Kind.REF, "stg_customer", List.of("stg_customer")),
						new Reference(Kind.SOURCE, "raw_orders", List.of("main", "raw_orders"))),
				MigrationModelReferences.find(sql));
	}

	@Test
	void takesTheShortFormNameFromThePlaceholder() {
		final String sql = """
				SELECT * FROM /*$ref*/stg_customer c
				JOIN /*$source*/erp."Order Lines" o ON o.id = c.id
				JOIN /*$ref*/staging.stg_region r ON r.id = c.region_id
				JOIN /*$ref */stg_customer c2 ON c2.id = c.parent_id
				""";

		assertEquals(
				List.of(new Reference(Kind.REF, null, List.of("stg_customer")),
						new Reference(Kind.SOURCE, null, List.of("erp", "Order Lines")),
						new Reference(Kind.REF, null, List.of("staging", "stg_region"))),
				MigrationModelReferences.find(sql));
		assertEquals(
				"SELECT * FROM M c\nJOIN S o ON o.id = c.id\nJOIN M r ON r.id = c.region_id\nJOIN M c2 ON c2.id = c.parent_id\n",
				MigrationModelReferences.resolve(sql, reference -> reference.kind() == Kind.REF ? "M" : "S"));
	}

	@Test
	void ignoresReferencesInCommentsAndLiterals() {
		final String sql = """
				-- FROM /*$ref('old_model')*/old_model
				SELECT '/*$ref*/x' AS a, "/*$ref*/y" AS b, $$ /*$ref*/z $$ AS c /* /*$ref*/w */
				FROM /*$ref*/stg_customer
				""";

		assertEquals(List.of(new Reference(Kind.REF, null, List.of("stg_customer"))),
				MigrationModelReferences.find(sql));
		assertTrue(MigrationModelReferences.resolve(sql, reference -> "M")
				.contains("-- FROM $ref('old_model')old_model\n"));
	}

	@Test
	void leavesTemplateVariablesThatOnlyStartLikeAReference() {
		final String sql = "SELECT /*$referenceColumn*/id, /*$sources*/x FROM t";

		assertTrue(MigrationModelReferences.find(sql).isEmpty());
	}

	@Test
	void stripsTerminatorsButKeepsTrailingComments() {
		assertEquals("SELECT 1 -- end", MigrationModelReferences.stripStatementEnd("SELECT 1; -- end\n"));
		assertEquals("SELECT 1\n-- end", MigrationModelReferences.stripStatementEnd("SELECT 1;\n-- end"));
		assertEquals("SELECT 1 /*END*/", MigrationModelReferences.stripStatementEnd("SELECT 1 /*END*/;;"));
		assertEquals("SELECT ';' AS x", MigrationModelReferences.stripStatementEnd("SELECT ';' AS x"));
		assertEquals("SELECT 1 -- a; b", MigrationModelReferences.stripStatementEnd("SELECT 1 -- a; b"));
	}

	@Test
	void replacesOnlyTheCommentAndItsPlaceholder() {
		final String sql = "SELECT * FROM (SELECT * FROM /*$source('raw')*/main.raw) r, /*$ref('顧客')*/顧客 k WHERE /*id*/1 = k.id";

		final String resolved = MigrationModelReferences.resolve(sql,
				reference -> reference.kind() == Kind.REF ? "\"m\".\"" + reference.name() + "\""
						: "read_csv('a$b.csv')");

		assertEquals("SELECT * FROM (SELECT * FROM read_csv('a$b.csv')) r, \"m\".\"顧客\" k WHERE /*id*/1 = k.id",
				resolved);
	}

	@Test
	void rejectsReferenceWithoutPlaceholder() {
		final IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
				() -> MigrationModelReferences.find("SELECT * FROM /*$ref('a')*/ WHERE 1=1"));

		assertTrue(e.getMessage().contains("placeholder"), e.getMessage());
		assertThrows(IllegalArgumentException.class, () -> MigrationModelReferences.find("SELECT * FROM /*$ref(a)*/a"));
	}

	@Test
	void sqlWithoutReferencesIsUnchanged() {
		final String sql = "SELECT /*$column*/id FROM t WHERE x = /*x*/1";

		assertTrue(MigrationModelReferences.find(sql).isEmpty());
		assertEquals(sql, MigrationModelReferences.resolve(sql, reference -> "unused"));
	}

	@Test
	void findsRelationsReadWithoutReferences() {
		final String sql = """
				WITH recent AS (SELECT * FROM staging.stg_order WHERE d > now() - INTERVAL 1 DAY),
				     totals(id, total) AS MATERIALIZED (SELECT id, sum(x) FROM "Order Lines" GROUP BY id)
				SELECT extract(year FROM r.d), trim(both ' ' FROM name), substring(name FROM 2)
				FROM recent r, raw_customer AS c, read_csv('a.csv') f, (SELECT 1 FROM dual) s, totals
				JOIN /*$ref*/stg_region g ON g.id = c.region_id
				LEFT JOIN LATERAL (SELECT * FROM stg_payment p WHERE p.id = c.id) p ON TRUE
				CROSS JOIN main.stg_item
				WHERE c.id IN (SELECT id FROM stg_blocked) AND name <> 'FROM stg_literal'
				-- FROM stg_comment
				""";

		assertEquals(
				List.of(List.of("staging", "stg_order"), List.of("Order Lines"), List.of("raw_customer"),
						List.of("dual"), List.of("stg_payment"), List.of("main", "stg_item"), List.of("stg_blocked")),
				MigrationModelReferences.directRelations(sql));
	}
}
