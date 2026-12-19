/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.postgres;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.SchemaUtils;

/**
 * Real-engine verification of schema-diff {@code ATTACH PARTITION} and
 * {@code DETACH PARTITION} on PostgreSQL 10, 14 and 18 (and shared with
 * YugabyteDB).
 */
public class PostgresPartitionAttachDetachTest {

	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:14.23", "postgres:18.4" })
	void verifiesAttachDetachAndRealDbDiffs(String image) throws Exception {
		try (var db = new PostgreSQLContainer(image).withDatabaseName("sqlapp_partition").withUsername("sqlapp_test")
				.withPassword(UUID.randomUUID().toString()).withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
						.withPortBindings(new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(5432))))) {
			db.start();
			try (var connection = db.createConnection("")) {
				verifyAll(connection);
			}
		}
	}

	/**
	 * Runs all attach/detach real-engine scenarios against {@code connection}.
	 */
	public static void verifyAll(Connection connection) throws Exception {
		Dialect dialect = DialectResolver.getInstance().getDialect(connection);
		int major = connection.getMetaData().getDatabaseMajorVersion();
		boolean supportsParentIndexesAndDefault = major >= 11;
		boolean supportsParentForeignKeys = major >= 12;

		verifyAttachAndDetachBasic(connection, dialect, supportsParentIndexesAndDefault, supportsParentForeignKeys);
		verifyAttachOutOfBoundRowFails(connection, dialect);
		if (supportsParentIndexesAndDefault) {
			verifyAttachWithDefaultPartition(connection, dialect);
		}
		verifyAttachAndDetachWithColumnAdd(connection, dialect);
	}

	private static void verifyAttachAndDetachBasic(Connection connection, Dialect dialect,
			boolean supportsParentIndexesAndDefault, boolean supportsParentForeignKeys) throws Exception {
		String suffix = suffix();
		String src = "pa_src_" + suffix;
		try (Statement sql = connection.createStatement()) {
			createBasicSchema(sql, src, supportsParentIndexesAndDefault, supportsParentForeignKeys);
			Schema original = readSchema(connection, dialect, src);

			// Transition src to the target state and read it directly from the real DB
			sql.execute("ALTER TABLE " + src + ".events DETACH PARTITION " + src + ".events_2024_01");
			sql.execute("ALTER TABLE " + src + ".events ATTACH PARTITION " + src
					+ ".events_2024_02 FOR VALUES FROM ('2024-02-01') TO ('2024-03-01')");
			Schema target = readSchema(connection, dialect, src);

			// Recreate src in the original state with data, then apply the generated diff SQL
			sql.execute("DROP SCHEMA " + src + " CASCADE");
			createBasicSchema(sql, src, supportsParentIndexesAndDefault, supportsParentForeignKeys);
			sql.execute("INSERT INTO " + src + ".events VALUES (1, '2024-01-15', 1, 10)");
			sql.execute("INSERT INTO " + src + ".events_2024_02 VALUES (2, '2024-02-15', 1, 20)");

			List<SqlOperation> ops = diffSql(dialect, original, target);
			// Verify ONLY DETACH and ATTACH are emitted (no spurious ALTER COLUMN / ADD CONSTRAINT / CREATE INDEX)
			assertEquals(List.of(SqlType.DETACH_PARTITION, SqlType.ATTACH_PARTITION),
					ops.stream().map(SqlOperation::getSqlType).toList(), () -> describe(ops));

			for (SqlOperation op : ops) {
				sql.execute(op.getSqlText());
			}
			// Row 1 is detached (stays in events_2024_01, no longer visible via events); row 2 is now visible via events
			assertEquals(1, count(sql, "SELECT count(*) FROM " + src + ".events"));
			assertEquals(2, count(sql, "SELECT id FROM " + src + ".events"));
			assertEquals(1, count(sql, "SELECT count(*) FROM " + src + ".events_2024_01"));
		} finally {
			dropSchemas(connection, src);
		}
	}

	private static void createBasicSchema(Statement sql, String s, boolean supportsParentIndexesAndDefault,
			boolean supportsParentForeignKeys) throws SQLException {
		sql.execute("CREATE SCHEMA " + s);
		if (supportsParentForeignKeys) {
			sql.execute("CREATE TABLE " + s + ".orgs (org_id int PRIMARY KEY)");
			sql.execute("INSERT INTO " + s + ".orgs VALUES (1)");
		}
		String pk = supportsParentIndexesAndDefault ? ", PRIMARY KEY (id, created_at)" : "";
		String fk = supportsParentForeignKeys ? ", CONSTRAINT events_org_fk FOREIGN KEY (org_id) REFERENCES " + s
				+ ".orgs (org_id)" : "";
		sql.execute("CREATE TABLE " + s
				+ ".events (id int NOT NULL CONSTRAINT events_id_check CHECK (id > 0), created_at date NOT NULL, org_id int NOT NULL,"
				+ " val int, CONSTRAINT events_val_chk CHECK (val IS NULL OR val >= 0)" + pk + fk
				+ ") PARTITION BY RANGE (created_at)");
		if (supportsParentIndexesAndDefault) {
			sql.execute("CREATE INDEX events_val_idx ON " + s + ".events (val)");
		}
		sql.execute("CREATE TABLE " + s + ".events_2024_01 PARTITION OF " + s
				+ ".events FOR VALUES FROM ('2024-01-01') TO ('2024-02-01')");
		// Standalone table matching parent columns and CHECK constraints
		sql.execute("CREATE TABLE " + s
				+ ".events_2024_02 (id int NOT NULL CONSTRAINT events_id_check CHECK (id > 0), created_at date NOT NULL,"
				+ " org_id int NOT NULL, val int, CONSTRAINT events_val_chk CHECK (val IS NULL OR val >= 0)" + pk
				+ ")");
	}

	private static void verifyAttachOutOfBoundRowFails(Connection connection, Dialect dialect) throws Exception {
		String suffix = suffix();
		String src = "pa_oob_src_" + suffix;
		String dst = "pa_oob_dst_" + suffix;
		try (Statement sql = connection.createStatement()) {
			for (String s : List.of(src, dst)) {
				sql.execute("CREATE SCHEMA " + s);
				sql.execute("CREATE TABLE " + s + ".events (id int NOT NULL, created_at date NOT NULL)"
						+ " PARTITION BY RANGE (created_at)");
				sql.execute("CREATE TABLE " + s + ".events_2024_02 (id int NOT NULL, created_at date NOT NULL)");
			}
			// Out-of-bound row in src
			sql.execute("INSERT INTO " + src + ".events_2024_02 VALUES (99, '2024-05-01')");
			sql.execute("ALTER TABLE " + dst + ".events ATTACH PARTITION " + dst
					+ ".events_2024_02 FOR VALUES FROM ('2024-02-01') TO ('2024-03-01')");

			Schema original = readSchema(connection, dialect, src);
			Schema target = readTargetAsSchema(connection, dialect, dst, src);

			List<SqlOperation> ops = diffSql(dialect, original, target);
			assertEquals(List.of(SqlType.ATTACH_PARTITION), ops.stream().map(SqlOperation::getSqlType).toList(),
					() -> describe(ops));
			assertThrows(SQLException.class, () -> sql.execute(ops.getFirst().getSqlText()));
		} finally {
			dropSchemas(connection, src, dst);
		}
	}

	private static void verifyAttachWithDefaultPartition(Connection connection, Dialect dialect) throws Exception {
		String suffix = suffix();
		String src = "pa_def_src_" + suffix;
		String dst = "pa_def_dst_" + suffix;
		try (Statement sql = connection.createStatement()) {
			for (String s : List.of(src, dst)) {
				sql.execute("CREATE SCHEMA " + s);
				sql.execute("CREATE TABLE " + s + ".events (id int NOT NULL, created_at date NOT NULL)"
						+ " PARTITION BY RANGE (created_at)");
				sql.execute("CREATE TABLE " + s + ".events_default PARTITION OF " + s + ".events DEFAULT");
				sql.execute("CREATE TABLE " + s + ".events_2024_02 (id int NOT NULL, created_at date NOT NULL)");
			}
			sql.execute("INSERT INTO " + src + ".events_2024_02 VALUES (2, '2024-02-10')");
			// Conflicting row in default partition
			sql.execute("INSERT INTO " + src + ".events VALUES (1, '2024-02-20')");
			sql.execute("ALTER TABLE " + dst + ".events ATTACH PARTITION " + dst
					+ ".events_2024_02 FOR VALUES FROM ('2024-02-01') TO ('2024-03-01')");

			Schema original = readSchema(connection, dialect, src);
			Schema target = readTargetAsSchema(connection, dialect, dst, src);

			List<SqlOperation> ops = diffSql(dialect, original, target);
			assertEquals(List.of(SqlType.ATTACH_PARTITION), ops.stream().map(SqlOperation::getSqlType).toList(),
					() -> describe(ops));
			// Fails while default partition contains a row in [2024-02-01, 2024-03-01)
			assertThrows(SQLException.class, () -> sql.execute(ops.getFirst().getSqlText()));
			// Once the conflicting row is removed, attach succeeds
			sql.execute("DELETE FROM " + src + ".events_default WHERE id = 1");
			sql.execute(ops.getFirst().getSqlText());
			assertEquals(1, count(sql, "SELECT count(*) FROM " + src + ".events"));
		} finally {
			dropSchemas(connection, src, dst);
		}
	}

	private static void verifyAttachAndDetachWithColumnAdd(Connection connection, Dialect dialect) throws Exception {
		String suffix = suffix();
		String src = "pa_col_src_" + suffix;
		String dst = "pa_col_dst_" + suffix;
		try (Statement sql = connection.createStatement()) {
			for (String s : List.of(src, dst)) {
				sql.execute("CREATE SCHEMA " + s);
				sql.execute("CREATE TABLE " + s + ".events (id int NOT NULL, created_at date NOT NULL)"
						+ " PARTITION BY RANGE (created_at)");
				sql.execute("CREATE TABLE " + s + ".events_2024_01 PARTITION OF " + s
						+ ".events FOR VALUES FROM ('2024-01-01') TO ('2024-02-01')");
				sql.execute("CREATE TABLE " + s + ".events_2024_02 (id int NOT NULL, created_at date NOT NULL)");
			}
			// In dst: detach 2024_01, add column memo to events and 2024_02, then attach 2024_02
			sql.execute("ALTER TABLE " + dst + ".events DETACH PARTITION " + dst + ".events_2024_01");
			sql.execute("ALTER TABLE " + dst + ".events ADD COLUMN memo varchar(20)");
			sql.execute("ALTER TABLE " + dst + ".events_2024_02 ADD COLUMN memo varchar(20)");
			sql.execute("ALTER TABLE " + dst + ".events ATTACH PARTITION " + dst
					+ ".events_2024_02 FOR VALUES FROM ('2024-02-01') TO ('2024-03-01')");

			Schema original = readSchema(connection, dialect, src);
			Schema target = readTargetAsSchema(connection, dialect, dst, src);

			List<SqlOperation> ops = diffSql(dialect, original, target);
			assertEquals(SqlType.DETACH_PARTITION, ops.getFirst().getSqlType(), () -> describe(ops));
			assertEquals(SqlType.ATTACH_PARTITION, ops.getLast().getSqlType(), () -> describe(ops));
			for (SqlOperation op : ops) {
				sql.execute(op.getSqlText());
			}
			Schema after = readSchema(connection, dialect, src);
			assertTrue(after.getTables().get("events").getColumns().contains("memo"));
			assertTrue(after.getTables().get("events_2024_02").getColumns().contains("memo"));
			assertFalse(after.getTables().get("events_2024_01").getColumns().contains("memo"));
			assertEquals("events", after.getTables().get("events_2024_02").getPartitionParent().getTableName());
			assertTrue(after.getTables().get("events_2024_01").getPartitionParent() == null);
		} finally {
			dropSchemas(connection, src, dst);
		}
	}

	private static Schema readSchema(Connection connection, Dialect dialect, String schemaName) throws SQLException {
		var reader = dialect.getCatalogReader().getSchemaReader();
		reader.setSchemaName(schemaName);
		List<Schema> schemas = reader.getAllFull(connection);
		assertEquals(1, schemas.size(), schemaName);
		Schema schema = schemas.getFirst();
		schema.setDialect(dialect);
		return schema;
	}

	private static Schema readTargetAsSchema(Connection connection, Dialect dialect, String fromSchema, String toSchema)
			throws Exception {
		Schema raw = readSchema(connection, dialect, fromSchema);
		Schema renamed = SchemaUtils.readXml(new StringReader(raw.asXml().replace(fromSchema, toSchema)));
		renamed.setDialect(dialect);
		return renamed;
	}

	private static List<SqlOperation> diffSql(Dialect dialect, Schema original, Schema target) {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		return registry.createSql(original.diff(target, new DefaultSchemaEqualsHandler().setComparePartitions(true)));
	}

	private static int count(Statement sql, String query) throws SQLException {
		try (var rs = sql.executeQuery(query)) {
			assertTrue(rs.next());
			return rs.getInt(1);
		}
	}

	private static String describe(List<SqlOperation> ops) {
		return ops.stream().map(op -> op.getSqlType() + ": " + op.getSqlText()).toList().toString();
	}

	private static String suffix() {
		return UUID.randomUUID().toString().replace("-", "").substring(0, 10);
	}

	private static void dropSchemas(Connection connection, String... schemas) {
		try (Statement sql = connection.createStatement()) {
			for (String s : schemas) {
				sql.execute("DROP SCHEMA IF EXISTS " + s + " CASCADE");
			}
		} catch (SQLException ignored) {
		}
	}
}
