package com.sqlapp.data.db.dialect.defaultvalue;

import java.util.List;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionTokens.Token;
import com.sqlapp.data.db.dialect.defaultvalue.TemporalSemantics.TemporalKind;
import com.sqlapp.data.schemas.Column;

/**
 * Dialect-specific recognition and rendering of column default expressions.
 * <p>
 * A dialect returns its implementation from
 * {@link Dialect#getDefaultExpressionSupport()}. Recognition consumes the
 * representation produced by the dialect's metadata readers.
 * </p>
 * <p>
 * Recognition of a token range ({@link #recognize(String, List, Column)}) and
 * candidates by expected kind ({@link #temporalCandidates(TemporalKind)}) do
 * not depend on a column default, so they can also serve expressions inside
 * CHECK constraints, computed columns or routine bodies, together with
 * {@link DefaultExpressionTokens#replace(String, List)} and
 * {@link TemporalTranslator}.
 * </p>
 */
public interface DefaultExpressionSupport {

	/**
	 * Recognizes a default expression read by this dialect.
	 *
	 * @param sql    default expression as stored in {@link Column#getDefaultValue()}
	 * @param column column owning the default
	 * @return recognized expression, or {@link DefaultExpression.Unrecognized}
	 */
	DefaultExpression parse(String sql, Column column);

	/**
	 * Recognizes the expression made of a contiguous token range of a longer
	 * source text.
	 *
	 * @param sql    source text the tokens were read from
	 * @param tokens contiguous tokens of the expression
	 * @param column column whose value the expression produces, or {@code null}
	 *               when there is no such column
	 * @return recognized expression, or {@link DefaultExpression.Unrecognized}
	 *         holding the source text of the range
	 */
	DefaultExpression recognize(String sql, List<Token> tokens, Column column);

	/**
	 * Current date/time expressions this dialect provides for a kind of value.
	 * Candidates are listed in preference order, which breaks ties during
	 * selection.
	 *
	 * @param kind expected kind of value
	 * @return candidates of that kind for this dialect version
	 */
	List<TemporalCandidate> temporalCandidates(TemporalKind kind);

	/**
	 * Current date/time expressions this dialect can use as the default of the
	 * column. The default returns the candidates for the kind the column stores.
	 * Override to apply column-specific restrictions.
	 *
	 * @param column target column after type conversion
	 * @return candidates legal for the column and this dialect version
	 */
	default List<TemporalCandidate> temporalCandidates(final Column column) {
		final TemporalKind kind = storedKind(column);
		return kind == null ? List.of() : temporalCandidates(kind);
	}

	/**
	 * Kind of date/time value the column stores in this dialect, or {@code null}
	 * when it is not an ordinary date/time column. The default follows the shared
	 * data type; dialects override it for product types the shared type cannot
	 * describe (for example MySQL {@code TIMESTAMP}, which stores an instant).
	 */
	default TemporalKind storedKind(final Column column) {
		return TemporalKind.of(column.getDataType());
	}

	/**
	 * Representation a generated UUID takes in the column, or {@code null} when
	 * the column cannot hold one. The default maps the shared UUID type to
	 * {@link UuidSemantics.Form#NATIVE}, character columns of at least 36
	 * characters to {@link UuidSemantics.Form#TEXT}, of 32 to 35 characters to
	 * {@link UuidSemantics.Form#HEX}, and binary columns of at least 16 bytes to
	 * {@link UuidSemantics.Form#BINARY}. Dialects without a native UUID type
	 * override it.
	 */
	default UuidSemantics.Form storedUuidForm(final Column column) {
		final DataType type = column.getDataType();
		if (type == null) {
			return null;
		}
		final Long length = column.getLength();
		if (type == DataType.UUID) {
			return UuidSemantics.Form.NATIVE;
		}
		if (type == DataType.BINARY || type == DataType.VARBINARY || type == DataType.LONGVARBINARY
				|| type == DataType.BLOB) {
			return length == null || length <= 0 || length >= 16 ? UuidSemantics.Form.BINARY : null;
		}
		if (DefaultValueMigration.isCharacter(column)) {
			if (length == null || length <= 0 || length >= 36) {
				return UuidSemantics.Form.TEXT;
			}
			return length >= 32 ? UuidSemantics.Form.HEX : null;
		}
		return null;
	}

	/**
	 * Renders the next value of a sequence as a column DEFAULT, or returns
	 * {@code null} when this dialect (version) cannot use a sequence in a
	 * DEFAULT.
	 *
	 * @param schema schema of the sequence, or {@code null} for an unqualified
	 *               reference
	 * @param name   sequence name
	 */
	default String sequenceNextValue(final String schema, final String name) {
		return null;
	}

	/**
	 * Generated UUID expressions this dialect provides for a representation, in
	 * preference order.
	 *
	 * @param form representation the target column stores
	 * @return candidates for this dialect version
	 */
	default List<UuidCandidate> uuidCandidates(final UuidSemantics.Form form) {
		return List.of();
	}

	/**
	 * Whether converting a native UUID value to text yields upper-case digits
	 * (SQL Server) rather than lower case.
	 */
	default boolean uuidTextUppercase() {
		return false;
	}

	/**
	 * Renders a character string literal for the column.
	 */
	String stringLiteral(String value, Column column);

	/**
	 * Renders a boolean literal for the column.
	 */
	String booleanLiteral(boolean value, Column column);

	/**
	 * Renders a bit string literal for the column.
	 *
	 * @param bits digits {@code 0} and {@code 1}
	 */
	default String bitLiteral(final String bits, final Column column) {
		return "B'" + bits + "'";
	}

	/**
	 * Whether a default expression read by the source dialect can be retained
	 * as is. The default accepts expressions from the same product.
	 *
	 * @param source source dialect
	 * @param sql    source default expression
	 * @param parsed source expression as recognized by the source dialect
	 * @return {@code true} to retain the expression
	 */
	boolean canPreserve(Dialect source, String sql, DefaultExpression parsed);

	/**
	 * Whether the default is part of an identity or sequence generator modeled
	 * on the column (for example PostgreSQL {@code nextval} of a serial column).
	 */
	default boolean isGeneratorDefault(final String sql, final Column column) {
		return false;
	}
}
