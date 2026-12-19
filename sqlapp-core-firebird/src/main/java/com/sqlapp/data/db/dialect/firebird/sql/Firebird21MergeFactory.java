/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.firebird.sql;

import com.sqlapp.data.db.dialect.firebird.util.FirebirdSqlBuilder;
import com.sqlapp.data.db.sql.AbstractMergeFactory;
import com.sqlapp.data.schemas.Column;

/**
 * Firebird MERGE of one row. A parameter in a select list needs a type, and the
 * cast fails for a value that does not fit.
 */
public class Firebird21MergeFactory extends AbstractMergeFactory<FirebirdSqlBuilder> {

	@Override
	protected String getSourceValueType(final Column column) {
		final Column type = column.clone();
		type.getSpecifics().remove(FirebirdSqlBuilder.BLOB_SEGMENT_SIZE);
		return getColumnType(type);
	}
}
