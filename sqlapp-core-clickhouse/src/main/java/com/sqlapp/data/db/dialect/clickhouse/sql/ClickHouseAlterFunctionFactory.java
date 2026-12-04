/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.List;
import java.util.Objects;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.DbObjectDifference;
import com.sqlapp.data.schemas.Function;

/**
 * Replaces a modeled global SQL lambda UDF, including its ordered arguments.
 */
public class ClickHouseAlterFunctionFactory extends ClickHouseCreateFunctionFactory {
	@Override
	public List<SqlOperation> createSql(Function function) {
		throw new IllegalArgumentException("ClickHouse function ALTER requires an original/target Schema difference");
	}

	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		var original = difference.getOriginal(Function.class);
		var target = difference.getTarget(Function.class);
		if (!Objects.equals(original.getName(), target.getName())
				|| !Objects.equals(original.getSchemaName(), target.getSchemaName()))
			throw new UnsupportedOperationException("ClickHouse function ALTER cannot rename or move a function");
		var changes = difference.toDifference().getChangedProperties(getDialect());
		boolean reordered = !original.getArguments().stream().map(argument -> argument.getName()).toList()
				.equals(target.getArguments().stream().map(argument -> argument.getName()).toList());
		if (changes.isEmpty() && !reordered)
			return List.of();
		for (String property : changes.keySet())
			if (!property.equals("statement") && !property.equals("arguments"))
				throw new UnsupportedOperationException(
						"ClickHouse function ALTER only supports lambda arguments/body; changed property " + property);
		if ((original.getDefinition() != null && !original.getDefinition().isEmpty())
				|| (target.getDefinition() != null && !target.getDefinition().isEmpty()))
			throw new IllegalArgumentException(
					"Clear complete function definitions and model the lambda arguments/body before ALTER");
		var builder = createSqlBuilder();
		addModeledFunction(target, builder, true);
		return List.of(createOperation(builder.toString(), SqlType.ALTER, original, target));
	}
}
