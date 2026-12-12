/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.hsql.sql;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.hsql.DialectHolder;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;

class HsqlReservedConstraintNameTest {
	@Test
	void transferredMySqlPrimaryKeyNameIsQuotedAndExecutable() throws Exception {
		Table table = new Table("TRANSFERRED").setSchemaName("PUBLIC");
		Column id = new Column("ID").setDataType(DataType.INT).setNullable(false);
		table.getColumns().add(id);
		table.setPrimaryKey("PRIMARY", id);
		var dialect = DialectHolder.defaultDialect;
		String sql = dialect.createSqlFactoryRegistry().createSqlRequired(table, SqlType.CREATE).getFirst()
				.getSqlText();
		assertTrue(sql.contains("CONSTRAINT \"PRIMARY\" PRIMARY KEY"), sql);
		try (var connection = java.sql.DriverManager.getConnection("jdbc:hsqldb:mem:" + java.util.UUID.randomUUID(),
				"SA", ""); var statement = connection.createStatement()) {
			try {
				statement.execute(sql);
				statement.execute("INSERT INTO TRANSFERRED VALUES(1)");
				assertThrows(java.sql.SQLException.class, () -> statement.execute("INSERT INTO TRANSFERRED VALUES(1)"));
			} finally {
				statement.execute("SHUTDOWN");
			}
		}
	}
}
