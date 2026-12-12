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
		TEXT, NUMBER, TEMPORAL, INTERVAL, BOOLEAN, UNKNOWN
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
	 * @param integer  whether it is an integer number literal or integer arithmetic
	 *                 of them
	 * @param nullable whether it can be NULL
	 */
	private record Node(String sql, Kind kind, boolean integer, boolean nullable, Long value, String text,
			TemporalKind temporal, List<Part> interval, Column column) {
		Node(final String sql, final Kind kind, final boolean integer, final boolean nullable, final Long value,
				final String text, final TemporalKind temporal, final List<Part> interval) {
			this(sql, kind, integer, nullable, value, text, temporal, interval, null);
		}

		Node(final String sql, final Kind kind, final boolean integer, final boolean nullable) {
			this(sql, kind, integer, nullable, null, null, null, null, null);
		}

		Node group() {
			return new Node("(" + sql + ")", kind, integer, nullable, value, text, temporal, interval, column);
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
	 * @param computed    whether the expression calls a function or computes a
	 *                    value with an operator, beyond comparing columns with
	 *                    literals
	 */
	record Rewrite(String sql, List<String> notes, List<String> mappings, String unsupported,
			List<DefaultValueMigration.Result> terms, boolean computed) {
		Rewrite(final String sql, final List<String> notes, final List<String> mappings, final String unsupported,
				final List<DefaultValueMigration.Result> terms) {
			this(sql, notes, mappings, unsupported, terms, false);
		}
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
					"add_months", "cast", "convert", "datediff", "iif", "nullif", "nvl2", "decode").stream())
			.collect(java.util.stream.Collectors.toUnmodifiableSet());

	private static final Set<String> MULTI_WORD_TYPES = Set.of("character varying", "double precision", "bit varying",
			"timestamp without time zone", "timestamp with time zone", "time without time zone", "time with time zone");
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
	/** CHECK conditions: columns by lower-case name, and how to write a name. */
	private java.util.Map<String, Column> columns = java.util.Map.of();
	private java.util.function.UnaryOperator<String> quote = java.util.function.UnaryOperator.identity();
	/**
	 * Queries (view definitions): columns by lower-case table name or alias, for
	 * {@code alias.column}. Aggregate functions are read only in queries.
	 */
	private java.util.Map<String, java.util.Map<String, Column>> qualified;
	private boolean textCompared;
	/** Whether a function, an operator or the current user/time was used. */
	private boolean computed;
	/**
	 * Writes a comparable form: IN as equalities joined by OR, BETWEEN as two
	 * comparisons, and the terms of OR sorted, as products store them in other
	 * forms.
	 */
	private boolean canonical;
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
		return rewrite(sql, source, target, column, mappings, temporal, null);
	}

	/**
	 * @param typeWriter writes a cast type for the target, or {@code null}
	 */
	static Rewrite rewrite(final String sql, final DefaultExpressionSupport source,
			final DefaultExpressionSupport target, final Column column,
			final List<DefaultValueMigration.Mapping> mappings,
			final java.util.function.Function<String, DefaultValueMigration.Result> temporal,
			final java.util.function.Function<TypeSpec, String> typeWriter) {
		final List<Token> all = DefaultExpressionTokens.tokenize(sql);
		if (all == null || DefaultExpressionTokens.unwrap(all).isEmpty()) {
			return new Rewrite(null, List.of(), List.of(), "unreadable SQL", List.of());
		}
		final var rewriter = new DefaultExpressionRewriter(sql, DefaultExpressionTokens.unwrap(all), source, target,
				column, mappings == null ? List.of() : mappings, temporal);
		rewriter.typeWriter = typeWriter;
		try {
			final Node node = rewriter.expression();
			if (rewriter.position < rewriter.tokens.size()) {
				throw rewriter.unsupportedHere();
			}
			if (node.kind() == Kind.INTERVAL) {
				throw new Unsupported("an interval without a date/time");
			}
			if (node.kind() == Kind.BOOLEAN) {
				throw new Unsupported("a condition");
			}
			return new Rewrite(target.expressionDefault(node.sql()), List.copyOf(rewriter.notes),
					List.copyOf(rewriter.applied), null, List.copyOf(rewriter.terms));
		} catch (final Unsupported unsupported) {
			return new Rewrite(null, List.copyOf(rewriter.notes), List.copyOf(rewriter.applied),
					unsupported.getMessage(), List.copyOf(rewriter.terms));
		}
	}

	/**
	 * Converts a CHECK condition, whose names refer to the table's columns.
	 *
	 * @param sql      source condition
	 * @param columns  target columns
	 * @param quote    writes a column name for the target
	 * @param mappings job mappings; function mappings apply to every call
	 */
	static Rewrite rewriteCondition(final String sql, final DefaultExpressionSupport source,
			final DefaultExpressionSupport target, final List<Column> columns,
			final java.util.function.UnaryOperator<String> quote, final List<DefaultValueMigration.Mapping> mappings) {
		return rewriteCondition(sql, source, target, columns, quote, mappings, false);
	}

	/**
	 * @param canonical whether to write the comparable form that
	 *                  {@link CheckConditionMigration#equivalent} compares
	 */
	static Rewrite rewriteCondition(final String sql, final DefaultExpressionSupport source,
			final DefaultExpressionSupport target, final List<Column> columns,
			final java.util.function.UnaryOperator<String> quote, final List<DefaultValueMigration.Mapping> mappings,
			final boolean canonical) {
		return rewriteColumns(sql, source, target, columns, quote, mappings, canonical, true, null);
	}

	/**
	 * Converts the expression of a computed column, whose names refer to the
	 * table's columns.
	 *
	 * @param typeWriter writes a cast type for the target
	 */
	static Rewrite rewriteValue(final String sql, final DefaultExpressionSupport source,
			final DefaultExpressionSupport target, final List<Column> columns,
			final java.util.function.UnaryOperator<String> quote, final List<DefaultValueMigration.Mapping> mappings,
			final java.util.function.Function<TypeSpec, String> typeWriter) {
		return rewriteColumns(sql, source, target, columns, quote, mappings, false, false, typeWriter);
	}

	/**
	 * Converts an expression or condition of a query (a view definition), whose
	 * names refer to the columns of the tables it reads, also as
	 * {@code alias.column}.
	 *
	 * @param tables columns by lower-case table name or alias
	 */
	static Rewrite rewriteQueryPart(final String sql, final DefaultExpressionSupport source,
			final DefaultExpressionSupport target, final java.util.Map<String, java.util.Map<String, Column>> tables,
			final java.util.function.UnaryOperator<String> quote, final List<DefaultValueMigration.Mapping> mappings,
			final boolean condition, final java.util.function.Function<TypeSpec, String> typeWriter) {
		final var all = new ArrayList<Column>();
		final var seen = new java.util.HashSet<String>();
		for (final var table : tables.values())
			for (final Column column : table.values())
				if (seen.add(column.getName().toLowerCase(Locale.ROOT)))
					all.add(column);
		return rewriteColumns(sql, source, target, all, quote, mappings, false, condition, typeWriter, tables);
	}

	private static Rewrite rewriteColumns(final String sql, final DefaultExpressionSupport source,
			final DefaultExpressionSupport target, final List<Column> columns,
			final java.util.function.UnaryOperator<String> quote, final List<DefaultValueMigration.Mapping> mappings,
			final boolean canonical, final boolean condition,
			final java.util.function.Function<TypeSpec, String> typeWriter) {
		return rewriteColumns(sql, source, target, columns, quote, mappings, canonical, condition, typeWriter, null);
	}

	private static Rewrite rewriteColumns(final String sql, final DefaultExpressionSupport source,
			final DefaultExpressionSupport target, final List<Column> columns,
			final java.util.function.UnaryOperator<String> quote, final List<DefaultValueMigration.Mapping> mappings,
			final boolean canonical, final boolean condition,
			final java.util.function.Function<TypeSpec, String> typeWriter,
			final java.util.Map<String, java.util.Map<String, Column>> qualified) {
		final List<Token> all = DefaultExpressionTokens.tokenize(sql);
		if (all == null || DefaultExpressionTokens.unwrap(all).isEmpty()) {
			return new Rewrite(null, List.of(), List.of(), "unreadable SQL", List.of());
		}
		// Literals in a condition are written as text, whatever they are compared with.
		final Column literal = new Column("literal").setDataType(com.sqlapp.data.db.datatype.DataType.VARCHAR);
		final var rewriter = new DefaultExpressionRewriter(sql, DefaultExpressionTokens.unwrap(all), source, target,
				literal, mappings == null ? List.of() : mappings, null);
		final var byName = new java.util.LinkedHashMap<String, Column>();
		columns.forEach(column -> byName.put(column.getName().toLowerCase(Locale.ROOT), column));
		rewriter.columns = byName;
		rewriter.quote = quote;
		rewriter.canonical = canonical;
		rewriter.typeWriter = typeWriter;
		rewriter.qualified = qualified;
		try {
			final Node node = rewriter.condition();
			if (rewriter.position < rewriter.tokens.size()) {
				throw rewriter.unsupportedHere();
			}
			if (condition && node.kind() != Kind.BOOLEAN && !isBooleanColumn(node)) {
				throw new Unsupported(node.sql() + ", which is not a condition");
			}
			if (!condition && node.kind() == Kind.INTERVAL) {
				throw new Unsupported("an interval without a date/time");
			}
			if (rewriter.textCompared) {
				rewriter.notes.add("text comparisons follow the target's collation (case and trailing spaces)");
			}
			return new Rewrite(node.sql(), List.copyOf(rewriter.notes), List.copyOf(rewriter.applied), null, List.of(),
					rewriter.computed);
		} catch (final Unsupported unsupported) {
			return new Rewrite(null, List.copyOf(rewriter.notes), List.copyOf(rewriter.applied),
					unsupported.getMessage(), List.of());
		}
	}

	private static boolean isBooleanColumn(final Node node) {
		return node.column() != null && node.column().getDataType() != null && node.column().getDataType().isBoolean();
	}

	private static Node condition(final String sql) {
		return new Node(sql, Kind.BOOLEAN, false, true);
	}

	/** Separates the terms of OR in the comparable form. */
	private static final String OR_TERMS = "\u0001";

	/** The terms of OR of a condition in the comparable form. */
	private static List<String> terms(final Node node) {
		if (node.text() != null && node.kind() == Kind.BOOLEAN) {
			return List.of(node.text().split(OR_TERMS));
		}
		return List.of(node.sql());
	}

	private static Node disjunction(final List<String> terms) {
		final List<String> sorted = terms.stream()
				.sorted(java.util.Comparator.comparing(term -> term.replaceAll("[()\\s]", "").toLowerCase(Locale.ROOT)))
				.toList();
		return new Node(String.join(" OR ", sorted), Kind.BOOLEAN, false, true, null, String.join(OR_TERMS, sorted),
				null, null);
	}

	/** {@code OR}. */
	private Node condition() {
		Node left = conjunction();
		while (peek(0) != null && peek(0).isKeyword("OR")) {
			position++;
			final Node right = conjunction();
			if (canonical) {
				final var terms = new ArrayList<>(terms(bool(left)));
				terms.addAll(terms(bool(right)));
				left = disjunction(terms);
				continue;
			}
			left = condition(bool(left).sql() + " OR " + bool(right).sql());
		}
		return left;
	}

	/** {@code AND}. */
	private Node conjunction() {
		Node left = negation();
		while (peek(0) != null && peek(0).isKeyword("AND")) {
			position++;
			final Node right = negation();
			left = condition(bool(left).sql() + " AND " + bool(right).sql());
		}
		return left;
	}

	private Node negation() {
		if (peek(0) != null && peek(0).isKeyword("NOT")) {
			position++;
			return condition("NOT " + bool(negation()).sql());
		}
		// A query's EXISTS (subquery); the subquery is converted on its own.
		if (qualified != null && peek(0) != null && peek(0).isKeyword("EXISTS") && peek(1) != null
				&& peek(1).isSymbol("(") && peek(2) != null && isSubquery(peek(2)) && peek(3) != null
				&& peek(3).isSymbol(")")) {
			final String name = peek(2).text();
			position += 4;
			final Node exists = condition("EXISTS (" + name + ")");
			// MySQL writes NOT EXISTS in views as exists(...) IS FALSE.
			if (peek(0) != null && peek(0).isKeyword("IS")) {
				final int at = position;
				position++;
				final boolean not = peek(0) != null && peek(0).isKeyword("NOT");
				if (not) {
					position++;
				}
				final Node tested = booleanTest(exists, not);
				if (tested != null) {
					return tested;
				}
				position = at;
			}
			return exists;
		}
		return predicate();
	}

	/**
	 * {@code cond IS [NOT] TRUE/FALSE} at the current position, after IS [NOT];
	 * {@code null} when TRUE or FALSE does not follow.
	 */
	private Node booleanTest(final Node left, final boolean not) {
		if (peek(0) == null || !(peek(0).isKeyword("TRUE") || peek(0).isKeyword("FALSE"))
				|| left.kind() != Kind.BOOLEAN) {
			return null;
		}
		final boolean value = peek(0).isKeyword("TRUE");
		position++;
		final String test = (not ? "IS NOT " : "IS ") + (value ? "TRUE" : "FALSE");
		if (target.supportsBooleanTests()) {
			return condition("(" + left.sql() + ") " + test);
		}
		if (!left.sql().startsWith("EXISTS (")) {
			// EXISTS is never NULL, so it is exact there.
			notes.add(test + " is written as " + (value == !not ? "the condition" : "NOT")
					+ "; they differ only when the condition is NULL (unknown), which WHERE treats as false");
		}
		return value == !not ? condition("(" + left.sql() + ")") : condition("NOT (" + left.sql() + ")");
	}

	/** A placeholder for a subquery of a view query. */
	private boolean isSubquery(final Token token) {
		return qualified != null && token.type() == Type.IDENTIFIER && token.text().matches("sqlapp_subquery_\\d+__");
	}

	private Node bool(final Node node) {
		if (node.kind() == Kind.BOOLEAN) {
			return node;
		}
		if (isBooleanColumn(node)) {
			return condition(node.sql() + " = " + target.booleanLiteral(true, node.column()));
		}
		throw new Unsupported(node.sql() + ", which is not a condition");
	}

	/** Comparison operator at the current position, or {@code null}. */
	private String comparison() {
		final Token first = peek(0);
		if (first == null || first.type() != Type.SYMBOL) {
			return null;
		}
		final Token second = peek(1);
		final boolean joined = second != null && second.type() == Type.SYMBOL && second.start() == first.end();
		final String pair = joined ? first.text() + second.text() : null;
		if (pair != null && Set.of("<=", ">=", "<>", "!=", "~~").contains(pair)) {
			position += 2;
			return pair;
		}
		if (pair != null && "!~".equals(pair) && peek(2) != null && peek(2).isSymbol("~")) {
			position += 3;
			return "!~~";
		}
		if (first.isSymbol("=") || first.isSymbol("<") || first.isSymbol(">")) {
			position++;
			return first.text();
		}
		return null;
	}

	/** Comparison, IS NULL, IN, BETWEEN and LIKE. */
	private Node predicate() {
		final Node left = expression();
		final int start = position;
		final String operator = comparison();
		if (operator != null) {
			if ("~~".equals(operator) || "!~~".equals(operator)) {
				return like(left, "!~~".equals(operator), cast(expression()), null);
			}
			if (peek(0) != null
					&& (peek(0).isKeyword("ANY") || peek(0).isKeyword("SOME") || peek(0).isKeyword("ALL"))) {
				return quantified(left, operator, start);
			}
			final Node right = expression();
			return compare(left, "!=".equals(operator) ? "<>" : operator, right);
		}
		boolean not = false;
		if (peek(0) != null && peek(0).isKeyword("IS")) {
			position++;
			if (peek(0) != null && peek(0).isKeyword("NOT")) {
				position++;
				not = true;
			}
			final Node tested = booleanTest(left, not);
			if (tested != null) {
				return tested;
			}
			if (peek(0) == null || !peek(0).isKeyword("NULL")) {
				throw unsupportedHere();
			}
			position++;
			return condition(left.sql() + (not ? " IS NOT NULL" : " IS NULL"));
		}
		if (peek(0) != null && peek(0).isKeyword("NOT") && peek(1) != null
				&& (peek(1).isKeyword("IN") || peek(1).isKeyword("BETWEEN") || peek(1).isKeyword("LIKE"))) {
			position++;
			not = true;
		}
		if (peek(0) != null && peek(0).isKeyword("IN")) {
			position++;
			expect("(");
			final var items = new ArrayList<Node>();
			items.add(expression());
			while (symbol(",")) {
				position++;
				items.add(expression());
			}
			expect(")");
			return in(left, not, items);
		}
		if (peek(0) != null && peek(0).isKeyword("BETWEEN")) {
			position++;
			final Node low = expression();
			if (peek(0) == null || !peek(0).isKeyword("AND")) {
				throw unsupportedHere();
			}
			position++;
			final Node high = expression();
			text(left, low, high);
			if (canonical && !not) {
				return condition(left.sql() + " >= " + literal(left, low).sql() + " AND " + left.sql() + " <= "
						+ literal(left, high).sql());
			}
			return condition(left.sql() + (not ? " NOT BETWEEN " : " BETWEEN ") + literal(left, low).sql() + " AND "
					+ literal(left, high).sql());
		}
		if (peek(0) != null && peek(0).isKeyword("LIKE")) {
			position++;
			final Node pattern = expression();
			Node escape = null;
			if (peek(0) != null && peek(0).isKeyword("ESCAPE")) {
				position++;
				escape = expression();
			}
			return like(left, not, pattern, escape);
		}
		if (not) {
			throw unsupportedHere();
		}
		return left;
	}

	/** Records a text comparison, whose result depends on collations. */
	private void text(final Node... operands) {
		for (final Node operand : operands) {
			if (operand.kind() == Kind.TEXT) {
				textCompared = true;
			}
		}
	}

	/** A 0/1 or TRUE/FALSE literal compared with a boolean column. */
	private Node literal(final Node column, final Node value) {
		if (!isBooleanColumn(column)) {
			return value;
		}
		if (value.value() != null && (value.value() == 0 || value.value() == 1)) {
			return new Node(target.booleanLiteral(value.value() == 1, column.column()), Kind.UNKNOWN, false, false);
		}
		if ("TRUE".equals(value.text()) || "FALSE".equals(value.text())) {
			return new Node(target.booleanLiteral("TRUE".equals(value.text()), column.column()), Kind.UNKNOWN, false,
					false);
		}
		return value;
	}

	private Node compare(final Node left, final String operator, final Node right) {
		if (left.kind() == Kind.BOOLEAN || right.kind() == Kind.BOOLEAN) {
			throw new Unsupported(operator + " between conditions");
		}
		text(left, right);
		return condition(literal(right, left).sql() + " " + operator + " " + literal(left, right).sql());
	}

	private Node in(final Node left, final boolean not, final List<Node> items) {
		text(left);
		text(items.toArray(Node[]::new));
		if (canonical && !not) {
			return disjunction(items.stream().map(item -> left.sql() + " = " + literal(left, item).sql()).toList());
		}
		return condition(left.sql() + (not ? " NOT IN (" : " IN (")
				+ String.join(", ", items.stream().map(item -> literal(left, item).sql()).toList()) + ")");
	}

	private Node like(final Node left, final boolean not, final Node pattern, final Node escape) {
		text(left, pattern);
		textCompared = true;
		if (pattern.text() != null && pattern.text().indexOf('[') >= 0
				&& source.likeCharacterClasses() != target.likeCharacterClasses()) {
			notes.add("[...] in the LIKE pattern " + pattern.sql() + " is a character class only in SQL Server");
		}
		return condition(left.sql() + (not ? " NOT LIKE " : " LIKE ") + pattern.sql()
				+ (escape == null ? "" : " ESCAPE " + escape.sql()));
	}

	/**
	 * PostgreSQL {@code x = ANY (ARRAY[...])} and {@code x <> ALL (ARRAY[...])}.
	 */
	private Node quantified(final Node left, final String operator, final int start) {
		final boolean all = peek(0).isKeyword("ALL");
		position++;
		expect("(");
		final Token array = peek(0);
		final Token items = peek(1);
		if (array == null || !array.isKeyword("ARRAY") || items == null || items.type() != Type.QUOTED_IDENTIFIER
				|| sql.charAt(items.start()) != '[') {
			throw new Unsupported(sql.substring(tokens.get(start).start(), array == null ? sql.length() : array.end()));
		}
		position += 2;
		expect(")");
		final boolean in = "=".equals(operator) && !all;
		final boolean notIn = ("<>".equals(operator) || "!=".equals(operator)) && all;
		if (!in && !notIn) {
			throw new Unsupported(operator + (all ? " ALL" : " ANY"));
		}
		final String inner = sql.substring(items.start() + 1, items.end() - 1);
		final List<Token> innerTokens = DefaultExpressionTokens.tokenize(inner);
		if (innerTokens == null || innerTokens.isEmpty()) {
			throw new Unsupported("ARRAY[" + inner + "]");
		}
		final var list = new DefaultExpressionRewriter(inner, innerTokens, source, target, column, mappings, temporal);
		list.columns = columns;
		list.quote = quote;
		final var values = new ArrayList<Node>();
		values.add(list.cast(list.expression()));
		while (list.symbol(",")) {
			list.position++;
			values.add(list.cast(list.expression()));
		}
		if (list.position < innerTokens.size()) {
			throw list.unsupportedHere();
		}
		notes.addAll(list.notes);
		applied.addAll(list.applied);
		return in(left, notIn, values);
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
			computed = true;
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
			computed = true;
			final Node right = unary();
			number(left, operator);
			number(right, operator);
			final boolean integer = left.integer() && right.integer();
			final boolean nullable = left.nullable() || right.nullable();
			if ("%".equals(operator)) {
				left = new Node(target.modulo(left.sql(), right.sql()), Kind.NUMBER, integer, nullable);
				continue;
			}
			if ("/".equals(operator) && integer
					&& source.integerDivisionTruncates() != target.integerDivisionTruncates()) {
				notes.add(left.sql() + " / " + right.sql()
						+ (source.integerDivisionTruncates()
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
			// A type is one word, or a known name of several (character varying): a
			// keyword can follow, as in 'big'::text ELSE.
			while (peek(0) != null && peek(0).type() == Type.IDENTIFIER && (words.isEmpty() || MULTI_WORD_TYPES.stream()
					.anyMatch(name -> name.startsWith(String.join(" ", words) + " " + peek(0).lower())))) {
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
			if ("date".equals(type)) {
				node = castToDate(node, "::date");
				continue;
			}
			if (TEXT_TYPES.contains(type) && node.kind() == Kind.TEXT) {
				continue;
			}
			if (NUMBER_TYPES.contains(type) && node.kind() == Kind.NUMBER) {
				continue;
			}
			final int end = position;
			position = start + 1;
			final TypeSpec spec = typeSpec("::");
			if (position != end) {
				throw new Unsupported("::" + type);
			}
			node = castTo(node, spec, "::" + type);
		}
		return node;
	}

	/**
	 * A type written in a cast.
	 *
	 * @param type    data type
	 * @param length  length or precision, or {@code null}
	 * @param scale   scale, or {@code null}
	 * @param written as written
	 */
	record TypeSpec(com.sqlapp.data.db.datatype.DataType type, Long length, Integer scale, String written) {
	}

	/**
	 * Writes a cast type for the target, or returns {@code null} when it cannot.
	 */
	private java.util.function.Function<TypeSpec, String> typeWriter;

	/**
	 * Text and number types of a cast: {@code varchar(10)}, {@code [varchar](10)},
	 * {@code numeric(10,2)}.
	 */
	private TypeSpec typeSpec(final String context) {
		final int start = position;
		final var words = new ArrayList<String>();
		while (peek(0) != null && (peek(0).type() == Type.IDENTIFIER || peek(0).type() == Type.QUOTED_IDENTIFIER)) {
			words.add(peek(0).lower());
			position++;
		}
		Long length = null;
		Integer scale = null;
		if (symbol("(")) {
			position++;
			if (peek(0) == null || peek(0).type() != Type.NUMBER) {
				throw new Unsupported(
						context + " " + String.join(" ", words) + "(" + (peek(0) == null ? "" : peek(0).text()) + ")");
			}
			length = Long.valueOf(peek(0).text());
			position++;
			if (symbol(",")) {
				position++;
				if (peek(0) == null || peek(0).type() != Type.NUMBER) {
					throw unsupportedHere();
				}
				scale = Integer.valueOf(peek(0).text());
				position++;
			}
			expect(")");
		}
		final String name = String.join(" ", words);
		final var type = switch (name) {
		case "varchar", "character varying", "varchar2" -> com.sqlapp.data.db.datatype.DataType.VARCHAR;
		case "nvarchar", "nvarchar2", "national character varying" -> com.sqlapp.data.db.datatype.DataType.NVARCHAR;
		case "char", "character", "bpchar" -> com.sqlapp.data.db.datatype.DataType.CHAR;
		case "nchar", "national character" -> com.sqlapp.data.db.datatype.DataType.NCHAR;
		case "int", "integer", "int4", "signed", "signed integer" -> com.sqlapp.data.db.datatype.DataType.INT;
		case "bigint", "int8" -> com.sqlapp.data.db.datatype.DataType.BIGINT;
		case "smallint", "int2" -> com.sqlapp.data.db.datatype.DataType.SMALLINT;
		case "numeric", "decimal", "number" -> com.sqlapp.data.db.datatype.DataType.DECIMAL;
		case "date" -> com.sqlapp.data.db.datatype.DataType.DATE;
		default -> null;
		};
		if (type == null || words.isEmpty()) {
			throw new Unsupported(context + " "
					+ sql.substring(tokens.get(start).start(), tokens.get(Math.max(start, position - 1)).end()));
		}
		return new TypeSpec(type, length, scale,
				sql.substring(tokens.get(start).start(), tokens.get(position - 1).end()));
	}

	/** {@code CAST(operand AS type)} for the target. */
	private Node castTo(final Node operand, final TypeSpec spec, final String written) {
		computed = true;
		if (spec.type() == com.sqlapp.data.db.datatype.DataType.DATE) {
			return castToDate(operand, written);
		}
		final boolean text = spec.type().isCharacter();
		Long length = spec.length();
		if (text && length == null) {
			length = source.defaultCastLength();
			if (length == null) {
				throw new Unsupported(written + " without a length");
			}
		}
		if (!text && spec.type() == com.sqlapp.data.db.datatype.DataType.DECIMAL && length == null) {
			throw new Unsupported(written + " without a precision");
		}
		final var resolved = new TypeSpec(spec.type(), length, spec.scale(), spec.written());
		String type = target.castType(resolved.type(), resolved.length(), resolved.scale());
		if (type == null && typeWriter != null) {
			type = typeWriter.apply(resolved);
		}
		if (type == null) {
			throw new Unsupported(written + " (no cast type for the target)");
		}
		return new Node("CAST(" + operand.sql() + " AS " + type + ")", text ? Kind.TEXT : Kind.NUMBER,
				!text && spec.type() != com.sqlapp.data.db.datatype.DataType.DECIMAL, operand.nullable());
	}

	/**
	 * {@code CAST(x AS type)}, SQL Server {@code CONVERT(type, x)}, MySQL
	 * {@code CONVERT(x, type)}.
	 */
	private Node castCall(final String name, final String written) {
		position++;
		if ("cast".equals(name)) {
			final Node operand = expression();
			if (peek(0) == null || !peek(0).isKeyword("AS")) {
				throw unsupportedHere();
			}
			position++;
			final TypeSpec spec = typeSpec(written + "()");
			expect(")");
			return castTo(operand, spec, written + "()");
		}
		if (source.convertTypeFirst()) {
			final TypeSpec spec = typeSpec(written + "()");
			expect(",");
			final Node operand = expression();
			if (symbol(",")) {
				throw new Unsupported(written + "() with a style");
			}
			expect(")");
			return castTo(operand, spec, written + "()");
		}
		final Node operand = expression();
		if (!symbol(",")) {
			throw new Unsupported(written + "() with USING");
		}
		position++;
		final TypeSpec spec = typeSpec(written + "()");
		expect(")");
		return castTo(operand, spec, written + "()");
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
			final Node inner = condition();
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
			if (isSubquery(token) && (next == null || !next.isSymbol("."))) {
				// (SELECT ...): a value or an IN list, converted on its own.
				position++;
				return new Node(token.text(), Kind.UNKNOWN, false, true);
			}
			final Token third = peek(2);
			// schema.table.column (MySQL writes views so): the schema is dropped.
			if (qualified != null && (token.type() == Type.IDENTIFIER || token.type() == Type.QUOTED_IDENTIFIER)
					&& next != null && next.isSymbol(".") && third != null && peek(3) != null && peek(3).isSymbol(".")
					&& peek(4) != null
					&& (peek(4).type() == Type.IDENTIFIER || peek(4).type() == Type.QUOTED_IDENTIFIER)
					&& (peek(5) == null || !peek(5).isSymbol("(") && !peek(5).isSymbol("."))
					&& qualified.containsKey(third.lower())) {
				position += 2;
				return primary();
			}
			if (qualified != null && (token.type() == Type.IDENTIFIER || token.type() == Type.QUOTED_IDENTIFIER)
					&& next != null && next.isSymbol(".") && third != null
					&& (third.type() == Type.IDENTIFIER || third.type() == Type.QUOTED_IDENTIFIER)
					&& (peek(3) == null || !peek(3).isSymbol("(") && !peek(3).isSymbol("."))) {
				final var table = qualified.get(token.lower());
				final Column found = table == null ? null : table.get(third.lower());
				if (found == null) {
					throw new Unsupported(token.text() + "." + third.text() + " (no such column)");
				}
				position += 3;
				final Node node = columnNode(found);
				return new Node(quote.apply(token.text()) + "." + node.sql(), node.kind(), node.integer(),
						node.nullable(), null, null, node.temporal(), null, found);
			}
			final Column referenced = !columns.isEmpty()
					&& (token.type() == Type.IDENTIFIER || token.type() == Type.QUOTED_IDENTIFIER)
					&& (next == null || !next.isSymbol("(") && !next.isSymbol(".")) ? columns.get(token.lower()) : null;
			if (referenced != null) {
				position++;
				return columnNode(referenced);
			}
			if (!columns.isEmpty() && (token.isKeyword("TRUE") || token.isKeyword("FALSE"))) {
				position++;
				final String value = token.text().toUpperCase(Locale.ROOT);
				return new Node(value, Kind.UNKNOWN, false, false, null, value, null, null);
			}
			if (token.isKeyword("CASE")) {
				return caseExpression();
			}
			if (token.isKeyword("DATE") && next != null && next.type() == Type.STRING) {
				position += 2;
				return dateOperand(new Node(next.text(), Kind.TEXT, false, false, null, next.text(), null, null),
						"DATE");
			}
			if (token.isKeyword("INTERVAL") && next != null && (next.type() == Type.STRING || next.type() == Type.NUMBER
					|| next.isSymbol("(") || next.isSymbol("-"))) {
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
		computed = true;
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
		TemporalKind kind = target.storedKind(column);
		if (kind == null && source.parse(term, column) instanceof DefaultExpression.CurrentTime current) {
			// Inside a function of a column that is not a date/time, such as DATEDIFF.
			kind = current.semantics().kind();
		}
		return new Node(result.targetExpression(), Kind.TEMPORAL, false, false, null, null, kind, null);
	}

	/**
	 * {@code INTERVAL '30 days'}, {@code INTERVAL '30' DAY(3)},
	 * {@code INTERVAL 30 DAY}.
	 */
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
	 * A unit word: in intervals {@code m} is minutes (PostgreSQL), in DATEADD it is
	 * months (SQL Server).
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

	/**
	 * PostgreSQL interval text: {@code 30 days}, {@code 1 year 2 mons},
	 * {@code 1 day 02:00:00}.
	 */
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
	 * Date/time plus or minus an interval or a number of days, or intervals added
	 * together; {@code null} when neither side is a date/time or an interval.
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
		if (minus && left.kind() == Kind.TEMPORAL && right.kind() == Kind.TEMPORAL && source.subtractsDatesToDays()
				&& left.temporal() == TemporalKind.DATE && right.temporal() == TemporalKind.DATE) {
			return dateDiff(DateUnit.DAY, right, left, operator);
		}
		if (left.kind() == Kind.TEMPORAL || right.kind() == Kind.TEMPORAL || left.kind() == Kind.INTERVAL
				|| right.kind() == Kind.INTERVAL) {
			throw new Unsupported(operator + " between " + left.sql() + " and " + right.sql());
		}
		return null;
	}

	/**
	 * @param keepsMonthEnd whether the source keeps the last day of a month (Oracle
	 *                      ADD_MONTHS)
	 */
	private Node dateAdd(final Node date, final List<Part> parts, final boolean keepsMonthEnd) {
		String result = date.sql();
		for (final Part part : parts) {
			if (part.amount() == 0) {
				continue;
			}
			if ((part.unit() == DateUnit.MONTH || part.unit() == DateUnit.YEAR)
					&& keepsMonthEnd != target.addMonthsKeepsMonthEnd()) {
				notes.add("adding months "
						+ (keepsMonthEnd ? "keeps the last day of a month in the source"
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

	private Node columnNode(final Column referenced) {
		final var type = referenced.getDataType();
		final Kind kind = type == null ? Kind.UNKNOWN
				: type.isCharacter() ? Kind.TEXT
						: type.isNumeric() ? Kind.NUMBER : type.isDateTime() ? Kind.TEMPORAL : Kind.UNKNOWN;
		return new Node(quote.apply(referenced.getName()), kind, false, true, null, null,
				kind == Kind.TEMPORAL ? target.storedKind(referenced) : null, null, referenced);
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
		computed = true;
		final String user = target.currentUser();
		if (user == null) {
			throw new Unsupported(term + " (the target has no users)");
		}
		notes.add(term + " becomes " + user
				+ ": login and database user names, and domain or host parts, can differ between the products");
		return new Node(user, Kind.TEXT, false, false);
	}

	private Node call(final List<String> names, final int start) {
		computed = true;
		final int open = position;
		final String written = sql.substring(tokens.get(start).start(), tokens.get(open).start()).trim();
		final boolean mapped = mappings.stream()
				.anyMatch(mapping -> mapping instanceof DefaultValueMigration.Mapping.Function function
						&& function.matches(names));
		if (!mapped && qualified != null && names.size() == 1 && AGGREGATES.contains(names.getFirst())) {
			return aggregate(names.getFirst(), written);
		}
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
		if (!mapped && ("cast".equals(names.getFirst()) || "convert".equals(names.getFirst()))) {
			// A cast of the current date/time, such as CONVERT(date, GETDATE()), is a
			// date/time term.
			final int close = DefaultExpressionTokens.closingIndex(tokens, open);
			final Node term = close > 0 ? temporalTerm(start, close) : null;
			if (term != null) {
				position = close + 1;
				return term;
			}
			return castCall(names.getFirst(), written);
		}
		if (!mapped && "datediff".equals(names.getFirst())) {
			return datediff(written);
		}
		if (!mapped && "iif".equals(names.getFirst())) {
			// SQL Server IIF(condition, then, else).
			position++;
			final Node when = bool(condition());
			expect(",");
			final Node then = expression();
			expect(",");
			final Node otherwise = expression();
			expect(")");
			return caseNode(List.of(when), List.of(then), otherwise);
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
			return new Node(function + "(" + join(arguments) + ")", Kind.NUMBER, true, arguments.getFirst().nullable());
		}
		case "coalesce", "isnull", "ifnull", "nvl" -> {
			arity(written, count, 2, "coalesce".equals(name) ? Integer.MAX_VALUE : 2);
			if ("isnull".equals(name)) {
				notes.add(written
						+ " returns the type of its first argument but COALESCE the type with the highest precedence");
			}
			boolean nullable = true;
			for (final Node argument : arguments) {
				nullable &= argument.nullable();
			}
			final Node type = resultType(arguments, written + "()");
			return new Node("COALESCE(" + join(arguments) + ")", type.kind(), type.integer(), nullable, null, null,
					type.temporal(), null);
		}
		case "nullif" -> {
			arity(written, count, 2, 2);
			text(arguments.get(0), arguments.get(1));
			final Node first = arguments.getFirst();
			return new Node("NULLIF(" + join(arguments) + ")", first.kind(), first.integer(), true, null, null,
					first.temporal(), null);
		}
		case "nvl2" -> {
			// Oracle NVL2(value, when not null, when null).
			arity(written, count, 3, 3);
			return caseNode(List.of(condition(arguments.get(0).sql() + " IS NOT NULL")), List.of(arguments.get(1)),
					arguments.get(2));
		}
		case "decode" -> {
			return decode(written, arguments);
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
			notes.add(written + " " + (ignoreNull
					? "treats a NULL operand as empty text but " + concatenation.sql() + " returns NULL"
					: "returns NULL for a NULL operand but " + concatenation.sql() + " treats it as empty text"));
		}
		return new Node(concatenation.sql(), Kind.TEXT, false, concatenation.ignoresNull() ? false : nullable);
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

	/**
	 * SQL Server {@code DATEDIFF(unit, start, end)} and MySQL
	 * {@code DATEDIFF(end, start)}: the number of day, month or year boundaries
	 * between two dates, ignoring the time of day.
	 */
	private Node datediff(final String written) {
		position++;
		final Token word = peek(0);
		final Token comma = peek(1);
		DateUnit unit = DateUnit.DAY;
		final boolean unitFirst = word != null && word.type() == Type.IDENTIFIER && comma != null && comma.isSymbol(",")
				&& unit(word.lower(), true) != null;
		if (unitFirst) {
			final Part part = unit(word.lower(), true);
			if (part.amount() != 1
					|| part.unit() != DateUnit.DAY && part.unit() != DateUnit.MONTH && part.unit() != DateUnit.YEAR) {
				throw new Unsupported(written + "() with unit " + word.text());
			}
			unit = part.unit();
			position += 2;
		}
		final Node first = dateOperand(expression(), written);
		expect(",");
		final Node second = dateOperand(expression(), written);
		expect(")");
		return unitFirst ? dateDiff(unit, first, second, written + "()")
				: dateDiff(DateUnit.DAY, second, first, written + "()");
	}

	private static final java.util.Set<String> AGGREGATES = java.util.Set.of("count", "sum", "avg", "min", "max");

	/** COUNT, SUM, AVG, MIN and MAX in a query, with DISTINCT and COUNT(*). */
	private Node aggregate(final String name, final String written) {
		position++;
		final boolean distinct = peek(0) != null && peek(0).isKeyword("DISTINCT");
		if (distinct) {
			position++;
		}
		final String prefix = name.toUpperCase(Locale.ROOT) + "(" + (distinct ? "DISTINCT " : "");
		if ("count".equals(name) && !distinct && symbol("*")) {
			position++;
			expect(")");
			return new Node("COUNT(*)", Kind.NUMBER, true, false);
		}
		final Node argument = expression();
		expect(")");
		return switch (name) {
		case "count" -> new Node(prefix + argument.sql() + ")", Kind.NUMBER, true, false);
		case "avg" -> {
			if (argument.integer() || argument.column() != null && java.util.EnumSet
					.of(com.sqlapp.data.db.datatype.DataType.TINYINT, com.sqlapp.data.db.datatype.DataType.SMALLINT,
							com.sqlapp.data.db.datatype.DataType.INT, com.sqlapp.data.db.datatype.DataType.BIGINT)
					.contains(argument.column().getDataType())) {
				notes.add(written
						+ "() of integers is an integer on SQL Server but a decimal on PostgreSQL, MySQL and Oracle");
			}
			yield new Node(prefix + argument.sql() + ")", Kind.NUMBER, false, true);
		}
		default -> new Node(prefix + argument.sql() + ")", argument.kind(), argument.integer(), true, null, null,
				argument.temporal(), null);
		};
	}

	/**
	 * {@code CASE [subject] WHEN ... THEN ... [ELSE ...] END}. The simple form is
	 * written as searched conditions, so a compared boolean column or literal is
	 * converted like any comparison.
	 */
	private Node caseExpression() {
		position++;
		final Node subject = peek(0) != null && peek(0).isKeyword("WHEN") ? null : expression();
		final var whens = new ArrayList<Node>();
		final var thens = new ArrayList<Node>();
		while (peek(0) != null && peek(0).isKeyword("WHEN")) {
			position++;
			whens.add(subject == null ? bool(condition()) : compare(subject, "=", expression()));
			keyword("THEN");
			thens.add(expression());
		}
		if (whens.isEmpty()) {
			throw unsupportedHere();
		}
		Node otherwise = null;
		if (peek(0) != null && peek(0).isKeyword("ELSE")) {
			position++;
			otherwise = expression();
		}
		keyword("END");
		return caseNode(whens, thens, otherwise);
	}

	private void keyword(final String keyword) {
		if (peek(0) == null || !peek(0).isKeyword(keyword)) {
			throw unsupportedHere();
		}
		position++;
	}

	/**
	 * The result of a CASE. Results of different types are not converted: each
	 * product picks the result type its own way (SQL Server by type precedence,
	 * PostgreSQL rejects them).
	 */
	private Node caseNode(final List<Node> whens, final List<Node> thens, final Node otherwise) {
		computed = true;
		final var results = new ArrayList<>(thens);
		if (otherwise != null) {
			results.add(otherwise);
		}
		boolean nullable = otherwise == null;
		for (final Node result : results) {
			nullable |= result.nullable();
		}
		final Node type = resultType(results, "CASE");
		final var sqlText = new StringBuilder("CASE");
		for (int i = 0; i < whens.size(); i++) {
			sqlText.append(" WHEN ").append(whens.get(i).sql()).append(" THEN ").append(thens.get(i).sql());
		}
		if (otherwise != null) {
			sqlText.append(" ELSE ").append(otherwise.sql());
		}
		sqlText.append(" END");
		return new Node(sqlText.toString(), type.kind(), type.integer(), nullable, null, null, type.temporal(), null);
	}

	/**
	 * The common type of results that one of them is chosen from (CASE, COALESCE):
	 * kind, integer and date/time kind. Results of different kinds (NULL and
	 * untyped results aside) are unsupported: SQL Server converts them by type
	 * precedence, PostgreSQL rejects them.
	 */
	private static Node resultType(final List<Node> results, final String written) {
		Kind kind = null;
		boolean integer = true;
		TemporalKind temporal = null;
		boolean first = true;
		for (final Node result : results) {
			if (result.kind() == Kind.UNKNOWN && "NULL".equals(result.sql())) {
				continue;
			}
			if (kind == null) {
				kind = result.kind();
			} else if (kind != result.kind() && kind != Kind.UNKNOWN && result.kind() != Kind.UNKNOWN) {
				throw new Unsupported(
						written + " with results of different types (" + kind.name().toLowerCase(Locale.ROOT) + " and "
								+ result.kind().name().toLowerCase(Locale.ROOT) + ")");
			} else if (result.kind() == Kind.UNKNOWN) {
				kind = Kind.UNKNOWN;
			}
			integer &= result.integer();
			temporal = first || temporal == result.temporal() ? result.temporal() : null;
			first = false;
		}
		final Kind resultKind = kind == null ? Kind.UNKNOWN : kind;
		return new Node(null, resultKind, resultKind == Kind.NUMBER && integer, true, null, null, temporal, null);
	}

	/**
	 * Oracle {@code DECODE(value, search, result, ..., [default])}. DECODE treats
	 * two NULLs as equal, so a NULL search becomes {@code IS NULL}; a search that
	 * is not a literal could be NULL at run time and is unsupported.
	 */
	private Node decode(final String written, final List<Node> arguments) {
		if (arguments.size() < 3) {
			throw new Unsupported(written + "() with " + arguments.size() + " arguments");
		}
		final Node value = arguments.getFirst();
		final var whens = new ArrayList<Node>();
		final var thens = new ArrayList<Node>();
		int i = 1;
		for (; i + 1 < arguments.size(); i += 2) {
			final Node search = arguments.get(i);
			if ("NULL".equals(search.sql())) {
				whens.add(condition(value.sql() + " IS NULL"));
			} else if (search.nullable() || search.column() != null) {
				throw new Unsupported(written + "() with search value " + search.sql()
						+ ", which DECODE matches even when both are NULL");
			} else {
				whens.add(compare(value, "=", search));
			}
			thens.add(arguments.get(i + 1));
		}
		return caseNode(whens, thens, i < arguments.size() ? arguments.get(i) : null);
	}

	/** A cast to a date: a date literal, or the date part of a date/time. */
	private Node castToDate(final Node operand, final String written) {
		if (operand.kind() == Kind.TEXT) {
			return dateOperand(operand, written);
		}
		if (operand.kind() != Kind.TEMPORAL) {
			throw new Unsupported(written + " on " + operand.sql() + ", which is not a date/time");
		}
		if (operand.temporal() == TemporalKind.DATE) {
			return operand;
		}
		return new Node(target.castToDate(operand.sql()), Kind.TEMPORAL, false, operand.nullable(), null, null,
				TemporalKind.DATE, null);
	}

	/** A date/time, or a text literal holding a date ({@code '2000-01-01'}). */
	private Node dateOperand(final Node operand, final String function) {
		if (operand.kind() == Kind.TEXT && operand.text() != null && operand.text().matches("\\d{4}-\\d{2}-\\d{2}")) {
			return new Node(target.dateLiteral(operand.text()), Kind.TEMPORAL, false, false, null, null,
					TemporalKind.DATE, null);
		}
		if (operand.kind() != Kind.TEMPORAL) {
			throw new Unsupported(function + "() on " + operand.sql() + ", which is not a date/time");
		}
		return operand;
	}

	private Node dateDiff(final DateUnit unit, final Node start, final Node end, final String written) {
		computed = true;
		final String result = target.dateDiff(unit, start.sql(), end.sql());
		if (result == null) {
			throw new Unsupported(
					written + " (the target has no " + unit.name().toLowerCase(Locale.ROOT) + " difference)");
		}
		return new Node(result, Kind.NUMBER, true, start.nullable() || end.nullable());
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
