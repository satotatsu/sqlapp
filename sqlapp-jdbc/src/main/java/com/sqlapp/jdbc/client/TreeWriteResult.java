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
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import com.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult;

/**
 * Result of a tree insert or entity session: generated values per entity
 * instance, the underlying tree execution evidence and the transaction outcome.
 * <p>
 * Generated keys and propagated foreign keys are written back to mutable
 * entities; records are never modified, so read their values with
 * {@link #generatedValuesOf(Object)}. A caller- or Spring-managed transaction is
 * {@link TransactionOutcome#PENDING}: executed does not mean committed.
 * </p>
 */
public final class TreeWriteResult {

	private final String root;
	private final Map<Object, Map<String, Object>> generated;
	private final int entityCount;
	private final int rootCount;
	private final int updateCount;
	private final int deleteCount;
	private final JdbcTreeDataExecutionResult execution;
	private final TransactionOutcome transactionOutcome;
	private final List<String> diagnostics;

	TreeWriteResult(final String root, final Map<Object, Map<String, Object>> generated, final int entityCount,
			final int rootCount, final int updateCount, final int deleteCount,
			final JdbcTreeDataExecutionResult execution,
			final TransactionOutcome transactionOutcome, final List<String> diagnostics) {
		this.root = root;
		final Map<Object, Map<String, Object>> copy = new IdentityHashMap<>();
		generated.forEach((entity, values) -> copy.put(entity, Collections.unmodifiableMap(values)));
		this.generated = Collections.unmodifiableMap(copy);
		this.entityCount = entityCount;
		this.rootCount = rootCount;
		this.updateCount = updateCount;
		this.deleteCount = deleteCount;
		this.execution = execution;
		this.transactionOutcome = transactionOutcome;
		this.diagnostics = List.copyOf(diagnostics);
	}

	/** Root table identity of the tree. */
	public String getRoot() {
		return root;
	}

	/**
	 * Generated identity values and parent-propagated foreign keys of this entity
	 * instance, keyed by column name; empty when none were assigned.
	 */
	public Map<String, Object> generatedValuesOf(final Object entity) {
		return generated.getOrDefault(entity, Map.of());
	}

	/** Entities registered for insertion, all tables. */
	public int getEntityCount() {
		return entityCount;
	}

	/** Root entities registered for insertion. */
	public int getRootCount() {
		return rootCount;
	}

	/**
	 * Selected entities marked for update, all tables. Executed counts are in
	 * {@link #getExecution()}.
	 */
	public int getUpdateCount() {
		return updateCount;
	}

	/** Selected entities marked for delete, all tables. */
	public int getDeleteCount() {
		return deleteCount;
	}

	/**
	 * Per-table and per-operation counts, root batches and commits reported by
	 * the tree executor; null when execution did not start.
	 */
	public JdbcTreeDataExecutionResult getExecution() {
		return execution;
	}

	public TransactionOutcome getTransactionOutcome() {
		return transactionOutcome;
	}

	/** Batching limits, the selected traversal profile and strategy notes. */
	public List<String> getDiagnostics() {
		return diagnostics;
	}

	@Override
	public String toString() {
		return "TreeWriteResult[root=" + root + ", entities=" + entityCount + ", roots=" + rootCount
				+ ", updates=" + updateCount + ", deletes=" + deleteCount + ", transactionOutcome=" + transactionOutcome + "]";
	}
}
