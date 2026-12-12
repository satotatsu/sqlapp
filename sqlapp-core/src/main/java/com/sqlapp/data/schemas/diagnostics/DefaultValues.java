/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.sqlapp.data.schemas.CharacterSemantics;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.diagnostics.ColumnTypes.Comparison;
import com.sqlapp.data.schemas.diagnostics.ColumnTypes.Family;

/**
 * Classifies the value that a new NOT NULL column supplies to existing rows
 * (DDL006). Only literal constants that provably fit the column type count as
 * supplied. Functions and unrecognized expressions are never evaluated, and
 * text is never treated as a constant because of how it looks.
 */
final class DefaultValues {
	private static final Pattern NUMBER = Pattern.compile("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d+)?");
	private static final Pattern STRING = Pattern.compile("([Nn])?'((?:[^']|'')*)'");
	private static final Pattern TYPED = Pattern.compile("(?i)(DATE|TIME|TIMESTAMP)\\s*'([^']*)'");
	/**
	 * PostgreSQL style cast suffixes such as {@code ::character varying} or
	 * {@code ::numeric(10,2)}.
	 */
	private static final Pattern CAST_SUFFIX = Pattern
			.compile("::\\s*\"?[A-Za-z_][A-Za-z0-9_ \"]*(\\(\\s*\\d+(\\s*,\\s*\\d+)?\\s*\\))?(\\[\\])*\\s*$");

	private DefaultValues() {
	}

	static Comparison classify(final Column column) {
		if (column.isIdentity()) {
			return Comparison.unknown("The column is an identity column. Whether existing rows are numbered depends "
					+ "on the product and version and is not checked in this release.");
		}
		if (column.getFormula() != null) {
			return Comparison.unknown("The column is computed from an expression, which is not evaluated.");
		}
		final String defaultValue = column.getDefaultValue();
		if (defaultValue == null || defaultValue.isBlank()) {
			return Comparison.risk("The column has no default value and is not an identity column, so no value is "
					+ "supplied to existing rows.");
		}
		final String literal = unwrap(defaultValue);
		if (literal.equalsIgnoreCase("NULL")) {
			return Comparison.risk("DEFAULT NULL does not satisfy NOT NULL for existing rows.");
		}
		final Family family = ColumnTypes.family(column.getDataType());
		if (NUMBER.matcher(literal).matches()) {
			return number(column, family, new BigDecimal(literal), defaultValue);
		}
		final Matcher string = STRING.matcher(literal);
		if (string.matches()) {
			return string(column, family, string.group(2).replace("''", "'"), defaultValue);
		}
		if (literal.equalsIgnoreCase("TRUE") || literal.equalsIgnoreCase("FALSE")) {
			return family == Family.BOOLEAN ? Comparison.none("The constant " + literal + " fits the BOOLEAN column.")
					: Comparison.unknown("The boolean constant " + literal + " needs an implicit conversion to "
							+ ColumnTypes.describeType(column) + ".");
		}
		final Matcher typed = TYPED.matcher(literal);
		if (typed.matches()) {
			return typed(column, family, typed.group(1).toUpperCase(Locale.ROOT), typed.group(2));
		}
		return Comparison.unknown("The default " + defaultValue
				+ " is not recognized as a constant; expressions and functions are not evaluated.");
	}

	/**
	 * Removes enclosing parentheses, such as {@code ((0))}, and a trailing cast.
	 */
	static String unwrap(final String value) {
		String text = value.strip();
		boolean changed = true;
		while (changed) {
			changed = false;
			if (text.startsWith("(") && text.endsWith(")") && enclosed(text)) {
				text = text.substring(1, text.length() - 1).strip();
				changed = true;
			}
			if (!inQuotes(text)) {
				final Matcher cast = CAST_SUFFIX.matcher(text);
				if (cast.find() && cast.start() > 0 && !inQuotes(text.substring(0, cast.start()))) {
					text = text.substring(0, cast.start()).strip();
					changed = true;
				}
			}
		}
		return text;
	}

	private static boolean enclosed(final String text) {
		int depth = 0;
		boolean quoted = false;
		for (int i = 0; i < text.length(); i++) {
			final char c = text.charAt(i);
			if (c == '\'') {
				quoted = !quoted;
			} else if (!quoted && c == '(') {
				depth++;
			} else if (!quoted && c == ')') {
				depth--;
				if (depth == 0 && i < text.length() - 1) {
					return false;
				}
			}
		}
		return depth == 0 && !quoted;
	}

	private static boolean inQuotes(final String text) {
		int quotes = 0;
		for (int i = 0; i < text.length(); i++) {
			if (text.charAt(i) == '\'') {
				quotes++;
			}
		}
		return quotes % 2 != 0;
	}

	private static Comparison number(final Column column, final Family family, final BigDecimal value,
			final String original) {
		switch (family) {
		case INTEGER: {
			final BigInteger[] range = ColumnTypes.integerRange(column.getDataType());
			BigInteger integer;
			try {
				integer = value.toBigIntegerExact();
			} catch (final ArithmeticException e) {
				return Comparison.unknown("The default " + original + " has a fractional part; how it is rounded for "
						+ ColumnTypes.describeType(column) + " depends on the product.");
			}
			if (range == null) {
				return Comparison
						.unknown("The range of " + ColumnTypes.describeType(column) + " is product dependent.");
			}
			return integer.compareTo(range[0]) >= 0 && integer.compareTo(range[1]) <= 0
					? Comparison.none("The constant " + original + " fits " + ColumnTypes.describeType(column) + ".")
					: Comparison.risk("The constant " + original + " is outside the range of "
							+ ColumnTypes.describeType(column) + ".");
		}
		case DECIMAL: {
			if (column.getLength() == null) {
				return Comparison.unknown("The decimal precision is not recorded.");
			}
			final int scale = column.getScale() == null ? 0 : column.getScale();
			final BigDecimal stripped = value.stripTrailingZeros();
			final int fraction = Math.max(stripped.scale(), 0);
			final int integerDigits = stripped.signum() == 0 ? 0 : Math.max(stripped.precision() - stripped.scale(), 0);
			if (integerDigits > column.getLength() - scale) {
				return Comparison.risk("The constant " + original + " exceeds the integer digits of "
						+ ColumnTypes.describeType(column) + ".");
			}
			if (fraction > scale) {
				return Comparison.unknown("The constant " + original + " has more fractional digits than "
						+ ColumnTypes.describeType(column) + "; rounding depends on the product.");
			}
			return Comparison.none("The constant " + original + " fits " + ColumnTypes.describeType(column) + ".");
		}
		case APPROXIMATE:
			return Comparison.none("The numeric constant " + original + " is supplied to existing rows.");
		default:
			return Comparison.unknown("The numeric constant " + original + " needs an implicit conversion to "
					+ ColumnTypes.describeType(column) + ".");
		}
	}

	private static Comparison string(final Column column, final Family family, final String value,
			final String original) {
		if (family != Family.CHARACTER) {
			return Comparison.unknown("The string constant " + original + " needs an implicit conversion to "
					+ ColumnTypes.describeType(column) + ".");
		}
		if (value.isEmpty()) {
			return Comparison.unknown("An empty string is treated as NULL by some databases.");
		}
		if (column.getLength() == null) {
			return ColumnTypes.isLarge(column.getDataType())
					? Comparison.none("The string constant is supplied to existing rows.")
					: Comparison.unknown("The length of " + ColumnTypes.describeType(column) + " is not recorded.");
		}
		final boolean ascii = value.chars().allMatch(c -> c < 0x80);
		final CharacterSemantics semantics = ColumnTypes.semantics(column);
		if (!ascii && semantics != CharacterSemantics.Char) {
			return Comparison.unknown(
					"The byte length of " + original + " depends on the database character set, which is not known.");
		}
		final long length = value.codePointCount(0, value.length());
		return length <= column.getLength()
				? Comparison.none("The constant " + original + " fits " + ColumnTypes.describeType(column) + ".")
				: Comparison
						.risk("The constant " + original + " is longer than " + ColumnTypes.describeType(column) + ".");
	}

	private static Comparison typed(final Column column, final Family family, final String keyword,
			final String value) {
		final boolean matches = switch (keyword) {
		case "DATE" -> family == Family.DATE || family == Family.TIMESTAMP;
		case "TIME" -> family == Family.TIME;
		default -> family == Family.TIMESTAMP;
		};
		if (!matches) {
			return Comparison.unknown(
					"The " + keyword + " literal needs a conversion to " + ColumnTypes.describeType(column) + ".");
		}
		try {
			switch (keyword) {
			case "DATE" -> LocalDate.parse(value);
			case "TIME" -> LocalTime.parse(value);
			default -> LocalDateTime.parse(value.replace(' ', 'T'));
			}
		} catch (final DateTimeParseException e) {
			return Comparison.unknown("The " + keyword + " literal '" + value + "' is not an ISO value.");
		}
		return Comparison.none("The " + keyword + " literal is supplied to existing rows.");
	}
}
