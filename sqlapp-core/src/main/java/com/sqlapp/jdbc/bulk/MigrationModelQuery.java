/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.util.SqlSplitter.TextType;

/** Select-only model query validation and parameter token handling shared by engines. */
public final class MigrationModelQuery {
	private record Token(String text, int start, int depth, boolean word) {}

	private static final Set<String> WRITES =
			Set.of(
					"INSERT",
					"UPDATE",
					"DELETE",
					"MERGE",
					"EXEC",
					"EXECUTE",
					"CREATE",
					"ALTER",
					"DROP",
					"TRUNCATE",
					"GRANT",
					"DENY",
					"REVOKE",
					"SET",
					"USE",
					"BEGIN",
					"COMMIT",
					"ROLLBACK",
					"WAITFOR");

	private MigrationModelQuery() {}

	public static String select(Dialect dialect, String sql) {
		var parts =
				dialect.createSqlSplitter().parse(sql).stream()
						.filter(p -> p.getTextType() == TextType.SQL)
						.toList();
		if (parts.size() != 1)
			throw new IllegalArgumentException("Model SQL must be one SELECT or WITH query");
		String query = parts.getFirst().getText();
		var tokens = tokens(query);
		if (tokens.isEmpty()
				|| !tokens.getFirst().word()
				|| !Set.of("SELECT", "WITH").contains(tokens.getFirst().text()))
			throw new IllegalArgumentException("Model SQL must be one SELECT or WITH query");
		boolean found = false;
		for (var token : tokens) {
			if (token.depth() == 0 && token.text().equals(";"))
				throw new IllegalArgumentException("Model SQL must contain only one statement");
			if (!token.word() || token.depth() != 0) continue;
			if (token.text().equals("INTO"))
				throw new IllegalArgumentException("Model SELECT must not contain INTO");
			if (WRITES.contains(token.text()))
				throw new IllegalArgumentException(
						"Model SQL must return a SELECT, not execute another statement");
			if (token.text().equals("SELECT")) {
				found = true;
			}
		}
		if (!found) throw new IllegalArgumentException("Model query has no outer SELECT");
		return query;
	}

	public static String stage(Dialect dialect, String sql, String quotedStage) {
		String query = select(dialect, sql);
		for (var token : tokens(query)) {
			if (token.word() && token.depth() == 0 && token.text().equals("SELECT"))
				return query.substring(0, token.start())
						+ "\nINSERT INTO "
						+ quotedStage
						+ "\n"
						+ query.substring(token.start());
		}
		throw new IllegalArgumentException("Model query has no outer SELECT");
	}

	public static String parameterCasts(String sql, List<String> types) {
		var result = new StringBuilder();
		int offset = 0, parameter = 0;
		for (var token : tokens(sql))
			if (token.text().equals("?")) {
				if (parameter == types.size())
					throw new IllegalArgumentException("Unbound Model parameter");
				result.append(sql, offset, token.start())
						.append("CAST(? AS ")
						.append(types.get(parameter++))
						.append(')');
				offset = token.start() + 1;
			}
		if (parameter != types.size())
			throw new IllegalArgumentException("Model parameter count does not match the query");
		return result.append(sql.substring(offset)).toString();
	}

	public static String metadataQuery(String typedSql) {
		var result = new StringBuilder();
		int offset = 0;
		for (var token : tokens(typedSql))
			if (token.text().equals("?")) {
				result.append(typedSql, offset, token.start()).append("NULL");
				offset = token.start() + 1;
			}
		return result.append(typedSql.substring(offset)).toString();
	}

	private static List<Token> tokens(String sql) {
		var tokens = new ArrayList<Token>();
		int depth = 0;
		for (int i = 0; i < sql.length(); ) {
			char c = sql.charAt(i);
			int prefix =
					sql.regionMatches(true, i, "nq'", 0, 3)
							? 3
							: sql.regionMatches(true, i, "q'", 0, 2) ? 2 : 0;
			if (prefix != 0 && i + prefix < sql.length()) {
				char open = sql.charAt(i + prefix);
				char close =
						switch (open) {
							case '[' -> ']';
							case '(' -> ')';
							case '{' -> '}';
							case '<' -> '>';
							default -> open;
						};
				int end = sql.indexOf("" + close + '\'', i + prefix + 1);
				if (end < 0) throw new IllegalArgumentException("Unclosed alternative query quote");
				tokens.add(new Token("", i, depth, false));
				i = end + 2;
				continue;
			}
			if (Character.isWhitespace(c)) {
				i++;
				continue;
			}
			if (c == '-' && i + 1 < sql.length() && sql.charAt(i + 1) == '-') {
				while (i < sql.length() && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') i++;
				continue;
			}
			if (c == '/' && i + 1 < sql.length() && sql.charAt(i + 1) == '*') {
				int nesting = 1;
				i += 2;
				while (i < sql.length() && nesting > 0) {
					if (i + 1 < sql.length() && sql.startsWith("/*", i)) {
						nesting++;
						i += 2;
					} else if (i + 1 < sql.length() && sql.startsWith("*/", i)) {
						nesting--;
						i += 2;
					} else i++;
				}
				if (nesting != 0)
					throw new IllegalArgumentException("Unclosed model query comment");
				continue;
			}
			if (c == '\'' || c == '"' || c == '[') {
				char close = c == '[' ? ']' : c;
				int start = i++;
				boolean ended = false;
				while (i < sql.length()) {
					if (sql.charAt(i++) == close) {
						if (i < sql.length() && sql.charAt(i) == close) i++;
						else {
							ended = true;
							break;
						}
					}
				}
				if (!ended) throw new IllegalArgumentException("Unclosed model query quote");
				tokens.add(new Token("", start, depth, false));
				continue;
			}
			if (c == '(') {
				depth++;
				i++;
				continue;
			}
			if (c == ')') {
				if (--depth < 0) throw new IllegalArgumentException("Unbalanced model query");
				i++;
				continue;
			}
			if (Character.isLetter(c) || c == '_' || c == '@' || c == '#') {
				int start = i++;
				while (i < sql.length()
						&& (Character.isLetterOrDigit(sql.charAt(i))
								|| "_$@#".indexOf(sql.charAt(i)) >= 0)) i++;
				tokens.add(
						new Token(
								sql.substring(start, i).toUpperCase(Locale.ROOT),
								start,
								depth,
								true));
			} else {
				tokens.add(new Token(String.valueOf(c), i++, depth, false));
			}
		}
		if (depth != 0) throw new IllegalArgumentException("Unbalanced model query");
		return tokens;
	}
}
