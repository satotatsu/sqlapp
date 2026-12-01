/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.List;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import com.sqlapp.data.db.sql.SimpleSqlFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Projection;
import com.sqlapp.data.schemas.Table;

public class ClickHouseDropProjectionFactory extends SimpleSqlFactory<Projection, ClickHouseSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Projection projection) {
		if (projection.getTableName() == null)
			throw new IllegalArgumentException("ClickHouse projection requires source table");
		String schema = projection.getTableSchemaName() == null ? projection.getSchemaName()
				: projection.getTableSchemaName();
		var builder = createSqlBuilder()._add("ALTER TABLE ")
				.name(new Table(projection.getTableName()).setSchemaName(schema), getOptions().isDecorateSchemaName())
				._add(" DROP PROJECTION ")
				.name(projection.getSpecifics().getOrDefault("clickhouse.name", projection.getName()));
		return List.of(createOperation(builder.toString(), SqlType.DROP, projection));
	}
}
