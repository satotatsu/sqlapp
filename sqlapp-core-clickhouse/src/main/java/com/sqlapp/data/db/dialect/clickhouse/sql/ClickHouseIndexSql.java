/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import java.math.BigInteger;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseTypes;
import com.sqlapp.data.schemas.Index;

final class ClickHouseIndexSql {
	private ClickHouseIndexSql() {
	}

	static void definition(Index index, ClickHouseSqlBuilder builder) {
		if (index.isUnique() || index.getWhere() != null || !index.getIncludes().isEmpty())
			throw new IllegalArgumentException(
					"ClickHouse skipping indexes do not support UNIQUE, WHERE or INCLUDE: " + index.getName());
		String type = index.getSpecifics().get("clickhouse.type");
		if (type == null || type.isBlank())
			throw new IllegalArgumentException("Specify clickhouse.type for skipping index " + index.getName());
		ClickHouseTypes.validate(type);
		String granularity = index.getSpecifics().getOrDefault("clickhouse.granularity", "1");
		if (!granularity.matches("[0-9]+") || new BigInteger(granularity).signum() <= 0)
			throw new IllegalArgumentException("clickhouse.granularity must be a positive integer: " + index.getName());
		builder._add("INDEX ").name(index.getName()).space();
		if (index.getStatement() != null && !index.getStatement().isEmpty()) {
			if (String.join("\n", index.getStatement()).isBlank())
				throw new IllegalArgumentException("Skipping index expression must not be blank: " + index.getName());
			builder._add(String.join("\n", index.getStatement()));
		} else if (!index.getColumns().isEmpty())
			builder._add("tuple(").names(index.getColumns())._add(")");
		else
			throw new IllegalArgumentException("Skipping index requires an expression or columns: " + index.getName());
		builder._add(" TYPE ")._add(type)._add(" GRANULARITY ")._add(granularity);
	}
}
