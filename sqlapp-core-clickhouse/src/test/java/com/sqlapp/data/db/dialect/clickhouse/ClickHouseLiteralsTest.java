/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.Proxy;
import java.math.BigInteger;
import java.sql.ResultSet;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseTypes;

class ClickHouseLiteralsTest {
	@Test
	void exactWideNumbersBytesAndStringEscapes() {
		assertEquals("CAST(CAST('18446744073709551615' AS UInt64) AS UInt64)",
				literal("UInt64", new BigInteger("18446744073709551615")));
		assertEquals("CAST(CAST('0.00000001' AS Decimal(20,8)) AS Decimal(20,8))",
				literal("Decimal(20,8)", new java.math.BigDecimal("1E-8")));
		assertEquals("CAST(unhex('00ff20') AS FixedString(3))", literal("FixedString(3)", new byte[] { 0, -1, 32 }));
		assertEquals("CAST('a\\'b\\\\c' AS String)", literal("String", "a'b\\c"));
		assertEquals("NULL", literal("Nullable(String)", null));
	}

	@Test
	void nestedArraysMapsAndNamedTuples() {
		assertEquals("CAST([1, NULL, 3] AS Array(Nullable(UInt64)))",
				literal("Array(Nullable(UInt64))", new Long[] { 1L, null, 3L }));
		assertEquals("CAST(map('k', [1, 2]) AS Map(String, Array(UInt64)))",
				literal("Map(String, Array(UInt64))", Map.of("k", new long[] { 1, 2 })));
		assertEquals("CAST(tuple(CAST('1' AS UInt64), ['a', 'b']) AS Tuple(Mixed UInt64, values Array(String)))",
				literal("Tuple(Mixed UInt64, values Array(String))",
						Map.of("Mixed", BigInteger.ONE, "values", List.of("a", "b"))));
		assertThrows(IllegalArgumentException.class, () -> literal("Tuple(a UInt64)", Map.of("other", 1)));
		assertThrows(IllegalArgumentException.class, () -> literal("Tuple(UInt64, String)", List.of(1)));
	}

	@Test
	void timestampsPreserveNanosecondsAndInstant() {
		assertEquals("CAST(fromUnixTimestamp64Nano(1123456789) AS DateTime64(9, 'UTC'))",
				literal("DateTime64(9, 'UTC')", OffsetDateTime.parse("1970-01-01T09:00:01.123456789+09:00")));
	}

	@Test
	void binaryStringsUseBytesOnRead() throws Exception {
		byte[] bytes = { 0, -1, 32 };
		ResultSet rs = (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { ResultSet.class }, (p, m, a) -> {
					assertEquals("getString", m.getName());
					return "00ff20";
				});
		Column column = column("FixedString(3)");
		assertArrayEquals(bytes, (byte[]) DialectHolder.defaultDialect.getDbDataType(column).getJdbcTypeHandler()
				.getObject(rs, 1, column));
	}

	@Test
	void malformedTypesAndUnrepresentableStatesFail() {
		for (String type : List.of("Array(String", "Int8; DROP TABLE x", "Enum8('broken = 1)", "Int8 /*comment*/"))
			assertThrows(IllegalArgumentException.class, () -> ClickHouseTypes.validate(type), type);
		assertThrows(IllegalArgumentException.class, () -> literal("AggregateFunction(sum, UInt64)", new byte[] { 1 }));
		assertThrows(IllegalArgumentException.class, () -> literal("Dynamic", "unknown tag"));
	}

	private String literal(String type, Object value) {
		return DialectHolder.defaultDialect.getSqlValueDefinition(column(type), value);
	}

	private Column column(String type) {
		Column column = new Column("c");
		DialectHolder.defaultDialect.setDbType(type, null, null, column);
		return column;
	}
}
