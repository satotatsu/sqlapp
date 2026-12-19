/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.sql.count;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Converts an evaluated single read query into a query returning its row
 * count.
 * <p>
 * The query is wrapped in a derived table so that projection, DISTINCT,
 * grouping, HAVING, joins and set operations keep their cardinality. Only an
 * outer ORDER BY that is irrelevant to cardinality and carries no bind
 * parameters is removed. Structures that could change cardinality, have side
 * effects or are not yet verified are refused with
 * {@link UnsupportedCountSqlException}. The conversion is lexical and
 * structural: literals, quoted identifiers, comments and parentheses are
 * recognized; no regular expression strips clauses.
 * </p>
 * <p>
 * Parameter markers are never added, removed or reordered, so the source bind
 * list applies unchanged to the converted SQL.
 * </p>
 */
public final class CountSqlConverter {

	private static final Set<String> SET_OPERATORS = Set.of("UNION", "INTERSECT", "EXCEPT", "MINUS");

	private static final Set<String> ROW_LIMIT_KEYWORDS = Set.of("LIMIT", "OFFSET", "FETCH", "TOP", "ROWNUM");

	/** Reserved words that end an expression and are never an implicit alias. */
	private static final Set<String> EXPRESSION_ENDS = Set.of("END", "NULL", "TRUE", "FALSE");

	/** Operators whose last operand is not an implicit alias. */
	private static final Set<String> OPERATORS = Set.of("AND", "OR", "NOT", "IS", "LIKE", "BETWEEN", "COLLATE");

	private static final Set<String> SELECT_MODIFIERS = Set.of("DISTINCT", "ALL", "DISTINCTROW", "UNIQUE");

	private CountSqlConverter() {
	}

	/**
	 * Converts the evaluated SQL.
	 *
	 * @param sql    evaluated SQL with JDBC parameter markers
	 * @param syntax dialect syntax; null means the dialect is unsupported
	 * @return the conversion
	 * @throws UnsupportedCountSqlException when the structure is refused
	 */
	public static CountSqlConversion convert(final String sql, final CountSqlSyntax syntax) {
		if (syntax == null) {
			throw new UnsupportedCountSqlException(UnsupportedCountStructure.UNSUPPORTED_DIALECT, null);
		}
		Objects.requireNonNull(sql, "sql");
		final List<Token> tokens = new Lexer(sql, syntax).tokenize();
		final List<String> diagnostics = new ArrayList<>();
		final List<Token> significant = significantTokens(tokens);
		if (significant.isEmpty()) {
			throw new UnsupportedCountSqlException(UnsupportedCountStructure.EMPTY_SQL, null);
		}
		for (final Token token : tokens) {
			if (token.type == TokenType.COMMENT && token.text.startsWith("/*+")) {
				throw new UnsupportedCountSqlException(UnsupportedCountStructure.HINT, token.text);
			}
		}
		// Remove one recognized final statement terminator.
		int end = significant.size();
		final Token last = significant.get(end - 1);
		int bodyEndOffset = sql.length();
		if (last.isSymbol(';') && last.depth == 0) {
			end--;
			bodyEndOffset = last.start;
			diagnostics.add("Removed the final statement terminator.");
			if (end == 0) {
				throw new UnsupportedCountSqlException(UnsupportedCountStructure.EMPTY_SQL, null);
			}
		}
		final List<Token> body = significant.subList(0, end);
		final Token first = body.get(0);
		if (first.isWord("WITH")) {
			throw new UnsupportedCountSqlException(UnsupportedCountStructure.COMMON_TABLE_EXPRESSION, null);
		}
		if (!(first.isWord("SELECT") || first.isSymbol('('))) {
			throw new UnsupportedCountSqlException(UnsupportedCountStructure.NOT_A_QUERY, first.text);
		}
		if (first.isSymbol('(')) {
			final Token inner = firstWordAfterParentheses(body);
			if (inner != null && inner.isWord("WITH")) {
				throw new UnsupportedCountSqlException(UnsupportedCountStructure.COMMON_TABLE_EXPRESSION, null);
			}
			if (inner == null || !inner.isWord("SELECT")) {
				throw new UnsupportedCountSqlException(UnsupportedCountStructure.NOT_A_QUERY,
						inner == null ? null : inner.text);
			}
		}
		boolean rowLimited = false;
		int orderByIndex = -1;
		for (int i = 0; i < body.size(); i++) {
			final Token token = body.get(i);
			if (token.depth != 0) {
				continue;
			}
			if (token.isSymbol(';')) {
				throw new UnsupportedCountSqlException(UnsupportedCountStructure.MULTIPLE_STATEMENTS, null);
			}
			if (token.type != TokenType.WORD) {
				continue;
			}
			final String word = token.upper;
			switch (word) {
			case "INTO":
				throw new UnsupportedCountSqlException(UnsupportedCountStructure.SELECT_INTO, null);
			case "FOR":
				throw new UnsupportedCountSqlException(UnsupportedCountStructure.LOCKING_OR_FOR_CLAUSE,
						describe(body, i));
			case "LOCK":
				throw new UnsupportedCountSqlException(UnsupportedCountStructure.LOCKING_OR_FOR_CLAUSE,
						describe(body, i));
			case "OPTION":
				throw new UnsupportedCountSqlException(UnsupportedCountStructure.HINT, describe(body, i));
			case "RETURNING":
			case "OUTPUT":
				throw new UnsupportedCountSqlException(UnsupportedCountStructure.OUTPUT_CLAUSE, word);
			default:
				break;
			}
			if (ROW_LIMIT_KEYWORDS.contains(word)) {
				rowLimited = true;
			} else if (SET_OPERATORS.contains(word)) {
				if (orderByIndex >= 0) {
					throw new UnsupportedCountSqlException(UnsupportedCountStructure.AMBIGUOUS_ORDER_BY, null);
				}
			} else if ("ORDER".equals(word) && i + 1 < body.size() && body.get(i + 1).isWord("BY")
					&& body.get(i + 1).depth == 0) {
				if (orderByIndex >= 0) {
					throw new UnsupportedCountSqlException(UnsupportedCountStructure.AMBIGUOUS_ORDER_BY, null);
				}
				orderByIndex = i;
			}
		}
		if (first.isWord("SELECT")) {
			checkProjection(body, syntax);
		}
		String bodySql = sql.substring(significant.get(0).start, bodyEndOffset).strip();
		CountSqlStrategy strategy = CountSqlStrategy.DERIVED_TABLE;
		if (orderByIndex >= 0) {
			final int orderEnd = orderByEnd(body, orderByIndex);
			final boolean hasBinds = containsParameterMarker(body, orderByIndex, orderEnd);
			if (rowLimited) {
				strategy = CountSqlStrategy.DERIVED_TABLE_ORDER_BY_RETAINED;
				diagnostics.add("Retained the outer ORDER BY because row limiting depends on it.");
			} else if (hasBinds) {
				if (!syntax.isOrderByAllowedInDerivedTable()) {
					throw new UnsupportedCountSqlException(UnsupportedCountStructure.ORDER_BY_NOT_REMOVABLE, null);
				}
				strategy = CountSqlStrategy.DERIVED_TABLE_ORDER_BY_RETAINED;
				diagnostics.add("Retained the outer ORDER BY because it contains bind parameters.");
			} else {
				// Without row limiting the ORDER BY extends to the end of the statement.
				bodySql = sql.substring(significant.get(0).start, body.get(orderByIndex).start).strip();
				strategy = CountSqlStrategy.DERIVED_TABLE_ORDER_BY_REMOVED;
				diagnostics.add("Removed the outer ORDER BY because it does not affect the row count.");
			}
		}
		return new CountSqlConversion(syntax.wrap(bodySql), strategy, syntax, diagnostics);
	}

	private static Token firstWordAfterParentheses(final List<Token> body) {
		for (final Token token : body) {
			if (token.isSymbol('(')) {
				continue;
			}
			return token.type == TokenType.WORD ? token : null;
		}
		return null;
	}

	private static String describe(final List<Token> body, final int index) {
		final StringBuilder builder = new StringBuilder(body.get(index).text);
		if (index + 1 < body.size()) {
			builder.append(' ').append(body.get(index + 1).text);
		}
		return builder.toString();
	}

	/** Returns the index of the first token after the ORDER BY clause. */
	private static int orderByEnd(final List<Token> body, final int orderByIndex) {
		for (int i = orderByIndex + 2; i < body.size(); i++) {
			final Token token = body.get(i);
			if (token.depth == 0 && token.type == TokenType.WORD && ROW_LIMIT_KEYWORDS.contains(token.upper)) {
				return i;
			}
		}
		return body.size();
	}

	private static boolean containsParameterMarker(final List<Token> body, final int from, final int to) {
		for (int i = from; i < to; i++) {
			if (body.get(i).isSymbol('?')) {
				return true;
			}
		}
		return false;
	}

	private static void checkProjection(final List<Token> body, final CountSqlSyntax syntax) {
		int index = 1;
		while (index < body.size()) {
			final Token token = body.get(index);
			if (token.depth == 0 && token.type == TokenType.WORD && SELECT_MODIFIERS.contains(token.upper)) {
				index++;
				if (token.isWord("DISTINCT") && index < body.size() && body.get(index).isWord("ON")) {
					// PostgreSQL DISTINCT ON (...): skip the parenthesized list.
					index = skipParentheses(body, index + 1);
				}
			} else if (token.depth == 0 && token.isWord("TOP")) {
				index = skipTop(body, index + 1);
			} else {
				break;
			}
		}
		final List<List<Token>> items = new ArrayList<>();
		List<Token> current = new ArrayList<>();
		for (; index < body.size(); index++) {
			final Token token = body.get(index);
			if (token.depth == 0 && token.type == TokenType.WORD
					&& ("FROM".equals(token.upper) || SET_OPERATORS.contains(token.upper)
							|| "WHERE".equals(token.upper) || "ORDER".equals(token.upper)
							|| "GROUP".equals(token.upper) || "LIMIT".equals(token.upper))) {
				break;
			}
			if (token.depth == 0 && token.isSymbol(',')) {
				items.add(current);
				current = new ArrayList<>();
			} else {
				current.add(token);
			}
		}
		items.add(current);
		final Set<String> names = new HashSet<>();
		for (final List<Token> item : items) {
			if (item.isEmpty()) {
				continue;
			}
			final String name = columnName(item);
			if (name == null) {
				if (!syntax.isUnnamedColumnsAllowed()) {
					throw new UnsupportedCountSqlException(UnsupportedCountStructure.UNNAMED_COLUMN,
							joinText(item));
				}
				continue;
			}
			if ("*".equals(name)) {
				continue;
			}
			if (!names.add(name) && !syntax.isDuplicateColumnNamesAllowed()) {
				throw new UnsupportedCountSqlException(UnsupportedCountStructure.DUPLICATE_COLUMN, name);
			}
		}
	}

	private static int skipParentheses(final List<Token> body, final int index) {
		if (index >= body.size() || !body.get(index).isSymbol('(')) {
			return index;
		}
		final int depth = body.get(index).depth;
		for (int i = index + 1; i < body.size(); i++) {
			if (body.get(i).isSymbol(')') && body.get(i).depth == depth) {
				return i + 1;
			}
		}
		return body.size();
	}

	private static int skipTop(final List<Token> body, int index) {
		if (index < body.size() && body.get(index).isSymbol('(')) {
			index = skipParentheses(body, index);
		} else if (index < body.size()) {
			index++;
		}
		while (index < body.size() && body.get(index).type == TokenType.WORD
				&& ("PERCENT".equals(body.get(index).upper) || "WITH".equals(body.get(index).upper)
						|| "TIES".equals(body.get(index).upper))) {
			index++;
		}
		return index;
	}

	/**
	 * Returns the output column name of a projection item, "*" for a wildcard,
	 * or null when the item is an unnamed expression.
	 */
	private static String columnName(final List<Token> item) {
		final Token last = item.get(item.size() - 1);
		if (last.isSymbol('*')) {
			return "*";
		}
		if (last.type != TokenType.WORD && last.type != TokenType.QUOTED_IDENTIFIER) {
			return null;
		}
		if (item.size() == 1) {
			return last.type == TokenType.WORD && EXPRESSION_ENDS.contains(last.upper) ? null : normalizedName(last);
		}
		final Token previous = item.get(item.size() - 2);
		if (previous.isWord("AS")) {
			return normalizedName(last);
		}
		if (previous.isSymbol('.')) {
			// Qualified column reference such as t.col or s.t.col.
			for (int i = item.size() - 2; i >= 0; i--) {
				final Token token = item.get(i);
				final boolean expectDot = (item.size() - 1 - i) % 2 == 1;
				if (expectDot ? !token.isSymbol('.')
						: !(token.type == TokenType.WORD || token.type == TokenType.QUOTED_IDENTIFIER)) {
					return null;
				}
			}
			return normalizedName(last);
		}
		if (last.type == TokenType.WORD && EXPRESSION_ENDS.contains(last.upper)
				|| previous.type == TokenType.WORD && OPERATORS.contains(previous.upper)) {
			return null;
		}
		if (previous.isSymbol(')') || previous.type == TokenType.WORD || previous.type == TokenType.QUOTED_IDENTIFIER
				|| previous.type == TokenType.STRING || previous.type == TokenType.NUMBER) {
			// Implicit alias: expression followed by an identifier.
			return normalizedName(last);
		}
		return null;
	}

	private static String normalizedName(final Token token) {
		if (token.type == TokenType.QUOTED_IDENTIFIER) {
			return token.text.substring(1, token.text.length() - 1);
		}
		return token.upper;
	}

	private static String joinText(final List<Token> item) {
		final StringBuilder builder = new StringBuilder();
		for (final Token token : item) {
			if (builder.length() > 0) {
				builder.append(' ');
			}
			builder.append(token.text);
		}
		return builder.toString();
	}

	private static List<Token> significantTokens(final List<Token> tokens) {
		final List<Token> result = new ArrayList<>();
		for (final Token token : tokens) {
			if (token.type != TokenType.WHITESPACE && token.type != TokenType.COMMENT) {
				result.add(token);
			}
		}
		return result;
	}

	enum TokenType {
		WORD, QUOTED_IDENTIFIER, STRING, NUMBER, SYMBOL, COMMENT, WHITESPACE
	}

	static final class Token {
		final TokenType type;
		final String text;
		final String upper;
		final int start;
		final int depth;

		Token(final TokenType type, final String text, final int start, final int depth) {
			this.type = type;
			this.text = text;
			this.upper = type == TokenType.WORD ? text.toUpperCase(Locale.ROOT) : text;
			this.start = start;
			this.depth = depth;
		}

		boolean isWord(final String word) {
			return type == TokenType.WORD && upper.equals(word);
		}

		boolean isSymbol(final char c) {
			return type == TokenType.SYMBOL && text.length() == 1 && text.charAt(0) == c;
		}

		@Override
		public String toString() {
			return type + ":" + text + "@" + depth;
		}
	}

	static final class Lexer {
		private final String sql;
		private final CountSqlSyntax syntax;
		private int pos;
		private int depth;
		private final List<Token> tokens = new ArrayList<>();

		Lexer(final String sql, final CountSqlSyntax syntax) {
			this.sql = sql;
			this.syntax = syntax;
		}

		List<Token> tokenize() {
			final int length = sql.length();
			while (pos < length) {
				final char c = sql.charAt(pos);
				final int start = pos;
				if (Character.isWhitespace(c)) {
					while (pos < length && Character.isWhitespace(sql.charAt(pos))) {
						pos++;
					}
					add(TokenType.WHITESPACE, start, depth);
				} else if (c == '-' && peek(1) == '-' || c == '#' && syntax.isHashLineComments()) {
					while (pos < length && sql.charAt(pos) != '\n' && sql.charAt(pos) != '\r') {
						pos++;
					}
					add(TokenType.COMMENT, start, depth);
				} else if (c == '/' && peek(1) == '*') {
					blockComment();
					add(TokenType.COMMENT, start, depth);
				} else if (c == '\'') {
					quoted('\'', syntax.isBackslashEscapes());
					add(TokenType.STRING, start, depth);
				} else if ((c == 'E' || c == 'e') && peek(1) == '\'' && syntax.isDollarQuotedStrings()) {
					// PostgreSQL escape string constant.
					pos++;
					quoted('\'', true);
					add(TokenType.STRING, start, depth);
				} else if ((c == 'N' || c == 'n' || c == 'X' || c == 'x' || c == 'B' || c == 'b')
						&& peek(1) == '\'') {
					pos++;
					quoted('\'', syntax.isBackslashEscapes());
					add(TokenType.STRING, start, depth);
				} else if ((c == 'q' || c == 'Q') && peek(1) == '\'' && syntax.isAlternativeQuoting()) {
					alternativeQuoted();
					add(TokenType.STRING, start, depth);
				} else if ((c == 'N' || c == 'n') && (peek(1) == 'q' || peek(1) == 'Q') && peek(2) == '\''
						&& syntax.isAlternativeQuoting()) {
					pos++;
					alternativeQuoted();
					add(TokenType.STRING, start, depth);
				} else if (c == '"') {
					quoted('"', false);
					add(TokenType.QUOTED_IDENTIFIER, start, depth);
				} else if (c == '`' && syntax.isBacktickQuotedIdentifiers()) {
					quoted('`', false);
					add(TokenType.QUOTED_IDENTIFIER, start, depth);
				} else if (c == '[' && syntax.isBracketQuotedIdentifiers()) {
					quoted(']', false);
					add(TokenType.QUOTED_IDENTIFIER, start, depth);
				} else if (c == '$' && syntax.isDollarQuotedStrings() && dollarQuoted()) {
					add(TokenType.STRING, start, depth);
				} else if (Character.isDigit(c) || c == '.' && Character.isDigit(peek(1))) {
					while (pos < length && (Character.isLetterOrDigit(sql.charAt(pos)) || sql.charAt(pos) == '.')) {
						pos++;
					}
					add(TokenType.NUMBER, start, depth);
				} else if (Character.isLetter(c) || c == '_' || c == '@' || c == '$') {
					while (pos < length && (Character.isLetterOrDigit(sql.charAt(pos)) || sql.charAt(pos) == '_'
							|| sql.charAt(pos) == '$' || sql.charAt(pos) == '#' || sql.charAt(pos) == '@')) {
						pos++;
					}
					add(TokenType.WORD, start, depth);
				} else if (c == '(') {
					pos++;
					add(TokenType.SYMBOL, start, depth);
					depth++;
				} else if (c == ')') {
					depth--;
					if (depth < 0) {
						throw malformed("unbalanced closing parenthesis");
					}
					pos++;
					add(TokenType.SYMBOL, start, depth);
				} else {
					pos++;
					add(TokenType.SYMBOL, start, depth);
				}
			}
			if (depth != 0) {
				throw malformed("unclosed parenthesis");
			}
			return tokens;
		}

		private char peek(final int offset) {
			final int index = pos + offset;
			return index < sql.length() ? sql.charAt(index) : '\0';
		}

		private void add(final TokenType type, final int start, final int tokenDepth) {
			tokens.add(new Token(type, sql.substring(start, pos), start, tokenDepth));
		}

		private void blockComment() {
			int nesting = 0;
			final int length = sql.length();
			while (pos < length) {
				if (sql.charAt(pos) == '/' && peek(1) == '*') {
					nesting++;
					pos += 2;
					if (!syntax.isNestedBlockComments() && nesting > 1) {
						nesting = 1;
					}
				} else if (sql.charAt(pos) == '*' && peek(1) == '/') {
					nesting--;
					pos += 2;
					if (nesting == 0) {
						return;
					}
				} else {
					pos++;
				}
			}
			throw malformed("unterminated block comment");
		}

		private void quoted(final char close, final boolean backslashEscapes) {
			final int length = sql.length();
			pos++;
			while (pos < length) {
				final char c = sql.charAt(pos);
				if (backslashEscapes && c == '\\') {
					pos += 2;
					continue;
				}
				if (c == close) {
					if (peek(1) == close) {
						pos += 2;
						continue;
					}
					pos++;
					return;
				}
				pos++;
			}
			throw malformed("unterminated quoted text");
		}

		private void alternativeQuoted() {
			// q'X...X' where X is a delimiter; brackets pair with their counterpart.
			pos += 2;
			if (pos >= sql.length()) {
				throw malformed("unterminated alternative quoted text");
			}
			final char open = sql.charAt(pos);
			final char close = switch (open) {
			case '[' -> ']';
			case '{' -> '}';
			case '(' -> ')';
			case '<' -> '>';
			default -> open;
			};
			final int end = sql.indexOf(close + "'", pos + 1);
			if (end < 0) {
				throw malformed("unterminated alternative quoted text");
			}
			pos = end + 2;
		}

		private boolean dollarQuoted() {
			int index = pos + 1;
			while (index < sql.length() && (Character.isLetterOrDigit(sql.charAt(index)) || sql.charAt(index) == '_')) {
				index++;
			}
			if (index >= sql.length() || sql.charAt(index) != '$') {
				return false;
			}
			if (index > pos + 1 && Character.isDigit(sql.charAt(pos + 1))) {
				// Positional parameter such as $1.
				return false;
			}
			final String tag = sql.substring(pos, index + 1);
			final int end = sql.indexOf(tag, index + 1);
			if (end < 0) {
				throw malformed("unterminated dollar-quoted string");
			}
			pos = end + tag.length();
			return true;
		}

		private UnsupportedCountSqlException malformed(final String detail) {
			return new UnsupportedCountSqlException(UnsupportedCountStructure.MALFORMED_SQL, detail);
		}
	}
}
