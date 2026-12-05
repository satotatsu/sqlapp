SELECT k.table_catalog, k.table_schema, k.table_name, k.constraint_name, k.column_name,
 p.table_catalog AS ref_catalog_name, p.table_schema AS ref_schema_name,
 p.table_name AS ref_table_name, p.column_name AS ref_column_name
FROM system.information_schema.key_column_usage k
JOIN system.information_schema.referential_constraints t ON k.constraint_catalog = t.constraint_catalog AND k.constraint_schema = t.constraint_schema AND k.constraint_name = t.constraint_name
LEFT JOIN system.information_schema.key_column_usage p ON
 p.constraint_catalog = t.unique_constraint_catalog AND p.constraint_schema = t.unique_constraint_schema
 AND p.constraint_name = t.unique_constraint_name AND p.ordinal_position = k.position_in_unique_constraint
WHERE 1=1

/*if isNotEmpty(catalogName)*/ AND k.table_catalog IN /*catalogName*/('%') /*end*/
/*if isNotEmpty(schemaName)*/ AND k.table_schema IN /*schemaName*/('%') /*end*/
/*if isNotEmpty(tableName)*/ AND k.table_name IN /*tableName*/('%') /*end*/
/*if isNotEmpty(constraintName)*/ AND k.constraint_name IN /*constraintName*/('%') /*end*/
ORDER BY k.table_catalog, k.table_schema, k.table_name, k.constraint_name, k.ordinal_position
