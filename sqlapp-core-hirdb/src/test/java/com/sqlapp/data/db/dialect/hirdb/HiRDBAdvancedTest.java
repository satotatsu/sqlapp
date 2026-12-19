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

import static com.sqlapp.data.db.dialect.hirdb.FakeJdbc.row;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class HiRDBAdvancedTest {
	@Test
	void dividedIndexMetadataUsesOneAdditionalQueryForTheWholeSet() {
		var calls = new AtomicInteger();
		var queries = new ArrayList<String>();
		var connection = FakeJdbc.connection(calls, queries, sql -> {
			var rows = new ArrayList<Map<String, Object>>();
			for (String table : List.of("T", "U")) {
				if (sql.contains("SQL_DIV_INDEX")) {
					for (int n = 1; n <= 2; n++)
						rows.add(row("TABLE_SCHEMA", "APP", "TABLE_NAME", table, "INDEX_NAME", "IX_" + table, "DIV_NO",
								n, "RDAREA_NAME", n == 1 ? "A" : "B"));
				} else
					rows.add(
							row("TABLE_SCHEMA", "APP", "TABLE_NAME", table, "INDEX_NAME", "IX_" + table, "DCOLUMN_NAME",
									"ID", "COLUMN_NAME", "ID", "ASC_DESC", "A", "COLUMN_COUNT", 1, "INDEX_ORDER", 1));
			}
			return rows;
		});
		var reader = new com.sqlapp.data.db.dialect.hirdb.metadata.HiRDBIndexReader(dialect);
		reader.setReaderOptions(new com.sqlapp.data.db.metadata.ReaderOptions());
		var indexes = reader.getAll(connection);
		assertEquals(2, calls.get());
		assertEquals(2, indexes.size());
		assertEquals("B", indexes.getLast().getPartitioning().getPartitions().getLast().getTableSpaceName());
	}

	@Test
	void hashPartitionsRejectBoundsAndIncompleteIndexPlacement() {
		var table = range();
		var layout = table.getPartitioning();
		layout.setPartitioningType(PartitioningType.Hash);
		var r = dialect.createSqlFactoryRegistry();
		assertThrows(IllegalArgumentException.class, () -> r.createSql(table, SqlType.CREATE));
		for (var part : layout.getPartitions())
			part.setHighValue((String) null);
		assertTrue(r.createSql(table, SqlType.CREATE).getFirst().getSqlText().contains("HASH HASH1 BY ID"));
		var index = new Index("IX");
		index.getColumns().add("ID");
		table.getIndexes().add(index);
		assertThrows(IllegalArgumentException.class, () -> r.createSql(index, SqlType.CREATE));
	}

	@Test
	void accountFactoriesRequireSecretsAndRejectDelegation() {
		var r = dialect.createSqlFactoryRegistry();
		var u = new User("TEST");
		assertThrows(IllegalArgumentException.class, () -> r.createSql(u, SqlType.CREATE));
		u.setPassword("Abc123");
		assertEquals("GRANT CONNECT TO TEST IDENTIFIED BY \"Abc123\"",
				r.createSql(u, SqlType.CREATE).getFirst().getSqlText());
		assertEquals("REVOKE CONNECT FROM TEST", r.createSql(u, SqlType.DROP).getFirst().getSqlText());
		var p = new UserPrivilege().setGranteeName("TEST").setPrivilege("DBA");
		assertEquals("GRANT DBA TO TEST", r.createSql(p, SqlType.GRANT).getFirst().getSqlText());
		p.setAdmin(true);
		assertThrows(UnsupportedOperationException.class, () -> r.createSql(p, SqlType.GRANT));
	}

	@Test
	void userMetadataIsBatchedAndSchemaOwnershipIsNotAnExplicitGrant() {
		var calls = new AtomicInteger();
		var c = FakeJdbc.connection(calls, new ArrayList<>(),
				sql -> List.of(row("USER_ID", "APP", "DBA_PRIVILEGE", "Y", "SCHEMA_PRIVILEGE", "S")));
		var reader = dialect.getCatalogReader().getUserPrivilegeReader();
		assertEquals(List.of("CONNECT", "DBA"), reader.getAll(c).stream().map(UserPrivilege::getPrivilege).toList());
		assertEquals(1, calls.get());
	}

	@Test
	void inheritedTypeMetadataRetainsParent() {
		var value = attribute(1);
		value.put("N_ATTR", 1);
		value.put("SOURCE_SCHEMA", "APP");
		value.put("SOURCE_NAME", "PARENT");
		var type = dialect.getCatalogReader().getSchemaReader().getTypeReader()
				.getAll(FakeJdbc.connection(new AtomicInteger(), new ArrayList<>(), sql -> List.of(value))).getFirst();
		assertEquals("PARENT", type.getSpecifics().get("hirdb.SOURCE_NAME"));
		assertTrue(dialect.createSqlFactoryRegistry().createSql(type, SqlType.CREATE).getFirst().getSqlText()
				.contains("UNDER APP.PARENT"));
	}

	private final HiRDB dialect = (HiRDB) DialectHolder.defaultDialect;

	private Table range() {
		var table = new Table("T");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		var p = new Partitioning(PartitioningType.Range);
		p.getPartitioningColumns().add("ID");
		p.getPartitions()
				.add(new Partition("P1").setTableSpaceName("A").setHighValue("100").setHighValueInclusive(true));
		p.getPartitions().add(new Partition("P2").setTableSpaceName("B").setHighValue("MAXVALUE"));
		table.setPartitioning(p);
		return table;
	}

	@Test
	void rangeGenerationRejectsLossyBoundsAndPlacement() {
		var table = range();
		var registry = dialect.createSqlFactoryRegistry();
		assertTrue(registry.createSql(table, SqlType.CREATE).getFirst().getSqlText().contains("PARTITIONED BY ID"));
		var first = table.getPartitioning().getPartitions().getFirst();
		first.setHighValueInclusive(false);
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(table, SqlType.CREATE));
		first.setHighValueInclusive(true).setHighValue("100.5");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.CREATE));
		first.setHighValue("2147483648");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.CREATE));
		first.setHighValue("100");
		table.getPartitioning().getPartitions().getLast().setTableSpaceName("A");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.CREATE));
	}

	@Test
	void partitionMetadataIsBatchedAndRequiresTerminalRange() {
		var calls = new AtomicInteger();
		var queries = new ArrayList<String>();
		var parts = new ArrayList<Map<String, Object>>();
		for (String name : List.of("T", "U"))
			for (int i = 1; i <= 2; i++)
				parts.add(row("TABLE_SCHEMA", "APP", "TABLE_NAME", name, "DIV_TYPE", "P", "DCOLUMN_NAME", "ID",
						"DIV_NO", i, "DCOND", i == 1 ? "<=" : "", "DCVALUES", i == 1 ? " 100" : null, "RDAREA_NAME",
						i == 1 ? "A" : "B"));
		var connection = FakeJdbc.connection(calls, queries,
				sql -> sql.contains("SQL_DIV_TABLE") ? parts
						: List.of(row("TABLE_SCHEMA", "APP", "TABLE_NAME", "T", "N_CHECK", 0, "DCOLUMN_NAME", "ID"),
								row("TABLE_SCHEMA", "APP", "TABLE_NAME", "U", "N_CHECK", 0, "DCOLUMN_NAME", "ID")));
		var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
		var tables = reader.getAll(connection);
		assertEquals(2, calls.get());
		assertEquals(2, tables.size());
		assertEquals("MAXVALUE", tables.getFirst().getPartitioning().getPartitions().getLast().getHighValue());
		parts.removeLast();
		assertThrows(RuntimeException.class, () -> reader.getAll(connection));
	}

	private Map<String, Object> attribute(int ordinal) {
		return row("TYPE_SCHEMA", "APP", "TYPE_NAME", "T", "N_ATTR", 2, "N_METHODS", 0, "N_LOB_ATTR", 0,
				"CONSTRUCTOR_VISIBILITY", "PUBLIC", "OBJECT_NAME", ordinal == 1 ? "X" : "Y", "PARAMETER_NAME",
				ordinal == 1 ? "X" : "Y", "ORDINAL_POSITION", ordinal, "ENCAPSULATION_LEVEL",
				ordinal == 1 ? "PUBLIC" : "PRIVATE", "PARAM_DATA_TYPE", ordinal == 1 ? "INTEGER" : "VARCHAR",
				"PARAM_DATA_LENGTH", ordinal == 1 ? "4" : "20", "MAX_ELM", null, "PARMCSET_NAME", null,
				"PARAMETER_MODE", null);
	}

	@Test
	void typeAttributesAndVisibilityReadInOneQuery() {
		var calls = new AtomicInteger();
		var queries = new ArrayList<String>();
		var values = new ArrayList<>(List.of(attribute(1), attribute(2)));
		var connection = FakeJdbc.connection(calls, queries, sql -> values);
		var reader = dialect.getCatalogReader().getSchemaReader().getTypeReader();
		var type = reader.getAllFull(connection).getFirst();
		assertEquals(1, calls.get());
		assertEquals(2, type.getColumns().size());
		assertTrue(dialect.createSqlFactoryRegistry().createSql(type, SqlType.CREATE).getFirst().getSqlText()
				.contains("CONSTRUCTOR PUBLIC"));
		values.removeLast();
		assertThrows(RuntimeException.class, () -> reader.getAll(connection));
	}

	@Test
	void inheritedAndMissingMethodSourcesFailBeforePartialReconstruction() {
		var reader = dialect.getCatalogReader().getSchemaReader().getTypeReader();
		for (var values : List.of(attribute(1), attribute(2))) {
			values.put("N_METHODS", 1);
			var connection = FakeJdbc.connection(new AtomicInteger(), new ArrayList<>(),
					sql -> sql.startsWith("SELECT ROUTINE_SCHEMA") ? List.of() : List.of(values));
			assertThrows(RuntimeException.class, () -> reader.getAll(connection));
		}
	}

	@Test
	void memberSourcesAreBatchedIntoExecutableTypeDefinition() {
		var calls = new AtomicInteger();
		var value = attribute(1);
		value.put("N_ATTR", 1);
		value.put("N_METHODS", 1);
		byte[] source = "FUNCTION F() RETURNS INT LANGUAGE SQL BEGIN RETURN 7; END"
				.getBytes(java.nio.charset.StandardCharsets.UTF_8);
		var method = row("ROUTINE_SCHEMA", "APP", "ROUTINE_ADT_NAME", "T", "ENCAPSULATION_LEVEL", "PUBLIC",
				"DEF_SOURCE", source, "SOURCE_SIZE", source.length, "ROUTINE_VALID", "Y");
		var connection = FakeJdbc.connection(calls, new ArrayList<>(),
				sql -> sql.startsWith("SELECT ROUTINE_SCHEMA") ? List.of(method) : List.of(value));
		var configured = dialect.withOptions(Map.of(HiRDB.METADATA_CHARSET_OPTION, "UTF-8"));
		var type = configured.getCatalogReader().getSchemaReader().getTypeReader().getAllFull(connection).getFirst();
		assertEquals(2, calls.get());
		assertTrue(type.getDefinition().getFirst().contains("PUBLIC FUNCTION F()"));
		assertEquals(type.getDefinition().getFirst(),
				configured.createSqlFactoryRegistry().createSql(type, SqlType.CREATE).getFirst().getSqlText());
	}

	@Test
	void privilegeReaderSkipsImplicitOwnerRightsAndUsesOneQuery() {
		var calls = new AtomicInteger();
		var connection = FakeJdbc.connection(calls, new ArrayList<>(),
				sql -> List.of(row("TABLE_SCHEMA", "APP", "TABLE_NAME", "T", "GRANTEE", "PUBLIC", "GRANTOR", "APP",
						"SELECT_PRIVILEGE", "Y", "INSERT_PRIVILEGE", "N", "UPDATE_PRIVILEGE", "G", "DELETE_PRIVILEGE",
						"N")));
		var rights = dialect.getCatalogReader().getObjectPrivilegeReader().getAll(connection);
		assertEquals(1, calls.get());
		assertEquals(1, rights.size());
		assertEquals("SELECT", rights.getFirst().getPrivilege());
		assertFalse(rights.getFirst().isGrantable());
		assertFalse(rights.getFirst().isHierachy());
	}

	@Test
	void privilegeFactoriesRejectUnsupportedSemantics() {
		var model = dialect.createTablePrivilege("APP", "T", "PUBLIC", "SELECT");
		var registry = dialect.createSqlFactoryRegistry();
		assertEquals("GRANT SELECT ON APP.T TO PUBLIC",
				registry.createSql(model, SqlType.GRANT).getFirst().getSqlText());
		assertEquals("REVOKE SELECT ON APP.T FROM PUBLIC",
				registry.createSql(model, SqlType.REVOKE).getFirst().getSqlText());
		model.setGrantable(true);
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(model, SqlType.GRANT));
		model.setGrantable(false).setHierachy(true);
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(model, SqlType.GRANT));
	}
}
