# SQLite data type regression checks

Native INTEGER now resolves to the shared 64-bit BIGINT model instead of
competing with the portable TINYINT/SMALLINT/INT registrations. Portable integer
models still retain their explicit logical types and generate INTEGER. Metadata
and generated-query bindings can now report BIGINT where INT was previously
selected; saved Schema models are not automatically rewritten.

Native DOUBLE, DOUBLE PRECISION and FLOAT aliases resolve to DOUBLE and emit
REAL. The shared DOUBLE model also emits REAL with a retained source DOUBLE or
DOUBLE PRECISION name. These changes do not alter method signatures, configuration
formats, dependency versions, resolver boundaries or metadata queries.

`SqliteDataTypeMatrixTest` verifies resolution and public CREATE TABLE generation
across resolver selections 3.15, 3.37 and 3.53. Generated ordinary and STRICT table
DDL is executed with the bundled SQLite JDBC engine in memory; these executions
do not constitute live testing of older engine versions.

`SqliteDataTypeMetadataTest` covers both legacy and modern column-reader paths,
Long.MIN_VALUE/Long.MAX_VALUE and values beyond 8/32-bit ranges through the sqlapp
JDBC type handler. It also checks SQLite's affinity precedence (including
FLOATING POINT's INTEGER affinity), BLOB and NUMERIC fallback, and retention of
original declarations. Existing STRICT ANY tests continue to cover dynamic
values separately.

## Validation

Run with Java 25 and the repository Gradle Wrapper:

```powershell
.\gradlew.bat :sqlapp-core-sqlite:test --tests '*SqliteDataType*Test' --tests '*SqliteExplainBuilderTest' --console=plain
.\gradlew.bat :sqlapp-core-sqlite:test --console=plain
.\gradlew.bat :sqlapp-gradle-plugin:test --tests '*ExportSqliteSchemaXmlTaskTest' --tests '*BulkMigrationFacadeIntegrationTest' --console=plain
```

Tests use in-memory or temporary local SQLite databases. No external or
production databases were accessed, and no tracked generated files were
intentionally changed.

On 2026-11-01, all 827 SQLite module tests and all nine selected Gradle-plugin
integration/export tests passed, with no failures or skipped tests. The new
SQLite matrix and metadata tests account for 16 cases. The existing generated-key
binding test now expects BIGINT for its native SQLite INT column.

References: [SQLite storage classes and affinity](https://www.sqlite.org/datatype3.html),
[STRICT tables](https://www.sqlite.org/stricttables.html).

## sqlapp Transform

SQLite **3.37 and later** supports VIEW, TABLE and INCREMENTAL through the
standard [model commands and Gradle tasks](../docs/gradle-plugin/migration-models.md).
The feature uses the existing JDBC dependency and is tested with its bundled
SQLite 3.53.1 engine. Older SQLite Dialects and their metadata/SQL behavior are
unchanged; this feature checks the connected engine before changing outputs.

The common case needs only a model query over an existing source table:

```yaml
models:
  - name: staged
    materialized: table
    query: SELECT ID, AMOUNT FROM EVENTS
```

Outputs live in main (omit the schema or specify main). Default table sources
also use main; explicitly qualified attached sources can be read. Files must be
loaded into a source table first. VIEW queries must be parameter-free. Each query
must be a single SELECT, WITH or VALUES statement with nonempty, unique labels;
use plain output aliases rather than labels containing surrounding identifier
quotes. Names follow SQLite's ASCII identifier folding. Temporary relations do
not shadow generated main-qualified output or default source references.

### Values and schema

SQLite has dynamic storage classes. Inferred outputs use STRICT ANY columns,
preserving each value's native integer, real, text, blob or null class, including
numeric-looking text, trailing spaces and binary zero bytes. Empty initial
results do not guess a later column type. Query labels are described without
binding/consuming values; the query executes once into a session-local STRICT
ANY stage. SQL template parameters, including streams, are bound only there.

Declared columns support BOOLEAN, TINYINT, SMALLINT, INT, BIGINT, DOUBLE,
VARCHAR/NVARCHAR, CLOB/NCLOB, VARBINARY/BLOB and ANY_DATA. Native declarations use
INTEGER, REAL, TEXT, BLOB or ANY, with Schema-modeled constraints. Input storage
classes, integer/boolean ranges, nullability and declared character/blob lengths
are checked before publication. Strings are not silently parsed as numbers;
apply an explicit CAST in the model query when that conversion is intended.
DOUBLE accepts native real values and integer inputs within the exact integer
range of binary64 (plus/minus 2^53). Floating-point keys and real-valued ANY keys
are rejected. Composite and keys-only incremental primary keys are supported;
null or duplicate incoming keys fail before changing target rows.
Length options apply only to text and blobs; other lengths and all scale options
are rejected rather than ignored.

DECIMAL/NUMERIC, fixed-width CHAR/BINARY, REAL (the portable single-precision
type), date/time, timezone and other specialized declared types are currently
rejected. Use an explicit supported projection, such as scaled integers or text
for exact decimal values and ISO text for temporal values. SQLite length(TEXT)
stops at NUL, so bounded text containing NUL is rejected rather than accepting an
unchecked suffix. ANY and unbounded TEXT preserve embedded NULs.

### Publication and ownership

The Runner owns one transaction covering DDL, model rows, ownership, incremental
lineage and data tests. Failure rolls everything back; the executor never
commits. Compatible tables retain their identity, ordinary/unique indexes and
dependent views. AUTO and DELETE refill existing tables with DELETE/INSERT;
incremental models use INSERT ON CONFLICT DO UPDATE (or DO NOTHING for keys-only
outputs). Managed views are dropped/recreated inside the transaction.

An ownership token is retained in each object's CREATE definition. The reserved
main table `_sqlapp_transform_state` records its exact persisted definition,
column/key contract and lineage. Unmanaged, removed, renamed, kind-changed or
structurally changed outputs are rejected. New triggers (including TEMP
triggers) and incoming/outgoing foreign keys are rejected. Full refresh replaces
rows and lineage; it never silently changes columns or keys. A changed lineage
requires full refresh. Do not edit ownership metadata or CREATE markers.
An existing managed TABLE with the same declared columns and keys can be adopted
as INCREMENTAL by an explicit full refresh that establishes its lineage.

The run takes SQLite's database writer lock before evaluating model queries.
Concurrent writers and stale snapshot upgrades may fail with SQLITE_BUSY; the
caller can retry a completely rolled-back run. The existing connection busy
timeout is retained. Explicit TRUNCATE and custom Transform lock timeouts are
rejected. A writable connection with query_only=OFF and
ignore_check_constraints=OFF is required; settings are not changed automatically.
Direct executor callers must validate models, turn auto-commit off, call
beginRun for each run, then commit or roll back. Empty selections create no
ownership table. No database transaction ID or outcome-query API is provided;
reconcile output and lineage if the shared Runner reports an uncertain commit
or unacknowledged rollback. Other side effects of user functions follow SQLite
and the function's own semantics.

### Transform verification

```shell
./gradlew :sqlapp-core-sqlite:test --tests '*SqliteMigrationModelExecutorTest'
./gradlew :sqlapp-core-sqlite:test
./gradlew :sqlapp-command:test --tests '*SqliteMigrationModelsTest'
./gradlew :sqlapp-command:test --tests '*migration.model.*Test' --tests '*RunMigrationPipeline*Test'
./gradlew :sqlapp-gradle-plugin:test --tests '*MigrationModelReplacementTaskTest'
```

Tests use new in-memory databases and temporary files only. They cover native
publication/rollback, preserved dependencies/indexes, incremental lineage,
mixed storage classes, ranges/lengths, parameters/streams, one-time evaluation,
catalog query counts, ownership/capability gates, writer contention and the
YAML/Runner entry point. No external or existing database files are accessed.
See [STRICT ANY](https://www.sqlite.org/stricttables.html),
[UPSERT](https://www.sqlite.org/lang_upsert.html) and
[transactions](https://www.sqlite.org/lang_transaction.html) for SQLite semantics.

Verified on 2026-12-13 with SQLite 3.53.1: all 878 SQLite module tests passed,
including 22 Transform executor tests. The broader Transform/Pipeline command
checks passed 88 tests (including 5 SQLite command tests with populated/empty
unit-test fixtures); 11 optional PostgreSQL integration tests were skipped.
The selected Gradle task test, SQLite assembly, translation validation and six
site-script tests also passed. No older SQLite binary was executed; version-gate
and resolver boundary assertions are separate from native execution evidence.
