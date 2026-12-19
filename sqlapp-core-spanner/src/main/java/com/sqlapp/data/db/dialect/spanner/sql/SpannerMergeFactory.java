/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.spanner.sql;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.sqlapp.data.db.dialect.spanner.util.SpannerSqlBuilder;
import com.sqlapp.data.db.sql.AbstractInsertFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlSignature;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.UniqueConstraint;

/**
 * Upsert of one row as INSERT OR UPDATE, because Spanner has no MERGE. It
 * matches the primary key only and writes the same values in both cases, so a
 * table that needs anything else is rejected.
 */
public class SpannerMergeFactory extends AbstractInsertFactory<SpannerSqlBuilder> {

	@Override
	protected SqlType getSqlType() {
		return SqlType.MERGE;
	}

	@Override
	public List<SqlOperation> createSql(final Table table) {
		final UniqueConstraint primaryKey = table.getPrimaryKeyConstraint();
		final SqlSignature signature = createSqlSignature(table);
		signature.setColumnSelectionStrategy(getTableOptions().getMergeKeyColumnsMatchingStrategy().apply(table));
		final Set<String> keys = names(signature.getSelectedColumnsHolder().getKeyColumns());
		if (primaryKey == null || primaryKey.getColumns().isEmpty() || !keys
				.equals(new HashSet<>(primaryKey.getColumns().stream().map(column -> column.getName()).toList()))) {
			throw new UnsupportedOperationException("Spanner INSERT OR UPDATE matches the primary key only; table "
					+ table.getName() + " uses " + keys);
		}
		for (final Column column : table.getColumns()) {
			if (keys.contains(column.getName())) {
				if (!isInsertable(column) || isFormulaColumn(column) || isAutoIncrementColumn(column)) {
					throw new UnsupportedOperationException("Spanner INSERT OR UPDATE requires insertable"
							+ " non-identity primary key columns; column " + table.getName() + "." + column.getName()
							+ " cannot be written");
				}
				continue;
			}
			if (isFormulaColumn(column)) {
				continue;
			}
			final boolean inserted = isInsertable(column) && !isAutoIncrementColumn(column);
			final boolean updated = isUpdateable(column);
			if (inserted != updated || inserted && isOptimisticLockColumn(column)) {
				throw new UnsupportedOperationException("Spanner INSERT OR UPDATE writes the same value on insert and"
						+ " update, which is wrong for column " + table.getName() + "." + column.getName());
			}
		}
		return super.createSql(table);
	}

	private static Set<String> names(final Iterable<Column> columns) {
		final Set<String> names = new HashSet<>();
		columns.forEach(column -> names.add(column.getName()));
		return names;
	}

	@Override
	protected void addInsertInto(final SpannerSqlBuilder builder) {
		builder._add("INSERT OR UPDATE INTO ");
	}
}
