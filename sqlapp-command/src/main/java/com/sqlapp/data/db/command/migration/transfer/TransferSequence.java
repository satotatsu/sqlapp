/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.transfer;

import java.math.BigInteger;
import java.util.List;
import java.util.Objects;

/**
 * A target sequence that planned column defaults use. Created sequences start
 * after the source's next value; after rows are copied every listed sequence is
 * raised past the copied keys (never moved back).
 *
 * @param taskId      task whose statements create the sequence
 * @param schema      target schema, or {@code null}
 * @param name        sequence name
 * @param action      whether the plan creates the sequence or uses an existing
 *                    one
 * @param incrementBy increment of the source sequence (1 when unknown)
 * @param sourceNext  next value of the source sequence when captured, or
 *                    {@code null}
 * @param columns     target columns whose DEFAULT uses the sequence
 * @param differences for an existing target sequence, how its increment, limit
 *                    or CYCLE differs from the source; empty otherwise
 */
public record TransferSequence(String taskId, String schema, String name, Action action, BigInteger incrementBy,
		BigInteger sourceNext, List<SequenceColumn> columns, List<String> differences) {

	/** What the plan does with the sequence. */
	public enum Action {
		/** CREATE SEQUENCE runs before the tables are created. */
		CREATE,
		/** A sequence of that name already exists in the target and is used as is. */
		USE_EXISTING
	}

	/** A target column whose DEFAULT takes the next value of the sequence. */
	public record SequenceColumn(String taskId, String table, String column) {
		public SequenceColumn {
			Objects.requireNonNull(taskId, "taskId");
			Objects.requireNonNull(table, "table");
			Objects.requireNonNull(column, "column");
		}
	}

	public TransferSequence {
		Objects.requireNonNull(taskId, "taskId");
		Objects.requireNonNull(name, "name");
		Objects.requireNonNull(action, "action");
		incrementBy = incrementBy == null || incrementBy.signum() == 0 ? BigInteger.ONE : incrementBy;
		columns = List.copyOf(columns);
		differences = differences == null ? List.of() : List.copyOf(differences);
	}

	/** A sequence without definition differences. */
	public TransferSequence(String taskId, String schema, String name, Action action, BigInteger incrementBy,
			BigInteger sourceNext, List<SequenceColumn> columns) {
		this(taskId, schema, name, action, incrementBy, sourceNext, columns, List.of());
	}
}
