package com.sqlapp.data.db.dialect.postgres;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.math.BigInteger;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.postgresql.util.PGobject;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.sql.JdbcParameterBinder;

class Postgres190Test {
	@Test
	void versionResolutionAndInheritance() {
		assertSame(DialectHolder.postgreSQL180, DialectResolver.getInstance().getDialect("PostgreSQL", 18, 4, null));
		assertSame(DialectHolder.postgreSQL190, DialectResolver.getInstance().getDialect("PostgreSQL", 19, 0, null));
		assertInstanceOf(Postgres190.class, DialectResolver.getInstance().getDialect("Postgres", 20, 0, null));
		assertTrue(DialectHolder.postgreSQL190.compareTo(DialectHolder.postgreSQL180) > 0);
	}

	@Test
	void nativeTypesRecreateWithoutChangingOrdinaryVarchar() {
		var dialect = DialectHolder.postgreSQL190;
		for (String name : List.of("oid8", "regdatabase", "varchar(7)")) {
			for (int dimensions : new int[] { 0, 1, 2 }) {
				var table = new Table("identifiers");
				var column = new Column("value");
				assertTrue(dialect.setDbType(name + "[]".repeat(dimensions), null, null, column));
				assertEquals(name.equals("oid8") ? DataType.UBIGINT : DataType.VARCHAR, column.getDataType());
				assertEquals(dimensions, column.getArrayDimension());
				table.getColumns().add(column);
				com.sqlapp.data.db.sql.SqlFactory<Table> factory = dialect.createSqlFactoryRegistry()
						.getSqlFactory(table, SqlType.CREATE);
				String ddl = factory.createSql(table).getFirst().getSqlText();
				assertTrue(ddl.toLowerCase().contains(name + "[]".repeat(dimensions)), ddl);
			}
		}
		for (String name : List.of("oid8", "regdatabase")) {
			var older = new Column("value");
			DialectHolder.postgreSQL180.setDbType(name, null, null, older);
			assertEquals(DataType.OTHER, older.getDataType());
		}
	}

	@Test
	void unsignedBoundaryReadRowAndBindAreLossless() throws Exception {
		var dialect = DialectHolder.postgreSQL190;
		var column = new Column("value");
		assertTrue(dialect.setDbType("oid8", null, null, column));
		var handler = dialect.getDbDataTypes().getDbTypeStrict(DataType.UBIGINT).getJdbcTypeHandler();
		for (String text : List.of("0", "9223372036854775808", "18446744073709551615")) {
			ResultSet rs = (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { ResultSet.class }, (proxy, method, args) -> {
						if (method.getName().equals("getString"))
							return text;
						throw new AssertionError(method.getName());
					});
			assertEquals(new BigInteger(text), handler.getObject(rs, 1));
			assertEquals(new BigInteger(text), handler.getObject(rs, "value"));
			var table = new Table("identifiers");
			table.getColumns().add(column.clone());
			var row = table.newRow();
			row.put("value", handler.getObject(rs, 1));
			Object[] bound = new Object[1];
			JdbcParameterBinder.bindColumn(statement(bound), dialect, column, 1, row.get("value"));
			assertEquals("oid8", ((PGobject) bound[0]).getType());
			assertEquals(text, ((PGobject) bound[0]).getValue());
			assertTrue(dialect.getSqlValueDefinition(column, new BigInteger(text)).contains(text));
		}
		var converter = dialect.getDbDataTypes().getDbTypeStrict(DataType.UBIGINT).getConverter();
		for (String invalid : List.of("-1", "18446744073709551616", "1.5", "NaN", ""))
			assertThrows(IllegalArgumentException.class, () -> converter.convertObject(invalid));
		assertNull(converter.convertObject(null));
	}

	@Test
	void nativeDatabaseBindingAndArrayBindingKeepTypes() throws Exception {
		var dialect = DialectHolder.postgreSQL190;
		var column = new Column("value");
		dialect.setDbType("regdatabase", null, null, column);
		Object[] bound = new Object[1];
		JdbcParameterBinder.bindColumn(statement(bound), dialect, column, 1, "Mixed Case");
		assertEquals("regdatabase", ((PGobject) bound[0]).getType());
		assertEquals("Mixed Case", ((PGobject) bound[0]).getValue());
		assertEquals("'it''s'::regdatabase", dialect.getSqlValueDefinition(column, "it's"));
		dialect.setDbType("oid8[]", null, null, column);
		JdbcParameterBinder.bindColumn(statement(bound), dialect, column, 1,
				new Object[] { new BigInteger("18446744073709551615"), null });
		assertEquals("_oid8", ((PGobject) bound[0]).getType());
		assertEquals("{\"18446744073709551615\",NULL}", ((PGobject) bound[0]).getValue());
	}

	@Test
	void aTypeTheDatabaseDoesNotHaveBindsAsTheTypeOfItsDdl() throws Exception {
		var column = new Column("name").setDataType(DataType.NVARCHAR).setLength(20);
		Object[] bound = new Object[1];
		PreparedStatement statement = (PreparedStatement) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { PreparedStatement.class }, (proxy, method, args) -> {
					if (method.getName().startsWith("set"))
						bound[0] = args[1];
					return null;
				});
		JdbcParameterBinder.bindColumn(statement, DialectHolder.postgreSQL190, column, 1, "日本語");
		assertEquals("日本語", bound[0]);
		JdbcParameterBinder.bind(statement, DialectHolder.postgreSQL190, DataType.NVARCHAR, 1, "text");
		assertEquals("text", bound[0]);
	}

	@Test
	void nativeDatabaseNameSurvivesXmlWithDialectAttached() throws Exception {
		var table = new Table("identifiers");
		table.setDialect(DialectHolder.postgreSQL190);
		var column = new Column("database");
		table.getColumns().add(column);
		DialectHolder.postgreSQL190.setDbType("regdatabase", null, null, column);
		assertTrue("regdatabase".equalsIgnoreCase(column.getDataTypeName()));
		Table restored = com.sqlapp.data.schemas.SchemaUtils.readXml(new java.io.StringReader(table.asXml()));
		assertTrue("regdatabase".equalsIgnoreCase(restored.getColumns().get("database").getDataTypeName()));
	}

	private PreparedStatement statement(Object[] bound) {
		return (PreparedStatement) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { PreparedStatement.class }, (proxy, method, args) -> {
					if (method.getName().equals("setObject")) {
						bound[0] = args[1];
						return null;
					}
					if (method.getName().equals("setNull")) {
						bound[0] = null;
						return null;
					}
					throw new AssertionError(method.getName());
				});
	}
}
