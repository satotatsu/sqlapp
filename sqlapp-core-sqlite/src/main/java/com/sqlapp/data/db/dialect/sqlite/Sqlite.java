/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-sqlite.
 *
 * sqlapp-core-sqlite is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-sqlite is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-sqlite.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.sqlite;

import static com.sqlapp.util.CommonUtils.LEN_2GB;

import java.util.function.Supplier;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.sqlite.metadata.SqliteCatalogReader;
import com.sqlapp.data.db.metadata.CatalogReader;
import com.sqlapp.data.db.dialect.sqlite.sql.SqliteSqlFactoryRegistry;
import com.sqlapp.data.db.dialect.sqlite.util.SqliteJdbcTypeHandlers;
import com.sqlapp.data.db.dialect.sqlite.util.SqliteSqlBuilder;
import com.sqlapp.data.db.dialect.sqlite.util.SqliteSqlSplitter;
import com.sqlapp.data.db.sql.NativeUpsertStrategy;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.schemas.CascadeRule;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.sql.CorrelationStrategy;
import com.sqlapp.jdbc.sql.count.CountSqlSyntax;

/**
 * SQLite
 * 
 * @author satoh
 *
 */
public class Sqlite extends Dialect {
	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = 3804986124610623903L;

	protected Sqlite(Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	/**
	 * データ型の登録
	 */
	@Override
	protected void registerDataType() {
		// VARCHAR
		getDbDataTypes().addVarchar("TEXT", LEN_2GB, type -> {
			type.setCreateFormat("TEXT");
		});
		getDbDataTypes().addChar("CHAR", LEN_2GB, type -> {
			type.setCreateFormat("TEXT");
		});
		// Binary
		getDbDataTypes().addBlob("BLOB", LEN_2GB, type -> {
			type.setCreateFormat("BLOB").setLiteral("X'", "'");
		});
		// Boolean
		getDbDataTypes().addBoolean();
		// TinyInt
		getDbDataTypes().addTinyInt("INTEGER", type -> {
			type.clearColumnTypeMatchers();
		});
		// SmallInt
		getDbDataTypes().addSmallInt("INTEGER", type -> {
			type.clearColumnTypeMatchers();
		});
		// Int
		getDbDataTypes().addInt("INTEGER", type -> {
			type.clearColumnTypeMatchers();
		});
		// Int64
		getDbDataTypes().addBigInt("INTEGER", type -> {
		});
		// GUID
		getDbDataTypes().addUUID("BLOB");
		// Double
		getDbDataTypes().addDouble("REAL", type -> {
			type.addColumnTypeMatcher("DOUBLE", "DOUBLE PRECISION", "FLOAT");
		});
		// Decimal
		getDbDataTypes().addNumeric(type -> {
		});
		getDbDataTypes().addDecimal(type -> {
		});
		// SQLite has no date storage class: ISO-8601 text, as CURRENT_TIMESTAMP writes.
		getDbDataTypes().addDate(type -> {
			type.setCreateFormat("DATE").setLiteral("'", "'");
			type.setDefaultValueLiteral(getCurrentDateFunction());
			type.setJdbcTypeHandler(new SqliteJdbcTypeHandlers.DateHandler());
		});
		getDbDataTypes().addTime(type -> {
			type.setCreateFormat("TIME").setLiteral("'", "'");
			type.setDefaultValueLiteral(getCurrentTimeFunction());
			type.setJdbcTypeHandler(new SqliteJdbcTypeHandlers.TimeHandler());
		});
		getDbDataTypes().addTimestamp(type -> {
			type.setCreateFormat("TIMESTAMP").setLiteral("'", "'");
			type.addColumnTypeMatcher("DATETIME");
			type.addColumnTypeMatcher("DATETIME2");
			type.addColumnTypeMatcher("SMALLDATETIME");
			type.setDefaultValueLiteral(getCurrentTimestampFunction());
			type.setJdbcTypeHandler(new SqliteJdbcTypeHandlers.TimestampHandler());
		});
		getDbDataTypes().addTimestampWithTimeZone(type -> {
			type.setCreateFormat("TIMESTAMP WITH TIME ZONE").setLiteral("'", "'");
			type.addColumnTypeMatcher("DATETIMEOFFSET");
			type.setJdbcTypeHandler(new SqliteJdbcTypeHandlers.TimestampWithTimeZoneHandler());
		});
		// Values in STRICT ANY columns must reach JDBC without coercion.
		getDbDataTypes().addAnyData("ANY");
	}

	/**
	 * DB製品名
	 */
	@Override
	public CatalogReader getCatalogReader() {
		return new SqliteCatalogReader(this);
	}

	@Override
	public String getProductName() {
		return "SQLite";
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.db.dialect.DbDialect#getSimpleName()
	 */
	@Override
	public String getSimpleName() {
		return "sqlite";
	}

	/**
	 * TOP句のサポート
	 */
	@Override
	public boolean supportsTop() {
		return false;
	}

	@Override
	public boolean supportsLimit() {
		return true;
	}

	@Override
	public boolean supportsLimitOffset() {
		return true;
	}

	/** Whether WAL checkpoints accept an explicit mode (SQLite 3.7.6+). */
	public boolean supportsWalCheckpointModes() {
		return false;
	}

	/** Whether WAL checkpoints support TRUNCATE (SQLite 3.8.8+). */
	public boolean supportsWalCheckpointTruncate() {
		return false;
	}

	/** Whether PRAGMA foreign_key_check is available (SQLite 3.7.16+). */
	public boolean supportsForeignKeyCheck() {
		return false;
	}

	/** Whether VACUUM can target a database other than main. */
	public boolean supportsVacuumSchema() {
		return false;
	}

	/** Whether VACUUM can write a separate database file (SQLite 3.27+). */
	public boolean supportsVacuumInto() {
		return false;
	}

	/** Whether PRAGMA optimize is available (SQLite 3.18+). */
	public boolean supportsOptimize() {
		return false;
	}

	/**
	 * Whether optimize can consider unused tables with a temporary analysis limit
	 * (SQLite 3.46+).
	 */
	public boolean supportsOptimizeAllTables() {
		return false;
	}

	public boolean supportsViewColumnList() {
		return false;
	}

	public boolean supportsUpsert() {
		return false;
	}

	@Override
	public NativeUpsertStrategy getNativeUpsertStrategy() {
		return supportsUpsert() ? NativeUpsertStrategy.INSERT_ON_CONFLICT_COLUMNS : null;
	}

	@Override
	public CountSqlSyntax getCountSqlSyntax() {
		return CountSqlSyntax.builder().bracketQuotedIdentifiers(true).backtickQuotedIdentifiers(true).build();
	}

	public boolean supportsRenameColumn() {
		return false;
	}

	public boolean supportsGeneratedColumns() {
		return false;
	}

	public boolean supportsDropColumn() {
		return false;
	}

	/** Whether ALTER COLUMN can SET/DROP NOT NULL (SQLite 3.53+). */
	public boolean supportsAlterColumnNullability() {
		return false;
	}

	/**
	 * Native named CHECK changes with reliable quoted-name removal (SQLite
	 * 3.53.1+).
	 */
	public boolean supportsAlterCheckConstraints() {
		return false;
	}

	public boolean supportsStrictTables() {
		return false;
	}

	/** PRAGMA table_list identifies virtual-table shadow tables (SQLite 3.37+). */
	public boolean supportsTableList() {
		return false;
	}

	public boolean supportsWithoutRowid() {
		return false;
	}

	public boolean supportsPartialIndexes() {
		return false;
	}

	public boolean supportsExpressionIndexes() {
		return false;
	}

	@Override
	public int getMaxStatementParameterCount() {
		return 999;
	}

	@Override
	public String getIdentitySelectString() {
		return "select last_insert_rowid()";
	}

	@Override
	public boolean supportsIdentity() {
		return true;
	}

	@Override
	public boolean supportsInsertReturningResultSet() {
		return false;
	}

	@Override
	public String handleInsertReturningSql(final Table table, final Column identityColumn, final String sql) {
		if (!supportsInsertReturningResultSet())
			throw new IllegalArgumentException("SQLite INSERT RETURNING requires SQLite 3.35 or later");
		return sql + "\nRETURNING " + getObjectFullName(identityColumn.getName());
	}

	@Override
	public char getCloseQuote() {
		return ']';
	}

	@Override
	public char getOpenQuote() {
		return '[';
	}

	/** Keywords listed by SQLite; quoting a non-reserved one is harmless. */
	private static final java.util.Set<String> KEYWORDS = java.util.Set.of("ABORT", "ACTION", "ADD", "AFTER", "ALL",
			"ALTER", "ALWAYS", "ANALYZE", "AND", "AS", "ASC", "ATTACH", "AUTOINCREMENT", "BEFORE", "BEGIN", "BETWEEN",
			"BY", "CASCADE", "CASE", "CAST", "CHECK", "COLLATE", "COLUMN", "COMMIT", "CONFLICT", "CONSTRAINT", "CREATE",
			"CROSS", "CURRENT", "CURRENT_DATE", "CURRENT_TIME", "CURRENT_TIMESTAMP", "DATABASE", "DEFAULT",
			"DEFERRABLE", "DEFERRED", "DELETE", "DESC", "DETACH", "DISTINCT", "DO", "DROP", "EACH", "ELSE", "END",
			"ESCAPE", "EXCEPT", "EXCLUDE", "EXCLUSIVE", "EXISTS", "EXPLAIN", "FAIL", "FILTER", "FIRST", "FOLLOWING",
			"FOR", "FOREIGN", "FROM", "FULL", "GENERATED", "GLOB", "GROUP", "GROUPS", "HAVING", "IF", "IGNORE",
			"IMMEDIATE", "IN", "INDEX", "INDEXED", "INITIALLY", "INNER", "INSERT", "INSTEAD", "INTERSECT", "INTO", "IS",
			"ISNULL", "JOIN", "KEY", "LAST", "LEFT", "LIKE", "LIMIT", "MATCH", "MATERIALIZED", "NATURAL", "NO", "NOT",
			"NOTHING", "NOTNULL", "NULL", "NULLS", "OF", "OFFSET", "ON", "OR", "ORDER", "OTHERS", "OUTER", "OVER",
			"PARTITION", "PLAN", "PRAGMA", "PRECEDING", "PRIMARY", "QUERY", "RAISE", "RANGE", "RECURSIVE", "REFERENCES",
			"REGEXP", "REINDEX", "RELEASE", "RENAME", "REPLACE", "RESTRICT", "RETURNING", "RIGHT", "ROLLBACK", "ROW",
			"ROWS", "SAVEPOINT", "SELECT", "SET", "TABLE", "TEMP", "TEMPORARY", "THEN", "TIES", "TO", "TRANSACTION",
			"TRIGGER", "UNBOUNDED", "UNION", "UNIQUE", "UPDATE", "USING", "VACUUM", "VALUES", "VIEW", "VIRTUAL", "WHEN",
			"WHERE", "WINDOW", "WITH", "WITHOUT");

	/**
	 * SQLite does not fold identifier case, so an all-uppercase name still needs
	 * quoting when it is a keyword or cannot start an unquoted identifier.
	 */
	@Override
	public boolean needQuote(final String target) {
		if (target == null || target.isEmpty() || isQuoted(target))
			return false;
		final char first = target.charAt(0);
		return !(Character.isLetter(first) || first == '_')
				|| KEYWORDS.contains(target.toUpperCase(java.util.Locale.ROOT)) || super.needQuote(target);
	}

	@Override
	public boolean isQuoted(final String target) {
		if (super.isQuoted(target))
			return true;
		// Recognize the alternate form emitted by doQuote, preserving existing
		// handling of literal names delimited by double quotes or backticks.
		return target != null && target.length() >= 2 && target.indexOf(']') >= 0 && target.charAt(0) == '"'
				&& target.charAt(target.length() - 1) == '"';
	}

	@Override
	protected String doQuote(final String target) {
		// SQLite's bracket syntax cannot escape an embedded closing bracket.
		if (target.indexOf(']') >= 0)
			return "\"" + target.replace("\"", "\"\"") + "\"";
		return super.doQuote(target);
	}

	@Override
	public String unQuote(final String target) {
		if (!isQuoted(target))
			return target;
		String value = target.substring(1, target.length() - 1);
		if (target.charAt(0) == '"')
			return value.replace("\"\"", "\"");
		return value;
	}

	@Override
	public boolean storesMixedCaseIdentifiers() {
		return true;
	}

	@Override
	public com.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionSupport getDefaultExpressionSupport() {
		return new SqliteDefaultExpressionSupport(this);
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
		return null;
	}

	/**
	 * 現在日時(Timestamp)タイムゾーン付きの取得関数
	 */
	@Override
	public String getCurrentTimeFunction() {
		return "CURRENT_TIME";
	}

	/** SQLite DDL is transactional and is undone by ROLLBACK. */
	@Override
	public boolean isDdlRollbackable() {
		return true;
	}

	/**
	 * Whether integrity_check accepts a table name (SQLite 3.33+). Reported from
	 * the 3.35 dialect, the nearest registered version.
	 */
	public boolean supportsIntegrityCheckTable() {
		return false;
	}

	@Override
	public boolean supportsDropCascade() {
		return false;
	}

	@Override
	public boolean supportsCascadeDelete() {
		return true;
	}

	@Override
	public boolean supportsRuleOnDelete(CascadeRule rule) {
		return true;
	}

	@Override
	public boolean supportsCascadeUpdate() {
		return true;
	}

	@Override
	public boolean supportsRuleOnUpdate(CascadeRule rule) {
		return true;
	}

	@Override
	public boolean supportsDefaultValueFunction() {
		return false;
	}

	public String selectRecursiveSql(Table table, boolean backTrace) {
		return null;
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

	@Override
	public SqliteSqlSplitter createSqlSplitter() {
		return new SqliteSqlSplitter(this);
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new SqliteSqlFactoryRegistry(this);
	}

	@Override
	public SqliteSqlBuilder createSqlBuilder() {
		return new SqliteSqlBuilder(this);
	}

	@Override
	public boolean supportsValues() {
		return true;
	}

	@Override
	public CorrelationStrategy getCorrelationStrategy() {
		return CorrelationStrategy.BY_SOURCE_ROWID;
	}

	@Override
	public boolean supportsRowValueComparison() {
		return false;
	}

	@Override
	public boolean supportsRowValueComparisonIn() {
		return false;
	}

	/**
	 * SQLiteは文字列リテラル内のバックスラッシュを特別扱いしないため、標準SQLの文字列リテラルとして出力します。
	 */
	@Override
	public String toStringLiteral(final String value) {
		return toStandardStringLiteral(value);
	}

	/**
	 * {@code TEXT} has no enforced length.
	 */
	@Override
	public com.sqlapp.data.db.dialect.CharacterLengthSupport getCharacterLengthSupport(
			final com.sqlapp.data.db.datatype.DataType dataType) {
		return com.sqlapp.data.db.dialect.CharacterLengthSupport.CHARACTERS;
	}
}
