/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.schemas.migration.MigrationModelUnitTest.Fixture;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorResolver;
import com.sqlapp.data.db.dialect.clickhouse.model.ClickHouseMigrationModelExecutor;

class ClickHouseModelTest {
	private final ClickHouseMigrationModelExecutor executor = assertInstanceOf(ClickHouseMigrationModelExecutor.class,
			MigrationModelExecutorResolver.resolve(DialectHolder.defaultDialect));

	@Test
	void declaredCharacterTypesDecodeBytesWithoutChangingBinaryColumns() {
		var text = new com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseScalarConverter(
				com.sqlapp.data.db.datatype.DataType.VARCHAR);
		byte[] bytes = "日本語\u0000".getBytes(java.nio.charset.StandardCharsets.UTF_8);
		assertEquals("日本語\u0000", text.convertObject(bytes));
		assertThrows(IllegalArgumentException.class, () -> text.convertObject(new byte[] { (byte) 255 }));
		assertArrayEquals(bytes,
				(byte[]) DialectHolder.defaultDialect
						.getColumnValueConverter(new com.sqlapp.data.schemas.Column("binary")
								.setDataType(com.sqlapp.data.db.datatype.DataType.VARBINARY))
						.convertObject(bytes));
	}

	@Test
	void resolvesThroughSpiAndDeclaresPerModelPublication() {
		assertFalse(executor.supportsTransactions());
		assertFalse(DialectHolder.defaultDialect.supportsJdbcTableMetadata());
		assertEquals("`select`", executor.identifier("select"));
	}

	@Test
	void fixturesEscapeStringsAndKeepDecimalAndIntegerPrecision() {
		String sql = executor.fixtureRelation(new Fixture(List.of("s", "n", "d"), List
				.of(List.of("a'\\b", new BigInteger("18446744073709551615"), new BigDecimal("1234567890.123456789"))),
				null));
		assertTrue(sql.contains("'a\\'\\\\b'"), sql);
		assertTrue(sql.contains("CAST('18446744073709551615' AS Int256)"), sql);
		assertTrue(sql.contains("toDecimal256('1234567890.123456789',9)"), sql);
		assertFalse(sql.contains("VALUES"));
		assertTrue(executor.fixtureRelation(new Fixture(List.of("s"), List.of(), null)).contains("WHERE 1=0"));
	}

	@Test
	void unrepresentableFixturesFailInsteadOfOverflowing() {
		assertThrows(IllegalArgumentException.class, () -> executor
				.fixtureRelation(new Fixture(List.of("n"), List.of(List.of(BigInteger.ONE.shiftLeft(256))), null)));
		assertThrows(IllegalArgumentException.class, () -> executor
				.fixtureRelation(new Fixture(List.of("n"), List.of(List.of(new BigDecimal("1E-77"))), null)));
	}

	@Test
	void typedParametersDoNotRewriteQuotedIdentifiersStringsOrComments() {
		String sql = "SELECT '?' AS text, ? AS a, `?` AS b /* ? */, ? AS c -- ?\n# ?\n";
		String bound = com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlSplitter.bindExpressions(sql,
				List.of("toDecimal256(?,3)", "?"));
		assertEquals(sql.replace("? AS a", "toDecimal256(?,3) AS a"), bound);
		assertThrows(IllegalArgumentException.class,
				() -> com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlSplitter.bindExpressions("SELECT ?",
						List.of()));
	}
}
