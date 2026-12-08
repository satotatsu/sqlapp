package com.sqlapp.data.db.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

class SqlOperationTest {
	@Test
	void defaultsMissingAndBlankTerminatorsAndSeparatesStatements() {
		for (String terminator : new String[] { null, "", "  " }) {
			SqlOperation table = new SqlOperation("CREATE TABLE T (ID INT)", SqlType.CREATE);
			SqlOperation index = new SqlOperation("CREATE INDEX IX_T ON T (ID)", SqlType.CREATE);
			table.setTerminator(terminator);
			index.setTerminator(terminator);
			assertEquals("CREATE TABLE T (ID INT)\n;\nCREATE INDEX IX_T ON T (ID)\n;\n",
					SqlOperation.toText(List.of(table, index)));
		}
	}

	@Test
	void preservesExplicitTerminatorsCommentsAndEmptyLines() {
		SqlOperation procedure = new SqlOperation("BEGIN NULL; END; -- trailing comment", SqlType.CREATE);
		procedure.setTerminator("/");
		SqlOperation table = new SqlOperation("CREATE TABLE T (ID INT)", SqlType.CREATE);
		table.setTerminator("@");
		assertEquals("-- heading\nBEGIN NULL; END; -- trailing comment\n/\n\nCREATE TABLE T (ID INT)\n@\n",
				SqlOperation.toText(List.of(new SqlOperation("-- heading", SqlType.COMMENT), procedure,
						SqlOperation.EMPTY_LINE_OPERATION, table)));
	}

	@Test
	void preservesSingleStatementAndEmptyOutput() {
		assertEquals("CREATE TABLE T (ID INT)\n",
				SqlOperation.toText(List.of(new SqlOperation("CREATE TABLE T (ID INT)", SqlType.CREATE))));
		assertEquals("", SqlOperation.toText(List.of()));
	}
}
