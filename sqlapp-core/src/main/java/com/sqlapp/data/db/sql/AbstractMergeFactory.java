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

import java.util.List;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.AbstractSqlBuilder;
import com.sqlapp.util.CommonUtils;

/**
 * MERGE生成クラス
 * 
 * @author satoh
 * 
 */
public abstract class AbstractMergeFactory<S extends AbstractSqlBuilder<?>> extends AbstractMergeTableFactory<S> {

	@Override
	protected SqlType getSqlType() {
		return SqlType.MERGE;
	}

	@Override
	protected void addUsing(final Table obj, final SqlSignature sqlSignature, String sourceTableAlias,
			final S builder) {
		List<Column> columns = CommonUtils.list();
		builder.using().space().brackets(true, () -> {
			int i = 0;
			final boolean supportValues = usesValuesSource();
			if (!supportValues) {
				builder.select();
			} else {
				builder.values();
				builder._add(" (");
				builder.appendIndent(1);
			}
			for (final Column column : obj.getColumns()) {
				if (this.isFormulaColumn(column)) {
					// 計算列(仮想列)は値を指定できないのでUSINGに含めない
					continue;
				}
				final String value = this.getValueDefinitionForMerge(column);
				final String type = CommonUtils.isEmpty(value) ? null : getSourceValueType(column);
				final String def = type == null ? value : "CAST(" + value + " AS " + type + ")";
				builder.lineBreak();
				builder.comma(i > 0).space(2, i == 0);
				builder._add(def);
				addUsingColumnNameAlias(column, builder);
				columns.add(column);
				i++;
			}
			if (!supportValues) {
				final String dummyTableName = this.getDialect().getSelectDummyTableName();
				if (!CommonUtils.isEmpty(dummyTableName)) {
					builder.lineBreak();
					builder.from().space()._add(dummyTableName);
				}
			} else {
				builder.appendIndent(-1);
				builder.lineBreak();
				builder._add(")");
			}
		});
		if (this.getDialect().supportsTableNameAlias()) {
			builder.lineBreak();
			builder.as();
			builder.space()._add(sourceTableAlias);
		} else {
			builder.space()._add(sourceTableAlias);
		}
		addUsingSourceColumns(obj, columns, builder);
	}

	/**
	 * Whether the source row is written as VALUES with a column list. Otherwise it
	 * is a SELECT whose columns have aliases.
	 */
	protected boolean usesValuesSource() {
		return this.getDialect().supportsValues();
	}

	/**
	 * Type that the value of a source column states, or null for the value alone.
	 * Override for a database that cannot derive the type of a parameter in the
	 * source row. An explicit cast can cut a long value silently, so check that a
	 * type with a length still rejects it.
	 */
	protected String getSourceValueType(final Column column) {
		return null;
	}

	/** The type in the DDL of the column, or null when it cannot be named alone. */
	protected final String getColumnType(final Column column) {
		final DataType dataType = column.getDataType();
		if (dataType == null || dataType == DataType.DOMAIN || column.getDomainName() != null
				|| column.getTypeStructure() != null || column.getArrayDimension() > 0
				|| dataType.isOther() && CommonUtils.isEmpty(column.getDataTypeName())) {
			return null;
		}
		final S builder = createSqlBuilder();
		builder.columnType(column.clone().setIdentity(false));
		final String definition = builder.toString().trim();
		return definition.isEmpty() ? null : definition;
	}

	protected void addUsingColumnNameAlias(Column column, final S builder) {
		if (!usesValuesSource()) {
			builder.as().name(column);
		}
	}

	protected void addUsingSourceColumns(final Table obj, List<Column> columns, final S builder) {
		if (!usesValuesSource()) {
			return;
		}
		builder.space().brackets(() -> {
			int i = 0;
			for (Column column : columns) {
				builder.comma(i > 0).space(i == 0);
				builder.name(column);
				i++;
			}
		});
	}
}
