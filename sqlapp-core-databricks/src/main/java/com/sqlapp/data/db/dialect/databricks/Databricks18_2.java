/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks;

/**
 * Runtime 18.2+ capabilities; also used for SQL Warehouse 2026.46 and later.
 */
public class Databricks18_2 extends Databricks14_1 {
	private static final long serialVersionUID = 1L;

	@Override
	public boolean supportsAutomaticClustering() {
		return true;
	}

	@Override
	public boolean supportsUniqueConstraints() {
		return true;
	}
}
