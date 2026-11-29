/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect;

import static org.junit.jupiter.api.Assertions.*;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.datatype.util.TypeInformation;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;

class NativeTypeNameNormalizationTest {
	@Test void clonedCollectionsRetainDialectUntilANewOwnerSuppliesOne() {
		String nativeType = "Tuple(MixedCase UInt64, `with  spaces` String)";
		Dialect nativeDialect = new Dialect(() -> null) {
			@Override public String normalizeDataTypeName(String name) { return name; }
			@Override public Optional<TypeInformation> matchDbType(DataType hint, String name, Long size, Integer scale) {
				TypeInformation info = new TypeInformation(); info.setDataType(DataType.OTHER); info.setDataTypeName(name); return Optional.of(info);
			}
		};
		Table source = new Table("source"); source.setDialect(nativeDialect);
		source.getColumns().add(new Column("value")); source.getColumns().getFirst().setDataTypeName(nativeType);
		var columns = source.getColumns().clone();
		assertNull(columns.getParent());
		assertSame(nativeDialect, columns.getFirst().getDialect());
		assertEquals(nativeType, columns.getFirst().getDataTypeName());
		Table clonedTable = source.clone();
		assertEquals(nativeType, clonedTable.getColumns().getFirst().getDataTypeName());
		Dialect targetDialect = new Dialect(() -> null);
		clonedTable.setDialect(targetDialect);
		assertSame(targetDialect, clonedTable.getColumns().getFirst().getDialect());
		assertSame(source, source.getColumns().getFirst().getParent().getParent());
	}
    @Test void defaultNormalizationRemainsCompatible() {
        Dialect dialect = new Dialect(() -> null);
        assertEquals("DECIMAL(12,3)", dialect.normalizeDataTypeName("decimal (12, 3)"));
        Column column = new Column("c");
        column.setDialect(dialect);
        column.setDataTypeName("varchar(12)");
        assertEquals(DataType.VARCHAR, column.getDataType());
        assertEquals(12L, column.getLength());
    }

    @Test void nativeNamesReachTheDialectWithoutDestructiveNormalization() {
        String nativeType = "Tuple(MixedCase UInt64, `with  spaces` String)";
        Dialect dialect = new Dialect(() -> null) {
            @Override public String normalizeDataTypeName(String name) { return name.strip(); }
            @Override public Optional<TypeInformation> matchDbType(DataType hint, String name, Long size, Integer scale) {
                assertEquals(nativeType, name);
                TypeInformation info = new TypeInformation();
                info.setDataType(DataType.OTHER);
                info.setDataTypeName(name);
                return Optional.of(info);
            }
        };
        Column column = new Column("c");
        column.setDialect(dialect);
        column.setDataTypeName(nativeType);
        assertEquals(nativeType, column.getDataTypeName());
        column.setDataTypeName(column.getDataTypeName());
        assertEquals(nativeType, column.getDataTypeName());
    }
}
