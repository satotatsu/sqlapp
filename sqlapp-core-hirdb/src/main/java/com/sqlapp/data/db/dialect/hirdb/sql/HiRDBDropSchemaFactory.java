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
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.util.AbstractSqlBuilder;

/**
 * Generates HiRDB DROP SCHEMA without the optional WITH PROGRAM side effect.
 */
public class HiRDBDropSchemaFactory extends SimpleSqlFactory<Schema, AbstractSqlBuilder<?>> {
	/** Creates the factory. */
	public HiRDBDropSchemaFactory() {
	}

	@Override
	public List<SqlOperation> createSql(Schema schema) {
		if (schema.getName() == null || schema.getName().isBlank())
			throw new IllegalArgumentException("HiRDB schema requires an authorization identifier");
		var builder = createSqlBuilder();
		builder._add("DROP SCHEMA AUTHORIZATION ").name(schema.getName());
		List<SqlOperation> result = new ArrayList<>();
		addSql(result, builder, SqlType.DROP, schema);
		return result;
	}
}
