/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-command.
 *
 * sqlapp-command is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-command is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-command.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.command.generator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.command.dataconfig.ConfigFileType;
import com.sqlapp.data.db.command.generator.config.ColumnGeneratorConfig;
import com.sqlapp.data.db.command.generator.config.QueryGeneratorConfig;
import com.sqlapp.data.db.command.generator.config.TableGeneratorConfig;
import com.sqlapp.data.db.command.generator.config.strategy.SimpleValueSelectionFunction;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.util.CommonUtils;
import com.zaxxer.hikari.HikariDataSource;

/**
 * Regression tests for generator issues found in review.
 */
public class GeneratorRegressionTest extends AbstractGeneratorCommandTest {

	private List<List<Object>> query(HikariDataSource ds, String sql) throws Exception {
		final List<List<Object>> rows = CommonUtils.list();
		try (Connection c = ds.getConnection(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
			final int n = rs.getMetaData().getColumnCount();
			while (rs.next()) {
				final List<Object> row = CommonUtils.list();
				for (int i = 1; i <= n; i++) {
					row.add(rs.getObject(i));
				}
				rows.add(row);
			}
		}
		return rows;
	}

	private long count(HikariDataSource ds, String table) throws Exception {
		return ((Number) query(ds, "SELECT COUNT(*) FROM " + table).get(0).get(0)).longValue();
	}

	private GenerateDataConfigAndInsertCommand command(HikariDataSource ds, int factor, String... tables) {
		final GenerateDataConfigAndInsertCommand command = new GenerateDataConfigAndInsertCommand();
		command.setDataSource(ds);
		command.setCloseDataSource(false);
		command.setOutputDirectory(testProjectDir);
		command.setIncludeTables(tables);
		command.setDmlBatchSize(10);
		command.setRowAmplificationFactor(t -> factor);
		return command;
	}

	@Test
	public void testRunTwiceContinuesPrimaryKey() throws Exception {
		final HikariDataSource ds = newInternalDataSource();
		try {
			final GenerateDataConfigAndInsertCommand command = command(ds, 3, "GEN_T");
			dropTables(command, "GEN_T");
			executeSql(command, "CREATE TABLE GEN_T (ID INTEGER PRIMARY KEY, SEQ INTEGER, NAME VARCHAR(20))");
			command.run();
			// The start value is the current maximum, so the second run must not reuse it.
			command(ds, 3, "GEN_T").run();
			assertEquals(6, count(ds, "GEN_T"));
			assertEquals(6, ((Number) query(ds, "SELECT COUNT(DISTINCT ID) FROM GEN_T").get(0).get(0)).intValue());
			dropTables(command, "GEN_T");
		} finally {
			ds.close();
		}
	}

	@Test
	public void testForeignKeyWithoutPrimaryKey() throws Exception {
		final HikariDataSource ds = newInternalDataSource();
		try {
			final GenerateDataConfigAndInsertCommand command = command(ds, 3, "GEN_P", "GEN_LOG");
			dropTables(command, "GEN_LOG", "GEN_P");
			executeSql(command, "CREATE TABLE GEN_P (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");
			executeSql(command,
					"CREATE TABLE GEN_LOG (P_ID INTEGER, MSG VARCHAR(20), FOREIGN KEY (P_ID) REFERENCES GEN_P(ID))");
			command.run();
			assertEquals(3, count(ds, "GEN_LOG"));
			dropTables(command, "GEN_LOG", "GEN_P");
		} finally {
			ds.close();
		}
	}

	@Test
	public void testForeignKeyWithDifferentColumnName() throws Exception {
		final HikariDataSource ds = newInternalDataSource();
		try {
			final GenerateDataConfigAndInsertCommand command = command(ds, 3, "PRODUCTS", "PRODUCT_PRICES");
			dropTables(command, "PRODUCT_PRICES", "PRODUCTS");
			executeSql(command, getResource("create_table_products2.sql"));
			executeSql(command, getResource("create_table_product_prices2.sql"));
			command.run();
			assertEquals(3, count(ds, "PRODUCT_PRICES"));
			assertEquals(0, ((Number) query(ds,
					"SELECT COUNT(*) FROM PRODUCT_PRICES p WHERE NOT EXISTS (SELECT 1 FROM PRODUCTS r WHERE r.ID = p.PRODUCT_ID)")
					.get(0).get(0)).intValue());
			dropTables(command, "PRODUCT_PRICES", "PRODUCTS");
		} finally {
			ds.close();
		}
	}

	@Test
	public void testCopyModeContinuesSequences() throws Exception {
		final HikariDataSource ds = newInternalDataSource();
		try {
			final GenerateDataConfigAndInsertCommand command = command(ds, 3, "GEN_PARENT", "GEN_CHILD");
			dropTables(command, "GEN_CHILD", "GEN_PARENT");
			executeSql(command, "CREATE TABLE GEN_PARENT (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");
			executeSql(command,
					"CREATE TABLE GEN_CHILD (ID INTEGER PRIMARY KEY, SEQ INTEGER, D DATE, FOREIGN KEY (ID) REFERENCES GEN_PARENT(ID))");
			command.run();
			final List<List<Object>> rows = query(ds, "SELECT SEQ, D FROM GEN_CHILD ORDER BY ID");
			assertEquals(3, rows.size());
			// Each child row is generated from one parent row; non-key columns must still
			// advance instead of repeating the first row.
			assertEquals(3, rows.stream().map(r -> r.get(0)).distinct().count());
			assertEquals(3, rows.stream().map(r -> r.get(1)).distinct().count());
			dropTables(command, "GEN_CHILD", "GEN_PARENT");
		} finally {
			ds.close();
		}
	}

	@Test
	public void testSameTableNameInTwoSchemas() throws Exception {
		final HikariDataSource ds = newInternalDataSource();
		try {
			final GenerateDataConfigAndInsertCommand command = command(ds, 2, "GEN_DUP");
			executeSql(command, "DROP SCHEMA GEN_S2 IF EXISTS CASCADE");
			dropTables(command, "GEN_DUP");
			executeSql(command, "CREATE SCHEMA GEN_S2");
			executeSql(command, "CREATE TABLE PUBLIC.GEN_DUP (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");
			executeSql(command, "CREATE TABLE GEN_S2.GEN_DUP (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");
			command.setIncludeSchemas("PUBLIC", "GEN_S2");
			command.run();
			assertEquals(2, count(ds, "PUBLIC.GEN_DUP"));
			assertEquals(2, count(ds, "GEN_S2.GEN_DUP"));
			dropTables(command, "GEN_DUP");
			executeSql(command, "DROP SCHEMA GEN_S2 IF EXISTS CASCADE");
		} finally {
			ds.close();
		}
	}

	@Test
	public void testLookupNextValueAcrossStartRows() {
		final TableGeneratorConfig config = new TableGeneratorConfig();
		config.setName("T");
		final QueryGeneratorConfig query = new QueryGeneratorConfig();
		query.setGenerationGroup("G");
		query.setSelectSql("select 1");
		final List<Map<String, Object>> values = CommonUtils.list();
		for (String v : new String[] { "A", "B", "C", "D" }) {
			final Map<String, Object> map = CommonUtils.map();
			map.put("V", v);
			values.add(map);
		}
		query.setValues(values);
		query.setValueSelectionFunction(new SimpleValueSelectionFunction(values));
		config.addQueryDefinition(query);
		final ColumnGeneratorConfig column = new ColumnGeneratorConfig();
		column.setName("V");
		column.setLookupGroup("G");
		config.addColumn(column);
		config.check();
		config.calculateInitialObjectValues();
		final StringBuilder builder = new StringBuilder();
		long index = 0;
		for (int startRow = 0; startRow < 2; startRow++) {
			config.setSqlStartValue(CommonUtils.map());
			for (int i = 0; i < 2; i++) {
				builder.append(config.generateValue(startRow, index++).get("V"));
			}
		}
		assertEquals("ABCD", builder.toString());
	}

	@Test
	public void testConvertFilesToOutputDirectory() throws Exception {
		final File input = new File(testProjectDir, "in");
		final File output = new File(testProjectDir, "out");
		final HikariDataSource ds = newInternalDataSource();
		try {
			final GenerateDataConfigCommand config = new GenerateDataConfigCommand();
			config.setDataSource(ds);
			config.setCloseDataSource(false);
			config.setOutputDirectory(input);
			config.setIncludeTables("GEN_CONV");
			config.setFileType(ConfigFileType.YAML);
			dropTables(config, "GEN_CONV");
			executeSql(config, "CREATE TABLE GEN_CONV (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");
			config.run();
			dropTables(config, "GEN_CONV");
		} finally {
			ds.close();
		}
		final File yaml = new File(input, "GEN_CONV.yaml");
		assertTrue(yaml.exists());
		final ConvertGeneratorConfigCommand command = new ConvertGeneratorConfigCommand();
		command.setFiles(List.of(yaml));
		command.setOutputDirectory(output);
		command.setFileType(ConfigFileType.JSON);
		command.setRemoveOriginalFile(true);
		command.run();
		assertTrue(new File(output, "GEN_CONV.json").exists());
		assertFalse(yaml.exists());
	}

	@Test
	public void testCloseDataSourceTrueClosesDataSource() throws Exception {
		final HikariDataSource ds = newInternalDataSource();
		try {
			final GenerateDataConfigAndInsertCommand command = command(ds, 2, "GEN_CLOSE");
			dropTables(command, "GEN_CLOSE");
			executeSql(command, "CREATE TABLE GEN_CLOSE (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");
			command.setCloseDataSource(true);
			command.run();
			assertTrue(ds.isClosed());
			// The caller's setting is kept for the next run.
			assertTrue(command.isCloseDataSource());
		} finally {
			ds.close();
		}
	}

	@Test
	public void testCloseDataSourceTrueClosesDataSourceWhenConfigStepFails() throws Exception {
		final HikariDataSource ds = newInternalDataSource();
		try {
			final GenerateDataConfigAndInsertCommand command = command(ds, 2, "GEN_CLOSE2");
			dropTables(command, "GEN_CLOSE2");
			executeSql(command, "CREATE TABLE GEN_CLOSE2 (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");
			// A regular file cannot be used as the output directory.
			final File notDirectory = new File(testProjectDir, "file.txt");
			Files.writeString(notDirectory.toPath(), "x");
			command.setOutputDirectory(notDirectory);
			command.setCloseDataSource(true);
			assertThrows(RuntimeException.class, command::run);
			assertTrue(ds.isClosed());
		} finally {
			ds.close();
		}
	}

	@Test
	public void testPreviewDoesNotWriteConfigFiles() throws Exception {
		final HikariDataSource ds = newInternalDataSource();
		try {
			final GenerateDataConfigAndInsertCommand command = command(ds, 2, "GEN_PREVIEW");
			dropTables(command, "GEN_PREVIEW");
			executeSql(command, "CREATE TABLE GEN_PREVIEW (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");
			final File existing = new File(testProjectDir, "GEN_PREVIEW.xlsx");
			Files.writeString(existing.toPath(), "user edited");
			command.setPreview(true);
			command.run();
			assertEquals(2, command.getPreviewRows().size());
			assertEquals(0, count(ds, "GEN_PREVIEW"));
			assertEquals("user edited", Files.readString(existing.toPath()));
			assertEquals(1, testProjectDir.listFiles().length);
			dropTables(command, "GEN_PREVIEW");
		} finally {
			ds.close();
		}
	}

	@Test
	public void testWarnsWhenPrimaryKeyForeignKeyHasExtraColumns() throws Exception {
		final HikariDataSource ds = newInternalDataSource();
		try {
			final GenerateDataConfigAndInsertCommand command = command(ds, 2, "GEN_W_PARENT", "GEN_W_CHILD");
			dropTables(command, "GEN_W_CHILD", "GEN_W_PARENT");
			executeSql(command,
					"CREATE TABLE GEN_W_PARENT (ID INTEGER PRIMARY KEY, KIND INTEGER NOT NULL, UNIQUE (ID, KIND))");
			executeSql(command,
					"CREATE TABLE GEN_W_CHILD (ID INTEGER PRIMARY KEY, KIND INTEGER, NAME VARCHAR(20), FOREIGN KEY (ID, KIND) REFERENCES GEN_W_PARENT(ID, KIND))");
			final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
			command.setOut(new PrintStream(bytes, true, StandardCharsets.UTF_8));
			command.run();
			final String output = bytes.toString(StandardCharsets.UTF_8);
			assertTrue(output.contains("[WARN]") && output.contains("GEN_W_CHILD") && output.contains("[KIND]"),
					output);
			// Every foreign key column is copied from the parent row.
			assertEquals(2, count(ds, "GEN_W_CHILD"));
			dropTables(command, "GEN_W_CHILD", "GEN_W_PARENT");
		} finally {
			ds.close();
		}
	}

	private TableGeneratorConfig maxOnlyConfig(Column column) {
		final TableGeneratorConfig config = new TableGeneratorConfig();
		config.setName("T");
		final ColumnGeneratorConfig def = new ColumnGeneratorConfig();
		def.setName("V");
		def.setMaxValue("3");
		def.setNextValue("_previous.V + 1");
		def.setColumn(column);
		config.addColumn(def);
		config.check();
		config.calculateInitialObjectValues();
		final Map<String, Object> start = CommonUtils.map();
		start.put("V", 0);
		config.setSqlStartValue(start);
		return config;
	}

	@Test
	public void testMaxValueWithoutMinValueWrapsToFirstValue() {
		final TableGeneratorConfig config = maxOnlyConfig(null);
		final StringBuilder builder = new StringBuilder();
		for (int i = 0; i < 5; i++) {
			builder.append(config.generateValue(0, i).get("V"));
		}
		// maxValue is exclusive, and without minValue the first value is reused.
		assertEquals("12121", builder.toString());
	}

	@Test
	public void testMaxValueWithoutMinValueAndNoFirstValueFailsClearly() {
		final Column column = new Column("V");
		column.setNotNull(true);
		final TableGeneratorConfig config = maxOnlyConfig(column);
		config.getColumns().get("V").setMaxValue("1");
		config.calculateInitialObjectValues();
		final Map<String, Object> start = CommonUtils.map();
		start.put("V", 0);
		config.setSqlStartValue(start);
		final IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
				() -> config.generateValue(0, 0));
		assertTrue(e.getMessage().contains("Set minValue"), e.getMessage());
	}

	@Test
	public void testWorkbookBlankRowsAreSkipped() throws Exception {
		final TableGeneratorConfig config = new TableGeneratorConfig();
		config.setName("T");
		for (String name : new String[] { "A", "B", "C" }) {
			final ColumnGeneratorConfig def = new ColumnGeneratorConfig();
			def.setName(name);
			config.addColumn(def);
		}
		try (Workbook wb = new XSSFWorkbook()) {
			GeneratorConfigWorkbook.Table.writeSheet(config, Locale.ROOT, wb);
			GeneratorConfigWorkbook.Column.writeSheet(config, Locale.ROOT, wb);
			GeneratorConfigWorkbook.Query.writeSheet(config, Locale.ROOT, wb);
			GeneratorConfigWorkbook.File.writeSheet(config, Locale.ROOT, wb);
			final Sheet sheet = wb.getSheet("Column");
			// Insert an empty row between A and B, and a row whose name was cleared.
			sheet.shiftRows(2, sheet.getLastRowNum(), 2);
			sheet.createRow(3).createCell(1).setCellValue("INT");
			final TableGeneratorConfig read = GeneratorConfigWorkbook.readWorkbook(wb);
			assertEquals(List.of("A", "B", "C"), List.copyOf(read.getColumns().keySet()));
		}
	}

	private GenerateDataConfigCommand configCommand(HikariDataSource ds, String table) {
		final GenerateDataConfigCommand command = new GenerateDataConfigCommand();
		command.setDataSource(ds);
		command.setCloseDataSource(false);
		command.setOutputDirectory(testProjectDir);
		command.setIncludeTables(table);
		command.setFileType(ConfigFileType.YAML);
		return command;
	}

	@Test
	public void testOverwriteModes() throws Exception {
		final HikariDataSource ds = newInternalDataSource();
		try {
			final GenerateDataConfigCommand command = configCommand(ds, "GEN_OW");
			dropTables(command, "GEN_OW");
			executeSql(command, "CREATE TABLE GEN_OW (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");
			final File file = new File(testProjectDir, "GEN_OW.yaml");
			Files.writeString(file.toPath(), "edited");
			command.setOverwriteMode("skip");
			command.run();
			assertEquals("edited", Files.readString(file.toPath()));

			command.setOverwriteMode(GeneratorConfigOverwriteMode.FAIL);
			assertThrows(RuntimeException.class, command::run);
			assertEquals("edited", Files.readString(file.toPath()));

			command.setOverwriteMode(GeneratorConfigOverwriteMode.BACKUP);
			command.run();
			assertTrue(Files.readString(file.toPath()).contains("GEN_OW"));
			final File[] backups = testProjectDir
					.listFiles(f -> f.getName().startsWith("GEN_OW.yaml.") && f.getName().endsWith(".bak"));
			assertEquals(1, backups.length);
			assertEquals("edited", Files.readString(backups[0].toPath()));
			dropTables(command, "GEN_OW");
		} finally {
			ds.close();
		}
	}

	@Test
	public void testSkipUsesEditedConfigInPreview() throws Exception {
		final HikariDataSource ds = newInternalDataSource();
		try {
			final GenerateDataConfigAndInsertCommand command = command(ds, 2, "GEN_SKIP");
			command.setFileType(ConfigFileType.YAML);
			dropTables(command, "GEN_SKIP");
			executeSql(command, "CREATE TABLE GEN_SKIP (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");
			// Generate once, then edit the row count of the configuration file.
			command.setPreview(true);
			command.setOverwriteMode(GeneratorConfigOverwriteMode.OVERWRITE);
			command.run();
			assertFalse(new File(testProjectDir, "GEN_SKIP.yaml").exists());
			configCommand(ds, "GEN_SKIP").run();
			final File file = new File(testProjectDir, "GEN_SKIP.yaml");
			Files.writeString(file.toPath(), Files.readString(file.toPath()).replace("iterator(100)", "iterator(5)"));
			command.setOverwriteMode(GeneratorConfigOverwriteMode.SKIP);
			command.setPreviewLimit(100);
			command.run();
			assertEquals(5, command.getPreviewRows().size());
			dropTables(command, "GEN_SKIP");
		} finally {
			ds.close();
		}
	}

	@Test
	public void testInvalidExpressionIsReportedBeforeInsert() throws Exception {
		final HikariDataSource ds = newInternalDataSource();
		try {
			final GenerateDataConfigAndInsertCommand command = command(ds, 2, "GEN_EXPR");
			dropTables(command, "GEN_EXPR");
			executeSql(command, "CREATE TABLE GEN_EXPR (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");
			command.setGeneratorConfigConsumer(c -> c.getColumns().get("NAME").setNextValue("_previous.NAME + ("));
			final RuntimeException e = assertThrows(RuntimeException.class, command::run);
			assertTrue(String.valueOf(rootMessage(e)).contains("Column NAME nextValue is not a valid expression"),
					String.valueOf(rootMessage(e)));
			assertEquals(0, count(ds, "GEN_EXPR"));
			dropTables(command, "GEN_EXPR");
		} finally {
			ds.close();
		}
	}

	private static String rootMessage(Throwable t) {
		final StringBuilder builder = new StringBuilder();
		for (Throwable c = t; c != null; c = c.getCause()) {
			builder.append(c.getMessage()).append(" | ");
		}
		return builder.toString();
	}

	@Test
	public void testWarnsForUnconfiguredNotNullColumn() throws Exception {
		final HikariDataSource ds = newInternalDataSource();
		try {
			final GenerateDataConfigAndInsertCommand command = command(ds, 2, "GEN_NN");
			dropTables(command, "GEN_NN");
			executeSql(command, "CREATE TABLE GEN_NN (ID INTEGER PRIMARY KEY, NAME VARCHAR(20) NOT NULL)");
			command.setGeneratorConfigConsumer(c -> c.getColumns().remove("NAME"));
			final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
			command.setOut(new PrintStream(bytes, true, StandardCharsets.UTF_8));
			command.setPreview(true);
			command.run();
			final String output = bytes.toString(StandardCharsets.UTF_8);
			assertTrue(output.contains("[WARN]") && output.contains("NOT NULL columns [NAME]"), output);
			dropTables(command, "GEN_NN");
		} finally {
			ds.close();
		}
	}

	@Test
	public void testExpressionAssignmentDoesNotChangeRow() {
		final TableGeneratorConfig config = new TableGeneratorConfig();
		config.setName("T");
		for (String[] def : new String[][] { { "A", "1", "x = 10; _previous.A + 1" },
				{ "B", "1", "_previous.B + 1" } }) {
			final ColumnGeneratorConfig column = new ColumnGeneratorConfig();
			column.setName(def[0]);
			column.setMinValue(def[1]);
			column.setNextValue(def[2]);
			config.addColumn(column);
		}
		config.check();
		config.calculateInitialObjectValues();
		config.setSqlStartValue(CommonUtils.map());
		config.generateValue(0, 0);
		final Map<String, Object> second = config.generateValue(0, 1);
		assertEquals(2, ((Number) second.get("A")).intValue());
		assertEquals(2, ((Number) second.get("B")).intValue());
		// A variable assigned by an expression does not leak into the row, as with a
		// copied context.
		assertFalse(second.containsKey("x"));
	}

	@Test
	public void testBaseTimeInDataSourceAndColumnMapping() {
		final java.time.LocalDateTime baseTime = java.time.LocalDateTime.of(2026, 1, 2, 3, 4, 5);
		final TableGeneratorConfig config = new TableGeneratorConfig();
		config.setName("T");
		config.setBaseTime(baseTime);
		config.setDataSourceExpression("[[\"value\":_baseTime]]");
		config.setColumnMappingExpression("[\"M\":_baseTime, \"V\":value]");
		final Map<String, Object> first = config.getDataSource().iterator().next();
		assertEquals(baseTime, first.get("value"));
		assertEquals(1, config.iterateCount());
		final Map<String, Object> input = CommonUtils.map();
		input.put("value", 1);
		final Map<String, Object> mapped = config.convertColumnMapping(input);
		assertEquals(baseTime, mapped.get("M"));
		assertEquals(1, mapped.get("V"));
		// The input row is not changed by the expression context.
		assertEquals(Map.of("value", 1), input);
	}

	@Test
	public void testCommandEvaluatorIsUsedForFunctionsDuringRun() throws Exception {
		final HikariDataSource ds = newInternalDataSource();
		try {
			final GenerateDataConfigCommand config = configCommand(ds, "GEN_EVAL");
			dropTables(config, "GEN_EVAL");
			executeSql(config, "CREATE TABLE GEN_EVAL (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");
			config.run();
			final com.sqlapp.util.eval.mvel.CachedMvelEvaluator evaluator = com.sqlapp.data.db.command.generator.util.CachedMvelEvaluatorUtils
					.getCachedMvelEvaluator();
			final com.sqlapp.util.eval.mvel.CachedMvelEvaluator own = new com.sqlapp.util.eval.mvel.CachedMvelEvaluator();
			own.addAllStaticMethodsImport(com.sqlapp.data.db.command.generator.util.GeneratorMvelUtils.class);
			final List<Object> seen = CommonUtils.list();
			final GenerateDataInsertCommand command = new GenerateDataInsertCommand() {
				@Override
				protected void applyFromFileByRow(Connection connection, com.sqlapp.data.db.dialect.Dialect dialect,
						com.sqlapp.data.schemas.Table table, TableGeneratorConfig tableConfig)
						throws java.sql.SQLException {
					seen.add(com.sqlapp.data.db.command.generator.util.CachedMvelEvaluatorUtils
							.getCachedMvelEvaluator());
					super.applyFromFileByRow(connection, dialect, table, tableConfig);
				}
			};
			command.setDataSource(ds);
			command.setCloseDataSource(false);
			command.setDirectory(testProjectDir);
			command.setIncludeTables("GEN_EVAL");
			command.setEvaluator(own);
			command.run();
			assertEquals(List.of(own), seen);
			// The thread's evaluator is restored after the run.
			assertTrue(evaluator == com.sqlapp.data.db.command.generator.util.CachedMvelEvaluatorUtils
					.getCachedMvelEvaluator());
			dropTables(config, "GEN_EVAL");
		} finally {
			ds.close();
		}
	}

	@Test
	public void testCountUsesSelectCountWithTrailingSemicolonAndComment() throws Exception {
		final HikariDataSource ds = newInternalDataSource();
		try {
			final GenerateDataConfigAndInsertCommand command = command(ds, 2, "GEN_COUNT");
			dropTables(command, "GEN_COUNT");
			executeSql(command, "CREATE TABLE GEN_COUNT (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");
			command.setGeneratorConfigConsumer(
					c -> c.setStartValueSql("SELECT X AS ID FROM (VALUES (0), (10), (20)) AS T(X) ; -- start rows"));
			final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
			command.setOut(new PrintStream(bytes, true, StandardCharsets.UTF_8));
			command.run();
			final String output = bytes.toString(StandardCharsets.UTF_8);
			assertTrue(output.contains("[6/6]"), output);
			assertEquals(6, count(ds, "GEN_COUNT"));
			dropTables(command, "GEN_COUNT");
		} finally {
			ds.close();
		}
	}

	/**
	 * Uses the portable JDBC bulk executor as a stand-in for a vendor bulk insert.
	 */
	private static class BulkCommand extends GenerateDataInsertCommand {
		@Override
		protected com.sqlapp.jdbc.bulk.BulkInsertExecutor createBulkInsertExecutor(
				com.sqlapp.data.db.dialect.Dialect dialect, com.sqlapp.jdbc.bulk.BulkInsertMethod method) {
			return new com.sqlapp.jdbc.bulk.JdbcBatchBulkInsertExecutor(dialect);
		}
	}

	private GenerateDataInsertCommand insertCommand(HikariDataSource ds, GenerateDataInsertCommand command,
			String table, File directory, ByteArrayOutputStream out) {
		command.setDataSource(ds);
		command.setCloseDataSource(false);
		command.setDirectory(directory);
		command.setIncludeTables(table);
		command.setBaseTime(java.time.LocalDateTime.of(2026, 1, 1, 0, 0));
		command.setRandomSeed(1L);
		command.setDmlBatchSize(3);
		command.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
		return command;
	}

	private File writeConfig(HikariDataSource ds, String table, int factor, String subDirectory) {
		final File dir = new File(testProjectDir, subDirectory);
		final GenerateDataConfigCommand config = configCommand(ds, table);
		config.setOutputDirectory(dir);
		config.setRowAmplificationFactor(t -> factor);
		config.run();
		return dir;
	}

	@Test
	public void testBulkInsertWritesSameRowsAsJdbcBatch() throws Exception {
		final HikariDataSource ds = newInternalDataSource();
		try {
			final GenerateDataConfigCommand setup = configCommand(ds, "GEN_BULK");
			dropTables(setup, "GEN_BULK");
			executeSql(setup,
					"CREATE TABLE GEN_BULK (ID INTEGER PRIMARY KEY, NAME VARCHAR(20), AMOUNT DECIMAL(10,2), D DATE)");
			final File dir = writeConfig(ds, "GEN_BULK", 7, "bulk");

			insertCommand(ds, new GenerateDataInsertCommand(), "GEN_BULK", dir, new ByteArrayOutputStream()).run();
			// randomSeed also makes the random NAME strings reproducible.
			final String sql = "SELECT ID, NAME, AMOUNT, D FROM GEN_BULK ORDER BY ID";
			final List<List<Object>> jdbcRows = query(ds, sql);
			executeSql(setup, "DELETE FROM GEN_BULK");

			final ByteArrayOutputStream out = new ByteArrayOutputStream();
			final GenerateDataInsertCommand bulk = insertCommand(ds, new BulkCommand(), "GEN_BULK", dir, out);
			bulk.setInsertMethod("native");
			bulk.run();
			final String output = out.toString(StandardCharsets.UTF_8);
			assertTrue(output.contains("insertMethod=NATIVE") && output.contains("insertedRows=[7]"), output);
			assertEquals(7, jdbcRows.size());
			assertEquals(jdbcRows, query(ds, sql));
			dropTables(setup, "GEN_BULK");
		} finally {
			ds.close();
		}
	}

	@Test
	public void testNativeBulkInsertRejectsUniqueKeyTable() throws Exception {
		final HikariDataSource ds = newInternalDataSource();
		try {
			final GenerateDataConfigCommand setup = configCommand(ds, "GEN_BULK_UK");
			dropTables(setup, "GEN_BULK_UK");
			executeSql(setup, "CREATE TABLE GEN_BULK_UK (ID INTEGER PRIMARY KEY, CODE VARCHAR(20), UNIQUE (CODE))");
			final File dir = writeConfig(ds, "GEN_BULK_UK", 3, "bulkuk");
			final GenerateDataInsertCommand bulk = insertCommand(ds, new BulkCommand(), "GEN_BULK_UK", dir,
					new ByteArrayOutputStream());
			bulk.setInsertMethod(com.sqlapp.jdbc.bulk.BulkInsertMethod.NATIVE);
			final RuntimeException e = assertThrows(RuntimeException.class, bulk::run);
			assertTrue(rootMessage(e).contains("insertMethod NATIVE is not available"), rootMessage(e));
			assertEquals(0, count(ds, "GEN_BULK_UK"));

			// AUTO falls back to JDBC batches.
			final ByteArrayOutputStream out = new ByteArrayOutputStream();
			final GenerateDataInsertCommand auto = insertCommand(ds, new BulkCommand(), "GEN_BULK_UK", dir, out);
			auto.setInsertMethod("AUTO");
			auto.run();
			assertTrue(out.toString(StandardCharsets.UTF_8).contains("using JDBC batches because"));
			assertEquals(3, count(ds, "GEN_BULK_UK"));
			dropTables(setup, "GEN_BULK_UK");
		} finally {
			ds.close();
		}
	}

	@Test
	public void testAutoWithoutVendorBulkUsesJdbcBatch() throws Exception {
		final HikariDataSource ds = newInternalDataSource();
		try {
			final GenerateDataConfigAndInsertCommand command = command(ds, 4, "GEN_AUTO");
			dropTables(command, "GEN_AUTO");
			executeSql(command, "CREATE TABLE GEN_AUTO (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");
			command.setInsertMethod("auto");
			command.run();
			assertEquals(4, count(ds, "GEN_AUTO"));
			dropTables(command, "GEN_AUTO");
		} finally {
			ds.close();
		}
	}

	@Test
	public void testBaseTimeInWeightExpression() {
		final TableGeneratorConfig config = new TableGeneratorConfig();
		config.setName("T");
		config.setBaseTime(java.time.LocalDateTime.of(2026, 1, 1, 0, 0));
		final com.sqlapp.data.db.command.generator.config.FileGeneratorConfig file = new com.sqlapp.data.db.command.generator.config.FileGeneratorConfig();
		file.setLookupGroup("G");
		file.setDataSourceExpression("[[\"CODE\":\"A\"], [\"CODE\":\"B\"]]");
		file.setSelectionStrategy(com.sqlapp.data.db.command.generator.config.strategy.ValueSelectStrategy.RANDOM);
		// Only B has weight, and only when _baseTime is visible to the weight
		// expression.
		file.setSelectionStrategyWeightExpression("_baseTime != null && CODE == \"B\" ? 1 : 0");
		config.addFileDefinition(file);
		file.loadData();
		for (int i = 0; i < 20; i++) {
			assertEquals("B", file.getValueMap(i).get("CODE"));
		}
	}

	@Test
	public void testRandomSeedMakesGeneratedValuesReproducible() throws Exception {
		final HikariDataSource ds = newInternalDataSource();
		try {
			final GenerateDataConfigCommand setup = configCommand(ds, "GEN_SEED");
			dropTables(setup, "GEN_SEED");
			executeSql(setup, "CREATE TABLE GEN_SEED (ID INTEGER PRIMARY KEY, NAME VARCHAR(20), CODE CHAR(8),"
					+ " RATE DOUBLE, U UUID)");
			final File dir = writeConfig(ds, "GEN_SEED", 5, "seed");
			final String sql = "SELECT * FROM GEN_SEED ORDER BY ID";
			final List<List<List<Object>>> runs = CommonUtils.list();
			for (long seed : new long[] { 7L, 7L, 8L }) {
				final GenerateDataInsertCommand command = insertCommand(ds, new GenerateDataInsertCommand(), "GEN_SEED",
						dir, new ByteArrayOutputStream());
				command.setRandomSeed(seed);
				// Batch size does not change the values.
				command.setDmlBatchSize(seed == 7L && runs.isEmpty() ? 1 : 10);
				command.run();
				runs.add(query(ds, sql));
				executeSql(setup, "DELETE FROM GEN_SEED");
			}
			assertEquals(5, runs.get(0).size());
			assertEquals(runs.get(0), runs.get(1));
			assertFalse(runs.get(0).equals(runs.get(2)));
			dropTables(setup, "GEN_SEED");
		} finally {
			ds.close();
		}
	}
}
