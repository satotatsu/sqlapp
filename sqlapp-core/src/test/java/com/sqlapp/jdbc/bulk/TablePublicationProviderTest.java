/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.bulk;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.AbstractDbTest;
import com.sqlapp.data.schemas.Table;

class TablePublicationProviderTest extends AbstractDbTest {
	@Test
	void schemaAndTableBoundariesRemainDistinctForQuotedNames() {
		assertNotEquals(TablePublicationProvider.identity(new Table("c").setSchemaName("a.b")),
				TablePublicationProvider.identity(new Table("b.c").setSchemaName("a")));
	}

	@Test
	void anUnregisteredDialectCannotFallBackToUnsafePublication() throws Exception {
		testDb(connection -> assertThrows(IllegalArgumentException.class,
				() -> TablePublicationProvider.resolve(getDialect(connection))));
	}
}
