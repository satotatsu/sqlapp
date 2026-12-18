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

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

/**
 * Schema-first fixture: the Schema model is canonical and the test tables are
 * created from it with the dialect's CREATE TABLE factory.
 */
final class WriteFixture {

	private WriteFixture() {
	}

	/** employee(id identity PK, code unique, name, dept_id, note default 'n/a'). */
	static Table employee() {
		final Table table = new Table("employee");
		final Column id = new Column("id").setDataType(DataType.BIGINT).setNotNull(true);
		id.setIdentity(true);
		table.getColumns().add(id);
		table.getColumns().add(new Column("code").setDataType(DataType.VARCHAR).setLength(10).setNotNull(true));
		table.getColumns().add(new Column("name").setDataType(DataType.VARCHAR).setLength(30));
		table.getColumns().add(new Column("dept_id").setDataType(DataType.INT));
		table.getColumns().add(new Column("note").setDataType(DataType.VARCHAR).setLength(20).setDefaultValue("'n/a'"));
		table.setPrimaryKey("pk_employee", table.getColumns().get("id"));
		table.getConstraints().addUniqueConstraint("uk_employee_code", table.getColumns().get("code"));
		return table;
	}

	/** order_line(order_id, line_no) composite PK, item, qty. */
	static Table orderLine() {
		final Table table = new Table("order_line");
		table.getColumns().add(new Column("order_id").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("line_no").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("item").setDataType(DataType.VARCHAR).setLength(20));
		table.getColumns().add(new Column("qty").setDataType(DataType.INT));
		table.setPrimaryKey("pk_order_line", table.getColumns().get("order_id"), table.getColumns().get("line_no"));
		return table;
	}

	static Catalog catalog() {
		final Catalog catalog = new Catalog();
		final Schema schema = new Schema();
		schema.getTables().add(employee());
		schema.getTables().add(orderLine());
		catalog.getSchemas().add(schema);
		return catalog;
	}

	static void create(final TestDatabase database, final Dialect dialect, final Catalog catalog)
			throws SQLException {
		final SqlFactoryRegistry registry = dialect.createSqlFactoryRegistry();
		final List<String> ddl = new ArrayList<>();
		for (final Schema schema : catalog.getSchemas()) {
			for (final Table table : schema.getTables()) {
				for (final SqlOperation operation : registry.createSql(table, SqlType.CREATE)) {
					ddl.add(operation.getSqlText());
				}
			}
		}
		database.execute(ddl.toArray(String[]::new));
	}
}
