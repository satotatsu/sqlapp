/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks;

/**
 * Databricks Runtime 11.3+ capabilities, inherited from the nearest supported
 * baseline.
 */
public class Databricks11_3 extends Databricks {
	private static final long serialVersionUID = 1L;

	@Override
	public boolean supportsConstraintMetadata() {
		return true;
	}
}
