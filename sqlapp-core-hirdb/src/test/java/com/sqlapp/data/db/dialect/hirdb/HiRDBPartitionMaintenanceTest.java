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
import com.sqlapp.data.schemas.*;

class HiRDBPartitionMaintenanceTest {
	final HiRDB dialect = (HiRDB) DialectHolder.defaultDialect;

	static Table matrix(boolean hash, int axis) {
		var t = new Table("T").setSchemaName("APP");
		t.getColumns().add(new Column("X").setDataType(DataType.INT).setNotNull(true));
		t.getColumns().add(new Column("Y").setDataType(DataType.INT).setNotNull(true));
		var p = new Partitioning(PartitioningType.Range)
				.setSubPartitioningType(hash ? PartitioningType.Hash : PartitioningType.Range);
		p.getPartitioningColumns().add("X");
		p.getSubPartitioningColumns().add("Y");
		int rows = axis == 0 ? 3 : 2, cols = axis == 1 ? 3 : 2;
		for (int r = 0; r < rows; r++) {
			var row = new Partition("P" + r)
					.setHighValue(r == rows - 1 ? "MAXVALUE" : axis == 0 ? (r == 0 ? "50" : "100") : "100")
					.setHighValueInclusive(true);
			for (int c = 0; c < cols; c++) {
				String area = axis == 0 ? (r < 2 ? "N" + r + c : "A1" + c)
						: axis == 1 ? (c < 2 ? "N" + r + c : "A" + r + "1") : "A" + r + c;
				row.getSubPartitions().add(new SubPartition("S" + c).setTableSpaceName(area)
						.setHighValue(
								hash ? null : c == cols - 1 ? "MAXVALUE" : axis == 1 ? (c == 0 ? "5" : "10") : "10")
						.setHighValueInclusive(true));
			}
			p.getPartitions().add(row);
		}
		t.setPartitioning(p);
		return t;
	}

	static void dependents(Table t) {
		var index = new Index("IX");
		index.getColumns().add("X");
		var ip = new Partitioning();
		var cluster = new Index("CK").setIndexType(IndexType.Clustered);
		cluster.getColumns().add("X");
		var cp = new Partitioning();
		var pk = new UniqueConstraint("PK").setPrimaryKey(true);
		pk.getColumns().add("X");
		pk.getColumns().add("Y");
		var blob = new Column("B").setDataType(DataType.BLOB).setLength(1024);
		int n = 0;
		for (var row : t.getPartitioning().getPartitions()) {
			var ir = new Partition("I" + n);
			var cr = new Partition("C" + n);
			for (var cell : row.getSubPartitions()) {
				String area = cell.getTableSpaceName();
				n++;
				ir.getSubPartitions().add(new SubPartition("I" + n).setTableSpaceName("I" + area));
				cr.getSubPartitions().add(new SubPartition("C" + n).setTableSpaceName("C" + area));
				pk.getSpecifics().put("hirdb.RDAREA_PARTITION." + n, "P" + area);
				blob.getSpecifics().put("hirdb.LOB_PARTITION." + n, "L" + area);
			}
			ip.getPartitions().add(ir);
			cp.getPartitions().add(cr);
		}
		index.setPartitioning(ip);
		cluster.setPartitioning(cp);
		t.getIndexes().add(index);
		t.getIndexes().add(cluster);
		t.getConstraints().add(pk);
		t.getColumns().add(blob);
	}

	@Test
	void bothMatrixAxesCoordinateAllStorageAndMergeInReverse() {
		for (int axis = 0; axis < 2; axis++) {
			var old = matrix(false, -1);
			var target = matrix(false, axis);
			dependents(old);
			dependents(target);
			var plan = dialect.planRangePartitionChange(old, target);
			String sql = plan.sql().replaceAll("\\s+", "");
			assertTrue(sql.contains(axis == 0 ? "MULTIDIM(X((100)))AT((50),(100))" : "MULTIDIM(Y((10)))AT((5),(10))"));
			assertEquals(2, plan.purgedRdAreas().size());
			assertEquals(4, plan.destinationRdAreas().size());
			assertEquals(Set.of("COLUMN:B", "INDEX:IX", "CLUSTER KEY", "PRIMARY KEY"),
					plan.purgedDependentRdAreas().keySet());
			assertEquals(2, plan.purgedDependentRdAreas().get("INDEX:IX").size());
			assertTrue(sql.contains("FORCOLUMNBINTO(("));
			assertTrue(sql.contains("FORPRIMARYKEYINTO(("));
			assertTrue(sql.contains("FORCLUSTERKEYINTO(("));
			var merge = dialect.planRangePartitionChange(target, old);
			assertEquals(4, merge.purgedRdAreas().size());
			assertThrows(UnsupportedOperationException.class, () -> plan.purgedDependentRdAreas().put("x", List.of()));
		}
	}

	@Test
	void mixedMatrixChangesOnlyRangeAxis() {
		var old = matrix(true, -1);
		var target = matrix(true, 0);
		dependents(old);
		dependents(target);
		assertTrue(dialect.planRangePartitionChange(old, target).sql().replaceAll("\\s+", "").contains("MULTIDIM(X"));
		var bad = matrix(true, 1);
		dependents(bad);
		assertThrows(UnsupportedOperationException.class, () -> dialect.planRangePartitionChange(old, bad));
	}

	@Test
	void changingAnOutsideIndexCellFailsBeforeSql() {
		var old = matrix(false, -1);
		var target = matrix(false, 0);
		dependents(old);
		dependents(target);
		target.getIndexes().get("IX").getPartitioning().getPartitions().getLast().getSubPartitions().getLast()
				.setTableSpaceName("MOVED");
		assertThrows(IllegalArgumentException.class, () -> dialect.planRangePartitionChange(old, target));
	}

	@Test
	void nativeChangeRejectsUdtEvenWithoutLobAndMissingDependentPlacement() {
		var old = matrix(false, -1);
		var target = matrix(false, 0);
		dependents(old);
		dependents(target);
		target.getColumns().get("B").getSpecifics().remove("hirdb.LOB_PARTITION.6");
		assertThrows(IllegalArgumentException.class, () -> dialect.planRangePartitionChange(old, target));
		old.getColumns().add(new Column("U").setDataType(DataType.STRUCT));
		assertThrows(UnsupportedOperationException.class, () -> dialect.planRangePartitionChange(old, target));
	}

	@Test
	void linearLobAndIndexClausesUseLinearNotMatrixLists() {
		var old = HiRDBLargeTransferPartitionTest.range("A", "B");
		var target = HiRDBLargeTransferPartitionTest.range("X", "Y", "B");
		target.getPartitioning().getPartitions().getFirst().setHighValue("50");
		target.getPartitioning().getPartitions().get(1).setHighValue("100");
		for (var t : List.of(old, target)) {
			var p = new Partitioning();
			var blob = new Column("B").setDataType(DataType.BLOB).setLength(1024);
			int n = 0;
			for (var part : t.getPartitioning().getPartitions()) {
				p.getPartitions().add(new Partition("I" + n).setTableSpaceName("I" + part.getTableSpaceName()));
				blob.getSpecifics().put("hirdb.LOB_PARTITION." + (++n), "L" + part.getTableSpaceName());
			}
			var i = new Index("IX").setPartitioning(p);
			i.getColumns().add("ID");
			t.getIndexes().add(i);
			t.getColumns().add(blob);
		}
		var plan = dialect.planRangePartitionChange(old, target);
		String sql = plan.sql().replaceAll("\\s+", "");
		assertTrue(sql.contains("FORCOLUMNBINTO((LX),(LY))"));
		assertTrue(sql.contains("FORINDEXIXINTO((IX),(IY))"));
		assertEquals(List.of("LA"), plan.purgedDependentRdAreas().get("COLUMN:B"));
	}

	@Test
	void primaryClusterAndMultipleLobColumnsProduceCompleteNativeClauses() {
		var old = matrix(false, -1);
		var target = matrix(false, 0);
		for (var t : List.of(old, target)) {
			dependents(t);
			t.getIndexes().remove("CK");
			t.getConstraints().getPrimaryKeyConstraint().setIndexType(IndexType.Clustered);
			var second = t.getColumns().get("B").clone().setName("B2");
			second.getSpecifics()
					.replaceAll((key, value) -> key.startsWith("hirdb.LOB_PARTITION.") ? "SECOND_" + value : value);
			t.getColumns().add(second);
		}
		var plan = dialect.planRangePartitionChange(old, target);
		String sql = plan.sql().replaceAll("\\s+", "");
		assertTrue(sql.contains("FORPRIMARYCLUSTERKEYINTO"));
		assertTrue(sql.contains(",B2INTO"));
		assertEquals(1, sql.split("FORCOLUMN", -1).length - 1);
		assertEquals(2, plan.purgedDependentRdAreas().get("COLUMN:B2").size());
	}

}
