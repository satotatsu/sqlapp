/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.mysql.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import com.sqlapp.data.schemas.PartitioningType;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

/**
 * Tests for MySQL schema diff partition membership changes.
 */
class MySqlPartitionChangesTest {

	private static final Dialect DIALECT = DialectResolver.getInstance().getDialect("mysql", 8, 0, 19);

	private static Schema schema(String schemaName) {
		Schema schema = new Schema(schemaName);
		schema.setDialect(DIALECT);
		Table events = new Table("events");
		events.getColumns().add("id", c -> c.setDataType(DataType.INT).setNotNull(true));
		events.toPartitioning();
		events.getPartitioning().setPartitioningType(PartitioningType.Range);
		events.getPartitioning().getPartitioningColumns().add("id");
		schema.getTables().add(events);

		Table part = new Table("events_p1");
		part.getColumns().add("id", c -> c.setDataType(DataType.INT).setNotNull(true));
		part.setPartitionParent(new Table("events").setSchemaName(schemaName), null, "100");
		schema.getTables().add(part);
		return schema;
	}

	@Test
	void reportsDetachAsUnsupportedInSchemaDiff() {
		Schema original = schema("app");
		Schema target = schema("app");
		target.getTables().get("events_p1").setPartitionParent(null);

		UnsupportedOperationException ex = assertThrows(UnsupportedOperationException.class,
				() -> DIALECT.createSqlFactoryRegistry()
						.createSql(original.diff(target, new DefaultSchemaEqualsHandler().setComparePartitions(true))));
		String message = ex.getMessage();
		assertTrue(message.contains("UNSUPPORTED"), message);
		assertTrue(message.contains("DETACH PARTITION"), message);
		assertTrue(message.contains("app.events_p1"), message);
		assertTrue(message.contains("app.events -> (none)"), message);
	}

	@Test
	void reportsAttachAsUnsupportedInSchemaDiff() {
		Schema original = schema("app");
		original.getTables().get("events_p1").setPartitionParent(null);
		Schema target = schema("app");

		UnsupportedOperationException ex = assertThrows(UnsupportedOperationException.class,
				() -> DIALECT.createSqlFactoryRegistry()
						.createSql(original.diff(target, new DefaultSchemaEqualsHandler().setComparePartitions(true))));
		String message = ex.getMessage();
		assertTrue(message.contains("UNSUPPORTED"), message);
		assertTrue(message.contains("ATTACH PARTITION"), message);
		assertTrue(message.contains("app.events_p1"), message);
	}

	@Test
	void reportsUnsupportedInTableDiff() {
		Schema original = schema("app");
		Schema target = schema("app");
		target.getTables().get("events_p1").setPartitionParent(null);

		UnsupportedOperationException ex = assertThrows(UnsupportedOperationException.class,
				() -> DIALECT.createSqlFactoryRegistry()
						.createSql(original.getTables().get("events_p1").diff(target.getTables().get("events_p1"),
								new DefaultSchemaEqualsHandler().setComparePartitions(true))));
		assertTrue(ex.getMessage().contains("UNSUPPORTED"), ex.getMessage());
		assertTrue(ex.getMessage().contains("DETACH PARTITION"), ex.getMessage());
	}

	@Test
	void reportsUnsupportedAcrossSchemasInCatalogDiff() {
		Catalog original = new Catalog("db");
		Catalog target = new Catalog("db");
		original.setDialect(DIALECT);
		target.setDialect(DIALECT);
		original.getSchemas().add(schema("app1"));
		original.getSchemas().add(schema("app2"));
		target.getSchemas().add(schema("app1"));
		target.getSchemas().add(schema("app2"));
		target.getSchemas().get("app1").getTables().get("events_p1").setPartitionParent(null);
		target.getSchemas().get("app2").getTables().get("events_p1").setPartitionParent(null);

		UnsupportedOperationException ex = assertThrows(UnsupportedOperationException.class,
				() -> DIALECT.createSqlFactoryRegistry()
						.createSql(original.diff(target, new DefaultSchemaEqualsHandler().setComparePartitions(true))));
		assertTrue(ex.getMessage().contains("UNSUPPORTED"), ex.getMessage());
		assertTrue(ex.getMessage().contains("app1.events_p1"), ex.getMessage());
		assertTrue(ex.getMessage().contains("app2.events_p1"), ex.getMessage());
	}

	@Test
	void skipsUnsupportedChangesWithCommentWhenSkipPartitionChangesIsSet() {
		Schema original = schema("app");
		Schema target = schema("app");
		target.getTables().get("events_p1").setPartitionParent(null);
		target.getTables().get("events").getColumns().add("memo", c -> c.setDataType(DataType.VARCHAR).setLength(20));

		List<SqlOperation> operations = DIALECT.createSqlFactoryRegistry().createSql(original.diff(target,
				new DefaultSchemaEqualsHandler().setComparePartitions(true).setSkipPartitionChanges(true)));
		assertEquals(2, operations.size(), () -> operations.toString());
		assertEquals(SqlType.COMMENT, operations.get(0).getSqlType());
		assertTrue(operations.get(0).getSqlText().startsWith("-- UNSUPPORTED:"), operations.get(0).getSqlText());
		assertTrue(operations.get(0).getSqlText().contains("DETACH PARTITION"), operations.get(0).getSqlText());
		assertEquals(SqlType.ALTER, operations.get(1).getSqlType());
		assertTrue(operations.get(1).getSqlText().contains("ADD memo VARCHAR(20)"), operations.get(1).getSqlText());
	}

	@Test
	void leavesPartitionMembershipOutByDefault() {
		Schema original = schema("app");
		Schema target = schema("app");
		target.getTables().get("events_p1").setPartitionParent(null);
		target.getTables().get("events").getColumns().add("memo", c -> c.setDataType(DataType.VARCHAR).setLength(20));

		List<SqlOperation> operations = DIALECT.createSqlFactoryRegistry()
				.createSql(original.diff(target, new DefaultSchemaEqualsHandler()));
		assertEquals(1, operations.size(), () -> operations.toString());
		assertEquals(SqlType.ALTER, operations.get(0).getSqlType());
		assertTrue(operations.get(0).getSqlText().contains("ADD memo VARCHAR(20)"), operations.get(0).getSqlText());
	}
}
