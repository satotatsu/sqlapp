/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.transfer;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;

/**
 * Proposes the cursor of an
 * {@link TransferJobConfiguration.TargetPreparation#INCREMENTAL} table from its
 * definition, for job drafts. The proposal is written into the job and reviewed
 * like any setting; nothing is inferred when the job runs.
 * <ol>
 * <li>a NOT NULL date-time column named like an update time, such as
 * {@code UPDATED_AT}, {@code UPD_DT} or {@code LAST_MODIFIED};</li>
 * <li>a NOT NULL date-time column named like a creation time, such as
 * {@code CREATED_AT}: it sees inserted rows only;</li>
 * <li>a single-column integer primary key: it sees inserted rows only, and only
 * while keys grow.</li>
 * </ol>
 * A date-time cursor gets a lookback of {@link #DATE_TIME_LOOKBACK} for rows
 * that commit late; a key gets none. A table without a candidate has no cursor,
 * so the whole table is copied on every run.
 */
public final class TransferIncrementalDefaults {
	/** Lookback proposed for date-time cursors. */
	public static final String DATE_TIME_LOOKBACK = "PT10M";

	private static final Set<String> UPDATED = Set.of("upd", "update", "updated", "updt", "modified", "modify", "mod",
			"changed", "change", "chg", "lastupdate", "lastupdated", "lastmodified", "lastchanged", "koshin", "kosin");
	private static final Set<String> CREATED = Set.of("ins", "insert", "inserted", "created", "create", "crt", "cre",
			"registered", "regist", "reg", "toroku", "sakusei");
	private static final Set<DataType> INTEGERS = Set.of(DataType.TINYINT, DataType.SMALLINT, DataType.MEDIUMINT,
			DataType.INT, DataType.BIGINT);

	private TransferIncrementalDefaults() {
	}

	/**
	 * A proposal for one table.
	 *
	 * @param incremental the cursor settings, or null for the whole table
	 * @param note        why, for a comment in the draft
	 */
	public record Proposal(TransferJobConfiguration.Incremental incremental, String note) {
	}

	public static Proposal propose(final Table table) {
		Column created = null;
		String nullableUpdate = null;
		for (final Column column : table.getColumns()) {
			if (!dateTime(column))
				continue;
			final boolean updated = matches(column.getName(), UPDATED);
			if (updated && !column.isNotNull()) {
				nullableUpdate = nullableUpdate == null ? column.getName() : nullableUpdate;
				continue;
			}
			if (updated)
				return new Proposal(new TransferJobConfiguration.Incremental(column.getName(), DATE_TIME_LOOKBACK),
						"cursor " + column.getName() + ": update time; rows that commit more than " + DATE_TIME_LOOKBACK
								+ " late can be missed");
			if (created == null && column.isNotNull() && matches(column.getName(), CREATED))
				created = column;
		}
		final String nullable = nullableUpdate == null ? ""
				: "; " + nullableUpdate + " looks like an update time but allows NULL";
		if (created != null)
			return new Proposal(new TransferJobConfiguration.Incremental(created.getName(), DATE_TIME_LOOKBACK),
					"cursor " + created.getName() + ": creation time; updated rows are not copied again" + nullable);
		final var key = table.getPrimaryKeyConstraint();
		if (key != null && key.getColumns().size() == 1) {
			final Column column = table.getColumns().get(key.getColumns().get(0).getName());
			if (column != null && integer(column))
				return new Proposal(new TransferJobConfiguration.Incremental(column.getName(), null),
						"cursor " + column.getName() + ": ascending key; updated rows are not copied again" + nullable);
		}
		return new Proposal(null, "no cursor candidate; the whole table is copied on every run" + nullable);
	}

	/**
	 * Whether a name has one of the words, separated by underscores or as a whole.
	 */
	static boolean matches(final String name, final Set<String> words) {
		final String lower = name.toLowerCase(Locale.ROOT);
		if (words.contains(lower.replace("_", "")))
			return true;
		final List<String> tokens = Arrays.asList(lower.split("_"));
		if (tokens.stream().anyMatch(words::contains))
			return true;
		// LASTUPDATE_DT, UPDATEDAT
		return words.stream().filter(word -> word.length() >= 5)
				.anyMatch(word -> tokens.stream().anyMatch(token -> token.startsWith(word)));
	}

	private static boolean dateTime(final Column column) {
		final DataType type = column.getDataType();
		return type != null && type.isDateTime() && type != DataType.TIME && type != DataType.TIME_WITH_TIMEZONE;
	}

	private static boolean integer(final Column column) {
		final DataType type = column.getDataType();
		if (type == null)
			return false;
		if (INTEGERS.contains(type))
			return true;
		return (type == DataType.NUMERIC || type == DataType.DECIMAL) && column.getScale() != null
				&& column.getScale() == 0;
	}
}
