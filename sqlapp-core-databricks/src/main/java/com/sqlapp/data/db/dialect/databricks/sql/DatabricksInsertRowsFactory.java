/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.sql;

import java.util.List;
import com.sqlapp.data.db.sql.*;
import com.sqlapp.data.schemas.Table;

/** Fails before generating SQL for values without a verified scalar mapping. */
public class DatabricksInsertRowsFactory extends InsertRowsFactory {
	@Override
	public List<SqlOperation> createSql(Table table) {
		DatabricksDmlSupport.validate(table, getDialect());
		return super.createSql(table);
	}
}
