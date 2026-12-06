package com.sqlapp.data.db.partition;

/**
 * Identifies the database a plan or an apply talks to. A part that cannot be
 * read is {@code null}; an identity with a missing part cannot prove that two
 * connections reach the same database.
 * <p>
 * For PostgreSQL the parts are the cluster {@code system_identifier}, the
 * database OID and the database name. A cluster copied physically keeps its
 * system identifier, so copies must not be used as targets side by side.
 * </p>
 *
 * @param systemIdentifier identifier of the server or cluster, or {@code null}
 * @param databaseId       identifier of the database in the server, or
 *                         {@code null}
 * @param databaseName     database name, or {@code null}
 */
public record DatabaseIdentity(String systemIdentifier, String databaseId, String databaseName) {

	/** Nothing is known. */
	public static final DatabaseIdentity UNKNOWN = new DatabaseIdentity(null, null, null);

	/**
	 * @return {@code true} when every part is known
	 */
	public boolean isComplete() {
		return systemIdentifier != null && databaseId != null && databaseName != null;
	}

	/**
	 * @param other another identity
	 * @return {@code true} when both are complete and equal
	 */
	public boolean isSameAs(DatabaseIdentity other) {
		return other != null && isComplete() && equals(other);
	}
}
