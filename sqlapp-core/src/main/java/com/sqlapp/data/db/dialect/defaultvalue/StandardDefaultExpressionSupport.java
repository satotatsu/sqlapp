package com.sqlapp.data.db.dialect.defaultvalue;

import java.util.List;
import java.util.Objects;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionTokens.Token;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionTokens.Type;
import com.sqlapp.data.db.dialect.defaultvalue.TemporalSemantics.TemporalKind;
import com.sqlapp.data.schemas.Column;

/**
 * Standard SQL recognition of basic literals. It recognizes no current
 * date/time expressions because their semantics are product specific.
 */
public class StandardDefaultExpressionSupport implements DefaultExpressionSupport {

	private final Dialect dialect;

	public StandardDefaultExpressionSupport(final Dialect dialect) {
		this.dialect = Objects.requireNonNull(dialect, "dialect");
	}

	protected Dialect getDialect() {
		return dialect;
	}

	@Override
	public DefaultExpression parse(final String sql, final Column column) {
		final List<Token> all = DefaultExpressionTokens.tokenize(sql);
		if (all == null || all.isEmpty()) {
			return new DefaultExpression.Unrecognized(sql);
		}
		final DefaultExpression expression = recognize(sql, all, column);
		return expression instanceof DefaultExpression.Unrecognized ? new DefaultExpression.Unrecognized(sql)
				: expression;
	}

	@Override
	public DefaultExpression recognize(final String sql, final List<Token> range, final Column column) {
		if (range.isEmpty()) {
			return new DefaultExpression.Unrecognized("");
		}
		final List<Token> tokens = DefaultExpressionTokens.unwrap(range);
		final DefaultExpression literal = parseLiteral(tokens, column);
		if (literal != null) {
			return literal;
		}
		final DefaultExpression other = parseExpression(tokens, column);
		if (other != null) {
			return other;
		}
		final DefaultExpression.SequenceNextValue sequence = parseSequence(tokens);
		if (sequence != null) {
			return sequence;
		}
		final UuidSemantics uuid = parseUuid(tokens);
		return uuid != null ? new DefaultExpression.GeneratedUuid(uuid)
				: new DefaultExpression.Unrecognized(DefaultExpressionTokens.text(sql, range));
	}

	/**
	 * Recognizes the next value of a sequence; none by default.
	 *
	 * @param tokens tokens without enclosing parentheses
	 * @return the sequence reference, or {@code null}
	 */
	protected DefaultExpression.SequenceNextValue parseSequence(final List<Token> tokens) {
		return null;
	}

	/**
	 * Recognizes {@code NEXT VALUE FOR [schema.]name} (SQL standard, SQL Server,
	 * MariaDB, Db2, H2).
	 */
	protected DefaultExpression.SequenceNextValue nextValueFor(final List<Token> tokens) {
		if (tokens.size() < 4 || !tokens.get(0).isKeyword("NEXT") || !tokens.get(1).isKeyword("VALUE")
				|| !tokens.get(2).isKeyword("FOR")) {
			return null;
		}
		return sequenceName(tokens.subList(3, tokens.size()));
	}

	/**
	 * Reads {@code name}, {@code schema.name} or {@code catalog.schema.name};
	 * the catalog is ignored.
	 */
	protected DefaultExpression.SequenceNextValue sequenceName(final List<Token> tokens) {
		final List<String> parts = new java.util.ArrayList<>();
		for (int i = 0; i < tokens.size(); i++) {
			final Token token = tokens.get(i);
			if (i % 2 == 1) {
				if (!token.isSymbol(".")) {
					return null;
				}
			} else if (token.type() == DefaultExpressionTokens.Type.IDENTIFIER) {
				parts.add(fold(token.text()));
			} else if (token.type() == DefaultExpressionTokens.Type.QUOTED_IDENTIFIER) {
				parts.add(token.text());
			} else {
				return null;
			}
		}
		if (parts.isEmpty() || parts.size() > 3 || tokens.size() % 2 == 0) {
			return null;
		}
		return new DefaultExpression.SequenceNextValue(parts.size() >= 2 ? parts.get(parts.size() - 2) : null,
				parts.getLast());
	}

	/** Case of an unquoted identifier as this dialect stores it. */
	protected String fold(final String identifier) {
		return switch (getDialect().getDefaultCase()) {
		case UpperCase -> identifier.toUpperCase(java.util.Locale.ROOT);
		case LowerCase -> identifier.toLowerCase(java.util.Locale.ROOT);
		default -> identifier;
		};
	}

	/** Renders {@code schema.name} with this dialect's identifier quoting. */
	protected String qualifiedName(final String schema, final String name) {
		return (schema == null ? "" : getDialect().quote(schema) + ".") + getDialect().quote(name);
	}

	/**
	 * Recognizes a generated UUID: one of this dialect's own candidates, or a
	 * function from {@link #uuidFunctions()} with representation wrappers (see
	 * {@link UuidExpressions}). The result is the value the expression produces;
	 * storing it in a column of another representation is applied during
	 * migration.
	 *
	 * @param tokens tokens without enclosing parentheses
	 * @return semantics, or {@code null}
	 */
	protected UuidSemantics parseUuid(final List<Token> tokens) {
		for (final UuidSemantics.Form form : UuidSemantics.Form.values()) {
			for (final UuidCandidate candidate : uuidCandidates(form)) {
				final List<Token> candidateTokens = DefaultExpressionTokens.tokenize(candidate.sql());
				if (candidateTokens != null && UuidExpressions.sameTokens(tokens, candidateTokens)) {
					return candidate.semantics();
				}
			}
		}
		return new UuidExpressions(uuidFunctions(), uuidTextUppercase()).parse(tokens);
	}

	/**
	 * Generated UUID functions of this dialect by lower-case name; a function
	 * with one numeric argument is keyed as {@code name(n)}. Each value is the
	 * semantics of the function result.
	 */
	protected java.util.Map<String, UuidSemantics> uuidFunctions() {
		return java.util.Map.of();
	}

	/**
	 * Recognizes NULL, numbers and string literals.
	 *
	 * @param tokens tokens without enclosing parentheses
	 * @param column column whose value the expression produces, or {@code null}
	 * @return the literal, or {@code null}
	 */
	protected DefaultExpression parseLiteral(final List<Token> tokens, final Column column) {
		if (tokens.size() == 1 && tokens.getFirst().isKeyword("NULL")) {
			return new DefaultExpression.NullValue();
		}
		if (tokens.size() == 1 && (tokens.getFirst().isKeyword("TRUE") || tokens.getFirst().isKeyword("FALSE"))) {
			return new DefaultExpression.BooleanLiteral(tokens.getFirst().isKeyword("TRUE"));
		}
		final String bits = bitString(tokens);
		if (bits != null) {
			return new DefaultExpression.BitStringLiteral(bits);
		}
		final String number = DefaultExpressionTokens.number(tokens);
		if (number != null) {
			return new DefaultExpression.NumericLiteral(number);
		}
		if (tokens.size() == 1
				&& (tokens.getFirst().type() == Type.STRING || tokens.getFirst().type() == Type.NATIONAL_STRING)) {
			return new DefaultExpression.StringLiteral(tokens.getFirst().text());
		}
		return null;
	}

	/**
	 * Recognizes product-specific expressions such as current date/time
	 * functions. Tokens have their enclosing parentheses removed.
	 *
	 * @param tokens tokens without enclosing parentheses
	 * @param column column whose value the expression produces, or {@code null}
	 * @return the expression, or {@code null} when not recognized
	 */
	protected DefaultExpression parseExpression(final List<Token> tokens, final Column column) {
		return null;
	}

	@Override
	public List<TemporalCandidate> temporalCandidates(final TemporalKind kind) {
		return List.of();
	}

	@Override
	public String stringLiteral(final String value, final Column column) {
		return "'" + value.replace("'", "''") + "'";
	}

	@Override
	public String booleanLiteral(final boolean value, final Column column) {
		return value ? "TRUE" : "FALSE";
	}

	@Override
	public boolean canPreserve(final Dialect source, final String sql, final DefaultExpression parsed) {
		return source != null && Objects.equals(source.getProductName(), dialect.getProductName());
	}

	/**
	 * Returns the digits of a bit string literal {@code B'0101'} (either case of
	 * the prefix), or {@code null}.
	 */
	protected static String bitString(final List<Token> tokens) {
		if (tokens.size() == 2 && (tokens.get(0).isKeyword("B")) && tokens.get(1).type() == Type.STRING
				&& tokens.get(0).end() == tokens.get(1).start() && tokens.get(1).text().matches("[01]*")) {
			return tokens.get(1).text();
		}
		return null;
	}

	/** Whether the column stores national character data. */
	protected static boolean isNationalCharacter(final Column column) {
		if (column == null) {
			return false;
		}
		final DataType type = column.getDataType();
		return type == DataType.NCHAR || type == DataType.NVARCHAR || type == DataType.LONGNVARCHAR
				|| type == DataType.NCLOB;
	}

	/**
	 * Matches {@code name ( )} or {@code name ( digits )}, returning the
	 * precision argument, {@code -1} for no argument, or {@code null} when the
	 * tokens do not match.
	 */
	protected static Integer functionCall(final List<Token> tokens, final String name, final boolean allowPrecision) {
		if (tokens.isEmpty() || !tokens.getFirst().isKeyword(name)) {
			return null;
		}
		if (tokens.size() == 3 && tokens.get(1).isSymbol("(") && tokens.get(2).isSymbol(")")) {
			return -1;
		}
		if (allowPrecision && tokens.size() == 4 && tokens.get(1).isSymbol("(")
				&& tokens.get(2).type() == Type.NUMBER && tokens.get(2).text().matches("\\d") && tokens.get(3).isSymbol(")")) {
			return Integer.valueOf(tokens.get(2).text());
		}
		return null;
	}
}
