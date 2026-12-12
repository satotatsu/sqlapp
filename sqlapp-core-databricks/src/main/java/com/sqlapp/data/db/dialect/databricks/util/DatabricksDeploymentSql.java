package com.sqlapp.data.db.dialect.databricks.util;

import java.util.*;
import com.sqlapp.data.db.dialect.databricks.Databricks;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksSqlText.Token;

/** Bounded, schema-scoped rewriting; unsupported ambiguous constructs fail. */
final class DatabricksDeploymentSql {
	private final String sourceCatalog, sourceSchema, targetCatalog, targetSchema;
	private final Set<String> relations, functions, usedLocations = new HashSet<>();
	private final Map<String, String> locations;
	private final Databricks dialect;

	DatabricksDeploymentSql(String catalog, String schema, String targetCatalog, String targetSchema,
			Set<String> relations, Set<String> functions, Map<String, String> locations, Databricks dialect) {
		this.sourceCatalog = fold(catalog);
		this.sourceSchema = fold(schema);
		this.targetCatalog = targetCatalog;
		this.targetSchema = targetSchema;
		this.relations = relations;
		this.functions = functions;
		this.locations = locations;
		this.dialect = dialect;
	}

	String definition(String sql, String owner, String expected) {
		List<Token> tokens = DatabricksSqlText.tokens(sql);
		if (sourceCatalog == null || sourceSchema == null)
			throw new IllegalArgumentException("Native DDL deployment requires source catalog and schema identity");
		if (tokens.isEmpty() || !tokens.getFirst().word("CREATE"))
			throw new UnsupportedOperationException("Deployment requires one complete CREATE definition: " + owner);
		int index = 1;
		if (at(tokens, index, "OR") && at(tokens, index + 1, "REPLACE"))
			index += 2;
		String kind = "";
		if (at(tokens, index, "MATERIALIZED")) {
			kind = "MATERIALIZED ";
			index++;
		} else if (at(tokens, index, "STREAMING")) {
			kind = "STREAMING ";
			index++;
		}
		if (index >= tokens.size())
			throw new IllegalArgumentException("Incomplete CREATE definition");
		kind += tokens.get(index++).value().toUpperCase(Locale.ROOT);
		if (!kind.equals(expected) && !(expected.equals("TABLE") && kind.equals("STREAMING TABLE")))
			throw new UnsupportedOperationException("CREATE kind does not match model: " + kind + " / " + expected);
		if (at(tokens, index, "IF") && at(tokens, index + 1, "NOT") && at(tokens, index + 2, "EXISTS"))
			index += 3;
		int end = chainEnd(tokens, index);
		List<String> identity = names(tokens, index, end);
		boolean matches = identity.size() == 1 && same(identity.getFirst(), owner)
				|| identity.size() == 2 && same(identity.getFirst(), sourceSchema) && same(identity.get(1), owner)
				|| identity.size() == 3 && same(identity.getFirst(), sourceCatalog)
						&& same(identity.get(1), sourceSchema) && same(identity.get(2), owner);
		if (!matches)
			throw new IllegalArgumentException("Complete CREATE name disagrees with source model: " + identity);
		int nesting = 0;
		boolean options = true;
		for (int i = end + 1; i < tokens.size(); i++) {
			Token token = tokens.get(i);
			if (token.kind() == '(')
				nesting++;
			if (token.kind() == ')')
				nesting--;
			if (nesting == 0 && (token.word("AS") || token.word("RETURN")))
				options = false;
			if (nesting == 0 && options && token.word("LANGUAGE") && !at(tokens, i + 1, "SQL"))
				throw new UnsupportedOperationException("Non-SQL routine bodies require explicit relocation");
			if (token.kind() == '$' || nesting == 0 && options && (token.word("CLONE") || token.word("OPTIONS")))
				throw new UnsupportedOperationException(
						"Dollar bodies, clone sources and native OPTIONS require explicit relocation");
			if (token.kind() == ';' && i != tokens.size() - 1)
				throw new IllegalArgumentException("Deployment accepts one CREATE statement per definition");
		}

		String replaced = sql.substring(0, tokens.get(index).start()) + qualified(owner)
				+ sql.substring(tokens.get(end).end());
		return rewrite(replaced, kind.endsWith("TABLE"), tokens.get(index).start() + qualified(owner).length());
	}

	String expression(String sql) {
		if (sql == null)
			return null;
		var tokens = DatabricksSqlText.tokens(sql);
		for (int i = 0; i < tokens.size() - 1; i++)
			if (tokens.get(i).kind() == ';')
				throw new IllegalArgumentException("Expected one SQL expression or query");
		return rewrite(sql, false, 0);
	}

	String location(String value) {
		String mapped = locations.get(value);
		if (mapped == null)
			throw new IllegalArgumentException("An explicit LOCATION mapping is required for " + value);
		usedLocations.add(value);
		return mapped;
	}

	void validateLocations() {
		if (!usedLocations.containsAll(locations.keySet()))
			throw new IllegalArgumentException(
					"Unused LOCATION mapping: " + difference(locations.keySet(), usedLocations));
	}

	private static Set<String> difference(Set<String> left, Set<String> right) {
		var result = new HashSet<>(left);
		result.removeAll(right);
		return result;
	}

	private String qualified(String name) {
		return dialect.getObjectFullName(targetCatalog, targetSchema, fold(name));
	}

	private String rewrite(String sql, boolean ddl, int headerEnd) {
		List<Token> tokens = DatabricksSqlText.tokens(sql);
		Set<String> ctes = ctes(tokens);
		for (int i = 0; i + 1 < tokens.size(); i++) {
			if (tokens.get(i).word("LATERAL") && tokens.get(i + 1).word("VIEW"))
				throw new UnsupportedOperationException("LATERAL VIEW scopes require explicit relocation");
			if (tokens.get(i).word("IDENTIFIER") && tokens.get(i + 1).kind() == '(')
				throw new UnsupportedOperationException("Dynamic IDENTIFIER expressions require explicit relocation");
			if (tokens.get(i).word("AS") && tokens.get(i + 1).identifier() && namespaceAlias(tokens.get(i + 1).value()))
				throw new IllegalArgumentException(
						"SQL alias conflicts with source namespace: " + tokens.get(i + 1).value());
		}
		for (String cte : ctes)
			if (namespaceAlias(cte))
				throw new IllegalArgumentException("CTE conflicts with source namespace: " + cte);
		StringBuilder result = new StringBuilder();
		int cursor = 0, depth = 0;
		Set<Integer> fromDepths = new HashSet<>(), scalarFromDepths = new HashSet<>(), queryDepths = new HashSet<>();
		boolean relation = false, reference = false, tableOptions = ddl, relationWrapper = false;
		for (int i = 0; i < tokens.size(); i++) {
			Token token = tokens.get(i);
			if (token.start() < headerEnd)
				continue;
			if (token.word("SELECT"))
				queryDepths.add(depth);
			if (ddl && depth == 0 && token.word("AS"))
				tableOptions = false;
			if (token.kind() == '(') {
				depth++;
				relation = relationWrapper;
				relationWrapper = false;
				if (i > 0 && Set.of("EXTRACT", "TRIM", "SUBSTRING")
						.contains(tokens.get(i - 1).value().toUpperCase(Locale.ROOT)))
					scalarFromDepths.add(depth);
				continue;
			}
			if (token.kind() == ')') {
				fromDepths.remove(depth);
				scalarFromDepths.remove(depth);
				queryDepths.remove(depth);
				depth--;
				relation = false;
				continue;
			}
			if (token.kind() == ',' && fromDepths.contains(depth)) {
				relation = true;
				continue;
			}
			if (Set.of("WHERE", "GROUP", "HAVING", "QUALIFY", "ORDER", "LIMIT", "UNION", "EXCEPT", "INTERSECT").stream()
					.anyMatch(token::word))
				fromDepths.remove(depth);
			if (token.word("FROM") && queryDepths.contains(depth) && !scalarFromDepths.contains(depth)) {
				relation = true;
				reference = false;
				fromDepths.add(depth);
				continue;
			}
			if (token.word("JOIN") && queryDepths.contains(depth)
					|| token.word("REFERENCES") && i > 0 && tokens.get(i - 1).kind() == ')') {
				relation = true;
				reference = token.word("REFERENCES");
				continue;
			}
			if (relation && token.word("LATERAL"))
				continue;
			if (tableOptions && depth == 0 && token.word("LOCATION")) {
				if (i + 1 >= tokens.size() || tokens.get(i + 1).kind() != '\'')
					throw new IllegalArgumentException("Expected canonical quoted LOCATION");
				Token path = tokens.get(++i);
				String original = path.value().replace("\\'", "'").replace("\\\\", "\\");
				result.append(sql, cursor, path.start()).append(dialect.toStringLiteral(location(original)));
				cursor = path.end();
				continue;
			}
			if (!token.identifier())
				continue;
			int end = chainEnd(tokens, i);
			List<String> names = names(tokens, i, end);
			boolean call = end + 1 < tokens.size() && tokens.get(end + 1).kind() == '(';
			if (names.size() == 1 && call && functions.contains(fold(token.value())))
				throw new IllegalArgumentException(
						"Fully qualify owned function dependencies to avoid builtin-name ambiguity: " + token.value());
			if (names.size() == 1 && call && relation && !reference) {
				relationWrapper = token.word("STREAM") || token.word("TABLE");
				relation = false;
				i = end;
				continue;
			}
			int owned = 0;
			if (names.size() >= 3 && same(names.get(0), sourceCatalog) && same(names.get(1), sourceSchema)
					&& (relation || call || names.size() >= 4))
				owned = 3;
			else if (names.size() >= 2 && same(names.get(0), sourceSchema) && (relation || call || names.size() >= 3))
				owned = 2;
			else if (names.size() == 1 && (relation && !ctes.contains(fold(token.value())) && !token.word("VALUES")
					|| call && functions.contains(fold(token.value()))))
				owned = 1;
			if (owned > 0) {
				String object = fold(names.get(owned - 1));
				boolean known = (call ? functions.contains(object) || relations.contains(object)
						: relations.contains(object));
				if (!known) {
					if (owned == 1 && call) {
						relation = false;
						i = end;
						continue;
					}
					throw new IllegalArgumentException("Source-schema dependency is not included: " + names);
				}
				int prefixEnd = i + (owned - 1) * 2;
				result.append(sql, cursor, token.start()).append(qualified(object));
				cursor = tokens.get(prefixEnd).end();
			}
			if (relation) {
				int alias = end + 1;
				if (at(tokens, alias, "AS"))
					alias++;
				if (alias < tokens.size() && tokens.get(alias).identifier()
						&& namespaceAlias(tokens.get(alias).value()))
					throw new IllegalArgumentException("Relation alias conflicts with source namespace");
			}
			relation = false;
			i = end;
		}
		return result.append(sql, cursor, sql.length()).toString();
	}

	private boolean namespaceAlias(String value) {
		return same(value, sourceCatalog) || same(value, sourceSchema);
	}

	private static Set<String> ctes(List<Token> tokens) {
		Set<String> result = new HashSet<>();
		int depth = 0;
		for (int i = 0; i < tokens.size(); i++) {
			if (tokens.get(i).kind() == '(')
				depth++;
			if (tokens.get(i).kind() == ')')
				depth--;
			if (!tokens.get(i).word("WITH"))
				continue;
			int next = i + 1;
			if (at(tokens, next, "RECURSIVE"))
				next++;
			while (next < tokens.size() && tokens.get(next).identifier()) {
				String name = fold(tokens.get(next++).value());
				if (next < tokens.size() && tokens.get(next).kind() == '(')
					next = close(tokens, next) + 1;
				if (!at(tokens, next, "AS") || next + 1 >= tokens.size() || tokens.get(next + 1).kind() != '(')
					break;
				if (depth != 0)
					throw new UnsupportedOperationException("Nested WITH scopes require explicit relocation");
				result.add(name);
				next = close(tokens, next + 1) + 1;
				if (next >= tokens.size() || tokens.get(next).kind() != ',')
					break;
				next++;
			}
		}
		return result;
	}

	private static int close(List<Token> tokens, int open) {
		int depth = 0;
		for (int i = open; i < tokens.size(); i++) {
			if (tokens.get(i).kind() == '(')
				depth++;
			if (tokens.get(i).kind() == ')' && --depth == 0)
				return i;
		}
		throw new IllegalArgumentException("Unclosed SQL parentheses");
	}

	private static int chainEnd(List<Token> tokens, int start) {
		if (start >= tokens.size() || !tokens.get(start).identifier())
			throw new IllegalArgumentException("Expected SQL object identifier");
		int end = start;
		while (end + 2 < tokens.size() && tokens.get(end + 1).kind() == '.' && tokens.get(end + 2).identifier())
			end += 2;
		return end;
	}

	private static List<String> names(List<Token> tokens, int start, int end) {
		List<String> result = new ArrayList<>();
		for (int i = start; i <= end; i += 2)
			result.add(tokens.get(i).value());
		return result;
	}

	private static boolean at(List<Token> tokens, int index, String word) {
		return index < tokens.size() && tokens.get(index).word(word);
	}

	private static boolean same(String left, String right) {
		return left != null && right != null && left.equalsIgnoreCase(right);
	}

	private static String fold(String value) {
		return value == null ? null : value.toLowerCase(Locale.ROOT);
	}
}
