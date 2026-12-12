/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.sql;

import static com.sqlapp.util.CommonUtils.list;

import java.util.List;

import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ColumnCollection;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.AbstractSqlBuilder;

/**
 * UPDATE TABLE生成クラス
 * 
 * @author satoh
 * 
 */
public abstract class AbstractUpdateFactory<S extends AbstractSqlBuilder<?>> extends AbstractTableFactory<S> {

	@Override
	public List<SqlOperation> createSql(final Table table) {
		final List<SqlOperation> sqlList = list();
		final S builder = createSqlBuilder();
		final SqlSignature sqlSignature = this.createSqlSignature(table);
		final ColumnSelectionStrategy columnSelectionStrategy = this.getTableOptions()
				.getUpdateKeyColumnsMatchingStrategy().apply(table);
		sqlSignature.setColumnSelectionStrategy(columnSelectionStrategy, requiresKeyColumns());
		addUpdateTable(table, sqlSignature, builder);
		addSql(sqlList, builder, getSqlType(), table);
		return sqlList;
	}

	protected abstract SqlType getSqlType();

	/** Whether this operation identifies rows through the selected key. */
	protected boolean requiresKeyColumns() {
		return true;
	}

	protected void addUpdateTable(final Table obj, SqlSignature sqlSignature, final S builder) {
		SqlSignature.ColumnsHolder keyColumnHolder = sqlSignature.getSelectedColumnsHolder();
		builder.update();
		builder.name(obj, this.getOptions().isDecorateSchemaName());
		this.addTableComment(obj, builder);
		builder.lineBreak().set();
		final ColumnCollection columns = obj.getColumns();
		final boolean[] first = new boolean[] { true };
		for (final Column column : columns) {
			if (keyColumnHolder.getKeyColumns().contains(column)) {
				continue;
			}
			if (!isUpdateable(column)) {
				continue;
			}
			final String def = this.getValueDefinitionForUpdate(column);
			builder.$if(def != null, () -> {
				builder.lineBreak();
				builder.comma(!first[0]);
				builder.name(column);
				this.addUpdateColumnComment(column, builder);
				builder.space().eq().space()._add(def);
				first[0] = false;
			});
		}
		if (first[0]) {
			throw new IllegalArgumentException("No updatable non-key columns for table " + obj.getName()
					+ "; include an updatable non-key column or skip UPDATE generation.");
		}
		addKeyColumnsCondition(obj, sqlSignature, builder);
		addUpdateAfter(obj, sqlSignature, builder);
	}

	protected void addUpdateAfter(final Table table, final SqlSignature sqlSignature, final S builder) {
	}

	protected void addKeyColumnsCondition(final Table table, SqlSignature sqlSignature, S builder) {
		addKeyColumnsCondition(table, sqlSignature, null, builder);
	}

}
