/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
module com.sqlapp.core.clickhouse {
	requires java.sql;
	requires java.xml;
	requires com.sqlapp.core;
	exports com.sqlapp.data.db.dialect.clickhouse;
	exports com.sqlapp.data.db.dialect.clickhouse.metadata;
	exports com.sqlapp.data.db.dialect.clickhouse.resolver;
	exports com.sqlapp.data.db.dialect.clickhouse.util;
	exports com.sqlapp.data.db.dialect.clickhouse.bulk;
	exports com.sqlapp.data.db.dialect.clickhouse.model;
	exports com.sqlapp.data.db.dialect.clickhouse.sql to com.sqlapp.core;
	provides com.sqlapp.data.db.dialect.resolver.ProductNameDialectResolver with
		com.sqlapp.data.db.dialect.clickhouse.resolver.ClickHouseDialectResolver;
	provides com.sqlapp.jdbc.bulk.BulkInsertProvider with
		com.sqlapp.data.db.dialect.clickhouse.bulk.ClickHouseBulkInsertProvider;
	provides com.sqlapp.jdbc.bulk.TablePublicationProvider with
		com.sqlapp.data.db.dialect.clickhouse.bulk.ClickHouseTablePublicationProvider;
	provides com.sqlapp.jdbc.bulk.MigrationModelExecutorProvider with
		com.sqlapp.data.db.dialect.clickhouse.model.ClickHouseMigrationModelExecutorProvider;
}
