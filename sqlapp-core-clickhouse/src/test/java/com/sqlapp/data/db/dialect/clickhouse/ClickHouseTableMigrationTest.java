/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.TableMigration;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.db.sql.SqlType;

class ClickHouseTableMigrationTest {
	private final ClickHouse dialect = (ClickHouse) DialectHolder.defaultDialect;
	private Table table() {
		var table = new Table("orders").setSchemaName("public");
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true).setIdentity(true));
		table.getColumns().add(new Column("amount").setDataType(DataType.INT));
		table.setPrimaryKey("pk_orders",table.getColumns().get("id"));
		return table;
	}
	private TableMigration.Result convert(Table source, Map<String,String> settings) {
		return TableMigration.convert(source,source.clone().setSchemaName("target"),null,dialect,settings);
	}
	@Test void convertsPrimaryAndIdentityWithoutChangingSource() throws Exception {
		var source=table(); String xml=source.asXml();
		var result=convert(source,Map.of());
		assertEquals(xml,source.asXml());
		assertEquals("(`id`)",result.candidate().getSpecifics().get("clickhouse.order_by"));
		assertNull(result.candidate().getPrimaryKeyConstraint());
		assertFalse(result.candidate().getColumns().get("id").isIdentity());
		assertEquals(Set.of("CHMIG001","CHMIG002","CHMIG011"),result.diagnostics().stream().map(d->d.ruleId()).collect(java.util.stream.Collectors.toSet()));
		assertEquals(result.diagnostics().get(0).conversionId(),result.diagnostics().get(1).conversionId());
		assertTrue(dialect.createSqlFactoryRegistry().createSql(result.candidate(),SqlType.CREATE).getFirst().getSqlText().contains("ORDER BY (`id`)"));
		assertEquals(result.candidate().asXml(),SchemaUtils.readXml(new java.io.StringReader(result.candidate().asXml())).asXml());
	}
	@Test void nullableKeyFallsBackAndOrdinaryCreateStaysStrict() {
		var source=table();source.getColumns().get("id").setNullable(true);
		var result=convert(source,Map.of());
		assertEquals("tuple()",result.candidate().getSpecifics().get("clickhouse.order_by"));
		assertTrue(result.diagnostics().stream().anyMatch(d->d.ruleId().equals("CHMIG003")));
		assertFalse(result.candidate().getSpecifics().containsKey("clickhouse.settings"));
		assertThrows(IllegalArgumentException.class,()->dialect.createSqlFactoryRegistry().createSql(source,SqlType.CREATE));
	}
	@Test void skipsOnlyPlainNonuniqueIndexesAndRejectsInvalidSettings() {
		var source=table();
		var index=new Index("ix");index.getColumns().add(source.getColumns().get("amount"));source.getIndexes().add(index);
		var unique=new Index("ux").setUnique(true);unique.getColumns().add(source.getColumns().get("id"));source.getIndexes().add(unique);
		assertTrue(convert(source,Map.of()).candidate().getIndexes().isEmpty());
		var result=convert(source,Map.of("indexMode","SKIP_INDEX","indexType","minmax","orderBy","amount","partitionBy","amount % 2"));
		assertEquals(1,result.candidate().getIndexes().size());
		assertTrue(result.diagnostics().stream().anyMatch(d->d.ruleId().equals("CHMIG004")));
		assertTrue(result.diagnostics().stream().anyMatch(d->d.staticCheck()==TableMigration.Check.INDETERMINATE));
		assertThrows(IllegalArgumentException.class,()->convert(source,Map.of("orderBy","id + 1")));
		assertThrows(IllegalArgumentException.class,()->convert(source,Map.of("orderBy","missing")));
		assertThrows(IllegalArgumentException.class,()->convert(source,Map.of("partitionBy","id;DROP TABLE orders")));
	}
	@Test void preservesChecksReportsPartitionsAndKeepsNativeDefinitions() {
		var source=table();source.setPartitioning(new Partitioning());
		source.getConstraints().add(new CheckConstraint("positive", "amount >= 0"));
		var result=convert(source,Map.of());
		assertNull(result.candidate().getPartitioning());
		assertTrue(result.diagnostics().stream().anyMatch(d->d.ruleId().equals("CHMIG009")));
		assertNotNull(result.candidate().getConstraints().get("positive"));
		assertNotNull(source.getPartitioning());
		var nativeTable=new Table("native").setDefinition("CREATE TABLE db.native (id Int32) ENGINE=MergeTree ORDER BY id");
		var nativeResult=TableMigration.convert(nativeTable,nativeTable.clone(),dialect,dialect,Map.of());
		assertEquals(nativeTable.getDefinition(),nativeResult.candidate().getDefinition());
		assertTrue(nativeResult.diagnostics().isEmpty());
	}
	@Test void textProjectionKeepsHexTransportAndOriginalBytes() throws Exception {
		var column=new Column("payload");dialect.setDbType("Nullable(String)",null,null,column);
		String original=column.asXml();
		var projected=dialect.projectMigrationSourceColumn(column,Map.of("stringType","TEXT"));
		assertEquals(original,column.asXml());assertEquals(DataType.LONGVARCHAR,projected.getDataType());
		var schema=new Schema("db");schema.setProductName("ClickHouse").setProductMajorVersion(24).setProductMinorVersion(8);
		var table=new Table("source");schema.getTables().add(table);table.getColumns().add(projected);
		Schema restored=SchemaUtils.readXml(new java.io.StringReader(schema.asXml()));
		assertEquals(DataType.LONGVARCHAR,restored.getTables().get("source").getColumns().get("payload").getDataType());
		var handler=new com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseJdbcTypeHandler();
		assertEquals("hex(payload)",handler.readExpression("payload",projected));
		java.sql.ResultSet valid=(java.sql.ResultSet)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{java.sql.ResultSet.class},
				(proxy,method,args)->method.getName().equals("getString")?"E697A5E69CACE8AA9E":null);
		assertEquals("日本語",handler.getObject(valid,1,projected));
		java.sql.ResultSet invalid=(java.sql.ResultSet)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{java.sql.ResultSet.class},
				(proxy,method,args)->method.getName().equals("getString")?"FF":method.getName().equals("getRow")?7:null);
		var failure=assertThrows(java.sql.SQLException.class,()->handler.getObject(invalid,1,projected));
		assertTrue(failure.getMessage().contains("read row 7"));
		assertFalse(failure.getMessage().contains("FF"));
	}
}
