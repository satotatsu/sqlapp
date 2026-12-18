/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.postgres;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.postgres.metadata.Postgres100TableReader;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.SchemaUtils;
import com.sqlapp.data.schemas.Table;

/**
 * Partitions read from PostgreSQL, written to XML, created again in another
 * schema with {@code PARTITION OF} and read back.
 * <p>
 * PostgreSQL 10 has no indexes, primary keys or DEFAULT partitions on
 * partitioned tables, so its partitions keep their own. PostgreSQL 11 adds them
 * to the parent, and 18 keeps NOT NULL as constraints.
 * </p>
 */
class PostgresPartitionOfRoundTripTest {

	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:11.22-bullseye", "postgres:18.4" })
	void readsXmlAndCreatesPartitionsAgain(String image) throws Exception {
		try (var db = new PostgreSQLContainer(image).withDatabaseName("sqlapp_partition").withUsername("sqlapp_test")
				.withPassword(UUID.randomUUID().toString()).withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
						.withPortBindings(new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(5432))))) {
			db.start();
			try (var connection = db.createConnection(""); var sql = connection.createStatement()) {
				String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
				String source = "partition_src_" + suffix;
				String target = "partition_dst_" + suffix;
				boolean eleven = connection.getMetaData().getDatabaseMajorVersion() >= 11;
				try {
					createSource(sql, source, target, eleven);
					Dialect dialect = DialectResolver.getInstance().getDialect(connection);
					Schema original = read(connection, source);
					Schema restored = SchemaUtils.readXml(new StringReader(original.asXml()));
					restored.setDialect(dialect);
					// Tables take the schema name of their schema. The XML leaves out a
					// parent schema equal to the partition's, so the parents follow too.
					restored.setName(target);
					List<Table> tables = new ArrayList<>(restored.getTables());
					for (Table table : tables) {
						assertEquals(target, table.getSchemaName(), table.getName());
						if (table.getPartitionParent() != null) {
							assertEquals(target, table.getPartitionParent().getSchemaName(), table.getName());
						}
					}
					var registry = dialect.createSqlFactoryRegistry();
					registry.getOptions().setDecorateSchemaName(true);
					for (Table table : Table.TableOrder.CREATE.sort(tables)) {
						for (SqlOperation operation : registry.createSql(table, SqlType.CREATE)) {
							sql.execute(operation.getSqlText());
						}
					}
					assertEquals(summary(original), summary(read(connection, target)));
					assertTrue(original.getTables().get("events_2024").getColumns().get("id").getSpecifics()
							.containsKey(Postgres100TableReader.INHERITED_SPECIFIC));
					// A partition default applies to rows inserted into that partition; rows
					// inserted through the parent take the parent's default.
					for (String schemaName : List.of(source, target)) {
						sql.execute("INSERT INTO " + schemaName
								+ ".events_2024 (id, created_at, region) VALUES (1, '2024-05-01', 'JP')");
						sql.execute("INSERT INTO " + schemaName
								+ ".events (id, created_at, region) VALUES (2, '2024-06-01', 'KR')");
						try (var rows = sql.executeQuery("SELECT id, note, tableoid::regclass::text FROM " + schemaName
								+ ".events ORDER BY id")) {
							assertTrue(rows.next());
							assertEquals("n/a", rows.getString(2), schemaName);
							assertEquals(schemaName + ".events_2024_jp", rows.getString(3));
							assertTrue(rows.next());
							assertEquals(null, rows.getString(2), schemaName);
							assertEquals(schemaName + ".events_2024_kr", rows.getString(3));
						}
					}
					checkBoundChanges(connection, source, dialect);
					List<Table> dropped = Table.TableOrder.DROP.sort(tables);
					for (Table table : dropped) {
						for (SqlOperation operation : registry.createSql(table, SqlType.DROP)) {
							sql.execute(operation.getSqlText());
						}
					}
					assertTrue(read(connection, target).getTables().isEmpty());
				} finally {
					sql.execute("DROP SCHEMA IF EXISTS " + source + " CASCADE");
					sql.execute("DROP SCHEMA IF EXISTS " + target + " CASCADE");
				}
			}
		}
	}

	/**
	 * A key that mixes a column and expressions is read as columns and
	 * expressions in key order, kept in XML, and created again from the model
	 * alone, without the key text read from PostgreSQL.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:18.4" })
	void createsAKeyOfColumnsAndExpressionsAgain(String image) throws Exception {
		try (var db = new PostgreSQLContainer(image).withDatabaseName("sqlapp_partition").withUsername("sqlapp_test")
				.withPassword(UUID.randomUUID().toString()).withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
						.withPortBindings(new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(5432))))) {
			db.start();
			try (var connection = db.createConnection(""); var sql = connection.createStatement()) {
				sql.execute("CREATE SCHEMA src");
				sql.execute("CREATE SCHEMA dst");
				sql.execute("CREATE TABLE src.metrics (region text NOT NULL, created timestamp NOT NULL, \"Value\" int)"
						+ " PARTITION BY RANGE (region, date_trunc('month', created), (\"Value\" % 10))");
				sql.execute("CREATE TABLE src.metrics_jp PARTITION OF src.metrics"
						+ " FOR VALUES FROM ('JP', '2024-01-01', 0) TO ('JP', '2025-01-01', 10)");
				// the same expression twice is two key elements
				sql.execute("CREATE TABLE src.twice (created timestamp NOT NULL)"
						+ " PARTITION BY RANGE (date_trunc('month', created), date_trunc('month', created))");
				// and so is the same column twice
				sql.execute("CREATE TABLE src.twice_column (created timestamp NOT NULL)"
						+ " PARTITION BY RANGE (created, created)");
				Dialect dialect = DialectResolver.getInstance().getDialect(connection);
				Schema original = read(connection, "src");
				var key = original.getTables().get("metrics").getPartitioning().getPartitioningColumns();
				assertEquals(3, key.size(), key::toString);
				assertEquals("region", key.get(0).getName());
				assertTrue(!key.get(0).isExpression());
				assertTrue(key.get(1).isExpression());
				assertEquals("date_trunc('month'::text, created)", key.get(1).getExpression());
				assertTrue(key.get(2).isExpression());
				assertEquals("((\"Value\" % 10))", key.get(2).getExpression());
				Schema restored = SchemaUtils.readXml(new StringReader(original.asXml()));
				restored.setDialect(dialect);
				restored.setName("dst");
				// created from the model, not from the key text read from PostgreSQL
				restored.getTables().get("metrics").getSpecifics().remove("postgres.partitionBy");
				restored.getTables().get("twice").getSpecifics().remove("postgres.partitionBy");
				assertEquals(2, restored.getTables().get("twice").getPartitioning().getPartitioningColumns().size());
				restored.getTables().get("twice_column").getSpecifics().remove("postgres.partitionBy");
				assertEquals(2,
						restored.getTables().get("twice_column").getPartitioning().getPartitioningColumns().size());
				var registry = dialect.createSqlFactoryRegistry();
				registry.getOptions().setDecorateSchemaName(true);
				for (Table table : Table.TableOrder.CREATE.sort(new ArrayList<>(restored.getTables()))) {
					for (SqlOperation operation : registry.createSql(table, SqlType.CREATE)) {
						sql.execute(operation.getSqlText());
					}
				}
				try (var rows = sql.executeQuery("SELECT n.nspname, pg_get_partkeydef(c.oid) FROM pg_class c"
						+ " JOIN pg_namespace n ON n.oid = c.relnamespace WHERE c.relname = 'metrics'"
						+ " ORDER BY n.nspname")) {
					assertTrue(rows.next());
					String created = rows.getString(2);
					assertTrue(rows.next());
					assertEquals(rows.getString(2), created);
				}
				try (var rows = sql.executeQuery("SELECT n.nspname, pg_get_partkeydef(c.oid) FROM pg_class c"
						+ " JOIN pg_namespace n ON n.oid = c.relnamespace WHERE c.relname = 'twice'"
						+ " ORDER BY n.nspname")) {
					assertTrue(rows.next());
					String twice = rows.getString(2);
					assertTrue(rows.next());
					assertEquals(twice, rows.getString(2));
				}
				try (var rows = sql.executeQuery("SELECT n.nspname, pg_get_partkeydef(c.oid) FROM pg_class c"
						+ " JOIN pg_namespace n ON n.oid = c.relnamespace WHERE c.relname = 'twice_column'"
						+ " ORDER BY n.nspname")) {
					assertTrue(rows.next());
					assertEquals("RANGE (created, created)", rows.getString(2));
					assertTrue(rows.next());
					assertEquals("RANGE (created, created)", rows.getString(2));
				}
				assertEquals(summary(original), summary(read(connection, "dst")));
				sql.execute("INSERT INTO dst.metrics VALUES ('JP', '2024-05-01', 3)");
			}
		}
	}

	private static void createSource(Statement sql, String s, String target, boolean eleven) throws Exception {
		sql.execute("CREATE SCHEMA " + s);
		sql.execute("CREATE SCHEMA " + target);
		// The key 'events_pkey' and index 'events_note_idx' are on the parent from 11.
		sql.execute("CREATE TABLE " + s + ".events (id int NOT NULL, created_at date NOT NULL, region text NOT NULL,"
				+ " note text" + (eleven ? ", CONSTRAINT events_pkey PRIMARY KEY (id, created_at, region)" : "")
				+ ", CONSTRAINT events_note_check CHECK (note <> '')) PARTITION BY RANGE (created_at)");
		if (eleven) {
			sql.execute("CREATE INDEX events_note_idx ON " + s + ".events (note)");
		}
		sql.execute("CREATE TABLE " + s + ".events_2024 PARTITION OF " + s + ".events"
				+ " (note WITH OPTIONS DEFAULT 'n/a', CONSTRAINT events_2024_id_check CHECK (id > 0))"
				+ " FOR VALUES FROM ('2024-01-01') TO ('2025-01-01') PARTITION BY LIST (region)");
		sql.execute("CREATE TABLE " + s + ".events_2024_jp PARTITION OF " + s + ".events_2024"
				+ (eleven ? "" : " (CONSTRAINT events_2024_jp_pkey PRIMARY KEY (id, created_at, region))")
				+ " FOR VALUES IN ('JP') WITH (fillfactor = 80)");
		sql.execute("CREATE INDEX events_2024_jp_id_idx ON " + s + ".events_2024_jp (id)");
		sql.execute("CREATE TABLE " + s + ".events_2024_kr PARTITION OF " + s + ".events_2024 FOR VALUES IN ('KR')");
		sql.execute("CREATE TABLE " + s + ".events_2025 PARTITION OF " + s + ".events"
				+ " FOR VALUES FROM ('2025-01-01') TO (MAXVALUE)");
		sql.execute("CREATE TABLE " + s + ".logs (id int NOT NULL, logged_at timestamptz NOT NULL)"
				+ " PARTITION BY RANGE (logged_at)");
		sql.execute("CREATE TABLE " + s + ".logs_2024 PARTITION OF " + s + ".logs"
				+ " FOR VALUES FROM ('2024-01-01 00:00:00+09') TO ('2025-01-01 00:00:00+09')");
		if (eleven) {
			sql.execute("CREATE TABLE " + s + ".events_2024_other PARTITION OF " + s + ".events_2024 DEFAULT");
			sql.execute("CREATE TABLE " + s + ".hashed (id int NOT NULL) PARTITION BY HASH (id)");
			sql.execute("CREATE TABLE " + s + ".hashed_0 PARTITION OF " + s + ".hashed"
					+ " FOR VALUES WITH (MODULUS 2, REMAINDER 0)");
			sql.execute("CREATE TABLE " + s + ".hashed_1 PARTITION OF " + s + ".hashed"
					+ " FOR VALUES WITH (MODULUS 2, REMAINDER 1)");
		}
	}

	/**
	 * Compares the schema with XML whose bounds changed: by default the SQL
	 * generation stops with every change, bounds of the same meaning are not a
	 * change, and skipPartitionChanges leaves them out with warnings.
	 */
	private static void checkBoundChanges(Connection connection, String source, Dialect dialect) throws Exception {
		Schema original = read(connection, source);
		original.setDialect(dialect);
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		// read with TimeZone UTC; the same instants written with +09
		Schema sameMeaning = SchemaUtils.readXml(new StringReader(original.asXml()));
		sameMeaning.setDialect(dialect);
		var logs = sameMeaning.getTables().get("logs_2024").getPartitionParent();
		assertEquals("'2023-12-31 15:00:00+00'", logs.getLowValue());
		logs.setLowValue("'2024-01-01 00:00:00+09'");
		logs.setHighValue("'2025-01-01 00:00:00+09'");
		assertEquals(List.of(), registry.createSql(original.diff(sameMeaning)));

		Schema changed = SchemaUtils.readXml(new StringReader(original.asXml()));
		changed.setDialect(dialect);
		changed.getTables().get("events_2024_jp").getPartitionParent().setHighValue("'JP', 'KR'");
		changed.getTables().get("events_2025").getPartitionParent().setLowValue("'2025-02-01'");
		Table memo = new Table("memo");
		memo.getColumns().add("id", c -> c.setDataType(com.sqlapp.data.db.datatype.DataType.INT));
		changed.getTables().add(memo);
		var error = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
				() -> registry.createSql(original.diff(changed)));
		assertTrue(
				error.getMessage()
						.contains("partition " + source + ".events_2024_jp of " + source
								+ ".events_2024: FOR VALUES IN ('JP') -> FOR VALUES IN ('JP', 'KR')"),
				error.getMessage());
		assertTrue(error.getMessage().contains("partition " + source + ".events_2025 of " + source + ".events:"),
				error.getMessage());

		var operations = registry.createSql(original.diff(changed,
				new com.sqlapp.data.schemas.DefaultSchemaEqualsHandler().setComparePartitions(true)
						.setSkipPartitionChanges(true)));
		assertEquals(2, operations.stream().filter(o -> o.getSqlType() == SqlType.COMMENT).count(),
				operations::toString);
		try (Statement sql = connection.createStatement()) {
			for (SqlOperation operation : operations) {
				if (operation.getSqlType() != SqlType.COMMENT) {
					sql.execute(operation.getSqlText());
				}
			}
		}
		Schema applied = read(connection, source);
		assertTrue(applied.getTables().get("memo") != null, applied.getTables()::toString);
		assertEquals("'JP'", applied.getTables().get("events_2024_jp").getPartitionParent().getHighValue());
	}

	private static Schema read(Connection connection, String schema) {
		var reader = DialectResolver.getInstance().getDialect(connection).getCatalogReader().getSchemaReader();
		reader.setSchemaName(schema);
		return reader.getAllFull(connection).stream().filter(value -> schema.equals(value.getName())).findFirst()
				.orElseThrow();
	}

	/** Everything that must be the same in both schemas, without schema names. */
	private static String summary(Schema schema) {
		return schema.getTables().stream().sorted(Comparator.comparing(Table::getName)).map(table -> {
			StringBuilder builder = new StringBuilder(table.getName());
			if (table.getPartitionParent() != null) {
				builder.append(" OF ").append(table.getPartitionParent().getTableName()).append(' ')
						.append(table.getPartitionParent().getLowValue()).append(' ')
						.append(table.getPartitionParent().getHighValue()).append(' ')
						.append(table.getSpecifics().get(Postgres100TableReader.PARTITION_BOUND_SPECIFIC));
			}
			builder.append(" BY ").append(table.getSpecifics().get("postgres.partitionBy"));
			builder.append(" FILLFACTOR ").append(table.getSpecifics().get("fillfactor"));
			for (Column column : table.getColumns()) {
				builder.append("\n  column ").append(column.getName()).append(' ').append(column.isNotNull())
						.append(' ').append(column.getDefaultValue()).append(' ').append(column.getSpecifics());
			}
			builder.append("\n  constraints ").append(table.getConstraints().stream()
					.map(c -> c.getName() + c.getSpecifics()).sorted().collect(Collectors.joining(", ")));
			builder.append("\n  indexes ").append(table.getIndexes().stream().map(i -> i.getName() + i.getSpecifics())
					.sorted().collect(Collectors.joining(", ")));
			return builder.toString();
		}).collect(Collectors.joining("\n"));
	}
}
