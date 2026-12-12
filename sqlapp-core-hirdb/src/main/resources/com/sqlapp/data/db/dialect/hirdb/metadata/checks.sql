SELECT c.TABLE_SCHEMA, c.TABLE_NAME, c.CONSTRAINT_NAME,
       c.CHK_SOURCE_LEN, c.CHK_SOURCE, c.CHECK_PEND2
FROM MASTER.SQL_CHECKS c
WHERE 1=1
/*if isNotEmpty(schemaName) */
AND c.TABLE_SCHEMA IN /*schemaName*/('%')
/*end*/
/*if isNotEmpty(tableName) */
AND c.TABLE_NAME IN /*tableName*/('%')
/*end*/
ORDER BY c.TABLE_SCHEMA, c.TABLE_NAME, c.CONSTRAINT_NAME
