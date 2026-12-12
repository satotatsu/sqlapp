/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.firebird.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.firebird.DialectHolder;
import com.sqlapp.data.db.dialect.firebird.util.FirebirdSqlBuilder;
import com.sqlapp.data.schemas.CascadeRule;
import com.sqlapp.data.schemas.Column;

/** Catalog values that need Firebird-specific interpretation. */
class FirebirdCatalogValueTest {

	@Test
	void domainValueKeywordIsReplacedAsAWholeWordOnly() {
		assertEquals(
				"PRICE$ > 0 AND MAX_VALUE < 10 AND PRICE$ <> 'VALUE' AND \"VALUE\" IS NULL AND PRICE$ < 'it''s VALUE'",
				FirebirdUtils.replaceValueKeyword(
						"VALUE > 0 AND MAX_VALUE < 10 AND value <> 'VALUE' AND \"VALUE\" IS NULL AND VALUE < 'it''s VALUE'",
						"PRICE$"));
		assertEquals("(\"Mixed Name\" BETWEEN 1 AND 9)",
				FirebirdUtils.replaceValueKeyword("(VALUE BETWEEN 1 AND 9)", "\"Mixed Name\""));
	}

	@Test
	void restrictIsReadAsNoAction() {
		assertEquals(CascadeRule.None, FirebirdForeignKeyConstraintReader.rule("RESTRICT  "));
		assertEquals(CascadeRule.Cascade, FirebirdForeignKeyConstraintReader.rule("CASCADE"));
		assertEquals(CascadeRule.SetNull, FirebirdForeignKeyConstraintReader.rule("SET NULL"));
		assertNull(FirebirdForeignKeyConstraintReader.rule(null));
	}

	@Test
	void systemFlagFiltersKeepNullFlaggedUserObjects() throws IOException {
		for (String name : new String[] { "checkConstraints.sql", "indexes.sql", "indexes50.sql", "packageBodies.sql",
				"packages.sql", "procedures.sql", "procedures30.sql", "sequences.sql", "tables.sql", "tables21.sql",
				"tables30.sql", "triggers.sql", "uniqueConstraints.sql", "views.sql" }) {
			try (InputStream in = FirebirdCatalogValueTest.class.getResourceAsStream(name)) {
				final String sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
				assertTrue(sql.contains("COALESCE("), name);
				assertFalse(sql.replaceAll("--[^\\n]*", "")
						.matches("(?s).*(?<!\\()(\\w+\\.)?RDB\\$SYSTEM_FLAG\\s*=\\s*0.*"), name);
			}
		}
	}

	@Test
	void nextValueUsesTheSequenceIncrementFrom20() {
		assertEquals("SELECT NEXT VALUE FOR S FROM RDB$DATABASE",
				DialectHolder.defaultDialect20.getSequenceNextValString("S"));
		assertEquals("SELECT NEXT VALUE FOR S FROM RDB$DATABASE",
				DialectHolder.defaultDialect50.getSequenceNextValString("S"));
		assertTrue(DialectHolder.defaultDialect.getSequenceNextValString("S").startsWith("select gen_id(S"));
	}

	@Test
	void otherBlobSubtypesAreKeptAndRecreated() {
		final Column column = new Column("V");
		FirebirdUtils.setDbType(column, 261, -5, 8, 0, 0, 0);
		assertEquals(DataType.BLOB, column.getDataType());
		assertNull(column.getLength());
		assertEquals("-5", column.getSpecifics().get(FirebirdSqlBuilder.BLOB_SUB_TYPE));
		assertEquals("BLOB SUB_TYPE -5",
				DialectHolder.defaultDialect30.createSqlBuilder().addTypeDefinition(column).toString());
	}

	@Test
	void legacyAndUnknownTypesAreNotLeftUnset() {
		Column column = new Column("V");
		FirebirdUtils.setDbType(column, 40, 0, 20, 0, 0, 0);
		assertEquals(DataType.VARCHAR, column.getDataType());
		assertEquals("CSTRING", column.getDataTypeName());
		assertEquals(20L, column.getLength());
		column = new Column("V");
		FirebirdUtils.setDbType(column, 9, 0, 8, 0, 0, 0);
		assertEquals(DataType.OTHER, column.getDataType());
		assertEquals("QUAD", column.getDataTypeName());
		column = new Column("V");
		FirebirdUtils.setDbType(column, 99, 0, 8, 0, 0, 0);
		assertEquals(DataType.OTHER, column.getDataType());
		assertEquals("UNKNOWN FIELD_TYPE 99", column.getDataTypeName());
	}
}
