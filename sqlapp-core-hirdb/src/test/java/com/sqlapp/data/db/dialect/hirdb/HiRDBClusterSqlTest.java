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
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class HiRDBClusterSqlTest {
	private final com.sqlapp.data.db.sql.SqlFactoryRegistry registry = DialectHolder.defaultDialect
			.createSqlFactoryRegistry();

	private Table table() {
		var table = new Table("T");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		return table;
	}

	private Index cluster(Table table) {
		var index = new Index("(CLUSTER1)").setIndexType(IndexType.Clustered).setTableSpaceName("IDX01");
		index.getColumns().add(new ReferenceColumn("ID").setOrder(Order.Desc));
		table.getIndexes().add(index);
		return index;
	}

	@Test
	void embedsClusterAndCreatesOrdinaryIndexOnlyOnce() {
		var table = table();
		var index = cluster(table);
		index.setUnique(true);
		var ordinary = new Index("IX");
		ordinary.getColumns().add("ID");
		table.getIndexes().add(ordinary);
		var operations = registry.createSql(table, SqlType.CREATE);
		assertEquals(2, operations.size());
		assertTrue(
				operations.getFirst().getSqlText().replace("( ", "(").contains("UNIQUE CLUSTER KEY (ID DESC) IN IDX01"),
				operations.toString());
		assertFalse(operations.getFirst().getSqlText().contains("CLUSTER1"));
		assertTrue(operations.getLast().getSqlText().contains("CREATE INDEX IX"));
	}

	@Test
	void primaryClusterRetainsOrderAndRejectsIndependentChanges() {
		var table = table();
		var key = new UniqueConstraint("PK").setPrimaryKey(true).setIndexType(IndexType.Clustered);
		key.getColumns().add(new ReferenceColumn("ID").setOrder(Order.Desc));
		table.getConstraints().add(key);
		var ddl = registry.createSql(table, SqlType.CREATE).getFirst().getSqlText().replace("( ", "(");
		assertTrue(ddl.contains("PRIMARY CLUSTER KEY (ID DESC)"), ddl);
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(key, SqlType.CREATE));
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(key, SqlType.DROP));
	}

	@Test
	void rejectsMultipleClustersAndInvalidColumns() {
		var table = table();
		cluster(table);
		var second = new Index("SECOND").setIndexType(IndexType.Clustered);
		second.getColumns().add("ID");
		table.getIndexes().add(second);
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.CREATE));
		table.getIndexes().remove(second);
		table.getIndexes().getFirst().getColumns().clear();
		table.getIndexes().getFirst().getColumns().add("MISSING");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.CREATE));
	}

	@Test
	void rejectsStandaloneClusterIndexCreationAndDrop() {
		var index = cluster(table());
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(index, SqlType.CREATE));
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(index, SqlType.DROP));
	}
}
