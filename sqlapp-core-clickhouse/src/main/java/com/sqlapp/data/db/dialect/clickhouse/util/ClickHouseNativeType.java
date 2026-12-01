/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.util;

import com.sqlapp.data.converter.DefaultConverter;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.datatype.DbDataType;

/**
 * Retains driver-native values without integer, temporal or collection
 * narrowing.
 */
public final class ClickHouseNativeType extends DbDataType<ClickHouseNativeType> {
	private static final long serialVersionUID = 1L;

	public ClickHouseNativeType() {
		setDataType(DataType.OTHER);
		initialize("OTHER");
		setConverter(new DefaultConverter());
		setJdbcTypeHandler(new ClickHouseJdbcTypeHandler());
	}
}
