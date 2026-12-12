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
import com.sqlapp.data.schemas.UniqueConstraint;
import com.sqlapp.util.AbstractSqlBuilder;

/** HiRDB drops the primary key without specifying its backing index name. */
public class HiRDBDropPrimaryKeyFactory extends SimpleSqlFactory<UniqueConstraint, AbstractSqlBuilder<?>> {
	/** Creates the HiRDB primary-key drop factory. */
	public HiRDBDropPrimaryKeyFactory() {
	}

	@Override
	public List<SqlOperation> createSql(UniqueConstraint key) {
		if (key.getIndexType() == com.sqlapp.data.schemas.IndexType.Clustered)
			throw new UnsupportedOperationException("HiRDB PRIMARY CLUSTER KEY cannot be dropped independently");
		if (!key.isPrimaryKey())
			throw new UnsupportedOperationException("HiRDB DROP UNIQUE CONSTRAINT is not supported");
		if (key.getTable() == null)
			throw new IllegalArgumentException("HiRDB DROP PRIMARY KEY requires an owning table");
		if (key.getTable().getTableType() == com.sqlapp.data.schemas.Table.TableType.Temporary)
			throw new UnsupportedOperationException("HiRDB temporary primary keys cannot be dropped independently");
		var builder = createSqlBuilder();
		builder._add("ALTER TABLE ").name(key.getTable(), getOptions().isDecorateSchemaName())
				._add(" DROP PRIMARY KEY");
		List<SqlOperation> result = new ArrayList<>();
		addSql(result, builder, SqlType.DROP, key);
		return result;
	}
}
