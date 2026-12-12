/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.clickhouse;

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
import com.sqlapp.data.db.dialect.clickhouse.ClickHouse;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.schemas.rowiterator.JdbcDynamicRowIteratorHandler;
import com.sqlapp.jdbc.bulk.BulkInsertResolver;
import com.sqlapp.jdbc.bulk.BulkOption;

/** Runs only against an explicitly authorized, disposable server. */
class ClickHouseAdvancedIntegrationTest extends ClickHouseDockerTestSupport {
	@Test
	void numericLiteralsPreserveDecimalAndWideIntegerValues() throws Exception {
		withDatabase((connection, dialect, database) -> {
			String decimal = "123456789012345678901234567890.12345678901234567890";
			String integer = "57896044618658097711785492504343953926634992332820282019728792003956564819967";
			try (var statement = connection.createStatement()) {
				// Reproduce the old numeric-token path before checking the generated literal.
				try (var rs = statement.executeQuery("SELECT CAST(" + decimal + " AS Decimal(76,20))")) {
					assertTrue(rs.next());
					assertNotEquals(0, new java.math.BigDecimal(decimal).compareTo(rs.getBigDecimal(1)));
				}
				String qualified = "`" + database + "`.`literal_numbers`";
				statement.execute("CREATE TABLE " + qualified
						+ " (d Decimal(76,20), n Int256, nested Map(String,Array(Decimal(76,20)))) ENGINE=MergeTree ORDER BY tuple()");
				var table = dialect.readSchema(connection, database).getTables().get("literal_numbers");
				String literal = dialect.getSqlValueDefinition(table.getColumns().get("d"),
						new java.math.BigDecimal(decimal));
				String wide = dialect.getSqlValueDefinition(table.getColumns().get("n"),
						new java.math.BigInteger(integer));
				String nested = dialect.getSqlValueDefinition(table.getColumns().get("nested"),
						java.util.Map.of("x", List.of(new java.math.BigDecimal(decimal))));
				statement.execute("INSERT INTO " + qualified + " SELECT " + literal + "," + wide + "," + nested);
				for (var type : List.of(SqlType.UPDATE, SqlType.DELETE))
					assertThrows(com.sqlapp.exceptions.MissingWhereClauseKeyException.class,
							() -> dialect.createSqlFactoryRegistry().createSql(table, type));
				var row = table.newRow();
				row.put("d", new java.math.BigDecimal(decimal));
				row.put("n", new java.math.BigInteger(integer));
				row.put("nested", java.util.Map.of("x", List.of(new java.math.BigDecimal(decimal))));
				table.getRows().add(row);
				var node = dialect.createSqlFactoryRegistry().createSqlNodes(table, SqlType.INSERT_ROWS).getFirst();
				var handler = new com.sqlapp.jdbc.sql.JdbcHandler(node);
				handler.setDialect(dialect);
				handler.execute(connection, table.getRows());
				try (var rs = statement.executeQuery("SELECT d,toString(n),nested['x'][1] FROM " + qualified)) {
					assertTrue(rs.next());
					assertEquals(0, new java.math.BigDecimal(decimal).compareTo(rs.getBigDecimal(1)));
					assertEquals(integer, rs.getString(2));
					assertEquals(0, new java.math.BigDecimal(decimal).compareTo(rs.getBigDecimal(3)));
					assertTrue(rs.next());
					assertEquals(0, new java.math.BigDecimal(decimal).compareTo(rs.getBigDecimal(1)));
					assertEquals(integer, rs.getString(2));
					assertEquals(0, new java.math.BigDecimal(decimal).compareTo(rs.getBigDecimal(3)));
					assertFalse(rs.next());
				}
			}
		});
	}

	@Test
	void insertRowsSupportsScalarColumnsWithBinaryAndNullValues() throws Exception {
		withDatabase((connection, dialect, database) -> {
			String qualified = dialect.quote(database) + ".scalar_rows";
			try (var statement = connection.createStatement()) {
				statement.execute("CREATE TABLE " + qualified
						+ " (id UInt64,payload Nullable(String)) ENGINE=MergeTree ORDER BY id");
				var table = dialect.readSchema(connection, database).getTables().get("scalar_rows");
				var first = table.newRow();
				first.put("id", 1L);
				first.put("payload", new byte[] { 0, -1, 32 });
				table.getRows().add(first);
				var second = table.newRow();
				second.put("id", 2L);
				second.put("payload", null);
				table.getRows().add(second);
				var node = dialect.createSqlFactoryRegistry().createSqlNodes(table, SqlType.INSERT_ROWS).getFirst();
				var handler = new com.sqlapp.jdbc.sql.JdbcHandler(node);
				handler.setDialect(dialect);
				handler.execute(connection, table.getRows());
				try (var rows = statement
						.executeQuery("SELECT id,hex(payload),isNull(payload) FROM " + qualified + " ORDER BY id")) {
					assertTrue(rows.next());
					assertEquals(1, rows.getInt(1));
					assertEquals("00FF20", rows.getString(2));
					assertEquals(0, rows.getInt(3));
					assertTrue(rows.next());
					assertEquals(2, rows.getInt(1));
					assertNull(rows.getString(2));
					assertEquals(1, rows.getInt(3));
					assertFalse(rows.next());
				}
			}
		});
	}

	@Test
	void insertRowsPreservesNativeTagsNullsAndGeneratedColumnsInOneStatement() throws Exception {
		withDatabase((connection, dialect, database) -> {
			String sourceName = dialect.quote(database) + ".many_source",
					targetName = dialect.quote(database) + ".many_copy";
			var registry = dialect.createSqlFactoryRegistry();
			try (var statement = connection.createStatement()) {
				statement.execute("CREATE TABLE " + sourceName
						+ " (id UInt64, v Variant(String,UInt64), d Dynamic, arr Array(Nullable(UInt64)), rec Tuple(a UInt64,b String), m Map(String,Array(Decimal(38,9))), state AggregateFunction(sum,UInt64), padded FixedString(3), nullable Nullable(String), at DateTime64(9,'UTC'), mat Array(UInt64) MATERIALIZED [id], aliased Variant(String,UInt64) ALIAS v) ENGINE=MergeTree ORDER BY id");
				String insert = "INSERT INTO " + sourceName + " (id,v,d,arr,rec,m,state,padded,nullable,at) ";
				statement.execute(insert
						+ "SELECT 1,CAST(toUInt64(7) AS Variant(String,UInt64)),CAST(toUInt64(7) AS Dynamic),[toUInt64('18446744073709551615'),NULL],(toUInt64(7),unhex('00FF20')),map('x',[toDecimal128('123456789.123456789',9)]),sumState(toUInt64(number)),unhex('00FF20'),NULL,toDateTime64('2024-01-02 03:04:05.123456789',9,'UTC') FROM numbers(3)");
				statement.execute(insert
						+ "SELECT 2,CAST('tagged' AS Variant(String,UInt64)),CAST([toUInt64(7)] AS Dynamic),[],(toUInt64(0),''),map(),sumState(toUInt64(number)),unhex('FF0001'),unhex('FF'),toDateTime64('2024-01-02 03:04:06.987654321',9,'UTC') FROM numbers(1)");
				statement.execute(insert
						+ "SELECT 3,CAST(NULL AS Variant(String,UInt64)),CAST(NULL AS Dynamic),[],(toUInt64(0),''),map(),sumState(toUInt64(number)),'',NULL,toDateTime64('2024-01-02 03:04:07.000000001',9,'UTC') FROM numbers(0)");
				var source = dialect.readSchema(connection, database).getTables().get("many_source");
				var target = source.clone().setName("many_copy");
				target.getDefinition().clear();
				for (var operation : registry.createSql(target, SqlType.CREATE))
					statement.execute(operation.getSqlText());
				source.setRowIteratorHandler(new JdbcDynamicRowIteratorHandler(connection));
				for (var row : source.getRows()) {
					var copy = target.newRow();
					for (var column : source.getColumns())
						copy.put(column.getName(), row.get(column));
					target.getRows().add(copy);
				}
				assertEquals(3, target.getRows().size());
				var node = registry.createSqlNodes(target, SqlType.INSERT_ROWS).getFirst();
				var evaluated = node.eval(target.getRows());
				assertEquals(30, evaluated.getParameterSize());
				assertTrue(evaluated.getSql().contains("UNION ALL"), evaluated.getSql());
				var inserts = new ArrayList<String>();
				var recording = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
						new Class<?>[] { Connection.class }, (proxy, method, args) -> {
							if (method.getName().equals("prepareStatement")
									&& args[0].toString().stripLeading().startsWith("INSERT"))
								inserts.add(args[0].toString());
							try {
								return method.invoke(connection, args);
							} catch (InvocationTargetException failure) {
								throw failure.getCause();
							}
						});
				var handler = new com.sqlapp.jdbc.sql.JdbcHandler(node);
				handler.setDialect(dialect);
				handler.execute(recording, target.getRows());
				assertEquals(1, inserts.size(), inserts.toString());
				String columns = source.getColumns().stream().map(c -> dialect.quote(c.getName()))
						.collect(java.util.stream.Collectors.joining(","));
				String query = "SELECT hex(formatRow('RowBinary'," + columns + ")) FROM ";
				var expected = new ArrayList<String>();
				var actual = new ArrayList<String>();
				try (var rows = statement.executeQuery(query + sourceName + " ORDER BY id")) {
					while (rows.next())
						expected.add(rows.getString(1));
				}
				try (var rows = statement.executeQuery(query + targetName + " ORDER BY id")) {
					while (rows.next())
						actual.add(rows.getString(1));
				}
				assertEquals(expected, actual);
				statement.execute("TRUNCATE TABLE " + targetName);
				target.getRows().getLast().put("arr",
						com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseNativeBinaryCodec.pack("Array(String)",
								new byte[] { 0 }));
				assertThrows(Exception.class, () -> handler.execute(connection, target.getRows()));
				try (var rows = statement.executeQuery("SELECT count() FROM " + targetName)) {
					assertTrue(rows.next());
					assertEquals(0, rows.getInt(1));
				}
			}
		});
	}

	@Test
	void altersNestedColumnTypesFromNativeAndStructureOnlyDifferences() throws Exception {
		withDatabase((connection, dialect, database) -> {
			String qualified = dialect.quote(database) + ".structured_alter";
			var registry = dialect.createSqlFactoryRegistry();
			try (var statement = connection.createStatement()) {
				statement.execute("CREATE TABLE " + qualified
						+ " (arr Array(Nullable(UInt8)), mapped Map(String, Array(Nullable(UInt8))), record Tuple(`東京` Nullable(UInt8), labels Array(String))) ENGINE=MergeTree ORDER BY tuple()");
				statement.execute("INSERT INTO " + qualified
						+ " VALUES([7,NULL,255],map('x',[1,NULL,255]),(255,['日本語',''])),([],map(),(NULL,[]))");
				var original = new ArrayList<String>();
				String values = "SELECT toString(tuple(*)) FROM " + qualified + " ORDER BY toString(tuple(*))";
				try (var rows = statement.executeQuery(values)) {
					while (rows.next())
						original.add(rows.getString(1));
				}
				assertEquals(2, original.size());
				for (String width : List.of("UInt16", "UInt32")) {
					var before = dialect.readSchema(connection, database).getTables().get("structured_alter");
					before.getDefinition().clear();
					var after = before.clone();
					var types = List.of("Array(Nullable(" + width + "))", "Map(String, Array(Nullable(" + width + ")))",
							"Tuple(`東京` Nullable(" + width + "), labels Array(String))");
					for (int i = 0; i < types.size(); i++) {
						var column = after.getColumns().get(i);
						if (width.equals("UInt16"))
							dialect.setDbType(types.get(i), null, null, column);
						else
							column.setDataTypeName(null).setTypeStructure(
									com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseTypeStructures
											.parse(types.get(i)));
					}
					var operations = registry.createSql(before.diff(after, new DefaultSchemaEqualsHandler()),
							SqlType.ALTER);
					assertEquals(3, operations.size());
					for (var operation : operations)
						statement.execute(operation.getSqlText());
					var actual = dialect.readSchema(connection, database).getTables().get("structured_alter");
					for (int i = 0; i < types.size(); i++)
						assertEquals(
								com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseTypeStructures.parse(types.get(i)),
								actual.getColumns().get(i).getTypeStructure());
					var copied = new ArrayList<String>();
					try (var rows = statement.executeQuery(values)) {
						while (rows.next())
							copied.add(rows.getString(1));
					}
					assertEquals(original, copied);
				}
			}
		});
	}

	@Test
	void structuredTypesCreateReadAndRecreateWithoutNativeTypeNames() throws Exception {
		withDatabase((connection, dialect, database) -> {
			var nested = TypeStructure.list(TypeStructure
					.struct(List.of(new TypeStructure.Field("東京`\\field", TypeStructure.scalar("Nullable(UInt64)")),
							new TypeStructure.Field("labels", TypeStructure.map(TypeStructure.scalar("String"),
									TypeStructure.list(TypeStructure.scalar("Decimal(20, 5)")))))));
			var table = new Table("structured").setSchemaName(database);
			table.setDialect(dialect);
			table.getColumns()
					.add(new Column("payload").setDataType(DataType.OTHER).setNullable(false).setTypeStructure(nested));
			try (var statement = connection.createStatement()) {
				statement.execute(
						dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).getFirst().getSqlText());
				String qualified = dialect.quote(database) + ".structured";
				statement.execute(
						"INSERT INTO " + qualified + " SELECT [(NULL,map('key',[toDecimal128('123.45000',5)]))]");
				var actual = dialect.readSchema(connection, database).getTables().get("structured");
				assertEquals(nested, actual.getColumns().get("payload").getTypeStructure());
				Table restored = SchemaUtils.readXml(new java.io.StringReader(actual.asXml()));
				assertEquals(nested, restored.getColumns().get("payload").getTypeStructure());
				restored.setName("recreated").setSchemaName(database).setDefinition((String) null);
				for (var column : restored.getColumns())
					column.setDataTypeName(null);
				statement.execute(
						dialect.createSqlFactoryRegistry().createSql(restored, SqlType.CREATE).getFirst().getSqlText());
				statement.execute("INSERT INTO " + dialect.quote(database) + ".recreated SELECT * FROM " + qualified);
				try (var rows = statement.executeQuery("SELECT toString(payload) FROM " + qualified
						+ " UNION ALL SELECT toString(payload) FROM " + dialect.quote(database) + ".recreated")) {
					assertTrue(rows.next());
					String original = rows.getString(1);
					assertTrue(rows.next());
					assertEquals(original, rows.getString(1));
					assertFalse(rows.next());
				}
				assertEquals(nested, dialect.readSchema(connection, database).getTables().get("recreated").getColumns()
						.get("payload").getTypeStructure());
			}
		});
	}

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
		String targetUrl = peerUrl();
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

	@Test
	void altersReadProjectionSelectWithoutChangingBaseRows() throws Exception {
		withDatabase((connection, dialect, database) -> {
			var registry = dialect.createSqlFactoryRegistry();
			try (var statement = connection.createStatement()) {
				statement.execute("CREATE TABLE " + database
						+ ".projection_alter (id UInt64, payload String, PROJECTION by_id (SELECT id, payload ORDER BY id)) ENGINE=MergeTree ORDER BY id");
				statement.execute("INSERT INTO " + database + ".projection_alter VALUES (1,'one'),(2,'two')");
				var original = dialect.readSchema(connection, database).getProjections().getFirst();
				var target = original.clone().setStatement("SELECT payload, id ORDER BY payload, id");
				var operations = registry.createSql(original.diff(target, new DefaultSchemaEqualsHandler()),
						SqlType.ALTER);
				assertEquals(2, operations.size());
				for (var operation : operations)
					statement.execute(operation.getSqlText());
				var reread = dialect.readSchema(connection, database).getProjections().getFirst();
				assertEquals("by_id", reread.getSpecifics().get("clickhouse.name"));
				assertTrue(String.join(" ", reread.getStatement()).contains("ORDER BY payload, id"), reread.toString());
				var renamed = reread.clone().setName("projection_alter/renamed");
				renamed.getSpecifics().put("clickhouse.name", "renamed`projection");
				for (var operation : registry.createSql(reread.diff(renamed, new DefaultSchemaEqualsHandler()),
						SqlType.ALTER))
					statement.execute(operation.getSqlText());
				var renamedSchema = dialect.readSchema(connection, database);
				assertEquals(1, renamedSchema.getProjections().size());
				assertEquals("renamed`projection",
						renamedSchema.getProjections().getFirst().getSpecifics().get("clickhouse.name"));
				try (var rows = statement
						.executeQuery("SELECT id, payload FROM " + database + ".projection_alter ORDER BY id")) {
					assertTrue(rows.next());
					assertEquals(1, rows.getLong(1));
					assertEquals("one", rows.getString(2));
					assertTrue(rows.next());
					assertEquals(2, rows.getLong(1));
					assertEquals("two", rows.getString(2));
					assertFalse(rows.next());
				}
			}
		});
	}

	@Test
	void temporaryTruncateIsSessionScopedAndCannotTruncateAPersistentNamesake() throws Exception {
		withDatabase((connection, dialect, database) -> {
			var registry = dialect.createSqlFactoryRegistry();
			registry.getTableOptions().setTemporaryTableNamePrefix(t -> "tmp_");
			registry.getTableOptions().setTemporaryTableNameSuffix(t -> "_end");
			var model = new Table("work").setSchemaName(database);
			model.getColumns().add(new Column("id").setDataType(DataType.INT).setNullable(false));
			String qualified = dialect.quote(database) + ".`tmp_work_end`";
			try (var statement = connection.createStatement()) {
				statement.execute("CREATE TABLE " + qualified + " (id Int32) ENGINE=Memory");
				statement.execute("INSERT INTO " + qualified + " VALUES (99)");
			}
			var properties = testProperties();
			properties.setProperty("custom_http_params", "session_id=" + UUID.randomUUID());
			String url = sourceUrl().substring(0, sourceUrl().lastIndexOf('/') + 1) + database;
			try (var session = DriverManager.getConnection(url, properties);
					var statement = session.createStatement()) {
				for (var operation : registry.createSql(model, SqlType.CREATE_TEMPORARY))
					statement.execute(operation.getSqlText());
				try {
					statement.execute("INSERT INTO `tmp_work_end` VALUES (1),(2)");
					String truncate = registry.createSql(model, SqlType.TRUNCATE_TEMPORARY).getFirst().getSqlText();
					assertThrows(java.sql.SQLException.class, () -> {
						try (var other = DriverManager.getConnection(url, testProperties());
								var outside = other.createStatement()) {
							outside.execute(truncate);
						}
					});
					statement.execute(truncate);
					try (var rows = statement.executeQuery("SELECT count() FROM `tmp_work_end`")) {
						assertTrue(rows.next());
						assertEquals(0, rows.getInt(1));
					}
					statement.execute("INSERT INTO `tmp_work_end` VALUES (3)");
					statement.execute("DROP TEMPORARY TABLE `tmp_work_end`");
					assertThrows(java.sql.SQLException.class, () -> statement.execute(truncate));
					try (var rows = statement.executeQuery("SELECT id FROM " + qualified)) {
						assertTrue(rows.next());
						assertEquals(99, rows.getInt(1));
						assertFalse(rows.next());
					}
				} finally {
					statement.execute("DROP TEMPORARY TABLE IF EXISTS `tmp_work_end`");
				}
			}
		});
	}

	@Test
	void standaloneIndexAlterRebuildsReadMetadataAndKeepsRows() throws Exception {
		withDatabase((connection, dialect, database) -> {
			var registry = dialect.createSqlFactoryRegistry();
			try (var statement = connection.createStatement()) {
				statement.execute("CREATE TABLE " + database
						+ ".index_alter (id UInt64, INDEX old id TYPE minmax GRANULARITY 1) ENGINE=MergeTree ORDER BY id");
				statement.execute("INSERT INTO " + database + ".index_alter VALUES (1),(2)");
				var original = dialect.readSchema(connection, database).getTables().get("index_alter").getIndexes()
						.getFirst();
				var target = original.clone().setName("new`index").setStatement("id % 10");
				target.getSpecifics().put("clickhouse.type", "set(100)");
				target.getSpecifics().put("clickhouse.granularity", "2");
				var operations = registry.createSql(original.diff(target, new DefaultSchemaEqualsHandler()),
						SqlType.ALTER);
				assertEquals(2, operations.size());
				for (var operation : operations)
					statement.execute(operation.getSqlText());
				var reread = dialect.readSchema(connection, database).getTables().get("index_alter");
				assertEquals(1, reread.getIndexes().size());
				var index = reread.getIndexes().getFirst();
				assertEquals("new`index", index.getName());
				assertEquals("set(100)", index.getSpecifics().get("clickhouse.type"));
				assertEquals("2", index.getSpecifics().get("clickhouse.granularity"));
				assertTrue(String.join(" ", index.getStatement()).contains("id % 10"));
				try (var rows = statement.executeQuery("SELECT id FROM " + database + ".index_alter ORDER BY id")) {
					assertTrue(rows.next());
					assertEquals(1, rows.getInt(1));
					assertTrue(rows.next());
					assertEquals(2, rows.getInt(1));
					assertFalse(rows.next());
				}
			}
		});
	}

	@Test
	void viewCommentsPreserveUuidsQueriesAndMaterializedViewTriggers() throws Exception {
		withDatabase((connection, dialect, database) -> {
			var registry = dialect.createSqlFactoryRegistry();
			try (var statement = connection.createStatement()) {
				statement.execute(
						"CREATE TABLE " + database + ".comment_source(id UInt64) ENGINE=MergeTree ORDER BY id");
				statement.execute(
						"CREATE TABLE " + database + ".comment_target(id UInt64) ENGINE=MergeTree ORDER BY id");
				statement.execute("CREATE VIEW " + database + ".comment_view SQL SECURITY INVOKER AS SELECT id FROM "
						+ database + ".comment_source");
				statement.execute("CREATE MATERIALIZED VIEW " + database
						+ ".comment_stored ENGINE=MergeTree ORDER BY id AS SELECT id FROM " + database
						+ ".comment_source");
				statement.execute("CREATE MATERIALIZED VIEW " + database + ".comment_to TO " + database
						+ ".comment_target AS SELECT id FROM " + database + ".comment_source");
				statement.execute("INSERT INTO " + database + ".comment_source VALUES (1)");
				var schema = dialect.readSchema(connection, database);
				for (Table original : List.of(schema.getViews().get("comment_view"),
						schema.getMviews().get("comment_stored"), schema.getMviews().get("comment_to"))) {
					String uuid;
					String metadata = "SELECT toString(uuid), comment FROM system.tables WHERE database='" + database
							+ "' AND name='" + original.getName() + "'";
					try (var rows = statement.executeQuery(metadata)) {
						assertTrue(rows.next());
						uuid = rows.getString(1);
					}
					var edited = original.clone().setRemarks("日本語'\\ comment");
					for (var operation : registry.createSql(original.diff(edited, new DefaultSchemaEqualsHandler())))
						statement.execute(operation.getSqlText());
					try (var rows = statement.executeQuery(metadata)) {
						assertTrue(rows.next());
						assertEquals(uuid, rows.getString(1));
						assertEquals(edited.getRemarks(), rows.getString(2));
					}
					edited.setRemarks(null);
					for (var operation : registry.createSql(edited, SqlType.SET_COMMENT))
						statement.execute(operation.getSqlText());
					try (var rows = statement.executeQuery(metadata)) {
						assertTrue(rows.next());
						assertEquals(uuid, rows.getString(1));
						assertEquals("", rows.getString(2));
					}
				}
				statement.execute("INSERT INTO " + database + ".comment_source VALUES (2)");
				var reread = dialect.readSchema(connection, database);
				assertTrue(String.join(" ", reread.getViews().get("comment_view").getDefinition())
						.contains("SQL SECURITY INVOKER"));
				for (String name : List.of("comment_view", "comment_stored", "comment_target"))
					try (var rows = statement
							.executeQuery("SELECT id FROM " + database + "." + name + " ORDER BY id")) {
						assertTrue(rows.next());
						assertEquals(1, rows.getLong(1));
						assertTrue(rows.next());
						assertEquals(2, rows.getLong(1));
						assertFalse(rows.next());
					}
			}
		});
	}

	@Test
	void schemaAlterComposesIndexViewAndIndependentProjectionChanges() throws Exception {
		withDatabase((connection, dialect, database) -> {
			try (var statement = connection.createStatement()) {
				statement.execute("CREATE TABLE " + database
						+ ".schema_events (id UInt64, INDEX by_id id TYPE minmax GRANULARITY 1) ENGINE=MergeTree ORDER BY id");
				statement.execute("CREATE TABLE " + database
						+ ".schema_projected (id UInt64, PROJECTION by_id (SELECT id ORDER BY id)) ENGINE=MergeTree ORDER BY id");
				statement.execute(
						"CREATE VIEW " + database + ".schema_view AS SELECT id FROM " + database + ".schema_events");
				for (String name : List.of("schema_events", "schema_projected"))
					statement.execute("INSERT INTO " + database + "." + name + " VALUES (1),(2)");
				var before = dialect.readSchema(connection, database);
				before.getTables().get("schema_events").setDefinition((String) null);
				var after = before.clone();
				after.getTables().get("schema_events").getIndexes().getFirst().getSpecifics()
						.put("clickhouse.granularity", "2");
				after.getViews().getFirst().setRemarks("schema diff comment");
				after.getProjections().getFirst().setStatement("SELECT id, id + 1 AS extra ORDER BY id");
				var registry = dialect.createSqlFactoryRegistry();
				var operations = registry.createSql(before.diff(after, new DefaultSchemaEqualsHandler()));
				assertEquals(5, operations.size());
				for (var operation : operations)
					statement.execute(operation.getSqlText());
				var reread = dialect.readSchema(connection, database);
				assertEquals("2", reread.getTables().get("schema_events").getIndexes().getFirst().getSpecifics()
						.get("clickhouse.granularity"));
				assertEquals("schema diff comment", reread.getViews().getFirst().getRemarks());
				assertTrue(String.join(" ", reread.getProjections().getFirst().getStatement()).contains("extra"));
				for (String name : List.of("schema_events", "schema_projected", "schema_view"))
					try (var rows = statement
							.executeQuery("SELECT id FROM " + database + "." + name + " ORDER BY id")) {
						assertTrue(rows.next());
						assertEquals(1, rows.getInt(1));
						assertTrue(rows.next());
						assertEquals(2, rows.getInt(1));
						assertFalse(rows.next());
					}
			}
		});
	}

	@Test
	void sqlUdfBodyAlterUsesReplacementAndSchemaDifference() throws Exception {
		withDatabase((connection, dialect, database) -> {
			String name = "sqlapp_test_udf_" + UUID.randomUUID().toString().replace("-", "");
			var function = new com.sqlapp.data.schemas.Function(name).setSchemaName(database).setStatement("x + 1");
			function.getArguments().add(new com.sqlapp.data.schemas.NamedArgument("x"));
			var registry = dialect.createSqlFactoryRegistry();
			try (var statement = connection.createStatement()) {
				try {
					for (var operation : registry.createSql(function, SqlType.CREATE))
						statement.execute(operation.getSqlText());
					try (var rows = statement.executeQuery("SELECT " + dialect.quote(name) + "(3)")) {
						assertTrue(rows.next());
						assertEquals(4, rows.getInt(1));
					}
					var replaced = function.clone().setStatement("x * 2");
					for (var operation : registry.createSql(function.diff(replaced, new DefaultSchemaEqualsHandler())))
						statement.execute(operation.getSqlText());
					try (var rows = statement.executeQuery("SELECT " + dialect.quote(name) + "(3)")) {
						assertTrue(rows.next());
						assertEquals(6, rows.getInt(1));
					}
					var before = dialect.readSchema(connection, "default");
					var nativeFunction = before.getFunctions().get(name);
					assertNotNull(nativeFunction);
					assertFalse(nativeFunction.getDefinition().isEmpty());
					nativeFunction.setDefinition((String) null).setStatement("x * 2");
					nativeFunction.getArguments().add(new com.sqlapp.data.schemas.NamedArgument("x"));
					var after = before.clone();
					after.getFunctions().get(name).setStatement("x * 3");
					var operations = registry.createSql(before.diff(after, new DefaultSchemaEqualsHandler()));
					assertEquals(1, operations.size());
					statement.execute(operations.getFirst().getSqlText());
					try (var rows = statement.executeQuery("SELECT " + dialect.quote(name) + "(3)")) {
						assertTrue(rows.next());
						assertEquals(9, rows.getInt(1));
					}
					var current = after.getFunctions().get(name);
					var twoArguments = current.clone().setStatement("x - y");
					twoArguments.getArguments().add(new com.sqlapp.data.schemas.NamedArgument("y"));
					for (var operation : registry
							.createSql(current.diff(twoArguments, new DefaultSchemaEqualsHandler())))
						statement.execute(operation.getSqlText());
					try (var rows = statement.executeQuery("SELECT " + dialect.quote(name) + "(5, 2)")) {
						assertTrue(rows.next());
						assertEquals(3, rows.getInt(1));
					}
					var orderBefore = new com.sqlapp.data.schemas.Schema("default");
					orderBefore.setDialect(dialect);
					orderBefore.getFunctions().add(twoArguments.clone());
					var orderAfter = orderBefore.clone();
					var reversed = orderAfter.getFunctions().get(name);
					reversed.getArguments().clear();
					reversed.getArguments().add(new com.sqlapp.data.schemas.NamedArgument("y"));
					reversed.getArguments().add(new com.sqlapp.data.schemas.NamedArgument("x"));
					var reordered = registry.createSql(orderBefore.diff(orderAfter, new DefaultSchemaEqualsHandler()));
					assertEquals(1, reordered.size());
					statement.execute(reordered.getFirst().getSqlText());
					try (var rows = statement.executeQuery("SELECT " + dialect.quote(name) + "(5, 2)")) {
						assertTrue(rows.next());
						assertEquals(-3, rows.getInt(1));
					}
					var constant = reversed.clone().setStatement("42");
					constant.getArguments().clear();
					for (var operation : registry.createSql(reversed.diff(constant, new DefaultSchemaEqualsHandler())))
						statement.execute(operation.getSqlText());
					try (var rows = statement.executeQuery("SELECT " + dialect.quote(name) + "()")) {
						assertTrue(rows.next());
						assertEquals(42, rows.getInt(1));
					}
					assertFalse(dialect.readSchema(connection, "default").getFunctions().get(name).getDefinition()
							.isEmpty());
				} finally {
					statement.execute("DROP FUNCTION IF EXISTS " + dialect.quote(name));
				}
			}
		});
	}

	private interface DatabaseTest {
		void run(Connection connection, ClickHouse dialect, String database) throws Exception;
	}

	private Properties testProperties() {
		Properties credentials = new Properties();
		credentials.setProperty("user", "default");
		credentials.setProperty("password", "");
		// Test-only per-query opt-ins for the 24.8 experimental-type fixtures.
		credentials.setProperty("clickhouse_setting_allow_experimental_variant_type", "1");
		credentials.setProperty("clickhouse_setting_allow_experimental_dynamic_type", "1");
		return credentials;
	}

	private void withDatabase(DatabaseTest test) throws Exception {
		Properties credentials = testProperties();
		String database = "sqlapp_test_" + UUID.randomUUID().toString().replace("-", "");
		try (Connection connection = DriverManager.getConnection(sourceUrl(), credentials);
				var statement = connection.createStatement()) {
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
