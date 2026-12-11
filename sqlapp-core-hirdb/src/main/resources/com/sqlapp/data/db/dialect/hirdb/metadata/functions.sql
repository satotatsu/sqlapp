SELECT r.* FROM MASTER.SQL_ROUTINES r
WHERE r.ROUTINE_TYPE = 'F' AND r.ROUTINE_ADT_NAME IS NULL
AND (r.ROUTINE_BODY IS NULL OR r.ROUTINE_BODY <> 'T')
AND (r.FUNCTION_TYPE IS NULL OR r.FUNCTION_TYPE <> 'C')
/*if isNotEmpty(schemaName) */
AND r.ROUTINE_SCHEMA IN /*schemaName*/('%')
/*end*/
/*if isNotEmpty(functionName) */
AND r.ROUTINE_NAME IN /*functionName*/('%')
/*end*/
ORDER BY r.ROUTINE_SCHEMA, r.SPECIFIC_NAME
