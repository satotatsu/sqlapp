/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.transfer;

import java.math.BigInteger;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.HashSet;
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
	private final Set<String> existing;
	private final Map<String, Use> used = new LinkedHashMap<>();

	private record Use(Sequence sequence, String taskId, List<TransferSequence.SequenceColumn> columns) {
	}

	private TransferSequences(final Schema source, final String targetSchema, final Set<String> existing) {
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
		final Set<String> existing = new HashSet<>();
		try {
			final var reader = targetDialect.getCatalogReader().getSchemaReader().getSequenceReader();
			if (reader != null) {
				reader.setCatalogName(target.getCatalog());
				reader.setSchemaName(targetSchema);
				for (final Sequence sequence : reader.getAll(target)) {
					existing.add(sequence.getName());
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
			planned.add(new TransferSequence(entry.getValue().taskId(), targetSchema, entry.getKey(),
					existing.contains(entry.getKey()) ? TransferSequence.Action.USE_EXISTING
							: TransferSequence.Action.CREATE,
					sequence.getIncrementBy(), next(sequence), entry.getValue().columns()));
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
