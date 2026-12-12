/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import java.sql.Connection;
import java.sql.SQLException;

import com.sqlapp.data.schemas.migration.MigrationModel;
import com.sqlapp.data.schemas.migration.MigrationModelSource;
import com.sqlapp.data.schemas.migration.MigrationModelUnitTest;

/**
 * Dialect-owned SQL for building SELECT-defined models inside one database
 * engine.
 */
public interface MigrationModelExecutor {

	/** Whether the caller must wrap a complete run in one transaction. */
	default boolean supportsTransactions() {
		return true;
	}

	/** Validates the selected build before any model is changed. */
	default void validateModels(Connection connection, java.util.List<MigrationModel> models) throws SQLException {
	}

	/**
	 * Starts a run after {@link #validateModels} and before the first model is
	 * built. For a transactional executor the caller has already turned auto-commit
	 * off, so the executor may take transaction-scoped locks and settings and check
	 * the outputs again under them; validateModels itself must stay read-only. The
	 * default accepts only the default settings, so a setting the engine cannot
	 * honour fails before any change.
	 *
	 * @param models   the selected models, in build order
	 * @param settings execution settings of the run
	 */
	default void beginRun(Connection connection, java.util.List<MigrationModel> models,
			MigrationModelExecutionSettings settings) throws SQLException {
		if (!settings.isDefault()) {
			throw new IllegalArgumentException(
					"This model engine does not support the replacement mode or lock timeout settings: " + settings);
		}
	}

	/**
	 * Transaction details known before commit, or null when the engine records
	 * none. Called by a transactional caller right after {@link #beginRun}, before
	 * the first model is built, so the details are also available when a later
	 * model fails or the commit acknowledgement is lost.
	 */
	default MigrationModelTransactionEvidence transactionEvidence(Connection connection) throws SQLException {
		return null;
	}

	/**
	 * Looks up, on a connection other than the one of the run, the outcome of the
	 * transaction that the evidence names.
	 *
	 * @return {@code committed}, {@code aborted} or {@code in progress}, or null
	 *         when the server no longer keeps the status
	 * @throws UnsupportedOperationException when the engine offers no lookup or
	 *                                       the evidence names no transaction
	 */
	default String transactionStatus(Connection connection, MigrationModelTransactionEvidence evidence)
			throws SQLException {
		throw new UnsupportedOperationException("This model engine cannot look up a transaction outcome.");
	}

	/**
	 * Called once per evaluated statement before JDBC prepare, for builds and model
	 * unit tests.
	 */
	default void prepareParameters(com.sqlapp.jdbc.sql.SqlParameterCollection parameters) {
	}

	/** Quoted identifier for a model, source or column name. */
	String identifier(String name);

	/** Relation expression under which the model is created and referenced. */
	String relation(MigrationModel model);

	/** Relation expression that reads a source table or file. */
	String sourceRelation(MigrationModelSource source);

	/** Inline relation expression for a unit-test fixture. */
	String fixtureRelation(MigrationModelUnitTest.Fixture fixture);

	/**
	 * Creates or replaces the model relation from its resolved SELECT. The caller
	 * owns the transaction when {@link #supportsTransactions()} is true; otherwise
	 * it must use auto-commit and publications remain after later failures.
	 *
	 * @param selectSql model SQL whose references are already resolved; it may
	 *                  still contain sqlapp comment-template parameters
	 */
	void materialize(Connection connection, MigrationModel model, String selectSql) throws SQLException;

	/**
	 * State of the table of an incremental model.
	 *
	 * @param exists      a relation with the model name exists
	 * @param fingerprint lineage fingerprint recorded with the table, or null when
	 *                    the relation is not a table built by an incremental model
	 *                    of this format
	 */
	record IncrementalState(boolean exists, String fingerprint) {
	}

	/**
	 * Describes a failed statement without the parts of the driver message that can
	 * quote row values, such as a string that cannot be cast or a duplicated key.
	 * The default keeps only the exception type, SQLSTATE and error code; an engine
	 * may keep messages that only describe the SQL, such as syntax errors.
	 */
	default String describeFailure(final java.sql.SQLException failure) {
		return MigrationModelFailures.category(failure, null);
	}

	/** Reads the state of the table of an incremental model. */
	default IncrementalState incrementalState(final Connection connection, final MigrationModel model)
			throws SQLException {
		throw new UnsupportedOperationException("Incremental models are not supported by this engine.");
	}

	/**
	 * Builds or adds to the table of an incremental model and records the lineage
	 * fingerprint with it. Transaction ownership follows {@link #materialize}:
	 * nontransactional executors publish rows and lineage together per model.
	 *
	 * @param selectSql   resolved model SQL
	 * @param incremental true to merge the rows into the existing table by primary
	 *                    key, false to replace the table with all rows
	 * @param fingerprint lineage fingerprint to record
	 */
	default void materializeIncremental(final Connection connection, final MigrationModel model, final String selectSql,
			final boolean incremental, final String fingerprint) throws SQLException {
		throw new UnsupportedOperationException("Incremental models are not supported by this engine.");
	}
}
