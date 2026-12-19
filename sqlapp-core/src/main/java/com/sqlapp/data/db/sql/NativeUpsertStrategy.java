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

package com.sqlapp.data.db.sql;

/**
 * Native single-statement UPSERT syntax that a dialect's {@link SqlType#MERGE}
 * factory generates and that has been checked for use as an atomic
 * insert-or-update of one input row.
 * <p>
 * Callers must not emulate a missing strategy with SELECT-then-INSERT or
 * UPDATE-then-INSERT. The strategy describes the generated SQL; it does not
 * promise freedom from concurrency errors, which depends on the database.
 * </p>
 */
public enum NativeUpsertStrategy {
	/**
	 * {@code MERGE INTO ... USING ... ON (match key)}. Some databases raise a
	 * unique violation instead of updating when a concurrent transaction inserts
	 * the same key.
	 */
	MERGE_STATEMENT(false, true),
	/**
	 * {@code INSERT ... ON CONFLICT ON CONSTRAINT ... DO UPDATE}; requires the match
	 * key to be a named primary-key or unique constraint.
	 */
	INSERT_ON_CONFLICT(false, true),
	/**
	 * {@code INSERT ... ON CONFLICT (columns) DO UPDATE}; targets the match-key
	 * columns directly and does not require a named constraint.
	 */
	INSERT_ON_CONFLICT_COLUMNS(false, true),
	/**
	 * {@code INSERT ... ON DUPLICATE KEY UPDATE}. The database matches any primary
	 * or unique key of the table, not a selected one, and reports 1 for an insert,
	 * 2 for an update and 0 for an unchanged row by default.
	 */
	INSERT_ON_DUPLICATE_KEY(true, false);

	private final boolean matchesAnyUniqueKey;
	private final boolean affectedCountIsRowCount;

	NativeUpsertStrategy(final boolean matchesAnyUniqueKey, final boolean affectedCountIsRowCount) {
		this.matchesAnyUniqueKey = matchesAnyUniqueKey;
		this.affectedCountIsRowCount = affectedCountIsRowCount;
	}

	/**
	 * True when the database matches every primary or unique key of the table,
	 * so a specific match key cannot be selected.
	 */
	public boolean matchesAnyUniqueKey() {
		return matchesAnyUniqueKey;
	}

	/**
	 * True when the JDBC affected count is the number of inserted or updated
	 * rows; false when the database encodes the branch in the count.
	 */
	public boolean affectedCountIsRowCount() {
		return affectedCountIsRowCount;
	}
}
