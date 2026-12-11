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

import com.sqlapp.data.db.sql.CreateIndexFactory;
import com.sqlapp.data.schemas.Index;
import com.sqlapp.util.AbstractSqlBuilder;

/** Generates basic HiRDB B-tree indexes. */
public class HiRDBCreateIndexFactory extends CreateIndexFactory {
	/** Creates the HiRDB SQL factory. */
	public HiRDBCreateIndexFactory() {
	}

	@Override
	public void addCreateObject(Index index, AbstractSqlBuilder<?> builder) {
		if (getOptions().isCreateIfNotExists() || index.getWhere() != null || index.getIndexType() != null)
			throw new UnsupportedOperationException("HiRDB supports only basic B-tree indexes in this dialect");
		if (index.getColumns().isEmpty())
			throw new IllegalArgumentException("HiRDB index requires columns");
		super.addCreateObject(index, builder);
		if (index.getTableSpaceName() != null)
			builder._add(" IN ").name(index.getTableSpaceName());
	}
}
