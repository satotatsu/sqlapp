SELECT name AS schema_name, engine, engine_full, comment AS remarks
FROM system.databases
WHERE name NOT IN ('system', 'information_schema', 'INFORMATION_SCHEMA')
/*if isNotEmpty(schemaName)*/
  AND name IN /*schemaName*/('%')
/*end*/
ORDER BY name
