/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-virtica.
 *
 * sqlapp-core-virtica is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-virtica is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-virtica.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.vertica;

import static com.sqlapp.data.db.datatype.DataType.LONGVARBINARY;
import static com.sqlapp.data.db.datatype.DataType.UUID;

import java.util.function.Supplier;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.vertica.metadata.VerticaCatalogReader;
import com.sqlapp.data.db.dialect.vertica.sql.VerticaSqlFactoryRegistry;
import com.sqlapp.data.db.dialect.vertica.util.VerticaSqlBuilder;
import com.sqlapp.data.db.dialect.vertica.util.VerticaSqlSplitter;
import com.sqlapp.data.db.metadata.CatalogReader;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.CommonUtils;

/**
 * Virtica固有情報クラス
 * 
 * @author SATOH
 * 
 */
public class Vertica extends Dialect {
	@Override
	protected com.sqlapp.data.db.dialect.ColumnMigration.Result convertColumnForMigration(
			final com.sqlapp.data.schemas.Column source) {
		return migrateNativeTimestamp(source, 6, false, null);
	}

	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = -8635862003765087520L;
	private static final long SIZE_MAX = 65000;
	private static final long SIZE_MAX2 = 32000000;

	protected Vertica(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	/**
	 * データ型の登録
	 */
	@Override
	protected void registerDataType() {
		// CHAR
		getDbDataTypes().addChar(SIZE_MAX, type -> {
			type.setDefaultLength(1);
		});
		// VARCHAR
		getDbDataTypes().addVarchar(SIZE_MAX, type -> {
			type.setDefaultLength(1);
		});
		// LONGVARCHAR(非推奨)
		getDbDataTypes().addLongVarchar("LONG VARCHAR", SIZE_MAX2, type -> {
			type.setDefaultLength(1048576);
		});
		// BOOLEAN
		getDbDataTypes().addBoolean();
		// BINARY
		getDbDataTypes().addBinary("BINARY", SIZE_MAX, type -> {
			type.setLiteral("X'", "'").setDefaultValueLiteral("X'0'").setSizeSarrogation(16, UUID);
		});
		// VARBINARY
		getDbDataTypes().addVarBinary("VARBINARY", SIZE_MAX, type -> {
			type.setLiteral("X'", "'").setDefaultValueLiteral("X'0'");
		});
		getDbDataTypes().addLongVarBinary("LONG VARBINARY", SIZE_MAX2, type -> {
			type.setDefaultLength(1048576).setLiteral("X'", "'").setDefaultValueLiteral("X'0'");
		});
		// Legacy compatibility alias
		getDbDataTypes().addVarBinary("LONG VARCHAR FOR BIT DATA", 32700, type -> {
			type.setDefaultLength(32700).setCreateFormat("LONG VARCHAR FOR BIT DATA").setLiteral("X'", "'")
					.setDefaultValueLiteral("X'0'").setDeprecated(getDbDataTypes().getDbType(LONGVARBINARY));
		});
		// BIGINT
		getDbDataTypes().addBigInt(type -> {
			type.setColumnTypeMatcher("BIGINT", "INTEGER", "INT", "INT8", "SMALLINT");
		});
		// Double
		getDbDataTypes().addDouble(type -> {
			type.setColumnTypeMatcher("DOUBLE", "DOUBLE PRECISION", "FLOAT", "REAL");
		});
		// Date
		getDbDataTypes().addDate(type -> {
			type.setLiteral("'", "'").setDefaultValueLiteral(getCurrentDateFunction());
		});
		// Time
		getDbDataTypes().addTime(type -> {
			type.setDefaultPrecision(6).setMaxPrecision(6);
			type.setLiteral("'", "'").setDefaultValueLiteral(getCurrentTimeFunction());
		});
		// Time WITH TIMEZONE
		getDbDataTypes().addTimeWithTimeZone(type -> {
			type.setDefaultPrecision(6).setMaxPrecision(6);
			type.setLiteral("'", "'").setDefaultValueLiteral(getCurrentTimeFunction());
		});
		// Timestamp
		getDbDataTypes().addTimestamp(type -> {
			type.setDefaultPrecision(6).setMaxPrecision(6);
			type.addColumnTypeMatcher(
					new com.sqlapp.data.db.datatype.util.SimpleColumnTypeMatcher("DATETIME", "SMALLDATETIME"));
			type.setLiteral("'", "'").setDefaultValueLiteral(getCurrentTimestampFunction());
		});
		// Timestamp WITH TIMEZONE
		getDbDataTypes().addTimestampWithTimeZone(type -> {
			type.setDefaultPrecision(6).setMaxPrecision(6);
			type.setLiteral("'", "'").setDefaultValueLiteral(getCurrentTimestampFunction());
		});
		// Decimal
		getDbDataTypes().addDecimal(type -> {
			type.setDefaultPrecision(37).setDefaultScale(15).setMaxPrecision(1024).setMaxScale(1024);
		});
		// Numeric
		getDbDataTypes().addNumeric(type -> {
			type.setDefaultPrecision(37).setDefaultScale(15).setMaxPrecision(1024).setMaxScale(1024);
		});
		getDbDataTypes().addInterval(type -> configureInterval(type));
		for (var type : com.sqlapp.data.db.datatype.DataType.values()) {
			if (type.getMetaTtype() == com.sqlapp.data.db.datatype.MetaType.INTERVAL
					&& type != com.sqlapp.data.db.datatype.DataType.INTERVAL
					&& type != com.sqlapp.data.db.datatype.DataType.INTERVAL_YEAR_TO_DAY) {
				getDbDataTypes().addStandardInterval(type, 6, 6, 0);
				configureInterval(getDbDataTypes().getDbTypeStrict(type));
			}
		}
	}

	/**
	 * DB名
	 */
	@Override
	public String getProductName() {
		return "Vertica";
	}

	@Override
	public String getSelectDummyTableName() {
		return null;
	}

	/**
	 * DB製品名(シンプル名)
	 */
	@Override
	public String getSimpleName() {
		return "virtica";
	}

	@Override
	public boolean supportsWith() {
		return true;
	}

	@Override
	public boolean supportsMerge() {
		return true;
	}

	@Override
	public boolean supportsIdentity() {
		return true;
	}

	@Override
	public boolean supportsSequencePreallocation() {
		return true;
	}

	@Override
	public boolean requiresExplicitIdentityValuesForGeneratedKeys() {
		return true;
	}

	/**
	 * 現在日付の取得関数
	 */
	@Override
	public String getCurrentDateFunction() {
		return "CURRENT_DATE";
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.DbDialect#getCatalogReader()
	 */
	@Override
	public CatalogReader getCatalogReader() {
		return new VerticaCatalogReader(this);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.DbDialect#hashCode()
	 */
	@Override
	public int hashCode() {
		return this.getProductName().hashCode();
	}

	/**
	 * 同値判定
	 */
	@Override
	public boolean equals(final Object obj) {
		if (!super.equals(obj)) {
			return false;
		}
		return true;
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new VerticaSqlFactoryRegistry(this);
	}

	@Override
	public VerticaSqlBuilder createSqlBuilder() {
		return new VerticaSqlBuilder(this);
	}

	@Override
	public VerticaSqlSplitter createSqlSplitter() {
		return new VerticaSqlSplitter(this);
	}

	@Override
	protected String doQuote(final String target) {
		final StringBuilder builder = new StringBuilder(target.length() + 2);
		builder.append(getOpenQuote()).append(target.replace("\"", "\"\"")).append(getCloseQuote());
		return builder.toString();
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
		return getObjectFullName(table.getSchemaName(), name);
	}

	@Override
	public boolean isTemporaryTableSessionDrop() {
		return false;
	}

	private void configureInterval(com.sqlapp.data.db.datatype.DbDataType<?> type) {
		String name = type.getDataType() == com.sqlapp.data.db.datatype.DataType.INTERVAL ? "INTERVAL"
				: type.getDataType().name().replace('_', ' ');
		boolean seconds = type.getDataType() == com.sqlapp.data.db.datatype.DataType.INTERVAL
				|| name.endsWith("SECOND");
		if (type instanceof com.sqlapp.data.db.datatype.PrecisionProperties<?> precision) {
			precision.setDefaultPrecision(seconds ? 6 : 0);
			precision.setMaxPrecision(6);
		}
		type.setCreateFormat(
				name + (seconds ? "(" + com.sqlapp.data.db.datatype.DbDataType.PRECISION_REPLACE + ")" : ""));
		type.setColumnTypeMatcher(new com.sqlapp.data.db.datatype.util.RegexColumnTypeMatcher(
				name.replace(" ", "\\s+") + "(?:\\((?<fraction>[0-6])\\))?", (match, info) -> {
					info.setLength(match.group("fraction") == null ? 6 : Integer.parseInt(match.group("fraction")));
					info.setDataTypeName(name);
				}));
		var handler = new VerticaIntervalJdbcTypeHandler(type.getDataType());
		type.setJdbcTypeHandler(handler);
		var converter = new com.sqlapp.data.converter.AbstractConverter<com.sqlapp.data.interval.IntervalValue>() {
			private static final long serialVersionUID = 1L;

			@Override
			public com.sqlapp.data.interval.IntervalValue convertObject(Object value) {
				return value == null || "".equals(value) ? getDefaultValue() : handler.decode(value);
			}

			@Override
			public com.sqlapp.data.interval.IntervalValue copy(Object value) {
				return convertObject(value);
			}

			@Override
			public String format(com.sqlapp.data.interval.IntervalValue value) {
				return value == null ? null
						: new com.sqlapp.data.db.datatype.StandardIntervalCodec(
								type.getDataType() == com.sqlapp.data.db.datatype.DataType.INTERVAL
										? com.sqlapp.data.db.datatype.DataType.INTERVAL_DAY_TO_SECOND
										: type.getDataType(),
								18, 6).convert(value).text();
			}
		};
		type.setConverter(converter).setFormatter(converter).setLiteral("INTERVAL '",
				"' " + name.substring("INTERVAL".length()).strip());
	}

	@Override
	public String getSqlValueDefinition(com.sqlapp.data.schemas.Column column, Object value) {
		if (column.getDataType() != null
				&& column.getDataType().getMetaTtype() == com.sqlapp.data.db.datatype.MetaType.INTERVAL)
			return value == null ? "NULL"
					: new VerticaIntervalJdbcTypeHandler(column.getDataType()).literal(value, column);
		return super.getSqlValueDefinition(column, value);
	}

	/**
	 * バックスラッシュを含む値は、{@code StandardConformingStrings} の設定に依存しない拡張文字列リテラル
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
		return toStandardStringLiteral(value);
	}

	/**
	 * {@code CHAR(n)} and {@code VARCHAR(n)} count UTF-8 bytes.
	 */
	@Override
	public com.sqlapp.data.db.dialect.CharacterLengthSupport getCharacterLengthSupport(
			final com.sqlapp.data.db.datatype.DataType dataType) {
		return com.sqlapp.data.db.dialect.CharacterLengthSupport.BYTES;
	}
}
