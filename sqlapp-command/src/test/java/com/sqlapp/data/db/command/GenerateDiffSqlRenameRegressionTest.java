package com.sqlapp.data.db.command;

import static org.junit.jupiter.api.Assertions.*;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.*;

class GenerateDiffSqlRenameRegressionTest {
	private Table table() {
		Table table = new Table("t").setSchemaName("app")
				.setDialect(com.sqlapp.data.db.dialect.mysql.DialectHolder.mysql800Dialect);
		for (String name : new String[] { "id", "old", "tail" })
			table.getColumns().add(new Column(name).setDataType(DataType.INT));
		return table;
	}

	private static DefaultSchemaEqualsHandler infer() {
		return new DefaultSchemaEqualsHandler().setColumnRenameDetection(ColumnRenameDetection.INFER);
	}

	@Test
	void defaultGeneratesDropAndAddInsteadOfAGuessedRename() {
		Table before = table(), after = before.clone();
		after.getColumns().get("old").setName("new").setRemarks("changed");
		GenerateDiffSqlCommand command = new GenerateDiffSqlCommand();
		command.setOriginal(before);
		command.setTarget(after);
		command.setSqlFactoryRegistry(before.getDialect().createSqlFactoryRegistry());
		command.run();
		String sql = command.getSqlOperations().stream().map(op -> op.getSqlText())
				.collect(java.util.stream.Collectors.joining("\n")).toUpperCase(Locale.ROOT);
		assertTrue(sql.contains("DROP"), sql);
		assertTrue(sql.contains("ADD"), sql);
		assertFalse(sql.contains("RENAME"), sql);
	}

	@Test
	void commandAndSwapGenerateRenameWithoutDeletingTheColumn() {
		Table before = table(), after = before.clone();
		after.getColumns().get("old").setName("new").setRemarks("changed");
		GenerateDiffSqlCommand command = new GenerateDiffSqlCommand();
		command.setEqualsHandler(infer());
		command.setOriginal(before);
		command.setTarget(after);
		command.setSqlFactoryRegistry(before.getDialect().createSqlFactoryRegistry());
		for (int direction = 0; direction < 2; direction++) {
			command.run();
			assertFalse(command.getSqlOperations().isEmpty());
			String sql = command.getSqlOperations().stream().map(op -> op.getSqlText())
					.collect(java.util.stream.Collectors.joining("\n")).toUpperCase(Locale.ROOT);
			assertFalse(sql.contains("DROP COLUMN"), sql);
			assertFalse(sql.contains("ADD COLUMN"), sql);
			assertTrue(sql.contains("OLD"), sql);
			assertTrue(sql.contains("NEW"), sql);
			command.swap();
		}
	}

	@Test
	void ambiguousChangesFailBeforeReturningDestructiveOperations() {
		Table before = table();
		before.getColumns().remove("tail");
		Table after = before.clone();
		after.getColumns().get("old").setName("new").setRemarks("changed");
		after.getColumns().add(new Column("extra").setDataType(DataType.BIGINT));
		GenerateDiffSqlCommand command = new GenerateDiffSqlCommand();
		command.setEqualsHandler(infer());
		command.setOriginal(before);
		command.setTarget(after);
		command.setSqlFactoryRegistry(before.getDialect().createSqlFactoryRegistry());
		var failure = assertThrows(IllegalArgumentException.class, command::run);
		assertTrue(failure.getMessage().contains("Ambiguous column changes"));
		assertTrue(command.getSqlOperations().isEmpty());
	}
}
