/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.mysql.model;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;

/**
 * Model identifiers are raw Schema names; always quote them, including
 * keywords.
 */
public final class MySqlModelSqlBuilder extends MySqlSqlBuilder {
	private static final long serialVersionUID = 1L;

	public MySqlModelSqlBuilder(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected MySqlSqlBuilder appendQuoteName(String name) {
		appendElement(getDialect().quoteIdentifier(name));
		return this;
	}

	@Override
	public MySqlSqlBuilder appendQuoteName(String prefix, String name) {
		appendElement((prefix == null ? "" : prefix) + getDialect().quoteIdentifier(name));
		return this;
	}

	@Override
	protected MySqlSqlBuilder appendQuoteColumnName(String prefix, String name) {
		appendElement((prefix == null ? "" : prefix) + getDialect().quoteIdentifier(name));
		return this;
	}
}
