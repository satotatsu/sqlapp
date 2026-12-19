/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.mysql.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.partition.ExistingPartition;
import com.sqlapp.data.db.partition.PartitionBound;
import com.sqlapp.data.db.partition.PartitionBoundValue;
import com.sqlapp.data.db.partition.ParentTableIdentity;
import com.sqlapp.data.schemas.Partition;
import com.sqlapp.data.schemas.PartitioningType;
import com.sqlapp.data.schemas.Table;

class MySqlPartitionDdlFactoryTest {

	private final MySqlPartitionDdlFactory factory = new MySqlPartitionDdlFactory();

	private static Table parent() {
		return MySqlPartitionKeysTest.table(PartitioningType.Range, "date", "to_days(`created`)");
	}

	private static PartitionBound bound(LocalDate lower, LocalDate upper) {
		return PartitionBound.range(List.of(PartitionBoundValue.of(lower.toString(), lower)),
				List.of(PartitionBoundValue.of(upper.toString(), upper)), null);
	}

	@Test
	void addsAPartitionWithoutBlockingWrites() {
		String sql = factory.createPartition(parent(), new Table("orders_p202402"),
				bound(LocalDate.of(2024, 2, 1), LocalDate.of(2024, 3, 1))).get(0).getSqlText();
		assertEquals("ALTER TABLE `shop`.`orders` ALGORITHM=INPLACE, LOCK=NONE, ADD PARTITION "
				+ "(PARTITION `orders_p202402` VALUES LESS THAN (739311))", sql);
	}

	@Test
	void splitsThePartitionUpToMaxvalue() {
		String sql = factory.splitUnboundedPartition(parent(), new Table("orders_p202402"),
				bound(LocalDate.of(2024, 2, 1), LocalDate.of(2024, 3, 1)), "pmax").get(0).getSqlText();
		assertEquals("ALTER TABLE `shop`.`orders` LOCK=SHARED, REORGANIZE PARTITION `pmax` INTO "
				+ "(PARTITION `orders_p202402` VALUES LESS THAN (739311), PARTITION `pmax` VALUES LESS THAN (MAXVALUE))",
				sql);
	}

	@Test
	void countsTheRowsOfAPartitionUpToALimit() {
		assertEquals("SELECT COUNT(*) FROM (SELECT 1 FROM `shop`.`orders` PARTITION (`p``max`) LIMIT 11) "
				+ "rows_of_partition", factory.countUnboundedRows(parent(), "p`max", 11));
		assertThrows(IllegalArgumentException.class, () -> factory.countUnboundedRows(parent(), "pmax", 0));
	}

	@Test
	void detachesByExchangeIntoATableOfTheSameName() {
		List<String> sql = factory
				.detachPartition(parent(), new Table("orders_p202401"),
						com.sqlapp.data.db.partition.PartitionDdlFactory.DetachMode.NORMAL)
				.stream().map(com.sqlapp.data.db.sql.SqlOperation::getSqlText).toList();
		assertEquals(List.of("CREATE TABLE `shop`.`orders_p202401` LIKE `shop`.`orders`",
				"ALTER TABLE `shop`.`orders_p202401` REMOVE PARTITIONING",
				"LOCK TABLES `shop`.`orders` WRITE, `shop`.`orders_p202401` WRITE",
				"ALTER TABLE `shop`.`orders` EXCHANGE PARTITION `orders_p202401` WITH TABLE `shop`.`orders_p202401`",
				"ALTER TABLE `shop`.`orders` DROP PARTITION `orders_p202401`", "UNLOCK TABLES"), sql);
		// the finish of an interrupted detach lists the same statements
		assertEquals(sql,
				factory.detachPartition(parent(), new Table("orders_p202401"),
						com.sqlapp.data.db.partition.PartitionDdlFactory.DetachMode.FINALIZE).stream()
						.map(com.sqlapp.data.db.sql.SqlOperation::getSqlText).toList());
		assertThrows(IllegalArgumentException.class, () -> factory.detachPartition(parent(), new Table("p"),
				com.sqlapp.data.db.partition.PartitionDdlFactory.DetachMode.CONCURRENTLY));
		assertEquals(true,
				factory.requiresNoTransaction(com.sqlapp.data.db.partition.PartitionDdlFactory.DetachMode.NORMAL));
		assertEquals(true, factory.finishesPendingDetaches());
	}

	@Test
	void archivesByRenameAndDrops() {
		Table detached = new Table("orders_p202401");
		detached.setSchemaName("shop");
		assertEquals("RENAME TABLE `shop`.`orders_p202401` TO `arch`.`orders_p202401`",
				factory.archiveTable(detached, "arch").get(0).getSqlText());
		assertEquals("DROP TABLE `shop`.`orders_p202401`", factory.dropTable(detached).get(0).getSqlText());
	}

	@Test
	void namesOfInnoDb() {
		assertEquals("a$b", MySqlPartitionApplySupport.fromInnodbName("a@0024b"));
		assertEquals("orders_1", MySqlPartitionApplySupport.fromInnodbName("orders_1"));
		assertEquals("a@0024b", MySqlPartitionApplySupport.innodbName("a$b"));
		assertTrue(MySqlPartitionApplySupport.isPlain("Orders_p2024$"));
		assertFalse(MySqlPartitionApplySupport.isPlain("orders-p"));
		assertFalse(MySqlPartitionApplySupport.isPlain("\u3042"));
	}

	@Test
	void inspectorReadsUpperBoundsAsDates() {
		Table parent = parent();
		Partition p1 = new Partition("orders_p202401");
		p1.setHighValue("739282");
		Partition p2 = new Partition("orders_p202402");
		p2.setHighValue("739311");
		Partition max = new Partition("pmax");
		max.setHighValue("MAXVALUE");
		parent.getPartitioning().getPartitions().add(p1);
		parent.getPartitioning().getPartitions().add(p2);
		parent.getPartitioning().getPartitions().add(max);
		List<ExistingPartition> partitions = new MySqlPartitionInspector().partitionsOf(parent, List.of());
		assertEquals(3, partitions.size());
		assertEquals(PartitionBoundValue.Kind.MINVALUE, partitions.get(0).bound().lower().get(0).kind());
		assertEquals("2024-02-01", partitions.get(0).bound().upper().get(0).literal());
		assertEquals("2024-02-01", partitions.get(1).bound().lower().get(0).literal());
		assertEquals(PartitionBoundValue.Kind.MAXVALUE, partitions.get(2).bound().upper().get(0).kind());
	}

	@Test
	void lockNamesFitMySql() {
		String name = MySqlPartitionApplySupport.lockName(new ParentTableIdentity(1, "s".repeat(64), "t".repeat(64)));
		assertEquals(57, name.length());
		assertEquals(name,
				MySqlPartitionApplySupport.lockName(new ParentTableIdentity(2, "s".repeat(64), "t".repeat(64))));
		assertEquals("ord@0040ers_1@3042", MySqlPartitionApplySupport.innodbName("ord@ers_1\u3042"));
		assertEquals(1, MySqlPartitionApplySupport.seconds(java.time.Duration.ofMillis(10)));
		assertEquals(3, MySqlPartitionApplySupport.seconds(java.time.Duration.ofMillis(2001)));
		assertEquals(2, MySqlPartitionApplySupport.seconds(java.time.Duration.ofSeconds(2)));
	}

	@Test
	void limitsDdlByTheQueryTimeout() {
		MySqlPartitionApplySupport support = new MySqlPartitionApplySupport();
		assertEquals(0, support.queryTimeoutSeconds(null));
		assertEquals(2, support.queryTimeoutSeconds(java.time.Duration.ofMillis(1500)));
		assertEquals(com.sqlapp.data.db.partition.PartitionApplySupport.FailureKind.STATEMENT_TIMEOUT,
				support.classify(new java.sql.SQLTimeoutException("Statement cancelled due to timeout", "70100")));
		assertEquals(com.sqlapp.data.db.partition.PartitionApplySupport.FailureKind.LOCK_TIMEOUT,
				support.classify(new java.sql.SQLException("Lock wait timeout exceeded", "HY000", 1205)));
		assertEquals(com.sqlapp.data.db.partition.PartitionApplySupport.FailureKind.CONNECTION,
				support.classify(new java.sql.SQLException("Communications link failure", "08S01")));
	}
}
