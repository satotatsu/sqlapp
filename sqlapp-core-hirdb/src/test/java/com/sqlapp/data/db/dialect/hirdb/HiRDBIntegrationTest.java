/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.sqlapp.data.db.dialect.hirdb;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.DriverManager;
import java.util.HashMap;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.DialectResolver;

/** Opt-in read-only smoke test. The regular test task excludes this class. */
class HiRDBIntegrationTest {
	private String required(String name) {
		String value = System.getenv(name);
		if (value == null || value.isBlank())
			throw new IllegalStateException("Set " + name + " for the local evaluation database");
		return value;
	}

	@Test
	void readsEvaluationSchemaWithoutExecutingDdlOrDml() throws Exception {
		String url = required("HIRDB_JDBC_URL"), schema = required("HIRDB_SCHEMA");
		String user = required("HIRDB_USER"), password = required("HIRDB_PASSWORD");
		Class.forName("JP.co.Hitachi.soft.HiRDB.JDBC.HiRDBDriver");
		try (var connection = DriverManager.getConnection(url, user, password)) {
			var options = new HashMap<String, String>();
			if (System.getenv("HIRDB_METADATA_CHARSET") != null)
				options.put(HiRDB.METADATA_CHARSET_OPTION, System.getenv("HIRDB_METADATA_CHARSET"));
			if (System.getenv("HIRDB_CONSTRAINT_NAME_POSITION") != null)
				options.put(HiRDB.CONSTRAINT_NAME_POSITION_OPTION, System.getenv("HIRDB_CONSTRAINT_NAME_POSITION"));
			var dialect = DialectResolver.getInstance().getDialect(connection.getMetaData(), options);
			assertInstanceOf(HiRDB.class, dialect);
			var reader = dialect.getCatalogReader().getSchemaReader();
			reader.setSchemaName(schema);
			var schemas = reader.getAllFull(connection);
			assertEquals(1, schemas.size(), "Use a dedicated schema containing the evaluation fixtures");
			assertFalse(schemas.getFirst().getTables().isEmpty(), "Create the documented evaluation fixtures first");
			for (var table : schemas.getFirst().getTables())
				assertFalse(table.getColumns().isEmpty(), table.getName());
		}
	}
}
