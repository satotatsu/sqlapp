package com.sqlapp.data.db.dialect.databricks.util;

import java.util.*;

/**
 * Lossless lexical spans for bounded native-DDL relocation, not a SQL parser.
 */
final class DatabricksSqlText {
	record Token(int start, int end, String value, char kind) {
		boolean identifier() {
			return kind == 'w' || kind == '`';
		}

		boolean word(String expected) {
			return kind == 'w' && value.equalsIgnoreCase(expected);
		}
	}

	private DatabricksSqlText() {
	}

	static List<Token> tokens(String sql) {
		List<Token> result = new ArrayList<>();
		for (int i = 0; i < sql.length();) {
			if (Character.isWhitespace(sql.charAt(i))) {
				i++;
				continue;
			}
			if (sql.startsWith("--", i)) {
				while (i < sql.length() && sql.charAt(i) != '\n' && sql.charAt(i) != '\r')
					i++;
				continue;
			}
			if (sql.startsWith("/*", i)) {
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
					throw new IllegalArgumentException("Unclosed SQL comment");
				continue;
			}
			int start = i;
			char c = sql.charAt(i);
			if (sql.startsWith("$$", i)) {
				int end = sql.indexOf("$$", i + 2);
				if (end < 0)
					throw new IllegalArgumentException("Unclosed dollar body");
				i = end + 2;
				result.add(new Token(start, i, sql.substring(start, i), '$'));
				continue;
			}
			if (c == '`' || c == '\'' || c == '"') {
				i = DatabricksDdlParser.quotedEnd(sql, start);
				String value = sql.substring(start + 1, i - 1).replace("" + c + c, "" + c);
				result.add(new Token(start, i, value, c));
				continue;
			}
			if (Character.isJavaIdentifierStart(c)) {
				i++;
				while (i < sql.length() && Character.isJavaIdentifierPart(sql.charAt(i)))
					i++;
				result.add(new Token(start, i, sql.substring(start, i), 'w'));
				continue;
			}
			i++;
			result.add(new Token(start, i, "" + c, c));
		}
		return result;
	}

	static String canonical(String sql) {
		return tokens(sql).stream().map(t -> sql.substring(t.start(), t.end()))
				.collect(java.util.stream.Collectors.joining(" "));
	}
}
