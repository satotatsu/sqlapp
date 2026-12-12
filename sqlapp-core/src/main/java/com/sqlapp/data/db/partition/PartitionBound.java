package com.sqlapp.data.db.partition;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * A partition bound, independent of the database.
 * <p>
 * RANGE bounds include the lower bound and exclude the upper bound, as in
 * PostgreSQL {@code FROM ... TO ...} and Oracle/MySQL {@code VALUES LESS THAN}.
 * Each bound has one value per partition key column. The original expression
 * read from the database is kept in {@link #expression()}.
 * </p>
 *
 * @param type       bound type
 * @param lower      lower bound of a RANGE bound
 * @param upper      upper bound of a RANGE bound
 * @param listValues values of a LIST bound, one list per row
 * @param modulus    modulus of a HASH bound
 * @param remainder  remainder of a HASH bound
 * @param expression original bound expression, or {@code null}
 */
public record PartitionBound(Type type, List<PartitionBoundValue> lower, List<PartitionBoundValue> upper,
		List<List<PartitionBoundValue>> listValues, Integer modulus, Integer remainder, String expression) {

	/** Bound type. */
	public enum Type {
		RANGE, LIST, HASH, DEFAULT,
		/**
		 * A bound that could not be read. Only {@link PartitionBound#expression()} is
		 * set.
		 */
		UNKNOWN
	}

	public PartitionBound {
		Objects.requireNonNull(type, "type");
		lower = lower == null ? List.of() : List.copyOf(lower);
		upper = upper == null ? List.of() : List.copyOf(upper);
		listValues = listValues == null ? List.of() : listValues.stream().map(List::copyOf).toList();
		if (type == Type.RANGE) {
			if (lower.isEmpty() || lower.size() != upper.size()) {
				throw new IllegalArgumentException(
						"RANGE bound needs lower and upper values of the same size: " + expression);
			}
		}
	}

	public static PartitionBound range(List<PartitionBoundValue> lower, List<PartitionBoundValue> upper,
			String expression) {
		return new PartitionBound(Type.RANGE, lower, upper, null, null, null, expression);
	}

	public static PartitionBound list(List<List<PartitionBoundValue>> values, String expression) {
		return new PartitionBound(Type.LIST, null, null, values, null, null, expression);
	}

	public static PartitionBound hash(int modulus, int remainder, String expression) {
		return new PartitionBound(Type.HASH, null, null, null, modulus, remainder, expression);
	}

	public static PartitionBound defaultBound(String expression) {
		return new PartitionBound(Type.DEFAULT, null, null, null, null, null, expression);
	}

	public static PartitionBound unknown(String expression) {
		return new PartitionBound(Type.UNKNOWN, null, null, null, null, null, expression);
	}

	/**
	 * Converts the literals to typed values.
	 *
	 * @param keyClasses value class of each partition key column. A {@code null}
	 *                   element leaves the values of that column untyped, for
	 *                   example for an expression key.
	 * @param parser     reads the literals, such as
	 *                   {@link StrictPartitionValueParser#getInstance()}
	 * @return a bound with typed values
	 * @throws IllegalArgumentException when the number of values differs from the
	 *                                  number of key columns, or a literal cannot
	 *                                  be converted
	 */
	public PartitionBound toTyped(List<Class<?>> keyClasses, PartitionValueParser parser) {
		return switch (type) {
		case RANGE -> new PartitionBound(type, toTyped(lower, keyClasses, parser), toTyped(upper, keyClasses, parser),
				null, null, null, expression);
		case LIST -> {
			List<List<PartitionBoundValue>> rows = new ArrayList<>(listValues.size());
			for (List<PartitionBoundValue> row : listValues) {
				rows.add(toTyped(row, keyClasses, parser));
			}
			yield new PartitionBound(type, null, null, rows, null, null, expression);
		}
		default -> this;
		};
	}

	private List<PartitionBoundValue> toTyped(List<PartitionBoundValue> values, List<Class<?>> keyClasses,
			PartitionValueParser parser) {
		if (values.size() != keyClasses.size()) {
			throw new IllegalArgumentException("Partition bound has " + values.size() + " values for "
					+ keyClasses.size() + " key columns: " + expression);
		}
		List<PartitionBoundValue> result = new ArrayList<>(values.size());
		for (int i = 0; i < values.size(); i++) {
			PartitionBoundValue value = values.get(i);
			Class<?> keyClass = keyClasses.get(i);
			if (value.kind() != PartitionBoundValue.Kind.VALUE || keyClass == null) {
				result.add(value);
				continue;
			}
			Object typed = parser.parse(value.literal(), keyClass);
			if (typed == null) {
				throw new IllegalArgumentException(
						"Partition bound value cannot be read as " + keyClass.getName() + ": " + value.literal());
			}
			result.add(PartitionBoundValue.of(value.literal(), typed));
		}
		return result;
	}

	/**
	 * Compares two bound rows (one value per key column) in row order.
	 */
	public static int compareRow(List<PartitionBoundValue> left, List<PartitionBoundValue> right) {
		if (left.size() != right.size()) {
			throw new IllegalArgumentException("Bound rows differ in size: " + left + ", " + right);
		}
		for (int i = 0; i < left.size(); i++) {
			int order = left.get(i).compareTo(right.get(i));
			if (order != 0) {
				return order;
			}
		}
		return 0;
	}

	/**
	 * @return {@code true} when both RANGE bounds share a value
	 */
	public boolean overlaps(PartitionBound other) {
		requireRange(this);
		requireRange(other);
		return compareRow(lower, other.upper) < 0 && compareRow(other.lower, upper) < 0;
	}

	/**
	 * @return {@code true} when this RANGE bound ends where the other begins
	 */
	public boolean isFollowedBy(PartitionBound other) {
		requireRange(this);
		requireRange(other);
		return compareRow(upper, other.lower) == 0;
	}

	private static void requireRange(PartitionBound bound) {
		if (bound.type != Type.RANGE) {
			throw new IllegalStateException("Not a RANGE bound: " + bound);
		}
	}
}
