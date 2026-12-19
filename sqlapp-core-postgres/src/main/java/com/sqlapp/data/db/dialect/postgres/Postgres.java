/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-postgres.
 *
 * sqlapp-core-postgres is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-postgres is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-postgres.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.postgres;

import static com.sqlapp.util.CommonUtils.LEN_1GB;
import static com.sqlapp.util.CommonUtils.isEmpty;

import java.util.function.Function;
import java.util.function.Supplier;

import com.sqlapp.data.converter.BooleanConverter;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.datatype.DbDataType;
import com.sqlapp.data.db.datatype.DefaultJdbcTypeHandler;
import com.sqlapp.data.db.datatype.JdbcTypeHandler;
import com.sqlapp.data.db.datatype.NumericType;
import com.sqlapp.data.db.datatype.util.ColumnTypeMatcher;
import com.sqlapp.data.db.datatype.util.LengthColumnTypeMatcher;
import com.sqlapp.data.db.datatype.util.PrecisionColumnTypeMatcher;
import com.sqlapp.data.db.datatype.util.RegexColumnTypeMatcher;
import com.sqlapp.data.db.dialect.DefaultCase;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.ColumnMigration;
import com.sqlapp.data.db.dialect.postgres.converter.FromPGBoxConverter;
import com.sqlapp.data.db.dialect.postgres.converter.FromPGCircleConverter;
import com.sqlapp.data.db.dialect.postgres.converter.FromPGLineConverter;
import com.sqlapp.data.db.dialect.postgres.converter.FromPGLsegConverter;
import com.sqlapp.data.db.dialect.postgres.converter.FromPGPathConverter;
import com.sqlapp.data.db.dialect.postgres.converter.FromPGPointConverter;
import com.sqlapp.data.db.dialect.postgres.converter.FromPGPolygonConverter;
import com.sqlapp.data.db.dialect.postgres.converter.ToPGBoxConverter;
import com.sqlapp.data.db.dialect.postgres.converter.ToPGCircleConverter;
import com.sqlapp.data.db.dialect.postgres.converter.ToPGLineConverter;
import com.sqlapp.data.db.dialect.postgres.converter.ToPGLsegConverter;
import com.sqlapp.data.db.dialect.postgres.converter.ToPGPathConverter;
import com.sqlapp.data.db.dialect.postgres.converter.ToPGPointConverter;
import com.sqlapp.data.db.dialect.postgres.converter.ToPGPolygonConverter;
import com.sqlapp.data.db.dialect.postgres.db.datatype.util.PostgresArrayColumnTypeMatcher;
import com.sqlapp.data.db.dialect.postgres.metadata.PostgresCatalogReader;
import com.sqlapp.data.db.dialect.postgres.sql.PostgresSqlFactoryRegistry;
import com.sqlapp.data.db.dialect.postgres.util.PostgresJdbcHandler;
import com.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import com.sqlapp.data.db.dialect.postgres.util.PostgresSqlSplitter;
import com.sqlapp.data.db.metadata.CatalogReader;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.schemas.CascadeRule;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.IdentityGenerationType;
import com.sqlapp.data.schemas.properties.DataTypeLengthProperties;
import com.sqlapp.jdbc.sql.count.CountSqlSyntax;
import com.sqlapp.jdbc.sql.node.SqlNode;

/**
 * PostgreSQL固有情報クラス
 * 
 * @author SATOH
 * 
 */
public class Postgres extends Dialect {
	@Override
	public com.sqlapp.jdbc.CopyExecutor getCopyExecutor() {
		return new com.sqlapp.data.db.dialect.postgres.sql.PostgresCopyExecutor(this);
	}

	@Override
	protected ColumnMigration.Result convertColumnForMigration(final Column source) {
		if (source.getDataType() != DataType.TIMESTAMPVERSION
				|| !"TIMESTAMP".equalsIgnoreCase(source.getDataTypeName())) {
			return super.convertColumnForMigration(source);
		}
		final long precision = source.getLength() == null ? 0 : source.getLength();
		if (precision < 0 || precision > 6) {
			return new ColumnMigration.Result(null, java.util.List.of("Unsupported TIMESTAMP precision: " + precision));
		}
		final var issues = new java.util.ArrayList<String>();
		final var candidate = source.clone().setDataType(DataType.TIMESTAMP_WITH_TIMEZONE)
				.setDataTypeName("TIMESTAMPTZ").setLength(precision).setDefaultValue(null).setOnUpdate(null);
		final String defaultValue = source.getDefaultValue();
		if (defaultValue != null && !defaultValue.isBlank()) {
			if (defaultValue.strip().matches("(?i)CURRENT_TIMESTAMP(?:\\s*\\(\\s*[0-6]?\\s*\\))?")) {
				final String expression = defaultValue.strip();
				final int opening = expression.indexOf('(');
				final String digits = opening < 0 ? ""
						: expression.substring(opening + 1, expression.length() - 1).strip();
				candidate.setDefaultValue(
						digits.isEmpty() || Long.parseLong(digits) == precision ? "statement_timestamp()"
								: "CAST(statement_timestamp() AS TIMESTAMPTZ(" + digits + "))");
			} else if ("NULL".equalsIgnoreCase(defaultValue.strip())) {
				candidate.setDefaultValue("NULL");
			} else {
				issues.add("Review TIMESTAMP DEFAULT: " + defaultValue);
			}
		}
		if (source.getOnUpdate() != null && !source.getOnUpdate().isBlank()) {
			issues.add("PostgreSQL requires a trigger or application logic for ON UPDATE: " + source.getOnUpdate());
		}
		return new ColumnMigration.Result(candidate, issues);
	}

	/**
	 * Returns {@code default} for {@code GENERATED BY DEFAULT AS IDENTITY} columns.
	 * Returns {@code null} for {@code GENERATED ALWAYS AS IDENTITY} and serial
	 * columns, so that generated INSERT statements leave the column out and the
	 * database generates the value. Inserting an explicit value into an ALWAYS
	 * column needs {@code OVERRIDING SYSTEM VALUE} (see
	 * {@code PostgresBulkUpsertExecutor}).
	 */
	@Override
	public String getIdentityInsertDefaultValue(Column column) {
		if (column.getIdentityGenerationType() == IdentityGenerationType.ByDefault) {
			return "default";
		}
		return null;
	}

	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = -7843214207236066501L;

	private static void registerIntervalMatcher(DbDataType<?> type) {
		String name = type.getDataType().getTypeName();
		boolean seconds = type.getDataType() == DataType.INTERVAL || name.endsWith("SECOND");
		type.setColumnTypeMatcher(new RegexColumnTypeMatcher(
				name.replace(" ", "\\s+") + (seconds ? "(?:\\s*\\(\\s*(?<length>[0-9]+)\\s*\\))?" : ""),
				(matcher, information) -> {
					if (seconds && matcher.group("length") != null)
						information.setLength(matcher.group("length"));
				}));
	}

	protected static final Function<ColumnTypeMatcher, ColumnTypeMatcher> columnTypeMatcherConverter = (
			matcher) -> new PostgresArrayColumnTypeMatcher(matcher);

	/**
	 * Maximum length of CHAR(n) and VARCHAR(n) in PostgreSQL (10485760 characters).
	 */
	protected static final int MAX_CHARACTER_LENGTH = 10485760;

	/**
	 * Maximum length of BIT(n) and BIT VARYING(n) in PostgreSQL (83886080 bits).
	 */
	protected static final int MAX_BIT_LENGTH = 83886080;

	/**
	 * Marks the type as usable as a PostgreSQL array ({@code type[]}) and lets its
	 * column type matchers recognize array declarations. Call it after the type's
	 * own column type matchers have been registered.
	 *
	 * @param type data type
	 */
	protected static void enableArray(final DbDataType<?> type) {
		type.setSupportsArray(true);
		type.convertColumnTypeMatchers(columnTypeMatcherConverter);
	}

	/**
	 * コンストラクタ
	 */
	protected Postgres(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	@Override
	public boolean setDbType(final String productDataType, final Long lengthOrPrecision, final Integer scale,
			final DataTypeLengthProperties<?> column) {
		boolean matched = super.setDbType(productDataType, lengthOrPrecision, scale, column);
		if (matched && (column.getDataType() == DataType.RANGE || column.getDataType() == DataType.MULTIRANGE)) {
			column.setDataTypeName(productDataType);
		}
		return matched;
	}

	/**
	 * データ型の登録
	 */
	@Override
	protected void registerDataType() {
		getDbDataTypes().addRange("RANGE", type -> {
			type.setCreateFormat("RANGE");
			type.addPetternColumnTypeMatcher(
					"(?<dataTypeName>INT4RANGE|INT8RANGE|NUMRANGE|TSRANGE|TSTZRANGE|DATERANGE)",
					(matcher, information) -> information.setDataTypeName(matcher.group("dataTypeName")));
			enableArray(type);
		});
		// CHAR
		getDbDataTypes().addChar(MAX_CHARACTER_LENGTH, type -> {
			type.setColumnTypeMatcher(new LengthColumnTypeMatcher("(CHAR(ACTER)?|BPCHAR)", ""));
			enableArray(type);
		});
		// VARCHAR
		getDbDataTypes().addVarchar(MAX_CHARACTER_LENGTH, type -> {
			type.addColumnTypeMatcher(new LengthColumnTypeMatcher("CHAR(ACTER)?\\s+VARYING", ""));
			enableArray(type);
		});
		getDbDataTypes().addVarchar("TEXT", LEN_1GB, type -> {
			type.setCreateFormat("TEXT").setFixedLength(true).setDefaultLength(LEN_1GB);
			enableArray(type);
		});
		// CLOB
		// getDataTypes().addClob("TEXT", LEN_1GB).setCreateFormat("TEXT");
		// VARBINARY: bytea is a variable-length byte string without a declared length
		// (like SQL Server VARBINARY(MAX)).
		getDbDataTypes().addVarBinary("BYTEA", LEN_1GB, type -> {
			type.setCreateFormat("BYTEA").setLiteral("decode('", "', 'hex')");
			enableArray(type);
		});
		final DbDataType<?> bytea = getDbDataTypes().getDbTypeStrict(DataType.VARBINARY);
		// BLOB: PostgreSQL large objects (oid) are not used; BINARY, LONGVARBINARY and
		// BLOB are created as bytea.
		getDbDataTypes().addLongVarBinary("BYTEA", LEN_1GB, type -> type.clearColumnTypeMatchers());
		getDbDataTypes().getDbTypeStrict(DataType.LONGVARBINARY).setDeprecated(bytea);
		getDbDataTypes().addBlob("BYTEA", LEN_1GB, type -> type.clearColumnTypeMatchers());
		getDbDataTypes().getDbTypeStrict(DataType.BLOB).setDeprecated(bytea);
		// Boolean
		getDbDataTypes().addBoolean("BOOLEAN", type -> {
			// boolean literals are TRUE/FALSE; integers are not implicitly cast to boolean.
			final BooleanConverter booleanConverter = new BooleanConverter();
			booleanConverter.setTrueString("true");
			booleanConverter.setFalseString("false");
			type.setConverter(booleanConverter);
			type.setFormatter(booleanConverter);
			enableArray(type);
		});
		// BIT(n): fixed-length bit string. BIT without a length means BIT(1).
		getDbDataTypes().addBit("BIT", MAX_BIT_LENGTH, type -> {
			type.setLiteral("B'", "'").setJdbcTypeHandler(new PostgresBitStringJdbcTypeHandler());
			enableArray(type);
		});
		// BIT VARYING(n): variable-length bit string. Without a length it is unlimited.
		getDbDataTypes().addVarBit(MAX_BIT_LENGTH, type -> {
			type.setCreateFormat("VARBIT(", ")").setDefaultLength((Long) null)
					.setJdbcTypeHandler(new PostgresBitStringJdbcTypeHandler());
			enableArray(type);
		});
		// Int16
		getDbDataTypes().addSmallInt(type -> {
			type.addColumnTypeMatcher("INT2");
			enableArray(type);
		});
		// Int32
		getDbDataTypes().addInt(type -> {
			type.addColumnTypeMatcher("INT4");
			enableArray(type);
		});
		// Int64
		getDbDataTypes().addBigInt(type -> {
			type.addColumnTypeMatcher("INT8");
			enableArray(type);
		});
		// Serial
		getDbDataTypes().addSerial("SERIAL", type -> {
			// serial[] is not a valid column type: serial is only a column shorthand.
			type.setSupportsArray(false);
			type.convertColumnTypeMatchers(columnTypeMatcherConverter);
		});
		// BigSerial
		getDbDataTypes().addBigSerial("BIGSERIAL", type -> {
			// bigserial[] is not a valid column type: serial is only a column shorthand.
			type.setSupportsArray(false);
			type.convertColumnTypeMatchers(columnTypeMatcherConverter);
		});
		// Numeric
		getDbDataTypes().addNumeric(type -> {
			type.setMaxPrecision(1000).setMaxScale(1000);
			enableArray(type);
		});
		// GUID
		getDbDataTypes().addUUID("UUID", type -> {
			type.setLiteral("'", "'::uuid");
			enableArray(type);
		});
		// Single
		getDbDataTypes().addReal("FLOAT4", type -> {
			type.addColumnTypeMatcher("REAL");
			type.addColumnTypeMatcher(new RegexColumnTypeMatcher("FLOAT\\s*\\(\\s*(?:[1-9]|1[0-9]|2[0-4])\\s*\\)"));
			enableArray(type);
		});
		// Double
		getDbDataTypes().addDouble("DOUBLE PRECISION", type -> {
			type.setColumnTypeMatcher("DOUBLE", "DOUBLE PRECISION", "FLOAT8");
			type.addColumnTypeMatcher(
					new RegexColumnTypeMatcher("FLOAT(?:\\s*\\(\\s*(?:2[5-9]|[34][0-9]|5[0-3])\\s*\\))?"));
			enableArray(type);
		});
		// Money
		getDbDataTypes().addMoney("MONEY", type -> {
			type.setLiteral("", "::text::money").setSurrogateType(new NumericType().setMaxPrecision(17).setScale(2))
					.setFixedPrecision(false).setFixedScale(false);
			enableArray(type);
		});
		// XML
		getDbDataTypes().addSqlXml("XML", type -> {
			type.setCreateFormat("XML");
			type.setLiteral("XML '", "'");
			enableArray(type);
		});
		// SmallDateTime
		getDbDataTypes().addSmallDateTime("abstime", type -> {
			type.setDefaultValueLiteral(getCurrentDateFunction());
			enableArray(type);
		});
		// Date
		getDbDataTypes().addDate(type -> {
			type.setDefaultValueLiteral(getCurrentDateFunction());
			enableArray(type);
		});
		// Time
		getDbDataTypes().addTime(type -> {
			type.addColumnTypeMatcher(new PrecisionColumnTypeMatcher("TIME", "WITHOUT\\s+TIME\\s+ZONE"));
			type.setDefaultValueLiteral(getCurrentTimeFunction()).setLiteral("TIME '", "'");
			enableArray(type);
		});
		// Time With Time Zone
		getDbDataTypes().addTimeWithTimeZone("TIMETZ", type -> {
			type.addColumnTypeMatcher(new PrecisionColumnTypeMatcher("TIME", "WITH\\s+TIME\\s+ZONE"));
			type.setDefaultPrecision(6).setDefaultValueLiteral(getCurrentTimeFunction())
					.setLiteral("TIME WITH TIME ZONE '", "'");
			enableArray(type);
		});
		// Timestamp
		getDbDataTypes().addTimestamp(type -> {
			type.addColumnTypeMatcher(new PrecisionColumnTypeMatcher("TIMESTAMP", "WITHOUT\\s+TIME\\s+ZONE"));
			type.setDefaultValueLiteral(getCurrentTimestampFunction()).setLiteral("TIMESTAMP '", "'");
			enableArray(type);
		});
		// Timestamp With Time Zone
		getDbDataTypes().addTimestampWithTimeZone("TIMESTAMPTZ", type -> {
			type.setColumnTypeMatcher(new PrecisionColumnTypeMatcher("TIMESTAMP", "WITH\\s+TIME\\s+ZONE"));
			type.addColumnTypeMatcher(new PrecisionColumnTypeMatcher("TIMESTAMPTZ", ""));
			type.setLiteral("TIMESTAMP WITH TIME ZONE '", "'").setDefaultPrecision(6)
					.setDefaultValueLiteral(getCurrentTimestampFunction());
			enableArray(type);
		});
		// INTERVAL
		getDbDataTypes().addInterval(type -> {
			configureInterval(type);
			type.setDefaultPrecision(null);
			registerIntervalMatcher(type);
			enableArray(type);
		});
		// INTERVAL YEAR
		getDbDataTypes().addIntervalYear(type -> {
			configureInterval(type);
			type.setDefaultPrecision(null);
			registerIntervalMatcher(type);
			type.setCreateFormat("INTERVAL YEAR");
			enableArray(type);
		});
		// INTERVAL MONTH
		getDbDataTypes().addIntervalMonth(type -> {
			configureInterval(type);
			type.setDefaultPrecision(null);
			registerIntervalMatcher(type);
			type.setCreateFormat("INTERVAL MONTH");
			enableArray(type);
		});
		// INTERVAL DAY
		getDbDataTypes().addIntervalDay(type -> {
			configureInterval(type);
			type.setDefaultPrecision(null);
			registerIntervalMatcher(type);
			type.setCreateFormat("INTERVAL DAY");
			enableArray(type);
		});
		// INTERVAL HOUR
		getDbDataTypes().addIntervalHour(type -> {
			configureInterval(type);
			type.setDefaultPrecision(null);
			registerIntervalMatcher(type);
			type.setCreateFormat("INTERVAL HOUR");
			enableArray(type);
		});
		// INTERVAL MINUTE
		getDbDataTypes().addIntervalMinute(type -> {
			configureInterval(type);
			type.setDefaultPrecision(null);
			registerIntervalMatcher(type);
			type.setCreateFormat("INTERVAL MINUTE");
			enableArray(type);
		});
		// INTERVAL SECOND
		getDbDataTypes().addIntervalSecond(type -> {
			configureInterval(type);
			type.setDefaultPrecision(null);
			registerIntervalMatcher(type);
			type.setCreateFormat("INTERVAL SECOND");
			enableArray(type);
		});
		// INTERVAL YEAR TO MONTH
		getDbDataTypes().addIntervalYearToMonth(type -> {
			configureInterval(type);
			type.setDefaultPrecision(null);
			registerIntervalMatcher(type);
			type.setCreateFormat("INTERVAL YEAR TO MONTH");
			enableArray(type);
		});
		// INTERVAL DAY TO HOUR
		getDbDataTypes().addIntervalDayToHour(type -> {
			configureInterval(type);
			type.setDefaultPrecision(null);
			registerIntervalMatcher(type);
			type.setCreateFormat("INTERVAL DAY TO HOUR");
			enableArray(type);
		});
		// INTERVAL DAY TO MINUTE
		getDbDataTypes().addIntervalDayToMinute(type -> {
			configureInterval(type);
			type.setDefaultPrecision(null);
			registerIntervalMatcher(type);
			type.setCreateFormat("INTERVAL DAY TO MINUTE");
			enableArray(type);
		});
		// INTERVAL DAY TO SECOND
		getDbDataTypes().addIntervalDayToSecond(type -> {
			configureInterval(type);
			type.setDefaultPrecision(null);
			registerIntervalMatcher(type);
			type.setDefaultScale(null);
			type.setCreateFormat("INTERVAL DAY TO SECOND");
			enableArray(type);
		});
		// INTERVAL HOUR TO MINUTE
		getDbDataTypes().addIntervalHourToMinute(type -> {
			configureInterval(type);
			type.setDefaultPrecision(null);
			registerIntervalMatcher(type);
			type.setCreateFormat("INTERVAL HOUR TO MINUTE");
			enableArray(type);
		});
		// INTERVAL HOUR TO SECOND
		getDbDataTypes().addIntervalHourToSecond(type -> {
			configureInterval(type);
			type.setDefaultPrecision(null);
			registerIntervalMatcher(type);
			type.setCreateFormat("INTERVAL HOUR TO SECOND");
			enableArray(type);
		});

		// INTERVAL MINUTE TO SECOND
		getDbDataTypes().addIntervalMinuteToSecond(type -> {
			configureInterval(type);
			type.setDefaultPrecision(null);
			registerIntervalMatcher(type);
			type.setCreateFormat("INTERVAL MINUTE TO SECOND");
			enableArray(type);
		});
		// INET
		getDbDataTypes().addInetType(type -> {
			type.setLiteralPrefix("inet '").setLiteralSuffix("'");
			enableArray(type);
		});
		// CIDR
		getDbDataTypes().addCidrType(type -> {
			enableArray(type);
		});
		// MACADDR
		getDbDataTypes().addMacAddrType(type -> {
			enableArray(type);
		});
		// OID
		getDbDataTypes().addRowId("OID", type -> {
			enableArray(type);
		});
		// POINT
		getDbDataTypes().addPointType(type -> {
			type.setJdbcTypeHandler(getPointConverter());
			enableArray(type);
		});
		// CIRCLE
		getDbDataTypes().addCircleType(type -> {
			type.setJdbcTypeHandler(getCircleConverter());
			enableArray(type);
		});
		// BOX
		getDbDataTypes().addBoxType(type -> {
			type.setJdbcTypeHandler(getBoxConverter());
			enableArray(type);
		});
		// LINE
		getDbDataTypes().addLineType(type -> {
			type.setJdbcTypeHandler(getLineConverter());
			enableArray(type);
		});
		// LSEG
		getDbDataTypes().addLsegType(type -> {
			type.setJdbcTypeHandler(getLsegConverter());
			enableArray(type);
		});
		// PATH
		getDbDataTypes().addPathType(type -> {
			type.setJdbcTypeHandler(getPathConverter());
			enableArray(type);
		});
		// POLYGON
		getDbDataTypes().addPolygonType(type -> {
			type.setJdbcTypeHandler(getPolygonConverter());
			enableArray(type);
		});
		//
	}

	private static void configureInterval(final DbDataType<?> type) {
		final var converter = new com.sqlapp.data.db.dialect.postgres.converter.FromPGIntervalConverter();
		type.setJdbcTypeHandler(new PostgresIntervalJdbcTypeHandler(type.getDataType()));
		type.setConverter(converter);
		type.setFormatter(converter);
		type.setLiteral("INTERVAL '", "'");
	}

	@Override
	public String getSqlValueDefinition(final Column column, final Object value) {
		if (column.getDataType() != null && column.getArrayDimension() > 0
				&& column.getDataType().getMetaTtype() == com.sqlapp.data.db.datatype.MetaType.INTERVAL) {
			var scalar = column.clone().setArrayDimension(0);
			return value == null ? "NULL"
					: com.sqlapp.data.db.datatype.IntervalArrays.literal(value,
							com.sqlapp.data.db.datatype.IntervalArrays.dimensions(value),
							leaf -> getSqlValueDefinition(scalar, leaf)) + "::interval"
							+ "[]".repeat(column.getArrayDimension());
		}
		if (value != null && column.getDataType() != null && column.getArrayDimension() == 0
				&& column.getDataType().getMetaTtype() == com.sqlapp.data.db.datatype.MetaType.INTERVAL) {
			final var interval = PostgresIntervalCodec.decode(value);
			if (interval != null)
				PostgresIntervalCodec.encode(interval, column);
			if (interval != null && PostgresIntervalBinary.required(interval)) {
				var chunk = java.time.Duration.ofHours(Integer.MAX_VALUE);
				if (interval.timePart().isNegative())
					chunk = chunk.negated();
				var first = new com.sqlapp.data.interval.IntervalValue(interval.months(), interval.days(), chunk);
				var second = new com.sqlapp.data.interval.IntervalValue(0, 0, interval.timePart().minus(chunk));
				return "(" + super.getSqlValueDefinition(column, first) + " + "
						+ super.getSqlValueDefinition(column, second) + ")";
			}
			return super.getSqlValueDefinition(column, interval);
		}
		return super.getSqlValueDefinition(column, value);
	}

	/**
	 * Postgres固有のPointのコンバータを取得するためのメソッド
	 */
	private JdbcTypeHandler getPointConverter() {
		final DefaultJdbcTypeHandler converter = new DefaultJdbcTypeHandler(java.sql.JDBCType.OTHER);
		converter.setResultSetconverter(new FromPGPointConverter());
		converter.setStatementConverter(new ToPGPointConverter());
		return converter;
	}

	/**
	 * Postgres固有のCircleのコンバータを取得するためのメソッド
	 */
	private JdbcTypeHandler getCircleConverter() {
		final DefaultJdbcTypeHandler converter = new DefaultJdbcTypeHandler(java.sql.JDBCType.OTHER);
		converter.setResultSetconverter(new FromPGCircleConverter());
		converter.setStatementConverter(new ToPGCircleConverter());
		return converter;
	}

	/**
	 * Postgres固有のBoxのコンバータを取得するためのメソッド
	 */
	private JdbcTypeHandler getBoxConverter() {
		final DefaultJdbcTypeHandler converter = new DefaultJdbcTypeHandler(java.sql.JDBCType.OTHER);
		converter.setResultSetconverter(new FromPGBoxConverter());
		converter.setStatementConverter(new ToPGBoxConverter());
		return converter;
	}

	/**
	 * Postgres固有のLsegのコンバータを取得するためのメソッド
	 */
	private JdbcTypeHandler getLsegConverter() {
		final DefaultJdbcTypeHandler converter = new DefaultJdbcTypeHandler(java.sql.JDBCType.OTHER);
		converter.setResultSetconverter(new FromPGLsegConverter());
		converter.setStatementConverter(new ToPGLsegConverter());
		return converter;
	}

	/**
	 * Postgres固有のLineのコンバータを取得するためのメソッド
	 */
	private JdbcTypeHandler getLineConverter() {
		final DefaultJdbcTypeHandler converter = new DefaultJdbcTypeHandler(java.sql.JDBCType.OTHER);
		converter.setResultSetconverter(new FromPGLineConverter());
		converter.setStatementConverter(new ToPGLineConverter());
		return converter;
	}

	/**
	 * Postgres固有のPathのコンバータを取得するためのメソッド
	 */
	private JdbcTypeHandler getPathConverter() {
		final DefaultJdbcTypeHandler converter = new DefaultJdbcTypeHandler(java.sql.JDBCType.OTHER);
		converter.setResultSetconverter(new FromPGPathConverter());
		converter.setStatementConverter(new ToPGPathConverter());
		return converter;
	}

	/**
	 * Postgres固有のPolygonのコンバータを取得するためのメソッド
	 */
	private JdbcTypeHandler getPolygonConverter() {
		final DefaultJdbcTypeHandler converter = new DefaultJdbcTypeHandler(java.sql.JDBCType.OTHER);
		converter.setResultSetconverter(new FromPGPolygonConverter());
		converter.setStatementConverter(new ToPGPolygonConverter());
		return converter;
	}

	/**
	 * DB製品名
	 */
	@Override
	public String getProductName() {
		return "PostgreSQL";
	}

	@Override
	public String getCharacterLengthFunction() {
		return "CHAR_LENGTH";
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.DbDialect#getSimpleName()
	 */
	@Override
	public String getSimpleName() {
		return "postgres";
	}

	/**
	 * {@code nextval} takes the sequence name as a text literal holding SQL
	 * identifier syntax, so pass the name as it would be written in SQL (quoted and
	 * schema-qualified as needed, e.g. {@code "MySchema"."MySeq"}). Single quotes
	 * in it are escaped for the literal.
	 */
	@Override
	public String getSequenceNextValString(final String sequenceName) {
		return "select nextval('" + sequenceName.replace("'", "''") + "')";
	}

	/**
	 * Returns {@code lastval()}: the value most recently obtained by
	 * {@code nextval} in this session for any sequence, which is not necessarily
	 * the inserted row's identity when triggers or defaults use other sequences.
	 * From PostgreSQL 8.2 generated keys are read with {@code RETURNING} instead
	 * (see {@link #supportsInsertReturningResultSet()}).
	 */
	@Override
	public String getIdentitySelectString() {
		return "select lastval()";
	}

	@Override
	public boolean supportsIdentity() {
		return true;
	}

	@Override
	public boolean supportsSequence() {
		return true;
	}

	/**
	 * LIMIT句のサポート
	 */
	@Override
	public boolean supportsLimit() {
		return true;
	}

	/**
	 * Offset句のサポート
	 */
	@Override
	public boolean supportsLimitOffset() {
		return true;
	}

	@Override
	public boolean supportsDropCascade() {
		return true;
	}

	/**
	 * カラムに紐づくSEQUENCEのサポート PostgreSQLのserial4,serial8対策
	 */
	@Override
	public boolean supportsColumnSequence() {
		return true;
	}

	@Override
	public boolean supportsCascadeDelete() {
		return true;
	}

	@Override
	public boolean supportsRuleOnDelete(final CascadeRule rule) {
		return true;
	}

	@Override
	public boolean supportsCascadeUpdate() {
		return true;
	}

	@Override
	public boolean supportsRuleOnUpdate(final CascadeRule rule) {
		return true;
	}

	@Override
	public boolean supportsCascadeRistrict() {
		return true;
	}

	@Override
	public boolean supportsDefaultValueFunction() {
		return true;
	}

	@Override
	public com.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionSupport getDefaultExpressionSupport() {
		return new PostgresDefaultExpressionSupport(this);
	}

	@Override
	public boolean supportsFunctionOverload() {
		return true;
	}

	@Override
	public boolean supportsProcedureOverload() {
		return true;
	}

	@Override
	public DefaultCase getDefaultCase() {
		return DefaultCase.LowerCase;
	}

	@Override
	public String nativeCaseString(final String value) {
		if (isEmpty(value)) {
			return value;
		}
		if (isQuoted(value)) {
			return value;
		}
		return value.toLowerCase();
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.DbDialect#getCatalogReader()
	 */
	@Override
	public CatalogReader getCatalogReader() {
		return new PostgresCatalogReader(this);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.Dialect#createDbOperationFactory()
	 */
	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new PostgresSqlFactoryRegistry(this);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.Dialect#supportsCatalog()
	 */
	@Override
	public boolean supportsCatalog() {
		return true;
	}

	@Override
	public PostgresSqlBuilder createSqlBuilder() {
		return new PostgresSqlBuilder(this);
	}

	@Override
	public PostgresSqlSplitter createSqlSplitter() {
		return new PostgresSqlSplitter(this);
	}

	// Reserved and identifier-sensitive PostgreSQL grammar words. Quoting a word
	// that became reserved in a newer release is also valid on older servers.
	private static final java.util.Set<String> IDENTIFIER_KEYWORDS = java.util.Set.of("all", "analyse", "analyze",
			"and", "any", "array", "as", "asc", "asymmetric", "authorization", "binary", "both", "case", "cast",
			"check", "collate", "collation", "column", "concurrently", "constraint", "create", "cross",
			"current_catalog", "current_date", "current_role", "current_schema", "current_time", "current_timestamp",
			"current_user", "default", "deferrable", "desc", "distinct", "do", "else", "end", "except", "false",
			"fetch", "for", "foreign", "freeze", "from", "full", "grant", "group", "having", "ilike", "in", "initially",
			"inner", "intersect", "into", "is", "isnull", "join", "lateral", "leading", "left", "like", "limit",
			"localtime", "localtimestamp", "natural", "not", "notnull", "null", "offset", "on", "only", "or", "order",
			"outer", "overlaps", "placing", "primary", "references", "returning", "right", "select", "session_user",
			"similar", "some", "symmetric", "system_user", "table", "tablesample", "then", "to", "trailing", "true",
			"union", "unique", "user", "using", "variadic", "verbose", "when", "where", "window", "with");

	@Override
	public boolean needQuote(String target) {
		if (target == null || target.isEmpty() || isQuoted(target))
			return false;
		return IDENTIFIER_KEYWORDS.contains(target.toLowerCase(java.util.Locale.ROOT))
				|| Character.isDigit(target.charAt(0)) || super.needQuote(target);
	}

	@Override
	protected String doQuote(final String target) {
		final StringBuilder builder = new StringBuilder(target.length() + 2);
		builder.append(getOpenQuote()).append(target.replace("\"", "\"\"")).append(getCloseQuote());
		return builder.toString();
	}

	/**
	 * バックスラッシュを含む値は、{@code standard_conforming_strings} の設定に依存しないエスケープ文字列
	 * {@code E'...'} として出力します。
	 */
	@Override
	public String toStringLiteral(final String value) {
		if (value == null) {
			return null;
		}
		checkStringLiteral(value);
		if (value.indexOf('\\') >= 0) {
			return "E'" + value.replace("\\", "\\\\").replace("'", "''") + "'";
		}
		return "'" + value.replace("'", "''") + "'";
	}

	@Override
	public PostgresJdbcHandler createJdbcHandler(final SqlNode sqlNode) {
		final PostgresJdbcHandler jdbcHandler = new PostgresJdbcHandler(sqlNode);
		return jdbcHandler;
	}

	@Override
	public boolean isDdlRollbackable() {
		return true;
	}

	@Override
	public boolean supportsValues() {
		return true;
	}

	@Override
	public boolean supportsRowValueComparison() {
		return true;
	}

	@Override
	public boolean supportsRowValueComparisonIn() {
		return true;
	}

	@Override
	public boolean supportsIndexNullsOrder() {
		return true;
	}

	@Override
	public boolean supportsPartialIndexes() {
		return true;
	}

	/** Before PostgreSQL 18, generated columns are always STORED. */
	@Override
	public boolean supportsVirtualGeneratedColumns() {
		return false;
	}

	/**
	 * {@code CHAR(n)} and {@code VARCHAR(n)} count characters.
	 */
	@Override
	public com.sqlapp.data.db.dialect.CharacterLengthSupport getCharacterLengthSupport(
			final com.sqlapp.data.db.datatype.DataType dataType) {
		return com.sqlapp.data.db.dialect.CharacterLengthSupport.CHARACTERS;
	}

	/**
	 * PostgreSQL: derived tables require an alias; dollar-quoted strings, E'...'
	 * escape strings and nested block comments are recognized.
	 * PostgreSQL-compatible dialects inherit this declaration.
	 */
	@Override
	public CountSqlSyntax getCountSqlSyntax() {
		return CountSqlSyntax.builder().dollarQuotedStrings(true).nestedBlockComments(true).build();
	}

	@Override
	public boolean supportsSequencePreallocation() {
		return true;
	}
}
