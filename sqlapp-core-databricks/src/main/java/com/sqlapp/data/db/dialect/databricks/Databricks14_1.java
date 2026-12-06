/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks;

/**
 * Databricks Runtime 14.1+ capabilities, inherited from the nearest supported
 * baseline.
 */
public class Databricks14_1 extends Databricks13_3 {
	private static final long serialVersionUID = 1L;

	@Override
	public boolean supportsMaterializedViewMetadata() {
		return true;
	}
}
