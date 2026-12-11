SELECT r.* 
FROM MASTER.SQL_REFERENTIAL_CONSTRAINTS r
WHERE 1=1
/*if isNotEmpty(schemaName) */
AND r.TABLE_SCHEMA IN /*schemaName*/('%')
/*end*/
/*if isNotEmpty(tableName) */
AND r.TABLE_NAME IN /*tableName*/('%')
/*end*/
ORDER BY r.TABLE_SCHEMA, r.TABLE_NAME, r.CONSTRAINT_NAME
