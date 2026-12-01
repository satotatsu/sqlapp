package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.time.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.*;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksIntervalHandler;
import com.sqlapp.data.interval.IntervalValue;
import com.sqlapp.data.schemas.*;

class DatabricksIntervalTest {
	private final Databricks dialect = DialectHolder.defaultDialect;

	private Column column(String type) {
		Column column = new Column("value");
		assertTrue(dialect.setDbType(type, null, null, column));
		return column;
	}

	@Test
	void allStandardQualifiersMapToNativeDdlWithoutPrecisionSyntax() {
		for (String qualifier : new String[] { "YEAR", "MONTH", "YEAR TO MONTH", "DAY", "HOUR", "MINUTE", "SECOND",
				"DAY TO HOUR", "DAY TO MINUTE", "DAY TO SECOND", "HOUR TO MINUTE", "HOUR TO SECOND",
				"MINUTE TO SECOND" }) {
			Column column = column("INTERVAL " + qualifier);
			Table table = new Table("t");
			table.getColumns().add(column);
			String ddl = dialect.createSqlFactoryRegistry().createSql(table, com.sqlapp.data.db.sql.SqlType.CREATE)
					.getFirst().getSqlText();
			assertTrue(ddl.contains("INTERVAL " + qualifier), ddl);
			assertFalse(ddl.contains("SECOND("), ddl);
		}
		assertFalse(dialect.setDbType("INTERVAL YEAR TO DAY", null, null, new Column("bad")));
		assertFalse(dialect.setDbType("INTERVAL SECOND(9)", null, null, new Column("bad")));
		Column direct = new Column("direct").setDialect(dialect).setDataTypeName("INTERVAL DAY TO SECOND");
		assertDoesNotThrow(() -> dialect.createSqlBuilder().definition(direct, false));
	}

	@Test
	void validatesPhysicalBoundsBeforeReturningLiterals() {
		Column ym = column("INTERVAL YEAR TO MONTH"), dt = column("INTERVAL DAY TO SECOND");
		assertEquals("INTERVAL '+1-2' YEAR TO MONTH", dialect.getSqlValueDefinition(ym, Period.ofMonths(14)));
		assertEquals("CAST(CAST(? AS INTERVAL MONTH) AS INTERVAL YEAR TO MONTH)",
				dialect.getDbDataType(ym).getJdbcTypeHandler().writeExpression("?", ym));
		assertDoesNotThrow(
				() -> dialect.getSqlValueDefinition(ym, new IntervalValue(Integer.MAX_VALUE, 0, Duration.ZERO)));
		assertThrows(ArithmeticException.class, () -> dialect.getSqlValueDefinition(ym,
				new IntervalValue((long) Integer.MAX_VALUE + 1, 0, Duration.ZERO)));
		Duration maximum = Duration.ofSeconds(Long.MAX_VALUE / 1_000_000, Long.MAX_VALUE % 1_000_000 * 1000);
		assertDoesNotThrow(() -> dialect.getSqlValueDefinition(dt, maximum));
		assertThrows(ArithmeticException.class, () -> dialect.getSqlValueDefinition(dt, maximum.plusNanos(1000)));
		assertThrows(ArithmeticException.class, () -> dialect.getSqlValueDefinition(dt, Duration.ofNanos(1)));
	}

	@Test
	void rejectsQualifierTruncationAndMixedIntervalFamilies() {
		assertThrows(ArithmeticException.class,
				() -> dialect.getSqlValueDefinition(column("INTERVAL YEAR"), Period.ofMonths(13)));
		assertThrows(ArithmeticException.class,
				() -> dialect.getSqlValueDefinition(column("INTERVAL DAY TO HOUR"), Duration.ofMinutes(61)));
		assertThrows(IllegalArgumentException.class,
				() -> dialect.getSqlValueDefinition(column("INTERVAL MONTH"), Duration.ofDays(1)));
		assertThrows(IllegalArgumentException.class,
				() -> dialect.getSqlValueDefinition(column("INTERVAL SECOND"), Period.ofMonths(1)));
	}

	@Test
	void nativeProjectionDecodesToTheSharedExactValue() throws Exception {
		var handler = new DatabricksIntervalHandler(DataType.INTERVAL_DAY_TO_SECOND);
		ResultSet rows = (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { ResultSet.class }, (p, m, a) -> {
					if (m.getName().equals("getString"))
						return "INTERVAL '-1 02:03:04.123456' DAY TO SECOND";
					throw new AssertionError(m.getName());
				});
		assertEquals(
				new IntervalValue(0, 0,
						Duration.ofDays(-1).minusHours(2).minusMinutes(3).minusSeconds(4).minusNanos(123456000)),
				handler.getObject(rows, 1));
	}

	@Test
	void typedBindingUsesTextAndRetainsDayNormalizationWarnings() throws Exception {
		Column column = column("INTERVAL DAY TO SECOND");
		var handler = (DatabricksIntervalHandler) dialect.getDbDataType(column).getJdbcTypeHandler();
		Object[] bound = { null };
		PreparedStatement statement = (PreparedStatement) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { PreparedStatement.class }, (p, m, a) -> {
					if (m.getName().equals("setString")) {
						bound[0] = a[1];
						return null;
					}
					throw new AssertionError(m.getName());
				});
		handler.setObject(statement, 1, Duration.ofSeconds(-1, 999999000), column);
		assertEquals("-0 00:00:00.000001", bound[0]);
		var result = handler.prepareInterval(Period.ofDays(1), column);
		assertTrue(result.warnings().contains("CALENDAR_DAYS_AS_24_HOURS"));
		assertEquals(new IntervalValue(0, 0, Duration.ofDays(1)), result.value());
	}

	@Test
	void schemaXmlRetainsCanonicalIntervalsAndNativeQualifiers() throws Exception {
		Schema schema = new Schema("s");
		dialect.applyProductInfo(schema);
		Table table = new Table("t");
		schema.getTables().add(table);
		table.getColumns().add(column("INTERVAL DAY TO SECOND"));
		Row row = table.newRow();
		row.put("value", Duration.ofNanos(-1000));
		table.getRows().add(row);
		Schema copy = SchemaUtils.readXml(new java.io.StringReader(schema.asXml()));
		Column restored = copy.getTables().get("t").getColumns().get("value");
		assertEquals(DataType.INTERVAL_DAY_TO_SECOND, restored.getDataType());
		assertEquals("INTERVAL DAY TO SECOND", restored.getDataTypeName());
		assertTrue(dialect.createSqlFactoryRegistry()
				.createSql(copy.getTables().get("t"), com.sqlapp.data.db.sql.SqlType.CREATE).getFirst().getSqlText()
				.contains("INTERVAL DAY TO SECOND"));
		assertEquals(new IntervalValue(0, 0, Duration.ofNanos(-1000)),
				(Object) copy.getTables().get("t").getRows().getFirst().get("value"));
	}
}
