package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.db.dialect.databricks.util.*;

class DatabricksAnalyticalSchemaTest {
	private final Databricks dialect = DialectHolder.databricks14_1;

	private Table table() {
		Table table = new Table("items");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		return table;
	}

	private String create(Table table) {
		return dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).getFirst().getSqlText();
	}

	@Test
	void nestedTypesRetainNamesNullabilityAndNativeText() {
		String nativeType = "STRUCT<`Mixed``Name`:ARRAY<MAP<STRING,DECIMAL(10,2)>> NOT NULL>";
		var structure = DatabricksTypes.structure(nativeType);
		assertEquals("Mixed`Name", structure.fields().getFirst().name());
		assertEquals(Boolean.FALSE, structure.fields().getFirst().nullable());
		assertEquals(TypeStructure.Kind.MAP, structure.fields().getFirst().type().elementType().kind());
		assertEquals(structure, DatabricksTypes.structure(DatabricksTypes.render(structure)));
		Table table = table();
		Column nested = new Column("payload");
		assertTrue(dialect.setDbType(nativeType, null, null, nested));
		nested.setTypeStructure(structure);
		table.getColumns().add(nested);
		assertTrue(create(table).contains(nativeType));
		nested.setDataTypeName(null);
		assertTrue(create(table).contains("STRUCT<`Mixed``Name`:ARRAY<MAP<STRING,DECIMAL(10,2)>> NOT NULL>"));
		nested.setDataTypeName("INT");
		nested.setTypeStructure(structure);
		// Exercise the renderer before collection validation normalizes scalar type
		// changes.
		assertThrows(IllegalArgumentException.class, () -> dialect.createSqlBuilder().definition(nested, false));
		assertThrows(UnsupportedOperationException.class,
				() -> DatabricksTypes.render(TypeStructure.array(TypeStructure.scalar("INT"), 2)));
	}

	@Test
	void enforcesOnlyCheckConstraints() {
		Table table = table();
		UniqueConstraint key = new UniqueConstraint("pk", true);
		key.addColumn("id");
		key.setEnforced(false);
		table.getConstraints().add(key);
		assertTrue(create(table).contains("NOT ENFORCED"));
		key.setEnforced(null);
		key.getSpecifics().put("databricks.enforced", "true");
		assertThrows(UnsupportedOperationException.class, () -> create(table));
		key.getSpecifics().clear();
		key.setEnforced(true);
		assertThrows(UnsupportedOperationException.class, () -> create(table));
		table.getConstraints().clear();
		CheckConstraint check = new CheckConstraint("ck", "id > 0");
		check.setEnforced(false);
		table.getConstraints().add(check);
		assertThrows(UnsupportedOperationException.class, () -> create(table));
		check.setEnforced(true);
		assertDoesNotThrow(() -> create(table));
	}

	@Test
	void explicitStorageRequiresConsistentManagementAndLocation() {
		Table table = table().setStorageManagement("EXTERNAL").setTableFormat("DELTA")
				.setStorageLocation("s3://bucket/a'b");
		String sql = create(table);
		assertTrue(sql.contains("USING DELTA"), sql);
		assertTrue(sql.contains("LOCATION 's3://bucket/a"), sql);
		table.setStorageLocation(null);
		assertThrows(IllegalArgumentException.class, () -> create(table));
		table.setStorageManagement("MANAGED").setStorageLocation("s3://bucket/path");
		assertThrows(IllegalArgumentException.class, () -> create(table));
		table.setStorageManagement("EXTERNAL");
		table.getSpecifics().put("databricks.table_type", "MANAGED");
		assertThrows(IllegalArgumentException.class, () -> create(table));
	}

	@Test
	void locationComesFromTopLevelClauseAndStorageAlterFails() {
		Table table = table();
		table.setDefinition(
				"CREATE TABLE items(id INT COMMENT 'LOCATION fake') USING DELTA LOCATION 's3://bucket/a''b' TBLPROPERTIES ('location'='ignored')");
		DatabricksDdlParser.enrich(table);
		assertEquals("s3://bucket/a'b", table.getStorageLocation());
		table.setDefinition((String) null);
		Table changed = table.clone().setStorageLocation("s3://other");
		assertThrows(UnsupportedOperationException.class,
				() -> dialect.createSqlFactoryRegistry().createSql(table.diff(changed), SqlType.ALTER));
	}
}
