/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.diagnostics.DiagnosticConfigurationException;
import com.sqlapp.data.diagnostics.LiveDataCheck;
import com.sqlapp.data.diagnostics.VerificationStatus;
import com.sqlapp.data.schemas.CharacterSemantics;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.diagnostics.ColumnTypes.Family;

/**
 * Plans and runs the live-data checks of DDL003 to DDL006. Every query counts
 * rows; no row value is read or stored. The queries use the names before the
 * change, because the connected database is in that state.
 */
final class LiveDataChecks {

	/** Kinds of query. */
	enum Op {
		ROW_COUNT, NULL_COUNT, DUPLICATES, OUTSIDE_RANGE, OUTSIDE_ABS_BOUND, SCALE_LOSS, MAX_LENGTH, ORPHANS,
		NON_NULL_KEYS, CHECK_VIOLATION, UNSUPPORTED
	}

	/**
	 * One check to run.
	 *
	 * @param kind       kind reported in {@link LiveDataCheck#kind()}
	 * @param op         query
	 * @param columns    column names before the change
	 * @param lower      inclusive lower bound of OUTSIDE_RANGE
	 * @param upper      inclusive upper bound of OUTSIDE_RANGE, or the exclusive
	 *                   absolute bound of OUTSIDE_ABS_BOUND
	 * @param number     scale of SCALE_LOSS or length of MAX_LENGTH
	 * @param reason     reason of UNSUPPORTED, otherwise {@code null}
	 * @param expression CHECK expression of CHECK_VIOLATION
	 * @param refSchema  referenced schema of ORPHANS, or {@code null}
	 * @param refTable   referenced table of ORPHANS
	 * @param refColumns referenced columns of ORPHANS
	 * @param matchFull  whether a partly NULL key violates the foreign key
	 */
	record Spec(String kind, Op op, List<String> columns, BigInteger lower, BigInteger upper, Long number,
			String reason, String expression, String refSchema, String refTable, List<String> refColumns,
			boolean matchFull) {
		Spec {
			columns = List.copyOf(columns);
			refColumns = List.copyOf(refColumns);
		}

		Spec(final String kind, final Op op, final List<String> columns, final BigInteger lower, final BigInteger upper,
				final Long number, final String reason) {
			this(kind, op, columns, lower, upper, number, reason, null, null, null, List.of(), false);
		}

		static Spec unsupported(final String kind, final String reason) {
			return new Spec(kind, Op.UNSUPPORTED, List.of(), null, null, null, reason);
		}
	}

	/** The checks planned for one finding. */
	record Plan(String findingId, String ruleId, String changeId, String catalog, String schema, String table,
			List<Spec> specs) {
		Plan {
			specs = List.copyOf(specs);
		}
	}

	/** Result of running the plans. */
	record Outcome(DdlRiskLiveData liveData, Map<String, VerificationStatus> statuses) {
	}

	private LiveDataChecks() {
	}

	// ---------------------------------------------------------------- plans

	static Plan rowCount(final String findingId, final String ruleId, final String changeId, final Table table) {
		return plan(findingId, ruleId, changeId, table,
				List.of(new Spec("ROW_COUNT", Op.ROW_COUNT, List.of(), null, null, null, null)));
	}

	static Plan nullCount(final String findingId, final String ruleId, final String changeId, final Table table,
			final String column) {
		return plan(findingId, ruleId, changeId, table,
				List.of(new Spec("NULL_COUNT", Op.NULL_COUNT, List.of(column), null, null, null, null)));
	}

	/**
	 * @param before      table before the change
	 * @param columns     key column names
	 * @param primaryKey  whether NULL keys fail as well
	 * @param unsupported reason why the key cannot be checked, or {@code null}
	 */
	static Plan uniqueness(final String findingId, final String ruleId, final String changeId, final Table before,
			final List<String> columns, final boolean primaryKey, final String unsupported) {
		String reason = unsupported;
		if (reason == null) {
			reason = missingColumn(before, columns);
		}
		if (reason != null) {
			return plan(findingId, ruleId, changeId, before, List.of(Spec.unsupported("DUPLICATE_COUNT", reason)));
		}
		final List<Spec> specs = new ArrayList<>();
		if (primaryKey) {
			specs.add(new Spec("NULL_COUNT", Op.NULL_COUNT, columns, null, null, null, null));
		}
		specs.add(new Spec("DUPLICATE_COUNT", Op.DUPLICATES, columns, null, null, null, null));
		return plan(findingId, ruleId, changeId, before, specs);
	}

	/**
	 * Checks of a DDL007 finding.
	 *
	 * @param before        table before the change
	 * @param columns       referencing column names
	 * @param refSchema     referenced schema, or {@code null} for the schema of the
	 *                      table
	 * @param refTable      referenced table
	 * @param refColumns    referenced column names
	 * @param referencedNew whether the referenced table does not exist before the
	 *                      change
	 * @param match         MATCH option: SIMPLE (or {@code null}), FULL or PARTIAL
	 */
	static Plan foreignKey(final String findingId, final String ruleId, final String changeId, final Table before,
			final List<String> columns, final String refSchema, final String refTable, final List<String> refColumns,
			final boolean referencedNew, final String match) {
		final String unsupported = missingColumn(before, columns);
		if (unsupported != null) {
			return plan(findingId, ruleId, changeId, before, List.of(Spec.unsupported("ORPHAN_COUNT", unsupported)));
		}
		if ("PARTIAL".equals(match)) {
			return plan(findingId, ruleId, changeId, before,
					List.of(Spec.unsupported("ORPHAN_COUNT", "MATCH PARTIAL is not checked in this release.")));
		}
		final boolean full = "FULL".equals(match);
		if (referencedNew) {
			return plan(findingId, ruleId, changeId, before, List.of(new Spec("ORPHAN_COUNT", Op.NON_NULL_KEYS, columns,
					null, null, null, null, null, null, null, List.of(), full)));
		}
		if (refTable == null || refColumns.size() != columns.size() || refColumns.contains(null)) {
			return plan(findingId, ruleId, changeId, before, List.of(
					Spec.unsupported("ORPHAN_COUNT", "The referenced table or columns are not recorded completely.")));
		}
		return plan(findingId, ruleId, changeId, before,
				List.of(new Spec("ORPHAN_COUNT", Op.ORPHANS, columns, null, null, null, null, null,
						refSchema != null ? refSchema : before.getSchemaName(), refTable, refColumns, full)));
	}

	/** Checks of a DDL008 finding: the table is counted before the expression. */
	static Plan check(final String findingId, final String ruleId, final String changeId, final Table before,
			final String expression) {
		if (expression == null || expression.isBlank()) {
			return plan(findingId, ruleId, changeId, before,
					List.of(Spec.unsupported("CHECK_VIOLATION_COUNT", "The CHECK expression is not recorded.")));
		}
		return plan(findingId, ruleId, changeId, before, List.of(new Spec("CHECK_VIOLATION_COUNT", Op.CHECK_VIOLATION,
				List.of(), null, null, null, null, expression.strip(), null, null, List.of(), false)));
	}

	private static String missingColumn(final Table before, final List<String> columns) {
		if (columns.isEmpty()) {
			return "The key has no columns.";
		}
		for (final String column : columns) {
			if (column == null || before.getColumns().get(column) == null) {
				return "The key element '" + column + "' is not a column of the table before the change "
						+ "(an expression, or a column added by the same change); it is not evaluated.";
			}
		}
		return null;
	}

	/** Checks of a DDL003 finding, derived from the two column definitions. */
	static Plan typeChange(final String findingId, final String ruleId, final String changeId, final Table table,
			final Column before, final Column after) {
		return plan(findingId, ruleId, changeId, table, typeSpecs(before, after));
	}

	private static Plan plan(final String findingId, final String ruleId, final String changeId, final Table table,
			final List<Spec> specs) {
		return new Plan(findingId, ruleId, changeId, table.getCatalogName(), table.getSchemaName(), table.getName(),
				specs);
	}

	static List<Spec> typeSpecs(final Column before, final Column after) {
		final String column = before.getName();
		if (before.getArrayDimension() != after.getArrayDimension()) {
			return List.of(Spec.unsupported("CONVERTIBILITY", "Array dimension changes are not checked."));
		}
		final Family from = ColumnTypes.family(before.getDataType());
		final Family to = ColumnTypes.family(after.getDataType());
		if (from == Family.INTEGER && to == Family.INTEGER) {
			return range(column, after);
		}
		if (from == Family.INTEGER && to == Family.DECIMAL) {
			return decimalIntegerPart(column, after);
		}
		if (from == Family.DECIMAL && to == Family.INTEGER) {
			final List<Spec> specs = new ArrayList<>();
			if (before.getScale() != null && before.getScale() > 0) {
				specs.add(new Spec("SCALE_LOSS", Op.SCALE_LOSS, List.of(column), null, null, 0L, null));
			}
			specs.addAll(range(column, after));
			return specs;
		}
		if (from == Family.DECIMAL && to == Family.DECIMAL) {
			final List<Spec> specs = new ArrayList<>();
			final int fromScale = before.getScale() == null ? 0 : before.getScale();
			final int toScale = after.getScale() == null ? 0 : after.getScale();
			if (before.getLength() != null && after.getLength() != null
					&& after.getLength() - toScale < before.getLength() - fromScale) {
				specs.addAll(decimalIntegerPart(column, after));
			}
			if (toScale < fromScale) {
				specs.add(new Spec("SCALE_LOSS", Op.SCALE_LOSS, List.of(column), null, null, (long) toScale, null));
			}
			if (specs.isEmpty()) {
				specs.add(Spec.unsupported("VALUE_RANGE", "The decimal precision is not recorded."));
			}
			return specs;
		}
		if (from == Family.CHARACTER && to == Family.CHARACTER) {
			if (ColumnTypes.isNational(before.getDataType()) && !ColumnTypes.isNational(after.getDataType())) {
				return List.of(Spec.unsupported("CONVERTIBILITY",
						"Characters outside the database character set are not checked."));
			}
			if (after.getLength() == null) {
				return List.of(Spec.unsupported("MAX_LENGTH", "The new length is not recorded."));
			}
			if (ColumnTypes.semantics(after) == CharacterSemantics.Byte) {
				return List.of(Spec.unsupported("MAX_LENGTH",
						"The new length is in bytes; only character lengths are checked in this release."));
			}
			return List.of(new Spec("MAX_LENGTH", Op.MAX_LENGTH, List.of(column), null, null, after.getLength(), null));
		}
		return List.of(Spec.unsupported("CONVERTIBILITY", "Live checks of " + ColumnTypes.describeType(before) + " -> "
				+ ColumnTypes.describeType(after) + " are not supported in this release."));
	}

	private static List<Spec> range(final String column, final Column after) {
		final BigInteger[] range = after.getDataType() == null ? null : ColumnTypes.integerRange(after.getDataType());
		if (range == null) {
			return List.of(Spec.unsupported("VALUE_RANGE",
					"The range of " + ColumnTypes.describeType(after) + " is product dependent."));
		}
		return List.of(new Spec("VALUE_RANGE", Op.OUTSIDE_RANGE, List.of(column), range[0], range[1], null, null));
	}

	private static List<Spec> decimalIntegerPart(final String column, final Column after) {
		if (after.getLength() == null) {
			return List.of(Spec.unsupported("VALUE_RANGE", "The decimal precision is not recorded."));
		}
		final int scale = after.getScale() == null ? 0 : after.getScale();
		final long digits = after.getLength() - scale;
		if (digits < 0 || digits > 1000) {
			return List.of(Spec.unsupported("VALUE_RANGE",
					"The decimal precision is not supported: " + ColumnTypes.describeType(after) + "."));
		}
		return List.of(new Spec("VALUE_RANGE", Op.OUTSIDE_ABS_BOUND, List.of(column), null,
				BigInteger.TEN.pow((int) digits), null, null));
	}

	// ---------------------------------------------------------------- run

	/**
	 * Connects once, checks the connected product and runs every plan.
	 *
	 * @throws DiagnosticConfigurationException when the connected product is not
	 *                                          the diagnosed one
	 * @throws DdlRiskLiveDataException         when the connection or a query fails
	 *                                          for another reason than a timeout
	 */
	static Outcome run(final LiveDataOptions options, final DatabaseCondition database, final List<Plan> plans) {
		final Instant checkedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
		final Connection connection;
		try {
			connection = options.dataSource().getConnection();
		} catch (final SQLException e) {
			throw new DdlRiskLiveDataException("Live-data checks cannot connect: " + e.getMessage(), e);
		}
		try {
			final DatabaseMetaData metaData = connection.getMetaData();
			final String productName = metaData.getDatabaseProductName();
			if (productName == null || !productName.strip().equalsIgnoreCase(database.product())) {
				throw new DiagnosticConfigurationException("The live-data connection is " + productName
						+ ", but the diagnosis is for " + database.product() + ". Connect to the database that the "
						+ "change will be applied to.");
			}
			final List<String> warnings = new ArrayList<>();
			final String connectedVersion = metaData.getDatabaseMajorVersion() + "."
					+ metaData.getDatabaseMinorVersion();
			if (database.beforeVersion() != null && !sameMajorMinor(database.beforeVersion(), connectedVersion)) {
				warnings.add("The connected version " + connectedVersion + " differs from the diagnosed version "
						+ database.beforeVersion() + ".");
			}
			boolean readOnly = true;
			try {
				connection.setReadOnly(true);
				readOnly = connection.isReadOnly();
			} catch (final SQLException e) {
				readOnly = false;
			}
			if (!readOnly) {
				warnings.add("The connection did not accept read-only mode; only SELECT statements are run.");
			}
			connection.setAutoCommit(false);
			final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			final DdlRiskLiveData.Conditions conditions = new DdlRiskLiveData.Conditions(productName.strip(),
					metaData.getDatabaseProductVersion(), checkedAt.toString(),
					isolation(connection.getTransactionIsolation()), readOnly, warnings);
			final List<LiveDataCheck> checks = new ArrayList<>();
			final Map<String, VerificationStatus> statuses = new LinkedHashMap<>();
			for (final Plan plan : plans) {
				final List<VerificationStatus> results = new ArrayList<>();
				for (final Spec spec : plan.specs()) {
					final LiveDataCheck check = check(connection, dialect, options, plan, spec);
					checks.add(check);
					results.add(check.status());
				}
				statuses.put(plan.findingId(), LiveDataCheck.combine(results));
			}
			return new Outcome(new DdlRiskLiveData(true, conditions, checks), statuses);
		} catch (final SQLException e) {
			throw new DdlRiskLiveDataException("Live-data checks failed: " + e.getMessage(), e);
		} finally {
			try {
				if (!connection.getAutoCommit()) {
					connection.rollback();
				}
			} catch (final SQLException ignored) {
				// The connection is closed below; a failed rollback leaves nothing written.
			}
			try {
				connection.close();
			} catch (final SQLException ignored) {
				// Nothing was written.
			}
		}
	}

	private static boolean sameMajorMinor(final String diagnosed, final String connected) {
		final String[] a = diagnosed.split("\\.");
		final String[] b = connected.split("\\.");
		if (!a[0].equals(b[0])) {
			return false;
		}
		return a.length < 2 || a[1].equals(b[1]);
	}

	private static String isolation(final int level) {
		return switch (level) {
		case Connection.TRANSACTION_NONE -> "NONE";
		case Connection.TRANSACTION_READ_UNCOMMITTED -> "READ_UNCOMMITTED";
		case Connection.TRANSACTION_READ_COMMITTED -> "READ_COMMITTED";
		case Connection.TRANSACTION_REPEATABLE_READ -> "REPEATABLE_READ";
		case Connection.TRANSACTION_SERIALIZABLE -> "SERIALIZABLE";
		default -> "UNKNOWN(" + level + ")";
		};
	}

	private static LiveDataCheck check(final Connection connection, final Dialect dialect,
			final LiveDataOptions options, final Plan plan, final Spec spec) throws SQLException {
		if (spec.op() == Op.UNSUPPORTED) {
			return skipped(plan, spec, spec.reason());
		}
		final String lengthFunction = dialect.getCharacterLengthFunction();
		if (spec.op() == Op.MAX_LENGTH && lengthFunction == null) {
			return skipped(plan, spec, "The dialect " + dialect.getProductName() + " provides no verified character "
					+ "length function in this release.");
		}
		if (spec.op() == Op.CHECK_VIOLATION) {
			// The table must exist; only the user-authored expression may fail as
			// indeterminate.
			count(connection, options, plan, spec, sql(dialect, lengthFunction, plan,
					new Spec("ROW_COUNT", Op.ROW_COUNT, List.of(), null, null, null, null)));
		}
		final String sql = sql(dialect, lengthFunction, plan, spec);
		try (Statement statement = connection.createStatement()) {
			if (options.queryTimeoutSeconds() != null) {
				statement.setQueryTimeout(options.queryTimeoutSeconds());
			}
			try (ResultSet resultSet = statement.executeQuery(sql)) {
				if (!resultSet.next()) {
					throw new SQLException("The check returned no row: " + sql);
				}
				final long first = resultSet.getLong(1);
				if (spec.op() == Op.DUPLICATES) {
					final long withNull = resultSet.getLong(2);
					return duplicates(plan, spec, sql, first, withNull);
				}
				return counted(plan, spec, sql, first);
			}
		} catch (final SQLTimeoutException e) {
			return new LiveDataCheck(plan.findingId(), plan.ruleId(), plan.changeId(), spec.kind(),
					VerificationStatus.INDETERMINATE, Map.of(), sql,
					"The query timed out after " + options.queryTimeoutSeconds() + " second(s).");
		} catch (final SQLException e) {
			if (spec.op() == Op.CHECK_VIOLATION) {
				return new LiveDataCheck(plan.findingId(), plan.ruleId(), plan.changeId(), spec.kind(),
						VerificationStatus.INDETERMINATE, Map.of(), sql,
						"The CHECK expression could not be evaluated in a query (SQLState " + e.getSQLState() + "): "
								+ e.getMessage());
			}
			throw new DdlRiskLiveDataException("Live-data check " + spec.kind() + " of finding " + plan.findingId()
					+ " failed: " + e.getMessage() + " SQL: " + sql, e);
		}
	}

	/**
	 * Runs a count that must succeed; a timeout or error is an execution failure.
	 */
	private static void count(final Connection connection, final LiveDataOptions options, final Plan plan,
			final Spec spec, final String sql) {
		try (Statement statement = connection.createStatement()) {
			if (options.queryTimeoutSeconds() != null) {
				statement.setQueryTimeout(options.queryTimeoutSeconds());
			}
			try (ResultSet resultSet = statement.executeQuery(sql)) {
				resultSet.next();
			}
		} catch (final SQLException e) {
			throw new DdlRiskLiveDataException("Live-data check " + spec.kind() + " of finding " + plan.findingId()
					+ " cannot read the table: " + e.getMessage() + " SQL: " + sql, e);
		}
	}

	private static LiveDataCheck skipped(final Plan plan, final Spec spec, final String reason) {
		return new LiveDataCheck(plan.findingId(), plan.ruleId(), plan.changeId(), spec.kind(),
				VerificationStatus.INDETERMINATE, Map.of(), null, reason);
	}

	private static LiveDataCheck counted(final Plan plan, final Spec spec, final String sql, final long count) {
		final String name = spec.op() == Op.ROW_COUNT ? "rows" : "violatingRows";
		final VerificationStatus status = count > 0 ? VerificationStatus.FAILED : VerificationStatus.PASSED;
		final String reason = switch (spec.op()) {
		case ROW_COUNT ->
			count > 0 ? count + " existing row(s) need a value for the new NOT NULL column." : "The table has no rows.";
		case NULL_COUNT -> count > 0 ? count + " row(s) have a NULL value." : "No row has a NULL value.";
		case OUTSIDE_RANGE, OUTSIDE_ABS_BOUND -> count > 0 ? count + " row(s) are outside the new value range."
				: "Every value is within the new value range.";
		case SCALE_LOSS ->
			count > 0 ? count + " row(s) have more fractional digits than the new scale " + spec.number() + "."
					: "No value has more fractional digits than the new scale.";
		case MAX_LENGTH -> count > 0 ? count + " row(s) are longer than " + spec.number() + " character(s)."
				: "No value is longer than " + spec.number() + " character(s).";
		case ORPHANS ->
			count > 0 ? count + " row(s) have a key without a referenced row." : "Every key has a referenced row.";
		case NON_NULL_KEYS -> count > 0 ? count + " row(s) have a key, but the referenced table is new and has no rows."
				: "No row has a key that needs a referenced row.";
		case CHECK_VIOLATION ->
			count > 0 ? count + " row(s) make the CHECK expression false." : "No row makes the CHECK expression false.";
		default -> throw new IllegalStateException(spec.op().name());
		};
		return new LiveDataCheck(plan.findingId(), plan.ruleId(), plan.changeId(), spec.kind(), status,
				Map.of(name, count), sql, reason);
	}

	private static LiveDataCheck duplicates(final Plan plan, final Spec spec, final String sql, final long groups,
			final long groupsWithNull) {
		final Map<String, Long> counts = new LinkedHashMap<>();
		counts.put("duplicateGroups", groups - groupsWithNull);
		counts.put("duplicateGroupsWithNull", groupsWithNull);
		final VerificationStatus status;
		final String reason;
		if (groups - groupsWithNull > 0) {
			status = VerificationStatus.FAILED;
			reason = (groups - groupsWithNull) + " key value(s) without NULLs occur in more than one row.";
		} else if (groups == 0) {
			status = VerificationStatus.PASSED;
			reason = "No key value occurs in more than one row.";
		} else {
			status = VerificationStatus.INDETERMINATE;
			reason = groupsWithNull + " repeated key value(s) contain NULLs; whether they conflict depends on the "
					+ "product's NULL handling for unique keys.";
		}
		return new LiveDataCheck(plan.findingId(), plan.ruleId(), plan.changeId(), spec.kind(), status, counts, sql,
				reason);
	}

	static String sql(final Dialect dialect, final String lengthFunction, final Plan plan, final Spec spec) {
		final StringBuilder table = new StringBuilder();
		if (plan.schema() != null && !plan.schema().isEmpty()) {
			table.append(dialect.quote(plan.schema())).append('.');
		}
		table.append(dialect.quote(plan.table()));
		final List<String> columns = spec.columns().stream().map(dialect::quote).toList();
		final String first = columns.isEmpty() ? null : columns.get(0);
		return switch (spec.op()) {
		case ROW_COUNT -> "SELECT COUNT(*) FROM " + table;
		case NULL_COUNT -> "SELECT COUNT(*) FROM " + table + " WHERE " + anyNull(columns);
		case DUPLICATES -> {
			final String list = String.join(", ", columns);
			yield "SELECT COUNT(*), COALESCE(SUM(CASE WHEN " + anyNull(columns) + " THEN 1 ELSE 0 END), 0) FROM "
					+ "(SELECT " + list + " FROM " + table + " GROUP BY " + list + " HAVING COUNT(*) > 1) d";
		}
		case OUTSIDE_RANGE -> "SELECT COUNT(*) FROM " + table + " WHERE " + first + " < " + spec.lower() + " OR "
				+ first + " > " + spec.upper();
		case OUTSIDE_ABS_BOUND -> "SELECT COUNT(*) FROM " + table + " WHERE " + first + " <= -" + spec.upper() + " OR "
				+ first + " >= " + spec.upper();
		case SCALE_LOSS ->
			"SELECT COUNT(*) FROM " + table + " WHERE " + first + " <> ROUND(" + first + ", " + spec.number() + ")";
		case MAX_LENGTH -> "SELECT COUNT(*) FROM " + table + " WHERE " + Objects.requireNonNull(lengthFunction) + "("
				+ first + ") > " + spec.number();
		case ORPHANS -> {
			final String alias = "c.";
			final List<String> child = columns.stream().map(column -> alias + column).toList();
			final StringBuilder ref = new StringBuilder();
			if (spec.refSchema() != null && !spec.refSchema().isEmpty()) {
				ref.append(dialect.quote(spec.refSchema())).append('.');
			}
			ref.append(dialect.quote(spec.refTable()));
			final List<String> join = new java.util.ArrayList<>();
			for (int i = 0; i < child.size(); i++) {
				join.add("p." + dialect.quote(spec.refColumns().get(i)) + " = " + child.get(i));
			}
			final String missing = "NOT EXISTS (SELECT 1 FROM " + ref + " p WHERE " + String.join(" AND ", join) + ")";
			yield "SELECT COUNT(*) FROM " + table + " c WHERE " + keyCondition(child, spec.matchFull(), missing);
		}
		case NON_NULL_KEYS ->
			"SELECT COUNT(*) FROM " + table + " WHERE " + keyCondition(columns, spec.matchFull(), null);
		case CHECK_VIOLATION -> "SELECT COUNT(*) FROM " + table + " WHERE NOT (" + spec.expression() + ")";
		case UNSUPPORTED -> throw new IllegalStateException("not executable");
		};
	}

	/**
	 * Rows that violate a foreign key: under MATCH SIMPLE a key with any NULL is
	 * not checked; under MATCH FULL a partly NULL key violates as well.
	 *
	 * @param missing condition that the referenced row is missing, or {@code null}
	 *                when no row can be referenced
	 */
	private static String keyCondition(final List<String> columns, final boolean full, final String missing) {
		final String allNonNull = columns.stream().map(column -> column + " IS NOT NULL")
				.collect(Collectors.joining(" AND "));
		if (!full) {
			return missing == null ? allNonNull : allNonNull + " AND " + missing;
		}
		final String allNull = columns.stream().map(column -> column + " IS NULL").collect(Collectors.joining(" AND "));
		final String partial = "NOT (" + allNull + ") AND (" + anyNull(columns) + ")";
		return missing == null ? "NOT (" + allNull + ")"
				: "(" + partial + ") OR (" + allNonNull + " AND " + missing + ")";
	}

	private static String anyNull(final List<String> columns) {
		return columns.stream().map(column -> column + " IS NULL").collect(Collectors.joining(" OR "));
	}
}
