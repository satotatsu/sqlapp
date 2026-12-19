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
	@Override
	protected List<AbstractSchemaObject<?>> sort(List<AbstractSchemaObject<?>> objects) {
		if (objects.stream().allMatch(o -> o instanceof com.sqlapp.data.schemas.Type)) {
			var types = HiRDBCreateTypeFactory
					.dependencyOrder(objects.stream().map(o -> (com.sqlapp.data.schemas.Type) o).toList());
			java.util.Collections.reverse(types);
			return new ArrayList<>(types);
		}
		return objects;
	}

	/** Creates the factory. */
	public HiRDBDropObjectFactory() {
	}

	@Override
	public List<SqlOperation> createSql(AbstractSchemaObject<?> object) {
		String kind = object.getClass().getSimpleName().toUpperCase(java.util.Locale.ROOT);
		if (object instanceof com.sqlapp.data.schemas.Function function) {
			if (function.getArguments().isEmpty() && !function.getDefinition().isEmpty()
					&& !"0".equals(function.getSpecifics().get("hirdb.parameterCount")))
				throw new IllegalArgumentException(
						"HiRDB function DROP needs modeled arguments or a verified zero parameterCount");
			String count = function.getSpecifics().get("hirdb.parameterCount");
			if (count != null && Integer.parseInt(count) != function.getArguments().size())
				throw new IllegalArgumentException("Incomplete HiRDB function signature");
			var builder = createSqlBuilder();
			boolean publicFunction = "PUBLIC".equals(function.getSchemaName());
			builder._add(publicFunction ? "DROP PUBLIC FUNCTION " : "DROP FUNCTION ")
					.name(function, !publicFunction && getOptions().isDecorateSchemaName())._add("(");
			for (int i = 0; i < function.getArguments().size(); i++) {
				var argument = function.getArguments().get(i);
				builder.comma(i > 0);
				if (argument.getArrayDimension() > 0)
					throw new UnsupportedOperationException(
							"HiRDB function parameters cannot declare ARRAY; no array DROP signature exists");
				String udt = argument.getSpecifics().get("hirdb.UDT_NAME");
				if (udt != null) {
					String owner = argument.getSpecifics().get("hirdb.UDT_OWNER");
					if (owner == null)
						throw new IllegalArgumentException("UDT signature needs its owner");
					builder.name(owner)._add(".").name(udt);
				} else {
					var column = new com.sqlapp.data.schemas.Column(argument.getName())
							.setDataType(argument.getDataType()).setDataTypeName(argument.getDataTypeName())
							.setLength(argument.getLength()).setScale(argument.getScale());
					HiRDBSqlSupport.validateType(column);
					HiRDBSqlSupport.addType(column, builder);
				}
				if (argument.getCharacterSet() != null) {
					builder._add(" CHARACTER SET ")
							.name(argument.getSpecifics().getOrDefault("hirdb.PARMCSET_SCHEMA", "MASTER"))._add(".")
							.name(argument.getCharacterSet());
				}
			}
			builder._add(")");
			List<SqlOperation> result = new ArrayList<>();
			addSql(result, builder, SqlType.DROP, function);
			return result;
		}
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
