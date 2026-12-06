SELECT database AS table_schema, name AS table_name, comment AS remarks,
       create_table_query AS view_sql
FROM system.tables
WHERE is_temporary = 0
  AND database NOT IN ('system', 'information_schema', 'INFORMATION_SCHEMA')
  AND engine IN ('MaterializedView', 'WindowView')

  /*if isNotEmpty(schemaName)*/
  AND database IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(tableName)*/
  AND name IN /*tableName*/('%')
  /*end*/
ORDER BY database, name
