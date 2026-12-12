package com.sqlapp.data.converter;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

import org.junit.jupiter.api.Test;

/**
 * Text with an offset right after the seconds, as PostgreSQL writes
 * {@code timestamptz} and {@code timetz} ({@code 2024-01-01 00:00:00+09}). The
 * offset must be kept, not replaced by the JVM default time zone.
 */
class OffsetTextConverterTest {

	private final Converters converters = Converters.getDefault();

	@Test
	void offsetDateTimeKeepsOffset() {
		assertEquals(OffsetDateTime.of(2024, 1, 1, 0, 0, 0, 0, ZoneOffset.ofHours(9)),
				converters.convertObject("2024-01-01 00:00:00+09", OffsetDateTime.class));
		assertEquals(OffsetDateTime.of(2024, 1, 1, 0, 0, 0, 0, ZoneOffset.ofHoursMinutes(5, 30)),
				converters.convertObject("2024-01-01 00:00:00+05:30", OffsetDateTime.class));
		assertEquals(OffsetDateTime.of(2024, 1, 1, 0, 0, 0, 0, ZoneOffset.ofHoursMinutes(5, 30)),
				converters.convertObject("2024-01-01 00:00:00+0530", OffsetDateTime.class));
		assertEquals(OffsetDateTime.of(2024, 1, 1, 0, 0, 0, 123456000, ZoneOffset.ofHours(-8)),
				converters.convertObject("2024-01-01 00:00:00.123456-08", OffsetDateTime.class));
		assertEquals(OffsetDateTime.of(2024, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC),
				converters.convertObject("2024-01-01 00:00:00+00", OffsetDateTime.class));
	}

	@Test
	void zonedDateTimeKeepsOffset() {
		assertEquals(OffsetDateTime.of(2024, 1, 1, 0, 0, 0, 0, ZoneOffset.ofHours(9)),
				converters.convertObject("2024-01-01 00:00:00+09", ZonedDateTime.class).toOffsetDateTime());
		assertEquals(OffsetDateTime.of(2024, 1, 1, 0, 0, 0, 123456000, ZoneOffset.ofHours(-8)),
				converters.convertObject("2024-01-01 00:00:00.123456-08", ZonedDateTime.class).toOffsetDateTime());
	}

	@Test
	void instantUsesOffset() {
		assertEquals(Instant.parse("2023-12-31T15:00:00Z"),
				converters.convertObject("2024-01-01 00:00:00+09", Instant.class));
		assertEquals(Instant.parse("2024-01-01T08:00:00.123456Z"),
				converters.convertObject("2024-01-01 00:00:00.123456-08", Instant.class));
	}

	@Test
	void offsetTimeKeepsOffset() {
		assertEquals(OffsetTime.of(10, 0, 0, 0, ZoneOffset.ofHours(9)),
				converters.convertObject("10:00:00+09", OffsetTime.class));
		assertEquals(OffsetTime.of(10, 0, 0, 500000000, ZoneOffset.ofHoursMinutes(5, 30)),
				converters.convertObject("10:00:00.5+05:30", OffsetTime.class));
		assertEquals(OffsetTime.of(10, 0, 0, 0, ZoneOffset.ofHours(-8)),
				converters.convertObject("10:00:00-08", OffsetTime.class));
	}
}
