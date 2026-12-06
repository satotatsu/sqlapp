package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import java.time.LocalTime;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksTimeHandler;

class DatabricksTimeTest {
	@Test
	void generatesEveryPrecisionAndPreservesXml() throws Exception {
		var dialect = Databricks.fromServerVersion("2026.46", true);
		Schema schema = new Schema("s").setDialect(dialect);
		dialect.applyProductInfo(schema);
		Table table = new Table("times");
		schema.getTables().add(table);
		for (int p = 0; p <= 6; p++) {
			Column column = new Column("t" + p);
			assertTrue(dialect.setDbType("TIME(" + p + ")", null, null, column));
			assertEquals((long) p, column.getLength());
			table.getColumns().add(column);
		}
		Schema restored = SchemaUtils.readXml(new java.io.StringReader(schema.asXml()));
		String sql = restored.getDialect().createSqlFactoryRegistry()
				.createSql(restored.getTables().getFirst(), SqlType.CREATE).getFirst().getSqlText();
		for (int p = 0; p <= 6; p++)
			assertTrue(sql.contains("TIME(" + p + ")"), sql);
		assertFalse(Databricks.fromServerVersion("18.2", false).supportsTime());
		assertNotEquals(DataType.TIME, new Databricks14_1().getDbDataTypes().getDbType(DataType.TIME).getDataType());
		assertFalse(Databricks.fromServerVersion("2026.45", true).supportsTime());
		assertThrows(UnsupportedOperationException.class,
				() -> new Databricks14_1().createSqlFactoryRegistry().createSql(table, SqlType.CREATE));
	}

	@Test
	void neverTruncatesFractionalSecondsOrAcceptsOffsets() {
		for (int p = 0; p <= 6; p++) {
			Column column = new Column("t").setDataType(DataType.TIME).setLength(p);
			int nanos = (int) Math.pow(10, 9 - p);
			assertEquals("00:00", DatabricksTimeHandler.encode(LocalTime.MIDNIGHT, column));
			assertThrows(IllegalArgumentException.class,
					() -> DatabricksTimeHandler.encode(LocalTime.ofNanoOfDay(1), column));
			if (p > 0)
				assertNotNull(DatabricksTimeHandler.encode(LocalTime.ofNanoOfDay(nanos), column));
		}
		Column column = new Column("t");
		assertThrows(IllegalArgumentException.class, () -> DatabricksTimeHandler.encode("24:00:00", column));
		assertThrows(IllegalArgumentException.class, () -> DatabricksTimeHandler.encode("12:00:00+09:00", column));
		assertThrows(IllegalArgumentException.class, () -> DatabricksTimeHandler.precision(column.setLength(7)));
		assertThrows(IllegalArgumentException.class, () -> DatabricksTimeHandler.precision(column.setLength(-1)));
		var dialect = Databricks.fromServerVersion("2026.46", true);
		Column millis = new Column("t").setDialect(dialect).setDataType(DataType.TIME).setLength(3);
		assertEquals("CAST('12:34:56.123' AS TIME(3))",
				dialect.getSqlValueDefinition(millis, LocalTime.parse("12:34:56.123")));
		assertThrows(IllegalArgumentException.class,
				() -> dialect.getSqlValueDefinition(millis, LocalTime.parse("12:34:56.123456")));
	}
}
