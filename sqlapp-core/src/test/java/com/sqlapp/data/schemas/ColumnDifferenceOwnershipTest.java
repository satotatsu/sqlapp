package com.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;

class ColumnDifferenceOwnershipTest {
	private Table table() {
		Table table = new Table("t");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		table.getColumns().add(new Column("old").setDataType(DataType.INT).setRemarks("before"));
		return table;
	}
	private DbObjectDifferenceCollection columns(Table before, Table after) {
		return (DbObjectDifferenceCollection) before.diff(after).getProperties().get("columns");
	}
	private void assertUniqueOwnership(DbObjectDifferenceCollection diff) {
		Set<DbObject<?>> originals = Collections.newSetFromMap(new IdentityHashMap<>());
		Set<DbObject<?>> targets = Collections.newSetFromMap(new IdentityHashMap<>());
		for (var item : diff.getList()) {
			if (item.getOriginal() != null) assertTrue(originals.add(item.getOriginal()), "Original is consumed more than once");
			if (item.getTarget() != null) assertTrue(targets.add(item.getTarget()), "Target is consumed more than once");
		}
	}
	@Test void renameAndOtherChangesProduceOneModifiedPairInBothDirections() {
		Table before = table(), after = before.clone();
		after.getColumns().get("old").setName("new").setRemarks("after").setDataType(DataType.BIGINT);
		for (var diff : List.of(columns(before, after), columns(after, before))) {
			assertUniqueOwnership(diff);
			assertEquals(1, diff.getList(State.Modified).size());
			assertTrue(diff.getList(State.Added, State.Deleted).isEmpty());
			assertNotEquals(diff.getList(State.Modified).getFirst().getOriginal(Column.class).getName(),
					diff.getList(State.Modified).getFirst().getTarget(Column.class).getName());
		}
	}
	@Test void singleColumnRenameRetainsTheMatchedPair() {
		Table before = table(); before.getColumns().remove("id"); Table after = before.clone();
		after.getColumns().getFirst().setName("new").setRemarks("after");
		var diff = columns(before, after); assertUniqueOwnership(diff);
		assertEquals(1, diff.getList().size()); assertEquals(State.Modified, diff.getList().getFirst().getState());
	}
	@Test void genuineAdditionsAndDeletionsRemainDistinct() {
		Table before = table(), added = before.clone(); added.getColumns().add(new Column("extra").setDataType(DataType.BIGINT));
		var addition = columns(before, added); assertUniqueOwnership(addition);
		assertEquals(1, addition.getList(State.Added).size()); assertTrue(addition.getList(State.Deleted).isEmpty());
		var deletion = columns(added, before); assertUniqueOwnership(deletion);
		assertEquals(1, deletion.getList(State.Deleted).size()); assertTrue(deletion.getList(State.Added).isEmpty());
	}
	@Test void sameNameChangesDoNotDuplicateTheColumn() {
		Table before = table(), after = before.clone(); after.getColumns().get("old").setRemarks("after");
		var diff = columns(before, after); assertUniqueOwnership(diff);
		assertEquals(1, diff.getList(State.Modified).size()); assertTrue(diff.getList(State.Added, State.Deleted).isEmpty());
	}
	@Test void renameAtEveryPositionRetainsOnePairAndAllOtherColumns() {
		for (int position = 0; position < 3; position++) {
			Table before = new Table("t");
			for (int i = 0; i < 3; i++) before.getColumns().add(new Column("c" + i).setDataType(DataType.INT));
			Table after = before.clone(); after.getColumns().get(position).setName("renamed").setRemarks("changed");
			for (var diff : List.of(columns(before, after), columns(after, before))) {
				assertUniqueOwnership(diff); assertEquals(3, diff.getList().size());
				assertEquals(1, diff.getList(State.Modified).size()); assertTrue(diff.getList(State.Added, State.Deleted).isEmpty());
			}
		}
	}
	@Test void unequalUnmatchedBlocksFailRatherThanGuessWhichColumnToDrop() {
		Table before = table(), after = before.clone(); after.getColumns().get("old").setName("renamed").setRemarks("changed");
		after.getColumns().add(new Column("extra").setDataType(DataType.BIGINT));
		assertThrows(IllegalArgumentException.class, () -> columns(before, after));
	}
	@Test void multiplePossibleRenamePairsRequireSeparateChanges() {
		Table before = table(), after = before.clone();
		after.getColumns().getFirst().setName("first_new").setRemarks("changed");
		after.getColumns().get(1).setName("second_new").setRemarks("changed");
		assertThrows(IllegalArgumentException.class, () -> columns(before, after));
	}
}
