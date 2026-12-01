/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

/**
 * Destructive operations are confined to a newly created, UUID-named schema.
 */
class DatabricksIntegrationTest {
	@Test
	void recreatesInformationalUniqueWithNullableColumns() throws Exception {
		withSchema((c, d, s) -> {
			assertTrue(d.supportsUniqueConstraints());
			Table table = new Table("unique_target");
			s.getTables().add(table);
			table.getColumns().add(new Column("a").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
			table.getColumns().add(new Column("b").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
			table.getConstraints().addUniqueConstraint("target_uq", table.getColumns()).setEnforced(false);
			String name = d.getObjectFullName(s.getCatalogName(), s.getName(), table.getName());
			try (var st = c.createStatement()) {
				for (var op : d.createSqlFactoryRegistry().createSql(table, SqlType.CREATE))
					st.execute(op.getSqlText());
				// Informational uniqueness must neither imply NOT NULL nor reject duplicates.
				st.execute("INSERT INTO " + name + " VALUES (1,2),(1,2),(NULL,NULL),(NULL,NULL)");
				var reader = d.getCatalogReader().getSchemaReader();
				reader.setCatalogName(s.getCatalogName());
				reader.setSchemaName(s.getName());
				Schema restored = SchemaUtils
						.readXml(new java.io.StringReader(reader.getAllFull(c).getFirst().asXml()));
				var restoredTable = restored.getTables().get(table.getName());
				var unique = (UniqueConstraint) restoredTable.getConstraints().get("target_uq");
				assertNotNull(unique);
				assertFalse(unique.isPrimaryKey());
				assertEquals(Boolean.FALSE, unique.getEnforced());
				assertEquals(2, unique.getColumns().size());
				assertFalse(restoredTable.getColumns().get("a").isNotNull());
				// Force canonical-model generation rather than replaying SHOW CREATE TABLE.
				restoredTable.setDefinition((String) null);
				st.execute("DROP TABLE " + name);
				for (var op : restored.getDialect().createSqlFactoryRegistry().createSql(restoredTable, SqlType.CREATE))
					st.execute(op.getSqlText());
				st.execute("INSERT INTO " + name + " VALUES (NULL,NULL),(NULL,NULL)");
				try (var rs = st.executeQuery("SELECT count(*) FROM " + name)) {
					assertTrue(rs.next());
					assertEquals(2, rs.getInt(1));
				}
			}
		});
	}

	@Test
	void recreatesSchemaAndPreservesMetadata() throws Exception {
		withSchema((c, d, s) -> {
			try (var st = c.createStatement()) {
				String q = d.getObjectFullName(s.getCatalogName(), s.getName());
				st.execute("CREATE TABLE " + q
						+ ".parent (id BIGINT NOT NULL, CONSTRAINT parent_pk PRIMARY KEY(id) NOT ENFORCED) USING DELTA");
				st.execute("CREATE TABLE " + q
						+ ".child (id BIGINT NOT NULL, parent_id BIGINT, text STRING COMMENT 'text', at TIMESTAMP_NTZ, amount DECIMAL(38,12), payload STRUCT<MiXeD:ARRAY<INT>>, CONSTRAINT child_pk PRIMARY KEY(id) NOT ENFORCED, CONSTRAINT child_fk FOREIGN KEY(parent_id) REFERENCES "
						+ q + ".parent(id) NOT ENFORCED) USING DELTA");
				st.execute("CREATE VIEW " + q + ".v (other_id COMMENT 'alias') AS SELECT id FROM " + q + ".child");
				var sr = d.getCatalogReader().getSchemaReader();
				sr.setCatalogName(s.getCatalogName());
				sr.setSchemaName(s.getName());
				var model = sr.getAllFull(c).getFirst();
				assertEquals(2, model.getTables().size());
				assertEquals(1, model.getViews().size());
				assertEquals(1, model.getTables().get("child").getConstraints().getForeignKeyConstraints().size());
				assertNotNull(model.getTables().get("child").getPrimaryKeyConstraint());
				Schema restored = SchemaUtils.readXml(new java.io.StringReader(model.asXml()));
				assertInstanceOf(Databricks14_1.class, restored.getDialect());
				var operations = restored.getDialect().createSqlFactoryRegistry().createSql(restored, SqlType.CREATE);
				st.execute("DROP VIEW " + q + ".v");
				st.execute("DROP TABLE " + q + ".child");
				st.execute("DROP TABLE " + q + ".parent");
				for (var op : operations)
					st.execute(op.getSqlText());
				try (var rs = st.executeQuery("SELECT count(*) FROM " + q + ".v")) {
					assertTrue(rs.next());
					assertEquals(0, rs.getLong(1));
				}
				assertEquals("TIMESTAMP_NTZ", model.getTables().get("child").getColumns().get("at").getDataTypeName());
				System.out.println("LIVE_SCHEMA_ROUND_TRIP=PASS");
			}
		});
	}

	@Test
	void probesServerFeaturesAndNativeJdbcTypes() throws Exception {
		withSchema((c, d, s) -> {
			try (var st = c.createStatement()) {
				try (var rs = st.executeQuery("SELECT current_version().dbr_version,current_version().dbsql_version")) {
					assertTrue(rs.next());
					System.out.println("DBR_VERSION=" + rs.getString(1));
					System.out.println("DBSQL_VERSION=" + rs.getString(2));
				}
				try (var rs = st.executeQuery(
						"SELECT array(1,2), map('a',1), named_struct('x',1), timestamp_ntz'2024-01-02 03:04:05.123456', timestamp'2024-01-02 03:04:05.123456'")) {
					assertTrue(rs.next());
					for (int i = 1; i <= 5; i++)
						System.out.println("JDBC_TYPE_" + i + "=" + rs.getObject(i).getClass().getName() + " text="
								+ rs.getString(i));
				}
				String q = d.getObjectFullName(s.getCatalogName(), s.getName());
				st.execute("CREATE FUNCTION " + q
						+ ".plus_one(x INT DEFAULT 1 COMMENT 'argument') RETURNS INT LANGUAGE SQL DETERMINISTIC RETURN x+1");
				try (var rs = st.executeQuery(
						"SELECT routine_definition FROM system.information_schema.routines WHERE routine_catalog="
								+ d.toStringLiteral(s.getCatalogName()) + " AND routine_schema="
								+ d.toStringLiteral(s.getName()))) {
					assertTrue(rs.next());
					System.out.println("FUNCTION_DEFINITION=" + rs.getString(1));
				}
				try (var rs = st.executeQuery("DESCRIBE FUNCTION EXTENDED " + q + ".plus_one")) {
					while (rs.next()) {
						String line = rs.getString(1);
						if (line.startsWith("Input:") || line.startsWith("Returns:"))
							System.out.println("FUNCTION_DESCRIBE=" + line);
					}
				}
				var fr = d.getCatalogReader().getSchemaReader().getFunctionReader();
				fr.setCatalogName(s.getCatalogName());
				fr.setSchemaName(s.getName());
				var f = fr.getAllFull(c).getFirst();
				var registry = d.createSqlFactoryRegistry();
				for (var op : registry.createSql(f, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(f, SqlType.CREATE))
					st.execute(op.getSqlText());
				try (var rs = st.executeQuery("SELECT " + q + ".plus_one()")) {
					assertTrue(rs.next());
					assertEquals(2, rs.getInt(1));
				}
				System.out.println("LIVE_FEATURE_PROBE=PASS");
			}
		});
	}

	@Test
	void transfersScalarAndNestedValuesAndExecutesMutations() throws Exception {
		withSchema((c, d, s) -> {
			Table t = new Table("values_test").setCatalogName(s.getCatalogName()).setSchemaName(s.getName());
			t.setDialect(d);
			t.getColumns()
					.add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.BIGINT).setNullable(false));
			t.getColumns().add(new Column("text").setDataType(com.sqlapp.data.db.datatype.DataType.VARCHAR));
			t.getColumns().add(new Column("bytes").setDataType(com.sqlapp.data.db.datatype.DataType.VARBINARY));
			t.getColumns().add(new Column("amount").setDataType(com.sqlapp.data.db.datatype.DataType.DECIMAL)
					.setLength(38).setScale(12));
			Column at = new Column("at");
			d.setDbType("TIMESTAMP_NTZ", null, null, at);
			t.getColumns().add(at);
			Column nested = new Column("nested");
			d.setDbType("STRUCT<Mixed:ARRAY<DECIMAL(38,12)>,stamp:TIMESTAMP_NTZ,missing:STRING>", null, null, nested);
			t.getColumns().add(nested);
			t.setPrimaryKey(t.getColumns().getFirst());
			var registry = d.createSqlFactoryRegistry();
			try (var st = c.createStatement()) {
				for (var op : registry.createSql(t, SqlType.CREATE))
					st.execute(op.getSqlText());
				Row r = t.newRow();
				r.put("id", 1L);
				r.put("text", "O'Brien\\path\n東京\0");
				r.put("bytes", new byte[] { 0, (byte) 255, (byte) 128, 39, 92 });
				r.put("amount", new java.math.BigDecimal("12345678901234567890123456.123456789012"));
				r.put("at", java.sql.Timestamp.valueOf("2024-01-02 03:04:05.123456"));
				r.put("nested",
						"{\"Mixed\":[12345678901234567890123456.123456789012,null],\"stamp\":\"2024-01-02T03:04:05.123456\",\"missing\":null}"
								.replace("\\\"", "\""));
				t.getRows().add(r);
				assertEquals(1, com.sqlapp.jdbc.bulk.BulkInsertResolver.execute(c, t,
						com.sqlapp.jdbc.bulk.BulkOption.defaults()));
				var read = readTable(c, d, s, "values_test");
				read.setRowIteratorHandler(new com.sqlapp.data.schemas.rowiterator.JdbcDynamicRowIteratorHandler(c));
				var readIterator = read.getRows().iterator();
				Row actual = readIterator.next();
				assertEquals((Object) r.get("text"), (Object) actual.get("text"));
				assertArrayEquals((byte[]) r.get("bytes"), (byte[]) actual.get("bytes"));
				assertEquals((Object) r.get("amount"), (Object) actual.get("amount"));
				assertEquals(((Timestamp) r.get("at")).toLocalDateTime(), (Object) actual.get("at"));
				assertTrue(actual.get("nested").toString().contains("12345678901234567890123456.123456789012"));
				assertTrue(actual.get("nested").toString().contains(".123456"));
				assertTrue(actual.get("nested").toString().contains("\"missing\":null"));
				assertFalse(readIterator.hasNext());
				r.put("text", "merged");
				for (var node : registry.createSqlNodes(t, SqlType.MERGE))
					d.createJdbcHandler(node).execute(c, r);
				try (var rs = st.executeQuery("SELECT text FROM "
						+ d.getObjectFullName(t.getCatalogName(), t.getSchemaName(), t.getName()))) {
					assertTrue(rs.next());
					assertEquals("merged", rs.getString(1));
				}
				r.put("id", 2L);
				r.put("text", "merge insert");
				for (var node : registry.createSqlNodes(t, SqlType.MERGE))
					d.createJdbcHandler(node).execute(c, r);
				for (var node : registry.createSqlNodes(t, SqlType.DELETE))
					d.createJdbcHandler(node).execute(c, r);
				r.put("id", 1L);
				r.put("text", "updated");
				for (var node : registry.createSqlNodes(t, SqlType.UPDATE))
					d.createJdbcHandler(node).execute(c, r);
				try (var rs = st.executeQuery("SELECT text FROM "
						+ d.getObjectFullName(t.getCatalogName(), t.getSchemaName(), t.getName()))) {
					assertTrue(rs.next());
					assertEquals("updated", rs.getString(1));
				}
				for (var node : registry.createSqlNodes(t, SqlType.DELETE))
					d.createJdbcHandler(node).execute(c, r);
				try (var rs = st.executeQuery("SELECT count(*) FROM "
						+ d.getObjectFullName(t.getCatalogName(), t.getSchemaName(), t.getName()))) {
					assertTrue(rs.next());
					assertEquals(0, rs.getLong(1));
				}
				System.out.println("LIVE_VALUES_AND_MUTATIONS=PASS");
			}
		});
	}

	@Test
	void generatesAndReadsIdentityAndGeneratedColumns() throws Exception {
		withSchema((c, d, s) -> {
			Table t = new Table("identity_test").setCatalogName(s.getCatalogName()).setSchemaName(s.getName());
			t.setDialect(d);
			t.getColumns().add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.BIGINT)
					.setIdentity(true).setIdentityStartValue(10).setIdentityStep(2));
			t.getColumns().add(new Column("base").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
			t.getColumns().add(
					new Column("derived").setDataType(com.sqlapp.data.db.datatype.DataType.INT).setFormula("base + 1"));
			try (var st = c.createStatement()) {
				var registry = d.createSqlFactoryRegistry();
				for (var op : registry.createSql(t, SqlType.CREATE))
					st.execute(op.getSqlText());
				Row row = t.newRow();
				row.put("base", 7);
				t.getRows().add(row);
				for (var node : registry.createSqlNodes(t, SqlType.INSERT))
					d.createJdbcHandler(node).execute(c, row);
				var model = readTable(c, d, s, "identity_test");
				assertTrue(model.getColumns().get("id").isIdentity());
				assertEquals(10L, model.getColumns().get("id").getIdentityStartValue());
				assertEquals(2L, model.getColumns().get("id").getIdentityStep());
				assertNotNull(model.getColumns().get("derived").getFormula());
				try (var rs = st.executeQuery("SELECT id,derived FROM "
						+ d.getObjectFullName(t.getCatalogName(), t.getSchemaName(), t.getName()))) {
					assertTrue(rs.next());
					assertEquals(10, rs.getLong(1));
					assertEquals(8, rs.getInt(2));
				}
				System.out.println("LIVE_IDENTITY_AND_GENERATION=PASS");
			}
		});
	}

	@Test
	void addsAndAltersColumnsThroughSchemaDifferences() throws Exception {
		withSchema((c, d, s) -> {
			Table before = new Table("alter_test").setCatalogName(s.getCatalogName()).setSchemaName(s.getName());
			before.getColumns().add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
			var registry = d.createSqlFactoryRegistry();
			try (var st = c.createStatement()) {
				for (var op : registry.createSql(before, SqlType.CREATE))
					st.execute(op.getSqlText());
				Table after = before.clone();
				after.getColumns().add(new Column("extra").setDataType(com.sqlapp.data.db.datatype.DataType.VARCHAR)
						.setRemarks("comment"));
				for (var op : registry.createSql(before.diff(after), SqlType.ALTER))
					st.execute(op.getSqlText());
				Table changed = after.clone();
				changed.getColumns().get("extra").setRemarks("changed");
				changed.setRemarks("table comment");
				for (var op : registry.createSql(after.diff(changed), SqlType.ALTER))
					st.execute(op.getSqlText());
				var read = readTable(c, d, s, "alter_test");
				assertEquals("changed", read.getColumns().get("extra").getRemarks());
				assertEquals("table comment", read.getRemarks());
				System.out.println("LIVE_ALTER=PASS");
			}
		});
	}

	@Test
	void preservesTemporalValuesAcrossSessionTimeZones() throws Exception {
		withSchema((c, d, s) -> {
			Table t = new Table("temporal_test").setCatalogName(s.getCatalogName()).setSchemaName(s.getName());
			t.setDialect(d);
			for (String[] spec : new String[][] { { "stamp", "TIMESTAMP" }, { "local", "TIMESTAMP_NTZ" },
					{ "day", "DATE" } }) {
				Column col = new Column(spec[0]);
				d.setDbType(spec[1], null, null, col);
				t.getColumns().add(col);
			}
			Row row = t.newRow();
			row.put("stamp", java.time.Instant.parse("1969-12-31T23:59:59.999999Z"));
			row.put("local", java.time.LocalDateTime.parse("2024-01-02T03:04:05.123456"));
			row.put("day", java.time.LocalDate.of(1500, 1, 2));
			t.getRows().add(row);
			try (var st = c.createStatement()) {
				var reg = d.createSqlFactoryRegistry();
				for (var op : reg.createSql(t, SqlType.CREATE))
					st.execute(op.getSqlText());
				com.sqlapp.jdbc.bulk.BulkInsertResolver.execute(c, t, com.sqlapp.jdbc.bulk.BulkOption.defaults());
				for (String zone : List.of("UTC", "America/Los_Angeles", "Asia/Tokyo")) {
					st.execute("SET TIME ZONE " + d.toStringLiteral(zone));
					var read = readTable(c, d, s, "temporal_test");
					read.setRowIteratorHandler(
							new com.sqlapp.data.schemas.rowiterator.JdbcDynamicRowIteratorHandler(c));
					var iterator = read.getRows().iterator();
					Row got = iterator.next();
					for (String name : List.of("stamp", "local", "day"))
						assertEquals((Object) row.get(name), (Object) got.get(name), name + " " + zone);
					assertFalse(iterator.hasNext());
				}
				System.out.println("LIVE_TEMPORAL_TIMEZONES=PASS");
			}
		});
	}

	@Test
	void createsDefaultsAndMaterializedViewDefinitions() throws Exception {
		withSchema((c, d, s) -> {
			String q = d.getObjectFullName(s.getCatalogName(), s.getName());
			Table t = new Table("defaults_test").setCatalogName(s.getCatalogName()).setSchemaName(s.getName());
			t.getColumns().add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
			t.getColumns().add(
					new Column("value").setDataType(com.sqlapp.data.db.datatype.DataType.INT).setDefaultValue("42"));
			try (var st = c.createStatement()) {
				var reg = d.createSqlFactoryRegistry();
				for (var op : reg.createSql(t, SqlType.CREATE))
					st.execute(op.getSqlText());
				st.execute("INSERT INTO " + q + ".defaults_test(id) VALUES (1)");
				try (var rs = st.executeQuery("SELECT value FROM " + q + ".defaults_test")) {
					assertTrue(rs.next());
					assertEquals(42, rs.getInt(1));
				}
				var read = readTable(c, d, s, "defaults_test");
				assertEquals("42", read.getColumns().get("value").getDefaultValue());
				try {
					st.execute("CREATE MATERIALIZED VIEW " + q + ".mv AS SELECT id FROM " + q + ".defaults_test");
				} catch (SQLException ex) {
					if ("0A000".equals(ex.getSQLState())) {
						System.out.println("LIVE_MVIEW=UNAVAILABLE_ON_TARGET");
						return;
					}
					throw ex;
				}
				var mr = d.getCatalogReader().getSchemaReader().getMviewReader();
				mr.setCatalogName(s.getCatalogName());
				mr.setSchemaName(s.getName());
				mr.setObjectName("mv");
				var mv = mr.getAllFull(c).getFirst();
				assertFalse(mv.getDefinition().isEmpty());
				assertEquals(1, mv.getColumns().size());
				var ddl = reg.createSql(mv, SqlType.CREATE);
				for (var op : reg.createSql(mv, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : ddl)
					st.execute(op.getSqlText());
				System.out.println("LIVE_DEFAULTS_AND_MVIEW=PASS");
			}
		});
	}

	@Test
	void supportsCommonPagingCommentsConstraintsAndStatistics() throws Exception {
		withSchema((c, d, s) -> {
			Table t = new Table("common_api").setCatalogName(s.getCatalogName()).setSchemaName(s.getName());
			t.getColumns().add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT).setNotNull(true));
			var reg = d.createSqlFactoryRegistry();
			String name = d.getObjectFullName(t.getCatalogName(), t.getSchemaName(), t.getName());
			try (var st = c.createStatement()) {
				for (var op : reg.createSql(t, SqlType.CREATE))
					st.execute(op.getSqlText());
				st.execute("INSERT INTO " + name + " VALUES (1),(2),(3)");
				t.setRemarks("O'Brien\\path");
				for (var op : reg.createSql(t, SqlType.SET_COMMENT))
					st.execute(op.getSqlText());
				t.getColumns().getFirst().setRemarks("identifier");
				for (var op : reg.createSql(t.getColumns().getFirst(), SqlType.SET_COMMENT))
					st.execute(op.getSqlText());
				var read = readTable(c, d, s, t.getName());
				assertEquals(t.getRemarks(), read.getRemarks());
				assertEquals("identifier", read.getColumns().getFirst().getRemarks());
				t.setPrimaryKey("common_pk", t.getColumns().getFirst());
				for (var op : reg.createSql(t.getPrimaryKeyConstraint(), SqlType.CREATE))
					st.execute(op.getSqlText());
				assertNotNull(readTable(c, d, s, t.getName()).getPrimaryKeyConstraint());
				for (var op : reg.createSql(t.getPrimaryKeyConstraint(), SqlType.DROP))
					st.execute(op.getSqlText());
				// State-based literal migration uses the same table/column model as normal
				// CRUD.
				Row added = t.newRow();
				added.put("id", 4);
				t.getRows().add(added);
				for (var op : reg.createSql(added, State.Added))
					st.execute(op.getSqlText());
				for (var op : reg.createSql(added, State.Deleted))
					st.execute(op.getSqlText());
				Table checked = new Table("checked").setCatalogName(s.getCatalogName()).setSchemaName(s.getName());
				checked.getColumns().add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
				checked.getConstraints().addCheckConstraint("positive", "id > 0");
				for (var op : reg.createSql(checked, SqlType.CREATE))
					st.execute(op.getSqlText());
				assertThrows(SQLException.class, () -> st.execute("INSERT INTO "
						+ d.getObjectFullName(checked.getCatalogName(), checked.getSchemaName(), checked.getName())
						+ " VALUES (-1)"));
				for (var op : reg.createSql(t, SqlType.ANALYZE))
					st.execute(op.getSqlText());
				Map<String, Object> p = new HashMap<>();
				p.put("id", null);
				for (String suffix : List.of("_neq", "_gt", "_lt", "_gte", "_lte"))
					p.put("id" + suffix, null);
				p.put("_countSql", false);
				p.put("_row", 1);
				p.put("_offset", 1);
				p.put("_orderBy", "id");
				// Execute through the typed high-level handler so parameter markers remain
				// bound.
				List<Integer> ids = new ArrayList<>();
				var handler = d.createJdbcHandler(reg.createSqlNodes(t, SqlType.SELECT_FOR_APP).getFirst(),
						rs -> ids.add(rs.getInt("id")));
				handler.execute(c, p);
				assertEquals(List.of(2), ids);
				System.out.println("LIVE_COMMON_API=PASS");
			}
		});
	}

	@Test
	void bulkUpsertStagesValidatesMergesAndCleansUp() throws Exception {
		withSchema((c, d, s) -> {
			Table t = new Table("bulk_target").setCatalogName(s.getCatalogName()).setSchemaName(s.getName());
			t.getColumns().add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
			t.getColumns().add(new Column("value").setDataType(com.sqlapp.data.db.datatype.DataType.VARCHAR));
			t.getColumns().add(new Column("bytes").setDataType(com.sqlapp.data.db.datatype.DataType.VARBINARY));
			String q = d.getObjectFullName(s.getCatalogName(), s.getName());
			var option = com.sqlapp.jdbc.bulk.BulkUpsertOption.builder().useTransaction(false).keyColumn("id")
					.stagingTableName("owned_stage").build();
			var executor = com.sqlapp.jdbc.bulk.BulkUpsertResolver.resolve(d);
			try (var st = c.createStatement()) {
				for (var op : d.createSqlFactoryRegistry().createSql(t, SqlType.CREATE))
					st.execute(op.getSqlText());
				st.execute("INSERT INTO " + q + ".bulk_target VALUES (1,'old',X'00')");
				for (int id : List.of(1, 2)) {
					Row row = t.newRow();
					row.put("id", id);
					row.put("value", "O'Brien");
					row.put("bytes", new byte[] { 0, (byte) 255 });
					t.getRows().add(row);
				}
				long affected = executor.execute(c, t, option);
				assertEquals(2, affected);
				st.execute("CREATE TABLE " + q + ".owned_stage (sentinel INT) USING DELTA");
				assertThrows(SQLException.class, () -> executor.execute(c, t, option));
				try (var rs = st.executeQuery("SELECT count(*) FROM " + q + ".owned_stage")) {
					assertTrue(rs.next());
					assertEquals(0, rs.getInt(1));
				}
				st.execute("DROP TABLE " + q + ".owned_stage");
				try (var rs = st.executeQuery(
						"SELECT count(*) FROM " + q + ".bulk_target WHERE value='O\\'Brien' AND hex(bytes)='00FF'")) {
					assertTrue(rs.next());
					assertEquals(2, rs.getInt(1));
				}
				// A duplicate source must fail during staging, before changing target values.
				Row duplicate = t.newRow();
				duplicate.put("id", 1);
				duplicate.put("value", "bad");
				t.getRows().add(duplicate);
				assertThrows(IllegalArgumentException.class, () -> executor.execute(c, t, option));
				try (var rs = st.executeQuery("SHOW TABLES IN " + q + " LIKE 'owned_stage'")) {
					assertFalse(rs.next());
				}
				t.getRows().clear();
				Row only = t.newRow();
				only.put("id", 1);
				only.put("value", "updated");
				t.getRows().add(only);
				executor.execute(c, t, com.sqlapp.jdbc.bulk.BulkUpsertOption.builder().useTransaction(false)
						.keyColumn("id").insertWhenNotMatched(false).updateColumn("value").build());
				try (var rs = st.executeQuery("SELECT value,hex(bytes) FROM " + q + ".bulk_target WHERE id=1")) {
					assertTrue(rs.next());
					assertEquals("updated", rs.getString(1));
					assertEquals("00FF", rs.getString(2));
				}
				only.put("id", 3);
				only.put("value", "inserted");
				executor.execute(c, t, com.sqlapp.jdbc.bulk.BulkUpsertOption.builder().useTransaction(false)
						.keyColumn("id").updateWhenMatched(false).build());
				try (var rs = st.executeQuery("SELECT count(*) FROM " + q + ".bulk_target")) {
					assertTrue(rs.next());
					assertEquals(3, rs.getInt(1));
				}
				t.setPrimaryKey("model_key", t.getColumns().get("id"));
				only.put("value", "row updated");
				for (var op : d.createSqlFactoryRegistry().createSql(only, State.Modified))
					st.execute(op.getSqlText());
				try (var rs = st.executeQuery("SELECT value FROM " + q + ".bulk_target WHERE id=3")) {
					assertTrue(rs.next());
					assertEquals("row updated", rs.getString(1));
				}
				System.out.println("LIVE_BULK_UPSERT=PASS");
			}
		});
	}

	@Test
	void recreatesSqlTableFunctionsWithDefaultsAndResultComments() throws Exception {
		withSchema((c, d, s) -> {
			String q = d.getObjectFullName(s.getCatalogName(), s.getName());
			try (var st = c.createStatement()) {
				st.execute("CREATE FUNCTION " + q
						+ ".table_function(x INT DEFAULT 3 COMMENT 'input') RETURNS TABLE (`MiXeD` INT COMMENT 'result', txt STRING) LANGUAGE SQL RETURN SELECT x, 'text'");
				st.execute("CREATE FUNCTION " + q
						+ ".quoted_function(`a b` STRING DEFAULT 'O\\'Brien' COMMENT 'parameter') RETURNS STRING LANGUAGE SQL RETURN `a b`");
				st.execute("CREATE FUNCTION " + q
						+ ".nested_function(x STRUCT<InputField:INT>) RETURNS STRUCT<OutputField:INT> LANGUAGE SQL RETURN named_struct('OutputField', x.InputField)");
				var reader = d.getCatalogReader().getSchemaReader();
				reader.setCatalogName(s.getCatalogName());
				reader.setSchemaName(s.getName());
				Schema model = reader.getAllFull(c).getFirst();
				Function function = model.getFunctions().get("table_function");
				assertEquals(FunctionType.Table, function.getFunctionType());
				assertEquals("3", function.getArguments().getFirst().getDefaultValue());
				assertEquals("input", function.getArguments().getFirst().getRemarks());
				assertEquals("result", function.getReturning().getTable().getColumns().get("MiXeD").getRemarks());
				Schema restored = SchemaUtils.readXml(new java.io.StringReader(model.asXml()));
				Function copy = restored.getFunctions().get("table_function");
				assertTrue(copy.getDefinition() == null || copy.getDefinition().isEmpty());
				Function quoted = restored.getFunctions().get("quoted_function");
				Function nested = restored.getFunctions().get("nested_function");
				assertEquals(model.getFunctions().get("nested_function").getReturning().getDataTypeName(),
						nested.getReturning().getDataTypeName());
				for (var op : d.createSqlFactoryRegistry().createSql(nested, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : d.createSqlFactoryRegistry().createSql(nested, SqlType.CREATE))
					st.execute(op.getSqlText());
				try (var rs = st
						.executeQuery("SELECT to_json(" + q + ".nested_function(named_struct('InputField',7)))")) {
					assertTrue(rs.next());
					assertEquals("{\"OutputField\":7}", rs.getString(1));
				}
				for (var op : d.createSqlFactoryRegistry().createSql(quoted, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : d.createSqlFactoryRegistry().createSql(quoted, SqlType.CREATE))
					st.execute(op.getSqlText());
				try (var rs = st.executeQuery("SELECT " + q + ".quoted_function()")) {
					assertTrue(rs.next());
					assertEquals("O'Brien", rs.getString(1));
				}
				var registry = d.createSqlFactoryRegistry();
				for (var op : registry.createSql(copy, SqlType.DROP))
					st.execute(op.getSqlText());
				for (var op : registry.createSql(copy, SqlType.CREATE))
					st.execute(op.getSqlText());
				try (var rs = st.executeQuery("SELECT * FROM " + q + ".table_function()")) {
					assertTrue(rs.next());
					assertEquals(3, rs.getInt("MiXeD"));
					assertEquals("text", rs.getString("txt"));
					assertFalse(rs.next());
				}
				copy.setStatement("SELECT x + 1, 'replaced'");
				for (var op : registry.createSql(copy, State.Modified))
					st.execute(op.getSqlText());
				try (var rs = st.executeQuery("SELECT * FROM " + q + ".table_function()")) {
					assertTrue(rs.next());
					assertEquals(4, rs.getInt("MiXeD"));
					assertEquals("replaced", rs.getString("txt"));
				}
				System.out.println("LIVE_SQL_TABLE_FUNCTION=PASS");
			}
		});
	}

	@Test
	void altersViewsAndMergesTablesThroughCommonFactories() throws Exception {
		withSchema((c, d, s) -> {
			String q = d.getObjectFullName(s.getCatalogName(), s.getName());
			var registry = d.createSqlFactoryRegistry();
			try (var st = c.createStatement()) {
				View before = new View("alter_view");
				before.setCatalogName(s.getCatalogName()).setSchemaName(s.getName()).setStatement("SELECT 1 AS id");
				for (var op : registry.createSql(before, SqlType.CREATE))
					st.execute(op.getSqlText());
				View after = (View) before.clone();
				after.setName("renamed_view").setStatement("SELECT 2 AS id").setRemarks("changed");
				for (var op : registry.createSql(before.diff(after), SqlType.ALTER))
					st.execute(op.getSqlText());
				try (var rs = st.executeQuery("SELECT id FROM " + q + ".renamed_view")) {
					assertTrue(rs.next());
					assertEquals(2, rs.getInt(1));
				}
				Table target = new Table("merge_target").setCatalogName(s.getCatalogName()).setSchemaName(s.getName());
				target.getColumns().add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
				target.getColumns().add(new Column("value").setDataType(com.sqlapp.data.db.datatype.DataType.VARCHAR));
				for (var op : registry.createSql(target, SqlType.CREATE))
					st.execute(op.getSqlText());
				Table source = target.clone().setName("merge_source");
				for (var op : registry.createSql(source, SqlType.CREATE))
					st.execute(op.getSqlText());
				target.setPrimaryKey("matching_key", target.getColumns().getFirst());
				st.execute("INSERT INTO " + q + ".merge_target VALUES (1,'old')");
				st.execute("INSERT INTO " + q + ".merge_source VALUES (1,'new'),(2,'inserted')");
				registry.getTableOptions().setTempTableName(t -> "merge_source");
				for (var op : registry.createSql(target, SqlType.MERGE_TABLE))
					st.execute(op.getSqlText());
				try (var rs = st.executeQuery("SELECT value FROM " + q + ".merge_target ORDER BY id")) {
					assertTrue(rs.next());
					assertEquals("new", rs.getString(1));
					assertTrue(rs.next());
					assertEquals("inserted", rs.getString(1));
					assertFalse(rs.next());
				}
				System.out.println("LIVE_VIEW_ALTER_AND_MERGE_TABLE=PASS");
			}
		});
	}

	@Test
	void preservesAllIntervalQualifiersAcrossTypedBatchAndMerge() throws Exception {
		withSchema((c, d, s) -> {
			String[] qualifiers = { "YEAR", "MONTH", "YEAR TO MONTH", "DAY", "HOUR", "MINUTE", "SECOND", "DAY TO HOUR",
					"DAY TO MINUTE", "DAY TO SECOND", "HOUR TO MINUTE", "HOUR TO SECOND", "MINUTE TO SECOND" };
			Object[] values = { java.time.Period.ofYears(-2), java.time.Period.ofMonths(-14),
					java.time.Period.ofMonths(-1), java.time.Duration.ofDays(-2), java.time.Duration.ofHours(25),
					java.time.Duration.ofMinutes(-61), java.time.Duration.ofNanos(-1000),
					java.time.Duration.ofHours(-26), java.time.Duration.ofMinutes(-1561),
					java.time.Duration.ofDays(-1).minusNanos(1000), java.time.Duration.ofMinutes(1561),
					java.time.Duration.ofHours(26).plusNanos(1000),
					java.time.Duration.ofMinutes(-61).minusNanos(1000) };
			Table table = new Table("interval_values").setCatalogName(s.getCatalogName()).setSchemaName(s.getName());
			table.getColumns().add(new Column("id").setDataType(com.sqlapp.data.db.datatype.DataType.INT));
			for (int i = 0; i < qualifiers.length; i++) {
				Column column = new Column("v" + i);
				assertTrue(d.setDbType("INTERVAL " + qualifiers[i], null, null, column));
				table.getColumns().add(column);
			}
			Row row = table.newRow();
			row.put("id", 1);
			for (int i = 0; i < values.length; i++)
				row.put("v" + i, values[i]);
			table.getRows().add(row);
			var registry = d.createSqlFactoryRegistry();
			try (var st = c.createStatement()) {
				for (var operation : registry.createSql(table, SqlType.CREATE))
					st.execute(operation.getSqlText());
				assertEquals(1, com.sqlapp.jdbc.bulk.BulkInsertResolver.resolve(d).execute(c, table,
						com.sqlapp.jdbc.bulk.BulkOption.defaults()));
				try (var rs = st.executeQuery("SELECT CAST(v6 AS STRING),extract(SECOND FROM v6) FROM "
						+ d.getObjectFullName(table.getCatalogName(), table.getSchemaName(), table.getName()))) {
					assertTrue(rs.next());
					assertEquals(new java.math.BigDecimal("-0.000001"), rs.getBigDecimal(2));
				}
				table.setPrimaryKey("matching_key", table.getColumns().get("id"));
				for (var node : registry.createSqlNodes(table, SqlType.MERGE))
					d.createJdbcHandler(node).execute(c, row);
				try (var rs = st.executeQuery("SELECT CAST(v6 AS STRING),extract(SECOND FROM v6) FROM "
						+ d.getObjectFullName(table.getCatalogName(), table.getSchemaName(), table.getName()))) {
					assertTrue(rs.next());
					assertEquals(new java.math.BigDecimal("-0.000001"), rs.getBigDecimal(2));
				}
				Row literal = table.newRow();
				literal.put("id", 2);
				for (int i = 0; i < values.length; i++)
					literal.put("v" + i, values[i]);
				table.getRows().add(literal);
				for (var operation : registry.createSql(literal, State.Added))
					st.execute(operation.getSqlText());
				Row nulls = table.newRow();
				nulls.put("id", 3);
				table.getRows().add(nulls);
				Object[] largest = values.clone();
				largest[2] = new com.sqlapp.data.interval.IntervalValue(Integer.MAX_VALUE, 0, java.time.Duration.ZERO);
				largest[9] = java.time.Duration.ofSeconds(Long.MAX_VALUE / 1_000_000,
						Long.MAX_VALUE % 1_000_000 * 1000);
				Row edge = table.newRow();
				edge.put("id", 4);
				for (int i = 0; i < largest.length; i++)
					edge.put("v" + i, largest[i]);
				table.getRows().add(edge);
				var option = com.sqlapp.jdbc.bulk.BulkUpsertOption.builder().useTransaction(false).keyColumn("id")
						.build();
				assertEquals(4, com.sqlapp.jdbc.bulk.BulkUpsertResolver.resolve(d).execute(c, table, option));
				Table read = readTable(c, d, s, table.getName());
				read.setRowIteratorHandler(new com.sqlapp.data.schemas.rowiterator.JdbcDynamicRowIteratorHandler(c));
				int count = 0;
				for (Row actual : read.getRows()) {
					for (int i = 0; i < qualifiers.length; i++) {
						Column column = table.getColumns().get("v" + i);
						var handler = (com.sqlapp.data.db.datatype.IntervalTypeHandler) d.getDbDataType(column)
								.getJdbcTypeHandler();
						if (((Number) actual.get("id")).intValue() == 3)
							assertNull(actual.get("v" + i));
						else
							assertEquals(handler.prepareInterval(
									((Number) actual.get("id")).intValue() == 4 ? largest[i] : values[i], column)
									.value(), (Object) actual.get("v" + i), qualifiers[i]);
					}
					count++;
				}
				assertEquals(4, count);
				System.out.println("LIVE_ALL_INTERVAL_QUALIFIERS=PASS");
			}
		});
	}

	private Table readTable(Connection c, Databricks d, Schema s, String name) {
		var reader = d.getCatalogReader().getSchemaReader().getTableReader();
		reader.setCatalogName(s.getCatalogName());
		reader.setSchemaName(s.getName());
		reader.setObjectName(name);
		return reader.getAllFull(c).getFirst();
	}

	private void withSchema(Scenario scenario) throws Exception {
		Properties p = new Properties();
		p.setProperty("httpPath", env("HTTP_PATH"));
		p.setProperty("AuthMech", "3");
		p.setProperty("UID", "token");
		p.setProperty("PWD", env("TOKEN"));
		p.setProperty("LogLevel", "0");
		try (Connection c = DriverManager.getConnection("jdbc:databricks://" + env("HOST") + ":443", p)) {
			var d = (Databricks) DialectResolver.getInstance().getDialect(c);
			Schema s = new Schema("sqlapp_verify_" + UUID.randomUUID().toString().replace("-", ""))
					.setCatalogName(env("CATALOG"));
			String q = d.getObjectFullName(s.getCatalogName(), s.getName());
			boolean created = false;
			try (var st = c.createStatement()) {
				st.setQueryTimeout(120);
				st.execute("CREATE SCHEMA " + q);
				created = true;
				try {
					scenario.run(c, d, s);
				} finally {
					if (created) {
						st.execute("DROP SCHEMA " + q + " CASCADE");
						System.out.println("LIVE_SCHEMA_CLEANUP=PASS");
					}
				}
			}
		}
	}

	private static String env(String key) {
		String v = System.getenv("SQLAPP_DATABRICKS_" + key);
		if (v == null || v.isBlank())
			throw new IllegalStateException("Missing environment variable " + key);
		return v;
	}

	@FunctionalInterface
	interface Scenario {
		void run(Connection c, Databricks d, Schema s) throws Exception;
	}
}
