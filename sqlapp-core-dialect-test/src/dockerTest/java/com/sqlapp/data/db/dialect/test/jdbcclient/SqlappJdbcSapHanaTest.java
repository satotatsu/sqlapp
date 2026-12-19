/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.testcontainers.containers.BindMode;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Catalog;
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
 * SAP HANA 2.0 integration coverage for sqlapp-jdbc:
 * <ul>
 * <li>Explicit primary keys (no identity/sequence): CRUD, batch, stream, count,
 * merge and tree traversal.</li>
 * <li>Sequence-backed keys: insert, batchInsert and insertTree with parent-to-child
 * key propagation via {@code SequenceGenerator}.</li>
 * <li>Identity without a sequence: rejected cleanly with {@code UNSUPPORTED}.</li>
 * </ul>
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SqlappJdbcSapHanaTest {

	private static final String PASSWORD = "HxeTest9xA";

	@DbTable("JC_DEPT")
	public record Dept(@DbId int id, @DbColumn(length = 30, nullable = DbNullability.NOT_NULL) String name) {
	}

	@DbTable("JC_MEMBER")
	@DbForeignKey(name = "FK_JC_MEMBER_DEPT", properties = "deptId", references = Dept.class)
	public static class Member {
		@DbId
		public Long id;
		@DbColumn(length = 20, nullable = DbNullability.NOT_NULL)
		public String code;
		@DbColumn(length = 50)
		public String name;
		public Integer deptId;
		@DbColumn(length = 12, scale = 2)
		public BigDecimal salary;

		public Member() {
		}

		Member(final Long id, final String code, final String name, final Integer deptId) {
			this.id = id;
			this.code = code;
			this.name = name;
			this.deptId = deptId;
			this.salary = new BigDecimal("1234.50");
		}
	}

	@DbTable("JC_SEQ_ORDER")
	public static class SeqOrder {
		@DbId
		public Long id;
		@DbColumn(length = 30, nullable = DbNullability.NOT_NULL)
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
	@DbForeignKey(name = "FK_JC_SEQ_LINE_ORDER", properties = "orderId", references = SeqOrder.class)
	public static class SeqLine {
		@DbId
		public Long id;
		public Long orderId;
		@DbColumn(length = 30, nullable = DbNullability.NOT_NULL)
		public String item;

		public SeqLine() {
		}

		SeqLine(final String item) {
			this.item = item;
		}
	}

	@DbTable("JC_ID_ONLY")
	public static class IdentityOnly {
		@DbId
		@DbGenerated(identity = true)
		public Long id;
		@DbColumn(length = 20, nullable = DbNullability.NOT_NULL)
		public String code;

		public IdentityOnly() {
		}

		IdentityOnly(final String code) {
			this.code = code;
		}
	}

	private Path passwordDirectory;
	private GenericContainer<?> container;
	private HikariDataSource dataSource;
	private SqlappJdbcClient client;

	@BeforeAll
	void startContainer() throws Exception {
		passwordDirectory = Files.createTempDirectory("sqlapp-hana-jdbc-");
		Files.writeString(passwordDirectory.resolve("password.json"),
				"{\"master_password\":\"" + PASSWORD + "\"}", StandardCharsets.UTF_8);
		container = ReusableTestcontainers.configure(
				new GenericContainer<>(DockerImageName.parse("saplabs/hanaexpress:2.00.088.00.20251110.1"))
						.withFileSystemBind(passwordDirectory.toString(), "/hana/mounts", BindMode.READ_WRITE)
						.withCommand("--passwords-url", "file:///hana/mounts/password.json", "--agree-to-sap-license",
								"--dont-check-system")
						.withExposedPorts(39041)
						.withCreateContainerCmdModifier(
								command -> command.withHostName("hxehost").getHostConfig().withShmSize(1L << 30))
						.waitingFor(Wait.forLogMessage(".*Startup finished.*", 1)
								.withStartupTimeout(Duration.ofMinutes(15))));
		ReusableTestcontainers.start(container);
		final HikariConfig config = new HikariConfig();
		config.setJdbcUrl("jdbc:sap://localhost:" + container.getMappedPort(39041) + "/?databaseName=HXE");
		config.setUsername("SYSTEM");
		config.setPassword(PASSWORD);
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
		final Catalog catalog = (Catalog) SchemaDeclaration.builder()
				.declare(Dept.class, Member.class, SeqOrder.class, SeqLine.class, IdentityOnly.class)
				.database(product, major, minor).nameCase(SchemaDeclaration.NameCase.UPPER).build().compile()
				.candidate();
		final Schema schema = catalog.getSchemas().get(0);
		final Sequence orderSeq = new Sequence("JC_SEQ_ORDER_SEQ");
		final Sequence lineSeq = new Sequence("JC_SEQ_LINE_SEQ");
		schema.getSequences().add(orderSeq);
		schema.getSequences().add(lineSeq);
		schema.getTables().get("JC_SEQ_ORDER").getColumns().get("ID").setSequenceName("JC_SEQ_ORDER_SEQ");
		schema.getTables().get("JC_SEQ_LINE").getColumns().get("ID").setSequenceName("JC_SEQ_LINE_SEQ");
		client = SqlappJdbcClient.builder(dataSource).schema(catalog)
				.register(EntityMapping.of(Dept.class).child(Member.class))
				.register(Member.class, SeqOrder.class, SeqLine.class, IdentityOnly.class).build();
		final var registry = client.dialect().createSqlFactoryRegistry();
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			for (final String drop : new String[] { "JC_MEMBER", "JC_DEPT", "JC_SEQ_LINE", "JC_SEQ_ORDER",
					"JC_ID_ONLY" }) {
				try {
					statement.execute("DROP TABLE \"" + drop + "\"");
				} catch (final Exception ignore) {
					// First run.
				}
			}
			for (final String dropSeq : new String[] { "JC_SEQ_ORDER_SEQ", "JC_SEQ_LINE_SEQ" }) {
				try {
					statement.execute("DROP SEQUENCE \"" + dropSeq + "\"");
				} catch (final Exception ignore) {
					// First run.
				}
			}
			for (final Sequence seq : schema.getSequences()) {
				for (final SqlOperation op : registry.createSql(seq, SqlType.CREATE)) {
					statement.execute(op.getSqlText());
				}
			}
			for (final Table table : schema.getTables()) {
				for (final SqlOperation op : registry.createSql(table, SqlType.CREATE)) {
					statement.execute(op.getSqlText());
				}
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
		if (passwordDirectory != null) {
			try {
				Files.deleteIfExists(passwordDirectory.resolve("password.json"));
				Files.deleteIfExists(passwordDirectory);
			} catch (final Exception ignore) {
				// Best effort.
			}
		}
	}

	private Member find(final String code) {
		return client.sql("SELECT * FROM \"JC_MEMBER\" WHERE \"CODE\" = /*code*/'x'").param("code", code)
				.query(Member.class).optional().orElse(null);
	}

	@Test
	void explicitKeysCrudBatchStreamCountMergeAndTreeTraversal() {
		final Member m = new Member(1L, "C1", "日本語", 1);
		client.insert(m);
		assertEquals("日本語", find("C1").name);
		m.name = "changed";
		client.update(m, WriteOptions.defaults().expectOne());
		assertEquals("changed", find("C1").name);
		client.delete(m, WriteOptions.defaults().expectOne());
		assertNull(find("C1"));

		final List<Member> batch = IntStream.range(10, 35)
				.mapToObj(i -> new Member((long) i, "B" + i, "name" + i, 1)).toList();
		client.batchInsert(batch, WriteOptions.defaults().batchSize(10));
		try (var stream = client.sql("SELECT * FROM \"JC_MEMBER\" WHERE \"CODE\" LIKE 'B%' ORDER BY \"ID\"")
				.fetchSize(5).query(Member.class).stream()) {
			assertEquals(25, stream.count());
		}
		assertEquals(25L, client.sql("SELECT * FROM \"JC_MEMBER\" WHERE \"CODE\" LIKE 'B%'")
				.query(Member.class).count());
		client.batchDelete(batch);

		client.merge(new Dept(7, "first"));
		client.batchMerge(List.of(new Dept(7, "second"), new Dept(8, "new")));
		assertEquals(List.of(new Dept(7, "second"), new Dept(8, "new")),
				client.sql("SELECT * FROM \"JC_DEPT\" WHERE \"ID\" IN (7, 8) ORDER BY \"ID\"").query(Dept.class)
						.list());

		client.execute(Dept.class, WriteOptions.defaults().batchSize(2), session -> {
			long memberId = 1000L;
			for (int d = 101; d <= 103; d++) {
				final int deptId = d;
				final Dept dept = session.newEntity(() -> new Dept(deptId, "Dept" + deptId));
				for (final String suffix : new String[] { "A", "B" }) {
					final Member child = session.newEntity(dept, Member::new);
					child.id = memberId++;
					child.code = "T" + deptId + suffix;
					child.name = "init-" + suffix;
					child.salary = new BigDecimal("100.00");
				}
			}
		});
		final List<Integer> visited = new ArrayList<>();
		final TreeWriteResult result = client.execute(Dept.class, WriteOptions.defaults().batchSize(2), session -> {
			session.select(Dept.class, "SELECT * FROM \"JC_DEPT\" WHERE \"ID\" >= 101 ORDER BY \"ID\"", Map.of());
			session.select(Member.class);
			while (session.next(Dept.class)) {
				final Dept dept = session.getEntity(Dept.class);
				visited.add(dept.id());
				while (session.next(Member.class)) {
					final Member child = session.getEntity(Member.class);
					if (dept.id() == 103 && child.code.endsWith("B")) {
						session.delete(child);
					} else {
						child.name = child.name + "-upd";
						session.update(child);
					}
				}
				if (dept.id() == 102) {
					final Member added = session.newEntity(dept, Member::new);
					added.id = 2000L;
					added.code = "T102C";
					added.name = "added";
					added.salary = new BigDecimal("200.00");
				}
				session.update(dept, new Dept(dept.id(), dept.name() + "-done"));
			}
		});
		assertEquals(List.of(101, 102, 103), visited);
		assertEquals(TransactionOutcome.COMMITTED, result.getTransactionOutcome());
		assertEquals("init-A-upd", find("T101A").name);
		assertEquals("added", find("T102C").name);
		assertEquals(102, find("T102C").deptId);
		assertNull(find("T103B"));
	}

	@Test
	void sequenceBackedKeysWorkForInsertBatchAndTree() {
		final SeqOrder single = new SeqOrder("alice");
		final WriteResult<SeqOrder> singleResult = client.insert(single);
		assertNotNull(single.id);
		assertEquals(single.id, singleResult.generatedValuesOf(single).get("ID"));

		final List<SeqOrder> orders = List.of(new SeqOrder("bob"), new SeqOrder("carol"), new SeqOrder("dave"));
		final WriteResult<SeqOrder> batchResult = client.batchInsert(orders);
		assertEquals(3, batchResult.getEntries().size());
		for (final SeqOrder o : orders) {
			assertNotNull(o.id);
			assertEquals(o.id, batchResult.generatedValuesOf(o).get("ID"));
		}

		final SeqOrder parent = new SeqOrder("tree-root", new SeqLine("pen"), new SeqLine("ink"));
		final TreeWriteResult treeResult = client.insertTree(parent);
		assertEquals(TransactionOutcome.COMMITTED, treeResult.getTransactionOutcome());
		assertNotNull(parent.id);
		assertEquals(2, parent.lines.size());
		for (final SeqLine line : parent.lines) {
			assertNotNull(line.id);
			assertEquals(parent.id, line.orderId);
		}
		assertEquals(2L, client.sql("SELECT * FROM \"JC_SEQ_LINE\" WHERE \"ORDER_ID\" = /*id*/0")
				.param("id", parent.id).query(SeqLine.class).count());
	}

	@Test
	void identityWithoutSequenceIsRejectedClearly() {
		final WriteException e = assertThrows(WriteException.class, () -> client.insert(new IdentityOnly("X1")));
		assertEquals(WriteException.Reason.UNSUPPORTED, e.getReason());
		assertTrue(e.getMessage().contains("sequence"), e.getMessage());
		assertFalse(client.sql("SELECT * FROM \"JC_ID_ONLY\"").query(IdentityOnly.class).optional().isPresent());
	}
}
