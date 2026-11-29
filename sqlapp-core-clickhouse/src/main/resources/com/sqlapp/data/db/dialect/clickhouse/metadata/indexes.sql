SELECT database AS table_schema, table AS table_name, name AS index_name,
       type_full, expr, toString(granularity) AS granularity
FROM system.data_skipping_indices
WHERE database NOT IN ('system', 'information_schema', 'INFORMATION_SCHEMA')
  AND NOT startsWith(table, '.inner.') AND NOT startsWith(table, '.inner_id.')
/*if isNotEmpty(schemaName)*/
  AND database IN /*schemaName*/('%')
/*end*/
/*if isNotEmpty(tableName)*/
  AND table IN /*tableName*/('%')
/*end*/
/*if isNotEmpty(indexName)*/
  AND name IN /*indexName*/('%')
/*end*/
ORDER BY database, table, name
