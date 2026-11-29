package com.sqlapp.data.db.dialect.defaultvalue;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionTokens.Token;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionTokens.Type;
import com.sqlapp.data.db.dialect.defaultvalue.UuidSemantics.Form;
import com.sqlapp.data.db.dialect.defaultvalue.UuidSemantics.Version;

/**
 * Recognizes generated UUID expressions.
 * <p>
 * A dialect names its generator functions; common wrappers that change only
 * the representation are understood for all dialects: {@code LOWER}/{@code UPPER},
 * {@code REPLACE(x, '-', '')}, {@code HEX}/{@code RAWTOHEX}, {@code UNHEX}/
 * {@code HEXTORAW}, {@code UUID_TO_BIN}, {@code UUID_SEND}, {@code CAST},
 * {@code CONVERT} and PostgreSQL {@code ::type} casts. Expressions that
 * build a UUID in another way are recognized by comparing tokens with the
 * dialect's own candidates.
 * </p>
 */
public final class UuidExpressions {

	private static final Set<String> CHARACTER_TYPES = Set.of("char", "varchar", "nchar", "nvarchar", "text",
			"character", "bpchar", "varchar2", "nvarchar2", "clob", "string", "ntext");
	private static final Set<String> NATIVE_TYPES = Set.of("uuid", "uniqueidentifier");
	private static final Set<String> BINARY_TYPES = Set.of("binary", "varbinary", "raw", "bytea", "blob");

	private final Map<String, UuidSemantics> functions;
	private final boolean nativeTextUppercase;

	/**
	 * @param functions           generator functions by lower-case name; a
	 *                            function with one numeric argument is keyed as
	 *                            {@code name(n)}
	 * @param nativeTextUppercase whether converting a native UUID to text yields
	 *                            upper-case digits
	 */
	public UuidExpressions(final Map<String, UuidSemantics> functions, final boolean nativeTextUppercase) {
		this.functions = Map.copyOf(functions);
		this.nativeTextUppercase = nativeTextUppercase;
	}

	/**
	 * Recognizes a generated UUID expression.
	 *
	 * @param raw tokens of the expression
	 * @return semantics of the value the expression produces, or {@code null}
	 */
	public UuidSemantics parse(final List<Token> raw) {
		if (functions.isEmpty()) {
			return null;
		}
		final List<Token> tokens = DefaultExpressionTokens.unwrap(raw);
		if (tokens.isEmpty()) {
			return null;
		}
		final int cast = lastTopLevel(tokens, "::");
		if (cast > 0) {
			final UuidSemantics value = parse(tokens.subList(0, cast));
			return value == null ? null : cast(value, typeName(tokens.subList(cast + 1, tokens.size())));
		}
		int nameEnd = 0;
		if (tokens.size() >= 3 && tokens.get(1).isSymbol(".") && isIdentifier(tokens.get(0))
				&& isIdentifier(tokens.get(2))) {
			nameEnd = 2;
		}
		if (!isIdentifier(tokens.get(nameEnd)) || tokens.size() < nameEnd + 3
				|| !tokens.get(nameEnd + 1).isSymbol("(")
				|| DefaultExpressionTokens.closingIndex(tokens, nameEnd + 1) != tokens.size() - 1) {
			return null;
		}
		final String name = tokens.get(nameEnd).lower();
		final List<List<Token>> args = arguments(tokens.subList(nameEnd + 2, tokens.size() - 1));
		if (args == null) {
			return null;
		}
		if (args.isEmpty()) {
			return functions.get(name);
		}
		if (args.size() == 1 && args.getFirst().size() == 1 && args.getFirst().getFirst().type() == Type.NUMBER) {
			final UuidSemantics semantics = functions.get(name + "(" + args.getFirst().getFirst().text() + ")");
			if (semantics != null) {
				return semantics;
			}
		}
		return switch (name) {
		case "lower", "lcase" -> args.size() == 1 ? letterCase(parse(args.getFirst()), false) : null;
		case "upper", "ucase" -> args.size() == 1 ? letterCase(parse(args.getFirst()), true) : null;
		case "replace" -> replace(args);
		case "hex", "rawtohex" -> args.size() == 1 ? convert(parse(args.getFirst()), Form.BINARY, Form.HEX, true) : null;
		case "unhex", "hextoraw" -> args.size() == 1 ? convert(parse(args.getFirst()), Form.HEX, Form.BINARY, false)
				: null;
		case "uuid_send" -> args.size() == 1 ? convert(parse(args.getFirst()), Form.NATIVE, Form.BINARY, false) : null;
		case "uuid_to_bin" -> uuidToBin(args);
		case "cast" -> castFunction(args.size() == 1 ? args.getFirst() : null);
		case "convert" -> convertFunction(args);
		default -> null;
		};
	}

	private UuidSemantics replace(final List<List<Token>> args) {
		if (args.size() != 3 || !isString(args.get(1), "-") || !isString(args.get(2), "")) {
			return null;
		}
		return convert(parse(args.getFirst()), Form.TEXT, Form.HEX, null);
	}

	private UuidSemantics uuidToBin(final List<List<Token>> args) {
		if (args.isEmpty() || args.size() > 2) {
			return null;
		}
		final UuidSemantics value = convert(parse(args.getFirst()), Form.TEXT, Form.BINARY, false);
		if (value == null || args.size() == 1) {
			return value;
		}
		final String swap = DefaultExpressionTokens.number(args.get(1));
		if ("0".equals(swap)) {
			return value;
		}
		if ("1".equals(swap)) {
			return value.withVersion(
					value.version() == Version.TIME_BASED ? Version.TIME_ORDERED : Version.PRODUCT_SPECIFIC);
		}
		return null;
	}

	private UuidSemantics castFunction(final List<Token> arg) {
		if (arg == null) {
			return null;
		}
		for (int i = 1; i < arg.size(); i++) {
			if (arg.get(i).isKeyword("AS") && depth(arg, i) == 0) {
				final UuidSemantics value = parse(arg.subList(0, i));
				return value == null ? null : cast(value, typeName(arg.subList(i + 1, arg.size())));
			}
		}
		return null;
	}

	private UuidSemantics convertFunction(final List<List<Token>> args) {
		if (args.size() < 2 || args.size() > 3) {
			return null;
		}
		final String first = typeName(args.getFirst());
		if (first != null) {
			final UuidSemantics value = parse(args.get(1));
			if (value != null) {
				return cast(value, first);
			}
		}
		if (args.size() == 2) {
			final UuidSemantics value = parse(args.getFirst());
			final String second = typeName(args.get(1));
			if (value != null && second != null) {
				return cast(value, second);
			}
		}
		return null;
	}

	private UuidSemantics cast(final UuidSemantics value, final String type) {
		if (type == null) {
			return null;
		}
		if (CHARACTER_TYPES.contains(type)) {
			return switch (value.form()) {
			case NATIVE -> value.withForm(Form.TEXT, nativeTextUppercase);
			case TEXT, HEX -> value;
			case BINARY -> null;
			};
		}
		if (NATIVE_TYPES.contains(type)) {
			return value.form() == Form.NATIVE || value.form() == Form.TEXT ? value.withForm(Form.NATIVE, false)
					: null;
		}
		if (BINARY_TYPES.contains(type)) {
			return value.form() == Form.NATIVE || value.form() == Form.BINARY ? value.withForm(Form.BINARY, false)
					: null;
		}
		return null;
	}

	private static UuidSemantics letterCase(final UuidSemantics value, final boolean uppercase) {
		if (value == null || !value.form().hasCase()) {
			return null;
		}
		return value.withForm(value.form(), uppercase);
	}

	/**
	 * Changes the representation when the value has the expected one.
	 *
	 * @param uppercase letter case of the result, or {@code null} to keep it
	 */
	private static UuidSemantics convert(final UuidSemantics value, final Form from, final Form to,
			final Boolean uppercase) {
		if (value == null || value.form() != from) {
			return null;
		}
		return value.withForm(to, uppercase == null ? value.uppercase() : uppercase);
	}

	/**
	 * Lower-case name of a data type such as {@code varchar(36)},
	 * {@code character varying} or {@code [nvarchar](36)}, or {@code null}.
	 */
	private static String typeName(final List<Token> tokens) {
		if (tokens.isEmpty() || !(tokens.getFirst().type() == Type.IDENTIFIER
				|| tokens.getFirst().type() == Type.QUOTED_IDENTIFIER)) {
			return null;
		}
		String name = tokens.getFirst().lower();
		int next = 1;
		if (tokens.size() > 1 && tokens.get(1).isKeyword("VARYING")
				&& ("character".equals(name) || "char".equals(name))) {
			name = "varchar";
			next = 2;
		}
		if (next < tokens.size()) {
			if (!tokens.get(next).isSymbol("(")
					|| DefaultExpressionTokens.closingIndex(tokens, next) != tokens.size() - 1) {
				return null;
			}
		}
		return name;
	}

	private static boolean isIdentifier(final Token token) {
		return token.type() == Type.IDENTIFIER || token.type() == Type.QUOTED_IDENTIFIER;
	}

	/** Whether the argument is the string literal, optionally with a PostgreSQL cast such as {@code ::text}. */
	private static boolean isString(final List<Token> arg, final String value) {
		final List<Token> tokens = DefaultExpressionTokens.unwrap(arg);
		if (tokens.isEmpty() || tokens.getFirst().type() != Type.STRING || !tokens.getFirst().text().equals(value)) {
			return false;
		}
		return tokens.size() == 1
				|| tokens.get(1).isSymbol("::") && CHARACTER_TYPES.contains(typeName(tokens.subList(2, tokens.size())));
	}

	private static List<List<Token>> arguments(final List<Token> tokens) {
		final List<List<Token>> args = new ArrayList<>();
		if (tokens.isEmpty()) {
			return args;
		}
		int depth = 0;
		int start = 0;
		for (int i = 0; i < tokens.size(); i++) {
			final Token token = tokens.get(i);
			if (token.isSymbol("(")) {
				depth++;
			} else if (token.isSymbol(")")) {
				depth--;
			} else if (token.isSymbol(",") && depth == 0) {
				if (i == start) {
					return null;
				}
				args.add(tokens.subList(start, i));
				start = i + 1;
			}
		}
		if (start >= tokens.size()) {
			return null;
		}
		args.add(tokens.subList(start, tokens.size()));
		return args;
	}

	private static int lastTopLevel(final List<Token> tokens, final String symbol) {
		int depth = 0;
		int found = -1;
		for (int i = 0; i < tokens.size(); i++) {
			final Token token = tokens.get(i);
			if (token.isSymbol("(")) {
				depth++;
			} else if (token.isSymbol(")")) {
				depth--;
			} else if (depth == 0 && token.isSymbol(symbol)) {
				found = i;
			}
		}
		return found;
	}

	private static int depth(final List<Token> tokens, final int index) {
		int depth = 0;
		for (int i = 0; i < index; i++) {
			if (tokens.get(i).isSymbol("(")) {
				depth++;
			} else if (tokens.get(i).isSymbol(")")) {
				depth--;
			}
		}
		return depth;
	}

	/**
	 * Whether two expressions consist of the same tokens, ignoring whitespace,
	 * enclosing parentheses and the case of regular identifiers.
	 */
	public static boolean sameTokens(final List<Token> left, final List<Token> right) {
		final List<Token> a = DefaultExpressionTokens.unwrap(left);
		final List<Token> b = DefaultExpressionTokens.unwrap(right);
		if (a.size() != b.size()) {
			return false;
		}
		for (int i = 0; i < a.size(); i++) {
			final Token x = a.get(i);
			final Token y = b.get(i);
			if (x.type() != y.type()) {
				return false;
			}
			final boolean same = x.type() == Type.IDENTIFIER
					? x.text().toLowerCase(Locale.ROOT).equals(y.text().toLowerCase(Locale.ROOT))
					: x.text().equals(y.text());
			if (!same) {
				return false;
			}
		}
		return true;
	}
}
