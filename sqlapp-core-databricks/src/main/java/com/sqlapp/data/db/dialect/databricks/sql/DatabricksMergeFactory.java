/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.sql;

import java.util.List;
import com.sqlapp.data.db.sql.*;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.AbstractSqlBuilder;

/**
 * Delta MERGE using the shared key selection, binders, and column semantics.
 */
public class DatabricksMergeFactory extends MergeFactory {
	@Override
	public List<SqlOperation> createSql(Table t) {
		DatabricksDmlSupport.validate(t, getDialect());
		if (t.getColumns().stream().anyMatch(c -> c.isIdentity()))
			throw new UnsupportedOperationException("Automatic MERGE into identity tables is not supported");
		return super.createSql(t);
	}

	@Override
	protected void addOn(Table t, SqlSignature signature, String target, String source, AbstractSqlBuilder<?> b) {
		if (signature.getSelectedColumnsHolder().getKeyColumns().isEmpty())
			throw new IllegalArgumentException("Databricks MERGE requires explicit matching key columns");
		super.addOn(t, signature, target, source, b);
	}

	@Override
	protected void addUsing(Table t, SqlSignature signature, String alias, AbstractSqlBuilder<?> b) {
		// Databricks MERGE disallows a column alias list on USING; name each SELECT
		// expression instead.
		b.using().space().brackets(true, () -> {
			b.select();
			int i = 0;
			for (var c : t.getColumns()) {
				if (isFormulaColumn(c))
					continue;
				b.lineBreak().comma(i++ > 0).space()._add(getValueDefinitionForMerge(c)).space().as().space().name(c);
			}
		}).space().as().space()._add(alias);
	}

}
