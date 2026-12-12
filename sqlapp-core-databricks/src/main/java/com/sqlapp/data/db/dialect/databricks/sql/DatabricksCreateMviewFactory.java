package com.sqlapp.data.db.dialect.databricks.sql;

import java.util.List;
import com.sqlapp.data.db.sql.*;
import com.sqlapp.data.schemas.Mview;
import com.sqlapp.util.AbstractSqlBuilder;

public class DatabricksCreateMviewFactory extends SimpleSqlFactory<Mview, AbstractSqlBuilder<?>> {
	@Override
	public List<SqlOperation> createSql(Mview v) {
		if (v.getDefinition() == null || v.getDefinition().isEmpty())
			throw new IllegalArgumentException("Databricks materialized view requires a complete definition");
		return List.of(createOperation(String.join(System.lineSeparator(), v.getDefinition()), SqlType.CREATE, v));
	}
}
