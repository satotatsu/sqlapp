/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-sybase.
 *
 * sqlapp-core-sybase is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-sybase is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-sybase.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.sybase;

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

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.datatype.FloatType;
import com.sqlapp.data.db.datatype.util.LengthColumnTypeMatcher;
import com.sqlapp.data.db.datatype.util.ColumnTypeMatcher;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.sybase.db.datatype.util.SybaseNumberColumnTypeMatcher;
import com.sqlapp.data.db.dialect.sybase.metadata.SybaseCatalogReader;
import com.sqlapp.data.db.dialect.sybase.sql.SybaseSqlFactoryRegistry;
import com.sqlapp.data.db.dialect.sybase.util.SybaseSqlBuilder;
import com.sqlapp.data.db.dialect.sybase.util.SybaseSqlSplitter;
import com.sqlapp.data.db.dialect.util.SqlTerminator;
import com.sqlapp.data.db.metadata.CatalogReader;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.CommonUtils;

public class Sybase extends Dialect {
	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = -1069234810830978752L;

	protected Sybase(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	@Override
	public boolean setDbType(String productDataType, Long lengthOrPrecision, Integer scale,
			com.sqlapp.data.schemas.properties.DataTypeLengthProperties<?> column) {
		boolean matched = super.setDbType(productDataType, lengthOrPrecision, scale, column);
		if (matched && productDataType != null) {
			String name = productDataType.strip().toUpperCase(java.util.Locale.ROOT);
			for (String unicode : new String[] { "UNICHAR", "UNIVARCHAR" }) {
				if (name.equals(unicode) || name.matches(unicode + "\\s*\\(.*\\)")) {
					column.setDataTypeName(unicode);
					if (name.equals(unicode) && lengthOrPrecision == null)
						column.setLength(1L);
				}
			}
		}
		return matched;
	}

	@Override
	public String quote(final String target) {
		// ASE local temporary table identifiers must retain their leading '#'.
		// Quoting the complete name as [#name] is rejected as ambiguous.
		if (target != null && target.startsWith("#")) {
			return target;
		}
		return super.quote(target);
	}

	protected static final Function<ColumnTypeMatcher, ColumnTypeMatcher> numberColumnTypeMatcherConverter = (
			matcher) -> new SybaseNumberColumnTypeMatcher(matcher);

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
			type.setCreateFormat("TEXT");
		});
		// NCHAR
		getDbDataTypes().addNChar(4000);
		getDbDataTypes().getDbType(DataType.NCHAR).addColumnTypeMatcher(new LengthColumnTypeMatcher("UNICHAR", ""));
		// NVARCHAR
		getDbDataTypes().addNVarchar(4000);
		getDbDataTypes().getDbType(DataType.NVARCHAR)
				.addColumnTypeMatcher(new LengthColumnTypeMatcher("UNIVARCHAR", ""));
		// LONGVARCHAR
		getDbDataTypes().addLongNVarchar("UNITEXT", LEN_1GB - 1, type -> {
			type.clearColumnTypeMatchers();
			type.setCreateFormat("UNITEXT");
		});
		getDbDataTypes().addNClob("UNITEXT", LEN_1GB - 1, type -> {
			type.setDefaultLength(LEN_1GB - 1);
			type.addColumnTypeMatcher("NTEXT");
			type.addPetternColumnTypeMatcher("NATIONAL\\s+TEXT");
			type.setCreateFormat("UNITEXT");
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
		getDbDataTypes().addUSmallInt("UNSIGNED SMALLINT", type -> {
			type.addColumnTypeMatcher("USMALLINT");
			type.convertColumnTypeMatchers(numberColumnTypeMatcherConverter);
		});
		getDbDataTypes().addUInt("UNSIGNED INT", type -> {
			type.addColumnTypeMatcher("UINT");
			type.convertColumnTypeMatchers(numberColumnTypeMatcherConverter);
		});
		getDbDataTypes().addUBigInt("UNSIGNED BIGINT", type -> {
			type.addColumnTypeMatcher("UBIGINT");
			type.convertColumnTypeMatchers(numberColumnTypeMatcherConverter);
		});
		// GUID
		getDbDataTypes().addUUID("UNIQUEIDENTIFIER", type -> {
			type.setAsVarcharType().setLiteral("'", "'");
		});
		// Single
		getDbDataTypes().addReal(type -> {
		});
		// Single
		getDbDataTypes().addFloat(48);
		FloatType.class.cast(getDbDataTypes().getDbType(DataType.FLOAT)).setDefaultPrecision(48);
		getDbDataTypes().addDouble("DOUBLE PRECISION", type -> {
			type.setColumnTypeMatcher("DOUBLE", "DOUBLE PRECISION");
		});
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
			type.convertColumnTypeMatchers(numberColumnTypeMatcherConverter);
		});
		// 行バージョン型
		getDbDataTypes().addRowVersion("TIMESTAMP", type -> {
			type.setLiteral("0x", "");
		});
		// SYSNAME型
		getDbDataTypes().addSqlIdentifierType("SYSNAME");
		// ANYDATA
		getDbDataTypes().addAnyData("VARIANT");
		// 推奨される型の登録
		getDbDataTypes().registerRecommend(CHAR, NVARCHAR);
		getDbDataTypes().registerRecommend(NCHAR, NVARCHAR);
		getDbDataTypes().registerRecommend(VARCHAR, NVARCHAR);
		getDbDataTypes().registerRecommend(SMALLDATETIME, DATETIME);
	}

	@Override
	public char getCloseQuote() {
		return ']';
	}

	@Override
	public char getOpenQuote() {
		return '[';
	}

	/**
	 * DB製品名
	 */
	@Override
	public String getProductName() {
		return "Adaptive Server Enterprise";
	}

	@Override
	public boolean supportsMerge() {
		return true;
	}

	/** A SELECT needs no FROM clause. */
	@Override
	public String getSelectDummyTableName() {
		return null;
	}

	@Override
	public boolean supportsIdentity() {
		return true;
	}

	@Override
	public boolean requiresExplicitIdentityValuesForGeneratedKeys() {
		return true;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.DbDialect#getSimpleName()
	 */
	@Override
	public String getSimpleName() {
		return "sybase";
	}

	@Override
	public int hashCode() {
		return getProductName().hashCode();
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.Dialect#equals(java.lang.Object)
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
		return new SybaseCatalogReader(this);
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

	/*
	 * (non-Javadoc)
	 * 
	 * @see
	 * com.sqlapp.data.db.dialect.Dialect#isOptimisticLockColumn(com.sqlapp.data.
	 * schemas.Column)
	 */
	@Override
	public boolean isOptimisticLockColumn(final Column column) {
		if (column.getDataType().isBinary() && column.getName().equalsIgnoreCase("TIMESTAMP")) {
			return true;
		}
		return super.isOptimisticLockColumn(column);
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new SybaseSqlFactoryRegistry(this);
	}

	@Override
	public SybaseSqlBuilder createSqlBuilder() {
		return new SybaseSqlBuilder(this);
	}

	@Override
	public SybaseSqlSplitter createSqlSplitter() {
		return new SybaseSqlSplitter(this);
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
	public boolean isDdlRollbackable() {
		return true;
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
	 * {@code VARCHAR(n)} counts bytes; {@code NVARCHAR(n)} counts characters.
	 */
	@Override
	public com.sqlapp.data.db.dialect.CharacterLengthSupport getCharacterLengthSupport(
			final com.sqlapp.data.db.datatype.DataType dataType) {
		return com.sqlapp.data.db.dialect.CharacterLengthSupport.NATIONAL_TYPES;
	}
}
