/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import com.sqlapp.data.db.sql.AbstractCreateNamedObjectFactory;
import com.sqlapp.data.schemas.Mview;

/**
 * Materialized view engines, TO targets and refresh clauses require complete
 * native DDL.
 */
public class ClickHouseCreateMviewFactory extends AbstractCreateNamedObjectFactory<Mview, ClickHouseSqlBuilder> {
	@Override
	protected void addCreateObject(Mview view, ClickHouseSqlBuilder builder) {
		if (view.getDefinition() == null || view.getDefinition().isEmpty())
			throw new IllegalArgumentException(
					"ClickHouse materialized view requires complete CREATE definition: " + view.getName());
		builder._add(String.join(System.lineSeparator(), view.getDefinition()));
	}
}
