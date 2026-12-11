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
package com.sqlapp.data.db.dialect.hirdb.resolver;

import com.sqlapp.data.db.dialect.hirdb.DialectHolder;
import com.sqlapp.data.db.dialect.resolver.ProductNameDialectResolver;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.hirdb.HiRDB;
import java.util.Map;

/**
 * Version zero allows explicit product-name resolution without JDBC version
 * metadata.
 */
public class HiRDBDialectResolver extends ProductNameDialectResolver {
	/**
	 * Creates this HiRDB component.
	 */
	public HiRDBDialectResolver() {
		super("(?i)\\s*HiRDB(?:\\b.*)?",
				(major, minor, revision) -> major == 0 || major == 10 ? DialectHolder.defaultDialect : null);
	}

	@Override
	public Dialect applyDialectOptions(Dialect dialect, Map<String, String> options) {
		if (dialect instanceof HiRDB hirdb)
			return hirdb.withOptions(options);
		return super.applyDialectOptions(dialect, options);
	}
}
