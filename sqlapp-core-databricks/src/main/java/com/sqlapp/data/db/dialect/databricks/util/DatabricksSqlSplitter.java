/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.util;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.util.SqlSplitter;
import com.sqlapp.data.db.dialect.util.SqlTokenizer;

/**
 * Keeps quoted bodies and compound SQL scripts intact, including nested blocks.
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
				int end = literalEnd(sql, start);
				if (end >= 0)
					return end;
				if (word(sql, start, "BEGIN") && blockPrefix(sql, start)) {
					int next = triviaEnd(sql, start + 5);
					if (!word(sql, next, "TRANSACTION") && !word(sql, next, "WORK"))
						return compoundEnd(sql, start);
				}
				return -1;
			}

			@Override
			protected boolean supportsNestedBlockComments() {
				return true;
			}

			private int literalEnd(String sql, int start) {
				char c = sql.charAt(start);
				if (sql.startsWith("$$", start)
						&& (start == 0 || !Character.isJavaIdentifierPart(sql.charAt(start - 1)))) {
					int end = sql.indexOf("$$", start + 2);
					if (end < 0)
						throw new IllegalArgumentException("Unclosed Databricks dollar-quoted body");
					return end + 2;
				}
				if (c == '`')
					return findQuotedTextEnd(sql, start, c, false);
				if (c == '\'' || c == '"') {
					boolean raw = start > 0 && (sql.charAt(start - 1) == 'r' || sql.charAt(start - 1) == 'R')
							&& (start == 1 || !Character.isJavaIdentifierPart(sql.charAt(start - 2)));
					return findQuotedTextEnd(sql, start, c, !raw);
				}
				return -1;
			}

			private boolean word(String sql, int start, String value) {
				int end = start + value.length();
				return start >= 0 && end <= sql.length() && sql.regionMatches(true, start, value, 0, value.length())
						&& (start == 0 || !Character.isJavaIdentifierPart(sql.charAt(start - 1)))
						&& (end == sql.length() || !Character.isJavaIdentifierPart(sql.charAt(end)));
			}

			private int triviaEnd(String sql, int start) {
				int i = start;
				while (i < sql.length()) {
					if (Character.isWhitespace(sql.charAt(i))) {
						i++;
						continue;
					}
					if (sql.startsWith("--", i)) {
						while (i < sql.length() && sql.charAt(i) != '\n' && sql.charAt(i) != '\r')
							i++;
						continue;
					}
					if (!sql.startsWith("/*", i))
						break;
					int depth = 1;
					i += 2;
					while (i < sql.length() && depth > 0) {
						if (sql.startsWith("/*", i)) {
							depth++;
							i += 2;
						} else if (sql.startsWith("*/", i)) {
							depth--;
							i += 2;
						} else
							i++;
					}
					if (depth != 0)
						throw new IllegalArgumentException("Unclosed Databricks block comment");
				}
				return i;
			}

			private boolean pathPart(String sql, int start) {
				int i = start - 1;
				while (i >= 0 && Character.isWhitespace(sql.charAt(i)))
					i--;
				return i >= 0 && (sql.charAt(i) == '.' || sql.charAt(i) == ':');
			}

			private boolean blockPrefix(String sql, int start) {
				StringBuilder prefix = new StringBuilder();
				for (int i = 0; i < start;) {
					int next = triviaEnd(sql, i);
					if (next != i) {
						prefix.append(' ');
						i = next;
						continue;
					}
					int end = literalEnd(sql, i);
					if (end >= 0) {
						prefix.append('?');
						i = end;
						continue;
					}
					char c = sql.charAt(i++);
					if (c == ';')
						prefix.setLength(0);
					else
						prefix.append(c);
				}
				String text = prefix.toString().strip();
				String label = "(?:[\\p{L}_][\\p{L}\\p{N}_]*\\s*:\\s*)?";
				return text.matches("(?is)(?:BEGIN(?:\\s+ATOMIC)?\\b\\s*)?" + label)
						|| text.matches("(?is).*\\b(?:THEN|ELSE|DO|REPEAT)\\b\\s*" + label)
						|| text.matches("(?is)CREATE\\s+(?:OR\\s+REPLACE\\s+)?PROCEDURE\\b.*\\bAS");
			}

			private int compoundEnd(String sql, int start) {
				java.util.Deque<String> blocks = new java.util.ArrayDeque<>();
				for (int i = start; i < sql.length();) {
					int next = triviaEnd(sql, i);
					if (next != i) {
						i = next;
						continue;
					}
					int end = literalEnd(sql, i);
					if (end >= 0) {
						i = end;
						continue;
					}
					if (word(sql, i, "BEGIN") && blockPrefix(sql, i)) {
						blocks.push("BEGIN");
						i += 5;
						continue;
					}
					if (word(sql, i, "CASE") && !pathPart(sql, i)) {
						blocks.push("CASE");
						i += 4;
						continue;
					}
					if (word(sql, i, "END") && !pathPart(sql, i)) {
						int suffix = triviaEnd(sql, i + 3);
						String control = java.util.stream.Stream.of("IF", "LOOP", "WHILE", "REPEAT", "FOR")
								.filter(value -> word(sql, suffix, value)).findFirst().orElse(null);
						if (control != null) {
							i = suffix + control.length();
							continue;
						}
						String block = blocks.pop();
						i += 3;
						if ("CASE".equals(block) && word(sql, suffix, "CASE"))
							i = suffix + 4;
						if (blocks.isEmpty())
							return i;
						continue;
					}
					i++;
				}
				throw new IllegalArgumentException("Unclosed Databricks BEGIN/END compound statement");
			}
		};
	}
}
