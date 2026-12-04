package com.sqlapp.data.db.dialect.postgres;

import java.math.BigDecimal;
import java.math.BigInteger;

import org.postgresql.util.PGobject;

import com.sqlapp.data.converter.BigIntegerConverter;

/**
 * Lossless unsigned 64-bit conversion; fractional and out-of-range values fail.
 */
public final class PostgresOid8Converter extends BigIntegerConverter {
	private static final long serialVersionUID = 1L;
	private static final BigInteger MAX = BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE);

	@Override
	public BigInteger convertObject(Object value) {
		if (value instanceof PGobject pg)
			value = pg.getValue();
		if (value == null)
			return null;
		BigInteger result;
		try {
			result = value instanceof BigInteger integer ? integer
					: new BigDecimal(value.toString()).toBigIntegerExact();
		} catch (NumberFormatException | ArithmeticException e) {
			throw new IllegalArgumentException("oid8 requires an exact unsigned 64-bit integer", e);
		}
		if (result.signum() < 0 || result.compareTo(MAX) > 0)
			throw new IllegalArgumentException("oid8 must be between 0 and " + MAX);
		return result;
	}
}
