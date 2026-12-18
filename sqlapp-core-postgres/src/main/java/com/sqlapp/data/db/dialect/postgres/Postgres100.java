/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-postgres.
 *
 * sqlapp-core-postgres is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-postgres is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-postgres.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.postgres;

import java.util.function.Supplier;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.postgres.metadata.Postgres100CatalogReader;
import com.sqlapp.data.db.dialect.postgres.sql.Postgres100SqlFactoryRegistry;
import com.sqlapp.data.db.metadata.CatalogReader;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;

public class Postgres100 extends Postgres96 {

	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = 1L;

	protected Postgres100(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.Postgres83#registerDataType()
	 */
	@Override
	protected void registerDataType() {
		super.registerDataType();
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.DbDialect#getCatalogReader()
	 */
	@Override
	public CatalogReader getCatalogReader() {
		return new Postgres100CatalogReader(this);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.Dialect#createDbOperationFactory()
	 */
	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new Postgres100SqlFactoryRegistry(this);
	}

	/**
	 * Dialects where partition maintenance is supported. Products built on
	 * PostgreSQL (Aurora, AlloyDB, EDB, YugabyteDB, CockroachDB) are not enabled by
	 * inheritance; each product and version is added here once it is checked, or
	 * enables it in its own dialect with its own checks (YugabyteDB 15).
	 */
	private static final java.util.Set<Class<?>> PARTITION_MAINTENANCE_DIALECTS = java.util.Set.of(Postgres100.class,
			Postgres110.class, Postgres120.class, Postgres130.class, Postgres140.class, Postgres150.class,
			Postgres160.class, Postgres170.class, Postgres180.class, Postgres190.class);

	/**
	 * @return {@code true} when partition maintenance is supported by this product
	 *         and version
	 */
	protected boolean supportsPartitionMaintenance() {
		return PARTITION_MAINTENANCE_DIALECTS.contains(getClass());
	}

	@Override
	public com.sqlapp.data.db.partition.PartitionDdlFactory createPartitionDdlFactory() {
		if (!supportsPartitionMaintenance()) {
			return null;
		}
		return new com.sqlapp.data.db.dialect.postgres.partition.PostgresPartitionDdlFactory(this);
	}

	@Override
	public com.sqlapp.data.db.partition.PartitionInspector createPartitionInspector() {
		if (!supportsPartitionMaintenance()) {
			return null;
		}
		return new com.sqlapp.data.db.dialect.postgres.partition.PostgresPartitionInspector();
	}

	@Override
	public com.sqlapp.data.db.partition.PartitionApplySupport createPartitionApplySupport() {
		if (!supportsPartitionMaintenance()) {
			return null;
		}
		return new com.sqlapp.data.db.dialect.postgres.partition.PostgresPartitionApplySupport();
	}
}
