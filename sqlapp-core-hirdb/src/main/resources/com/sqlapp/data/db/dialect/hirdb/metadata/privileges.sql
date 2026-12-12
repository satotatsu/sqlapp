SELECT * FROM MASTER.SQL_TABLE_PRIVILEGES
WHERE 1=1
/*if isNotEmpty(schemaName) */
AND TABLE_SCHEMA IN /*schemaName*/('%')
/*end*/
/*if isNotEmpty(objectName) */
AND TABLE_NAME IN /*objectName*/('%')
/*end*/
ORDER BY TABLE_SCHEMA,TABLE_NAME,GRANTEE
