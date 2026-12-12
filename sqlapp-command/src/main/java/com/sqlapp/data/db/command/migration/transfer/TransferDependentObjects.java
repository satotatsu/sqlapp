/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.transfer;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.metadata.AbstractSchemaObjectReader;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Trigger;
import com.sqlapp.data.schemas.View;

/**
 * Names the source views and triggers that use the transferred tables. A
 * transfer creates tables, constraints and indexes only; without this report
 * those objects would be missing on the target without being named.
 */
final class TransferDependentObjects {
	/** A view or trigger of the source that the transfer does not create. */
	static final String CODE = "[SCHEMA_DEPENDENT_OBJECT]";
	/** Objects named one by one; the rest are counted. */
	static final int LIMIT = 50;
	/** File of the proposed views in the prepared job directory. */
	static final String VIEW_SCRIPT = "dependent-views.sql";

	private TransferDependentObjects() {
	}

	/**
	 * @param tables names of the transferred source tables
	 * @return one warning per dependent object, or a warning that the objects could
	 *         not be read
	 */
	static List<String> warnings(final Connection connection, final Dialect dialect, final Schema schema,
			final Collection<String> tables) {
		return warnings(connection, dialect, schema, tables, null, Map.of(), List.of());
	}

	/**
	 * @param targetDialect target product, to propose each view's query for it;
	 *                      {@code null} proposes none
	 * @param renames       target table names by lower-case source table name
	 */
	static List<String> warnings(final Connection connection, final Dialect dialect, final Schema schema,
			final Collection<String> tables, final Dialect targetDialect, final Map<String, String> renames,
			final List<com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration.Mapping> mappings) {
		return warnings(connection, dialect, schema, tables, targetDialect, renames, mappings, new StringBuilder());
	}

	/**
	 * @param script receives a SQL script of the proposed views, in the order of
	 *               the warnings, with the views that could not be converted as
	 *               comments; empty when there are no dependent views
	 */
	static List<String> warnings(final Connection connection, final Dialect dialect, final Schema schema,
			final Collection<String> tables, final Dialect targetDialect, final Map<String, String> renames,
			final List<com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration.Mapping> mappings,
			final StringBuilder script) {
		if (tables.isEmpty()) {
			return List.of();
		}
		final var read = new ArrayList<Object>();
		final var views = new ArrayList<View>();
		final var triggers = new ArrayList<Trigger>();
		final var unreadable = new ArrayList<String>();
		final var schemaReader = dialect.getCatalogReader().getSchemaReader();
		read(connection, schemaReader.getViewReader(), schema, read, "views", unreadable);
		read(connection, schemaReader.getTriggerReader(), schema, read, "triggers", unreadable);
		read(connection, schemaReader.getProcedureReader(), schema, read, "procedures", unreadable);
		read(connection, schemaReader.getFunctionReader(), schema, read, "functions", unreadable);
		final var routines = new ArrayList<com.sqlapp.data.schemas.Routine<?>>();
		for (final Object object : read) {
			if (object instanceof View view) {
				views.add(view);
			} else if (object instanceof Trigger trigger) {
				triggers.add(trigger);
			} else if (object instanceof com.sqlapp.data.schemas.Routine<?> routine) {
				routines.add(routine);
			}
		}
		final var warnings = new ArrayList<String>();
		final var objects = new ArrayList<String>();
		final var dependent = dependentViews(views, tables);
		for (final var entry : dependent.entrySet()) {
			objects.add(CODE + " View " + entry.getKey() + " reads transferred "
					+ (entry.getValue().size() == 1 ? "table " : "tables ") + String.join(", ", entry.getValue())
					+ ". Views are not transferred: create it on the target before applications use it."
					+ proposal(views, entry.getKey(), entry.getValue(), dependent.keySet(), schema, tables, dialect,
							targetDialect, renames, mappings, script));
		}
		final Set<String> selected = lower(tables);
		for (final Trigger trigger : triggers) {
			if (trigger.getTableName() != null && selected.contains(trigger.getTableName().toLowerCase(Locale.ROOT))) {
				objects.add(CODE + " Trigger " + trigger.getName() + " on table " + trigger.getTableName()
						+ " is not transferred: what it does when rows change (audit rows, derived values, checks) does not happen on the target. Create it on the target before applications write there."
						+ describe(trigger, dialect, targetDialect, selected));
			}
		}
		for (final var routine : routines) {
			final String text = routine(routine, triggers, selected, targetDialect);
			if (text != null) {
				objects.add(text);
			}
		}
		warnings.addAll(objects.subList(0, Math.min(LIMIT, objects.size())));
		if (objects.size() > LIMIT) {
			warnings.add(CODE + " " + (objects.size() - LIMIT)
					+ " more views, triggers and routines use the transferred tables and are not transferred.");
		}
		for (final String kind : unreadable) {
			warnings.add(CODE + " The source " + kind + " could not be read, so " + kind
					+ " that use the transferred tables are not listed. They are not transferred; check the source for them.");
		}
		return warnings;
	}

	/**
	 * A procedure or function whose body names a transferred table: which tables it
	 * reads and writes, its language, and the triggers that call it. Routines are
	 * not converted; their bodies are in each product's procedural language.
	 *
	 * @return {@code null} when the body names no transferred table
	 */
	static String routine(final com.sqlapp.data.schemas.Routine<?> routine, final List<Trigger> triggers,
			final Set<String> transferred, final Dialect targetDialect) {
		final List<String> lines = routine.getStatement() != null && !routine.getStatement().isEmpty()
				? routine.getStatement()
				: routine.getDefinition();
		if (lines == null || lines.isEmpty()) {
			return null;
		}
		final String body = String.join("\n", lines);
		final var used = new ArrayList<String>();
		for (final String table : transferred) {
			if (mentions(body, table)) {
				used.add(table);
			}
		}
		if (used.isEmpty()) {
			return null;
		}
		final var written = new LinkedHashSet<String>();
		final var matcher = WRITES.matcher(body);
		while (matcher.find()) {
			final String[] names = matcher.group(1).replaceAll("[\"`\\[\\]\\s]", "").split("\\.");
			final String name = names[names.length - 1];
			if (!name.isEmpty() && !Set.of("set", "as", "of", "on", "or", "for", "from", "into", "begin")
					.contains(name.toLowerCase(Locale.ROOT))) {
				written.add(name);
			}
		}
		final String kind = routine instanceof com.sqlapp.data.schemas.Procedure ? "Procedure" : "Function";
		final var text = new StringBuilder(CODE + " " + kind + " " + routine.getName() + " uses transferred "
				+ (used.size() == 1 ? "table " : "tables ") + String.join(", ", used) + " and is not transferred:"
				+ " rewrite it" + (targetDialect == null ? "" : " for " + targetDialect.getProductName())
				+ " and create it on the target before applications call it.");
		final var parts = new ArrayList<String>();
		if (routine.getLanguage() != null && !routine.getLanguage().isBlank()) {
			parts.add("is written in " + routine.getLanguage());
		}
		if (!written.isEmpty()) {
			final var missing = written.stream().filter(name -> !transferred.contains(name.toLowerCase(Locale.ROOT)))
					.toList();
			parts.add("writes " + String.join(", ", written)
					+ (missing.isEmpty() ? "" : " (not transferred: " + String.join(", ", missing) + ")"));
		}
		final var callers = new ArrayList<String>();
		for (final Trigger trigger : triggers) {
			final String statement = trigger.getStatement() == null ? "" : String.join("\n", trigger.getStatement());
			if (Pattern
					.compile("\\bexecute\\s+(?:function|procedure)\\s+(?:[\\w$\"]+\\.)?\"?"
							+ Pattern.quote(routine.getName()) + "\"?\\s*\\(", Pattern.CASE_INSENSITIVE)
					.matcher(statement).find()) {
				callers.add(trigger.getName());
			}
		}
		if (!callers.isEmpty()) {
			parts.add("is called by trigger " + String.join(", ", callers));
		}
		if (!parts.isEmpty()) {
			text.append(" It ").append(String.join("; ", parts)).append('.');
		}
		return text.toString();
	}

	private static final Pattern WRITES = Pattern.compile(
			"\\b(?:insert\\s+into|update|delete\\s+from|delete|merge\\s+into)\\s+((?:[\\w$#\"`\\[\\]]+\\s*\\.\\s*)*[\\w$#\"`\\[\\]]+)",
			Pattern.CASE_INSENSITIVE);

	/**
	 * What a rewrite of the trigger needs to know: when it fires, whether per row
	 * or per statement, the routine it calls, and the tables it writes; tables that
	 * are not transferred are named, since the trigger would fail without them.
	 */
	static String describe(final Trigger trigger, final Dialect dialect, final Dialect targetDialect,
			final Set<String> transferred) {
		final var parts = new ArrayList<String>();
		final var events = new ArrayList<String>();
		if (trigger.getEventManipulation() != null) {
			trigger.getEventManipulation().forEach(event -> events.add(event.toUpperCase(Locale.ROOT)));
		}
		final String timing = trigger.getActionTiming() == null ? ""
				: trigger.getActionTiming().toUpperCase(Locale.ROOT) + " ";
		if (!events.isEmpty()) {
			parts.add("fires " + timing + String.join(", ", events));
		}
		// SQL Server table triggers fire once per statement; schema files read before
		// SqlServer2005TriggerReader recorded that record ROW.
		final boolean sqlServer = dialect != null && dialect.getProductName() != null
				&& dialect.getProductName().contains("SQL Server");
		final String orientation = sqlServer ? "STATEMENT" : trigger.getActionOrientation();
		final boolean statementLevel = orientation != null
				&& orientation.toUpperCase(Locale.ROOT).contains("STATEMENT");
		if (orientation != null) {
			parts.add(statementLevel ? "once per statement" : "for each row");
		}
		final String body = trigger.getStatement() == null ? "" : String.join("\n", trigger.getStatement());
		final var routine = Pattern
				.compile("\\bexecute\\s+(?:function|procedure)\\s+([\\w$.\"]+)\\s*\\(", Pattern.CASE_INSENSITIVE)
				.matcher(body);
		if (routine.find()) {
			parts.add("its body is in function " + routine.group(1) + "()");
		}
		final var written = new LinkedHashSet<String>();
		final var matcher = WRITES.matcher(body);
		while (matcher.find()) {
			final String[] names = matcher.group(1).replaceAll("[\"`\\[\\]\\s]", "").split("\\.");
			final String name = names[names.length - 1];
			// Words after the events of a trigger header (AFTER UPDATE AS, UPDATE OF col).
			if (!name.isEmpty() && !Set.of("set", "as", "of", "on", "or", "for", "from", "into", "begin")
					.contains(name.toLowerCase(Locale.ROOT))) {
				written.add(name);
			}
		}
		if (!written.isEmpty()) {
			final var missing = written.stream().filter(name -> !transferred.contains(name.toLowerCase(Locale.ROOT)))
					.toList();
			parts.add("writes " + String.join(", ", written)
					+ (missing.isEmpty() ? "" : " (not transferred: " + String.join(", ", missing) + ")"));
		}
		if (targetDialect != null && dialect != null && dialect.getProductName() != null
				&& !dialect.getProductName().equals(targetDialect.getProductName())) {
			if (body.toLowerCase(Locale.ROOT).matches("(?s).*\\b(inserted|deleted)\\b.*")) {
				parts.add(
						"it reads the inserted/deleted tables of SQL Server, which are OLD and NEW rows (or transition tables) on "
								+ targetDialect.getProductName());
			}
			if (statementLevel && "MySQL".equalsIgnoreCase(targetDialect.getProductName())) {
				parts.add("MySQL has only row-level triggers");
			}
		}
		return parts.isEmpty() ? "" : " It " + String.join("; ", parts) + ".";
	}

	/** The view's query converted for the target, or why it was not. */
	private static String proposal(final List<View> views, final String name, final Set<String> reads,
			final Set<String> dependentNames, final Schema schema, final Collection<String> transferred,
			final Dialect dialect, final Dialect targetDialect, final Map<String, String> renames,
			final List<com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration.Mapping> mappings,
			final StringBuilder script) {
		if (targetDialect == null) {
			return "";
		}
		final View view = views.stream().filter(v -> v.getName().equals(name)).findFirst().orElse(null);
		if (view == null || view.getStatement() == null) {
			return "";
		}
		final Set<String> selected = lower(transferred);
		final var tables = new ArrayList<com.sqlapp.data.schemas.Table>();
		for (final var table : schema.getTables()) {
			if (selected.contains(table.getName().toLowerCase(Locale.ROOT))) {
				tables.add(table);
			}
		}
		// A view on another dependent view reads it like a table.
		for (final View other : views) {
			if (dependentNames.contains(other.getName()) && !other.getName().equals(name)) {
				tables.add(other);
			}
		}
		final var result = com.sqlapp.data.db.dialect.defaultvalue.ViewQueryMigration
				.convert(String.join("\n", view.getStatement()), tables, dialect, targetDialect, renames, mappings);
		if (script.isEmpty()) {
			script.append("-- Views that read the transferred tables, for ").append(targetDialect.getProductName())
					.append(".\n-- The transfer does not run this script: check each view, then run it after the copy.\n");
		}
		script.append("\n-- View ").append(name).append(" (reads ").append(String.join(", ", reads)).append(")\n");
		if (!result.converted()) {
			script.append("-- Not converted: ").append(result.unsupported().replaceAll("\\s+", " "))
					.append(". Write it by hand.\n");
			return " Its query could not be converted (" + result.unsupported() + "); write it for "
					+ targetDialect.getProductName() + " by hand.";
		}
		final String target = renames.getOrDefault(name.toLowerCase(Locale.ROOT), name);
		for (final String difference : result.differences()) {
			script.append("-- Difference: ").append(difference).append('\n');
		}
		script.append("CREATE VIEW ").append(targetDialect.quote(target)).append(" AS ").append(result.targetQuery())
				.append(";\n");
		return " Proposed for " + targetDialect.getProductName() + ": CREATE VIEW " + targetDialect.quote(target)
				+ " AS " + result.targetQuery() + "." + (result.differences().isEmpty() ? ""
						: " Differences: " + String.join("; ", result.differences()) + ".");
	}

	private static void read(final Connection connection, final AbstractSchemaObjectReader<?> reader,
			final Schema schema, final List<Object> result, final String kind, final List<String> unreadable) {
		if (reader == null) {
			return;
		}
		try {
			reader.setCatalogName(schema.getCatalogName());
			reader.setSchemaName(schema.getName());
			// Views with their columns: a view on a view reads them like a table.
			result.addAll("triggers".equals(kind) ? reader.getAll(connection) : reader.getAllFull(connection));
		} catch (final RuntimeException failure) {
			unreadable.add(kind);
		}
	}

	/**
	 * Views whose definition names a transferred table, or a view that does, by
	 * name. Matching is by whole words, case-insensitive, so a view may be listed
	 * for a column or alias of the same name; that errs on the side of naming it.
	 */
	static Map<String, Set<String>> dependentViews(final List<View> views, final Collection<String> tables) {
		final var result = new LinkedHashMap<String, Set<String>>();
		final var definitions = new LinkedHashMap<String, String>();
		for (final View view : views) {
			if (view.getStatement() != null) {
				definitions.put(view.getName(), String.join("\n", view.getStatement()));
			}
		}
		for (final var entry : definitions.entrySet()) {
			for (final String table : tables) {
				if (mentions(entry.getValue(), table)) {
					result.computeIfAbsent(entry.getKey(), name -> new LinkedHashSet<>()).add(table);
				}
			}
		}
		// Views on those views use the same tables.
		boolean changed = true;
		while (changed) {
			changed = false;
			for (final var entry : definitions.entrySet()) {
				for (final var dependent : List.copyOf(result.entrySet())) {
					if (!dependent.getKey().equals(entry.getKey()) && mentions(entry.getValue(), dependent.getKey())
							&& result.computeIfAbsent(entry.getKey(), name -> new LinkedHashSet<>())
									.addAll(dependent.getValue())) {
						changed = true;
					}
				}
			}
		}
		return result;
	}

	private static boolean mentions(final String definition, final String name) {
		return Pattern.compile("(?<![\\w$#])" + Pattern.quote(name) + "(?![\\w$#])",
				Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(definition).find();
	}

	private static Set<String> lower(final Collection<String> names) {
		final var result = new LinkedHashSet<String>();
		for (final String name : names) {
			result.add(name.toLowerCase(Locale.ROOT));
		}
		return result;
	}
}
