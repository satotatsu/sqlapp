package com.sqlapp.data.db.dialect.postgres.partition;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.postgres.DialectHolder;
import com.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import com.sqlapp.data.db.partition.DefaultRowMove;
import com.sqlapp.data.db.partition.PartitionBound;
import com.sqlapp.data.db.partition.PartitionBoundValue;
import com.sqlapp.data.db.partition.PartitionDdlFactory;
import com.sqlapp.data.db.partition.PartitionInterval;
import com.sqlapp.data.db.partition.PartitionKey;
import com.sqlapp.data.db.partition.PartitionOperation;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Partitioning;
import com.sqlapp.data.schemas.Table;

/**
 * Partition maintenance SQL of PostgreSQL declarative partitioning.
 * <ul>
 * <li>10: RANGE (with MINVALUE and MAXVALUE) and LIST partitions,
 * {@code DETACH PARTITION}</li>
 * <li>11: HASH and default partitions</li>
 * <li>14: {@code DETACH PARTITION ... CONCURRENTLY}, which must run outside a
 * transaction and cannot be used while the parent has a default partition</li>
 * <li>11: creating a RANGE partition while moving the rows of its range out of
 * the default partition; {@code LIKE ... INCLUDING GENERATED} from 12</li>
 * </ul>
 * Bound values are written as quoted literals that do not depend on the
 * session: a date-time with an offset keeps its offset, such as
 * {@code '2024-01-01 00:00:00+09:00'}, so the session {@code TimeZone} does not
 * change the bound.
 */
public class PostgresPartitionDdlFactory implements PartitionDdlFactory {

	private static final DateTimeFormatter LOCAL_DATE_TIME = new DateTimeFormatterBuilder()
			.appendPattern("uuuu-MM-dd HH:mm:ss").optionalStart().appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true)
			.optionalEnd().toFormatter();

	private static final DateTimeFormatter LOCAL_TIME = new DateTimeFormatterBuilder().appendPattern("HH:mm:ss")
			.optionalStart().appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true).optionalEnd().toFormatter();

	private final Dialect dialect;

	public PostgresPartitionDdlFactory(Dialect dialect) {
		this.dialect = dialect;
	}

	protected Dialect getDialect() {
		return dialect;
	}

	private boolean isAtLeast(Dialect version) {
		return dialect.compareTo(version) >= 0;
	}

	/** Number of partitions of one table above which the plan warns. */
	public static final int MANY_PARTITIONS_WARNING = 1000;

	/**
	 * PostgreSQL plans queries more slowly as a table gets more partitions, even
	 * with partition pruning, so the plan warns above
	 * {@link #MANY_PARTITIONS_WARNING}.
	 */
	@Override
	public Integer manyPartitionsWarning() {
		return MANY_PARTITIONS_WARNING;
	}

	@Override
	public Set<PartitionOperation> supportedOperations() {
		Set<PartitionOperation> operations = EnumSet.of(PartitionOperation.CREATE_RANGE,
				PartitionOperation.CREATE_RANGE_UNBOUNDED, PartitionOperation.CREATE_LIST, PartitionOperation.DETACH,
				PartitionOperation.ARCHIVE_TABLE, PartitionOperation.DROP_TABLE);
		if (isAtLeast(DialectHolder.postgreSQL110)) {
			operations.add(PartitionOperation.CREATE_HASH);
			operations.add(PartitionOperation.CREATE_DEFAULT);
			operations.add(PartitionOperation.CREATE_RANGE_MOVING_DEFAULT_ROWS);
		}
		if (isAtLeast(DialectHolder.postgreSQL140)) {
			operations.add(PartitionOperation.DETACH_CONCURRENTLY);
		}
		return operations;
	}

	@Override
	public List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound) {
		validate(parent, bound);
		PostgresSqlBuilder builder = createSqlBuilder();
		builder.create().table().space().name(partition, true);
		builder._add(" PARTITION OF ").name(parent, true).space();
		appendBound(bound, builder);
		return List.of(new SqlOperation(builder.toString(), SqlType.ADD_PARTITION, partition));
	}

	@Override
	public List<SqlOperation> detachPartition(Table parent, Table partition, DetachMode mode) {
		if (mode != DetachMode.NORMAL && !supportedOperations().contains(PartitionOperation.DETACH_CONCURRENTLY)) {
			throw new IllegalArgumentException("DETACH PARTITION " + mode + " requires PostgreSQL 14 or later.");
		}
		PostgresSqlBuilder builder = createSqlBuilder();
		appendDetach(builder, parent, partition, mode, true);
		return List.of(new SqlOperation(builder.toString(), SqlType.DETACH_PARTITION, parent, partition));
	}

	/**
	 * Writes
	 * {@code ALTER TABLE parent DETACH PARTITION partition [CONCURRENTLY | FINALIZE]}.
	 * Shared with the schema difference ({@code PostgresPartitionChanges}), which
	 * detaches a table that stops being a partition.
	 *
	 * @param decorateSchemaName {@code true} to write the schema names
	 */
	public static void appendDetach(PostgresSqlBuilder builder, Table parent, Table partition, DetachMode mode,
			boolean decorateSchemaName) {
		builder._add("ALTER TABLE ").name(parent, decorateSchemaName)._add(" DETACH PARTITION ").name(partition,
				decorateSchemaName);
		if (mode == DetachMode.CONCURRENTLY) {
			builder._add(" CONCURRENTLY");
		} else if (mode == DetachMode.FINALIZE) {
			builder._add(" FINALIZE");
		}
	}

	/**
	 * Name of the CHECK constraint that the move of default rows adds and drops.
	 */
	public static final String MOVE_CHECK_NAME = "sqlapp_default_rows_bound";

	/**
	 * {@code SELECT (SELECT count(*) FROM (SELECT 1 FROM t WHERE k >= a AND k < b LIMIT n) s1), ...}:
	 * one row, one column per range.
	 */
	@Override
	public String countRows(Table table, PartitionKey key, List<PartitionBound> bounds, long limit) {
		if (bounds.isEmpty() || limit < 1) {
			throw new IllegalArgumentException("countRows needs a bound and a limit of 1 or more");
		}
		PostgresSqlBuilder builder = createSqlBuilder();
		builder._add("SELECT ");
		for (int i = 0; i < bounds.size(); i++) {
			if (i > 0) {
				builder._add(", ");
			}
			builder._add("(SELECT count(*) FROM (SELECT 1 FROM ").name(table, true)._add(" WHERE ");
			appendRange(key, bounds.get(i), builder);
			builder._add(" LIMIT " + limit + ") s" + (i + 1) + ")");
		}
		return builder.toString();
	}

	/**
	 * Creates the partition as a table of its own with
	 * {@code CREATE TABLE ... (LIKE parent INCLUDING DEFAULTS INCLUDING CONSTRAINTS
	 * INCLUDING GENERATED INCLUDING STORAGE INCLUDING COMMENTS)}, adds a CHECK
	 * constraint equal to the bound, moves the rows with
	 * {@code WITH moved AS (DELETE ... RETURNING ...) INSERT ... OVERRIDING SYSTEM VALUE SELECT ...},
	 * attaches it and drops the CHECK constraint. The lock is
	 * {@code SHARE ROW EXCLUSIVE} on the default partition: reads go on and writes
	 * wait.
	 */
	@Override
	public DefaultRowMove.Sql moveDefaultRows(Table parent, Table partition, PartitionBound bound,
			Table defaultPartition, PartitionKey key, List<String> columns) {
		if (!supportedOperations().contains(PartitionOperation.CREATE_RANGE_MOVING_DEFAULT_ROWS)) {
			throw new IllegalArgumentException(
					"Moving rows out of a default partition requires PostgreSQL 11 or later: " + parent.getName());
		}
		validate(parent, bound);
		if (bound.type() != PartitionBound.Type.RANGE || isUnbounded(bound) || bound.lower().size() != 1) {
			throw new IllegalArgumentException(
					"Rows are moved only into a RANGE partition on one key with values: " + parent.getName());
		}
		if (columns == null || columns.isEmpty()) {
			throw new IllegalArgumentException("The columns to move are not known: " + parent.getName());
		}
		PostgresSqlBuilder lock = createSqlBuilder();
		lock._add("LOCK TABLE ").name(defaultPartition, true)._add(" IN SHARE ROW EXCLUSIVE MODE");
		PostgresSqlBuilder create = createSqlBuilder();
		create.create().table().space().name(partition, true)._add(" (LIKE ").name(parent, true)
				._add(" INCLUDING DEFAULTS INCLUDING CONSTRAINTS");
		if (isAtLeast(DialectHolder.postgreSQL120)) {
			create._add(" INCLUDING GENERATED");
		}
		create._add(" INCLUDING STORAGE INCLUDING COMMENTS)");
		PostgresSqlBuilder check = createSqlBuilder();
		check._add("ALTER TABLE ").name(partition, true)._add(" ADD CONSTRAINT ").name(MOVE_CHECK_NAME)
				._add(" CHECK (" + columnName(key.columnName()) + " IS NOT NULL AND ");
		appendRange(key, bound, check);
		check._add(")");
		PostgresSqlBuilder move = createSqlBuilder();
		move._add("WITH moved AS (DELETE FROM ").name(defaultPartition, true)._add(" WHERE ");
		appendRange(key, bound, move);
		move._add(" RETURNING ");
		appendColumns(columns, move);
		move._add(") INSERT INTO ").name(partition, true)._add(" (");
		appendColumns(columns, move);
		move._add(") OVERRIDING SYSTEM VALUE SELECT ");
		appendColumns(columns, move);
		move._add(" FROM moved");
		PostgresSqlBuilder attach = createSqlBuilder();
		attach._add("ALTER TABLE ").name(parent, true)._add(" ATTACH PARTITION ").name(partition, true).space();
		appendBound(bound, attach);
		PostgresSqlBuilder drop = createSqlBuilder();
		drop._add("ALTER TABLE ").name(partition, true)._add(" DROP CONSTRAINT ").name(MOVE_CHECK_NAME);
		return new DefaultRowMove.Sql(new SqlOperation(lock.toString(), SqlType.LOCK, defaultPartition),
				new SqlOperation(create.toString(), SqlType.CREATE, partition),
				new SqlOperation(check.toString(), SqlType.ALTER, partition),
				new SqlOperation(move.toString(), SqlType.INSERT, partition, defaultPartition),
				new SqlOperation(attach.toString(), SqlType.ATTACH_PARTITION, parent, partition),
				new SqlOperation(drop.toString(), SqlType.ALTER, partition));
	}

	private void appendRange(PartitionKey key, PartitionBound bound, PostgresSqlBuilder builder) {
		String value = keyExpression(key);
		String cast = key.isExpression() ? "::" + keyType(key) : "";
		builder._add(value + " >= " + literal(bound.lower().get(0)) + cast + " AND " + value + " < "
				+ literal(bound.upper().get(0)) + cast);
	}

	/**
	 * Writes the key of a row: the column, or for an expression key the recognized
	 * shape generated again from the resolved key, with every function and type
	 * qualified by {@code pg_catalog} so that {@code search_path} cannot change it.
	 * Nothing read from the database as text is used.
	 *
	 * @param key resolved key
	 * @return SQL of the key
	 */
	public String keyExpression(PartitionKey key) {
		String column = columnName(key.columnName());
		if (!key.isExpression()) {
			return column;
		}
		String unit = "'" + unitName(key.unit()) + "'::pg_catalog.text";
		if (key.timeZone() == null) {
			return "pg_catalog.date_trunc(" + unit + ", " + column + ")";
		}
		String zone = quote(key.timeZone().getId()) + "::pg_catalog.text";
		if (key.valueClass() == OffsetDateTime.class) {
			return "pg_catalog.date_trunc(" + unit + ", " + column + ", " + zone + ")";
		}
		return "pg_catalog.date_trunc(" + unit + ", pg_catalog.timezone(" + zone + ", " + column + "))";
	}

	private static String unitName(PartitionInterval unit) {
		return switch (unit.unit()) {
		case HOUR -> "hour";
		case DAY -> "day";
		case MONTH -> "month";
		case YEAR -> "year";
		};
	}

	private static String keyType(PartitionKey key) {
		return key.valueClass() == OffsetDateTime.class ? "pg_catalog.timestamptz" : "pg_catalog.timestamp";
	}

	private void appendColumns(List<String> columns, PostgresSqlBuilder builder) {
		builder._add(String.join(", ", columns.stream().map(this::columnName).toList()));
	}

	/**
	 * @return the name of a column, quoted when the dialect needs it
	 */
	private String columnName(String name) {
		return createSqlBuilder().name(name).toString().trim();
	}

	/**
	 * {@code ALTER TABLE ... SET SCHEMA}: indexes, constraints and sequences owned
	 * by the columns move with the table.
	 */
	@Override
	public List<SqlOperation> archiveTable(Table table, String schemaName) {
		PostgresSqlBuilder builder = createSqlBuilder();
		builder._add("ALTER TABLE ").name(table, true)._add(" SET SCHEMA ").name(schemaName);
		return List.of(new SqlOperation(builder.toString(), SqlType.ALTER, table));
	}

	/**
	 * {@code DROP TABLE ... RESTRICT}: the drop fails when another object, such as
	 * a view or a foreign key of another table, depends on the table.
	 */
	@Override
	public List<SqlOperation> dropTable(Table table) {
		PostgresSqlBuilder builder = createSqlBuilder();
		builder._add("DROP TABLE ").name(table, true)._add(" RESTRICT");
		return List.of(new SqlOperation(builder.toString(), SqlType.DROP, table));
	}

	@Override
	public boolean requiresNoTransaction(DetachMode mode) {
		return mode != DetachMode.NORMAL;
	}

	protected PostgresSqlBuilder createSqlBuilder() {
		return (PostgresSqlBuilder) dialect.createSqlBuilder();
	}

	private void validate(Table parent, PartitionBound bound) {
		Partitioning partitioning = parent.getPartitioning();
		if (partitioning == null || partitioning.getPartitioningType() == null) {
			throw new IllegalArgumentException("Not a partitioned table: " + parent.getName());
		}
		String type = partitioning.getPartitioningType().getSqlValue();
		PartitionOperation operation = switch (bound.type()) {
		case RANGE -> isUnbounded(bound) ? PartitionOperation.CREATE_RANGE_UNBOUNDED : PartitionOperation.CREATE_RANGE;
		case LIST -> PartitionOperation.CREATE_LIST;
		case HASH -> PartitionOperation.CREATE_HASH;
		case DEFAULT -> PartitionOperation.CREATE_DEFAULT;
		case UNKNOWN -> throw new IllegalArgumentException("Unknown partition bound: " + bound.expression());
		};
		if (!supportedOperations().contains(operation)) {
			throw new IllegalArgumentException(operation + " requires PostgreSQL 11 or later: " + parent.getName());
		}
		if (bound.type() == PartitionBound.Type.DEFAULT) {
			if ("HASH".equals(type)) {
				throw new IllegalArgumentException(
						"A HASH partitioned table cannot have a default partition: " + parent.getName());
			}
			return;
		}
		if (!bound.type().name().equals(type)) {
			throw new IllegalArgumentException(
					bound.type() + " bound for " + type + " partitioned table: " + parent.getName());
		}
		int keys = partitioning.getPartitioningColumns().size();
		if (bound.type() == PartitionBound.Type.RANGE && keys > 0 && bound.lower().size() != keys) {
			throw new IllegalArgumentException("RANGE bound has " + bound.lower().size() + " values for " + keys
					+ " partition key columns: " + parent.getName());
		}
		if (bound.type() == PartitionBound.Type.LIST) {
			for (List<PartitionBoundValue> row : bound.listValues()) {
				if (row.size() != 1 || row.get(0).kind() == PartitionBoundValue.Kind.MINVALUE
						|| row.get(0).kind() == PartitionBoundValue.Kind.MAXVALUE) {
					throw new IllegalArgumentException("A LIST bound needs one value per row: " + parent.getName());
				}
			}
		}
		if (bound.type() == PartitionBound.Type.RANGE) {
			for (List<PartitionBoundValue> row : List.of(bound.lower(), bound.upper())) {
				for (PartitionBoundValue value : row) {
					if (value.kind() == PartitionBoundValue.Kind.NULL) {
						throw new IllegalArgumentException("A RANGE bound cannot be NULL: " + parent.getName());
					}
				}
			}
		}
	}

	private static boolean isUnbounded(PartitionBound bound) {
		return java.util.stream.Stream.concat(bound.lower().stream(), bound.upper().stream()).anyMatch(
				v -> v.kind() == PartitionBoundValue.Kind.MINVALUE || v.kind() == PartitionBoundValue.Kind.MAXVALUE);
	}

	private void appendBound(PartitionBound bound, PostgresSqlBuilder builder) {
		switch (bound.type()) {
		case RANGE -> {
			builder._add("FOR VALUES FROM ");
			appendRow(bound.lower(), builder);
			builder._add(" TO ");
			appendRow(bound.upper(), builder);
		}
		case LIST -> {
			builder._add("FOR VALUES IN (");
			for (int i = 0; i < bound.listValues().size(); i++) {
				if (i > 0) {
					builder._add(", ");
				}
				builder._add(literal(bound.listValues().get(i).get(0)));
			}
			builder._add(")");
		}
		case HASH ->
			builder._add("FOR VALUES WITH (MODULUS " + bound.modulus() + ", REMAINDER " + bound.remainder() + ")");
		case DEFAULT -> builder._add("DEFAULT");
		default -> throw new IllegalArgumentException("Unknown partition bound: " + bound.expression());
		}
	}

	private void appendRow(List<PartitionBoundValue> row, PostgresSqlBuilder builder) {
		builder._add("(");
		for (int i = 0; i < row.size(); i++) {
			if (i > 0) {
				builder._add(", ");
			}
			builder._add(literal(row.get(i)));
		}
		builder._add(")");
	}

	/**
	 * Writes a bound value. Values are quoted, which PostgreSQL converts to the key
	 * column type.
	 */
	protected String literal(PartitionBoundValue value) {
		return switch (value.kind()) {
		case MINVALUE -> "MINVALUE";
		case MAXVALUE -> "MAXVALUE";
		case NULL -> "NULL";
		case VALUE -> quote(value.value() != null ? text(value.value()) : value.literal());
		};
	}

	/**
	 * @param value typed value
	 * @return text of the value that PostgreSQL reads without the session settings
	 */
	protected String text(Object value) {
		if (value instanceof OffsetDateTime dateTime) {
			ZoneOffset offset = dateTime.getOffset();
			return LOCAL_DATE_TIME.format(dateTime) + (offset.equals(ZoneOffset.UTC) ? "+00:00" : offset.getId());
		}
		if (value instanceof LocalDateTime dateTime) {
			return LOCAL_DATE_TIME.format(dateTime);
		}
		if (value instanceof LocalDate date) {
			return date.toString();
		}
		if (value instanceof LocalTime time) {
			return LOCAL_TIME.format(time);
		}
		if (value instanceof BigDecimal decimal) {
			return decimal.toPlainString();
		}
		if (value instanceof java.time.temporal.Temporal || value instanceof java.util.Date) {
			throw new IllegalArgumentException("Unsupported partition bound value: " + value.getClass().getName());
		}
		return value.toString();
	}

	private static String quote(String text) {
		return "'" + text.replace("'", "''") + "'";
	}
}
