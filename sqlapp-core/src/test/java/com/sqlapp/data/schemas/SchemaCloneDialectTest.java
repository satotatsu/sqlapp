package com.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;

class SchemaCloneDialectTest {
	@Test
	void schemaInheritsCatalogDialectUnlessExplicitlyOverridden() {
		var inherited = new Dialect(() -> null) {
		};
		var explicit = new Dialect(() -> null) {
		};
		var catalog = new Catalog("c").setDialect(inherited);
		var schema = new Schema("s");
		schema.getDialect();
		catalog.getSchemas().add(schema);
		assertSame(inherited, schema.getDialect());
		schema.setDialect(explicit);
		assertSame(explicit, schema.getDialect());
	}

	@Test
	void schemaCloneUsesSourceDialectBeforeNativeColumnValidation() {
		var dialect = new Dialect(() -> null) {
			@Override
			public String normalizeDataTypeName(String name) {
				return name;
			}
		};
		var schema = new Schema("s").setDialect(dialect);
		var table = new Table("t");
		schema.getTables().add(table);
		var column = new Column("c").setDataType(DataType.OTHER);
		SchemaProperties.DATA_TYPE_NAME.setValue(column, "NativeCaseSensitive");
		table.getColumns().add(column);
		var clone = schema.clone();
		assertSame(dialect, clone.getDialect());
		assertSame(dialect, clone.getTables().getFirst().getColumns().getFirst().getDialect());
		assertEquals("NativeCaseSensitive", clone.getTables().getFirst().getColumns().getFirst().getDataTypeName());
		assertSame(schema, table.getSchema());
		assertSame(clone, clone.getTables().getFirst().getSchema());
	}

	@Test
	void catalogCloneKeepsTheDialectOfItsProduct() {
		var dialect = new Dialect(() -> null) {
		};
		var catalog = new Catalog("c").setProductName("Some product").setDialect(dialect);
		catalog.getSchemas().add(new Schema("s"));
		var clone = catalog.clone();
		assertSame(dialect, clone.getDialect());
		assertSame(dialect, clone.getSchemas().getFirst().getDialect());
	}
}
