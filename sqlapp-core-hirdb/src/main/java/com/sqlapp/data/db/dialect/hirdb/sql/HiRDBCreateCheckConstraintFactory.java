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
import com.sqlapp.data.db.sql.CreateCheckConstraintFactory;
import com.sqlapp.data.schemas.CheckConstraint;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.AbstractSqlBuilder;

/**
 * HiRDB CHECK definitions are emitted inside CREATE TABLE, not ALTER TABLE ADD.
 */
public class HiRDBCreateCheckConstraintFactory extends CreateCheckConstraintFactory {
	/** Creates the HiRDB CHECK factory. */
	public HiRDBCreateCheckConstraintFactory() {
	}

	@Override
	public void addCreateObject(CheckConstraint key, AbstractSqlBuilder<?> builder) {
		throw new UnsupportedOperationException("HiRDB CHECK must be defined in CREATE TABLE");
	}

	@Override
	public void addObjectDetail(CheckConstraint key, Table table, AbstractSqlBuilder<?> builder) {
		HiRDBConstraintSupport.validate(key);
		if (key.getExpression() == null || key.getExpression().isBlank())
			throw new IllegalArgumentException("HiRDB CHECK requires an expression: " + key.getName());
		HiRDB dialect = (HiRDB) getDialect();
		HiRDBConstraintSupport.name(key, dialect, builder, true);
		builder._add("CHECK (")._add(key.getExpression())._add(")");
		HiRDBConstraintSupport.name(key, dialect, builder, false);
	}
}
