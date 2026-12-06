package com.sqlapp.data.db.dialect.postgres.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.partition.PartitionBound;
import com.sqlapp.data.db.partition.PartitionBoundValue;
import com.sqlapp.data.db.partition.StrictPartitionValueParser;

class PostgresPartitionBoundParserTest {

	@Test
	void readsRange() {
		PartitionBound bound = PostgresPartitionBoundParser
				.parse("FOR VALUES FROM ('2024-01-01') TO ('2024-02-01')");
		assertEquals(PartitionBound.Type.RANGE, bound.type());
		assertEquals("2024-01-01", bound.lower().get(0).literal());
		assertEquals("2024-02-01", bound.upper().get(0).literal());
		assertEquals("FOR VALUES FROM ('2024-01-01') TO ('2024-02-01')", bound.expression());
	}

	@Test
	void readsTimestampWithTimeZone() {
		PartitionBound bound = PostgresPartitionBoundParser
				.parse("FOR VALUES FROM ('2024-01-01 00:00:00+09') TO ('2024-02-01 00:00:00+09')")
				.toTyped(List.of(OffsetDateTime.class), StrictPartitionValueParser.getInstance());
		assertEquals(OffsetDateTime.of(2024, 1, 1, 0, 0, 0, 0, ZoneOffset.ofHours(9)), bound.lower().get(0).value());
	}

	@Test
	void readsMultiColumnRangeWithMinAndMaxValue() {
		PartitionBound bound = PostgresPartitionBoundParser
				.parse("FOR VALUES FROM (1, MINVALUE) TO (1, MAXVALUE)");
		assertEquals(List.of(PartitionBoundValue.of("1"), PartitionBoundValue.minValue()), bound.lower());
		assertEquals(List.of(PartitionBoundValue.of("1"), PartitionBoundValue.maxValue()), bound.upper());
	}

	@Test
	void readsNegativeNumber() {
		PartitionBound bound = PostgresPartitionBoundParser.parse("FOR VALUES FROM ('-10') TO (0)");
		assertEquals("-10", bound.lower().get(0).literal());
		assertEquals("0", bound.upper().get(0).literal());
	}

	@Test
	void readsList() {
		PartitionBound bound = PostgresPartitionBoundParser.parse("FOR VALUES IN ('JP', 'it''s', NULL)");
		assertEquals(PartitionBound.Type.LIST, bound.type());
		assertEquals(List.of(List.of(PartitionBoundValue.of("JP")), List.of(PartitionBoundValue.of("it's")),
				List.of(PartitionBoundValue.nullValue())), bound.listValues());
	}

	@Test
	void readsEscapeString() {
		PartitionBound bound = PostgresPartitionBoundParser.parse("FOR VALUES IN (E'a\\\\b')");
		assertEquals("a\\b", bound.listValues().get(0).get(0).literal());
	}

	@Test
	void readsHash() {
		PartitionBound bound = PostgresPartitionBoundParser.parse("FOR VALUES WITH (modulus 4, remainder 1)");
		assertEquals(PartitionBound.Type.HASH, bound.type());
		assertEquals(4, bound.modulus());
		assertEquals(1, bound.remainder());
	}

	@Test
	void readsDefault() {
		assertEquals(PartitionBound.Type.DEFAULT, PostgresPartitionBoundParser.parse("DEFAULT").type());
	}

	@Test
	void keepsUnknownBound() {
		PartitionBound bound = PostgresPartitionBoundParser.parse(" FOR VALUES FROM ('a'::text) TO ('b') ");
		assertEquals(PartitionBound.Type.UNKNOWN, bound.type());
		assertEquals("FOR VALUES FROM ('a'::text) TO ('b')", bound.expression());
		assertNull(PostgresPartitionBoundParser.parse(null));
	}
}
