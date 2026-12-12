package com.sqlapp.data.db.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;

class PartitionBoundTest {

	private final PartitionValueParser converters = StrictPartitionValueParser.getInstance();

	private static PartitionBound range(String lower, String upper) {
		return PartitionBound.range(List.of(PartitionBoundValue.of(lower)), List.of(PartitionBoundValue.of(upper)),
				null);
	}

	@Test
	void comparesOffsetDateTimesOnTheTimeLine() {
		PartitionBound tokyo = range("2024-01-01 00:00:00+09", "2024-02-01 00:00:00+09")
				.toTyped(List.of(OffsetDateTime.class), converters);
		PartitionBound utc = range("2023-12-31 15:00:00+00", "2024-01-31 15:00:00+00")
				.toTyped(List.of(OffsetDateTime.class), converters);
		assertEquals(0, PartitionBound.compareRow(tokyo.lower(), utc.lower()));
		assertEquals(0, PartitionBound.compareRow(tokyo.upper(), utc.upper()));
		assertEquals("2024-01-01 00:00:00+09", tokyo.lower().get(0).literal());
	}

	@Test
	void findsOverlapAndContinuation() {
		List<Class<?>> keys = List.of(LocalDate.class);
		PartitionBound january = range("2024-01-01", "2024-02-01").toTyped(keys, converters);
		PartitionBound february = range("2024-02-01", "2024-03-01").toTyped(keys, converters);
		PartitionBound middle = range("2024-01-15", "2024-02-15").toTyped(keys, converters);
		assertFalse(january.overlaps(february));
		assertTrue(january.isFollowedBy(february));
		assertTrue(january.overlaps(middle));
		assertTrue(middle.overlaps(february));
	}

	@Test
	void ordersMinAndMaxValue() {
		List<Class<?>> keys = List.of(LocalDate.class);
		PartitionBound first = PartitionBound
				.range(List.of(PartitionBoundValue.minValue()), List.of(PartitionBoundValue.of("2024-01-01")), null)
				.toTyped(keys, converters);
		PartitionBound last = PartitionBound
				.range(List.of(PartitionBoundValue.of("2024-01-01")), List.of(PartitionBoundValue.maxValue()), null)
				.toTyped(keys, converters);
		assertTrue(first.isFollowedBy(last));
		assertFalse(first.overlaps(last));
	}

	@Test
	void comparesRowsColumnByColumn() {
		List<Class<?>> keys = List.of(Integer.class, LocalDate.class);
		PartitionBound bound = PartitionBound
				.range(List.of(PartitionBoundValue.of("1"), PartitionBoundValue.minValue()),
						List.of(PartitionBoundValue.of("1"), PartitionBoundValue.of("2024-01-01")), null)
				.toTyped(keys, converters);
		assertTrue(PartitionBound.compareRow(bound.lower(), bound.upper()) < 0);
	}

	@Test
	void doesNotCompareUntypedValues() {
		PartitionBound a = range("2024-01-01", "2024-02-01");
		PartitionBound b = range("2024-02-01", "2024-03-01");
		assertThrows(IllegalStateException.class, () -> a.overlaps(b));
	}

	@Test
	void keepsValuesOfUnknownKeyClassUntyped() {
		PartitionBound bound = range("abs(1)", "abs(2)").toTyped(java.util.Arrays.asList((Class<?>) null), converters);
		assertNull(bound.lower().get(0).value());
	}

	@Test
	void rejectsWrongNumberOfKeys() {
		PartitionBound bound = range("2024-01-01", "2024-02-01");
		assertThrows(IllegalArgumentException.class,
				() -> bound.toTyped(List.of(LocalDate.class, LocalDate.class), converters));
	}

	@Test
	void rejectsUnconvertibleValue() {
		PartitionBound bound = range("not a date", "2024-02-01");
		assertThrows(IllegalArgumentException.class, () -> bound.toTyped(List.of(LocalDate.class), converters));
	}

	@Test
	void mapsKeyTypesToJavaTime() {
		assertEquals(LocalDate.class, PartitionKeyTypes.valueClassOf(DataType.DATE));
		assertEquals(LocalDateTime.class, PartitionKeyTypes.valueClassOf(DataType.TIMESTAMP));
		assertEquals(OffsetDateTime.class, PartitionKeyTypes.valueClassOf(DataType.TIMESTAMP_WITH_TIMEZONE));
		assertEquals(LocalTime.class, PartitionKeyTypes.valueClassOf(DataType.TIME));
		assertEquals(Integer.class, PartitionKeyTypes.valueClassOf(DataType.INT));
		assertEquals(BigDecimal.class, PartitionKeyTypes.valueClassOf(DataType.NUMERIC));
		assertNull(PartitionKeyTypes.valueClassOf(null));
	}
}
