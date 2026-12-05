/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.transfer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.IndexType;
import com.sqlapp.data.schemas.Table;

/**
 * Index types of another product that the target does not keep are dropped
 * before CREATE.
 */
class TransferIndexTypeTest {
	private static Table table() {
		final Table table = new Table("orders");
		table.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("tags").setDataType(DataType.VARCHAR).setLength(100));
		table.getColumns().add(new Column("label").setDataType(DataType.VARCHAR).setLength(20));
		table.setPrimaryKey("PK_orders", table.getColumns().get("id"));
		table.getConstraints().getPrimaryKeyConstraint().setIndexType(IndexType.Clustered);
		table.getIndexes().add("orders_tags", table.getColumns().get("tags")).setIndexType(IndexType.FullText);
		table.getIndexes().add("orders_label", table.getColumns().get("label")).setIndexType(IndexType.BTree);
		return table;
	}

	@Test
	void mysqlKeepsItsOwnTypesAndDropsClustered() {
		final var mysql = DialectResolver.getInstance().getDialect("MySQL", 8, 4, 0);
		final Table table = table();
		final List<String> warnings = new ArrayList<>();
		TransferSchemaPreparation.dropForeignIndexTypes(table, mysql, TransferJobConfiguration.CompatibilityPolicy.WARN,
				warnings);
		assertNull(table.getConstraints().getPrimaryKeyConstraint().getIndexType());
		assertEquals(IndexType.FullText, table.getIndexes().get("orders_tags").getIndexType());
		assertEquals(IndexType.BTree, table.getIndexes().get("orders_label").getIndexType());
		assertEquals(1, warnings.size(), warnings.toString());
		assertTrue(warnings.getFirst().startsWith(TransferSchemaChangeChecks.INDEX_TYPE), warnings.getFirst());
		assertTrue(warnings.getFirst().contains("'PK_orders' (Clustered)"), warnings.getFirst());
		final String sql = mysql.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).getFirst().getSqlText();
		assertTrue(sql.contains("PRIMARY KEY"), sql);
	}

	@Test
	void targetsWithoutDeclaredTypesUseTheirDefaultsAndBtreeIsSilent() {
		final var postgres = DialectResolver.getInstance().getDialect("PostgreSQL", 17, 0, 0);
		final Table table = table();
		final List<String> warnings = new ArrayList<>();
		TransferSchemaPreparation.dropForeignIndexTypes(table, postgres,
				TransferJobConfiguration.CompatibilityPolicy.WARN, warnings);
		assertNull(table.getIndexes().get("orders_label").getIndexType());
		assertNull(table.getIndexes().get("orders_tags").getIndexType());
		assertEquals(1, warnings.size(), warnings.toString());
		assertTrue(warnings.getFirst().contains("'orders_tags' (FullText)")
				&& warnings.getFirst().contains("'PK_orders' (Clustered)")
				&& !warnings.getFirst().contains("orders_label"), warnings.getFirst());
		final List<String> none = new ArrayList<>();
		final Table plain = new Table("plain");
		plain.getColumns().add(new Column("id").setDataType(DataType.INT));
		TransferSchemaPreparation.dropForeignIndexTypes(plain, postgres,
				TransferJobConfiguration.CompatibilityPolicy.WARN, none);
		assertTrue(none.isEmpty());
	}
}
