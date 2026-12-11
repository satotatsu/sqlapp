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
package com.sqlapp.data.db.dialect.hirdb.sql;

import java.util.List;
import com.sqlapp.data.db.sql.SimpleSqlFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.util.AbstractSqlBuilder;

/** Rejects SQL operations outside the initial HiRDB implementation. */
public class HiRDBUnsupportedSqlFactory extends SimpleSqlFactory<Object, AbstractSqlBuilder<?>> {
	/** Creates the HiRDB SQL factory. */
	public HiRDBUnsupportedSqlFactory() {
	}

	@Override
	public List<SqlOperation> createSql(Object obj) {
		throw new UnsupportedOperationException(
				"HiRDB SQL generation is not implemented for this operation on " + obj.getClass().getSimpleName());
	}
}
