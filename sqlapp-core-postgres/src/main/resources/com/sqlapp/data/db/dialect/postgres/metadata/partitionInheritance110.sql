SELECT
    n.nspname AS schema_name
  , c.relname AS table_name
  , 'COLUMN' AS object_type
  , a.attname AS object_name
  , a.attislocal AS is_local
  , a.attinhcount AS inherit_count
  , (a.attnotnull AND NOT coalesce(pa.attnotnull, false)) AS local_not_null
  , (pg_get_expr(def.adbin, def.adrelid) IS DISTINCT FROM pg_get_expr(pdef.adbin, pdef.adrelid)) AS local_default
FROM pg_catalog.pg_class c
INNER JOIN pg_catalog.pg_namespace n
  ON (c.relnamespace = n.oid)
INNER JOIN pg_catalog.pg_inherits i
  ON (i.inhrelid = c.oid)
INNER JOIN pg_catalog.pg_attribute a
  ON (a.attrelid = c.oid
  AND a.attnum > 0
  AND NOT a.attisdropped)
LEFT OUTER JOIN pg_catalog.pg_attribute pa
  ON (pa.attrelid = i.inhparent
  AND pa.attname = a.attname
  AND NOT pa.attisdropped)
LEFT OUTER JOIN pg_catalog.pg_attrdef def
  ON (def.adrelid = a.attrelid
  AND def.adnum = a.attnum)
LEFT OUTER JOIN pg_catalog.pg_attrdef pdef
  ON (pdef.adrelid = pa.attrelid
  AND pdef.adnum = pa.attnum)
WHERE c.relispartition
  /*if isNotEmpty(schemaName)*/
  AND n.nspname IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(tableName)*/
  AND c.relname IN /*tableName*/('%')
  /*end*/
UNION ALL
SELECT
    n.nspname AS schema_name
  , c.relname AS table_name
  , 'CONSTRAINT' AS object_type
  , con.conname AS object_name
  , con.conislocal AS is_local
  , CASE WHEN con.conparentid <> 0 AND con.coninhcount = 0 THEN 1 ELSE con.coninhcount END AS inherit_count
  , false AS local_not_null
  , false AS local_default
FROM pg_catalog.pg_constraint con
INNER JOIN pg_catalog.pg_class c
  ON (con.conrelid = c.oid)
INNER JOIN pg_catalog.pg_namespace n
  ON (c.relnamespace = n.oid)
WHERE c.relispartition
  /*if isNotEmpty(schemaName)*/
  AND n.nspname IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(tableName)*/
  AND c.relname IN /*tableName*/('%')
  /*end*/
UNION ALL
SELECT
    n.nspname AS schema_name
  , c.relname AS table_name
  , 'INDEX' AS object_type
  , ci.relname AS object_name
  , false AS is_local
  , 1 AS inherit_count
  , false AS local_not_null
  , false AS local_default
FROM pg_catalog.pg_index x
INNER JOIN pg_catalog.pg_class ci
  ON (x.indexrelid = ci.oid)
INNER JOIN pg_catalog.pg_class c
  ON (x.indrelid = c.oid)
INNER JOIN pg_catalog.pg_namespace n
  ON (c.relnamespace = n.oid)
WHERE c.relispartition
  AND EXISTS (
    SELECT 1
    FROM pg_catalog.pg_inherits ii
    WHERE ii.inhrelid = x.indexrelid
  )
  /*if isNotEmpty(schemaName)*/
  AND n.nspname IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(tableName)*/
  AND c.relname IN /*tableName*/('%')
  /*end*/
