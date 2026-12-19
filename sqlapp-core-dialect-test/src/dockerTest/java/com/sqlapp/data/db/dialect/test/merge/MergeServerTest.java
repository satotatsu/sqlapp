/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.merge;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.BindMode;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.db2.Db2Container;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.sql.JdbcHandler;
import com.sqlapp.jdbc.sql.SqlConverter;

/**
 * Executes the MERGE that {@code importData} and {@code synchronizeData} use on
 * real servers, in disposable containers.
 */
class MergeServerTest {

	private interface Connector {
		Connection connect() throws SQLException;
	}

	private static Connection connect(final Connector connector) throws Exception {
		final long deadline = System.nanoTime() + Duration.ofMinutes(6).toNanos();
		while (true) {
			try {
				final Connection connection = connector.connect();
				try (var statement = connection.createStatement()) {
					connection.getMetaData().getDatabaseProductVersion();
				}
				return connection;
			} catch (final SQLException e) {
				if (System.nanoTime() > deadline) {
					throw e;
				}
				Thread.sleep(1000);
			}
		}
	}

	private static void verify(final Connector connector, final boolean rejectsLongValues) throws Exception {
		try (Connection connection = connect(connector)) {
			connection.setAutoCommit(true);
			final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			assertAll(dialect.toString(), () -> mergeRows(connection, dialect, rejectsLongValues),
					() -> mergeKeys(connection, dialect));
		}
	}

	private static void mergeRows(final Connection connection, final Dialect dialect, final boolean rejectsLongValues)
			throws SQLException {
		final Table table = new Table("SQLAPP_MERGE");
		table.setDialect(dialect);
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("CODE").setDataType(DataType.VARCHAR).setLength(10));
		table.getColumns().add(new Column("AMOUNT").setDataType(DataType.DECIMAL).setLength(10).setScale(2));
		table.getColumns().add(new Column("CNT").setDataType(DataType.INT));
		final Column time3 = new Column("AT_TIME").setDataType(DataType.TIMESTAMP);
		if (!dialect.getClass().getSimpleName().startsWith("SapHana")) {
			// SAP HANA has one fixed precision.
			time3.setLength(3);
		}
		table.getColumns().add(time3);
		table.setPrimaryKey("PK_SQLAPP_MERGE", table.getColumns().get("ID"));
		create(connection, dialect, table);
		final Timestamp time = Timestamp.valueOf("2026-01-02 03:04:05.12");
		merge(connection, dialect, table, 1, null, null, null, null);
		merge(connection, dialect, table, 2, "two", new BigDecimal("12.34"), 3, time);
		assertEquals(Arrays.asList(null, null, null, null), read(connection, dialect, table, 1));
		assertEquals(Arrays.asList("two", "12.34", "3", time), read(connection, dialect, table, 2));
		merge(connection, dialect, table, 1, "0123456789", new BigDecimal("-99999999.99"), 4, time);
		merge(connection, dialect, table, 2, null, null, null, null);
		assertEquals(Arrays.asList("0123456789", "-99999999.99", "4", time), read(connection, dialect, table, 1));
		assertEquals(Arrays.asList(null, null, null, null), read(connection, dialect, table, 2));
		if (rejectsLongValues) {
			assertThrows(SQLException.class,
					() -> merge(connection, dialect, table, 1, "longer than ten", null, null, null),
					"A value that does not fit must fail instead of being cut");
			assertEquals("0123456789", read(connection, dialect, table, 1).get(0));
		}
	}

	/** A table with nothing but its key has no column to update. */
	private static void mergeKeys(final Connection connection, final Dialect dialect) throws SQLException {
		final Table table = new Table("SQLAPP_MERGE_KEY");
		table.setDialect(dialect);
		table.getColumns().add(new Column("A").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("B").setDataType(DataType.VARCHAR).setLength(10).setNotNull(true));
		table.setPrimaryKey("PK_SQLAPP_MERGE_KEY", table.getColumns().get("A"), table.getColumns().get("B"));
		create(connection, dialect, table);
		merge(connection, dialect, table, 1, "x");
		merge(connection, dialect, table, 1, "x");
		merge(connection, dialect, table, 1, "y");
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT COUNT(*) FROM " + dialect.quote(table.getName()))) {
			rows.next();
			assertEquals(2, rows.getInt(1));
		}
	}

	private static void create(final Connection connection, final Dialect dialect, final Table table)
			throws SQLException {
		try (var statement = connection.createStatement()) {
			for (final SqlOperation operation : dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE)) {
				statement.execute(operation.getSqlText());
			}
		}
	}

	private static void merge(final Connection connection, final Dialect dialect, final Table table,
			final Object... values) throws SQLException {
		final Map<String, Object> context = new LinkedHashMap<>();
		for (int i = 0; i < values.length; i++) {
			context.put(table.getColumns().get(i).getName(), values[i]);
		}
		for (final SqlOperation operation : dialect.createSqlFactoryRegistry().createSql(table, SqlType.MERGE)) {
			try {
				new JdbcHandler(new SqlConverter().parseSql(dialect, new ParametersContext(), operation.getSqlText()))
						.execute(connection, context);
			} catch (final SQLException e) {
				throw new SQLException(e.getMessage() + " in\n" + operation.getSqlText(), e);
			}
		}
	}

	private static List<Object> read(final Connection connection, final Dialect dialect, final Table table,
			final int id) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT * FROM " + dialect.quote(table.getName()) + " WHERE "
						+ dialect.quote("ID") + " = " + id)) {
			rows.next();
			final List<Object> values = new ArrayList<>();
			values.add(rows.getString(2));
			final BigDecimal amount = rows.getBigDecimal(3);
			values.add(amount == null ? null : amount.setScale(2).toPlainString());
			final BigDecimal count = rows.getBigDecimal(4);
			values.add(count == null ? null : count.toBigInteger().toString());
			values.add(rows.getTimestamp(5));
			return values;
		}
	}

	private static GenericContainer<?> container(final String image, final int port) {
		return new GenericContainer<>(DockerImageName.parse(image)).withExposedPorts(port)
				.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(4)));
	}

	private static void db2(final String image) throws Exception {
		try (var server = new Db2Container(image)) {
			server.acceptLicense();
			server.start();
			verify(() -> DriverManager.getConnection(server.getJdbcUrl(), server.getUsername(), server.getPassword()),
					true);
		}
	}

	@Test
	void db2_11() throws Exception {
		db2("icr.io/db2_community/db2:11.5.8.0");
	}

	@Test
	void db2_12() throws Exception {
		db2("icr.io/db2_community/db2:12.1.5.0");
	}

	private static void firebird(final String tag) throws Exception {
		try (var server = container("jacobalberty/firebird:" + tag, 3050).withEnv("ISC_PASSWORD", "masterkey")
				.withEnv("FIREBIRD_DATABASE", "test.fdb")) {
			server.start();
			verify(() -> DriverManager.getConnection("jdbc:firebirdsql://localhost:" + server.getMappedPort(3050)
					+ "//firebird/data/test.fdb?encoding=UTF8&enableProtocol=12", "SYSDBA", "masterkey"), true);
		}
	}

	@Test
	void firebird25() throws Exception {
		firebird("v2.5.9-ss");
	}

	@Test
	void firebird30() throws Exception {
		firebird("v3.0");
	}

	@Test
	void firebird50() throws Exception {
		firebird("v5.0");
	}

	private static void informix(final String image) throws Exception {
		try (var server = container(image, 9088).withPrivilegedMode(true).withEnv("LICENSE", "accept")
				.withEnv("STORAGE", "local").withEnv("SIZE", "small")
				.waitingFor(image.contains(":12.")
						// It does not log that it is ready; connect() retries.
						? Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(4))
						: Wait.forLogMessage(".*'sysadmin' database built successfully.*\\n", 1)
								.withStartupTimeout(Duration.ofMinutes(4)))) {
			server.start();
			final String url = "jdbc:informix-sqli://localhost:" + server.getMappedPort(9088)
					+ "/%s:INFORMIXSERVER=informix;DELIMIDENT=Y";
			try (Connection connection = connect(
					() -> DriverManager.getConnection(url.formatted("sysmaster"), "informix", "in4mix"));
					var statement = connection.createStatement()) {
				statement.execute("CREATE DATABASE merge_test WITH LOG");
			}
			// An Informix VARCHAR is cut by the server unless the database is ANSI.
			verify(() -> DriverManager.getConnection(url.formatted("merge_test"), "informix", "in4mix"), false);
		}
	}

	@Test
	void informix12() throws Exception {
		informix("ibmcom/informix-developer-database:12.10.FC12W1DE");
	}

	@Test
	void informix14() throws Exception {
		informix("icr.io/informix/informix-developer-database:14.10.FC9W1DE");
	}

	@Test
	void informix15() throws Exception {
		informix("icr.io/informix/informix-developer-database:15.0.1.0.3");
	}

	@Test
	void sybase() throws Exception {
		try (var server = container("blieusong/ase-server:latest", 5000)
				.withCreateContainerCmdModifier(command -> command.withHostName("ase-server")
						.withEntrypoint("/home/sybase/bin/entrypoint.sh").withWorkingDir("/home/sybase"))) {
			server.start();
			// ASE cuts long values unless string_rtruncation is on.
			verify(() -> DriverManager.getConnection(
					"jdbc:jtds:sybase://localhost:" + server.getMappedPort(5000) + "/master", "sa", "sybase"), false);
		}
	}

	@Test
	void vertica() throws Exception {
		try (var server = container("ratiopbc/vertica-ce:v25.1.0-0", 5433)
				.waitingFor(Wait.forLogMessage(".*Vertica is now running.*\\n", 1)
						.withStartupTimeout(Duration.ofMinutes(4)))) {
			server.start();
			verify(() -> DriverManager.getConnection(
					"jdbc:vertica://localhost:" + server.getMappedPort(5433) + "/VMart", "dbadmin", ""), true);
		}
	}

	@Test
	void saphana(@TempDir final Path directory) throws Exception {
		Files.writeString(directory.resolve("password.json"), "{\"master_password\":\"HxeTest9xA\"}",
				StandardCharsets.UTF_8);
		try (var server = container("saplabs/hanaexpress:2.00.088.00.20251110.1", 39041)
				.withFileSystemBind(directory.toString(), "/hana/mounts", BindMode.READ_WRITE)
				.withCommand("--passwords-url", "file:///hana/mounts/password.json", "--agree-to-sap-license",
						"--dont-check-system")
				.withCreateContainerCmdModifier(
						command -> command.withHostName("hxehost").getHostConfig().withShmSize(1L << 30))
				.waitingFor(Wait.forLogMessage(".*Startup finished.*", 1)
						.withStartupTimeout(Duration.ofMinutes(8)))) {
			server.start();
			verify(() -> DriverManager.getConnection(
					"jdbc:sap://localhost:" + server.getMappedPort(39041) + "/?databaseName=HXE", "SYSTEM",
					"HxeTest9xA"), true);
		}
	}

	private static void mariadb(final String tag) throws Exception {
		try (var server = new MariaDBContainer("mariadb:" + tag)) {
			server.start();
			verify(() -> DriverManager.getConnection(server.getJdbcUrl(), server.getUsername(), server.getPassword()),
					true);
		}
	}

	@Test
	void mariadb105() throws Exception {
		mariadb("10.5");
	}

	@Test
	void mariadb118() throws Exception {
		mariadb("11.8");
	}

	@Test
	void cockroach() throws Exception {
		try (var server = container("cockroachdb/cockroach:v25.4.0", 26257)
				.withCreateContainerCmdModifier(command -> command.withEntrypoint("/cockroach/cockroach"))
				.withCommand("start-single-node", "--insecure", "--listen-addr=0.0.0.0:26257",
						"--store=type=mem,size=0.25", "--cache=64MiB", "--max-sql-memory=256MiB")) {
			server.start();
			verify(() -> DriverManager.getConnection("jdbc:postgresql://localhost:" + server.getMappedPort(26257)
					+ "/defaultdb?sslmode=disable&connectTimeout=5", "root", ""), true);
		}
	}

	private static void yugabyte(final String tag) throws Exception {
		try (var server = container("yugabytedb/yugabyte:" + tag, 5433).withCommand("bin/yugabyted", "start",
				"--background=false")) {
			server.start();
			verify(() -> DriverManager.getConnection("jdbc:postgresql://localhost:" + server.getMappedPort(5433)
					+ "/yugabyte?connectTimeout=5", "yugabyte", "yugabyte"), true);
		}
	}

	@Test
	void yugabyte11() throws Exception {
		yugabyte("2024.2.11.0-b36");
	}

	@Test
	void yugabyte15() throws Exception {
		yugabyte("2026.1.2.0-b137");
	}

	private static void postgres(final String tag) throws Exception {
		try (var server = container("postgres:" + tag, 5432).withEnv("POSTGRES_PASSWORD", "test")) {
			server.start();
			verify(() -> DriverManager.getConnection("jdbc:postgresql://localhost:" + server.getMappedPort(5432)
					+ "/postgres?connectTimeout=5", "postgres", "test"), true);
		}
	}

	@Test
	void postgres96() throws Exception {
		postgres("9.6.24");
	}

	@Test
	void postgres14() throws Exception {
		postgres("14.23");
	}

	@Test
	void postgres15() throws Exception {
		postgres("15.17");
	}

	@Test
	void postgres18() throws Exception {
		postgres("18.4");
	}

	@Test
	void spanner() throws Exception {
		try (var server = container("gcr.io/cloud-spanner-emulator/emulator:latest", 9010)) {
			server.start();
			verify(() -> DriverManager.getConnection("jdbc:cloudspanner://localhost:" + server.getMappedPort(9010)
					+ "/projects/test-project/instances/test-instance/databases/merge-db"
					+ ";usePlainText=true;autoConfigEmulator=true"), true);
		}
	}

	@Test
	void duckdb() throws Exception {
		verify(() -> DriverManager.getConnection("jdbc:duckdb:"), false);
	}

	@Test
	void sqlite() throws Exception {
		verify(() -> DriverManager.getConnection("jdbc:sqlite::memory:"), false);
	}

	@Test
	void hsqldb() throws Exception {
		verify(() -> DriverManager.getConnection("jdbc:hsqldb:mem:merge", "SA", ""), true);
	}
}
