/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.sql;

import java.util.List;

import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.AbstractSqlBuilder;

/**
 * MERGE TABLE生成クラス
 * 
 * @author satoh
 * 
 */
public class MergeFactory extends AbstractMergeFactory<AbstractSqlBuilder<?>> {

	@Override
	public List<SqlOperation> createSql(final Table table) {
		if (!getDialect().supportsMerge()) {
			throw new UnsupportedOperationException(getDialect() + " has no MERGE statement; table " + table.getName()
					+ " needs INSERT and UPDATE");
		}
		return super.createSql(table);
	}

}
