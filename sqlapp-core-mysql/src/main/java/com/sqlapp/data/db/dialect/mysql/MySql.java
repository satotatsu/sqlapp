/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-mysql.
 *
 * sqlapp-core-mysql is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-mysql is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-mysql.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.mysql;

import static com.sqlapp.util.CommonUtils.LEN_16MB;
import static com.sqlapp.util.CommonUtils.LEN_4GB;
import static com.sqlapp.util.CommonUtils.LEN_64KB;
import static com.sqlapp.util.CommonUtils.isEmpty;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.function.Supplier;
import java.util.Optional;
import java.util.Locale;

import com.sqlapp.data.converter.Converters;
import com.sqlapp.data.db.datatype.util.ColumnTypeMatcher;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.datatype.FloatType;
import com.sqlapp.data.db.datatype.util.TypeInformation;
import com.sqlapp.data.db.dialect.mysql.util.MySqlSpatialReference;
import com.sqlapp.data.db.dialect.DefaultCase;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.mysql.db.datatype.util.MysqlNumberColumnTypeMatcher;
import com.sqlapp.data.db.dialect.mysql.db.datatype.util.MysqlUnsignedNumberColumnTypeMatcher;
import com.sqlapp.data.db.dialect.mysql.metadata.MySqlCatalogReader;
import com.sqlapp.data.db.dialect.mysql.sql.MySqlSqlFactoryRegistry;
import com.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import com.sqlapp.data.db.dialect.mysql.util.MySqlSqlSplitter;
import com.sqlapp.data.db.dialect.util.SqlTerminator;
import com.sqlapp.data.db.metadata.CatalogReader;
import com.sqlapp.data.db.sql.NativeUpsertStrategy;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.schemas.CascadeRule;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.jdbc.sql.count.CountSqlSyntax;

/**
 * MySql
 * 
 * @author SATOH
 * 
 */
public class MySql extends Dialect {
	/**
	 * MySQL defines BOOLEAN as TINYINT(1) and reports BOOLEAN columns as
	 * tinyint(1).
	 */
	private static final java.util.regex.Pattern BOOLEAN_TINYINT = java.util.regex.Pattern
			.compile("\\s*tinyint\\s*\\(\\s*1\\s*\\)\\s*", java.util.regex.Pattern.CASE_INSENSITIVE);

	private boolean numericTinyInt1;

	/**
	 * Returns the configured interpretation; existing dialects default to BOOLEAN.
	 */
	public final MySqlTinyInt1Mapping getTinyInt1Mapping() {
		return numericTinyInt1 ? MySqlTinyInt1Mapping.NUMERIC : MySqlTinyInt1Mapping.BOOLEAN;
	}

	/** Used by version factories only on newly constructed numeric dialects. */
	protected final void useNumericTinyInt1Mapping() {
		numericTinyInt1 = true;
	}

	/** Builds a numeric variant without changing an existing shared dialect. */
	protected static <T extends MySql> T createNumericTinyInt1Dialect(final Supplier<T> factory) {
		final T dialect = factory.get();
		dialect.useNumericTinyInt1Mapping();
		return dialect;
	}

	@Override
	public boolean setDbType(final DataType dataType, final String productDataType, final Long lengthOrPrecision,
			final Integer scale, final com.sqlapp.data.schemas.properties.DataTypeLengthProperties<?> column) {
		if (productDataType != null && BOOLEAN_TINYINT.matcher(productDataType).matches()) {
			if (numericTinyInt1)
				return super.setDbType(DataType.TINYINT, productDataType, lengthOrPrecision, scale, column);
			return super.setDbType(DataType.BOOLEAN, "BOOLEAN", null, null, column);
		}
		return super.setDbType(dataType, productDataType, lengthOrPrecision, scale, column);
	}

	@Override
	public Optional<TypeInformation> matchDbType(DataType dataType, String productDataType, Long lengthOrPrecision,
			Integer scale) {
		Optional<TypeInformation> result = super.matchDbType(dataType, productDataType, lengthOrPrecision, scale);
		if (MySqlSpatialReference.isSpatialType(productDataType)) {
			result.filter(info -> info.getDataType().orElse(null) == DataType.GEOMETRY)
					.ifPresent(info -> info.setDataTypeName(productDataType.trim().toUpperCase(Locale.ROOT)));
		}
		return result;
	}

	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = -3303539585921104825L;

	protected MySql(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	/**
	 * データ型の登録
	 */
	@Override
	protected void registerDataType() {
		// CHAR
		getDbDataTypes().addChar(255);
		// VARCHAR
		getDbDataTypes().addVarchar(65535);
		// LONGVARCHAR
		getDbDataTypes().addLongVarchar("TINYTEXT", 255, type -> {
			type.setCreateFormat("TINYTEXT");
		});
		getDbDataTypes().addLongVarchar("TEXT", LEN_64KB - 1, type -> {
			type.setCreateFormat("TEXT");
		});
		getDbDataTypes().addLongVarchar("MEDIUMTEXT", LEN_16MB - 1, type -> {
			type.setCreateFormat("MEDIUMTEXT");
		});
		getDbDataTypes().addLongVarchar("LONGTEXT", LEN_4GB - 1, type -> {
			type.setCreateFormat("LONGTEXT");
		});
		// BINARY
		getDbDataTypes().addBinary(255, type -> {
		});
		// VARBINARY
		getDbDataTypes().addVarBinary(65535, type -> {
		});
		// BLOB
		getDbDataTypes().addBlob("TINYBLOB", 255, type -> {
			type.setCreateFormat("TINYBLOB");
		});
		getDbDataTypes().addBlob("BLOB", LEN_64KB - 1, type -> {
		});
		getDbDataTypes().addBlob("MEDIUMBLOB", LEN_16MB - 1, type -> {
			type.setCreateFormat("MEDIUMBLOB");
		});
		getDbDataTypes().addBlob("LONGBLOB", LEN_4GB - 1, type -> {
			type.setCreateFormat("LONGBLOB");
		});
		// BIT(n): bit-field of 1 to 64 bits, held as a bit string such as "0101".
		getDbDataTypes().addBit("BIT", 64, type -> {
			type.setLiteral("b'", "'").setDefaultValueLiteral("b'0'");
			type.setJdbcTypeHandler(new MySqlBitStringJdbcTypeHandler());
		});
		// BOOLEAN is a synonym for TINYINT(1); see setDbType for reading tinyint(1).
		getDbDataTypes().addBoolean("BOOLEAN", type -> {
		});

		// Int8
		getDbDataTypes().addTinyInt(type -> {
			type.setJdbcTypeHandler(new MySqlTinyIntJdbcTypeHandler(false));
			type.clearColumnTypeMatchers();
			type.addColumnTypeMatcher(createNumberColumnTypeMatcher("TINYINT"));
		});
		// Int16
		getDbDataTypes().addSmallInt(type -> {
			type.clearColumnTypeMatchers();
			type.addColumnTypeMatcher(createNumberColumnTypeMatcher("SMALLINT"));
		});
		// Int24
		getDbDataTypes().addMediumInt(type -> {
			type.clearColumnTypeMatchers();
			type.addColumnTypeMatcher(createNumberColumnTypeMatcher("MEDIUMINT"));
		});
		// Int32
		getDbDataTypes().addInt(type -> {
			type.clearColumnTypeMatchers();
			type.addColumnTypeMatcher(createNumberColumnTypeMatcher("INT", "INTEGER"));
		});
		// Int64
		getDbDataTypes().addBigInt(type -> {
			type.clearColumnTypeMatchers();
			type.addColumnTypeMatcher(createNumberColumnTypeMatcher("BIGINT"));
		});
		// UTINYINT
		getDbDataTypes().addUTinyInt(type -> {
			type.setJdbcTypeHandler(new MySqlTinyIntJdbcTypeHandler(true));
			type.clearColumnTypeMatchers();
			type.addColumnTypeMatcher(createNumberColumnTypeMatcher("UTINYINT"));
			type.addColumnTypeMatcher(createUnsignedNumberColumnTypeMatcher("TINYINT"));
		});
		// UInt16
		getDbDataTypes().addUSmallInt(type -> {
			type.clearColumnTypeMatchers();
			type.addColumnTypeMatcher(createNumberColumnTypeMatcher("USMALLINT"));
			type.addColumnTypeMatcher(createUnsignedNumberColumnTypeMatcher("SMALLINT"));
		});
		// UInt24
		getDbDataTypes().addUMediumInt(type -> {
			type.clearColumnTypeMatchers();
			type.addColumnTypeMatcher(createNumberColumnTypeMatcher("UMEDIUMINT"));
			type.addColumnTypeMatcher(createUnsignedNumberColumnTypeMatcher("MEDIUMINT"));
		});
		// UInt32
		getDbDataTypes().addUInt(type -> {
			type.clearColumnTypeMatchers();
			type.addColumnTypeMatcher(createNumberColumnTypeMatcher("UINT", "UINTEGER"));
			type.addColumnTypeMatcher(createUnsignedNumberColumnTypeMatcher("INT", "INTEGER"));
			type.addColumnTypeMatcher(createUnsignedNumberColumnTypeMatcher("INTEGER"));
		});
		// UInt64
		getDbDataTypes().addUBigInt(type -> {
			type.clearColumnTypeMatchers();
			type.addColumnTypeMatcher(createNumberColumnTypeMatcher("UBIGINT"));
			type.addColumnTypeMatcher(createUnsignedNumberColumnTypeMatcher("BIGINT"));
		});
		// GUID
		getDbDataTypes().addUUID("UUID", type -> {
			type.setAsBinaryType().setCreateFormat("BINARY(16)");
		});
		// Single
		getDbDataTypes().addReal("FLOAT", type -> {
		});
		// Single
		getDbDataTypes().addFloat(53);
		FloatType.class.cast(getDbDataTypes().getDbType(DataType.FLOAT)).setDefaultPrecision(24);
		// Double
		getDbDataTypes().addDouble(type -> {
			type.addColumnTypeMatcher("REAL");
		});
		// Date
		getDbDataTypes().addDate(type -> {
			type.setLiteral("'", "'").setDefaultValueLiteral(getCurrentDateFunction());
		});
		// DateTime
		getDbDataTypes().addTimestamp("DATETIME", type -> {
			type.setJdbcTypeHandler(new MySqlDatetimeJdbcTypeHandler());
			type.setLiteral("'", "'").setCreateFormat("DATETIME").setDefaultValueLiteral(getCurrentDateTimeFunction())
					.setFixedPrecision(false).setConverter(Converters.getDefault().getConverter(java.util.Date.class));
		});
		// Time
		getDbDataTypes().addTime(type -> {
			type.setLiteral("'", "'").setDefaultValueLiteral(getCurrentTimeFunction()).setFixedPrecision(false);
		});
		// Timestamp
		getDbDataTypes().addTimestampVersion("TIMESTAMP", type -> {
			type.setLiteral("'", "'").setCreateFormat("TIMESTAMP")
					.setDefaultValueLiteral(getCurrentTimestampFunction());
		});
		// Decimal
		getDbDataTypes().addDecimal(type -> {
			type.setMaxPrecision(65).setMaxScale(30);
		});
		// Numeric
		getDbDataTypes().addNumeric(type -> {
			type.setMaxPrecision(65).setMaxScale(30);
		});
		getDbDataTypes().addGeometry(type -> {
			type.setJdbcTypeHandler(new MySqlGeometryJdbcTypeHandler()).setJdbcType(java.sql.JDBCType.ARRAY);
			type.addColumnTypeMatcher("POINT", "LINESTRING", "POLYGON", "MULTIPOINT", "MULTILINESTRING", "MULTIPOLYGON",
					"GEOMETRYCOLLECTION", "GEOMCOLLECTION");
		});
		// ENUM
		getDbDataTypes().addEnum();
		// SET
		getDbDataTypes().addSet();
	}

	protected ColumnTypeMatcher createNumberColumnTypeMatcher(String... dataTypeName) {
		return new MysqlNumberColumnTypeMatcher(dataTypeName);
	}

	protected ColumnTypeMatcher createUnsignedNumberColumnTypeMatcher(String... dataTypeName) {
		return new MysqlUnsignedNumberColumnTypeMatcher(dataTypeName);
	}

	@Override
	public com.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionSupport getDefaultExpressionSupport() {
		return new MySqlDefaultExpressionSupport(this);
	}

	/**
	 * DB名
	 */
	@Override
	public String getProductName() {
		return "MySQL";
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
		return "mysql";
	}

	@Override
	public String getSelectDummyTableName() {
		return "DUAL";
	}

	@Override
	public String getIdentitySelectString() {
		return "SELECT LAST_INSERT_ID()";
	}

	@Override
	public boolean supportsIdentity() {
		return true;
	}

	@Override
	public String getIdentityColumnString() {
		return "NOT NULL AUTO_INCREMENT";
	}

	@Override
	public String getIdentityInsertDefaultValue(final Column column) {
		return "default";
	}

	@Override
	public char getCloseQuote() {
		return '`';
	}

	@Override
	public char getOpenQuote() {
		return '`';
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
	public boolean supportsCascadeDelete() {
		return true;
	}

	@Override
	public String getCurrentDateFunction() {
		return "current_date";
	}

	/**
	 * 現在日時の取得関数
	 */
	@Override
	public String getCurrentTimeFunction() {
		return "current_time";
	}

	/**
	 * 現在日時の取得関数
	 */
	@Override
	public String getCurrentDateTimeFunction() {
		return "current_timestamp";
	}

	/**
	 * 現在日時(Timestamp)の取得関数
	 */
	@Override
	public String getCurrentTimestampFunction() {
		return "current_timestamp";
	}

	/**
	 * 現在日時(Timestamp)タイムゾーン付きの取得関数
	 */
	@Override
	public String getCurrentTimestampWithTimeZoneFunction() {
		return null;
	}

	@Override
	public boolean supportsDefaultValueFunction() {
		return false;
	}

	@Override
	public boolean supportsRuleOnDelete(final CascadeRule rule) {
		if (rule == CascadeRule.None || rule == CascadeRule.SetNull || rule == CascadeRule.Cascade) {
			return true;
		}
		return false;
	}

	@Override
	public boolean supportsCascadeUpdate() {
		return true;
	}

	@Override
	public boolean supportsRuleOnUpdate(final CascadeRule rule) {
		if (rule == CascadeRule.None || rule == CascadeRule.SetNull || rule == CascadeRule.Cascade) {
			return true;
		}
		return false;
	}

	/**
	 * インデックス名のテーブルスコープ
	 */
	@Override
	public boolean supportsIndexNameTableScope() {
		return true;
	}

	/**
	 * executeBatch実行時に生成されたキーを戻すことが出来るか?
	 */
	@Override
	public boolean supportsBatchExecuteGeneratedKeys() {
		return true;
	}

	/**
	 * 入力された文字をDBの既定の文字に変換
	 * 
	 */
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
		return new MySqlCatalogReader(this);
	}

	@Override
	public int hashCode() {
		return getProductName().hashCode() + (numericTinyInt1 ? 31 : 0);
	}

	/**
	 * 同値判定
	 */
	@Override
	public boolean equals(final Object obj) {
		if (!super.equals(obj)) {
			return false;
		}
		return numericTinyInt1 == ((MySql) obj).numericTinyInt1;
	}

	/**
	 * DBが入力された文字を大文字、小文字で扱う方法
	 * 
	 */
	@Override
	public DefaultCase getDefaultCase() {
		return DefaultCase.LowerCase;
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new MySqlSqlFactoryRegistry(this);
	}

	@Override
	public MySqlSqlBuilder createSqlBuilder() {
		return new MySqlSqlBuilder(this);
	}

	@Override
	public MySqlSqlSplitter createSqlSplitter() {
		return new MySqlSqlSplitter(this);
	}

	private static String[] DELIMITERS = new String[] { "@", "$", "%", "/", "!" };

	@Override
	public void setChangeAndResetSqlDelimiter(final String sql, final SqlTerminator sqlTerminator) {
		if (!sql.contains(";")) {
			return;
		}
		final String del = getDelimiter(sql, DELIMITERS);
		sqlTerminator.setStartStatementTerminator("delimiter " + del);
		sqlTerminator.setTerminator(del);
		sqlTerminator.setEndStatementTerminator("delimiter ;");
	}

	@Override
	public boolean supportsRowValueComparison() {
		return true;
	}

	@Override
	public boolean supportsRowValueComparisonIn() {
		return true;
	}

	/**
	 * MySQLでは既定でバックスラッシュがエスケープ文字になるため、{@code \} を {@code \\} に、{@code '} を
	 * {@code ''} にエスケープします。{@code NO_BACKSLASH_ESCAPES} が有効な接続でも安全ですが、その場合は
	 * バックスラッシュが2つのまま格納されます。
	 */
	@Override
	public String toStringLiteral(final String value) {
		if (value == null) {
			return null;
		}
		checkStringLiteral(value);
		return "'" + value.replace("\\", "\\\\").replace("'", "''") + "'";
	}

	@Override
	public void setFetchSizeForStream(PreparedStatement statement, int fetchSize) throws SQLException {
		statement.setFetchSize(Integer.MIN_VALUE);
	}

	/**
	 * MySQL and MariaDB index definitions accept BTREE, HASH, RTREE, FULLTEXT and
	 * SPATIAL; other types, such as SQL Server CLUSTERED, are rejected when
	 * generated, so tables from other products drop them.
	 */
	@Override
	public boolean keepsIndexType(final com.sqlapp.data.schemas.Table table, final com.sqlapp.data.schemas.Index index,
			final com.sqlapp.data.schemas.IndexType indexType) {
		return switch (indexType) {
		case BTree, Hash, RTree, FullText, Spatial -> true;
		default -> false;
		};
	}

	/**
	 * {@code CHAR(n)} and {@code VARCHAR(n)} count characters (MySQL 4.1 and
	 * later).
	 */
	@Override
	public com.sqlapp.data.db.dialect.CharacterLengthSupport getCharacterLengthSupport(
			final com.sqlapp.data.db.datatype.DataType dataType) {
		return com.sqlapp.data.db.dialect.CharacterLengthSupport.CHARACTERS;
	}

	/**
	 * MySQL: derived tables require an alias; backslash escapes, backtick
	 * identifiers and {@code #} comments are recognized.
	 */
	@Override
	public CountSqlSyntax getCountSqlSyntax() {
		return CountSqlSyntax.builder().backslashEscapes(true).backtickQuotedIdentifiers(true).hashLineComments(true)
				.build();
	}

	/**
	 * MySQL {@code INSERT ... ON DUPLICATE KEY UPDATE}, which matches any primary
	 * or unique key.
	 */
	@Override
	public NativeUpsertStrategy getNativeUpsertStrategy() {
		return NativeUpsertStrategy.INSERT_ON_DUPLICATE_KEY;
	}
}
