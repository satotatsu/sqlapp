package com.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.*;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.db.dialect.databricks.util.*;

class DatabricksNestedSpatialTest {
	private Column column(String type) {
		Column column = new Column("payload");
		assertTrue(Databricks.fromServerVersion("2026.46", true).setDbType(type, null, null, column));
		return column;
	}

	private String point(boolean little, Integer srid) {
		ByteBuffer bytes = ByteBuffer.allocate(srid == null ? 21 : 25)
				.order(little ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
		bytes.put((byte) (little ? 1 : 0)).putInt(srid == null ? 1 : 0x20000001);
		if (srid != null)
			bytes.putInt(srid);
		return HexFormat.of().formatHex(bytes.putDouble(1.23456789012345).putDouble(2.34567890123456).array());
	}

	@Test
	void preservesHexSridNullsAndExactDecimals() {
		Column column = column(
				"STRUCT<MiXeD:ARRAY<GEOMETRY(3857)>,byName:MAP<STRING,GEOGRAPHY(4326)>,amount:DECIMAL(38,12)>");
		String geometry = point(true, 3857), geography = point(false, null);
		String input = "{\"MiXeD\":[\"" + geometry.toUpperCase(java.util.Locale.ROOT) + "\",null],\"byName\":{\"a\":\""
				+ geography + "\",\"b\":null},\"amount\":12345678901234567890123456.123456789012}";
		String prepared = DatabricksJsonHandler.prepareValue(input, column);
		assertTrue(prepared.contains(geometry), prepared);
		assertTrue(prepared.contains(geography), prepared);
		assertTrue(prepared.contains("12345678901234567890123456.123456789012"), prepared);
		assertEquals(prepared, DatabricksJsonHandler.prepareValue(prepared, column));
		assertTrue(DatabricksTypes.containsSpatial(DatabricksTypes.structure(column.getDataTypeName())));
		assertFalse(DatabricksTypes.containsSpatial(DatabricksTypes.structure("STRUCT<GEOMETRY:STRING>")));
		Column multiline = column("ARRAY<geometry(\n3857\n)>");
		assertEquals("[\"" + geometry + "\"]", DatabricksJsonHandler.prepareValue("[\"" + geometry + "\"]", multiline));
		assertTrue(new DatabricksJsonHandler().writeExpression("?", multiline).contains("st_geomfromewkb"));
		assertThrows(IllegalArgumentException.class,
				() -> DatabricksJsonHandler.prepareValue("[\"" + point(true, 4326) + "\"]", multiline));
	}

	@Test
	void rejectsWrongSridMalformedHexAndUnsafeDeclarations() {
		for (boolean little : new boolean[] { true, false }) {
			String wrong = "[\"" + point(little, 4326) + "\"]";
			assertThrows(IllegalArgumentException.class,
					() -> DatabricksJsonHandler.prepareValue(wrong, column("ARRAY<GEOMETRY(3857)>")));
			assertThrows(IllegalArgumentException.class,
					() -> DatabricksJsonHandler.prepareValue(wrong, column("ARRAY<GEOGRAPHY(4326)>")));
		}
		for (String bad : new String[] { "[\"xyz\"]", "[\"abc\"]", "[\"01\"]", "[123]", "{}", "[] []" })
			assertThrows(IllegalArgumentException.class,
					() -> DatabricksJsonHandler.prepareValue(bad, column("ARRAY<GEOMETRY(3857)>")));
		for (String type : new String[] { "ARRAY<GEOMETRY(ANY)>", "ARRAY<GEOGRAPHY(3857)>", "ARRAY<GEOMETRY(-1)>",
				"ARRAY<GEOMETRY(3857);DROP TABLE x>" })
			assertThrows(IllegalArgumentException.class, () -> DatabricksTypes.structure(type));
		assertThrows(UnsupportedOperationException.class,
				() -> new DatabricksJsonHandler().writeExpression("?", column("MAP<GEOMETRY(3857),STRING>")));
	}

	@Test
	void bridgesNativeTypesOnceAndRetainsVersionBoundaries() {
		Column column = column(
				"ARRAY<STRUCT<MiXeD:MAP<TIME(3),GEOMETRY(3857)>,globe:GEOGRAPHY(4326),duration:INTERVAL SECOND>>");
		var handler = new DatabricksJsonHandler();
		String write = handler.writeExpression("?", column), read = handler.readExpression("v", column);
		assertEquals(1, write.chars().filter(c -> c == '?').count(), write);
		assertTrue(write.contains("st_setsrid(st_geomfromewkb(unhex("), write);
		assertTrue(write.contains("st_geogfromwkb(unhex("), write);
		assertTrue(read.contains("st_asewkb("), read);
		assertTrue(read.contains("st_aswkb("), read);
		assertTrue(read.contains("IS NULL THEN NULL"), read);
		assertThrows(UnsupportedOperationException.class,
				() -> DatabricksTypes.validate("ARRAY<GEOMETRY(3857)>", Databricks.fromServerVersion("17.0", false)));
		assertDoesNotThrow(
				() -> DatabricksTypes.validate("ARRAY<GEOMETRY(3857)>", Databricks.fromServerVersion("17.1", false)));
		var old = Databricks.fromServerVersion("17.0", false);
		Column spatial = column("ARRAY<GEOMETRY(3857)>");
		var table = new com.sqlapp.data.schemas.Table("t");
		table.getColumns().add(spatial);
		assertThrows(UnsupportedOperationException.class, () -> old.getSqlValueDefinition(spatial, null));
		assertThrows(UnsupportedOperationException.class,
				() -> old.createSqlFactoryRegistry().createSql(table, com.sqlapp.data.db.sql.SqlType.INSERT));
	}

	@Test
	void validatesNestedJdbcValuesBeforeBinding() throws Exception {
		var bound = new java.util.ArrayList<Object>();
		var statement = (java.sql.PreparedStatement) java.lang.reflect.Proxy.newProxyInstance(
				getClass().getClassLoader(), new Class<?>[] { java.sql.PreparedStatement.class },
				(proxy, method, args) -> {
					if (method.getName().equals("setString")) {
						bound.add(args[1]);
						return null;
					}
					if (method.getName().equals("setNull")) {
						bound.add(null);
						return null;
					}
					throw new AssertionError(method.getName());
				});
		Column column = column("ARRAY<GEOMETRY(3857)>");
		var handler = new DatabricksJsonHandler();
		handler.setObject(statement, 1, "[\"" + point(true, 3857) + "\"]", column);
		assertEquals(1, bound.size());
		assertThrows(IllegalArgumentException.class,
				() -> handler.setObject(statement, 1, "[\"" + point(true, 4326) + "\"]", column));
		assertEquals(1, bound.size());
		handler.setObject(statement, 1, null, column);
		assertNull(bound.getLast());
	}
}
