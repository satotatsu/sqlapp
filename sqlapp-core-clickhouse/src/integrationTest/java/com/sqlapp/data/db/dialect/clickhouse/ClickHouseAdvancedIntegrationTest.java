/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.schemas.rowiterator.JdbcDynamicRowIteratorHandler;
import com.sqlapp.jdbc.bulk.BulkInsertResolver;
import com.sqlapp.jdbc.bulk.BulkOption;

/** Runs only against an explicitly authorized, disposable server. */
class ClickHouseAdvancedIntegrationTest {
	@Test
	void recreatesWholeSchemaIncludingEmbeddedIndexesAndProjections() throws Exception {
		withDatabase((connection, dialect, database) -> {
			try (var statement = connection.createStatement()) {
				String qualified = dialect.quote(database);
				statement.execute("CREATE TABLE " + qualified
						+ ".events (id UInt64, INDEX by_id id TYPE minmax GRANULARITY 1, PROJECTION p (SELECT id ORDER BY id)) ENGINE=MergeTree ORDER BY id");
				statement.execute("CREATE VIEW " + qualified + ".v AS SELECT id FROM " + qualified + ".events");
				Schema schema = dialect.readSchema(connection, database);
				var operations = dialect.createSqlFactoryRegistry().createSql(schema, SqlType.CREATE);
				assertTrue(operations.size() >= 4);
				statement.execute("DROP DATABASE " + qualified + " SYNC");
				for (var operation : operations)
					statement.execute(operation.getSqlText());
				Schema recreated = dialect.readSchema(connection, database);
				assertEquals(1, recreated.getTables().size());
				assertEquals(1, recreated.getViews().size());
				assertEquals(1, recreated.getProjections().size());
				assertEquals(1, recreated.getTables().get("events").getIndexes().size());
			}
		});
	}

	@Test
	void crossesServerVersionsWithNativeTypeTags() throws Exception {
		String targetUrl = System.getProperty("sqlapp.test.clickhouse.targetUrl");
		org.junit.jupiter.api.Assumptions.assumeTrue(
				targetUrl != null && !targetUrl.equals(System.getProperty("sqlapp.test.clickhouse.url")),
				"Set SQLAPP_CLICKHOUSE_TARGET_TEST_URL for cross-server verification");
		withDatabase((sourceConnection, sourceDialect, database) -> {
			Properties credentials = testProperties();
			try (Connection targetConnection = DriverManager.getConnection(targetUrl, credentials);
					var sourceStatement = sourceConnection.createStatement();
					var targetStatement = targetConnection.createStatement()) {
				String qualified = sourceDialect.quote(database) + ".cross_version";
				sourceStatement.execute("CREATE TABLE " + qualified
						+ " (id UInt64, arr Array(String), v Variant(String,UInt64), d Dynamic, state AggregateFunction(sum,UInt64), at DateTime64(9,'UTC')) ENGINE = MergeTree ORDER BY id");
				sourceStatement.execute("INSERT INTO " + qualified
						+ " SELECT 1,[unhex('00FF20')],CAST(toUInt64(7) AS Variant(String,UInt64)),CAST('tagged' AS Dynamic),sumState(toUInt64(number)),toDateTime64('2024-01-02 03:04:05.123456789',9,'UTC') FROM numbers(3)");
				targetStatement.execute("CREATE DATABASE " + sourceDialect.quote(database));
				try {
					Table source = sourceDialect.readSchema(sourceConnection, database).getTables()
							.get("cross_version");
					Table target = source.clone();
					target.getDefinition().clear();
					var targetDialect = (ClickHouse) DialectResolver.getInstance().getDialect(targetConnection);
					target.setDialect(targetDialect);
					for (var sql : targetDialect.createSqlFactoryRegistry().createSql(target, SqlType.CREATE))
						targetStatement.execute(sql.getSqlText());
					source.setRowIteratorHandler(new JdbcDynamicRowIteratorHandler(sourceConnection));
					for (Row row : source.getRows()) {
						Row copy = target.newRow();
						for (Column column : source.getColumns())
							copy.put(target.getColumns().get(column.getName()), row.get(column));
						target.getRows().add(copy);
					}
					assertEquals(1, BulkInsertResolver.resolve(targetDialect).execute(targetConnection, target,
							BulkOption.defaults()));
					String query = "SELECT hex(arr[1]),variantType(v),toString(v),dynamicType(d),toString(d),toString(finalizeAggregation(state)),toString(toTimeZone(at,'UTC')) FROM "
							+ qualified;
					try (var expected = sourceStatement.executeQuery(query);
							var actual = targetStatement.executeQuery(query)) {
						assertTrue(expected.next());
						assertTrue(actual.next());
						for (int i = 1; i <= 7; i++)
							assertEquals(expected.getString(i), actual.getString(i), "column " + i);
					}
				} finally {
					targetStatement.execute("DROP DATABASE " + sourceDialect.quote(database) + " SYNC");
				}
			}
		});
	}

	@Test
	@SuppressWarnings("unchecked")
	void preservesScalarBoundariesAndPortableRepresentations() throws Exception {
		withDatabase((connection, dialect, database) -> {
			try (var statement = connection.createStatement()) {
				String sourceName = dialect.quote(database) + ".scalars";
				statement.execute("CREATE TABLE " + sourceName
						+ " (id UInt64,b Bool,i8 Int8,i16 Int16,i32 Int32,i64 Int64,i128 Int128,u8 UInt8,u16 UInt16,u32 UInt32,u64 UInt64,f32 Float32,f64 Float64,dec Decimal(76,20),day Date32,stamp DateTime64(9,'Asia/Tokyo'),uuid UUID,ip IPv6,e Enum8('a'=1,'b'=2),lc LowCardinality(Nullable(String))) ENGINE = MergeTree ORDER BY id");
				statement.execute("INSERT INTO " + sourceName
						+ " SELECT 1,true,-128,-32768,-2147483648,toInt64('-9223372036854775808'),toInt128('-170141183460469231731687303715884105728'),255,65535,4294967295,toUInt64('18446744073709551615'),toFloat32('nan'),toFloat64('-inf'),toDecimal256('123456789012345678901234567890.12345678901234567890',20),toDate32('1900-01-01'),toDateTime64('2024-01-02 03:04:05.123456789',9,'Asia/Tokyo'),toUUID('ffffffff-ffff-ffff-ffff-ffffffffffff'),toIPv6('2001:db8::1'),CAST('a' AS Enum8('a'=1,'b'=2)),NULL");
				Table source = dialect.readSchema(connection, database).getTables().get("scalars");
				Table target = source.clone().setName("scalars_copy");
				target.getDefinition().clear();
				for (var sql : dialect.createSqlFactoryRegistry().createSql(target, SqlType.CREATE))
					statement.execute(sql.getSqlText());
				source.setRowIteratorHandler(new JdbcDynamicRowIteratorHandler(connection));
				for (Row row : source.getRows()) {
					Row copy = target.newRow();
					for (Column column : source.getColumns()) {
						Column destination = target.getColumns().get(column.getName());
						copy.put(destination, destination.getConverter()
								.convertObject(column.getFormatter().format(row.get(column))));
					}
					target.getRows().add(copy);
				}
				assertEquals(1, BulkInsertResolver.resolve(dialect).execute(connection, target, BulkOption.defaults()));
				String columns = String.join(",",
						source.getColumns().stream().map(c -> dialect.quote(c.getName())).toList());
				String query = "SELECT hex(formatRow('RowBinary'," + columns + ")) FROM ";
				String expected;
				try (var rs = statement.executeQuery(query + sourceName)) {
					assertTrue(rs.next());
					expected = rs.getString(1);
				}
				try (var rs = statement.executeQuery(query + dialect.quote(database) + ".scalars_copy")) {
					assertTrue(rs.next());
					assertEquals(expected, rs.getString(1));
				}
			}
		});
	}

	@Test
	void preservesVariantDynamicAndAggregateStatesThroughRowBinary() throws Exception {
		withDatabase((connection, dialect, database) -> {
			try (var statement = connection.createStatement()) {
				String sourceName = dialect.quote(database) + ".opaque";
				statement.execute("CREATE TABLE " + sourceName
						+ " (id UInt64, v Variant(String,UInt64), d Dynamic, state AggregateFunction(sum,UInt64)) ENGINE = MergeTree ORDER BY id");
				statement.execute("INSERT INTO " + sourceName
						+ " SELECT 1,CAST(toUInt64(7) AS Variant(String,UInt64)),CAST('tagged' AS Dynamic),sumState(toUInt64(number)) FROM numbers(3)");
				statement.execute("INSERT INTO " + sourceName
						+ " SELECT 2,CAST(NULL AS Variant(String,UInt64)),CAST(NULL AS Dynamic),sumState(toUInt64(number)) FROM numbers(1)");
				Table source = dialect.readSchema(connection, database).getTables().get("opaque");
				Table target = source.clone().setName("opaque_copy");
				target.getDefinition().clear();
				for (var sql : dialect.createSqlFactoryRegistry().createSql(target, SqlType.CREATE))
					statement.execute(sql.getSqlText());
				source.setRowIteratorHandler(new JdbcDynamicRowIteratorHandler(connection));
				for (Row row : source.getRows()) {
					Row copy = target.newRow();
					for (Column column : source.getColumns())
						copy.put(target.getColumns().get(column.getName()), row.get(column));
					target.getRows().add(copy);
				}
				assertEquals(2, BulkInsertResolver.resolve(dialect).execute(connection, target, BulkOption.defaults()));
				List<String> expected = new ArrayList<>(), actual = new ArrayList<>();
				String query = "SELECT hex(formatRow('RowBinary',id,v,d,state)) FROM ";
				try (var rs = statement.executeQuery(query + sourceName + " ORDER BY id")) {
					while (rs.next())
						expected.add(rs.getString(1));
				}
				try (var rs = statement.executeQuery(query + dialect.quote(database) + ".opaque_copy ORDER BY id")) {
					while (rs.next())
						actual.add(rs.getString(1));
				}
				assertEquals(expected, actual);
			}
		});
	}

	@Test
	void synchronousMutationsUseExplicitKeyPredicates() throws Exception {
		withDatabase((connection, dialect, database) -> {
			try (var statement = connection.createStatement()) {
				String qualified = dialect.quote(database) + ".events";
				statement.execute(
						"CREATE TABLE " + qualified + " (id UInt64, payload String) ENGINE = MergeTree ORDER BY id");
				statement.execute("INSERT INTO " + qualified + " VALUES (1,'old'),(2,'keep')");
				Table table = dialect.readSchema(connection, database).getTables().get("events");
				assertNull(table.getConstraints().getPrimaryKeyConstraint());
				// This is the caller's row-selection intent, not an inferred uniqueness
				// guarantee.
				table.setPrimaryKey(table.getColumns().get("id"));
				Row row = table.newRow();
				row.put("id", 1);
				row.put("payload", new byte[] { 0, -1, 32 });
				table.getRows().add(row);
				var registry = dialect.createSqlFactoryRegistry();
				for (var node : registry.createSqlNodes(table, SqlType.UPDATE)) {
					var handler = new com.sqlapp.jdbc.sql.JdbcHandler(node);
					handler.setDialect(dialect);
					handler.execute(connection, row);
				}
				try (var rs = statement.executeQuery("SELECT hex(payload) FROM " + qualified + " WHERE id=1")) {
					assertTrue(rs.next());
					assertEquals("00FF20", rs.getString(1));
				}
				for (var node : registry.createSqlNodes(table, SqlType.DELETE)) {
					var handler = new com.sqlapp.jdbc.sql.JdbcHandler(node);
					handler.setDialect(dialect);
					handler.execute(connection, row);
				}
				try (var rs = statement.executeQuery("SELECT id FROM " + qualified)) {
					assertTrue(rs.next());
					assertEquals(2, rs.getLong(1));
					assertFalse(rs.next());
				}
			}
		});
	}

	@Test
	void generatesPhysicalDesignAndAltersModeledColumns() throws Exception {
		withDatabase((connection, dialect, database) -> {
			var registry = dialect.createSqlFactoryRegistry();
			Table table = new Table("events").setSchemaName(database);
			table.setDialect(dialect);
			table.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNullable(false));
			table.getColumns().add(new Column("payload").setDataType(DataType.VARCHAR).setDefaultValue("'old'"));
			Index index = new Index("by_id").setStatement("id");
			index.getSpecifics().put("clickhouse.type", "minmax");
			table.getIndexes().add(index);
			table.getSpecifics().put("clickhouse.order_by", "id");
			table.getSpecifics().put("clickhouse.settings", "index_granularity=8192");
			table.setRemarks("quote' slash\\ and 日本語");
			try (var statement = connection.createStatement()) {
				for (var sql : registry.createSql(table, SqlType.CREATE))
					statement.execute(sql.getSqlText());
				Projection projection = new Projection("by_payload").setTableName("events")
						.setTableSchemaName(database);
				projection.setStatement("SELECT id, payload ORDER BY id");
				for (var sql : registry.createSql(projection, SqlType.CREATE))
					statement.execute(sql.getSqlText());
				var schema = dialect.readSchema(connection, database);
				assertEquals(1, schema.getTables().get("events").getIndexes().size());
				assertEquals("by_payload", schema.getProjections().getFirst().getSpecifics().get("clickhouse.name"));
				assertEquals(table.getRemarks(), schema.getTables().get("events").getRemarks());
				Table target = table.clone();
				target.getColumns().get("payload").setDefaultValue(null).setRemarks("updated");
				target.getColumns().add(new Column("extra").setDataType(DataType.INT).setDefaultValue("3"));
				target.getIndexes().get("by_id").getSpecifics().put("clickhouse.granularity", "2");
				for (var sql : registry.createSql(table.diff(target, new DefaultSchemaEqualsHandler()), SqlType.ALTER))
					statement.execute(sql.getSqlText());
				var changed = dialect.readSchema(connection, database).getTables().get("events");
				assertEquals("updated", changed.getColumns().get("payload").getRemarks());
				assertNull(changed.getColumns().get("payload").getDefaultValue());
				assertEquals("3", changed.getColumns().get("extra").getDefaultValue());
				assertEquals("2", changed.getIndexes().get("by_id").getSpecifics().get("clickhouse.granularity"));
			}
		});
	}

	@Test
	@SuppressWarnings("unchecked")
	void transfersEveryValueThroughStreamingAndPortableText() throws Exception {
		withDatabase((connection, dialect, database) -> {
			String sourceName = dialect.quote(database) + ".`source`";
			try (var statement = connection.createStatement()) {
				statement.execute("CREATE TABLE " + sourceName
						+ " (id UInt64, payload FixedString(3), tags Array(String), pairs Array(Tuple(n UInt64, payload FixedString(3))), m Map(String, Array(Decimal(38,9))), wide Int256, at DateTime64(9,'UTC'), nullable Nullable(String), unused String EPHEMERAL) ENGINE = MergeTree ORDER BY id");
				statement.execute("INSERT INTO " + sourceName
						+ " (id,payload,tags,pairs,m,wide,at,nullable) VALUES (1,unhex('00FF20'),[unhex('00FF20'),'日本語'],[(18446744073709551615,unhex('00FF20'))],map('key',[toDecimal128('123456789.123456789',9)]),toInt256('170141183460469231731687303715884105728'),toDateTime64('2024-01-02 03:04:05.123456789',9,'UTC'),NULL)");
				var schema = dialect.readSchema(connection, database);
				Table source = schema.getTables().get("source");
				assertNull(source.getColumns().get("unused"));
				Table target = source.clone().setName("target");
				target.getDefinition().clear();
				for (var sql : dialect.createSqlFactoryRegistry().createSql(target, SqlType.CREATE))
					statement.execute(sql.getSqlText());
				source.setRowIteratorHandler(new JdbcDynamicRowIteratorHandler(connection));
				for (Row row : source.getRows()) {
					Row copy = target.newRow();
					for (Column column : source.getColumns()) {
						String portable = column.getFormatter().format(row.get(column));
						Column destination = target.getColumns().get(column.getName());
						copy.put(destination, destination.getConverter().convertObject(portable));
					}
					target.getRows().add(copy);
				}
				assertEquals(1, BulkInsertResolver.resolve(dialect).execute(connection, target, BulkOption.defaults()));
				Table batch = target.clone().setName("target_batch");
				for (var sql : dialect.createSqlFactoryRegistry().createSql(batch, SqlType.CREATE))
					statement.execute(sql.getSqlText());
				assertEquals(1, BulkInsertResolver.resolve(dialect, com.sqlapp.jdbc.bulk.BulkInsertMethod.JDBC_BATCH)
						.execute(connection, batch, BulkOption.defaults()));
				String columns = "id,payload,tags,pairs,m,wide,at,nullable";
				String query = "SELECT hex(formatRow('RowBinary'," + columns + ")) FROM ";
				String expected;
				try (var rs = statement.executeQuery(query + sourceName)) {
					assertTrue(rs.next());
					expected = rs.getString(1);
				}
				try (var rs = statement.executeQuery(query + dialect.quote(database) + ".`target`")) {
					assertTrue(rs.next());
					assertEquals(expected, rs.getString(1));
				}
				try (var rs = statement.executeQuery(query + dialect.quote(database) + ".`target_batch`")) {
					assertTrue(rs.next());
					assertEquals(expected, rs.getString(1));
				}
			}
		});
	}

	@Test
	void tableCountDoesNotAddMetadataQueries() throws Exception {
		withDatabase((connection, dialect, database) -> {
			List<String> queries = new ArrayList<>();
			Connection recording = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { Connection.class }, (p, m, args) -> {
						if (m.getName().equals("prepareStatement"))
							queries.add((String) args[0]);
						try {
							return m.invoke(connection, args);
						} catch (InvocationTargetException e) {
							throw e.getCause();
						}
					});
			try (var statement = connection.createStatement()) {
				for (int i = 0; i < 6; i++) {
					statement.execute("CREATE TABLE " + dialect.quote(database) + ".t" + i
							+ " (id UInt64, INDEX ix id TYPE minmax GRANULARITY 1, PROJECTION p (SELECT id ORDER BY id)) ENGINE = MergeTree ORDER BY id");
					if (i == 0) {
						dialect.readSchema(recording, database);
						int first = queries.size();
						queries.clear();
						for (int j = 1; j < 6; j++)
							statement.execute("CREATE TABLE " + dialect.quote(database) + ".t" + j + " AS "
									+ dialect.quote(database) + ".t0");
						var schema = dialect.readSchema(recording, database);
						assertEquals(6, schema.getTables().size());
						assertEquals(6, schema.getProjections().size());
						assertEquals(first, queries.size(), queries.toString());
						break;
					}
				}
			}
		});
	}

	private interface DatabaseTest {
		void run(Connection connection, ClickHouse dialect, String database) throws Exception;
	}

	private Properties testProperties() {
		Properties credentials = new Properties();
		credentials.setProperty("user", System.getProperty("sqlapp.test.clickhouse.user", "default"));
		credentials.setProperty("password", System.getProperty("sqlapp.test.clickhouse.password", ""));
		// Test-only per-query opt-ins for the 24.8 experimental-type fixtures.
		credentials.setProperty("clickhouse_setting_allow_experimental_variant_type", "1");
		credentials.setProperty("clickhouse_setting_allow_experimental_dynamic_type", "1");
		return credentials;
	}

	private void withDatabase(DatabaseTest test) throws Exception {
		Properties credentials = testProperties();
		String database = "sqlapp_test_" + UUID.randomUUID().toString().replace("-", "");
		try (Connection connection = DriverManager.getConnection(System.getProperty("sqlapp.test.clickhouse.url"),
				credentials); var statement = connection.createStatement()) {
			ClickHouse dialect = assertInstanceOf(ClickHouse.class,
					DialectResolver.getInstance().getDialect(connection));
			statement.execute("CREATE DATABASE " + dialect.quote(database));
			try {
				test.run(connection, dialect, database);
			} finally {
				statement.execute("DROP DATABASE " + dialect.quote(database) + " SYNC");
			}
		}
	}
}
