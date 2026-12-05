SELECT database AS table_schema, name AS table_name, comment AS remarks,
       create_table_query, engine, engine_full, partition_key, sorting_key, primary_key, sampling_key
FROM system.tables
WHERE is_temporary = 0
  AND database NOT IN ('system', 'information_schema', 'INFORMATION_SCHEMA')
  AND engine NOT IN ('View', 'MaterializedView', 'WindowView', 'LiveView')
  AND NOT startsWith(name, '.inner.')
  AND NOT startsWith(name, '.inner_id.')

  /*if isNotEmpty(schemaName)*/
  AND database IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(tableName)*/
  AND name IN /*tableName*/('%')
  /*end*/
ORDER BY database, name
