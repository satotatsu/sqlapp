package com.sqlapp.data.db.partition;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;

import com.sqlapp.data.schemas.Table;

/**
 * The resolved partition key of a table partitioned by RANGE: one column, or
 * one expression that partition maintenance recognizes. See
 * {@code docs/development/partition-expression-keys.md}.
 *
 * @param kind          column or expression
 * @param columnName    the key column, or the column inside the expression
 * @param columnType    type of the column as the database names it, or
 *                      {@code null} when not read
 * @param valueClass    value class of the key: {@link LocalDate},
 *                      {@link LocalDateTime} or {@link OffsetDateTime}
 * @param function      signature of the recognized function, such as
 *                      {@code date_trunc(text,timestamp without time zone)},
 *                      or {@code null} for a column
 * @param unit          unit of the expression, or {@code null} for a column
 * @param timeZone      time zone of the expression, or {@code null}
 * @param operatorClass operator class of the key, or {@code null} when not read
 */
public record PartitionKey(Kind kind, String columnName, String columnType, Class<?> valueClass, String function,
		PartitionInterval unit, ZoneId timeZone, String operatorClass) {

	/** Kind of a key. */
	public enum Kind {
		/** One column. */
		COLUMN,
		/** One recognized expression on one column. */
		EXPRESSION,
		/**
		 * One expression on one column whose bound values the dialect converts to
		 * and from the values of the column, such as MySQL
		 * {@code TO_DAYS(created)}: any interval at or above its unit is planned
		 * as for a column.
		 */
		CONVERTED
	}

	public PartitionKey {
		Objects.requireNonNull(kind, "kind");
		Objects.requireNonNull(columnName, "columnName");
		Objects.requireNonNull(valueClass, "valueClass");
		if (kind == Kind.EXPRESSION || kind == Kind.CONVERTED) {
			Objects.requireNonNull(function, "function");
			Objects.requireNonNull(unit, "unit");
		}
	}

	/**
	 * @param columnName key column
	 * @param valueClass value class of the column
	 * @return a column key
	 */
	public static PartitionKey column(String columnName, Class<?> valueClass) {
		return new PartitionKey(Kind.COLUMN, columnName, null, valueClass, null, null, null, null);
	}

	/**
	 * @param columnName key column
	 * @param columnType type of the column as the database names it, or
	 *                   {@code null}
	 * @param valueClass value class of the bounds as the dialect gives them
	 * @param function   the expression, such as {@code to_days(created)}
	 * @param unit       the finest interval that the expression can bound
	 * @return a converted key
	 */
	public static PartitionKey converted(String columnName, String columnType, Class<?> valueClass, String function,
			PartitionInterval unit) {
		return new PartitionKey(Kind.CONVERTED, columnName, columnType, valueClass, function, unit, null, null);
	}

	/**
	 * Whether a policy interval can be planned on this key: a column takes any; a
	 * recognized expression only its own unit; a converted key any interval at or
	 * above its unit, and a key by year only years from January.
	 *
	 * @param interval interval of the policy
	 * @return true when the interval can be planned
	 */
	public boolean accepts(PartitionInterval interval) {
		return switch (kind) {
		case COLUMN -> true;
		case EXPRESSION -> unit.equals(interval);
		case CONVERTED -> interval.unit().compareTo(unit.unit()) >= 0
				&& (unit.unit() != PartitionInterval.Unit.YEAR || interval.yearStartMonth() == 1);
		};
	}

	/**
	 * @return true for an expression key
	 */
	public boolean isExpression() {
		return kind == Kind.EXPRESSION;
	}

	/**
	 * @return true when the bounds are instants that the database computes: an
	 *         expression key of type {@code timestamptz}
	 */
	public boolean databaseBounds() {
		return kind == Kind.EXPRESSION && valueClass == OffsetDateTime.class;
	}

	/**
	 * @return the key in words, such as {@code created} or
	 *         {@code date_trunc(month, created AT TIME ZONE Asia/Tokyo)}
	 */
	public String describe() {
		if (kind == Kind.COLUMN) {
			return columnName;
		}
		if (kind == Kind.CONVERTED) {
			return function;
		}
		String unitName = unit.unit().name().toLowerCase(java.util.Locale.ROOT);
		if (timeZone == null) {
			return "date_trunc(" + unitName + ", " + columnName + ")";
		}
		if (valueClass == OffsetDateTime.class) {
			return "date_trunc(" + unitName + ", " + columnName + ", " + timeZone.getId() + ")";
		}
		return "date_trunc(" + unitName + ", " + columnName + " AT TIME ZONE " + timeZone.getId() + ")";
	}

	/**
	 * @return what the state fingerprint of a plan takes from the key; for a
	 *         column the same text as before expression keys
	 */
	public String fingerprint() {
		if (kind == Kind.COLUMN) {
			return columnName + '\n' + valueClass.getName();
		}
		return String.join("|", kind.name(), columnName, String.valueOf(columnType), valueClass.getName(), function,
				unit.toString(), timeZone == null ? "" : timeZone.getId(), String.valueOf(operatorClass));
	}

	/**
	 * Resolves expression keys and computes their values with the database.
	 */
	public interface Resolver {

		/**
		 * @param parent partitioned table whose key is an expression
		 * @return the resolved key
		 * @throws UnsupportedKeyException when the key is not one that partition
		 *                                 maintenance supports, with the reason
		 * @throws ReadException           when the database cannot be read
		 */
		PartitionKey resolve(Table parent);

		/**
		 * Computes the key of each value with the database, for a key whose
		 * {@link PartitionKey#databaseBounds()} is true.
		 *
		 * @param key    resolved key
		 * @param values values of the column
		 * @return the key of each value, in order
		 * @throws ReadException when the database cannot be read
		 */
		List<Instant> truncate(PartitionKey key, List<Instant> values);
	}

	/** The key is not one that partition maintenance supports. */
	public static final class UnsupportedKeyException extends RuntimeException {
		private static final long serialVersionUID = 1L;

		public UnsupportedKeyException(String message) {
			super(message);
		}
	}

	/** A read of the key failed. Its cause is the {@link SQLException}. */
	public static final class ReadException extends RuntimeException {
		private static final long serialVersionUID = 1L;

		public ReadException(String message, SQLException cause) {
			super(message + ": " + cause.getMessage(), cause);
		}
	}

	/**
	 * @param connection connection, used as it is
	 * @param support    database operations of the dialect, or {@code null}
	 * @return a resolver on the connection, or {@code null} without support
	 */
	public static Resolver resolver(Connection connection, PartitionApplySupport support) {
		Objects.requireNonNull(connection, "connection");
		if (support == null) {
			return null;
		}
		return new Resolver() {
			@Override
			public PartitionKey resolve(Table parent) {
				try {
					return support.resolveKey(connection, parent.getSchemaName(), parent.getName());
				} catch (SQLException e) {
					throw new ReadException("The partition key of " + parent.getName() + " cannot be read", e);
				}
			}

			@Override
			public List<Instant> truncate(PartitionKey key, List<Instant> values) {
				if (values.isEmpty()) {
					return List.of();
				}
				try {
					return support.truncate(connection, key, values);
				} catch (SQLException e) {
					throw new ReadException("The partition key values cannot be computed", e);
				}
			}
		};
	}
}
