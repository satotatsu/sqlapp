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

import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.AbstractSqlBuilder;

/**
 * DELETE TABLE生成クラス
 * 
 * @author satoh
 * 
 */
public abstract class AbstractDeleteTableFactory<S extends AbstractSqlBuilder<?>> extends AbstractTableFactory<S> {

	@Override
	public List<SqlOperation> createSql(final Table table) {
		final List<SqlOperation> sqlList = list();
		final S builder = createSqlBuilder();
		final SqlSignature sqlSignature = this.createSqlSignature(table);
		final ColumnSelectionStrategy columnSelectionStrategy = this.getTableOptions()
				.getDeleteKeyColumnsMatchingStrategy().apply(table);
		sqlSignature.setColumnSelectionStrategy(columnSelectionStrategy, requiresKeyColumns());
		addDeleteFromTable(table, sqlSignature, builder);
		addSql(sqlList, builder, getSqlType(), table);
		return sqlList;
	}

	protected abstract SqlType getSqlType();

	/** Whether this operation identifies rows through the selected key. */
	protected boolean requiresKeyColumns() {
		return true;
	}

	protected void addDeleteFromTable(final Table table, final SqlSignature sqlSignature, final S builder) {
		builder.delete().from();
		builder.name(table, this.getOptions().isDecorateSchemaName());
		this.addTableComment(table, builder);
		if (addWhereBeforeConditions()) {
			builder.lineBreak().where().true_();
		}
		addDeleteConditionColumns(table, sqlSignature, builder);
		addDeleteAfter(table, sqlSignature, builder);
	}

	protected void addDeleteAfter(final Table table, final SqlSignature sqlSignature, final S builder) {
	}

	protected boolean addWhereBeforeConditions() {
		return true;
	}

	protected abstract void addDeleteConditionColumns(final Table table, final SqlSignature sqlSignature, S builder);
}
