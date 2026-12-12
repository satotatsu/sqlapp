/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * An immutable list of declared column renames, used with
 * {@link ColumnRenameDetection#EXPLICIT}. Only a declared pair becomes a
 * rename; every other column with a new name is a DROP and an ADD, as with
 * {@link ColumnRenameDetection#NONE}.
 * <p>
 * Creating the list rejects two declarations for the same {@code from} or the
 * same {@code to} of a table, and chains or swaps such as {@code a -> b} with
 * {@code b -> c} or {@code b -> a}.
 * {@link #check(DbCommonObject, DbCommonObject)} then compares every
 * declaration with the schemas: a declaration that contradicts them is an
 * error, one that is already applied or that matches nothing is a warning.
 */
public final class ColumnRenameDeclarations implements Iterable<ColumnRenameDeclaration> {

	/** No declarations. */
	public static final ColumnRenameDeclarations EMPTY = new ColumnRenameDeclarations(List.of());

	/** Warning code: the rename is already in the schema before the change. */
	public static final String RENAME_ALREADY_APPLIED = "RENAME_ALREADY_APPLIED";
	/**
	 * Warning code: neither the table nor the columns of the declaration were
	 * found.
	 */
	public static final String RENAME_UNUSED = "RENAME_UNUSED";

	private final List<ColumnRenameDeclaration> declarations;

	private ColumnRenameDeclarations(final List<ColumnRenameDeclaration> declarations) {
		this.declarations = declarations;
	}

	/**
	 * @param declarations declarations in file order
	 * @return the declarations
	 * @throws ColumnRenameDeclarationException for a duplicate, a chain or a swap
	 */
	public static ColumnRenameDeclarations of(final List<ColumnRenameDeclaration> declarations) {
		Objects.requireNonNull(declarations, "declarations");
		final List<ColumnRenameDeclaration> copy = List.copyOf(declarations);
		final List<String> errors = new ArrayList<>();
		final Map<List<String>, ColumnRenameDeclaration> byFrom = new HashMap<>();
		final Map<List<String>, ColumnRenameDeclaration> byTo = new HashMap<>();
		for (final ColumnRenameDeclaration declaration : copy) {
			final ColumnRenameDeclaration sameFrom = byFrom.putIfAbsent(key(declaration, declaration.from()),
					declaration);
			if (sameFrom != null) {
				errors.add("Two renames of the same column: " + sameFrom + " and " + declaration);
			}
			final ColumnRenameDeclaration sameTo = byTo.putIfAbsent(key(declaration, declaration.to()), declaration);
			if (sameTo != null) {
				errors.add("Two renames to the same column: " + sameTo + " and " + declaration);
			}
		}
		final Set<ColumnRenameDeclaration> reported = new HashSet<>();
		for (final ColumnRenameDeclaration declaration : copy) {
			final ColumnRenameDeclaration next = byFrom.get(key(declaration, declaration.to()));
			if (next == null || reported.contains(declaration)) {
				continue;
			}
			if (next.to().equals(declaration.from())) {
				errors.add("Swapping column names is not supported; rename through a temporary name in a separate "
						+ "change: " + declaration + " and " + next);
				reported.add(next);
			} else {
				errors.add("Chained renames are not supported; declare the final name only: " + declaration + " and "
						+ next);
			}
		}
		if (!errors.isEmpty()) {
			throw new ColumnRenameDeclarationException(
					"Invalid column rename declarations: " + String.join("; ", errors));
		}
		return copy.isEmpty() ? EMPTY : new ColumnRenameDeclarations(copy);
	}

	private static List<String> key(final ColumnRenameDeclaration declaration, final String column) {
		return java.util.Arrays.asList(declaration.catalogName(), declaration.schemaName(), declaration.tableName(),
				column);
	}

	/**
	 * @return the declarations in file order
	 */
	public List<ColumnRenameDeclaration> declarations() {
		return declarations;
	}

	/**
	 * @return true when nothing is declared
	 */
	public boolean isEmpty() {
		return declarations.isEmpty();
	}

	@Override
	public Iterator<ColumnRenameDeclaration> iterator() {
		return declarations.iterator();
	}

	/**
	 * @return every declaration in the other direction, for the reverse diff of
	 *         version-down SQL
	 */
	public ColumnRenameDeclarations reversed() {
		return isEmpty() ? this
				: new ColumnRenameDeclarations(declarations.stream().map(ColumnRenameDeclaration::reversed).toList());
	}

	/**
	 * @param table a table
	 * @return the declarations for exactly this table
	 */
	public List<ColumnRenameDeclaration> forTable(final Table table) {
		if (table == null || isEmpty()) {
			return List.of();
		}
		return declarations.stream().filter(declaration -> declaration.isFor(table)).toList();
	}

	/**
	 * @param table a table
	 * @param from  column name before the change
	 * @return the declaration renaming that column of the table, or {@code null}
	 */
	public ColumnRenameDeclaration find(final Table table, final String from) {
		for (final ColumnRenameDeclaration declaration : forTable(table)) {
			if (declaration.from().equals(from)) {
				return declaration;
			}
		}
		return null;
	}

	/** How one declaration relates to the table before and after the change. */
	public enum Status {
		/** {@code from} only before, {@code to} only after: the rename is applied. */
		APPLIES,
		/** {@code from} is gone and {@code to} is on both sides: already renamed. */
		ALREADY_APPLIED,
		/** The table, or both columns, are missing. */
		UNUSED,
		/** {@code from} is still present after the change. */
		FROM_REMAINS,
		/** {@code to} already exists before the change. */
		TO_EXISTS,
		/** {@code from} is dropped but {@code to} is not in the changed table. */
		TO_MISSING
	}

	/**
	 * @param declaration a declaration
	 * @param before      the table before the change, or {@code null}
	 * @param after       the table after the change, or {@code null}
	 * @return how the declaration relates to the two tables
	 */
	public static Status status(final ColumnRenameDeclaration declaration, final Table before, final Table after) {
		if (before == null || after == null) {
			return Status.UNUSED;
		}
		final boolean fromBefore = hasColumn(before, declaration.from());
		final boolean fromAfter = hasColumn(after, declaration.from());
		final boolean toBefore = hasColumn(before, declaration.to());
		final boolean toAfter = hasColumn(after, declaration.to());
		if (!fromBefore && toBefore && toAfter) {
			return fromAfter ? Status.FROM_REMAINS : Status.ALREADY_APPLIED;
		}
		if (fromAfter && (fromBefore || toAfter)) {
			return Status.FROM_REMAINS;
		}
		if (toBefore && (fromBefore || toAfter)) {
			return Status.TO_EXISTS;
		}
		if (fromBefore && toAfter) {
			return Status.APPLIES;
		}
		if (fromBefore) {
			return Status.TO_MISSING;
		}
		return Status.UNUSED;
	}

	/**
	 * @param status a status
	 * @return true for a status that is an error
	 */
	public static boolean isError(final Status status) {
		return status == Status.FROM_REMAINS || status == Status.TO_EXISTS || status == Status.TO_MISSING;
	}

	/**
	 * @param declaration a declaration
	 * @param status      its error status
	 * @return the error message
	 */
	public static String errorMessage(final ColumnRenameDeclaration declaration, final Status status) {
		return switch (status) {
		case FROM_REMAINS ->
			"The renamed column " + declaration.from() + " still exists after the change: " + declaration;
		case TO_EXISTS ->
			"The new column name " + declaration.to() + " already exists before the change: " + declaration;
		case TO_MISSING -> "The column " + declaration.from() + " is removed, but " + declaration.to()
				+ " is not in the changed table, so the rename would become a DROP: " + declaration;
		default -> throw new IllegalArgumentException("Not an error: " + status);
		};
	}

	private static boolean hasColumn(final Table table, final String name) {
		for (final Column column : table.getColumns()) {
			if (name.equals(column.getName())) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Compares every declaration with the schemas.
	 *
	 * @param before schema before the change: a Catalog, a Schema or a Table, or a
	 *               collection of them
	 * @param after  schema after the change, of the same kind
	 * @return the applied declarations and the warnings
	 * @throws ColumnRenameDeclarationException when a declaration contradicts the
	 *                                          schemas
	 */
	public Check check(final DbCommonObject<?> before, final DbCommonObject<?> after) {
		return checkTables(before, after);
	}

	/**
	 * Compares every declaration with several schema objects at once, such as the
	 * objects read from a database and the Schema XML objects they are synchronized
	 * with.
	 *
	 * @param before objects before the change: Catalogs, Schemas or Tables
	 * @param after  objects after the change
	 * @return the applied declarations and the warnings
	 * @throws ColumnRenameDeclarationException when a declaration contradicts the
	 *                                          schemas
	 */
	public Check checkAll(final Iterable<? extends DbCommonObject<?>> before,
			final Iterable<? extends DbCommonObject<?>> after) {
		return checkTables(before, after);
	}

	private Check checkTables(final Object before, final Object after) {
		if (isEmpty()) {
			return Check.EMPTY;
		}
		final List<Table> beforeTables = tables(before);
		final List<Table> afterTables = tables(after);
		final List<ColumnRenameDeclaration> applied = new ArrayList<>();
		final List<Warning> warnings = new ArrayList<>();
		final List<String> errors = new ArrayList<>();
		for (final ColumnRenameDeclaration declaration : declarations) {
			final Table beforeTable = find(beforeTables, declaration);
			final Table afterTable = find(afterTables, declaration);
			final Status status = status(declaration, beforeTable, afterTable);
			switch (status) {
			case APPLIES -> applied.add(declaration);
			case ALREADY_APPLIED ->
				warnings.add(new Warning(RENAME_ALREADY_APPLIED, declaration, "The column is already named "
						+ declaration.to() + " before the change; remove the declaration: " + declaration));
			case UNUSED -> warnings.add(new Warning(RENAME_UNUSED, declaration,
					(beforeTable == null || afterTable == null ? "The table was not found on both sides"
							: "Neither column was found") + "; check the catalog, schema, table and column names: "
							+ declaration));
			default -> errors.add(errorMessage(declaration, status));
			}
		}
		if (!errors.isEmpty()) {
			throw new ColumnRenameDeclarationException(
					"Column rename declarations contradict the schemas: " + String.join("; ", errors));
		}
		return new Check(applied, warnings);
	}

	private static Table find(final List<Table> tables, final ColumnRenameDeclaration declaration) {
		for (final Table table : tables) {
			if (declaration.isFor(table)) {
				return table;
			}
		}
		return null;
	}

	private static List<Table> tables(final Object object) {
		final List<Table> result = new ArrayList<>();
		collect(object, result);
		return Collections.unmodifiableList(result);
	}

	private static void collect(final Object object, final List<Table> result) {
		if (object instanceof Table table) {
			result.add(table);
		} else if (object instanceof Schema schema) {
			collect(schema.getTables(), result);
		} else if (object instanceof Catalog catalog) {
			collect(catalog.getSchemas(), result);
		} else if (object instanceof Iterable<?> iterable) {
			for (final Object element : iterable) {
				collect(element, result);
			}
		}
	}

	@Override
	public boolean equals(final Object obj) {
		return obj instanceof ColumnRenameDeclarations other && declarations.equals(other.declarations);
	}

	@Override
	public int hashCode() {
		return declarations.hashCode();
	}

	@Override
	public String toString() {
		return declarations.toString();
	}

	/**
	 * A declaration that was not applied but is not an error.
	 *
	 * @param code        {@link #RENAME_ALREADY_APPLIED} or {@link #RENAME_UNUSED}
	 * @param declaration the declaration
	 * @param message     what to check
	 */
	public record Warning(String code, ColumnRenameDeclaration declaration, String message) {
	}

	/**
	 * Result of
	 * {@link ColumnRenameDeclarations#check(DbCommonObject, DbCommonObject)}.
	 *
	 * @param applied  declarations that become renames
	 * @param warnings declarations that do not apply
	 */
	public record Check(List<ColumnRenameDeclaration> applied, List<Warning> warnings) {
		public static final Check EMPTY = new Check(List.of(), List.of());

		public Check {
			applied = List.copyOf(applied);
			warnings = List.copyOf(warnings);
		}
	}
}
