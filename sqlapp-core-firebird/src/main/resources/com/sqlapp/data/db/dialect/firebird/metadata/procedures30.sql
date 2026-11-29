SELECT
P.*
FROM RDB$PROCEDURES P
WHERE COALESCE(RDB$SYSTEM_FLAG,0)=0
  /*if isNotEmpty(procedureName) */
  AND RDB$PROCEDURE_NAME IN /*procedureName*/('%')
  /*end*/
  /*if readerOptions.excludeSystemObjects */
  AND COALESCE(P.RDB$SYSTEM_FLAG,0)=0
  /*end*/
  AND P.RDB$PACKAGE_NAME IS NULL
ORDER BY RDB$PROCEDURE_NAME
