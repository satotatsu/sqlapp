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
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class HiRDBMixedPartitionTest {
	@Test
	void matrixPrimaryKeyAndLobPlacementsRecreateFromBatchedCatalogRows() {
		var columnRows = new ArrayList<Map<String, Object>>();
		for (String name : List.of("B", "V"))
			for (int n = 1; n <= 4; n++)
				columnRows.add(row("TABLE_SCHEMA", "APP", "TABLE_NAME", "T", "COLUMN_NAME", name, "PARTITION_COUNT", 4,
						"LOB_DIV_NO", n, "LOB_RDAREA", (name.equals("B") ? "L" : "U") + n, "LOB_COMPONENT_NAME",
						name.equals("B") ? null : "VALUE", "LOB_N_LEVEL", name.equals("B") ? null : 0, "UDT_OWNER",
						name.equals("B") ? null : "APP", "UDT_NAME", name.equals("B") ? null : "UDT", "UDT_LOB_COUNT",
						name.equals("B") ? null : 1, "UDT_ADT_COUNT", 0, "UDT_LARGE_BINARY_COUNT", 0));
		var calls = new AtomicInteger();
		var base = FakeJdbc.connection(calls, new ArrayList<>(), query -> columnRows);
		var metadata = FakeJdbc.proxy(java.sql.DatabaseMetaData.class, (proxy, method, args) -> {
			if (method.getName().equals("getColumns")) {
				calls.incrementAndGet();
				var rows = new ArrayList<Map<String, Object>>();
				for (String name : List.of("B", "V"))
					rows.add(row("COLUMN_NAME", name, "TYPE_NAME", name.equals("B") ? "BLOB" : "ADT", "DATA_TYPE",
							name.equals("B") ? java.sql.Types.BLOB : java.sql.Types.OTHER, "COLUMN_SIZE",
							name.equals("B") ? 1024 : 0, "DECIMAL_DIGITS", 0, "NULLABLE",
							java.sql.DatabaseMetaData.columnNullable, "IS_AUTOINCREMENT", "NO", "TABLE_CAT", null,
							"TABLE_SCHEM", "APP", "TABLE_NAME", "T", "COLUMN_DEF", null, "REMARKS", null,
							"CHAR_OCTET_LENGTH", 0, "IS_GENERATEDCOLUMN", "NO"));
				return FakeJdbc.rows(rows);
			}
			return method.invoke(FakeJdbc.metadata("HiRDB", "10-00"), args);
		});
		var connection = FakeJdbc.proxy(java.sql.Connection.class,
				(proxy, method, args) -> method.getName().equals("getMetaData") ? metadata : method.invoke(base, args));
		var reader = new com.sqlapp.data.db.dialect.hirdb.metadata.HiRDBColumnReader(dialect);
		reader.setReaderOptions(new com.sqlapp.data.db.metadata.ReaderOptions());
		var columns = reader.getAll(connection);
		assertEquals(2, calls.get());
		var table = matrix(false);
		columns.forEach(table.getColumns()::add);
		assertTrue(sql(table).contains("BLOB(1024)IN((L1,L2),(L3,L4))"));
		assertTrue(sql(table).contains("ALLOCATE(VALUEIN((U1,U2),(U3,U4)))"));
		var pkCalls = new AtomicInteger();
		var pkConnection = FakeJdbc.connection(pkCalls, new ArrayList<>(), query -> {
			if (query.contains("SQL_DIV_INDEX")) {
				var rows = new ArrayList<Map<String, Object>>();
				for (int n = 1; n <= 4; n++)
					rows.add(row("TABLE_SCHEMA", "APP", "TABLE_NAME", "T", "INDEX_NAME", "PK", "DIV_NO", n,
							"RDAREA_NAME", "I" + n));
				return rows;
			}
			return List.of(row("TABLE_SCHEMA", "APP", "TABLE_NAME", "T", "INDEX_NAME", "PK", "PRIMARY_KEY", "Y",
					"DCOLUMN_NAME", "X", "COLUMN_NAME", "X", "ASC_DESC", "A", "RDAREA_NAME", null, "COLUMN_COUNT", 1,
					"INDEX_ORDER", 1));
		});
		var pkReader = new com.sqlapp.data.db.dialect.hirdb.metadata.HiRDBPrimaryKeyReader(dialect);
		pkReader.setReaderOptions(new com.sqlapp.data.db.metadata.ReaderOptions());
		table.getConstraints().add(pkReader.getAll(pkConnection).getFirst());
		assertEquals(2, pkCalls.get());
		assertTrue(sql(table).contains("PRIMARYKEY(X)IN((I1,I2),(I3,I4))"));
		columnRows.removeLast();
		assertThrows(RuntimeException.class, () -> reader.getAll(connection));
	}

	final HiRDB dialect = (HiRDB) DialectHolder.defaultDialect;

	private Table matrix(boolean hash) {
		var t = new Table("T");
		for (String key : List.of("X", "Y", "Z"))
			t.getColumns().add(new Column(key).setDataType(DataType.INT).setNotNull(true));
		var p = new Partitioning(PartitioningType.Range)
				.setSubPartitioningType(hash ? PartitioningType.Hash : PartitioningType.Range);
		p.getPartitioningColumns().add("X");
		p.getSubPartitioningColumns().add("Y");
		if (hash)
			p.getSubPartitioningColumns().add("Z");
		for (int r = 1; r <= 2; r++) {
			var part = new Partition("P" + r).setHighValue(r == 1 ? "100" : "MAXVALUE").setHighValueInclusive(true);
			for (int c = 1; c <= 2; c++)
				part.getSubPartitions().add(new SubPartition("S" + c).setTableSpaceName("A" + r + c)
						.setHighValue(hash ? null : c == 1 ? "10" : "MAXVALUE").setHighValueInclusive(true));
			p.getPartitions().add(part);
		}
		t.setPartitioning(p);
		return t;
	}

	private void payload(Table t) {
		var pk = new UniqueConstraint("PK").setPrimaryKey(true);
		for (String name : List.of("X", "Y", "Z"))
			pk.getColumns().add(name);
		var blob = new Column("B").setDataType(DataType.BLOB).setLength(1024);
		var udt = new Column("V").setDataType(DataType.STRUCT);
		udt.getSpecifics().putAll(Map.of("hirdb.UDT_OWNER", "APP", "hirdb.UDT_NAME", "NESTED"));
		for (int n = 1; n <= 4; n++) {
			pk.getSpecifics().put("hirdb.RDAREA_PARTITION." + n, "I" + n);
			blob.getSpecifics().put("hirdb.LOB_PARTITION." + n, "L" + n);
			udt.getSpecifics().put("hirdb.LOB_ATTRIBUTE_PARTITION.A..B." + n, "U" + n);
		}
		t.getConstraints().add(pk);
		t.getColumns().add(blob);
		t.getColumns().add(udt);
	}

	private String sql(Table t) {
		return dialect.createSqlFactoryRegistry().createSql(t, SqlType.CREATE).getFirst().getSqlText()
				.replaceAll("\\s+", "");
	}

	@Test
	void mixedMatrixEmitsCompositeFixedHashAndCorrespondingPkLobShapes() {
		var t = matrix(true);
		t.getSpecifics().put("hirdb.SUB_FIX_HASH", "Y");
		payload(t);
		String ddl = sql(t);
		assertTrue(ddl.contains("MULTIDIM(X((100)),FIXHASHHASH1BYY,Z)"), ddl);
		assertTrue(ddl.contains("PRIMARYKEY(X,Y,Z)IN((I1,I2),(I3,I4))"), ddl);
		assertTrue(ddl.contains("BLOB(1024)IN((L1,L2),(L3,L4))"), ddl);
		assertTrue(ddl.contains("ALLOCATE(A..BIN((U1,U2),(U3,U4)))"), ddl);
	}

	@Test
	void rangeMatrixUsesTheSameCellPlacementWithoutHashOptions() {
		var t = matrix(false);
		payload(t);
		String ddl = sql(t);
		assertTrue(ddl.contains("MULTIDIM(X((100)),Y((10)))"), ddl);
		assertTrue(ddl.contains("IN((L1,L2),(L3,L4))"), ddl);
	}

	@Test
	void flexibleHashPkAndIncompleteAttributePlacementFailBeforeSql() {
		var single = new Table("H");
		single.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		var layout = new Partitioning(PartitioningType.Hash);
		layout.getPartitioningColumns().add("ID");
		layout.getPartitions().add(new Partition("P1").setTableSpaceName("A"));
		layout.getPartitions().add(new Partition("P2").setTableSpaceName("B"));
		single.setPartitioning(layout);
		var pk = new UniqueConstraint("PK").setPrimaryKey(true);
		pk.getColumns().add("ID");
		pk.getSpecifics().putAll(Map.of("hirdb.RDAREA_PARTITION.1", "I1", "hirdb.RDAREA_PARTITION.2", "I2"));
		single.getConstraints().add(pk);
		assertThrows(UnsupportedOperationException.class, () -> sql(single));
		var t = matrix(true);
		payload(t);
		assertThrows(UnsupportedOperationException.class, () -> sql(t));
		t.getSpecifics().put("hirdb.SUB_FIX_HASH", "Y");
		t.getColumns().get("V").getSpecifics().remove("hirdb.LOB_ATTRIBUTE_PARTITION.A..B.4");
		assertThrows(IllegalArgumentException.class, () -> sql(t));
	}

	@Test
	void mixedMetadataReadsCompositeHashInOneBatchedKeyQuery() {
		var calls = new AtomicInteger();
		var cells = new ArrayList<Map<String, Object>>();
		for (String table : List.of("T", "U"))
			for (int n = 1; n <= 4; n++)
				cells.add(row("TABLE_SCHEMA", "APP", "TABLE_NAME", table, "N_DIV_DIMENSION", 2, "DIV_TYPE", "M",
						"DIV_NO", n, "DCVALUES", n <= 2 ? "100" : null, "RDAREA_NAME", "A" + n));
		var c = FakeJdbc.connection(calls, new ArrayList<>(), query -> {
			if (query.contains("SQL_DIV_TABLE"))
				return cells;
			if (query.contains("SQL_PARTKEY")) {
				var keys = new ArrayList<Map<String, Object>>();
				for (String table : List.of("T", "U")) {
					keys.add(row("TABLE_SCHEMA", "APP", "TABLE_NAME", table, "KEY_NO", 1, "KEY_NAME", "X", "N_DIVISION",
							2, "HASH_KEY_NO", null, "DIM_KEY_COUNT", null, "DIM_DIV_TYPE", null, "DIM_HASH_NAME",
							null));
					for (int n = 1; n <= 2; n++)
						keys.add(row("TABLE_SCHEMA", "APP", "TABLE_NAME", table, "KEY_NO", 2, "KEY_NAME",
								n == 1 ? "Y" : "Z", "N_DIVISION", 2, "HASH_KEY_NO", n, "DIM_KEY_COUNT", 2,
								"DIM_DIV_TYPE", "F", "DIM_HASH_NAME", "HASH1"));
				}
				return keys;
			}
			return List.of(row("TABLE_SCHEMA", "APP", "TABLE_NAME", "T", "N_CHECK", 0, "DCOLUMN_NAME", "X"),
					row("TABLE_SCHEMA", "APP", "TABLE_NAME", "U", "N_CHECK", 0, "DCOLUMN_NAME", "X"));
		});
		var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
		var tables = reader.getAll(c);
		assertEquals(3, calls.get());
		assertEquals(2, tables.size());
		var p = tables.getFirst().getPartitioning();
		assertEquals(PartitioningType.Hash, p.getSubPartitioningType());
		assertEquals(List.of("Y", "Z"), p.getSubPartitioningColumns().stream().map(ReferenceColumn::getName).toList());
		assertNull(p.getPartitions().getLast().getSubPartitions().getLast().getHighValue());
		assertEquals("Y", tables.getFirst().getSpecifics().get("hirdb.SUB_FIX_HASH"));
		cells.removeLast();
		assertThrows(RuntimeException.class, () -> reader.getAll(c));
	}
}
