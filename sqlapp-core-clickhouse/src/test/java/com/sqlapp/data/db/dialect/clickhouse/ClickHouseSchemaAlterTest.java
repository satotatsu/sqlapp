/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class ClickHouseSchemaAlterTest {
	@Test
	void schemaChangesComposeExistingGeneratorsAndModifiedRoutes() {
		var before = schema();
		var after = before.clone();
		after.getTables().get("events").getIndexes().getFirst().getSpecifics().put("clickhouse.granularity", "2");
		after.getViews().getFirst().setRemarks("updated");
		after.getProjections().getFirst().setStatement("SELECT id ORDER BY id DESC");
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		var diff = before.diff(after, new DefaultSchemaEqualsHandler());
		var sql = registry.createSql(diff);
		assertEquals(5, sql.size(), sql.toString());
		assertEquals(sql.stream().map(op -> op.getSqlText()).toList(),
				registry.createSql(diff, SqlType.ALTER).stream().map(op -> op.getSqlText()).toList());
		assertTrue(sql.getFirst().getSqlText().contains("DROP INDEX"));
		assertTrue(sql.getLast().getSqlText().contains("ORDER BY id DESC"));
		var originalIndex = before.getTables().getFirst().getIndexes().getFirst();
		var changedIndex = originalIndex.clone().setStatement("id+1");
		assertEquals(2, registry.createSql(originalIndex.diff(changedIndex, new DefaultSchemaEqualsHandler())).size());
	}

	@Test
	void unsupportedChangesRejectTheWholeSchemaPlan() {
		var before = schema();
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		var after = before.clone();
		after.getTables().getFirst().setRemarks("valid");
		after.getViews().getFirst().setDefinition("different complete CREATE");
		var mixed = after;
		assertThrows(UnsupportedOperationException.class,
				() -> registry.createSql(before.diff(mixed, new DefaultSchemaEqualsHandler())));
		after = before.clone();
		after.getTables().add(new Table("added"));
		var added = after;
		assertThrows(IllegalArgumentException.class,
				() -> registry.createSql(before.diff(added, new DefaultSchemaEqualsHandler())));
		after = before.clone();
		after.getTables().remove("events");
		var removed = after;
		assertThrows(UnsupportedOperationException.class,
				() -> registry.createSql(before.diff(removed, new DefaultSchemaEqualsHandler())));
		after = before.clone();
		after.getTables().get("projected").setRemarks("changed");
		after.getProjections().getFirst().setStatement("SELECT id ORDER BY id DESC");
		var coupled = after;
		assertThrows(UnsupportedOperationException.class,
				() -> registry.createSql(before.diff(coupled, new DefaultSchemaEqualsHandler())));
		assertThrows(UnsupportedOperationException.class,
				() -> registry.createSql(before.diff(before.clone().setName("other"), new DefaultSchemaEqualsHandler()),
						SqlType.ALTER));
		assertTrue(registry.createSql(before.diff(before.clone(), new DefaultSchemaEqualsHandler()), SqlType.ALTER)
				.isEmpty());
	}

	private Schema schema() {
		var schema = new Schema("db");
		schema.setDialect(DialectHolder.defaultDialect);
		for (String name : java.util.List.of("events", "projected")) {
			var table = new Table(name);
			table.getColumns().add(new Column("id").setDataType(DataType.INT).setNullable(false));
			schema.getTables().add(table);
		}
		var index = new Index("by_id").setStatement("id");
		index.getSpecifics().put("clickhouse.type", "minmax");
		schema.getTables().getFirst().getIndexes().add(index);
		schema.getViews().add(new View("v").setDefinition("CREATE VIEW db.v AS SELECT id FROM db.events"));
		var projection = new Projection("projected/by_id").setTableName("projected").setTableSchemaName("db")
				.setStatement("SELECT id ORDER BY id");
		projection.getSpecifics().put("clickhouse.name", "by_id");
		schema.getProjections().add(projection);
		return schema;
	}

	@Test
	void nativeScalarTypesRemainUnchangedInAClonedSchema() {
		var schema = new Schema("db");
		schema.setDialect(DialectHolder.defaultDialect);
		var table = new Table("events");
		schema.getTables().add(table);
		var column = new Column("id");
		DialectHolder.defaultDialect.setDbType("UInt64", null, null, column);
		table.getColumns().add(column);
		var copy = schema.clone().getTables().getFirst().getColumns().getFirst();
		assertEquals(column.getDataTypeName(), copy.getDataTypeName());
		assertEquals(column.getDataType(), copy.getDataType(), copy.toString());
	}
}
