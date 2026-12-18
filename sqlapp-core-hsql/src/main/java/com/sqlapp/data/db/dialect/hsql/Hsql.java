/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-hsql.
 *
 * sqlapp-core-hsql is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hsql is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hsql.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.hsql;

import static com.sqlapp.util.CommonUtils.LEN_16MB;
import static com.sqlapp.util.CommonUtils.LEN_1MB;

import java.util.function.Supplier;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.hsql.metadata.HsqlCatalogReader;
import com.sqlapp.data.db.dialect.hsql.sql.HsqlSqlFactoryRegistry;
import com.sqlapp.data.db.dialect.hsql.util.HsqlSqlBuilder;
import com.sqlapp.data.db.dialect.hsql.util.HsqlSqlSplitter;
import com.sqlapp.data.db.metadata.CatalogReader;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.jdbc.sql.count.CountSqlSyntax;

/**
 * HSQL
 * 
 * @author satoh
 * 
 */
public class Hsql extends Dialect {

	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = -9136120371865172504L;
	private static final long SIZE_MAX = Integer.MAX_VALUE;

	protected Hsql(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	/** MySQL's fixed PK name is a reserved HSQL keyword when transferred. */
	@Override
	public boolean needQuote(final String target) {
		return "PRIMARY".equalsIgnoreCase(target) || super.needQuote(target);
	}

	/**
	 * データ型の登録
	 */
	@Override
	protected void registerDataType() {
		// CHAR
		getDbDataTypes().addChar(SIZE_MAX);
		// VARCHAR
		getDbDataTypes().addVarchar(SIZE_MAX);
		// VARCHAR IGNORECASE
		getDbDataTypes().addVarcharIgnoreCase(SIZE_MAX, type -> {
		});
		// LONG VARCHAR
		getDbDataTypes().addLongVarchar(SIZE_MAX, type -> {
			type.setDefaultLength(LEN_16MB);
		});
		// BINARY
		getDbDataTypes().addVarBinary(SIZE_MAX, type -> {
		});
		// LONG BINARY
		getDbDataTypes().addLongVarBinary(SIZE_MAX, type -> {
		});
		// CLOB
		getDbDataTypes().addClob(SIZE_MAX, type -> {
			type.setDefaultLength(LEN_1MB);
		});
		// BLOB
		getDbDataTypes().addBlob(SIZE_MAX, type -> {
			type.setDefaultLength(LEN_16MB);
		});
		// Bit
		getDbDataTypes().addBit(1024, type -> {
		});
		// VarBit
		getDbDataTypes().addVarBit(1024, type -> {
		});
		// Boolean
		getDbDataTypes().addBoolean(type -> {
		});
		// SByte
		getDbDataTypes().addTinyInt(type -> {
		});
		// SMALLINT
		getDbDataTypes().addSmallInt(type -> {
		});
		// Int
		getDbDataTypes().addInt(type -> {
		});
		// BIGINT
		getDbDataTypes().addBigInt(type -> {
		});
		// UUID
		getDbDataTypes().addUUID(type -> {
			type.setAsVarcharType();
		});
		// Double
		getDbDataTypes().addDouble(type -> {
			type.addColumnTypeMatcher("REAL", "FLOAT");
		});
		// Date
		getDbDataTypes().addDate(type -> {
			type.setLiteral("'", "'").setDefaultValueLiteral(getCurrentDateFunction());
		});
		// Time
		getDbDataTypes().addTime(type -> {
			type.setLiteral("'", "'").setDefaultValueLiteral(getCurrentTimeFunction()).setMaxPrecision(9)
					.setDefaultPrecision(0);
		});
		// Timestamp
		getDbDataTypes().addTimestamp(type -> {
			type.setLiteral("'", "'").setDefaultValueLiteral(getCurrentTimestampFunction()).setMaxPrecision(9)
					.setDefaultPrecision(6);
		});
		// Decimal
		getDbDataTypes().addDecimal(type -> {
		});
		// Decimal
		getDbDataTypes().addNumeric(type -> {
		});
	}

	/**
	 * DB製品名
	 */
	@Override
	public String getProductName() {
		return "HSQL";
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
		return "hsql";
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.DbDialect#getCurrentDateFunction()
	 */
	@Override
	public String getCurrentDateFunction() {
		return "CURRENT_DATE";
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.DbDialect#getCurrentTimeFunction()
	 */
	@Override
	public String getCurrentTimeFunction() {
		return "LOCALTIME";
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see
	 * com.sqlapp.data.db.dialect.DbDialect#getCurrentTimeFunctionWithTimezone()
	 */
	@Override
	public String getCurrentTimeWithTimeZoneFunction() {
		return "CURRENT_TIME";
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.DbDialect#getCurrentTimestampFunction()
	 */
	@Override
	public String getCurrentTimestampFunction() {
		return "LOCALTIMESTAMP";
	}

	@Override
	public String getSequenceNextValString(final String sequenceName) {
		return "select NEXT VALUE FOR " + sequenceName + " from INFORMATION_SCHEMA.INFORMATION_SCHEMA_CATALOG_NAME";
	}

	/**
	 * 現在日時(Timestamp)タイムゾーン付きの取得関数
	 * 
	 */
	@Override
	public String getCurrentTimestampWithTimeZoneFunction() {
		return "CURRENT_TIMESTAMP";
	}

	@Override
	public boolean supportsIdentity() {
		return true;
	}

	@Override
	public boolean supportsBatchExecuteGeneratedKeys() {
		return true;
	}

	/**
	 * IDENTITYカラム作成時の構文
	 * 
	 */
	@Override
	public String getIdentityColumnString() {
		return "GENERATED BY DEFAULT AS IDENTITY";
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.DbDialect#getCatalogReader()
	 */
	@Override
	public CatalogReader getCatalogReader() {
		return new HsqlCatalogReader(this);
	}

	@Override
	public int hashCode() {
		return getProductName().hashCode();
	}

	@Override
	public boolean equals(final Object obj) {
		if (!super.equals(obj)) {
			return false;
		}
		return true;
	}

	@Override
	public String getSelectDummyTableName() {
		return "(VALUES(0))";
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new HsqlSqlFactoryRegistry(this);
	}

	@Override
	public HsqlSqlBuilder createSqlBuilder() {
		return new HsqlSqlBuilder(this);
	}

	@Override
	public HsqlSqlSplitter createSqlSplitter() {
		return new HsqlSqlSplitter(this);
	}

	@Override
	public void setChangeAndResetSqlDelimiter(String sql, com.sqlapp.data.db.dialect.util.SqlTerminator terminator) {
		terminator.setStartStatementTerminator(null);
		terminator.setTerminator(";\n");
		terminator.setEndStatementTerminator(";");
	}

	@Override
	public String toTextFromSqlOperation(java.util.Collection<com.sqlapp.data.db.sql.SqlOperation> operations) {
		// Parameterized DML templates retain the shared renderer's existing format.
		if (operations.stream().allMatch(op -> op.getSqlType() != null && op.getSqlType().isDml())) {
			return super.toTextFromSqlOperation(operations);
		}
		return script(operations, com.sqlapp.data.db.sql.SqlOperation::getSqlText,
				op -> op.getSqlType() != null && !op.getSqlType().isSql());
	}

	@Override
	public String toText(java.util.Collection<com.sqlapp.data.db.dialect.util.SqlSplitter.SplitResult> results) {
		return script(results, com.sqlapp.data.db.dialect.util.SqlSplitter.SplitResult::getText,
				result -> result.getTextType().isComment());
	}

	private static <T> String script(java.util.Collection<T> values, java.util.function.Function<T, String> text,
			java.util.function.Predicate<T> comment) {
		var sql = new StringBuilder();
		for (var value : values) {
			String statement = java.util.Objects.requireNonNull(text.apply(value), "SQL text");
			sql.append(statement).append('\n');
			if (!comment.test(value) && !statement.isBlank())
				sql.append(";\n");
		}
		return sql.toString();
	}

	/**
	 * HSQLDBは文字列リテラル内のバックスラッシュを特別扱いしないため、標準SQLの文字列リテラルとして出力します。
	 */
	@Override
	public String toStringLiteral(final String value) {
		return toStandardStringLiteral(value);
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
	 * HyperSQL: standard derived-table count wrapper.
	 */
	@Override
	public CountSqlSyntax getCountSqlSyntax() {
		return CountSqlSyntax.standard();
	}
}
