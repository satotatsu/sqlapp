/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-oracle.
 */
package com.sqlapp.data.db.dialect.oracle;

import java.util.function.Supplier;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.oracle.partition.OraclePartitionApplySupport;
import com.sqlapp.data.db.dialect.oracle.partition.OraclePartitionDdlFactory;
import com.sqlapp.data.db.dialect.oracle.partition.OraclePartitionInspector;
import com.sqlapp.data.db.dialect.oracle.sql.Oracle18cSqlFactoryRegistry;
import com.sqlapp.data.db.partition.PartitionApplySupport;
import com.sqlapp.data.db.partition.PartitionDdlFactory;
import com.sqlapp.data.db.partition.PartitionInspector;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;

/**
 * Oracle Database 18c dialect.
 */
public class Oracle18c extends Oracle12c {

	private static final long serialVersionUID = 1L;

	protected Oracle18c(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	protected Oracle18c(final Supplier<Dialect> nextVersionDialectSupplier, final OracleMaxStringSize maxStringSize) {
		super(nextVersionDialectSupplier, maxStringSize);
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new Oracle18cSqlFactoryRegistry(this);
	}

	@Override
	public PartitionInspector createPartitionInspector() {
		return new OraclePartitionInspector();
	}

	@Override
	public PartitionDdlFactory createPartitionDdlFactory() {
		return new OraclePartitionDdlFactory(this);
	}

	@Override
	public PartitionApplySupport createPartitionApplySupport() {
		return new OraclePartitionApplySupport();
	}
}
