/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.migration;

import java.sql.SQLException;
import java.util.List;
import java.util.Objects;

import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.sql.JdbcTreeDataSession;

/**
 * A hierarchical transformation step of a model run: a
 * {@link JdbcTreeDataSession} that reads declared models and sources and writes
 * declared, existing tables, inside the run transaction (sqlapp Transform
 * delivery 2). Java only.
 *
 * @param name        unique among the models, sources and steps of the plan
 * @param version     changed by the caller whenever the Java logic changes; it
 *                    stands in for the code in fingerprints
 * @param reads       models and sources read, by name; the work resolves them
 *                    with {@link Context#relation(String)}
 * @param writes      existing tables written by the work
 * @param replacement what happens to the rows already in the written tables;
 *                    required
 * @param tables      tables of the session tree, in the session's order
 * @param work        session configuration and row processing; it runs on the
 *                    run transaction and must not commit
 */
public record MigrationTreeStep(String name, String version, List<String> reads, List<TableName> writes,
		Replacement replacement, List<Table> tables, Work work) {

	/** What happens to existing rows of the written tables. */
	public enum Replacement {
		/**
		 * Delete every row of every written table in the run transaction before the
		 * work, children first. Rows do not accumulate across runs; generated values
		 * (identity, sequence, UUID, time) are not the same on a rerun.
		 */
		REPLACE,
		/**
		 * Keep existing rows; the session's table operation modes decide what happens.
		 */
		APPEND
	}

	/** A written table; a null schema means the run's current schema. */
	public record TableName(String schemaName, String tableName) {
		public TableName {
			MigrationModel.requireName("Table name", tableName);
			schemaName = schemaName == null || schemaName.isBlank() ? null : schemaName;
		}

		public static TableName of(String schemaName, String tableName) {
			return new TableName(schemaName, tableName);
		}

		@Override
		public String toString() {
			return schemaName == null ? tableName : schemaName + "." + tableName;
		}
	}

	/** What the work can see of the run. */
	public interface Context {
		/** Engine relation of a declared read, as {@code /*$ref*&#47;} resolves it. */
		String relation(String name);

		/** The run connection; the work must not commit, roll back or close it. */
		java.sql.Connection connection();
	}

	@FunctionalInterface
	public interface Work {
		void run(JdbcTreeDataSession session, Context context) throws SQLException;
	}

	public MigrationTreeStep {
		MigrationModel.requireName("Step name", name);
		if (version == null || version.isBlank()) {
			throw new IllegalArgumentException(
					"Step " + name + " needs a version; change it whenever the step's Java logic changes");
		}
		reads = List.copyOf(Objects.requireNonNull(reads, "reads"));
		writes = List.copyOf(Objects.requireNonNull(writes, "writes"));
		if (writes.isEmpty()) {
			throw new IllegalArgumentException("Step " + name + " must declare the tables it writes");
		}
		if (replacement == null) {
			throw new IllegalArgumentException(
					"Step " + name + " needs an explicit replacement: REPLACE deletes every row of " + writes
							+ " before the step, APPEND keeps them");
		}
		tables = List.copyOf(Objects.requireNonNull(tables, "tables"));
		if (tables.isEmpty()) {
			throw new IllegalArgumentException("Step " + name + " needs the tables of its session");
		}
		Objects.requireNonNull(work, "work");
	}

	/**
	 * Definition text for fingerprints; the Java work is represented by version.
	 */
	public String definition() {
		return "step=" + name + "\nversion=" + version + "\nreads=" + reads + "\nwrites=" + writes + "\nreplacement="
				+ replacement;
	}
}
