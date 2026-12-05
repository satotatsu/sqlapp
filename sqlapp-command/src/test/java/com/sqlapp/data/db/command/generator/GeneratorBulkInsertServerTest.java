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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.sqlapp.data.db.command.dataconfig.ConfigFileType;
import com.sqlapp.jdbc.bulk.BulkInsertMethod;
import com.zaxxer.hikari.HikariDataSource;

/**
 * Bulk insert and startValueSql counting against real servers. Opt-in: start
 * the servers below (for example with Docker) and run with
 * {@code -Dsqlapp.generator.server=true}.
 * <ul>
 * <li>postgres: jdbc:postgresql://127.0.0.1:15432/postgres (postgres/pass)</li>
 * <li>mysql: jdbc:mysql://127.0.0.1:13306/test (root/pass, local_infile=1)</li>
 * <li>sqlserver: jdbc:sqlserver://127.0.0.1:11433 (sa/Passw0rd!x)</li>
 * </ul>
 */
@EnabledIfSystemProperty(named = "sqlapp.generator.server", matches = "true")
class GeneratorBulkInsertServerTest {
	@TempDir
	Path directory;

	private HikariDataSource dataSource(String product) {
		final HikariDataSource ds = new HikariDataSource();
		switch (product) {
		case "postgres":
			ds.setJdbcUrl("jdbc:postgresql://127.0.0.1:15432/postgres");
			ds.setUsername("postgres");
			ds.setPassword("pass");
			break;
		case "mysql":
			ds.setJdbcUrl("jdbc:mysql://127.0.0.1:13306/test?allowLoadLocalInfile=true"
					+ "&allowPublicKeyRetrieval=true&useSSL=false");
			ds.setUsername("root");
			ds.setPassword("pass");
			break;
		default:
			ds.setJdbcUrl(
					"jdbc:sqlserver://127.0.0.1:11433;databaseName=master;encrypt=false;trustServerCertificate=true");
			ds.setUsername("sa");
			ds.setPassword("Passw0rd!x");
			break;
		}
		ds.setMaximumPoolSize(2);
		return ds;
	}

	/**
	 * MySQL JDBC reports the database as the current catalog, while sqlapp models
	 * it as the schema of catalog "def", so onlyCurrentCatalog would find no table.
	 */
	private static void applyCatalogFilter(HikariDataSource ds, Object command) {
		if (ds.getJdbcUrl().startsWith("jdbc:mysql:")) {
			((com.sqlapp.data.db.command.properties.OnlyCurrentCatalogProperty) command).setOnlyCurrentCatalog(false);
			((com.sqlapp.data.db.command.properties.OnlyCurrentSchemaProperty) command).setOnlyCurrentSchema(true);
		}
	}

	private static void execute(HikariDataSource ds, String sql) throws Exception {
		try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
			s.execute(sql);
		}
	}

	private static void dropQuietly(HikariDataSource ds, String table) {
		try {
			execute(ds, "DROP TABLE " + table);
		} catch (Exception e) {
			// not created
		}
	}

	private static List<List<Object>> query(HikariDataSource ds, String sql) throws Exception {
		final List<List<Object>> rows = new ArrayList<>();
		try (Connection c = ds.getConnection(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
			final int n = rs.getMetaData().getColumnCount();
			while (rs.next()) {
				final List<Object> row = new ArrayList<>();
				for (int i = 1; i <= n; i++) {
					final Object value = rs.getObject(i);
					row.add(value == null ? null : value.toString());
				}
				rows.add(row);
			}
		}
		return rows;
	}

	private File writeConfig(HikariDataSource ds, String table, int factor,
			java.util.function.Consumer<com.sqlapp.data.db.command.generator.config.TableGeneratorConfig> edit) {
		final File dir = directory.resolve(table).toFile();
		final GenerateDataConfigCommand config = new GenerateDataConfigCommand() {
			@Override
			protected void doRunAfter(List<File> files) {
				if (edit == null) {
					return;
				}
				for (File file : files) {
					final var generator = getGeneratorConfigFactory().fromFile(file);
					edit.accept(generator);
					try {
						getGeneratorConfigFactory().writeFile(file.getParentFile(), getLocale(), generator,
								file.getName().substring(0, file.getName().lastIndexOf('.')));
					} catch (java.io.IOException e) {
						throw new java.io.UncheckedIOException(e);
					}
				}
			}
		};
		config.setDataSource(ds);
		config.setCloseDataSource(false);
		config.setOutputDirectory(dir);
		config.setIncludeTables(table);
		config.setFileType(ConfigFileType.YAML);
		config.setRowAmplificationFactor(t -> factor);
		applyCatalogFilter(ds, config);
		config.run();
		return dir;
	}

	private String insert(HikariDataSource ds, String table, File dir, BulkInsertMethod method) {
		final ByteArrayOutputStream out = new ByteArrayOutputStream();
		final GenerateDataInsertCommand command = new GenerateDataInsertCommand();
		command.setDataSource(ds);
		command.setCloseDataSource(false);
		command.setDirectory(dir);
		command.setIncludeTables(table);
		command.setBaseTime(java.time.LocalDateTime.of(2026, 1, 1, 0, 0));
		command.setRandomSeed(1L);
		command.setDmlBatchSize(4);
		command.setInsertMethod(method);
		command.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
		applyCatalogFilter(ds, command);
		command.run();
		return out.toString(StandardCharsets.UTF_8);
	}

	private static String table(String prefix) {
		return prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
	}

	@ParameterizedTest
	@ValueSource(strings = { "postgres", "mysql", "sqlserver" })
	void nativeBulkInsertWritesSameRowsAsJdbcBatch(String product) throws Exception {
		try (HikariDataSource ds = dataSource(product)) {
			final String table = table("gen_bulk_");
			try {
				execute(ds, "CREATE TABLE " + table + " (ID INT PRIMARY KEY, NAME VARCHAR(20), AMOUNT DECIMAL(10,2),"
						+ " D DATE, NOTE VARCHAR(10) DEFAULT 'dflt' NULL)");
				// NOTE is generated as NULL; a bulk insert must keep it NULL instead of the
				// column default, as INSERT does.
				final File dir = writeConfig(ds, table, 10, c -> {
					final var note = c.getColumns().get("NOTE");
					note.setMinValue(null);
					note.setMaxValue(null);
					note.setNextValue(null);
					note.setFormatExpression(null);
				});
				final String sql = "SELECT ID, NAME, AMOUNT, D, NOTE FROM " + table + " ORDER BY ID";
				insert(ds, table, dir, BulkInsertMethod.JDBC_BATCH);
				final List<List<Object>> expected = query(ds, sql);
				execute(ds, "DELETE FROM " + table);
				final String output = insert(ds, table, dir, BulkInsertMethod.NATIVE);
				assertTrue(output.contains("insertMethod=NATIVE") && output.contains("insertedRows=[10]"), output);
				assertTrue(!output.contains("executor=JdbcBatchBulkInsertExecutor"), output);
				assertEquals(10, expected.size());
				assertEquals(null, expected.get(0).get(4));
				assertEquals(expected, query(ds, sql));
			} finally {
				dropQuietly(ds, table);
			}
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "postgres", "mysql", "sqlserver" })
	void nativeBulkInsertChecksConstraints(String product) throws Exception {
		try (HikariDataSource ds = dataSource(product)) {
			final String table = table("gen_chk_");
			try {
				execute(ds, "CREATE TABLE " + table + " (ID INT PRIMARY KEY, AMOUNT INT, CHECK (AMOUNT < 5))");
				final File dir = writeConfig(ds, table, 10, c -> {
					final var amount = c.getColumns().get("AMOUNT");
					amount.setMinValue("1");
					amount.setMaxValue(null);
					amount.setNextValue("_previous.AMOUNT + 1");
					amount.setFormatExpression(null);
				});
				assertThrows(RuntimeException.class, () -> insert(ds, table, dir, BulkInsertMethod.NATIVE));
				assertEquals(0, query(ds, "SELECT ID FROM " + table).size());
			} finally {
				dropQuietly(ds, table);
			}
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "mysql", "sqlserver" })
	void countFallsBackWhenSelectCountIsRejected(String product) throws Exception {
		try (HikariDataSource ds = dataSource(product)) {
			final String first = table("gen_cnt_a_");
			final String second = table("gen_cnt_b_");
			try {
				execute(ds, "CREATE TABLE " + first + " (ID INT PRIMARY KEY, NAME VARCHAR(20))");
				execute(ds, "CREATE TABLE " + second + " (ID INT PRIMARY KEY, NAME VARCHAR(20))");
				// Valid alone but rejected inside a derived table: SQL Server rejects ORDER BY
				// there, MySQL rejects duplicate column names.
				final String startValueSql = product.equals("sqlserver")
						? "SELECT ID FROM (VALUES (0), (10), (20)) AS V(ID) ORDER BY ID"
						: "SELECT 0 AS ID, 0 AS ID UNION ALL SELECT 10, 10 UNION ALL SELECT 20, 20";
				final File dirFirst = writeConfig(ds, first, 2, null);
				final File dirSecond = writeConfig(ds, second, 2, c -> c.setStartValueSql(startValueSql));
				final File dir = directory.resolve("both").toFile();
				dir.mkdirs();
				for (File source : new File[] { dirFirst, dirSecond }) {
					for (File file : source.listFiles()) {
						java.nio.file.Files.copy(file.toPath(), dir.toPath().resolve(file.getName()));
					}
				}
				final ByteArrayOutputStream out = new ByteArrayOutputStream();
				final GenerateDataInsertCommand command = new GenerateDataInsertCommand();
				command.setDataSource(ds);
				command.setCloseDataSource(false);
				command.setDirectory(dir);
				command.setIncludeTables(first, second);
				command.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
				applyCatalogFilter(ds, command);
				command.run();
				final String output = out.toString(StandardCharsets.UTF_8);
				// The first table, inserted earlier in the same transaction, survives the
				// rejected COUNT(*), and the second table still reports an exact total.
				assertEquals(2, query(ds, "SELECT ID FROM " + first).size(), output);
				assertEquals(6, query(ds, "SELECT ID FROM " + second).size(), output);
				assertTrue(output.contains("[6/6]"), output);
			} finally {
				dropQuietly(ds, first);
				dropQuietly(ds, second);
			}
		}
	}
}
