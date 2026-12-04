package com.sqlapp.data.db.dialect.postgres.sql;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.postgres.DialectHolder;
import com.sqlapp.data.db.dialect.postgres.PostgresSchemaObject;
import com.sqlapp.data.db.dialect.postgres.PostgresSchemaObjects;
import com.sqlapp.data.db.dialect.postgres.PostgresSchemaObject.Kind;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Catalog;

class Postgres190ReplicationTest {
	@Test
	void publicationSequencesAndExceptionsAreExplicitAndQuoted() {
		assertEquals(
				"CREATE PUBLICATION changes FOR ALL TABLES EXCEPT (TABLE ONLY \"Sales Data\".\"Private Events\"), ALL SEQUENCES",
				new PostgresPublicationBuilder(DialectHolder.postgreSQL190, "changes").allTables()
						.exceptTable("Sales Data", "Private Events", true).allSequences().create());
		assertEquals("CREATE PUBLICATION changes FOR ALL SEQUENCES",
				new PostgresPublicationBuilder(DialectHolder.postgreSQL190, "changes").allSequences().create());
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresPublicationBuilder(DialectHolder.postgreSQL180, "p").allSequences());
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresPublicationBuilder(DialectHolder.postgreSQL180, "p").exceptTable("t"));
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresPublicationBuilder(DialectHolder.postgreSQL190, "p").exceptTable("t").create());
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresPublicationBuilder(DialectHolder.postgreSQL190, "p").allSequences().table("t")
						.create());
	}

	@Test
	void subscriptionsSupportServerAndRetentionWithoutChangingConnectionDefaults() {
		assertEquals(
				"CREATE SUBSCRIPTION sub SERVER \"Remote Server\" PUBLICATION pub WITH (retain_dead_tuples = true, max_retention_duration = 1000, wal_receiver_timeout = '10s')",
				new PostgresSubscriptionBuilder(DialectHolder.postgreSQL190, "sub").server("Remote Server")
						.publication("pub").retainDeadTuples(true).maxRetentionDuration(1000).walReceiverTimeout("10s")
						.buildCreate());
		assertEquals("ALTER SUBSCRIPTION sub REFRESH SEQUENCES",
				new PostgresSubscriptionBuilder(DialectHolder.postgreSQL190, "sub").refreshSequences());
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresSubscriptionBuilder(DialectHolder.postgreSQL180, "sub").server("s"));
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresSubscriptionBuilder(DialectHolder.postgreSQL180, "sub").retainDeadTuples(true));
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresSubscriptionBuilder(DialectHolder.postgreSQL190, "sub").maxRetentionDuration(-1));
		assertThrows(IllegalArgumentException.class,
				() -> new PostgresSubscriptionBuilder(DialectHolder.postgreSQL190, "sub").server("s")
						.connection("host=p"));
	}

	private List<String> diff(Kind kind, String before, String after) {
		var original = new Catalog("db");
		var target = original.clone();
		PostgresSchemaObjects.set(original, List.of(
				new PostgresSchemaObject(kind, null, "obj", null, List.of(before), "DROP " + kind + " obj", Map.of())));
		PostgresSchemaObjects.set(target, List.of(
				new PostgresSchemaObject(kind, null, "obj", null, List.of(after), "DROP " + kind + " obj", Map.of())));
		return DialectHolder.postgreSQL190.createSqlFactoryRegistry().getSqlFactory(original, SqlType.ALTER)
				.createDiffSql(original.diff(target)).stream().map(o -> o.getSqlText()).toList();
	}

	@Test
	void replicationChangesAreAppliedInPlaceAndUnsafeTransitionsFail() {
		assertEquals(List.of("ALTER PUBLICATION \"obj\" SET ALL TABLES EXCEPT (TABLE ONLY s.hidden), ALL SEQUENCES"),
				diff(Kind.PUBLICATION, "CREATE PUBLICATION obj FOR ALL TABLES",
						"CREATE PUBLICATION obj FOR ALL TABLES EXCEPT (TABLE ONLY s.hidden), ALL SEQUENCES"));
		assertEquals(List.of("ALTER PUBLICATION \"obj\" SET ALL SEQUENCES"),
				diff(Kind.PUBLICATION, "CREATE PUBLICATION obj", "CREATE PUBLICATION obj FOR ALL SEQUENCES"));
		assertThrows(IllegalArgumentException.class,
				() -> diff(Kind.PUBLICATION, "CREATE PUBLICATION obj FOR ALL SEQUENCES", "CREATE PUBLICATION obj"));
		assertEquals(
				List.of("ALTER SUBSCRIPTION \"obj\" SERVER \"New Server\"",
						"ALTER SUBSCRIPTION \"obj\" SET (retain_dead_tuples = true)"),
				diff(Kind.SUBSCRIPTION,
						"CREATE SUBSCRIPTION obj CONNECTION 'host=old' PUBLICATION p WITH (retain_dead_tuples=false)",
						"CREATE SUBSCRIPTION obj SERVER \"New Server\" PUBLICATION p WITH (retain_dead_tuples=true)"));
	}
}
