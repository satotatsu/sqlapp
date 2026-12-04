/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.sql;

import com.sqlapp.data.db.dialect.databricks.util.DatabricksSqlBuilder;
import com.sqlapp.data.db.sql.AbstractSelectForAppFactory;
import com.sqlapp.data.parameter.ParameterDefinition;
import com.sqlapp.data.schemas.Table;

/**
 * Native paging, retaining shared filtering, ordering and count-query
 * semantics.
 */
public class DatabricksSelectForAppFactory extends AbstractSelectForAppFactory<DatabricksSqlBuilder> {

	@Override
	protected void addOffsetRowsOnly(Table table, DatabricksSqlBuilder builder) {
		if (!(getDialect() instanceof com.sqlapp.data.db.dialect.databricks.Databricks11_3))
			throw new UnsupportedOperationException(
					"Databricks SELECT_FOR_APP paging requires Runtime 11.3+ or a compatible SQL Warehouse; use SELECT on 10.4");
		String count = ParameterDefinition.COUNTSQL_KEY_PARANETER_NAME;
		String rows = ParameterDefinition.ROW_KEY_PARANETER_NAME;
		String offset = ParameterDefinition.OFFSET_KEY_PARANETER_NAME;
		builder.lineBreak()._add(toIfExpression("!" + count));
		builder.lineBreak()._add(toIfIsNotEmptyExpression(rows));
		builder.lineBreak()._add("LIMIT /*" + rows + "*/1");
		builder.lineBreak()._add(getEndIfExpression());
		builder.lineBreak()._add(toIfIsNotEmptyExpression(offset));
		builder.lineBreak()._add("OFFSET /*" + offset + "*/0");
		builder.lineBreak()._add(getEndIfExpression());
		builder.lineBreak()._add(getEndIfExpression());
	}
}
