/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import com.sqlapp.data.db.sql.AbstractSelectForAppFactory;
import com.sqlapp.data.parameter.ParameterDefinition;
import com.sqlapp.data.schemas.Table;

/**
 * Native paging avoids scrollable result sets, which ClickHouse JDBC does not
 * support.
 */
public class ClickHouseSelectForAppFactory extends AbstractSelectForAppFactory<ClickHouseSqlBuilder> {

	@Override
	protected void addOffsetRowsOnly(final Table table, final ClickHouseSqlBuilder builder) {
		final String count = ParameterDefinition.COUNTSQL_KEY_PARANETER_NAME;
		final String row = ParameterDefinition.ROW_KEY_PARANETER_NAME;
		final String offset = ParameterDefinition.OFFSET_KEY_PARANETER_NAME;
		builder.lineBreak()._add(toIfExpression("!" + count));
		builder.lineBreak()._add(toIfIsNotEmptyExpression(row));
		builder.lineBreak()._add("LIMIT /*" + row + "*/1");
		builder.lineBreak()._add(getEndIfExpression());
		builder.lineBreak()._add(toIfIsNotEmptyExpression(offset));
		builder.lineBreak()._add("OFFSET /*" + offset + "*/0");
		builder.lineBreak()._add(getEndIfExpression());
		builder.lineBreak()._add(getEndIfExpression());
	}
}
