package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.parameter.ParameterDefinition;
import com.sqlapp.data.schemas.*;
import com.sqlapp.jdbc.bulk.*;

class DatabricksParityTest {
	private final Databricks dialect = DialectHolder.databricks14_1;

	private Table table() {
		Table table = new Table("target").setCatalogName("catalog").setSchemaName("schema");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		table.getColumns().add(new Column("value").setDataType(DataType.VARCHAR));
		table.setPrimaryKey(table.getColumns().get("id"));
		return table;
	}

	@Test
	void pagingAndCountQueriesUseNativeLimitOffset() {
		var node = dialect.createSqlFactoryRegistry().createSqlNodes(table(), SqlType.SELECT_FOR_APP).getFirst();
		Map<String, Object> parameters = new HashMap<>();
		parameters.put("id", null);
		parameters.put("value", null);
		for (String name : List.of("id", "value"))
			for (String suffix : List.of("_neq", "_gt", "_lt", "_gte", "_lte", "_in", "_notIn", "_contains",
					"_startsWith", "_endsWith"))
				parameters.put(name + suffix, null);
		parameters.put(ParameterDefinition.ORDER_BY_KEY_PARANETER_NAME, null);
		parameters.put(ParameterDefinition.COUNTSQL_KEY_PARANETER_NAME, false);
		parameters.put(ParameterDefinition.ROW_KEY_PARANETER_NAME, 20);
		parameters.put(ParameterDefinition.OFFSET_KEY_PARANETER_NAME, 40);
		String sql = node.eval(parameters).getSql();
		assertTrue(sql.contains("LIMIT"), sql);
		assertTrue(sql.contains("OFFSET"), sql);
		assertFalse(sql.contains("FETCH"), sql);
		parameters.put(ParameterDefinition.COUNTSQL_KEY_PARANETER_NAME, true);
		sql = node.eval(parameters).getSql();
		assertTrue(sql.contains("count(*)"), sql);
		assertFalse(sql.contains("LIMIT"), sql);
		assertFalse(sql.contains("OFFSET"), sql);
	}

	@Test
	void commentsKeepIdentifiersAndEscapedTextAndCanBeRemoved() {
		Table table = table().setRemarks("O'Brien\\path");
		var registry = dialect.createSqlFactoryRegistry();
		String sql = registry.createSql(table, SqlType.SET_COMMENT).getFirst().getSqlText();
		assertEquals("COMMENT ON TABLE `catalog`.`schema`.`target` IS 'O\\'Brien\\\\path'", sql);
		table.setRemarks(null);
		assertTrue(registry.createSql(table, SqlType.SET_COMMENT).getFirst().getSqlText().endsWith("IS NULL"));
		Column column = table.getColumns().get("value").setRemarks("column");
		assertEquals("ALTER TABLE `catalog`.`schema`.`target` ALTER COLUMN `value` COMMENT 'column'",
				registry.createSql(column, SqlType.SET_COMMENT).getFirst().getSqlText());
		Schema schema = new Schema("s").setCatalogName("c").setRemarks("schema");
		assertEquals("COMMENT ON SCHEMA `c`.`s` IS 'schema'",
				registry.createSql(schema, SqlType.SET_COMMENT).getFirst().getSqlText());
		View view = new View("v");
		view.getColumns().add(new Column("c").setDataType(DataType.INT));
		assertThrows(UnsupportedOperationException.class,
				() -> registry.createSql(view.getColumns().getFirst(), SqlType.SET_COMMENT));
	}

	@Test
	void standaloneConstraintsShareCreateTableVersionValidation() {
		Table table = table();
		var registry = dialect.createSqlFactoryRegistry();
		var key = table.getPrimaryKeyConstraint();
		assertTrue(registry.createSql(key, SqlType.CREATE).getFirst().getSqlText()
				.startsWith("ALTER TABLE `catalog`.`schema`.`target` ADD CONSTRAINT"));
		assertTrue(registry.createSql(key, SqlType.DROP).getFirst().getSqlText().contains("DROP CONSTRAINT"));
		assertThrows(UnsupportedOperationException.class,
				() -> DialectHolder.databricks11_3.createSqlFactoryRegistry().createSql(key, SqlType.CREATE));
	}

	@Test
	void analyzeNeverWidensItsScope() {
		assertEquals("ANALYZE TABLE `catalog`.`schema`.`target` COMPUTE STATISTICS",
				dialect.createSqlFactoryRegistry().createSql(table(), SqlType.ANALYZE).getFirst().getSqlText());
	}

	@Test
	void rowStatesRenderLiteralSqlThroughSharedFactories() {
		Table table = table();
		Row row = table.newRow();
		row.put("id", 7);
		row.put("value", "O'Brien");
		table.getRows().add(row);
		var registry = dialect.createSqlFactoryRegistry();
		for (State state : List.of(State.Added, State.Modified, State.Deleted)) {
			String sql = registry.createSql(row, state).getFirst().getSqlText();
			assertFalse(sql.contains("/*id*/"), sql);
			if (state != State.Added) {
				assertTrue(sql.contains("WHERE"), sql);
				assertTrue(sql.contains("7"), sql);
			}
			if (state != State.Deleted)
				assertTrue(sql.contains("'O\\'Brien'"), sql);
		}
		assertEquals(1, registry.createSql(table.getRows(), SqlType.INSERT).size());
		assertEquals(1, registry.createSql(table.getRows(), State.Modified).size());
		row.put("id", null);
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(row, State.Deleted));
	}

	@Test
	void checkConstraintsAreSeparateAlterOperationsAndSchemaDropRestricts() {
		Table table = table();
		table.getConstraints().addCheckConstraint("positive", "id > 0");
		var registry = dialect.createSqlFactoryRegistry();
		var operations = registry.createSql(table, SqlType.CREATE);
		assertEquals(2, operations.size());
		assertFalse(operations.getFirst().getSqlText().contains("CHECK"));
		assertTrue(operations.getLast().getSqlText().contains("ADD CONSTRAINT `positive` CHECK (id > 0)"));
		assertEquals("DROP SCHEMA IF EXISTS `catalog`.`schema` RESTRICT", registry
				.createSql(new Schema("schema").setCatalogName("catalog"), SqlType.DROP).getFirst().getSqlText());
	}

	@Test
	void upsertIsDiscoveredAndRejectsTransactionPromisesBeforeDdl() {
		var executor = BulkUpsertResolver.resolve(dialect);
		assertFalse(executor.supportsCallerTransactionAtomicity());
		assertThrows(IllegalArgumentException.class, () -> executor.execute(connection(new ArrayList<>(), false, false),
				table(), BulkUpsertOption.defaults()));
	}

	@Test
	void upsertLoadsOnceMergesOnceAndDropsOwnedStaging() throws Exception {
		List<String> sql = new ArrayList<>();
		Table table = table();
		Row row = table.newRow();
		row.put("id", 1);
		row.put("value", "text");
		table.getRows().add(row);
		assertEquals(2, BulkUpsertResolver.resolve(dialect).execute(connection(sql, false, false), table, option()));
		assertEquals(3, sql.size());
		assertTrue(sql.get(0).startsWith("CREATE TABLE"));
		assertTrue(sql.get(1).contains("WHEN MATCHED THEN UPDATE SET t.`value` = s.`value`"), sql.toString());
		assertTrue(sql.get(1).contains("WHEN NOT MATCHED THEN INSERT (`id`, `value`)"));
		assertEquals("DROP TABLE `catalog`.`schema`.`stage`", sql.get(2));
	}

	@Test
	void failedCreateNeverDropsAnExistingStagingTable() {
		List<String> sql = new ArrayList<>();
		assertThrows(SQLException.class,
				() -> BulkUpsertResolver.resolve(dialect).execute(connection(sql, true, false), table(), option()));
		assertEquals(1, sql.size());
	}

	@Test
	void mergeFailureRetainsCleanupFailureAsSuppressed() {
		List<String> sql = new ArrayList<>();
		SQLException failure = assertThrows(SQLException.class,
				() -> BulkUpsertResolver.resolve(dialect).execute(connection(sql, false, true), table(), option()));
		assertEquals("merge", failure.getMessage());
		assertEquals("cleanup", failure.getSuppressed()[0].getMessage());
	}

	private BulkUpsertOption option() {
		return BulkUpsertOption.builder().useTransaction(false).stagingTableName("stage").build();
	}

	private Connection connection(List<String> sql, boolean createFailure, boolean mergeAndDropFailure) {
		return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Connection.class },
				(p, m, a) -> {
					if (m.getName().equals("getAutoCommit"))
						return true;
					if (m.getName().equals("createStatement"))
						return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Statement.class },
								(sp, sm, sa) -> {
									if (sm.getName().equals("close"))
										return null;
									String text = (String) sa[0];
									sql.add(text);
									if (text.startsWith("CREATE") && createFailure)
										throw new SQLException("exists");
									if (text.startsWith("MERGE") && mergeAndDropFailure)
										throw new SQLException("merge");
									if (text.startsWith("DROP") && mergeAndDropFailure)
										throw new SQLException("cleanup");
									if (sm.getName().equals("executeLargeUpdate"))
										return 2L;
									if (sm.getName().equals("execute"))
										return false;
									throw new AssertionError(sm.getName());
								});
					if (m.getName().equals("prepareStatement"))
						return Proxy.newProxyInstance(getClass().getClassLoader(),
								new Class<?>[] { PreparedStatement.class }, (sp, sm, sa) -> {
									if (sm.getName().equals("getConnection"))
										return p;
									if (sm.getName().equals("executeUpdate"))
										return 1;
									if (sm.getName().equals("getWarnings"))
										return null;
									if (sm.getName().equals("executeBatch"))
										return new int[] { 1 };
									if (sm.getName().equals("close") || sm.getName().equals("addBatch")
											|| sm.getName().startsWith("set"))
										return null;
									throw new AssertionError(sm.getName());
								});
					throw new AssertionError(m.getName());
				});
	}
}
