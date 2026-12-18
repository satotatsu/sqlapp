/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc-spring.
 *
 * sqlapp-jdbc-spring is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc-spring is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc-spring.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */


package com.sqlapp.jdbc.spring;

import javax.sql.DataSource;

import com.sqlapp.jdbc.client.SqlappJdbcClient;

/**
 * Entry point for a client that participates in Spring-managed transactions.
 *
 * <pre>{@code
 * var jdbc = SqlappJdbcSpring.builder(dataSource)
 *     .schema(catalog)
 *     .register(Employee.class)
 *     .build();
 *
 * @Transactional
 * void hire(Employee employee) {
 *     jdbc.insert(employee); // pending until Spring commits
 * }
 * }</pre>
 */
public final class SqlappJdbcSpring {

	private SqlappJdbcSpring() {
	}

	/**
	 * A client builder using {@link SpringConnectionProvider} and
	 * {@link SpringExceptionTranslator} for the data source.
	 */
	public static SqlappJdbcClient.Builder builder(final DataSource dataSource) {
		return SqlappJdbcClient.builder(new SpringConnectionProvider(dataSource))
				.exceptionTranslator(new SpringExceptionTranslator(dataSource));
	}
}
