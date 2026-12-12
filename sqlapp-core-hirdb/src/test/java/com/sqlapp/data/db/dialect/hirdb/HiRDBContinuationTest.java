/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.sqlapp.data.db.dialect.hirdb;

import static org.junit.jupiter.api.Assertions.*;
import static com.sqlapp.data.db.dialect.hirdb.FakeJdbc.row;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;
import com.sqlapp.jdbc.sql.ParameterDirection;

class HiRDBContinuationTest {
	private final HiRDB dialect=(HiRDB)DialectHolder.defaultDialect;
	private Table arrayTable(int lower,int upper) {
		var table=new Table("A"); table.getColumns().add(new Column("V").setDataType(DataType.INT).setArrayDimension(1).setArrayDimensionLowerBound(lower).setArrayDimensionUpperBound(upper)); return table;
	}
	@Test void createsBoundedArrayAndRejectsLossyShapes() {
		var registry=dialect.createSqlFactoryRegistry(); var table=arrayTable(1,3);
		assertTrue(registry.createSql(table,SqlType.CREATE).getFirst().getSqlText().contains("INT ARRAY[3]"));
		for(var invalid:List.of(arrayTable(0,3),arrayTable(1,1),arrayTable(1,30001))) assertThrows(IllegalArgumentException.class,()->registry.createSql(invalid,SqlType.CREATE));
		table.getColumns().getFirst().setArrayDimension(2); assertThrows(IllegalArgumentException.class,()->registry.createSql(table,SqlType.CREATE));
		table.getColumns().getFirst().setArrayDimension(1).setNotNull(true); assertThrows(UnsupportedOperationException.class,()->registry.createSql(table,SqlType.CREATE));
		table.getColumns().getFirst().setNotNull(false).setDataType(DataType.BLOB); assertThrows(UnsupportedOperationException.class,()->registry.createSql(table,SqlType.CREATE));
	}
	@Test void buildsNativePaginationAndValidatesBeforeAppending() {
		assertTrue(dialect.supportsLimit()); assertTrue(dialect.supportsLimitOffset());
		assertEquals("SELECT X LIMIT 0",dialect.createSqlBuilder()._add("SELECT X").limit(0).toString());
		assertEquals("SELECT X LIMIT 2 OFFSET 3",dialect.createSqlBuilder()._add("SELECT X").limit(2,3).toString());
		assertEquals("SELECT X LIMIT ALL OFFSET 3",dialect.createSqlBuilder()._add("SELECT X").offset(3).toString());
		var builder=dialect.createSqlBuilder()._add("SELECT X"); assertThrows(IllegalArgumentException.class,()->builder.limit(3,-1)); assertEquals("SELECT X",builder.toString());
		assertThrows(IllegalArgumentException.class,()->builder.limit((long)Integer.MAX_VALUE+1));
	}
	@Test void createsTemporaryTableAndRejectsInvalidLifetime() {
		var table=arrayTable(1,3).setTableType(Table.TableType.Temporary);
		var registry=dialect.createSqlFactoryRegistry();
		assertTrue(registry.createSql(table,SqlType.CREATE).getFirst().getSqlText().startsWith("CREATE GLOBAL TEMPORARY TABLE"));
		assertTrue(registry.createSql(table,SqlType.CREATE).getFirst().getSqlText().endsWith("ON COMMIT DELETE ROWS"));
		table.getSpecifics().put("hirdb.TMP_COMMIT_ROWS","P");
		assertTrue(registry.createSql(table,SqlType.CREATE).getFirst().getSqlText().endsWith("ON COMMIT PRESERVE ROWS"));
		table.getSpecifics().put("hirdb.TMP_COMMIT_ROWS","INVALID");
		assertThrows(IllegalArgumentException.class,()->registry.createSql(table,SqlType.CREATE));
		table.getSpecifics().put("hirdb.TMP_COMMIT_ROWS","P");
		table.setTableSpaceName("AREA");
		assertThrows(UnsupportedOperationException.class,()->registry.createSql(table,SqlType.CREATE));
		table.setTableSpaceName(null);
		var target=table.clone(); target.getSpecifics().put("hirdb.TMP_COMMIT_ROWS","D");
		assertThrows(UnsupportedOperationException.class,()->registry.getSqlFactory(table,SqlType.ALTER).createDiffSql(table.diff(target)));
		table.setTableType(Table.TableType.File);
		assertThrows(IllegalArgumentException.class,()->registry.createSql(table,SqlType.CREATE));
	}
	@Test void readsTemporaryLifetimeInTheTableQuery() {
		var calls=new AtomicInteger();var queries=new ArrayList<String>();
		var connection=FakeJdbc.connection(calls,queries,sql->List.of(row("TABLE_SCHEMA","APP","TABLE_NAME","T",
			"TABLE_TYPE","GLOBAL TEMPORARY","TMP_COMMIT_ROWS","P","N_CHECK",0)));
		var tables=dialect.getCatalogReader().getSchemaReader().getTableReader().getAll(connection);
		assertEquals(1,calls.get());
		assertEquals(Table.TableType.Temporary,tables.getFirst().getTableType());
		assertEquals("P",tables.getFirst().getSpecifics().get("hirdb.TMP_COMMIT_ROWS"));
	}
	@Test void arrayLiteralsPreserveElementsAndRejectOverflowOrNesting() {
		var column=arrayTable(1,3).getColumns().getFirst();
		assertEquals("ARRAY[1,2,3]",dialect.getSqlValueDefinition(column,new int[]{1,2,3}));
		assertEquals("ARRAY[1,NULL]",dialect.getSqlValueDefinition(column,Arrays.asList(1,null)));
		assertEquals("NULL",dialect.getSqlValueDefinition(column,List.of()));
		assertThrows(IllegalArgumentException.class,()->dialect.getSqlValueDefinition(column,new int[]{1,2,3,4}));
		assertThrows(IllegalArgumentException.class,()->dialect.getSqlValueDefinition(column,new int[][]{{1,2}}));
	}
	@Test void altersOnlyGrowingArrayBounds() {
		var table=arrayTable(1,3); var widened=table.clone(); widened.getColumns().getFirst().setArrayDimensionUpperBound(5);
		var factory=dialect.createSqlFactoryRegistry().getSqlFactory(table,SqlType.ALTER);
		assertEquals("ALTER TABLE A CHANGE V ARRAY[5]",factory.createDiffSql(table.diff(widened)).getFirst().getSqlText());
		assertThrows(UnsupportedOperationException.class,()->factory.createDiffSql(widened.diff(table)));
	}
	private Map<String,Object> parameter(int number,String mode) {
		byte[] source="CREATE PROCEDURE APP.P(IN A INT,OUT B INT,INOUT C INT) BEGIN SET B=A; SET C=C+1; END".getBytes(StandardCharsets.UTF_8);
		return row("ROUTINE_SCHEMA","APP","ROUTINE_NAME","P","SPECIFIC_NAME","P1","N_PARAM",3,"DEF_SOURCE",source,"SOURCE_SIZE",source.length,"ROUTINE_VALID","Y","ROUTINE_COMMENT",null,
			"PARAMETER_NO",number,"PARAMETER_NAME","P"+number,"PARAMETER_MODE",mode,"PARAM_DATA_TYPE","INTEGER                 ","PARAM_DATA_LENGTH","4","PARAM_LOB_LENGTH",null,"PARAM_LOB_LENGTH_TYPE",null,"UDT_OWNER",null,"UDT_NAME",null,"MAX_ELM",null,"PARMCSET_SCHEMA",null,"PARMCSET_NAME",null);
	}
	@Test void readsProcedureDirectionsInOneQueryAndKeepsExecutableDefinition() {
		var calls=new AtomicInteger();var queries=new ArrayList<String>();
		var connection=FakeJdbc.connection(calls,queries,sql->List.of(parameter(1,"IN"),parameter(2,"OUT"),parameter(3,"INOUT")));
		var configured=dialect.withOptions(Map.of(HiRDB.METADATA_CHARSET_OPTION,"UTF-8"));
		var procedures=configured.getCatalogReader().getSchemaReader().getProcedureReader().getAllFull(connection);
		assertEquals(1,calls.get()); assertTrue(queries.getFirst().contains("LEFT JOIN MASTER.SQL_ROUTINE_PARAMS"));
		assertEquals(List.of(ParameterDirection.Input,ParameterDirection.Output,ParameterDirection.Inout),procedures.getFirst().getArguments().stream().map(NamedArgument::getDirection).toList());
		assertEquals(procedures.getFirst().getDefinition().getFirst(),configured.createSqlFactoryRegistry().createSql(procedures.getFirst(),SqlType.CREATE).getFirst().getSqlText());
	}
	@Test void refusesUnknownProcedureDirectionAndMissingParameters() {
		var configured=dialect.withOptions(Map.of(HiRDB.METADATA_CHARSET_OPTION,"UTF-8"));
		for(var values:List.of(List.of(parameter(1,"UNKNOWN")),List.of(parameter(1,"IN"),parameter(3,"INOUT")))) {
			var connection=FakeJdbc.connection(new AtomicInteger(),new ArrayList<>(),sql->values);
			assertThrows(RuntimeException.class,()->configured.getCatalogReader().getSchemaReader().getProcedureReader().getAll(connection));
		}
	}
}
