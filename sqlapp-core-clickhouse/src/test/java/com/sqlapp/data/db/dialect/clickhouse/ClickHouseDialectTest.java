/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.Proxy;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.clickhouse.resolver.ClickHouseDialectResolver;
import com.sqlapp.data.db.dialect.resolver.ProductNameDialectResolver;
import com.sqlapp.data.schemas.Column;

class ClickHouseDialectTest {
	private final ClickHouse dialect = (ClickHouse) DialectHolder.defaultDialect;

	@Test
	void resolvesThroughServiceLoaderAndVersionBoundary() {
		assertTrue(ServiceLoader.load(ProductNameDialectResolver.class).stream()
				.anyMatch(p -> p.type() == ClickHouseDialectResolver.class));
		var resolver = DialectResolver.getInstance();
		assertSame(dialect, resolver.getDialect("ClickHouse", 24, 8, 1));
		assertSame(dialect, resolver.getDialect("clickhouse", 25, 3, 1));
		assertSame(dialect, resolver.getDialect("ClickHouse", 26, 1, 1));
		assertThrows(UnsupportedOperationException.class, () -> resolver.getDialect("ClickHouse", 24, 7, 1));
		assertThrows(UnsupportedOperationException.class, () -> resolver.getDialect("ClickHouse", 23, 8, 1));
	}

	@Test
	void metadataUsesServerVersionAndPropagatesErrors() {
		var resolver = new ClickHouseDialectResolver();
		assertSame(dialect, resolver.resolveDatabaseMetaData(metadata("ClickHouse", "24.8.14.39")));
		assertSame(dialect, resolver.resolveDatabaseMetaData(metadata("ClickHouse", "v25.3.1.2703-lts")));
		assertNull(resolver.resolveDatabaseMetaData(metadata("Other", "1.0")));
		assertThrows(IllegalArgumentException.class,
				() -> resolver.resolveDatabaseMetaData(metadata("ClickHouse", "unknown")));
		DatabaseMetaData broken = (DatabaseMetaData) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { DatabaseMetaData.class }, (p, m, a) -> {
					throw new SQLException("metadata unavailable");
				});
		assertInstanceOf(SQLException.class,
				assertThrows(IllegalStateException.class, () -> resolver.resolveDatabaseMetaData(broken)).getCause());
	}

	@Test
	void capabilitiesDoNotPromiseRelationalGuarantees() {
		assertFalse(dialect.supportsCatalog());
		assertTrue(dialect.supportsSchema());
		assertFalse(dialect.supportsIdentity());
		assertFalse(dialect.supportsSequence());
		assertFalse(dialect.supportsMerge());
		assertFalse(dialect.isDdlRollbackable());
		assertFalse(dialect.isRepeatableReadSnapshotIsolation());
		assertTrue(dialect.supportsLimitOffset());
	}

	@ParameterizedTest
	@ValueSource(strings = { "Int8", "Int16", "Int32", "Int64", "Int128", "Int256", "UInt8", "UInt16", "UInt32",
			"UInt64", "UInt128", "UInt256", "Float32", "Float64", "Bool", "String", "FixedString(12)", "Date", "Date32",
			"DateTime", "DateTime('Asia/Tokyo')", "DateTime64(9, 'UTC')", "Decimal(76, 20)", "Decimal256(9)", "UUID",
			"IPv4", "IPv6", "Enum8('one' = 1, 'o,ther' = -1)", "Array(Nullable(UInt64))",
			"Tuple(a UInt64, b Array(String))", "Map(String, UInt64)", "Nested(a UInt64, b String)",
			"LowCardinality(Nullable(String))", "Nullable(Decimal(38, 9))", "AggregateFunction(sum, UInt64)",
			"SimpleAggregateFunction(sum, UInt64)", "JSON", "Variant(String, UInt64)", "Dynamic" })
	void preservesNativeTypeExpressions(String type) {
		Column column = new Column("value");
		assertTrue(dialect.setDbType(type, null, null, column));
		assertEquals(type, column.getDataTypeName());
		assertEquals(type, dialect.createSqlBuilder().definition(column, false).toString());
		assertNotNull(dialect.getDbDataType(column).getJdbcTypeHandler());
	}

	@Test
	void scalarMappings() {
		for (var pair : new Object[][] { { "String", DataType.VARBINARY }, { "UInt64", DataType.UBIGINT },
				{ "Int128", DataType.HUGEINT }, { "DateTime64(9, 'UTC')", DataType.TIMESTAMP_WITH_TIMEZONE },
				{ "Array(Int8)", DataType.OTHER } }) {
			Column column = new Column("c");
			dialect.setDbType((String) pair[0], null, null, column);
			assertEquals(pair[1], column.getDataType(), (String) pair[0]);
		}
	}

	@Test
	void quotesIdentifiersAndEscapesStrings() {
		String name = "a`b\\c";
		assertEquals(name, dialect.unQuote(dialect.quote(name)));
		assertEquals("`select`", dialect.quote("select"));
		assertEquals("'a\\'b\\\\c\\n'", dialect.toStringLiteral("a'b\\c\n"));
		assertNotEquals(dialect.quote("Case"), dialect.quote("case"));
	}

	private DatabaseMetaData metadata(String name, String version) {
		return (DatabaseMetaData) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { DatabaseMetaData.class }, (proxy, method, args) -> switch (method.getName()) {
				case "getDatabaseProductName" -> name;
				case "getDatabaseProductVersion" -> version;
				default -> throw new AssertionError(method.getName());
				});
	}
}
