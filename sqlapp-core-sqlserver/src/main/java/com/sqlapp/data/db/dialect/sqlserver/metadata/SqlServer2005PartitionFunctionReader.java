/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-sqlserver.
 *
 * sqlapp-core-sqlserver is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-sqlserver is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-sqlserver.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.sqlserver.metadata;

import static com.sqlapp.util.CommonUtils.doubleKeyMap;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.metadata.PartitionFunctionReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.PartitionFunction;
import com.sqlapp.data.schemas.ProductVersionInfo;
import com.sqlapp.jdbc.ExResultSet;
import com.sqlapp.jdbc.sql.ResultSetNextHandler;
import com.sqlapp.jdbc.sql.node.SqlNode;
import com.sqlapp.util.CommonUtils;
import com.sqlapp.util.DoubleKeyMap;

/**
 * パーティション関数読み込み
 * 
 * @author satoh
 * 
 */
public class SqlServer2005PartitionFunctionReader extends PartitionFunctionReader {

	protected SqlServer2005PartitionFunctionReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<PartitionFunction> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final SqlNode node = getSqlSqlNode(productVersionInfo);
		final DoubleKeyMap<String, String, PartitionFunction> map = doubleKeyMap();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				final String catalog_name = getString(rs, CATALOG_NAME);
				final String name = getString(rs, PARTITION_FUNCTION_NAME);
				PartitionFunction obj = map.get(catalog_name, name);
				if (obj == null) {
					obj = createPartitionFunction(rs);
					map.put(catalog_name, name, obj);
				}
				addBoundary(obj, rs);
			}
		});
		return map.toList();
	}

	/** A missing joined row is not the same as an actual SQL NULL boundary. */
	protected void addBoundary(PartitionFunction function, ExResultSet rs) throws SQLException {
		if (rs.getObject("boundary_id") == null)
			return;
		Object raw = rs.getObject("value");
		String formatted = formatTemporalBoundary(raw);
		if (formatted != null) {
			function.getValues().add(formatted);
			return;
		}
		Column column = new Column().setDataType(function.getDataType()).setLength(function.getLength())
				.setScale(function.getScale());
		if (function.getDataTypeName() != null && !getDialect().setDbType(function.getDataTypeName(),
				function.getLength(), function.getScale(), column))
			throw new SQLException("Unsupported partition boundary type: " + function.getDataTypeName());
		// getObject preserves trailing spaces, Unicode and binary values. The
		// shared dialect formatter supplies quoting, escaping and native literals.
		function.getValues().add(getDialect().getSqlValueDefinition(column, raw));
	}

	private static final java.time.format.DateTimeFormatter LOCAL_DATE_TIME = new java.time.format.DateTimeFormatterBuilder()
			.appendPattern("uuuu-MM-dd'T'HH:mm:ss").optionalStart()
			.appendFraction(java.time.temporal.ChronoField.NANO_OF_SECOND, 1, 9, true).optionalEnd().toFormatter();

	private static final java.time.format.DateTimeFormatter OFFSET_DATE_TIME = new java.time.format.DateTimeFormatterBuilder()
			.append(LOCAL_DATE_TIME).appendOffsetId().toFormatter();

	private static String formatTemporalBoundary(Object value) {
		if (value instanceof java.sql.Date date) {
			return "'" + date.toLocalDate() + "'";
		}
		if (value instanceof java.time.LocalDate date) {
			return "'" + date + "'";
		}
		if (value instanceof java.sql.Timestamp ts) {
			return "'" + ts.toLocalDateTime().format(LOCAL_DATE_TIME) + "'";
		}
		if (value instanceof java.time.LocalDateTime dt) {
			return "'" + dt.format(LOCAL_DATE_TIME) + "'";
		}
		if (value instanceof java.time.OffsetDateTime odt) {
			return "'" + odt.format(OFFSET_DATE_TIME) + "'";
		}
		if (value instanceof microsoft.sql.DateTimeOffset dto) {
			return "'" + dto.getOffsetDateTime().format(OFFSET_DATE_TIME) + "'";
		}
		return null;
	}

	protected SqlNode getSqlSqlNode(final ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("partitionFunctions2005.sql");
	}

	protected PartitionFunction createPartitionFunction(final ExResultSet rs) throws SQLException {
		final String catalog_name = getString(rs, CATALOG_NAME);
		final String name = getString(rs, PARTITION_FUNCTION_NAME);
		final PartitionFunction obj = new PartitionFunction(name);
		obj.setCatalogName(catalog_name);
		obj.setCreatedAt(rs.getTimestamp("create_date"));
		obj.setLastAlteredAt(rs.getTimestamp("modify_date"));
		final String productDataType = getString(rs, "type_name");
		final Long byteLength = getLong(rs, "max_length");
		final Long maxLength = SqlServerUtils.getMaxLength(productDataType, byteLength);
		final Long precision = rs.getLongValue("precision");
		final Integer scale = rs.getInteger("scale");
		obj.setDataTypeName(productDataType);
		Long lengthOrPrecision = "decimal".equalsIgnoreCase(productDataType)
				|| "numeric".equalsIgnoreCase(productDataType) ? precision : CommonUtils.notZero(maxLength, precision);
		if (!this.getDialect().setDbType(productDataType, lengthOrPrecision, scale, obj))
			throw new SQLException("Unsupported SQL Server partition function type: " + productDataType);
		obj.setBoundaryValueOnRight(rs.getBoolean("boundary_value_on_right"));
		obj.setId("" + rs.getInt("function_id"));
		return obj;
	}
}
