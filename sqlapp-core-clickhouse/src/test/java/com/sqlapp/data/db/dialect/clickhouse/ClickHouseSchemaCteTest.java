/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.*;

class ClickHouseSchemaCteTest {
	@Test
	void chainedCtesResolvePhysicalDependenciesWithoutQualifyingLocalNames() {
		var schema = schema();
		var view = new View("v").setStatement(
				"WITH first_cte AS (SELECT id, 'WITH FROM absent' AS text FROM source), second_cte AS (SELECT id FROM first_cte) SELECT a.id FROM second_cte a JOIN first_cte b ON a.id=b.id");
		schema.getViews().add(view);
		String original = String.join(" ", view.getStatement());
		var sql = plan(empty(), schema);
		assertEquals(2, sql.size());
		assertTrue(sql.getFirst().contains("CREATE TABLE"));
		assertTrue(sql.getLast().contains("FROM `db`.source"), sql.toString());
		assertTrue(sql.getLast().contains("FROM first_cte"), sql.toString());
		assertTrue(sql.getLast().contains("FROM second_cte"), sql.toString());
		assertFalse(sql.getLast().contains("`db`.first_cte"));
		assertFalse(sql.getLast().contains("`db`.second_cte"));
		assertEquals(original, String.join(" ", view.getStatement()));
		var target = schema.clone();
		target.getTables().clear();
		assertThrows(UnsupportedOperationException.class, () -> plan(schema, target));
		var drop = plan(schema, empty());
		assertTrue(drop.getFirst().startsWith("DROP VIEW"));
	}

	@Test
	void quotedCteNamesCanShadowRelationsAndCompleteDdlRemainsAuthoritative() {
		var schema = schema();
		String ddl = "CREATE VIEW db.v AS WITH `source` AS (SELECT id FROM db.source), `東京.CTE` AS (SELECT id FROM `source`) SELECT id FROM `東京.CTE`";
		schema.getViews().add(new View("v").setDefinition(ddl));
		assertEquals(ddl, plan(empty(), schema).getLast());
		var bad = schema.clone();
		bad.getViews().getFirst().setDefinition(ddl.replace("FROM db.source", "FROM source"));
		assertThrows(UnsupportedOperationException.class, () -> plan(empty(), bad));
	}

	@Test
	void recursiveForwardNestedAndAmbiguousCtesFailClosed() {
		for (String query : List.of("WITH RECURSIVE x AS (SELECT id FROM source) SELECT * FROM x",
				"WITH source AS (SELECT id FROM source) SELECT * FROM source",
				"WITH a AS (SELECT * FROM b), b AS (SELECT * FROM source) SELECT * FROM a",
				"WITH a AS (WITH b AS (SELECT * FROM source) SELECT * FROM b) SELECT * FROM a",
				"WITH a(id) AS (SELECT id FROM source) SELECT * FROM a",
				"WITH a AS (SELECT 1), a AS (SELECT 2) SELECT * FROM a", "WITH a AS (SELECT * FROM absent) SELECT 1",
				"WITH a AS (SELECT * FROM source) SELECT * FROM a UNION ALL SELECT * FROM a",
				"WITH a AS (SELECT * FROM numbers(3)) SELECT * FROM a")) {
			var schema = schema();
			schema.getViews().add(new View("v").setStatement(query));
			assertThrows(UnsupportedOperationException.class, () -> plan(empty(), schema), query);
		}
	}

	@Test
	void cteDeclarationCountIsBounded() {
		var declarations = new java.util.ArrayList<String>();
		for (int i = 0; i < 257; i++)
			declarations.add("cte" + i + " AS (SELECT 1 AS id)");
		var schema = schema();
		schema.getViews()
				.add(new View("v").setStatement("WITH " + String.join(", ", declarations) + " SELECT * FROM cte0"));
		assertThrows(UnsupportedOperationException.class, () -> plan(empty(), schema));
	}

	@Test
	void cteNamesDoNotEscapeTheirEnclosingProjectionQuery() {
		var schema = empty();
		schema.getTables().add(new Table("source").setDefinition(
				"CREATE TABLE db.source (id Int32, PROJECTION p (WITH local_set AS (SELECT 1 AS id) SELECT id FROM local_set ORDER BY id), present UInt8 DEFAULT id IN local_set) ENGINE=MergeTree ORDER BY id"));
		assertThrows(UnsupportedOperationException.class, () -> plan(empty(), schema));
	}

	private Schema empty() {
		var schema = new Schema("db");
		schema.setDialect(DialectHolder.defaultDialect);
		return schema;
	}

	private Schema schema() {
		var schema = empty();
		var table = new Table("source");
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNullable(false));
		schema.getTables().add(table);
		return schema;
	}

	private List<String> plan(Schema before, Schema after) {
		return DialectHolder.defaultDialect.createSqlFactoryRegistry()
				.createSql(before.diff(after, new DefaultSchemaEqualsHandler())).stream().map(op -> op.getSqlText())
				.toList();
	}
}
