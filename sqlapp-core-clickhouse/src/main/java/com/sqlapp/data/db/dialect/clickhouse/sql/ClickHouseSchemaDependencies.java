/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.*;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

/**
 * Bounded, conservative dependency analysis for a single supplied database
 * snapshot.
 */
final class ClickHouseSchemaDependencies {
	record Id(String kind, String schema, String owner, String name) {
	}

	private record Token(String text, boolean identifier, boolean quoted, int start) {
		boolean keyword(String word) {
			return identifier && !quoted && text.equalsIgnoreCase(word);
		}

		boolean symbol(String value) {
			return !identifier && !quoted && text.equals(value);
		}
	}

	private record Reference(Id id, int end) {
	}

	private record Cte(String name, int open, int close, boolean relation) {
	}

	private record CteScope(List<Cte> declarations, int main, int end) {
		boolean bodyOpening(int at) {
			return declarations.stream().anyMatch(cte -> cte.relation() && cte.open() == at);
		}

		boolean local(String name, int at) {
			if (at >= end)
				return false;
			for (int i = 0; i < declarations.size(); i++) {
				Cte candidate = declarations.get(i);
				if (!candidate.name().equals(name))
					continue;
				if (at >= main)
					return relation(candidate);
				for (int body = 0; body < declarations.size(); body++) {
					Cte owner = declarations.get(body);
					if (at > owner.open() && at < owner.close()) {
						if (i < body)
							return relation(candidate);
						throw unsupported("self/forward or ambiguous CTE reference: " + name);
					}
				}
			}
			return false;
		}

		private boolean relation(Cte binding) {
			if (!binding.relation())
				throw unsupported("scalar WITH alias used as a relation: " + binding.name());
			return true;
		}

		void rejectScalarCall(String name, int at) {
			if (at >= end)
				return;
			if (at < main && declarations.stream().noneMatch(owner -> at > owner.open() && at < owner.close()))
				return;
			for (var binding : declarations) {
				if (binding.relation() || !binding.name().equals(name))
					continue;
				if (at > binding.open() && at < binding.close())
					continue;
				throw unsupported("scalar WITH alias used as a callable: " + name);
			}
		}
	}

	private final Schema schema;
	private final Map<Id, AbstractSchemaObject<?>> objects = new LinkedHashMap<>();
	private final Map<Id, Set<Id>> dependencies = new LinkedHashMap<>();
	private final Map<Id, String> createStatements = new LinkedHashMap<>();
	private final Set<String> functionNames;
	private final SqlFactoryRegistry registry;

	ClickHouseSchemaDependencies(Schema schema, Schema other, SqlFactoryRegistry registry) {
		this.schema = schema;
		this.registry = registry;
		if (!registry.getOptions().isDecorateSchemaName())
			throw unsupported("decorateSchemaName=false for lifecycle SQL");
		this.functionNames = new LinkedHashSet<>();
		for (var function : schema.getFunctions())
			functionNames.add(function.getName());
		for (var function : other.getFunctions())
			functionNames.add(function.getName());
		for (var function : schema.getFunctions())
			add(function);
		for (var table : schema.getTables())
			add(table);
		for (var view : schema.getViews())
			add(view);
		for (var view : schema.getMviews())
			add(view);
		for (var projection : schema.getProjections())
			add(projection);
		for (var entry : objects.entrySet())
			analyze(entry.getKey(), entry.getValue());
	}

	Id id(AbstractSchemaObject<?> object) {
		if (object instanceof Function)
			return new Id("function", "", "", object.getName());
		if (object instanceof Projection projection) {
			String database = projection.getTableSchemaName() == null ? database(object)
					: projection.getTableSchemaName();
			return new Id("projection", database, projection.getTableName(),
					projection.getSpecifics().getOrDefault("clickhouse.name", projection.getName()));
		}
		return new Id("relation", database(object), "", object.getName());
	}

	private String database(AbstractSchemaObject<?> object) {
		return object.getSchemaName() == null ? schema.getName() : object.getSchemaName();
	}

	private void add(AbstractSchemaObject<?> object) {
		Id key = id(object);
		if (!key.kind().equals("function") && !Objects.equals(key.schema(), schema.getName()))
			throw unsupported("object outside the supplied database: " + key);
		if (objects.putIfAbsent(key, object) != null)
			throw unsupported("duplicate physical identity: " + key);
		dependencies.put(key, new LinkedHashSet<>());
	}

	private void analyze(Id key, AbstractSchemaObject<?> object) {
		if (object instanceof Table table && table.getTableType() == Table.TableType.Temporary)
			throw unsupported("session temporary tables in a database snapshot");
		if (object instanceof Projection projection) {
			if (projection.getTableName() == null)
				throw unsupported("projection without a source table: " + key);
			require(key, new Id("relation", key.schema(), "", projection.getTableName()));
		}
		if (object.getClass() == Table.class) {
			String engine = object.getSpecifics().getOrDefault("clickhouse.engine", "MergeTree").split("\\(", 2)[0]
					.strip();
			if (!engine.equals("Memory") && !engine.endsWith("MergeTree"))
				throw unsupported("engine with unmodeled dependencies: " + engine);
		}
		var sql = registry.createSql(object, SqlType.CREATE);
		if (sql.size() != 1)
			throw unsupported("multiple CREATE statements for " + key);
		String create = sql.getFirst().getSqlText();
		List<Token> tokens = tokens(create);
		CteScope ctes = ctes(tokens);
		var qualify = new ArrayList<Integer>();
		validateDeclaration(key, object, tokens);
		boolean fromList = false;
		int fromDepth = -1, depth = 0;
		boolean selectSeen = false;
		for (int i = 0; i < tokens.size(); i++) {
			Token token = tokens.get(i);
			if (token.quoted() && !token.identifier())
				continue;
			if (token.symbol("(")) {
				depth++;
				if (i + 1 < tokens.size() && (tokens.get(i + 1).keyword("SELECT") || tokens.get(i + 1).keyword("WITH"))
						&& !ctes.bodyOpening(i) && (i == 0 || !declarationName(tokens, i - 1)))
					throw unsupported("subquery dependencies in " + key);
			} else if (token.symbol(")"))
				depth--;
			if (token.identifier() && i + 1 < tokens.size() && tokens.get(i + 1).symbol("(")
					&& !declarationName(tokens, i))
				ctes.rejectScalarCall(token.text(), i);
			if (token.keyword("DEPENDS") || (object instanceof Mview && !selectSeen && token.keyword("REFRESH")))
				throw unsupported("refresh/scheduler dependencies in " + key);
			if (token.keyword("CLUSTER") && i > 0 && tokens.get(i - 1).keyword("ON"))
				throw unsupported("ON CLUSTER execution in a single database plan");
			if ((object.getClass() == Table.class || object instanceof Mview) && depth == 0
					&& token.keyword("ENGINE")) {
				if (i + 2 >= tokens.size() || !tokens.get(i + 1).symbol("="))
					throw unsupported("unmodeled engine syntax");
				String engine = tokens.get(i + 2).text();
				if (!engine.equals("Memory") && !engine.endsWith("MergeTree"))
					throw unsupported("engine with unmodeled dependencies: " + engine);
			}
			if (token.identifier() && i + 1 < tokens.size() && tokens.get(i + 1).symbol("(")
					&& !functionNames.contains(token.text())
					&& (token.text().toLowerCase(Locale.ROOT).startsWith("dictget")
							|| token.text().equalsIgnoreCase("dictHas") || token.text().equalsIgnoreCase("dictIsIn")
							|| token.text().equalsIgnoreCase("joinGet")
							|| token.text().equalsIgnoreCase("joinGetOrNull")))
				throw unsupported("string-based lookup dependencies in " + key);
			if (token.identifier()
					&& Set.of("in", "notin", "globalin", "globalnotin").contains(token.text().toLowerCase(Locale.ROOT))
					&& i + 1 < tokens.size() && tokens.get(i + 1).symbol("(") && i + 2 < tokens.size()
					&& !literalSet(tokens, i + 1))
				throw unsupported("functional set-membership syntax in " + key);
			if (token.keyword("SELECT")) {
				selectSeen = true;
				fromList = false;
			}
			if (token.keyword("FROM") || token.keyword("JOIN")
					|| (token.keyword("IN") && i + 1 < tokens.size() && !tokens.get(i + 1).symbol("("))
					|| (object instanceof Mview && !selectSeen && token.keyword("TO"))
					|| (fromList && depth == fromDepth && token.symbol(","))) {
				Reference reference = reference(tokens, i + 1,
						object instanceof Mview && !selectSeen && token.keyword("TO"));
				if (reference.end() == i + 1 && ctes.local(reference.id().name(), i + 1)) {
					if (token.keyword("FROM")) {
						fromList = true;
						fromDepth = depth;
					}
					i = reference.end();
					continue;
				}
				if (reference.end() == i + 1) {
					if (object.getDefinition() != null && !object.getDefinition().isEmpty())
						throw unsupported("unqualified reference in authoritative definition: " + reference.id());
					qualify.add(tokens.get(i + 1).start());
				}
				require(key, reference.id());
				if (token.keyword("FROM")) {
					fromList = true;
					fromDepth = depth;
				}
				i = reference.end();
				continue;
			}
			if (depth == fromDepth && (token.keyword("ON") || token.keyword("USING") || token.keyword("WHERE")
					|| token.keyword("PREWHERE") || token.keyword("GROUP") || token.keyword("ORDER")
					|| token.keyword("HAVING") || token.keyword("LIMIT") || token.keyword("UNION")
					|| token.keyword("SETTINGS") || token.keyword("FORMAT")))
				fromList = false;
			if (token.identifier() && i + 1 < tokens.size() && tokens.get(i + 1).symbol("(")
					&& functionNames.contains(token.text()) && !declarationName(tokens, i))
				require(key, new Id("function", "", "", token.text()));
			if (object.getClass() == Table.class && depth == 0 && token.keyword("AS"))
				throw unsupported("CREATE TABLE AS dependencies in " + key);
		}
		var resolved = new StringBuilder(create);
		for (int i = qualify.size() - 1; i >= 0; i--)
			resolved.insert(qualify.get(i), registry.getDialect().quote(schema.getName()) + ".");
		createStatements.put(key, resolved.toString());
	}

	String createStatement(Id id) {
		return createStatements.get(id);
	}

	String qualifyAlter(String sql) {
		List<Token> tokens = tokens(sql);
		var positions = new ArrayList<Integer>();
		CteScope ctes = ctes(tokens);
		boolean fromList = false;
		int fromDepth = -1, depth = 0;
		for (int i = 0; i < tokens.size(); i++) {
			Token token = tokens.get(i);
			if (token.quoted() && !token.identifier())
				continue;
			if (token.symbol("("))
				depth++;
			else if (token.symbol(")"))
				depth--;
			if (token.identifier() && i + 1 < tokens.size() && tokens.get(i + 1).symbol("(")
					&& !declarationName(tokens, i))
				ctes.rejectScalarCall(token.text(), i);
			if (token.keyword("SELECT"))
				fromList = false;
			if (token.keyword("FROM") || token.keyword("JOIN")
					|| (token.keyword("IN") && i + 1 < tokens.size() && !tokens.get(i + 1).symbol("("))
					|| (fromList && depth == fromDepth && token.symbol(","))) {
				var reference = reference(tokens, i + 1);
				if (reference.end() == i + 1 && ctes.local(reference.id().name(), i + 1)) {
					if (token.keyword("FROM")) {
						fromList = true;
						fromDepth = depth;
					}
					i = reference.end();
					continue;
				}
				if (!objects.containsKey(reference.id()))
					throw unsupported("ALTER reference absent from target snapshot: " + reference.id());
				if (reference.end() == i + 1)
					positions.add(tokens.get(i + 1).start());
				if (token.keyword("FROM")) {
					fromList = true;
					fromDepth = depth;
				}
				i = reference.end();
				continue;
			}
			if (depth == fromDepth && (token.keyword("ON") || token.keyword("USING") || token.keyword("WHERE")
					|| token.keyword("GROUP") || token.keyword("ORDER") || token.keyword("LIMIT")
					|| token.keyword("UNION")))
				fromList = false;
		}
		var result = new StringBuilder(sql);
		for (int i = positions.size() - 1; i >= 0; i--)
			result.insert(positions.get(i), registry.getDialect().quote(schema.getName()) + ".");
		return result.toString();
	}

	private CteScope ctes(List<Token> tokens) {
		int with = -1;
		for (int i = 0; i < tokens.size(); i++)
			if (tokens.get(i).keyword("WITH")) {
				if (with >= 0)
					throw unsupported("nested or multiple WITH scopes");
				with = i;
			}
		if (with < 0)
			return new CteScope(List.of(), Integer.MAX_VALUE, Integer.MAX_VALUE);
		var enclosing = new ArrayDeque<Integer>();
		for (int i = 0; i < with; i++) {
			if (tokens.get(i).symbol("("))
				enclosing.push(i);
			if (tokens.get(i).symbol(")"))
				enclosing.pop();
		}
		int scopeEnd = tokens.size();
		if (!enclosing.isEmpty()) {
			int depth = 0;
			for (int i = enclosing.peek(); i < tokens.size(); i++) {
				if (tokens.get(i).symbol("("))
					depth++;
				if (tokens.get(i).symbol(")") && --depth == 0) {
					scopeEnd = i;
					break;
				}
			}
		}
		var result = new ArrayList<Cte>();
		var names = new HashSet<String>();
		int at = with + 1;
		while (true) {
			if (result.size() >= 256)
				throw unsupported("more than 256 WITH declarations");
			if (at >= scopeEnd || tokens.get(at).keyword("RECURSIVE"))
				throw unsupported("recursive or incomplete WITH");
			if (at + 3 < scopeEnd && tokens.get(at).identifier() && tokens.get(at + 1).keyword("AS")
					&& tokens.get(at + 2).symbol("(") && tokens.get(at + 3).keyword("SELECT")) {
				String name = tokens.get(at).text();
				if (!names.add(name))
					throw unsupported("duplicate WITH name: " + name);
				int open = at + 2, close = open, depth = 0;
				for (; close < scopeEnd; close++) {
					if (tokens.get(close).symbol("("))
						depth++;
					if (tokens.get(close).symbol(")") && --depth == 0)
						break;
				}
				if (close == scopeEnd)
					throw unsupported("unterminated CTE body");
				result.add(new Cte(name, open, close, true));
				at = close + 1;
			} else {
				int expression = at, depth = 0;
				for (; at < scopeEnd; at++) {
					Token token = tokens.get(at);
					if (token.symbol("-") && at + 1 < scopeEnd && tokens.get(at + 1).symbol(">"))
						throw unsupported("lambda in scalar WITH");
					if (depth == 0 && token.keyword("AS"))
						break;
					if (depth == 0 && (token.keyword("SELECT") || token.symbol(",")))
						throw unsupported("scalar WITH without AS alias");
					if (token.symbol("("))
						depth++;
					else if (token.symbol(")"))
						depth--;
				}
				if (at == expression || at + 1 >= scopeEnd || !tokens.get(at + 1).identifier())
					throw unsupported("scalar WITH without expression/name");
				String name = tokens.get(at + 1).text();
				if (!names.add(name))
					throw unsupported("duplicate WITH name: " + name);
				result.add(new Cte(name, expression - 1, at, false));
				at += 2;
			}
			if (at < tokens.size() && tokens.get(at).symbol(",")) {
				at++;
				continue;
			}
			if (at >= scopeEnd || !tokens.get(at).keyword("SELECT"))
				throw unsupported("CTE without a main SELECT");
			break;
		}
		if (tokens.stream()
				.anyMatch(token -> token.keyword("UNION") || token.keyword("INTERSECT") || token.keyword("EXCEPT")))
			throw unsupported("CTE set operations");
		return new CteScope(List.copyOf(result), at, scopeEnd);
	}

	private boolean literalSet(List<Token> tokens, int start) {
		int depth = 0;
		for (int i = start; i < tokens.size(); i++) {
			Token token = tokens.get(i);
			if (token.identifier() && !token.keyword("NULL") && !token.keyword("TRUE") && !token.keyword("FALSE"))
				return false;
			if (token.symbol("("))
				depth++;
			if (token.symbol(")") && --depth == 0)
				return true;
		}
		return false;
	}

	private void validateDeclaration(Id key, AbstractSchemaObject<?> object, List<Token> tokens) {
		if (tokens.isEmpty())
			throw unsupported("empty CREATE SQL");
		if (object instanceof Projection) {
			if (tokens.size() < 5 || !tokens.get(0).keyword("ALTER") || !tokens.get(1).keyword("TABLE"))
				throw unsupported("projection definition is not ALTER TABLE ADD PROJECTION");
			var table = reference(tokens, 2);
			if (table.end() == 2)
				throw unsupported("unqualified projection table identity");
			if (!table.id().equals(new Id("relation", key.schema(), "", key.owner())))
				throw unsupported("projection definition source differs from model");
			int at = table.end() + 1;
			if (at + 2 >= tokens.size() || !tokens.get(at).keyword("ADD") || !tokens.get(at + 1).keyword("PROJECTION"))
				throw unsupported("projection definition is not ADD PROJECTION");
			at += 2;
			if (tokens.get(at).keyword("IF"))
				at += 3;
			if (at >= tokens.size() || !tokens.get(at).identifier() || !tokens.get(at).text().equals(key.name()))
				throw unsupported("projection definition name differs from model");
			return;
		}
		if (!tokens.getFirst().keyword("CREATE"))
			throw unsupported("definition is not a CREATE statement");
		int at = 1;
		boolean materialized = at < tokens.size() && tokens.get(at).keyword("MATERIALIZED");
		if (materialized != (object instanceof Mview))
			throw unsupported("materialized-view kind differs from model");
		if (materialized)
			at++;
		String kind = object instanceof Function ? "FUNCTION"
				: object instanceof View || object instanceof Mview ? "VIEW" : "TABLE";
		if (at >= tokens.size() || !tokens.get(at).keyword(kind))
			throw unsupported("CREATE kind differs from model or uses replacement/temporary syntax");
		at++;
		if (at < tokens.size() && tokens.get(at).keyword("IF"))
			at += 3;
		// A relation's column list follows its declared name, so parse its identity
		// separately from FROM references (where '(' means a table function).
		if (at >= tokens.size() || !tokens.get(at).identifier())
			throw unsupported("missing CREATE identity");
		String database = schema.getName(), name = tokens.get(at).text();
		if (!(object instanceof Function) && (at + 1 >= tokens.size() || !tokens.get(at + 1).symbol(".")))
			throw unsupported("unqualified CREATE identity");
		if (at + 2 < tokens.size() && tokens.get(at + 1).symbol(".")) {
			database = name;
			name = tokens.get(at + 2).text();
		}
		if (!name.equals(key.name()) || (!(object instanceof Function) && !database.equals(key.schema())))
			throw unsupported("CREATE identity differs from model: " + key);
		if (object instanceof Function && at + 1 < tokens.size() && tokens.get(at + 1).symbol("."))
			throw unsupported("qualified global function definition");
	}

	private boolean declarationName(List<Token> tokens, int index) {
		int previous = index - 1;
		if (previous > 0 && tokens.get(previous).symbol("."))
			previous -= 2;
		if (previous >= 2 && tokens.get(previous).keyword("EXISTS"))
			previous -= 3;
		return previous >= 0 && (tokens.get(previous).keyword("TABLE") || tokens.get(previous).keyword("VIEW")
				|| tokens.get(previous).keyword("FUNCTION") || tokens.get(previous).keyword("PROJECTION"));
	}

	private Reference reference(List<Token> tokens, int start) {
		return reference(tokens, start, false);
	}

	private Reference reference(List<Token> tokens, int start, boolean allowColumns) {
		if (start >= tokens.size() || !tokens.get(start).identifier())
			throw unsupported("ambiguous relation reference");
		String database = schema.getName(), name = tokens.get(start).text();
		int end = start;
		if (end + 1 < tokens.size() && tokens.get(end + 1).symbol(".")) {
			if (end + 2 >= tokens.size() || !tokens.get(end + 2).identifier())
				throw unsupported("incomplete qualified reference");
			database = name;
			name = tokens.get(end + 2).text();
			end += 2;
		}
		if (end + 1 < tokens.size()
				&& ((!allowColumns && tokens.get(end + 1).symbol("(")) || tokens.get(end + 1).symbol(".")))
			throw unsupported("table function or multi-part relation reference");
		return new Reference(new Id("relation", database, "", name), end);
	}

	private void require(Id dependent, Id dependency) {
		if (!objects.containsKey(dependency))
			throw unsupported("missing reference " + dependency + " required by " + dependent);
		dependencies.get(dependent).add(dependency);
	}

	List<Id> order() {
		var result = new ArrayList<Id>();
		var visiting = new HashSet<Id>();
		var visited = new HashSet<Id>();
		for (Id id : objects.keySet())
			visit(id, visiting, visited, result);
		return result;
	}

	void validateDrops(Set<Id> deleted) {
		for (var entry : dependencies.entrySet())
			if (!deleted.contains(entry.getKey()))
				for (Id dependency : entry.getValue())
					if (deleted.contains(dependency))
						throw unsupported("retained object " + entry.getKey() + " references deleted " + dependency);
	}

	private void visit(Id id, Set<Id> visiting, Set<Id> visited, List<Id> result) {
		if (visited.contains(id))
			return;
		if (visiting.size() >= 256)
			throw unsupported("dependency nesting beyond 256 objects");
		if (!visiting.add(id))
			throw unsupported("dependency cycle at " + id);
		for (Id dependency : dependencies.get(id))
			visit(dependency, visiting, visited, result);
		visiting.remove(id);
		visited.add(id);
		result.add(id);
	}

	private static UnsupportedOperationException unsupported(String detail) {
		return new UnsupportedOperationException(
				"ClickHouse Schema lifecycle cannot resolve " + detail + "; use a separate reviewed plan");
	}

	private static List<Token> tokens(String sql) {
		var result = new ArrayList<Token>();
		int depth = 0;
		for (int i = 0; i < sql.length();) {
			char c = sql.charAt(i);
			if (Character.isWhitespace(c)) {
				i++;
				continue;
			}
			if (c == '$' || c == '{' || c == '}' || c == '?')
				throw unsupported("dynamic parameters or dollar-quoted text");
			if (sql.startsWith("--", i) || c == '#') {
				while (i < sql.length() && sql.charAt(i) != '\n' && sql.charAt(i) != '\r')
					i++;
				continue;
			}
			if (sql.startsWith("/*", i)) {
				int end = sql.indexOf("*/", i + 2);
				if (end < 0)
					throw unsupported("unterminated comment");
				if (sql.substring(i + 2, end).contains("/*"))
					throw unsupported("nested comments");
				i = end + 2;
				continue;
			}
			if (c == '\'' || c == '`' || c == '"') {
				int start = i;
				char quote = c;
				var text = new StringBuilder();
				boolean closed = false;
				i++;
				while (i < sql.length()) {
					c = sql.charAt(i++);
					if (c == '\\') {
						if (i == sql.length())
							throw unsupported("unfinished quoted escape");
						char escaped = sql.charAt(i++);
						if (quote != '\'' && "\\`\"'".indexOf(escaped) < 0)
							throw unsupported("nonliteral identifier escape");
						text.append(escaped);
					} else if (c == quote) {
						if (i < sql.length() && sql.charAt(i) == quote) {
							text.append(quote);
							i++;
						} else {
							closed = true;
							break;
						}
					} else
						text.append(c);
				}
				if (!closed)
					throw unsupported("unterminated quoted text");
				result.add(new Token(text.toString(), quote != '\'', true, start));
				continue;
			}
			if (Character.isLetter(c) || c == '_') {
				int start = i++;
				while (i < sql.length() && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_'))
					i++;
				result.add(new Token(sql.substring(start, i), true, false, start));
				continue;
			}
			if (c == ';') {
				if (!sql.substring(i + 1).isBlank())
					throw unsupported("multiple SQL statements");
				i++;
				continue;
			}
			if (c == '(' && ++depth > 256)
				throw unsupported("SQL nesting beyond 256 parentheses");
			if (c == ')' && --depth < 0)
				throw unsupported("unbalanced parentheses");
			result.add(new Token(String.valueOf(c), false, false, i));
			i++;
		}
		if (depth != 0)
			throw unsupported("unbalanced parentheses");
		return result;
	}
}
