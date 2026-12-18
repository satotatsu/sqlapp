/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.mysql.partition;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.partition.PartitionInterval;
import com.sqlapp.data.db.partition.PartitionKey;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Partitioning;
import com.sqlapp.data.schemas.PartitioningType;
import com.sqlapp.data.schemas.ReferenceColumn;
import com.sqlapp.data.schemas.Table;

/**
 * The RANGE keys of MySQL that partition maintenance keeps, and the conversion
 * of their bounds between the values that MySQL stores and dates. See
 * {@code docs/development/partition-mysql.md}.
 * <ul>
 * <li>{@code RANGE COLUMNS(col)} on a {@code DATE} or {@code DATETIME}
 * column</li>
 * <li>{@code RANGE (TO_DAYS(col))}, {@code RANGE (TO_SECONDS(col))},
 * {@code RANGE (YEAR(col))} and {@code RANGE (EXTRACT(YEAR_MONTH FROM col))} on
 * a {@code DATE} or {@code DATETIME} column</li>
 * <li>{@code RANGE (UNIX_TIMESTAMP(col))} on a {@code TIMESTAMP} column</li>
 * </ul>
 */
public final class MySqlPartitionKeys {

	/** Days from year 0 to 1970-01-01 as {@code TO_DAYS} counts them. */
	static final long TO_DAYS_EPOCH = 719528L;

	private static final Pattern FUNCTION = Pattern
			.compile("(?i)^\\s*(to_days|to_seconds|unix_timestamp|year)\\s*\\(\\s*`?([^`()\\s]+)`?\\s*\\)\\s*$");

	private static final Pattern YEAR_MONTH = Pattern
			.compile("(?i)^\\s*extract\\s*\\(\\s*year_month\\s+from\\s+`?([^`()\\s]+)`?\\s*\\)\\s*$");

	private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss",
			Locale.ROOT);

	/** A key function of MySQL. */
	public enum Function {
		/** {@code RANGE COLUMNS(col)}. */
		COLUMN,
		/** {@code TO_DAYS(col)}. */
		TO_DAYS,
		/** {@code TO_SECONDS(col)}. */
		TO_SECONDS,
		/** {@code UNIX_TIMESTAMP(col)}. */
		UNIX_TIMESTAMP,
		/** {@code YEAR(col)}. */
		YEAR,
		/** {@code EXTRACT(YEAR_MONTH FROM col)}. */
		YEAR_MONTH
	}

	/**
	 * A recognized key.
	 *
	 * @param function   the function, or {@link Function#COLUMN}
	 * @param column     the key column
	 * @param valueClass value class of the bounds as dates:
	 *                   {@link LocalDate}, {@link LocalDateTime} or
	 *                   {@link OffsetDateTime}
	 * @param expression the expression as MySQL gives it, or {@code null} for a
	 *                   column
	 */
	public record Key(Function function, Column column, Class<?> valueClass, String expression) {

		/**
		 * @return the key for the planner
		 */
		public PartitionKey toPartitionKey() {
			if (function == Function.COLUMN) {
				return PartitionKey.column(column.getName(), valueClass);
			}
			PartitionInterval unit = switch (function) {
			case TO_DAYS -> PartitionInterval.DAY;
			case YEAR -> PartitionInterval.YEAR;
			case YEAR_MONTH -> PartitionInterval.MONTH;
			default -> PartitionInterval.HOUR;
			};
			return PartitionKey.converted(column.getName(), column.getDataTypeName(), valueClass,
					function.name().toLowerCase(Locale.ROOT) + "(" + column.getName() + ")", unit);
		}

		/**
		 * Converts a bound as a date to the value written in
		 * {@code VALUES LESS THAN (...)}.
		 *
		 * @param value a {@link LocalDate}, {@link LocalDateTime} or
		 *              {@link OffsetDateTime} of the start of a period
		 * @return the SQL literal
		 * @throws IllegalArgumentException when the value does not fit the key
		 */
		public String toSql(Object value) {
			LocalDateTime local = switch (value) {
			case LocalDate date -> date.atStartOfDay();
			case LocalDateTime dateTime -> dateTime;
			case OffsetDateTime offset -> null;
			default -> throw new IllegalArgumentException("Not a date: " + value);
			};
			return switch (function) {
			case COLUMN -> {
				requireLocal(local, value);
				yield valueClass == LocalDate.class ? "'" + local.toLocalDate() + "'"
						: "'" + DATE_TIME.format(local) + "'";
			}
			case TO_DAYS -> {
				requireLocal(local, value);
				requireDayStart(local);
				yield Long.toString(local.toLocalDate().toEpochDay() + TO_DAYS_EPOCH);
			}
			case TO_SECONDS -> {
				requireLocal(local, value);
				yield Long.toString((local.toLocalDate().toEpochDay() + TO_DAYS_EPOCH) * 86400L
						+ local.toLocalTime().toSecondOfDay());
			}
			case UNIX_TIMESTAMP -> {
				if (!(value instanceof OffsetDateTime offset)) {
					throw new IllegalArgumentException("UNIX_TIMESTAMP needs an instant: " + value);
				}
				yield Long.toString(offset.toEpochSecond());
			}
			case YEAR -> {
				requireLocal(local, value);
				if (local.getDayOfYear() != 1 || !local.toLocalTime().equals(java.time.LocalTime.MIDNIGHT)) {
					throw new IllegalArgumentException("YEAR() bounds only the start of a year: " + value);
				}
				yield Integer.toString(local.getYear());
			}
			case YEAR_MONTH -> {
				requireLocal(local, value);
				if (local.getDayOfMonth() != 1 || !local.toLocalTime().equals(java.time.LocalTime.MIDNIGHT)) {
					throw new IllegalArgumentException("EXTRACT(YEAR_MONTH) bounds only the start of a month: " + value);
				}
				yield Integer.toString(local.getYear() * 100 + local.getMonthValue());
			}
			};
		}

		/**
		 * Converts a bound read from {@code information_schema.PARTITIONS} to the
		 * literal of its date that {@code StrictPartitionValueParser} reads.
		 *
		 * @param description {@code PARTITION_DESCRIPTION}, not {@code MAXVALUE}
		 * @return the literal
		 * @throws IllegalArgumentException when the value cannot be read
		 */
		public String toLiteral(String description) {
			String text = description.trim();
			try {
				return switch (function) {
				case COLUMN -> {
					String value = unquote(text);
					if (valueClass == LocalDateTime.class && value.length() == 10) {
						value = value + " 00:00:00";
					}
					yield value;
				}
				case TO_DAYS -> LocalDate.ofEpochDay(Long.parseLong(text) - TO_DAYS_EPOCH).toString();
				case TO_SECONDS -> {
					long seconds = Long.parseLong(text);
					long days = Math.floorDiv(seconds, 86400L);
					yield DATE_TIME.format(LocalDate.ofEpochDay(days - TO_DAYS_EPOCH).atStartOfDay()
							.plusSeconds(Math.floorMod(seconds, 86400L)));
				}
				case UNIX_TIMESTAMP -> DATE_TIME
						.format(LocalDateTime.ofEpochSecond(Long.parseLong(text), 0, ZoneOffset.UTC)) + "+00";
				case YEAR -> LocalDate.of(Integer.parseInt(text), 1, 1).toString();
				case YEAR_MONTH -> {
					int value = Integer.parseInt(text);
					yield LocalDate.of(value / 100, value % 100, 1).toString();
				}
				};
			} catch (RuntimeException e) {
				throw new IllegalArgumentException("The bound " + description + " cannot be read for "
						+ (expression == null ? column.getName() : expression), e);
			}
		}

		private static void requireLocal(LocalDateTime local, Object value) {
			if (local == null) {
				throw new IllegalArgumentException("The key needs a local date: " + value);
			}
		}

		private static void requireDayStart(LocalDateTime local) {
			if (!local.toLocalTime().equals(java.time.LocalTime.MIDNIGHT)) {
				throw new IllegalArgumentException("TO_DAYS() bounds only the start of a day: " + local);
			}
		}
	}

	private MySqlPartitionKeys() {
	}

	/**
	 * Recognizes the key of a table.
	 *
	 * @param table table with its columns and partitioning
	 * @return the key
	 * @throws PartitionKey.UnsupportedKeyException with the reason, when the key
	 *                                              is not one that is kept
	 */
	public static Key recognize(Table table) {
		Partitioning partitioning = table.getPartitioning();
		if (partitioning == null || partitioning.getPartitioningType() != PartitioningType.Range
				&& partitioning.getPartitioningType() != PartitioningType.RangeColumns) {
			throw new PartitionKey.UnsupportedKeyException("the table is not partitioned by RANGE");
		}
		if (partitioning.getSubPartitioningType() != null) {
			throw new PartitionKey.UnsupportedKeyException("the table has subpartitions");
		}
		if (partitioning.getPartitioningColumns().size() != 1) {
			throw new PartitionKey.UnsupportedKeyException("the key has more than one element");
		}
		ReferenceColumn element = partitioning.getPartitioningColumns().get(0);
		if (partitioning.getPartitioningType() == PartitioningType.RangeColumns) {
			Column column = column(table, element.getName());
			Class<?> valueClass = localClass(column);
			if (valueClass == null) {
				throw new PartitionKey.UnsupportedKeyException(
						"RANGE COLUMNS needs a DATE or DATETIME column: " + column.getName());
			}
			return new Key(Function.COLUMN, column, valueClass, null);
		}
		String expression = element.isExpression() ? element.getExpression() : element.getName();
		Matcher matcher = FUNCTION.matcher(expression);
		Function function;
		String columnName;
		if (matcher.matches()) {
			function = Function.valueOf(matcher.group(1).toUpperCase(Locale.ROOT));
			columnName = matcher.group(2);
		} else {
			Matcher yearMonth = YEAR_MONTH.matcher(expression);
			if (!yearMonth.matches()) {
				throw new PartitionKey.UnsupportedKeyException("the expression is not one that is kept: " + expression);
			}
			function = Function.YEAR_MONTH;
			columnName = yearMonth.group(1);
		}
		Column column = column(table, columnName);
		if (function == Function.UNIX_TIMESTAMP) {
			if (!"timestamp".equals(typeName(column))) {
				throw new PartitionKey.UnsupportedKeyException(
						"UNIX_TIMESTAMP needs a TIMESTAMP column: " + column.getName());
			}
			return new Key(function, column, OffsetDateTime.class, expression);
		}
		if (localClass(column) == null) {
			throw new PartitionKey.UnsupportedKeyException(
					function + " needs a DATE or DATETIME column: " + column.getName());
		}
		Class<?> valueClass = function == Function.TO_SECONDS ? LocalDateTime.class : LocalDate.class;
		return new Key(function, column, valueClass, expression);
	}

	private static Column column(Table table, String name) {
		Column column = table.getColumns().get(name);
		if (column == null) {
			for (Column candidate : table.getColumns()) {
				if (candidate.getName().equalsIgnoreCase(name)) {
					return candidate;
				}
			}
			throw new PartitionKey.UnsupportedKeyException("the key column is not found: " + name);
		}
		return column;
	}

	/**
	 * @return {@link LocalDate} for {@code DATE}, {@link LocalDateTime} for
	 *         {@code DATETIME}, otherwise {@code null}
	 */
	private static Class<?> localClass(Column column) {
		return switch (typeName(column)) {
		case "date" -> LocalDate.class;
		case "datetime" -> LocalDateTime.class;
		default -> null;
		};
	}

	/**
	 * @return the MySQL type of the column in lower case without its precision,
	 *         such as {@code datetime}; the data type of the model does not tell
	 *         {@code DATETIME} from {@code TIMESTAMP}
	 */
	static String typeName(Column column) {
		String name = column.getDataTypeName();
		if (name == null) {
			return column.getDataType() == DataType.DATE ? "date" : "";
		}
		name = name.trim().toLowerCase(Locale.ROOT);
		int paren = name.indexOf('(');
		return paren < 0 ? name : name.substring(0, paren).trim();
	}

	private static String unquote(String text) {
		if (text.length() >= 2 && text.charAt(0) == '\'' && text.charAt(text.length() - 1) == '\'') {
			return text.substring(1, text.length() - 1);
		}
		return text;
	}
}
