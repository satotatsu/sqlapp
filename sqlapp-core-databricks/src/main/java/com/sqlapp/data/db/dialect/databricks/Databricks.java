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

	/**
	 * Creates a connection-specific profile from current_version, never JDBC
	 * product versions.
	 */
	public static Databricks fromServerVersion(String version, boolean warehouse) {
		var m = java.util.regex.Pattern.compile("^(\\d+)\\.(\\d+).*").matcher(version);
		if (!m.matches())
			throw new IllegalArgumentException("Unrecognized Databricks server version");
		int major = Integer.parseInt(m.group(1)), minor = Integer.parseInt(m.group(2));
		Databricks d;
		if (warehouse)
			d = major >= 2025 ? new Databricks14_1() : new Databricks();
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
	public boolean supportsKeyConstraints() {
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
		if (com.sqlapp.data.db.dialect.databricks.util.DatabricksTypes.json(type)) {
			com.sqlapp.data.db.dialect.databricks.util.DatabricksTypes.validate(type);
			if (column instanceof com.sqlapp.data.schemas.Column c)
				c.setDialect(this);
			column.setDataType(com.sqlapp.data.db.datatype.DataType.OTHER);
			column.setDataTypeName(type);
			return true;
		}
		boolean matched = super.setDbType(type, length, scale, column);
		if (matched && column instanceof com.sqlapp.data.schemas.Column c
				&& (c.getDataType() == com.sqlapp.data.db.datatype.DataType.TIMESTAMP
						|| c.getDataType() == com.sqlapp.data.db.datatype.DataType.TIMESTAMP_WITH_TIMEZONE
						|| c.getDataType() == com.sqlapp.data.db.datatype.DataType.DATE))
			c.setConverter(new com.sqlapp.data.converter.DefaultConverter())
					.setFormatter(new com.sqlapp.data.converter.DefaultConverter());
		return matched;
	}

	@Override
	public String getSqlValueDefinition(com.sqlapp.data.schemas.Column column, Object value) {
		if (column.getDataType() == com.sqlapp.data.db.datatype.DataType.OTHER) {
			if (!(value == null || value instanceof String))
				throw new IllegalArgumentException("Databricks nested values require canonical JSON text");
			return new com.sqlapp.data.db.dialect.databricks.util.DatabricksJsonHandler()
					.writeExpression(value == null ? "NULL" : toStringLiteral((String) value), column);
		}
		if (column.getArrayDimension() > 0)
			throw new IllegalArgumentException("Supply a native ARRAY type expression");
		if (getDbDataType(column) == null)
			throw new IllegalArgumentException("No Databricks type mapping for " + column.getDataType());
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
}
