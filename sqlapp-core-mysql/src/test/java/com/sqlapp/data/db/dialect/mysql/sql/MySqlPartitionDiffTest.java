/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.mysql.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import com.sqlapp.data.schemas.Partition;
import com.sqlapp.data.schemas.Partitioning;
import com.sqlapp.data.schemas.PartitioningType;
import com.sqlapp.data.schemas.Table;

/**
 * Partitions of a partitioned table are left out of a schema difference unless
 * {@code comparePartitions} is set.
 */
class MySqlPartitionDiffTest {

	private final Dialect dialect = DialectResolver.getInstance().getDialect("mysql", 8, 0, 19);

	private Table table(int partitions) {
		Table table = new Table("events");
		table.setDialect(dialect);
		table.getColumns().add("id", c -> c.setDataType(DataType.INT).setNotNull(true));
		Partitioning partitioning = new Partitioning();
		partitioning.setPartitioningType(PartitioningType.Range);
		partitioning.getPartitioningColumns().add(table.getColumns().get("id"));
		for (int i = 0; i < partitions; i++) {
			partitioning.getPartitions().add(new Partition("p" + i).setHighValue((i + 1) * 100));
		}
		table.setPartitioning(partitioning);
		return table;
	}

	private List<String> sql(Table original, Table target, DefaultSchemaEqualsHandler handler) {
		return dialect.createSqlFactoryRegistry().createSql(original.diff(target, handler)).stream()
				.map(SqlOperation::getSqlText).toList();
	}

	@Test
	void leavesAddedAndDroppedPartitionsOutByDefault() {
		assertEquals(List.of(), sql(table(2), table(3), new DefaultSchemaEqualsHandler()));
		assertEquals(List.of(), sql(table(3), table(2), new DefaultSchemaEqualsHandler()));
		assertTrue(table(2).equals(table(3), new DefaultSchemaEqualsHandler()));
	}

	@Test
	void comparesPartitionsWhenAsked() {
		DefaultSchemaEqualsHandler handler = new DefaultSchemaEqualsHandler().setComparePartitions(true);
		List<String> added = sql(table(2), table(3), handler);
		assertEquals(1, added.size(), added::toString);
		assertTrue(added.get(0).contains("ADD PARTITION") && added.get(0).contains("p2"), added::toString);
		List<String> dropped = sql(table(3), table(2), handler);
		assertEquals(1, dropped.size(), dropped::toString);
		assertTrue(dropped.get(0).contains("DROP PARTITION") && dropped.get(0).contains("p2"), dropped::toString);
	}

	@Test
	void stillChangesThePartitionKey() {
		Table target = table(2);
		target.getPartitioning().setPartitioningType(PartitioningType.List);
		assertTrue(!sql(table(2), target, new DefaultSchemaEqualsHandler()).isEmpty());
	}
}
