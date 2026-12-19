/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.db2.sql;

import java.util.List;

import com.sqlapp.data.db.dialect.db2.util.Db2SqlBuilder;
import com.sqlapp.data.db.sql.AbstractMergeFactory;
import com.sqlapp.data.schemas.Column;

/**
 * Db2 MERGE of one row. A parameter in the source row needs a type. It is a
 * typed parameter marker, so Db2 rejects a value that does not fit instead of
 * cutting it.
 */
public class Db2MergeFactory extends AbstractMergeFactory<Db2SqlBuilder> {

	@Override
	protected String getSourceValueType(final Column column) {
		final Column type = column.clone();
		// Storage options belong to the column definition, not to its type.
		List.of("LOGGED", "COMPACT", "INLINE_LENGTH").forEach(type.getSpecifics()::remove);
		return getColumnType(type);
	}
}
