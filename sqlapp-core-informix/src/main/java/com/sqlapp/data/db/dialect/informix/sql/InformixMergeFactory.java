/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.informix.sql;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.informix.util.InformixSqlBuilder;
import com.sqlapp.data.db.sql.AbstractMergeFactory;
import com.sqlapp.data.schemas.Column;

/**
 * Informix MERGE of one row. A select list accepts a parameter only with a
 * type. A long character value is cut like in an INSERT, unless the database is
 * ANSI compliant.
 */
public class InformixMergeFactory extends AbstractMergeFactory<InformixSqlBuilder> {

	@Override
	protected String getSourceValueType(final Column column) {
		final DataType type = column.getDataType();
		if (type == DataType.SERIAL) {
			return "INTEGER";
		}
		if (type == DataType.BIGSERIAL) {
			return "BIGSERIAL".equalsIgnoreCase(column.getDataTypeName()) ? "BIGINT" : "INT8";
		}
		final String columnType = getColumnType(column);
		if (columnType == null) {
			return null;
		}
		if ("SERIAL".equalsIgnoreCase(columnType)) {
			return "INTEGER";
		}
		if ("SERIAL8".equalsIgnoreCase(columnType)) {
			return "INT8";
		}
		if ("BIGSERIAL".equalsIgnoreCase(columnType)) {
			return "BIGINT";
		}
		return columnType;
	}
}
