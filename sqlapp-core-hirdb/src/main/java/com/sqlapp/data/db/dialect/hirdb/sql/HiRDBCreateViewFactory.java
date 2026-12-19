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

import com.sqlapp.data.db.sql.CreateViewFactory;
import com.sqlapp.data.schemas.View;
import com.sqlapp.util.AbstractSqlBuilder;
import com.sqlapp.util.CommonUtils;

/** Full source DDL or a SELECT with optional modeled column aliases. */
public class HiRDBCreateViewFactory extends CreateViewFactory {
	/** Creates the HiRDB SQL factory. */
	public HiRDBCreateViewFactory() {
	}

	@Override
	protected void addCreateObject(View view, AbstractSqlBuilder<?> builder) {
		if (!CommonUtils.isEmpty(view.getDefinition())) {
			builder._add(view.getDefinition());
		} else {
			if (CommonUtils.isEmpty(view.getStatement()))
				throw new IllegalArgumentException("HiRDB view requires definition or statement");
			boolean shared = "PUBLIC".equals(view.getSchemaName());
			builder._add(shared ? "CREATE PUBLIC VIEW " : "CREATE VIEW ").name(view,
					!shared && getOptions().isDecorateSchemaName());
			if (!view.getColumns().isEmpty())
				builder._add(" (").names(view.getColumns())._add(")");
			builder._add(" AS ")._add(view.getStatement());
		}
	}
}
