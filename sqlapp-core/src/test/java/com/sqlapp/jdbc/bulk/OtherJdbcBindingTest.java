/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import java.lang.reflect.Proxy;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.datatype.DbDataType;
import com.sqlapp.data.db.datatype.JdbcTypeHandler;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.Column;

class OtherJdbcBindingTest {
	@Test
	void usesNativeOtherBindingOnlyWhenTheHandlerOptsIn() throws Exception {
		for (boolean optIn : List.of(false, true)) {
			List<Object> bound = new ArrayList<>();
			PreparedStatement statement = (PreparedStatement) Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { PreparedStatement.class }, (p, m, a) -> {
						assertEquals("setString", m.getName());
						bound.add(a[1]);
						return null;
					});
			Column column = new Column("value").setDataType(DataType.OTHER).setDataTypeName("vendor_type");
			TestDialect dialect = new TestDialect(new Handler(optIn));
			new Binder(dialect).write(statement, column, "raw");
			assertEquals(List.of(optIn ? "VENDOR_TYPE:raw" : "raw"), bound);
		}
	}

	private static final class TestDialect extends Dialect {
		TestDialect(JdbcTypeHandler handler) {
			super(() -> null);
			getDbDataTypes().register(new OtherType(handler));
		}
	}

	private static final class OtherType extends DbDataType<OtherType> {
		private static final long serialVersionUID = 1L;

		OtherType(JdbcTypeHandler handler) {
			setDataType(DataType.OTHER);
			initialize("OTHER");
			setJdbcTypeHandler(handler);
		}
	}

	private record Handler(boolean optIn) implements JdbcTypeHandler {
		@Override
		public boolean supportsOtherJdbcBinding() {
			return optIn;
		}

		@Override
		public Object getObject(ResultSet rs, int index) {
			throw new AssertionError();
		}

		@Override
		public Object getObject(ResultSet rs, String label) {
			throw new AssertionError();
		}

		@Override
		public void setObject(PreparedStatement statement, int index, Object value) {
			throw new AssertionError("Column metadata is required");
		}

		@Override
		public void setObject(PreparedStatement statement, int index, Object value, Column column) throws SQLException {
			statement.setString(index, column.getDataTypeName() + ":" + value);
		}
	}

	private static final class Binder extends JdbcBatchBulkInsertExecutor {
		Binder(Dialect dialect) {
			super(dialect);
		}

		void write(PreparedStatement statement, Column column, Object value) throws SQLException {
			bindValue(statement, 1, column, value);
		}
	}
}
