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
import com.sqlapp.data.schemas.IndexType;
import com.sqlapp.util.AbstractSqlBuilder;

/** Generates basic HiRDB B-tree indexes. */
public class HiRDBCreateIndexFactory extends CreateIndexFactory {
	/** Creates the HiRDB SQL factory. */
	public HiRDBCreateIndexFactory() {
	}

	@Override
	public void addCreateObject(Index index, AbstractSqlBuilder<?> builder) {
		if (index.getIndexType() == IndexType.Xml) {
			if (getOptions().isCreateIfNotExists() || index.isUnique() || index.getWhere() != null
					|| !index.getIncludes().isEmpty() || index.getColumns().size() != 1
					|| index.getColumns().getFirst().getOrder() == com.sqlapp.data.schemas.Order.Desc)
				throw new IllegalArgumentException(
						"HiRDB IXXML requires one ascending column without UNIQUE/INCLUDE/WHERE");
			String owner = index.getSpecifics().getOrDefault("hirdb.INDEX_TYPE_OWNER", "MASTER");
			String type = index.getSpecifics().getOrDefault("hirdb.INDEX_TYPE_NAME", "IXXML");
			if (!"MASTER".equals(owner) || !"IXXML".equals(type))
				throw new UnsupportedOperationException("HiRDB XML index type must be MASTER.IXXML");
			if (index.getTableSpaceName() == null)
				throw new IllegalArgumentException("Set the IXXML index tableSpaceName to its LOB RD area");
			builder._add("CREATE INDEX ").name(index, getOptions().isDecorateSchemaName())._add(" USING TYPE ")
					.name(owner)._add(".").name(type)._add(" ON ")
					.name(index.getTable(), getOptions().isDecorateSchemaName())._add(" (")
					.name(index.getColumns().getFirst().getName())._add(") IN ").name(index.getTableSpaceName());
			String options = index.getSpecifics().get("hirdb.PLUGIN_DESCRIPTION");
			if (options != null)
				builder._add(" PLUGIN '")._add(options.replace("'", "''"))._add("'");
			return;
		}
		if (getOptions().isCreateIfNotExists() || index.getWhere() != null || index.getIndexType() != null)
			throw new UnsupportedOperationException("HiRDB supports only basic B-tree indexes in this dialect");
		if (index.getColumns().isEmpty())
			throw new IllegalArgumentException("HiRDB index requires columns");
		super.addCreateObject(index, builder);
		if (index.getTableSpaceName() != null)
			builder._add(" IN ").name(index.getTableSpaceName());
	}
}
