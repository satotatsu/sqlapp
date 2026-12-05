package com.sqlapp.data.db.dialect.postgres.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.sql.SQLException;
import java.sql.Types;

import javax.sql.rowset.CachedRowSet;
import javax.sql.rowset.RowSetMetaDataImpl;
import javax.sql.rowset.RowSetProvider;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.postgres.DialectHolder;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.ExResultSet;

/**
 * Partition bounds read from {@code pg_get_expr(relpartbound)}.
 */
class Postgres110TableReaderPartitionBoundTest {

	@Test
	void readsRangeBound() throws Exception {
		Table table = read("events_2024_01", "FOR VALUES FROM ('2024-01-01') TO ('2024-02-01')");

		assertParent(table);
		assertEquals("'2024-01-01'", table.getPartitionParent().getLowValue());
		assertEquals("'2024-02-01'", table.getPartitionParent().getHighValue());
		assertNull(table.getSpecifics().get(Postgres100TableReader.PARTITION_BOUND_SPECIFIC));
	}

	@Test
	void readsListBound() throws Exception {
		Table table = read("events_jp", "FOR VALUES IN ('JP', 'KR')");

		assertParent(table);
		assertNull(table.getPartitionParent().getLowValue());
		assertEquals("'JP', 'KR'", table.getPartitionParent().getHighValue());
		assertNull(table.getSpecifics().get(Postgres100TableReader.PARTITION_BOUND_SPECIFIC));
	}

	@Test
	void readsDefaultPartition() throws Exception {
		Table table = read("events_default", "DEFAULT");

		assertParent(table);
		assertNull(table.getPartitionParent().getLowValue());
		assertNull(table.getPartitionParent().getHighValue());
		assertEquals("DEFAULT", table.getSpecifics().get(Postgres100TableReader.PARTITION_BOUND_SPECIFIC));
	}

	@Test
	void readsHashBound() throws Exception {
		Table table = read("events_h1", "FOR VALUES WITH (modulus 4, remainder 1)");

		assertParent(table);
		assertNull(table.getPartitionParent().getLowValue());
		assertNull(table.getPartitionParent().getHighValue());
		assertEquals("FOR VALUES WITH (modulus 4, remainder 1)",
				table.getSpecifics().get(Postgres100TableReader.PARTITION_BOUND_SPECIFIC));
	}

	private static void assertParent(Table table) {
		assertNotNull(table.getPartitionParent());
		assertEquals("events", table.getPartitionParent().getTableName());
		assertEquals("public", table.getPartitionParent().getSchemaName());
	}

	private static Table read(String tableName, String partitionExpression) throws SQLException {
		return new TestReader().read(new ExResultSet(rowSet(tableName, partitionExpression)));
	}

	private static CachedRowSet rowSet(String tableName, String partitionExpression) throws SQLException {
		String[] names = { "table_name", "schema_name", "remarks", "table_id", "partition_expression",
				"parent_table_name", "parent_schema_name" };
		RowSetMetaDataImpl metadata = new RowSetMetaDataImpl();
		metadata.setColumnCount(names.length);
		for (int i = 0; i < names.length; i++) {
			metadata.setColumnName(i + 1, names[i]);
			metadata.setColumnLabel(i + 1, names[i]);
			metadata.setColumnType(i + 1, Types.VARCHAR);
		}
		CachedRowSet rowSet = RowSetProvider.newFactory().createCachedRowSet();
		rowSet.setMetaData(metadata);
		rowSet.moveToInsertRow();
		rowSet.updateString("table_name", tableName);
		rowSet.updateString("schema_name", "public");
		rowSet.updateString("remarks", "");
		rowSet.updateString("table_id", "100");
		rowSet.updateString("partition_expression", partitionExpression);
		rowSet.updateString("parent_table_name", "events");
		rowSet.updateString("parent_schema_name", "public");
		rowSet.insertRow();
		rowSet.moveToCurrentRow();
		rowSet.beforeFirst();
		rowSet.next();
		return rowSet;
	}

	private static class TestReader extends Postgres110TableReader {
		TestReader() {
			super(DialectHolder.postgreSQL110);
		}

		Table read(ExResultSet resultSet) throws SQLException {
			return createTable(resultSet);
		}
	}
}
