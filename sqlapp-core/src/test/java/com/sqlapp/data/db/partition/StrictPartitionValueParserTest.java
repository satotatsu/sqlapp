package com.sqlapp.data.db.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class StrictPartitionValueParserTest {

	private final StrictPartitionValueParser parser = StrictPartitionValueParser.getInstance();

	@Test
	void readsDates() {
		assertEquals(LocalDate.of(2024, 2, 29), parser.parse("2024-02-29", LocalDate.class));
	}

	@Test
	void readsDateTimes() {
		assertEquals(LocalDateTime.of(2024, 1, 1, 0, 0), parser.parse("2024-01-01 00:00:00", LocalDateTime.class));
		assertEquals(LocalDateTime.of(2024, 1, 1, 0, 0), parser.parse("2024-01-01T00:00:00", LocalDateTime.class));
		assertEquals(LocalDateTime.of(2024, 1, 1, 0, 0, 0, 123456000),
				parser.parse("2024-01-01 00:00:00.123456", LocalDateTime.class));
	}

	@Test
	void readsOffsetDateTimes() {
		assertEquals(OffsetDateTime.of(2024, 1, 1, 0, 0, 0, 0, ZoneOffset.ofHours(9)),
				parser.parse("2024-01-01 00:00:00+09", OffsetDateTime.class));
		assertEquals(OffsetDateTime.of(2024, 1, 1, 0, 0, 0, 0, ZoneOffset.ofHoursMinutes(5, 30)),
				parser.parse("2024-01-01 00:00:00+05:30", OffsetDateTime.class));
		assertEquals(OffsetDateTime.of(2024, 1, 1, 0, 0, 0, 500000000, ZoneOffset.ofHoursMinutesSeconds(-3, 0, -15)),
				parser.parse("2024-01-01 00:00:00.5-03:00:15", OffsetDateTime.class));
		assertEquals(OffsetDateTime.of(2024, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC),
				parser.parse("2024-01-01 00:00:00+00", OffsetDateTime.class));
	}

	@Test
	void readsNumbers() {
		assertEquals(10, parser.parse("10", Integer.class));
		assertEquals(-10L, parser.parse("-10", Long.class));
		assertEquals(new BigDecimal("1.50"), parser.parse("1.50", BigDecimal.class));
	}

	@ParameterizedTest
	@ValueSource(strings = { "2024-02-30", "2023-02-29", "2024-13-01", "2024-1-01", "2024-01-01 xyz",
			"2024-01-01 00:00:00", "infinity", "2024-01-01 BC", " 2024-01-01", "" })
	void rejectsInvalidDates(String text) {
		assertThrows(IllegalArgumentException.class, () -> parser.parse(text, LocalDate.class));
	}

	@ParameterizedTest
	@ValueSource(strings = { "2024-01-01", "2024-01-01 24:00:00", "2024-01-01 00:00:60", "2024-01-01 00:00",
			"2024-01-0100:00:00", "2024-01-01 T00:00:00", "2024-01-01 00:00:00+09", "2024-01-01 00:00:00 xyz",
			"2024-01-01 00:00:00.1234567891", "2024-01-01 00:00:00 BC", "-infinity" })
	void rejectsInvalidDateTimes(String text) {
		assertThrows(IllegalArgumentException.class, () -> parser.parse(text, LocalDateTime.class));
	}

	@ParameterizedTest
	@ValueSource(strings = { "2024-01-01 00:00:00", "2024-01-01 00:00:00+9", "2024-01-01 00:00:00+09 xyz",
			"2024-01-01 00:00:00 +09", "2024-02-30 00:00:00+09", "2024-01-01 00:00:00+09:00 BC" })
	void rejectsInvalidOffsetDateTimes(String text) {
		assertThrows(IllegalArgumentException.class, () -> parser.parse(text, OffsetDateTime.class));
	}

	@Test
	void rejectsInvalidNumbersAndTypes() {
		assertThrows(IllegalArgumentException.class, () -> parser.parse("1.5", Integer.class));
		assertThrows(IllegalArgumentException.class, () -> parser.parse("10 ", Long.class));
		assertThrows(IllegalArgumentException.class, () -> parser.parse("abc", String.class));
		assertThrows(IllegalArgumentException.class, () -> parser.parse(null, LocalDate.class));
	}
}
