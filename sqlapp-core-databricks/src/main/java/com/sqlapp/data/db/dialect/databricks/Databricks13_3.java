/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks;

/**
 * Databricks Runtime 13.3+ capabilities, inherited from the nearest supported
 * baseline.
 */
public class Databricks13_3 extends Databricks11_3 {
	private static final long serialVersionUID = 1L;

	@Override
	public boolean supportsClustering() {
		return true;
	}

	@Override
	public boolean supportsKeyConstraints() {
		return true;
	}

	@Override
	protected void registerDataType() {
		super.registerDataType();
		getDbDataTypes().addTimestamp("TIMESTAMP_NTZ", t -> t.setCreateFormat("TIMESTAMP_NTZ")
				.setLiteral("TIMESTAMP_NTZ '", "'").setDefaultPrecision(6).setMaxPrecision(6)
				.setConverter(new com.sqlapp.data.converter.DefaultConverter())
				.setJdbcTypeHandler(new com.sqlapp.data.db.dialect.databricks.util.DatabricksTemporalHandler(
						com.sqlapp.data.db.dialect.databricks.util.DatabricksTemporalHandler.Kind.LOCAL_TIMESTAMP)));
	}
}
