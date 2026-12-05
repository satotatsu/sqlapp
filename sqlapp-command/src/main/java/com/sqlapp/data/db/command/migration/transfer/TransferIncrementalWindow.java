/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.transfer;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.sqlapp.data.db.dialect.Dialect;

/**
 * The window of {@link TransferJobConfiguration.TargetPreparation#INCREMENTAL}:
 * the rows whose cursor is at or above the largest cursor value of the target
 * minus the lookback. Review computes the bound from the target; the staged
 * replacement copies the window of the source into a stage, verifies it, and
 * replaces the window of the target in one transaction (see
 * {@link TransferStagedReplacement}). A table without a cursor, or whose target
 * is missing or empty, has the whole table as window.
 */
final class TransferIncrementalWindow {
	private TransferIncrementalWindow() {
	}

	/**
	 * Lower bound by selected table, for the tables with a cursor whose target
	 * holds rows. Reads only.
	 */
	static Map<String, String> bounds(final Connection target, final Dialect dialect, final String targetSchema,
			final TransferJobConfiguration configuration) throws SQLException {
		return bounds(target, dialect, targetSchema, configuration, null);
	}

	/**
	 * @param mapping the name mapping of the job, or null: the target table and
	 *                cursor column are read under their mapped names
	 */
	static Map<String, String> bounds(final Connection target, final Dialect dialect, final String targetSchema,
			final TransferJobConfiguration configuration, final TransferNameMappingIO.Configuration mapping)
			throws SQLException {
		final Map<String, String> bounds = new LinkedHashMap<>();
		for (final String table : configuration.tables()) {
			final var incremental = configuration.incrementalFor(table);
			if (incremental == null)
				continue;
			final String sourceName = table.contains(".") ? table.substring(table.lastIndexOf('.') + 1) : table;
			final var mapped = mapping == null ? null
					: mapping.tables().getOrDefault(table, mapping.tables().get(sourceName));
			final String name = mapped == null || mapped.targetTable() == null ? sourceName : mapped.targetTable();
			final var mappedColumn = mapped == null || mapped.columns() == null ? null
					: mapped.columns().get(incremental.cursor());
			final String cursor = mappedColumn == null || mappedColumn.name() == null ? incremental.cursor()
					: mappedColumn.name();
			// The target schema of the job, or that of the connection; a qualifier of
			// the table names the source schema.
			final String schema = targetSchema != null ? targetSchema : target.getSchema();
			final String[] found = find(target, schema, name, cursor);
			if (found == null)
				continue;
			final Object max;
			try (var statement = target.createStatement();
					var rows = statement.executeQuery("SELECT max(" + dialect.quote(found[2]) + ") FROM "
							+ dialect.quote(found[0]) + "." + dialect.quote(found[1]))) {
				rows.next();
				max = rows.getObject(1);
			}
			if (max != null)
				bounds.put(table, lowerBound(max, incremental.lookback(), table));
		}
		return bounds;
	}

	/**
	 * Schema, table and cursor column as the target names them, or null without the
	 * table.
	 */
	private static String[] find(final Connection target, final String schema, final String table, final String cursor)
			throws SQLException {
		final var metadata = target.getMetaData();
		for (final String candidate : List.of(table, table.toUpperCase(Locale.ROOT), table.toLowerCase(Locale.ROOT)))
			for (final String schemaName : schema == null ? java.util.Collections.<String>singletonList(null)
					: List.of(schema, schema.toUpperCase(Locale.ROOT), schema.toLowerCase(Locale.ROOT)))
				try (var tables = metadata.getTables(target.getCatalog(), schemaName, candidate, null)) {
					while (tables.next()) {
						if (!candidate.equals(tables.getString("TABLE_NAME")))
							continue;
						final String foundSchema = tables.getString("TABLE_SCHEM");
						try (var columns = metadata.getColumns(target.getCatalog(), foundSchema, candidate, null)) {
							while (columns.next())
								if (columns.getString("COLUMN_NAME").equalsIgnoreCase(cursor))
									return new String[] { foundSchema, candidate, columns.getString("COLUMN_NAME") };
						}
						throw new IllegalArgumentException(
								"The target table " + table + " has no cursor column " + cursor + ".");
					}
				}
		return null;
	}

	/**
	 * The largest target value minus the lookback, as text that the column
	 * converters read.
	 */
	static String lowerBound(final Object max, final String lookback, final String table) {
		final boolean duration = lookback != null && (lookback.startsWith("P") || lookback.startsWith("p"));
		final boolean number = lookback != null && !duration;
		if (max instanceof Number value) {
			if (duration)
				throw new IllegalArgumentException(
						"The cursor of " + table + " is numeric; its lookback must be a number, not a duration.");
			final BigDecimal bound = new BigDecimal(value.toString());
			return (number ? bound.subtract(new BigDecimal(lookback)) : bound).toPlainString();
		}
		if (number)
			throw new IllegalArgumentException("The cursor of " + table
					+ " is a date or time; its lookback must be an ISO-8601 duration such as PT10M.");
		final Duration back = duration ? Duration.parse(lookback) : Duration.ZERO;
		if (max instanceof java.sql.Timestamp value)
			return value.toLocalDateTime().minus(back).format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
		if (max instanceof LocalDateTime value)
			return value.minus(back).format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
		if (max instanceof OffsetDateTime value)
			return value.minus(back).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
		if (max instanceof java.time.ZonedDateTime value)
			return value.toOffsetDateTime().minus(back).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
		if (max instanceof java.time.Instant value)
			return value.minus(back).atOffset(java.time.ZoneOffset.UTC).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
		final LocalDate date = max instanceof java.sql.Date value ? value.toLocalDate()
				: max instanceof LocalDate value ? value : null;
		if (date != null) {
			// Whole days, rounded up, so that the window never starts later.
			final long days = (back.toSeconds() + 86_399) / 86_400;
			return date.minusDays(days).format(DateTimeFormatter.ISO_LOCAL_DATE);
		}
		throw new IllegalArgumentException("The cursor of " + table + " must be a number, date or date-time column,"
				+ " not " + max.getClass().getName() + ".");
	}

	/** One line per task for the review: what the run deletes and copies again. */
	static List<String> describe(final TransferJobConfiguration configuration, final Map<String, String> bounds) {
		final List<String> lines = new ArrayList<>();
		for (final String table : configuration.tables()) {
			final var incremental = configuration.incrementalFor(table);
			final String bound = bounds.get(table);
			lines.add("INCREMENTAL " + table + ": " + (bound != null
					? "rows with " + incremental.cursor() + " >= " + bound
							+ " are deleted from the target and copied again"
					: incremental == null
							? "no cursor; the whole table is deleted from the target and copied again, which also"
									+ " removes rows deleted from the source"
							: "the target holds no rows; the whole table is copied"));
		}
		return lines;
	}
}
