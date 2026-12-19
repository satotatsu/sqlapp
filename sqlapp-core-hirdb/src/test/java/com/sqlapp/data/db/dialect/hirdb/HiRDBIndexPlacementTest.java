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

class HiRDBIndexPlacementTest {
	final HiRDB dialect = (HiRDB) DialectHolder.defaultDialect;

	private Table table() {
		var t = new Table("T").setSchemaName("APP");
		for (String name : List.of("X", "Y"))
			t.getColumns().add(new Column(name).setDataType(DataType.INT).setNotNull(true));
		t.getColumns().add(new Column("DOC").setDataType(DataType.SQLXML));
		var p = new Partitioning(PartitioningType.Range).setSubPartitioningType(PartitioningType.Range);
		p.getPartitioningColumns().add("X");
		p.getSubPartitioningColumns().add("Y");
		for (int r = 1; r <= 2; r++) {
			var row = new Partition("P" + r).setHighValue(r == 1 ? "100" : "MAXVALUE").setHighValueInclusive(true);
			for (int c = 1; c <= 2; c++)
				row.getSubPartitions().add(new SubPartition("S" + c).setHighValue(c == 1 ? "10" : "MAXVALUE")
						.setHighValueInclusive(true).setTableSpaceName("D" + r + c));
			p.getPartitions().add(row);
		}
		t.setPartitioning(p);
		return t;
	}

	private Partitioning grid() {
		var p = new Partitioning();
		for (int r = 1; r <= 2; r++) {
			var row = new Partition("P" + r);
			for (int c = 1; c <= 2; c++)
				row.getSubPartitions().add(new SubPartition("S" + c).setTableSpaceName("I" + r + c));
			p.getPartitions().add(row);
		}
		return p;
	}

	private String sql(Object o, SqlType type) {
		return dialect.createSqlFactoryRegistry().createSql(o, type).getFirst().getSqlText().replaceAll("\\s+", "");
	}

	@Test
	void basicAndXmlStandaloneFactoriesUseThePhysicalGrid() {
		for (boolean xml : new boolean[] { false, true }) {
			var t = table();
			var index = new Index("IX").setPartitioning(grid());
			if (xml)
				index.setIndexType(IndexType.Xml);
			index.getColumns().add(xml ? "DOC" : "X");
			t.getIndexes().add(index);
			String ddl = sql(index, SqlType.CREATE);
			assertTrue(ddl.contains("IN((I11,I12),(I21,I22))"), ddl);
			assertEquals(xml, ddl.contains("USINGTYPEMASTER.IXXML"));
		}
	}

	@Test
	void clusteredAndPrimaryClusterFactoriesUseCorrespondingMatrixCells() {
		var t = table();
		var cluster = new Index("CL").setIndexType(IndexType.Clustered).setUnique(true).setPartitioning(grid());
		cluster.getColumns().add("X");
		cluster.getColumns().add("Y");
		t.getIndexes().add(cluster);
		assertTrue(sql(t, SqlType.CREATE).contains("UNIQUECLUSTERKEY(X,Y)IN((I11,I12),(I21,I22))"));
		t.getIndexes().clear();
		var key = new UniqueConstraint("PK").setPrimaryKey(true).setIndexType(IndexType.Clustered);
		key.getColumns().add("X");
		key.getColumns().add("Y");
		for (int n = 1; n <= 4; n++)
			key.getSpecifics().put("hirdb.RDAREA_PARTITION." + n, "I" + n);
		t.getConstraints().add(key);
		assertTrue(sql(t, SqlType.CREATE).contains("PRIMARYCLUSTERKEY(X,Y)IN((I1,I2),(I3,I4))"));
		key.getColumns().removeLast();
		assertThrows(IllegalArgumentException.class, () -> sql(t, SqlType.CREATE));
	}

	@Test
	void indexGridRejectsIncompleteOrConflictingRoutingAndStorage() {
		var t = table();
		var index = new Index("IX").setPartitioning(grid());
		index.getColumns().add("X");
		t.getIndexes().add(index);
		var p = index.getPartitioning();
		p.getPartitions().getLast().getSubPartitions().removeLast();
		assertThrows(IllegalArgumentException.class, () -> sql(index, SqlType.CREATE));
		p.getPartitions().getLast().getSubPartitions().add(new SubPartition("S2").setTableSpaceName("I22"));
		index.setTableSpaceName("AREA");
		assertThrows(IllegalArgumentException.class, () -> sql(index, SqlType.CREATE));
		index.setTableSpaceName(null);
		index.getPartitioning().setPartitioningType(PartitioningType.Range);
		assertThrows(IllegalArgumentException.class, () -> sql(index, SqlType.CREATE));
	}

	@Test
	void batchedIndexCatalogRetainsStandaloneGridForAllSupportedKinds() {
		var values = new ArrayList<Map<String, Object>>();
		for (String name : List.of("BASIC", "XML", "CLUSTER"))
			for (int n = 1; n <= (name.equals("CLUSTER") ? 2 : 1); n++)
				values.add(row("TABLE_SCHEMA", "APP", "TABLE_NAME", "T", "INDEX_NAME", name, "DCOLUMN_NAME", "X",
						"RDAREA_NAME", null, "UNIQUE_TYPE", "N", "CLUSTER_KEY", name.equals("CLUSTER") ? "Y" : "N",
						"INDEX_TYPE_NAME", name.equals("XML") ? "IXXML" : null, "INDEX_TYPE_OWNER",
						name.equals("XML") ? "MASTER" : null, "COLUMN_NAME",
						name.equals("XML") ? "DOC" : n == 1 ? "X" : "Y", "ASC_DESC", "A", "COLUMN_COUNT",
						name.equals("CLUSTER") ? 2 : 1, "INDEX_ORDER", n));
		var parts = new ArrayList<Map<String, Object>>();
		for (String name : List.of("BASIC", "XML", "CLUSTER"))
			for (int n = 1; n <= 4; n++)
				parts.add(row("TABLE_SCHEMA", "APP", "TABLE_NAME", "T", "INDEX_NAME", name, "DIV_NO", n, "RDAREA_NAME",
						"I" + n, "N_DIV_DIMENSION", 2, "MATRIX_WIDTH", 2, "MIN_MATRIX_WIDTH", 2, "PARTITION_COUNT", 4));
		var calls = new AtomicInteger();
		var c = FakeJdbc.connection(calls, new ArrayList<>(),
				query -> query.contains("SQL_DIV_INDEX") ? parts : values);
		var reader = new com.sqlapp.data.db.dialect.hirdb.metadata.HiRDBIndexReader(dialect);
		reader.setReaderOptions(new com.sqlapp.data.db.metadata.ReaderOptions());
		var indexes = reader.getAll(c);
		assertEquals(2, calls.get());
		assertEquals(3, indexes.size());
		for (var index : indexes) {
			assertNull(index.getPartitioning().getPartitioningType());
			assertEquals("I4",
					index.getPartitioning().getPartitions().getLast().getSubPartitions().getLast().getTableSpaceName());
			if (index.getIndexType() != IndexType.Clustered)
				assertTrue(sql(index, SqlType.CREATE).contains("IN((I1,I2),(I3,I4))"));
		}
		parts.removeLast();
		assertThrows(RuntimeException.class, () -> reader.getAll(c));
	}

	@Test
	void dividedXmlKeepsPluginOptionsAndRejectsFixedTable() {
		var t = table();
		var ix = new Index("IX").setIndexType(IndexType.Xml).setPartitioning(grid());
		ix.getColumns().add("DOC");
		ix.getSpecifics().put("hirdb.PLUGIN_DESCRIPTION", "A'B");
		t.getIndexes().add(ix);
		assertTrue(sql(ix, SqlType.CREATE).contains("PLUGIN'A''B'"));
		t.getSpecifics().put("hirdb.FIX_TABLE", "F");
		assertThrows(UnsupportedOperationException.class, () -> sql(ix, SqlType.CREATE));
	}
}
