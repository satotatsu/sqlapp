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
import com.sqlapp.data.schemas.*;
import com.sqlapp.util.AbstractSqlBuilder;

/**
 * Creates modeled attribute types or replays complete reconstructed type
 * definitions.
 */
public class HiRDBCreateTypeFactory extends SimpleSqlFactory<Type, AbstractSqlBuilder<?>> {
	/** Creates the SQL factory. */
	public HiRDBCreateTypeFactory() {
	}

	private String visibility(String value) {
		if (value == null)
			return "PRIVATE";
		if (!Set.of("PRIVATE", "PUBLIC", "PROTECTED").contains(value))
			throw new IllegalArgumentException("Invalid HiRDB UDT visibility: " + value);
		return value;
	}

	@Override
	public List<SqlOperation> createSql(Type type) {
		if (!type.getDefinition().isEmpty()) {
			var factory = new HiRDBDefinitionFactory();
			factory.setDialect(getDialect());
			return factory.createSql(type);
		}
		if (type.getSpecifics().containsKey("hirdb.SOURCE_NAME") || type.getRemarks() != null)
			throw new UnsupportedOperationException("HiRDB inherited/commented UDT generation is not implemented");
		var b = createSqlBuilder();
		b._add("CREATE TYPE ").name(type, getOptions().isDecorateSchemaName())._add(" CONSTRUCTOR ")
				._add(visibility(type.getSpecifics().get("hirdb.CONSTRUCTOR_VISIBILITY")));
		if (!type.getColumns().isEmpty()) {
			b._add(" (");
			int i = 0;
			for (var column : type.getColumns()) {
				if (column.getRemarks() != null || column.isNotNull() || column.isIdentity()
						|| column.getArrayDimension() != 0 || column.getDefaultValue() != null
						|| column.getCharacterSet() != null || column.getFormula() != null
						|| column.getDataType() == com.sqlapp.data.db.datatype.DataType.BLOB
						|| column.getCheck() != null || column.getCollation() != null
						|| column.getTypeStructure() != null)
					throw new UnsupportedOperationException("Unsupported HiRDB UDT attribute qualifiers");
				String split = column.getSpecifics().get("hirdb.NO_SPLIT");
				if (split != null && !"Y".equals(split))
					throw new IllegalArgumentException("hirdb.NO_SPLIT must be Y");
				b.comma(i++ > 0)._add(visibility(column.getSpecifics().get("hirdb.ENCAPSULATION_LEVEL"))).space()
						.name(column).space();
				var scalar = new Column(column.getName()).setDataType(column.getDataType())
						.setDataTypeName(column.getDataTypeName()).setLength(column.getLength())
						.setScale(column.getScale());
				scalar.getSpecifics().putAll(column.getSpecifics());
				HiRDBSqlSupport.validateType(scalar);
				HiRDBSqlSupport.addType(scalar, b);
				if ("Y".equals(column.getSpecifics().get("hirdb.NO_SPLIT")))
					b._add(" NO SPLIT");
			}
			b._add(")");
		}
		List<SqlOperation> result = new ArrayList<>();
		addSql(result, b, SqlType.CREATE, type);
		return result;
	}
}
