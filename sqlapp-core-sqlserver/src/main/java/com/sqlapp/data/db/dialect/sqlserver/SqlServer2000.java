/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-sqlserver.
 *
 * sqlapp-core-sqlserver is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-sqlserver is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-sqlserver.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.sqlserver;

import static com.sqlapp.data.db.datatype.DataType.CHAR;
import static com.sqlapp.data.db.datatype.DataType.DATETIME;
import static com.sqlapp.data.db.datatype.DataType.NCHAR;
import static com.sqlapp.data.db.datatype.DataType.NVARCHAR;
import static com.sqlapp.data.db.datatype.DataType.SMALLDATETIME;
import static com.sqlapp.data.db.datatype.DataType.VARCHAR;
import static com.sqlapp.util.CommonUtils.LEN_1GB;
import static com.sqlapp.util.CommonUtils.LEN_2GB;
import static com.sqlapp.util.CommonUtils.isEmpty;
import static com.sqlapp.util.CommonUtils.size;

import java.util.function.Function;
import java.util.function.Supplier;

import com.sqlapp.data.converter.BooleanConverter;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.datatype.FloatType;
import com.sqlapp.data.db.datatype.util.ColumnTypeMatcher;
import com.sqlapp.data.db.dialect.DefaultCase;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.sqlserver.db.datatype.util.SqlServerNumberColumnTypeMatcher;
import com.sqlapp.data.db.dialect.sqlserver.metadata.SqlServer2000CatalogReader;
import com.sqlapp.data.db.dialect.sqlserver.sql.SqlServerSqlFactoryRegistry;
import com.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import com.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlSplitter;
import com.sqlapp.data.db.dialect.util.SqlTerminator;
import com.sqlapp.data.db.metadata.CatalogReader;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.schemas.CascadeRule;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.sql.count.CountSqlSyntax;
import com.sqlapp.util.CommonUtils;

/**
 * SqlServer2000固有情報クラス
 * 
 * @author SATOH
 * 
 */
public class SqlServer2000 extends Dialect {
	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = 3840025482658828284L;

	/**
	 * A static server cursor. With a forward-only result, the driver loads all
	 * remaining rows into memory before the next statement on the connection. The
	 * driver-specific forward-only server cursor is not used: it is dynamic, so
	 * updating an ORDER BY column returns the same row again.
	 */
	@Override
	public com.sqlapp.jdbc.sql.ResultSetType getTreeRootResultSetType() {
		return com.sqlapp.jdbc.sql.ResultSetType.TYPE_SCROLL_INSENSITIVE;
	}

	protected SqlServer2000(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	protected static final Function<ColumnTypeMatcher, ColumnTypeMatcher> numberColumnTypeMatcherConverter = (
			matcher) -> new SqlServerNumberColumnTypeMatcher(matcher);

	/**
	 * データ型の登録
	 */
	@Override
	protected void registerDataType() {
		// CHAR
		getDbDataTypes().addChar(8000);
		// VARCHAR
		getDbDataTypes().addVarchar(8000);
		// LONGVARCHAR
		getDbDataTypes().addLongVarchar("TEXT", LEN_2GB - 1, type -> {
			type.setCreateFormat("TEXT").setDefaultLength(LEN_2GB - 1).setFixedLength(false);
		});
		// NCHAR
		getDbDataTypes().addNChar(4000);
		// NVARCHAR
		getDbDataTypes().addNVarchar(4000);
		// LONGVARCHAR
		getDbDataTypes().addLongNVarchar("NTEXT", LEN_1GB - 1, type -> {
			type.setColumnTypeMatcher(new String[] { "NTEXT", "NATIONAL TEXT" });
			type.setCreateFormat("NTEXT").setDefaultLength(LEN_1GB - 1).setFixedLength(false);
		});
		// BINARY
		getDbDataTypes().addBinary(8000, type -> {
			type.setLiteral("0x", "");
		});
		// VARBINARY
		getDbDataTypes().addVarBinary(8000, type -> {
			type.setLiteral("0x", "");
		});
		// BLOB
		getDbDataTypes().addBlob("IMAGE", LEN_2GB - 1, type -> {
			type.setCreateFormat("IMAGE").setLiteral("0x", "");
		});
		// Bit
		getDbDataTypes().addBoolean("BIT", type -> {
			final BooleanConverter booleanConverter = new BooleanConverter();
			booleanConverter.setFalseString("0");
			booleanConverter.setTrueString("1");
			type.setConverter(booleanConverter);
		});
		// SByte
		getDbDataTypes().addTinyInt("SMALLINT", type -> {
			type.clearColumnTypeMatchers();
		});
		getDbDataTypes().addUTinyInt("TINYINT", type -> {
			type.convertColumnTypeMatchers(numberColumnTypeMatcherConverter);
		});
		// SMALLINT
		getDbDataTypes().addSmallInt(type -> {
			type.convertColumnTypeMatchers(numberColumnTypeMatcherConverter);
		});
		// INT
		getDbDataTypes().addInt(type -> {
			type.convertColumnTypeMatchers(numberColumnTypeMatcherConverter);
		});
		// Int64
		getDbDataTypes().addBigInt(type -> {
			type.convertColumnTypeMatchers(numberColumnTypeMatcherConverter);
		});
		// GUID
		getDbDataTypes().addUUID("UNIQUEIDENTIFIER", type -> {
			type.setLiteral("'", "'").setDefaultValueLiteral("NEWID()");
		});
		// Single
		getDbDataTypes().addReal(type -> {
		});
		// Single
		getDbDataTypes().addFloat(53);
		FloatType.class.cast(getDbDataTypes().getDbType(DataType.FLOAT)).setDefaultPrecision(53);
		// SmallDateTime
		getDbDataTypes().addSmallDateTime(type -> {
			type.setLiteral("{ts '", "'}").setCreateFormat("SMALLDATETIME")
					.setDefaultValueLiteral(getCurrentDateTimeFunction());
		});
		// DateTime
		getDbDataTypes().addDateTime(type -> {
			type.setLiteral("{ts '", "'}").setCreateFormat("DATETIME")
					.setDefaultValueLiteral(getCurrentDateTimeFunction());
		});
		// SmallMoney
		getDbDataTypes().addSmallMoney("SMALLMONEY", type -> {
		});
		// Money
		getDbDataTypes().addMoney("MONEY", type -> {
		});
		// Decimal
		getDbDataTypes().addDecimal(type -> {
			type.addColumnTypeMatcher("DEC");
			type.setMaxPrecision(38).setDefaultPrecision(18).setDefaultScale(0);
		});
		// Numeric
		getDbDataTypes().addNumeric(type -> {
			type.setMaxPrecision(38).setDefaultPrecision(18).setDefaultScale(0);
		});
		// 行バージョン型
		getDbDataTypes().addRowVersion("TIMESTAMP", type -> {
			type.setColumnTypeMatcher("TIMESTAMP", "ROWVERSION");
			type.setLiteral("0x", "");
		});
		// SYSNAME型
		getDbDataTypes().addSqlIdentifierType("SYSNAME");
		// ANYDATA
		getDbDataTypes().addAnyData("SQL_VARIANT");
		// 推奨される型の登録
		getDbDataTypes().registerRecommend(CHAR, NVARCHAR);
		getDbDataTypes().registerRecommend(NCHAR, NVARCHAR);
		getDbDataTypes().registerRecommend(VARCHAR, NVARCHAR);
		getDbDataTypes().registerRecommend(SMALLDATETIME, DATETIME);
	}

	/**
	 * DB製品名
	 */
	@Override
	public String getProductName() {
		return "Microsoft SQL Server";
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.DbDialect#getSimpleName()
	 */
	@Override
	public String getSimpleName() {
		return "sqlserver";
	}

	@Override
	public boolean supportsWith() {
		return false;
	}

	/**
	 * TOP句のサポート
	 */
	@Override
	public boolean supportsTop() {
		return true;
	}

	@Override
	public String getIdentitySelectString() {
		return "select SCOPE_IDENTITY()";
	}

	@Override
	public boolean supportsIdentity() {
		return true;
	}

	@Override
	public String getIdentityColumnString() {
		return "IDENTITY NOT NULL";
	}

	/**
	 * DBカタログのサポート
	 */
	@Override
	public boolean supportsCatalog() {
		return true;
	}

	/**
	 * DBスキーマのサポート
	 */
	@Override
	public boolean supportsSchema() {
		return false;
	}

	@Override
	public boolean recommendsNTypeChar() {
		return true;
	}

	@Override
	public char getCloseQuote() {
		return ']';
	}

	@Override
	public char getOpenQuote() {
		return '[';
	}

	@Override
	public DefaultCase getDefaultCase() {
		return DefaultCase.NonConvert;
	}

	@Override
	public String getCurrentDateFunction() {
		return "CAST(CONVERT(VARCHAR(10),CURRENT_TIMESTAMP,121) AS DATETIME)";
	}

	/**
	 * 現在日時の取得関数
	 */
	@Override
	public String getCurrentDateTimeFunction() {
		return "CURRENT_TIMESTAMP";
	}

	/**
	 * 現在日時(Timestamp)の取得関数
	 */
	@Override
	public String getCurrentTimestampFunction() {
		return "CURRENT_TIMESTAMP";
	}

	/**
	 * 現在日時(Timestamp)タイムゾーン付きの取得関数
	 */
	@Override
	public String getCurrentTimestampWithTimeZoneFunction() {
		return "CURRENT_TIMESTAMP";
	}

	@Override
	public String defaultSchema() {
		return "dbo";
	}

	@Override
	public boolean supportsCascadeDelete() {
		return true;
	}

	@Override
	public boolean supportsDefaultValueFunction() {
		return true;
	}

	@Override
	public com.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionSupport getDefaultExpressionSupport() {
		return new SqlServerDefaultExpressionSupport(this);
	}

	/**
	 * 計算列(col AS (expr))のサポート
	 */
	@Override
	public boolean supportsColumnFormula() {
		return true;
	}

	/**
	 * SQL ServerのDROP TABLEにはCASCADE CONSTRAINTSが無い
	 */
	@Override
	public boolean supportsDropCascade() {
		return false;
	}

	@Override
	public boolean supportsFunctionOverload() {
		return false;
	}

	@Override
	public boolean supportsProcedureOverload() {
		return false;
	}

	/**
	 * SQL Server 2000はNO ACTIONとCASCADEのみ(SET NULL/SET DEFAULTは2005以降)
	 */
	@Override
	public boolean supportsRuleOnDelete(final CascadeRule rule) {
		return rule == CascadeRule.None || rule == CascadeRule.Cascade;
	}

	@Override
	public boolean supportsCascadeUpdate() {
		return true;
	}

	/**
	 * SQL Server 2000はNO ACTIONとCASCADEのみ(SET NULL/SET DEFAULTは2005以降)
	 */
	@Override
	public boolean supportsRuleOnUpdate(final CascadeRule rule) {
		return rule == CascadeRule.None || rule == CascadeRule.Cascade;
	}

	/**
	 * インデックス名のテーブルスコープ
	 */
	@Override
	public boolean supportsIndexNameTableScope() {
		return true;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.DbDialect#storesMixedCaseIdentifiers()
	 */
	@Override
	public boolean storesMixedCaseIdentifiers() {
		return true;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see
	 * com.sqlapp.data.db.dialect.Dialect#isOptimisticLockColumn(com.sqlapp.data.
	 * schemas.Column)
	 */
	@Override
	public boolean isOptimisticLockColumn(final Column column) {
		if (column.getDataType() == DataType.ROWVERSION) {
			return true;
		}
		if (column.getDataType().isBinary() && column.getName().equalsIgnoreCase("TIMESTAMP")) {
			return true;
		}
		return super.isOptimisticLockColumn(column);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.DbDialect#getCatalogReader()
	 */
	@Override
	public CatalogReader getCatalogReader() {
		return new SqlServer2000CatalogReader(this);
	}

	@Override
	public String getObjectFullName(final String catalogName, final String schemaName, final String objectName) {
		final StringBuilder builder = new StringBuilder(size(catalogName) + size(schemaName) + size(objectName) + 2);
		if (!isEmpty(catalogName)) {
			builder.append(catalogName);
			builder.append('.');
			if (!isEmpty(schemaName)) {
				builder.append(schemaName);
			}
			builder.append('.');
		} else {
			if (!isEmpty(schemaName)) {
				builder.append(schemaName);
				builder.append('.');
			}
		}
		builder.append(objectName);
		return builder.toString();
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new SqlServerSqlFactoryRegistry(this);
	}

	@Override
	public SqlServerSqlBuilder createSqlBuilder() {
		return new SqlServerSqlBuilder(this);
	}

	@Override
	public SqlServerSqlSplitter createSqlSplitter() {
		return new SqlServerSqlSplitter(this);
	}

	@Override
	protected String doQuote(final String target) {
		final StringBuilder builder = new StringBuilder(target.length() + 2);
		builder.append(getOpenQuote()).append(target.replace("]", "]]")).append(getCloseQuote());
		return builder.toString();
	}

	@Override
	public void setChangeAndResetSqlDelimiter(final String sql, final SqlTerminator sqlTerminator) {
		if (!sql.contains(";")) {
			return;
		}
		sqlTerminator.setTerminator("GO");
		sqlTerminator.setEndStatementTerminator("GO");
	}

	@Override
	public String getTemporaryTableName(final Table table, String prefix, String suffix, boolean witSchema) {
		String name = null;
		if (!CommonUtils.isEmpty(prefix)) {
			name = prefix + table.getName();
		} else {
			name = table.getName();
		}
		if (!CommonUtils.isEmpty(suffix)) {
			name = name + suffix;
		}
		// SQL Serverの一時テーブルは#(ローカル)または##(グローバル)で始まる必要がある
		if (!name.startsWith("#")) {
			name = "#" + name;
		}
		return getObjectFullName(name);
	}

	@Override
	public String getSelectDummyTableName() {
		return null;
	}

	@Override
	public boolean isDdlRollbackable() {
		return true;
	}

	/**
	 * SQL Serverは文字列リテラル内のバックスラッシュを特別扱いしないため、標準SQLの文字列リテラルとして出力します。
	 * ただし行末のバックスラッシュは行の継続として扱われるため、バックスラッシュの直後に改行がある値は 改行が取り除かれます（リテラルの外には出ません）。
	 */
	@Override
	public String toStringLiteral(final String value) {
		return toStandardStringLiteral(value);
	}

	/**
	 * A computed column is {@code name AS (expression)}; its type follows the
	 * expression.
	 */
	@Override
	public boolean declaresComputedColumnType() {
		return false;
	}

	/**
	 * {@code VARCHAR(n)} counts bytes, also with UTF-8 collations;
	 * {@code NVARCHAR(n)} counts UTF-16 code units.
	 */
	@Override
	public com.sqlapp.data.db.dialect.CharacterLengthSupport getCharacterLengthSupport(
			final com.sqlapp.data.db.datatype.DataType dataType) {
		return com.sqlapp.data.db.dialect.CharacterLengthSupport.NATIONAL_TYPES;
	}

	/**
	 * SQL Server: COUNT_BIG(*) returns a bigint count; ORDER BY is illegal in a
	 * derived table without TOP/OFFSET and derived columns must be named; bracket
	 * identifiers are recognized.
	 */
	@Override
	public CountSqlSyntax getCountSqlSyntax() {
		return CountSqlSyntax.builder().countExpression("COUNT_BIG(*)").orderByAllowedInDerivedTable(false)
				.unnamedColumnsAllowed(false).bracketQuotedIdentifiers(true).build();
	}

	/**
	 * Explicit identity values need {@code SET IDENTITY_INSERT table ON}.
	 */
	@Override
	public boolean requiresSessionSettingForExplicitIdentityValues() {
		return true;
	}
}
