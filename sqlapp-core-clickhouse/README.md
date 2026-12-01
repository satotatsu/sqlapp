# ClickHouse dialect

`sqlapp-core-clickhouse` targets ClickHouse **24.8 LTS and later**, Java 25.
Older servers fail explicitly. Later versions resolve to the 24.8 implementation.
The runtime dependency is `sqlapp-core` only; applications supply the ClickHouse
JDBC driver (`com.clickhouse.jdbc.ClickHouseDriver`). The Gradle plugin and Swing
application include this dialect, without bundling that driver.

## Read and recreate a database

```java
ClickHouse dialect = (ClickHouse) DialectResolver.getInstance().getDialect(connection);
Schema schema = dialect.readSchema(connection, "analytics");
List<SqlOperation> ddl = dialect.createSqlFactoryRegistry().createSql(schema, SqlType.CREATE);
```

A database maps to a sqlapp `Schema`. A null database resolves `currentDatabase()`
without switching the connection. The synthetic `ClickHouse` Catalog is only a
shared-model container, never part of SQL names. Schema/Catalog CREATE includes
child objects. System databases, session temporary tables, EPHEMERAL inputs and
materialized-view internal storage tables are omitted from supplemental metadata.
SQL UDFs are global and appear once in the `default` Schema.

Readers use set-based catalog queries. Additional tables do not cause additional
queries per table, column, index or projection. Table, view, materialized-view and
SQL UDF `definition` fields retain complete executable CREATE SQL. Embedded TTL,
engine arguments, codecs, projections and newer clauses remain authoritative.
CREATE replays that definition. Renaming or retargeting an object therefore also
requires updating its definition. Server-redacted secrets must be supplied
separately. Executable UDF configuration, privileges, dictionaries and detached
objects are outside the reader's scope.

Projections are extracted from complete table DDL, including on 24.8 without
`system.projections`. Schema IDs use escaped `table/name` components (`~0` for
`~`, `~1` for `/`); `clickhouse.name` holds the physical name. Identical projection
names on different tables remain distinct. MergeTree primary keys are physical
`clickhouse.primary_key` specifics, never relational uniqueness constraints.

## Create modeled objects

```java
Table table = new Table("events").setSchemaName("analytics");
table.setDialect(dialect);
table.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNullable(false));
Column attributes = new Column("attributes");
dialect.setDbType("Map(String, Array(Nullable(UInt64)))", null, null, attributes);
table.getColumns().add(attributes);
List<SqlOperation> ddl = dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE);
```

The default is `ENGINE = MergeTree ORDER BY tuple()`. It infers no uniqueness or
deduplication. Set the dialect before assigning native types. Native type case,
Tuple field names, Enum labels, wrappers, precision and time zones survive XML
and cloning when product/version metadata identifies the enclosing Schema.
To regenerate a previously read table from columns, deliberately clear its
`definition` and retain all required native clauses in modeled properties.

Optional table specifics contain native SQL fragments:

| Key | Meaning |
|---|---|
| `clickhouse.engine` | Engine expression, e.g. `ReplacingMergeTree(version)` |
| `clickhouse.order_by` | Sorting expression |
| `clickhouse.partition_by` | Partition expression |
| `clickhouse.primary_key` | Non-unique sparse primary key expression |
| `clickhouse.sample_by` | Sampling expression |
| `clickhouse.ttl` | TTL expression |
| `clickhouse.settings` | Engine settings SQL |

Skipping indexes support inline CREATE and independent CREATE/DROP. Use
`Index.statement` for the expression, `clickhouse.type` for the index type and
optional positive `clickhouse.granularity` (default 1). Projection CREATE/DROP uses
the associated table and SELECT `statement`, or a complete `definition`.
Existing data parts are not automatically MATERIALIZEd after index changes.

## SQL operations and value transfer

Factories support database CREATE/DROP, table CREATE/DROP/TRUNCATE, Memory
temporary tables, SELECT including LIMIT/OFFSET, INSERT, scalar INSERT_ROWS,
view/materialized-view/SQL-function CREATE/DROP, comments and ordinary OPTIMIZE.
ALTER differences handle column ADD/DROP/RENAME/MODIFY/order, default/formula
removal, CHECK constraints, skipping-index DROP/ADD, comments and table renaming.
Unknown physical changes, codec/generation-kind changes and changes to complete
DDL fail explicitly. DDL and multi-operation ALTER are not transactional.

UPDATE/DELETE emit MergeTree mutations with `mutations_sync = 2`. The caller must
supply logical key predicates; physical sorting keys do not imply uniqueness.
Updating known sorting/partition columns fails. These operations do not provide
transactional rollback or relational affected-row guarantees.

`BulkInsertResolver` discovers the JDBC batch provider. It excludes
ALIAS/MATERIALIZED columns, honors batch size/timeouts and propagates failures.
It requires auto-commit and rejects unsupported bulk options; earlier batches
may remain committed after failure. The generic JDBC_BATCH path is also supported.

Use the dialect's JDBC read projection (`Options.jdbcRead`; automatically enabled
by `JdbcDynamicRowIteratorHandler`) and configure manually created `JdbcHandler`
instances with `setDialect(dialect)`. String/FixedString columns use hexadecimal
transport and map to VARBINARY/byte[] to preserve invalid UTF-8 and padding.
Exact integer/Decimal parameters are text cast to their declared types;
timestamps use UTC instants and retain DateTime64 nanoseconds across JVM zones.
Authored VARCHAR still generates native String.

Complex OTHER values, including Array/Tuple/Map, Variant/Dynamic tags and aggregate
states, use a native-type-tagged single-value RowBinary envelope. The portable
text form starts with `sqlapp-clickhouse-rowbinary-v1:`. Binding validates the
native type before using a server-side RowBinary reader. Arbitrary byte[] without
that header are rejected. Raw Java collection values require the runtime JDBC
0.9.8 public RowBinary writer API. The dialect has no compile dependency on it.
Type changes require an explicit conversion. Aggregate-state compatibility across
arbitrary server versions is not guaranteed by a matching type name.

INSERT uses SELECT for native complex values to preserve type tags. Multi-row
VALUES inference can change Variant tags, so INSERT_ROWS with writable OTHER
columns fails with guidance to use INSERT or BulkInsertResolver. SQL literals
support exact numbers, binary strings, UUID, temporal values, Array/Tuple/Map and
typed native envelopes; untyped ambiguous Variant/Dynamic/aggregate literals fail.

Differences from DuckDB are deliberate:

- No relational PRIMARY KEY/UNIQUE/FOREIGN KEY, identity or sequence emulation.
- No general bulk MERGE/UPSERT or atomic SCD2 snapshot. Incremental models support
  logical-key upserts by staged table replacement. Model execution publishes
  independently; ReplacingMergeTree does not supply immediate transactional semantics.
- No DDL rollback, repeatable-read snapshot, automatic FINAL/DEDUPLICATE, cluster
  DDL or application server-setting changes.

Shared API additions are backward-compatible `Dialect.normalizeDataTypeName`
and default-false `JdbcTypeHandler.supportsOtherJdbcBinding` hooks. The parent
Dialect takes precedence when an object is attached; detached clones retain their
own Dialect. Existing configuration and Schema XML formats remain unchanged.

## Migration models

The common `executeMigrationModels` task/command discovers the ClickHouse model
executor through SPI. The runtime module still depends only on core. Its opt-in
integration tests additionally depend on command to exercise the actual YAML path,
and on HSQLDB to verify publication into a different engine.

VIEW, TABLE and INCREMENTAL models support shared dependency planning, parameters, inline
fixture unit tests, data tests, declared output types/logical keys and modified
model selection. Atomic databases and auto-commit are required. Each model is
built under a random stage name, validated and published independently using
EXCHANGE (existing target) or RENAME (new target). Complete SELECT results are
staged once. Declared types reject lossy casts, overflow, excess length, NULL and
duplicate logical keys before replacing an existing output. Model keys are not
native uniqueness constraints. Missing named databases are created as Atomic.
Declared character columns require valid UTF-8; binary columns retain arbitrary bytes.
The generated target mapping decodes declared character columns as UTF-8 when
copying to another engine. Nontransactional ClickHouse sources are read without
an outer transaction; cross-query snapshot consistency is not promised.

Incremental models stage a validated delta, retain old rows whose keys are absent
from it, add the delta and publish the complete replacement atomically with its
lineage comment. Composite keys and retrying the same delta are supported. The
old rows and schema are checked too; a missing/changed lineage requires fullRefresh
before any selected publication. Empty deltas retain old rows; fullRefresh can
publish an empty table. Native structure copying preserves indexes, projections
and physical design during incremental runs. This rewrites the complete table,
requiring full-table storage/I/O rather than providing an in-place mutation.
Specialized MergeTree engines are rejected. TABLE/fullRefresh recreate complete
output schemas from the model and do not retain manually added physical design.
Typed parameter encoding is shared by materialization and model unit tests,
preserving Decimal/256-bit integer precision, floating types and binary bytes.

There is no run-wide transaction, rollback or shared source snapshot. Earlier
publications survive a later failure. Command errors and results state this;
SUCCESS models remain published, failed/skipped models are reported separately.
Data tests run after building, so failure leaves published outputs in place.
Successful state and target-mapping artifacts are not advanced on failure. Retry
rebuilds selected outputs rather than resuming within a query. Keep state scoped
to the same engine/database and coordinate concurrent writers/runs externally.
DDL/network uncertainty can require inspection; cleanup failures are propagated.

Direct file sources, TABLE/VIEW kind changes and the full
transactional migration pipeline remain unsupported and fail before publication.
The executor API adds default transaction/preflight/parameter hooks; existing executors keep
their transactional behavior. Runner results add a transaction-mode component,
preserving the existing three-argument constructor. YAML and state formats are
unchanged. See [the common guide](../docs/gradle-plugin/migration-models.md).

## Verification

Regular tests require neither server nor ClickHouse JDBC driver:

```text
gradlew :sqlapp-core-clickhouse:test
```

External tests are separate from `test`/`check`. After explicitly authorizing a
disposable server and test-database creation/deletion, set
`SQLAPP_CLICKHOUSE_TEST_URL`, optionally `SQLAPP_CLICKHOUSE_TEST_USER` and
`SQLAPP_CLICKHOUSE_TEST_PASSWORD`, and run:

```text
gradlew :sqlapp-core-clickhouse:integrationTest -PclickhouseAllowDdl=true
```

The task supplies JDBC 0.9.8 only on its test runtime classpath. It creates and
drops random `sqlapp_test_*` databases. Never target production. Optional
`SQLAPP_CLICKHOUSE_TARGET_TEST_URL` enables cross-server native-value transfer.
`integrationTestClasses` only compiles tests. Experimental Variant/Dynamic settings
are confined to test connections; the dialect does not enable them for applications.

Verified servers: **24.8.14.39** and **25.8.33.6**, using JDBC **0.9.8**. Tests cover
metadata/XML/DDL recreation, bounded metadata query counts, physical design and
ALTER, synchronous mutations, streaming and portable-text transfers, generic and
native batch paths, invalid UTF-8, large numeric boundaries, nanoseconds, native
tags and sum aggregate states. Cross-version transfer was tested in both directions.
Model tests also cover TABLE/VIEW replacement, incremental composite-key updates,
lineage/full refresh, retained physical design, fixtures, exact typed parameters,
partial failures and declared text/decimal publication into embedded HSQLDB.
Retaining other newer type expressions does not claim those values were tested.

## References

- [Atomic EXCHANGE of tables and views](https://clickhouse.com/docs/sql-reference/statements/exchange)

- [ClickHouse system.tables](https://clickhouse.com/docs/operations/system-tables/tables)
- [ClickHouse system.columns](https://clickhouse.com/docs/operations/system-tables/columns)
- [ClickHouse JDBC driver](https://clickhouse.com/docs/integrations/language-clients/java/jdbc)
- [24.8 catalog implementation](https://github.com/ClickHouse/ClickHouse/tree/v24.8.14.39-lts/src/Storages/System)
