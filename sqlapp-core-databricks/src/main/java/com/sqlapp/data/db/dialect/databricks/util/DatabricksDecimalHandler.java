/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.util;

import java.math.*;
import java.sql.*;
import com.sqlapp.data.db.datatype.*;
import com.sqlapp.data.schemas.Column;

/**
 * Rejects implicit decimal scale reduction instead of letting JDBC/server
 * rounding hide data loss.
 */
public final class DatabricksDecimalHandler extends DefaultJdbcTypeHandler {
	private static final long serialVersionUID = 1L;

	public DatabricksDecimalHandler() {
		super(DataType.DECIMAL);
	}

	public static BigDecimal exact(Object value, Column c) {
		long precision = c.getLength() == null ? 10 : c.getLength();
		int scale = c.getScale() == null ? 0 : c.getScale();
		if (precision < 1 || precision > 38 || scale < 0 || scale > precision)
			throw new IllegalArgumentException(
					"Databricks DECIMAL requires 1 <= precision <= 38 and 0 <= scale <= precision");
		if (value == null)
			return null;
		BigDecimal d = value instanceof BigDecimal b ? b : new BigDecimal(value.toString());
		// Reject exponent amplification before setScale can construct a huge power of
		// ten.
		if (d.signum() != 0 && (long) d.precision() - d.scale() > precision - scale)
			throw new IllegalArgumentException("Decimal precision exceeds the Databricks column: " + c.getName());
		if (d.scale() > scale && d.stripTrailingZeros().scale() > scale)
			throw new IllegalArgumentException("Explicit decimal rounding is required for " + c.getName());
		try {
			d = d.setScale(scale, RoundingMode.UNNECESSARY);
		} catch (ArithmeticException e) {
			throw new IllegalArgumentException("Explicit decimal rounding is required for " + c.getName(), e);
		}
		if (d.precision() > precision)
			throw new IllegalArgumentException("Decimal precision exceeds the Databricks column: " + c.getName());
		return d;
	}

	@Override
	public void setObject(PreparedStatement st, int index, Object value, Column c) throws SQLException {
		BigDecimal d = exact(value, c);
		if (d == null)
			st.setNull(index, Types.DECIMAL);
		else
			st.setBigDecimal(index, d);
	}
}
