/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

/** Kind of a structural change between two Schema models. */
public enum SchemaChangeKind {
	ADD_SCHEMA, DROP_SCHEMA, MODIFY_SCHEMA, MODIFY_CATALOG, ADD_TABLE, DROP_TABLE, MODIFY_TABLE, ADD_COLUMN,
	DROP_COLUMN, MODIFY_COLUMN,
	/** A column pair that the schema diff matched although the names differ. */
	RENAME_COLUMN, ADD_CONSTRAINT, DROP_CONSTRAINT, MODIFY_CONSTRAINT, ADD_INDEX, DROP_INDEX, MODIFY_INDEX, ADD_OBJECT,
	DROP_OBJECT, MODIFY_OBJECT,
	/** An existing table becomes a partition of a partitioned table. */
	ATTACH_PARTITION,
	/** A partition becomes a table of its own. */
	DETACH_PARTITION,
	/** A table is placed on a partition function shared with another table. */
	SHARE_PARTITION_FUNCTION
}
