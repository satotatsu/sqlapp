SELECT table_catalog, table_schema, table_name, comment AS remarks FROM system.information_schema.tables WHERE table_schema <> 'information_schema' AND table_type = 'MATERIALIZED_VIEW'
/*if isNotEmpty(catalogName)*/
AND table_catalog IN /*catalogName*/('%')
/*end*/
/*if isNotEmpty(schemaName)*/
AND table_schema IN /*schemaName*/('%')
/*end*/
/*if isNotEmpty(tableName)*/
AND table_name IN /*tableName*/('%')
/*end*/
ORDER BY table_catalog, table_schema, table_name
