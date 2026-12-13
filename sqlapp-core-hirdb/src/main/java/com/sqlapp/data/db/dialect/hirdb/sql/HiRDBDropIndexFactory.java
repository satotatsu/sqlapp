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

import java.util.List;
import com.sqlapp.data.db.sql.DropNamedObjectFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.schemas.AbstractNamedObject;
import com.sqlapp.data.schemas.Index;
import com.sqlapp.data.schemas.IndexType;

/**
 * A cluster key belongs to its table and cannot be dropped as an ordinary
 * index.
 */
public class HiRDBDropIndexFactory extends DropNamedObjectFactory {
	/** Creates the factory. */
	public HiRDBDropIndexFactory() {
	}

	@Override
	public List<SqlOperation> createSql(AbstractNamedObject<?> object) {
		if (object instanceof Index index && index.getIndexType() == IndexType.Clustered)
			throw new UnsupportedOperationException("HiRDB CLUSTER KEY cannot be dropped as an ordinary index");
		return super.createSql(object);
	}
}
