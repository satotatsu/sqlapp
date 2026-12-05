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

Array, Map and named Tuple types also populate the shared Column.typeStructure:
Array maps to LIST, Map to MAP, and named Tuple to ordered STRUCT fields. The
SQL builder can generate these types from structure alone when dataTypeName is
omitted. Use OTHER and nullable=false for complex columns. Native scalar leaves
retain exact expressions, including Nullable/LowCardinality wrappers, Enum labels,
Decimal precision and time zones. Positional Tuple, Nested, Variant, Dynamic and
aggregate types retain their native expression without inventing field names or
union tags. TypeStructure is supplemental metadata; keep dataTypeName for existing
JDBC/RowBinary value transport. No codec or cross-vendor conversion is added.

When both representations are supplied, they must agree; concrete scalar dataType
and legacy arrayDimension conflicts fail too. Fixed ARRAY, named UNION and explicit
field nullability have no direct structural mapping and fail generation. Express
nullable tuple members as native Nullable scalar leaves. Existing complete table
definitions remain authoritative: clear definition before regenerating from edited
columns. Metadata XML and clones retain the structure, without extra catalog queries.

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

Standalone Index ALTER also accepts an original/target Schema difference for
expression or modeled-column changes, clickhouse.type, clickhouse.granularity and
the index name. It validates the replacement before returning DROP INDEX followed
by ADD INDEX on the same table. Clear statement before editing modeled columns;
ordering, prefix lengths, NULL ordering, INCLUDE and WITH options on those columns
are rejected. Table/schema moves, other properties and complete
definitions require explicit native SQL. The two operations are not transactional:
an ADD failure can leave the index absent, while base-table rows remain. Existing
parts are not automatically MATERIALIZEd. Read the table metadata again after
applying the change so its authoritative complete CREATE definition stays current.

Projection ALTER accepts a difference between two modeled projections when only
the SELECT `statement` or physical name changes. A read projection uses
`clickhouse.name` as its physical name; changing only its scoped metadata ID does
not rename that object. Authored projections without that specific use `name`.
It validates the replacement, including a nonblank SELECT, before returning a
DROP of the original physical name followed by ADD of the replacement on the same table.
This rebuild is not atomic: an ADD failure can leave the projection absent, while
base-table rows remain. Existing parts are not automatically MATERIALIZEd. Table
moves, other properties and complete `definition` changes require explicit
native SQL. A read projection's table CREATE definition remains authoritative;
read the schema again after applying projection changes before recreating tables.

## SQL operations and value transfer

Factories support database CREATE/DROP, table CREATE/DROP/TRUNCATE, Memory
temporary tables, SELECT including LIMIT/OFFSET, INSERT, typed INSERT_ROWS,
view/materialized-view/SQL-function CREATE/DROP, comments and ordinary OPTIMIZE.

SQL UDF ALTER accepts differences in the modeled lambda body in Function.statement
and its ordered name-only arguments. Arguments may be added, removed, renamed or
reordered, including an empty argument list. It emits one CREATE OR REPLACE FUNCTION
with the target argument list and unqualified global name. Explicit ALTER and
state-based Function/Schema differences use the same generator, including changes
to argument order alone. Unchanged functions/schemas return an empty list.
Routine argument differences use name-based additions/deletions, independently of
table-column rename inference, so removing and renaming arguments together remains
valid for signature replacement.
Empty bodies and blank/duplicate argument names fail before SQL is returned.
Argument type/default/direction/nullability/readonly options and other nondefault
argument properties are rejected by modeled CREATE and ALTER rather than omitted.
Function renames, schema moves, complete definitions and other function properties
remain unsupported; executable UDF configuration is outside
this operation. Replacement is DDL, without transaction rollback or a lock over
dependent queries. The dialect does not analyze dependencies or rebuild data that
was previously computed using the function.

Read functions retain authoritative complete CREATE definitions. To compare them
as modeled SQL UDFs, explicitly supply the existing lambda arguments/body and clear
definition on both snapshots. Reread metadata after execution before recreating
objects from their complete definitions.

View and materialized-view comments support SET_COMMENT and comment-only ALTER
differences, including the default Modified-state route used by Schema diffs.
Null remarks clear the comment. SQL generation uses ALTER TABLE ... MODIFY COMMENT
without replaying complete CREATE definitions or replacing view UUIDs. Definitions,
SELECT bodies, security settings, columns, renames and schema moves cannot change
in that ALTER plan. Read metadata again afterwards to refresh the authoritative
complete CREATE definition before recreating the object. Comment changes are DDL
and do not provide transactional rollback.

CREATE_TEMPORARY and TRUNCATE_TEMPORARY use the same optional
TableOptions.temporaryTableNamePrefix/temporaryTableNameSuffix functions, without
a database qualifier or modification of the original Table model. Truncation emits
TRUNCATE TEMPORARY TABLE, so a missing session table fails instead of truncating a
same-name permanent table. The application must retain the same server session
for creation, use and truncation; JDBC connections alone do not imply an HTTP
session. JDBC 0.9.8 was tested with a unique session_id in custom_http_params for
each serial workflow. The dialect does not configure sessions automatically.

ALTER differences handle column ADD/DROP/RENAME/MODIFY/order, default/formula
removal, CHECK constraints, skipping-index DROP/ADD, comments and table renaming.
Column MODIFY includes Array/Map/named Tuple typeStructure changes, using the same
type renderer and consistency checks as CREATE. Update or clear dataTypeName when
editing the structure. To compare read tables deliberately as modeled columns,
clear their complete definition on both comparison snapshots. Conversion follows
ClickHouse ALTER rules; SQL generation does not verify that every conversion is
lossless. Each emitted ALTER is independent.
Unknown physical changes, codec/generation-kind changes and changes to complete
DDL fail explicitly. DDL and multi-operation ALTER are not transactional.

registry.createSql(beforeSchema.diff(afterSchema,
new DefaultSchemaEqualsHandler())) composes supported table changes (including
their indexes), view/materialized-view comments, SQL UDF argument/body changes and independent Projection changes.
Schema ALTER also works with an explicit SqlType.ALTER. Index and Projection
Modified-state differences route to their existing ALTER factories. All child SQL
is generated and validated before the operation list is returned; an unsupported
child rejects the whole generation request. Execution remains a sequence of
independent DDL statements, with no rollback of earlier successful statements.

Schema differences also create and drop tables, normal/materialized views, SQL
UDFs and Projections within an existing database. For plans containing additions
or deletions, static dependencies in both supplied snapshots determine the order:
dependencies before CREATE/ALTER, dependents before DROP. A table removal generates
DROP TABLE, deleting its data when executed. The planner never adds implicit
cascading deletions. A retained dependent, missing reference, cycle, duplicate
physical identity or mismatched complete CREATE identity rejects the entire plan.
Dropping a Projection before changing its table, or adding it after a column ADD,
is supported. Complete table definitions with matching embedded Projections do
not generate duplicate ADD PROJECTION operations.

```java
Schema target = before.clone();
target.getViews().add(new View("event_ids")
    .setStatement("SELECT id FROM events"));
List<SqlOperation> operations = dialect.createSqlFactoryRegistry()
    .createSql(before.diff(target, new DefaultSchemaEqualsHandler()));
```

Supply complete, consistent before/after snapshots for the managed database and
keep database engine/settings metadata when clearing child collections. Static
FROM/JOIN references (including comma lists), table-valued IN references, modeled
Projection ownership, MV TO targets and calls to SQL UDFs included in either
snapshot are analyzed. Static unqualified references in modeled CREATE/ALTER SQL
are qualified with the supplied database, without changing the Schema objects.
Authoritative complete DDL is never rewritten and must explicitly qualify its
relation identities and references. Lifecycle plans require decorateSchemaName=true;
unresolved or other-database relations fail. Other function names are treated as
pre-existing built-ins/external functions. SQL UDFs are global and readers expose
them in default: explicitly include the managed UDFs when composing a snapshot
for another database. Dependencies outside the supplied snapshots are not checked.

Nonrecursive relational CTEs support one WITH block containing name AS (SELECT ...)
declarations. Later declarations and the main SELECT may reference earlier CTEs.
Scalar WITH expressions (expression AS name), including constants, casts and
aggregates, may be mixed with these CTE declarations. Calls to managed SQL UDFs
inside scalar expressions retain their dependency edges. Scalar aliases remain
value names; using one as a relation or callable (including an IN operand that
would otherwise be parsed as a table reference) is rejected. Lambda expressions
and scalar subqueries remain unsupported.
WITH names remain local; only physical references receive database qualification.
Use explicitly qualified physical relations when a name conflicts with the current
or a later CTE. Quoted names and CTE names that shadow physical relations are supported.
Complete native DDL keeps its original CTE text and still requires qualified physical
references. Each block is limited to 256 declarations. Recursive/self/forward
references, nested/multiple WITH blocks, explicit CTE
column lists and set operations in CTE queries are rejected.

This is conservative dependency analysis, not a complete ClickHouse SQL parser.
Lifecycle plans reject other subqueries, table functions, string-based
dictionary/join lookups, refresh/scheduler dependencies, dynamic parameters,
dollar-quoted text, ON CLUSTER,
temporary tables, CREATE TABLE AS and engines other than Memory/MergeTree-family
engines. Functional IN expressions with nonliteral operands are rejected; literal
IN lists are supported. Identifier quoting, escaped quotes, literals and comments
are kept distinct. SQL and dependency nesting are limited to 256 levels. These
restrictions apply to unchanged objects too when analyzing lifecycle snapshots.

Database properties/renames, table renames/moves, object-kind replacements,
rewiring a retained dependent while deleting its old dependency, and simultaneous
modification of a table and its existing Projection still require separate
reviewed plans. There is no server catalog recheck, DDL lock, cluster coordination
or transactional rollback; callers must coordinate concurrent/external changes.
Unchanged objects generate no SQL. When editing
read tables as modeled objects, clear their complete definitions on both snapshots
and reread metadata after execution to refresh the authoritative CREATE definitions.
Schema clones preserve their source Dialect before validating copied columns, so
native scalar names and type classifications remain stable during this workflow.

UPDATE/DELETE emit MergeTree mutations with `mutations_sync = 2`. The caller must
supply logical key predicates; physical sorting keys do not imply uniqueness.
Tables without a usable logical key fail SQL generation with
`MissingWhereClauseKeyException`, including tables read from ClickHouse metadata.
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

INSERT uses SELECT for native complex values to preserve type tags. INSERT_ROWS
supports bounded row groups through the shared SELECT/UNION ALL expansion, with
the same column-aware RowBinary readers and binders. This avoids VALUES type
inference and retains Variant/Dynamic tags, aggregate states and nested bytes.
ClickHouse literal SELECTs require no dummy FROM table. Generated columns and
explicitly excluded columns are omitted. Every writable OTHER column must retain
its exact native dataTypeName; typeStructure alone is not a row-value codec.
An override that renders VALUES for native OTHER columns is rejected. Empty row
groups and tables without writable columns fail explicitly. Use createSqlNodes
and JdbcHandler with setDialect rather than executing the unevaluated template.
Large data sets should use BulkInsertResolver: INSERT_ROWS builds one statement,
without automatic chunking, retries or additional transaction guarantees.
SQL literals
support exact numbers, binary strings, UUID, temporal values, Array/Tuple/Map and
typed native envelopes; untyped ambiguous Variant/Dynamic/aggregate literals fail.
BigDecimal and BigInteger literals are cast from strings (decimals use plain
notation), including nested values, to avoid floating-point literal rounding.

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

Model dependencies come only from explicit `/*$ref('model')*/placeholder`
references. Model execution does not use the Schema-difference SQL dependency
parser described above: lambdas, scalar subqueries and nested or recursive CTEs
are passed to ClickHouse after reference/template resolution, subject to the
server's SQL support. Their use alone does not trigger that parser's restrictions.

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
Before publication, the target UUID and DDL fingerprint must still match the
snapshot taken before the build. Stage UUIDs are recorded immediately after each
successful CREATE. Publication verifies the resulting UUID ownership, and cleanup
only drops stages whose UUID matches the expected object. These per-DDL catalog
checks protect ownership; metadata readers retain their set-based query behavior.

Targets with dependent materialized views or row policies cannot be published by
the model executor. The complete selected model set is checked before any output
changes, and each target is checked again immediately before publication. Queries
are batched for the requested database/table pairs; unrelated names or policies in
another schema do not block a build. Policies are not removed and dependent views
are not rebound to another UUID. Review and resolve such targets explicitly before
using automatic model publication. The late recheck is an optimistic guard, not
a writer lock or a source snapshot.

An EXCHANGE/RENAME exception, including a lost response after success, skips all
stage cleanup. ClickHouseModelPublicationException.details() exposes the target,
original target UUID, replacement UUID, publishing-stage name and retained or
unverified stage names/UUIDs. Runner and pipeline failure messages carry this safe
evidence without SELECT text, row values or raw driver messages. The original JDBC
cause remains available to direct Java callers for diagnostics.

| State | Meaning |
| --- | --- |
| UNCERTAIN | Publication was attempted but ownership was not confirmed; inspect both names before retry or cleanup. |
| PUBLISHED_CLEANUP_FAILED | New output was confirmed; some cleanup failed or a stage UUID changed. |
| NOT_PUBLISHED_RETAINED | Publication was not attempted; a failed build left a stage that could not safely be removed. |

replacementUuid/publishingStage are null before any publication attempt.
createdUuid identifies the object originally staged, not necessarily the object
currently under that name after EXCHANGE. Compare live UUIDs with originalTargetUuid
and replacementUuid. observedUuid is only a cleanup-time observation; a name can
already be absent after an unacknowledged RENAME or DROP. Retained stages from an
earlier failure are not deleted by a fresh run. Incremental retries still merge by
logical key, without a whole-run rollback. UUID/DDL checks are optimistic and do not
lock writers or provide a data snapshot: coordinate concurrent writers/runs.
An abrupt process exit may precede result-file persistence; inspect the native
catalog and remaining _sqlapp_model_ objects manually. There is no automatic recovery.

Direct file sources, TABLE/VIEW kind changes and the full
transactional migration pipeline remain unsupported and fail before publication.
The executor API adds default transaction/preflight/parameter hooks; existing executors keep
their transactional behavior. Runner results add a transaction-mode component,
preserving the existing three-argument constructor. YAML and state formats are
unchanged. See [the common guide](../docs/gradle-plugin/migration-models.md).

## Migration pipeline

The shared runMigrationPipeline command supports ClickHouse with the same pipeline
YAML and approval fingerprint. LOAD defaults to initial copies into empty input tables;
its existing bulk executor uses file progress checkpoints without automatic
chunk resume or retries. Duplicate-preserving verification uses per-query reads,
without a target transaction or shared snapshot. Failed batches may remain. A
retry refuses occupied targets: inspect the transfer outcome and explicitly restore
all affected inputs to the intended empty state. Successful LOAD steps can be
carried over on resume. Cross-product CREATE_MISSING converts a copy of source
tables and retains original/candidate XML plus structured CHMIG diagnostics.
Non-null primary keys become sorting columns; uniqueness and referential integrity
are not emulated. Nullable primary keys fall back to tuple(), identity attributes
are removed while existing values are copied, and index/partition conversion is
optional and explicit. Ordinary CREATE remains strict. See
[ClickHouse transfer settings](../docs/gradle-plugin/direct-transfer.md#clickhouse-migration-conversion).
Transactional STAGED_REPLACE and incremental LOAD are rejected
before execution. Incremental models themselves remain supported.

For repeatable LOAD refreshes, use targetPreparation: TABLE_REPLACE with
schemaMode: REQUIRE_EXISTING and verify: true. Existing plain MergeTree tables in
one Atomic database are cloned with their indexes/projections. All stages are
copied and verified through the shared transfer service before individual EXCHANGE
operations. Dependent materialized views and row policies are rejected. UUID/DDL
checks guard drift and UUID checks guard cleanup; coordinate external writers.
Publication is per table, without a whole-job rollback. publication-state.json
records transitions and UUIDs before/after publication. Inspect both names after
PUBLISHING/UNCERTAIN. Failed stages/old rows remain for manual inspection; pipeline
resume does not delete them. A fresh review can retry without emptying the finals.
The shared TablePublicationProvider SPI keeps native catalog/DDL in this module;
Review/Outcome retain old constructors and add optional publication evidence.
Java record-pattern consumers must account for their additional component.

Models publish independently; failed builds/data tests stop PUBLISH but retain
published engine outputs. The pipeline links models-result.json with per-model
statuses and transaction mode. A failed model step is rebuilt on resume; successful
unchanged models and tests are carried together when only PUBLISH failed. Use
idempotent incremental SQL and inspect uncertain DDL/network outcomes before retry.
External changes to engine tables are not detected. Publishing to a transactional
target retains that target's existing staged-replacement guarantees, without a
transaction over the complete pipeline.

ClickHouse declares its native Schema reader authoritative for transfer target
metadata because JDBC 0.9.8 does not supply the required JDBC metadata listings.
The shared supportsJdbcTableMetadata hook defaults to true for existing dialects.
No production driver dependency or YAML format change is introduced.

## Verification

Regular tests require neither server nor ClickHouse JDBC driver:

```text
gradlew :sqlapp-core-clickhouse:test
```

Real-engine tests live in `sqlapp-core-dialect-test/src/dockerTest` and use
Testcontainers. They are separate from normal `test`, `check` and `build` tasks.
After authorizing disposable Docker servers and test-database creation/deletion:

```text
gradlew :sqlapp-core-dialect-test:clickhouseCompatibilityTest
```

This runs fixed **24.8.14.39** and **25.8.33.6** images. To select one baseline,
use `clickhouse248CompatibilityTest` or `clickhouse258CompatibilityTest` in that
module. Each baseline also tests native transfer to the other version, starting
its peer automatically. Containers are stopped after each test class, including
on failure. Tests verify that no random `sqlapp_test_*` databases remain before
stopping their servers. No external JDBC URLs, credentials or host volumes are used.
The former module-local integrationTest task and connection environment variables
have been replaced by these tasks.

The common Docker module supplies JDBC 0.9.8 on its Docker-test runtime classpath.
`compileDockerTestJava` compiles the tests without starting Docker. Experimental
Variant/Dynamic settings are confined to test connections; the dialect does not
enable them for applications. See [Docker test operation](../sqlapp-core-dialect-test/README.md).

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
