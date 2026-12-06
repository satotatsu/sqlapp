SELECT table_catalog, table_schema, table_name, column_name, full_data_type, is_nullable, ordinal_position, comment AS remarks FROM system.information_schema.columns WHERE table_schema <> 'information_schema'
/*if isNotEmpty(catalogName)*/
AND table_catalog IN /*catalogName*/('%')
/*end*/
/*if isNotEmpty(schemaName)*/
AND table_schema IN /*schemaName*/('%')
/*end*/
/*if isNotEmpty(tableName)*/
AND table_name IN /*tableName*/('%')
/*end*/
/*if isNotEmpty(columnName)*/
AND lower(column_name) IN /*columnName*/('%')
/*end*/
ORDER BY table_catalog, table_schema, table_name, ordinal_position
