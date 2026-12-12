package com.sqlapp.data.db.dialect.test.postgres;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.io.StringWriter;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.postgresql.PGConnection;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.postgres.Postgres190;
import com.sqlapp.data.db.dialect.postgres.PostgresSchemaObject.Kind;
import com.sqlapp.data.db.dialect.postgres.PostgresSchemaObjects;
import com.sqlapp.data.db.dialect.postgres.metadata.PostgresSchemaObjectReader;
import com.sqlapp.data.db.dialect.postgres.sql.PostgresCopyFromBuilder;
import com.sqlapp.data.db.dialect.postgres.sql.PostgresCopyToBuilder;
import com.sqlapp.data.db.dialect.postgres.sql.PostgresPublicationBuilder;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.SchemaUtils;
import com.sqlapp.jdbc.sql.JdbcParameterBinder;

/**
 * Opt-in, disposable PostgreSQL 19 tests; no external publisher is contacted.
 */
class Postgres19RoundTripTest {
	@Test
	void nativeValuesCopyAndReplicationDefinitionsRoundTrip() throws Exception {
		try (var db = new PostgreSQLContainer("postgres:19.0").withDatabaseName("sqlapp19").withUsername("sqlapp_test")
				.withPassword(UUID.randomUUID().toString()).withCommand("postgres", "-c", "wal_level=logical")
				.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
						.withPortBindings(new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(5432))))) {
			db.start();
			try (var connection = db.createConnection(""); var sql = connection.createStatement()) {
				var dialect = DialectResolver.getInstance().getDialect(connection);
				assertInstanceOf(Postgres190.class, dialect);
				sql.execute("CREATE SCHEMA roundtrip");
				sql.execute("CREATE TABLE roundtrip.identifiers (id oid8, db regdatabase, ids oid8[])");
				var id = new Column("id");
				var database = new Column("db");
				var ids = new Column("ids");
				dialect.setDbType("oid8", null, null, id);
				dialect.setDbType("regdatabase", null, null, database);
				dialect.setDbType("oid8[]", null, null, ids);
				var maximum = new BigInteger("18446744073709551615");
				try (var insert = connection.prepareStatement("INSERT INTO roundtrip.identifiers VALUES (?, ?, ?)")) {
					JdbcParameterBinder.bindColumn(insert, dialect, id, 1, maximum);
					JdbcParameterBinder.bindColumn(insert, dialect, database, 2, connection.getCatalog());
					JdbcParameterBinder.bindColumn(insert, dialect, ids, 3,
							new Object[] { maximum, null, BigInteger.ZERO });
					assertEquals(1, insert.executeUpdate());
				}
				try (var rows = sql.executeQuery("SELECT id, db, ids FROM roundtrip.identifiers")) {
					assertTrue(rows.next());
					assertEquals(maximum, dialect.getDbDataTypes().getDbTypeStrict(DataType.UBIGINT)
							.getJdbcTypeHandler().getObject(rows, 1));
					assertEquals(connection.getCatalog(), dialect.getDbDataTypes().getDbTypeStrict(DataType.VARCHAR)
							.getJdbcTypeHandler().getObject(rows, 2, database));
					assertArrayEquals(new Object[] { maximum, null, BigInteger.ZERO },
							(Object[]) dialect.getDbDataTypes().getDbTypeStrict(DataType.UBIGINT).getJdbcTypeHandler()
									.getObject(rows, 3, ids));
				}
				var schemaReader = dialect.getCatalogReader().getSchemaReader();
				schemaReader.setSchemaName("roundtrip");
				var schema = schemaReader.getAllFull(connection).getFirst();
				com.sqlapp.data.schemas.Schema restored = SchemaUtils.readXml(new StringReader(schema.asXml()));
				var table = restored.getTables().get("identifiers");
				assertEquals(DataType.UBIGINT, table.getColumns().get("id").getDataType());
				assertTrue("regdatabase".equalsIgnoreCase(table.getColumns().get("db").getDataTypeName()));
				var registry = dialect.createSqlFactoryRegistry();
				registry.getOptions().setDecorateSchemaName(true);
				sql.execute("DROP TABLE roundtrip.identifiers");
				for (var operation : registry.createSql(table, SqlType.CREATE))
					sql.execute(operation.getSqlText());
				sql.execute("INSERT INTO roundtrip.identifiers(id, ids) VALUES ("
						+ dialect.getSqlValueDefinition(id, maximum) + ", "
						+ dialect.getSqlValueDefinition(ids, new Object[] { maximum, null }) + ")");

				sql.execute("CREATE TABLE roundtrip.events (id integer) PARTITION BY RANGE (id)");
				sql.execute(
						"CREATE TABLE roundtrip.events_0 PARTITION OF roundtrip.events FOR VALUES FROM (0) TO (100)");
				sql.execute("CREATE TABLE roundtrip.hidden (id integer)");
				var copy = connection.unwrap(PGConnection.class).getCopyAPI();
				assertEquals(2, copy.copyIn(new PostgresCopyFromBuilder(dialect, "roundtrip", "hidden").format("csv")
						.header(2).onError("set_null").build(), new StringReader("heading\nheading2\n1\nbad\n")));
				assertNotNull(connection.getWarnings(),
						"SET_NULL notice must remain observable on the caller's connection");
				try (var rows = sql.executeQuery("SELECT count(*) FROM roundtrip.hidden WHERE id IS NULL")) {
					assertTrue(rows.next());
					assertEquals(1, rows.getInt(1));
				}
				sql.execute("INSERT INTO roundtrip.events VALUES (7)");
				var output = new StringWriter();
				assertEquals(1, copy.copyOut(new PostgresCopyToBuilder(dialect, "roundtrip", "events")
						.partitionedTable(true).format("json").forceArray(true).build(), output));
				assertTrue(output.toString().contains("\"id\":7"), output.toString());

				sql.execute(new PostgresPublicationBuilder(dialect, "changes").allTables()
						.exceptTable("roundtrip", "hidden", true).allSequences().create());
				sql.execute(
						"CREATE SUBSCRIPTION offline CONNECTION 'host=127.0.0.1 dbname=unreachable' PUBLICATION changes "
								+ "WITH (connect=false, slot_name=NONE, max_retention_duration=1000, wal_receiver_timeout='10s')");
				sql.execute("CREATE EXTENSION postgres_fdw");
				sql.execute("CREATE SERVER remote_server FOREIGN DATA WRAPPER postgres_fdw OPTIONS (host '127.0.0.1')");
				sql.execute(
						"CREATE SUBSCRIPTION server_sub SERVER remote_server PUBLICATION changes WITH (connect=false, slot_name=NONE)");
				var reader = new PostgresSchemaObjectReader(dialect);
				var objects = reader.readCatalog(connection);
				var publication = objects.stream()
						.filter(o -> o.kind() == Kind.PUBLICATION && o.name().equals("changes")).findFirst()
						.orElseThrow();
				var subscription = objects.stream()
						.filter(o -> o.kind() == Kind.SUBSCRIPTION && o.name().equals("offline")).findFirst()
						.orElseThrow();
				assertTrue(publication.definition().getFirst().contains("EXCEPT (TABLE ONLY roundtrip.hidden)"));
				assertTrue(publication.definition().getFirst().contains("ALL SEQUENCES"));
				assertTrue(subscription.definition().getFirst().contains("max_retention_duration = 1000"));
				assertFalse(subscription.definition().getFirst().contains("unreachable"));
				var serverSubscription = objects.stream()
						.filter(o -> o.kind() == Kind.SUBSCRIPTION && o.name().equals("server_sub")).findFirst()
						.orElseThrow();
				assertTrue(serverSubscription.definition().getFirst().contains(" SERVER remote_server PUBLICATION "));
				assertFalse(
						serverSubscription.definition().getFirst().contains(PostgresSchemaObjects.CONNECTION_TOKEN));
				assertEquals("false", serverSubscription.attributes().get("connectionRequired"));
				assertEquals("true", subscription.attributes().get("connectionRequired"));
				var catalog = new com.sqlapp.data.schemas.Catalog(connection.getCatalog());
				PostgresSchemaObjects.set(catalog, List.of(publication, subscription));
				com.sqlapp.data.schemas.Catalog fromXml = SchemaUtils.readXml(new StringReader(catalog.asXml()));
				assertEquals(PostgresSchemaObjects.get(catalog), PostgresSchemaObjects.get(fromXml));
				sql.execute(subscription.dropDefinition());
				sql.execute(serverSubscription.dropDefinition());
				sql.execute("DROP PUBLICATION changes");
				for (String ddl : PostgresSchemaObjects.createSql(publication, Map.of()))
					sql.execute(ddl);
				for (String ddl : PostgresSchemaObjects.createSql(subscription,
						Map.of(subscription.id(), "host=127.0.0.1 dbname=unreachable")))
					sql.execute(ddl);
				for (String ddl : PostgresSchemaObjects.createSql(serverSubscription, Map.of()))
					sql.execute(ddl);
				assertEquals(publication.definition(),
						reader.readCatalog(connection).stream()
								.filter(o -> o.kind() == Kind.PUBLICATION && o.name().equals("changes")).findFirst()
								.orElseThrow().definition());
				var before = new com.sqlapp.data.schemas.Catalog(connection.getCatalog());
				PostgresSchemaObjects.set(before, List.of(publication));
				var after = before.clone();
				var definition = new java.util.ArrayList<>(publication.definition());
				definition.set(0, definition.getFirst().replace(
						" FOR ALL TABLES EXCEPT (TABLE ONLY roundtrip.hidden), ALL SEQUENCES", " FOR ALL TABLES"));
				PostgresSchemaObjects.set(after,
						List.of(new com.sqlapp.data.db.dialect.postgres.PostgresSchemaObject(publication.kind(),
								publication.schemaName(), publication.name(), publication.parentName(), definition,
								publication.dropDefinition(), publication.attributes())));
				var operations = registry.createSql(before.diff(after));
				assertEquals(1, operations.size());
				assertTrue(operations.getFirst().getSqlText().contains("SET ALL TABLES"));
				for (var operation : operations)
					sql.execute(operation.getSqlText());
				var updated = reader.readCatalog(connection).stream()
						.filter(o -> o.kind() == Kind.PUBLICATION && o.name().equals("changes")).findFirst()
						.orElseThrow();
				assertFalse(updated.definition().getFirst().contains("EXCEPT"));
				assertFalse(updated.definition().getFirst().contains("ALL SEQUENCES"));
			}
		}
	}
}
