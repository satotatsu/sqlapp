package com.sqlapp.data.db.dialect.test.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration.Difference;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration.Outcome;
import com.sqlapp.data.schemas.Column;

/**
 * Compound DEFAULTs (functions and operators) between products, without a
 * database.
 */
class CompoundDefaultMigrationTest {
	private static final Dialect SQL_SERVER = dialect("Microsoft SQL Server", 16, 0);
	private static final Dialect POSTGRES = dialect("PostgreSQL", 17, 0);
	private static final Dialect MYSQL = dialect("MySQL", 8, 4);
	private static final Dialect ORACLE = dialect("Oracle", 23, 0);
	private static final Dialect SQLITE = dialect("SQLite", 3, 45);

	private static Dialect dialect(final String name, final int major, final int minor) {
		return DialectResolver.getInstance().getDialect(name, major, minor, 0);
	}

	private static DefaultValueMigration.Result convert(final Dialect source, final String sql, final DataType type,
			final Dialect target) {
		return convert(source, sql, type, target, DefaultValueMigration.Options.DEFAULT);
	}

	private static DefaultValueMigration.Result convert(final Dialect source, final String sql, final DataType type,
			final Dialect target, final DefaultValueMigration.Options options) {
		final Column column = new Column("c").setDataType(type).setDefaultValue(sql);
		column.setLength(type == DataType.VARCHAR ? 100 : null);
		final Column targetColumn = new Column("c").setDataType(type);
		targetColumn.setLength(type == DataType.VARCHAR ? 100 : null);
		return DefaultValueMigration.convert(column, source, targetColumn, target, options, null);
	}

	private static void assertResult(final DefaultValueMigration.Result result, final String target,
			final Outcome outcome, final List<Difference> differences) {
		assertEquals(target, result.targetExpression(), result.diagnostics().toString());
		assertEquals(outcome, result.outcome(), result.diagnostics().toString());
		assertEquals(differences, result.differences(), result.diagnostics().toString());
	}

	@Test
	void currentUserInsideFunctionsAndConcatenation() {
		assertResult(convert(SQL_SERVER, "(upper(suser_sname()))", DataType.VARCHAR, POSTGRES), "UPPER(CURRENT_USER)",
				Outcome.CONVERTED_APPROXIMATE, List.of(Difference.FUNCTION_SEMANTICS));
		assertResult(convert(SQL_SERVER, "('A-'+suser_sname())", DataType.VARCHAR, POSTGRES), "('A-' || CURRENT_USER)",
				Outcome.CONVERTED_APPROXIMATE, List.of(Difference.FUNCTION_SEMANTICS));
		assertResult(convert(SQL_SERVER, "('A-'+suser_sname())", DataType.VARCHAR, MYSQL),
				"(CONCAT('A-', CURRENT_USER()))", Outcome.CONVERTED_APPROXIMATE,
				List.of(Difference.FUNCTION_SEMANTICS));
		assertResult(convert(POSTGRES, "('pre_'::text || CURRENT_USER)", DataType.VARCHAR, SQL_SERVER),
				"('pre_' + SUSER_SNAME())", Outcome.CONVERTED_APPROXIMATE, List.of(Difference.FUNCTION_SEMANTICS));
		assertResult(convert(ORACLE, "'A' || USER", DataType.VARCHAR, SQL_SERVER), "CONCAT('A', SUSER_SNAME())",
				Outcome.CONVERTED_APPROXIMATE, List.of(Difference.FUNCTION_SEMANTICS));
		assertResult(convert(MYSQL, "concat(_utf8mb4'a',current_user())", DataType.VARCHAR, POSTGRES),
				"('a' || CURRENT_USER)", Outcome.CONVERTED_APPROXIMATE, List.of(Difference.FUNCTION_SEMANTICS));
	}

	@Test
	void portableFunctionsAndArithmetic() {
		assertResult(convert(SQL_SERVER, "(coalesce(NULL,'n/a'))", DataType.VARCHAR, POSTGRES), "COALESCE(NULL, 'n/a')",
				Outcome.CONVERTED_EXACT, List.of());
		assertResult(convert(SQL_SERVER, "((1)+(2)*(3))", DataType.INT, POSTGRES), "(1) + (2) * (3)",
				Outcome.CONVERTED_EXACT, List.of());
		assertResult(convert(SQL_SERVER, "(ceiling((2.5)))", DataType.INT, ORACLE), "CEIL((2.5))",
				Outcome.CONVERTED_EXACT, List.of());
		assertResult(convert(POSTGRES, "round(2.5)", DataType.INT, SQL_SERVER), "ROUND(2.5, 0)",
				Outcome.CONVERTED_EXACT, List.of());
		assertResult(convert(POSTGRES, "(7 % 3)", DataType.INT, ORACLE), "MOD(7, 3)", Outcome.CONVERTED_EXACT,
				List.of());
		// Integer division truncates in SQL Server but returns a decimal in MySQL.
		assertResult(convert(SQL_SERVER, "((10)/(4))", DataType.INT, MYSQL), "((10) / (4))",
				Outcome.CONVERTED_APPROXIMATE, List.of(Difference.FUNCTION_SEMANTICS));
		assertResult(convert(SQL_SERVER, "(len(N'abc'))", DataType.INT, POSTGRES), "LENGTH('abc')",
				Outcome.CONVERTED_APPROXIMATE, List.of(Difference.FUNCTION_SEMANTICS));
		assertResult(convert(POSTGRES, "substring('abcdef'::text, 2, 3)", DataType.VARCHAR, SQL_SERVER),
				"SUBSTRING('abcdef', 2, 3)", Outcome.CONVERTED_EXACT, List.of());
	}

	@Test
	void jobFunctionMappingsApplyInsideExpressions() {
		final var options = DefaultValueMigration.Options.DEFAULT
				.withMappings(List.of(new DefaultValueMigration.Mapping.Function("dbo.next_code", "public.next_code")));
		final var result = convert(SQL_SERVER, "(upper([dbo].[next_code]((5))))", DataType.VARCHAR, POSTGRES, options);
		assertResult(result, "UPPER(public.next_code((5)))", Outcome.MAPPED, List.of());
	}

	@Test
	void partsWithoutTranslationAreNamed() {
		final var datediff = convert(SQL_SERVER, "(datediff(week,'2000-01-01',getdate()))", DataType.INT, POSTGRES);
		assertEquals(Outcome.REQUIRES_ACTION, datediff.outcome());
		assertNull(datediff.targetExpression());
		assertTrue(datediff.diagnostics().getFirst().message().contains("no translation for datediff() with unit week"),
				datediff.diagnostics().toString());
		final var pipes = convert(MYSQL, "('a' || 'b')", DataType.VARCHAR, POSTGRES);
		assertTrue(pipes.diagnostics().getFirst().message().contains("||"), pipes.diagnostics().toString());
		final var user = convert(SQL_SERVER, "(upper(suser_sname()))", DataType.VARCHAR, SQLITE);
		assertTrue(user.diagnostics().getFirst().message().contains("the target has no users"),
				user.diagnostics().toString());
		final var number = convert(SQL_SERVER, "('a'+(1))", DataType.VARCHAR, POSTGRES);
		assertEquals(Outcome.REQUIRES_ACTION, number.outcome());
	}

	@Test
	void dateArithmeticBetweenProducts() {
		assertResult(convert(SQL_SERVER, "(dateadd(day,(30),sysdatetime()))", DataType.TIMESTAMP, MYSQL),
				"(CURRENT_TIMESTAMP + INTERVAL 30 DAY)", Outcome.CONVERTED_APPROXIMATE,
				List.of(Difference.TIME_BASIS, Difference.PRECISION));
		assertResult(convert(SQL_SERVER, "(getdate()+(1))", DataType.DATETIME, ORACLE),
				"SYSTIMESTAMP + INTERVAL '1' DAY(2)", Outcome.CONVERTED_EXACT, List.of());
		assertResult(convert(SQL_SERVER, "(dateadd(day,(-365),CONVERT([date],getdate())))", DataType.DATE, POSTGRES),
				"CAST(statement_timestamp() AS date) - 365", Outcome.CONVERTED_APPROXIMATE,
				List.of(Difference.TIME_BASIS));
		assertResult(convert(SQL_SERVER, "(dateadd(quarter,(1),CONVERT([date],getdate())))", DataType.DATE, POSTGRES),
				"CAST(CAST(statement_timestamp() AS date) + INTERVAL '3 month' AS date)", Outcome.CONVERTED_APPROXIMATE,
				List.of(Difference.TIME_BASIS));
		assertResult(convert(POSTGRES, "(now() + '1 day 02:30:00'::interval)", DataType.TIMESTAMP, SQL_SERVER),
				"DATEADD(MINUTE, 30, DATEADD(HOUR, 2, DATEADD(DAY, 1, SYSDATETIME())))", Outcome.CONVERTED_APPROXIMATE,
				List.of(Difference.TIME_BASIS, Difference.EVALUATION_POINT));
		assertResult(convert(MYSQL, "date_sub(now(),interval 2 hour)", DataType.DATETIME, POSTGRES),
				"CAST(statement_timestamp() AS timestamp) - INTERVAL '2 hour'", Outcome.CONVERTED_EXACT, List.of());
		assertResult(convert(ORACLE, "SYSDATE + INTERVAL '400' DAY(3)", DataType.DATETIME, MYSQL),
				"(CURRENT_TIMESTAMP + INTERVAL 400 DAY)", Outcome.CONVERTED_APPROXIMATE,
				List.of(Difference.TIME_BASIS));
		// Oracle ADD_MONTHS moves the last day of a month to the last day.
		assertResult(convert(ORACLE, "ADD_MONTHS(SYSDATE, 1)", DataType.DATETIME, SQL_SERVER),
				"DATEADD(MONTH, 1, SYSDATETIME())", Outcome.CONVERTED_APPROXIMATE,
				List.of(Difference.FUNCTION_SEMANTICS));
		assertResult(convert(SQL_SERVER, "(dateadd(month,(1),getdate()))", DataType.DATETIME, ORACLE),
				"ADD_MONTHS(SYSTIMESTAMP, 1)", Outcome.CONVERTED_APPROXIMATE, List.of(Difference.FUNCTION_SEMANTICS));
	}

	@Test
	void dateDifferencesBetweenProducts() {
		// SQL Server DATEDIFF counts day, month and year boundaries.
		assertResult(convert(SQL_SERVER, "(datediff(day,'2000-01-01',getdate()))", DataType.INT, ORACLE),
				"(TRUNC(SYSTIMESTAMP) - TRUNC(DATE '2000-01-01'))", Outcome.CONVERTED_EXACT, List.of());
		assertResult(convert(SQL_SERVER, "(datediff(month,'2000-01-01',getdate()))", DataType.INT, MYSQL),
				"(((YEAR(CURRENT_TIMESTAMP) - YEAR(DATE '2000-01-01')) * 12 + MONTH(CURRENT_TIMESTAMP) - MONTH(DATE '2000-01-01')))",
				Outcome.CONVERTED_APPROXIMATE, List.of(Difference.TIME_BASIS, Difference.PRECISION));
		assertResult(convert(SQL_SERVER, "(datediff(year,'2000-01-01',getdate()))", DataType.INT, POSTGRES),
				"CAST(EXTRACT(YEAR FROM CAST(statement_timestamp() AS timestamp)) - EXTRACT(YEAR FROM DATE '2000-01-01') AS integer)",
				Outcome.CONVERTED_APPROXIMATE, List.of(Difference.TIME_BASIS));
		// MySQL DATEDIFF(end, start) and PostgreSQL date - date are day differences.
		assertResult(convert(MYSQL, "(datediff(curdate(),_utf8mb4'2000-01-01'))", DataType.INT, SQL_SERVER),
				"DATEDIFF(day, CAST('2000-01-01' AS date), CONVERT (date, SYSDATETIME()))",
				Outcome.CONVERTED_APPROXIMATE, List.of(Difference.TIME_BASIS));
		assertResult(convert(POSTGRES, "(CURRENT_DATE - '2000-01-01'::date)", DataType.INT, MYSQL),
				"(DATEDIFF((CURRENT_DATE), DATE '2000-01-01'))", Outcome.CONVERTED_APPROXIMATE,
				List.of(Difference.EVALUATION_POINT));
		assertResult(convert(POSTGRES, "(now()::date - DATE '2000-01-01')", DataType.INT, ORACLE),
				"(TRUNC(TRUNC(LOCALTIMESTAMP)) - TRUNC(DATE '2000-01-01'))", Outcome.CONVERTED_APPROXIMATE,
				List.of(Difference.EVALUATION_POINT));
	}

	@Test
	void castsBetweenProducts() {
		assertResult(convert(SQL_SERVER, "(CONVERT([varchar](10),(12)))", DataType.VARCHAR, MYSQL),
				"(CAST((12) AS CHAR(10)))", Outcome.CONVERTED_EXACT, List.of());
		assertResult(convert(SQL_SERVER, "(CONVERT([int],'7'))", DataType.INT, ORACLE), "CAST('7' AS NUMBER(10,0))",
				Outcome.CONVERTED_EXACT, List.of());
		assertResult(convert(SQL_SERVER, "(CAST((1.5) AS [decimal](5,2)))", DataType.INT, POSTGRES),
				"CAST((1.5) AS DECIMAL(5,2))", Outcome.CONVERTED_EXACT, List.of());
		assertResult(convert(ORACLE, "CAST(12 AS VARCHAR2(10))", DataType.VARCHAR, SQL_SERVER),
				"CAST(12 AS VARCHAR(10))", Outcome.CONVERTED_EXACT, List.of());
		// CASE and SQL Server IIF.
		assertResult(
				convert(SQL_SERVER, "(case when datediff(day,'2000-01-01',getdate())>(0) then 'a' else 'b' end)",
						DataType.VARCHAR, ORACLE),
				"CASE WHEN (TRUNC(SYSTIMESTAMP) - TRUNC(DATE '2000-01-01')) > (0) THEN 'a' ELSE 'b' END",
				Outcome.CONVERTED_EXACT, List.of());
		assertResult(convert(SQL_SERVER, "(iif((1)=(1),(2),NULL))", DataType.INT, POSTGRES),
				"CASE WHEN (1) = (1) THEN (2) ELSE NULL END", Outcome.CONVERTED_EXACT, List.of());
		final var mixed = convert(SQL_SERVER, "(case when (1)=(1) then (2) else 'x' end)", DataType.INT, POSTGRES);
		assertEquals(Outcome.REQUIRES_ACTION, mixed.outcome());
		assertTrue(mixed.diagnostics().getFirst().message().contains("CASE with results of different types"),
				mixed.diagnostics().toString());
	}

	@Test
	void dateArithmeticWithoutTranslation() {
		// MySQL now() + 1 is numeric, not a day.
		assertTrue(convert(MYSQL, "(now() + 1)", DataType.DATETIME, POSTGRES).diagnostics().getFirst().message()
				.contains("on a date/time"));
		assertTrue(convert(SQL_SERVER, "(dateadd(millisecond,(5),getdate()))", DataType.DATETIME, POSTGRES)
				.diagnostics().getFirst().message().contains("unit millisecond"));
		assertTrue(convert(SQL_SERVER, "(dateadd(day,(30),getdate()))", DataType.DATETIME, SQLITE).diagnostics()
				.getFirst().message().contains("the target has none"));
		assertTrue(convert(POSTGRES, "(now() - CURRENT_TIMESTAMP)", DataType.TIMESTAMP, SQL_SERVER).diagnostics()
				.getFirst().message().contains("between"));
	}

	@Test
	void strictWithholdsApproximateExpressions() {
		final var result = convert(SQL_SERVER, "(upper(suser_sname()))", DataType.VARCHAR, POSTGRES,
				new DefaultValueMigration.Options(true, List.of()));
		assertEquals(Outcome.REQUIRES_ACTION, result.outcome());
		assertEquals("UPPER(CURRENT_USER)", result.candidateExpression());
	}
}
