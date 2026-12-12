/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core.
 */
package com.sqlapp.data.schemas.migration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Finds and resolves model references in SQL.
 * <p>
 * A reference is a replacement comment followed by a placeholder identifier, so
 * the file stays executable as ordinary SQL in an editor:
 * </p>
 *
 * <pre>
 * SELECT * FROM /*$ref*&#47;stg_customer c
 * JOIN /*$source*&#47;erp.orders o ON o.customer_id = c.id
 * JOIN /*$ref('stg_region')*&#47;dev_region r ON r.id = c.region_id
 * </pre>
 * <p>
 * The short form takes the name from the placeholder: a model reference names
 * the model by the last part of the placeholder, and a source reference names a
 * source either by its name or by its declared {@code schema.table}. The long
 * form names the model or source explicitly and leaves the placeholder free.
 * </p>
 * <p>
 * References are recognized only in SQL code: comments, string literals, quoted
 * identifiers and dollar-quoted strings are skipped, so a commented-out
 * reference is not a dependency.
 * </p>
 */
public final class MigrationModelReferences {

	private MigrationModelReferences() {
	}

	public enum Kind {
		REF, SOURCE
	}

	/**
	 * One reference.
	 *
	 * @param kind        model or source
	 * @param name        the named model or source, or null for the short form
	 * @param placeholder unquoted parts of the placeholder identifier
	 */
	public record Reference(Kind kind, String name, List<String> placeholder) {
		public Reference {
			Objects.requireNonNull(kind, "kind");
			placeholder = placeholder == null ? List.of() : List.copyOf(placeholder);
			if (name != null && name.isBlank()) {
				throw new IllegalArgumentException("Reference name must not be empty");
			}
			if (name == null && placeholder.isEmpty()) {
				throw new IllegalArgumentException("A reference needs a name or a placeholder");
			}
		}

		public Reference(final Kind kind, final String name) {
			this(kind, Objects.requireNonNull(name, "name"), List.of());
		}

		/** Whether the name is taken from the placeholder. */
		public boolean isShort() {
			return name == null;
		}

		/** The placeholder as written in dotted form, for messages. */
		public String placeholderText() {
			return String.join(".", placeholder);
		}

		@Override
		public String toString() {
			return (kind == Kind.REF ? "ref" : "source") + (name != null ? "('" + name + "')" : "")
					+ (placeholder.isEmpty() ? "" : " " + placeholderText());
		}
	}

	/**
	 * Returns the distinct references in first-appearance order. References that
	 * name the same model or source, or short references with the same placeholder,
	 * are returned once.
	 */
	public static List<Reference> find(final String sql) {
		final Map<String, Reference> references = new LinkedHashMap<>();
		for (final Match match : scan(sql)) {
			final Reference reference = match.reference();
			final String key = reference.kind() + ":"
					+ (reference.name() != null ? reference.name().toLowerCase(Locale.ROOT)
							: "~" + reference.placeholderText().toLowerCase(Locale.ROOT));
			references.putIfAbsent(key, reference);
		}
		return List.copyOf(references.values());
	}

	/**
	 * Replaces every reference and its placeholder with the supplied relation. A
	 * reference left in a line comment loses its comment markers, because the
	 * comment template evaluates comments inside line comments too.
	 */
	public static String resolve(final String sql, final Function<Reference, String> relation) {
		Objects.requireNonNull(relation, "relation");
		return replace(disarmLineComments(sql), relation);
	}

	private static final java.util.regex.Pattern COMMENTED_REFERENCE = java.util.regex.Pattern
			.compile("/\\*(\\$\\s*(?:ref|source)(?![\\p{L}\\p{N}_$])[^*]*)\\*/");

	private static String disarmLineComments(final String sql) {
		Objects.requireNonNull(sql, "sql");
		StringBuilder builder = null;
		int position = 0;
		int i = 0;
		while (i < sql.length()) {
			final int skipped = skip(sql, i);
			if (skipped > i && sql.startsWith("--", i)) {
				final String comment = sql.substring(i, skipped);
				final String disarmed = COMMENTED_REFERENCE.matcher(comment).replaceAll("$1");
				if (!disarmed.equals(comment)) {
					if (builder == null) {
						builder = new StringBuilder(sql.length());
					}
					builder.append(sql, position, i).append(disarmed);
					position = skipped;
				}
			}
			if (skipped > i) {
				i = skipped;
			} else if (sql.startsWith("/*", i)) {
				i = i + 2;
			} else {
				i++;
			}
		}
		return builder == null ? sql : builder.append(sql, position, sql.length()).toString();
	}

	private static String replace(final String sql, final Function<Reference, String> relation) {
		final List<Match> matches = scan(sql);
		if (matches.isEmpty()) {
			return sql;
		}
		final StringBuilder builder = new StringBuilder(sql.length() + 64);
		int position = 0;
		for (final Match match : matches) {
			final String value = relation.apply(match.reference());
			if (value == null || value.isBlank()) {
				throw new IllegalArgumentException("Reference was not resolved: " + match.reference());
			}
			builder.append(sql, position, match.start()).append(value);
			position = match.end();
		}
		return builder.append(sql, position, sql.length()).toString();
	}

	/**
	 * Removes statement terminators after the last SQL token. Trailing comments are
	 * kept, since a template comment such as {@code /*END*&#47;} can close the
	 * statement; a line comment stays harmless because every caller embeds the
	 * statement followed by a line break.
	 */
	public static String stripStatementEnd(final String sql) {
		Objects.requireNonNull(sql, "sql");
		final String value = sql.strip();
		final List<Integer> terminators = new ArrayList<>();
		int i = 0;
		while (i < value.length()) {
			final int skipped = skip(value, i);
			if (skipped > i) {
				i = skipped;
				continue;
			}
			final char c = value.charAt(i);
			if (c == ';') {
				terminators.add(i);
			} else if (!Character.isWhitespace(c)) {
				terminators.clear();
			}
			i++;
		}
		if (terminators.isEmpty()) {
			return value;
		}
		final StringBuilder builder = new StringBuilder(value);
		for (int index = terminators.size() - 1; index >= 0; index--) {
			builder.deleteCharAt(terminators.get(index));
		}
		return builder.toString().strip();
	}

	private record Match(int start, int end, Reference reference) {
	}

	private static List<Match> scan(final String sql) {
		Objects.requireNonNull(sql, "sql");
		final List<Match> matches = new ArrayList<>();
		int i = 0;
		while (i < sql.length()) {
			if (sql.startsWith("/*", i)) {
				final int close = sql.indexOf("*/", i + 2);
				final int end = close < 0 ? sql.length() : close + 2;
				final String body = close < 0 ? sql.substring(i + 2) : sql.substring(i + 2, close);
				final Directive directive = directive(body);
				if (directive != null) {
					if (close < 0) {
						throw invalid(sql, i);
					}
					final Placeholder placeholder = placeholder(sql, end);
					if (placeholder == null) {
						throw invalid(sql, i);
					}
					matches.add(new Match(i, placeholder.end(),
							new Reference(directive.kind(), directive.name(), placeholder.parts())));
					i = placeholder.end();
					continue;
				}
				i = end;
				continue;
			}
			final int skipped = skip(sql, i);
			i = skipped > i ? skipped : i + 1;
		}
		return matches;
	}

	private record Directive(Kind kind, String name) {
	}

	/**
	 * Parses {@code $ref}, {@code $source}, {@code $ref('name')} or
	 * {@code $source("name")}; null for any other comment. A comment that starts
	 * like a reference but is malformed is an error.
	 */
	private static Directive directive(final String body) {
		int i = 0;
		if (i >= body.length() || body.charAt(i) != '$') {
			return null;
		}
		i = whitespace(body, i + 1);
		final Kind kind;
		if (body.startsWith("ref", i)) {
			kind = Kind.REF;
			i += 3;
		} else if (body.startsWith("source", i)) {
			kind = Kind.SOURCE;
			i += 6;
		} else {
			return null;
		}
		if (i < body.length() && isIdentifierPart(body.charAt(i))) {
			// A template variable such as /*$reference*/.
			return null;
		}
		i = whitespace(body, i);
		if (i == body.length()) {
			return new Directive(kind, null);
		}
		if (body.charAt(i) != '(') {
			throw new IllegalArgumentException(usage(body));
		}
		i = whitespace(body, i + 1);
		if (i >= body.length() || body.charAt(i) != '\'' && body.charAt(i) != '"') {
			throw new IllegalArgumentException(usage(body));
		}
		final char quote = body.charAt(i);
		final int close = body.indexOf(quote, i + 1);
		if (close < 0) {
			throw new IllegalArgumentException(usage(body));
		}
		final String name = body.substring(i + 1, close).trim();
		i = whitespace(body, close + 1);
		if (i >= body.length() || body.charAt(i) != ')' || whitespace(body, i + 1) != body.length() || name.isEmpty()) {
			throw new IllegalArgumentException(usage(body));
		}
		return new Directive(kind, name);
	}

	private record Placeholder(int end, List<String> parts) {
	}

	/** Reads {@code part(.part)*} directly after the comment, or null. */
	private static Placeholder placeholder(final String sql, final int start) {
		final List<String> parts = new ArrayList<>();
		int i = start;
		while (true) {
			if (i < sql.length() && sql.charAt(i) == '"') {
				final StringBuilder part = new StringBuilder();
				int j = i + 1;
				while (true) {
					if (j >= sql.length()) {
						return null;
					}
					if (sql.charAt(j) == '"') {
						if (j + 1 < sql.length() && sql.charAt(j + 1) == '"') {
							part.append('"');
							j += 2;
							continue;
						}
						break;
					}
					part.append(sql.charAt(j++));
				}
				if (part.isEmpty()) {
					return null;
				}
				parts.add(part.toString());
				i = j + 1;
			} else {
				int j = i;
				while (j < sql.length() && isIdentifierPart(sql.charAt(j))) {
					j++;
				}
				if (j == i) {
					return null;
				}
				parts.add(sql.substring(i, j));
				i = j;
			}
			if (i + 1 < sql.length() && sql.charAt(i) == '.'
					&& (sql.charAt(i + 1) == '"' || isIdentifierPart(sql.charAt(i + 1)))) {
				i++;
				continue;
			}
			return new Placeholder(i, parts);
		}
	}

	/**
	 * End of the comment, string, quoted identifier or dollar-quoted string that
	 * starts at {@code i}, or {@code i} when none starts there.
	 */
	private static int skip(final String sql, final int i) {
		final char c = sql.charAt(i);
		if (c == '-' && sql.startsWith("--", i)) {
			final int end = sql.indexOf('\n', i);
			return end < 0 ? sql.length() : end + 1;
		}
		if (c == '/' && sql.startsWith("/*", i)) {
			final int end = sql.indexOf("*/", i + 2);
			return end < 0 ? sql.length() : end + 2;
		}
		if (c == '\'' || c == '"') {
			int j = i + 1;
			while (j < sql.length()) {
				if (sql.charAt(j) == c) {
					if (j + 1 < sql.length() && sql.charAt(j + 1) == c) {
						j += 2;
						continue;
					}
					return j + 1;
				}
				j++;
			}
			return sql.length();
		}
		if (c == '$' && (i == 0 || !isIdentifierPart(sql.charAt(i - 1)))) {
			int j = i + 1;
			while (j < sql.length() && (Character.isLetter(sql.charAt(j)) || sql.charAt(j) == '_')) {
				j++;
			}
			if (j < sql.length() && sql.charAt(j) == '$') {
				final String tag = sql.substring(i, j + 1);
				final int end = sql.indexOf(tag, j + 1);
				return end < 0 ? sql.length() : end + tag.length();
			}
		}
		return i;
	}

	private static int whitespace(final String value, int i) {
		while (i < value.length() && Character.isWhitespace(value.charAt(i))) {
			i++;
		}
		return i;
	}

	private static boolean isIdentifierPart(final char c) {
		return Character.isLetterOrDigit(c) || c == '_' || c == '$';
	}

	private static String usage(final String body) {
		return "A model reference must be written as /*$ref*/placeholder, /*$source*/placeholder,"
				+ " /*$ref('name')*/placeholder or /*$source('name')*/placeholder: /*" + abbreviate(body) + "*/";
	}

	private static IllegalArgumentException invalid(final String sql, final int start) {
		final int end = Math.min(sql.length(), start + 60);
		return new IllegalArgumentException(
				"A model reference must be followed directly by a placeholder identifier, as in /*$ref*/stg_customer: "
						+ sql.substring(start, end).replaceAll("\\s+", " "));
	}

	private static String abbreviate(final String value) {
		final String text = value.replaceAll("\\s+", " ");
		return text.length() > 60 ? text.substring(0, 60) + "..." : text;
	}

	/**
	 * Relations that the SQL reads directly, without a reference: the names after
	 * {@code FROM} and {@code JOIN}, and after commas of a {@code FROM} list. CTE
	 * names, table functions, subqueries and references are not returned. This is a
	 * lexical approximation for warnings, not a SQL parser.
	 *
	 * @return unquoted name parts of each relation, in order of appearance
	 */
	public static List<List<String>> directRelations(final String sql) {
		final List<Token> tokens = tokens(sql);
		final java.util.Set<String> cteNames = new java.util.HashSet<>();
		for (int i = 0; i < tokens.size(); i++) {
			if (!tokens.get(i).isName()) {
				continue;
			}
			int next = i + 1;
			if (next < tokens.size() && tokens.get(next).is('(')) {
				next = closing(tokens, next) + 1;
			}
			if (next < tokens.size() && tokens.get(next).isWord("AS")) {
				int body = next + 1;
				while (body < tokens.size()
						&& (tokens.get(body).isWord("NOT") || tokens.get(body).isWord("MATERIALIZED"))) {
					body++;
				}
				if (body < tokens.size() && tokens.get(body).is('(') && body + 1 < tokens.size()
						&& tokens.get(body + 1).startsQuery()) {
					cteNames.add(tokens.get(i).text().toLowerCase(Locale.ROOT));
				}
			}
		}
		final List<List<String>> relations = new ArrayList<>();
		// For each open parenthesis: whether it holds a query, and whether its FROM
		// list is open; the root is a query.
		final java.util.ArrayDeque<boolean[]> frames = new java.util.ArrayDeque<>();
		frames.push(new boolean[] { true, false });
		boolean expectRelation = false;
		for (int i = 0; i < tokens.size(); i++) {
			final Token token = tokens.get(i);
			if (token.is('(')) {
				frames.push(new boolean[] { i + 1 < tokens.size() && tokens.get(i + 1).startsQuery(), false });
				expectRelation = false;
				continue;
			}
			if (token.is(')')) {
				if (frames.size() > 1) {
					frames.pop();
				}
				expectRelation = false;
				continue;
			}
			if (token.is(',')) {
				expectRelation = frames.peek()[1];
				continue;
			}
			if (token.isWord("FROM") || token.isWord("JOIN")) {
				if (frames.peek()[0]) {
					expectRelation = true;
					frames.peek()[1] = true;
				}
				continue;
			}
			if (token.isWord("LATERAL") || token.isWord("ONLY")) {
				continue;
			}
			if (token.kind() == TokenKind.WORD && CLAUSE_ENDS.contains(token.text().toUpperCase(Locale.ROOT))) {
				frames.peek()[1] = false;
				expectRelation = false;
				continue;
			}
			if (expectRelation && token.isName()) {
				final List<String> parts = new ArrayList<>();
				parts.add(token.text());
				int j = i + 1;
				while (j + 1 < tokens.size() && tokens.get(j).is('.') && tokens.get(j + 1).isName()) {
					parts.add(tokens.get(j + 1).text());
					j += 2;
				}
				final boolean function = j < tokens.size() && tokens.get(j).is('(');
				if (!function && !(parts.size() == 1 && cteNames.contains(parts.getFirst().toLowerCase(Locale.ROOT)))) {
					relations.add(List.copyOf(parts));
				}
				i = j - 1;
			}
			expectRelation = false;
		}
		return relations;
	}

	private static final java.util.Set<String> CLAUSE_ENDS = java.util.Set.of("WHERE", "GROUP", "ORDER", "HAVING",
			"LIMIT", "OFFSET", "UNION", "EXCEPT", "INTERSECT", "QUALIFY", "WINDOW", "SELECT", "ON", "USING",
			"RETURNING", "FETCH", "SET", "VALUES");

	private enum TokenKind {
		WORD, QUOTED, PUNCTUATION, OPAQUE
	}

	private record Token(TokenKind kind, String text) {
		boolean is(final char c) {
			return kind == TokenKind.PUNCTUATION && text.length() == 1 && text.charAt(0) == c;
		}

		boolean isWord(final String word) {
			return kind == TokenKind.WORD && text.equalsIgnoreCase(word);
		}

		boolean isName() {
			return kind == TokenKind.QUOTED
					|| kind == TokenKind.WORD && !RESERVED.contains(text.toUpperCase(Locale.ROOT));
		}

		boolean startsQuery() {
			return isWord("SELECT") || isWord("WITH") || isWord("VALUES") || isWord("FROM") || isWord("TABLE")
					|| is('(');
		}
	}

	private static final java.util.Set<String> RESERVED = java.util.Set.of("SELECT", "FROM", "JOIN", "WHERE", "GROUP",
			"ORDER", "HAVING", "LIMIT", "UNION", "EXCEPT", "INTERSECT", "WITH", "AS", "ON", "USING", "LATERAL",
			"VALUES", "INNER", "LEFT", "RIGHT", "FULL", "OUTER", "CROSS", "NATURAL", "AND", "OR", "NOT");

	private static int closing(final List<Token> tokens, final int open) {
		int depth = 0;
		for (int i = open; i < tokens.size(); i++) {
			if (tokens.get(i).is('(')) {
				depth++;
			} else if (tokens.get(i).is(')') && --depth == 0) {
				return i;
			}
		}
		return tokens.size() - 1;
	}

	/**
	 * Tokens of SQL code; comments and literals are dropped, references are opaque.
	 */
	private static List<Token> tokens(final String sql) {
		final List<Match> matches = scan(sql);
		final List<Token> tokens = new ArrayList<>();
		int match = 0;
		int i = 0;
		while (i < sql.length()) {
			if (match < matches.size() && matches.get(match).start() == i) {
				tokens.add(new Token(TokenKind.OPAQUE, sql.substring(i, matches.get(match).end())));
				i = matches.get(match++).end();
				continue;
			}
			final char c = sql.charAt(i);
			if (c == '"') {
				final int end = skip(sql, i);
				tokens.add(new Token(TokenKind.QUOTED,
						sql.substring(i + 1, Math.max(i + 1, end - 1)).replace("\"\"", "\"")));
				i = end;
				continue;
			}
			final int skipped = skip(sql, i);
			if (skipped > i) {
				if (c == '\'' || c == '$') {
					tokens.add(new Token(TokenKind.OPAQUE, "''"));
				}
				i = skipped;
				continue;
			}
			if (Character.isWhitespace(c)) {
				i++;
			} else if (isIdentifierPart(c)) {
				int j = i;
				while (j < sql.length() && isIdentifierPart(sql.charAt(j))) {
					j++;
				}
				tokens.add(new Token(TokenKind.WORD, sql.substring(i, j)));
				i = j;
			} else {
				tokens.add(new Token(TokenKind.PUNCTUATION, String.valueOf(c)));
				i++;
			}
		}
		return tokens;
	}
}
