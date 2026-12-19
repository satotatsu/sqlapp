/**
 * Copyright (C) 2007-2025 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

package com.sqlapp.jdbc.sql;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.Collections;
import java.util.List;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.util.CommonUtils;

public class JdbcHandlerUtils {

	/**
	 * バインド変数の設定
	 * 
	 * @param statement
	 * @param sqlParameters
	 * @throws SQLException
	 */
	public static List<BindParameter> setBind(final PreparedStatement statement, final Dialect dialect,
			final SqlParameterCollection sqlParameters) throws SQLException {
		final List<BindParameter> list = CommonUtils.list();
		int i = 0;
		for (BindParameterHolder bindParameterHolder : sqlParameters.getBindParameters()) {
			if (bindParameterHolder.getBindParameter() != null) {
				final BindParameter bindParameter = bindParameterHolder.getBindParameter();
				setParameters(statement, dialect, bindParameter, i + 1);
				i++;
			} else {
				for (final BindParameter bindParameter : bindParameterHolder.getBindParameters()) {
					setParameters(statement, dialect, bindParameter, i + 1);
					i++;
				}
			}
		}
		return list;
	}

	/**
	 * PreparedStatementに値を設定します
	 * 
	 * @param statement     PreparedStatement
	 * @param dialect       Dialect
	 * @param bindParameter BindParameter
	 * @param index
	 * @throws SQLException
	 */
	public static void setParameters(final PreparedStatement statement, final Dialect dialect,
			final BindParameter bindParameter, final int index) throws SQLException {
		if (bindParameter.getColumn() != null
				&& bindParameter.getColumn().getDataType() == bindParameter.getDataType()) {
			JdbcParameterBinder.bindColumn(statement, dialect, bindParameter.getColumn(), index,
					bindParameter.getValue());
			return;
		}
		JdbcParameterBinder.bind(statement, dialect, bindParameter.getDataType(), index, bindParameter.getValue());
	}

	/**
	 * 生成されたキーを扱います
	 * 
	 * @param statement           PreparedStatement
	 * @param generatedKeyHandler GeneratedKeyHandler
	 * @throws SQLException
	 */
	public static void handleGeneratedKeys(final PreparedStatement statement, GeneratedKeyHandler generatedKeyHandler,
			Dialect dialect) throws SQLException {
		if (generatedKeyHandler == null) {
			return;
		}
		try (final ResultSet rs = statement.getGeneratedKeys()) {
			final ResultSetMetaData metaData = rs.getMetaData();
			long rowNo = 0;
			while (rs.next()) {
				for (int i = 1; i <= metaData.getColumnCount(); i++) {
					generatedKeyHandler.handle(rowNo, new GeneratedKeyInfo(metaData, rs, i));
				}
				rowNo++;
			}
		}
	}

	/**
	 * 生成されたキーを取得します *
	 * 
	 * @param statement           PreparedStatement
	 * @param generatedKeyHandler GeneratedKeyHandler
	 * @return 生成されたキーのリスト
	 * @throws SQLException
	 */
	public static List<GeneratedKeyInfo> getGeneratedKeys(final PreparedStatement statement, Dialect dialect)
			throws SQLException {
		try (final ResultSet rs = statement.getGeneratedKeys()) {
			if (rs.isClosed()) {
				return Collections.emptyList();
			}
			ResultSetMetaData metaData = null;
			final List<GeneratedKeyInfo> result = CommonUtils.list();
			while (rs.next()) {
				if (metaData == null) {
					metaData = rs.getMetaData();
				}
				for (int i = 1; i <= metaData.getColumnCount(); i++) {
					result.add(new GeneratedKeyInfo(metaData, rs, i));
				}
			}
			return result;
		}
	}

	/**
	 * PreparedStatementを生成します
	 * 
	 * @param connection    Connection
	 * @param sqlParameters SqlParameterCollection
	 * @return PreparedStatement
	 * @throws SQLException
	 */
	public static PreparedStatement getStatement(final Connection connection,
			final SqlParameterCollection sqlParameters) throws SQLException {
		PreparedStatement statement = null;
		if (sqlParameters.getGeneratedKey() != null) {
			statement = connection.prepareStatement(sqlParameters.getSql(), sqlParameters.getGeneratedKey().getValue());
		} else {
			if (sqlParameters.getResultSetType() != null || sqlParameters.getResultSetHoldability() != null
					|| sqlParameters.getResultSetConcurrency() != null) {
				statement = getStatementForQuery(connection, sqlParameters.getSql(), sqlParameters.getResultSetType(),
						sqlParameters.getResultSetConcurrency(), sqlParameters.getResultSetHoldability());
			} else {
				statement = connection.prepareStatement(sqlParameters.getSql());
			}
		}
		setStatementParameters(sqlParameters, statement);
		return statement;
	}

	/**
	 * PreparedStatementにパラメーターを設定します
	 * 
	 * @param sqlParameters     SqlParameterCollection
	 * @param PreparedStatement
	 * @throws SQLException
	 */
	public static void setStatementParameters(final SqlParameterCollection sqlParameters, PreparedStatement statement)
			throws SQLException {
		if (sqlParameters.getFetchSize() != null) {
			statement.setFetchSize(sqlParameters.getFetchSize().intValue());
		}
		statement.setFetchDirection(
				sqlParameters.getFetchDirection() != null ? sqlParameters.getFetchDirection().getValue()
						: FetchDirection.getDefault().getValue());
	}

	/**
	 * PreparedStatementを生成します
	 * 
	 * @param connection           connection
	 * @param sql                  SQL
	 * @param resultSetType        ResultSetType
	 * @param resultSetConcurrency ResultSetConcurrency
	 * @return resultSetHoldability ResultSetHoldability
	 * @return PreparedStatement
	 * @throws SQLException
	 */
	public static PreparedStatement getStatementForQuery(final Connection connection, String sql,
			ResultSetType resultSetType, ResultSetConcurrency resultSetConcurrency,
			ResultSetHoldability resultSetHoldability) throws SQLException {
		final PreparedStatement statement = connection.prepareStatement(sql,
				resultSetType != null ? resultSetType.getValue() : ResultSetType.getDefault().getValue(),
				resultSetConcurrency != null ? resultSetConcurrency.getValue()
						: ResultSetConcurrency.getDefault().getValue(),
				resultSetHoldability != null ? resultSetHoldability.getValue()
						: ResultSetHoldability.getDefault().getValue());
		return statement;
	}

}
