/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ColumnRenameDeclaration;
import com.sqlapp.data.schemas.ColumnRenameDeclarationException;
import com.sqlapp.data.schemas.ColumnRenameDeclarations;
import com.sqlapp.data.schemas.ColumnRenameDetection;
import com.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import com.sqlapp.data.schemas.EqualsHandler;
import com.sqlapp.data.schemas.Table;

class ColumnRenamesFileTest {
	@TempDir
	Path dir;

	private File write(final String text) throws Exception {
		final File file = dir.resolve("renames.yaml").toFile();
		Files.writeString(file.toPath(), text, StandardCharsets.UTF_8);
		return file;
	}

	@Test
	void readsDeclarationsWithExactNames() throws Exception {
		final ColumnRenameDeclarations declarations = ColumnRenamesFile.read(write("""
				formatVersion: 1
				columns:
				  - table:
				      catalog: null
				      schema: PUBLIC
				      name: Customers
				    from: " Fax Number"
				    to: fax.no
				    note: Shortened
				  - table: {name: ORDERS}
				    from: A
				    to: B
				"""));
		assertEquals(
				List.of(new ColumnRenameDeclaration(null, "PUBLIC", "Customers", " Fax Number", "fax.no", "Shortened"),
						new ColumnRenameDeclaration(null, null, "ORDERS", "A", "B", null)),
				declarations.declarations());
	}

	@Test
	void invalidFilesAreRejectedWithEveryError() throws Exception {
		final ColumnRenameDeclarationException e = assertThrows(ColumnRenameDeclarationException.class,
				() -> ColumnRenamesFile.read(write("""
						formatVersion: 2
						tables: []
						extra: 1
						columns:
						  - table: {schema: PUBLIC, owner: x}
						    from: A
						  - from: A
						    to: A
						    table: {name: T}
						""")));
		for (final String expected : List.of("formatVersion", "tables:", "extra: unknown key",
				"columns[0].table.owner: unknown key", "columns[0].table.name: required", "columns[0].to: required",
				"columns[1]: A column rename needs two different names")) {
			assertTrue(e.getMessage().contains(expected), expected + " in " + e.getMessage());
		}
		final ColumnRenameDeclarationException duplicate = assertThrows(ColumnRenameDeclarationException.class,
				() -> ColumnRenamesFile.read(write("""
						formatVersion: 1
						columns:
						  - {table: {name: T}, from: A, to: B}
						  - {table: {name: T}, from: A, to: C}
						""")));
		assertTrue(duplicate.getMessage().contains("Two renames of the same column"), duplicate.getMessage());
		assertThrows(ColumnRenameDeclarationException.class, () -> ColumnRenamesFile.read(write("columns: [")));
		assertThrows(UncheckedIOException.class, () -> ColumnRenamesFile.read(dir.resolve("none.yaml").toFile()));
	}

	@Test
	void applyCopiesTheHandlerAndNeedsExplicit() throws Exception {
		final File file = write("""
				formatVersion: 1
				columns:
				  - {table: {name: T}, from: A, to: B}
				""");
		final EqualsHandler shared = new DefaultSchemaEqualsHandler();
		final EqualsHandler applied = ColumnRenamesFile.apply(shared, ColumnRenameDetection.EXPLICIT, file);
		assertNotSame(shared, applied);
		assertEquals(ColumnRenameDetection.NONE, shared.getColumnRenameDetection());
		assertTrue(shared.getColumnRenameDeclarations().isEmpty());
		assertEquals(1, applied.getColumnRenameDeclarations().declarations().size());
		assertThrows(ColumnRenameDeclarationException.class, () -> ColumnRenamesFile.apply(shared, null, file));
		assertThrows(ColumnRenameDeclarationException.class,
				() -> ColumnRenamesFile.apply(shared, ColumnRenameDetection.INFER, file));
		assertEquals(ColumnRenameDetection.EXPLICIT, ColumnRenamesFile.detection("explicit"));
		assertThrows(ColumnRenameDeclarationException.class, () -> ColumnRenamesFile.detection("GUESS"));
	}

	private static Table table(final String... columns) {
		final Table table = new Table("T").setDialect(com.sqlapp.data.db.dialect.mysql.DialectHolder.mysql800Dialect);
		for (final String column : columns) {
			table.getColumns().add(new Column(column).setDataType(DataType.INT));
		}
		return table;
	}

	private static String sql(final GenerateDiffSqlCommand command) {
		command.run();
		return String.join("\n", command.getSqlOperations().stream().map(op -> op.getSqlText()).toList())
				.toUpperCase(Locale.ROOT);
	}

	@Test
	void generateDiffSqlRenamesOnlyDeclaredColumnsInBothDirections() throws Exception {
		final File file = write("""
				formatVersion: 1
				columns:
				  - {table: {name: T}, from: A, to: B}
				""");
		final Table before = table("ID", "A", "OLD");
		final Table after = table("B", "ID", "NEW");
		final GenerateDiffSqlCommand command = new GenerateDiffSqlCommand();
		command.setOriginal(before);
		command.setTarget(after);
		command.setSqlFactoryRegistry(before.getDialect().createSqlFactoryRegistry());
		command.setColumnRenameDetection(ColumnRenameDetection.EXPLICIT);
		command.setColumnRenamesFile(file);
		final String forward = sql(command);
		// MySQL renames with CHANGE and keeps the declared position.
		assertTrue(forward.contains("CHANGE `A` `B`"), forward);
		assertTrue(forward.contains("DROP COLUMN `OLD`") || forward.contains("DROP `OLD`"), forward);
		assertTrue(forward.contains("ADD COLUMN `NEW`") || forward.contains("ADD `NEW`"), forward);
		command.swap();
		assertTrue(command.isSwapped());
		final String backward = sql(command);
		assertTrue(backward.contains("CHANGE `B` `A`"), backward);
		assertTrue(!backward.contains("DROP `A`") && !backward.contains("DROP `B`"), backward);
		assertTrue(command.getColumnRenameCheck().warnings().isEmpty());
		command.swap();
		final GenerateDiffSqlCommand undeclared = new GenerateDiffSqlCommand();
		undeclared.setOriginal(before);
		undeclared.setTarget(after);
		undeclared.setSqlFactoryRegistry(before.getDialect().createSqlFactoryRegistry());
		undeclared.setColumnRenameDetection(ColumnRenameDetection.EXPLICIT);
		assertNull(undeclared.getColumnRenamesFile());
		assertTrue(!sql(undeclared).contains("RENAME"));
	}
}
