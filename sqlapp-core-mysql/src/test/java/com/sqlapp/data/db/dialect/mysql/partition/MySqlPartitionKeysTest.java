/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.mysql.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.mysql.partition.MySqlPartitionKeys.Function;
import com.sqlapp.data.db.dialect.mysql.partition.MySqlPartitionKeys.Key;
import com.sqlapp.data.db.partition.PartitionInterval;
import com.sqlapp.data.db.partition.PartitionKey;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.PartitioningType;
import com.sqlapp.data.schemas.Table;

/**
 * Keys and bound conversions; the expected values are those MySQL 8.4 returns,
 * such as {@code SELECT TO_DAYS('2007-10-07')}.
 */
class MySqlPartitionKeysTest {

	static Table table(PartitioningType type, String type1, String element) {
		Table table = new Table("orders");
		table.setSchemaName("shop");
		table.getColumns().add(new Column("created").setDataTypeName(type1));
		table.toPartitioning();
		table.getPartitioning().setPartitioningType(type);
		if (type == PartitioningType.RangeColumns) {
			table.getPartitioning().getPartitioningColumns().add(element);
		} else {
			table.getPartitioning().getPartitioningColumns().addExpression(element);
		}
		return table;
	}

	private static Key key(String type, String expression) {
		return MySqlPartitionKeys.recognize(table(PartitioningType.Range, type, expression));
	}

	@Test
	void rangeColumnsOnDateAndDatetime() {
		Key date = MySqlPartitionKeys.recognize(table(PartitioningType.RangeColumns, "date", "created"));
		assertEquals(Function.COLUMN, date.function());
		assertEquals("'2024-02-01'", date.toSql(LocalDate.of(2024, 2, 1)));
		assertEquals("2024-02-01", date.toLiteral("'2024-02-01'"));
		assertEquals(PartitionKey.Kind.COLUMN, date.toPartitionKey().kind());
		Key dateTime = MySqlPartitionKeys.recognize(table(PartitioningType.RangeColumns, "datetime(6)", "created"));
		assertEquals(LocalDateTime.class, dateTime.valueClass());
		assertEquals("'2024-02-01 00:00:00'", dateTime.toSql(LocalDateTime.of(2024, 2, 1, 0, 0)));
		assertEquals("2024-02-01 00:00:00", dateTime.toLiteral("'2024-02-01'"));
		assertEquals("2024-02-01 06:00:00", dateTime.toLiteral("'2024-02-01 06:00:00'"));
	}

	@Test
	void toDays() {
		Key key = key("date", "to_days(`created`)");
		assertEquals(Function.TO_DAYS, key.function());
		assertEquals("733321", key.toSql(LocalDate.of(2007, 10, 7)));
		assertEquals("2007-10-07", key.toLiteral("733321"));
		assertThrows(IllegalArgumentException.class, () -> key.toSql(LocalDateTime.of(2007, 10, 7, 6, 0)));
		PartitionKey partitionKey = key.toPartitionKey();
		assertTrue(partitionKey.accepts(PartitionInterval.DAY));
		assertTrue(partitionKey.accepts(PartitionInterval.MONTH));
		assertTrue(!partitionKey.accepts(PartitionInterval.HOUR));
	}

	@Test
	void toSeconds() {
		Key key = key("datetime", "to_seconds(`created`)");
		assertEquals(LocalDateTime.class, key.valueClass());
		assertEquals("63426721412", key.toSql(LocalDateTime.of(2009, 11, 29, 13, 43, 32)));
		assertEquals("2009-11-29 13:43:32", key.toLiteral("63426721412"));
		assertTrue(key.toPartitionKey().accepts(PartitionInterval.HOUR));
	}

	@Test
	void unixTimestampTakesInstants() {
		Key key = key("timestamp", "unix_timestamp(`created`)");
		assertEquals(OffsetDateTime.class, key.valueClass());
		assertEquals("1704067200", key.toSql(OffsetDateTime.of(2024, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC)));
		assertEquals("1704067200",
				key.toSql(OffsetDateTime.of(2024, 1, 1, 9, 0, 0, 0, ZoneOffset.ofHours(9))));
		assertEquals("2024-01-01 00:00:00+00", key.toLiteral("1704067200"));
		assertThrows(IllegalArgumentException.class, () -> key.toSql(LocalDate.of(2024, 1, 1)));
		// a DATETIME column depends on no time zone: UNIX_TIMESTAMP on it is not kept
		assertThrows(PartitionKey.UnsupportedKeyException.class, () -> key("datetime", "unix_timestamp(created)"));
	}

	@Test
	void yearAndYearMonth() {
		Key year = key("date", "year(`created`)");
		assertEquals("2024", year.toSql(LocalDate.of(2024, 1, 1)));
		assertEquals("2024-01-01", year.toLiteral("2024"));
		assertThrows(IllegalArgumentException.class, () -> year.toSql(LocalDate.of(2024, 4, 1)));
		assertTrue(year.toPartitionKey().accepts(PartitionInterval.YEAR));
		assertTrue(!year.toPartitionKey().accepts(PartitionInterval.MONTH));
		Key month = key("datetime", "extract(year_month from `created`)");
		assertEquals(Function.YEAR_MONTH, month.function());
		assertEquals("202402", month.toSql(LocalDate.of(2024, 2, 1)));
		assertEquals("2024-02-01", month.toLiteral("202402"));
		assertThrows(IllegalArgumentException.class, () -> month.toSql(LocalDate.of(2024, 2, 2)));
	}

	@Test
	void unsupportedKeys() {
		assertThrows(PartitionKey.UnsupportedKeyException.class,
				() -> MySqlPartitionKeys.recognize(table(PartitioningType.RangeColumns, "int", "created")));
		assertThrows(PartitionKey.UnsupportedKeyException.class, () -> key("date", "month(`created`)"));
		assertThrows(PartitionKey.UnsupportedKeyException.class, () -> key("date", "to_days(`missing`)"));
		assertThrows(PartitionKey.UnsupportedKeyException.class, () -> key("varchar(10)", "to_days(`created`)"));
		assertThrows(PartitionKey.UnsupportedKeyException.class,
				() -> MySqlPartitionKeys.recognize(table(PartitioningType.Hash, "date", "created")));
		Table sub = table(PartitioningType.Range, "date", "to_days(`created`)");
		sub.getPartitioning().setSubPartitioningType(PartitioningType.Hash);
		assertThrows(PartitionKey.UnsupportedKeyException.class, () -> MySqlPartitionKeys.recognize(sub));
	}

	@Test
	void anUnreadableBoundSaysWhich() {
		Key key = key("date", "to_days(`created`)");
		IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> key.toLiteral("abc"));
		assertTrue(e.getMessage().contains("abc"), e.getMessage());
	}
}
