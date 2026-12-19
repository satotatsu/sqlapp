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

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.IdentityGenerationType;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.AbstractSqlBuilder;
import com.sqlapp.util.CommonUtils;

/**
 * INSERT生成クラス
 * 
 * @author satoh
 * 
 */
public abstract class AbstractInsertFactory<S extends AbstractSqlBuilder<?>> extends AbstractTableFactory<S> {

	@Override
	public List<SqlOperation> createSql(final Table table) {
		final List<SqlOperation> sqlList = list();
		final S builder = createSqlBuilder();
		final SqlSignature sqlSignature = createSqlSignature(table);
		final List<Column> list = addInsertIntoTable(table, builder);
		builder.lineBreak();
		builder.brackets(true, () -> {
			int i = 0;
			for (final Column column : list) {
				final String def = this.getValueDefinitionForInsert(column, sqlSignature);
				builder.lineBreak(i > 0);
				builder.comma(i > 0).space(2, i == 0);
				builder._add(def);
				i++;
			}
		});
		addInsertAfter(table, builder);
		addSql(sqlList, builder, getSqlType(), table);
		return sqlList;
	}

	protected SqlType getSqlType() {
		return SqlType.INSERT;
	}

	protected void addInsertAfter(final Table table, final S builder) {
	}

	protected List<Column> addInsertIntoTable(final Table obj, final S builder) {
		return addInsertIntoTable(obj, createSqlSignature(obj), builder);
	}

	protected List<Column> addInsertIntoTable(final Table obj, final SqlSignature sqlSignature, final S builder) {
		final List<Column> list = CommonUtils.list();
		addInsertInto(builder);
		builder.name(obj, this.getOptions().isDecorateSchemaName());
		this.addTableComment(obj, builder);
		builder.lineBreak();
		builder.brackets(() -> {
			builder.indent(() -> {
				int i = 0;
				for (final Column column : obj.getColumns()) {
					if (!isInsertable(column)) {
						continue;
					}
					if (this.isFormulaColumn(column)) {
						continue;
					}
					if (this.isAutoIncrementColumn(column)) {
						final Dialect dialect = builder.getDialect();
						final String identityDefault = dialect.getIdentityInsertDefaultValue(column);
						if (CommonUtils.isEmpty(identityDefault)
								&& column.getIdentityGenerationType() == IdentityGenerationType.Always
								&& sqlSignature.hasNonNullValue(column)) {
							throw new IllegalArgumentException("Identity column '" + column.getName()
									+ "' is GENERATED ALWAYS and does not accept explicit values.");
						}
						if (!CommonUtils.isEmpty(identityDefault)) {
							builder.lineBreak();
							builder.comma(i > 0).space(2, i == 0);
							builder.name(column);
							final String comment = this.getTableOptions().getInsertColumnComment().apply(column);
							if (!CommonUtils.isEmpty(comment) && !CommonUtils.eqIgnoreCase(comment, column.getName())) {
								builder.space().addComment(comment);
							}
							list.add(column);
							i++;
						}
					} else {
						builder.lineBreak();
						builder.comma(i > 0).space(2, i == 0);
						builder.name(column);
						final String comment = this.getTableOptions().getInsertColumnComment().apply(column);
						if (!CommonUtils.isEmpty(comment) && !CommonUtils.eqIgnoreCase(comment, column.getName())) {
							builder.space().addComment(comment);
						}
						list.add(column);
						i++;
					}
				}
			});
			builder.lineBreak();
		});
		addValues(builder);
		return list;
	}

	protected void addInsertInto(final S builder) {
		builder.insert().into().space();
	}

	protected void addValues(final S builder) {
		builder.lineBreak().values();
	}
}
