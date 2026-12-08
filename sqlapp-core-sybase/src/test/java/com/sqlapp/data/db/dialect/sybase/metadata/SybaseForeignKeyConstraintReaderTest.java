/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.sybase.metadata;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.sybase.DialectHolder;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.CascadeRule;
import com.sqlapp.data.schemas.ProductVersionInfo;

class SybaseForeignKeyConstraintReaderTest {
	@Test
	void directReaderUsesImportedKeysAndClosesResultSet() {
		var values = Map.<String, Object>ofEntries(
				Map.entry("FKTABLE_CAT", "DB"), Map.entry("FKTABLE_SCHEM", "dbo"),
				Map.entry("FKTABLE_NAME", "CHILD"), Map.entry("FK_NAME", "FK_CHILD"),
				Map.entry("PKTABLE_CAT", "DB"), Map.entry("PKTABLE_SCHEM", "dbo"),
				Map.entry("PKTABLE_NAME", "PARENT"), Map.entry("PK_NAME", "PK_PARENT"),
				Map.entry("FKCOLUMN_NAME", "PARENT_ID"), Map.entry("PKCOLUMN_NAME", "ID"),
				Map.entry("KEY_SEQ", 1), Map.entry("UPDATE_RULE", DatabaseMetaData.importedKeyNoAction),
				Map.entry("DELETE_RULE", DatabaseMetaData.importedKeyCascade),
				Map.entry("DEFERRABILITY", DatabaseMetaData.importedKeyNotDeferrable));
		AtomicInteger rows = new AtomicInteger(), calls = new AtomicInteger();
		AtomicBoolean closed = new AtomicBoolean();
		ResultSet rs = proxy(ResultSet.class, (p, m, args) -> switch (m.getName()) {
		case "next" -> rows.getAndIncrement() == 0;
		case "getString", "getInt" -> values.get(args[0]);
		case "close" -> { closed.set(true); yield null; }
		default -> throw new AssertionError(m.getName());
		});
		DatabaseMetaData metadata = proxy(DatabaseMetaData.class, (p, m, args) -> {
			assertEquals("getImportedKeys", m.getName());
			assertArrayEquals(new Object[] { "DB", "dbo", "CHILD" }, args);
			calls.incrementAndGet();
			return rs;
		});
		Connection connection = proxy(Connection.class, (p, m, args) -> {
			assertEquals("getMetaData", m.getName());
			return metadata;
		});
		var result = reader().doGetAll(connection, context(), new ProductVersionInfo());
		assertEquals(1, result.size());
		var fk = result.getFirst();
		assertEquals("FK_CHILD", fk.getName());
		assertEquals("CHILD", fk.getTableName());
		assertEquals("PARENT_ID", fk.getColumns().getFirst().getName());
		assertEquals("ID", fk.getRelatedColumns().getFirst().getName());
		assertEquals(CascadeRule.Cascade, fk.getDeleteRule());
		assertEquals(1, calls.get());
		assertTrue(closed.get());
	}

	@Test
	void jdbcFailureIsPropagated() {
		SQLException failure = new SQLException("metadata denied");
		Connection connection = proxy(Connection.class, (p, m, args) -> { throw failure; });
		var error = assertThrows(RuntimeException.class,
				() -> reader().doGetAll(connection, context(), new ProductVersionInfo()));
		assertSame(failure, error.getCause());
	}

	private SybaseForeignKeyConstraintReader reader() {
		return new SybaseForeignKeyConstraintReader(DialectHolder.defaultDialect);
	}

	private ParametersContext context() {
		var context = new ParametersContext();
		context.put("catalogName", "DB");
		context.put("schemaName", "dbo");
		context.put("tableName", "CHILD");
		return context;
	}

	private <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
		return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
	}
}
