package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.databricks.metadata.DatabricksFunctionReader;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class DatabricksRoutineTest {
	private final Databricks dialect = DialectHolder.databricks14_1;

	private Function function() {
		Function f = new Function("f").setCatalogName("c").setSchemaName("s");
		f.setStatement("x + 1");
		f.getArguments().add(new NamedArgument("x").setDataType(DataType.INT).setDefaultValue("2"));
		f.getReturning().setDataType(DataType.INT);
		return f;
	}

	@Test
	void scalarFunctionsUseModeledArgumentsDefaultsAndReturnType() {
		var f = function();
		f.getArguments().getFirst().setName("a b").setRemarks("O'Brien");
		f.setStatement("`a b` + 1");
		String sql = dialect.createSqlFactoryRegistry().createSql(f, SqlType.CREATE).getFirst().getSqlText();
		assertTrue(sql.contains("`a b` INT DEFAULT 2 COMMENT 'O\\'Brien'"), sql);
		assertTrue(sql.contains("RETURNS INT LANGUAGE SQL RETURN `a b` + 1"), sql);
	}

	@Test
	void tableFunctionModelSurvivesXmlWithoutCompleteDefinition() throws Exception {
		Schema schema = new Schema("s").setCatalogName("c");
		dialect.applyProductInfo(schema);
		Function f = function().setFunctionType(FunctionType.Table).setStatement("SELECT x AS `MiXeD`");
		f.getReturning().toTable().getTable().getColumns()
				.add(new Column("MiXeD").setDataType(DataType.DECIMAL).setLength(38).setScale(12).setRemarks("result"));
		schema.getFunctions().add(f);
		Schema copy = SchemaUtils.readXml(new java.io.StringReader(schema.asXml()));
		String sql = dialect.createSqlFactoryRegistry().createSql(copy.getFunctions().get("f"), SqlType.CREATE)
				.getFirst().getSqlText();
		assertTrue(sql.contains("RETURNS TABLE ( `MiXeD` DECIMAL(38,12) COMMENT 'result')"), sql);
	}

	@Test
	void defaultsIgnoreKeywordsInsideTypesIdentifiersAndStrings() {
		assertEquals("'a, DEFAULT COMMENT'", DatabricksFunctionReader
				.defaultExpression("x STRING DEFAULT 'a, DEFAULT COMMENT' 'argument'", "argument"));
		assertEquals("7", DatabricksFunctionReader.defaultExpression("`DEFAULT` INT DEFAULT 7", null));
		assertNull(DatabricksFunctionReader.defaultExpression("x STRUCT<`DEFAULT`: INT> 'comment'", "comment"));
		assertThrows(IllegalArgumentException.class,
				() -> DatabricksFunctionReader.inputDeclarations(List.of("Body: x")));
		assertEquals(List.of("x STRING DEFAULT 'first\nsecond'"), DatabricksFunctionReader
				.inputDeclarations(List.of("Input: x STRING DEFAULT 'first\nsecond'", "Returns: STRING")));
		assertEquals(List.of("x STRING DEFAULT 'first\n\n  second'"), DatabricksFunctionReader
				.inputDeclarations(List.of("Input: x STRING DEFAULT 'first\n\n  second'", "Returns: STRING")));
	}

	@Test
	void replacementUsesCreateOrReplaceAndDefaultsMustBeTrailing() {
		Function f = function();
		assertTrue(dialect.createSqlFactoryRegistry().createSql(f, State.Modified).getFirst().getSqlText()
				.startsWith("CREATE OR REPLACE FUNCTION"));
		f.getArguments().add(new NamedArgument("required").setDataType(DataType.INT));
		assertThrows(IllegalArgumentException.class,
				() -> dialect.createSqlFactoryRegistry().createSql(f, SqlType.CREATE));
	}

	@Test
	void tableMergeRequiresKeysAndADistinctSource() {
		Table t = new Table("t").setCatalogName("c").setSchemaName("s");
		t.getColumns().add(new Column("id").setDataType(DataType.INT));
		t.getColumns().add(new Column("value").setDataType(DataType.VARCHAR));
		var registry = dialect.createSqlFactoryRegistry();
		registry.getTableOptions().setTempTableName(table -> "stage");
		assertThrows(com.sqlapp.exceptions.MissingWhereClauseKeyException.class,
				() -> registry.createSql(t, SqlType.MERGE_TABLE));
		t.setPrimaryKey(t.getColumns().getFirst());
		String sql = registry.createSql(t, SqlType.MERGE_TABLE).getFirst().getSqlText();
		assertTrue(sql.contains("USING `c`.`s`.`stage`"), sql);
		assertTrue(sql.contains("WHEN MATCHED"), sql);
		registry.getTableOptions().setTempTableName(table -> "t");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(t, SqlType.MERGE_TABLE));
	}

	@Test
	void viewDiffRetainsViewAndChangesOnlySupportedProperties() {
		View a = new View("v");
		a.setCatalogName("c").setSchemaName("s").setStatement("SELECT 1 AS id");
		View b = (View) a.clone();
		b.setStatement("SELECT 2 AS id").setRemarks("changed");
		var registry = dialect.createSqlFactoryRegistry();
		var operations = registry.createSql(a.diff(b), SqlType.ALTER);
		assertEquals(2, operations.size());
		assertEquals("ALTER VIEW `c`.`s`.`v` AS SELECT 2 AS id", operations.getFirst().getSqlText());
		b = (View) a.clone();
		b.setSchemaName("other");
		var difference = a.diff(b);
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(difference, SqlType.ALTER));
	}

	@Test
	void functionDiffUsesTheTargetBodyAndRejectsImplicitRelocation() {
		Function before = function(), after = before.clone().setStatement("x + 2");
		var registry = dialect.createSqlFactoryRegistry();
		assertTrue(
				registry.createSql(before.diff(after), SqlType.ALTER).getFirst().getSqlText().endsWith("RETURN x + 2"));
		after.setName("other");
		var difference = before.diff(after);
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(difference, SqlType.ALTER));
	}

	@Test
	void unsupportedArgumentSemanticsFailBeforeSqlIsReturned() {
		Function f = function();
		f.getArguments().getFirst().setDirection(com.sqlapp.jdbc.sql.ParameterDirection.Output);
		assertThrows(UnsupportedOperationException.class,
				() -> dialect.createSqlFactoryRegistry().createSql(f, SqlType.CREATE));
		f.getArguments().getFirst().setDirection(com.sqlapp.jdbc.sql.ParameterDirection.Input).setArrayDimension(1);
		assertThrows(UnsupportedOperationException.class,
				() -> dialect.createSqlFactoryRegistry().createSql(f, SqlType.CREATE));
	}
}
