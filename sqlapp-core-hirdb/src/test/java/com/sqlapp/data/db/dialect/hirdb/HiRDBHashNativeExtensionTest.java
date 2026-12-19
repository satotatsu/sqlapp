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
import java.nio.file.*;
import java.nio.charset.*;
import java.time.Duration;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class HiRDBHashNativeExtensionTest {
	@TempDir
	Path temporary;
	final HiRDB dialect = (HiRDB) DialectHolder.defaultDialect;

	static Table hash(boolean rebalance) {
		var t = new Table("T").setSchemaName("APP");
		t.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		var p = new Partitioning(PartitioningType.Hash);
		p.getPartitioningColumns().add("ID");
		p.getPartitions().add(new Partition("P1").setTableSpaceName("D1"));
		p.getPartitions().add(new Partition("P2").setTableSpaceName("D2"));
		t.setPartitioning(p);
		if (rebalance)
			t.getSpecifics().putAll(Map.of("hirdb.HASH_NAME", "HASHA", "hirdb.FIX_HASH", "Y"));
		var ix = new Index("IX");
		ix.getColumns().add("ID");
		var ip = new Partitioning();
		ip.getPartitions().add(new Partition("I1").setTableSpaceName("I1"));
		ip.getPartitions().add(new Partition("I2").setTableSpaceName("I2"));
		ix.setPartitioning(ip);
		t.getIndexes().add(ix);
		return t;
	}

	static Table append(Table old) {
		var target = old.clone();
		target.getPartitioning().getPartitions().add(new Partition("P3").setTableSpaceName("D3"));
		target.getIndexes().getFirst().getPartitioning().getPartitions()
				.add(new Partition("I3").setTableSpaceName("I3"));
		return target;
	}

	@Test
	void hashAppendAllocatesNestedUdtAttributesAndPreservesPrefixes() {
		var old = hash(false);
		var v = new Column("V").setDataType(DataType.STRUCT);
		v.getSpecifics().putAll(Map.of("hirdb.UDT_OWNER", "APP", "hirdb.UDT_NAME", "U",
				"hirdb.LOB_ATTRIBUTE_PARTITION.A..B.1", "L1", "hirdb.LOB_ATTRIBUTE_PARTITION.A..B.2", "L2"));
		v.getSpecifics()
				.putAll(Map.of("hirdb.LOB_ATTRIBUTE_PARTITION.Z.1", "M1", "hirdb.LOB_ATTRIBUTE_PARTITION.Z.2", "M2"));
		old.getColumns().add(v);
		var blob = new Column("B").setDataType(DataType.BLOB).setLength(1024);
		blob.getSpecifics().putAll(Map.of("hirdb.LOB_PARTITION.1", "B1", "hirdb.LOB_PARTITION.2", "B2"));
		old.getColumns().add(blob);
		var target = append(old);
		target.getColumns().get("V").getSpecifics().put("hirdb.LOB_ATTRIBUTE_PARTITION.A..B.3", "L3");
		target.getColumns().get("V").getSpecifics().put("hirdb.LOB_ATTRIBUTE_PARTITION.Z.3", "M3");
		target.getColumns().get("B").getSpecifics().put("hirdb.LOB_PARTITION.3", "B3");
		assertTrue(dialect.planHashPartitionChange(old, target).sql().getFirst().replaceAll("\\s+", "")
				.contains("FORCOLUMNVALLOCATE(A..BIN(L3),ZIN(M3)),BIN(B3)FORINDEXIXIN(I3)"));
		target.getColumns().get("V").getSpecifics().put("hirdb.LOB_ATTRIBUTE_PARTITION.A..B.1", "WRONG");
		assertThrows(IllegalArgumentException.class, () -> dialect.planHashPartitionChange(old, target));
	}

	@Test
	void hashAppendCoordinatesXmlPluginStorageAndChecksPluginDefinition() {
		var old = hash(false);
		old.getColumns().add(new Column("DOC").setDataType(DataType.SQLXML));
		var index = old.getIndexes().getFirst();
		index.setIndexType(IndexType.Xml);
		index.getColumns().clear();
		index.getColumns().add("DOC");
		var target = append(old);
		assertTrue(dialect.planHashPartitionChange(old, target).sql().getFirst().replaceAll("\\s+", "")
				.contains("FORINDEXIXIN(I3)"));
		index.getSpecifics().put("hirdb.INDEX_TYPE_NAME", "UNKNOWN");
		assertThrows(UnsupportedOperationException.class, () -> dialect.planHashPartitionChange(old, target));
	}

	@Test
	void matrixHashAxisChangeIsRejectedAsNativeProductRestriction() {
		var old = HiRDBPartitionMaintenanceTest.matrix(true, -1);
		var target = HiRDBPartitionMaintenanceTest.matrix(true, 1);
		assertThrows(UnsupportedOperationException.class, () -> dialect.planRangePartitionChange(old, target));
		assertThrows(UnsupportedOperationException.class, () -> dialect.planHashPartitionChange(old, target));
	}

	@Test
	void dynamicHashAppendCoordinatesIndexAndLobWithoutRebuilding() {
		var old = hash(false);
		var blob = new Column("B").setDataType(DataType.BLOB).setLength(1024);
		blob.getSpecifics().putAll(Map.of("hirdb.LOB_PARTITION.1", "L1", "hirdb.LOB_PARTITION.2", "L2"));
		old.getColumns().add(blob);
		var target = append(old);
		target.getColumns().get("B").getSpecifics().put("hirdb.LOB_PARTITION.3", "L3");
		var plan = dialect.planHashPartitionChange(old, target);
		assertFalse(plan.requiresRebalance());
		assertEquals("ALTERTABLEAPP.TADDRDAREAD3FORCOLUMNBIN(L3)FORINDEXIXIN(I3)",
				plan.sql().getFirst().replaceAll("\\s+", ""));
		var operations = dialect.createSqlFactoryRegistry().getSqlFactory(old, SqlType.ALTER)
				.createDiffSql(old.diff(target));
		assertEquals(1, operations.size());
		assertEquals(plan.sql().getFirst(), operations.getFirst().getSqlText());
		var quoted = dialect.createSqlFactoryRegistry().getSqlFactory(old, SqlType.ALTER);
		quoted.getOptions().setForceQuoteNames(true);
		quoted.getOptions().setDecorateSchemaName(false);
		String forced = quoted.createDiffSql(old.diff(target)).getFirst().getSqlText();
		assertTrue(forced.startsWith("ALTER TABLE \"T\" ADD RDAREA \"D3\""));
		assertFalse(forced.contains("APP"));
		target.getIndexes().getFirst().getPartitioning().getPartitions().getFirst().setTableSpaceName("CHANGED");
		assertThrows(IllegalArgumentException.class, () -> dialect.planHashPartitionChange(old, target));
	}

	@Test
	void rebalanceHashIsExplicitAndCannotSilentlyBecomeOrdinaryAlter() throws Exception {
		var old = hash(true);
		var target = append(old);
		var plan = dialect.planHashPartitionChange(old, target);
		assertTrue(plan.requiresRebalance());
		assertThrows(UnsupportedOperationException.class, () -> dialect.createSqlFactoryRegistry()
				.getSqlFactory(old, SqlType.ALTER).createDiffSql(old.diff(target)));
		String ddl = dialect.createSqlFactoryRegistry().createSql(old, SqlType.CREATE).getFirst().getSqlText();
		assertTrue(ddl.contains("FIX HASH HASHA"));
		var nativePlan = dialect.prepareNativeRebalance(target, temporary.resolve("rebalance"));
		assertFalse(nativePlan.supportsCallerTransactionAtomicity());
		var args = nativePlan.command(Path.of("pdrbal.exe"));
		assertEquals("exclusive", args.get(args.indexOf("-k") + 1));
		assertEquals("a", args.get(args.indexOf("-l") + 1));
		assertEquals("100000", args.get(args.indexOf("-c") + 1));
		Files.writeString(nativePlan.manifest(), "changed");
		assertThrows(IOException.class, () -> nativePlan.execute(Path.of("must-not-run.exe"),
				Map.of("PDDIR", "x", "PDUSER", "x"), Duration.ofSeconds(1)));
		assertThrows(UnsupportedOperationException.class,
				() -> dialect.prepareNativeRebalance(hash(false), temporary.resolve("bad")));
		assertThrows(IllegalArgumentException.class,
				() -> dialect.prepareNativeRebalance(target, temporary.resolve("日本語")));
		var pending = target.clone();
		pending.getSpecifics().put("hirdb.CHECK_PEND", "C");
		assertThrows(IllegalArgumentException.class,
				() -> dialect.prepareNativeRebalance(pending, temporary.resolve("pending")));
	}

	@Test
	void nativeBlobAndArraysPreserveBoundariesAndFingerprintLobFiles() throws Exception {
		var t = new Table("T").setSchemaName("APP");
		t.getColumns().add(new Column("ID").setDataType(DataType.INT));
		t.getColumns().add(new Column("B").setDataType(DataType.BLOB).setLength(1024));
		var array = new Column("A").setDataType(DataType.INT).setArrayDimension(1).setArrayDimensionLowerBound(1)
				.setArrayDimensionUpperBound(4);
		t.getColumns().add(array);
		var r = t.getRows().newElement();
		r.put("ID", 1);
		r.put("B", new byte[] { 0, 1, -1 });
		r.put("A", new Integer[] { 1, null, 3, null });
		t.getRows().add(r);
		var p = dialect.prepareNativeLoad(t, temporary.resolve("load"), StandardCharsets.UTF_8);
		assertTrue(Files.readString(p.control()).contains("array elmtype=vv"));
		assertTrue(Files.readString(p.control()).contains("lobdata"));
		assertTrue(Files.readString(p.input()).endsWith(",4,1,,3,\n"));
		assertTrue(p.command(Path.of("pdload.exe")).contains("-k"));
		var lob = p.input().resolveSibling("lob-0-1.bin");
		assertArrayEquals(new byte[] { 0, 1, -1 }, Files.readAllBytes(lob));
		Files.write(lob, new byte[] { 9 });
		assertThrows(IOException.class, () -> p.execute(Path.of("must-not-run.exe"),
				Map.of("PDDIR", "x", "PDUSER", "x"), Duration.ofSeconds(1)));
	}

	@Test
	void invalidNestedOrOversizeNativeArraysFailBeforeLaunch() throws Exception {
		for (Object value : List.of(new int[] { 1, 2, 3 }, new Object[] { List.of(1) })) {
			var t = new Table("T").setSchemaName("APP");
			t.getColumns().add(new Column("A").setDataType(DataType.INT).setArrayDimension(1)
					.setArrayDimensionLowerBound(1).setArrayDimensionUpperBound(2));
			var row = t.getRows().newElement();
			row.put("A", value);
			t.getRows().add(row);
			assertThrows(IOException.class, () -> dialect.prepareNativeLoad(t,
					temporary.resolve(UUID.randomUUID().toString()), StandardCharsets.UTF_8));
		}
	}
}
