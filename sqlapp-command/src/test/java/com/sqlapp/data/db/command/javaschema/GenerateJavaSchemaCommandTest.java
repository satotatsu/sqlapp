/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.javaschema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.data.db.command.diagnostics.DiagnoseDdlRiskCommand;
import com.sqlapp.data.db.command.generator.GenerateDataConfigCommand;
import com.sqlapp.data.db.command.generator.GenerateDataInsertCommand;
import com.sqlapp.data.db.command.html.GenerateHtmlDocsCommand;
import com.sqlapp.data.db.command.migration.schema.MigrationCommand;
import com.sqlapp.data.db.command.migration.schema.MigrationPlanCommand;
import com.sqlapp.data.schemas.CascadeRule;
import com.sqlapp.exceptions.CommandException;
import com.sqlapp.jdbc.client.DbColumn;
import com.sqlapp.jdbc.client.DbForeignKey;
import com.sqlapp.jdbc.client.DbGenerated;
import com.sqlapp.jdbc.client.DbId;
import com.sqlapp.jdbc.client.DbIndex;
import com.sqlapp.jdbc.client.DbNullability;
import com.sqlapp.jdbc.client.DbTable;
import com.sqlapp.jdbc.client.ManagedScope;
import com.sqlapp.jdbc.client.SchemaDeclarationException;
import com.sqlapp.jdbc.client.SqlappJdbcClient;

class GenerateJavaSchemaCommandTest {

	@DbTable("DEPT")
	public record Department(@DbId int id, @DbColumn(length = 30, nullable = DbNullability.NOT_NULL) String name) {
	}

	@DbTable("EMP")
	@DbIndex(name = "IX_EMP_NAME", properties = "name")
	@DbForeignKey(name = "FK_EMP_DEPT", properties = "deptId", references = Department.class, onDelete = CascadeRule.Cascade)
	public record Employee(@DbId @DbGenerated(identity = true) Long id,
			@DbColumn(length = 20, nullable = DbNullability.NOT_NULL) String name, Integer deptId,
			@DbColumn(length = 10) String oldCode) {
	}

	@DbTable("EMP")
	@DbIndex(name = "IX_EMP_NAME", properties = "fullName")
	@DbForeignKey(name = "FK_EMP_DEPT", properties = "deptId", references = Department.class, onDelete = CascadeRule.Cascade)
	public record Employee2(@DbId @DbGenerated(identity = true) Long id,
			@DbColumn(length = 20, nullable = DbNullability.NOT_NULL) String fullName, Integer deptId,
			@DbColumn(length = 50) String email) {
	}

	@TempDir
	private Path directory;

	private GenerateJavaSchemaCommand command(final String output, final Class<?>... types) {
		final GenerateJavaSchemaCommand command = new GenerateJavaSchemaCommand();
		command.setClassNames(java.util.Arrays.stream(types).map(Class::getName).toList());
		command.setOutputDirectory(directory.resolve(output).toFile());
		command.setNameCase("upper");
		command.setDefaultSchema("PUBLIC");
		return command;
	}

	private GenerateJavaSchemaCommand first(final String output) {
		final GenerateJavaSchemaCommand command = command(output, Department.class, Employee.class);
		command.setDatabaseProduct("HSQL Database Engine");
		command.setDatabaseVersion("2.7");
		return command;
	}

	private File file(final String name) {
		return directory.resolve(name).toFile();
	}

	private Path write(final String name, final String text) throws IOException {
		return Files.writeString(directory.resolve(name), text);
	}

	private GenerateJavaSchemaCommand second(final String output) throws IOException {
		final GenerateJavaSchemaCommand command = command(output, Department.class, Employee2.class);
		command.setBaselineFile(file("v1/" + GenerateJavaSchemaCommand.CANDIDATE_FILE));
		command.setManagedScopeFile(file("v1/" + GenerateJavaSchemaCommand.SCOPE_FILE));
		command.setColumnRenamesFile(write("renames.yaml", """
				formatVersion: 1
				columns:
				  - table: {schema: PUBLIC, name: EMP}
				    from: NAME
				    to: FULL_NAME
				""").toFile());
		command.setDropsFile(write("drops.yaml", """
				formatVersion: 1
				drops:
				  - {kind: COLUMN, schema: PUBLIC, table: EMP, name: OLD_CODE}
				""").toFile());
		return command;
	}

	@Test
	void declarationsFlowThroughTheExistingTools() throws Exception {
		first("v1").run();
		second("v2").run();
		final Path sql = Files.createDirectory(directory.resolve("up"));
		Files.copy(directory.resolve("v1/schema-changes.sql"), sql.resolve("1_create.sql"));
		Files.copy(directory.resolve("v2/schema-changes.sql"), sql.resolve("2_change.sql"));
		final JDBCDataSource dataSource = new JDBCDataSource();
		dataSource.setUrl("jdbc:hsqldb:mem:java_schema_" + UUID.randomUUID());
		dataSource.setUser("SA");
		dataSource.setPassword("");
		final MigrationPlanCommand plan = new MigrationPlanCommand();
		plan.setDataSource(dataSource);
		plan.setCloseDataSource(false);
		plan.setSqlDirectory(sql.toFile());
		plan.run();
		assertEquals(2, plan.getPlan().pending().size());
		assertFalse(plan.getPlan().hasBlockers());
		final MigrationCommand migration = new MigrationCommand();
		migration.setDataSource(dataSource);
		migration.setCloseDataSource(false);
		migration.setSqlDirectory(sql.toFile());
		migration.run();

		// Generated fixtures are read back through the same classes.
		final File generator = file("generator");
		generator.mkdirs();
		final GenerateDataConfigCommand config = new GenerateDataConfigCommand();
		config.setDataSource(dataSource);
		config.setCloseDataSource(false);
		config.setIncludeSchemas("PUBLIC");
		config.setIncludeTables("DEPT", "EMP");
		config.setOutputDirectory(generator);
		config.run();
		final GenerateDataInsertCommand insert = new GenerateDataInsertCommand();
		insert.setDataSource(dataSource);
		insert.setCloseDataSource(false);
		insert.setIncludeSchemas("PUBLIC");
		insert.setIncludeTables("DEPT", "EMP");
		insert.setDirectory(generator);
		insert.setRandomSeed(1L);
		insert.run();
		final SqlappJdbcClient client = SqlappJdbcClient.builder(dataSource)
				.schema(com.sqlapp.data.schemas.SchemaUtils
						.<com.sqlapp.data.schemas.Catalog>readXml(file("v2/candidate-schema.xml")))
				.register(Department.class, Employee2.class).build();
		assertFalse(client.sql("SELECT * FROM EMP").query(Employee2.class).list().isEmpty());

		final DiagnoseDdlRiskCommand risk = new DiagnoseDdlRiskCommand();
		risk.setBeforeSchemaFile(file("v1/candidate-schema.xml"));
		risk.setAfterSchemaFile(file("v2/candidate-schema.xml"));
		risk.setColumnRenameDetection("EXPLICIT");
		risk.setColumnRenamesFile(file("renames.yaml"));
		risk.setFailOnSeverity("NONE");
		risk.run();
		assertFalse(risk.getResult().findings().isEmpty(), "The dropped column is a finding");

		final GenerateHtmlDocsCommand html = new GenerateHtmlDocsCommand();
		html.setTargetFile(file("v2/candidate-schema.xml"));
		html.setOutputDirectory(file("html"));
		html.run();
		try (var files = Files.walk(directory.resolve("html"))) {
			assertTrue(files.anyMatch(path -> {
				try {
					return path.toString().endsWith(".svg") && Files.readString(path).contains("FULL_NAME");
				} catch (final IOException e) {
					throw new java.io.UncheckedIOException(e);
				}
			}), "The ER diagram shows the declared column");
		}
	}

	@Test
	void sqlRenamesAddsAndDropsOnlyAsDeclared() throws Exception {
		first("v1").run();
		second("v2").run();
		final String sql = Files.readString(directory.resolve("v2/schema-changes.sql")).toUpperCase();
		assertTrue(sql.contains("RENAME"), sql);
		assertTrue(sql.contains("EMAIL"), sql);
		assertTrue(sql.contains("OLD_CODE"), sql);
		assertFalse(sql.contains("CREATE TABLE") || sql.contains("DROP TABLE"), sql);
		final String report = Files.readString(directory.resolve("v2/java-schema-report.json"));
		assertTrue(report.contains("\"class\" : \"" + Employee2.class.getName() + "\""), report);
		assertTrue(report.contains("\"fullName\" : \"FULL_NAME\""), report);
		assertTrue(report.contains("\"declarationFingerprint\" : \"sha256:"), report);
		// The reviewed state compiles to no change.
		final GenerateJavaSchemaCommand again = command("v3", Department.class, Employee2.class);
		again.setBaselineFile(file("v2/candidate-schema.xml"));
		again.setManagedScopeFile(file("v2/managed-scope.yaml"));
		again.run();
		assertEquals("", Files.readString(directory.resolve("v3/schema-changes.sql")));
		assertEquals(Files.readString(directory.resolve("v2/managed-scope.yaml")),
				Files.readString(directory.resolve("v3/managed-scope.yaml")));
	}

	@Test
	void outputIsDeterministic() throws Exception {
		first("a").run();
		first("b").run();
		for (final String name : List.of("candidate-schema.xml", "managed-scope.yaml", "schema-changes.sql",
				"java-schema-report.json")) {
			final String text = Files.readString(directory.resolve("a").resolve(name));
			assertEquals(text, Files.readString(directory.resolve("b").resolve(name)));
			assertFalse(text.isEmpty());
			assertFalse(text.contains("\r"));
		}
	}

	@Test
	void invalidInputWritesNothing() throws Exception {
		final GenerateJavaSchemaCommand noDatabase = command("x", Department.class);
		assertTrue(assertThrows(CommandException.class, noDatabase::run).getMessage().contains("databaseProduct"));
		final GenerateJavaSchemaCommand unknown = first("x");
		unknown.setClassNames(List.of("com.example.Missing"));
		assertTrue(assertThrows(CommandException.class, unknown::run).getMessage().contains("com.example.Missing"));
		final GenerateJavaSchemaCommand missing = first("x");
		missing.setManagedScopeFile(file("none.yaml"));
		assertThrows(java.io.UncheckedIOException.class, missing::run);
		final GenerateJavaSchemaCommand incomplete = first("x");
		incomplete.setClassNames(List.of(Employee.class.getName()));
		assertThrows(SchemaDeclarationException.class, incomplete::run);
		assertFalse(file("x").exists());
	}

	@Test
	void outputNeverReplacesAnInput() throws Exception {
		first("v1").run();
		final GenerateJavaSchemaCommand command = first("v1");
		command.setManagedScopeFile(file("v1/managed-scope.yaml"));
		assertTrue(assertThrows(CommandException.class, command::run).getMessage().contains("would replace an input"));
	}

	@Test
	void yamlFilesAreStrict() throws Exception {
		final ManagedScope scope = new ManagedScope(List.of(new ManagedScope.ManagedTable(null, "null", "yes",
				List.of("1", "a: b", "日本"), List.of(), List.of("true"))));
		assertEquals(scope, JavaSchemaFiles.readScope(write("scope.yaml", JavaSchemaFiles.toYaml(scope)).toFile()));
		final File drops = write("bad.yaml", """
				formatVersion: 1
				drops:
				  - {kind: TABLE, table: A, name: B}
				  - {kind: COLUMN, table: A, column: B}
				""").toFile();
		final String message = assertThrows(CommandException.class, () -> JavaSchemaFiles.readDrops(drops))
				.getMessage();
		assertTrue(message.contains("drops[0]") && message.contains("drops[1].column: unknown key"), message);
	}
}
