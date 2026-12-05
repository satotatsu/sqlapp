SELECT database AS table_schema, table AS table_name, name AS column_name,
       type AS data_type, position, default_kind, default_expression, comment AS remarks,
       compression_codec, toString(is_in_sorting_key) AS sorting_key, toString(is_in_partition_key) AS partition_key
FROM system.columns
WHERE database NOT IN ('system', 'information_schema', 'INFORMATION_SCHEMA')
  AND default_kind != 'EPHEMERAL'
/*if isNotEmpty(schemaName)*/
  AND database IN /*schemaName*/('%')
/*end*/
/*if isNotEmpty(tableName)*/
  AND table IN /*tableName*/('%')
/*end*/
/*if isNotEmpty(columnName)*/
  AND name IN /*columnName*/('%')
/*end*/
ORDER BY database, table, position
