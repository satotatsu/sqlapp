/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-postgres.
 *
 * sqlapp-core-postgres is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-postgres is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-postgres.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.postgres.sql;

import java.util.Locale;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import com.sqlapp.data.db.sql.AbstractMergeFactory;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.util.CommonUtils;

public class Postgres150MergeFactory extends AbstractMergeFactory<PostgresSqlBuilder> {

	/**
	 * A VALUES list in USING takes a null or otherwise untyped parameter for text,
	 * which does not convert to the column, so each value states its type: the
	 * column type without length or precision, because an explicit cast to
	 * varchar(5) would cut a longer value silently instead of failing.
	 */
	@Override
	protected String getSourceValueType(final Column column) {
		final DataType dataType = column.getDataType();
		if (dataType == null || dataType == DataType.DOMAIN || column.getDomainName() != null
				|| column.getTypeStructure() != null
				|| dataType.isOther() && CommonUtils.isEmpty(column.getDataTypeName())) {
			return null;
		}
		final PostgresSqlBuilder builder = createSqlBuilder();
		builder.typeDefinition(dataType, column.getDataTypeName(), column.getLength(), column.getScale());
		final String definition = builder.toString().trim();
		String name = definition.contains("\"") ? definition : definition.replaceAll("\\s*\\([^)]*\\)", "");
		if (column.getArrayDimension() > 0) {
			while (name.endsWith("[]")) {
				name = name.substring(0, name.length() - 2).trim();
			}
		}
		final String type = switch (name.toUpperCase(Locale.ROOT)) {
		case "" -> null;
		case "CHAR", "CHARACTER" -> "BPCHAR";
		case "BIT" -> "VARBIT";
		case "SMALLSERIAL" -> "SMALLINT";
		case "SERIAL" -> "INTEGER";
		case "BIGSERIAL" -> "BIGINT";
		default -> name;
		};
		return type == null ? null : type + "[]".repeat(column.getArrayDimension());
	}

}
