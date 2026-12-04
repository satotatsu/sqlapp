/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import com.sqlapp.data.db.sql.AbstractCreateNamedObjectFactory;
import com.sqlapp.data.schemas.Function;
import com.sqlapp.data.schemas.NamedArgument;
import com.sqlapp.data.schemas.SchemaUtils;
import java.util.Objects;
import java.util.HashSet;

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
		addModeledFunction(function, builder, false);
	}

	protected void addModeledFunction(Function function, ClickHouseSqlBuilder builder, boolean replace) {
		if (function.getStatement() == null || function.getStatement().isEmpty()
				|| String.join(System.lineSeparator(), function.getStatement()).isBlank())
			throw new IllegalArgumentException(
					"ClickHouse SQL function requires a definition or lambda body: " + function.getName());
		var names = new HashSet<String>();
		for (var argument : function.getArguments()) {
			if (argument.getName() == null || argument.getName().isBlank() || !names.add(argument.getName()))
				throw new IllegalArgumentException("ClickHouse lambda argument names must be nonblank and unique");
			var plain = new NamedArgument(argument.getName()).setSchemaName(function.getSchemaName());
			for (var property : SchemaUtils.getAllSchemaProperties(NamedArgument.class))
				if (!property.getLabel().equals("ordinal")
						&& !Objects.equals(property.getValue(plain), property.getValue(argument)))
					throw new UnsupportedOperationException(
							"ClickHouse lambda arguments only support names; property " + property.getLabel());
		}
		builder._add(replace ? "CREATE OR REPLACE FUNCTION " : "CREATE FUNCTION ").name(function.getName())
				._add(" AS (").setAppendAutoSpace(false);
		for (int i = 0; i < function.getArguments().size(); i++) {
			if (i > 0)
				builder._add(", ");
			builder.name(function.getArguments().get(i).getName());
		}
		builder._add(") -> ")._add(String.join(System.lineSeparator(), function.getStatement()));
	}
}
