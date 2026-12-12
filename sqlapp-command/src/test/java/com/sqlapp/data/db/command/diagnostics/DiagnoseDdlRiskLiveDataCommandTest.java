/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.diagnostics.FailureKind;
import com.sqlapp.data.diagnostics.VerificationStatus;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

/**
 * Live-data checks of {@link DiagnoseDdlRiskCommand} against a disposable
 * in-memory HSQLDB database.
 */
class DiagnoseDdlRiskLiveDataCommandTest {
	private static final String SECRET = "SECRET-VALUE-123";

	@TempDir
	Path dir;

	private JDBCDataSource dataSource;

	@BeforeEach
	void createDatabase() throws SQLException {
		dataSource = new JDBCDataSource();
		dataSource.setUrl("jdbc:hsqldb:mem:ddlriskcmd" + UUID.randomUUID().toString().replace("-", ""));
		dataSource.setUser("SA");
		dataSource.setPassword("");
		execute("CREATE TABLE CUSTOMER (ID INT NOT NULL, NAME VARCHAR(20))",
				"INSERT INTO CUSTOMER VALUES (1, '" + SECRET + "')", "INSERT INTO CUSTOMER VALUES (2, 'abc')");
	}

	@AfterEach
	void dropDatabase() throws SQLException {
		execute("SHUTDOWN");
	}

	private void execute(final String... sqls) throws SQLException {
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			for (final String sql : sqls) {
				statement.execute(sql);
			}
		}
	}

	private File xml(final String name, final Consumer<Table> customizer) throws Exception {
		final Catalog catalog = new Catalog("PUBLIC");
		catalog.setProductName("HSQL Database Engine");
		catalog.setProductMajorVersion(2);
		catalog.setProductMinorVersion(7);
		final Schema schema = new Schema("PUBLIC");
		catalog.getSchemas().add(schema);
		final Table table = new Table("CUSTOMER");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("NAME").setDataType(DataType.VARCHAR).setLength(20));
		schema.getTables().add(table);
		customizer.accept(table);
		final File file = dir.resolve(name).toFile();
		catalog.writeXml(file);
		return file;
	}

	private DiagnoseDdlRiskCommand shorten(final int length) throws Exception {
		final DiagnoseDdlRiskCommand command = new DiagnoseDdlRiskCommand();
		command.setBeforeSchemaFile(xml("before.xml", t -> {
		}));
		command.setAfterSchemaFile(xml("after.xml", t -> t.getColumns().get("NAME").setLength(length)));
		command.setReportFile(dir.resolve("out/report.json").toFile());
		command.setMarkdownReportFile(dir.resolve("out/report.md").toFile());
		return command;
	}

	@Test
	void failedLengthCheckFailsThePolicyAndStoresOnlyCounts() throws Exception {
		final DiagnoseDdlRiskCommand command = shorten(10);
		command.setDataSource(dataSource);
		command.setLiveDataEnabled(true);
		command.setLiveDataQueryTimeoutSeconds(30);
		final DdlRiskCommandException e = assertThrows(DdlRiskCommandException.class, command::run);
		assertEquals(FailureKind.POLICY_FAILED, e.getFailureKind());
		assertEquals(VerificationStatus.FAILED, e.getResult().findings().getFirst().liveDataVerification());
		final String json = Files.readString(dir.resolve("out/report.json"));
		final Map<String, Object> report = DdlRiskReport.read(json);
		final Map<?, ?> liveData = (Map<?, ?>) report.get("liveData");
		assertEquals(true, liveData.get("performed"));
		final Map<?, ?> check = (Map<?, ?>) ((List<?>) liveData.get("checks")).getFirst();
		assertEquals("MAX_LENGTH", check.get("kind"));
		assertEquals("FAILED", check.get("status"));
		assertEquals("LIVE_DATA", check.get("evidence"));
		assertEquals(Map.of("violatingRows", 1), check.get("counts"));
		assertEquals("SELECT COUNT(*) FROM PUBLIC.CUSTOMER WHERE CHAR_LENGTH(NAME) > 10", check.get("sql"));
		final Map<?, ?> finding = (Map<?, ?>) ((List<?>) report.get("findings")).getFirst();
		assertEquals("STATIC_SCHEMA", finding.get("evidence"));
		assertEquals("FAILED", finding.get("liveDataVerification"));
		final String markdown = Files.readString(dir.resolve("out/report.md"));
		assertTrue(markdown.contains("## Live-data checks"), markdown);
		assertTrue(markdown.contains("Only counts are recorded"), markdown);
		assertFalse(json.contains(SECRET), json);
		assertFalse(markdown.contains(SECRET), markdown);
		assertFalse(json.contains("jdbc:hsqldb"), json);
	}

	@Test
	void passedLengthCheckKeepsThePolicyResult() throws Exception {
		final DiagnoseDdlRiskCommand command = shorten(16);
		command.setDataSource(dataSource);
		command.setLiveDataEnabled(true);
		command.run();
		assertEquals(VerificationStatus.PASSED, command.getResult().coverage().liveDataVerification());
		assertTrue(command.getResult().policyPassed());
	}

	@Test
	void liveDataNeedsBothTheDataSourceAndTheSwitch() throws Exception {
		final DiagnoseDdlRiskCommand withoutSwitch = shorten(10);
		withoutSwitch.setDataSource(dataSource);
		assertEquals(FailureKind.CONFIGURATION_ERROR,
				assertThrows(DdlRiskCommandException.class, withoutSwitch::run).getFailureKind());
		final DiagnoseDdlRiskCommand withoutDataSource = shorten(10);
		withoutDataSource.setLiveDataEnabled(true);
		assertEquals(FailureKind.CONFIGURATION_ERROR,
				assertThrows(DdlRiskCommandException.class, withoutDataSource::run).getFailureKind());
		final DiagnoseDdlRiskCommand offline = shorten(16);
		offline.run();
		assertEquals(VerificationStatus.NOT_PERFORMED, offline.getResult().coverage().liveDataVerification());
	}

	@Test
	void configurationFileEnablesTheChecksAndPolicyCanIgnoreLiveFailures() throws Exception {
		xml("before.xml", t -> {
		});
		xml("after.xml", t -> t.getColumns().get("NAME").setLength(10));
		final File config = dir.resolve("ddl-risk.yaml").toFile();
		Files.writeString(config.toPath(), """
				beforeSchemaFile: before.xml
				afterSchemaFile: after.xml
				policy:
				  failOnLiveDataFailure: false
				liveData:
				  enabled: true
				  queryTimeoutSeconds: 30
				""", StandardCharsets.UTF_8);
		final DiagnoseDdlRiskCommand command = new DiagnoseDdlRiskCommand();
		command.setConfigFile(config);
		command.setDataSource(dataSource);
		command.run();
		assertEquals(VerificationStatus.FAILED, command.getResult().coverage().liveDataVerification());
		assertTrue(command.getResult().policyPassed());

		Files.writeString(config.toPath(), """
				beforeSchemaFile: before.xml
				afterSchemaFile: after.xml
				liveData:
				  enabled: yes please
				  timeout: 3
				""", StandardCharsets.UTF_8);
		final DiagnoseDdlRiskCommand invalid = new DiagnoseDdlRiskCommand();
		invalid.setConfigFile(config);
		invalid.setDataSource(dataSource);
		final DdlRiskCommandException e = assertThrows(DdlRiskCommandException.class, invalid::run);
		assertEquals(FailureKind.CONFIGURATION_ERROR, e.getFailureKind());
		assertTrue(e.getMessage().contains("liveData.timeout"), e.getMessage());
	}

	@Test
	void missingTableIsADatabaseError() throws Exception {
		execute("DROP TABLE CUSTOMER");
		final DiagnoseDdlRiskCommand command = shorten(10);
		command.setDataSource(dataSource);
		command.setLiveDataEnabled(true);
		final DdlRiskCommandException e = assertThrows(DdlRiskCommandException.class, command::run);
		assertEquals(FailureKind.DATABASE_ERROR, e.getFailureKind());
		final Map<String, Object> report = DdlRiskReport.read(Files.readString(dir.resolve("out/report.json")));
		assertEquals("FAILED", ((Map<?, ?>) report.get("execution")).get("status"));
		assertEquals("DATABASE_ERROR", ((Map<?, ?>) report.get("execution")).get("failureKind"));
	}
}
