package com.sqlapp.data.db.partition;

import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZonedDateTime;
import java.util.Objects;

/**
 * One value of a partition bound.
 * <p>
 * A value read from a database keeps its original literal. The typed value is
 * set by
 * {@link PartitionBound#toTyped(java.util.List, com.sqlapp.data.converter.Converters)}
 * and is needed to compare bounds.
 * </p>
 *
 * @param kind    value kind
 * @param literal original literal, without quotes, for {@link Kind#VALUE}
 * @param value   typed value, or {@code null} when not converted yet
 */
public record PartitionBoundValue(Kind kind, String literal, Object value) implements Comparable<PartitionBoundValue> {

	/** Value kind. */
	public enum Kind {
		/** Lower than every value (PostgreSQL MINVALUE). */
		MINVALUE,
		/** An ordinary value. */
		VALUE,
		/** Higher than every value (PostgreSQL MAXVALUE, Oracle/MySQL MAXVALUE). */
		MAXVALUE,
		/** SQL NULL, only in LIST bounds. */
		NULL
	}

	private static final PartitionBoundValue MIN = new PartitionBoundValue(Kind.MINVALUE, null, null);
	private static final PartitionBoundValue MAX = new PartitionBoundValue(Kind.MAXVALUE, null, null);
	private static final PartitionBoundValue NULL_VALUE = new PartitionBoundValue(Kind.NULL, null, null);

	public PartitionBoundValue {
		Objects.requireNonNull(kind, "kind");
		if (kind == Kind.VALUE) {
			Objects.requireNonNull(literal, "literal");
		}
	}

	public static PartitionBoundValue minValue() {
		return MIN;
	}

	public static PartitionBoundValue maxValue() {
		return MAX;
	}

	public static PartitionBoundValue nullValue() {
		return NULL_VALUE;
	}

	/**
	 * @param literal original literal, without quotes
	 * @return an untyped value
	 */
	public static PartitionBoundValue of(String literal) {
		return new PartitionBoundValue(Kind.VALUE, literal, null);
	}

	/**
	 * @param literal original literal, without quotes
	 * @param value   typed value
	 * @return a typed value
	 */
	public static PartitionBoundValue of(String literal, Object value) {
		return new PartitionBoundValue(Kind.VALUE, literal, value);
	}

	/**
	 * @return {@code true} when this value can be compared
	 */
	public boolean isTyped() {
		return kind != Kind.VALUE || value != null;
	}

	/**
	 * Compares on the value order: MINVALUE, values, MAXVALUE. Date-times with an
	 * offset are compared on the time line, so {@code 2024-01-01T00:00+09:00}
	 * equals {@code 2023-12-31T15:00Z}.
	 *
	 * @throws IllegalStateException when a value is not typed or the values cannot
	 *                               be compared
	 */
	@Override
	public int compareTo(PartitionBoundValue other) {
		int order = Integer.compare(rank(), other.rank());
		if (order != 0 || kind != Kind.VALUE) {
			return order;
		}
		if (!isTyped() || !other.isTyped()) {
			throw new IllegalStateException("Partition bound value is not typed: " + literal + ", " + other.literal);
		}
		return compareValues(value, other.value);
	}

	private int rank() {
		return switch (kind) {
		case MINVALUE -> 0;
		case VALUE -> 1;
		case MAXVALUE -> 2;
		case NULL -> throw new IllegalStateException("NULL is not ordered in a partition bound");
		};
	}

	@SuppressWarnings({ "unchecked", "rawtypes" })
	private static int compareValues(Object left, Object right) {
		if (left instanceof OffsetDateTime l && right instanceof OffsetDateTime r) {
			return l.toInstant().compareTo(r.toInstant());
		}
		if (left instanceof ZonedDateTime l && right instanceof ZonedDateTime r) {
			return l.toInstant().compareTo(r.toInstant());
		}
		if (left instanceof OffsetTime l && right instanceof OffsetTime r) {
			return l.isBefore(r) ? -1 : (l.isAfter(r) ? 1 : 0);
		}
		if (left instanceof Comparable l && left.getClass().equals(right.getClass())) {
			return l.compareTo(right);
		}
		throw new IllegalStateException("Partition bound values cannot be compared: " + left + "("
				+ left.getClass().getName() + "), " + right + "(" + right.getClass().getName() + ")");
	}

	@Override
	public String toString() {
		return switch (kind) {
		case VALUE -> value != null ? String.valueOf(value) : literal;
		default -> kind.name();
		};
	}
}
