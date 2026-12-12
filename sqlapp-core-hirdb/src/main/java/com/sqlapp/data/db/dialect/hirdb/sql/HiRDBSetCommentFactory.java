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

import java.util.ArrayList;
import java.util.List;
import com.sqlapp.data.db.sql.SimpleSqlFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.AbstractSchemaObject;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.AbstractSqlBuilder;

/** Generates HiRDB table and column comments. */
public class HiRDBSetCommentFactory extends SimpleSqlFactory<AbstractSchemaObject<?>, AbstractSqlBuilder<?>> {
	/** Creates the HiRDB SQL factory. */
	public HiRDBSetCommentFactory() {
	}

	@Override
	public List<SqlOperation> createSql(AbstractSchemaObject<?> obj) {
		var builder = createSqlBuilder();
		builder._add("COMMENT ON ");
		if (obj instanceof Column column) {
			builder._add("COLUMN ").name(column.getTable(), getOptions().isDecorateSchemaName())._add(".")
					.name(column.getName());
		} else if (obj instanceof Table table) {
			builder._add("TABLE ").name(table, getOptions().isDecorateSchemaName());
		} else
			throw new IllegalArgumentException("HiRDB comments require a table or column");
		builder._add(" IS ")._add(getDialect().toStringLiteral(obj.getRemarks() == null ? "" : obj.getRemarks()));
		List<SqlOperation> result = new ArrayList<>();
		addSql(result, builder, SqlType.SET_COMMENT, obj);
		return result;
	}
}
