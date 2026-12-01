/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.util;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.util.SqlSplitter;
import com.sqlapp.data.db.dialect.util.SqlTokenizer;

/**
 * Keeps regular/raw string literals and doubled-backtick identifiers intact.
 */
public class DatabricksSqlSplitter extends SqlSplitter {
	public DatabricksSqlSplitter(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SqlTokenizer createSqlTokenizer(final String input) {
		return new SqlTokenizer(input) {
			@Override
			protected int getQuotedTextEnd(final String sql, final int start) {
				char c = sql.charAt(start);
				if (c == '`')
					return findQuotedTextEnd(sql, start, c, false);
				if (c == '\'' || c == '"') {
					boolean raw = start > 0 && (sql.charAt(start - 1) == 'r' || sql.charAt(start - 1) == 'R')
							&& (start == 1 || !Character.isJavaIdentifierPart(sql.charAt(start - 2)));
					return findQuotedTextEnd(sql, start, c, !raw);
				}
				return super.getQuotedTextEnd(sql, start);
			}
		};
	}
}
