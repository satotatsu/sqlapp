/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.util;

import com.sqlapp.data.converter.DefaultConverter;
import com.sqlapp.data.db.datatype.*;

/**
 * JSON transport is column-aware; native arrays/maps/structs retain their type
 * expression.
 */
public final class DatabricksJsonType extends DbDataType<DatabricksJsonType> {
	private static final long serialVersionUID = 1L;

	public DatabricksJsonType() {
		setDataType(DataType.OTHER);
		initialize("OTHER");
		setConverter(new DefaultConverter());
		setJdbcTypeHandler(new DatabricksJsonHandler());
	}
}
