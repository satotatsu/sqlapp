/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.sqlapp.data.db.dialect.hirdb;

import java.math.BigInteger;
import java.sql.*;
import java.util.*;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.*;

/**
 * Forward-only, bounded sequence advancement through a disposable temporary
 * table.
 */
public final class HiRDBSequenceSynchronization {
	private HiRDBSequenceSynchronization() {
	}

	/**
	 * Observed progress. Sequence values are not rolled back with the probe rows.
	 * 
	 * @param consumed      number of sequence values consumed
	 * @param firstConsumed first observed issued value
	 * @param lastConsumed  last observed issued value
	 * @param nextValue     next value after the last observation, under exclusive
	 *                      operational ownership
	 * @param requiredNext  requested lower/upper bound in increment direction
	 */
	public record Result(int consumed, BigInteger firstConsumed, BigInteger lastConsumed, BigInteger nextValue,
			BigInteger requiredNext) {
	}

	/** A bounded attempt stopped after consuming values; never retry blindly. */
	public static final class LimitExceededException extends SQLException {
		private static final long serialVersionUID = 1L;
		private final Result progress;

		private LimitExceededException(Result progress) {
			super("Sequence synchronization budget exhausted after " + progress.consumed()
					+ " consumed values; observed next=" + progress.nextValue());
			this.progress = progress;
		}

		/**
		 * Returns the observed progress before the budget stopped execution.
		 * 
		 * @return the values consumed before stopping
		 */
		public Result progress() {
			return progress;
		}
	}

	/**
	 * Advances without DROP/CREATE/ALTER of the sequence. Caller must quiesce all
	 * consumers, including outstanding cached allocations. Uses and restores an
	 * idle auto-commit connection; requires configured temporary storage.
	 * 
	 * @param dialect       owning V10 dialect
	 * @param connection    idle auto-commit connection exclusively owned for this
	 *                      call
	 * @param sequence      qualified sequence identity; actual definition is read
	 *                      once
	 * @param requiredNext  required next value bound (inclusive, in increment
	 *                      direction)
	 * @param maximumValues explicit positive bound on consumed values
	 * @return observed next value, possibly beyond the bound because values cannot
	 *         be unissued
	 * @throws SQLException on execution, exhaustion, budget or cleanup failure;
	 *                      consumption cannot be undone
	 */
	public static Result synchronize(HiRDB dialect, Connection connection, Sequence sequence, BigInteger requiredNext,
			int maximumValues) throws SQLException {
		Objects.requireNonNull(requiredNext);
		Objects.requireNonNull(sequence);
		if (maximumValues < 1)
			throw new IllegalArgumentException("A positive sequence-consumption budget is required");
		if (!connection.getAutoCommit())
			throw new IllegalArgumentException(
					"Sequence synchronization owns an idle auto-commit connection; commit/rollback caller work first");
		if (sequence.getSchemaName() == null || sequence.getSchemaName().isBlank() || sequence.getName() == null
				|| sequence.getName().isBlank())
			throw new IllegalArgumentException("Sequence synchronization requires a canonical qualified identity");
		var reader = dialect.getCatalogReader().getSchemaReader().getSequenceReader();
		reader.setSchemaName(sequence.getSchemaName());
		reader.setObjectName(sequence.getName());
		var definitions = reader.getAll(connection);
		if (definitions.size() != 1)
			throw new SQLException(
					"Sequence not uniquely resolved: " + sequence.getSchemaName() + "." + sequence.getName());
		var actual = definitions.getFirst();
		if (actual.isCycle())
			throw new UnsupportedOperationException("Forward-only synchronization rejects cycling sequences");
		BigInteger step = actual.getIncrementBy() == null ? BigInteger.ONE : actual.getIncrementBy();
		if (step.signum() == 0)
			throw new SQLException("Invalid actual sequence increment");
		int precision = actual.getPrecision() == null ? 15 : actual.getPrecision();
		BigInteger typeMax = actual.getDataType() == DataType.INT ? BigInteger.valueOf(Integer.MAX_VALUE)
				: actual.getDataType() == DataType.SMALLINT ? BigInteger.valueOf(Short.MAX_VALUE)
						: BigInteger.TEN.pow(precision).subtract(BigInteger.ONE);
		BigInteger typeMin = actual.getDataType() == DataType.INT ? BigInteger.valueOf(Integer.MIN_VALUE)
				: actual.getDataType() == DataType.SMALLINT ? BigInteger.valueOf(Short.MIN_VALUE) : typeMax.negate();
		BigInteger min = actual.getMinValue() == null ? typeMin : actual.getMinValue(),
				max = actual.getMaxValue() == null ? typeMax : actual.getMaxValue();
		if (requiredNext.compareTo(min) < 0 || requiredNext.compareTo(max) > 0)
			throw new IllegalArgumentException("Required sequence next value is outside actual bounds");
		var probe = new Table("SQLAPP_HIRDB_SS" + UUID.randomUUID().toString().replace("-", "").substring(0, 14))
				.setSchemaName(sequence.getSchemaName()).setTableType(Table.TableType.Temporary);
		probe.getColumns().add(new Column("V").setDataType(DataType.DECIMAL).setLength(38).setScale(0));
		var registry = dialect.createSqlFactoryRegistry();
		String table = dialect.createSqlBuilder().name(probe, true).toString(),
				qualified = dialect.createSqlBuilder().name(sequence, true).toString();
		boolean created = false, transaction = false;
		Throwable failure = null;
		try {
			try (var st = connection.createStatement()) {
				st.execute(registry.createSql(probe, SqlType.CREATE).getFirst().getSqlText());
				created = true;
			}
			connection.setAutoCommit(false);
			transaction = true;
			BigInteger first = null, last = null;
			try (var insert = connection
					.prepareStatement("INSERT INTO " + table + " VALUES(NEXT VALUE FOR " + qualified + ")");
					var st = connection.createStatement()) {
				for (int count = 1; count <= maximumValues; count++) {
					st.executeUpdate("DELETE FROM " + table);
					if (insert.executeUpdate() != 1)
						throw new SQLException("Sequence probe did not insert exactly one row");
					try (var rs = st.executeQuery("SELECT V FROM " + table)) {
						if (!rs.next() || rs.getBigDecimal(1) == null)
							throw new SQLException("Missing sequence probe value");
						BigInteger value = rs.getBigDecimal(1).toBigIntegerExact();
						if (rs.next())
							throw new SQLException("Multiple sequence probe rows");
						if (last != null && !value.equals(last.add(step)))
							throw new SQLException(
									"Nonconsecutive sequence values; quiesce other consumers and cached allocations");
						last = value;
						if (first == null)
							first = value;
					}
					BigInteger next = last.add(step);
					if (next.compareTo(min) < 0 || next.compareTo(max) > 0)
						throw new SQLException(
								"Sequence exhausted after consuming " + last + "; no valid next value remains");
					var result = new Result(count, first, last, next, requiredNext);
					if (step.signum() > 0 ? next.compareTo(requiredNext) >= 0 : next.compareTo(requiredNext) <= 0)
						return result;
					if (count == maximumValues)
						throw new LimitExceededException(result);
				}
			}
			throw new AssertionError("Unreachable positive sequence budget");
		} catch (SQLException | RuntimeException | Error e) {
			failure = e;
			throw e;
		} finally {
			SQLException cleanup = null;
			boolean rolledBack = !transaction;
			if (transaction)
				try {
					connection.rollback();
					rolledBack = true;
				} catch (SQLException e) {
					cleanup = e;
				}
			if (created && rolledBack)
				try (var st = connection.createStatement()) {
					st.execute(registry.createSql(probe, SqlType.DROP).getFirst().getSqlText());
				} catch (SQLException e) {
					if (cleanup == null)
						cleanup = e;
					else
						cleanup.addSuppressed(e);
				}
			if (transaction && rolledBack)
				try {
					connection.setAutoCommit(true);
				} catch (SQLException e) {
					if (cleanup == null)
						cleanup = e;
					else
						cleanup.addSuppressed(e);
				}
			if (cleanup != null) {
				if (failure != null)
					failure.addSuppressed(cleanup);
				else
					throw cleanup;
			}
		}
	}
}
