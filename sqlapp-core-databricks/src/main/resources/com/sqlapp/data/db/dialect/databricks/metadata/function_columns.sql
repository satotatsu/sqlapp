SELECT r.routine_catalog, r.routine_schema, r.routine_name,
c.column_name, c.full_data_type, c.comment AS remarks, c.ordinal_position
FROM system.information_schema.routines r
JOIN system.information_schema.routine_columns c
 ON c.specific_catalog=r.specific_catalog AND c.specific_schema=r.specific_schema AND c.specific_name=r.specific_name
WHERE r.routine_type='FUNCTION'
/*if isNotEmpty(catalogName)*/ AND r.routine_catalog IN /*catalogName*/('%') /*end*/
/*if isNotEmpty(schemaName)*/ AND r.routine_schema IN /*schemaName*/('%') /*end*/
/*if isNotEmpty(functionName)*/ AND r.routine_name IN /*functionName*/('%') /*end*/
ORDER BY r.routine_catalog, r.routine_schema, r.routine_name, c.ordinal_position
