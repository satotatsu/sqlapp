/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-saphana.
 *
 * sqlapp-core-saphana is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-saphana is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-saphana.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.saphana;

import static com.sqlapp.util.CommonUtils.LEN_2GB;

import java.util.function.Supplier;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.saphana.metadata.SapHanaCatalogReader;
import com.sqlapp.data.db.dialect.saphana.sql.SapHanaSqlFactoryRegistry;
import com.sqlapp.data.db.dialect.saphana.util.SapHanaSqlBuilder;
import com.sqlapp.data.db.dialect.saphana.util.SapHanaSqlSplitter;
import com.sqlapp.data.db.metadata.CatalogReader;
import com.sqlapp.data.db.sql.NativeUpsertStrategy;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.schemas.CascadeRule;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.IdentityGenerationType;
import com.sqlapp.jdbc.sql.count.CountSqlSyntax;
import com.sqlapp.data.schemas.IndexType;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.CommonUtils;

/**
 * SAP HANA固有情報クラス
 * 
 * @author SATOH
 *
 */
public class SapHana extends Dialect {
	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = -2868407251415226663L;

	/**
	 * コンストラクタ
	 */
	protected SapHana(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	/**
	 * データ型の登録
	 */
	@Override
	protected void registerDataType() {
		// ARRAY
		getDbDataTypes().addArray();
		// BOOLEAN
		getDbDataTypes().addBoolean();
		// VARCHAR
		getDbDataTypes().addVarchar(5000);
		// NVARCHAR
		getDbDataTypes().addNVarchar(5000, type -> {
			type.setLiteral("N'", "'");
		});
		// SHORTTEXT
		getDbDataTypes().addSearchableShortText("SHORTTEXT", 5000, type -> {
			type.setLiteral("N'", "'");
		});
		// CLOB
		getDbDataTypes().addClob("CLOB", LEN_2GB);
		// NCLOB
		getDbDataTypes().addNClob("NCLOB", LEN_2GB, type -> {
			type.setLiteral("N'", "'");
		});
		// TEXT
		getDbDataTypes().addSearchableText("TEXT", LEN_2GB, type -> {
			type.setLiteral("N'", "'");
		});
		// ALPHANUM
		getDbDataTypes().addAlphanum(127);
		// VARBINARY
		getDbDataTypes().addVarBinary(5000, type -> {
			type.setLiteral("X'", "'");
		});
		// BLOB
		getDbDataTypes().addBlob("BLOB", LEN_2GB, type -> {
			type.setLiteral("X'", "'");
		});
		// HANA TINYINT is unsigned; signed Java bytes require SMALLINT.
		getDbDataTypes().addUTinyInt("TINYINT", type -> {
		});
		getDbDataTypes().addTinyInt("SMALLINT", type -> {
			// Output mapping for signed bytes only; native SMALLINT must remain SMALLINT.
			type.clearColumnTypeMatchers();
		});
		// Int16
		getDbDataTypes().addSmallInt(type -> {
		});
		// Int32
		getDbDataTypes().addInt("INTEGER", type -> {
		});
		// Int64
		getDbDataTypes().addBigInt(type -> {
		});
		// Single
		getDbDataTypes().addReal("REAL", type -> {
		});
		// Double
		getDbDataTypes().addDouble(type -> {
		});
		// Decimal
		getDbDataTypes().addNumeric("DECIMAL", type -> {
			type.setMaxPrecision(38).setMaxScale(38);
		});
		getDbDataTypes().addDecimal(type -> {
			type.setMaxPrecision(38).setMaxScale(38);
		});
		// SmallDecimal
		getDbDataTypes().addDecimalFloat("SMALLDECIMAL");
		// Date
		getDbDataTypes().addDate(type -> {
			type.setDefaultValueLiteral(getCurrentDateFunction());
		});
		// DateTime
		getDbDataTypes().addDateTime("SECONDDATE", type -> {
			type.setDefaultValueLiteral(getCurrentTimestampFunction());
		});
		// TIMESTAMP
		getDbDataTypes().addTimestamp(type -> {
			// HANA's catalog length is a display width, not a DDL precision.
			type.setCreateFormat("TIMESTAMP");
			type.setDefaultValueLiteral(getCurrentTimestampFunction());
		});
		// Time
		getDbDataTypes().addTime(type -> {
			type.setCreateFormat("TIME");
			type.setDefaultValueLiteral(getCurrentTimeFunction());
		});
		// ST_GEOMETRY, ST_POINT
		getDbDataTypes().addGeometry(SapHanaSpatial.ST_GEOMETRY, type -> {
			type.addColumnTypeMatcher(SapHanaSpatial.ST_POINT);
			type.setJdbcTypeHandler(new SapHanaGeometryJdbcTypeHandler());
		});
		// インデックスタイプ
		this.setIndexTypeName(IndexType.BTree);
		this.setIndexTypeName(IndexType.CPBTree);
		this.setIndexTypeName(IndexType.InvertedValue);
		this.setIndexTypeName(IndexType.InvertedHash);
		this.setIndexTypeName(IndexType.InvertedIndivisual);
	}

	/**
	 * DB名
	 */
	@Override
	public String getProductName() {
		return "SAP HANA";
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.DbDialect#getSimpleName()
	 */
	@Override
	public String getSimpleName() {
		return "hana";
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
		return null;
	}

	@Override
	public boolean supportsIdentity() {
		return true;
	}

	@Override
	public boolean supportsMerge() {
		return true;
	}

	@Override
	public NativeUpsertStrategy getNativeUpsertStrategy() {
		return NativeUpsertStrategy.MERGE_STATEMENT;
	}

	@Override
	public CountSqlSyntax getCountSqlSyntax() {
		return CountSqlSyntax.standard();
	}

	@Override
	public boolean supportsSequence() {
		return true;
	}

	@Override
	public String getSequenceNextValString(final String sequenceName) {
		return "SELECT " + sequenceName + ".NEXTVAL FROM DUMMY";
	}

	@Override
	public boolean supportsLimit() {
		return true;
	}

	@Override
	public boolean supportsLimitOffset() {
		return true;
	}

	@Override
	public boolean supportsWith() {
		return true;
	}

	/**
	 * SAP HANA supports GENERATED ALWAYS AS (expression) columns. The column reader
	 * stores that expression in {@link Column#getFormula()}, so DML must skip those
	 * columns instead of writing the expression as a value.
	 */
	@Override
	public boolean supportsColumnFormula() {
		return true;
	}

	/**
	 * SAP HANA 2.0 accepts up to 65535 parameters per statement and rejects more
	 * with SQL error 307 (verified on HANA express 2.00.088). SAP HANA 1.x is not
	 * supported.
	 */
	@Override
	public int getMaxStatementParameterCount() {
		return 65535;
	}

	@Override
	public String getCurrentDateFunction() {
		return "CURRENT_DATE";
	}

	@Override
	public String getCurrentDateTimeFunction() {
		return "CURRENT_TIMESTAMP";
	}

	@Override
	public String getCurrentTimeWithTimeZoneFunction() {
		return null;
	}

	@Override
	public String getCurrentTimestampWithTimeZoneFunction() {
		return null;
	}

	@Override
	public boolean supportsCascadeDelete() {
		return true;
	}

	@Override
	public boolean supportsCascadeUpdate() {
		return true;
	}

	@Override
	public boolean supportsCascadeRistrict() {
		return true;
	}

	@Override
	public boolean supportsRuleOnDelete(final CascadeRule rule) {
		return rule != null;
	}

	@Override
	public boolean supportsRuleOnUpdate(final CascadeRule rule) {
		return rule != null;
	}

	@Override
	public boolean supportsSchema() {
		return true;
	}

	@Override
	public boolean supportsSequencePreallocation() {
		return true;
	}

	@Override
	public boolean supportsIdentitySequencePreallocation() {
		return true;
	}

	@Override
	public boolean requiresIdentitySequenceForGeneratedKeys() {
		return true;
	}

	@Override
	public String getIdentityInsertDefaultValue(final Column column) {
		return column.getIdentityGenerationType() == IdentityGenerationType.ByDefault ? "DEFAULT" : null;
	}

	@Override
	public String getSelectDummyTableName() {
		return "DUMMY";
	}

	@Override
	public boolean supportsDefaultValueFunction() {
		return false;
	}

	@Override
	public char getCloseQuote() {
		return '"';
	}

	@Override
	public char getOpenQuote() {
		return '"';
	}

	private static final java.util.Set<String> IDENTIFIER_KEYWORDS = java.util.Set.of("ALL", "ALTER", "ARRAY", "AS",
			"AT", "AUTHORIZATION", "BEFORE", "BEGIN", "BETWEEN", "BOTH", "BY", "CASE", "CHAR", "COLLATE", "CONDITION",
			"CONNECT", "CROSS", "CUBE", "CURRENT_CONNECTION", "CURRENT_DATE", "CURRENT_SCHEMA", "CURRENT_TIME",
			"CURRENT_TIMESTAMP", "CURRENT_TRANSACTION_ISOLATION_LEVEL", "CURRENT_USER", "CURRENT_UTCDATE",
			"CURRENT_UTCTIME", "CURRENT_UTCTIMESTAMP", "CURRVAL", "CURSOR", "DECLARE", "DISTINCT", "ELSE", "ELSEIF",
			"EMPTY", "END", "EXCEPT", "EXCEPTION", "EXEC", "FALSE", "FILTER", "FOR", "FROM", "FULL", "GROUP",
			"GROUPING", "HAVING", "IF", "IN", "INNER", "INOUT", "INTERSECT", "INTO", "IS", "JOIN", "LATERAL", "LEADING",
			"LEFT", "LIMIT", "LOOP", "MINUS", "NATURAL", "NCHAR", "NEXTVAL", "NO", "NOT", "NULL", "OF", "ON", "ORDER",
			"OUT", "OVER", "PRIOR", "RECURSIVE", "RETURN", "RETURNS", "REVERSE", "RIGHT", "ROLLUP", "ROW", "ROWID",
			"SELECT", "SESSION_USER", "SET", "SQL", "START", "SYSUUID", "TABLE", "TABLESAMPLE", "TO", "TOP", "TRAILING",
			"TRUE", "UNION", "UNKNOWN", "UNNEST", "USING", "UTCTIMESTAMP", "VALUES", "WHEN", "WHERE", "WHILE", "WINDOW",
			"WITH", "WITHIN");

	@Override
	public boolean needQuote(final String target) {
		if (target == null || target.isEmpty() || isQuoted(target)) {
			return false;
		}
		return IDENTIFIER_KEYWORDS.contains(target.toUpperCase(java.util.Locale.ROOT))
				|| !Character.isLetter(target.charAt(0)) || super.needQuote(target);
	}

	@Override
	protected String doQuote(final String target) {
		return "\"" + target.replace("\"", "\"\"") + "\"";
	}

	@Override
	public boolean supportsDropCascade() {
		return true;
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
	 * @see com.sqlapp.data.db.dialect.DbDialect#getCatalogReader()
	 */
	@Override
	public CatalogReader getCatalogReader() {
		return new SapHanaCatalogReader(this);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.DbDialect#equals(java.lang.Object)
	 */
	@Override
	public boolean equals(final Object obj) {
		if (!super.equals(obj)) {
			return false;
		}
		return true;
	}

	@Override
	public boolean recommendsNTypeChar() {
		return true;
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new SapHanaSqlFactoryRegistry(this);
	}

	@Override
	public SapHanaSqlBuilder createSqlBuilder() {
		return new SapHanaSqlBuilder(this);
	}

	@Override
	public SapHanaSqlSplitter createSqlSplitter() {
		return new SapHanaSqlSplitter(this);
	}

	@Override
	public String getTemporaryTableName(final Table table, String prefix, String suffix, boolean witSchema) {
		String name = null;
		if (!CommonUtils.isEmpty(prefix)) {
			name = prefix + table.getName();
		} else {
			name = "#" + table.getName();
		}
		if (!CommonUtils.isEmpty(suffix)) {
			name = name + suffix;
		}
		return getObjectFullName(name);
	}

	/**
	 * SAP HANAは文字列リテラル内のバックスラッシュを特別扱いしないため、標準SQLの文字列リテラルとして出力します。
	 */
	@Override
	public String toStringLiteral(final String value) {
		return toStandardStringLiteral(value);
	}

	/**
	 * {@code NVARCHAR(n)} counts Unicode characters; {@code VARCHAR} is ASCII on
	 * SAP HANA 2.
	 */
	@Override
	public com.sqlapp.data.db.dialect.CharacterLengthSupport getCharacterLengthSupport(
			final com.sqlapp.data.db.datatype.DataType dataType) {
		return com.sqlapp.data.db.dialect.CharacterLengthSupport.NATIONAL_TYPES;
	}
}
