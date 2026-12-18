/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.postgres.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.postgres.Postgres;
import com.sqlapp.data.db.dialect.postgres.Postgres120;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ColumnRenameDeclaration;
import com.sqlapp.data.schemas.ColumnRenameDeclarations;
import com.sqlapp.data.schemas.ColumnRenameDetection;
import com.sqlapp.data.schemas.DbObjectDifference;
import com.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

/**
 * Diff SQL of a PostgreSQL registry for Schema models whose product version is
 * incomplete or missing. Before the fix, the model's unresolved generic dialect
 * replaced the registry's and {@code PostgresAlterTableFactory} failed with a
 * ClassCastException.
 */
class PostgresDiffDialectResolutionTest {

	private static Catalog catalog(final String product, final Integer major, final Integer minor,
			final boolean email) {
		final Catalog catalog = new Catalog(null);
		catalog.setProductName(product);
		catalog.setProductMajorVersion(major);
		catalog.setProductMinorVersion(minor);
		final Schema schema = new Schema("app");
		catalog.getSchemas().add(schema);
		final Table table = new Table("customer");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		if (email) {
			table.getColumns().add(new Column("email").setDataType(DataType.VARCHAR).setLength(10));
		}
		schema.getTables().add(table);
		return catalog;
	}

	private static List<String> diffSql(final Catalog before, final Catalog after) {
		final SqlFactoryRegistry registry = DialectResolver.getInstance().getDialect("PostgreSQL", 16, 0)
				.createSqlFactoryRegistry();
		final DbObjectDifference difference = before.diff(after);
		return registry.getSqlFactory(difference).createDiffSql(difference).stream().map(SqlOperation::getSqlText)
				.toList();
	}

	@Test
	void missingMinorVersionResolvesToTheProduct() {
		final Catalog catalog = catalog("PostgreSQL", 16, null, false);
		assertInstanceOf(Postgres.class, catalog.getDialect());
		assertInstanceOf(Postgres.class, catalog.getSchemas().get("app").getTables().get("customer").getDialect());
	}

	@Test
	void modelWithoutVersionUsesTheRegistryDialect() {
		assertEquals(List.of("ALTER TABLE app.customer ADD COLUMN email VARCHAR(10)"),
				diffSql(catalog("PostgreSQL", 16, null, false), catalog("PostgreSQL", 16, null, true)));
		assertEquals(List.of("ALTER TABLE app.customer ADD COLUMN email VARCHAR(10)"),
				diffSql(catalog(null, null, null, false), catalog(null, null, null, true)));
	}

	@Test
	void olderVersionOfTheSameProductIsKept() {
		final Catalog before = catalog("PostgreSQL", 12, 0, false);
		assertInstanceOf(Postgres120.class, before.getDialect());
		assertEquals(List.of("ALTER TABLE app.customer ADD COLUMN email VARCHAR(10)"),
				diffSql(before, catalog("PostgreSQL", 12, 0, true)));
	}

	/**
	 * The PostgreSQL schema and catalog factories diff their own copies of the
	 * models again; they must keep the caller's equals handler, or declared column
	 * renames turn into DROP and ADD.
	 */
	@Test
	void declaredRenamesSurviveTheNativeRediff() {
		final Catalog before = catalog("PostgreSQL", 16, null, false);
		final Catalog after = catalog("PostgreSQL", 16, null, false);
		before.getSchemas().get("app").getTables().get("customer").getColumns()
				.add(new Column("legacy_code").setDataType(DataType.VARCHAR).setLength(10));
		after.getSchemas().get("app").getTables().get("customer").getColumns()
				.add(new Column("code").setDataType(DataType.VARCHAR).setLength(10));
		final DefaultSchemaEqualsHandler handler = new DefaultSchemaEqualsHandler()
				.setColumnRenameDetection(ColumnRenameDetection.EXPLICIT)
				.setColumnRenameDeclarations(ColumnRenameDeclarations.of(
						List.of(new ColumnRenameDeclaration(null, "app", "customer", "legacy_code", "code", null))));
		final SqlFactoryRegistry registry = DialectResolver.getInstance().getDialect("PostgreSQL", 16, 0)
				.createSqlFactoryRegistry();
		final DbObjectDifference difference = before.diff(after, handler);
		final List<String> sql = registry.getSqlFactory(difference).createDiffSql(difference).stream()
				.map(SqlOperation::getSqlText).toList();
		assertEquals(List.of("ALTER TABLE app.customer RENAME COLUMN legacy_code TO code"), sql);
	}
}
