/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks;

import com.sqlapp.data.db.dialect.*;
import com.sqlapp.data.db.metadata.CatalogReader;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.db.dialect.databricks.metadata.DatabricksCatalogReader;
import com.sqlapp.data.db.dialect.databricks.sql.DatabricksSqlFactoryRegistry;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksSqlBuilder;

/** Conservative Databricks SQL / Runtime 10.4 LTS+ Unity Catalog baseline. */
public class Databricks extends Dialect {
	private static final long serialVersionUID = 1L;

	public Databricks() {
		super(null);
	}

	private Integer serverMajor;
	private Integer serverMinor;
	private boolean sqlWarehouse;

	@Override
	public boolean equals(Object other) {
		if (!super.equals(other))
			return false;
		Databricks that = (Databricks) other;
		return sqlWarehouse == that.sqlWarehouse && java.util.Objects.equals(serverMajor, that.serverMajor)
				&& java.util.Objects.equals(serverMinor, that.serverMinor);
	}

	@Override
	public int hashCode() {
		return java.util.Objects.hash(getClass(), sqlWarehouse, serverMajor, serverMinor);
	}

	@Override
	public int compareTo(Dialect other) {
		if (!(other instanceof Databricks that))
			return super.compareTo(other);
		int result = Boolean.compare(sqlWarehouse, that.sqlWarehouse);
		if (result == 0)
			result = Integer.compare(identityMajor(), that.identityMajor());
		if (result == 0)
			result = Integer.compare(identityMinor(), that.identityMinor());
		if (result == 0)
			result = getClass().getName().compareTo(that.getClass().getName());
		if (result == 0)
			result = Boolean.compare(serverMajor != null, that.serverMajor != null);
		return result;
	}

	private int identityMajor() {
		return serverMajor != null ? serverMajor
				: this instanceof Databricks18_2 ? 18
						: this instanceof Databricks14_1 ? 14
								: this instanceof Databricks13_3 ? 13 : this instanceof Databricks11_3 ? 11 : 10;
	}

	private int identityMinor() {
		return serverMinor != null ? serverMinor
				: this instanceof Databricks18_2 ? 2
						: this instanceof Databricks14_1 ? 1
								: this instanceof Databricks13_3 || this instanceof Databricks11_3 ? 3 : 4;
	}

	@Override
	public String getObjectFullName(String catalog, String schema, String object) {
		if (catalog != null && !catalog.isEmpty() && (catalog.isBlank() || schema == null || schema.isBlank()))
			throw new IllegalArgumentException(
					"Databricks catalog-qualified objects require a schema: " + catalog + "." + object);
		return super.getObjectFullName(catalog, schema, object);
	}

	/**
	 * Creates a connection-specific profile from current_version, never JDBC
	 * product versions.
	 */
	public static Databricks fromServerVersion(String version, boolean warehouse) {
		if (version == null)
			throw new IllegalArgumentException("Databricks server version is required");
		String text = version.strip();
		var m = java.util.regex.Pattern.compile("^(\\d+)\\.(\\d+).*").matcher(text);
		int major, minor;
		if (m.matches()) {
			major = Integer.parseInt(m.group(1));
			minor = Integer.parseInt(m.group(2));
		} else {
			var unified = java.util.regex.Pattern.compile("(?i)^(\\d+)(?:\\s+LTS|\\.x(?:-scala\\d+\\.\\d+)?)?$")
					.matcher(text);
			if (warehouse || !unified.matches())
				throw new IllegalArgumentException("Unrecognized Databricks server version: " + text);
			major = Integer.parseInt(unified.group(1));
			if (major < 18 || major >= 2000)
				throw new IllegalArgumentException("Unified Databricks Runtime versions require major 18 or later");
			// 18 LTS is API spark_version 18.3.x; 19+ uses a major-only lifecycle.
			// Canonical numeric identity preserves capabilities through existing Schema
			// XML.
			minor = major == 18 ? 3 : 0;
		}
		Databricks d;
		if (warehouse)
			d = major > 2026 || major == 2026 && minor >= 46 ? new Databricks18_2()
					: major >= 2025 ? new Databricks14_1() : new Databricks();
		else if (major > 18 || major == 18 && minor >= 2)
			d = new Databricks18_2();
		else if (major > 14 || major == 14 && minor >= 1)
			d = new Databricks14_1();
		else if (major > 13 || major == 13 && minor >= 3)
			d = new Databricks13_3();
		else if (major > 11 || major == 11 && minor >= 3)
			d = new Databricks11_3();
		else if (major > 10 || major == 10 && minor >= 4)
			d = new Databricks();
		else
			return DialectHolder.defaultDialect;
		d.serverMajor = major;
		d.serverMinor = minor;
		d.sqlWarehouse = warehouse;
		if (d.supportsTime())
			d.registerTimeDataType();
		if (d.supportsSpatial())
			d.registerSpatialDataTypes();
		return d;
	}

	/**
	 * Canonical exported identity allows offline Schema XML to resolve the same
	 * capability profile.
	 */
	public void applyProductInfo(com.sqlapp.data.schemas.properties.ProductProperties<?> info) {
		info.setProductName(sqlWarehouse ? "Databricks SQL" : "Databricks");
		info.setProductMajorVersion(serverMajor);
		info.setProductMinorVersion(serverMinor);
		info.setProductRevision(null);
	}

	@Override
	protected void registerDataType() {
		var types = getDbDataTypes();
		types.addTinyInt(t -> {
		});
		types.addSmallInt(t -> {
		});
		types.addInt();
		types.addBigInt(t -> {
		});
		types.addBoolean();
		types.addIntervalYear(this::configureInterval);
		types.addIntervalMonth(this::configureInterval);
		types.addIntervalYearToMonth(this::configureInterval);
		types.addIntervalDay(this::configureInterval);
		types.addIntervalHour(this::configureInterval);
		types.addIntervalMinute(this::configureInterval);
		types.addIntervalSecond(this::configureInterval);
		types.addIntervalDayToHour(this::configureInterval);
		types.addIntervalDayToMinute(this::configureInterval);
		types.addIntervalDayToSecond(this::configureInterval);
		types.addIntervalHourToMinute(this::configureInterval);
		types.addIntervalHourToSecond(this::configureInterval);
		types.addIntervalMinuteToSecond(this::configureInterval);
		types.addReal("FLOAT", t -> {
		});
		types.addDouble("DOUBLE", t -> {
		});
		types.addDecimal("DECIMAL",
				t -> t.setDefaultPrecision(10).setDefaultScale(0).setMaxPrecision(38).setMaxScale(38)
						.setJdbcTypeHandler(new com.sqlapp.data.db.dialect.databricks.util.DatabricksDecimalHandler()));
		types.addVarchar("STRING", Integer.MAX_VALUE, t -> t.setCreateFormat("STRING"));
		types.addVarBinary("BINARY", Integer.MAX_VALUE, t -> t.setCreateFormat("BINARY").setLiteral("X'", "'")
				.setJdbcTypeHandler(new com.sqlapp.data.db.dialect.databricks.util.DatabricksBinaryHandler()));
		types.addDate(t -> t.setLiteral("DATE '", "'").setConverter(new com.sqlapp.data.converter.DefaultConverter())
				.setJdbcTypeHandler(new com.sqlapp.data.db.dialect.databricks.util.DatabricksTemporalHandler(
						com.sqlapp.data.db.dialect.databricks.util.DatabricksTemporalHandler.Kind.DATE)));
		types.register(new com.sqlapp.data.db.dialect.databricks.util.DatabricksJsonType());
		types.addTimestampWithTimeZone("TIMESTAMP",
				t -> t.setCreateFormat("TIMESTAMP").setDefaultPrecision(6).setMaxPrecision(6)
						.setConverter(new com.sqlapp.data.converter.DefaultConverter())
						.setJdbcTypeHandler(new com.sqlapp.data.db.dialect.databricks.util.DatabricksTemporalHandler(
								com.sqlapp.data.db.dialect.databricks.util.DatabricksTemporalHandler.Kind.INSTANT)));
	}

	private void configureInterval(com.sqlapp.data.db.datatype.DbDataType<?> type) {
		type.setCreateFormat(type.getDataType().name().replace('_', ' '));
		if (type instanceof com.sqlapp.data.db.datatype.PrecisionProperties<?> precision)
			precision.setDefaultPrecision(18);
		type.setColumnTypeMatcher(new com.sqlapp.data.db.datatype.util.RegexColumnTypeMatcher(
				type.getDataType().name().replace("_", "\\s+")));
		type.setConverter(new com.sqlapp.data.converter.IntervalValueConverter());
		type.setJdbcTypeHandler(
				new com.sqlapp.data.db.dialect.databricks.util.DatabricksIntervalHandler(type.getDataType()));
	}

	@Override
	public String getProductName() {
		return "Databricks";
	}

	@Override
	public String getSimpleName() {
		return "databricks";
	}

	@Override
	public boolean supportsCatalog() {
		return true;
	}

	@Override
	public boolean supportsSchema() {
		return true;
	}

	@Override
	public boolean supportsMerge() {
		return true;
	}

	@Override
	public boolean supportsWith() {
		return true;
	}

	@Override
	public boolean supportsValues() {
		return true;
	}

	@Override
	public boolean supportsLimit() {
		return true;
	}

	@Override
	public boolean supportsIdentity() {
		return true;
	}

	public boolean supportsConstraintMetadata() {
		return false;
	}

	/** PK/FK catalog views predate support for generating their DDL. */
	public boolean supportsClustering() {
		return false;
	}

	public boolean supportsAutomaticClustering() {
		if (serverMajor == null)
			return false;
		return sqlWarehouse ? serverMajor > 2026 || serverMajor == 2026 && serverMinor >= 46
				: serverMajor > 15 || serverMajor == 15 && serverMinor >= 4;
	}

	/** VARIANT schema support; typed value transport is intentionally separate. */
	public boolean supportsVariantMetadata() {
		if (serverMajor == null)
			return false;
		return sqlWarehouse ? serverMajor > 2026 || serverMajor == 2026 && serverMinor >= 46
				: serverMajor > 15 || serverMajor == 15 && serverMinor >= 3;
	}

	/** Conservative numeric Runtime and live-verified SQL Warehouse boundary. */
	private void registerTimeDataType() {
		getDbDataTypes().addTime(t -> t.setDefaultPrecision(6).setMaxPrecision(6)
				.setConverter(new com.sqlapp.data.converter.DefaultConverter())
				.setJdbcTypeHandler(new com.sqlapp.data.db.dialect.databricks.util.DatabricksTimeHandler()));
	}

	public boolean supportsTime() {
		if (serverMajor == null)
			return false;
		return sqlWarehouse ? serverMajor > 2026 || serverMajor == 2026 && serverMinor >= 46
				: serverMajor > 18 || serverMajor == 18 && serverMinor >= 3;
	}

	public boolean supportsSpatial() {
		if (serverMajor == null)
			return false;
		return sqlWarehouse ? serverMajor > 2026 || serverMajor == 2026 && serverMinor >= 46
				: serverMajor > 17 || serverMajor == 17 && serverMinor >= 1;
	}

	private void registerSpatialDataTypes() {
		getDbDataTypes().addGeometry(t -> t
				.setColumnTypeMatcher(new com.sqlapp.data.db.datatype.util.RegexColumnTypeMatcher(
						"GEOMETRY(?:\\s*\\(\\s*(?:[0-9]+|ANY)\\s*\\))?",
						(match, info) -> info.setDataTypeName(match.group())))
				.setConverter(new com.sqlapp.data.converter.DefaultConverter())
				.setJdbcTypeHandler(new com.sqlapp.data.db.dialect.databricks.util.DatabricksSpatialHandler(false)));
		getDbDataTypes().addGeography(t -> t
				.setColumnTypeMatcher(new com.sqlapp.data.db.datatype.util.RegexColumnTypeMatcher(
						"GEOGRAPHY(?:\\s*\\(\\s*(?:[0-9]+|ANY)\\s*\\))?",
						(match, info) -> info.setDataTypeName(match.group())))
				.setConverter(new com.sqlapp.data.converter.DefaultConverter())
				.setJdbcTypeHandler(new com.sqlapp.data.db.dialect.databricks.util.DatabricksSpatialHandler(true)));
	}

	public boolean supportsKeyConstraints() {
		return false;
	}

	/**
	 * Informational UNIQUE constraints require Runtime 18.2+ or a verified SQL
	 * Warehouse.
	 */
	public boolean supportsUniqueConstraints() {
		return false;
	}

	public boolean supportsMaterializedViewMetadata() {
		return false;
	}

	@Override
	public boolean supportsColumnFormula() {
		return true;
	}

	@Override
	public boolean supportsSequence() {
		return false;
	}

	@Override
	public boolean isDdlRollbackable() {
		return false;
	}

	@Override
	public DefaultCase getDefaultCase() {
		return DefaultCase.NonConvert;
	}

	@Override
	public char getOpenQuote() {
		return '`';
	}

	@Override
	public char getCloseQuote() {
		return '`';
	}

	@Override
	public boolean needQuote(String name) {
		return name != null && !name.isEmpty() && !isQuoted(name);
	}

	@Override
	protected String doQuote(String text) {
		return "`" + text.replace("`", "``") + "`";
	}

	@Override
	public CatalogReader getCatalogReader() {
		return new DatabricksCatalogReader(this);
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new DatabricksSqlFactoryRegistry(this);
	}

	@Override
	public DatabricksSqlBuilder createSqlBuilder() {
		return new DatabricksSqlBuilder(this);
	}

	@Override
	public com.sqlapp.data.db.dialect.databricks.util.DatabricksSqlSplitter createSqlSplitter() {
		return new com.sqlapp.data.db.dialect.databricks.util.DatabricksSqlSplitter(this);
	}

	@Override
	public com.sqlapp.jdbc.sql.JdbcHandler createJdbcHandler(com.sqlapp.jdbc.sql.node.SqlNode node) {
		var handler = super.createJdbcHandler(node);
		handler.setDialect(this);
		return handler;
	}

	@Override
	public com.sqlapp.jdbc.sql.JdbcHandler createJdbcHandler(com.sqlapp.jdbc.sql.node.SqlNode node,
			com.sqlapp.jdbc.sql.ResultSetNext resultSetHandler) {
		var handler = super.createJdbcHandler(node, resultSetHandler);
		handler.setDialect(this);
		return handler;
	}

	@Override
	public String normalizeDataTypeName(String type) {
		return type == null ? null : type.strip();
	}

	@Override
	public boolean setDbType(String type, Long length, Integer scale,
			com.sqlapp.data.schemas.properties.DataTypeLengthProperties<?> column) {
		if (type != null && type.stripLeading().matches("(?is)GEO(?:METRY|GRAPHY)\\b.*")) {
			if (!supportsSpatial())
				return false;
			if (length != null || scale != null)
				throw new IllegalArgumentException("Spatial SRID belongs in dataTypeName");
			column.setDataType(type.stripLeading().toUpperCase(java.util.Locale.ROOT).startsWith("GEOGRAPHY")
					? com.sqlapp.data.db.datatype.DataType.GEOGRAPHY
					: com.sqlapp.data.db.datatype.DataType.GEOMETRY);
			if (column instanceof com.sqlapp.data.schemas.Column c)
				c.setDialect(this).setConverter(new com.sqlapp.data.converter.DefaultConverter())
						.setFormatter(new com.sqlapp.data.converter.DefaultConverter());
			column.setDataTypeName(type);
			return true;
		}
		if (type != null && type.stripLeading().toUpperCase(java.util.Locale.ROOT).startsWith("INTERVAL")) {
			var intervalType = com.sqlapp.data.db.dialect.databricks.util.DatabricksIntervalHandler.type(type);
			if (intervalType == null || length != null
					|| scale != null && scale != (intervalType.name().endsWith("SECOND") ? 6 : 0))
				return false;
			column.setDataType(intervalType);
			column.setDataTypeName(type.strip());
			column.setLength(null);
			column.setScale(null);
			if (column instanceof com.sqlapp.data.schemas.Column c)
				c.setDialect(this).setConverter(new com.sqlapp.data.converter.IntervalValueConverter())
						.setFormatter(new com.sqlapp.data.converter.IntervalValueConverter());
			return true;
		}
		if (com.sqlapp.data.db.dialect.databricks.util.DatabricksTypes.json(type)
				|| "VARIANT".equalsIgnoreCase(type == null ? null : type.strip())) {
			com.sqlapp.data.db.dialect.databricks.util.DatabricksTypes.validate(type);
			com.sqlapp.data.db.dialect.databricks.util.DatabricksTypes.validate(type, this);
			if (column instanceof com.sqlapp.data.schemas.Column c)
				c.setDialect(this);
			column.setDataType(com.sqlapp.data.db.datatype.DataType.OTHER);
			column.setDataTypeName(type);
			return true;
		}
		if (type != null && type.strip().matches("(?i)TIME(?:\\s*\\(.*\\))?") && !supportsTime())
			return false;
		boolean matched = super.setDbType(type, length, scale, column);
		if (matched && column instanceof com.sqlapp.data.schemas.Column c
				&& (c.getDataType() == com.sqlapp.data.db.datatype.DataType.TIMESTAMP
						|| c.getDataType() == com.sqlapp.data.db.datatype.DataType.TIMESTAMP_WITH_TIMEZONE
						|| c.getDataType() == com.sqlapp.data.db.datatype.DataType.DATE
						|| c.getDataType() == com.sqlapp.data.db.datatype.DataType.TIME))
			c.setConverter(new com.sqlapp.data.converter.DefaultConverter())
					.setFormatter(new com.sqlapp.data.converter.DefaultConverter());
		return matched;
	}

	@Override
	public String getSqlValueDefinition(com.sqlapp.data.schemas.Column column, Object value) {
		if (column.getDataType() == com.sqlapp.data.db.datatype.DataType.OTHER) {
			com.sqlapp.data.db.dialect.databricks.util.DatabricksTypes.validate(column.getDataTypeName(), this);
			String text = com.sqlapp.data.db.dialect.databricks.util.DatabricksJsonHandler.prepareValue(value, column);
			return new com.sqlapp.data.db.dialect.databricks.util.DatabricksJsonHandler()
					.writeExpression(text == null ? "NULL" : toStringLiteral(text), column);
		}
		if (column.getArrayDimension() > 0)
			throw new IllegalArgumentException("Supply a native ARRAY type expression");
		if (getDbDataType(column) == null)
			throw new IllegalArgumentException("No Databricks type mapping for " + column.getDataType());
		if (getDbDataType(column)
				.getJdbcTypeHandler() instanceof com.sqlapp.data.db.dialect.databricks.util.DatabricksSpatialHandler h)
			return h.literal(value, column);
		if (getDbDataType(column)
				.getJdbcTypeHandler() instanceof com.sqlapp.data.db.dialect.databricks.util.DatabricksTimeHandler h)
			return h.writeExpression(value == null ? "NULL" : toStringLiteral(h.encode(value, column)), column);
		if (getDbDataType(column)
				.getJdbcTypeHandler() instanceof com.sqlapp.data.db.dialect.databricks.util.DatabricksIntervalHandler interval)
			return interval.literal(value, column);
		if (getDbDataType(column)
				.getJdbcTypeHandler() instanceof com.sqlapp.data.db.dialect.databricks.util.DatabricksTemporalHandler h) {
			return h.writeExpression(value == null ? "NULL" : toStringLiteral(h.encode(value)), column);
		}
		if (getDbDataType(column)
				.getJdbcTypeHandler() instanceof com.sqlapp.data.db.dialect.databricks.util.DatabricksDecimalHandler)
			value = com.sqlapp.data.db.dialect.databricks.util.DatabricksDecimalHandler.exact(value, column);
		if (value != null && column.getDataType() != null && column.getDataType().isCharacter())
			return toStringLiteral(value.toString());
		return super.getSqlValueDefinition(column, value);
	}

	@Override
	public String toStringLiteral(String value) {
		if (value == null)
			return null;
		return "'" + value.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n").replace("\r", "\\r")
				.replace("\t", "\\t").replace("\0", "\\0") + "'";
	}

	/**
	 * {@code STRING} has no length; {@code VARCHAR(n)} counts characters.
	 */
	@Override
	public com.sqlapp.data.db.dialect.CharacterLengthSupport getCharacterLengthSupport(
			final com.sqlapp.data.db.datatype.DataType dataType) {
		return com.sqlapp.data.db.dialect.CharacterLengthSupport.CHARACTERS;
	}
}
