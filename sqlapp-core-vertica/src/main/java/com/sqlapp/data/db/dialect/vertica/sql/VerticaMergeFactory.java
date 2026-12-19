/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.vertica.sql;

import java.util.EnumSet;
import java.util.Set;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.vertica.util.VerticaSqlBuilder;
import com.sqlapp.data.db.sql.AbstractMergeFactory;
import com.sqlapp.data.schemas.Column;

/**
 * Vertica MERGE of one row. The source must be a query, not VALUES. An untyped
 * parameter has no type in a query, so every value is cast. A cast to the column
 * length would cut a long character or binary value, so these are cast to the
 * largest length, and the assignment rejects a value that does not fit.
 */
public class VerticaMergeFactory extends AbstractMergeFactory<VerticaSqlBuilder> {

	private static final Set<DataType> LARGE = EnumSet.of(DataType.LONGVARCHAR, DataType.LONGNVARCHAR, DataType.CLOB,
			DataType.NCLOB, DataType.LONGVARBINARY, DataType.BLOB);

	@Override
	protected boolean usesValuesSource() {
		return false;
	}

	@Override
	protected String getSourceValueType(final Column column) {
		final DataType type = column.getDataType();
		if (type == null) {
			return getColumnType(column);
		}
		final boolean large = LARGE.contains(type)
				|| column.getLength() != null && column.getLength() > 65000L;
		if (type.isCharacter()) {
			return large ? "LONG VARCHAR(32000000)" : "VARCHAR(65000)";
		}
		if (type.isBinary()) {
			return large ? "LONG VARBINARY(32000000)" : "VARBINARY(65000)";
		}
		return getColumnType(column);
	}
}
