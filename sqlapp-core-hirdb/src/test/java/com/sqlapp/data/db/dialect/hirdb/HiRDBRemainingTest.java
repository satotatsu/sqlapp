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

class HiRDBRemainingTest {
	final HiRDB dialect = (HiRDB) DialectHolder.defaultDialect;

	private Table matrix() {
		var t = new Table("M");
		t.getColumns().add(new Column("X").setDataType(DataType.INT).setNotNull(true));
		t.getColumns().add(new Column("Y").setDataType(DataType.INT).setNotNull(true));
		var p = new Partitioning(PartitioningType.Range).setSubPartitioningType(PartitioningType.Range);
		p.getPartitioningColumns().add("X");
		p.getSubPartitioningColumns().add("Y");
		for (int r = 1; r <= 2; r++) {
			var part = new Partition("P" + r).setHighValue(r == 1 ? "100" : "MAXVALUE").setHighValueInclusive(true);
			for (int c = 1; c <= 2; c++)
				part.getSubPartitions().add(new SubPartition("S" + c).setTableSpaceName("A" + r + c)
						.setHighValue(c == 1 ? "10" : "MAXVALUE").setHighValueInclusive(true));
			p.getPartitions().add(part);
		}
		t.setPartitioning(p);
		return t;
	}

	@Test
	void matrixGeneratesNativeAxesAndRejectsInconsistentRows() {
		var t = matrix();
		var r = dialect.createSqlFactoryRegistry();
		String sql = r.createSql(t, SqlType.CREATE).getFirst().getSqlText().replaceAll("\\s+", "");
		assertTrue(sql.contains("PARTITIONEDBYMULTIDIM(X((100)),Y((10)))IN((A11,A12),(A21,A22))"), sql);
		t.getPartitioning().getPartitions().getLast().getSubPartitions().getFirst().setHighValue("11");
		assertThrows(IllegalArgumentException.class, () -> r.createSql(t, SqlType.CREATE));
	}

	@Test
	void matrixMetadataIsBatchedAndRejectsMissingCells() {
		var cells = new ArrayList<Map<String, Object>>();
		for (String table : List.of("T", "U"))
			for (int n = 1; n <= 4; n++)
				cells.add(row("TABLE_SCHEMA", "APP", "TABLE_NAME", table, "N_DIV_DIMENSION", 2, "DIV_TYPE", "P",
						"DIV_NO", n, "DCVALUES", n <= 2 ? "100" : null, "DCVALUES2", n % 2 == 1 ? "10" : null,
						"RDAREA_NAME", "A" + n));
		var calls = new AtomicInteger();
		var c = FakeJdbc.connection(calls, new ArrayList<>(), sql -> {
			if (sql.contains("SQL_DIV_TABLE"))
				return cells;
			if (sql.contains("SQL_PARTKEY")) {
				var keys = new ArrayList<Map<String, Object>>();
				for (String table : List.of("T", "U"))
					for (int n = 1; n <= 2; n++)
						keys.add(row("TABLE_SCHEMA", "APP", "TABLE_NAME", table, "KEY_NO", n, "KEY_NAME",
								n == 1 ? "X" : "Y", "N_DIVISION", 2));
				return keys;
			}
			return List.of(row("TABLE_SCHEMA", "APP", "TABLE_NAME", "T", "N_CHECK", 0, "DCOLUMN_NAME", "X"),
					row("TABLE_SCHEMA", "APP", "TABLE_NAME", "U", "N_CHECK", 0, "DCOLUMN_NAME", "X"));
		});
		var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
		var tables = reader.getAll(c);
		assertEquals(3, calls.get());
		assertEquals(2, tables.size());
		assertEquals("A4", tables.getLast().getPartitioning().getPartitions().getLast().getSubPartitions().getLast()
				.getTableSpaceName());
		cells.removeLast();
		assertThrows(RuntimeException.class, () -> reader.getAll(c));
	}

	@Test
	void dividedBlobRequiresCompleteDistinctPlacement() {
		var t = new Table("T");
		t.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		var p = new Partitioning(PartitioningType.Hash);
		p.getPartitioningColumns().add("ID");
		p.getPartitions().add(new Partition("P1").setTableSpaceName("A"));
		p.getPartitions().add(new Partition("P2").setTableSpaceName("B"));
		t.setPartitioning(p);
		var blob = new Column("B").setDataType(DataType.BLOB).setLength(1024);
		blob.getSpecifics().putAll(Map.of("hirdb.LOB_PARTITION.1", "L1", "hirdb.LOB_PARTITION.2", "L2"));
		t.getColumns().add(blob);
		var r = dialect.createSqlFactoryRegistry();
		assertTrue(r.createSql(t, SqlType.CREATE).getFirst().getSqlText().replaceAll("\\s+", "")
				.contains("BLOB(1024)IN((L1),(L2))"));
		blob.getSpecifics().put("hirdb.LOB_PARTITION.2", "L1");
		assertThrows(IllegalArgumentException.class, () -> r.createSql(t, SqlType.CREATE));
		blob.getSpecifics().remove("hirdb.LOB_PARTITION.2");
		assertThrows(IllegalArgumentException.class, () -> r.createSql(t, SqlType.CREATE));
	}

	@Test
	void rdAreaPrivilegesRetainDistinctObjectsWithoutInventingSchemas() {
		var right = new ObjectPrivilege().setObjectName("AREA1").setGranteeName("TEST").setPrivilege("RDAREA")
				.setHierachy(false);
		var r = dialect.createSqlFactoryRegistry();
		assertEquals("GRANT RDAREA AREA1 TO TEST", r.createSql(right, SqlType.GRANT).getFirst().getSqlText());
		assertEquals("REVOKE RDAREA AREA1 FROM TEST", r.createSql(right, SqlType.REVOKE).getFirst().getSqlText());
		var calls = new AtomicInteger();
		var c = FakeJdbc.connection(calls, new ArrayList<>(), sql -> List
				.of(row("RDAREA_NAME", "AREA1", "GRANTEE", "TEST"), row("RDAREA_NAME", "AREA2", "GRANTEE", "TEST")));
		var rights = dialect.getCatalogReader().getObjectPrivilegeReader().getAll(c);
		assertEquals(1, calls.get());
		var catalog = new Catalog();
		catalog.getObjectPrivileges().addAll(rights);
		assertEquals(2, catalog.getObjectPrivileges().size());
		assertNull(rights.getFirst().getSchemaName());
		right.setHierachy(true);
		assertThrows(UnsupportedOperationException.class, () -> r.createSql(right, SqlType.GRANT));
	}
}
