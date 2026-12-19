/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-sqlserver.
 *
 * sqlapp-core-sqlserver is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-sqlserver is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-sqlserver.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.sqlserver;

import java.util.function.Supplier;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.sqlserver.util.SqlServer2016Sp1SqlBuilder;

/**
 * SQL Server2012
 * 
 * @author satoh
 * 
 */
public class SqlServer2016Sp1 extends SqlServer2016 {
	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = -5159109543650111841L;

	protected SqlServer2016Sp1(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	@Override
	public SqlServer2016Sp1SqlBuilder createSqlBuilder() {
		return new SqlServer2016Sp1SqlBuilder(this);
	}

	@Override
	public com.sqlapp.data.db.partition.PartitionDdlFactory createPartitionDdlFactory() {
		return new com.sqlapp.data.db.dialect.sqlserver.partition.SqlServerPartitionDdlFactory(this);
	}

	@Override
	public com.sqlapp.data.db.partition.PartitionInspector createPartitionInspector() {
		return new com.sqlapp.data.db.dialect.sqlserver.partition.SqlServerPartitionInspector();
	}

	@Override
	public com.sqlapp.data.db.partition.PartitionApplySupport createPartitionApplySupport() {
		return new com.sqlapp.data.db.dialect.sqlserver.partition.SqlServerPartitionApplySupport();
	}

}
