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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionTokens.Token;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionTokens.Type;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;

/**
 * Converts the query of a view between products: {@code SELECT [DISTINCT]} with
 * named expressions, {@code FROM} tables and joins, {@code WHERE},
 * {@code GROUP BY} and {@code HAVING}, whose expressions are converted like
 * computed columns and CHECK conditions. Subqueries, set operations, window
 * functions, {@code WITH}, {@code TOP}/{@code LIMIT} and {@code ORDER BY} are
 * not converted.
 */
public final class ViewQueryMigration {
	private ViewQueryMigration() {
	}

	/**
	 * Outcome.
	 *
	 * @param targetQuery the SELECT for the target, or {@code null}
	 * @param differences behavior that differs between the products
	 * @param unsupported the part without a translation, or {@code null}
	 */
	public record Result(String targetQuery, List<String> differences, String unsupported) {
		public Result {
			differences = differences == null ? List.of() : List.copyOf(differences);
		}

		public boolean converted() {
			return targetQuery != null;
		}
	}

	private static final class Unsupported extends RuntimeException {
		private static final long serialVersionUID = 1L;

		Unsupported(final String message) {
			super(message, null, false, false);
		}
	}

	private static final Set<String> CLAUSES = Set.of("select", "from", "where", "group", "having");
	private static final Set<String> SET_OPERATIONS = Set.of("union", "intersect", "except", "minus");
	private static final Set<String> REJECTED = Set.of("order", "limit", "offset", "fetch", "top", "into", "with",
			"over", "connect", "start", "pivot", "unpivot", "window", "qualify", "lateral", "apply", "for");

	/**
	 * @param definition the view definition: a SELECT, or the whole
	 *                   {@code CREATE VIEW ... AS SELECT}
	 * @param tables     source tables the query may read, by name
	 * @param renames    target table names by source table name (lower case);
	 *                   unlisted tables keep their names
	 * @return the query unchanged for the same product without renamed tables
	 */
	public static Result convert(final String definition, final List<Table> tables, final Dialect sourceDialect,
			final Dialect targetDialect, final Map<String, String> renames,
			final List<DefaultValueMigration.Mapping> mappings) {
		final List<Token> all = definition == null ? null : DefaultExpressionTokens.tokenize(definition);
		if (all == null || all.isEmpty()) {
			return new Result(null, List.of(), "unreadable SQL");
		}
		try {
			final int select = selectStart(all);
			int end = all.size();
			while (end > select && all.get(end - 1).isSymbol(";")) {
				end--;
			}
			final String query = definition.substring(all.get(select).start(), all.get(end - 1).end());
			final boolean renamed = renames != null && renames.entrySet().stream()
					.anyMatch(rename -> !rename.getKey().equalsIgnoreCase(rename.getValue()));
			if (sourceDialect == null || !renamed && sourceDialect.getProductName() != null
					&& sourceDialect.getProductName().equals(targetDialect.getProductName())) {
				// The same product reads the query as it is, unless tables are renamed.
				return new Result(query, List.of(), null);
			}
			final DefaultExpressionSupport source = sourceDialect.getDefaultExpressionSupport();
			final DefaultExpressionSupport target = targetDialect.getDefaultExpressionSupport();
			if (source == null || target == null) {
				return new Result(null, List.of(),
						"expressions of " + (source == null ? sourceDialect : targetDialect).getProductName());
			}
			final var converter = new Converter(definition, all.subList(select, end), source, target, tables,
					targetDialect, renames == null ? Map.of() : renames, mappings == null ? List.of() : mappings);
			return new Result(converter.convert(), List.copyOf(converter.differences), null);
		} catch (final Unsupported unsupported) {
			return new Result(null, List.of(), unsupported.getMessage());
		}
	}

	private static int selectStart(final List<Token> tokens) {
		if (tokens.getFirst().isKeyword("SELECT")) {
			return 0;
		}
		if (!tokens.getFirst().isKeyword("CREATE") && !tokens.getFirst().isKeyword("ALTER")) {
			throw new Unsupported(tokens.getFirst().text() + " (a view query starts with SELECT)");
		}
		for (int i = 0; i + 1 < tokens.size(); i++) {
			final Token token = tokens.get(i);
			if (token.isSymbol("(") && i > 0 && !tokens.get(i - 1).isKeyword("AS")) {
				throw new Unsupported("a view column list (name the columns in the SELECT instead)");
			}
			if (token.isKeyword("AS") && tokens.get(i + 1).isKeyword("SELECT")) {
				return i + 1;
			}
			if (token.isKeyword("AS") && tokens.get(i + 1).isSymbol("(")) {
				throw new Unsupported("a parenthesized view query");
			}
		}
		throw new Unsupported("a view query that is not a SELECT");
	}

	private static final class Converter {
		private final String sql;
		private final List<Token> tokens;
		private final DefaultExpressionSupport source;
		private final DefaultExpressionSupport target;
		private final Map<String, Table> tablesByName = new LinkedHashMap<>();
		private final Dialect targetDialect;
		private final Map<String, String> renames;
		private final List<DefaultValueMigration.Mapping> mappings;
		private final UnaryOperator<String> quote;
		/** Columns by lower-case table name or alias. */
		private final Map<String, Map<String, Column>> scope = new LinkedHashMap<>();
		private final Set<String> differences = new LinkedHashSet<>();
		private int position;

		Converter(final String sql, final List<Token> tokens, final DefaultExpressionSupport source,
				final DefaultExpressionSupport target, final List<Table> tables, final Dialect targetDialect,
				final Map<String, String> renames, final List<DefaultValueMigration.Mapping> mappings) {
			this.sql = sql;
			this.tokens = tokens;
			this.source = source;
			this.target = target;
			for (final Table table : tables) {
				tablesByName.put(table.getName().toLowerCase(Locale.ROOT), table);
			}
			this.targetDialect = targetDialect;
			this.renames = renames;
			this.mappings = mappings;
			this.quote = targetDialect::quote;
		}

		/**
		 * Whether expressions need names: the view's columns. A subquery's or a later
		 * set-operation branch's columns are not named by them.
		 */
		private boolean named = true;

		/** A child converter for a branch or subquery, sharing the settings. */
		private Converter child(final List<Token> part, final Map<String, Map<String, Column>> outer,
				final boolean named) {
			final var child = new Converter(sql, part, source, target, List.copyOf(tablesByName.values()),
					targetDialect, renames, mappings);
			child.scope.putAll(outer);
			child.named = named;
			return child;
		}

		String convert() {
			int depth = 0;
			for (final Token token : tokens) {
				if (token.isSymbol("(")) {
					depth++;
				} else if (token.isSymbol(")")) {
					depth--;
				}
				if (token.type() == Type.IDENTIFIER && REJECTED.contains(token.lower())
						&& !(token.isKeyword("FOR") && depth > 0)) {
					throw new Unsupported(token.text().toUpperCase(Locale.ROOT) + " in a view query");
				}
			}
			final String combined = setOperations();
			if (combined != null) {
				return combined;
			}
			if (tokens.getFirst().isSymbol("(")
					&& DefaultExpressionTokens.closingIndex(tokens, 0) == tokens.size() - 1) {
				return "(" + child(tokens.subList(1, tokens.size() - 1), Map.of(), named).convert() + ")";
			}
			if (!tokens.getFirst().isKeyword("SELECT")) {
				throw new Unsupported(tokens.getFirst().text() + " where a SELECT is expected");
			}
			findSubqueries();
			final Map<String, int[]> clauses = clauses();
			final int[] from = clauses.get("from");
			if (from == null) {
				throw new Unsupported("a view query without FROM");
			}
			final String fromSql = from(from[0], from[1]);
			final int[] select = clauses.get("select");
			final var result = new StringBuilder("SELECT ");
			int start = select[0];
			if (tokens.get(start).isKeyword("DISTINCT")) {
				result.append("DISTINCT ");
				start++;
			} else if (tokens.get(start).isKeyword("ALL")) {
				start++;
			}
			final var items = new ArrayList<String>();
			for (final int[] item : split(start, select[1])) {
				items.add(selectItem(item[0], item[1]));
			}
			result.append(String.join(", ", items)).append(" FROM ").append(fromSql);
			final int[] where = clauses.get("where");
			if (where != null) {
				result.append(" WHERE ").append(part(where[0], where[1], true));
			}
			final int[] group = clauses.get("group");
			if (group != null) {
				if (group[0] >= group[1] || !tokens.get(group[0]).isKeyword("BY")) {
					throw new Unsupported("GROUP without BY");
				}
				final var keys = new ArrayList<String>();
				for (final int[] key : split(group[0] + 1, group[1])) {
					keys.add(part(key[0], key[1], false));
				}
				result.append(" GROUP BY ").append(String.join(", ", keys));
			}
			final int[] having = clauses.get("having");
			if (having != null) {
				result.append(" HAVING ").append(part(having[0], having[1], true));
			}
			return result.toString();
		}

		/**
		 * {@code UNION [ALL]}, {@code INTERSECT}, {@code EXCEPT} and Oracle
		 * {@code MINUS} between SELECTs at the top level, each converted on its own.
		 *
		 * @return {@code null} without a set operation
		 */
		private String setOperations() {
			final var branches = new ArrayList<int[]>();
			final var operators = new ArrayList<String>();
			int depth = 0;
			int from = 0;
			for (int i = 0; i < tokens.size(); i++) {
				final Token token = tokens.get(i);
				if (token.isSymbol("(")) {
					depth++;
				} else if (token.isSymbol(")")) {
					depth--;
				} else if (depth == 0 && token.type() == Type.IDENTIFIER && SET_OPERATIONS.contains(token.lower())) {
					branches.add(new int[] { from, i });
					String operator = "minus".equals(token.lower()) ? "EXCEPT" : token.text().toUpperCase(Locale.ROOT);
					if (i + 1 < tokens.size()
							&& (tokens.get(i + 1).isKeyword("ALL") || tokens.get(i + 1).isKeyword("DISTINCT"))) {
						operator += " " + tokens.get(i + 1).text().toUpperCase(Locale.ROOT);
						i++;
					}
					operators.add(operator);
					from = i + 1;
				}
			}
			if (operators.isEmpty()) {
				return null;
			}
			branches.add(new int[] { from, tokens.size() });
			final var result = new StringBuilder();
			for (int i = 0; i < branches.size(); i++) {
				final int[] branch = branches.get(i);
				if (branch[0] >= branch[1]) {
					throw new Unsupported("an empty branch of " + operators.get(Math.max(0, i - 1)));
				}
				if (i > 0) {
					result.append(' ').append(operators.get(i - 1)).append(' ');
				}
				final var converter = child(tokens.subList(branch[0], branch[1]), Map.of(), named && i == 0);
				result.append(converter.convert());
				differences.addAll(converter.differences);
			}
			return result.toString();
		}

		/** Subqueries {@code (SELECT ...)} below the top level, by token range. */
		private final List<int[]> subqueries = new ArrayList<>();

		private void findSubqueries() {
			for (int i = 1; i + 1 < tokens.size(); i++) {
				if (tokens.get(i).isSymbol("(") && tokens.get(i + 1).isKeyword("SELECT")) {
					final int close = DefaultExpressionTokens.closingIndex(tokens, i);
					if (close < 0) {
						throw new Unsupported("unbalanced parentheses around a subquery");
					}
					subqueries.add(new int[] { i + 1, close });
					i = close;
				}
			}
		}

		private static String placeholder(final int index) {
			return "sqlapp_subquery_" + index + "__";
		}

		/** Token ranges after each top-level clause keyword. */
		private Map<String, int[]> clauses() {
			final var result = new LinkedHashMap<String, int[]>();
			String current = null;
			int start = 0;
			int depth = 0;
			for (int i = 0; i < tokens.size(); i++) {
				final Token token = tokens.get(i);
				if (token.isSymbol("(")) {
					depth++;
				} else if (token.isSymbol(")")) {
					depth--;
				} else if (depth == 0 && token.type() == Type.IDENTIFIER && CLAUSES.contains(token.lower())) {
					if (current != null) {
						result.put(current, new int[] { start, i });
					}
					if (result.containsKey(token.lower())) {
						throw new Unsupported(token.text() + " twice in a view query");
					}
					current = token.lower();
					start = i + 1;
				}
			}
			result.put(current, new int[] { start, tokens.size() });
			return result;
		}

		/** Top-level comma-separated ranges. */
		private List<int[]> split(final int start, final int end) {
			final var result = new ArrayList<int[]>();
			int depth = 0;
			int from = start;
			for (int i = start; i < end; i++) {
				final Token token = tokens.get(i);
				if (token.isSymbol("(")) {
					depth++;
				} else if (token.isSymbol(")")) {
					depth--;
				} else if (depth == 0 && token.isSymbol(",")) {
					result.add(new int[] { from, i });
					from = i + 1;
				}
			}
			result.add(new int[] { from, end });
			for (final int[] range : result) {
				if (range[0] >= range[1]) {
					throw new Unsupported("an empty item in a view query");
				}
			}
			return result;
		}

		private String text(final int start, final int end) {
			return sql.substring(tokens.get(start).start(), tokens.get(end - 1).end());
		}

		/** The text, with each subquery inside replaced by its placeholder name. */
		private String textWithPlaceholders(final int start, final int end) {
			final var result = new StringBuilder();
			int at = tokens.get(start).start();
			final int stop = tokens.get(end - 1).end();
			for (int index = 0; index < subqueries.size(); index++) {
				final int[] subquery = subqueries.get(index);
				if (subquery[0] < start || subquery[1] > end) {
					continue;
				}
				result.append(sql, at, tokens.get(subquery[0]).start()).append(placeholder(index));
				at = tokens.get(subquery[1] - 1).end();
			}
			return result.append(sql, at, stop).toString();
		}

		private String part(final int start, final int end, final boolean condition) {
			final String written = textWithPlaceholders(start, end).replaceAll("\\s+", " ");
			final var rewrite = DefaultExpressionRewriter.rewriteQueryPart(written, source, target, scope, quote,
					mappings, condition, CheckConditionMigration.typeWriter(targetDialect));
			if (rewrite.sql() == null) {
				throw new Unsupported(rewrite.unsupported() + " in " + text(start, end).replaceAll("\\s+", " "));
			}
			differences.addAll(rewrite.notes());
			String result = rewrite.sql();
			for (int index = 0; index < subqueries.size(); index++) {
				final String name = placeholder(index);
				if (result.contains(name)) {
					// Correlated subqueries see the names of this query.
					final int[] subquery = subqueries.get(index);
					final var converter = child(tokens.subList(subquery[0], subquery[1]), scope, false);
					final String converted = converter.convert();
					differences.addAll(converter.differences);
					// A scalar subquery may have lost its parentheses as a lone operand.
					result = result.replaceAll("(?<!\\(\\s{0,2})" + name + "(?!\\s{0,2}\\))",
							java.util.regex.Matcher.quoteReplacement("(" + name + ")"));
					result = result.replace(name, converted);
				}
			}
			return result;
		}

		private static boolean name(final Token token) {
			return token.type() == Type.IDENTIFIER || token.type() == Type.QUOTED_IDENTIFIER;
		}

		private String selectItem(final int start, final int end) {
			final Token first = tokens.get(start);
			if (end - start == 1 && first.isSymbol("*")) {
				return "*";
			}
			if (end - start == 3 && name(first) && tokens.get(start + 1).isSymbol(".")
					&& tokens.get(start + 2).isSymbol("*")) {
				return quote.apply(first.text()) + ".*";
			}
			// SQL Server: alias = expression.
			if (end - start > 2 && name(first) && tokens.get(start + 1).isSymbol("=")) {
				return part(start + 2, end, false) + " AS " + quote.apply(first.text());
			}
			final Token last = tokens.get(end - 1);
			if (end - start > 2 && name(last) && tokens.get(end - 2).isKeyword("AS")) {
				return part(start, end - 2, false) + " AS " + quote.apply(last.text());
			}
			final Token before = tokens.get(end - 2 < start ? start : end - 2);
			if (end - start > 1 && name(last)
					&& (!before.isSymbol(".") && before.type() != Type.SYMBOL || before.isSymbol(")"))) {
				// expression alias, without AS
				return part(start, end - 1, false) + " AS " + quote.apply(last.text());
			}
			final boolean column = end - start == 1 && name(first) || end - start == 3 && name(first)
					&& tokens.get(start + 1).isSymbol(".") && name(tokens.get(start + 2));
			if (!column && named) {
				throw new Unsupported(
						"an unnamed expression " + text(start, end) + " (products name such view columns differently)");
			}
			return part(start, end, false);
		}

		/**
		 * FROM: tables and joins; ON conditions are converted once all names are known.
		 */
		private String from(final int start, final int end) {
			position = start;
			final var pieces = new ArrayList<Object>();
			reference(end, pieces);
			while (position < end) {
				final Token token = tokens.get(position);
				if (token.isSymbol(",")) {
					position++;
					pieces.add(", ");
					reference(end, pieces);
					continue;
				}
				pieces.add(" " + join(end) + " ");
				reference(end, pieces);
				if (position < end && tokens.get(position).isKeyword("ON")) {
					position++;
					pieces.add(" ON ");
					pieces.add(condition(end));
				}
			}
			final var result = new StringBuilder();
			for (final Object piece : pieces) {
				result.append(piece instanceof int[] range ? part(range[0], range[1], true) : piece);
			}
			return result.toString();
		}

		private String join(final int end) {
			final var words = new ArrayList<String>();
			while (position < end && tokens.get(position).type() == Type.IDENTIFIER
					&& Set.of("inner", "left", "right", "full", "outer", "cross", "join")
							.contains(tokens.get(position).lower())) {
				words.add(tokens.get(position).lower());
				position++;
				if ("join".equals(words.getLast())) {
					break;
				}
			}
			if (words.isEmpty() || !"join".equals(words.getLast())) {
				throw new Unsupported((position < end ? tokens.get(position).text() : "the end")
						+ " in FROM (only joins are converted)");
			}
			if (words.contains("full") && !target.supportsFullJoin()) {
				throw new Unsupported("FULL JOIN (the target has none)");
			}
			return String.join(" ", words).toUpperCase(Locale.ROOT);
		}

		/** ON condition: up to the next join or comma at this level. */
		private int[] condition(final int end) {
			final int start = position;
			int depth = 0;
			while (position < end) {
				final Token token = tokens.get(position);
				if (token.isSymbol("(")) {
					depth++;
				} else if (token.isSymbol(")")) {
					if (depth == 0) {
						break;
					}
					depth--;
				} else if (depth == 0 && (token.isSymbol(",") || token.type() == Type.IDENTIFIER
						&& Set.of("inner", "left", "right", "full", "cross", "join").contains(token.lower()))) {
					break;
				}
				position++;
			}
			if (start == position) {
				throw new Unsupported("an empty ON condition");
			}
			return new int[] { start, position };
		}

		/** A table [AS] alias, or a parenthesized join. */
		private void reference(final int end, final List<Object> pieces) {
			if (position >= end) {
				throw new Unsupported("a missing table in FROM");
			}
			if (tokens.get(position).isSymbol("(") && position + 1 < end
					&& tokens.get(position + 1).isKeyword("SELECT")) {
				throw new Unsupported("a subquery in FROM");
			}
			if (tokens.get(position).isSymbol("(")) {
				final int close = DefaultExpressionTokens.closingIndex(tokens, position);
				if (close < 0 || close >= end) {
					throw new Unsupported("unbalanced parentheses in FROM");
				}
				position++;
				pieces.add("(");
				reference(close, pieces);
				while (position < close) {
					if (tokens.get(position).isSymbol(",")) {
						position++;
						pieces.add(", ");
						reference(close, pieces);
						continue;
					}
					pieces.add(" " + join(close) + " ");
					reference(close, pieces);
					if (position < close && tokens.get(position).isKeyword("ON")) {
						position++;
						pieces.add(" ON ");
						pieces.add(condition(close));
					}
				}
				position = close + 1;
				pieces.add(")");
				alias(end, pieces, null);
				return;
			}
			final var parts = new ArrayList<String>();
			while (true) {
				final Token token = tokens.get(position);
				if (!name(token)) {
					throw new Unsupported(token.text() + " in FROM (only tables and joins are converted)");
				}
				parts.add(token.text());
				position++;
				if (position < end && tokens.get(position).isSymbol(".")) {
					position++;
					continue;
				}
				break;
			}
			if (position < end && tokens.get(position).isSymbol("(")) {
				throw new Unsupported("a table function " + String.join(".", parts) + "() in FROM");
			}
			final String name = parts.getLast();
			final Table table = tablesByName.get(name.toLowerCase(Locale.ROOT));
			if (table == null) {
				throw new Unsupported(String.join(".", parts) + " (not a transferred table)");
			}
			final String targetName = renames.getOrDefault(name.toLowerCase(Locale.ROOT), table.getName());
			pieces.add(quote.apply(targetName));
			final Map<String, Column> columns = new LinkedHashMap<>();
			table.getColumns().forEach(column -> columns.put(column.getName().toLowerCase(Locale.ROOT), column));
			final String alias = alias(end, pieces, columns);
			scope.put((alias != null ? alias : name).toLowerCase(Locale.ROOT), columns);
			if (alias == null && !targetName.equalsIgnoreCase(name)) {
				// A renamed table keeps its source name as alias, for name.column.
				pieces.add(" " + quote.apply(name));
			}
		}

		private String alias(final int end, final List<Object> pieces, final Map<String, Column> columns) {
			if (position >= end) {
				return null;
			}
			int at = position;
			if (tokens.get(at).isKeyword("AS")) {
				at++;
			}
			if (at >= end || !name(tokens.get(at)) || tokens.get(at).type() == Type.IDENTIFIER && Set
					.of("on", "inner", "left", "right", "full", "cross", "join", "where", "group", "having", "with")
					.contains(tokens.get(at).lower())) {
				if (at != position) {
					throw new Unsupported("AS without an alias in FROM");
				}
				return null;
			}
			position = at + 1;
			pieces.add(" " + quote.apply(tokens.get(at).text()));
			if (columns == null) {
				throw new Unsupported("an alias for a parenthesized join");
			}
			return tokens.get(at).text();
		}
	}
}
