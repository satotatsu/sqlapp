/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.sql.count;

/**
 * Structures for which automatic count conversion is refused.
 */
public enum UnsupportedCountStructure {
	/** The dialect declares no count conversion syntax. */
	UNSUPPORTED_DIALECT("the dialect declares no automatic count conversion"),
	/** The SQL text is empty. */
	EMPTY_SQL("the evaluated SQL is empty"),
	/** A string literal, quoted identifier, comment or parenthesis is not closed. */
	MALFORMED_SQL("the SQL contains an unterminated literal, quoted identifier, comment or parenthesis"),
	/** More than one statement. */
	MULTIPLE_STATEMENTS("the SQL contains more than one statement"),
	/** Not a read query that starts with SELECT or a parenthesized SELECT. */
	NOT_A_QUERY("only a single SELECT query can be converted"),
	/** Common table expressions are not converted automatically yet. */
	COMMON_TABLE_EXPRESSION("WITH (common table expression) queries are not converted automatically"),
	/** SELECT ... INTO creates or writes objects. */
	SELECT_INTO("SELECT ... INTO is not a side-effect-free read query"),
	/** FOR UPDATE, FOR SHARE, FOR XML/JSON, LOCK IN SHARE MODE and similar clauses. */
	LOCKING_OR_FOR_CLAUSE("locking or FOR clauses cannot be preserved inside a count query"),
	/** Optimizer hints. */
	HINT("optimizer hints cannot be preserved inside a count query"),
	/** RETURNING or OUTPUT clauses. */
	OUTPUT_CLAUSE("RETURNING/OUTPUT clauses are not read-only"),
	/** An ORDER BY appears before a set operator at the outer level. */
	AMBIGUOUS_ORDER_BY("an outer ORDER BY precedes a set operator"),
	/** An outer ORDER BY that cannot be removed and is not legal in a derived table. */
	ORDER_BY_NOT_REMOVABLE("the outer ORDER BY contains bind parameters and the dialect forbids ORDER BY in a derived table without row limiting"),
	/** Unnamed projection expression where the dialect requires derived columns to be named. */
	UNNAMED_COLUMN("a projection expression has no column name, which the dialect forbids in a derived table"),
	/** Duplicate projection names. */
	DUPLICATE_COLUMN("the projection contains duplicate column names, which the dialect forbids in a derived table");

	private final String description;

	UnsupportedCountStructure(final String description) {
		this.description = description;
	}

	/** Human-readable description of the refused structure. */
	public String getDescription() {
		return description;
	}
}
