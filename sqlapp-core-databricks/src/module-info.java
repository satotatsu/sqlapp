/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
module com.sqlapp.core.databricks {
	requires java.xml;
	requires java.sql;
	requires com.sqlapp.core;

	exports com.sqlapp.data.db.dialect.databricks;
	exports com.sqlapp.data.db.dialect.databricks.bulk;
	exports com.sqlapp.data.db.dialect.databricks.metadata;
	exports com.sqlapp.data.db.dialect.databricks.resolver;
	exports com.sqlapp.data.db.dialect.databricks.util;
	exports com.sqlapp.data.db.dialect.databricks.sql to com.sqlapp.core;
	provides com.sqlapp.data.db.dialect.resolver.ProductNameDialectResolver with
		com.sqlapp.data.db.dialect.databricks.resolver.DatabricksDialectResolver;
	provides com.sqlapp.jdbc.bulk.BulkInsertProvider with
		com.sqlapp.data.db.dialect.databricks.bulk.DatabricksBulkInsertProvider;
	provides com.sqlapp.jdbc.bulk.BulkUpsertProvider with
		com.sqlapp.data.db.dialect.databricks.bulk.DatabricksBulkUpsertProvider;
}
