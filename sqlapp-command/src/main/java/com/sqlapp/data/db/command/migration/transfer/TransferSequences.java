/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.transfer;

import java.math.BigInteger;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultExpression;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Sequence;
import com.sqlapp.data.schemas.Table;

/**
 * Sequences referenced by column defaults: captured with the source Schema,
 * created in the target before the tables when missing, and listed in the plan
 * for synchronization after the copy. Only sequences of the transferred source
 * schema are migrated.
 */
final class TransferSequences {
	private final Schema source;
	private final String targetSchema;
	private final Map<String, Sequence> existing;
	private final Map<String, Use> used = new LinkedHashMap<>();

	private record Use(Sequence sequence, String taskId, List<TransferSequence.SequenceColumn> columns) {
	}

	private TransferSequences(final Schema source, final String targetSchema, final Map<String, Sequence> existing) {
		this.source = source;
		this.targetSchema = targetSchema;
		this.existing = existing;
	}

	/**
	 * Adds the sequences that column defaults of the read tables reference to the
	 * Schema. Sequences in other schemas and unreadable ones are left out;
	 * conversion then reports those defaults as unresolved.
	 */
	static void loadReferenced(final Connection connection, final Dialect dialect, final Schema schema) {
		final var names = new LinkedHashSet<String>();
		for (final Table table : schema.getTables()) {
			for (final Column column : table.getColumns()) {
				final var reference = reference(dialect, column);
				if (reference != null && inSchema(reference, schema) && !reference.name().contains(".")
						&& schema.getSequences().get(reference.name()) == null) {
					names.add(reference.name());
				}
			}
		}
		if (names.isEmpty()) {
			return;
		}
		final var reader = dialect.getCatalogReader().getSchemaReader().getSequenceReader();
		if (reader == null) {
			return;
		}
		for (final String name : names) {
			try {
				reader.setCatalogName(schema.getCatalogName());
				reader.setSchemaName(schema.getName());
				reader.setObjectName(name);
				for (final Sequence sequence : reader.getAll(connection)) {
					if (name.equals(sequence.getName()) && schema.getSequences().get(name) == null) {
						schema.getSequences().add(sequence);
					}
				}
			} catch (final RuntimeException unreadable) {
				// Reported as an unavailable sequence when the default is converted.
			}
		}
	}

	/** The sequence a column DEFAULT takes its next value from, or {@code null}. */
	static DefaultExpression.SequenceNextValue reference(final Dialect dialect, final Column column) {
		if (dialect == null || column.getDefaultValue() == null || column.getDefaultValue().isBlank()) {
			return null;
		}
		try {
			return dialect.getDefaultExpressionSupport().parse(column.getDefaultValue(),
					column) instanceof DefaultExpression.SequenceNextValue reference ? reference : null;
		} catch (final RuntimeException unreadable) {
			return null;
		}
	}

	private static boolean inSchema(final DefaultExpression.SequenceNextValue reference, final Schema schema) {
		return reference.schema() == null || reference.schema().equals(schema.getName());
	}

	/**
	 * Starts planning for one target schema; reads which sequences already exist
	 * there.
	 */
	static TransferSequences plan(final Connection target, final Dialect targetDialect, final Schema source,
			final String targetSchema) {
		final Map<String, Sequence> existing = new HashMap<>();
		try {
			final var reader = targetDialect.getCatalogReader().getSchemaReader().getSequenceReader();
			if (reader != null) {
				reader.setCatalogName(target.getCatalog());
				reader.setSchemaName(targetSchema);
				for (final Sequence sequence : reader.getAll(target)) {
					existing.put(sequence.getName(), sequence);
				}
			}
		} catch (final Exception unreadable) {
			// Unknown target sequences are planned for creation; CREATE reports a clash.
		}
		return new TransferSequences(source, targetSchema, existing);
	}

	/** Target schema that converted sequence references use. */
	String targetSchema() {
		return targetSchema;
	}

	/**
	 * Why a referenced sequence cannot be migrated, or {@code null} when it can.
	 */
	String unavailable(final DefaultExpression.SequenceNextValue reference) {
		if (!inSchema(reference, source)) {
			return "sequence " + reference.schema() + "." + reference.name() + " is outside the source schema "
					+ source.getName() + " and is not migrated";
		}
		if (source.getSequences().get(reference.name()) == null) {
			return "sequence " + reference.name() + " was not found in the source schema " + source.getName();
		}
		return null;
	}

	/** Records that a planned target column DEFAULT uses the sequence. */
	void use(final DefaultExpression.SequenceNextValue reference, final String taskId, final String table,
			final String column) {
		final Sequence sequence = source.getSequences().get(reference.name());
		used.computeIfAbsent(reference.name(), name -> new Use(sequence, taskId, new ArrayList<>())).columns()
				.add(new TransferSequence.SequenceColumn(taskId, table, column));
	}

	/** Sequences the plan creates or uses, in first-use order. */
	List<TransferSequence> planned() {
		final var planned = new ArrayList<TransferSequence>();
		for (final var entry : used.entrySet()) {
			final Sequence sequence = entry.getValue().sequence();
			final Sequence target = existing.get(entry.getKey());
			planned.add(new TransferSequence(entry.getValue().taskId(), targetSchema, entry.getKey(),
					target != null ? TransferSequence.Action.USE_EXISTING : TransferSequence.Action.CREATE,
					sequence.getIncrementBy(), next(sequence), entry.getValue().columns(),
					target == null ? List.of() : differences(sequence, target)));
		}
		return List.copyOf(planned);
	}

	/**
	 * CREATE SEQUENCE statements for the sequences the target lacks, starting at
	 * the source's next value.
	 */
	List<TransferSchemaPreparation.Statement> statements(final SqlFactoryRegistry registry) {
		final var statements = new ArrayList<TransferSchemaPreparation.Statement>();
		for (final TransferSequence planned : planned()) {
			if (planned.action() != TransferSequence.Action.CREATE) {
				continue;
			}
			final Sequence sequence = source.getSequences().get(planned.name()).clone();
			sequence.setCatalogName(null);
			sequence.setSchemaName(targetSchema);
			sequence.setDataTypeName(null);
			sequence.setLastValue(null);
			if (planned.sourceNext() != null) {
				sequence.setStartValue(planned.sourceNext());
			}
			final var operations = registry.createSql(sequence, SqlType.CREATE);
			if (operations == null || operations.isEmpty()) {
				throw new TransferSchemaPreparation.ValidationException(
						"Target dialect cannot generate CREATE SEQUENCE " + planned.name()
								+ ". Create it in the target first, or set defaultConversion.columns decisions for its columns.");
			}
			for (final var operation : operations) {
				if (operation.getSqlText() != null && !operation.getSqlText().isBlank()) {
					statements.add(new TransferSchemaPreparation.Statement(planned.taskId(), operation.getSqlText()));
				}
			}
		}
		return statements;
	}

	private static final BigInteger LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE);
	private static final BigInteger LONG_MIN = BigInteger.valueOf(Long.MIN_VALUE);

	/**
	 * How an existing target sequence would issue values differently from the
	 * source: another increment, a narrower limit in the direction it moves, or
	 * another CYCLE. Limits are compared within the BIGINT range, so the products'
	 * different default limits are not differences; a limit the reader does not
	 * report is not compared.
	 */
	static List<String> differences(final Sequence source, final Sequence target) {
		final var differences = new ArrayList<String>();
		final BigInteger increment = increment(source);
		final BigInteger targetIncrement = increment(target);
		if (increment.compareTo(targetIncrement) != 0)
			differences.add("INCREMENT BY " + targetIncrement + " (source " + increment + ")");
		final boolean ascending = increment.signum() > 0;
		final BigInteger limit = clamp(ascending ? source.getMaxValue() : source.getMinValue());
		final BigInteger targetLimit = clamp(ascending ? target.getMaxValue() : target.getMinValue());
		final BigInteger next = next(source);
		final String keyword = ascending ? "MAXVALUE " : "MINVALUE ";
		if (targetLimit != null && next != null
				&& (ascending ? targetLimit.compareTo(next) < 0 : targetLimit.compareTo(next) > 0))
			differences.add(keyword + targetLimit + (ascending ? " is below" : " is above")
					+ " the source's next value " + next);
		else if (targetLimit != null && limit != null
				&& (ascending ? targetLimit.compareTo(limit) < 0 : targetLimit.compareTo(limit) > 0))
			differences.add(keyword + targetLimit + " (source " + limit + ")");
		if (source.isCycle() != target.isCycle())
			differences.add((target.isCycle() ? "CYCLE" : "NO CYCLE") + " (source "
					+ (source.isCycle() ? "CYCLE" : "NO CYCLE") + ")");
		return List.copyOf(differences);
	}

	private static BigInteger increment(final Sequence sequence) {
		final BigInteger increment = sequence.getIncrementBy();
		return increment == null || increment.signum() == 0 ? BigInteger.ONE : increment;
	}

	private static BigInteger clamp(final BigInteger value) {
		return value == null ? null : value.min(LONG_MAX).max(LONG_MIN);
	}

	/**
	 * The source's next value. Sequence readers store the next value to issue as
	 * {@code lastValue}; without one, the start value is next.
	 */
	static BigInteger next(final Sequence sequence) {
		final BigInteger start = sequence.getStartValue();
		final BigInteger next = sequence.getLastValue();
		if (next == null || start == null) {
			return next == null ? start : next;
		}
		final boolean ascending = sequence.getIncrementBy() == null || sequence.getIncrementBy().signum() >= 0;
		return ascending ? next.max(start) : next.min(start);
	}
}
