# ClickHouse dialect

`sqlapp-core-clickhouse` provides the ClickHouse **24.8 LTS baseline** for Java 25.
Later server versions resolve to this baseline; their newer syntax is retained
in native type expressions and complete CREATE definitions, rather than being
advertised as tested capabilities. Older servers fail explicitly.

The runtime dependency is `sqlapp-core` only. Applications supply the ClickHouse
JDBC driver (`com.clickhouse.jdbc.ClickHouseDriver`). The Gradle plugin and Swing
application include this dialect, but do not bundle its JDBC driver.

## Read a database

```java
ClickHouse dialect = (ClickHouse) DialectResolver.getInstance().getDialect(connection);
Schema schema = dialect.readSchema(connection, "analytics");
// A null database resolves SELECT currentDatabase(). No database is switched.
```

A ClickHouse database maps to a sqlapp `Schema`. `CatalogReader` exposes one
synthetic `ClickHouse` catalog for the shared reader tree; this is not a SQL
namespace and is never included in qualified names. System databases and
session temporary tables are excluded.

Database, table, view, materialized view, column and SQL UDF metadata use
set-based `system.*` queries. Reading more tables does not add a query per table
or column. SQL UDFs have a global namespace and are exposed once under the
`default` Schema. Executable UDF server configuration, privileges, dictionaries
and detached objects are outside this reader's scope.

Tables, views, materialized views and SQL UDFs retain complete executable
`definition` SQL. Engine arguments, sorting and partition expressions, TTLs,
skipping indexes, projections, codecs and refresh clauses embedded in that DDL
remain authoritative. Columns and table physical properties are supplemental.
EPHEMERAL inputs and materialized-view internal storage tables are omitted from
the supplemental table/column lists; the owning object's full definition keeps
them. EPHEMERAL values are not selectable and are not copied as stored data.
MergeTree primary keys are saved as `clickhouse.primary_key` specifics, never
as relational uniqueness constraints.

CREATE replays a saved definition exactly. Renaming an object or targeting a
different database requires updating its native definition too. To build a new
table from modeled columns, clear the saved definition deliberately. Stored DDL
is executable SQL; review it before executing it. Server-redacted engine secrets
cannot be reconstructed from metadata and must be supplied separately.

## Create a table

```java
Table table = new Table("events").setSchemaName("analytics");
table.setDialect(dialect);
table.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNullable(false));
table.getColumns().add(new Column("message").setDataType(DataType.VARCHAR));
List<SqlOperation> ddl = dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE);
```

The common path emits `ENGINE = MergeTree ORDER BY tuple()`. It does not infer
uniqueness or deduplication. Optional `Table.specifics` configure physical design:

| Key | Meaning |
|---|---|
| `clickhouse.engine` | Engine expression, e.g. `ReplacingMergeTree(version)` |
| `clickhouse.order_by` | Sorting expression |
| `clickhouse.partition_by` | Partition expression |
| `clickhouse.primary_key` | Non-unique sparse primary key expression |
| `clickhouse.sample_by` | Sampling expression |
| `clickhouse.ttl` | TTL expression |
| `clickhouse.settings` | Engine settings SQL |

These values are native SQL fragments, not quoted identifiers. For complex
vendor DDL, supply the entire `definition`. Native column types should be set
with the dialect before attachment, so shared scalar-name normalization cannot
change case-sensitive field names:

```java
Column value = new Column("attributes");
dialect.setDbType("Map(String, Array(Nullable(UInt64)))", null, null, value);
table.getColumns().add(value);
```

Native type expressions, Nullable and LowCardinality wrappers, Enum values,
Tuple field names, Decimal precision/scale and time zones survive Schema XML
round trips when the enclosing Schema contains its product/version metadata.
`String` and `FixedString` read as `VARBINARY`/`byte[]`, preserving arbitrary
bytes and fixed-width padding. Authored `VARCHAR` columns still generate
ClickHouse `String`. Wide integers, temporal values and collections retain
their native JDBC representation instead of passing through narrowing row
converters. Actual driver support remains necessary for newer or specialized
types; retaining a type's DDL does not promise its values can be transferred.

## SQL operations and data transfer

Supported factories include database CREATE/DROP, table CREATE/DROP/TRUNCATE,
Memory temporary tables, SELECT (including LIMIT/OFFSET application paging),
INSERT/INSERT_ROWS, SQL function CREATE/DROP, view CREATE/DROP, complete
materialized-view CREATE, table/column comments and ordinary OPTIMIZE.

Table differences support column ADD/DROP/RENAME/MODIFY and ordering, explicit
default/formula removal, CHECK constraints, comments and table renaming. Unknown
physical changes, generation-kind/codec changes and changes to complete DDL
fail instead of being silently omitted. ALTER operations are not transactional;
the caller must inspect the complete plan and handle partial execution.

`BulkInsertResolver` discovers a ClickHouse JDBC batch provider. It excludes
ALIAS/MATERIALIZED columns, binds native values, honors batch size/timeouts and
propagates batch failures. It requires auto-commit and rejects transactional or
unsupported vendor bulk options. Earlier batches may remain committed after a
later failure. This provider does not use a separate native streaming client.

SQL literals support exact integers, decimals, binary strings, UUID, dates,
timestamps, Array, Tuple and Map values. AggregateFunction states and ambiguous
Dynamic/Variant values require a separately typed transport and fail literal
generation explicitly. Compound binary-string values are subject to the JDBC
driver's native representation.

Differences from the DuckDB module are explicit:

- No relational PRIMARY KEY/UNIQUE/FOREIGN KEY, identity or sequence emulation.
  Use native physical-design specifics for MergeTree keys.
- No automatic UPDATE/DELETE/MERGE, bulk UPSERT, atomic SCD2 snapshot or migration
  model executor. ReplacingMergeTree and asynchronous mutations do not provide
  equivalent immediate transactional semantics. These operations require an
  explicit ClickHouse-specific design.
- No DDL rollback or repeatable-read snapshot guarantee. No automatic FINAL,
  DEDUPLICATE, cluster DDL or server setting changes.
- Skipping indexes and projections are retained in full DDL; independent modeled
  index/projection generation is not implemented.

The shared public API adds only the backward-compatible
`Dialect.normalizeDataTypeName(String)` hook. Its default preserves historical
normalization; ClickHouse overrides it to keep native names intact. Existing
configuration and XML formats are unchanged.

## Verification

Regular tests require no server and no ClickHouse driver:

```text
gradlew :sqlapp-core-clickhouse:test
```

They cover resolution/version rejection, native type preservation, quoting,
DDL/XML round trips, ALTER safety, literals, catalog fixtures/query counts,
batch binding and failure propagation. These tests do not establish real-server
or multi-version JDBC compatibility.

External tests are separate from `test` and `check`. After explicitly authorizing
a disposable test server, set `SQLAPP_CLICKHOUSE_TEST_URL`, optionally
`SQLAPP_CLICKHOUSE_TEST_USER` and `SQLAPP_CLICKHOUSE_TEST_PASSWORD`, then run:

```text
gradlew :sqlapp-core-clickhouse:integrationTest -PclickhouseAllowDdl=true
```

The task supplies ClickHouse JDBC 0.9.8 only on its test runtime classpath. It
creates a randomly named `sqlapp_test_*` database, tests metadata/XML/recreation
and native batch values, then drops that database. It must not target production.
`integrationTestClasses` compiles this test without connecting to a server.

The initial implementation has been verified with DB-free tests only. The
external test and a server/driver compatibility matrix remain unexecuted.

## References

- [ClickHouse system.tables](https://clickhouse.com/docs/operations/system-tables/tables)
- [ClickHouse system.columns](https://clickhouse.com/docs/operations/system-tables/columns)
- [ClickHouse JDBC driver and transaction limitations](https://clickhouse.com/docs/integrations/language-clients/java/jdbc)
- [24.8 system catalog implementation](https://github.com/ClickHouse/ClickHouse/tree/v24.8.14.39-lts/src/Storages/System)
