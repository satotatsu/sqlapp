/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;
import com.sqlapp.jdbc.sql.ParameterDirection;

class ClickHouseFunctionAlterTest {
	@Test
	void replacesGlobalLambdaBodyThroughExplicitAndModifiedRoutes() {
		var before = function();
		var after = before.clone().setStatement("x * 2");
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		var diff = before.diff(after, new DefaultSchemaEqualsHandler());
		String expected = "CREATE OR REPLACE FUNCTION `f\\`name` AS (`x`) -> x * 2";
		assertEquals(expected, registry.createSql(diff, SqlType.ALTER).getFirst().getSqlText());
		assertEquals(expected, registry.createSql(diff).getFirst().getSqlText());
		assertTrue(registry.createSql(before.diff(before.clone(), new DefaultSchemaEqualsHandler()), SqlType.ALTER)
				.isEmpty());
	}

	@Test
	void schemaComposesBodyChanges() {
		var schema = new Schema("default");
		schema.setDialect(DialectHolder.defaultDialect);
		schema.getFunctions().add(function());
		var target = schema.clone();
		target.getFunctions().getFirst().setStatement("x * 3");
		assertEquals(1, DialectHolder.defaultDialect.createSqlFactoryRegistry()
				.createSql(schema.diff(target, new DefaultSchemaEqualsHandler())).size());
	}

	@Test
	void rejectsNamesDefinitionsAndUnmodeledChanges() {
		var before = function();
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		for (var target : java.util.List.of(before.clone().setName("different"),
				before.clone().setSchemaName("different"),
				before.clone().setDefinition("CREATE FUNCTION f AS x -> x+2"),
				before.clone().setRemarks("unsupported")))
			assertThrows(UnsupportedOperationException.class,
					() -> registry.createSql(before.diff(target, new DefaultSchemaEqualsHandler()), SqlType.ALTER));
		before.setDefinition("authoritative native CREATE");
		assertThrows(IllegalArgumentException.class,
				() -> registry.createSql(
						before.diff(before.clone().setStatement("x+2"), new DefaultSchemaEqualsHandler()),
						SqlType.ALTER));
	}

	@Test
	void addsRemovesAndRenamesNameOnlyArguments() {
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		var before = function();
		var after = before.clone().setStatement("x + y");
		after.getArguments().add(new NamedArgument("y"));
		assertTrue(registry.createSql(before.diff(after, new DefaultSchemaEqualsHandler())).getFirst().getSqlText()
				.contains("(`x`, `y`) -> x + y"));
		var renamed = after.clone();
		renamed.getArguments().clear();
		renamed.getArguments().add(new NamedArgument("z"));
		renamed.setStatement("z * 2");
		assertTrue(registry.createSql(after.diff(renamed, new DefaultSchemaEqualsHandler())).getFirst().getSqlText()
				.contains("(`z`) -> z * 2"));
		var zero = renamed.clone();
		zero.getArguments().clear();
		zero.setStatement("42");
		assertTrue(registry.createSql(renamed.diff(zero, new DefaultSchemaEqualsHandler())).getFirst().getSqlText()
				.contains("() -> 42"));
	}

	@Test
	void orderOnlyChangesAreDetectedByFunctionAndSchemaRoutes() {
		var schema = new Schema("default");
		schema.setDialect(DialectHolder.defaultDialect);
		var before = function().setStatement("x - y");
		before.getArguments().add(new NamedArgument("y"));
		schema.getFunctions().add(before);
		var target = schema.clone();
		var after = target.getFunctions().getFirst();
		after.getArguments().clear();
		after.getArguments().add(new NamedArgument("y"));
		after.getArguments().add(new NamedArgument("x"));
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		assertTrue(registry.createSql(before.diff(after, new DefaultSchemaEqualsHandler())).getFirst().getSqlText()
				.contains("(`y`, `x`) -> x - y"));
		assertEquals(1, registry.createSql(schema.diff(target, new DefaultSchemaEqualsHandler())).size());
		assertTrue(registry.createSql(schema.diff(schema.clone(), new DefaultSchemaEqualsHandler())).isEmpty());
	}

	@Test
	void unsupportedArgumentSemanticsFailForCreateAndAlter() {
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		var before = function();
		for (var argument : java.util.List.of(
				new NamedArgument("x").setDataType(com.sqlapp.data.db.datatype.DataType.INT),
				new NamedArgument("x").setDefaultValue("1"),
				new NamedArgument("x").setDirection(ParameterDirection.Output),
				new NamedArgument("x").setNullable(false), new NamedArgument("x").setReadonly(true))) {
			var after = before.clone().setStatement("x*2");
			after.getArguments().clear();
			after.getArguments().add(argument);
			assertThrows(UnsupportedOperationException.class, () -> registry.createSql(after, SqlType.CREATE));
			assertThrows(UnsupportedOperationException.class,
					() -> registry.createSql(before.diff(after, new DefaultSchemaEqualsHandler()), SqlType.ALTER));
		}
	}

	@Test
	void blankBodiesFailForCreateAndAlter() {
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		var before = function();
		for (String body : java.util.List.of("", " \n\t")) {
			var after = before.clone().setStatement(body);
			assertThrows(IllegalArgumentException.class, () -> registry.createSql(after, SqlType.CREATE));
			assertThrows(IllegalArgumentException.class,
					() -> registry.createSql(before.diff(after, new DefaultSchemaEqualsHandler()), SqlType.ALTER));
		}
	}

	private Function function() {
		var function = new Function("f`name").setSchemaName("default").setStatement("x + 1");
		function.getArguments().add(new NamedArgument("x"));
		return function;
	}
}
