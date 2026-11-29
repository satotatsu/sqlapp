/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-oracle.
 *
 * sqlapp-core-oracle is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-oracle is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-oracle.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.oracle;

import java.util.function.Supplier;

import com.sqlapp.data.db.datatype.util.LengthColumnTypeMatcher;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.oracle.metadata.OracleCatalogReader;
import com.sqlapp.data.db.metadata.CatalogReader;
import com.sqlapp.data.schemas.CascadeRule;

/**
 * TimesTen固有情報クラス
 * 
 * @author SATOH
 * 
 */
public class TimesTen extends Dialect {
	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = 2977386415263620562L;

	/**
	 * コンストラクタ
	 */
	protected TimesTen(Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	/**
	 * データ型の登録
	 */
	@Override
	protected void registerDataType() {
		// CHAR
		getDbDataTypes().addChar(8300, type -> {
			type.addColumnTypeMatcher(new LengthColumnTypeMatcher("ORA_CHAR", ""));
		});
		// VARCHAR
		getDbDataTypes().addVarchar("VARCHAR2", 2 ^ 22, type -> {
			type.addColumnTypeMatcher(new LengthColumnTypeMatcher("ORA_VARCHAR2", ""));
		});
		// NCHAR
		getDbDataTypes().addNChar(4150, type -> {
			type.addColumnTypeMatcher(new LengthColumnTypeMatcher("ORA_NCHAR", ""));
		});
		// NVARCHAR
		getDbDataTypes().addNVarchar(2 ^ 21, type -> {
			type.addColumnTypeMatcher(new LengthColumnTypeMatcher("ORA_NVARCHAR2", ""));
		});
		// BINARY
		getDbDataTypes().addBinary(8300, type -> {
			type.addColumnTypeMatcher(new LengthColumnTypeMatcher("TT_BINARY", ""));
			type.setLiteral("HEXTORAW('", "')");
		});
		// VARBINARY
		getDbDataTypes().addVarBinary(2 ^ 22, type -> {
			type.addColumnTypeMatcher(new LengthColumnTypeMatcher("TT_VARBINARY", ""));
			type.setLiteral("HEXTORAW('", "')");
		});
		// UTINYINT
		getDbDataTypes().addUTinyInt("TT_TINYINT", type -> {
		});
		// SMALLINT
		getDbDataTypes().addSmallInt("TT_SMALLINT", type -> {
		});
		// INT
		getDbDataTypes().addInt("TT_INT", type -> {
			type.setColumnTypeMatcher("TT_INT", "TT_INTEGER");
		});
		// BIGINT
		getDbDataTypes().addBigInt("TT_BIGINT", type -> {
		});
		// Single
		getDbDataTypes().addReal("BINARY_FLOAT", type -> {
			type.setColumnTypeMatcher("BINARY_FLOAT", "REAL");
		});
		// Double
		getDbDataTypes().addDouble("BINARY_DOUBLE", type -> {
			type.setColumnTypeMatcher("BINARY_FLOAT", "REAL");
			type.addPetternColumnTypeMatcher("FLOAT\\\\s*\\(\\s*126\\s*\\)");
			type.addPetternColumnTypeMatcher("ORA_FLOAT\\\\s*\\(\\s*126\\s*\\)");
		});
		// DATETIME
		getDbDataTypes().addDateTime("DATE", type -> {
			type.setDefaultValueLiteral(getCurrentDateTimeFunction());
		});
		getDbDataTypes().addIntervalYear(type -> configureInterval(type));
		getDbDataTypes().addIntervalMonth(type -> configureInterval(type));
		getDbDataTypes().addIntervalDay(type -> configureInterval(type));
		getDbDataTypes().addIntervalHour(type -> configureInterval(type));
		getDbDataTypes().addIntervalMinute(type -> configureInterval(type));
		getDbDataTypes().addIntervalSecond(type -> configureInterval(type));
		// Decimal
		getDbDataTypes().addDecimal("NUMBER", type -> {
			type.setMaxPrecision(38).setDefaultScale(0);
		});
		// DATE
		getDbDataTypes().addDate(type -> {
			type.setDefaultValueLiteral(getCurrentDateFunction());
		});
		// DateTime
		getDbDataTypes().addDateTime("TT_TIMESTAMP", type -> {
			type.setDefaultValueLiteral(getCurrentDateTimeFunction());
		});
		// Time
		getDbDataTypes().addTime(type -> {
			type.setCreateFormat("TIME").setDefaultValueLiteral(getCurrentTimeFunction()).setDefaultPrecision(0)
					.setMaxPrecision(0);
		});
		// TIMESTAMP
		getDbDataTypes().addTimestamp(type -> {
			type.setCreateFormat("ORA_TIMESTAMP").setDefaultValueLiteral(getCurrentTimestampFunction())
					.setDefaultPrecision(6).setMaxPrecision(9);
		});
	}

	/**
	 * DB製品名
	 */
	@Override
	public String getProductName() {
		return "TimesTen";
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.DbDialect#getSimpleName()
	 */
	@Override
	public String getSimpleName() {
		return "timesten";
	}

	@Override
	public String getSequenceNextValString(String sequenceName) {
		return "select " + sequenceName + ".nextval from dual";
	}

	@Override
	public boolean supportsSequence() {
		return true;
	}

	@Override
	public boolean supportsWith() {
		return true;
	}

	/**
	 * ROWNUM句のサポート
	 */
	@Override
	public boolean supportsRownum() {
		return true;
	}

	/**
	 * DBカタログのサポート
	 */
	@Override
	public boolean supportsCatalog() {
		return false;
	}

	/**
	 * DBスキーマのサポート
	 */
	@Override
	public boolean supportsSchema() {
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
	public char getCloseQuote() {
		return '"';
	}

	@Override
	public char getOpenQuote() {
		return '"';
	}

	@Override
	public boolean supportsCascadeDelete() {
		return true;
	}

	@Override
	public boolean supportsDropCascade() {
		return true;
	}

	@Override
	public boolean supportsDefaultValueFunction() {
		return false;
	}

	/**
	 * executeBatch実行時の成功時件数を 個別に返す事が出来るか?
	 */
	@Override
	public boolean supportsBatchExecuteResult() {
		return false;
	}

	@Override
	public boolean supportsRuleOnDelete(CascadeRule rule) {
		if (rule == CascadeRule.None || rule == CascadeRule.SetNull || rule == CascadeRule.Cascade) {
			return true;
		}
		return false;
	}

	@Override
	public int hashCode() {
		return getProductName().hashCode();
	}

	/**
	 * 同値判定
	 */
	@Override
	public boolean equals(Object obj) {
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
		return new OracleCatalogReader(this);
	}

	private void configureInterval(com.sqlapp.data.db.datatype.DbDataType<?> type) {
		String qualifier = type.getDataType().name().substring("INTERVAL_".length());
		type.setCreateFormat("INTERVAL " + qualifier);
		type.setJdbcTypeHandler(
				new com.sqlapp.data.db.datatype.StandardIntervalJdbcTypeHandler(type.getDataType(), 1, 9, 9, 0));
		type.setColumnTypeMatcher(
				new com.sqlapp.data.db.datatype.StandardIntervalCodec(type.getDataType(), 2, 6).columnTypeMatcher());
		var converter = new com.sqlapp.data.converter.StandardIntervalConverter(type.getDataType());
		type.setConverter(converter).setFormatter(converter).setLiteral("INTERVAL '", "' " + qualifier);
	}

	@Override
	public String getSqlValueDefinition(com.sqlapp.data.schemas.Column column, Object value) {
		if (column.getDataType() != null
				&& column.getDataType().getMetaTtype() == com.sqlapp.data.db.datatype.MetaType.INTERVAL) {
			var type = getDbDataTypes().getDbTypeStrict(column.getDataType());
			if (type == null)
				throw new IllegalArgumentException("Unsupported TimesTen interval qualifier");
			return ((com.sqlapp.data.db.datatype.StandardIntervalJdbcTypeHandler) type.getJdbcTypeHandler())
					.literal(value, column);
		}
		return super.getSqlValueDefinition(column, value);
	}

	/**
	 * TimesTenは文字列リテラル内のバックスラッシュを特別扱いしないため、標準SQLの文字列リテラルとして出力します。
	 */
	@Override
	public String toStringLiteral(final String value) {
		return toStandardStringLiteral(value);
	}
}
