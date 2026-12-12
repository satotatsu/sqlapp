SELECT v.* 
FROM MASTER.SQL_VIEWS v
WHERE 1=1
/*if isNotEmpty(schemaName) */
AND v.VIEW_SCHEMA IN /*schemaName*/('%')
/*end*/
/*if isNotEmpty(tableName) */
AND v.VIEW_NAME IN /*tableName*/('%')
/*end*/
ORDER BY v.VIEW_SCHEMA, v.VIEW_NAME, v.SOURCE_ORDER
