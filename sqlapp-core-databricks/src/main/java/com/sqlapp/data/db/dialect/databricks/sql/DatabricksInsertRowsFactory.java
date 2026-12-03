/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.sql;

import java.util.List;
import com.sqlapp.data.db.sql.*;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.util.AbstractSqlBuilder;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksJsonHandler;

/**
 * Uses SELECT projections when temporal conversion cannot run inside VALUES.
 */
public class DatabricksInsertRowsFactory extends InsertRowsFactory {
	@Override
	public List<SqlOperation> createSql(Table table) {
		DatabricksDmlSupport.validate(table, getDialect());
		if (table.getColumns().stream().anyMatch(DatabricksJsonHandler::requiresJsonConversion)) {
			var result = new java.util.ArrayList<SqlOperation>();
			var builder = createSqlBuilder();
			var signature = createSqlSignature(table);
			var columns = addInsertIntoTable(table, signature, builder);
			builder.lineBreak().select();
			for (int i = 0; i < columns.size(); i++) {
				Column column = columns.get(i);
				String source = "_sqlapp_source._sqlapp_c" + i;
				builder.comma(i > 0).space()
						._add(DatabricksJsonHandler.requiresJsonConversion(column)
								? DatabricksJsonHandler.restoreJsonTypes(source, column)
								: source);
			}
			builder.lineBreak()._add("FROM (/*VALUES*/ VALUES (");
			for (int i = 0; i < columns.size(); i++) {
				Column column = columns.get(i);
				if (DatabricksJsonHandler.requiresJsonConversion(column)) {
					// JDBC binds retain the original column; the JSON parser uses STRING
					// leaves/keys.
					column = column.clone();
					column.setDataTypeName(DatabricksJsonHandler.jsonSchema(columns.get(i)));
				}
				builder.comma(i > 0)._add(getValueDefinitionForInsert(column, signature));
			}
			builder._add(") /*END*/) AS _sqlapp_source(");
			for (int i = 0; i < columns.size(); i++)
				builder.comma(i > 0)._add("_sqlapp_c" + i);
			builder._add(")");
			addSql(result, builder, SqlType.INSERT_ROWS, table);
			return result;
		}
		return super.createSql(table);
	}

	@Override
	protected List<Column> addInsertIntoTable(Table table, SqlSignature signature, AbstractSqlBuilder<?> builder) {
		var columns = super.addInsertIntoTable(table, signature, builder);
		if (table.getColumns().stream().noneMatch(DatabricksJsonHandler::requiresJsonConversion))
			super.addValues(builder);
		return columns;
	}

	@Override
	protected void addValues(AbstractSqlBuilder<?> builder) {
	}
}
