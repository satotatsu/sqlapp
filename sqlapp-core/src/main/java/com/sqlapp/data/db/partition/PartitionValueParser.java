package com.sqlapp.data.db.partition;

/**
 * Reads a bound literal into the value class of a partition key.
 */
@FunctionalInterface
public interface PartitionValueParser {

	/**
	 * @param literal bound literal, without quotes
	 * @param type    value class of the key column
	 * @return the value, never {@code null}
	 * @throws IllegalArgumentException when the literal is not a value of the type,
	 *                                  or the type is not supported
	 */
	Object parse(String literal, Class<?> type);
}
