/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.sqlserver.sql;

import java.util.List;
import java.util.regex.Pattern;

import com.sqlapp.data.db.dialect.sqlserver.SqlServer2016Sp1;
import com.sqlapp.data.db.sql.ReplaceDefinitionSqlFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;

/**
 * SQL Server 2016 SP1 and later replace a changed trigger, view, function or
 * procedure with {@code CREATE OR ALTER}, which keeps its permissions and needs
 * no DROP. Older versions, and a CREATE that is not a single such statement,
 * drop and create.
 */
public class SqlServerReplaceDefinitionSqlFactory extends ReplaceDefinitionSqlFactory {

	private static final Pattern CREATE = Pattern.compile(
			"\\A(\\s*)CREATE(?:\\s+OR\\s+ALTER)?(\\s+(?:TRIGGER|VIEW|FUNCTION|PROCEDURE|PROC)\\b)",
			Pattern.CASE_INSENSITIVE);

	@Override
	protected List<SqlOperation> replace(final Object original, final Object target) {
		if (getSqlFactoryRegistry().getDialect() instanceof SqlServer2016Sp1) {
			final List<SqlOperation> create = getSqlFactoryRegistry().createSql(target, SqlType.CREATE);
			if (create.size() == 1 && create.getFirst().getSqlText() != null) {
				final var matcher = CREATE.matcher(create.getFirst().getSqlText());
				if (matcher.find()) {
					final SqlOperation operation = create.getFirst();
					// The CREATE of 2016 SP1 and later may already write CREATE OR ALTER.
					operation.setSqlText(matcher.replaceFirst("$1CREATE OR ALTER$2"));
					return List.of(operation);
				}
			}
		}
		return super.replace(original, target);
	}
}
