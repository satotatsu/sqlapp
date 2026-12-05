SELECT k.table_catalog, k.table_schema, k.table_name, k.constraint_name, k.column_name, t.constraint_type
FROM system.information_schema.key_column_usage k
JOIN system.information_schema.table_constraints t ON k.constraint_catalog = t.constraint_catalog AND k.constraint_schema = t.constraint_schema AND k.constraint_name = t.constraint_name
WHERE t.constraint_type IN ('PRIMARY KEY', 'UNIQUE')

/*if isNotEmpty(catalogName)*/ AND k.table_catalog IN /*catalogName*/('%') /*end*/
/*if isNotEmpty(schemaName)*/ AND k.table_schema IN /*schemaName*/('%') /*end*/
/*if isNotEmpty(tableName)*/ AND k.table_name IN /*tableName*/('%') /*end*/
/*if isNotEmpty(constraintName)*/ AND k.constraint_name IN /*constraintName*/('%') /*end*/
ORDER BY k.table_catalog, k.table_schema, k.table_name, k.constraint_name, k.ordinal_position
