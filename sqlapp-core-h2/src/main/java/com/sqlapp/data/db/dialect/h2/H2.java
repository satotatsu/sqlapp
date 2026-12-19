/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-h2.
 *
 * sqlapp-core-h2 is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-h2 is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-h2.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.h2;

import static com.sqlapp.util.CommonUtils.LEN_2GB;

import java.util.function.Supplier;

import com.sqlapp.data.db.datatype.util.LengthColumnTypeMatcher;
import com.sqlapp.data.db.datatype.util.PrecisionColumnTypeMatcher;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.h2.metadata.H2CatalogReader;
import com.sqlapp.data.db.dialect.h2.sql.H2SqlFactoryRegistry;
import com.sqlapp.data.db.dialect.h2.util.H2SqlBuilder;
import com.sqlapp.data.db.dialect.h2.util.H2SqlSplitter;
import com.sqlapp.data.db.dialect.util.GeometryUtils;
import com.sqlapp.data.db.metadata.CatalogReader;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.schemas.CascadeRule;
import com.sqlapp.jdbc.sql.count.CountSqlSyntax;

/**
 * H2
 * 
 * @author satoh
 * 
 */
public class H2 extends Dialect {
	@Override
	protected com.sqlapp.data.db.dialect.ColumnMigration.Result convertColumnForMigration(
			final com.sqlapp.data.schemas.Column source) {
		return migrateNativeTimestamp(source, 6, false, null);
	}

	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = -6420560614725995097L;

	private static final long SIZE_MAX = LEN_2GB - 1;
	/**
	 * システム予約スキーマ
	 */
	private final String[] SYSTEM_SCHEMA = new String[] { "INFORMATION_SCHEMA" };
	// H2 parser keywords; keep identifiers portable across 1.x and 2.x selections.
	private static final java.util.Set<String> KEYWORDS = java.util.Set
			.of(("ALL AND ANY ARRAY AS ASYMMETRIC AUTHORIZATION BETWEEN CASE CAST CHECK CONSTRAINT CROSS "
					+ "CURRENT_CATALOG CURRENT_DATE CURRENT_PATH CURRENT_ROLE CURRENT_SCHEMA CURRENT_TIME CURRENT_TIMESTAMP CURRENT_USER "
					+ "DAY DEFAULT DISTINCT ELSE END EXCEPT EXISTS FALSE FETCH FOR FOREIGN FROM FULL GROUP HAVING HOUR IF IN INNER "
					+ "INTERSECT INTERVAL IS JOIN KEY LEFT LIKE LIMIT LOCALTIME LOCALTIMESTAMP MINUS MINUTE MONTH NATURAL NOT NULL "
					+ "OFFSET ON OR ORDER PRIMARY QUALIFY RIGHT ROW ROWNUM SECOND SELECT SESSION_USER SET SOME SYMMETRIC SYSTEM_USER "
					+ "TABLE TO TRUE UESCAPE UNION UNIQUE UNKNOWN USER USING VALUE VALUES WHEN WHERE WINDOW WITH YEAR _ROWID_ "
					+ "BOTH GROUPS ILIKE LEADING OVER PARTITION RANGE REGEXP ROWS TOP TRAILING").split(" "));

	protected H2(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	/**
	 * データ型の登録
	 */
	@Override
	protected void registerDataType() {
		// ARRAY
		getDbDataTypes().addArray();
		// ENUM
		getDbDataTypes().addEnum();
		// CHAR
		getDbDataTypes().addChar(SIZE_MAX);
		// VARCHAR
		getDbDataTypes().addVarchar(SIZE_MAX, type -> {
			type.addColumnTypeMatcher(
					new LengthColumnTypeMatcher("(VARCHAR2|VARCHAR_CASESENSITIVE)", "FOR\\s+BIT\\s+DATA"));
		});
		// VARCHAR IGNORECASE
		getDbDataTypes().addVarcharIgnoreCase(SIZE_MAX, type -> {
		});
		// LONG VARCHAR
		getDbDataTypes().addLongVarchar(SIZE_MAX);
		// CLOB
		getDbDataTypes().addClob("CLOB", SIZE_MAX);
		// NCHAR(CHARと同じ)
		getDbDataTypes().addNChar(SIZE_MAX, type -> {
			type.setLiteral("'", "'");
		});
		// NVARCHAR(VARCHARと同じ)
		getDbDataTypes().addNVarchar(SIZE_MAX, type -> {
			type.addColumnTypeMatcher(
					new LengthColumnTypeMatcher("(NVARCHAR2|NVARCHAR_CASESENSITIVE)", "FOR\\s+BIT\\s+DATA"));
			type.setLiteral("'", "'");
		});
		// NCLOB(CLOBと同じ)
		getDbDataTypes().addNClob("NCLOB", SIZE_MAX, type -> {
			type.setLiteral("'", "'");
		});
		// BINARY
		getDbDataTypes().addBinary("BINARY", SIZE_MAX, type -> {
			type.setLiteral("X'", "'");
		});
		// VARBINARY
		getDbDataTypes().addVarBinary("VARBINARY", SIZE_MAX, type -> {
			type.addColumnTypeMatcher(new LengthColumnTypeMatcher("BINARY\\s+VARYING", ""));
			type.setLiteral("X'", "'");
		});
		// LONGVARBINARY
		getDbDataTypes().addLongVarBinary("LONGVARBINARY", SIZE_MAX, type -> {
			type.setColumnTypeMatcher(new LengthColumnTypeMatcher("(RAW|BYTEA)", ""));
			type.setLiteral("X'", "'");
		});
		// BLOB
		getDbDataTypes().addBlob("BLOB", LEN_2GB - 1, type -> {
			type.setLiteral("X'", "'");
		});
		// Boolean
		getDbDataTypes().addBoolean(type -> {
			type.addColumnTypeMatcher("BIT", "BOOL");
		});
		// Byte
		getDbDataTypes().addTinyInt(type -> {
		});
		// Int16
		getDbDataTypes().addSmallInt(type -> {
			type.addColumnTypeMatcher("INT2");
		});
		// Int32
		getDbDataTypes().addInt("INTEGER", type -> {
			type.addColumnTypeMatcher("INT4");
		});
		// Int64
		getDbDataTypes().addBigInt(type -> {
			type.addColumnTypeMatcher("INT8");
		});
		// BigSerial
		getDbDataTypes().addBigSerial("IDENTITY", type -> {
		});
		// GUID
		getDbDataTypes().addUUID("UUID", type -> {
			type.setLiteral("'", "'").setDefaultValueLiteral("RANDOM_UUID()");
		});
		// JSON
		getDbDataTypes().addJsonType(type -> {
		});
		// Real
		getDbDataTypes().addReal(type -> {
			type.addColumnTypeMatcher("FLOAT4");
		});
		// Double
		getDbDataTypes().addDouble(type -> {
			type.addColumnTypeMatcher("FLOAT8");
		});
		// Date
		getDbDataTypes().addDate(type -> {
			type.setDefaultValueLiteral(getCurrentDateFunction());
		});
		// Time
		getDbDataTypes().addTime(type -> {
			type.setDefaultValueLiteral(getCurrentTimeFunction());
		});
		// SamllDateTime(TIMESTAMPと同じ)
		getDbDataTypes().addSmallDateTime(type -> {
			type.setDefaultValueLiteral(getCurrentTimestampFunction());
		});
		// DateTime(TIMESTAMPと同じ)
		getDbDataTypes().addDateTime(type -> {
			type.setDefaultValueLiteral(getCurrentTimestampFunction());
		});
		// Timestamp
		getDbDataTypes().addTimestamp(type -> {
			type.setDefaultValueLiteral(getCurrentTimestampFunction());
		});
		// Decimal
		getDbDataTypes().addDecimal(type -> {
			type.addColumnTypeMatcher(new PrecisionColumnTypeMatcher("(DEC|NUMBER)", ""));
		});
		// Numeric
		getDbDataTypes().addNumeric(type -> {
		});
		// Timestamp WITH TIME ZONE
		getDbDataTypes().addTimestampWithTimeZone(type -> {
			type.setDefaultValueLiteral(getCurrentTimestampWithTimeZoneFunction());
		});
		// GEOMETRY
		GeometryUtils.run(new Runnable() {
			@Override
			public void run() {
				// GEOMETRY
				getDbDataTypes().addGeometry(type -> {
					type.setJdbcTypeHandler(new H2GeometryJdbcTypeHandler());
				});
			}
		});
	}

	/**
	 * DB製品名
	 */
	@Override
	public String getProductName() {
		return "H2";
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
		return "h2";
	}

	/**
	 * TOP句のサポート
	 */
	@Override
	public boolean supportsTop() {
		return true;
	}

	@Override
	public String getSequenceNextValString(final String sequenceName) {
		return "select " + sequenceName + ".nextval from dual";
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.DbDialect#supportsSequence()
	 */
	@Override
	public boolean supportsSequence() {
		return true;
	}

	@Override
	public String getIdentitySelectString() {
		return "CALL IDENTITY()";
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.DbDialect#supportsIdentity()
	 */
	@Override
	public boolean supportsIdentity() {
		return true;
	}

	@Override
	public boolean supportsBatchExecuteGeneratedKeys() {
		return true;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.DbDialect#supportsDomain()
	 */
	@Override
	public boolean supportsDomain() {
		return true;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.DbDialect#domainCheckConstraintColumnName()
	 */
	@Override
	public String domainCheckConstraintColumnName() {
		return "VALUE";
	}

	@Override
	public char getCloseQuote() {
		return '"';
	}

	@Override
	public char getOpenQuote() {
		return '"';
	}

	@Override
	protected String doQuote(final String target) {
		return "\"" + target.replace("\"", "\"\"") + "\"";
	}

	@Override
	public boolean needQuote(String target) {
		return super.needQuote(target) || target != null && !target.isEmpty() && !isQuoted(target)
				&& (!target.matches("[A-Za-z_][A-Za-z0-9_$]*")
						|| KEYWORDS.contains(target.toUpperCase(java.util.Locale.ROOT)));
	}

	@Override
	public String unQuote(String target) {
		return isQuoted(target) ? target.substring(1, target.length() - 1).replace("\"\"", "\"") : target;
	}

	/**
	 * 現在日付の取得関数
	 */
	@Override
	public String getCurrentDateFunction() {
		return "CURRENT_DATE";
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

	/**
	 * 現在日時(Timestamp)タイムゾーン付きの取得関数
	 */
	@Override
	public String getCurrentTimeFunction() {
		return "CURRENT_TIME";
	}

	@Override
	public boolean supportsDropCascade() {
		return true;
	}

	@Override
	public boolean supportsCascadeDelete() {
		return true;
	}

	@Override
	public boolean supportsFunctionOverload() {
		return false;
	}

	@Override
	public boolean supportsProcedureOverload() {
		return false;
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
	public boolean supportsDefaultValueFunction() {
		return false;
	}

	/**
	 * 既定のスキーマ
	 * 
	 */
	@Override
	public String defaultSchema() {
		return "PUBLIC";
	}

	/**
	 * システム予約しているスキーマ
	 * 
	 */
	@Override
	public String[] getSystemSchema() {
		return SYSTEM_SCHEMA;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.DbDialect#hashCode()
	 */
	@Override
	public int hashCode() {
		return getProductName().hashCode();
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

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.DbDialect#getCatalogReader()
	 */
	@Override
	public CatalogReader getCatalogReader() {
		return new H2CatalogReader(this);
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new H2SqlFactoryRegistry(this);
	}

	@Override
	public H2SqlBuilder createSqlBuilder() {
		return new H2SqlBuilder(this);
	}

	@Override
	public H2SqlSplitter createSqlSplitter() {
		return new H2SqlSplitter(this);
	}

	@Override
	public boolean supportsValues() {
		return true;
	}

	@Override
	public boolean supportsColumnFormula() {
		return true;
	}

	@Override
	public String getIdentityInsertDefaultValue(com.sqlapp.data.schemas.Column column) {
		return column.getIdentityGenerationType() == com.sqlapp.data.schemas.IdentityGenerationType.Always ? null
				: "DEFAULT";
	}

	/**
	 * H2は文字列リテラル内のバックスラッシュを特別扱いしないため、標準SQLの文字列リテラルとして出力します。
	 */
	@Override
	public String toStringLiteral(final String value) {
		return toStandardStringLiteral(value);
	}

	@Override
	public boolean supportsIndexNullsOrder() {
		return true;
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
	 * H2 Database Engine: derived tables accept ORDER BY and unnamed expressions;
	 * duplicate derived column names are rejected by the converter.
	 */
	@Override
	public CountSqlSyntax getCountSqlSyntax() {
		return CountSqlSyntax.standard();
	}

	@Override
	public boolean supportsSequencePreallocation() {
		return true;
	}
}
