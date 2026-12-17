# HSQLDB dialect

## Explicit checkpoints

For HSQLDB 2.x, generate a checkpoint of the connected database with
`dialect.createSqlFactoryRegistry().createSqlRequired(SqlType.CHECKPOINT)`.
The single returned operation is tagged `CHECKPOINT` and contains plain
`CHECKPOINT`. Catalog and Table targets are unsupported: the operation does
not switch databases or infer a database from a model name.

The factory generates SQL only. The caller owns execution, permissions,
connections and transactions. Native checkpoint semantics apply; the generator
adds no transaction, shutdown or compaction statements. Advanced variants
(`SYNC`, `DEFRAG` or a duration) are not selected automatically.
See the [HSQLDB checkpoint documentation](https://www.hsqldb.org/doc/2.0/guide/management-chapt.html).

HSQLDB CHECKPOINT commits the executing session's current transaction. Do not
execute it inside work that must remain rollbackable. It can wait for other
sessions to commit or roll back. A disposable file-database test verifies the
commit behavior with HSQLDB 2.7.4.

## sqlapp Transform

HSQLDB **2.7 and later** supports VIEW, TABLE and INCREMENTAL models through
the standard [model commands and Gradle tasks](../docs/gradle-plugin/migration-models.md).
The feature is verified with the existing embedded **2.7.4** driver. Older 2.x
Dialect resolution and metadata/SQL support are unchanged; Transform rejects
older connections before output mutation. No dependency or model YAML change
is required.

The normal configuration uses an existing source table and the engine default:

```yaml
models:
  - name: sales
    materialized: table
    query: SELECT ID, AMOUNT FROM EVENTS
```

Leave `replacement` unset (`AUTO`), or select `DELETE`. Explicit `TRUNCATE` and
custom `lockTimeout` settings are rejected. Use an auto-commit, writable
connection and an existing target schema. The normal defaults
`sql.default_collation=SQL_TEXT` and `sql.ignore_case=false` are required;
sqlapp checks these settings without changing them. File sources must be loaded
into tables first. VIEW SQL must be parameter-free; TABLE and INCREMENTAL SQL
use ordinary typed binds and comment-template conditions.

### Publication and failure boundaries

DDL commits independently, so there is **no whole-run rollback**. Existing
compatible tables retain their identity, indexes, grants and dependent views.
Each model publishes its DELETE/INSERT or native MERGE plus its lineage in one
model-owned DML transaction. Later model/data-test failure retains earlier
publications; the result reports the run as nontransactional. Bootstrap DDL can
leave an empty output or an unmarked object after a failure; inspect it rather
than assuming that no object was created.

Session-local declarations in `SESSION` freeze the query result. Metadata is
obtained without executing the SELECT; the actual query runs once during raw
stage insertion. Variable-width staging preserves long parameters before
validation, including trailing spaces and binary zero bytes. Inferred output
types follow JDBC metadata; if that metadata understates a parameter's size,
declare the output width or use an explicit CAST rather than accepting loss.
Session tables use `ON COMMIT PRESERVE ROWS`, are dropped after success or a
confirmed rollback, and disappear when the connection closes. Cleanup never
runs DDL or restores auto-commit after an unconfirmed rollback.

Tables carry a product-specific ownership comment and UUID. Incremental lineage
is stored in the reserved `_sqlapp_transform_state` table in each output schema
and is published atomically with rows. Unmanaged, renamed/moved or incompatible
outputs and altered/unmanaged state contracts are rejected. Full refresh
replaces rows, not the schema. Duplicate/NULL keys and lossy casts fail before
publication. Existing CHECK/UNIQUE constraints and ordinary indexes remain
effective; incoming/outgoing FKs, triggers, defaults, generated/identity/domain
columns, non-default column collations, read-only, TEXT and temporary targets
are rejected.

Compatible managed VIEWs use native ALTER VIEW; failed definitions retain the
previous view. Table and incremental output types currently cover common
numeric, boolean, character, binary, date/time and timezone scalar values.
LOBs, arrays, intervals and other complex values require explicit projection
to supported scalar types. Floating-point primary keys are rejected.

Callers must exclusively coordinate output writers and schema changes. This
adapter does not acquire a cross-run advisory lock, promise an input snapshot,
or expose a whole-run transaction ID/status query. A publication exception
reports COMMIT_UNCERTAIN, ROLLBACK_UNCONFIRMED or a confirmed-publication cleanup/
connection-restoration failure without including row values. Reconcile rows
and lineage before retrying an uncertain outcome.

### Verification

```shell
./gradlew :sqlapp-core-hsql:test --tests '*HsqlMigrationModelExecutorTest'
./gradlew :sqlapp-core-h2:test --tests '*MigrationModel*Test'
./gradlew :sqlapp-command:test --tests '*HsqlMigrationModelsTest' --tests '*H2MigrationModelsTest'
./gradlew :sqlapp-core:test :sqlapp-core-hsql:test :sqlapp-core-h2:test
```

These tests use newly created in-memory databases only. They cover native
materialization, dependency preservation, composite/key-only incremental merges,
precision and size loss, long parameters, ownership, capability gates, bounded
catalog query counts, publication failures and YAML/Runner behavior. No external
or production database is used.

Verified with HSQLDB 2.7.4: all 236 HSQL module tests, including 17 Transform
tests, passed without exclusions. The previously excluded routine migration test,
`mutualFunctionsAndViewCyclesMigrateAndRecoverUsingFailClosedBodies`, also passed.
Its delay came from repeated linear duplicate lookups while bulk-loading column
privileges: even a new HSQLDB database exposes 1,002 system-column privileges.
The shared column-privilege collection indexes candidates for bulk addition and
ordinary find calls, retaining the existing final matching rules and first-match
order. Schema, table or column renames and structural changes invalidate the
index; the next lookup rebuilds it lazily. Clone and deserialization do not share
cached indexes. Focused verification of the bulk-load fix took 9.0 seconds for the
routine test compared with 25.7 seconds before the fix; these are individual test
timings, not a benchmark guarantee.

Regression checks passed 2,617 core tests (one existing disabled test skipped),
386 H2 tests and 10 HSQL/H2 command integration tests. The earlier broader command
check passed 83 tests and skipped 7 optional PostgreSQL tests. HSQL assembly and
translation checks also passed. Only private embedded databases were used.
