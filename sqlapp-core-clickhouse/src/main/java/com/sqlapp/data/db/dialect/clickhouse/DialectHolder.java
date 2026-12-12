/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse;

import com.sqlapp.data.db.dialect.Dialect;

/**
 * ClickHouse dialect entry points. Resolve connections for version validation.
 */
public final class DialectHolder {
	private DialectHolder() {
	}

	public static final Dialect clickhouse248 = new ClickHouse(() -> null);
	public static final Dialect defaultDialect = clickhouse248;
}
