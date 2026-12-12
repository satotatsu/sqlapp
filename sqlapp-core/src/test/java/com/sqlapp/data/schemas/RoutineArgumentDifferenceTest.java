package com.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;

class RoutineArgumentDifferenceTest {
	@Test
	void signatureReplacementCanRemoveAndRenameArgumentsTogether() {
		var dialect = new Dialect(() -> null) {
		};
		var before = new Function("f");
		before.setDialect(dialect);
		before.getArguments().add(new NamedArgument("x"));
		before.getArguments().add(new NamedArgument("y"));
		var after = before.clone();
		after.getArguments().clear();
		after.getArguments().add(new NamedArgument("z"));
		var diff = before.diff(after, new DefaultSchemaEqualsHandler());
		assertEquals(State.Modified, diff.getState());
		var arguments = (DbObjectDifferenceCollection) diff.toDifference().getChangedProperties(dialect)
				.get("arguments");
		assertEquals(2, arguments.getList(State.Deleted).size());
		assertEquals(1, arguments.getList(State.Added).size());
		assertEquals(2, before.getArguments().size());
		assertEquals("z", after.getArguments().getFirst().getName());
	}

	@Test
	void tableColumnAmbiguityStillFailsClosed() {
		var before = new Table("t");
		before.getColumns().add(new Column("x").setDataType(DataType.INT));
		before.getColumns().add(new Column("y").setDataType(DataType.INT));
		var after = before.clone();
		after.getColumns().clear();
		after.getColumns().add(new Column("z").setDataType(DataType.VARCHAR));
		assertThrows(IllegalArgumentException.class, () -> before.diff(after,
				new DefaultSchemaEqualsHandler().setColumnRenameDetection(ColumnRenameDetection.INFER)));
	}
}
