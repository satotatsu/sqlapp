/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.sybase.sql;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.sybase.util.SybaseSqlBuilder;
import com.sqlapp.data.db.sql.AbstractMergeFactory;
import com.sqlapp.data.schemas.Column;

/**
 * SAP ASE MERGE of one row. Null parameters are sent as character data, which ASE
 * does not convert to other types implicitly, so the other types are cast. A
 * cast of a character or binary value would cut it, so these stay as they are.
 */
public class SybaseMergeFactory extends AbstractMergeFactory<SybaseSqlBuilder> {

	@Override
	protected String getSourceValueType(final Column column) {
		final DataType type = column.getDataType();
		return type == null || type.isCharacter() || type.isBinary() ? null : getColumnType(column);
	}
}
