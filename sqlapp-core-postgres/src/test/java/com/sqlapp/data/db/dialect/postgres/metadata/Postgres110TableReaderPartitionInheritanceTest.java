/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.postgres.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.StringReader;
import java.io.StringWriter;
import java.sql.SQLException;
import java.sql.Types;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.sql.rowset.CachedRowSet;
import javax.sql.rowset.RowSetMetaDataImpl;
import javax.sql.rowset.RowSetProvider;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.postgres.DialectHolder;
import com.sqlapp.data.schemas.SchemaUtils;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.ExResultSet;

/**
 * Columns, constraints and indexes a partition inherits from its parent, read
 * from {@code partitionInheritance110.sql}.
 */
class Postgres110TableReaderPartitionInheritanceTest {

	private static final String[] NAMES = { "schema_name", "table_name", "object_type", "object_name", "is_local",
			"inherit_count", "local_not_null", "local_default" };

	@Test
	void marksInheritedObjects() throws Exception {
		Table table = partition();
		read(table, new String[][] { //
				{ "public", "events_2024", "COLUMN", "id", "false", "1", "false", "false" },
				{ "public", "events_2024", "COLUMN", "note", "false", "1", "true", "true" },
				{ "public", "events_2024", "CONSTRAINT", "events_2024_pkey", "false", "1", "false", "false" },
				{ "public", "events_2024", "CONSTRAINT", "events_note_check", "false", "1", "false", "false" },
				{ "public", "events_2024", "CONSTRAINT", "events_2024_local_check", "true", "0", "false", "false" },
				{ "public", "events_2024", "INDEX", "events_2024_note_idx", "false", "1", "false", "false" },
				{ "public", "other", "COLUMN", "id", "false", "1", "false", "false" } });
		assertEquals("true",
				table.getColumns().get("id").getSpecifics().get(Postgres100TableReader.INHERITED_SPECIFIC));
		assertNull(table.getColumns().get("id").getSpecifics()
				.get(Postgres100TableReader.PARTITION_LOCAL_NOT_NULL_SPECIFIC));
		assertEquals("true", table.getColumns().get("note").getSpecifics()
				.get(Postgres100TableReader.PARTITION_LOCAL_NOT_NULL_SPECIFIC));
		assertEquals("true", table.getColumns().get("note").getSpecifics()
				.get(Postgres100TableReader.PARTITION_LOCAL_DEFAULT_SPECIFIC));
		assertEquals("true", table.getConstraints().get("events_2024_pkey").getSpecifics()
				.get(Postgres100TableReader.INHERITED_SPECIFIC));
		assertEquals("true", table.getConstraints().get("events_note_check").getSpecifics()
				.get(Postgres100TableReader.INHERITED_SPECIFIC));
		assertNull(table.getConstraints().get("events_2024_local_check").getSpecifics()
				.get(Postgres100TableReader.INHERITED_SPECIFIC));
		assertEquals("true", table.getIndexes().get("events_2024_note_idx").getSpecifics()
				.get(Postgres100TableReader.INHERITED_SPECIFIC));
		assertNull(table.getIndexes().get("events_2024_local_idx").getSpecifics()
				.get(Postgres100TableReader.INHERITED_SPECIFIC));
	}

	@Test
	void keepsMarksThroughXml() throws Exception {
		Table table = partition();
		read(table, new String[][] { //
				{ "public", "events_2024", "COLUMN", "note", "false", "1", "true", "false" },
				{ "public", "events_2024", "CONSTRAINT", "events_2024_pkey", "false", "1", "false", "false" },
				{ "public", "events_2024", "INDEX", "events_2024_note_idx", "false", "1", "false", "false" } });
		StringWriter writer = new StringWriter();
		table.writeXml(writer);
		Table read = SchemaUtils.readXml(new StringReader(writer.toString()));
		assertEquals("true", read.getColumns().get("note").getSpecifics()
				.get(Postgres100TableReader.PARTITION_LOCAL_NOT_NULL_SPECIFIC));
		assertEquals("true", read.getConstraints().get("events_2024_pkey").getSpecifics()
				.get(Postgres100TableReader.INHERITED_SPECIFIC));
		assertEquals("true", read.getIndexes().get("events_2024_note_idx").getSpecifics()
				.get(Postgres100TableReader.INHERITED_SPECIFIC));
		assertEquals("events", read.getPartitionParent().getTableName());
		assertEquals(table, read);
	}

	private static Table partition() {
		Table table = new Table("events_2024");
		table.setSchemaName("public");
		table.getColumns().add("id", c -> c.setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add("note", c -> c.setDataType(DataType.VARCHAR).setLength(10));
		table.getConstraints().addUniqueConstraint("events_2024_pkey", true, table.getColumns().get("id"));
		table.getConstraints().addCheckConstraint("events_note_check", "note <> ''");
		table.getConstraints().addCheckConstraint("events_2024_local_check", "id > 0");
		table.getIndexes().add("events_2024_note_idx", table.getColumns().get("note"));
		table.getIndexes().add("events_2024_local_idx", table.getColumns().get("id"));
		Table parent = new Table("events");
		parent.setSchemaName("public");
		table.setPartitionParent(parent, "1", "100");
		return table;
	}

	private static void read(Table table, String[][] rows) throws SQLException {
		Map<String, Table> partitions = new LinkedHashMap<>();
		partitions.put(Postgres100TableReader.partitionKey("public", table.getName()), table);
		TestReader reader = new TestReader();
		CachedRowSet rowSet = rowSet(rows);
		ExResultSet rs = new ExResultSet(rowSet);
		while (rs.next()) {
			reader.setInherited(partitions, rs);
		}
	}

	private static CachedRowSet rowSet(String[][] rows) throws SQLException {
		RowSetMetaDataImpl metadata = new RowSetMetaDataImpl();
		metadata.setColumnCount(NAMES.length);
		for (int i = 0; i < NAMES.length; i++) {
			metadata.setColumnName(i + 1, NAMES[i]);
			metadata.setColumnLabel(i + 1, NAMES[i]);
			metadata.setColumnType(i + 1, i == 5 ? Types.INTEGER : i >= 4 ? Types.BOOLEAN : Types.VARCHAR);
		}
		CachedRowSet rowSet = RowSetProvider.newFactory().createCachedRowSet();
		rowSet.setMetaData(metadata);
		for (String[] row : rows) {
			rowSet.moveToInsertRow();
			for (int i = 0; i < NAMES.length; i++) {
				if (i == 5) {
					rowSet.updateInt(NAMES[i], Integer.parseInt(row[i]));
				} else if (i >= 4) {
					rowSet.updateBoolean(NAMES[i], Boolean.parseBoolean(row[i]));
				} else {
					rowSet.updateString(NAMES[i], row[i]);
				}
			}
			rowSet.insertRow();
			rowSet.moveToCurrentRow();
		}
		rowSet.beforeFirst();
		return rowSet;
	}

	private static class TestReader extends Postgres110TableReader {
		TestReader() {
			super(DialectHolder.postgreSQL110);
		}
	}
}
