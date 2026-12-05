/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.util;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.util.SqlSplitter;
import com.sqlapp.data.db.dialect.util.SqlTokenizer;

/** Keeps semicolons within backslash-escaped strings and identifiers opaque. */
public class ClickHouseSqlSplitter extends SqlSplitter {
	public ClickHouseSqlSplitter(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SqlTokenizer createSqlTokenizer(final String input) {
		return new NativeTokenizer(input);
	}

	/**
	 * Rewrites only JDBC placeholders, never question marks in quoted
	 * text/comments.
	 */
	public static String bindExpressions(String input, java.util.List<String> expressions) {
		return new NativeTokenizer(input).bind(input, expressions);
	}

	private static final class NativeTokenizer extends SqlTokenizer {
		NativeTokenizer(String input) {
			super(input);
		}

		@Override
		protected int getQuotedTextEnd(final String sql, final int start) {
			char c = sql.charAt(start);
			if (c == '\'' || c == '`' || c == '"')
				return findQuotedTextEnd(sql, start, c, true);
			return super.getQuotedTextEnd(sql, start);
		}

		@Override
		protected boolean isLineCommentStart(String sql, int position) {
			return sql.charAt(position) == '#' || super.isLineCommentStart(sql, position);
		}

		@Override
		protected boolean isLineComment(String text) {
			return text.stripLeading().startsWith("#") || super.isLineComment(text);
		}

		String bind(String input, java.util.List<String> expressions) {
			StringBuilder result = new StringBuilder();
			int parameter = 0;
			for (int i = 0; i < input.length();) {
				TextMarker marker = getTextMarker(i);
				if (marker != null) {
					result.append(input, i, marker.getEnd());
					i = marker.getEnd();
				} else if (input.charAt(i) == '?') {
					if (parameter >= expressions.size())
						throw new IllegalArgumentException(
								"Unbound ClickHouse model parameter; use named comment-template parameters");
					result.append(expressions.get(parameter++));
					i++;
				} else
					result.append(input.charAt(i++));
			}
			if (parameter != expressions.size())
				throw new IllegalArgumentException("ClickHouse model parameter count differs from SQL placeholders");
			return result.toString();
		}
	}
}
