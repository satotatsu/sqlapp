/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import java.math.BigInteger;
import java.util.Locale;
import java.util.Objects;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.diagnostics.RuleOutcome;
import com.sqlapp.data.schemas.CharacterSemantics;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.SchemaUtils;

/**
 * Type relations that shared core can prove without a database. Anything that
 * depends on a product, a collation, an unknown length unit or an unknown
 * conversion is left indeterminate rather than guessed.
 */
final class ColumnTypes {

	/** Type family of a shared {@link DataType}. */
	enum Family {
		INTEGER, DECIMAL, APPROXIMATE, CHARACTER, BINARY, BOOLEAN, DATE, TIME, TIME_WITH_TIME_ZONE, TIMESTAMP,
		TIMESTAMP_WITH_TIME_ZONE, UNKNOWN
	}

	/** Outcome of a comparison with its explanation. */
	record Comparison(RuleOutcome outcome, String reason) {
		static Comparison risk(final String reason) {
			return new Comparison(RuleOutcome.RISK_DETECTED, reason);
		}

		static Comparison none(final String reason) {
			return new Comparison(RuleOutcome.NO_RISK_DETECTED, reason);
		}

		static Comparison unknown(final String reason) {
			return new Comparison(RuleOutcome.INDETERMINATE, reason);
		}
	}

	private ColumnTypes() {
	}

	static Family family(final DataType type) {
		if (type == null) {
			return Family.UNKNOWN;
		}
		return switch (type) {
		case SMALLINT, MEDIUMINT, INT, BIGINT, HUGEINT, SMALLSERIAL, SERIAL, BIGSERIAL, UTINYINT, USMALLINT, UMEDIUMINT,
				UINT, UBIGINT, TINYINT ->
			Family.INTEGER;
		case DECIMAL, NUMERIC -> Family.DECIMAL;
		case REAL, DOUBLE, FLOAT -> Family.APPROXIMATE;
		case CHAR, VARCHAR, LONGVARCHAR, CLOB, NCHAR, NVARCHAR, LONGNVARCHAR, NCLOB -> Family.CHARACTER;
		case BINARY, VARBINARY, LONGVARBINARY, BLOB -> Family.BINARY;
		case BOOLEAN -> Family.BOOLEAN;
		case DATE -> Family.DATE;
		case TIME -> Family.TIME;
		case TIME_WITH_TIMEZONE -> Family.TIME_WITH_TIME_ZONE;
		case TIMESTAMP, DATETIME -> Family.TIMESTAMP;
		case TIMESTAMP_WITH_TIMEZONE -> Family.TIMESTAMP_WITH_TIME_ZONE;
		default -> Family.UNKNOWN;
		};
	}

	/**
	 * Inclusive integer range, or {@code null} when it depends on the product.
	 * TINYINT is signed in some databases and unsigned in others.
	 */
	static BigInteger[] integerRange(final DataType type) {
		return switch (type) {
		case SMALLINT, SMALLSERIAL -> signed(16);
		case MEDIUMINT -> signed(24);
		case INT, SERIAL -> signed(32);
		case BIGINT, BIGSERIAL -> signed(64);
		case HUGEINT -> signed(128);
		case UTINYINT -> unsigned(8);
		case USMALLINT -> unsigned(16);
		case UMEDIUMINT -> unsigned(24);
		case UINT -> unsigned(32);
		case UBIGINT -> unsigned(64);
		default -> null;
		};
	}

	private static BigInteger[] signed(final int bits) {
		final BigInteger max = BigInteger.ONE.shiftLeft(bits - 1);
		return new BigInteger[] { max.negate(), max.subtract(BigInteger.ONE) };
	}

	private static BigInteger[] unsigned(final int bits) {
		return new BigInteger[] { BigInteger.ZERO, BigInteger.ONE.shiftLeft(bits).subtract(BigInteger.ONE) };
	}

	/** Large types whose missing length means "unbounded" rather than "unknown". */
	static boolean isLarge(final DataType type) {
		return type == DataType.LONGVARCHAR || type == DataType.CLOB || type == DataType.LONGNVARCHAR
				|| type == DataType.NCLOB || type == DataType.LONGVARBINARY || type == DataType.BLOB;
	}

	static boolean isNational(final DataType type) {
		return type == DataType.NCHAR || type == DataType.NVARCHAR || type == DataType.LONGNVARCHAR
				|| type == DataType.NCLOB;
	}

	/** Effective character length semantics, or {@code null} when not recorded. */
	static CharacterSemantics semantics(final Column column) {
		if (column.getCharacterSemantics() != null) {
			return column.getCharacterSemantics();
		}
		if (column.getStringUnits() != null) {
			final String units = column.getStringUnits().toUpperCase(Locale.ROOT);
			if (units.contains("OCTET") || units.contains("BYTE")) {
				return CharacterSemantics.Byte;
			}
			if (units.contains("CHAR") || units.contains("CODEUNITS")) {
				return CharacterSemantics.Char;
			}
		}
		return SchemaUtils.getParentCharacterSemantics(column);
	}

	/** Whether any property that defines the stored type differs. */
	static boolean typeChanged(final Column before, final Column after) {
		return before.getDataType() != after.getDataType()
				|| !sameName(before.getDataTypeName(), after.getDataTypeName())
				|| !Objects.equals(before.getLength(), after.getLength())
				|| !Objects.equals(before.getScale(), after.getScale())
				|| !Objects.equals(semantics(before), semantics(after))
				|| !Objects.equals(before.getStringUnits(), after.getStringUnits())
				|| before.getArrayDimension() != after.getArrayDimension();
	}

	static String describe(final Column column) {
		final StringBuilder builder = new StringBuilder();
		builder.append(column.getDataTypeName() != null ? column.getDataTypeName()
				: column.getDataType() != null ? column.getDataType().name() : "UNKNOWN");
		if (column.getLength() != null) {
			builder.append('(').append(column.getLength());
			if (column.getScale() != null) {
				builder.append(',').append(column.getScale());
			}
			final CharacterSemantics semantics = semantics(column);
			if (semantics != null && family(column.getDataType()) == Family.CHARACTER) {
				builder.append(' ').append(semantics.name().toUpperCase(Locale.ROOT));
			}
			builder.append(')');
		} else if (column.getScale() != null) {
			builder.append("(scale ").append(column.getScale()).append(')');
		}
		if (column.getArrayDimension() > 0) {
			builder.append(" ARRAY[").append(column.getArrayDimension()).append(']');
		}
		builder.append(column.isNotNull() ? " NOT NULL" : " NULL");
		if (column.isIdentity()) {
			builder.append(" IDENTITY");
		}
		if (column.getDefaultValue() != null) {
			builder.append(" DEFAULT ").append(column.getDefaultValue());
		}
		return builder.toString();
	}

	private static boolean sameName(final String a, final String b) {
		return a == null ? b == null : b != null && a.equalsIgnoreCase(b);
	}

	/** Compares the stored types of a modified column for DDL003. */
	static Comparison compare(final Column before, final Column after) {
		final DataType from = before.getDataType();
		final DataType to = after.getDataType();
		if (from == null || to == null) {
			return Comparison.unknown("The shared data type is not resolved for " + describeType(before) + " -> "
					+ describeType(after) + ".");
		}
		if (before.getArrayDimension() != after.getArrayDimension()) {
			return Comparison.risk("The array dimension changes from " + before.getArrayDimension() + " to "
					+ after.getArrayDimension() + ".");
		}
		if (from == to && !sameName(before.getDataTypeName(), after.getDataTypeName())) {
			return Comparison.unknown("The product type name changes from " + before.getDataTypeName() + " to "
					+ after.getDataTypeName() + "; the product-specific relation is not checked in shared core.");
		}
		final Family fromFamily = family(from);
		final Family toFamily = family(to);
		if (fromFamily == Family.UNKNOWN || toFamily == Family.UNKNOWN) {
			if (from == to && Objects.equals(before.getLength(), after.getLength())
					&& Objects.equals(before.getScale(), after.getScale())) {
				return Comparison.none("The type is unchanged.");
			}
			return Comparison.unknown("The relation between " + describeType(before) + " and " + describeType(after)
					+ " cannot be proven in shared core.");
		}
		if (fromFamily != toFamily) {
			return compareFamilies(before, after, fromFamily, toFamily);
		}
		return switch (fromFamily) {
		case INTEGER -> compareIntegers(from, to);
		case DECIMAL -> compareDecimals(before, after);
		case APPROXIMATE -> compareApproximate(from, to);
		case CHARACTER -> compareCharacters(before, after);
		case BINARY -> compareLengths(before, after, "byte");
		case TIME, TIME_WITH_TIME_ZONE, TIMESTAMP, TIMESTAMP_WITH_TIME_ZONE -> compareFractions(before, after);
		case BOOLEAN, DATE -> Comparison.none("The type is unchanged.");
		case UNKNOWN -> throw new IllegalStateException();
		};
	}

	private static Comparison compareFamilies(final Column before, final Column after, final Family fromFamily,
			final Family toFamily) {
		final DataType from = before.getDataType();
		final DataType to = after.getDataType();
		if (fromFamily == Family.INTEGER && toFamily == Family.DECIMAL) {
			final BigInteger[] range = integerRange(from);
			if (range == null || after.getLength() == null) {
				return Comparison.unknown("The integer range or the decimal precision is not known.");
			}
			final int scale = after.getScale() == null ? 0 : after.getScale();
			final int integerDigits = (int) (after.getLength() - scale);
			final int needed = range[0].abs().max(range[1]).toString().length();
			return integerDigits >= needed ? Comparison.none(describeType(after) + " holds every " + from + " value.")
					: Comparison.risk(describeType(after) + " has " + integerDigits + " integer digits; " + from
							+ " values need up to " + needed + ".");
		}
		if (fromFamily == Family.DECIMAL && toFamily == Family.INTEGER) {
			final BigInteger[] range = integerRange(to);
			if (before.getScale() != null && before.getScale() > 0) {
				return Comparison.risk("Fractional digits of " + describeType(before) + " are lost in " + to + ".");
			}
			if (range == null || before.getLength() == null) {
				return Comparison.unknown("The integer range or the decimal precision is not known.");
			}
			final BigInteger max = BigInteger.TEN.pow(before.getLength().intValue()).subtract(BigInteger.ONE);
			return range[0].compareTo(max.negate()) <= 0 && range[1].compareTo(max) >= 0
					? Comparison.none(to + " holds every " + describeType(before) + " value.")
					: Comparison.risk(describeType(before) + " values can exceed the range of " + to + ".");
		}
		if (fromFamily == Family.INTEGER && toFamily == Family.APPROXIMATE) {
			final BigInteger[] range = integerRange(from);
			final int mantissa = to == DataType.DOUBLE ? 53 : to == DataType.REAL ? 24 : -1;
			if (range == null || mantissa < 0) {
				return Comparison.unknown("The precision of " + describeType(after) + " is product dependent.");
			}
			final int bits = range[1].bitLength();
			return bits <= mantissa ? Comparison.none(to + " represents every " + from + " value exactly.")
					: Comparison.risk(to + " cannot represent every " + from + " value exactly.");
		}
		if (fromFamily == Family.DATE && toFamily == Family.TIMESTAMP) {
			return Comparison.none(describeType(after) + " holds every date value.");
		}
		return Comparison.risk("The type family changes from " + fromFamily + " (" + describeType(before) + ") to "
				+ toFamily + " (" + describeType(after) + "); conversion can fail or lose information.");
	}

	private static Comparison compareIntegers(final DataType from, final DataType to) {
		if (from == to) {
			return Comparison.none("The type is unchanged.");
		}
		final BigInteger[] fromRange = integerRange(from);
		final BigInteger[] toRange = integerRange(to);
		if (fromRange == null || toRange == null) {
			return Comparison.unknown("The range of " + (fromRange == null ? from : to) + " is product dependent.");
		}
		return toRange[0].compareTo(fromRange[0]) <= 0 && toRange[1].compareTo(fromRange[1]) >= 0
				? Comparison.none(to + " holds every " + from + " value.")
				: Comparison.risk(to + " does not hold every " + from + " value.");
	}

	private static Comparison compareDecimals(final Column before, final Column after) {
		final Long fromPrecision = before.getLength();
		final Long toPrecision = after.getLength();
		final int fromScale = before.getScale() == null ? 0 : before.getScale();
		final int toScale = after.getScale() == null ? 0 : after.getScale();
		if (fromPrecision == null || toPrecision == null) {
			if (fromPrecision == null && toPrecision == null && fromScale == toScale) {
				return Comparison.none("The default precision is unchanged.");
			}
			return Comparison.unknown("A decimal precision is not recorded, and defaults are product dependent.");
		}
		final long fromIntegerDigits = fromPrecision - fromScale;
		final long toIntegerDigits = toPrecision - toScale;
		if (toIntegerDigits < fromIntegerDigits) {
			return Comparison.risk("Integer digits shrink from " + fromIntegerDigits + " to " + toIntegerDigits + " ("
					+ describeType(before) + " -> " + describeType(after) + ").");
		}
		if (toScale < fromScale) {
			return Comparison.risk("Fractional digits shrink from " + fromScale + " to " + toScale + " ("
					+ describeType(before) + " -> " + describeType(after) + ").");
		}
		return Comparison.none(describeType(after) + " holds every " + describeType(before) + " value.");
	}

	private static Comparison compareApproximate(final DataType from, final DataType to) {
		if (from == to && from != DataType.FLOAT) {
			return Comparison.none("The type is unchanged.");
		}
		final int fromRank = from == DataType.REAL ? 1 : from == DataType.DOUBLE ? 2 : -1;
		final int toRank = to == DataType.REAL ? 1 : to == DataType.DOUBLE ? 2 : -1;
		if (fromRank < 0 || toRank < 0) {
			return Comparison.unknown("The precision of FLOAT is product dependent.");
		}
		return toRank >= fromRank ? Comparison.none(to + " holds every " + from + " value.")
				: Comparison.risk(to + " has less precision than " + from + ".");
	}

	private static Comparison compareCharacters(final Column before, final Column after) {
		if (isNational(before.getDataType()) && !isNational(after.getDataType())) {
			return Comparison.risk("A national character type becomes " + describeType(after)
					+ "; characters outside the database character set can be lost.");
		}
		if (!Objects.equals(semantics(before), semantics(after))) {
			return Comparison.unknown("The length unit changes from " + semantics(before) + " to " + semantics(after)
					+ "; the result depends on the stored characters.");
		}
		return compareLengths(before, after, "character");
	}

	private static Comparison compareLengths(final Column before, final Column after, final String unit) {
		final boolean fromUnbounded = before.getLength() == null && isLarge(before.getDataType());
		final boolean toUnbounded = after.getLength() == null && isLarge(after.getDataType());
		if (toUnbounded) {
			return Comparison.none(describeType(after) + " has no declared length limit.");
		}
		if (fromUnbounded) {
			return Comparison.risk("A type without a length limit becomes " + describeType(after) + ".");
		}
		if (before.getLength() == null || after.getLength() == null) {
			return Comparison.unknown("A " + unit + " length is not recorded for " + describeType(before) + " -> "
					+ describeType(after) + ".");
		}
		return after.getLength() >= before.getLength()
				? Comparison
						.none("The length does not shrink (" + before.getLength() + " -> " + after.getLength() + ").")
				: Comparison.risk("The length shrinks from " + before.getLength() + " to " + after.getLength() + ".");
	}

	/**
	 * The fractional second precision of TIME and TIMESTAMP types is stored as the
	 * length.
	 */
	private static Comparison compareFractions(final Column before, final Column after) {
		final Long fromPrecision = before.getLength();
		final Long toPrecision = after.getLength();
		if (Objects.equals(fromPrecision, toPrecision)) {
			return Comparison.none("The fractional second precision is unchanged.");
		}
		if (fromPrecision == null || toPrecision == null) {
			return Comparison
					.unknown("A fractional second precision is not recorded, and defaults are product " + "dependent.");
		}
		return toPrecision >= fromPrecision ? Comparison.none("The fractional second precision does not shrink.")
				: Comparison.risk(
						"The fractional second precision shrinks from " + fromPrecision + " to " + toPrecision + ".");
	}

	static String describeType(final Column column) {
		final StringBuilder builder = new StringBuilder(column.getDataTypeName() != null ? column.getDataTypeName()
				: column.getDataType() != null ? column.getDataType().name() : "UNKNOWN");
		if (column.getLength() != null) {
			builder.append('(').append(column.getLength());
			if (column.getScale() != null) {
				builder.append(',').append(column.getScale());
			}
			builder.append(')');
		}
		return builder.toString();
	}
}
