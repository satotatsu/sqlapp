/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-mdb.
 */
package com.sqlapp.data.db.dialect.mdb.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.data.db.dialect.mdb.DialectHolder;
import com.sqlapp.data.db.dialect.mdb.MdbFileLoader;
import com.sqlapp.data.db.dialect.mdb.MdbUnresolvedTables;
import com.sqlapp.data.schemas.Table;

import io.github.spannm.jackcess.ColumnBuilder;
import io.github.spannm.jackcess.DataType;
import io.github.spannm.jackcess.Database;
import io.github.spannm.jackcess.DatabaseBuilder;
import io.github.spannm.jackcess.IndexBuilder;
import io.github.spannm.jackcess.TableBuilder;

/**
 * Tables that UCanAccess leaves out of its SQL mirror are reported instead of
 * silently omitted.
 */
class MdbUnresolvedTableTest {

	@TempDir
	Path tempDirectory;

	@Test
	void brokenLinkedTableIsMarkedAndOtherMetadataStaysReadable() throws Exception {
		final Path file = createDatabase();
		try (Connection connection = DriverManager.getConnection("jdbc:ucanaccess://" + file.toAbsolutePath())) {
			assertEquals(List.of("Broken Link"), MdbUnresolvedTables.find(connection));
			final List<Table> tables = readTables(connection);
			final Table local = find(tables, "受注");
			assertNull(local.getSpecifics().get(MdbFileLoader.UNRESOLVED_TABLE));
			assertEquals(2, local.getColumns().size());
			assertEquals("PK受注", local.getConstraints().getPrimaryKeyConstraint().getName());
			final Table link = find(tables, "Broken Link");
			assertEquals(Boolean.TRUE, link.getSpecifics().get(MdbFileLoader.UNRESOLVED_TABLE, Boolean.class));
			assertEquals(missingSource().toString(), link.getSpecifics().get(MdbFileLoader.LINKED_DATABASE));
			assertEquals("Remote", link.getSpecifics().get(MdbFileLoader.LINKED_TABLE));
			assertTrue(link.getColumns().isEmpty());
		}
	}

	@Test
	void tableMissingFromSqlMirrorIsReadFromTheFile() throws Exception {
		final Path file = createDatabase();
		try (Connection connection = DriverManager.getConnection("jdbc:ucanaccess://" + file.toAbsolutePath())) {
			// Simulates a table that UCanAccess 5.3.0 skips because its data cannot be
			// loaded: it is absent from the JDBC catalog but present in the file.
			final Connection hiding = hideFromCatalog(connection, "受注");
			assertEquals(List.of("Broken Link", "受注"), MdbUnresolvedTables.find(hiding).stream().sorted().toList());
			final Table table = find(readTables(hiding), "受注");
			assertEquals(Boolean.TRUE, table.getSpecifics().get(MdbFileLoader.UNRESOLVED_TABLE, Boolean.class));
			assertEquals(List.of("ID", "名前"), table.getColumns().stream().map(c -> c.getName()).toList());
			assertEquals(com.sqlapp.data.db.datatype.DataType.INT, table.getColumns().get("ID").getDataType());
			assertNotNull(table.getConstraints().getPrimaryKeyConstraint());
			final List<Object> names = new ArrayList<>();
			table.getRows().forEach(row -> names.add(row.get("名前")));
			assertEquals(List.of("一", "二"), names);
		}
	}

	@Test
	void singleTableReadFindsAnUnresolvedTableByName() throws Exception {
		final Path file = createDatabase();
		try (Connection connection = DriverManager.getConnection("jdbc:ucanaccess://" + file.toAbsolutePath())) {
			final var reader = DialectHolder.defaultDialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setObjectName("broken link");
			final List<Table> tables = reader.getAllFull(hideFromCatalog(connection, "受注"));
			assertEquals(List.of("Broken Link"), tables.stream().map(Table::getName).toList());
		}
	}

	@Test
	void probeIgnoresLinkedTablesReportedElsewhere() throws Exception {
		assertTrue(MdbUnresolvedTables.probe(createDatabase()).isEmpty());
	}

	@Test
	void scanningAssessmentLeavesBrokenLinksToTheLinkedTableFinding() throws Exception {
		final var source = new com.sqlapp.data.db.dialect.mdb.MdbMigrationAssessmentSourceProvider()
				.load(createDatabase(), true);
		final List<String> rules = source.assessment().findings().stream().map(finding -> finding.ruleId()).toList();
		assertTrue(rules.contains("access.linked-table"), rules.toString());
		assertTrue(rules.stream().noneMatch(rule -> rule.startsWith("access.ucanaccess-")), rules.toString());
	}

	private static List<Table> readTables(final Connection connection) {
		return DialectHolder.defaultDialect.getCatalogReader().getSchemaReader().getTableReader()
				.getAllFull(connection);
	}

	private static Table find(final List<Table> tables, final String name) {
		return tables.stream().filter(table -> table.getName().equals(name)).findFirst()
				.orElseThrow(() -> new AssertionError(
						"missing table " + name + " in " + tables.stream().map(Table::getName).toList()));
	}

	private Path missingSource() {
		return tempDirectory.resolve("missing").resolve("source.accdb").toAbsolutePath();
	}

	private Path createDatabase() throws Exception {
		final Path file = tempDirectory.resolve("unresolved-" + System.nanoTime() + ".accdb");
		try (Database database = DatabaseBuilder.create(Database.FileFormat.V2010, file.toFile())) {
			final var table = new TableBuilder("受注").addColumn(new ColumnBuilder("ID", DataType.LONG))
					.addColumn(new ColumnBuilder("名前", DataType.TEXT))
					.addIndex(new IndexBuilder("PK受注").withColumns("ID").withPrimaryKey()).toTable(database);
			table.addRow(1, "一");
			table.addRow(2, "二");
			database.createLinkedTable("Broken Link", missingSource().toString(), "Remote");
		}
		return file;
	}

	private static Connection hideFromCatalog(final Connection connection, final String hidden) {
		final ClassLoader loader = MdbUnresolvedTableTest.class.getClassLoader();
		final DatabaseMetaData metadata = (DatabaseMetaData) Proxy.newProxyInstance(loader,
				new Class<?>[] { DatabaseMetaData.class }, (proxy, method, args) -> {
					final Object result = invoke(method, connection.getMetaData(), args);
					if (!method.getName().equals("getTables")) {
						return result;
					}
					final ResultSet rs = (ResultSet) result;
					return Proxy.newProxyInstance(loader, new Class<?>[] { ResultSet.class }, (p, m, a) -> {
						if (m.getName().equals("next")) {
							while (rs.next()) {
								if (!hidden.equalsIgnoreCase(rs.getString("TABLE_NAME"))) {
									return true;
								}
							}
							return false;
						}
						return invoke(m, rs, a);
					});
				});
		return (Connection) Proxy.newProxyInstance(loader, new Class<?>[] { Connection.class },
				(proxy, method, args) -> switch (method.getName()) {
				case "isWrapperFor" -> ((Class<?>) args[0]).isInstance(connection);
				case "unwrap" -> ((Class<?>) args[0]).cast(connection);
				case "getMetaData" -> metadata;
				default -> invoke(method, connection, args);
				});
	}

	private static Object invoke(final Method method, final Object target, final Object[] args) throws Throwable {
		try {
			return method.invoke(target, args);
		} catch (final InvocationTargetException e) {
			throw e.getCause();
		}
	}
}
