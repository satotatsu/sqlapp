SELECT catalog_name, schema_name, comment AS remarks FROM system.information_schema.schemata WHERE schema_name <> 'information_schema'
/*if isNotEmpty(catalogName)*/
AND catalog_name IN /*catalogName*/('%')
/*end*/
/*if isNotEmpty(schemaName)*/
AND schema_name IN /*schemaName*/('%')
/*end*/
ORDER BY catalog_name, schema_name
