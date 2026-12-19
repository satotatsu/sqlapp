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

import java.sql.SQLException;
import java.util.Objects;
import java.util.function.Supplier;

import javax.sql.DataSource;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.support.SQLErrorCodeSQLExceptionTranslator;
import org.springframework.jdbc.support.SQLExceptionTranslator;
import org.springframework.util.function.SingletonSupplier;

import com.sqlapp.jdbc.client.ExceptionTranslator;

/**
 * Translates client failures caused by a {@link SQLException} into Spring's
 * {@link DataAccessException} hierarchy, so Spring's default rollback rules
 * apply. The original sqlapp-jdbc exception, with its result and diagnostics
 * (for example {@link com.sqlapp.jdbc.client.WriteException#getResult()}), is
 * attached as a suppressed exception; the SQLException is the cause. Failures
 * without a SQLException, such as mapping or validation errors, are unchanged.
 */
public final class SpringExceptionTranslator implements ExceptionTranslator {

	private final Supplier<SQLExceptionTranslator> translator;

	/**
	 * Translates with the error codes of the database. The database is asked for
	 * its product name at the first failure, not here: creating a client uses no
	 * connection.
	 */
	public SpringExceptionTranslator(final DataSource dataSource) {
		Objects.requireNonNull(dataSource, "dataSource");
		this.translator = SingletonSupplier.of(() -> new SQLErrorCodeSQLExceptionTranslator(dataSource));
	}

	public SpringExceptionTranslator(final SQLExceptionTranslator translator) {
		Objects.requireNonNull(translator, "translator");
		this.translator = () -> translator;
	}

	@Override
	public RuntimeException apply(final RuntimeException failure) {
		if (failure instanceof DataAccessException) {
			return failure;
		}
		final SQLException sqlException = sqlException(failure);
		if (sqlException == null) {
			return failure;
		}
		DataAccessException translated = translator.get().translate("sqlapp-jdbc", null, sqlException);
		if (translated == null) {
			translated = new UncategorizedSQLException("sqlapp-jdbc", null, sqlException);
		}
		translated.addSuppressed(failure);
		return translated;
	}

	private static SQLException sqlException(final Throwable failure) {
		for (Throwable t = failure; t != null; t = t.getCause()) {
			if (t instanceof SQLException sqlException) {
				return sqlException;
			}
			if (t.getCause() == t) {
				break;
			}
		}
		return null;
	}
}
