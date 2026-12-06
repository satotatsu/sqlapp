/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.DriverManager;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.clickhouse.ClickHouse;
import com.sqlapp.data.schemas.*;

class ClickHouseSchemaLifecycleIntegrationTest extends ClickHouseDockerTestSupport {
	@Test
	void createsAndDropsAReadSchemaWithViewsFunctionsMaterializedViewsAndProjections() throws Exception {
		String database = "sqlapp_test_lifecycle_" + UUID.randomUUID().toString().replace("-", "");
		String base = database + "_base", higher = database + "_higher";
		try (var connection = DriverManager.getConnection(sourceUrl(), "default", "");
				var statement = connection.createStatement()) {
			var dialect = assertInstanceOf(ClickHouse.class, DialectResolver.getInstance().getDialect(connection));
			statement.execute("CREATE DATABASE " + dialect.quote(database) + " ENGINE=Atomic");
			try {
				var empty = new Schema(database).setDialect(dialect);
				var target = empty.clone();
				target.getFunctions().add(function(higher, base + "(x)+1"));
				target.getFunctions().add(function(base, "x+1"));
				target.getTables().add(table("sink"));
				var source = table("source");
				source.getColumns().getFirst().setDefaultValue(higher + "(1)");
				target.getTables().add(source);
				target.getViews()
						.add(new View("second").setStatement("SELECT id FROM " + dialect.quote(database) + ".`first`"));
				target.getViews().add(new View("first").setStatement("SELECT id FROM source"));
				target.getMviews()
						.add(new Mview("mv").setDefinition("CREATE MATERIALIZED VIEW " + dialect.quote(database)
								+ ".mv TO " + dialect.quote(database) + ".sink AS SELECT " + higher + "(id) AS id FROM "
								+ dialect.quote(database) + ".source"));
				var projection = new Projection("source/by_id").setTableName("source").setTableSchemaName(database)
						.setStatement("SELECT id ORDER BY id");
				projection.getSpecifics().put("clickhouse.name", "by_id");
				target.getProjections().add(projection);
				var registry = dialect.createSqlFactoryRegistry();
				var create = registry.createSql(empty.diff(target, new DefaultSchemaEqualsHandler()));
				assertEquals(8, create.size());
				for (var operation : create)
					statement.execute(operation.getSqlText());
				statement.execute("INSERT INTO " + dialect.quote(database) + ".source VALUES (3)");
				for (String relation : List.of("source", "first", "second", "sink"))
					try (var rows = statement.executeQuery(
							"SELECT id FROM " + dialect.quote(database) + "." + dialect.quote(relation))) {
						assertTrue(rows.next());
						assertEquals(relation.equals("sink") ? 5 : 3, rows.getInt(1));
						assertFalse(rows.next());
					}
				var read = dialect.readSchema(connection, database);
				var global = dialect.readSchema(connection, "default");
				for (String name : List.of(base, higher))
					read.getFunctions().add(global.getFunctions().get(name).clone().setSchemaName(database));
				assertEquals(1, read.getProjections().size());
				var invalid = read.clone();
				invalid.getTables().remove("source");
				invalid.getProjections().clear();
				assertThrows(UnsupportedOperationException.class,
						() -> registry.createSql(read.diff(invalid, new DefaultSchemaEqualsHandler())));
				var drained = read.clone();
				drained.getFunctions().clear();
				drained.getTables().clear();
				drained.getViews().clear();
				drained.getMviews().clear();
				drained.getProjections().clear();
				var drop = registry.createSql(read.diff(drained, new DefaultSchemaEqualsHandler()));
				assertEquals(8, drop.size());
				for (var operation : drop)
					statement.execute(operation.getSqlText());
				var deleted = dialect.readSchema(connection, database);
				assertTrue(deleted.getTables().isEmpty());
				assertTrue(deleted.getViews().isEmpty());
				assertTrue(deleted.getMviews().isEmpty());
				assertTrue(deleted.getProjections().isEmpty());
				var globalsAfter = dialect.readSchema(connection, "default");
				assertNull(globalsAfter.getFunctions().get(base));
				assertNull(globalsAfter.getFunctions().get(higher));
			} finally {
				statement.execute("DROP DATABASE IF EXISTS " + dialect.quote(database) + " SYNC");
				statement.execute("DROP FUNCTION IF EXISTS " + dialect.quote(higher));
				statement.execute("DROP FUNCTION IF EXISTS " + dialect.quote(base));
			}
		}
	}

	@Test
	void projectionRemovalPrecedesColumnDropAndNewProjectionFollowsColumnAdd() throws Exception {
		String database = "sqlapp_test_lifecycle_columns_" + UUID.randomUUID().toString().replace("-", "");
		try (var connection = DriverManager.getConnection(sourceUrl(), "default", "");
				var statement = connection.createStatement()) {
			var dialect = assertInstanceOf(ClickHouse.class, DialectResolver.getInstance().getDialect(connection));
			statement.execute("CREATE DATABASE " + dialect.quote(database) + " ENGINE=Atomic");
			try {
				statement.execute("CREATE TABLE " + dialect.quote(database)
						+ ".events (id Int32, extra Int32, PROJECTION p (SELECT extra ORDER BY extra)) ENGINE=MergeTree ORDER BY id");
				statement.execute("INSERT INTO " + dialect.quote(database) + ".events VALUES (1,2)");
				var registry = dialect.createSqlFactoryRegistry();
				var before = dialect.readSchema(connection, database);
				before.getTables().getFirst().setDefinition((String) null);
				var after = before.clone();
				after.getProjections().clear();
				after.getTables().getFirst().getColumns().remove("extra");
				var remove = registry.createSql(before.diff(after, new DefaultSchemaEqualsHandler()));
				assertTrue(remove.getFirst().getSqlText().contains("DROP PROJECTION"));
				for (var operation : remove)
					statement.execute(operation.getSqlText());
				before = dialect.readSchema(connection, database);
				before.getTables().getFirst().setDefinition((String) null);
				after = before.clone();
				after.getTables().getFirst().getColumns()
						.add(new Column("score").setDataType(DataType.INT).setNullable(false).setDefaultValue("7"));
				var projection = new Projection("events/p2").setTableName("events").setTableSchemaName(database)
						.setStatement("SELECT score ORDER BY score");
				projection.getSpecifics().put("clickhouse.name", "p2");
				after.getProjections().add(projection);
				var add = registry.createSql(before.diff(after, new DefaultSchemaEqualsHandler()));
				assertTrue(add.getFirst().getSqlText().contains("ADD COLUMN"));
				assertTrue(add.getLast().getSqlText().contains("ADD PROJECTION"));
				for (var operation : add)
					statement.execute(operation.getSqlText());
				var read = dialect.readSchema(connection, database);
				assertNull(read.getTables().getFirst().getColumns().get("extra"));
				assertNotNull(read.getTables().getFirst().getColumns().get("score"));
				assertEquals(1, read.getProjections().size());
				try (var rows = statement.executeQuery("SELECT id,score FROM " + dialect.quote(database) + ".events")) {
					assertTrue(rows.next());
					assertEquals(1, rows.getInt(1));
					assertEquals(7, rows.getInt(2));
					assertFalse(rows.next());
				}
			} finally {
				statement.execute("DROP DATABASE IF EXISTS " + dialect.quote(database) + " SYNC");
			}
		}
	}

	@Test
	void cteViewsQualifyPhysicalSourcesPreserveLocalScopesAndDropInOrder() throws Exception {
		String database = "sqlapp_test_cte_" + UUID.randomUUID().toString().replace("-", "");
		try (var connection = DriverManager.getConnection(sourceUrl(), "default", "");
				var statement = connection.createStatement()) {
			var dialect = assertInstanceOf(ClickHouse.class, DialectResolver.getInstance().getDialect(connection));
			statement.execute("CREATE DATABASE " + dialect.quote(database) + " ENGINE=Atomic");
			try {
				var empty = new Schema(database).setDialect(dialect);
				var target = empty.clone();
				target.getTables().add(table("source.dot"));
				target.getViews().add(new View("child").setStatement("SELECT id FROM cte_view"));
				target.getViews().add(new View("cte_view").setStatement(
						"WITH first_cte AS (SELECT id FROM `source.dot`), second_cte AS (SELECT id FROM first_cte WHERE id>1) SELECT id FROM second_cte"));
				target.getViews().add(new View("shadowed").setStatement("WITH `source.dot` AS (SELECT id FROM "
						+ dialect.quote(database) + ".`source.dot`) SELECT id FROM `source.dot` WHERE id>1"));
				var registry = dialect.createSqlFactoryRegistry();
				var create = registry.createSql(empty.diff(target, new DefaultSchemaEqualsHandler()));
				assertEquals(4, create.size());
				for (var operation : create)
					statement.execute(operation.getSqlText());
				statement.execute("INSERT INTO " + dialect.quote(database) + ".`source.dot` VALUES (1),(2)");
				for (String name : List.of("child", "cte_view", "shadowed"))
					try (var rows = statement
							.executeQuery("SELECT id FROM " + dialect.quote(database) + "." + dialect.quote(name))) {
						assertTrue(rows.next());
						assertEquals(2, rows.getInt(1));
						assertFalse(rows.next());
					}
				var read = dialect.readSchema(connection, database);
				var bad = read.clone();
				bad.getTables().clear();
				assertThrows(UnsupportedOperationException.class,
						() -> registry.createSql(read.diff(bad, new DefaultSchemaEqualsHandler())));
				var drained = read.clone();
				drained.getTables().clear();
				drained.getViews().clear();
				var drop = registry.createSql(read.diff(drained, new DefaultSchemaEqualsHandler()));
				assertEquals(4, drop.size());
				assertTrue(drop.getLast().getSqlText().startsWith("DROP TABLE"));
				for (var operation : drop)
					statement.execute(operation.getSqlText());
				assertTrue(dialect.readSchema(connection, database).getViews().isEmpty());
			} finally {
				statement.execute("DROP DATABASE IF EXISTS " + dialect.quote(database) + " SYNC");
			}
		}
	}

	@Test
	void scalarWithExpressionsAndCtesPreserveDependenciesAcrossMetadataRoundTrip() throws Exception {
		String database = "sqlapp_test_scalar_with_" + UUID.randomUUID().toString().replace("-", "");
		String udf = database + "_threshold";
		try (var connection = DriverManager.getConnection(sourceUrl(), "default", "");
				var statement = connection.createStatement()) {
			var dialect = assertInstanceOf(ClickHouse.class, DialectResolver.getInstance().getDialect(connection));
			statement.execute("CREATE DATABASE " + dialect.quote(database) + " ENGINE=Atomic");
			try {
				var empty = new Schema(database).setDialect(dialect);
				var target = empty.clone();
				target.getFunctions().add(function(udf, "x+1"));
				target.getTables().add(table("events"));
				target.getViews().add(new View("mixed").setStatement("WITH CAST(" + udf
						+ "(1) AS Int32) AS threshold, selected AS (SELECT id FROM events WHERE id>=threshold) SELECT id FROM selected"));
				target.getViews()
						.add(new View("aggregated").setStatement("WITH sum(id) AS total SELECT total FROM events"));
				var registry = dialect.createSqlFactoryRegistry();
				var create = registry.createSql(empty.diff(target, new DefaultSchemaEqualsHandler()));
				assertEquals(4, create.size());
				for (var operation : create)
					statement.execute(operation.getSqlText());
				statement.execute("INSERT INTO " + dialect.quote(database) + ".events VALUES (1),(2),(3)");
				try (var rows = statement
						.executeQuery("SELECT id FROM " + dialect.quote(database) + ".mixed ORDER BY id")) {
					assertTrue(rows.next());
					assertEquals(2, rows.getInt(1));
					assertTrue(rows.next());
					assertEquals(3, rows.getInt(1));
					assertFalse(rows.next());
				}
				try (var rows = statement
						.executeQuery("SELECT total FROM " + dialect.quote(database) + ".aggregated")) {
					assertTrue(rows.next());
					assertEquals(6, rows.getInt(1));
					assertFalse(rows.next());
				}
				var read = dialect.readSchema(connection, database);
				read.getFunctions().add(dialect.readSchema(connection, "default").getFunctions().get(udf).clone()
						.setSchemaName(database));
				var drained = read.clone();
				drained.getViews().clear();
				drained.getTables().clear();
				drained.getFunctions().clear();
				var drop = registry.createSql(read.diff(drained, new DefaultSchemaEqualsHandler()));
				assertEquals(4, drop.size());
				for (var operation : drop)
					statement.execute(operation.getSqlText());
				assertTrue(dialect.readSchema(connection, database).getViews().isEmpty());
			} finally {
				statement.execute("DROP DATABASE IF EXISTS " + dialect.quote(database) + " SYNC");
				statement.execute("DROP FUNCTION IF EXISTS " + dialect.quote(udf));
			}
		}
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
}
