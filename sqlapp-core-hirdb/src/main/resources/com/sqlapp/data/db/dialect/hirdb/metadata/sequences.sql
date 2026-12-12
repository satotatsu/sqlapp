SELECT s.* 
FROM MASTER.SQL_SEQUENCES s
WHERE 1=1
/*if isNotEmpty(schemaName) */
AND s.SEQUENCE_SCHEMA IN /*schemaName*/('%')
/*end*/
/*if isNotEmpty(sequenceName) */
AND s.SEQUENCE_NAME IN /*sequenceName*/('%')
/*end*/
ORDER BY s.SEQUENCE_SCHEMA, s.SEQUENCE_NAME
