package com.sqlapp.data.db.partition;

/**
 * Facts about the database that a plan depends on, as observed through a
 * connection.
 *
 * @param productName     database product name, or {@code null} when unknown
 * @param productVersion  database product version, or {@code null} when unknown
 * @param identifierLimit identifier length limit, or {@code null} when unknown
 */
public record PartitionEnvironment(String productName, String productVersion, IdentifierLimit identifierLimit) {

	/** Nothing is known. */
	public static final PartitionEnvironment UNKNOWN = new PartitionEnvironment(null, null, null);
}
