package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.*;
import com.sqlapp.jdbc.bulk.*;
import com.sqlapp.data.db.dialect.databricks.bulk.DatabricksBulkInsertExecutor;

class DatabricksNativeBulkTest {
	private final Databricks d = Databricks.fromServerVersion("2026.46", true);

	private Table table() {
		Table t = new Table("target").setDialect(d).setCatalogName("c").setSchemaName("s");
		t.getColumns().add(new Column("a b").setDataType(DataType.INT));
		t.getColumns().add(new Column("amount").setDataType(DataType.DECIMAL).setLength(3).setScale(1));
		Column json = new Column("nested value");
		d.setDbType("ARRAY<DECIMAL(3,1)>", null, null, json);
		t.getColumns().add(json);
		return t;
	}

	private void row(Table t, int id, String amount, String json) {
		Row r = t.newRow();
		r.put("a b", id);
		r.put("amount", new BigDecimal(amount));
		r.put("nested value", json);
		t.getRows().add(r);
	}

	@Test
	void chunksNativeWritesAndRetainsQuotedNamesTypesAndSourceValues() throws Exception {
		Table t = table();
		for (int i = 0; i < 5; i++)
			row(t, i, "1.2", "[1.20,null]");
		Fixture f = new Fixture(3);
		assertEquals(5, new DatabricksBulkInsertExecutor(d).execute(f.connection(), t,
				BulkOption.builder().batchSize(2).build()));
		assertEquals(3, f.sql.size());
		assertTrue(f.sql.getFirst().contains("`a b`"));
		assertTrue(f.sql.getFirst().contains("`nested value`"));
		assertTrue(f.sql.getFirst().contains("from_json"));
		assertEquals(List.of(0, new BigDecimal("1.2"), "[1.20,null]", 1, new BigDecimal("1.2"), "[1.20,null]"),
				f.executed.getFirst());
		assertEquals(5, t.getRows().size());
		assertEquals("a b", t.getColumns().getFirst().getName());
		assertFalse(new DatabricksBulkInsertExecutor(d).supportsCallerTransactionAtomicity());
	}

	@Test
	void preservesAuditCountersNullsAndSkipsGeneratedHiddenAndIdentityColumns() throws Exception {
		Table t = new Table("target").setDialect(d);
		t.getColumns().add(new Column("created_at").setDataType(DataType.TIMESTAMP_WITH_TIMEZONE));
		t.getColumns().add(new Column("lock_version").setDataType(DataType.INT));
		t.getColumns().add(new Column("nullable").setDataType(DataType.INT).setDefaultValue("7"));
		t.getColumns().add(new Column("generated").setDataType(DataType.INT).setFormula("1+1"));
		t.getColumns().add(new Column("hidden").setDataType(DataType.INT).setHidden(true));
		t.getColumns().add(new Column("identity").setDataType(DataType.BIGINT).setIdentity(true));
		Row r = t.newRow();
		r.put("created_at", Instant.parse("2026-12-04T00:00:00.123456Z"));
		r.put("lock_version", 42);
		t.getRows().add(r);
		Fixture f = new Fixture(3);
		assertEquals(1, new DatabricksBulkInsertExecutor(d).execute(f.connection(), t, BulkOption.defaults()));
		assertFalse(f.sql.getFirst().contains("CURRENT_TIMESTAMP"));
		assertFalse(f.sql.getFirst().contains("`identity`"));
		assertFalse(f.sql.getFirst().contains("`generated`"));
		assertFalse(f.sql.getFirst().contains("`hidden`"));
		assertEquals(42, f.executed.getFirst().get(1));
		assertNull(f.executed.getFirst().get(2));
	}

	@Test
	void validatesEveryValueBeforeExecutingItsChunk() {
		for (boolean nested : new boolean[] { false, true }) {
			Table t = table();
			row(t, 1, "1.2", "[1.2]");
			row(t, 2, nested ? "1.2" : "1.25", nested ? "[1.25]" : "[1.2]");
			Fixture f = new Fixture(3);
			assertThrows(IllegalArgumentException.class,
					() -> new DatabricksBulkInsertExecutor(d).execute(f.connection(), t, BulkOption.defaults()));
			assertTrue(f.executed.isEmpty());
		}
	}

	@Test
	void reusesNativeIntegralMapAndVariantProjectionWithoutLosingBindings() throws Exception {
		Table t = new Table("target").setDialect(d);
		Column c = new Column("map value");
		d.setDbType("MAP<INT,VARIANT>", null, null, c);
		t.getColumns().add(c);
		Row r = t.newRow();
		r.put("map value", "{\"01\":{\"type\":\"DATE\",\"value\":\"2026-12-04\"}}");
		t.getRows().add(r);
		Fixture f = new Fixture(1);
		assertEquals(1, new DatabricksBulkInsertExecutor(d).execute(f.connection(), t, BulkOption.defaults()));
		assertTrue(f.sql.getFirst().contains("transform_keys"));
		assertTrue(((String) f.executed.getFirst().getFirst()).contains("\"1\""));
	}

	@Test
	void reportsCountsWarningsAndExecutionFailuresInsteadOfSuccess() {
		for (int kind : new int[] { 1, 2, 3 }) {
			Table t = table();
			row(t, 1, "1.2", "[1.2]");
			Fixture f = new Fixture(3);
			f.failure = kind;
			assertThrows(SQLException.class,
					() -> new DatabricksBulkInsertExecutor(d).execute(f.connection(), t, BulkOption.defaults()));
		}
	}

	@Test
	void keepsTheExplicitJdbcBatchEscapeHatchAndBoundsNativeParameters() throws Exception {
		Table t = table();
		row(t, 1, "1.2", "[1.2]");
		Fixture f = new Fixture(3);
		assertEquals(1, new DatabricksBulkInsertExecutor(d).execute(f.connection(), t,
				BulkOption.builder().insertMethod(BulkInsertMethod.JDBC_BATCH).build()));
		assertEquals(1, f.batchCalls);
		Table wide = new Table("wide").setDialect(d);
		for (int i = 0; i < 513; i++)
			wide.getColumns().add(new Column("c" + i).setDataType(DataType.INT));
		assertThrows(IllegalArgumentException.class,
				() -> new DatabricksBulkInsertExecutor(d).execute(new Fixture(513).connection(), wide,
						BulkOption.builder().insertMethod(BulkInsertMethod.NATIVE).build()));
	}

	@Test
	void closesSourceIteratorsAndPreservesPrimaryFailures() throws Exception {
		for (boolean fail : new boolean[] { false, true }) {
			Table t = table();
			row(t, 1, "1.2", "[1.2]");
			Row input = t.getRows().getFirst();
			int[] closes = { 0 };
			Exception closeFailure = new Exception("close");
			class ClosingRows implements Iterator<Row>, AutoCloseable {
				boolean available = true;

				public boolean hasNext() {
					return available;
				}

				public Row next() {
					if (!available)
						throw new NoSuchElementException();
					available = false;
					return input;
				}

				public void close() throws Exception {
					closes[0]++;
					if (fail)
						throw closeFailure;
				}
			}
			t.setRowIteratorHandler(rows -> new ClosingRows());
			Fixture f = new Fixture(3);
			f.failure = fail ? 3 : 0;
			if (fail) {
				SQLException error = assertThrows(SQLException.class,
						() -> new DatabricksBulkInsertExecutor(d).execute(f.connection(), t, BulkOption.defaults()));
				assertEquals("write", error.getMessage());
				assertArrayEquals(new Throwable[] { closeFailure }, error.getSuppressed());
			} else
				assertEquals(1, new DatabricksBulkInsertExecutor(d).execute(f.connection(), t, BulkOption.defaults()));
			assertEquals(1, closes[0]);
		}
	}

	@Test
	void boundsParametersAndDoesNotWriteEmptyInput() throws Exception {
		Table t = table();
		Fixture empty = new Fixture(3);
		assertEquals(0, new DatabricksBulkInsertExecutor(d).execute(empty.connection(), t, BulkOption.defaults()));
		assertTrue(empty.sql.isEmpty());
		for (int i = 0; i < 200; i++)
			row(t, i, "1.2", "[1.2]");
		Fixture f = new Fixture(3);
		assertEquals(200, new DatabricksBulkInsertExecutor(d).execute(f.connection(), t, BulkOption.defaults()));
		assertEquals(2, f.executed.size());
		assertTrue(f.executed.stream().allMatch(values -> values.size() <= 512));
	}

	static final class Fixture {
		final int columns;
		final List<String> sql = new ArrayList<>();
		final List<List<Object>> executed = new ArrayList<>();
		int batchCalls, failure;

		Fixture(int columns) {
			this.columns = columns;
		}

		Connection connection() {
			return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Connection.class },
					(p, m, a) -> {
						if (m.getName().equals("prepareStatement")) {
							sql.add((String) a[0]);
							Map<Integer, Object> values = new TreeMap<>();
							return Proxy.newProxyInstance(getClass().getClassLoader(),
									new Class<?>[] { PreparedStatement.class }, (s, sm, sa) -> {
										if (sm.getName().equals("getConnection"))
											return p;
										if (sm.getName().startsWith("set")) {
											if (!sm.getName().equals("setQueryTimeout"))
												values.put((Integer) sa[0],
														sm.getName().equals("setNull") ? null : sa[1]);
											return null;
										}
										if (sm.getName().equals("executeUpdate")) {
											if (failure == 3)
												throw new SQLException("write");
											executed.add(new ArrayList<>(values.values()));
											return failure == 1 ? 0 : values.size() / columns;
										}
										if (sm.getName().equals("getWarnings"))
											return failure == 2 ? new SQLWarning("truncated", "01004") : null;
										if (sm.getName().equals("executeBatch")) {
											batchCalls++;
											return new int[] { 1 };
										}
										if (sm.getName().equals("close") || sm.getName().equals("addBatch"))
											return null;
										throw new AssertionError(sm.getName());
									});
						}
						throw new AssertionError(m.getName());
					});
		}
	}
}
