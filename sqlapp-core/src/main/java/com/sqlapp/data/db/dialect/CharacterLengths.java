/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect;

import java.util.Locale;
import java.util.Objects;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.datatype.DbDataType;
import com.sqlapp.data.schemas.CharacterSemantics;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;

/**
 * Keeps character-counted lengths of {@code CHAR} and {@code VARCHAR} columns
 * when a Schema is created on another product.
 * <p>
 * The length unit of a column is its {@link Column#getCharacterSemantics()
 * character semantics}, inherited from its table, schema or catalog, else its
 * Db2 {@link Column#getStringUnits() string units}, else the default of the
 * source dialect ({@link Dialect#getDefaultCharacterSemantics(DataType)}). A
 * length that counts characters is kept on the target according to
 * {@link Dialect#getCharacterLengthSupport(DataType)}:
 * </p>
 * <ul>
 * <li>{@link CharacterLengthSupport#CHARACTERS}: unchanged.</li>
 * <li>{@link CharacterLengthSupport#DECLARED_UNIT}: the target declares the
 * unit ({@link Dialect#declareCharacterLength(Column)}).</li>
 * <li>{@link CharacterLengthSupport#NATIONAL_TYPES}: {@code CHAR} becomes
 * {@code NCHAR} and {@code VARCHAR} becomes {@code NVARCHAR}; a length beyond
 * the national fixed-length type becomes the national variable-length type the
 * target chooses for that length, such as SQL Server
 * {@code NVARCHAR(MAX)}.</li>
 * <li>{@link CharacterLengthSupport#BYTES} and
 * {@link CharacterLengthSupport#UNKNOWN}: unchanged and reported, since the
 * same number of bytes may not hold the same number of characters.</li>
 * </ul>
 * Byte-counted lengths are never changed: the same number of characters always
 * holds them.
 */
public final class CharacterLengths {
	private CharacterLengths() {
	}

	/** What a conversion did with a column. */
	public enum Treatment {
		/** The column needs no change. */
		UNCHANGED,
		/** The target declares the length unit; the type is kept. */
		DECLARED_UNIT,
		/** The column is changed to a national character type. */
		NATIONAL_TYPE,
		/**
		 * The target has no character-counted type; the column is kept and the length
		 * counts bytes there.
		 */
		NOT_REPRESENTABLE
	}

	/**
	 * Result of a conversion.
	 *
	 * @param treatment  what was done
	 * @param sourceType the source type, such as {@code VARCHAR(10 CHAR)}
	 * @param targetType the type created on the target, such as
	 *                   {@code NVARCHAR(10)}
	 * @param message    explanation for reports; {@code null} when unchanged
	 */
	public record Result(Treatment treatment, String sourceType, String targetType, String message) {
		static final Result UNCHANGED = new Result(Treatment.UNCHANGED, null, null, null);

		/** Whether the column type was changed. */
		public boolean typeChanged() {
			return treatment == Treatment.NATIONAL_TYPE;
		}

		/** Whether the result should be shown to the user. */
		public boolean reported() {
			return treatment == Treatment.NATIONAL_TYPE || treatment == Treatment.NOT_REPRESENTABLE;
		}
	}

	/**
	 * Whether the conversion applies to the type: lengths of national types and
	 * character large objects are not converted.
	 */
	public static boolean applies(final DataType type) {
		return type == DataType.CHAR || type == DataType.VARCHAR;
	}

	/**
	 * Effective length unit of a {@code CHAR} or {@code VARCHAR} column.
	 *
	 * @param column        the column
	 * @param sourceDialect dialect whose default applies when the Schema records
	 *                      no unit, or {@code null}
	 * @return the unit, or {@code null} when not known or not applicable
	 */
	public static CharacterSemantics semantics(final Column column, final Dialect sourceDialect) {
		if (column == null || !applies(column.getDataType())) {
			return null;
		}
		final CharacterSemantics declared = column.getCharacterSemantics();
		if (declared != null) {
			return declared;
		}
		final String units = column.getStringUnits();
		if (units != null && !units.isBlank()) {
			final String upper = units.toUpperCase(Locale.ROOT);
			if (upper.startsWith("CODEUNITS")) {
				return CharacterSemantics.Char;
			}
			if (upper.equals("OCTETS")) {
				return CharacterSemantics.Byte;
			}
		}
		return sourceDialect == null ? null : sourceDialect.getDefaultCharacterSemantics(column.getDataType());
	}

	/**
	 * Converts the column in place for the target dialect.
	 *
	 * @param column        column of the target Schema; changed when the target
	 *                      needs another type or a declared unit
	 * @param sourceDialect dialect the column was read with, or {@code null}
	 * @param target        target dialect
	 * @return the result
	 */
	public static Result convert(final Column column, final Dialect sourceDialect, final Dialect target) {
		return convert(column, sourceDialect, target, true);
	}

	/**
	 * @param describe whether to render the target type for the result; the SQL
	 *                 builder converts without it, as rendering uses the builder
	 */
	private static Result convert(final Column column, final Dialect sourceDialect, final Dialect target,
			final boolean describe) {
		Objects.requireNonNull(column, "column");
		Objects.requireNonNull(target, "target");
		if (sourceDialect != null && Objects.equals(sourceDialect.getProductName(), target.getProductName())) {
			return Result.UNCHANGED;
		}
		if (semantics(column, sourceDialect) != CharacterSemantics.Char || column.getLength() == null
				|| column.getLength() <= 0) {
			return Result.UNCHANGED;
		}
		final DataType type = column.getDataType();
		final String sourceType = type + "(" + column.getLength() + " CHAR)";
		final String product = target.getProductName();
		switch (target.getCharacterLengthSupport(type)) {
		case CHARACTERS:
			return Result.UNCHANGED;
		case DECLARED_UNIT: {
			target.declareCharacterLength(column);
			return new Result(Treatment.DECLARED_UNIT, sourceType, describe ? render(target, column) : null, null);
		}
		case NATIONAL_TYPES: {
			final DataType national = nationalType(target, type, column.getLength());
			if (national == null) {
				return notRepresentable(column, sourceType, target,
						product + " has no national character type for " + sourceType, describe);
			}
			column.setDataType(national);
			column.setDataTypeName(null);
			if (!describe) {
				return new Result(Treatment.NATIONAL_TYPE, sourceType, null, null);
			}
			final String targetType = render(target, column);
			final String fixed = type == DataType.CHAR && national != DataType.NCHAR
					? " Values are no longer padded to a fixed length."
					: "";
			return new Result(Treatment.NATIONAL_TYPE, sourceType, targetType,
					sourceType + " is created as " + targetType + " on " + product + ", because " + product + " "
							+ type + " lengths count bytes while national character types count characters."
							+ fixed + " National types use two bytes per character for most text.");
		}
		case BYTES:
			return notRepresentable(column, sourceType, target, product + " " + type + " lengths count bytes",
					describe);
		default:
			return notRepresentable(column, sourceType, target,
					"the length unit of " + product + " " + type + " is not known", describe);
		}
	}

	/**
	 * The column to render in a type definition: a copy converted for the
	 * builder's dialect when the column's length counts characters and the dialect
	 * needs a national type or a declared unit, otherwise the column itself. The
	 * dialect of the column's Schema is the source when it is another product.
	 *
	 * @param column the column to render
	 * @param target dialect of the SQL builder
	 * @return the column to render
	 */
	public static Column forDefinition(final Column column, final Dialect target) {
		if (column == null || target == null || !applies(column.getDataType())) {
			return column;
		}
		final Dialect source = sourceDialect(column, target);
		if (semantics(column, source) != CharacterSemantics.Char) {
			return column;
		}
		final CharacterLengthSupport support = target.getCharacterLengthSupport(column.getDataType());
		if (support != CharacterLengthSupport.NATIONAL_TYPES && support != CharacterLengthSupport.DECLARED_UNIT) {
			return column;
		}
		final Column copy = column.clone();
		copy.setDialect(null);
		copy.setCharacterSemantics(CharacterSemantics.Char);
		convert(copy, null, target, false);
		return copy;
	}

	/**
	 * Dialect of the Schema the column belongs to when it is another product than
	 * the target, otherwise {@code null}.
	 */
	public static Dialect sourceDialect(final Column column, final Dialect target) {
		final Dialect dialect = column.getDialect();
		if (dialect == null || dialect.getClass() == Dialect.class
				|| Objects.equals(dialect.getProductName(), target.getProductName())) {
			return null;
		}
		return dialect;
	}

	private static Result notRepresentable(final Column column, final String sourceType, final Dialect target,
			final String reason, final boolean describe) {
		if (!describe) {
			return new Result(Treatment.NOT_REPRESENTABLE, sourceType, null, null);
		}
		final String targetType = render(target, column);
		return new Result(Treatment.NOT_REPRESENTABLE, sourceType, targetType,
				sourceType + " is created as " + targetType + " on " + target.getProductName() + ": " + reason
						+ ", so values with multibyte characters may not fit. Enlarge the length (UTF-8 needs up to 4 bytes per character) or choose another type before copying.");
	}

	/**
	 * The national type the target uses for the length: NCHAR when its fixed-length
	 * type holds the length, otherwise the national variable-length type it
	 * chooses, or {@code null} when it has none.
	 */
	private static DataType nationalType(final Dialect target, final DataType type, final long length) {
		final DataType preferred = type == DataType.CHAR ? DataType.NCHAR : DataType.NVARCHAR;
		final DataType resolved = resolvedNational(target, preferred, length);
		if (resolved == DataType.NCHAR || resolved == null && preferred == DataType.NVARCHAR) {
			return resolved;
		}
		// A longer national CHAR is a national variable-length type.
		return resolvedNational(target, DataType.NVARCHAR, length) == null ? null : DataType.NVARCHAR;
	}

	private static DataType resolvedNational(final Dialect target, final DataType type, final long length) {
		final DbDataType<?> dbType = target.getDbDataTypes().getDbType(type, length);
		if (dbType == null) {
			return null;
		}
		final DataType resolved = dbType.getDataType();
		return resolved == DataType.NCHAR || resolved == DataType.NVARCHAR || resolved == DataType.LONGNVARCHAR
				|| resolved == DataType.NCLOB ? resolved : null;
	}

	private static String render(final Dialect target, final Column column) {
		final Column copy = column.clone();
		copy.setDialect(null);
		new Table("character_length").getColumns().add(copy);
		copy.setCharacterSemantics(column.getCharacterSemantics());
		return target.createSqlBuilder().addTypeDefinition(copy).toString();
	}
}
