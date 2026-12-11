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
import com.sqlapp.data.schemas.AbstractNamedObject;
import com.sqlapp.util.AbstractSqlBuilder;

/**
 * Replays complete executable CREATE source, preserving argument/body/trigger
 * semantics together.
 */
public class HiRDBDefinitionFactory extends SimpleSqlFactory<AbstractNamedObject<?>, AbstractSqlBuilder<?>> {
	/** Creates the factory. */
	public HiRDBDefinitionFactory() {
	}

	@Override
	public List<SqlOperation> createSql(AbstractNamedObject<?> object) {
		String kind = object.getClass().getSimpleName().toUpperCase(java.util.Locale.ROOT);
		String text = object.getDefinition() == null ? "" : String.join("\n", object.getDefinition());
		if (!text.matches("(?is)\\s*CREATE\\s+(?:PUBLIC\\s+)?" + kind + "\\b.*"))
			throw new IllegalArgumentException("HiRDB " + kind + " requires a complete CREATE definition");
		if ("N".equals(object.getSpecifics().get("hirdb.VALID")))
			throw new UnsupportedOperationException(
					"Cannot silently recreate an invalid HiRDB object as valid: " + object.getName());
		var builder = createSqlBuilder();
		builder._add(text);
		List<SqlOperation> result = new ArrayList<>();
		addSql(result, builder, SqlType.CREATE, object);
		return result;
	}
}
