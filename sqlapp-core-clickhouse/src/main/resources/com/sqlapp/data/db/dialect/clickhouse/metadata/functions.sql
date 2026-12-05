SELECT name AS function_name, create_query
FROM system.functions
WHERE origin = 'SQLUserDefined'
/*if isNotEmpty(schemaName)*/
  AND 'default' IN /*schemaName*/('%')
/*end*/
/*if isNotEmpty(functionName)*/
  AND name IN /*functionName*/('%')
/*end*/
ORDER BY name
