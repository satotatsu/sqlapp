/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.hsql.model;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.migration.*;
import com.sqlapp.jdbc.bulk.*;

class HsqlMigrationModelExecutorTest {
 private Connection open() throws SQLException { return DriverManager.getConnection("jdbc:hsqldb:mem:transform_"+UUID.randomUUID()+";shutdown=true","SA",""); }
 private MigrationModel model(MigrationModel.Materialization kind) {
  return new MigrationModel("Order",null,"SELECT 1 AS id,'one' AS label FROM (VALUES(0))",kind,Map.of(),
   kind==MigrationModel.Materialization.VIEW?List.of():List.of(new MigrationModelColumn("id",DataType.INT,null,null,true),
   new MigrationModelColumn("label",DataType.VARCHAR,8L,null,false)),kind==MigrationModel.Materialization.VIEW?List.of():List.of("id"));
 }
 private void sql(Connection c,String text) throws SQLException { try(var s=c.createStatement()){s.execute(text);} }
 private Object scalar(Connection c,String text) throws SQLException { try(var s=c.createStatement();var r=s.executeQuery(text)){assertTrue(r.next());return r.getObject(1);} }
 private long number(Connection c,String text) throws SQLException {return ((Number)scalar(c,text)).longValue();}
 private void noStages(Connection c) throws SQLException {
  try(var s=c.createStatement();var r=s.executeQuery("SELECT * FROM SESSION.\"_sqlapp_unknown\" WHERE 1=0")) {fail("Unexpected session table");}
  catch(SQLException expected) { assertEquals("42501",expected.getSQLState()); }
 }
 @Test void resolvesAndBuildsThenRefreshesTablesWithDependentViewsAndIndexes() throws Exception {
  try(var c=open()) {
   var e=MigrationModelExecutorResolver.resolve(c);assertInstanceOf(HsqlMigrationModelExecutor.class,e);assertFalse(e.supportsTransactions());
   var m=model(MigrationModel.Materialization.TABLE);e.materialize(c,m,m.sql());
   sql(c,"CREATE VIEW totals AS SELECT * FROM \"Order\"");sql(c,"CREATE INDEX extra ON \"Order\"(\"label\")");
   sql(c,"ALTER TABLE \"Order\" ADD CHECK(\"id\">0)");
   Object marker=scalar(c,"SELECT REMARKS FROM INFORMATION_SCHEMA.SYSTEM_TABLES WHERE TABLE_NAME='Order'");
   e.materialize(c,m,"SELECT 2 AS id,'two' AS label FROM (VALUES(0))");
   assertEquals(2,number(c,"SELECT \"id\" FROM totals"));
   assertEquals(marker,scalar(c,"SELECT REMARKS FROM INFORMATION_SCHEMA.SYSTEM_TABLES WHERE TABLE_NAME='Order'"));
   assertEquals(1,number(c,"SELECT count(*) FROM INFORMATION_SCHEMA.SYSTEM_INDEXINFO WHERE INDEX_NAME='EXTRA'"));
   assertThrows(SQLException.class,()->e.materialize(c,m,"SELECT -1 AS id,'bad' AS label FROM (VALUES(0))"));
   assertEquals(2,number(c,"SELECT \"id\" FROM totals"));
  }
 }
 @Test void createsAndAltersViewsWithoutDroppingDependents() throws Exception {
  try(var c=open()) {
   var e=MigrationModelExecutorResolver.resolve(c);var m=model(MigrationModel.Materialization.VIEW);
   e.materialize(c,m,m.sql());sql(c,"CREATE VIEW dependent AS SELECT * FROM \"Order\"");
   e.materialize(c,m,"SELECT 2 AS id,'two' AS label FROM (VALUES(0))");
   assertEquals(2,number(c,"SELECT id FROM dependent"));
   assertThrows(Exception.class,()->e.materialize(c,m,"SELECT missing FROM no_such_table"));
   assertEquals(2,number(c,"SELECT id FROM dependent"));
  }
 }
 @Test void mergesIncrementalAndKeepsLineageOnRejectedValues() throws Exception {
  try(var c=open()) {
   var e=MigrationModelExecutorResolver.resolve(c);var m=model(MigrationModel.Materialization.INCREMENTAL);
   e.materializeIncremental(c,m,m.sql(),false,"lineage");
   e.materializeIncremental(c,m,"SELECT * FROM (VALUES(1,'updated'),(2,'two')) AS x(id,label)",true,"lineage");
   assertEquals(2,number(c,"SELECT count(*) FROM \"Order\""));
   for(var bad:List.of("SELECT 3 AS id,'too long for the column' AS label FROM (VALUES(0))",
      "SELECT * FROM (VALUES(3,'a'),(3,'b')) AS x(id,label)","SELECT NULL AS id,'x' AS label FROM (VALUES(0))")) {
    assertThrows(Exception.class,()->e.materializeIncremental(c,m,bad,true,"lineage"));
    assertEquals(2,number(c,"SELECT count(*) FROM \"Order\""));assertEquals("lineage",e.incrementalState(c,m).fingerprint());
   }
   assertThrows(IllegalArgumentException.class,()->e.materializeIncremental(c,m,m.sql(),true,"changed"));
   e.materializeIncremental(c,m,m.sql(),false,"changed");assertEquals("changed",e.incrementalState(c,m).fingerprint());
   assertEquals(1,number(c,"SELECT count(*) FROM \"Order\""));
  }
 }
 @Test void bindsParametersAndSupportsEmptyFixturesAndNullableValues() throws Exception {
  try(var c=open()) {
   var e=MigrationModelExecutorResolver.resolve(c);
   var m=new MigrationModel("Order",null,"SELECT CAST(/*value*/1 AS INTEGER) AS id, CAST(NULL AS VARCHAR(8)) AS label FROM (VALUES(0))",
    MigrationModel.Materialization.TABLE,Map.of("value",7),model(MigrationModel.Materialization.TABLE).columns(),List.of("id"));
   e.materialize(c,m,m.sql());assertEquals(7,number(c,"SELECT \"id\" FROM \"Order\""));
   var empty=MigrationModelUnitTest.Fixture.rows(List.of("id"),List.of());
   assertEquals(0,number(c,"SELECT count(*) FROM "+e.fixtureRelation(empty)+" x"));
  }
 }
 @Test void rejectsUnmanagedOutputsAndUnsafeTargetsWithoutChangingRows() throws Exception {
  try(var c=open()) {
   var e=MigrationModelExecutorResolver.resolve(c);var m=model(MigrationModel.Materialization.TABLE);
   sql(c,"CREATE TABLE \"Order\"(id INTEGER)");sql(c,"INSERT INTO \"Order\" VALUES(9)");
   assertThrows(IllegalArgumentException.class,()->e.materialize(c,m,m.sql()));assertEquals(9,number(c,"SELECT id FROM \"Order\""));
   sql(c,"DROP TABLE \"Order\"");e.materialize(c,m,m.sql());
   sql(c,"CREATE TABLE child(id INTEGER REFERENCES \"Order\"(\"id\"))");
   assertThrows(IllegalArgumentException.class,()->e.materialize(c,m,m.sql()));
  }
 }
 @Test void rejectsUnsafeSettingsAndCallerTransactions() throws Exception {
  try(var c=open()) {
   var e=MigrationModelExecutorResolver.resolve(c);var m=model(MigrationModel.Materialization.TABLE);
   e.beginRun(c,List.of(m),MigrationModelExecutionSettings.DEFAULT);
   e.beginRun(c,List.of(m),new MigrationModelExecutionSettings(MigrationModelExecutionSettings.Replacement.DELETE,null));
   assertThrows(IllegalArgumentException.class,()->e.beginRun(c,List.of(m),new MigrationModelExecutionSettings(MigrationModelExecutionSettings.Replacement.TRUNCATE,null)));
   c.setAutoCommit(false);assertThrows(IllegalArgumentException.class,()->e.materialize(c,m,m.sql()));c.rollback();c.setAutoCommit(true);
   sql(c,"SET DATABASE SQL IGNORECASE TRUE");assertThrows(IllegalArgumentException.class,()->e.materialize(c,m,m.sql()));
  }
 }
}
