/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.transfer;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.schemas.CharacterSemantics;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

class TransferCharacterLengthsTest {

	private static Dialect dialect(final String product, final int major) {
		return DialectResolver.getInstance().getDialect(product, major, 0);
	}

	/** An Oracle schema read with NLS_LENGTH_SEMANTICS=CHAR. */
	private static Table oracleTable() {
		final Schema schema = new Schema("APP").setProductName("Oracle").setCharacterSemantics(CharacterSemantics.Char);
		final Table table = new Table("T");
		schema.getTables().add(table);
		table.getColumns().add(new Column("NAME").setDataType(DataType.VARCHAR).setLength(10));
		table.getColumns().add(new Column("CODE").setDataType(DataType.CHAR).setLength(3)
				.setCharacterSemantics(CharacterSemantics.Byte));
		table.getColumns().add(new Column("ID").setDataType(DataType.INT));
		return table;
	}

	private static List<String> apply(final Dialect source, final Dialect target, final Table sourceTable,
			final Map<String, Table> targets, final TransferJobConfiguration.CompatibilityPolicy policy) {
		final var warnings = new ArrayList<String>();
		TransferCharacterLengths.apply(source, target,
				List.of(new TransferSchemaPreparation.Selection("t", sourceTable, sourceTable)), targets, policy,
				warnings);
		return warnings;
	}

	@Test
	void oracleCharLengthsBecomeNationalTypesOnSqlServer() {
		final Table source = oracleTable();
		// The planned table is a detached copy that no longer inherits the schema
		// semantics.
		final Table planned = source.clone();
		final var targets = new LinkedHashMap<String, Table>(Map.of("T", planned));
		final var warnings = apply(dialect("Oracle", 19), dialect("Microsoft SQL Server", 16), source, targets,
				TransferJobConfiguration.CompatibilityPolicy.WARN);
		assertEquals(DataType.NVARCHAR, planned.getColumns().get("NAME").getDataType());
		assertEquals(DataType.CHAR, planned.getColumns().get("CODE").getDataType());
		assertEquals(1, warnings.size(), warnings.toString());
		assertTrue(warnings.getFirst().startsWith(TransferSchemaChangeChecks.CHARACTER_LENGTH), warnings.toString());
		assertTrue(warnings.getFirst().contains("column NAME: VARCHAR(10 CHAR) is created as NVARCHAR(10)"),
				warnings.toString());
	}

	@Test
	void strictPolicyRejectsTheChange() {
		final Table source = oracleTable();
		final var targets = new LinkedHashMap<String, Table>(Map.of("T", source.clone()));
		assertThrows(TransferSchemaPreparation.ValidationException.class,
				() -> apply(dialect("Oracle", 19), dialect("Microsoft SQL Server", 16), source, targets,
						TransferJobConfiguration.CompatibilityPolicy.ERROR));
	}

	@Test
	void postgresLengthsGetCharSemanticsOnOracleWithoutWarning() {
		final Schema schema = new Schema("public").setProductName("PostgreSQL");
		final Table source = new Table("T");
		schema.getTables().add(source);
		source.getColumns().add(new Column("NAME").setDataType(DataType.VARCHAR).setLength(10));
		final Table planned = source.clone();
		final var oracle = dialect("Oracle", 19);
		final var warnings = apply(dialect("PostgreSQL", 16), oracle, source, new LinkedHashMap<>(Map.of("T", planned)),
				TransferJobConfiguration.CompatibilityPolicy.ERROR);
		assertTrue(warnings.isEmpty(), warnings.toString());
		assertEquals("VARCHAR2(10 CHAR)",
				oracle.createSqlBuilder().addTypeDefinition(planned.getColumns().get("NAME")).toString());
	}

	@Test
	void characterCountingTargetsAndSameProductAreUnchanged() {
		final Table source = oracleTable();
		final Table planned = source.clone();
		assertTrue(apply(dialect("Oracle", 19), dialect("PostgreSQL", 16), source,
				new LinkedHashMap<>(Map.of("T", planned)), TransferJobConfiguration.CompatibilityPolicy.ERROR)
				.isEmpty());
		assertEquals(DataType.VARCHAR, planned.getColumns().get("NAME").getDataType());
		final Table same = source.clone();
		assertTrue(apply(dialect("Oracle", 19), dialect("Oracle", 19), source, new LinkedHashMap<>(Map.of("T", same)),
				TransferJobConfiguration.CompatibilityPolicy.ERROR).isEmpty());
		assertEquals(DataType.VARCHAR, same.getColumns().get("NAME").getDataType());
	}

	@Test
	void differenceKeepsTheUnitOfAnExistingNationalColumn() {
		final Table existing = new Table("T");
		existing.getColumns().add(new Column("NAME").setDataType(DataType.NVARCHAR).setLength(10));
		final Table planned = new Table("T");
		planned.getColumns().add(new Column("NAME").setDataType(DataType.NVARCHAR).setLength(10)
				.setCharacterSemantics(CharacterSemantics.Char));
		TransferSchemaDifferencePreparation.keepTargetDetails(existing, planned, dialect("Microsoft SQL Server", 16));
		assertNull(planned.getColumns().get("NAME").getCharacterSemantics());
		assertTrue(existing.getColumns().get("NAME").equals(planned.getColumns().get("NAME"),
				new com.sqlapp.data.schemas.DefaultSchemaEqualsHandler()));
	}
}
