/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.sqlserver;

import static org.junit.jupiter.api.Assertions.*;

import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.CharacterLengthSupport;
import com.sqlapp.data.db.dialect.CharacterLengths;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.sqlserver.resolver.SqlServerDialectResolver;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.CharacterSemantics;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

/**
 * Character-counted lengths from Oracle become national types on SQL Server.
 */
class SqlServerCharacterLengthTest {
	private final Dialect dialect = SqlServerDialectResolver.instance.getDialect(16, 0);

	/** An Oracle schema read with NLS_LENGTH_SEMANTICS=CHAR. */
	private static Table oracleTable() {
		final Schema schema = new Schema("APP").setCharacterSemantics(CharacterSemantics.Char);
		final Table table = new Table("T");
		schema.getTables().add(table);
		table.getColumns().add(new Column("NAME").setDataType(DataType.VARCHAR).setLength(10));
		table.getColumns().add(new Column("CODE").setDataType(DataType.CHAR).setLength(3));
		table.getColumns().add(new Column("NOTE").setDataType(DataType.VARCHAR).setLength(5000));
		table.getColumns().add(new Column("FIXED").setDataType(DataType.CHAR).setLength(5000));
		table.getColumns().add(new Column("ASCII").setDataType(DataType.VARCHAR).setLength(10)
				.setCharacterSemantics(CharacterSemantics.Byte));
		return table;
	}

	private String create(final Table table) {
		return dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).stream()
				.map(SqlOperation::getSqlText).collect(Collectors.joining("\n"));
	}

	@Test
	void sqlServerKeepsCharacterLengthsWithNationalTypes() {
		assertEquals(CharacterLengthSupport.NATIONAL_TYPES, dialect.getCharacterLengthSupport(DataType.VARCHAR));
		final String sql = create(oracleTable());
		assertTrue(sql.contains("NAME NVARCHAR(10)"), sql);
		assertTrue(sql.contains("CODE NCHAR(3)"), sql);
		// NVARCHAR and NCHAR hold at most 4000 characters.
		assertTrue(sql.contains("NOTE NVARCHAR(MAX)"), sql);
		assertTrue(sql.contains("FIXED NVARCHAR(MAX)"), sql);
		assertTrue(sql.contains("ASCII VARCHAR(10)"), sql);
	}

	@Test
	void sqlServerOwnColumnsAreUnchanged() {
		final Table table = new Table("T");
		table.getColumns().add(new Column("NAME").setDataType(DataType.VARCHAR).setLength(10));
		assertTrue(create(table).contains("NAME VARCHAR(10)"));
	}

	@Test
	void conversionReportsTheNationalType() {
		final Column column = oracleTable().getColumns().get("CODE");
		final var result = CharacterLengths.convert(column, null, dialect);
		assertEquals(CharacterLengths.Treatment.NATIONAL_TYPE, result.treatment());
		assertEquals(DataType.NCHAR, column.getDataType());
		assertEquals("CHAR(3 CHAR)", result.sourceType());
		assertEquals("NCHAR(3)", result.targetType());
		assertTrue(result.message().contains("CHAR(3 CHAR) is created as NCHAR(3)"), result.message());
		final Column fixed = oracleTable().getColumns().get("FIXED");
		final var wide = CharacterLengths.convert(fixed, null, dialect);
		assertEquals(DataType.NVARCHAR, fixed.getDataType());
		assertEquals("NVARCHAR(MAX)", wide.targetType());
		assertTrue(wide.message().contains("no longer padded"), wide.message());
	}

	@Test
	void sameProductSourceIsNotConverted() {
		final Column column = oracleTable().getColumns().get("NAME");
		assertEquals(CharacterLengths.Treatment.UNCHANGED,
				CharacterLengths.convert(column, dialect, dialect).treatment());
		assertEquals(DataType.VARCHAR, column.getDataType());
	}

	@Test
	void db2CodeUnitsCountCharacters() {
		final Column column = new Column("NAME").setDataType(DataType.VARCHAR).setLength(10)
				.setStringUnits("CODEUNITS32");
		assertEquals("NVARCHAR(10)", dialect.createSqlBuilder().addTypeDefinition(column).toString());
		column.setStringUnits("OCTETS");
		assertEquals("VARCHAR(10)", dialect.createSqlBuilder().addTypeDefinition(column).toString());
	}

	@Test
	void columnMigrationWarnsAboutTheNationalType() {
		final Column source = oracleTable().getColumns().get("NAME");
		final var result = com.sqlapp.data.db.dialect.ColumnMigration.convert(source, null, dialect);
		final Column candidate = result.requireComplete();
		assertEquals(DataType.NVARCHAR, candidate.getDataType());
		assertEquals(DataType.VARCHAR, source.getDataType());
		assertTrue(result.diagnostics().stream().anyMatch(
				d -> com.sqlapp.data.db.dialect.ColumnMigration.CHARACTER_LENGTH_NATIONAL_TYPE.equals(d.code())),
				result.diagnostics().toString());
	}

	@Test
	void longNationalCharStaysNational() {
		final Column column = new Column("C").setDataType(DataType.NCHAR).setLength(5000);
		assertEquals("NVARCHAR(MAX)", dialect.createSqlBuilder().addTypeDefinition(column).toString());
		assertEquals("NTEXT", DialectHolder.defaultDialect2000.createSqlBuilder().addTypeDefinition(column).toString());
		column.setLength(4000);
		assertEquals("NCHAR(4000)", dialect.createSqlBuilder().addTypeDefinition(column).toString());
		// A long CHAR is still CHAR: SQL Server CHAR holds 8000 bytes.
		assertEquals("CHAR(5000)", dialect.createSqlBuilder()
				.addTypeDefinition(new Column("D").setDataType(DataType.CHAR).setLength(5000)).toString());
	}
}
