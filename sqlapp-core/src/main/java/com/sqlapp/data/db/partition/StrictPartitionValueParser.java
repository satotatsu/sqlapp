package com.sqlapp.data.db.partition;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoField;

/**
 * Reads bound literals strictly. Unlike the general converters it reads only
 * the whole text, and it does not adjust invalid dates such as
 * {@code 2024-02-30}.
 * <ul>
 * <li>{@link LocalDate}: {@code 2024-01-01}</li>
 * <li>{@link LocalDateTime}: {@code 2024-01-01 00:00:00}, with an optional
 * fraction of 1 to 9 digits; {@code T} is accepted in place of the space</li>
 * <li>{@link OffsetDateTime}: the same, followed by an offset such as
 * {@code +09}, {@code +05:30} or {@code -03:00:00}</li>
 * <li>{@link Integer}, {@link Long}, {@link BigDecimal}: plain numbers</li>
 * </ul>
 * Other texts, such as {@code infinity} or era suffixes ({@code BC}), are
 * rejected.
 */
public final class StrictPartitionValueParser implements PartitionValueParser {

	private static final StrictPartitionValueParser INSTANCE = new StrictPartitionValueParser();

	private static final DateTimeFormatter DATE = new DateTimeFormatterBuilder().appendPattern("uuuu-MM-dd")
			.toFormatter().withResolverStyle(ResolverStyle.STRICT);

	private static final DateTimeFormatter DATE_TIME = dateTime(false);

	private static final DateTimeFormatter OFFSET_DATE_TIME = dateTime(true);

	private StrictPartitionValueParser() {
	}

	public static StrictPartitionValueParser getInstance() {
		return INSTANCE;
	}

	private static DateTimeFormatter dateTime(boolean offset) {
		DateTimeFormatterBuilder builder = new DateTimeFormatterBuilder().appendPattern("uuuu-MM-dd")
				.optionalStart().appendLiteral(' ').optionalEnd().optionalStart().appendLiteral('T').optionalEnd()
				.appendPattern("HH:mm:ss").optionalStart().appendFraction(ChronoField.NANO_OF_SECOND, 1, 9, true)
				.optionalEnd();
		if (offset) {
			builder.appendOffset("+HH:mm:ss", "+00");
		}
		return builder.toFormatter().withResolverStyle(ResolverStyle.STRICT);
	}

	@Override
	public Object parse(String literal, Class<?> type) {
		if (literal == null) {
			throw new IllegalArgumentException("Partition bound value is null");
		}
		try {
			if (type == LocalDate.class) {
				return LocalDate.parse(literal, DATE);
			}
			if (type == LocalDateTime.class) {
				requireOneSeparator(literal);
				return LocalDateTime.parse(literal, DATE_TIME);
			}
			if (type == OffsetDateTime.class) {
				requireOneSeparator(literal);
				return OffsetDateTime.parse(literal, OFFSET_DATE_TIME);
			}
			if (type == Integer.class) {
				return Integer.valueOf(literal);
			}
			if (type == Long.class) {
				return Long.valueOf(literal);
			}
			if (type == BigDecimal.class) {
				return new BigDecimal(literal);
			}
		} catch (DateTimeException | NumberFormatException e) {
			throw new IllegalArgumentException(
					"Partition bound value is not a " + type.getSimpleName() + ": " + literal, e);
		}
		throw new IllegalArgumentException("Unsupported partition key type: " + type.getName());
	}

	/** The optional sections accept no separator or both; require exactly one. */
	private static void requireOneSeparator(String literal) {
		if (literal.length() < 11 || (literal.charAt(10) != ' ' && literal.charAt(10) != 'T')
				|| (literal.length() > 11 && (literal.charAt(11) == ' ' || literal.charAt(11) == 'T'))) {
			throw new IllegalArgumentException("Partition bound value is not a date-time: " + literal);
		}
	}
}
