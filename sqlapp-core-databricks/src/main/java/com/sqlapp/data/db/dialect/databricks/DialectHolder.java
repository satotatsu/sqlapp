/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks;

/**
 * Shared baseline instance; engine capabilities are intentionally conservative.
 */
public final class DialectHolder {
	private DialectHolder() {
	}

	public static final Databricks defaultDialect = new Databricks();
	public static final Databricks databricks11_3 = new Databricks11_3();
	public static final Databricks databricks13_3 = new Databricks13_3();
	public static final Databricks databricks14_1 = new Databricks14_1();
	public static final Databricks databricks18_2 = new Databricks18_2();
}
