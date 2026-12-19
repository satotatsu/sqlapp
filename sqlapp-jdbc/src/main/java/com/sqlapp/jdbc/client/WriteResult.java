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
import java.util.OptionalLong;

import com.sqlapp.data.db.sql.NativeUpsertStrategy;

/**
 * Observable result of an object write: per-input affected counts and generated
 * values, the executed strategy and the transaction outcome.
 * <p>
 * An affected count of zero is a completed outcome, not "not found": drivers
 * that report changed rather than matched rows return zero for an unchanged
 * UPDATE. A JDBC {@code SUCCESS_NO_INFO} count stays unknown. For a caller- or
 * Spring-managed transaction the outcome is {@link TransactionOutcome#PENDING}:
 * executed does not mean committed.
 * </p>
 *
 * @param <T> the entity type
 */
public final class WriteResult<T> {

	private final WriteOperation operation;
	private final String table;
	private final String dialect;
	private final WriteStrategy strategy;
	private final NativeUpsertStrategy upsertStrategy;
	private final List<String> matchKey;
	private final List<Entry<T>> entries;
	private final int statementExecutions;
	private final List<String> diagnostics;
	private final TransactionOutcome transactionOutcome;
	private final Map<T, Entry<T>> byInput;

	WriteResult(final WriteOperation operation, final String table, final String dialect, final WriteStrategy strategy,
			final NativeUpsertStrategy upsertStrategy, final List<String> matchKey, final List<Entry<T>> entries,
			final int statementExecutions, final List<String> diagnostics,
			final TransactionOutcome transactionOutcome) {
		this.operation = operation;
		this.table = table;
		this.dialect = dialect;
		this.strategy = strategy;
		this.upsertStrategy = upsertStrategy;
		this.matchKey = List.copyOf(matchKey);
		this.entries = List.copyOf(entries);
		this.statementExecutions = statementExecutions;
		this.diagnostics = List.copyOf(diagnostics);
		this.transactionOutcome = transactionOutcome;
		final Map<T, Entry<T>> map = new IdentityHashMap<>();
		for (final Entry<T> entry : entries) {
			map.put(entry.input(), entry);
		}
		this.byInput = Collections.unmodifiableMap(map);
	}

	WriteResult<T> withOutcome(final TransactionOutcome outcome) {
		return new WriteResult<>(operation, table, dialect, strategy, upsertStrategy, matchKey, entries,
				statementExecutions, diagnostics, outcome);
	}

	public WriteOperation getOperation() {
		return operation;
	}

	/** Resolved table identity, such as {@code hr.employee}. */
	public String getTable() {
		return table;
	}

	/** Dialect used for SQL generation, such as {@code H2_220}. */
	public String getDialect() {
		return dialect;
	}

	/** Executed strategy; null when nothing was executed. */
	public WriteStrategy getStrategy() {
		return strategy;
	}

	/** Native UPSERT syntax for merge operations; null otherwise. */
	public NativeUpsertStrategy getUpsertStrategy() {
		return upsertStrategy;
	}

	/** Match-key columns for merge, key columns for update and delete. */
	public List<String> getMatchKey() {
		return matchKey;
	}

	/**
	 * One entry per input, in input order. Inputs not executed before a failure
	 * have no entry.
	 */
	public List<Entry<T>> getEntries() {
		return entries;
	}

	/**
	 * The entry of this exact input instance, or null. For an instance passed more
	 * than once it is the last one; {@link #getEntries()} has all of them.
	 */
	public Entry<T> entryOf(final T input) {
		return byInput.get(input);
	}

	/**
	 * Generated column values of this input instance, keyed by column name; empty
	 * when none were generated or returned. Use this for records, which the client
	 * never modifies.
	 */
	public Map<String, Object> generatedValuesOf(final T input) {
		final Entry<T> entry = byInput.get(input);
		return entry == null ? Map.of() : entry.generatedValues();
	}

	/** Number of JDBC statement executions (executeUpdate or executeBatch). */
	public int getStatementExecutions() {
		return statementExecutions;
	}

	/** Sum of the known affected counts. */
	public long getKnownAffectedCount() {
		return entries.stream().filter(Entry::isCountKnown).mapToLong(e -> e.affectedCount().getAsLong()).sum();
	}

	/** Number of entries whose affected count the driver did not report. */
	public int getUnknownCountEntries() {
		return (int) entries.stream().filter(e -> !e.isCountKnown()).count();
	}

	/**
	 * Strategy reasons, count interpretation and reduced-batching notes.
	 */
	public List<String> getDiagnostics() {
		return diagnostics;
	}

	public TransactionOutcome getTransactionOutcome() {
		return transactionOutcome;
	}

	@Override
	public String toString() {
		return "WriteResult[operation=" + operation + ", table=" + table + ", strategy=" + strategy + ", entries="
				+ entries.size() + ", knownAffectedCount=" + getKnownAffectedCount() + ", unknownCountEntries="
				+ getUnknownCountEntries() + ", transactionOutcome=" + transactionOutcome + "]";
	}

	/**
	 * Result of one input.
	 *
	 * @param ordinal         zero-based position in the input
	 * @param input           the input instance
	 * @param affectedCount   the JDBC count, empty when unknown
	 * @param generatedValues generated values keyed by column name
	 */
	public record Entry<T>(int ordinal, T input, OptionalLong affectedCount, Map<String, Object> generatedValues) {

		public Entry {
			generatedValues = Collections.unmodifiableMap(new java.util.LinkedHashMap<>(generatedValues));
		}

		public boolean isCountKnown() {
			return affectedCount.isPresent();
		}
	}
}
