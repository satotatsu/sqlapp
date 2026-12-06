/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.util;

import java.util.*;
import java.util.regex.*;
import com.sqlapp.data.schemas.*;

/**
 * Parses attributes missing from information_schema using already fetched
 * canonical DDL.
 */
public final class DatabricksDdlParser {
	private DatabricksDdlParser() {
	}

	public static int quotedEnd(String s, int start) {
		char q = s.charAt(start);
		for (int i = start + 1; i < s.length(); i++) {
			char c = s.charAt(i);
			if (q != '`' && c == '\\') {
				i++;
				continue;
			}
			if (c == q) {
				if (i + 1 < s.length() && s.charAt(i + 1) == q) {
					i++;
					continue;
				}
				return i + 1;
			}
		}
		throw new IllegalArgumentException("Unclosed Databricks quoted text");
	}

	public static int matching(String s, int open) {
		int depth = 0;
		for (int i = open; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '\'' || c == '`' || c == '"') {
				i = quotedEnd(s, i) - 1;
				continue;
			}
			if (c == '(')
				depth++;
			if (c == ')' && --depth == 0)
				return i;
		}
		throw new IllegalArgumentException("Unbalanced Databricks DDL");
	}

	public static List<String> split(String s) {
		List<String> r = new ArrayList<>();
		int start = 0, paren = 0, angle = 0;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '\'' || c == '`' || c == '"') {
				i = quotedEnd(s, i) - 1;
				continue;
			}
			if (c == '(')
				paren++;
			if (c == ')')
				paren--;
			if (c == '<' && paren == 0)
				angle++;
			if (c == '>' && paren == 0)
				angle--;
			if (c == ',' && paren == 0 && angle == 0) {
				r.add(s.substring(start, i).strip());
				start = i + 1;
			}
		}
		r.add(s.substring(start).strip());
		return r;
	}

	private static final Pattern IDENTITY = Pattern.compile(
			"(?is)\\bGENERATED\\s+(ALWAYS|BY\\s+DEFAULT)\\s+AS\\s+IDENTITY(?:\\s*\\(\\s*START\\s+WITH\\s+(-?\\d+)\\s+INCREMENT\\s+BY\\s+(-?\\d+)\\s*\\))?");

	public static void enrich(Table table) {
		if (table.getDefinition() == null || table.getDefinition().isEmpty())
			return;
		String ddl = String.join("\n", table.getDefinition());
		int open = -1;
		for (int i = 0; i < ddl.length(); i++) {
			char c = ddl.charAt(i);
			if (c == '`' || c == '\'' || c == '"')
				i = quotedEnd(ddl, i) - 1;
			else if (c == '(') {
				open = i;
				break;
			}
		}
		if (open < 0)
			return;
		String options = ddl.substring(matching(ddl, open) + 1);
		int cluster = keyword(options, "CLUSTER");
		if (cluster >= 0) {
			String rest = options.substring(cluster + "CLUSTER".length()).stripLeading();
			if (!rest.matches("(?is)^BY\\b.*"))
				throw new IllegalArgumentException("Expected CLUSTER BY");
			rest = rest.substring(2).stripLeading();
			Clustering clustering;
			if (rest.matches("(?is)^AUTO\\b.*"))
				clustering = Clustering.automatic();
			else if (rest.matches("(?is)^NONE\\b.*"))
				clustering = Clustering.none();
			else {
				if (!rest.startsWith("("))
					throw new IllegalArgumentException("Expected clustering column list");
				var names = split(rest.substring(1, matching(rest, 0)));
				var decoded = new ArrayList<String>();
				for (String name : names) {
					name = name.strip();
					if (name.startsWith("`")) {
						if (quotedEnd(name, 0) != name.length()) {
							decoded.clear();
							break;
						}
						name = name.substring(1, name.length() - 1).replace("``", "`");
					} else if (!name.matches("[A-Za-z_][A-Za-z_0-9]*")) {
						decoded.clear();
						break;
					}
					decoded.add(name);
				}
				clustering = decoded.isEmpty() ? new Clustering().setExpression(rest.substring(1, matching(rest, 0)))
						: Clustering.byColumns(decoded.toArray(String[]::new));
			}
			table.setClustering(clustering.setClusteringMethod(ClusteringMethod.LIQUID));
		}
		int location = keyword(options, "LOCATION");
		if (location >= 0) {
			String rest = options.substring(location + "LOCATION".length()).stripLeading();
			if (!rest.startsWith("'"))
				throw new IllegalArgumentException("Expected quoted Databricks LOCATION");
			int end = quotedEnd(rest, 0);
			table.setStorageLocation(
					rest.substring(1, end - 1).replace("''", "'").replace("\\'", "'").replace("\\\\", "\\"));
		}
		for (String field : split(ddl.substring(open + 1, matching(ddl, open)))) {
			if (field.isBlank())
				continue;
			int end = field.charAt(0) == '`' ? quotedEnd(field, 0) : 0;
			if (end == 0) {
				while (end < field.length() && !Character.isWhitespace(field.charAt(end)))
					end++;
			}
			String name = field.substring(0, end);
			if (name.startsWith("`"))
				name = name.substring(1, name.length() - 1).replace("``", "`");
			Column c = table.getColumns().get(name);
			if (c == null)
				continue;
			String rest = field.substring(end);
			int generatedAt = keyword(rest, "GENERATED");
			String generation = generatedAt < 0 ? "" : rest.substring(generatedAt);
			var identity = IDENTITY.matcher(generation);
			if (identity.lookingAt()) {
				c.setIdentity(true).setIdentityGenerationType(
						identity.group(1).equalsIgnoreCase("ALWAYS") ? IdentityGenerationType.Always
								: IdentityGenerationType.ByDefault);
				if (identity.group(2) != null)
					c.setIdentityStartValue(Long.parseLong(identity.group(2)));
				if (identity.group(3) != null)
					c.setIdentityStep(Long.parseLong(identity.group(3)));
			}
			var generated = Pattern.compile("(?is)\\bGENERATED\\s+ALWAYS\\s+AS\\s*\\(").matcher(generation);
			if (generated.lookingAt()) {
				int a = generated.end() - 1;
				c.setFormula(generation.substring(a + 1, matching(generation, a)));
			}
			int def = keyword(rest, "DEFAULT");
			if (def >= 0 && !c.isIdentity()) {
				String expression = rest.substring(def + 7).strip();
				int comment = keyword(expression, "COMMENT");
				if (comment >= 0)
					expression = expression.substring(0, comment).strip();
				c.setDefaultValue(expression);
			}
		}
	}

	/** Conservative native-DDL equivalence for modeled appended/deleted columns. */
	public static boolean sameOptionsForColumnSetChange(Table before, Table after, String oldSql, String newSql,
			java.util.function.Function<Column, String> renderColumn) {
		try {
			NativeColumns old = nativeColumns(oldSql, before), current = nativeColumns(newSql, after);
			if (old == null || current == null || !old.options().equals(current.options())
					|| !old.constraints().equals(current.constraints()))
				return false;
			List<String> common = old.columns().keySet().stream().filter(current.columns()::containsKey).toList();
			List<String> shared = current.columns().keySet().stream().filter(old.columns()::containsKey).toList();
			List<String> order = new ArrayList<>(current.columns().keySet());
			if (!common.equals(shared) || !order.subList(0, common.size()).equals(common))
				return false;
			for (String name : common)
				if (!old.columns().get(name).equals(current.columns().get(name)))
					return false;
			for (String name : current.columns().keySet())
				if (!old.columns().containsKey(name)) {
					String rendered = renderColumn.apply(after.getColumns().get(name));
					var tokens = DatabricksSqlText.tokens(rendered);
					if (tokens.isEmpty() || !DatabricksSqlText.canonical(rendered.substring(tokens.getFirst().end()))
							.equals(current.columns().get(name)))
						return false;
				}
			return true;
		} catch (IllegalArgumentException ex) {
			return false;
		}
	}

	private record NativeColumns(Map<String, String> columns, List<String> constraints, String options) {
	}

	private static NativeColumns nativeColumns(String sql, Table model) {
		String kind = model.getSpecifics().getOrDefault("databricks.table_type", "MANAGED");
		if (model instanceof View || model instanceof Mview || !Set.of("MANAGED", "EXTERNAL").contains(kind))
			return null;
		int open = -1;
		for (int i = 0; i < sql.length(); i++) {
			char c = sql.charAt(i);
			if (c == '`' || c == '\'' || c == '"')
				i = quotedEnd(sql, i) - 1;
			else if (c == '(') {
				open = i;
				break;
			}
		}
		if (open < 0)
			return null;
		int end = matching(sql, open);
		String suffix = sql.substring(end + 1);
		int using = keyword(suffix, "USING");
		if (using < 0 || !suffix.substring(using + 5).stripLeading().matches("(?is)^DELTA\\b.*"))
			return null;
		Map<String, String> columns = new LinkedHashMap<>();
		List<String> constraints = new ArrayList<>();
		for (String field : split(sql.substring(open + 1, end))) {
			var tokens = DatabricksSqlText.tokens(field);
			if (tokens.isEmpty())
				return null;
			var first = tokens.getFirst();
			if (first.word("CONSTRAINT") || first.word("PRIMARY") || first.word("FOREIGN") || first.word("CHECK")) {
				constraints.add(DatabricksSqlText.canonical(field));
				continue;
			}
			if (!first.identifier() || model.getColumns().get(first.value()) == null)
				return null;
			if (columns.put(first.value(), DatabricksSqlText.canonical(field.substring(first.end()))) != null)
				return null;
		}
		if (columns.size() != model.getColumns().size())
			return null;
		return new NativeColumns(columns, constraints,
				DatabricksSqlText.canonical(sql.substring(0, open) + " ( ) " + suffix));
	}

	public static int keyword(String s, String word) {
		int paren = 0, angle = 0;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '\'' || c == '`' || c == '"') {
				i = quotedEnd(s, i) - 1;
				continue;
			}
			if (c == '(')
				paren++;
			if (c == ')')
				paren--;
			if (c == '<' && paren == 0)
				angle++;
			if (c == '>' && paren == 0)
				angle--;
			if (paren == 0 && angle == 0 && s.regionMatches(true, i, word, 0, word.length())
					&& (i == 0 || !Character.isJavaIdentifierPart(s.charAt(i - 1))) && (i + word.length() == s.length()
							|| !Character.isJavaIdentifierPart(s.charAt(i + word.length()))))
				return i;
		}
		return -1;
	}
}
