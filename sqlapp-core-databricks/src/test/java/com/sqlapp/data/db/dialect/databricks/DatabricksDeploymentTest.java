package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksDeployment;

class DatabricksDeploymentTest {
	private final Databricks d = Databricks.fromServerVersion("2026.46", true);

	private Schema source() {
		Schema source = new Schema("APP").setCatalogName("DEV").setDialect(d);
		d.applyProductInfo(source);
		Table table = new Table("EMPLOYEES").setDialect(d);
		table.getColumns().add(new Column("MiXeD").setDataType(DataType.INT));
		Column payload = new Column("Payload");
		d.setDbType("STRUCT<CaseField:STRING>", null, null, payload);
		table.getColumns().add(payload);
		table.setDefinition(
				"CREATE TABLE DEV.APP.EMPLOYEES (`MiXeD` INT,`Payload` STRUCT<CaseField:STRING>) USING DELTA COMMENT 'DEV.APP.EMPLOYEES' TBLPROPERTIES ('custom'='keep')");
		source.getTables().add(table);
		return source;
	}

	@Test
	void relocatesCompleteDefinitionsAndKeepsColumnsOptionsAndOriginalModel() throws Exception {
		Schema source = source();
		String original = source.asXml();
		Schema prepared = DatabricksDeployment.prepare(source, "PROD", "RELEASE");
		assertEquals("prod", prepared.getCatalogName());
		assertEquals("release", prepared.getName());
		Table table = prepared.getTables().get("employees");
		assertNotNull(table);
		assertEquals("MiXeD", table.getColumns().getFirst().getName());
		assertEquals("prod", table.getColumns().getFirst().getCatalogName());
		assertEquals("release", table.getColumns().getFirst().getSchemaName());
		assertEquals("STRUCT<CaseField:STRING>", table.getColumns().get(1).getDataTypeName());
		String sql = d.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).getFirst().getSqlText();
		assertTrue(sql.contains("`prod`.`release`.`employees`"), sql);
		assertTrue(sql.contains("'DEV.APP.EMPLOYEES'"));
		assertTrue(sql.contains("'custom'='keep'"));
		assertEquals(original, source.asXml());
		Schema restored = SchemaUtils.readXml(new java.io.StringReader(prepared.asXml()));
		assertEquals(d, restored.getDialect());
		assertEquals(table.getDefinition(), restored.getTables().getFirst().getDefinition());
	}

	@Test
	void rewritesQualifiedAndShortRelationsButPreservesCtesAndLiteralText() {
		Schema source = source();
		View view = new View("REPORT");
		view.setDefinition(
				"CREATE VIEW DEV.APP.REPORT AS WITH q AS (SELECT MiXeD FROM EMPLOYEES) SELECT DEV.APP.EMPLOYEES.MiXeD, 'DEV.APP.EMPLOYEES' AS label FROM DEV.APP.EMPLOYEES JOIN q ON true JOIN OTHER.EXTERNAL.T AS ext ON true");
		source.getViews().add(view);
		Schema target = DatabricksDeployment.prepare(source, "PROD", "RELEASE");
		String ddl = String.join("\n", target.getViews().getFirst().getDefinition());
		assertTrue(ddl.contains("CREATE VIEW `prod`.`release`.`report`"), ddl);
		assertTrue(ddl.contains("FROM `prod`.`release`.`employees`"), ddl);
		assertTrue(ddl.contains("`prod`.`release`.`employees`.MiXeD"), ddl);
		assertTrue(ddl.contains("JOIN q"));
		assertTrue(ddl.contains("OTHER.EXTERNAL.T"));
		assertTrue(ddl.contains("'DEV.APP.EMPLOYEES'"));
	}

	@Test
	void relocatesSqlFunctionsAndCommaJoinsAndAvoidsScalarFromKeywords() {
		Schema source = source();
		Function f = new Function("PLUS_ONE");
		f.setStatement("RETURN 1");
		f.getReturning().setDataType(DataType.INT);
		source.getFunctions().add(f);
		View view = new View("V");
		view.setStatement(
				"SELECT APP.PLUS_ONE(), extract(YEAR FROM current_date()), trim('x' FROM 'xx') FROM APP.EMPLOYEES a, DEV.APP.EMPLOYEES b");
		source.getViews().add(view);
		Schema target = DatabricksDeployment.prepare(source, "PROD", "RELEASE");
		String query = String.join("\n", target.getViews().getFirst().getStatement());
		assertTrue(query.contains("`prod`.`release`.`plus_one`()"), query);
		assertTrue(query.contains("extract(YEAR FROM current_date())"), query);
		assertTrue(query.contains("`prod`.`release`.`employees` a, `prod`.`release`.`employees` b"), query);
	}

	@Test
	void rebindsInternalForeignKeysAndPreservesExternalReferenceOwnership() {
		Schema source = source();
		Table parent = source.getTables().getFirst();
		parent.setPrimaryKey(parent.getColumns().getFirst());
		Table child = new Table("CHILD");
		child.getColumns().add(new Column("id").setDataType(DataType.INT));
		source.getTables().add(child);
		child.getConstraints().add(
				new ForeignKeyConstraint("local_fk", child.getColumns().getFirst(), parent.getColumns().getFirst()));
		Table external = new Table("PARENT").setCatalogName("EXT").setSchemaName("OTHER");
		external.getColumns().add(new Column("id"));
		child.getConstraints().add(new ForeignKeyConstraint("external_fk", child.getColumns().getFirst(),
				external.getColumns().getFirst()));
		Schema target = DatabricksDeployment.prepare(source, "PROD", "RELEASE");
		var constraints = target.getTables().get("child").getConstraints();
		var local = (ForeignKeyConstraint) constraints.get("local_fk");
		var externalKey = (ForeignKeyConstraint) constraints.get("external_fk");
		assertSame(target.getTables().get("employees"), local.getRelatedTable());
		assertEquals("MiXeD", local.getRelatedColumns().getFirst().getName());
		assertEquals("EXT", externalKey.getRelatedTable().getCatalogName());
		assertEquals("OTHER", externalKey.getRelatedTable().getSchemaName());
		assertNotSame(external, externalKey.getRelatedTable());
		assertEquals("EMPLOYEES", parent.getName());
	}

	@Test
	void requiresExplicitLocationsAndRejectsUnusedMappings() {
		Schema source = source();
		Table table = source.getTables().getFirst();
		table.setStorageManagement("EXTERNAL").setStorageLocation("s3://source/root");
		table.setDefinition("CREATE TABLE DEV.APP.EMPLOYEES (MiXeD INT) USING DELTA LOCATION 's3://source/root'");
		assertThrows(IllegalArgumentException.class, () -> DatabricksDeployment.prepare(source, "PROD", "RELEASE"));
		Schema target = DatabricksDeployment.prepare(source, d, "PROD", "RELEASE",
				Map.of("s3://source/root", "s3://target/new'path"));
		assertEquals("s3://target/new'path", target.getTables().getFirst().getStorageLocation());
		assertTrue(String.join("", target.getTables().getFirst().getDefinition())
				.contains(d.toStringLiteral("s3://target/new'path")));
		assertThrows(IllegalArgumentException.class, () -> DatabricksDeployment.prepare(source, d, "PROD", "RELEASE",
				Map.of("s3://source/root", "s3://new", "unused", "new")));
	}

	@Test
	void failsForCaseCollisionsMissingDependenciesAndAmbiguousNativeSql() {
		Schema source = source();
		source.getTables().add(new Table("employees"));
		assertThrows(IllegalArgumentException.class, () -> DatabricksDeployment.prepare(source, "PROD", "RELEASE"));
		for (String query : List.of("SELECT * FROM MISSING", "SELECT * FROM DEV.APP.MISSING",
				"SELECT * FROM EMPLOYEES AS DEV", "SELECT * FROM IDENTIFIER('DEV.APP.EMPLOYEES')")) {
			Schema schema = source();
			View view = new View("v");
			view.setStatement(query);
			schema.getViews().add(view);
			assertThrows(RuntimeException.class, () -> DatabricksDeployment.prepare(schema, "PROD", "RELEASE"), query);
		}
		Schema mismatch = source();
		mismatch.getTables().getFirst().setDefinition("CREATE TABLE DEV.APP.other (id INT) USING DELTA");
		assertThrows(IllegalArgumentException.class, () -> DatabricksDeployment.prepare(mismatch, "PROD", "RELEASE"));
	}

	@Test
	void normalizesModelOnlyForeignTablesWithoutChangingColumnCase() {
		Schema schema = new Schema("PUBLIC");
		Table table = new Table("EMPLOYEES");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT));
		schema.getTables().add(table);
		Schema result = DatabricksDeployment.prepare(schema, "WORKSPACE", "APP");
		assertEquals("employees", result.getTables().getFirst().getName());
		assertEquals("ID", result.getTables().getFirst().getColumns().getFirst().getName());
	}

	@Test
	void comparesRelocatedNativeTablesWithAppendedColumnsAndRetainsNativeGuards() {
		Schema source = source();
		Table original = source.getTables().getFirst();
		original.setDefinition(
				"CREATE TABLE DEV.APP.EMPLOYEES (MiXeD INT, Payload STRUCT<CaseField:STRING>) USING DELTA TBLPROPERTIES ('custom'='keep')");
		Schema changed = source.clone();
		Table table = changed.getTables().getFirst();
		table.getColumns().add(new Column("added").setDataType(DataType.INT));
		table.setDefinition(
				"CREATE TABLE DEV.APP.EMPLOYEES (MiXeD INT, Payload STRUCT<CaseField:STRING>, added INT) USING DELTA TBLPROPERTIES ('custom'='keep')");
		Schema before = DatabricksDeployment.prepare(source, "PROD", "RELEASE"),
				after = DatabricksDeployment.prepare(changed, "PROD", "RELEASE");
		var operations = d.createSqlFactoryRegistry().createSql(before.diff(after), SqlType.ALTER);
		assertEquals(1, operations.size());
		assertTrue(operations.getFirst().getSqlText().contains("ADD COLUMN `added`"));
		assertEquals(1, d.createSqlFactoryRegistry().createSql(after.diff(before), SqlType.ALTER).size());
		table.setDefinition(
				"CREATE TABLE DEV.APP.EMPLOYEES (MiXeD INT, Payload STRUCT<CaseField:STRING>, added INT) USING DELTA TBLPROPERTIES ('custom'='changed')");
		Schema unsafe = DatabricksDeployment.prepare(changed, "PROD", "RELEASE");
		assertThrows(UnsupportedOperationException.class,
				() -> d.createSqlFactoryRegistry().createSql(before.diff(unsafe), SqlType.ALTER));
	}

	@Test
	void repeatedPreparationIsStableAndUnsafeSqlScopesFailExplicitly() throws Exception {
		Schema first = DatabricksDeployment.prepare(source(), "PROD", "RELEASE");
		assertEquals(first.asXml(), DatabricksDeployment.prepare(first, "PROD", "RELEASE").asXml());
		Schema source = source();
		View view = new View("v");
		view.setStatement("SELECT * FROM (WITH q AS (SELECT 1) SELECT * FROM q)");
		source.getViews().add(view);
		assertThrows(UnsupportedOperationException.class,
				() -> DatabricksDeployment.prepare(source, "PROD", "RELEASE"));
	}

	@Test
	void rewritesStreamingInputsAndDoesNotMistakeFieldNamesForDdlOptions() {
		Schema source = source();
		Table stream = new Table("STREAMED");
		stream.getColumns().add(new Column("MiXeD").setDataType(DataType.INT));
		stream.getSpecifics().put("databricks.table_type", "STREAMING_TABLE");
		stream.setDefinition("CREATE STREAMING TABLE DEV.APP.STREAMED AS SELECT MiXeD FROM STREAM(DEV.APP.EMPLOYEES)");
		source.getTables().add(stream);
		Schema prepared = DatabricksDeployment.prepare(source, "PROD", "RELEASE");
		assertTrue(String.join("", prepared.getTables().get("streamed").getDefinition())
				.contains("STREAM(`prod`.`release`.`employees`)"));
		Table fields = source.getTables().getFirst();
		fields.setDefinition(
				"CREATE TABLE DEV.APP.EMPLOYEES (MiXeD INT, language STRING, options STRING, payload STRUCT<With:INT>) USING DELTA");
		assertDoesNotThrow(() -> DatabricksDeployment.prepare(source, "PROD", "RELEASE"));
	}

	@Test
	void doesNotAssumeWhetherUnqualifiedOwnedFunctionsAreBuiltins() {
		Schema source = source();
		Function function = new Function("abs");
		function.setStatement("RETURN 1");
		function.getReturning().setDataType(DataType.INT);
		source.getFunctions().add(function);
		View view = new View("v");
		view.setStatement("SELECT abs(-1) FROM EMPLOYEES");
		source.getViews().add(view);
		assertThrows(IllegalArgumentException.class, () -> DatabricksDeployment.prepare(source, "PROD", "RELEASE"));
		view.setStatement("SELECT DEV.APP.abs(-1) FROM EMPLOYEES");
		assertTrue(String
				.join("", DatabricksDeployment.prepare(source, "PROD", "RELEASE").getViews().getFirst().getStatement())
				.contains("`prod`.`release`.`abs`(-1)"));
	}

}
