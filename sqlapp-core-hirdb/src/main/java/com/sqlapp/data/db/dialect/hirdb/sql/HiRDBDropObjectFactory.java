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
import com.sqlapp.util.AbstractSqlBuilder;

/** HiRDB object drops, including PUBLIC procedures and DATA TYPE spelling. */
public class HiRDBDropObjectFactory extends SimpleSqlFactory<AbstractSchemaObject<?>, AbstractSqlBuilder<?>> {
	/** Creates the factory. */
	public HiRDBDropObjectFactory() {
	}

	@Override
	public List<SqlOperation> createSql(AbstractSchemaObject<?> object) {
		String kind = object.getClass().getSimpleName().toUpperCase(java.util.Locale.ROOT);
		if ("FUNCTION".equals(kind))
			throw new UnsupportedOperationException(
					"HiRDB DROP FUNCTION requires an argument-type signature; full-source metadata does not imply a safe signature");
		boolean publicProcedure = "PROCEDURE".equals(kind) && "PUBLIC".equals(object.getSchemaName());
		var builder = createSqlBuilder();
		builder._add("DROP ")._add(publicProcedure ? "PUBLIC PROCEDURE" : "TYPE".equals(kind) ? "DATA TYPE" : kind)
				.space();
		builder.name(object, !publicProcedure && getOptions().isDecorateSchemaName());
		List<SqlOperation> result = new ArrayList<>();
		addSql(result, builder, SqlType.DROP, object);
		return result;
	}
}
