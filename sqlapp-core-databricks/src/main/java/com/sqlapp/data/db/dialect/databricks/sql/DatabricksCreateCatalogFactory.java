/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.sql;

import java.util.ArrayList;
import java.util.List;
import com.sqlapp.data.db.sql.*;
import com.sqlapp.data.schemas.Catalog;

/** Creates a regular managed catalog, then delegates shared child traversal. */
public class DatabricksCreateCatalogFactory extends CreateCatalogFactory {
	@Override
	public List<SqlOperation> createSql(Catalog catalog) {
		if (!catalog.getSpecifics().isEmpty())
			throw new UnsupportedOperationException("Native catalog options require explicit Databricks SQL");
		var builder = createSqlBuilder();
		builder._add("CREATE CATALOG").ifNotExists(getOptions().isCreateIfNotExists()).space().name(catalog.getName());
		if (catalog.getRemarks() != null)
			builder.space()._add("COMMENT ").sqlChar(catalog.getRemarks());
		List<SqlOperation> result = new ArrayList<>();
		result.add(createOperation(builder.toString(), SqlType.CREATE, catalog));
		result.addAll(super.createSql(catalog));
		return result;
	}
}
