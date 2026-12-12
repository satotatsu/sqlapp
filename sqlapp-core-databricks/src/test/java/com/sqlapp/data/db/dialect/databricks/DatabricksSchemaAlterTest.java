package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class DatabricksSchemaAlterTest {
	private final Databricks dialect = Databricks.fromServerVersion("2026.46", true);

	private Schema schema() {
		return new Schema("s`name").setCatalogName("c`name").setDialect(dialect);
	}

	@Test
	void changesAndRemovesSchemaCommentsWithoutRecreation() {
		Schema before = schema(), after = before.clone().setRemarks("it's \\ a comment");
		var registry = dialect.createSqlFactoryRegistry();
		var sql = registry.createSql(before.diff(after), SqlType.ALTER);
		assertEquals(1, sql.size());
		assertEquals("COMMENT ON SCHEMA `c``name`.`s``name` IS " + dialect.toStringLiteral(after.getRemarks()),
				sql.getFirst().getSqlText());
		assertEquals("COMMENT ON SCHEMA `c``name`.`s``name` IS NULL",
				registry.createSql(after.diff(before), SqlType.ALTER).getFirst().getSqlText());
		assertTrue(registry.createSql(before.diff(before.clone()), SqlType.ALTER).isEmpty());
		assertEquals(sql.getFirst().getSqlText(), registry.createSql(after, SqlType.ALTER).getFirst().getSqlText());
	}

	@Test
	void delegatesChildTableAndViewChangesToExistingFactories() {
		Schema before = schema();
		Table table = new Table("t");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		before.getTables().add(table);
		before.getViews().add(new View("v").setStatement("SELECT 1 AS id"));
		Schema after = before.clone();
		after.getTables().getFirst().getColumns().add(new Column("extra").setDataType(DataType.BIGINT));
		after.getViews().getFirst().setStatement("SELECT 2 AS id");
		after.getTables().add(new Table("added"));
		after.getTables().get("added").getColumns().add(new Column("id").setDataType(DataType.INT));
		Function function = new Function("count_added");
		function.setDefinition(
				"CREATE FUNCTION `c``name`.`s``name`.`count_added`() RETURNS BIGINT RETURN (SELECT count(*) FROM `c``name`.`s``name`.`added`)");
		after.getFunctions().add(function);
		var sql = dialect.createSqlFactoryRegistry().createSql(before.diff(after), SqlType.ALTER);
		String joined = sql.stream().map(x -> x.getSqlText()).collect(java.util.stream.Collectors.joining("\n"));
		assertTrue(joined.contains("ALTER TABLE `c``name`.`s``name`.`t` ADD COLUMN `extra` BIGINT"), joined);
		assertTrue(joined.contains("ALTER VIEW `c``name`.`s``name`.`v` AS SELECT 2 AS id"), joined);
		assertTrue(joined.contains("CREATE TABLE `c``name`.`s``name`.`added`"), joined);
		assertTrue(joined.indexOf("CREATE TABLE") < joined.indexOf("CREATE FUNCTION"), joined);
	}

	@Test
	void rejectsNamespaceAndUnsupportedAttributeChanges() {
		Schema before = schema();
		for (Schema after : java.util.List.of(before.clone().setName("other"), before.clone().setCatalogName("other"),
				before.clone().setCharacterSet("UTF8")))
			assertThrows(UnsupportedOperationException.class,
					() -> dialect.createSqlFactoryRegistry().createSql(before.diff(after), SqlType.ALTER));
		Schema after = before.clone();
		after.getSpecifics().put("location", "somewhere");
		assertThrows(UnsupportedOperationException.class,
				() -> dialect.createSqlFactoryRegistry().createSql(before.diff(after), SqlType.ALTER));
		Schema unsupported = before.clone();
		unsupported.getSequences().add(new Sequence("seq"));
		assertThrows(UnsupportedOperationException.class,
				() -> dialect.createSqlFactoryRegistry().createSql(before.diff(unsupported), SqlType.ALTER));
	}

	@Test
	void resolvesModifiedStateAndRejectsUnqualifiedChildChanges() {
		var registry = dialect.createSqlFactoryRegistry();
		assertInstanceOf(com.sqlapp.data.db.dialect.databricks.sql.DatabricksAlterSchemaFactory.class,
				registry.getSqlFactory(schema(), State.Modified));
		Schema before = schema(), after = before.clone();
		Table table = new Table("t");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		after.getTables().add(table);
		registry.getOptions().setDecorateSchemaName(false);
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(before.diff(after), SqlType.ALTER));
		assertEquals(1, registry.createSql(before.diff(before.clone().setRemarks("comment")), SqlType.ALTER).size());
		assertThrows(IllegalArgumentException.class,
				() -> registry.createSql(new Schema().diff(new Schema()), SqlType.ALTER));
	}
}
