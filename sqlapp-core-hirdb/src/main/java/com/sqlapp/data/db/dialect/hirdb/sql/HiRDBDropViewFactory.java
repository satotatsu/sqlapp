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

import java.util.*;
import com.sqlapp.data.db.sql.*;
import com.sqlapp.data.schemas.View;
import com.sqlapp.util.AbstractSqlBuilder;

/** Drops ordinary and public views using native ownership syntax. */
public class HiRDBDropViewFactory extends SimpleSqlFactory<View, AbstractSqlBuilder<?>> {
	/** Creates the native view-drop factory. */
	public HiRDBDropViewFactory() {
	}

	@Override
	public List<SqlOperation> createSql(View view) {
		boolean shared = "PUBLIC".equals(view.getSchemaName());
		var b = createSqlBuilder();
		b._add(shared ? "DROP PUBLIC VIEW " : "DROP VIEW ").name(view, !shared && getOptions().isDecorateSchemaName());
		List<SqlOperation> result = new ArrayList<>();
		addSql(result, b, SqlType.DROP, view);
		return result;
	}
}
