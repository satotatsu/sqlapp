package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.*;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksSpatialHandler;

class DatabricksSpatialTest {
	private Column column(String name) {
		Column column = new Column("shape");
		assertTrue(Databricks.fromServerVersion("2026.46", true).setDbType(name, null, null, column));
		return column;
	}

	private byte[] point(boolean little, Integer srid) {
		ByteBuffer b = ByteBuffer.allocate(srid == null ? 21 : 25)
				.order(little ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
		b.put((byte) (little ? 1 : 0)).putInt(srid == null ? 1 : 0x20000001);
		if (srid != null)
			b.putInt(srid);
		return b.putDouble(1.23456789012345).putDouble(2.34567890123456).array();
	}

	@Test
	void retainsNativeSridAndTypesThroughSchemaXml() throws Exception {
		var dialect = Databricks.fromServerVersion("2026.46", true);
		Schema schema = new Schema("s").setDialect(dialect);
		dialect.applyProductInfo(schema);
		Table table = new Table("spatial");
		schema.getTables().add(table);
		int index = 0;
		for (String type : new String[] { "GEOMETRY(0)", "GEOMETRY(3857)", "GEOGRAPHY(4326)" }) {
			Column column = column(type).setName("g" + index++);
			table.getColumns().add(column);
		}
		Schema restored = SchemaUtils.readXml(new java.io.StringReader(schema.asXml()));
		String sql = restored.getDialect().createSqlFactoryRegistry()
				.createSql(restored.getTables().getFirst(), SqlType.CREATE).getFirst().getSqlText();
		assertTrue(sql.contains("GEOMETRY(3857)"), sql);
		assertTrue(sql.contains("GEOGRAPHY(4326)"), sql);
		assertEquals(DataType.GEOMETRY, restored.getTables().getFirst().getColumns().getFirst().getDataType());
		assertFalse(Databricks.fromServerVersion("17.0", false).supportsSpatial());
		assertTrue(Databricks.fromServerVersion("17.1", false).supportsSpatial());
		assertFalse(Databricks.fromServerVersion("2026.45", true).supportsSpatial());
		assertThrows(UnsupportedOperationException.class,
				() -> new Databricks14_1().createSqlFactoryRegistry().createSql(table, SqlType.CREATE));
	}

	@Test
	void rejectsSridLossAndInvalidDeclarationsBeforeBinding() {
		var geometry = new DatabricksSpatialHandler(false);
		var geography = new DatabricksSpatialHandler(true);
		for (boolean little : new boolean[] { true, false }) {
			byte[] bytes = point(little, 4326);
			assertArrayEquals(bytes, geometry.exact(bytes, column("GEOMETRY(4326)")));
			assertThrows(IllegalArgumentException.class, () -> geometry.exact(bytes, column("GEOMETRY(3857)")));
			assertThrows(IllegalArgumentException.class, () -> geography.exact(bytes, column("GEOGRAPHY(4326)")));
		}
		assertNotNull(geometry.exact(point(true, null), column("GEOMETRY(0)")));
		assertNotNull(geography.exact(point(true, null), column("GEOGRAPHY(4326)")));
		assertThrows(IllegalArgumentException.class, () -> geometry.exact(point(true, null), column("GEOMETRY(4326)")));
		for (String type : new String[] { "GEOMETRY(ANY)", "GEOMETRY", "GEOGRAPHY(3857)",
				"GEOMETRY(4326);DROP TABLE x" })
			assertThrows(IllegalArgumentException.class, () -> DatabricksSpatialHandler.definition(column(type)));
		assertThrows(IllegalArgumentException.class, () -> geometry.exact(new byte[3], column("GEOMETRY(0)")));
		assertThrows(IllegalArgumentException.class, () -> geometry.exact("POINT(1 2)", column("GEOMETRY(0)")));
	}

	@Test
	void usesExactHexParametersAndNativeConstructors() throws Exception {
		var dialect = Databricks.fromServerVersion("2026.46", true);
		Column column = column("GEOMETRY(4326)");
		byte[] bytes = point(true, 4326);
		var handler = dialect.getDbDataType(column).getJdbcTypeHandler();
		java.util.List<String> bound = new java.util.ArrayList<>();
		var statement = (java.sql.PreparedStatement) java.lang.reflect.Proxy.newProxyInstance(
				getClass().getClassLoader(), new Class<?>[] { java.sql.PreparedStatement.class },
				(proxy, method, args) -> {
					if (method.getName().equals("setString")) {
						bound.add((String) args[1]);
						return null;
					}
					throw new AssertionError(method.getName());
				});
		handler.setObject(statement, 1, bytes, column);
		assertEquals(HexFormat.of().formatHex(bytes), bound.getFirst());
		assertThrows(IllegalArgumentException.class, () -> handler.setObject(statement, 1, point(true, 3857), column));
		assertEquals(1, bound.size());
		assertEquals("hex(st_asewkb(`g`, 'NDR'))", handler.readExpression("`g`", column));
		assertTrue(dialect.getSqlValueDefinition(column, bytes).contains("st_geomfromewkb(unhex('"));
		assertTrue(new DatabricksSpatialHandler(true).writeExpression("?", column("GEOGRAPHY(4326)"))
				.contains("st_geogfromwkb(unhex(?)"));
	}
}
