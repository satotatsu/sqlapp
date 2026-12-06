/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.sql;

import java.util.List;
import com.sqlapp.data.db.sql.*;
import com.sqlapp.data.schemas.View;

/** A missing query/definition must not silently produce an empty operation. */
public class DatabricksCreateViewFactory extends CreateViewFactory {
	@Override
	public List<SqlOperation> createSql(View view) {
		if ((view.getDefinition() == null || view.getDefinition().isEmpty())
				&& (view.getStatement() == null || view.getStatement().isEmpty()))
			throw new IllegalArgumentException(
					"Databricks view requires a query or complete definition: " + view.getName());
		return super.createSql(view);
	}
}
