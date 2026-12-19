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
import java.util.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;
class HiRDBRemainingFeaturesTest {
 final HiRDB dialect=(HiRDB)DialectHolder.defaultDialect;
 String sql(Object object,SqlType type){return dialect.createSqlFactoryRegistry().createSql(object,type).getFirst().getSqlText();}
 Table table(){var t=new Table("T").setSchemaName("APP");t.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));return t;}
 @Test void reservedAndUpdateColumnsUseNativeAttributes() {
  var t=table();t.getSpecifics().put("hirdb.FIX_TABLE","F");var r=new Column("R").setDataType(DataType.CHAR).setLength(20).setNotNull(true);r.getSpecifics().put("hirdb.RESERVED_COLUMN","R");t.getColumns().add(r);
  String ddl=sql(t,SqlType.CREATE);assertTrue(ddl.contains("R CHAR(20) FOR RESERVED"),ddl);assertFalse(ddl.contains("FOR RESERVED NOT NULL"),ddl);
  t.getSpecifics().clear();assertThrows(IllegalArgumentException.class,()->sql(t,SqlType.CREATE));
  t.getColumns().remove(r);var c=new Column("V").setDataType(DataType.VARCHAR).setLength(10);c.getSpecifics().put("hirdb.UPDATABLE","N");t.getColumns().add(c);
  assertTrue(sql(t,SqlType.CREATE).contains("UPDATE ONLY FROM NULL"));c.setNotNull(true);assertThrows(IllegalArgumentException.class,()->sql(t,SqlType.CREATE));
 }
 @Test void characterSetsAreQualifiedAndRestrictedToNativeKinds() {
  var t=table();var c=new Column("TXT").setDataType(DataType.VARCHAR).setLength(20).setCharacterSet("EBCDIK");t.getColumns().add(c);
  assertTrue(sql(t,SqlType.CREATE).contains("CHARACTER SET MASTER.EBCDIK"));c.setCharacterSet("UTF16");assertTrue(sql(t,SqlType.CREATE).contains("MASTER.UTF16"));
  c.setDataType(DataType.NVARCHAR);assertThrows(IllegalArgumentException.class,()->sql(t,SqlType.CREATE));
 }
 @Test void publicViewsHaveNativeCreateAndDropSyntax() {
  var v=new View("V").setSchemaName("PUBLIC").setStatement("SELECT ID FROM APP.T");assertEquals("CREATE PUBLIC VIEW V AS SELECT ID FROM APP.T",sql(v,SqlType.CREATE));assertEquals("DROP PUBLIC VIEW V",sql(v,SqlType.DROP));
 }
 @Test void rebuildHasExplicitCopyCutoverAndRetainedBackup() {
  var t=table();var target=t.clone();target.getColumns().get("ID").setDataType(DataType.VARCHAR).setLength(20);
  assertThrows(IllegalArgumentException.class,()->dialect.planTableRebuild(t,target,"STAGE","BACKUP"));
  var plan=dialect.planTableRebuild(t,target,"STAGE","BACKUP",Map.of("ID","CAST(ID AS VARCHAR(20))"));
  assertTrue(plan.copySql().contains("CAST(ID AS VARCHAR(20))"));assertEquals(2,plan.cutoverSql().size());assertEquals("APP.BACKUP",plan.backupTable());
  assertTrue(plan.prepareSql().stream().noneMatch(s->s.contains("DROP")));assertTrue(plan.prerequisites().stream().anyMatch(s->s.contains("incoming foreign keys")));
 }
 @Test void rebuildRejectsUnknownMappingsAndUnplannedDependencies() {
  var t=table();assertThrows(IllegalArgumentException.class,()->dialect.planTableRebuild(t,t.clone(),"S","B",Map.of("TYPO","1")));
  var target=t.clone();var i=new Index("I");i.getColumns().add("ID");target.getIndexes().add(i);assertThrows(UnsupportedOperationException.class,()->dialect.planTableRebuild(t,target,"S","B"));
 }
 @Test void insertOnlyIsExplicitAndAuditorGrantIsNotInvented() {
  var t=table();t.getSpecifics().put("hirdb.INSERT_ONLY","Y");assertTrue(sql(t,SqlType.CREATE).contains("INSERT ONLY"));
  var audit=new UserPrivilege().setGranteeName("TESTUSER").setPrivilege("AUDIT");assertThrows(UnsupportedOperationException.class,()->sql(audit,SqlType.GRANT));
 }
}
