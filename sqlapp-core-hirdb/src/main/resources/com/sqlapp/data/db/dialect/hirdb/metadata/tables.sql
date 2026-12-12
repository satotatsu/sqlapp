SELECT t.* 
FROM MASTER.SQL_TABLES t
WHERE t.TABLE_TYPE IN ('BASE TABLE', 'GLOBAL TEMPORARY')
/*if isNotEmpty(schemaName) */
AND t.TABLE_SCHEMA IN /*schemaName*/('%')
/*end*/
/*if isNotEmpty(tableName) */
AND t.TABLE_NAME IN /*tableName*/('%')
/*end*/
ORDER BY t.TABLE_SCHEMA, t.TABLE_NAME
