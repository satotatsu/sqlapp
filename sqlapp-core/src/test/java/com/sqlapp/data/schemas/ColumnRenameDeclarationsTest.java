/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;

class ColumnRenameDeclarationsTest {

	private static Table table(final String... columns) {
		final Schema schema = new Schema("PUBLIC");
		final Table table = new Table("CUSTOMERS");
		schema.getTables().add(table);
		for (final String column : columns) {
			table.getColumns().add(new Column(column).setDataType(DataType.VARCHAR).setLength(20));
		}
		return table;
	}

	private static ColumnRenameDeclaration rename(final String from, final String to) {
		return new ColumnRenameDeclaration(null, "PUBLIC", "CUSTOMERS", from, to, "shortened");
	}

	private static EqualsHandler explicit(final ColumnRenameDeclaration... declarations) {
		return new DefaultSchemaEqualsHandler().setColumnRenameDetection(ColumnRenameDetection.EXPLICIT)
				.setColumnRenameDeclarations(ColumnRenameDeclarations.of(List.of(declarations)));
	}

	private static DbObjectDifferenceCollection columns(final Table before, final Table after,
			final EqualsHandler handler) {
		return (DbObjectDifferenceCollection) before.diff(after, handler).getProperties().get("columns");
	}

	@Test
	void declaredRenameIsMatchedAtAnyPositionAndTheRestStaysDropAndAdd() {
		final Table before = table("ID", "FAX_NUMBER", "NOTE", "OLD");
		final Table after = table("FAX", "ID", "NOTE", "NEW");
		after.getColumns().get("FAX").setLength(30);
		final DbObjectDifferenceCollection diff = columns(before, after, explicit(rename("FAX_NUMBER", "FAX")));
		final List<DbObjectDifference> modified = diff.getList(State.Modified);
		assertEquals(1, modified.size());
		assertEquals("FAX_NUMBER", modified.getFirst().getOriginal(Column.class).getName());
		assertEquals("FAX", modified.getFirst().getTarget(Column.class).getName());
		assertEquals("OLD", diff.getList(State.Deleted).getFirst().getOriginal(Column.class).getName());
		assertEquals("NEW", diff.getList(State.Added).getFirst().getTarget(Column.class).getName());
		assertEquals(1, diff.getList(State.Deleted).size());
		assertEquals(1, diff.getList(State.Added).size());
	}

	@Test
	void namesAreComparedExactly() {
		final Table before = table("ID", "FAX_NUMBER");
		final Table after = table("ID", "FAX");
		final DbObjectDifferenceCollection diff = columns(before, after, explicit(rename("fax_number", "FAX")));
		assertTrue(diff.getList(State.Modified).isEmpty());
		final ColumnRenameDeclarations.Check check = ColumnRenameDeclarations.of(List.of(rename("fax_number", "FAX")))
				.check(before.getParent(), after.getParent());
		assertEquals(ColumnRenameDeclarations.RENAME_UNUSED, check.warnings().getFirst().code());
	}

	@Test
	void unsetCatalogIsNotAWildcard() {
		final Table before = table("ID", "A");
		final Table after = table("ID", "B");
		final ColumnRenameDeclaration otherCatalog = new ColumnRenameDeclaration("DB1", "PUBLIC", "CUSTOMERS", "A", "B",
				null);
		assertNull(ColumnRenameDeclarations.of(List.of(otherCatalog)).find(before, "A"));
		assertTrue(columns(before, after, explicit(otherCatalog)).getList(State.Modified).isEmpty());
	}

	@Test
	void declarationsNeedExplicit() {
		final Table before = table("A");
		final Table after = table("B");
		for (final ColumnRenameDetection mode : List.of(ColumnRenameDetection.NONE, ColumnRenameDetection.INFER)) {
			final EqualsHandler handler = explicit(rename("A", "B")).setColumnRenameDetection(mode);
			final ColumnRenameDeclarationException e = assertThrows(ColumnRenameDeclarationException.class,
					() -> before.diff(after, handler));
			assertTrue(e.getMessage().contains("EXPLICIT"), e.getMessage());
		}
	}

	@Test
	void duplicatesChainsAndSwapsAreRejected() {
		assertThrows(ColumnRenameDeclarationException.class,
				() -> ColumnRenameDeclarations.of(List.of(rename("A", "B"), rename("A", "C"))));
		assertThrows(ColumnRenameDeclarationException.class,
				() -> ColumnRenameDeclarations.of(List.of(rename("A", "C"), rename("B", "C"))));
		final ColumnRenameDeclarationException chain = assertThrows(ColumnRenameDeclarationException.class,
				() -> ColumnRenameDeclarations.of(List.of(rename("A", "B"), rename("B", "C"))));
		assertTrue(chain.getMessage().contains("Chained"), chain.getMessage());
		final ColumnRenameDeclarationException swap = assertThrows(ColumnRenameDeclarationException.class,
				() -> ColumnRenameDeclarations.of(List.of(rename("A", "B"), rename("B", "A"))));
		assertTrue(swap.getMessage().contains("Swapping"), swap.getMessage());
		assertThrows(ColumnRenameDeclarationException.class, () -> rename("A", "A"));
		assertThrows(ColumnRenameDeclarationException.class,
				() -> new ColumnRenameDeclaration(null, null, "T", "", "B", null));
		// The same column names in different tables are independent.
		ColumnRenameDeclarations
				.of(List.of(rename("A", "B"), new ColumnRenameDeclaration(null, "PUBLIC", "ORDERS", "A", "B", null)));
	}

	@Test
	void checkReportsAppliedAlreadyAppliedAndUnused() {
		final Table before = table("ID", "A", "Y");
		final Table after = table("ID", "B", "Y");
		final ColumnRenameDeclarations declarations = ColumnRenameDeclarations
				.of(List.of(rename("A", "B"), rename("X", "Y"), rename("P", "Q"),
						new ColumnRenameDeclaration(null, "PUBLIC", "MISSING", "A", "B", null)));
		final ColumnRenameDeclarations.Check check = declarations.check(before.getParent(), after.getParent());
		assertEquals(List.of(rename("A", "B")), check.applied());
		assertEquals(
				List.of(ColumnRenameDeclarations.RENAME_ALREADY_APPLIED, ColumnRenameDeclarations.RENAME_UNUSED,
						ColumnRenameDeclarations.RENAME_UNUSED),
				check.warnings().stream().map(ColumnRenameDeclarations.Warning::code).toList());
	}

	@Test
	void contradictionsAreErrors() {
		// from still exists after the change
		assertContradiction(table("A"), table("A", "B"), "still exists");
		// to already exists before the change
		assertContradiction(table("A", "B"), table("B"), "already exists");
		// from is dropped but to is missing: the rename would silently become a DROP
		assertContradiction(table("A", "C"), table("C"), "would become a DROP");
	}

	private static void assertContradiction(final Table before, final Table after, final String message) {
		final ColumnRenameDeclarations declarations = ColumnRenameDeclarations.of(List.of(rename("A", "B")));
		final ColumnRenameDeclarationException check = assertThrows(ColumnRenameDeclarationException.class,
				() -> declarations.check(before.getParent(), after.getParent()));
		assertTrue(check.getMessage().contains(message), check.getMessage());
		final ColumnRenameDeclarationException diff = assertThrows(ColumnRenameDeclarationException.class,
				() -> before.diff(after, explicit(rename("A", "B"))));
		assertTrue(diff.getMessage().contains(message), diff.getMessage());
	}

	@Test
	void reversedDeclarationsRenameBack() {
		final Table before = table("ID", "A");
		final Table after = table("ID", "B");
		final EqualsHandler handler = explicit(rename("A", "B"));
		handler.setColumnRenameDeclarations(handler.getColumnRenameDeclarations().reversed());
		final DbObjectDifferenceCollection diff = columns(after, before, handler);
		assertEquals("B", diff.getList(State.Modified).getFirst().getOriginal(Column.class).getName());
		assertEquals("A", diff.getList(State.Modified).getFirst().getTarget(Column.class).getName());
	}

	@Test
	void quotedAndDottedNamesAreMatchedExactly() {
		final Table before = table("ID", "Fax Number", "a.b");
		final Table after = table("ID", "fax", "a.c");
		final DbObjectDifferenceCollection diff = columns(before, after,
				explicit(rename("Fax Number", "fax"), rename("a.b", "a.c")));
		assertEquals(2, diff.getList(State.Modified).size());
		assertTrue(diff.getList(State.Added, State.Deleted).isEmpty());
	}
}
