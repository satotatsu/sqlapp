package com.sqlapp.data.db.partition;

import java.time.LocalDateTime;
import java.time.Period;
import java.util.Objects;

/**
 * Length of one partition of a date-time RANGE policy: one calendar day or one
 * calendar month, in local wall time. Other units and multiples are not
 * supported yet; they would be added as new units or a count here.
 *
 * @param unit unit
 */
public record PartitionInterval(Unit unit) {

	/** Interval unit. */
	public enum Unit {
		DAY, MONTH
	}

	public static final PartitionInterval DAY = new PartitionInterval(Unit.DAY);

	public static final PartitionInterval MONTH = new PartitionInterval(Unit.MONTH);

	public PartitionInterval {
		Objects.requireNonNull(unit, "unit");
	}

	/**
	 * @param time local wall time
	 * @return start of the period that contains the time
	 */
	public LocalDateTime floor(LocalDateTime time) {
		return switch (unit) {
		case DAY -> time.toLocalDate().atStartOfDay();
		case MONTH -> time.toLocalDate().withDayOfMonth(1).atStartOfDay();
		};
	}

	/**
	 * @param start start of a period
	 * @param n     number of periods, may be negative
	 * @return start of the period {@code n} periods later, on the calendar
	 */
	public LocalDateTime plus(LocalDateTime start, long n) {
		return switch (unit) {
		case DAY -> start.plusDays(n);
		case MONTH -> start.plusMonths(n);
		};
	}

	/**
	 * Checks that a retention fits the unit: whole days for DAY, whole months for
	 * MONTH, and more than zero.
	 *
	 * @param retention retention
	 * @throws IllegalArgumentException when it does not fit
	 */
	public void validateRetention(Period retention) {
		boolean valid = switch (unit) {
		case DAY -> retention.getYears() == 0 && retention.getMonths() == 0 && retention.getDays() > 0;
		case MONTH -> retention.getYears() == 0 && retention.getDays() == 0 && retention.getMonths() > 0;
		};
		if (!valid) {
			throw new IllegalArgumentException("Retention of a " + unit + " policy must be a positive number of "
					+ (unit == Unit.DAY ? "days" : "months") + ": " + retention);
		}
	}

	@Override
	public String toString() {
		return unit.name();
	}
}
