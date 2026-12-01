SELECT catalog_name, comment AS remarks FROM system.information_schema.catalogs WHERE catalog_name <> 'system'
/*if isNotEmpty(catalogName)*/
AND catalog_name IN /*catalogName*/('%')
/*end*/
ORDER BY catalog_name
