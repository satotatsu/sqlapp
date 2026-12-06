package com.sqlapp.data.db.command;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;

class CurrentNamespaceTest {
	@Test
	void mysqlCatalogFilterUsesModelNamespace() throws Exception {
		Dialect dialect = DialectResolver.getInstance().getDialect("MySQL", 8, 4, 0);
		var command = new AbstractTableCommand() {
			@Override
			public Dialect getDialect(Connection connection) {
				return dialect;
			}

			@Override
			protected void doRun() {
			}
		};
		Connection connection = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> {
					if (method.getName().equals("getCatalog"))
						return "test";
					throw new AssertionError("Unexpected JDBC call: " + method.getName());
				});
		assertTrue(command.isOnlyCurrentCatalog());
		assertNull(command.getSchemaReader(connection, dialect).getCatalogName());
		assertNull(command.getCurrentCatalogName(connection));
	}
}
