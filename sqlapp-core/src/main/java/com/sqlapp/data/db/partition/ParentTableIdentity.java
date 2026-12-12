package com.sqlapp.data.db.partition;

import java.util.Objects;

/**
 * A partitioned table as found in the database.
 *
 * @param id         identifier of the table in the database (PostgreSQL OID)
 * @param schemaName schema name
 * @param tableName  table name
 */
public record ParentTableIdentity(long id, String schemaName, String tableName) {

	public ParentTableIdentity {
		Objects.requireNonNull(tableName, "tableName");
	}
}
