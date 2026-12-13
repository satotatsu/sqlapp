SELECT d.* FROM MASTER.SQL_DIV_INDEX d
WHERE 1=1
/*if isNotEmpty(schemaName) */
AND d.TABLE_SCHEMA IN /*schemaName*/('%')
/*end*/
/*if isNotEmpty(tableName) */
AND d.TABLE_NAME IN /*tableName*/('%')
/*end*/
ORDER BY d.TABLE_SCHEMA,d.TABLE_NAME,d.INDEX_NAME,d.DIV_NO
