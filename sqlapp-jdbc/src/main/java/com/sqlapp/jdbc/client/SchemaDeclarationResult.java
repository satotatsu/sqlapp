/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.client;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.sqlapp.data.schemas.DbCommonObject;

/**
 * The result of compiling a {@link SchemaDeclaration}. Nothing has been written
 * or executed: compare the candidate with the baseline using the existing
 * schema diff, review the SQL and apply it as a versioned migration.
 *
 * @param candidate    the desired schema, of the same kind as the baseline (a
 *                     Catalog without one); the baseline itself is unchanged
 * @param managedScope the scope to keep for the next run
 * @param tables       the table that each declared type resolved to, in
 *                     declaration order
 * @param notes        what was kept, replaced or ignored and why
 */
public record SchemaDeclarationResult(DbCommonObject<?> candidate, ManagedScope managedScope,
		List<DeclaredTable> tables, List<Note> notes) {

	public SchemaDeclarationResult {
		tables = List.copyOf(tables);
		notes = List.copyOf(notes);
	}

	/**
	 * The resolved identity of a declared type.
	 *
	 * @param columns column names by property name, in property order
	 */
	public record DeclaredTable(Class<?> type, String catalog, String schema, String name,
			Map<String, String> columns) {
		public DeclaredTable {
			columns = Collections.unmodifiableMap(new LinkedHashMap<>(columns));
		}
	}

	/** Reason of a {@link Note}. */
	public enum Code {
		/** Java does not state something that differs from the existing column. */
		KEPT_FROM_BASELINE,
		/** A managed object is no longer declared; it is kept and stays managed. */
		NO_LONGER_DECLARED,
		/** A managed object is not in the baseline any more and left the scope. */
		NO_LONGER_EXISTS,
		/** The object of a drop is not in the baseline. */
		DROP_ALREADY_APPLIED,
		/** An object is dropped, by request or in the complete scope. */
		DROPPED,
		/** A declared table has no primary key. */
		NO_PRIMARY_KEY,
		/** An existing object was replaced by the supplemental Schema. */
		REPLACED_BY_SUPPLEMENT,
		/** A column rename declaration was not needed. */
		RENAME_NOT_APPLIED
	}

	/** One remark about the named object. */
	public record Note(Code code, String object, String message) {
		@Override
		public String toString() {
			return code + " " + object + ": " + message;
		}
	}
}
