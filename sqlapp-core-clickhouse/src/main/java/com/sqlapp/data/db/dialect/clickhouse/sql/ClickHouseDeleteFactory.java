/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.sql;

import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import com.sqlapp.data.db.sql.AbstractDeleteTableFactory;
import com.sqlapp.data.db.sql.SqlSignature;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Table;

/** Key-predicate DELETE waits for the mutation on every replica. */
public class ClickHouseDeleteFactory extends AbstractDeleteTableFactory<ClickHouseSqlBuilder> {
	@Override
	protected SqlType getSqlType() {
		return SqlType.DELETE;
	}

	@Override
	protected void addDeleteFromTable(Table table, SqlSignature signature, ClickHouseSqlBuilder builder) {
		ClickHouseUpdateFactory.requireMutationEngine(table);
		builder._add("ALTER TABLE ").name(table, getOptions().isDecorateSchemaName())._add(" DELETE");
		addDeleteConditionColumns(table, signature, builder);
		builder._add(" SETTINGS mutations_sync = 2");
	}

	@Override
	protected void addDeleteConditionColumns(Table table, SqlSignature signature, ClickHouseSqlBuilder builder) {
		addKeyColumnsCondition(table, signature, null, builder);
		addLockVersionColumnCondition(table, builder);
	}
}
