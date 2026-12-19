/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.DialectResolver;

/** JDBC methods that bind values without a declared data type. */
class JdbcParameterBindingTest {

	private static String setter(final Object value) throws SQLException {
		final List<String> calls = new ArrayList<>();
		final PreparedStatement statement = (PreparedStatement) Proxy.newProxyInstance(
				JdbcParameterBindingTest.class.getClassLoader(), new Class<?>[] { PreparedStatement.class },
				(proxy, method, args) -> {
					calls.add(method.getName());
					return null;
				});
		JdbcParameterBinder.bind(statement, DialectResolver.getInstance().getDialect("Standard", 0, 0), null, 1, value);
		assertEquals(1, calls.size(), calls::toString);
		return calls.get(0);
	}

	@Test
	void streamsReadersAndUrisAreBound() throws SQLException {
		assertEquals("setCharacterStream", setter(new StringReader("text")));
		assertEquals("setBinaryStream", setter(new ByteArrayInputStream(new byte[0])));
		assertEquals("setString", setter(URI.create("http://localhost/")));
	}
}
