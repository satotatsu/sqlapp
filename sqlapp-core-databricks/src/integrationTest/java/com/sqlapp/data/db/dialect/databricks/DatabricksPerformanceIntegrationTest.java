package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.management.ManagementFactory;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksJsonHandler;
import com.sqlapp.jdbc.bulk.*;

/**
 * Exploratory, bounded measurements, never speed assertions or default live
 * tests.
 */
@EnabledIfEnvironmentVariable(named = "SQLAPP_DATABRICKS_PERFORMANCE", matches = "true")
class DatabricksPerformanceIntegrationTest {
	@Test
	void measuresLargeJsonArraysWithExactValidation() {
		var dialect = Databricks.fromServerVersion("2026.46", true);
		var management = ManagementFactory.getThreadMXBean();
		com.sun.management.ThreadMXBean allocation = management instanceof com.sun.management.ThreadMXBean bean
				&& bean.isThreadAllocatedMemorySupported() && bean.isThreadAllocatedMemoryEnabled() ? bean : null;
		for (String type : List.of("ARRAY<INT>", "ARRAY<DECIMAL(10,0)>")) {
			Column column = new Column("payload");
			assertTrue(dialect.setDbType(type, null, null, column));
			for (int size : new int[] { 10000, 100000, 500000 }) {
				StringBuilder b = new StringBuilder("[");
				for (int i = 0; i < size; i++) {
					if (i > 0)
						b.append(',');
					b.append(i);
				}
				String json = b.append(']').toString();
				for (int warm = 0; warm < 2; warm++)
					assertEquals(json, DatabricksJsonHandler.prepareValue(json, column));
				long[] elapsed = new long[3], allocated = new long[3];
				for (int sample = 0; sample < 3; sample++) {
					long bytes = allocation == null ? 0
							: allocation.getThreadAllocatedBytes(Thread.currentThread().threadId()),
							start = System.nanoTime();
					assertEquals(json, DatabricksJsonHandler.prepareValue(json, column));
					elapsed[sample] = System.nanoTime() - start;
					allocated[sample] = allocation == null ? -1
							: allocation.getThreadAllocatedBytes(Thread.currentThread().threadId()) - bytes;
				}
				Arrays.sort(elapsed);
				Arrays.sort(allocated);
				System.out.printf(Locale.ROOT,
						"PERF_JSON type=%s elements=%d bytes=%d median_ms=%.3f allocated_bytes=%d%n", type, size,
						json.length(), elapsed[1] / 1e6, allocated[1]);
			}
		}
	}

	@Test
	void measuresJdbcBatchMultirowAndStagedUpsert() throws Exception {
		String configured = System.getenv("SQLAPP_DATABRICKS_BENCHMARK_ROWS");
		int size = configured == null ? 200 : Integer.parseInt(configured);
		if (size < 1 || size > 2000)
			throw new IllegalArgumentException("Benchmark rows must be between 1 and 2000");
		DatabricksLiveSupport.withSchema((connection, d, scope) -> {
			Table data = new Table("bench_rows").setDialect(d).setCatalogName(scope.getCatalogName())
					.setSchemaName(scope.getName());
			data.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
			data.getColumns().add(new Column("amount").setDataType(DataType.DECIMAL).setLength(12).setScale(2));
			Column payload = new Column("payload");
			d.setDbType("ARRAY<DECIMAL(8,2)>", null, null, payload);
			data.getColumns().add(payload);
			data.setPrimaryKey(data.getColumns().getFirst());
			for (int i = 0; i < size; i++) {
				Row row = data.newRow();
				row.put("id", i);
				row.put("amount", BigDecimal.valueOf(i).add(new BigDecimal("0.25")));
				row.put("payload", "[1.25,null,-2.50]");
				data.getRows().add(row);
			}
			String name = d.getObjectFullName(scope.getCatalogName(), scope.getName(), data.getName());
			var registry = d.createSqlFactoryRegistry();
			try (var st = connection.createStatement()) {
				st.setQueryTimeout(180);
				for (var operation : registry.createSql(data, SqlType.CREATE))
					st.execute(operation.getSqlText());
				try (var rs = st.executeQuery("SELECT 1")) {
					assertTrue(rs.next());
				}
				System.out.println("PERF_DRIVER=" + connection.getMetaData().getDriverVersion() + " ROWS=" + size
						+ " COLUMNS=INT,DECIMAL(12,2),ARRAY<DECIMAL(8,2)>");
				for (BulkInsertMethod method : "true".equals(System.getenv("SQLAPP_DATABRICKS_BENCHMARK_JDBC"))
						? List.of(BulkInsertMethod.JDBC_BATCH, BulkInsertMethod.NATIVE)
						: List.of(BulkInsertMethod.NATIVE))
					for (int batch : new int[] { 25, 100 }) {
						st.execute("TRUNCATE TABLE " + name);
						long start = System.nanoTime();
						assertEquals(size, BulkInsertResolver.execute(connection, data, BulkOption.builder()
								.batchSize(batch).bulkCopyTimeout(120).insertMethod(method).build()));
						metric(method.name(), size, batch, start);
						verify(st, name, size, "0.25");
					}
				st.execute("TRUNCATE TABLE " + name);
				long start = System.nanoTime();
				for (var node : registry.createSqlNodes(data, SqlType.INSERT_ROWS))
					d.createJdbcHandler(node).execute(connection, data);
				metric("INSERT_ROWS", size, size, start);
				verify(st, name, size, "0.25");
				for (int batch : new int[] { 25, 100 }) {
					for (Row row : data.getRows())
						row.put("amount",
								BigDecimal.valueOf(((Number) row.get("id")).longValue()).add(new BigDecimal("0.75")));
					start = System.nanoTime();
					assertEquals(size, BulkUpsertResolver.execute(connection, data,
							BulkUpsertOption.builder().useTransaction(false)
									.bulkOption(BulkOption.builder().batchSize(batch).bulkCopyTimeout(120).build())
									.build()));
					metric("BULK_UPSERT", size, batch, start);
					verify(st, name, size, "0.75");
				}
			}
		});
	}

	private void metric(String method, int rows, int batch, long start) {
		System.out.printf(Locale.ROOT, "PERF_DB method=%s rows=%d batch=%d elapsed_ms=%.3f%n", method, rows, batch,
				(System.nanoTime() - start) / 1e6);
	}

	private void verify(java.sql.Statement st, String name, int rows, String fraction) throws Exception {
		try (var rs = st.executeQuery("SELECT count(*),sum(id),sum(amount) FROM " + name)) {
			assertTrue(rs.next());
			assertEquals(rows, rs.getLong(1));
			long sum = (long) rows * (rows - 1) / 2;
			assertEquals(sum, rs.getLong(2));
			assertEquals(0, BigDecimal.valueOf(sum).add(new BigDecimal(fraction).multiply(BigDecimal.valueOf(rows)))
					.compareTo(rs.getBigDecimal(3)));
		}
	}
}
