/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.sqlapp.data.db.dialect.hirdb.util;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.util.AbstractSqlBuilder;

/** HiRDB native pagination clauses, appended after ORDER BY. */
public class HiRDBSqlBuilder extends AbstractSqlBuilder<HiRDBSqlBuilder> {
	private static final long serialVersionUID = 1L;

	/**
	 * Creates a builder.
	 * 
	 * @param dialect owning dialect
	 */
	public HiRDBSqlBuilder(Dialect dialect) {
		super(dialect);
	}

	/**
	 * Appends LIMIT.
	 * 
	 * @param rows maximum result rows
	 * @return this builder
	 */
	public HiRDBSqlBuilder limit(long rows) {
		return limit(rows, 0);
	}

	/**
	 * Appends LIMIT/OFFSET.
	 * 
	 * @param rows   maximum rows
	 * @param offset rows to skip
	 * @return this builder
	 */
	public HiRDBSqlBuilder limit(long rows, long offset) {
		validate(rows);
		validate(offset);
		_add(" LIMIT ")._add(Long.toString(rows));
		if (offset != 0)
			_add(" OFFSET ")._add(Long.toString(offset));
		return this;
	}

	/**
	 * Appends LIMIT ALL OFFSET.
	 * 
	 * @param rows rows to skip
	 * @return this builder
	 */
	public HiRDBSqlBuilder offset(long rows) {
		validate(rows);
		_add(" LIMIT ALL OFFSET ")._add(Long.toString(rows));
		return this;
	}

	private static void validate(long value) {
		if (value < 0 || value > Integer.MAX_VALUE)
			throw new IllegalArgumentException("HiRDB row limit/offset must be 0..2147483647");
	}
}
