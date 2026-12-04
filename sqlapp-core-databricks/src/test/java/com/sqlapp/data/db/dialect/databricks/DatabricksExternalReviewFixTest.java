package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class DatabricksExternalReviewFixTest {
	@Test
	void identitiesDistinguishCapabilitiesAndEngineFamilies() {
		var old = Databricks.fromServerVersion("14.1", false);
		var auto = Databricks.fromServerVersion("15.4", false);
		var noTime = Databricks.fromServerVersion("18.2", false);
		var time = Databricks.fromServerVersion("18.3", false);
		var warehouse = Databricks.fromServerVersion("2026.46", true);
		assertFalse(old.supportsAutomaticClustering());
		assertTrue(auto.supportsAutomaticClustering());
		assertFalse(noTime.supportsTime());
		assertTrue(time.supportsTime());
		List<Databricks> profiles = List.of(old, auto, noTime, time, warehouse, new Databricks18_2());
		assertEquals(profiles.size(), new HashSet<>(profiles).size());
		assertEquals(profiles.size(), new TreeSet<>(profiles).size());
		Map<Dialect, String> cache = new HashMap<>();
		cache.put(old, "old");
		cache.put(auto, "auto");
		assertEquals("old", cache.get(old));
		assertEquals("auto", cache.get(auto));
		assertEquals(time, Databricks.fromServerVersion("18 LTS", false));
		assertEquals(time.hashCode(), Databricks.fromServerVersion("18.3.x", false).hashCode());
	}

	@Test
	void versionOrderingIsConsistentAntisymmetricAndTransitive() {
		List<Databricks> profiles = List.of(new Databricks(), Databricks.fromServerVersion("10.4", false),
				new Databricks11_3(), Databricks.fromServerVersion("11.3", false), new Databricks14_1(),
				Databricks.fromServerVersion("15.4", false), new Databricks18_2(),
				Databricks.fromServerVersion("18.3", false), Databricks.fromServerVersion("2025.1", true),
				Databricks.fromServerVersion("2026.46", true));
		for (int i = 0; i < profiles.size(); i++)
			for (int j = 0; j < profiles.size(); j++) {
				var a = profiles.get(i);
				var b = profiles.get(j);
				assertEquals(Integer.signum(i - j), Integer.signum(a.compareTo(b)));
				assertEquals(-Integer.signum(b.compareTo(a)), Integer.signum(a.compareTo(b)));
				assertEquals(a.equals(b), a.compareTo(b) == 0);
				for (var c : profiles)
					if (a.compareTo(b) < 0 && b.compareTo(c) < 0)
						assertTrue(a.compareTo(c) < 0);
			}
	}

	@Test
	void rejectsCatalogOnlyNamesBeforeTableAndForeignKeySql() {
		var d = Databricks.fromServerVersion("2026.46", true);
		assertThrows(IllegalArgumentException.class, () -> d.getObjectFullName("cat", null, "parent"));
		assertThrows(IllegalArgumentException.class, () -> d.getObjectFullName("cat", " ", "parent"));
		assertEquals("`schema`.`parent`", d.getObjectFullName(null, "schema", "parent"));
		assertEquals("`parent`", d.getObjectFullName(null, null, "parent"));
		assertEquals("`cat`.`schema`", d.getObjectFullName("cat", "schema"));
		Table child = new Table("child").setDialect(d).setCatalogName("cat");
		child.getColumns().add(new Column("id").setDataType(DataType.INT));
		ForeignKeyConstraint fk = new ForeignKeyConstraint("fk").setRelatedTableName("parent");
		fk.getColumns().add(child.getColumns().getFirst());
		fk.getRelatedColumns().add("id");
		child.getConstraints().add(fk);
		var registry = d.createSqlFactoryRegistry();
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(child, SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(fk, SqlType.CREATE));
		child.setSchemaName("app");
		assertTrue(registry.createSql(fk, SqlType.CREATE).getFirst().getSqlText()
				.contains("REFERENCES `cat`.`app`.`parent`"));
	}

	@Test
	void offsetPagingRequiresThe113ProfileAndRegularSelectStillWorksOn104() {
		Table table = new Table("t");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		var old = Databricks.fromServerVersion("10.4", false).createSqlFactoryRegistry();
		assertThrows(UnsupportedOperationException.class, () -> old.createSqlNodes(table, SqlType.SELECT_FOR_APP));
		assertFalse(old.createSql(table, SqlType.SELECT_TABLE).isEmpty());
		assertFalse(Databricks.fromServerVersion("11.3", false).createSqlFactoryRegistry()
				.createSqlNodes(table, SqlType.SELECT_FOR_APP).isEmpty());
	}

	@Test
	void preservesDollarQuotedBodiesAndFailsForUnclosedQuotes() {
		var splitter = new Databricks().createSqlSplitter();
		String udf = "CREATE FUNCTION f() RETURNS INT LANGUAGE PYTHON AS $$ a=1; return a $$";
		var parts = splitter.parse(udf + "; SELECT 2;");
		assertEquals(2, parts.size());
		assertEquals(udf, parts.getFirst().getText());
		assertThrows(IllegalArgumentException.class, () -> splitter.parse("SELECT $$ missing; SELECT 2;"));
		assertEquals(1, splitter.parse("SELECT '$$;BEGIN', r'END;\\', `a``;b`;").size());
	}

	@Test
	void preservesNestedBlocksControlFlowCasesLabelsAndComments() {
		String script = "BEGIN /* END; /* nested */ */ DECLARE x INT DEFAULT 0; label: BEGIN IF true THEN SET x=CASE WHEN true THEN 1 ELSE 2 END; END IF; END label; WHILE x<2 DO SET x=x+1; END WHILE; FOR r AS SELECT 1 DO SELECT r; END FOR; REPEAT SET x=x-1; UNTIL x=0 END REPEAT; CASE WHEN x=0 THEN SELECT 7; END CASE; -- END;\n SELECT 'END;BEGIN'; END";
		var parts = new Databricks().createSqlSplitter().parse(script + "; SELECT 3;");
		assertEquals(2, parts.size());
		assertEquals(script, parts.getFirst().getText());
		assertEquals("SELECT 3", parts.get(1).getText().strip());
	}

	@Test
	void transactionKeywordsAndIdentifierSubstringsDoNotStartCompoundBlocks() {
		var splitter = new Databricks().createSqlSplitter();
		assertEquals(2, splitter.parse("SELECT begin FROM t; SELECT 2;").size());
		assertEquals(1, splitter.parse("BEGIN SELECT v:case, v:end, v:begin FROM t; END;").size());
		assertEquals(1, splitter.parse("BEGIN first_block:BEGIN SELECT 1; END first_block; END;").size());
		assertEquals(3, splitter.parse("BEGIN TRANSACTION; SELECT begin_date FROM end_table; COMMIT;").size());
		assertEquals(2, splitter.parse("BEGIN WORK; COMMIT;").size());
		assertEquals(1, splitter.parse("BEGIN BEGIN SELECT 1; END; END;").size());
		assertEquals(1,
				splitter.parse("/* pre; */ BEGIN IF true THEN BEGIN SELECT 1; END; END IF; END;").stream()
						.filter(part -> part.getTextType() == com.sqlapp.data.db.dialect.util.SqlSplitter.TextType.SQL)
						.count());
		assertEquals(1, splitter.parse("BEGIN ATOMIC SELECT CASE WHEN true THEN 1 END; END;").size());
		assertEquals(1,
				splitter.parse("BEGIN SELECT CASE WHEN true THEN CASE WHEN false THEN 1 ELSE 2 END END; END;").size());
		assertThrows(IllegalArgumentException.class, () -> splitter.parse("BEGIN SELECT 1;"));
		assertThrows(IllegalArgumentException.class, () -> splitter.parse("BEGIN /* missing END;"));
	}
}
