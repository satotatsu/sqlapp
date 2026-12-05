package com.sqlapp.data.db.dialect.defaultvalue;

/**
 * A generated UUID expression a target dialect can use as a column default.
 *
 * @param sql       SQL text for the DEFAULT clause
 * @param semantics semantics of the value the expression stores
 */
public record UuidCandidate(String sql, UuidSemantics semantics) {
	public UuidCandidate {
		java.util.Objects.requireNonNull(sql, "sql");
		java.util.Objects.requireNonNull(semantics, "semantics");
	}
}
