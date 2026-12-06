/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.*;

class ClickHouseSchemaScalarWithTest {
	@Test
	void scalarExpressionsAndCtesKeepFunctionAndTableDependencies() {
		var schema = schema();
		var udf = new Function("threshold_fn").setStatement("x+1");
		udf.getArguments().add(new NamedArgument("x"));
		schema.getFunctions().add(udf);
		schema.getViews().add(new View("v").setStatement(
				"WITH CAST(threshold_fn(1) AS Int32) AS threshold, selected AS (SELECT id FROM source WHERE id>=threshold) SELECT id FROM selected"));
		var sql = plan(empty(), schema);
		assertEquals(3, sql.size());
		assertTrue(sql.getFirst().contains("CREATE FUNCTION `threshold_fn`"));
		assertTrue(sql.getLast().contains("FROM `db`.source"));
		assertTrue(sql.getLast().contains("FROM selected"));
		var bad = schema.clone();
		bad.getFunctions().clear();
		assertThrows(UnsupportedOperationException.class, () -> plan(schema, bad));
	}

	@Test
	void scalarAliasesLiteralsAndInnerCastAsAreNotTableReferences() {
		var schema = schema();
		String body = "WITH CAST(1 AS Int32) + 1 AS threshold, threshold + 1 AS next_value, 'WITH FROM absent' AS text SELECT id, text FROM source WHERE id>=next_value";
		schema.getViews().add(new View("v").setStatement(body));
		var sql = plan(empty(), schema).getLast();
		assertTrue(sql.contains("FROM `db`.source"));
		assertFalse(sql.contains("`db`.threshold"));
		assertEquals(body, String.join("\n", schema.getViews().getFirst().getStatement()));
		var nativeSchema = schema();
		String ddl = "CREATE VIEW db.v AS WITH 2 AS threshold SELECT id FROM db.source WHERE id>=threshold";
		nativeSchema.getViews().add(new View("v").setDefinition(ddl));
		assertEquals(ddl, plan(empty(), nativeSchema).getLast());
	}

	@Test
	void unsafeScalarScopesAndUnsupportedFormsFailClosed() {
		for (String query : List.of("WITH 1 AS source SELECT * FROM source",
				"WITH 1 AS source SELECT id FROM db.source WHERE id IN source", "WITH 1 AS f SELECT f(id) FROM source",
				"WITH x -> x+1 AS f SELECT f(id) FROM source", "WITH (SELECT id FROM source) AS value SELECT value",
				"WITH 1 AS value, selected AS (SELECT * FROM value) SELECT * FROM selected",
				"WITH 1 AS value, value AS (SELECT id FROM source) SELECT * FROM value",
				"WITH 1 value SELECT * FROM source")) {
			var schema = schema();
			schema.getViews().add(new View("v").setStatement(query));
			assertThrows(UnsupportedOperationException.class, () -> plan(empty(), schema), query);
		}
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
