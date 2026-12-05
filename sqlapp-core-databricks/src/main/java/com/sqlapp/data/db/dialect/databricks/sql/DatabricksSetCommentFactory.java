/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.sql;

import java.util.List;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksSqlBuilder;
import com.sqlapp.data.db.sql.*;
import com.sqlapp.data.schemas.*;

/**
 * COMMENT ON for relations and namespaces; column comments use baseline ALTER
 * syntax.
 */
public class DatabricksSetCommentFactory extends AbstractSqlFactory<DbCommonObject<?>, DatabricksSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(DbCommonObject<?> object) {
		if (!(object instanceof com.sqlapp.data.schemas.properties.NameProperty<?> named)
				|| !(object instanceof com.sqlapp.data.schemas.properties.RemarksProperty<?> remarked))
			throw new IllegalArgumentException("Comments require a named object with remarks");
		if (named.getName() == null || named.getName().isBlank())
			throw new IllegalArgumentException("Databricks comments require an object name");
		var builder = createSqlBuilder(getDialect());
		if (object instanceof Column column) {
			Table owner = column.getParent() == null ? null : column.getParent().getParent();
			if (owner instanceof View || owner instanceof Mview)
				throw new UnsupportedOperationException(
						"View/MV column comments require newer native COMMENT ON COLUMN syntax");
			if (column.getTableName() == null || column.getTableName().isBlank())
				throw new IllegalArgumentException("Column comments require a table name");
			builder._add("ALTER TABLE ")
					._add(getDialect().getObjectFullName(column.getCatalogName(), column.getSchemaName(),
							column.getTableName()))
					._add(" ALTER COLUMN ").name(column.getName())._add(" COMMENT ")
					.sqlChar(remarked.getRemarks() == null ? "" : remarked.getRemarks());
		} else {
			builder._add("COMMENT ON ");
			if (object instanceof Schema schema) {
				builder._add("SCHEMA ")._add(getDialect().getObjectFullName(schema.getCatalogName(), schema.getName()));
			} else if (object instanceof Catalog) {
				builder._add("CATALOG ").name(named.getName());
			} else if (object instanceof View view) {
				builder._add("TABLE ").name(view, getOptions().isDecorateSchemaName());
			} else if (object instanceof Table table && !(object instanceof Mview)) {
				builder._add("TABLE ").name(table, getOptions().isDecorateSchemaName());
			} else {
				throw new UnsupportedOperationException(
						"No baseline Databricks comment syntax for " + object.getClass().getSimpleName());
			}
			builder._add(" IS ");
			if (remarked.getRemarks() == null)
				builder._add("NULL");
			else
				builder.sqlChar(remarked.getRemarks());
		}
		return List.of(new SqlOperation(builder.toString(), SqlType.SET_COMMENT, object));
	}
}
