/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.sql;

import com.sqlapp.data.db.sql.AbstractCreateSchemaFactory;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksSqlBuilder;
import com.sqlapp.data.schemas.Schema;

/**
 * Uses shared schema traversal so nested objects retain the same validation.
 */
public class DatabricksCreateSchemaFactory extends AbstractCreateSchemaFactory<DatabricksSqlBuilder> {
	@Override
	protected void initialize() {
		super.initialize();
		var order = new java.util.ArrayList<>(getCreateCollectionOrder());
		getCreateCollectionOrder().clear();
		addCollectionOrder("tables");
		addCollectionOrder("functions");
		addCollectionOrder("views");
		addCollectionOrder("mviews");
		for (String name : order)
			addCollectionOrder(name);
	}

	@Override
	protected void addCreateObject(Schema schema, DatabricksSqlBuilder builder) {
		if (!schema.getSpecifics().isEmpty())
			throw new UnsupportedOperationException("Native schema options require explicit Databricks SQL");
		builder.create().schema().ifNotExists(getOptions().isCreateIfNotExists()).space().name(schema);
		if (schema.getRemarks() != null)
			builder.space()._add("COMMENT ").sqlChar(schema.getRemarks());
	}
}
