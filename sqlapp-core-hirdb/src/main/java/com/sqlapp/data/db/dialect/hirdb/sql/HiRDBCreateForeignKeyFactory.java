/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.sqlapp.data.db.dialect.hirdb.sql;

import com.sqlapp.data.db.dialect.hirdb.HiRDB;
import com.sqlapp.data.db.sql.CreateForeignKeyConstraintFactory;
import com.sqlapp.data.schemas.ForeignKeyConstraint;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.AbstractSqlBuilder;

/**
 * HiRDB REFERENCES names the table's primary key and has no referenced-column
 * list.
 */
public class HiRDBCreateForeignKeyFactory extends CreateForeignKeyConstraintFactory {
	/** Creates the HiRDB foreign-key factory. */
	public HiRDBCreateForeignKeyFactory() {
	}

	@Override
	public void addCreateObject(ForeignKeyConstraint key, AbstractSqlBuilder<?> builder) {
		throw new UnsupportedOperationException("HiRDB FOREIGN KEY must be defined in CREATE TABLE");
	}

	@Override
	public void addObjectDetail(ForeignKeyConstraint key, Table table, AbstractSqlBuilder<?> builder) {
		Table target = HiRDBConstraintSupport.referencedPrimaryKey(key);
		if (table.getSpecifics().containsKey("hirdb.SHARED") || target.getSpecifics().containsKey("hirdb.SHARED"))
			throw new UnsupportedOperationException("HiRDB shared tables cannot participate in foreign keys");
		if (table.getTableType() == Table.TableType.Temporary || target.getTableType() == Table.TableType.Temporary)
			throw new UnsupportedOperationException("HiRDB foreign keys cannot reference temporary tables");
		HiRDB dialect = (HiRDB) getDialect();
		HiRDBConstraintSupport.name(key, dialect, builder, true);
		builder._add("FOREIGN KEY (").names(key.getColumns())._add(") REFERENCES ");
		boolean qualify = getOptions().isDecorateSchemaName()
				|| !java.util.Objects.equals(table.getSchemaName(), target.getSchemaName());
		builder.name(target, qualify);
		HiRDBConstraintSupport.rule("DELETE", key.getDeleteRule(), builder);
		HiRDBConstraintSupport.rule("UPDATE", key.getUpdateRule(), builder);
		HiRDBConstraintSupport.name(key, dialect, builder, false);
	}
}
