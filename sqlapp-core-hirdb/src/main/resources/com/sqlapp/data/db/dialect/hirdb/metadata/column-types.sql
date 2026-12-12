SELECT TABLE_SCHEMA, TABLE_NAME, COLUMN_NAME, UDT_OWNER, UDT_NAME, PLUGIN_DESCRIPTION, MAX_ELM
FROM MASTER.SQL_COLUMNS
WHERE (DATA_TYPE='ADT' OR MAX_ELM IS NOT NULL)
/*if isNotEmpty(schemaName) */
AND TABLE_SCHEMA IN /*schemaName*/('%')
/*end*/
/*if isNotEmpty(tableName) */
AND TABLE_NAME IN /*tableName*/('%')
/*end*/
/*if isNotEmpty(columnName) */
AND COLUMN_NAME IN /*columnName*/('%')
/*end*/
ORDER BY TABLE_SCHEMA, TABLE_NAME, COLUMN_NAME
