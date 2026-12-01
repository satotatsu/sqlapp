/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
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
 * along with sqlapp-core.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.sqlapp.data.db.dialect.defaultvalue;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionSupport.DateUnit;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionTokens.Token;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionTokens.Type;
import com.sqlapp.data.db.dialect.defaultvalue.TemporalSemantics.TemporalKind;
import com.sqlapp.data.schemas.Column;

/**
 * Converts a compound DEFAULT part by part: literals, parentheses, text and
 * numeric operators, the current user, functions that exist in every product
 * under the same or another name, and functions renamed by job mappings
 * anywhere in the expression. Anything else leaves the whole expression
 * unconverted and names the part.
 */
final class DefaultExpressionRewriter {

	/** What an operand yields, as far as the expression shows. */
	enum Kind {
		TEXT, NUMBER, TEMPORAL, INTERVAL, UNKNOWN
	}

	/** Part of an interval: an amount of one unit. */
	private record Part(DateUnit unit, long amount) {
		Part negate() {
			return new Part(unit, -amount);
		}
	}

	/**
	 * A converted part.
	 *
	 * @param sql      target SQL
	 * @param kind     what it yields
	 * @param integer  whether it is an integer number literal or integer
	 *                 arithmetic of them
	 * @param nullable whether it can be NULL
	 */
	private record Node(String sql, Kind kind, boolean integer, boolean nullable, Long value, String text,
			TemporalKind temporal, List<Part> interval) {
		Node(final String sql, final Kind kind, final boolean integer, final boolean nullable) {
			this(sql, kind, integer, nullable, null, null, null, null);
		}

		Node group() {
			return new Node("(" + sql + ")", kind, integer, nullable, value, text, temporal, interval);
		}
	}

	/**
	 * Outcome.
	 *
	 * @param sql         target DEFAULT, or {@code null} when a part has no
	 *                    translation
	 * @param notes       behavior that differs between the products
	 * @param mappings    job mappings that were applied
	 * @param unsupported the part without a translation, or {@code null}
	 * @param terms       conversions of the current date/time inside the
	 *                    expression, with their differences
	 */
	record Rewrite(String sql, List<String> notes, List<String> mappings, String unsupported,
			List<DefaultValueMigration.Result> terms) {
	}

	private static final class Unsupported extends RuntimeException {
		private static final long serialVersionUID = 1L;

		Unsupported(final String part) {
			super(part, null, false, false);
		}
	}

	/** Names that mean the current user, without arguments. */
	private static final Set<String> USER_FUNCTIONS = Set.of("current_user", "session_user", "user", "system_user",
			"suser_sname", "suser_name", "user_name", "original_login");
	/** Of those, the ones also written without parentheses. */
	private static final Set<String> USER_KEYWORDS = Set.of("current_user", "session_user", "user", "system_user");

	/** Functions with a translation. */
	private static final Set<String> FUNCTIONS = java.util.stream.Stream.concat(USER_FUNCTIONS.stream(),
			Set.of("upper", "lower", "ltrim", "rtrim", "trim", "replace", "substring", "substr", "len", "length",
					"char_length", "character_length", "coalesce", "isnull", "ifnull", "nvl", "abs", "floor", "ceiling",
					"ceil", "round", "mod", "concat", "dateadd", "date_add", "date_sub", "adddate", "subdate",
					"add_months").stream())
			.collect(java.util.stream.Collectors.toUnmodifiableSet());

	private static final Set<String> TEXT_TYPES = Set.of("text", "character varying", "varchar", "character", "char",
			"bpchar", "name", "citext");
	private static final Set<String> NUMBER_TYPES = Set.of("integer", "int", "int2", "int4", "int8", "smallint",
			"bigint", "numeric", "decimal", "real", "double precision", "float4", "float8");

	private final String sql;
	private final List<Token> tokens;
	private final DefaultExpressionSupport source;
	private final DefaultExpressionSupport target;
	private final Column column;
	private final List<DefaultValueMigration.Mapping> mappings;
	private final java.util.function.Function<String, DefaultValueMigration.Result> temporal;
	private final List<DefaultValueMigration.Result> terms = new ArrayList<>();
	private final List<String> notes = new ArrayList<>();
	private final List<String> applied = new ArrayList<>();
	private int position;

	private DefaultExpressionRewriter(final String sql, final List<Token> tokens, final DefaultExpressionSupport source,
			final DefaultExpressionSupport target, final Column column,
			final List<DefaultValueMigration.Mapping> mappings,
			final java.util.function.Function<String, DefaultValueMigration.Result> temporal) {
		this.temporal = temporal;
		this.sql = sql;
		this.tokens = tokens;
		this.source = source;
		this.target = target;
		this.column = column;
		this.mappings = mappings;
	}

	/**
	 * Converts the expression.
	 *
	 * @param sql      source DEFAULT
	 * @param source   source product
	 * @param target   target product
	 * @param column   target column, for literals
	 * @param mappings job mappings; function mappings apply to every call
	 * @param temporal converts the current date/time written as given for the
	 *                 target column, or returns a result without a target
	 *                 expression; {@code null} when not available
	 */
	static Rewrite rewrite(final String sql, final DefaultExpressionSupport source,
			final DefaultExpressionSupport target, final Column column,
			final List<DefaultValueMigration.Mapping> mappings,
			final java.util.function.Function<String, DefaultValueMigration.Result> temporal) {
		final List<Token> all = DefaultExpressionTokens.tokenize(sql);
		if (all == null || DefaultExpressionTokens.unwrap(all).isEmpty()) {
			return new Rewrite(null, List.of(), List.of(), "unreadable SQL", List.of());
		}
		final var rewriter = new DefaultExpressionRewriter(sql, DefaultExpressionTokens.unwrap(all), source, target,
				column, mappings == null ? List.of() : mappings, temporal);
		try {
			final Node node = rewriter.expression();
			if (rewriter.position < rewriter.tokens.size()) {
				throw rewriter.unsupportedHere();
			}
			if (node.kind() == Kind.INTERVAL) {
				throw new Unsupported("an interval without a date/time");
			}
			return new Rewrite(target.expressionDefault(node.sql()), List.copyOf(rewriter.notes),
					List.copyOf(rewriter.applied), null, List.copyOf(rewriter.terms));
		} catch (final Unsupported unsupported) {
			return new Rewrite(null, List.copyOf(rewriter.notes), List.copyOf(rewriter.applied),
					unsupported.getMessage(), List.copyOf(rewriter.terms));
		}
	}

	private Token peek(final int offset) {
		return position + offset < tokens.size() ? tokens.get(position + offset) : null;
	}

	private boolean symbol(final String symbol) {
		final Token token = peek(0);
		return token != null && token.isSymbol(symbol);
	}

	private boolean pipes() {
		final Token first = peek(0);
		final Token second = peek(1);
		return first != null && second != null && first.isSymbol("|") && second.isSymbol("|")
				&& first.end() == second.start();
	}

	private Unsupported unsupportedHere() {
		final Token token = peek(0);
		return new Unsupported(token == null ? "the end of the expression" : sql.substring(token.start(), token.end()));
	}

	private void expect(final String symbol) {
		if (!symbol(symbol)) {
			throw unsupportedHere();
		}
		position++;
	}

	/** {@code + - ||}, left to right. */
	private Node expression() {
		Node left = multiplicative();
		List<Node> parts = null;
		Boolean ignoreNull = null;
		boolean arithmetic = false;
		while (true) {
			final String operator;
			if (pipes()) {
				operator = "||";
				position += 2;
			} else if (symbol("+") || symbol("-")) {
				operator = peek(0).text();
				position++;
			} else {
				break;
			}
			final Node right = multiplicative();
			final boolean concatenation;
			final boolean ignore;
			if ("||".equals(operator)) {
				if (!source.pipesConcatenate()) {
					throw new Unsupported("|| (logical OR or concatenation, depending on the server mode)");
				}
				concatenation = true;
				ignore = source.pipesIgnoreNull();
			} else if ("+".equals(operator) && source.plusConcatenatesText()
					&& (left.kind() == Kind.TEXT || right.kind() == Kind.TEXT)) {
				concatenation = true;
				ignore = false;
			} else {
				concatenation = false;
				ignore = false;
			}
			if (concatenation) {
				if (arithmetic) {
					throw new Unsupported(operator + " after + or - without parentheses");
				}
				text(left, operator);
				text(right, operator);
				if (parts == null) {
					parts = new ArrayList<>(List.of(left));
				}
				parts.add(right);
				ignoreNull = ignore;
				continue;
			}
			if (parts != null) {
				throw new Unsupported(operator + " after text concatenation without parentheses");
			}
			final Node date = dateArithmetic(left, operator, right);
			if (date != null) {
				arithmetic = true;
				left = date;
				continue;
			}
			number(left, operator);
			number(right, operator);
			arithmetic = true;
			left = new Node(left.sql() + " " + operator + " " + right.sql(), Kind.NUMBER,
					left.integer() && right.integer(), left.nullable() || right.nullable());
		}
		return parts == null ? left : concatenate(parts, ignoreNull, "concatenation");
	}

	/** {@code * / %}, left to right. */
	private Node multiplicative() {
		Node left = unary();
		while (symbol("*") || symbol("/") || symbol("%")) {
			final String operator = peek(0).text();
			position++;
			final Node right = unary();
			number(left, operator);
			number(right, operator);
			final boolean integer = left.integer() && right.integer();
			final boolean nullable = left.nullable() || right.nullable();
			if ("%".equals(operator)) {
				left = new Node(target.modulo(left.sql(), right.sql()), Kind.NUMBER, integer, nullable);
				continue;
			}
			if ("/".equals(operator) && integer && source.integerDivisionTruncates() != target.integerDivisionTruncates()) {
				notes.add(left.sql() + " / " + right.sql() + (source.integerDivisionTruncates()
						? " truncates to an integer in the source but returns a decimal in the target"
						: " returns a decimal in the source but truncates to an integer in the target"));
			}
			left = new Node(left.sql() + " " + operator + " " + right.sql(), Kind.NUMBER,
					integer && !"/".equals(operator), nullable);
		}
		return left;
	}

	private Node unary() {
		if (symbol("-") || symbol("+")) {
			final String sign = peek(0).text();
			position++;
			final Node operand = unary();
			number(operand, sign);
			final Long value = operand.value() == null ? null : "-".equals(sign) ? -operand.value() : operand.value();
			return new Node(sign + operand.sql(), Kind.NUMBER, operand.integer(), operand.nullable(), value, null, null,
					null);
		}
		return cast(primary());
	}

	/** PostgreSQL {@code ::type} on text or numbers is dropped. */
	private Node cast(Node node) {
		while (symbol("::")) {
			final int start = position;
			position++;
			final var words = new ArrayList<String>();
			while (peek(0) != null && peek(0).type() == Type.IDENTIFIER) {
				words.add(peek(0).lower());
				position++;
			}
			if (symbol("(")) {
				position = DefaultExpressionTokens.closingIndex(tokens, position) + 1;
				if (position <= 0) {
					throw new Unsupported(sql.substring(tokens.get(start).start()));
				}
			}
			final String type = String.join(" ", words);
			if ("interval".equals(type) && node.text() != null) {
				node = intervalNode(interval(node.text()));
				continue;
			}
			if (TEXT_TYPES.contains(type) && node.kind() == Kind.TEXT) {
				continue;
			}
			if (NUMBER_TYPES.contains(type) && node.kind() == Kind.NUMBER) {
				continue;
			}
			throw new Unsupported("::" + type);
		}
		return node;
	}

	private Node primary() {
		final Token token = peek(0);
		if (token == null) {
			throw unsupportedHere();
		}
		switch (token.type()) {
		case NUMBER -> {
			position++;
			final String text = token.text();
			final boolean integer = text.indexOf('.') < 0 && text.indexOf('e') < 0 && text.indexOf('E') < 0;
			Long value = null;
			if (integer) {
				try {
					value = Long.valueOf(text);
				} catch (final NumberFormatException e) {
					// Beyond BIGINT: not usable as an amount.
				}
			}
			return new Node(text, Kind.NUMBER, integer, false, value, null, null, null);
		}
		case STRING, NATIONAL_STRING -> {
			position++;
			return string(token.text());
		}
		case SYMBOL -> {
			if (!token.isSymbol("(")) {
				throw unsupportedHere();
			}
			position++;
			final Node inner = expression();
			expect(")");
			return inner.kind() == Kind.INTERVAL ? inner : inner.group();
		}
		default -> {
			// MySQL character set introducer: _utf8mb4'text'.
			final Token next = peek(1);
			if (token.type() == Type.IDENTIFIER && token.text().startsWith("_") && next != null
					&& next.type() == Type.STRING && next.start() == token.end()) {
				position += 2;
				return string(next.text());
			}
			if (token.isKeyword("NULL")) {
				position++;
				return new Node("NULL", Kind.UNKNOWN, false, true);
			}
			if (token.isKeyword("INTERVAL") && next != null
					&& (next.type() == Type.STRING || next.type() == Type.NUMBER || next.isSymbol("(")
							|| next.isSymbol("-"))) {
				position++;
				return intervalLiteral();
			}
			final int start = position;
			final List<String> names = name();
			if (symbol("(")) {
				return call(names, start);
			}
			if (names.size() == 1 && tokens.get(start).type() == Type.IDENTIFIER) {
				final String name = names.getFirst();
				// Db2: CURRENT USER, CURRENT TIMESTAMP.
				if ("current".equals(name) && peek(0) != null && peek(0).isKeyword("USER")) {
					position++;
					return user("CURRENT USER");
				}
				if ("current".equals(name) && peek(0) != null
						&& (peek(0).isKeyword("TIMESTAMP") || peek(0).isKeyword("DATE") || peek(0).isKeyword("TIME"))) {
					position++;
				}
				if (USER_KEYWORDS.contains(name)) {
					return user(tokens.get(start).text());
				}
			}
			final Node term = temporalTerm(start, position - 1);
			if (term != null) {
				return term;
			}
			throw new Unsupported(sql.substring(tokens.get(start).start(), tokens.get(position - 1).end()));
		}
		}
	}

	private Node string(final String value) {
		if (value.isEmpty() && source.emptyStringIsNull() != target.emptyStringIsNull()) {
			notes.add("'' is " + (source.emptyStringIsNull() ? "NULL in the source but empty text in the target"
					: "empty text in the source but NULL in the target"));
		}
		return new Node(target.stringLiteral(value, column), Kind.TEXT, false,
				value.isEmpty() && (source.emptyStringIsNull() || target.emptyStringIsNull()), null, value, null, null);
	}

	/**
	 * The current date/time from the token at {@code first} to {@code last},
	 * converted for the target column, or {@code null} when it is not one.
	 */
	private Node temporalTerm(final int first, final int last) {
		if (temporal == null) {
			return null;
		}
		final String term = sql.substring(tokens.get(first).start(), tokens.get(last).end());
		final DefaultValueMigration.Result result = temporal.apply(term);
		if (result == null) {
			return null;
		}
		if (result.targetExpression() == null) {
			final String message = result.diagnostics().isEmpty() ? term : result.diagnostics().getFirst().message();
			throw new Unsupported(term + " (" + message + ")");
		}
		terms.add(result);
		return new Node(result.targetExpression(), Kind.TEMPORAL, false, false, null, null,
				target.storedKind(column), null);
	}

	/** {@code INTERVAL '30 days'}, {@code INTERVAL '30' DAY(3)}, {@code INTERVAL 30 DAY}. */
	private Node intervalLiteral() {
		final int start = position - 1;
		final Token amount = peek(0);
		String text = null;
		Long value = null;
		if (amount.type() == Type.STRING) {
			text = amount.text();
			position++;
		} else {
			final Node number = unary();
			if (number.value() == null) {
				throw new Unsupported("INTERVAL " + number.sql());
			}
			value = number.value();
		}
		final Token word = peek(0);
		final Part unit = word != null && word.type() == Type.IDENTIFIER ? unit(word.lower(), false) : null;
		List<Part> parts;
		if (unit != null) {
			position++;
			if (symbol("(")) {
				position = DefaultExpressionTokens.closingIndex(tokens, position) + 1;
			}
			if (peek(0) != null && peek(0).isKeyword("TO")) {
				throw new Unsupported(sql.substring(tokens.get(start).start(), peek(0).end()) + " ...");
			}
			final long count;
			if (value != null) {
				count = value;
			} else {
				try {
					count = Long.parseLong(text.trim());
				} catch (final NumberFormatException e) {
					throw new Unsupported("INTERVAL '" + text + "' " + word.text());
				}
			}
			parts = List.of(new Part(unit.unit(), count * unit.amount()));
		} else if (text != null) {
			parts = interval(text);
		} else {
			throw new Unsupported("INTERVAL without a unit");
		}
		return intervalNode(parts);
	}

	private static Node intervalNode(final List<Part> parts) {
		return new Node("INTERVAL", Kind.INTERVAL, false, false, null, null, null, List.copyOf(parts));
	}

	/**
	 * A unit word: in intervals {@code m} is minutes (PostgreSQL), in DATEADD it
	 * is months (SQL Server).
	 *
	 * @return the unit with the amount of it that one of the word is
	 */
	private static Part unit(final String word, final boolean dateadd) {
		return switch (word) {
		case "year", "years", "yy", "yyyy", "y", "yr", "yrs" -> new Part(DateUnit.YEAR, 1);
		case "quarter", "quarters", "qq", "q" -> new Part(DateUnit.MONTH, 3);
		case "month", "months", "mon", "mons", "mm" -> new Part(DateUnit.MONTH, 1);
		case "m" -> dateadd ? new Part(DateUnit.MONTH, 1) : new Part(DateUnit.MINUTE, 1);
		case "week", "weeks", "wk", "ww", "w" -> new Part(DateUnit.DAY, 7);
		case "day", "days", "dd", "d" -> new Part(DateUnit.DAY, 1);
		case "hour", "hours", "hh", "h", "hr", "hrs" -> new Part(DateUnit.HOUR, 1);
		case "minute", "minutes", "mi", "n", "min", "mins" -> new Part(DateUnit.MINUTE, 1);
		case "second", "seconds", "ss", "s", "sec", "secs" -> new Part(DateUnit.SECOND, 1);
		default -> null;
		};
	}

	/** PostgreSQL interval text: {@code 30 days}, {@code 1 year 2 mons}, {@code 1 day 02:00:00}. */
	private static List<Part> interval(final String text) {
		final var parts = new ArrayList<Part>();
		final String[] words = text.trim().toLowerCase(Locale.ROOT).split("\\s+");
		for (int i = 0; i < words.length; i++) {
			final String word = words[i];
			if (word.matches("[+-]?\\d{1,9}:\\d{1,2}(:\\d{1,2})?")) {
				final boolean negative = word.startsWith("-");
				final String[] fields = word.replaceFirst("^[+-]", "").split(":");
				final DateUnit[] units = { DateUnit.HOUR, DateUnit.MINUTE, DateUnit.SECOND };
				for (int f = 0; f < fields.length; f++) {
					final long amount = Long.parseLong(fields[f]);
					if (amount != 0) {
						parts.add(new Part(units[f], negative ? -amount : amount));
					}
				}
				continue;
			}
			if (!word.matches("[+-]?\\d{1,9}") || i + 1 >= words.length) {
				throw new Unsupported("interval '" + text + "'");
			}
			final Part unit = unit(words[++i], false);
			if (unit == null) {
				throw new Unsupported("interval '" + text + "'");
			}
			parts.add(new Part(unit.unit(), Long.parseLong(word.replaceFirst("^\\+", "")) * unit.amount()));
		}
		if (parts.isEmpty()) {
			throw new Unsupported("interval '" + text + "'");
		}
		return parts;
	}

	/**
	 * Date/time plus or minus an interval or a number of days, or intervals
	 * added together; {@code null} when neither side is a date/time or an
	 * interval.
	 */
	private Node dateArithmetic(final Node left, final String operator, final Node right) {
		final boolean minus = "-".equals(operator);
		if (left.kind() == Kind.INTERVAL && right.kind() == Kind.INTERVAL) {
			final var parts = new ArrayList<>(left.interval());
			right.interval().forEach(part -> parts.add(minus ? part.negate() : part));
			return intervalNode(parts);
		}
		if (left.kind() == Kind.TEMPORAL && right.kind() == Kind.INTERVAL) {
			return dateAdd(left, minus ? right.interval().stream().map(Part::negate).toList() : right.interval(),
					false);
		}
		if (left.kind() == Kind.INTERVAL && right.kind() == Kind.TEMPORAL && !minus) {
			return dateAdd(right, left.interval(), false);
		}
		if (left.kind() == Kind.TEMPORAL && right.kind() == Kind.NUMBER) {
			if (!source.numberAddsDays() || right.value() == null) {
				throw new Unsupported(operator + " " + right.sql() + " on a date/time");
			}
			return dateAdd(left, List.of(new Part(DateUnit.DAY, minus ? -right.value() : right.value())), false);
		}
		if (left.kind() == Kind.TEMPORAL || right.kind() == Kind.TEMPORAL || left.kind() == Kind.INTERVAL
				|| right.kind() == Kind.INTERVAL) {
			throw new Unsupported(operator + " between " + left.sql() + " and " + right.sql());
		}
		return null;
	}

	/**
	 * @param keepsMonthEnd whether the source keeps the last day of a month
	 *                      (Oracle ADD_MONTHS)
	 */
	private Node dateAdd(final Node date, final List<Part> parts, final boolean keepsMonthEnd) {
		String result = date.sql();
		for (final Part part : parts) {
			if (part.amount() == 0) {
				continue;
			}
			if ((part.unit() == DateUnit.MONTH || part.unit() == DateUnit.YEAR)
					&& keepsMonthEnd != target.addMonthsKeepsMonthEnd()) {
				notes.add("adding months " + (keepsMonthEnd ? "keeps the last day of a month in the source"
						: "keeps the day of the month in the source")
						+ (target.addMonthsKeepsMonthEnd()
								? ", but ADD_MONTHS moves the last day of a month to the last day and returns a DATE without fractional seconds"
								: ", but the target keeps the day of the month"));
			}
			result = target.dateAdd(result, date.temporal(), part.unit(), part.amount());
			if (result == null) {
				throw new Unsupported("date arithmetic (the target has none)");
			}
		}
		return new Node(result, Kind.TEMPORAL, false, date.nullable(), null, null, date.temporal(), null);
	}

	/** Lower-case parts of {@code a.b.c}. */
	private List<String> name() {
		final var names = new ArrayList<String>();
		while (true) {
			final Token token = peek(0);
			if (token == null || token.type() != Type.IDENTIFIER && token.type() != Type.QUOTED_IDENTIFIER) {
				throw unsupportedHere();
			}
			names.add(token.lower());
			position++;
			if (!symbol(".")) {
				return names;
			}
			position++;
		}
	}

	private Node user(final String term) {
		final String user = target.currentUser();
		if (user == null) {
			throw new Unsupported(term + " (the target has no users)");
		}
		notes.add(term + " becomes " + user
				+ ": login and database user names, and domain or host parts, can differ between the products");
		return new Node(user, Kind.TEXT, false, false);
	}

	private Node call(final List<String> names, final int start) {
		final int open = position;
		final String written = sql.substring(tokens.get(start).start(), tokens.get(open).start()).trim();
		final boolean mapped = mappings.stream().anyMatch(mapping -> mapping instanceof DefaultValueMigration.Mapping.Function function
				&& function.matches(names));
		if (!mapped && (names.size() != 1 || !FUNCTIONS.contains(names.getFirst()))) {
			final int close = DefaultExpressionTokens.closingIndex(tokens, open);
			if (close > 0) {
				final Node term = temporalTerm(start, close);
				if (term != null) {
					position = close + 1;
					return term;
				}
			}
			throw new Unsupported(written + "()");
		}
		if (!mapped && "dateadd".equals(names.getFirst())) {
			return dateadd(written);
		}
		position++;
		final var arguments = new ArrayList<Node>();
		if (!symbol(")")) {
			arguments.add(expression());
			while (symbol(",")) {
				position++;
				arguments.add(expression());
			}
		}
		expect(")");
		for (final DefaultValueMigration.Mapping mapping : mappings) {
			if (mapping instanceof DefaultValueMigration.Mapping.Function function && function.matches(names)) {
				applied.add(function.describe());
				return new Node(function.target() + "(" + join(arguments) + ")", Kind.UNKNOWN, false, true);
			}
		}
		if (names.size() != 1) {
			throw new Unsupported(written + "()");
		}
		final String name = names.getFirst();
		final int count = arguments.size();
		if (USER_FUNCTIONS.contains(name) && count == 0) {
			return user(written + "()");
		}
		switch (name) {
		case "upper", "lower", "ltrim", "rtrim", "trim" -> {
			arity(written, count, 1, 1);
			return text(name.toUpperCase(Locale.ROOT), arguments);
		}
		case "replace" -> {
			arity(written, count, 3, 3);
			return text("REPLACE", arguments);
		}
		case "substring", "substr" -> {
			arity(written, count, 3, 3);
			return text(target.substringFunction(), arguments);
		}
		case "len", "length", "char_length", "character_length" -> {
			arity(written, count, 1, 1);
			final String function = target.characterLengthFunction();
			if ("len".equals(name) && !"LEN".equals(function)) {
				notes.add(written + " ignores trailing spaces but " + function + " counts them");
			} else if (!"len".equals(name) && "LEN".equals(function)) {
				notes.add(function + " ignores trailing spaces but " + written + " counts them");
			}
			if ("length".equals(name) && source.lengthCountsBytes()) {
				notes.add(written + " counts bytes but " + function + " counts characters");
			}
			return new Node(function + "(" + join(arguments) + ")", Kind.NUMBER, true,
					arguments.getFirst().nullable());
		}
		case "coalesce", "isnull", "ifnull", "nvl" -> {
			arity(written, count, 2, "coalesce".equals(name) ? Integer.MAX_VALUE : 2);
			if ("isnull".equals(name)) {
				notes.add(written + " returns the type of its first argument but COALESCE the type with the highest precedence");
			}
			Kind kind = Kind.UNKNOWN;
			boolean nullable = true;
			for (final Node argument : arguments) {
				if (kind == Kind.UNKNOWN) {
					kind = argument.kind();
				}
				nullable &= argument.nullable();
			}
			return new Node("COALESCE(" + join(arguments) + ")", kind, false, nullable);
		}
		case "abs", "floor" -> {
			arity(written, count, 1, 1);
			return number(name.toUpperCase(Locale.ROOT), arguments);
		}
		case "ceiling", "ceil" -> {
			arity(written, count, 1, 1);
			final String function = target.ceilingFunction();
			if (function == null) {
				throw new Unsupported(written + "() (the target has no such function)");
			}
			return number(function, arguments);
		}
		case "round" -> {
			arity(written, count, 1, 2);
			arguments.forEach(argument -> number(argument, written));
			final String digits = count == 1 && target.roundNeedsDigits() ? ", 0" : "";
			return new Node("ROUND(" + join(arguments) + digits + ")", Kind.NUMBER, false, nullable(arguments));
		}
		case "mod" -> {
			arity(written, count, 2, 2);
			arguments.forEach(argument -> number(argument, written));
			return new Node(target.modulo(arguments.get(0).sql(), arguments.get(1).sql()), Kind.NUMBER,
					arguments.get(0).integer() && arguments.get(1).integer(), nullable(arguments));
		}
		case "date_add", "date_sub", "adddate", "subdate" -> {
			arity(written, count, 2, 2);
			final Node date = arguments.get(0);
			final Node amount = arguments.get(1);
			final boolean minus = name.endsWith("sub") || "subdate".equals(name);
			final List<Part> parts;
			if (amount.kind() == Kind.INTERVAL) {
				parts = amount.interval();
			} else if (amount.value() != null && name.endsWith("date")) {
				parts = List.of(new Part(DateUnit.DAY, amount.value()));
			} else {
				throw new Unsupported(written + "() with " + amount.sql());
			}
			temporal(date, written);
			return dateAdd(date, minus ? parts.stream().map(Part::negate).toList() : parts, false);
		}
		case "add_months" -> {
			arity(written, count, 2, 2);
			temporal(arguments.get(0), written);
			if (arguments.get(1).value() == null) {
				throw new Unsupported(written + "() with " + arguments.get(1).sql());
			}
			return dateAdd(arguments.get(0), List.of(new Part(DateUnit.MONTH, arguments.get(1).value())), true);
		}
		case "concat" -> {
			arity(written, count, 2, Integer.MAX_VALUE);
			arguments.forEach(argument -> text(argument, written));
			return concatenate(arguments, source.concatFunctionIgnoresNull(), written + "()");
		}
		default -> throw new Unsupported(written + "()");
		}
	}

	private Node concatenate(final List<Node> parts, final boolean ignoreNull, final String written) {
		final var concatenation = target.concatenate(parts.stream().map(Node::sql).toList(), ignoreNull);
		final boolean nullable = parts.stream().anyMatch(Node::nullable);
		if (concatenation.ignoresNull() != ignoreNull && nullable) {
			notes.add(written + " " + (ignoreNull ? "treats a NULL operand as empty text but " + concatenation.sql()
					+ " returns NULL" : "returns NULL for a NULL operand but " + concatenation.sql()
							+ " treats it as empty text"));
		}
		return new Node(concatenation.sql(), Kind.TEXT, false,
				concatenation.ignoresNull() ? false : nullable);
	}

	/** SQL Server and H2 {@code DATEADD(unit, amount, date)}. */
	private Node dateadd(final String written) {
		position++;
		final Token word = peek(0);
		final Part unit = word == null ? null
				: word.type() == Type.IDENTIFIER ? unit(word.lower(), true)
						: word.type() == Type.STRING ? unit(word.text().toLowerCase(Locale.ROOT), true) : null;
		if (unit == null) {
			throw new Unsupported(written + "() with unit " + (word == null ? "" : word.text()));
		}
		position++;
		expect(",");
		final Node amount = expression();
		if (amount.value() == null) {
			throw new Unsupported(written + "() with amount " + amount.sql());
		}
		expect(",");
		final Node date = expression();
		expect(")");
		temporal(date, written);
		return dateAdd(date, List.of(new Part(unit.unit(), amount.value() * unit.amount())), false);
	}

	private static void temporal(final Node operand, final String function) {
		if (operand.kind() != Kind.TEMPORAL) {
			throw new Unsupported(function + "() on " + operand.sql() + ", which is not the current date/time");
		}
	}

	private static void arity(final String written, final int count, final int min, final int max) {
		if (count < min || count > max) {
			throw new Unsupported(written + "() with " + count + " arguments");
		}
	}

	/** Text functions accept text or an operand whose type is not known. */
	private static Node text(final String function, final List<Node> arguments) {
		return new Node(function + "(" + join(arguments) + ")", Kind.TEXT, false, nullable(arguments));
	}

	private static Node number(final String function, final List<Node> arguments) {
		arguments.forEach(argument -> number(argument, function));
		return new Node(function + "(" + join(arguments) + ")", Kind.NUMBER, false, nullable(arguments));
	}

	private static void text(final Node operand, final String operator) {
		if (operand.kind() != Kind.TEXT) {
			throw new Unsupported(operator + " with " + operand.sql() + ", which is not known to be text");
		}
	}

	private static void number(final Node operand, final String operator) {
		if (operand.kind() != Kind.NUMBER) {
			throw new Unsupported(operator + " with " + operand.sql() + ", which is not known to be a number");
		}
	}

	private static boolean nullable(final List<Node> arguments) {
		return arguments.stream().anyMatch(Node::nullable);
	}

	private static String join(final List<Node> arguments) {
		return String.join(", ", arguments.stream().map(Node::sql).toList());
	}
}
