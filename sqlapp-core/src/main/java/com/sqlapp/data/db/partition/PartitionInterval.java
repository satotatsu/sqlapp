package com.sqlapp.data.db.partition;

import java.time.LocalDateTime;
import java.time.Period;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/**
 * Length of one partition of a date-time RANGE policy: one hour, one calendar
 * day, one calendar month or one calendar year, in local wall time. A year may
 * start in another month than January, such as a fiscal year from April. See
 * {@code docs/development/partition-intervals.md}.
 *
 * @param unit           unit
 * @param yearStartMonth first month of a year, 1 to 12; always 1 for the other
 *                       units
 */
public record PartitionInterval(Unit unit, int yearStartMonth) {

	/** Interval unit. */
	public enum Unit {
		HOUR, DAY, MONTH, YEAR
	}

	public static final PartitionInterval HOUR = new PartitionInterval(Unit.HOUR);

	public static final PartitionInterval DAY = new PartitionInterval(Unit.DAY);

	public static final PartitionInterval MONTH = new PartitionInterval(Unit.MONTH);

	public static final PartitionInterval YEAR = new PartitionInterval(Unit.YEAR);

	public PartitionInterval {
		Objects.requireNonNull(unit, "unit");
		if (yearStartMonth < 1 || yearStartMonth > 12) {
			throw new IllegalArgumentException("The first month of a year must be 1 to 12: " + yearStartMonth);
		}
		if (unit != Unit.YEAR && yearStartMonth != 1) {
			throw new IllegalArgumentException("Only a YEAR interval has a first month: " + unit);
		}
	}

	/**
	 * @param unit unit, with years from January
	 */
	public PartitionInterval(Unit unit) {
		this(unit, 1);
	}

	/**
	 * @param startMonth first month of the year, 1 to 12
	 * @return a year interval, such as a fiscal year from April with 4
	 */
	public static PartitionInterval year(int startMonth) {
		return new PartitionInterval(Unit.YEAR, startMonth);
	}

	/**
	 * @param time local wall time
	 * @return start of the period that contains the time
	 */
	public LocalDateTime floor(LocalDateTime time) {
		return switch (unit) {
		case HOUR -> time.truncatedTo(ChronoUnit.HOURS);
		case DAY -> time.toLocalDate().atStartOfDay();
		case MONTH -> time.toLocalDate().withDayOfMonth(1).atStartOfDay();
		case YEAR -> {
			LocalDateTime start = time.toLocalDate().withDayOfMonth(1).withMonth(yearStartMonth).atStartOfDay();
			yield start.isAfter(time) ? start.minusYears(1) : start;
		}
		};
	}

	/**
	 * @param start start of a period
	 * @param n     number of periods, may be negative
	 * @return start of the period {@code n} periods later, on the calendar
	 */
	public LocalDateTime plus(LocalDateTime start, long n) {
		return switch (unit) {
		case HOUR -> start.plusHours(n);
		case DAY -> start.plusDays(n);
		case MONTH -> start.plusMonths(n);
		case YEAR -> start.plusYears(n);
		};
	}

	/**
	 * Checks a retention, a number of periods.
	 *
	 * @param retention number of periods
	 * @throws IllegalArgumentException when it is not more than zero
	 */
	public void validateRetention(int retention) {
		if (retention <= 0) {
			throw new IllegalArgumentException(
					"Retention of a " + unit + " policy must be a positive number of " + retentionKey() + ": "
							+ retention);
		}
	}

	/**
	 * @return the key of a retention of this unit in a policy file, such as
	 *         {@code months}
	 */
	public String retentionKey() {
		return switch (unit) {
		case HOUR -> "hours";
		case DAY -> "days";
		case MONTH -> "months";
		case YEAR -> "years";
		};
	}

	/**
	 * @param retention number of periods
	 * @return the retention as an ISO-8601 period or duration, such as
	 *         {@code P12M} or {@code PT168H}, the text used in plans, records
	 *         and fingerprints
	 */
	public String retentionText(int retention) {
		return switch (unit) {
		case HOUR -> "PT" + retention + "H";
		case DAY -> Period.ofDays(retention).toString();
		case MONTH -> Period.ofMonths(retention).toString();
		case YEAR -> Period.ofYears(retention).toString();
		};
	}

	/**
	 * @return the unit, followed for a year that does not start in January by its
	 *         first month, such as {@code YEAR/4}
	 */
	@Override
	public String toString() {
		return unit == Unit.YEAR && yearStartMonth != 1 ? unit.name() + "/" + yearStartMonth : unit.name();
	}
}
