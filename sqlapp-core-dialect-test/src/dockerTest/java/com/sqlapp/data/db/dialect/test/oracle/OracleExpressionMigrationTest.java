/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-dialect-test.
 */
package com.sqlapp.data.db.dialect.test.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.oracle.OracleContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.ColumnMigration;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.defaultvalue.CheckConditionMigration;
import com.sqlapp.data.db.dialect.defaultvalue.ViewQueryMigration;
import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.View;

/**
 * SQL Server CHECK conditions, computed columns and DEFAULTs with DATEDIFF, CASE
 * and IIF converted for Oracle, created there and evaluated.
 */
class OracleExpressionMigrationTest {
	private static final OracleContainer ORACLE = ReusableTestcontainers
			.configure(new OracleContainer(OracleTestEnvironment.image())
					.withStartupTimeout(java.time.Duration.ofMinutes(10)));

	private static final PostgreSQLContainer POSTGRES = ReusableTestcontainers
			.configure(new PostgreSQLContainer("postgres:17"));

	@BeforeAll
	static void start() {
		ReusableTestcontainers.start(ORACLE);
		ReusableTestcontainers.start(POSTGRES);
	}

	@AfterAll
	static void stop() {
		ReusableTestcontainers.stop(ORACLE);
		ReusableTestcontainers.stop(POSTGRES);
	}

	private static List<String> rows(final java.sql.Statement statement, final String query) throws SQLException {
		final var rows = new ArrayList<String>();
		try (var result = statement.executeQuery(query)) {
			final int count = result.getMetaData().getColumnCount();
			while (result.next()) {
				final var row = new ArrayList<String>();
				for (int i = 1; i <= count; i++)
					row.add(result.getString(i));
				rows.add(String.join("|", row));
			}
		}
		return rows;
	}

	/** SQL Server views proposed for Oracle, created there and queried. */
	@Test
	void sqlServerViewsOnOracle() throws Exception {
		final Table items = new Table("v_items");
		items.getColumns().add(new Column("id").setDataType(DataType.INT));
		items.getColumns().add(new Column("qty").setDataType(DataType.INT));
		items.getColumns().add(new Column("code").setDataType(DataType.VARCHAR).setLength(10L));
		try (var connection = ORACLE.createConnection(""); var statement = connection.createStatement()) {
			final Dialect oracle = DialectResolver.getInstance().getDialect(connection);
			// The transfer creates SQL Server's lower-case names quoted, as they are.
			statement.execute(
					"CREATE TABLE \"v_items\" (\"id\" NUMBER(10) PRIMARY KEY, \"qty\" NUMBER(10), \"code\" VARCHAR2(10))");
			statement.execute("INSERT INTO \"v_items\" VALUES (1, 12, 'ab')");
			statement.execute("INSERT INTO \"v_items\" VALUES (2, 3, NULL)");
			statement.execute("INSERT INTO \"v_items\" VALUES (3, 20, 'ab')");
			for (final String view : List.of(
					"CREATE VIEW dbo.v_sizes AS SELECT i.id, ISNULL(i.code, 'none') AS code, CASE WHEN i.qty > 10"
							+ " THEN 'big' ELSE 'small' END AS size, LEN(i.code) AS code_length FROM dbo.v_items AS i"
							+ " WHERE i.qty > 0",
					"CREATE VIEW dbo.v_codes AS SELECT code, COUNT(*) AS n, SUM(qty) total FROM dbo.v_items"
							+ " GROUP BY code HAVING COUNT(*) > 1")) {
				final var result = ViewQueryMigration.convert(view, List.of(items), SQL_SERVER, oracle, java.util.Map.of(),
						List.of());
				assertNotNull(result.targetQuery(), result.toString());
				final String name = view.substring(view.indexOf("dbo.") + 4, view.indexOf(" AS "));
				statement.execute("CREATE VIEW " + oracle.quote(name) + " AS " + result.targetQuery());
			}
			assertEquals(List.of("1|ab|big|2", "2|none|small|null", "3|ab|big|2"),
					rows(statement, "SELECT * FROM \"v_sizes\" ORDER BY 1"));
			assertEquals(List.of("ab|2|32"), rows(statement, "SELECT * FROM \"v_codes\""));
		}
	}

	/** An Oracle view read from Oracle, proposed for PostgreSQL, created there and queried. */
	@Test
	void oracleViewsOnPostgres() throws Exception {
		final View view;
		final Table table;
		final Dialect oracle;
		try (var connection = ORACLE.createConnection(""); var statement = connection.createStatement()) {
			oracle = DialectResolver.getInstance().getDialect(connection);
			statement.execute("CREATE TABLE o_items (id NUMBER(10) PRIMARY KEY, qty NUMBER(10), code VARCHAR2(10))");
			statement.execute("CREATE VIEW o_sizes AS SELECT i.id, NVL(i.code, 'none') code, DECODE(i.qty, 0, 'zero',"
					+ " 'some') amount, NVL2(i.code, 'set', 'unset') has_code FROM o_items i WHERE i.qty >= 0");
			final var schemaReader = oracle.getCatalogReader().getSchemaReader();
			final String schema = schemaReader.getCurrentSchemaName(connection);
			final var tables = schemaReader.getTableReader();
			tables.setSchemaName(schema);
			tables.setObjectName("O_ITEMS");
			table = tables.getAllFull(connection).getFirst();
			final var views = schemaReader.getViewReader();
			views.setSchemaName(schema);
			views.setObjectName("O_SIZES");
			view = (View) views.getAllFull(connection).getFirst();
		}
		try (var connection = POSTGRES.createConnection(""); var statement = connection.createStatement()) {
			final Dialect postgres = DialectResolver.getInstance().getDialect(connection);
			final var result = ViewQueryMigration.convert(String.join("\n", view.getStatement()), List.of(table),
					oracle, postgres, java.util.Map.of(), List.of());
			assertNotNull(result.targetQuery(), result.toString());
			// The transfer creates Oracle's upper-case names as they are.
			statement.execute("CREATE TABLE \"O_ITEMS\" (\"ID\" int PRIMARY KEY, \"QTY\" int, \"CODE\" varchar(10))");
			statement.execute("INSERT INTO \"O_ITEMS\" VALUES (1, 0, 'a'), (2, 5, NULL)");
			statement.execute("CREATE VIEW o_sizes AS " + result.targetQuery());
			assertEquals(List.of("1|a|zero|set", "2|none|some|unset"),
					rows(statement, "SELECT * FROM o_sizes ORDER BY 1"), result.targetQuery());
		}
	}

	private static final Dialect SQL_SERVER = DialectResolver.getInstance().getDialect("Microsoft SQL Server", 16, 0,
			0);

	private static List<Column> columns() {
		final var columns = new ArrayList<Column>();
		columns.add(new Column("START_DATE").setDataType(DataType.DATE));
		columns.add(new Column("END_DATE").setDataType(DataType.TIMESTAMP));
		columns.add(new Column("QTY").setDataType(DataType.INT));
		columns.add(new Column("CODE").setDataType(DataType.VARCHAR).setLength(10L));
		return columns;
	}

	private static String value(final String formula, final Dialect oracle) {
		final var result = CheckConditionMigration.convertValue(formula, columns(), SQL_SERVER, oracle, List.of());
		assertNotNull(result.targetExpression(), result.toString());
		return result.targetExpression();
	}

	private static String check(final String condition, final Dialect oracle) {
		final var result = CheckConditionMigration.convert(condition, columns(), SQL_SERVER, oracle, List.of());
		assertNotNull(result.targetExpression(), result.toString());
		return result.targetExpression();
	}

	@Test
	void sqlServerExpressionsOnOracle() throws Exception {
		try (var connection = ORACLE.createConnection(""); var statement = connection.createStatement()) {
			final Dialect oracle = DialectResolver.getInstance().getDialect(connection);
			final var since = ColumnMigration.convert(new Column("SINCE").setDataType(DataType.INT)
					.setDefaultValue("(datediff(day,'2000-01-01',getdate()))"), SQL_SERVER, oracle);
			final String sinceDefault = since.candidate().getDefaultValue();
			assertNotNull(sinceDefault, since.toString());
			final String ddl = "CREATE TABLE X_EXPR (ID NUMBER(10) NOT NULL PRIMARY KEY, START_DATE DATE,"
					+ " END_DATE TIMESTAMP, QTY NUMBER(10), CODE VARCHAR2(10),"
					+ " DAYS NUMBER GENERATED ALWAYS AS (" + value("DATEDIFF(day, start_date, end_date)", oracle)
					+ ") VIRTUAL,"
					+ " MONTHS NUMBER GENERATED ALWAYS AS (" + value("DATEDIFF(month, start_date, end_date)", oracle)
					+ ") VIRTUAL,"
					+ " YEARS NUMBER GENERATED ALWAYS AS (" + value("DATEDIFF(year, start_date, end_date)", oracle)
					+ ") VIRTUAL,"
					+ " TIER VARCHAR2(4) GENERATED ALWAYS AS ("
					+ value("CASE WHEN qty > 10 THEN 'bulk' WHEN qty > 0 THEN 'some' ELSE 'none' END", oracle)
					+ ") VIRTUAL,"
					+ " AMOUNT VARCHAR2(4) GENERATED ALWAYS AS (" + value("IIF(qty > 5, 'many', 'few')", oracle)
					+ ") VIRTUAL,"
					+ " SINCE NUMBER(10) DEFAULT " + sinceDefault + ","
					+ " CONSTRAINT CK_PERIOD CHECK (" + check("DATEDIFF(day, start_date, end_date) <= 400", oracle)
					+ "),"
					+ " CONSTRAINT CK_CODE CHECK (" + check("CASE code WHEN 'x' THEN 1 ELSE 0 END = 0", oracle) + "))";
			try {
				statement.execute(ddl);
			} catch (final SQLException e) {
				throw new AssertionError(ddl, e);
			}
			statement.execute("INSERT INTO X_EXPR(ID, START_DATE, END_DATE, QTY, CODE)"
					+ " VALUES (1, DATE '2024-01-31', TIMESTAMP '2024-03-01 23:59:00', 12, 'a')");
			statement.execute("INSERT INTO X_EXPR(ID, START_DATE, END_DATE, QTY, CODE)"
					+ " VALUES (2, DATE '2024-12-31', TIMESTAMP '2025-01-01 00:00:01', 0, 'b')");
			final var rows = new ArrayList<String>();
			try (var result = statement.executeQuery(
					"SELECT DAYS, MONTHS, YEARS, TIER, AMOUNT, CASE WHEN SINCE > 9000 THEN 'Y' END FROM X_EXPR ORDER BY ID")) {
				while (result.next()) {
					rows.add(result.getString(1) + "|" + result.getString(2) + "|" + result.getString(3) + "|"
							+ result.getString(4) + "|" + result.getString(5) + "|" + result.getString(6));
				}
			}
			assertEquals(List.of("30|2|0|bulk|many|Y", "1|1|1|none|few|Y"), rows, ddl);
			assertThrows(SQLException.class, () -> statement.execute("INSERT INTO X_EXPR(ID, START_DATE, END_DATE)"
					+ " VALUES (3, DATE '2024-01-01', TIMESTAMP '2026-01-01 00:00:00')"));
			assertThrows(SQLException.class,
					() -> statement.execute("INSERT INTO X_EXPR(ID, CODE) VALUES (4, 'x')"));
		}
	}
}
