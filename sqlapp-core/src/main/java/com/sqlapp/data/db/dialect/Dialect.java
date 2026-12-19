/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect;

import static com.sqlapp.data.db.datatype.DataType.BIGINT;
import static com.sqlapp.data.db.datatype.DataType.DECIMAL;
import static com.sqlapp.data.db.datatype.DataType.INT;
import static com.sqlapp.data.db.datatype.DataType.SMALLINT;
import static com.sqlapp.data.db.datatype.DataType.TINYINT;
import static com.sqlapp.util.CommonUtils.LEN_2GB;
import static com.sqlapp.util.CommonUtils.cast;
import static com.sqlapp.util.CommonUtils.isEmpty;
import static com.sqlapp.util.CommonUtils.trim;
import static com.sqlapp.util.DateUtils.truncateMilisecond;

import java.io.Serializable;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import com.sqlapp.data.converter.ConvertObject;
import com.sqlapp.data.converter.Converter;
import com.sqlapp.data.converter.Formatter;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.datatype.DbDataType;
import com.sqlapp.data.db.datatype.DbDataTypeCollection;
import com.sqlapp.data.db.datatype.DefaultJdbcTypeHandler;
import com.sqlapp.data.db.datatype.util.ColumnTypeMatcher;
import com.sqlapp.data.db.datatype.util.RegexColumnTypeMatcher;
import com.sqlapp.data.db.datatype.util.RegexColumnTypeMatcher.MatcherColumn;
import com.sqlapp.data.db.datatype.util.SimpleColumnTypeMatcher;
import com.sqlapp.data.db.datatype.util.TypeInformation;
import com.sqlapp.data.db.dialect.jdbc.metadata.JdbcCatalogReader;
import com.sqlapp.data.db.dialect.util.SqlSplitter;
import com.sqlapp.data.db.dialect.util.SqlSplitter.SplitResult;
import com.sqlapp.data.db.dialect.util.SqlTerminator;
import com.sqlapp.data.db.metadata.CatalogReader;
import com.sqlapp.data.db.metadata.MetadataReaderUtils;
import com.sqlapp.data.db.sql.SimpleSqlFactoryRegistry;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.db.sql.NativeUpsertStrategy;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.CascadeRule;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.DbCommonObject;
import com.sqlapp.data.schemas.Domain;
import com.sqlapp.data.schemas.Index;
import com.sqlapp.data.schemas.IndexType;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Sequence;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.properties.DataTypeLengthProperties;
import com.sqlapp.jdbc.sql.CorrelationStrategy;
import com.sqlapp.jdbc.sql.JdbcHandler;
import com.sqlapp.jdbc.sql.ResultSetNext;
import com.sqlapp.jdbc.sql.node.SqlNode;
import com.sqlapp.util.AbstractSqlBuilder;
import com.sqlapp.jdbc.sql.count.CountSqlSyntax;
import com.sqlapp.util.CaseInsensitiveMap;
import com.sqlapp.util.CommonUtils;
import com.sqlapp.util.SqlBuilder;

/**
 * 標準的なDBのDialiect
 * 
 * @author satoh
 * 
 */
public class Dialect implements Serializable, Comparable<Dialect> {
	/**
	 * Maps native MySQL-family TIMESTAMP to this dialect's registered instant type.
	 * A null default expression leaves current-time defaults for manual review.
	 */
	protected final ColumnMigration.Result migrateNativeTimestamp(final Column source, final int maxPrecision,
			final boolean fixedPrecision, final String currentTimeDefault) {
		if (source.getDataType() != DataType.TIMESTAMPVERSION
				|| !"TIMESTAMP".equalsIgnoreCase(source.getDataTypeName())) {
			return ColumnMigration.noRule(source, this);
		}
		return ColumnMigration.mapNativeTimestamp(source, this, maxPrecision, fixedPrecision, currentTimeDefault);
	}

	/**
	 * Default table conversion retains the remapped Schema without vendor changes.
	 */
	public boolean supportsTableMigration() {
		return false;
	}

	/**
	 * Default table conversion retains the remapped Schema without vendor changes.
	 */
	protected TableMigration.Result convertTableForMigration(final com.sqlapp.data.schemas.Table source,
			final com.sqlapp.data.schemas.Table remapped, final Dialect sourceDialect,
			final java.util.Map<String, String> settings) {
		if (!settings.isEmpty())
			throw new IllegalArgumentException("Table migration settings are unsupported by " + getProductName());
		return new TableMigration.Result(remapped.clone(), java.util.List.of());
	}

	/**
	 * Projects an explicitly configured source column without changing Reader
	 * defaults.
	 */
	public Column projectMigrationSourceColumn(final Column source, final java.util.Map<String, String> settings) {
		if (!settings.isEmpty())
			throw new IllegalArgumentException("Source migration settings are unsupported by " + getProductName());
		return source.clone();
	}

	/**
	 * Target-specific type rules used only by explicit column migration. Without a
	 * rule the result reports that no rule exists.
	 */
	protected ColumnMigration.Result convertColumnForMigration(final Column source) {
		return ColumnMigration.noRule(source, this);
	}

	/**
	 * How this dialect keeps a length of the character type that counts characters
	 * ({@link com.sqlapp.data.schemas.CharacterSemantics#Char}). Dialects override
	 * this to state the unit of their lengths; {@link CharacterLengths} uses it
	 * when a Schema is created on another product.
	 *
	 * @param dataType {@link DataType#CHAR} or {@link DataType#VARCHAR}
	 * @return the support; {@link CharacterLengthSupport#UNKNOWN} by default
	 */
	public CharacterLengthSupport getCharacterLengthSupport(final DataType dataType) {
		return CharacterLengthSupport.UNKNOWN;
	}

	/**
	 * Unit of a length declared without a unit on this dialect.
	 *
	 * @param dataType {@link DataType#CHAR} or {@link DataType#VARCHAR}
	 * @return {@code Char} when lengths count characters, {@code Byte} when they
	 *         count bytes, {@code null} when a database setting decides or the
	 *         unit is not known
	 */
	public com.sqlapp.data.schemas.CharacterSemantics getDefaultCharacterSemantics(final DataType dataType) {
		switch (getCharacterLengthSupport(dataType)) {
		case CHARACTERS:
			return com.sqlapp.data.schemas.CharacterSemantics.Char;
		case NATIONAL_TYPES:
		case BYTES:
			return com.sqlapp.data.schemas.CharacterSemantics.Byte;
		default:
			return null;
		}
	}

	/**
	 * Marks a {@code CHAR} or {@code VARCHAR} column so that this dialect declares
	 * its length in characters. Called only when
	 * {@link #getCharacterLengthSupport(DataType)} is
	 * {@link CharacterLengthSupport#DECLARED_UNIT}. The default records
	 * {@code Char} semantics, which the SQL builder writes when the data type
	 * supports both units.
	 *
	 * @param column the column to change
	 */
	public void declareCharacterLength(final Column column) {
		column.setCharacterSemantics(com.sqlapp.data.schemas.CharacterSemantics.Char);
	}

	/**
	 * Recognition and rendering of column default expressions for migration between
	 * dialects.
	 *
	 * @return default expression support of this dialect
	 */
	public com.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionSupport getDefaultExpressionSupport() {
		return new com.sqlapp.data.db.dialect.defaultvalue.StandardDefaultExpressionSupport(this);
	}

	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = -6651943701544804926L;

	public static final String COLUMN_SIZE = "SIZE";
	public static final String COLUMN_PRECISION = "PRECISION";
	public static final String COLUMN_SCALE = "SCALE";
	public static final String COLUMN_DEFAULT_VALUE = "DEFAULT_VALUE";

	/**
	 * システム予約スキーマ
	 */
	private final String[] SYSTEM_SCHEMA = new String[] {};

	/**
	 * デフォルトのDBの製品名
	 */
	public static final String DefaultDbType = "Standard";
	/**
	 * データ型のコレクション
	 */
	private final DbDataTypeCollection dbDataTypes = new DbDataTypeCollection();

	/**
	 * インデックスタイプ名のコレクション
	 */
	private final Map<String, IndexType> indexTypeNameMap = new CaseInsensitiveMap<IndexType>();

	/**
	 * コンストラクタ
	 */
	protected Dialect(final Supplier<Dialect> nextVersionDialectSupplier) {
		registerDataType();
		this.nextVersionDialectSupplier = nextVersionDialectSupplier;
	}

	/**
	 * Options required to recreate this dialect from a persisted Schema model. The
	 * default dialect has no options.
	 */
	public Map<String, String> getDialectOptions() {
		return Map.of();
	}

	/** Register the supported data types. */
	protected void registerDataType() {
		// CHAR
		getDbDataTypes().addChar(254);
		// VARCHAR
		getDbDataTypes().addVarchar(2000);
		// LONGVARCHAR
		getDbDataTypes().addLongVarchar(2000);
		// CLOB
		getDbDataTypes().addClob("CLOB", LEN_2GB);
		// NCHAR
		getDbDataTypes().addNChar(254);
		// NVARCHAR
		getDbDataTypes().addNVarchar(2000);
		// LONGNVARCHAR
		getDbDataTypes().addLongNVarchar(2000, type -> {
		});
		// NCLOB
		getDbDataTypes().addNClob(LEN_2GB, type -> {
		});
		// Blob
		getDbDataTypes().addBlob("BLOB", LEN_2GB, type -> {
		});
		// TINYINT
		getDbDataTypes().addTinyInt(type -> {
		});
		// SMALLINT
		getDbDataTypes().addSmallInt(type -> {
		});
		// INT
		getDbDataTypes().addInt();
		// BIGINT
		getDbDataTypes().addBigInt(type -> {
		});
		// REAL
		getDbDataTypes().addReal(type -> {
		});
		// Double
		getDbDataTypes().addDouble(type -> {
		});
		// Date
		getDbDataTypes().addDate(type -> {
			type.setDefaultValueLiteral(getCurrentDateFunction());
		});
		// Time
		getDbDataTypes().addTime(type -> {
			type.setDefaultValueLiteral(getCurrentTimeFunction());
		});
		// Timestamp
		getDbDataTypes().addTimestamp(type -> {
			type.setDefaultValueLiteral(getCurrentTimestampFunction());
		});
		// Decimal
		getDbDataTypes().addDecimal(type -> {
		});
		// Numeric
		getDbDataTypes().addNumeric(type -> {
		});
	}

	/**
	 * カラムに対応したDBのデータ型の詳細情報を取得します。型が見つからない場合は最も近い型を返します。
	 * 
	 * @param column カラム
	 * @return カラムに対応したDBのデータ型の詳細情報
	 */
	public DbDataType<?> getDbDataType(final DataTypeLengthProperties<?> column) {
		if (column.getDataType() != null && (column.getDataType().isOther() || column.getDataType().isDomain())) {
			if (column instanceof DbCommonObject) {
				final Schema schema = ((DbCommonObject<?>) column).getAncestor(Schema.class);
				if (schema != null) {
					final Domain domain = schema.getDomains().get(column.getDataTypeName());
					if (domain != null) {
						return getDbDataTypes().getDbType(domain.getDataType(), domain.getLength());
					}
				}
			}
		}
		return getDbDataTypes().getDbType(column.getDataType(), column.getLength());
	}

	/**
	 * Optional default row converter/formatter for a dialect's value
	 * representation. Explicit Column converters take precedence. Null preserves
	 * the shared default.
	 */
	public com.sqlapp.data.converter.Converter<?> getColumnValueConverter(final Column column) {
		return null;
	}

	public boolean setDbType(final int sqlType, final String productDataType, final Long lengthOrPrecision,
			final Integer scale, final DataTypeLengthProperties<?> column) {
		return setDbType(DataType.valueOf(sqlType), productDataType, lengthOrPrecision, scale, column);
	}

	/**
	 * 最重要
	 * 
	 * @param productDataType
	 * @param lengthOrPrecision
	 * @param scale
	 * @param column
	 * @return
	 */
	public boolean setDbType(final String productDataType, final Long lengthOrPrecision, final Integer scale,
			final DataTypeLengthProperties<?> column) {
		return setDbType(null, productDataType, lengthOrPrecision, scale, column);
	}

	/**
	 * Normalizes a Schema column's native type expression. Override when type
	 * expressions contain case-sensitive identifiers or function names. Existing
	 * dialects retain the historical Schema normalization.
	 * 
	 * @param typeName native type expression
	 * @return normalized expression
	 */
	public String normalizeDataTypeName(final String typeName) {
		return typeName == null ? null : com.sqlapp.data.schemas.SchemaUtils.normalizeDataType(typeName);
	}

	public boolean setDbType(final DataType dataType, final String productDataType, final Long lengthOrPrecision,
			final Integer scale, final DataTypeLengthProperties<?> column) {
		Optional<TypeInformation> op = matchDbType(dataType, productDataType, lengthOrPrecision, scale);
		if (op.isPresent()) {
			if (lengthOrPrecision != null) {
				op.get().setLength(lengthOrPrecision);
			}
			if (scale != null) {
				op.get().setScale(scale);
			}
			op.get().set(column);
		}
		return op.isPresent();
	}

	/**
	 * 条件と一致した型情報をかえします
	 * 
	 * @param productDataType   製品型情報
	 * @param lengthOrPrecision Length or Precision
	 * @param scale             Scale
	 * @return 条件と一致した型情報
	 */
	public Optional<TypeInformation> matchDbType(String productDataType, Long lengthOrPrecision, Integer scale) {
		return matchDbType(null, productDataType, lengthOrPrecision, scale);
	}

	/**
	 * 条件と一致した型情報をかえします
	 * 
	 * @param dataType          DataType
	 * @param productDataType   製品型情報
	 * @param lengthOrPrecision Length or Precision
	 * @param scale             Scale
	 * @return 条件と一致した型情報
	 */
	/**
	 * A precision taken from elsewhere (metadata, another database) that the type
	 * cannot hold, such as 14 for DATETIME2 (at most 7), becomes the type's
	 * maximum, which keeps as much of the value as the type allows during a
	 * migration. Length types are not limited here: they are replaced by a larger
	 * type instead.
	 */
	private static Long limitToMaxPrecision(final DbDataType<?> dbDataType, final Long precision) {
		if (precision != null && dbDataType instanceof com.sqlapp.data.db.datatype.PrecisionProperties<?> properties) {
			final Integer max = properties.getMaxPrecision();
			if (max != null && precision > max) {
				return max.longValue();
			}
		}
		return precision;
	}

	public Optional<TypeInformation> matchDbType(final DataType dataType, String productDataType,
			Long lengthOrPrecision, Integer scale) {
		productDataType = normalize(productDataType);
		if (dataType != null && (dataType.isType() || dataType.isDomain() || dataType.isOther())) {
			DbDataType<?> dbDataType = this.getDbDataTypes().getDbType(dataType);
			TypeInformation typeInformation = new TypeInformation();
			typeInformation.setDbDataType(dbDataType);
			typeInformation.setDataTypeName(productDataType);
			return Optional.of(typeInformation);
		}
		Optional<TypeInformation> optional = getDbDataTypes().matchTypeInformation(productDataType, lengthOrPrecision);
		if (optional.isPresent()) {
			TypeInformation typeInformation = optional.get();
			if (typeInformation.getLength().isEmpty()
					|| (lengthOrPrecision != null && typeInformation.isSetDefaultLength())) {
				typeInformation.setLength(limitToMaxPrecision(typeInformation.getDbDataType(), lengthOrPrecision));
			}
			if (typeInformation.getScale().isEmpty() || (scale != null && typeInformation.isSetDefaultScale())) {
				typeInformation.setScale(scale);
			}
			return optional;
		}
		if (dataType == null) {
			TypeInformation typeInformation = createTypeInformation(DataType.OTHER, productDataType, lengthOrPrecision,
					scale);
			return Optional.of(typeInformation);
		}
		DbDataType<?> dbDataType = getDbDataTypes().getDbType(dataType);
		if (dbDataType == null) {
			TypeInformation typeInformation = createTypeInformation(DataType.OTHER, productDataType, lengthOrPrecision,
					scale);
			return Optional.of(typeInformation);
		}
		DataType sarrogation = dbDataType.getSizeSarrogation(lengthOrPrecision);
		if (sarrogation == null) {
			TypeInformation typeInformation = createTypeInformation(DataType.OTHER, productDataType, lengthOrPrecision,
					scale);
			return Optional.of(typeInformation);
		}
		dbDataType = getDbDataTypes().getDbType(sarrogation, lengthOrPrecision);
		TypeInformation typeInformation = new TypeInformation();
		typeInformation.setDbDataType(dbDataType);
		typeInformation.setDataTypeName(productDataType);
		return Optional.of(typeInformation);
	}

	private TypeInformation createTypeInformation(final DataType dataType, String productDataType,
			Long lengthOrPrecision, Integer scale) {
		TypeInformation typeInformation = new TypeInformation();
		typeInformation.setDataType(DataType.OTHER);
		typeInformation.setDataTypeName(productDataType);
		if (typeInformation.getLength().isEmpty()) {
			typeInformation.setLength(lengthOrPrecision);
		}
		if (typeInformation.getScale().isEmpty()) {
			typeInformation.setScale(scale);
		}
		return typeInformation;
	}

	protected ColumnTypeMatcher createColumnTypeMatcher(String... patterns) {
		return new SimpleColumnTypeMatcher(patterns);
	}

	protected ColumnTypeMatcher createRegexColumnTypeMatcher(String pattern, MatcherColumn... matcherColumns) {
		return new RegexColumnTypeMatcher(pattern, matcherColumns);
	}

	private String normalize(String dataTypeName) {
		String text = trim(dataTypeName);
		if (text != null && text.matches("(?is)(STRUCT|MAP|UNION)\\s*\\(.*"))
			return text;
		if (com.sqlapp.data.schemas.SchemaUtils.isQuotedQualifiedTypeName(text)
				|| com.sqlapp.data.schemas.SchemaUtils.isQuotedUserTypeName(text))
			return text;
		text = CommonUtils.unwrap(text, '"');
		return text.replaceAll("\s+", " ");
	}

	/**
	 * インデックスタイプ名とインデックスタイプの設定
	 * 
	 * @param name
	 * @param indexType
	 */
	protected void setIndexTypeName(final String name, final IndexType indexType) {
		indexTypeNameMap.put(name, indexType);
	}

	/**
	 * インデックスタイプ名とインデックスタイプの設定
	 * 
	 * @param name
	 * @param indexType
	 */
	protected void setIndexTypeName(final IndexType indexType) {
		indexTypeNameMap.put(indexType.getSqlValue(), indexType);
	}

	/**
	 * DB製品名
	 */
	public String getProductName() {
		return DefaultDbType;
	}

	/**
	 * 文字列の文字数（バイト数ではない）を返すSQL関数名。DDLリスク診断の実データ検査で使用します。
	 * 文字数を返すことを確認できたDialectだけがオーバーライドします。
	 * 
	 * @return 関数名。不明な場合は {@code null}
	 */
	public String getCharacterLengthFunction() {
		return null;
	}

	/**
	 * DB製品名(シンプル名)
	 */
	public String getSimpleName() {
		return DefaultDbType.toLowerCase();
	}

	/**
	 * LIMIT句のサポート
	 */
	public boolean supportsLimit() {
		return false;
	}

	/**
	 * Offset句のサポート
	 */
	public boolean supportsLimitOffset() {
		return false;
	}

	/**
	 * Identityのサポート
	 */
	public boolean supportsIdentity() {
		return false;
	}

	/**
	 * IDENTITYカラム作成時の構文
	 * 
	 * @return IDENTITYカラム作成時の構文
	 */
	public String getIdentityColumnString() {
		return null;
	}

	/**
	 * SEQUENCEのサポート
	 */
	public boolean supportsSequence() {
		return false;
	}

	/**
	 * WITHステートメントのサポート
	 */
	public boolean supportsWith() {
		return false;
	}

	/**
	 * TABLE_NAME AS alias
	 */
	public boolean supportsTableNameAlias() {
		return true;
	}

	/**
	 * WITHステートメント再帰のサポート
	 */
	public boolean supportsWithRecursive() {
		return false;
	}

	/**
	 * Syntax for automatic count conversion of an evaluated read query.
	 * <p>
	 * Returns null by default, meaning the dialect has no tested derived-table
	 * count wrapper and callers must supply an explicit count query. A dialect
	 * overrides this only after its wrapper, alias and count result type are
	 * verified.
	 * </p>
	 *
	 * @return the syntax, or null when automatic conversion is unsupported
	 */
	public CountSqlSyntax getCountSqlSyntax() {
		return null;
	}

	/**
	 * Native UPSERT syntax generated by this dialect's {@link SqlType#MERGE}
	 * factory, for single-row insert-or-update by object mappings.
	 * <p>
	 * Returns null by default: the dialect has no verified native strategy, and
	 * callers must refuse UPSERT rather than emulate it. A dialect overrides this
	 * only after its MERGE factory output and version range have been checked.
	 * </p>
	 *
	 * @return the strategy, or null when native UPSERT is unsupported
	 */
	public NativeUpsertStrategy getNativeUpsertStrategy() {
		return null;
	}

	/**
	 * Whether inserting explicit values into an identity column requires a
	 * session setting (for example SQL Server {@code SET IDENTITY_INSERT}). Callers
	 * that cannot manage that setting must refuse explicit identity values.
	 */
	public boolean requiresSessionSettingForExplicitIdentityValues() {
		return false;
	}

	/**
	 * TOP句のサポート
	 */
	public boolean supportsTop() {
		return false;
	}

	/**
	 * ROWNUM句のサポート
	 */
	public boolean supportsRownum() {
		return false;
	}

	/**
	 * 関数オーバーロードのサポート
	 */
	public boolean supportsFunctionOverload() {
		return false;
	}

	/**
	 * プロシージャオーバーロードのサポート
	 */
	public boolean supportsProcedureOverload() {
		return false;
	}

	/**
	 * DOMAINのサポート
	 */
	public boolean supportsDomain() {
		return false;
	}

	/**
	 * VALUES句のサポート
	 * 
	 * @return VALUES句のサポート
	 */
	public boolean supportsValues() {
		return false;
	}

	/**
	 * DOMAIN制約時にカラムを示すキーワード
	 * 
	 * @return DOMAIN制約時にカラムを示すキーワード
	 */
	public String domainCheckConstraintColumnName() {
		return null;
	}

	/**
	 * Returns the default value expression used when an identity column is part of
	 * an INSERT. Dialects may vary this by the column's generation type.
	 *
	 * @param column identity column
	 * @return identity value expression, or {@code null} when the column must be
	 *         omitted
	 */
	public String getIdentityInsertDefaultValue(Column column) {
		return null;
	}

	/**
	 * IDENTITYのINSERT時のSELECT文
	 * 
	 * @return IDENTITYのINSERT時のSELECT文
	 */
	public String getIdentitySelectString() {
		return null;
	}

	public String getSequenceNextValString(final String sequenceName) {
		return null;
	}

	/**
	 * Merge文のサポート
	 * 
	 * @return Merge文のサポート
	 */
	public boolean supportsMerge() {
		return false;
	}

	/**
	 * クォート開始文字
	 */
	public char getCloseQuote() {
		return '"';
	}

	/**
	 * クォート終了文字
	 */
	public char getOpenQuote() {
		return '"';
	}

	/**
	 * CHAR,VARCHARよりもNCHAR,NVARCHARを推奨するか SQL Server対策
	 * 
	 * @return CHAR,VARCHARよりもNCHAR,NVARCHARを推奨するか
	 */
	public boolean recommendsNTypeChar() {
		return false;
	}

	/**
	 * カラムに紐づくSEQUENCEのサポート PostgreSQLのserial4,serial8対策
	 * 
	 * @return カラムに紐づくSEQUENCEのサポート
	 */
	public boolean supportsColumnSequence() {
		return false;
	}

	/**
	 * Returns whether identity values may be allocated from the sequence associated
	 * with the identity column before a multi-row INSERT.
	 */
	public boolean supportsIdentitySequencePreallocation() {
		return false;
	}

	/**
	 * Returns whether values for a non-identity sequence-backed column may be
	 * allocated before a multi-row INSERT.
	 */
	public boolean supportsSequencePreallocation() {
		return false;
	}

	/** Maximum number of sequence values requested by a single JDBC query. */
	public int getSequenceQueryBatchSize() {
		return Integer.MAX_VALUE;
	}

	/** Expands values returned by a dialect-specific sequence reservation. */
	public List<Object> expandSequenceValues(final Sequence sequence, final List<Object> values, final int count) {
		return values;
	}

	/**
	 * Returns whether generated identity values require an explicitly associated
	 * sequence because the dialect cannot return all generated keys.
	 */
	public boolean requiresIdentitySequenceForGeneratedKeys() {
		return false;
	}

	/**
	 * Returns whether INSERT rows requiring generated identity values must be
	 * rejected because the dialect cannot return every generated value safely in
	 * input order.
	 */
	public boolean requiresExplicitIdentityValuesForGeneratedKeys() {
		return false;
	}

	/**
	 * Whether the rows of a multi-row INSERT accept parameters without a type. When
	 * false, a tree session inserts rows that already have their sequence values
	 * with a JDBC batch of the ordinary single-row INSERT.
	 */
	public boolean supportsInsertRowsParameters() {
		return true;
	}

	/**
	 * Whether the JDBC driver accepts {@code prepareStatement(sql, String[])}
	 * to request specific generated key columns instead of
	 * {@link java.sql.Statement#RETURN_GENERATED_KEYS}.
	 */
	public boolean supportsGeneratedKeyColumnNames() {
		return true;
	}

	/**
	 * カラムでの式をサポートするかを返します
	 * 
	 * @return カラムでの式をサポート
	 */
	public boolean supportsColumnFormula() {
		return false;
	}

	/**
	 * 現在日付の取得関数
	 */
	public String getCurrentDateFunction() {
		return "TO_DATE(TO_CHAR(CURRENT_TIMESTAMP, 'YYYY-MM-DD'), 'YYYY-MM-DD')";
	}

	/**
	 * 現在日時の取得関数
	 * 
	 * @return 現在日時の取得関数
	 */
	public String getCurrentDateTimeFunction() {
		return "CURRENT_DATETIME";
	}

	/**
	 * 現在時刻(Time)タイムゾーンなしの取得関数
	 * 
	 * @return 現在時刻(Time)タイムゾーンなしの取得関数
	 */
	public String getCurrentTimeFunction() {
		return "CURRENT_TIME";
	}

	/**
	 * 現在時刻(Timestamp)タイムゾーン付きの取得関数
	 * 
	 * @return 現在時刻(Timestamp)タイムゾーン付きの取得関数
	 */
	public String getCurrentTimeWithTimeZoneFunction() {
		return null;
	}

	/**
	 * 現在日時(Timestamp)の取得関数
	 * 
	 * @return 現在日時(Timestamp)の取得関数
	 */
	public String getCurrentTimestampFunction() {
		return "CURRENT_TIMESTAMP";
	}

	/**
	 * 現在日時(Timestamp)タイムゾーン付きの取得関数
	 * 
	 * @return 現在日時(Timestamp)タイムゾーン付きの取得関数
	 */
	public String getCurrentTimestampWithTimeZoneFunction() {
		return "CURRENT_TIMESTAMP";
	}

	/**
	 * 既定のスキーマ
	 * 
	 * @return 既定のスキーマ
	 */
	public String defaultSchema() {
		return null;
	}

	/**
	 * デフォルト値で関数の使用可能
	 * 
	 * @return デフォルト値で関数の使用可能
	 */
	public boolean supportsDefaultValueFunction() {
		return false;
	}

	/**
	 * DROPの制約のカスケード削除のサポート
	 */
	public boolean supportsDropCascade() {
		return false;
	}

	/**
	 * カスケード削除のサポート
	 */
	public boolean supportsCascadeDelete() {
		return false;
	}

	/**
	 * DBが入力された文字を大文字、小文字で扱う方法
	 * 
	 * @return DBが入力された文字を大文字、小文字で扱う方法
	 */
	public DefaultCase getDefaultCase() {
		return DefaultCase.UpperCase;
	}

	/**
	 * サポートしているDELETE時のカスケードのルールの判定
	 * 
	 * @param rule
	 * @return サポートしているDELETE時のカスケードのルールの判定
	 */
	public boolean supportsRuleOnDelete(final CascadeRule rule) {
		if (rule == CascadeRule.None) {
			return true;
		}
		return false;
	}

	/**
	 * カスケード更新のサポート
	 */
	public boolean supportsCascadeUpdate() {
		return false;
	}

	/**
	 * DBカタログのサポート
	 */
	public boolean supportsCatalog() {
		return false;
	}

	/**
	 * DBスキーマのサポート
	 */
	public boolean supportsSchema() {
		return false;
	}

	/**
	 * インデックス名のテーブルスコープ
	 */
	public boolean supportsIndexNameTableScope() {
		return false;
	}

	/**
	 * サポートしているUPDATE時のカスケードのルールの判定
	 * 
	 * @param rule
	 */
	public boolean supportsRuleOnUpdate(final CascadeRule rule) {
		if (rule == CascadeRule.None) {
			return true;
		}
		return false;
	}

	/**
	 * ON UPDATE,ON DELETEのオプションでRistrictをサポートしているか RISTRICTとNO ACTIONの違いは、
	 * RISTRICTが即時チェックで、NO ACTIONがトランザクションの最後にチェック
	 */
	public boolean supportsCascadeRistrict() {
		return false;
	}

	/**
	 * Result set type of the root query of a tree session, whose cursor stays open
	 * while child reads and writes run on the same connection. A dialect whose
	 * driver would load the remaining rows into memory at the next statement can
	 * select a server cursor. The rows must not change through updates made during
	 * the traversal, so a dynamic cursor is not suitable.
	 */
	public com.sqlapp.jdbc.sql.ResultSetType getTreeRootResultSetType() {
		return com.sqlapp.jdbc.sql.ResultSetType.TYPE_FORWARD_ONLY;
	}

	/**
	 * executeBatch実行時の成功時件数を 個別に返す事が出来るか?
	 */
	public boolean supportsBatchExecuteResult() {
		return true;
	}

	/**
	 * executeBatch実行時に生成されたキーを戻すことが出来るか?
	 */
	public boolean supportsBatchExecuteGeneratedKeys() {
		return false;
	}

	/**
	 * Maximum number of rows for which a generated-key result can be mapped back to
	 * input rows safely. The data session splits only generated-key batches to this
	 * size. Dialects whose drivers return only the final key from a JDBC batch
	 * should return {@code 1}.
	 */
	public int getMaxGeneratedKeysBatchSize() {
		return Integer.MAX_VALUE;
	}

	/**
	 * Returns column names to pass to
	 * {@link Connection#prepareStatement(String, String[])} when generated keys
	 * must be requested by name.
	 */
	public String[] getGeneratedKeyColumnNames(final Table table, final Column identityColumn) {
		return null;
	}

	/**
	 * Returns whether generated keys can be captured by a dialect-specific
	 * mechanism while retaining {@link java.sql.Statement#executeBatch()}.
	 */
	public boolean supportsBatchExecuteGeneratedKeysCapture() {
		return false;
	}

	/** Prepares dialect-specific generated-key capture for the next batch. */
	public void prepareBatchExecuteGeneratedKeys(Connection connection, Table table, Column identityColumn)
			throws SQLException {
	}

	/** Adds dialect-specific generated-key capture to an INSERT statement. */
	public String handleBatchExecuteGeneratedKeysSql(Table table, Column identityColumn, String sql) {
		return sql;
	}

	/** Returns the keys captured by the most recently executed batch. */
	public List<Object> getBatchExecuteGeneratedKeys(Connection connection, Table table, Column identityColumn)
			throws SQLException {
		return Collections.emptyList();
	}

	/**
	 * Returns whether a multi-row INSERT can expose its changed rows as a result
	 * set. This avoids JDBC batch generated-key limitations without executing rows
	 * individually.
	 */
	public boolean supportsInsertReturningResultSet() {
		return false;
	}

	/**
	 * Wraps a multi-row INSERT so that its generated identity values are returned.
	 */
	public String handleInsertReturningSql(Table table, Column identityColumn, String sql) {
		return sql;
	}

	/** Maximum parameter markers accepted in one prepared statement. */
	public int getMaxStatementParameterCount() {
		return Integer.MAX_VALUE;
	}

	/**
	 * Returns whether a forward-only, read-only cursor can remain open across a
	 * commit for the current connection. Dialects may override this when a driver
	 * does not report its capability correctly.
	 *
	 * @param connection JDBC connection
	 * @return whether holdable cursors are supported
	 * @throws SQLException if metadata cannot be read
	 */
	public boolean supportsHoldCursorsOverCommit(Connection connection) throws SQLException {
		return connection.getMetaData().supportsResultSetHoldability(ResultSet.HOLD_CURSORS_OVER_COMMIT);
	}

	/**
	 * 文字列がクォートされているかの判定
	 * 
	 * @param target
	 * @return 文字列がクォートされているかの判定
	 */
	public boolean isQuoted(final String target) {
		if (isEmpty(target)) {
			return false;
		}
		if (target.length() >= 2 && target.charAt(0) == getOpenQuote()
				&& target.charAt(target.length() - 1) == getCloseQuote()) {
			return true;
		}
		return false;
	}

	private final Pattern quatePattern = Pattern.compile("[a-z_$][a-z0-9_$]*", Pattern.CASE_INSENSITIVE);

	/**
	 * クォートの必要性の判定
	 * 
	 * @param target
	 * @return クォートの必要性の判定
	 */
	public boolean needQuote(final String target) {
		if (isEmpty(target)) {
			return false;
		}
		if (isQuoted(target)) {
			return false;
		}
		final boolean ret = quatePattern.matcher(target).matches();
		if (ret) {
			if (getDefaultCase() == DefaultCase.LowerCase) {
				if (CommonUtils.eq(target.toLowerCase(), target)) {
					return false;
				}
			} else if (getDefaultCase() == DefaultCase.UpperCase) {
				if (CommonUtils.eq(target.toUpperCase(), target)) {
					return false;
				}
			} else {
				return false;
			}
		}
		return true;
	}

	/**
	 * 必要な識別子をクォートし、内部の終了引用符をエスケープします。 既にクォートされている識別子はそのまま返します。
	 * 
	 * @param target
	 * @return クォートした結果
	 */
	public String quote(final String target) {
		if (isEmpty(target)) {
			return target;
		}
		if (isQuoted(target)) {
			return target;
		}
		if (!needQuote(target)) {
			return target;
		}
		return doQuote(target);
	}

	protected String doQuote(final String target) {
		final StringBuilder builder = new StringBuilder(target.length() + 2);
		final String close = String.valueOf(getCloseQuote());
		builder.append(getOpenQuote()).append(target.replace(close, close + close)).append(getCloseQuote());
		return builder.toString();
	}

	/**
	 * 値全体を1つの識別子として常にクォートし、内部の終了引用符をエスケープします。
	 * <p>
	 * {@link #quote(String)} と異なり、既にクォートされているように見える値や、クォートが不要な値も
	 * そのまま返しません。信頼できない値を識別子として出力する場合に使用します。
	 * </p>
	 * 
	 * @param target 識別子
	 * @return クォートした識別子。{@code null} の場合は {@code null}
	 */
	public String quoteIdentifier(final String target) {
		if (target == null) {
			return null;
		}
		return doQuote(target);
	}

	/**
	 * 値をSQLの文字列リテラルとして出力します。
	 * <p>
	 * 既定では {@code '} で囲み、{@code '} を {@code ''} にエスケープします。バックスラッシュの扱いは
	 * データベースや接続設定によって異なるため、既定ではバックスラッシュを含む値を拒否します。 扱いが確定できるDialectはオーバーライドしてください。
	 * </p>
	 * 
	 * @param value 値
	 * @return 文字列リテラル。{@code null} の場合は {@code null}
	 * @throws IllegalArgumentException 値がNUL文字、または既定の実装でバックスラッシュを含む場合
	 */
	public String toStringLiteral(final String value) {
		if (value == null) {
			return null;
		}
		if (value.indexOf('\\') >= 0) {
			throw new IllegalArgumentException(
					"Backslash in a string literal is not supported for " + getProductName() + ".");
		}
		return toStandardStringLiteral(value);
	}

	/**
	 * 標準SQLの文字列リテラルを作成します。{@code '} を {@code ''} にエスケープし、バックスラッシュは
	 * 通常の文字として扱います。バックスラッシュを特別扱いしないデータベースの {@link #toStringLiteral(String)}
	 * から使用します。
	 * 
	 * @param value 値
	 * @return 文字列リテラル。{@code null} の場合は {@code null}
	 * @throws IllegalArgumentException 値がNUL文字を含む場合
	 */
	protected String toStandardStringLiteral(final String value) {
		if (value == null) {
			return null;
		}
		checkStringLiteral(value);
		return "'" + value.replace("'", "''") + "'";
	}

	/**
	 * 文字列リテラルに出力できない文字を検査します。
	 * 
	 * @param value 値
	 * @throws IllegalArgumentException NUL文字を含む場合
	 */
	protected void checkStringLiteral(final String value) {
		if (value.indexOf('\0') >= 0) {
			throw new IllegalArgumentException("NUL character is not supported in a string literal.");
		}
	}

	/**
	 * 外側の引用符を一組だけ除去し、二重化された終了引用符を復元します。
	 * 
	 * @param target
	 * @return クォートを解除した結果
	 */
	public String unQuote(final String target) {
		if (isQuoted(target)) {
			final String close = String.valueOf(getCloseQuote());
			return target.substring(1, target.length() - 1).replace(close + close, close);
		} else {
			return target;
		}
	}

	/**
	 * このデータベースが、大文字小文字が混在する引用符なしの SQL 識別子を、 大文字小文字を区別しないで処理し、
	 * 大文字小文字混在で格納するかどうかを取得します。
	 * 
	 */
	public boolean storesMixedCaseIdentifiers() {
		return false;
	}

	/**
	 * このデータベースが、大文字小文字が混在する引用符なしの SQL 識別子を、 大文字小文字を区別しないで処理し、 小文字で格納するかどうかを取得します。
	 * 
	 */
	public boolean storesLowerCaseIdentifiers() {
		return false;
	}

	/**
	 * 入力された文字をDBの既定の文字に変換
	 * 
	 */
	public String nativeCaseString(final String value) {
		if (isEmpty(value)) {
			return value;
		}
		if (!storesMixedCaseIdentifiers()) {
			if (storesLowerCaseIdentifiers()) {
				return value.toLowerCase();
			}
			return value.toUpperCase();
		}
		return value;
	}

	/**
	 * 楽観的ロックに使用するカラムの判定
	 * 
	 * @param column 判定対象のDataColumn
	 * @return <code>true</code>楽観的ロックカラム
	 */
	public boolean isOptimisticLockColumn(final Column column) {
		if (column.getDataType().isNumeric()) {
			if ("LOCK_VERSION".equalsIgnoreCase(column.getName()) || "LockVersion".equalsIgnoreCase(column.getName())) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 数値型の設定
	 * 
	 * @param col
	 */
	protected void setDecimalType(final Column column) {
		if (column.getScale() != 0) {
			return;
		}
		// NUMBER(1) holds -9..9: it is a small integer, not a boolean or a bit string.
		if (column.getLength() < 3) {
			column.setDataType(TINYINT);
		} else if (column.getLength() < 5) {
			column.setDataType(SMALLINT);
		} else if (column.getLength() < 10) {
			column.setDataType(INT);
		} else if (column.getLength() < 20) {
			column.setDataType(BIGINT);
		} else {
			column.setDataType(DECIMAL);
		}
	}

	/**
	 * カラムと値の定義からSQLでの定義を取得します。
	 * 
	 * @param column カラム
	 * @param value  値
	 */
	@SuppressWarnings({ "unchecked", "rawtypes" })
	public String getSqlValueDefinition(final Column column, final Object value) {
		final DbDataType<?> dbDataType = getDbDataType(column);
		if (dbDataType == null) {
			column.setDataTypeName(column.getDataTypeName());
		}
		if (value == null) {
			if (column.isNotNull()) {
				if (column.getDefaultValue() != null) {
					return column.getDefaultValue();
				}
			}
			return "NULL";
		} else {
			ConvertObject converter = dbDataType.getConverter();
			if (converter == null) {
				converter = dbDataType.getConverter();
			}
			if (converter == null) {
				converter = column.getConverter();
			}
			Formatter formatter = dbDataType.getFormatter();
			if (formatter == null) {
				formatter = dbDataType.getFormatter();
			}
			if (formatter == null) {
				formatter = column.getFormatter();
			}
			String text;
			if (column.getDataType() != null && column.getDataType().isBinary() && value instanceof String) {
				text = (String) value;
				return "'" + text + "'";
			} else {
				Object obj = converter.convertObject(value);
				if (obj == null) {
					text = null;
				} else {
					text = formatter.format(obj);
				}
			}
			final StringBuilder builder = new StringBuilder();
			if (dbDataType.getLiteralPrefix() != null) {
				builder.append(dbDataType.getLiteralPrefix());
			}
			if ("'".equals(dbDataType.getLiteralPrefix()) || "N'".equalsIgnoreCase(dbDataType.getLiteralPrefix())) {
				if ("'".equals(dbDataType.getLiteralSuffix())) {
					builder.append(text.replace("'", "''"));
				} else {
					builder.append(text);
				}
			} else {
				builder.append(text);
			}
			if (dbDataType.getLiteralSuffix() != null) {
				builder.append(dbDataType.getLiteralSuffix());
			}
			return builder.toString();
		}
	}

	/**
	 * カラムと値の定義から表示用の値を取得します。
	 * 
	 * @param column カラム
	 * @param value  値
	 */
	@SuppressWarnings({ "rawtypes", "unchecked" })
	public String getValueForDisplay(final Column column, final Object value) {
		final DbDataType<?> dbDataType = getDbDataType(column);
		if (value == null) {
			return "<NULL>";
		} else {
			ConvertObject converter = dbDataType.getConverter();
			if (converter == null) {
				converter = dbDataType.getConverter();
			}
			if (converter == null) {
				converter = column.getConverter();
			}
			Formatter formatter = dbDataType.getFormatter();
			if (formatter == null) {
				formatter = dbDataType.getFormatter();
			}
			if (formatter == null) {
				formatter = column.getFormatter();
			}
			Object obj = converter.convertObject(value);
			if (obj == null) {
				return "<NULL>";
			}
			return formatter.format(obj);
		}
	}

	/**
	 * table定義からTEMPテーブル名を取得します。
	 * 
	 * @param table     テーブル定義からTEMPテーブル名を取得します
	 * @param prefix    TEMPテーブル名のPREFIX
	 * @param suffix    TEMPテーブル名のSUFFIX
	 * @param witSchema SCHEMA名の付与
	 * @return TEMPテーブル名
	 */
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
		return getObjectFullName(name);
	}

	public boolean isTemporaryTableSessionDrop() {
		return true;
	}

	/**
	 * SELECT 1 FROM DUALのようなダミーテーブル名
	 * 
	 */
	public String getSelectDummyTableName() {
		return "(VALUES(0))";
	}

	/**
	 * システム予約しているスキーマ
	 * 
	 */
	public String[] getSystemSchema() {
		return SYSTEM_SCHEMA;
	}

	public DbDataTypeCollection getDbDataTypes() {
		return dbDataTypes;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see java.lang.Object#equals(java.lang.Object)
	 */
	@Override
	public boolean equals(final Object obj) {
		if (obj == null) {
			return false;
		}
		if (this == obj) {
			return true;
		}
		if (!this.getClass().equals(obj.getClass())) {
			return false;
		}
		return true;
	}

	/**
	 * 名称からindexタイプの取得
	 * 
	 * @param indexTypeName
	 */
	public IndexType getIndexType(final String indexTypeName) {
		if (indexTypeNameMap.containsKey(indexTypeName)) {
			return indexTypeNameMap.get(indexTypeName);
		}
		return IndexType.parse(indexTypeName);
	}

	/**
	 * 指定されたインデックスタイプをサポートしているかを返します。
	 * 
	 * @param indexType インデックスタイプ
	 * @return サポートしている場合、<code>true</code>
	 */
	public boolean supportsIndexType(final Table table, final Index obj, final IndexType indexType) {
		return indexTypeNameMap.containsValue(indexType);
	}

	/**
	 * Whether CREATE statements of this dialect keep the index type. Index types
	 * this returns {@code false} for are dropped when tables from another product
	 * are created, so the target's default type is used. The default follows
	 * {@link #supportsIndexType}; dialects whose generators reject unknown types
	 * instead of ignoring them override it.
	 *
	 * @param table     table of the index
	 * @param index     the index or constraint index
	 * @param indexType its type
	 */
	public boolean keepsIndexType(final Table table, final Index index, final IndexType indexType) {
		return supportsIndexType(table, index, indexType);
	}

	/**
	 * Whether CREATE INDEX of this dialect can state NULLS FIRST or NULLS LAST for
	 * a key column. When it cannot, the NULLS order of indexes from another product
	 * is dropped and the target's own order is used.
	 */
	public boolean supportsIndexNullsOrder() {
		return false;
	}

	/**
	 * カタログメタデータ読み込みクラスの取得
	 * 
	 */
	public CatalogReader getCatalogReader() {
		return new JdbcCatalogReader(this);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see java.lang.Object#hashCode()
	 */
	@Override
	public int hashCode() {
		return getProductName().hashCode();
	}

	/**
	 * 次のバージョンのDialect
	 */
	private final Supplier<Dialect> nextVersionDialectSupplier;

	/**
	 * 次のバージョンのDialectを取得します
	 * 
	 */
	public Dialect getNextVersionDialect() {
		if (nextVersionDialectSupplier == null) {
			return null;
		}
		return nextVersionDialectSupplier.get();
	}

	/**
	 * オブジェクトの名称を取得します
	 * 
	 * @param objectName
	 * @return オブジェクトの名称
	 */
	public String getObjectFullName(final String objectName) {
		return quote(objectName);
	}

	/**
	 * オブジェクトの名称を取得します
	 * 
	 * @param schemaName
	 * @param objectName
	 * @return オブジェクトの名称
	 */
	public String getObjectFullName(final String schemaName, final String objectName) {
		return getObjectFullName(null, schemaName, objectName);
	}

	/**
	 * オブジェクトの名称を取得します
	 * 
	 * @param catalogName
	 * @param schemaName
	 * @param objectName
	 * @return オブジェクトの名称
	 */
	public String getObjectFullName(final String catalogName, final String schemaName, final String objectName) {
		final StringBuilder builder = new StringBuilder();
		if (!isEmpty(catalogName)) {
			builder.append(quote(catalogName));
			builder.append('.');
		}
		if (!isEmpty(schemaName)) {
			builder.append(quote(schemaName));
			builder.append('.');
		}
		builder.append(quote(objectName));
		return builder.toString();
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see java.lang.Object#toString()
	 */
	@Override
	public String toString() {
		return this.getClass().getSimpleName();
	}

	/**
	 * ミリ秒を除いたDateTimeをJDBCで扱うためのハンドラー
	 * 
	 * @author satoh
	 * 
	 */
	public static class DateTimeTypeHandler extends DefaultJdbcTypeHandler {
		public DateTimeTypeHandler(final java.sql.JDBCType jdbcType, final Converter<?> converter) {
			super(jdbcType, converter);
		}

		/** serialVersionUID */
		private static final long serialVersionUID = -3446371652551511555L;

		@Override
		public void setObject(final PreparedStatement stmt, final int parameterIndex, final Object x)
				throws SQLException {
			if (x == null) {
				stmt.setNull(parameterIndex, java.sql.JDBCType.TIMESTAMP.getVendorTypeNumber());
				return;
			}
			final java.util.Date val = cast(this.statementConverter.convertObject(x));
			stmt.setObject(parameterIndex, truncateMilisecond(val), java.sql.JDBCType.TIMESTAMP);
		}
	}

	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new SimpleSqlFactoryRegistry(this);
	}

	/**
	 * Creates the SQL factory of partition maintenance.
	 *
	 * @return the factory, or {@code null} when partition maintenance is not
	 *         supported by this dialect
	 */
	public com.sqlapp.data.db.partition.PartitionDdlFactory createPartitionDdlFactory() {
		return null;
	}

	/**
	 * Creates the reader of existing partitions for partition maintenance.
	 *
	 * @return the inspector, or {@code null} when partition maintenance is not
	 *         supported by this dialect
	 */
	public com.sqlapp.data.db.partition.PartitionInspector createPartitionInspector() {
		return null;
	}

	/**
	 * Creates the database operations of applying partition maintenance.
	 *
	 * @return the operations, or {@code null} when applying is not supported by
	 *         this dialect
	 */
	public com.sqlapp.data.db.partition.PartitionApplySupport createPartitionApplySupport() {
		return null;
	}

	/**
	 * サポートされた型のセットを返します
	 * 
	 */
	public Set<Class<?>> supportedSchemaTypes() {
		return MetadataReaderUtils.supportedSchemaTypes(this.getCatalogReader());
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see java.lang.Comparable#compareTo(java.lang.Object)
	 */
	@Override
	public int compareTo(final Dialect o) {
		if (this.equals(o)) {
			return 0;
		}
		Set<Dialect> set = getNexts(this);
		if (set.contains(o)) {
			return -1;
		} else {
			set = getNexts(o);
			if (set.contains(this)) {
				return 1;
			} else {
				return 0;
			}
		}
	}

	private Set<Dialect> getNexts(Dialect o) {
		final Set<Dialect> set = CommonUtils.linkedSet();
		while (true) {
			if (o.getNextVersionDialect() == null || o == o.getNextVersionDialect()) {
				break;
			} else {
				set.add(o.getNextVersionDialect());
				o = o.getNextVersionDialect();
			}
		}
		return set;
	}

	/**
	 * SQL標準のOffset rows onlyをサポートしているか?
	 */
	public boolean supportsStandardOffsetFetchRows() {
		return false;
	}

	public AbstractSqlBuilder<?> createSqlBuilder() {
		return new SqlBuilder(this);
	}

	public SqlSplitter createSqlSplitter() {
		return new SqlSplitter(this);
	}

	/**
	 * SqlNodeからJDBCハンドラーを生成します
	 * 
	 * @param sqlNode SQL
	 * @return JdbcHandler
	 */
	public JdbcHandler createJdbcHandler(final SqlNode sqlNode) {
		final JdbcHandler jdbcHandler = new JdbcHandler(sqlNode);
		return jdbcHandler;
	}

	/**
	 * SqlNodeからJDBCハンドラーを生成します
	 * 
	 * @param sqlNode          SQL
	 * @param resultSetHandler ResultSet Handler
	 * @return JdbcHandler
	 */
	public JdbcHandler createJdbcHandler(final SqlNode sqlNode, ResultSetNext resultSetHandler) {
		final JdbcHandler jdbcHandler = new JdbcHandler(sqlNode, resultSetHandler);
		return jdbcHandler;
	}

	/**
	 * set a change SQL Delimiter text;
	 * 
	 * @param sql           SQL
	 * @param sqlTerminator SqlTerminator
	 */
	public void setChangeAndResetSqlDelimiter(String sql, final SqlTerminator sqlTerminator) {
	}

	/**
	 * SQLからSQL区切り文字を生成します。
	 * 
	 * @param sql SQL
	 * @return SQL区切り文字
	 */
	public SqlTerminator createSqlDelimiter(String sql) {
		SqlTerminator sqlTerminator = new SqlTerminator();
		setChangeAndResetSqlDelimiter(sql, sqlTerminator);
		return sqlTerminator;
	}

	protected String getDelimiter(final String sql, final String[] delimiters) {
		for (int i = 0; i < delimiters.length; i++) {
			final String del = delimiters[i];
			if (!sql.contains(del)) {
				return del;
			}
		}
		int len = 2;
		while (true) {
			final StringBuilder builder = new StringBuilder(len);
			for (int i = 0; i < delimiters.length; i++) {
				for (int j = 0; j < len; j++) {
					builder.append(delimiters[i]);
				}
				final String del = builder.toString();
				if (!sql.contains(del)) {
					return del;
				}
			}
			len++;
		}
	}

	/**
	 * SQLを分割した結果を文字列に戻します
	 * 
	 * @param results SQLを分割した結果
	 * @return 文字列
	 */
	public String toText(final Collection<SplitResult> results) {
		return toText(results, result -> result.getTextType() != null && result.getTextType().isComment(),
				result -> result.getText());
	}

	/**
	 * SQLを分割した結果を文字列に戻します
	 * 
	 * @param results SQLを分割した結果
	 * @return 文字列
	 */
	public String toTextFromSqlOperation(final Collection<SqlOperation> results) {
		return toText(results, result -> result.getSqlType() != null && result.getSqlType().isComment(),
				result -> result.getSqlText());
	}

	/**
	 * Renders statements as a script that this dialect's splitter can split again:
	 * an optional delimiter switch, the statement, its terminator (';' unless the
	 * dialect switches delimiters) and an optional delimiter reset. Comments and
	 * blank text are written as they are.
	 */
	private <X> String toText(final Collection<X> sqls, Predicate<X> commentPredicate,
			Function<X, String> sqlTextFunc) {
		final StringBuilder builder = new StringBuilder();
		if (sqls == null) {
			return "";
		}
		for (final X result : sqls) {
			if (result == null) {
				continue;
			}
			final String sqlText = sqlTextFunc.apply(result);
			if (sqlText == null) {
				continue;
			}
			if (commentPredicate.test(result) || CommonUtils.isBlank(sqlText)) {
				builder.append(sqlText).append('\n');
				continue;
			}
			final SqlTerminator sqlTerminator = createSqlDelimiter(sqlText);
			final String start = sqlTerminator.getStartStatementTerminator();
			final String terminator = CommonUtils.isBlank(sqlTerminator.getTerminator()) ? ";"
					: sqlTerminator.getTerminator().strip();
			final String end = sqlTerminator.getEndStatementTerminator();
			final String statement = sqlText.stripTrailing();
			if (!CommonUtils.isBlank(start)) {
				builder.append(start).append('\n');
			}
			builder.append(statement).append('\n');
			if (!(";".equals(terminator) && statement.endsWith(";"))) {
				builder.append(terminator).append('\n');
			}
			if (!CommonUtils.isBlank(end) && !end.strip().equals(terminator)) {
				builder.append(end).append('\n');
			}
		}
		return builder.toString();
	}

	protected boolean isSqlComment(String value) {
		if (value == null) {
			return false;
		}
		value = value.trim();
		if (value.startsWith("--")) {
			return true;
		}
		if (value.startsWith("/*") && value.endsWith("*/")) {
			return true;
		}
		return false;
	}

	public boolean isDdlRollbackable() {
		return false;
	}

	/**
	 * Whether a REPEATABLE READ transaction reads one consistent snapshot of the
	 * whole database, without phantom rows (snapshot isolation).
	 * <p>
	 * Consistency checks that read a database while nothing else may change it,
	 * such as migration verification, otherwise require SERIALIZABLE. A database
	 * that provides snapshot isolation but does not offer SERIALIZABLE through JDBC
	 * can return {@code true} so that these checks use REPEATABLE READ.
	 * </p>
	 *
	 * @return {@code true} when REPEATABLE READ is snapshot isolation
	 */
	public boolean isRepeatableReadSnapshotIsolation() {
		return false;
	}

	/**
	 * Whether standard JDBC table/schema metadata is usable for transfer
	 * validation. When false, callers use the dialect's native Schema reader
	 * instead.
	 */
	public boolean supportsJdbcTableMetadata() {
		return true;
	}

	public boolean matchDataTypeName(final DataType dataType, final String dataTypeName) {
		if (dataType == null) {
			return false;
		}
		if (dataTypeName == null) {
			return false;
		}
		if (dataType.matchName(dataTypeName)) {
			return true;
		}
		if ((dataType == DataType.VARCHAR) && CommonUtils.eqIgnoreCase("VARCHAR2", dataTypeName)) {
			return true;// Oracleむかつく
		}
		if ((dataType == DataType.NVARCHAR) && CommonUtils.eqIgnoreCase("NVARCHAR2", dataTypeName)) {
			return true;// Oracleむかつく
		}
		return false;
	}

	public CorrelationStrategy getCorrelationStrategy() {
		return CorrelationStrategy.BY_KEY;
	}

	public boolean supportsBatchUpdateCount() {
		// Oracleだけfalse
		return true;
	}

	public List<Object> getNextSequenceValues(Connection con, Sequence sequence, int count) throws SQLException {
		return getNextSequenceValues(con, sequence.getName(), count);
	}

	public List<Object> getNextSequenceValues(Connection con, String sequenceName, int count) throws SQLException {
		return Collections.emptyList();
	}

	public boolean supportsRowValueComparison() {
		return false;
	}

	public boolean supportsRowValueComparisonIn() {
		return false;
	}

	public boolean supportsRowValueComparisonWithParameters() {
		return true;
	}

	public void setFetchSizeForStream(PreparedStatement statement, int fetchSize) throws SQLException {
		statement.setFetchSize(fetchSize);
	}

	/** Native stream COPY support, when supplied by this dialect. */
	public com.sqlapp.jdbc.CopyExecutor getCopyExecutor() {
		throw new UnsupportedOperationException("Stream COPY is unsupported on " + this);
	}

	/**
	 * Whether CREATE INDEX of this dialect writes a WHERE predicate (a partial or
	 * filtered index). When it does not, a predicate in the Schema is not written.
	 */
	public boolean supportsPartialIndexes() {
		return false;
	}

	/**
	 * Whether a generated column can be computed on read (not stored). When it
	 * cannot, a computed column of another product is created as stored.
	 */
	public boolean supportsVirtualGeneratedColumns() {
		return true;
	}

	/**
	 * Whether a computed column is created with a declared type. When it is not,
	 * the expression decides the type.
	 */
	public boolean declaresComputedColumnType() {
		return true;
	}
}
