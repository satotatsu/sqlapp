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
package com.sqlapp.data.db.dialect.hirdb.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.metadata.*;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.ProductVersionInfo;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.View;
import com.sqlapp.jdbc.ExResultSet;
import com.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * Concatenates source fragments without trimming whitespace or adding
 * separators.
 */
public class HiRDBViewReader extends ViewReader {
	/**
	 * Creates this HiRDB component.
	 * 
	 * @param dialect owning dialect
	 */
	public HiRDBViewReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Table> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		Map<List<String>, View> views = new LinkedHashMap<>();
		Map<List<String>, StringBuilder> sources = new LinkedHashMap<>();
		Map<List<String>, Integer> orders = new HashMap<>();
		execute(connection, getSqlNodeCache().getString("views.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String schema = getString(rs, "VIEW_SCHEMA"), name = getString(rs, "VIEW_NAME");
				if (getReaderOptions().isExcludeSystemObjects() && "MASTER".equals(schema))
					return;
				List<String> key = List.of(schema, name);
				int expected = orders.getOrDefault(key, 0) + 1;
				if (rs.getInt("SOURCE_ORDER") != expected)
					throw new SQLException("HiRDB view source fragment missing: " + key);
				orders.put(key, expected);
				View view = views.computeIfAbsent(key, k -> {
					View v = new View(name);
					v.setSchemaName(schema);
					return v;
				});
				String fragment = rs.getString("VIEW_DEFINITION");
				if (fragment == null)
					throw new SQLException("Missing HiRDB view source: " + name);
				sources.computeIfAbsent(key, k -> new StringBuilder()).append(fragment);
			}
		});
		sources.forEach((key, text) -> {
			if (!text.toString().stripLeading().toUpperCase(Locale.ROOT)
					.matches("(?s)CREATE\\s+(?:PUBLIC\\s+)?VIEW\\b.*"))
				throw new IllegalStateException("HiRDB view source is not complete CREATE VIEW DDL: " + key);
			views.get(key).setDefinition(text.toString());
		});
		return new ArrayList<>(views.values());
	}

	@Override
	protected ColumnReader newColumnReader() {
		return new HiRDBColumnReader(getDialect());
	}

	@Override
	protected IndexReader newIndexReader() {
		return null;
	}

	@Override
	protected ExcludeConstraintReader newExcludeConstraintReader() {
		return null;
	}
}
