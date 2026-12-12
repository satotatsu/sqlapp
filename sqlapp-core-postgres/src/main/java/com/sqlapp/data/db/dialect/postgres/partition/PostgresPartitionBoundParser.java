package com.sqlapp.data.db.dialect.postgres.partition;

import java.util.ArrayList;
import java.util.List;

import com.sqlapp.data.db.partition.PartitionBound;
import com.sqlapp.data.db.partition.PartitionBoundValue;

/**
 * Reads a partition bound written by {@code pg_get_expr(relpartbound, oid)}.
 * <ul>
 * <li>{@code FOR VALUES FROM (...) TO (...)} (PostgreSQL 10, MINVALUE and
 * MAXVALUE from 10)</li>
 * <li>{@code FOR VALUES IN (...)} (PostgreSQL 10)</li>
 * <li>{@code FOR VALUES WITH (modulus n, remainder n)} (PostgreSQL 11)</li>
 * <li>{@code DEFAULT} (PostgreSQL 11)</li>
 * </ul>
 * Any other text gives an {@link PartitionBound.Type#UNKNOWN} bound that keeps
 * the expression. PostgreSQL writes bound values without type casts, and
 * {@code timestamptz} values in the session {@code TimeZone}.
 */
public final class PostgresPartitionBoundParser {

	private PostgresPartitionBoundParser() {
	}

	/**
	 * @param expression bound expression
	 * @return the bound, or {@code null} when the expression is {@code null}
	 */
	public static PartitionBound parse(String expression) {
		if (expression == null) {
			return null;
		}
		try {
			PartitionBound bound = new Parser(new Lexer(expression).tokens(), expression).bound();
			return bound != null ? bound : PartitionBound.unknown(expression.trim());
		} catch (IllegalArgumentException e) {
			return PartitionBound.unknown(expression.trim());
		}
	}

	private enum TokenType {
		WORD, STRING, NUMBER, LPAREN, RPAREN, COMMA
	}

	private record Token(TokenType type, String text) {
		boolean isWord(String word) {
			return type == TokenType.WORD && text.equalsIgnoreCase(word);
		}
	}

	private static final class Lexer {
		private final String text;
		private int pos;

		Lexer(String text) {
			this.text = text;
		}

		List<Token> tokens() {
			List<Token> tokens = new ArrayList<>();
			while (true) {
				while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) {
					pos++;
				}
				if (pos >= text.length()) {
					return tokens;
				}
				char c = text.charAt(pos);
				if (c == '(') {
					tokens.add(new Token(TokenType.LPAREN, "("));
					pos++;
				} else if (c == ')') {
					tokens.add(new Token(TokenType.RPAREN, ")"));
					pos++;
				} else if (c == ',') {
					tokens.add(new Token(TokenType.COMMA, ","));
					pos++;
				} else if (c == '\'') {
					tokens.add(new Token(TokenType.STRING, quoted(false)));
				} else if ((c == 'E' || c == 'e') && pos + 1 < text.length() && text.charAt(pos + 1) == '\'') {
					pos++;
					tokens.add(new Token(TokenType.STRING, quoted(true)));
				} else if (c == '-' || c == '+' || Character.isDigit(c) || c == '.') {
					tokens.add(new Token(TokenType.NUMBER, number()));
				} else if (Character.isLetter(c) || c == '_') {
					int start = pos;
					while (pos < text.length() && (Character.isLetterOrDigit(text.charAt(pos))
							|| text.charAt(pos) == '_' || text.charAt(pos) == '$')) {
						pos++;
					}
					tokens.add(new Token(TokenType.WORD, text.substring(start, pos)));
				} else {
					// casts (::) and other syntax are not written for bounds
					throw new IllegalArgumentException("Unexpected character: " + c);
				}
			}
		}

		private String quoted(boolean escapes) {
			StringBuilder builder = new StringBuilder();
			pos++;
			while (pos < text.length()) {
				char c = text.charAt(pos);
				if (c == '\'') {
					if (pos + 1 < text.length() && text.charAt(pos + 1) == '\'') {
						builder.append('\'');
						pos += 2;
						continue;
					}
					pos++;
					return builder.toString();
				}
				if (escapes && c == '\\' && pos + 1 < text.length()) {
					builder.append(text.charAt(pos + 1));
					pos += 2;
					continue;
				}
				builder.append(c);
				pos++;
			}
			throw new IllegalArgumentException("Unterminated string");
		}

		private String number() {
			int start = pos;
			if (text.charAt(pos) == '-' || text.charAt(pos) == '+') {
				pos++;
			}
			while (pos < text.length()) {
				char c = text.charAt(pos);
				if (Character.isDigit(c) || c == '.') {
					pos++;
				} else if ((c == 'e' || c == 'E') && pos + 1 < text.length()) {
					pos++;
					if (text.charAt(pos) == '-' || text.charAt(pos) == '+') {
						pos++;
					}
				} else {
					break;
				}
			}
			String number = text.substring(start, pos);
			if (number.equals("-") || number.equals("+")) {
				throw new IllegalArgumentException("Unexpected sign");
			}
			return number;
		}
	}

	private static final class Parser {
		private final List<Token> tokens;
		private final String expression;
		private int pos;

		Parser(List<Token> tokens, String expression) {
			this.tokens = tokens;
			this.expression = expression.trim();
		}

		PartitionBound bound() {
			if (accept("DEFAULT")) {
				end();
				return PartitionBound.defaultBound(expression);
			}
			expectWord("FOR");
			expectWord("VALUES");
			PartitionBound bound;
			if (accept("FROM")) {
				List<PartitionBoundValue> lower = row();
				expectWord("TO");
				List<PartitionBoundValue> upper = row();
				bound = PartitionBound.range(lower, upper, expression);
			} else if (accept("IN")) {
				List<List<PartitionBoundValue>> rows = new ArrayList<>();
				for (PartitionBoundValue value : row()) {
					rows.add(List.of(value));
				}
				bound = PartitionBound.list(rows, expression);
			} else if (accept("WITH")) {
				expect(TokenType.LPAREN);
				expectWord("MODULUS");
				int modulus = Integer.parseInt(expect(TokenType.NUMBER).text());
				expect(TokenType.COMMA);
				expectWord("REMAINDER");
				int remainder = Integer.parseInt(expect(TokenType.NUMBER).text());
				expect(TokenType.RPAREN);
				bound = PartitionBound.hash(modulus, remainder, expression);
			} else {
				return null;
			}
			end();
			return bound;
		}

		private List<PartitionBoundValue> row() {
			expect(TokenType.LPAREN);
			List<PartitionBoundValue> values = new ArrayList<>();
			values.add(value());
			while (peek() != null && peek().type() == TokenType.COMMA) {
				pos++;
				values.add(value());
			}
			expect(TokenType.RPAREN);
			return values;
		}

		private PartitionBoundValue value() {
			Token token = next();
			return switch (token.type()) {
			case STRING, NUMBER -> PartitionBoundValue.of(token.text());
			case WORD -> {
				if (token.isWord("MINVALUE")) {
					yield PartitionBoundValue.minValue();
				} else if (token.isWord("MAXVALUE")) {
					yield PartitionBoundValue.maxValue();
				} else if (token.isWord("NULL")) {
					yield PartitionBoundValue.nullValue();
				} else if (token.isWord("TRUE") || token.isWord("FALSE")) {
					yield PartitionBoundValue.of(token.text().toLowerCase());
				}
				throw new IllegalArgumentException("Unexpected word: " + token.text());
			}
			default -> throw new IllegalArgumentException("Unexpected token: " + token.text());
			};
		}

		private boolean accept(String word) {
			Token token = peek();
			if (token != null && token.isWord(word)) {
				pos++;
				return true;
			}
			return false;
		}

		private void expectWord(String word) {
			if (!accept(word)) {
				throw new IllegalArgumentException("Expected " + word);
			}
		}

		private Token expect(TokenType type) {
			Token token = next();
			if (token.type() != type) {
				throw new IllegalArgumentException("Expected " + type + ": " + token.text());
			}
			return token;
		}

		private Token peek() {
			return pos < tokens.size() ? tokens.get(pos) : null;
		}

		private Token next() {
			Token token = peek();
			if (token == null) {
				throw new IllegalArgumentException("Unexpected end");
			}
			pos++;
			return token;
		}

		private void end() {
			if (pos != tokens.size()) {
				throw new IllegalArgumentException("Unexpected token: " + tokens.get(pos).text());
			}
		}
	}
}
