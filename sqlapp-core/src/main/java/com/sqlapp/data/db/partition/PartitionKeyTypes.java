package com.sqlapp.data.db.partition;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;

import com.sqlapp.data.db.datatype.DataType;

/**
 * Value classes used to compare partition bounds.
 */
public final class PartitionKeyTypes {

	private PartitionKeyTypes() {
	}

	/**
	 * Returns the class used to compare bound values of a key column. Date and
	 * time types are mapped to {@code java.time} classes, so that the values have
	 * no hidden time zone: {@code DATE} to {@link LocalDate}, a timestamp without
	 * a time zone to {@link LocalDateTime} and a timestamp with a time zone to
	 * {@link OffsetDateTime}.
	 *
	 * @param dataType data type of the key column
	 * @return the value class, or {@code null} when it is unknown
	 */
	public static Class<?> valueClassOf(DataType dataType) {
		if (dataType == null) {
			return null;
		}
		Class<?> defaultClass = dataType.getDefaultClass();
		if (defaultClass == null) {
			return null;
		}
		if (defaultClass == java.sql.Date.class) {
			return LocalDate.class;
		}
		if (defaultClass == java.sql.Time.class) {
			return LocalTime.class;
		}
		if (defaultClass == java.sql.Timestamp.class || defaultClass == java.util.Date.class) {
			return LocalDateTime.class;
		}
		if (defaultClass == ZonedDateTime.class) {
			return OffsetDateTime.class;
		}
		if (Comparable.class.isAssignableFrom(defaultClass)) {
			return defaultClass;
		}
		return null;
	}
}
