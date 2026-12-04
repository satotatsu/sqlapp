/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class ClickHouseSchemaLifecycleTest {
	@Test
	void createsDependenciesFirstAndDropsDependentsFirst() {
		var full = chain();
		var sql = plan(empty(), full);
		before(sql, "CREATE FUNCTION `base`", "CREATE FUNCTION `higher`");
		before(sql, "CREATE FUNCTION `higher`", "CREATE TABLE IF NOT EXISTS `db`.`source`");
		before(sql, "CREATE TABLE IF NOT EXISTS `db`.`source`", "CREATE VIEW `db`.`first`");
		before(sql, "CREATE VIEW `db`.`first`", "CREATE VIEW `db`.`second`");
		before(sql, "CREATE VIEW `db`.`second`", "CREATE MATERIALIZED VIEW db.mv");
		before(sql, "CREATE TABLE IF NOT EXISTS `db`.`sink`", "CREATE MATERIALIZED VIEW db.mv");
		before(sql, "CREATE TABLE IF NOT EXISTS `db`.`source`", "ADD PROJECTION");
		assertTrue(sql.stream().anyMatch(text -> text.contains("FROM `db`.source")), sql.toString());
		sql = plan(full, empty());
		before(sql, "DROP TABLE `db`.`mv`", "DROP VIEW `db`.`second`");
		before(sql, "DROP VIEW `db`.`second`", "DROP VIEW `db`.`first`");
		before(sql, "DROP VIEW `db`.`first`", "DROP TABLE `db`.`source`");
		before(sql, "DROP PROJECTION", "DROP TABLE `db`.`source`");
		before(sql, "DROP TABLE `db`.`source`", "DROP FUNCTION `higher`");
		before(sql, "DROP FUNCTION `higher`", "DROP FUNCTION `base`");
	}

	@Test
	void missingReferencesRetainedDependentsAndCyclesRejectTheWholePlan() {
		var full = chain();
		var target = full.clone();
		target.getTables().remove("source");
		var missing = target;
		assertThrows(UnsupportedOperationException.class, () -> plan(full, missing));
		target = full.clone();
		target.getFunctions().remove("base");
		var missingFunction = target;
		assertThrows(UnsupportedOperationException.class, () -> plan(full, missingFunction));
		var cycle = empty();
		cycle.getViews().add(new View("a").setStatement("SELECT * FROM b"));
		cycle.getViews().add(new View("b").setStatement("SELECT * FROM a"));
		assertThrows(UnsupportedOperationException.class, () -> plan(empty(), cycle));
		var recursive = empty();
		recursive.getFunctions().add(function("f", "f(x)"));
		assertThrows(UnsupportedOperationException.class, () -> plan(empty(), recursive));
	}

	@Test
	void lexerHandlesQuotedIdentitiesLiteralsCommentsJoinsAndTableSets() {
		var target = empty();
		target.getTables().add(table("source.dot"));
		target.getTables().add(table("other"));
		target.getViews().add(new View("v").setStatement(
				"SELECT a.id, 'FROM missing; JOIN absent' AS text FROM `db`.`source.dot` a /* FROM absent */ JOIN other b ON a.id=b.id WHERE a.id IN other -- JOIN absent\n"));
		assertEquals(3, plan(empty(), target).size());
	}

	@Test
	void ambiguousQueriesAndUnmodeledEnginesFailClosed() {
		for (String query : List.of("WITH RECURSIVE x AS (SELECT 1) SELECT * FROM x", "SELECT * FROM (SELECT 1)",
				"SELECT * FROM numbers(10)", "SELECT * FROM elsewhere.source", "SELECT 1; DROP TABLE source",
				"SELECT in(1, source)", "SELECT dictGet('d', 'v', 1)", "SELECT $$--$$ FROM source",
				"SELECT {name:Identifier}")) {
			var target = empty();
			target.getViews().add(new View("v").setStatement(query));
			assertThrows(UnsupportedOperationException.class, () -> plan(empty(), target), query);
		}
		var target = empty();
		var table = table("distributed");
		table.getSpecifics().put("clickhouse.engine", "Distributed('cluster','db','source')");
		target.getTables().add(table);
		assertThrows(UnsupportedOperationException.class, () -> plan(empty(), target));
	}

	@Test
	void quotedPunctuationNeverChangesDependencyScope() {
		var target = empty();
		target.getTables().add(table(")"));
		target.getTables().add(table("other"));
		target.getViews().add(
				new View("v").setStatement("SELECT `(`.id FROM `db`.`)` AS `(`, other AS `)` WHERE `(`.id IN (1,2)"));
		assertEquals(3, plan(empty(), target).size());
	}

	@Test
	void authoritativeIdentityTemporaryTablesAndUnsafeRewiringAreRejected() {
		var target = empty();
		target.getTables().add(table("a").setDefinition("CREATE TABLE db.b (id Int32) ENGINE=Memory"));
		assertThrows(UnsupportedOperationException.class, () -> plan(empty(), target));
		target.getTables().clear();
		target.getTables().add(table("a").setTableType(Table.TableType.Temporary));
		assertThrows(UnsupportedOperationException.class, () -> plan(empty(), target));
		var before = empty();
		before.getFunctions().add(function("base", "x+1"));
		before.getFunctions().add(function("kept", "base(x)"));
		var after = before.clone();
		after.getFunctions().remove("base");
		after.getFunctions().get("kept").setStatement("x+1");
		assertThrows(UnsupportedOperationException.class, () -> plan(before, after));
		var nativeTarget = empty();
		nativeTarget.getTables().add(table("source"));
		nativeTarget.getViews().add(new View("v").setDefinition("CREATE VIEW db.v AS SELECT id FROM source"));
		assertThrows(UnsupportedOperationException.class, () -> plan(empty(), nativeTarget));
	}

	@Test
	void embeddedNativeProjectionIsNotCreatedTwiceAndContradictionsFail() {
		var target = empty();
		var table = table("source").setDefinition(
				"CREATE TABLE db.source (id Int32, PROJECTION by_id (SELECT id ORDER BY id)) ENGINE=MergeTree ORDER BY id");
		target.getTables().add(table);
		target.getProjections().add(projection());
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		registry.getOptions().setCreateIfNotExists(false);
		assertEquals(1, registry.createSql(empty().diff(target, new DefaultSchemaEqualsHandler())).size());
		target.getProjections().getFirst().setStatement("SELECT id+1 ORDER BY id");
		assertThrows(IllegalArgumentException.class, () -> plan(empty(), target));
	}

	@Test
	void newFunctionsPrecedeDependentModificationsAndProjectionDropsPrecedeColumnDrops() {
		var before = empty();
		before.getFunctions().add(function("existing", "x+1"));
		var after = before.clone();
		after.getFunctions().getFirst().setStatement("added(x)+1");
		after.getFunctions().add(function("added", "x*2"));
		before(plan(before, after), "CREATE FUNCTION `added`", "CREATE OR REPLACE FUNCTION `existing`");
		before = empty();
		var source = table("source");
		source.getColumns().add(new Column("other").setDataType(DataType.INT).setNullable(false));
		before.getTables().add(source);
		before.getProjections().add(projection().setStatement("SELECT other ORDER BY other"));
		after = before.clone();
		after.getProjections().clear();
		after.getTables().getFirst().getColumns().remove("other");
		before(plan(before, after), "DROP PROJECTION", "DROP COLUMN");
	}

	private Schema empty() {
		var schema = new Schema("db");
		schema.setDialect(DialectHolder.defaultDialect);
		return schema;
	}

	private Table table(String name) {
		var table = new Table(name);
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNullable(false));
		return table;
	}

	private Function function(String name, String body) {
		var function = new Function(name).setStatement(body);
		function.getArguments().add(new NamedArgument("x"));
		return function;
	}

	private Projection projection() {
		var p = new Projection("source/by_id").setTableName("source").setTableSchemaName("db")
				.setStatement("SELECT id ORDER BY id");
		p.getSpecifics().put("clickhouse.name", "by_id");
		return p;
	}

	private Schema chain() {
		var schema = empty();
		schema.getFunctions().add(function("higher", "base(x)+1"));
		schema.getFunctions().add(function("base", "x+1"));
		schema.getTables().add(table("sink"));
		var source = table("source");
		source.getColumns().getFirst().setDefaultValue("higher(1)");
		schema.getTables().add(source);
		schema.getViews().add(new View("second").setStatement("SELECT id FROM first"));
		schema.getViews().add(new View("first").setStatement("SELECT id FROM source"));
		schema.getMviews().add(new Mview("mv")
				.setDefinition("CREATE MATERIALIZED VIEW db.mv TO db.sink (id Int32) AS SELECT id FROM db.second"));
		schema.getProjections().add(projection());
		return schema;
	}

	private List<String> plan(Schema before, Schema after) {
		return DialectHolder.defaultDialect.createSqlFactoryRegistry()
				.createSql(before.diff(after, new DefaultSchemaEqualsHandler())).stream().map(op -> op.getSqlText())
				.toList();
	}

	private void before(List<String> sql, String first, String second) {
		int a = -1, b = -1;
		for (int i = 0; i < sql.size(); i++) {
			if (sql.get(i).contains(first))
				a = i;
			if (sql.get(i).contains(second))
				b = i;
		}
		assertTrue(a >= 0 && b >= 0 && a < b, first + " before " + second + ": " + sql);
	}
}
