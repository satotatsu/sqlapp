package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.db.dialect.databricks.util.*;

class DatabricksReviewRegressionTest {
	private final Databricks dialect = Databricks.fromServerVersion("2026.46", true);

	private Column column(String type) {
		Column c = new Column("payload");
		assertTrue(dialect.setDbType(type, null, null, c));
		return c;
	}

	@Test
	void defaultDecimalsRejectRoundingAndOverflowBeforeBindingOrRendering() throws Exception {
		Column column = new Column("amount").setDataType(DataType.DECIMAL);
		var statement = (java.sql.PreparedStatement) java.lang.reflect.Proxy.newProxyInstance(
				getClass().getClassLoader(), new Class<?>[] { java.sql.PreparedStatement.class },
				(proxy, method, args) -> {
					throw new AssertionError("Unexpected binding");
				});
		for (String bad : List.of("1.25", "-1.25", "10000000000")) {
			assertThrows(IllegalArgumentException.class,
					() -> DatabricksDecimalHandler.exact(new BigDecimal(bad), column));
			assertThrows(IllegalArgumentException.class,
					() -> new DatabricksDecimalHandler().setObject(statement, 1, new BigDecimal(bad), column));
			assertThrows(IllegalArgumentException.class,
					() -> dialect.getSqlValueDefinition(column, new BigDecimal(bad)));
		}
		assertEquals(new BigDecimal("9999999999"),
				DatabricksDecimalHandler.exact(new BigDecimal("9999999999.0"), column));
		assertNull(DatabricksDecimalHandler.exact(null, column));
		assertThrows(IllegalArgumentException.class,
				() -> DatabricksDecimalHandler.exact(new BigDecimal("1.1"), column.clone().setLength(20)));
		assertEquals(new BigDecimal("1.25"),
				DatabricksDecimalHandler.exact(new BigDecimal("1.25"), column.clone().setScale(2)));
	}

	@Test
	void combinedRenameUsesTheNewNameAndNeverDropsTheColumn() {
		Table before = new Table("t").setCatalogName("c").setSchemaName("s");
		before.getColumns().add(new Column("id").setDataType(DataType.INT));
		before.getColumns().add(new Column("old").setDataType(DataType.INT).setRemarks("before"));
		Table after = before.clone();
		after.getColumns().get("old").setName("new").setRemarks("after").setNotNull(true);
		var operations = dialect.createSqlFactoryRegistry().createSql(before.diff(after, new com.sqlapp.data.schemas.DefaultSchemaEqualsHandler().setColumnRenameDetection(com.sqlapp.data.schemas.ColumnRenameDetection.INFER)), SqlType.ALTER);
		assertEquals(3, operations.size());
		assertTrue(operations.getFirst().getSqlText().contains("RENAME COLUMN `old` TO `new`"));
		assertTrue(operations.get(1).getSqlText().contains("ALTER COLUMN `new` SET NOT NULL"));
		assertTrue(operations.get(2).getSqlText().contains("ALTER COLUMN `new` COMMENT 'after'"));
		assertTrue(operations.stream()
				.noneMatch(op -> op.getSqlText().contains("DROP COLUMN") || op.getSqlText().contains("ADD COLUMN")));
	}

	@Test
	void readsAttributesWhenQuotedNamespaceIdentifiersContainParentheses() {
		Table table = new Table("x(y");
		table.getColumns().add(new Column("id").setDataType(DataType.BIGINT));
		table.setDefinition(
				"CREATE TABLE `c(x`.`s)y`.`x(y` (`id` BIGINT GENERATED ALWAYS AS IDENTITY (START WITH 7 INCREMENT BY 2)) USING DELTA COMMENT '()'");
		DatabricksDdlParser.enrich(table);
		assertTrue(table.getColumns().getFirst().isIdentity());
		assertEquals(7L, table.getColumns().getFirst().getIdentityStartValue());
		assertEquals(2L, table.getColumns().getFirst().getIdentityStep());
	}

	@Test
	void integralMapKeysAreCanonicalAndBoundedWithoutChangingStringKeys() {
		Column c = column("MAP<INT,STRING>");
		assertEquals("{\"1\":\"value\",\"-2\":null}",
				DatabricksJsonHandler.prepareValue("{\"+001\":\"value\",\"-02\":null}", c));
		for (String bad : List.of("{\"1\":null,\"01\":\"duplicate\"}", "{\"2147483648\":null}", "{\"1.2\":null}"))
			assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler.prepareValue(bad, c));
		for (String type : List.of("TINYINT", "SMALLINT", "INT", "INTEGER", "BIGINT")) {
			Column map = column("ARRAY<MAP<" + type + ",VARIANT>>");
			String sql = new DatabricksJsonHandler().writeExpression("?", map);
			assertTrue(sql.contains("MAP<STRING,STRING>"), sql);
			assertTrue(sql.contains("transform_keys"), sql);
			assertEquals(1L, sql.chars().filter(ch -> ch == '?').count());
		}
		assertThrows(IllegalArgumentException.class,
				() -> DatabricksJsonHandler.prepareValue("{\"128\":null}", column("MAP<TINYINT,STRING>")));
		assertThrows(IllegalArgumentException.class,
				() -> DatabricksJsonHandler.prepareValue("{\"32768\":null}", column("MAP<SMALLINT,STRING>")));
		assertThrows(IllegalArgumentException.class, () -> DatabricksJsonHandler
				.prepareValue("{\"9223372036854775808\":null}", column("MAP<BIGINT,STRING>")));
		assertEquals("{\"01\":null}",
				DatabricksJsonHandler.prepareValue("{\"01\":null}", column("MAP<STRING,STRING>")));
		assertThrows(UnsupportedOperationException.class,
				() -> new DatabricksJsonHandler().writeExpression("?", column("MAP<DATE,STRING>")));
	}
}
