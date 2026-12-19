/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringWriter;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.schemas.CascadeRule;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ColumnRenameDeclaration;
import com.sqlapp.data.schemas.ColumnRenameDeclarations;
import com.sqlapp.data.schemas.DbCommonObject;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.View;
import com.sqlapp.jdbc.client.SchemaDeclarationResult.Code;

/**
 * Compiling Java schema declarations; no database is needed except in one test.
 */
class SchemaDeclarationTest {

	@DbTable(value = "dept", primaryKeyName = "pk_dept", remarks = "Departments")
	record Department(@DbId int id, @DbColumn(length = 30, nullable = DbNullability.NOT_NULL) String name) {
	}

	@DbTable(value = "emp", primaryKeyName = "pk_emp")
	@DbUnique(name = "uk_emp_code", properties = "code")
	@DbIndex(name = "ix_emp_name", properties = { "name", "deptId" })
	@DbForeignKey(name = "fk_emp_dept", properties = "deptId", references = Department.class, onDelete = CascadeRule.SetNull)
	record Employee(@DbId @DbGenerated(identity = true) Long id,
			@DbColumn(length = 10, nullable = DbNullability.NOT_NULL) String code, @DbColumn(length = 50) String name,
			Integer deptId, @DbColumn(length = 10, scale = 2) BigDecimal salary,
			@DbColumn(length = 10, defaultValue = "'NEW'") String status) {
	}

	/** The same table with nothing but names, and without most of the columns. */
	@DbTable("emp")
	record EmployeeNames(Long id, String name) {
	}

	@DbTable("emp")
	record WithoutStatus(@DbId @DbGenerated(identity = true) Long id,
			@DbColumn(length = 10, nullable = DbNullability.NOT_NULL) String code, @DbColumn(length = 50) String name,
			Integer deptId) {
	}

	private static SchemaDeclarationResult initial() {
		return SchemaDeclaration.builder().declare(Employee.class, Department.class).build().compile();
	}

	private static Table table(final DbCommonObject<?> candidate, final String name) {
		final Schema schema = candidate instanceof final Schema s ? s : ((Catalog) candidate).getSchemas().get(0);
		return schema.getTables().get(name);
	}

	private static List<Code> codes(final SchemaDeclarationResult result) {
		return result.notes().stream().map(SchemaDeclarationResult.Note::code).toList();
	}

	private static List<String> columns(final Table table) {
		return table.getColumns().stream().map(Column::getName).toList();
	}

	private static String xml(final DbCommonObject<?> object) {
		try {
			final StringWriter writer = new StringWriter();
			object.writeXml(writer);
			return writer.toString();
		} catch (final Exception e) {
			throw new AssertionError(e);
		}
	}

	private static List<String> errors(final SchemaDeclaration.Builder builder, final DbCommonObject<?> baseline,
			final ManagedScope scope) {
		return assertThrows(SchemaDeclarationException.class, () -> builder.build().compile(baseline, scope))
				.getErrors();
	}

	private static void assertError(final List<String> errors, final String... fragments) {
		assertTrue(errors.stream().anyMatch(e -> Arrays.stream(fragments).allMatch(e::contains)),
				() -> "No error with " + List.of(fragments) + " in " + errors);
	}

	@DbTable("t")
	@DbUnique(name = "uk_t", properties = { "name", "name" })
	record RepeatedProperty(@DbId int id, @DbColumn(length = 10) String name) {
	}

	@DbTable("t")
	record NullableKey(@DbId @DbColumn(nullable = DbNullability.NULLABLE) Integer id) {
	}

	@DbTable("t")
	record NullablePrimitive(@DbId int id, @DbColumn(nullable = DbNullability.NULLABLE) int count) {
	}

	@DbTable("t")
	record TypedLength(@DbId int id, @DbColumn(typeName = "varchar(50)") String name,
			@DbColumn(typeName = "numeric(10,2)") BigDecimal price) {
	}

	@Test
	void contradictoryOrRepeatedSettingsAreRejected() {
		assertError(errors(SchemaDeclaration.builder().declare(RepeatedProperty.class), null, ManagedScope.EMPTY),
				"uk_t", "twice");
		assertError(errors(SchemaDeclaration.builder().declare(NullableKey.class), null, ManagedScope.EMPTY), "id",
				"nullable");
		assertError(errors(SchemaDeclaration.builder().declare(NullablePrimitive.class), null, ManagedScope.EMPTY),
				"count", "primitive");
	}

	@Test
	void numbersInsideATypeNameAreKept() {
		final Table table = table(SchemaDeclaration.builder().declare(TypedLength.class).database("H2", 2, 4).build()
				.compile().candidate(), "t");
		assertEquals(50, table.getColumns().get("name").getLength().intValue());
		assertEquals(10, table.getColumns().get("price").getLength().intValue());
		assertEquals(2, table.getColumns().get("price").getScale().intValue());
	}

	@Test
	void createsCompleteTables() {
		final SchemaDeclarationResult result = initial();
		final Table emp = table(result.candidate(), "emp");
		assertEquals(List.of("id", "code", "name", "dept_id", "salary", "status"), columns(emp));
		final Column id = emp.getColumns().get("id");
		assertEquals(DataType.BIGINT, id.getDataType());
		assertTrue(id.isNotNull());
		assertTrue(id.isIdentity());
		final Column salary = emp.getColumns().get("salary");
		assertEquals(DataType.DECIMAL, salary.getDataType());
		assertEquals(10L, salary.getLength());
		assertEquals(2, salary.getScale());
		assertEquals("'NEW'", emp.getColumns().get("status").getDefaultValue());
		assertFalse(emp.getColumns().get("name").isNotNull());
		assertEquals("pk_emp", emp.getPrimaryKeyConstraint().getName());
		assertNotNull(emp.getIndexes().get("ix_emp_name"));
		final var key = emp.getConstraints().getForeignKeyConstraints().get(0);
		assertEquals("dept", key.getRelatedTable().getName());
		assertEquals(CascadeRule.SetNull, key.getDeleteRule());
		assertEquals("Departments", table(result.candidate(), "dept").getRemarks());
		assertEquals(List.of(), result.notes());
		assertEquals(List.of("dept", "emp"), result.managedScope().tables().stream().map(t -> t.name()).toList());
		assertEquals(List.of("pk_emp", "uk_emp_code", "fk_emp_dept"),
				result.managedScope().tables().get(1).constraints());
	}

	@Test
	void compilingItsOwnResultChangesNothing() {
		final SchemaDeclarationResult first = initial();
		final String before = xml(first.candidate());
		final SchemaDeclarationResult second = SchemaDeclaration.builder().declare(Employee.class, Department.class)
				.build().compile(first.candidate(), first.managedScope());
		assertEquals(before, xml(second.candidate()));
		assertEquals(before, xml(first.candidate()), "The baseline is not modified");
		assertEquals(first.managedScope(), second.managedScope());
		assertEquals(xml(initial().candidate()), before, "Compilation is deterministic");
	}

	@Test
	void unstatedAttributesAndUndeclaredObjectsArePreserved() {
		final SchemaDeclarationResult first = initial();
		table(first.candidate(), "emp").getColumns().get("name").setRemarks("kept");
		final Table other = new Table("other");
		other.getColumns().add(new Column("x").setDataType(DataType.INT));
		((Catalog) first.candidate()).getSchemas().get(0).getTables().add(other);
		final String before = xml(first.candidate());
		final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(EmployeeNames.class).build()
				.compile(first.candidate(), ManagedScope.EMPTY);
		assertEquals(before, xml(result.candidate()));
		assertEquals(List.of("id", "name"), result.managedScope().tables().get(0).columns());
		assertEquals(1, result.managedScope().tables().size());
	}

	@Test
	void removedPropertyIsKeptUntilDroppedExplicitly() {
		final SchemaDeclarationResult first = initial();
		final SchemaDeclarationResult kept = SchemaDeclaration.builder().declare(WithoutStatus.class, Department.class)
				.build().compile(first.candidate(), first.managedScope());
		assertNotNull(table(kept.candidate(), "emp").getColumns().get("status"));
		assertTrue(codes(kept).contains(Code.NO_LONGER_DECLARED));
		assertTrue(kept.managedScope().tables().get(1).columns().contains("status"));

		final SchemaDeclarationResult dropped = SchemaDeclaration.builder()
				.declare(WithoutStatus.class, Department.class).drop(SchemaDrop.column("emp", "status")).build()
				.compile(kept.candidate(), kept.managedScope());
		assertNull(table(dropped.candidate(), "emp").getColumns().get("status"));
		assertNotNull(table(dropped.candidate(), "emp").getColumns().get("salary"));
		assertFalse(dropped.managedScope().tables().get(1).columns().contains("status"));

		final SchemaDeclarationResult again = SchemaDeclaration.builder().declare(WithoutStatus.class, Department.class)
				.drop(SchemaDrop.column("emp", "status")).build().compile(dropped.candidate(), dropped.managedScope());
		assertTrue(codes(again).contains(Code.DROP_ALREADY_APPLIED));
	}

	@Test
	void completeScopeDropsOnlyManagedObjects() {
		final SchemaDeclarationResult first = initial();
		final Table emp = table(first.candidate(), "emp");
		emp.getColumns().add(new Column("by_hand").setDataType(DataType.INT));
		final SchemaDeclarationResult result = SchemaDeclaration.builder()
				.declare(WithoutStatus.class, Department.class).completeScope().build()
				.compile(first.candidate(), first.managedScope());
		assertEquals(List.of("id", "code", "name", "dept_id", "by_hand"), columns(table(result.candidate(), "emp")));
		assertNull(table(result.candidate(), "emp").getIndexes().get("ix_emp_name"));
		assertTrue(table(result.candidate(), "emp").getConstraints().getForeignKeyConstraints().isEmpty());

		final SchemaDeclarationResult noEmployee = SchemaDeclaration.builder().declare(Department.class).completeScope()
				.build().compile(first.candidate(), first.managedScope());
		assertNull(table(noEmployee.candidate(), "emp"));
		assertNotNull(table(noEmployee.candidate(), "dept"));
		assertEquals(1, noEmployee.managedScope().tables().size());
		assertFalse(codes(noEmployee).contains(Code.NO_LONGER_EXISTS));
	}

	@Test
	void unsafeDropsAreRejected() {
		final SchemaDeclarationResult first = initial();
		final DbCommonObject<?> baseline = first.candidate();
		final ManagedScope scope = first.managedScope();
		assertError(errors(SchemaDeclaration.builder().declare(Employee.class, Department.class)
				.drop(SchemaDrop.column("emp", "status")), baseline, scope), "still declared");
		assertError(errors(SchemaDeclaration.builder().declare(EmployeeNames.class).drop(SchemaDrop.table("dept")),
				baseline, scope), "Cannot drop table dept", "fk_emp_dept");
		assertError(errors(SchemaDeclaration.builder().declare(EmployeeNames.class).drop(SchemaDrop.table("dept")),
				baseline, ManagedScope.EMPTY), "not managed");
		assertError(
				errors(SchemaDeclaration.builder().declare(EmployeeNames.class).drop(SchemaDrop.column("emp", "code")),
						baseline, scope),
				"uk_emp_code");
		// The constraint and its column can go together, in any order.
		final SchemaDeclarationResult both = SchemaDeclaration.builder().declare(EmployeeNames.class)
				.drop(SchemaDrop.column("emp", "code"), SchemaDrop.constraint("emp", "uk_emp_code")).build()
				.compile(baseline, scope);
		assertNull(table(both.candidate(), "emp").getColumns().get("code"));
	}

	@DbTable("emp")
	record Renamed(Long id, @DbColumn(length = 80) String fullName) {
	}

	@Test
	void renameKeepsTheColumnAndItsReferences() {
		final SchemaDeclarationResult first = initial();
		final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(Renamed.class)
				.columnRenames(ColumnRenameDeclarations
						.of(List.of(new ColumnRenameDeclaration(null, null, "emp", "name", "full_name", null))))
				.build().compile(first.candidate(), first.managedScope());
		final Table emp = table(result.candidate(), "emp");
		assertEquals(List.of("id", "code", "full_name", "dept_id", "salary", "status"), columns(emp));
		assertEquals(80L, emp.getColumns().get("full_name").getLength());
		assertEquals("full_name", emp.getIndexes().get("ix_emp_name").getColumns().get(0).getName());
		final List<String> managed = result.managedScope().tables().get(1).columns();
		assertTrue(managed.contains("full_name"));
		assertFalse(managed.contains("name"));
		// Without the declaration it is a new column, and the old one is kept.
		final SchemaDeclarationResult added = SchemaDeclaration.builder().declare(Renamed.class).build()
				.compile(first.candidate(), first.managedScope());
		assertNotNull(table(added.candidate(), "emp").getColumns().get("name"));
		assertNotNull(table(added.candidate(), "emp").getColumns().get("full_name"));
	}

	record Event(@DbId int id, @DbColumn(scale = 3) LocalDateTime at,
			@DbColumn(typeName = "timestamptz", scale = 0) java.time.OffsetDateTime sent) {
	}

	record WrongDigits(@DbId int id, @DbColumn(length = 3, scale = 6) LocalDateTime at) {
	}

	@Test
	void fractionalSecondsDigitsReachTheDdl() {
		final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(Event.class)
				.database("PostgreSQL", 17, 0).build().compile();
		final Table event = table(result.candidate(), "event");
		final String sql = event.getDialect().createSqlFactoryRegistry()
				.createSql(event, com.sqlapp.data.db.sql.SqlType.CREATE).get(0).getSqlText().toUpperCase();
		assertTrue(sql.contains("AT TIMESTAMP(3)"), sql);
		assertTrue(sql.contains("SENT TIMESTAMP(0) WITH TIME ZONE"), sql);
		assertError(errors(SchemaDeclaration.builder().declare(WrongDigits.class), null, ManagedScope.EMPTY), ".at",
				"different fractional seconds digits");
	}

	record Incomplete(@DbId int id, String name, BigDecimal amount, LocalDateTime at, byte[] data,
			@DbGenerated Long number) {
	}

	@Test
	void missingInformationIsReportedTogetherAndNeverGuessed() {
		final List<String> errors = errors(SchemaDeclaration.builder().declare(Incomplete.class), null,
				ManagedScope.EMPTY);
		assertError(errors, ".name", "length", "VARCHAR");
		assertError(errors, ".amount", "length and scale");
		assertError(errors, ".at", "scale");
		assertError(errors, ".data", "no column type");
		assertError(errors, ".number", "nothing generates it");
		assertEquals(5, errors.size(), errors.toString());
	}

	@Test
	void supplementCompletesAndConflicts() {
		final Table supplement = new Table("incomplete");
		supplement.getColumns().add(new Column("name").setLength(40).setCheck("name <> ''"));
		supplement.getColumns().add(new Column("amount").setLength(12).setScale(3));
		supplement.getColumns().add(new Column("at").setScale(6));
		supplement.getColumns().add(new Column("data").setDataType(DataType.BLOB));
		supplement.getColumns().add(new Column("number").setDefaultValue("NEXT VALUE FOR seq_number"));
		supplement.getColumns().add(new Column("by_supplement").setDataType(DataType.INT));
		final Schema schema = new Schema();
		schema.getTables().add(supplement);
		schema.getViews().add(new View("v_incomplete"));
		final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(Incomplete.class).supplement(schema)
				.build().compile();
		final Table table = table(result.candidate(), "incomplete");
		assertEquals(40L, table.getColumns().get("name").getLength());
		assertEquals("name <> ''", table.getColumns().get("name").getCheck());
		assertEquals(DataType.VARCHAR, table.getColumns().get("name").getDataType());
		assertEquals(DataType.BLOB, table.getColumns().get("data").getDataType());
		assertNotNull(table.getColumns().get("by_supplement"));
		assertEquals(1, ((Catalog) result.candidate()).getSchemas().get(0).getViews().size());

		final Table conflict = new Table("dept");
		conflict.getColumns().add(new Column("name").setLength(99));
		final Schema conflicts = new Schema();
		conflicts.getTables().add(conflict);
		assertError(errors(SchemaDeclaration.builder().declare(Department.class).supplement(conflicts), null,
				ManagedScope.EMPTY), "Conflict on dept.name", "30", "99");
	}

	@DbTable("emp")
	record Retyped(Long id, @DbColumn(type = DataType.NVARCHAR, length = 60) String name,
			@DbColumn(noDefault = true) String status) {
	}

	@DbTable("emp")
	record RetypedWithoutLength(Long id, @DbColumn(type = DataType.NVARCHAR) String name) {
	}

	@Test
	void statedTypeReplacesTheWholeOldType() {
		final SchemaDeclarationResult first = initial();
		table(first.candidate(), "emp").getColumns().get("name").setOctetLength(200);
		final Table emp = table(SchemaDeclaration.builder().declare(Retyped.class).build()
				.compile(first.candidate(), first.managedScope()).candidate(), "emp");
		assertEquals(DataType.NVARCHAR, emp.getColumns().get("name").getDataType());
		assertEquals(60L, emp.getColumns().get("name").getLength());
		assertNull(emp.getColumns().get("name").getOctetLength());
		assertNull(emp.getColumns().get("status").getDefaultValue());
		assertError(errors(SchemaDeclaration.builder().declare(RetypedWithoutLength.class), first.candidate(),
				first.managedScope()), ".name", "needs length");
	}

	@DbTable("emp")
	@DbUnique(name = "uk_other", properties = "code")
	@DbForeignKey(name = "fk_x", properties = "name", references = Department.class)
	record Wrong(@DbId Long id, @DbColumn(length = 10) String code, @DbColumn(length = 50) String name) {
	}

	@Test
	void invalidKeysAreRejected() {
		final SchemaDeclarationResult first = initial();
		assertError(errors(SchemaDeclaration.builder().declare(Wrong.class, Department.class), first.candidate(),
				first.managedScope()), "already has the unique constraint uk_emp_code");
		assertError(
				errors(SchemaDeclaration.builder().declare(Wrong.class, Department.class), null, ManagedScope.EMPTY),
				"fk_x", "VARCHAR", "INT");
		assertError(errors(SchemaDeclaration.builder().declare(Employee.class), null, ManagedScope.EMPTY),
				"fk_emp_dept", "not declared");
		assertError(errors(SchemaDeclaration.builder().declare(Employee.class, WithoutStatus.class), null,
				ManagedScope.EMPTY), "same table");
	}

	@Test
	void schemaIsNeverGuessed() {
		final Catalog baseline = new Catalog();
		baseline.getSchemas().add(new Schema("a"));
		baseline.getSchemas().add(new Schema("b"));
		assertError(errors(SchemaDeclaration.builder().declare(Department.class), baseline, ManagedScope.EMPTY),
				"several schemas", "[a, b]");
		final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(Department.class).defaultSchema("B")
				.build().compile(baseline, ManagedScope.EMPTY);
		assertEquals("b", result.managedScope().tables().get(0).schema());
		assertEquals(2, ((Catalog) result.candidate()).getSchemas().size());
		final Schema single = new Schema("a");
		assertTrue(SchemaDeclaration.builder().declare(Department.class).build().compile(single, ManagedScope.EMPTY)
				.candidate() instanceof Schema);
	}

	record Document(@DbId int id, @DbColumn(typeName = "jsonb") String body) {
	}

	@Test
	void typeNameIsResolvedByTheDialect() {
		assertError(errors(SchemaDeclaration.builder().declare(Document.class), null, ManagedScope.EMPTY), "jsonb",
				"needs a database");
		final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(Document.class)
				.database("PostgreSQL", 17, 0).nameCase(SchemaDeclaration.NameCase.UPPER).build().compile();
		final Table table = table(result.candidate(), "DOCUMENT");
		assertEquals(DataType.JSONB, table.getColumns().get("BODY").getDataType());
		assertEquals("PostgreSQL", ((Catalog) result.candidate()).getProductName());
		assertError(errors(SchemaDeclaration.builder().declare(Document.class).database("nosuchdb", 1, 0), null,
				ManagedScope.EMPTY), "No dialect");
	}

	@Test
	void candidateCreatesTablesThatTheClientUses() throws Exception {
		final TestDatabase database = TestDatabase.h2();
		try {
			final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(Department.class, Employee.class)
					.database("H2", 2, 3).build().compile();
			final Catalog catalog = (Catalog) result.candidate();
			WriteFixture.create(database, DialectResolver.getInstance().getDialect("H2", 2, 3), catalog);
			final SqlappJdbcClient client = SqlappJdbcClient.builder(database).schema(catalog)
					.register(Department.class, Employee.class).build();
			client.insert(new Department(1, "Sales"));
			client.insert(new Employee(null, "E1", "Ann", 1, new BigDecimal("12.50"), "OK"));
			assertEquals(new Employee(1L, "E1", "Ann", 1, new BigDecimal("12.50"), "OK"),
					client.sql("select * from \"emp\"").query(Employee.class).single());
		} finally {
			database.shutdown();
		}
	}

	@Test
	void dropNeedsConsistentArguments() {
		assertThrows(IllegalArgumentException.class, () -> new SchemaDrop(null, null, "t", SchemaDrop.Kind.TABLE, "x"));
		assertSame(SchemaDrop.Kind.INDEX, SchemaDrop.index("t", "i").inSchema("s").kind());
	}

	@Test
	void identityColumnOnPostgres96KeepsBigserialWithoutGeneratedByDefault() {
		final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(Department.class, Employee.class)
				.database("PostgreSQL", 9, 6).build().compile();
		final Table emp = table(result.candidate(), "emp");
		assertNull(emp.getColumns().get("id").getIdentityGenerationType());
		final String ddl = DialectResolver.getInstance().getDialect("PostgreSQL", 9, 6).createSqlFactoryRegistry()
				.createSql(emp, com.sqlapp.data.db.sql.SqlType.CREATE).get(0).getSqlText();
		assertTrue(ddl.toLowerCase(java.util.Locale.ROOT).contains("bigserial"), ddl);
		assertFalse(ddl.toUpperCase(java.util.Locale.ROOT).contains("GENERATED BY DEFAULT AS IDENTITY"), ddl);
	}
}
