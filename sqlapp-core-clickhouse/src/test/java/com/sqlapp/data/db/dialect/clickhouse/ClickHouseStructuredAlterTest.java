/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseTypeStructures;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class ClickHouseStructuredAlterTest {
	private static final List<String[]> WIDENINGS = List.of(new String[] { "Array(UInt8)", "Array(UInt16)" },
			new String[] { "Array(Nullable(UInt8))", "Array(Nullable(UInt16))" },
			new String[] { "Map(String, Array(UInt8))", "Map(String, Array(UInt16))" },
			new String[] { "Tuple(`東京` UInt8, labels Array(String))", "Tuple(`東京` UInt16, labels Array(String))" });

	@Test
	void nativeColumnChangesIncludeTheirSupplementalStructure() {
		for (var pair : WIDENINGS) {
			var before = table(pair[0]);
			var after = before.clone();
			DialectHolder.defaultDialect.setDbType(pair[1], null, null, after.getColumns().getFirst());
			var sql = alter(before, after);
			assertEquals(1, sql.size());
			assertTrue(sql.getFirst().contains("MODIFY COLUMN `payload` " + pair[1]), sql.toString());
			assertEquals(pair[0], before.getColumns().getFirst().getDataTypeName());
		}
	}

	@Test
	void structureOnlyChangesUseTheDialectTypeRenderer() {
		for (var pair : WIDENINGS) {
			var before = table(pair[0]);
			var after = before.clone();
			after.getColumns().getFirst().setDataTypeName(null)
					.setTypeStructure(ClickHouseTypeStructures.parse(pair[1]));
			var sql = alter(before, after);
			assertEquals(1, sql.size());
			assertTrue(
					sql.getFirst()
							.contains("MODIFY COLUMN `payload` "
									+ ClickHouseTypeStructures.render(ClickHouseTypeStructures.parse(pair[1]))),
					sql.toString());
		}
	}

	@Test
	void addAndDropAcceptModeledNestedColumns() {
		var before = table("UInt64");
		var after = before.clone();
		after.getColumns().add(new Column("nested").setDataType(DataType.OTHER).setNullable(false)
				.setTypeStructure(ClickHouseTypeStructures.parse("Array(Map(String, UInt64))")));
		assertTrue(alter(before, after).getFirst().contains("ADD COLUMN `nested` Array(Map(String, UInt64))"));
		assertTrue(alter(after, before).getFirst().contains("DROP COLUMN `nested`"));
	}

	@Test
	void conflictingAndUnsupportedChangesStillRejectTheEntirePlan() {
		var before = table("Array(UInt8)");
		var after = before.clone();
		after.getColumns().getFirst().setTypeStructure(ClickHouseTypeStructures.parse("Array(UInt16)"));
		assertThrows(IllegalArgumentException.class, () -> alter(before, after));
		after.getColumns().getFirst().setDataTypeName(null).setDataType(DataType.INT);
		assertThrows(IllegalArgumentException.class, () -> alter(before, after));
		after.getColumns().getFirst().setDataType(DataType.OTHER);
		after.getColumns().getFirst().getSpecifics().put("clickhouse.compression_codec", "ZSTD(3)");
		assertThrows(UnsupportedOperationException.class, () -> alter(before, after));
	}

	private Table table(String type) {
		var table = new Table("events").setSchemaName("db");
		table.setDialect(DialectHolder.defaultDialect);
		var column = new Column("payload");
		DialectHolder.defaultDialect.setDbType(type, null, null, column);
		table.getColumns().add(column);
		return table;
	}

	private List<String> alter(Table before, Table after) {
		return DialectHolder.defaultDialect.createSqlFactoryRegistry()
				.createSql(before.diff(after, new DefaultSchemaEqualsHandler()), SqlType.ALTER).stream()
				.map(op -> op.getSqlText()).toList();
	}
}
