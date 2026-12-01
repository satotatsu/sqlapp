/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import com.sqlapp.data.db.sql.AbstractCreateNamedObjectFactory;
import com.sqlapp.data.schemas.Function;

/**
 * SQL UDFs are global lambda functions; executable UDFs require server
 * configuration.
 */
public class ClickHouseCreateFunctionFactory extends AbstractCreateNamedObjectFactory<Function, ClickHouseSqlBuilder> {
	@Override
	protected void addCreateObject(Function function, ClickHouseSqlBuilder builder) {
		if (function.getDefinition() != null && !function.getDefinition().isEmpty()) {
			builder._add(String.join(System.lineSeparator(), function.getDefinition()));
			return;
		}
		if (function.getStatement() == null || function.getStatement().isEmpty())
			throw new IllegalArgumentException(
					"ClickHouse SQL function requires a definition or lambda body: " + function.getName());
		builder._add("CREATE FUNCTION ").name(function.getName())._add(" AS (").setAppendAutoSpace(false);
		for (int i = 0; i < function.getArguments().size(); i++) {
			if (i > 0)
				builder._add(", ");
			builder.name(function.getArguments().get(i).getName());
		}
		builder._add(") -> ")._add(String.join(System.lineSeparator(), function.getStatement()));
	}
}
