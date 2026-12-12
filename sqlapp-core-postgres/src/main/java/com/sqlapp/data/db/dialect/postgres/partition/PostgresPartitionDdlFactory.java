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
import com.sqlapp.data.db.partition.PartitionBound;
import com.sqlapp.data.db.partition.PartitionBoundValue;
import com.sqlapp.data.db.partition.PartitionDdlFactory;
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

	@Override
	public Set<PartitionOperation> supportedOperations() {
		Set<PartitionOperation> operations = EnumSet.of(PartitionOperation.CREATE_RANGE,
				PartitionOperation.CREATE_RANGE_UNBOUNDED, PartitionOperation.CREATE_LIST, PartitionOperation.DETACH);
		if (isAtLeast(DialectHolder.postgreSQL110)) {
			operations.add(PartitionOperation.CREATE_HASH);
			operations.add(PartitionOperation.CREATE_DEFAULT);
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
		builder._add("ALTER TABLE ").name(parent, true)._add(" DETACH PARTITION ").name(partition, true);
		if (mode == DetachMode.CONCURRENTLY) {
			builder._add(" CONCURRENTLY");
		} else if (mode == DetachMode.FINALIZE) {
			builder._add(" FINALIZE");
		}
		return List.of(new SqlOperation(builder.toString(), SqlType.ALTER, parent, partition));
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
