package com.sqlapp.data.db.dialect.postgres.partition;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads the text of a {@code pg_node_tree}, such as
 * {@code pg_partitioned_table.partexprs}, written by PostgreSQL's
 * {@code nodeToString}:
 * <ul>
 * <li>a node: <code>{TYPE :field value :field value ...}</code></li>
 * <li>a list: {@code (item item ...)}; an integer, OID or bitmap list starts
 * with {@code i}, {@code o} or {@code b}</li>
 * <li>a null pointer: {@code <>}</li>
 * <li>any other token: an atom, with {@code \} escaping the next character</li>
 * </ul>
 * The format is internal to PostgreSQL and changes between versions: newer
 * versions add fields. This reader keeps every field it finds; the caller
 * decides which nodes and fields it needs and rejects what it does not know.
 */
public final class PostgresNodeTree {

	/**
	 * A node, such as {@code FUNCEXPR}.
	 *
	 * @param type   node type
	 * @param fields values of each field, in order; most fields have one value
	 */
	public record Node(String type, Map<String, List<Object>> fields) {

		/**
		 * @param name field name without {@code :}
		 * @return true when the node has the field
		 */
		public boolean has(String name) {
			return fields.containsKey(name);
		}

		/**
		 * @param name field name without {@code :}
		 * @return the single value of the field
		 * @throws FormatException when the field is missing or has other than one
		 *                         value
		 */
		public Object value(String name) {
			List<Object> values = fields.get(name);
			if (values == null) {
				throw new FormatException("The node " + type + " has no field " + name);
			}
			if (values.size() != 1) {
				throw new FormatException("The field " + name + " of the node " + type + " has " + values.size()
						+ " values");
			}
			return values.get(0);
		}

		/**
		 * @param name field name without {@code :}
		 * @return the values of the field
		 * @throws FormatException when the field is missing
		 */
		public List<Object> values(String name) {
			List<Object> values = fields.get(name);
			if (values == null) {
				throw new FormatException("The node " + type + " has no field " + name);
			}
			return values;
		}

		/**
		 * @param name field name without {@code :}
		 * @return the value of the field as text
		 * @throws FormatException when the value is not an atom
		 */
		public String atom(String name) {
			Object value = value(name);
			if (value instanceof Atom atom) {
				return atom.text();
			}
			throw new FormatException("The field " + name + " of the node " + type + " is not a single value");
		}

		/**
		 * @param name field name without {@code :}
		 * @return the value of the field as a number
		 * @throws FormatException when the value is not a whole number
		 */
		public long number(String name) {
			String text = atom(name);
			try {
				return Long.parseLong(text);
			} catch (NumberFormatException e) {
				throw new FormatException("The field " + name + " of the node " + type + " is not a number: " + text);
			}
		}

		/**
		 * @param name field name without {@code :}
		 * @return the value of the field as a boolean
		 * @throws FormatException when the value is neither {@code true} nor
		 *                         {@code false}
		 */
		public boolean bool(String name) {
			String text = atom(name);
			return switch (text) {
			case "true" -> true;
			case "false" -> false;
			default -> throw new FormatException(
					"The field " + name + " of the node " + type + " is not a boolean: " + text);
			};
		}

		/**
		 * @param name field name without {@code :}
		 * @return the value of the field as a list
		 * @throws FormatException when the value is not a list
		 */
		public NodeList list(String name) {
			Object value = value(name);
			if (value instanceof NodeList list) {
				return list;
			}
			throw new FormatException("The field " + name + " of the node " + type + " is not a list");
		}
	}

	/**
	 * A list.
	 *
	 * @param items items: nodes, lists, atoms or {@code null}
	 */
	public record NodeList(List<Object> items) {
	}

	/**
	 * A token that is neither a node nor a list.
	 *
	 * @param text the token without escapes
	 */
	public record Atom(String text) {
	}

	/** The text is not a node tree that this reader understands. */
	public static final class FormatException extends RuntimeException {
		private static final long serialVersionUID = 1L;

		public FormatException(String message) {
			super(message);
		}
	}

	private final String text;
	private int position;

	private PostgresNodeTree(String text) {
		this.text = text;
	}

	/**
	 * @param text text of a node tree
	 * @return a {@link Node}, a {@link NodeList}, an {@link Atom} or {@code null}
	 * @throws FormatException when the text cannot be read
	 */
	public static Object parse(String text) {
		if (text == null) {
			throw new FormatException("No node tree");
		}
		PostgresNodeTree reader = new PostgresNodeTree(text);
		Token first = reader.next();
		if (first == null) {
			throw new FormatException("Empty node tree");
		}
		Object result = reader.value(first);
		if (reader.next() != null) {
			throw new FormatException("Text after the node tree at " + reader.position);
		}
		return result;
	}

	private record Token(String raw, String text) {
		boolean is(String value) {
			return raw.equals(value);
		}

		boolean isField() {
			return raw.length() > 1 && raw.charAt(0) == ':';
		}
	}

	private Object value(Token token) {
		if (token.is("{")) {
			return node();
		}
		if (token.is("(")) {
			return list();
		}
		if (token.is("}") || token.is(")")) {
			throw new FormatException("Unexpected " + token.raw() + " at " + position);
		}
		if (token.is("<>")) {
			return null;
		}
		if (token.isField()) {
			throw new FormatException("Unexpected field " + token.raw() + " at " + position);
		}
		return new Atom(token.text());
	}

	private Node node() {
		Token type = require();
		if (type.is("}") || type.is("{") || type.is("(") || type.is(")") || type.isField()) {
			throw new FormatException("A node without a type at " + position);
		}
		Map<String, List<Object>> fields = new LinkedHashMap<>();
		Token token = require();
		while (!token.is("}")) {
			if (!token.isField()) {
				throw new FormatException("Expected a field of " + type.text() + " at " + position + ": " + token.raw());
			}
			String name = token.raw().substring(1);
			if (fields.containsKey(name)) {
				throw new FormatException("The field " + name + " of " + type.text() + " appears twice");
			}
			List<Object> values = new ArrayList<>();
			token = require();
			while (!token.isField() && !token.is("}")) {
				values.add(value(token));
				token = require();
			}
			fields.put(name, Collections.unmodifiableList(values));
		}
		return new Node(type.text(), Collections.unmodifiableMap(fields));
	}

	private NodeList list() {
		List<Object> items = new ArrayList<>();
		Token token = require();
		while (!token.is(")")) {
			items.add(value(token));
			token = require();
		}
		return new NodeList(Collections.unmodifiableList(items));
	}

	private Token require() {
		Token token = next();
		if (token == null) {
			throw new FormatException("The node tree ends too early");
		}
		return token;
	}

	private Token next() {
		while (position < text.length() && isSpace(text.charAt(position))) {
			position++;
		}
		if (position >= text.length()) {
			return null;
		}
		char c = text.charAt(position);
		if (c == '(' || c == ')' || c == '{' || c == '}') {
			position++;
			return new Token(String.valueOf(c), String.valueOf(c));
		}
		int start = position;
		StringBuilder unescaped = new StringBuilder();
		while (position < text.length()) {
			c = text.charAt(position);
			if (isSpace(c) || c == '(' || c == ')' || c == '{' || c == '}') {
				break;
			}
			if (c == '\\') {
				position++;
				if (position >= text.length()) {
					throw new FormatException("An escape at the end of the node tree");
				}
				c = text.charAt(position);
			}
			unescaped.append(c);
			position++;
		}
		String raw = text.substring(start, position);
		if (raw.equals("\"\"")) {
			return new Token(raw, "");
		}
		return new Token(raw, unescaped.toString());
	}

	private static boolean isSpace(char c) {
		return c == ' ' || c == '\t' || c == '\n' || c == '\r';
	}
}
