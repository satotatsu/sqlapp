/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.JdbcDatabaseContainer;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Sequence;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.client.DbChildren;
import com.sqlapp.jdbc.client.DbColumn;
import com.sqlapp.jdbc.client.DbForeignKey;
import com.sqlapp.jdbc.client.DbGenerated;
import com.sqlapp.jdbc.client.DbId;
import com.sqlapp.jdbc.client.DbNullability;
import com.sqlapp.jdbc.client.DbTable;
import com.sqlapp.jdbc.client.DbUnique;
import com.sqlapp.jdbc.client.EntityMapping;
import com.sqlapp.jdbc.client.SchemaDeclaration;
import com.sqlapp.jdbc.client.SqlappJdbcClient;
import com.sqlapp.jdbc.client.TransactionOutcome;
import com.sqlapp.jdbc.client.TreeWriteResult;
import com.sqlapp.jdbc.client.WriteException;
import com.sqlapp.jdbc.client.WriteOptions;
import com.sqlapp.jdbc.client.WriteResult;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

/**
 * The sqlapp-jdbc client on real servers, in disposable containers. The tables
 * come from the Java schema declaration, so its DDL is executed as well.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class SqlappJdbcServerTest {

	@DbTable("JC_DEPT")
	public record Dept(@DbId int id, @DbColumn(length = 30, nullable = DbNullability.NOT_NULL) String name) {
	}

	@DbTable("JC_EMP")
	@DbUnique(name = "UK_JC_EMP_CODE", properties = "code")
	@DbForeignKey(name = "FK_JC_EMP_DEPT", properties = "deptId", references = Dept.class)
	public static class Emp {
		@DbId
		@DbGenerated(identity = true)
		public Long id;
		@DbColumn(length = 10, nullable = DbNullability.NOT_NULL)
		public String code;
		@DbColumn(type = DataType.NVARCHAR, length = 50)
		public String name;
		public Integer deptId;
		@DbColumn(length = 12, scale = 2)
		public BigDecimal salary;
		@DbColumn(scale = 6)
		public LocalDateTime hiredAt;

		public Emp() {
		}

		Emp(final Long id, final String code, final String name) {
			this.id = id;
			this.code = code;
			this.name = name;
			this.deptId = 1;
			this.salary = new BigDecimal("1234.50");
			this.hiredAt = LocalDateTime.of(2026, 1, 2, 3, 4, 5, 123456000);
		}
	}

	protected HikariDataSource dataSource;
	protected SqlappJdbcClient client;
	private GenericContainer<?> container;

	/** One pooled connection, so that every test sees leftover session state. */
	protected void start(final JdbcDatabaseContainer<?> container) throws Exception {
		this.container = container;
		ReusableTestcontainers.start(container);
		start(container.getJdbcUrl(), container.getUsername(), container.getPassword());
	}

	protected void start(final GenericContainer<?> container, final String jdbcUrl, final String username,
			final String password) throws Exception {
		this.container = container;
		start(jdbcUrl, username, password);
	}

	protected void start(final String jdbcUrl, final String username, final String password) throws Exception {
		final HikariConfig config = new HikariConfig();
		config.setJdbcUrl(jdbcUrl);
		config.setUsername(username);
		config.setPassword(password);
		config.setMaximumPoolSize(1);
		dataSource = new HikariDataSource(config);
		final String product;
		final int major;
		final int minor;
		try (Connection connection = dataSource.getConnection()) {
			final DatabaseMetaData metadata = connection.getMetaData();
			product = metadata.getDatabaseProductName();
			major = metadata.getDatabaseMajorVersion();
			minor = metadata.getDatabaseMinorVersion();
		}
		final Catalog catalog = (Catalog) SchemaDeclaration.builder().declare(Dept.class, Emp.class)
				.database(product, major, minor).nameCase(SchemaDeclaration.NameCase.UPPER).build().compile()
				.candidate();
		client = SqlappJdbcClient.builder(dataSource).schema(catalog)
				.register(EntityMapping.of(Dept.class).child(Emp.class)).register(Emp.class).build();
		final var registry = client.dialect().createSqlFactoryRegistry();
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			for (final Table table : catalog.getSchemas().get(0).getTables()) {
				for (final SqlOperation operation : registry.createSql(table, SqlType.CREATE)) {
					statement.execute(operation.getSqlText());
				}
			}
			if (!connection.getAutoCommit()) {
				connection.commit();
			}
		}
		client.insert(new Dept(1, "Sales"));
	}

	@AfterAll
	void stop() {
		if (dataSource != null) {
			dataSource.close();
		}
		if (container != null) {
			ReusableTestcontainers.stop(container);
		}
	}

	protected Emp find(final String code) {
		return client.sql("SELECT * FROM " + quoted("JC_EMP") + " WHERE " + quoted("CODE") + " = /*code*/'x'")
				.param("code", code).query(Emp.class).optional().orElse(null);
	}

	private String quoted(final String name) {
		return client.dialect().quote(name);
	}

	@Test
	void crudRoundTrip() {
		final Emp emp = new Emp(null, "C1", "日本語");
		client.insert(emp);
		assertNotNull(emp.id);
		final Emp read = find("C1");
		assertEquals(emp.id, read.id);
		assertEquals("日本語", read.name);
		assertEquals(0, emp.salary.compareTo(read.salary));
		assertEquals(emp.hiredAt, read.hiredAt);
		read.name = "changed";
		client.update(read, WriteOptions.defaults().expectOne());
		assertEquals("changed", find("C1").name);
		client.delete(read, WriteOptions.defaults().expectOne());
		assertNull(find("C1"));
	}

	@Test
	void batchReturnsKeysInInputOrder() {
		final List<Emp> emps = new ArrayList<>(
				IntStream.range(0, 25).mapToObj(i -> new Emp(null, "B" + i, "name" + i)).toList());
		final WriteResult<Emp> result = client.batchInsert(emps, WriteOptions.defaults().batchSize(10));
		assertEquals(25, result.getEntries().size());
		for (final Emp emp : emps) {
			assertEquals(emp.id, find(emp.code).id);
		}
		try (var stream = client
				.sql("SELECT * FROM " + quoted("JC_EMP") + " WHERE " + quoted("CODE") + " LIKE 'B%' ORDER BY "
						+ quoted("ID"))
				.fetchSize(5).query(Emp.class).stream()) {
			assertEquals(emps.stream().map(e -> e.id).toList(), stream.map(e -> e.id).toList());
		}
		assertEquals(25, client.sql("SELECT * FROM " + quoted("JC_EMP") + " WHERE " + quoted("CODE") + " LIKE 'B%'")
				.query(Emp.class).count());
		client.batchDelete(emps);
	}

	@Test
	void mergeInsertsThenUpdates() {
		client.merge(new Dept(7, "first"));
		client.batchMerge(List.of(new Dept(7, "second"), new Dept(8, "new")));
		final List<Dept> depts = client.sql("SELECT * FROM " + quoted("JC_DEPT") + " WHERE " + quoted("ID")
				+ " > 5 ORDER BY " + quoted("ID")).query(Dept.class).list();
		assertEquals(List.of(new Dept(7, "second"), new Dept(8, "new")), depts);
	}

	@Test
	void mergeOnAUniqueKeyWithNullValues() {
		final WriteOptions byCode = WriteOptions.defaults().matchKey("code");
		final Emp emp = new Emp(null, "U1", null);
		emp.deptId = null;
		emp.salary = null;
		emp.hiredAt = null;
		client.merge(emp, byCode);
		final Emp inserted = find("U1");
		assertNotNull(inserted.id);
		assertNull(inserted.salary);
		client.merge(new Emp(null, "U1", "filled"), byCode);
		final Emp filled = find("U1");
		assertEquals(inserted.id, filled.id);
		assertEquals("filled", filled.name);
		assertEquals(1, filled.deptId);
		client.merge(emp, byCode);
		assertNull(find("U1").deptId);
		assertNull(find("U1").hiredAt);
		final WriteException e = assertThrows(WriteException.class,
				() -> client.merge(new Emp(null, "LONGER THAN TEN", "a"), byCode));
		assertEquals(WriteException.Reason.EXECUTION_FAILED, e.getReason());
	}

	@Test
	void failedBatchRollsBack() {
		final WriteException e = assertThrows(WriteException.class,
				() -> client.batchInsert(List.of(new Emp(null, "D1", "a"), new Emp(null, "D1", "duplicate"))));
		assertEquals(WriteException.Reason.EXECUTION_FAILED, e.getReason());
		assertEquals(TransactionOutcome.ROLLED_BACK, e.getResult().getTransactionOutcome());
		assertInstanceOf(SQLException.class, e.getCause());
		assertFalse(client.sql("SELECT * FROM " + quoted("JC_EMP") + " WHERE " + quoted("CODE") + " = 'D1'")
				.query(Emp.class).optional().isPresent());
	}

	@Test
	void explicitIdentityValues() throws SQLException {
		final WriteOptions preserve = WriteOptions.defaults().preserveGeneratedValues();
		final Emp generated = new Emp(null, "P2", "generated");
		// The generated value may become 5002, because the server continues after 5001.
		client.batchInsert(List.of(new Emp(5001L, "P1", "explicit"), generated, new Emp(5100L, "P3", "explicit")),
				preserve);
		assertEquals(5001L, find("P1").id);
		assertEquals(generated.id, find("P2").id);
		assertEquals(5100L, find("P3").id);
		final Emp after = new Emp(null, "P4", "the connection still generates");
		client.insert(after);
		assertTrue(after.id != null && after.id != 5001L);
	}

	@Test
	void treeTraversalUpdatesInsertsAndDeletesChildren() {
		client.execute(Dept.class, WriteOptions.defaults().batchSize(2), session -> {
			for (int d = 101; d <= 103; d++) {
				final int deptId = d;
				final Dept dept = session.newEntity(() -> new Dept(deptId, "Dept" + deptId));
				for (final String suffix : new String[] { "A", "B" }) {
					final Emp emp = session.newEntity(dept, Emp::new);
					emp.code = "T" + deptId + suffix;
					emp.name = "init-" + suffix;
					emp.salary = new BigDecimal("100.00");
					emp.hiredAt = LocalDateTime.of(2026, 1, 2, 3, 4, 5, 0);
				}
			}
		});
		final List<Integer> visitedDepts = new ArrayList<>();
		final TreeWriteResult result = client.execute(Dept.class, WriteOptions.defaults().batchSize(2), session -> {
			session.select(Dept.class,
					"SELECT * FROM " + quoted("JC_DEPT") + " WHERE " + quoted("ID") + " >= 101 ORDER BY "
							+ quoted("ID"),
					Map.of());
			session.select(Emp.class);
			while (session.next(Dept.class)) {
				final Dept dept = session.getEntity(Dept.class);
				visitedDepts.add(dept.id());
				while (session.next(Emp.class)) {
					final Emp emp = session.getEntity(Emp.class);
					if (dept.id() == 103 && emp.code.endsWith("B")) {
						session.delete(emp);
					} else {
						emp.name = emp.name + "-upd";
						session.update(emp);
					}
				}
				if (dept.id() == 102) {
					final Emp added = session.newEntity(dept, Emp::new);
					added.code = "T102C";
					added.name = "added";
					added.salary = new BigDecimal("200.00");
					added.hiredAt = LocalDateTime.of(2026, 1, 2, 3, 4, 5, 0);
				}
				session.update(dept, new Dept(dept.id(), dept.name() + "-done"));
			}
		});
		assertEquals(List.of(101, 102, 103), visitedDepts);
		assertEquals(TransactionOutcome.COMMITTED, result.getTransactionOutcome());
		assertEquals(8, result.getUpdateCount());
		assertEquals(1, result.getDeleteCount());
		assertEquals(1, result.getEntityCount());
		assertEquals("init-A-upd", find("T101A").name);
		assertEquals("init-B-upd", find("T101B").name);
		assertEquals("added", find("T102C").name);
		assertEquals(102, find("T102C").deptId);
		assertEquals("init-A-upd", find("T103A").name);
		assertNull(find("T103B"));
		final List<Dept> depts = client.sql("SELECT * FROM " + quoted("JC_DEPT") + " WHERE " + quoted("ID")
				+ " >= 101 ORDER BY " + quoted("ID")).query(Dept.class).list();
		assertEquals(List.of(new Dept(101, "Dept101-done"), new Dept(102, "Dept102-done"),
				new Dept(103, "Dept103-done")), depts);
		// Clean up test rows.
		client.execute(Dept.class, session -> {
			session.select(Dept.class,
					"SELECT * FROM " + quoted("JC_DEPT") + " WHERE " + quoted("ID") + " >= 101 ORDER BY "
							+ quoted("ID"),
					Map.of());
			session.select(Emp.class);
			while (session.next(Dept.class)) {
				while (session.next(Emp.class)) {
					session.delete(session.getEntity(Emp.class));
				}
				session.delete(session.getEntity(Dept.class));
			}
		});
	}

	@DbTable("JC_SEQ_ORDER")
	public static class SeqOrder {
		@DbId
		public Long id;
		public String customer;
		@DbChildren
		public List<SeqLine> lines = new ArrayList<>();

		public SeqOrder() {
		}

		SeqOrder(final String customer, final SeqLine... lines) {
			this.customer = customer;
			this.lines.addAll(List.of(lines));
		}
	}

	@DbTable("JC_SEQ_LINE")
	public static class SeqLine {
		@DbId
		public Long id;
		public Long orderId;
		public String product;

		public SeqLine() {
		}

		SeqLine(final String product) {
			this.product = product;
		}
	}

	/** The mixed-case names fail when the next-value SQL does not quote them. */
	@Test
	void sequenceBackedKeys() throws SQLException {
		assumeTrue(client.dialect().supportsSequencePreallocation());
		final Schema schema = new Schema();
		final Table order = sequenceTable(schema, "JC_SEQ_ORDER",
				new Column("CUSTOMER").setDataType(DataType.VARCHAR).setLength(50));
		final Table line = sequenceTable(schema, "JC_SEQ_LINE",
				new Column("ORDER_ID").setDataType(DataType.BIGINT).setNotNull(true),
				new Column("PRODUCT").setDataType(DataType.VARCHAR).setLength(50));
		line.getConstraints().addForeignKeyConstraint("FK_JC_SEQ_LINE", line.getColumns().get("ORDER_ID"),
				order.getColumns().get("ID"));
		final var registry = client.dialect().createSqlFactoryRegistry();
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			for (final String name : List.of("Jc_Order_Seq", "Jc_Line_Seq")) {
				schema.getSequences().add(new Sequence(name).setIncrementBy(java.math.BigInteger.TEN));
				statement.execute("CREATE SEQUENCE " + quoted(name) + " START WITH 100 INCREMENT BY 10");
			}
			for (final Table table : List.of(order, line)) {
				for (final SqlOperation operation : registry.createSql(table, SqlType.CREATE)) {
					statement.execute(operation.getSqlText());
				}
			}
			if (!connection.getAutoCommit()) {
				connection.commit();
			}
		}
		order.getColumns().get("ID").setSequenceName("Jc_Order_Seq");
		line.getColumns().get("ID").setSequenceName("Jc_Line_Seq");
		final SqlappJdbcClient sequences = SqlappJdbcClient.builder(dataSource).schema(schema)
				.register(SeqOrder.class, SeqLine.class).build();

		final SeqOrder single = new SeqOrder("single");
		sequences.insert(single);
		assertEquals(100L, single.id);

		final List<SeqOrder> batch = IntStream.range(0, 250).mapToObj(i -> new SeqOrder("batch" + i)).toList();
		sequences.batchInsert(batch);
		assertEquals(250, batch.stream().map(o -> o.id).distinct().count());
		for (final SeqOrder inserted : List.of(batch.get(0), batch.get(249))) {
			assertEquals(1L, count("JC_SEQ_ORDER", "ID", inserted.id, "CUSTOMER", inserted.customer));
		}

		final SeqOrder first = new SeqOrder("tree1", new SeqLine("pen"), new SeqLine("ink"));
		final SeqOrder second = new SeqOrder("tree2", new SeqLine("cap"));
		sequences.batchInsertTree(List.of(first, second));
		for (final SeqOrder tree : List.of(first, second)) {
			assertEquals(1L, count("JC_SEQ_ORDER", "ID", tree.id, "CUSTOMER", tree.customer));
			for (final SeqLine child : tree.lines) {
				assertEquals(tree.id, child.orderId);
				assertNotNull(child.id);
				assertEquals(1L, count("JC_SEQ_LINE", "ORDER_ID", tree.id, "PRODUCT", child.product));
			}
		}
	}

	private static Table sequenceTable(final Schema schema, final String name, final Column... columns) {
		final Table table = new Table(name);
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setNotNull(true));
		for (final Column column : columns) {
			table.getColumns().add(column);
		}
		table.setPrimaryKey("PK_" + name, table.getColumns().get("ID"));
		schema.getTables().add(table);
		return table;
	}

	private long count(final String table, final String idColumn, final Long id, final String textColumn,
			final String text) {
		return client.sql("SELECT * FROM " + quoted(table) + " WHERE " + quoted(idColumn) + " = /*id*/0 AND "
				+ quoted(textColumn) + " = /*text*/'x'").param("id", id).param("text", text)
				.query(Long.class).count();
	}
}
