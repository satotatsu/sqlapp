/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.util;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.util.SqlSplitter;
import com.sqlapp.data.db.dialect.util.SqlTokenizer;

/** Keeps semicolons within backslash-escaped strings and identifiers opaque. */
public class ClickHouseSqlSplitter extends SqlSplitter {
	public ClickHouseSqlSplitter(Dialect dialect) { super(dialect); }
	@Override protected SqlTokenizer createSqlTokenizer(final String input) {
		return new SqlTokenizer(input) {
			@Override protected int getQuotedTextEnd(final String sql, final int start) {
				char c = sql.charAt(start);
				if (c == '\'' || c == '`' || c == '"') return findQuotedTextEnd(sql, start, c, true);
				return super.getQuotedTextEnd(sql, start);
			}
		};
	}
}
