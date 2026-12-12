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
	 * @param sql    default expression as stored in
	 *               {@link Column#getDefaultValue()}
	 * @param column column owning the default
	 * @return recognized expression, or {@link DefaultExpression.Unrecognized}
	 */
	DefaultExpression parse(String sql, Column column);

	/**
	 * Recognizes the expression made of a contiguous token range of a longer source
	 * text.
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
	 * Representation a generated UUID takes in the column, or {@code null} when the
	 * column cannot hold one. The default maps the shared UUID type to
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
	 * {@code null} when this dialect (version) cannot use a sequence in a DEFAULT.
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
	 * Whether converting a native UUID value to text yields upper-case digits (SQL
	 * Server) rather than lower case.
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
	 * Whether a default expression read by the source dialect can be retained as
	 * is. The default accepts expressions from the same product.
	 *
	 * @param source source dialect
	 * @param sql    source default expression
	 * @param parsed source expression as recognized by the source dialect
	 * @return {@code true} to retain the expression
	 */
	boolean canPreserve(Dialect source, String sql, DefaultExpression parsed);

	/**
	 * Whether the default is part of an identity or sequence generator modeled on
	 * the column (for example PostgreSQL {@code nextval} of a serial column).
	 */
	default boolean isGeneratorDefault(final String sql, final Column column) {
		return false;
	}

	// Compound expressions: functions and operators inside a DEFAULT.

	/**
	 * Target SQL for the name of the user the session runs as, or {@code null} when
	 * the product has no users.
	 */
	default String currentUser() {
		return "CURRENT_USER";
	}

	/**
	 * Text concatenation in the target.
	 *
	 * @param sql         target SQL
	 * @param ignoresNull whether a NULL operand counts as empty text
	 */
	record Concatenation(String sql, boolean ignoresNull) {
	}

	/**
	 * Concatenates text operands.
	 *
	 * @param operands   target SQL of the operands, at least two
	 * @param ignoreNull whether a NULL operand should count as empty text, as in
	 *                   the source
	 * @return the SQL, and whether it actually ignores NULL operands
	 */
	default Concatenation concatenate(final List<String> operands, final boolean ignoreNull) {
		return new Concatenation("(" + String.join(" || ", operands) + ")", false);
	}

	/**
	 * Whether the predicate of a filtered index may call functions or compute
	 * values; SQL Server allows only comparisons of columns with literals.
	 */
	default boolean indexPredicateAllowsExpressions() {
		return true;
	}

	/**
	 * The type a cast writes, or {@code null} to write the dialect's column type.
	 * MySQL casts only to CHAR, SIGNED, DECIMAL and a few others.
	 *
	 * @param type   text or number type
	 * @param length length or precision, or {@code null}
	 * @param scale  scale, or {@code null}
	 */
	default String castType(final com.sqlapp.data.db.datatype.DataType type, final Long length, final Integer scale) {
		return null;
	}

	/**
	 * Length of a text cast written without one (SQL Server: 30), or {@code null}.
	 */
	default Long defaultCastLength() {
		return null;
	}

	/**
	 * Whether CONVERT takes the type first: SQL Server {@code CONVERT(type, x)}.
	 */
	default boolean convertTypeFirst() {
		return false;
	}

	/**
	 * Whether {@code [...]} in a LIKE pattern is a character class (SQL Server).
	 */
	default boolean likeCharacterClasses() {
		return false;
	}

	/** Whether {@code ||} concatenates text (MySQL: logical OR by default). */
	default boolean pipesConcatenate() {
		return true;
	}

	/** Whether a NULL operand of {@code ||} counts as empty text (Oracle). */
	default boolean pipesIgnoreNull() {
		return false;
	}

	/** Whether {@code +} concatenates two text operands (SQL Server). */
	default boolean plusConcatenatesText() {
		return false;
	}

	/**
	 * Whether {@code CONCAT()} counts a NULL operand as empty text; MySQL returns
	 * NULL.
	 */
	default boolean concatFunctionIgnoresNull() {
		return true;
	}

	/** Whether the empty string literal is NULL (Oracle). */
	default boolean emptyStringIsNull() {
		return false;
	}

	/** Function that counts the characters of text. */
	default String characterLengthFunction() {
		return "LENGTH";
	}

	/** Whether {@code LENGTH} counts bytes rather than characters (MySQL). */
	default boolean lengthCountsBytes() {
		return false;
	}

	/** Function that takes part of text: {@code name(text, start, length)}. */
	default String substringFunction() {
		return "SUBSTR";
	}

	/**
	 * Function that rounds up to an integer, or {@code null} when there is none.
	 */
	default String ceilingFunction() {
		return "CEIL";
	}

	/** Whether {@code ROUND} needs the number of digits (SQL Server). */
	default boolean roundNeedsDigits() {
		return false;
	}

	/** Remainder of a division. */
	default String modulo(final String left, final String right) {
		return "MOD(" + left + ", " + right + ")";
	}

	/**
	 * Whether dividing two integers truncates (MySQL and Oracle return a decimal).
	 */
	default boolean integerDivisionTruncates() {
		return true;
	}

	/** Units of date arithmetic; quarters and weeks are months and days. */
	enum DateUnit {
		YEAR, MONTH, DAY, HOUR, MINUTE, SECOND
	}

	/**
	 * Adds an amount to a date/time value.
	 *
	 * @param sql    target SQL of the date/time value
	 * @param kind   what the value stores, or {@code null} when unknown
	 * @param unit   unit of the amount
	 * @param amount amount, negative to subtract
	 * @return target SQL, or {@code null} when the target has no such arithmetic
	 */
	default String dateAdd(final String sql, final TemporalKind kind, final DateUnit unit, final long amount) {
		return sql + (amount < 0 ? " - " : " + ") + "INTERVAL '" + Math.abs(amount) + "' " + unit.name();
	}

	/**
	 * The number of day, month or year boundaries from {@code start} to
	 * {@code end}, as SQL Server {@code DATEDIFF} counts them: the time of day is
	 * ignored, and months and years count calendar changes.
	 *
	 * @return target SQL, or {@code null} when the target has no translation
	 */
	default String dateDiff(final DateUnit unit, final String start, final String end) {
		return null;
	}

	/**
	 * Whether the target has {@code cond IS [NOT] TRUE/FALSE} (PostgreSQL, MySQL).
	 */
	default boolean supportsBooleanTests() {
		return false;
	}

	/** Whether the target has FULL [OUTER] JOIN (MySQL does not). */
	default boolean supportsFullJoin() {
		return true;
	}

	/** The date part of a date/time value. */
	default String castToDate(final String sql) {
		return "CAST(" + sql + " AS DATE)";
	}

	/** A date literal, for an ISO date {@code yyyy-MM-dd}. */
	default String dateLiteral(final String iso) {
		return "DATE '" + iso + "'";
	}

	/** Whether {@code date - date} is the number of days (PostgreSQL DATE). */
	default boolean subtractsDatesToDays() {
		return false;
	}

	/**
	 * Whether {@code date + 1} adds one day (SQL Server, PostgreSQL DATE, Oracle).
	 */
	default boolean numberAddsDays() {
		return false;
	}

	/**
	 * Whether adding months keeps the last day of a month the last day (Oracle
	 * ADD_MONTHS); elsewhere the day is kept and clamped.
	 */
	default boolean addMonthsKeepsMonthEnd() {
		return false;
	}

	/**
	 * A compound expression as a column DEFAULT; MySQL and SQLite require it in
	 * parentheses.
	 */
	default String expressionDefault(final String sql) {
		return sql;
	}
}
