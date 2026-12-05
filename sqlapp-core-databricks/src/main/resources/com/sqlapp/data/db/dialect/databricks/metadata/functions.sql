SELECT r.routine_catalog, r.routine_schema, r.routine_name, r.routine_definition, r.routine_body, r.data_type, r.full_data_type, r.is_deterministic, r.comment AS remarks,
p.parameter_name, p.ordinal_position, p.full_data_type AS parameter_type, p.comment AS parameter_comment
FROM system.information_schema.routines r
LEFT JOIN system.information_schema.parameters p ON p.specific_catalog=r.specific_catalog AND p.specific_schema=r.specific_schema AND p.specific_name=r.specific_name
WHERE r.routine_type='FUNCTION'
/*if isNotEmpty(catalogName)*/ AND r.routine_catalog IN /*catalogName*/('%') /*end*/
/*if isNotEmpty(schemaName)*/ AND r.routine_schema IN /*schemaName*/('%') /*end*/
/*if isNotEmpty(functionName)*/ AND r.routine_name IN /*functionName*/('%') /*end*/
ORDER BY r.routine_catalog, r.routine_schema, r.routine_name, p.ordinal_position
