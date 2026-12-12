/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.transfer;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;

/**
 * Empty strings copied to a product that stores {@code ''} as NULL (Oracle).
 * The review counts them in the source: in a NOT NULL column the copy fails
 * (ORA-01400); in a nullable one the copy writes NULL, what Oracle stores, so
 * verification treats {@code ''} and NULL as equal there. Without this the copy
 * failed, or verification reported a mismatch, with no hint of the cause.
 */
final class TransferEmptyStrings {
	static final String CODE = "[DATA_EMPTY_STRING]";

	private TransferEmptyStrings() {
	}

	/**
	 * Warnings for one table, and the conversions that write its empty strings as
	 * NULL.
	 */
	record Result(List<String> warnings, Map<String, String> conversions) {
	}

	/**
	 * Writes an empty string as NULL, so verification compares what Oracle stores.
	 */
	static final String TO_NULL = "value == '' ? null : value";

	/**
	 * Counts the empty strings of each transferred variable-length character column
	 * of the source table. Fixed-length CHAR columns are left out: they are read
	 * padded. A nullable column with empty strings gets a conversion to NULL, so
	 * the copy writes what Oracle stores and verification treats {@code ''} and
	 * NULL as equal; a NOT NULL one is reported under the compatibility policy,
	 * because Oracle rejects the rows. Primary key columns and columns that already
	 * have a conversion are reported but not converted.
	 *
	 * @param converted source columns that already have a conversion
	 */
	static Result review(final Connection source, final Dialect sourceDialect, final Dialect targetDialect,
			final Table table, final java.util.Collection<String> converted,
			final TransferJobConfiguration.CompatibilityPolicy policy) {
		if (!targetDialect.getDefaultExpressionSupport().emptyStringIsNull()
				|| sourceDialect.getDefaultExpressionSupport().emptyStringIsNull()) {
			return new Result(List.of(), Map.of());
		}
		final List<Column> columns = table.getColumns().stream().filter(TransferEmptyStrings::text).toList();
		if (columns.isEmpty()) {
			return new Result(List.of(), Map.of());
		}
		final var warnings = new ArrayList<String>();
		final var conversions = new LinkedHashMap<String, String>();
		final var key = table.getPrimaryKeyConstraint() == null ? java.util.Set.<String>of()
				: table.getPrimaryKeyConstraint().getColumns().stream().map(column -> column.getName())
						.collect(java.util.stream.Collectors.toSet());
		final var sql = new StringBuilder("SELECT ");
		for (int i = 0; i < columns.size(); i++) {
			sql.append(i == 0 ? "" : ", ").append("SUM(CASE WHEN ").append(empty(sourceDialect, columns.get(i)))
					.append(" THEN 1 ELSE 0 END)");
		}
		sql.append(" FROM ");
		if (table.getSchemaName() != null && !table.getSchemaName().isEmpty()) {
			sql.append(sourceDialect.quote(table.getSchemaName())).append('.');
		}
		sql.append(sourceDialect.quote(table.getName()));
		try (var statement = source.createStatement(); var rows = statement.executeQuery(sql.toString())) {
			if (!rows.next()) {
				return new Result(List.of(), Map.of());
			}
			for (int i = 0; i < columns.size(); i++) {
				final long count = rows.getLong(i + 1);
				if (count == 0) {
					continue;
				}
				final Column column = columns.get(i);
				final String label = CODE + " Table " + table.getName() + ", column " + column.getName() + ": " + count
						+ (count == 1 ? " row has" : " rows have") + " an empty string, which "
						+ targetDialect.getProductName() + " stores as NULL";
				if (column.isNotNull()) {
					TransferSchemaPreparation.compatibility(policy, warnings, label
							+ ". The column is NOT NULL, so the copy fails unless the target column allows NULL; replace the empty strings in the source or make the target column nullable.");
				} else if (key.contains(column.getName()) || converted.contains(column.getName())) {
					TransferSchemaPreparation.compatibility(policy, warnings, label
							+ ". The column is a key or already converted, so verification compares them with the source and reports the table as mismatched.");
				} else {
					conversions.put(column.getName(), TO_NULL);
					warnings.add(label
							+ ". The copy writes them as NULL and verification treats '' and NULL as equal for this column; check that applications read NULL as empty.");
				}
			}
		} catch (final java.sql.SQLException | RuntimeException failure) {
			if (failure instanceof TransferSchemaPreparation.ValidationException validation) {
				throw validation;
			}
			warnings.add(CODE + " Table " + table.getName() + ": empty strings could not be counted ("
					+ failure.getMessage() + "). " + targetDialect.getProductName()
					+ " stores them as NULL; check the character columns before copying.");
		}
		return new Result(warnings, conversions);
	}

	private static boolean text(final Column column) {
		final DataType type = column.getDataType();
		return type != null && type.isCharacter() && type != DataType.CHAR && type != DataType.NCHAR
				&& column.getFormula() == null;
	}

	/**
	 * An empty value; SQL Server ignores trailing spaces in {@code = ''} and LEN.
	 */
	private static String empty(final Dialect dialect, final Column column) {
		final String name = dialect.quote(column.getName());
		final String product = dialect.getProductName() == null ? ""
				: dialect.getProductName().toLowerCase(Locale.ROOT);
		if (product.contains("sql server")) {
			return "DATALENGTH(" + name + ") = 0";
		}
		if (product.contains("mysql") || product.contains("mariadb") || product.contains("postgres")) {
			return "CHAR_LENGTH(" + name + ") = 0";
		}
		return name + " = ''";
	}
}
