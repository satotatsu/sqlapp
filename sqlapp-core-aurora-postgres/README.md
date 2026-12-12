# Aurora PostgreSQL dialect (experimental)

`sqlapp-core-aurora-postgres` adds Aurora PostgreSQL engine baselines **14, 15, 16 and 17**.
It depends on `sqlapp-core-postgres` to reuse its canonical Schema model,
version-specific metadata readers, SQL factories and bulk executors. It adds
no JDBC dependency version or special driver requirement.

**Aurora real-engine execution is unverified.** Upstream PostgreSQL containers
validate inherited SQL behavior; they do not emulate Aurora storage, roles,
extensions or service behavior. This module remains experimental until the
optional suite is executed on explicitly authorized Aurora targets.

The Java package is `com.sqlapp.data.db.dialect.aurora.postgres`. This name
distinguishes the PostgreSQL dialect from Aurora MySQL.

## Transform models (experimental)

Aurora PostgreSQL 14–17 has a dedicated VIEW, TABLE and INCREMENTAL provider.
Use the existing `ExecuteMigrationModelsCommand`, `MigrationModelRunner`,
Gradle `executeMigrationModels` or `runMigrationPipeline` entry point. The
provider reuses PostgreSQL Transform's transaction, native SQL, staging,
validation, privilege checks and advisory-lock implementation. No additional
dependency, JDBC driver or mandatory YAML property is added. Existing Dialect
version resolution is unchanged; ordinary PostgreSQL retains its own provider.

```yaml
models:
  - name: order_totals
    schema: mart
    materialized: incremental
    columns:
      - {name: id, type: INT}
      - {name: amount, type: "DECIMAL(12,2)"}
    primaryKey: [id]
    query: SELECT id, amount FROM incoming_orders
```

Use a writer endpoint and a writable connection/transaction. Aurora preflight,
run initialization and each model write check the JDBC read-only flag and
`SELECT pg_catalog.pg_is_in_recovery(), pg_catalog.current_setting('transaction_read_only')`.
Readers, read-only transactions and unavailable/invalid status fail before
staging or output mutation. A connection already accepted by `beginRun` is
checked again before a model is built. AWS describes the recovery flag as a
[writer/reader indicator](https://aws.amazon.com/blogs/database/resilient-iam-database-authentication-with-amazon-aurora-global-database-writer-endpoint/).
The check does not lock the instance role, prevent failover or add reconnect/
automatic statement retry.

The common Runner owns one transaction. A failed model or data test rolls back
the run's model rows and management/lineage comments. Low-level callers must
disable autocommit and call `beginRun` before materializing; the executor uses
savepoints, does not commit and does not own the connection. Ordinary callers
should use the Runner/command/pipeline instead of managing these phases.

TABLE preserves the compatible relation, dependent views, indexes, grants and
comments while replacing rows from a frozen temporary stage. The default is
TRUNCATE, which blocks readers until the run ends; optional DELETE preserves
ordinary snapshot-reader visibility of committed rows and leaves cleanup work
to vacuum. INCREMENTAL updates/inserts complete declared primary keys and
retains absent keys. Composite/key-only models, empty deltas, parameters,
fixtures/data tests and reviewed fullRefresh reuse PostgreSQL semantics. VIEW
supports compatible CREATE OR REPLACE. Schema/PK/kind changes and incompatible
view columns are refused; fullRefresh does not perform structural migration.
Incoming FKs, write-altering triggers/rules, row policies, inheritance/partitions,
identity/generated columns and owned sequences retain the common restrictions.
Native constraints and required privileges remain enforced.

Ownership/lineage comments use `sqlapp-aurora-postgres-transform:1` and resolved
model/schema/relation identifiers. PostgreSQL's existing `sqlapp-transform:1`
format is unchanged, and the two providers do not adopt each other's outputs.
Preserve/move existing outputs aside after review rather than rewriting their
markers to bypass validation. Compatible data-only operations can use data
privileges; creating/replacing views or changing lineage comments still needs
the owning role's privileges.

Run initialization sets transaction-local `lock_timeout` (three seconds by
default) and takes deterministic transaction advisory locks for the selected
outputs. The lock identity is shared with PostgreSQL, so selecting a different
provider cannot bypass exclusion for the same output. Catalog preflight remains
one set-based query for the selected output set; connection role probes are
separate from per-object metadata reads. Application writers are not coordinated
by these locks, and no shared source snapshot is promised.

Transaction evidence retains product `Aurora PostgreSQL`, the server version,
top-level `xid8`, replacement mode, timeout and a `pg_xact_status` query. Lost
commit acknowledgements and unconfirmed rollback retain the Runner's uncertain
outcomes. Do not treat loss of a connection as proof of rollback or automatically
retry the write. Reconcile outputs, lineage and reports, and use the recorded
status query on the same cluster/database writer when available. Old/discarded
transaction status, AWS permissions and failover behavior still require actual
Aurora qualification. No automatic recovery platform is added.

```shell
./gradlew :sqlapp-core-aurora-postgres:test :sqlapp-core-aurora-postgres:assemble
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*AuroraPostgres*TransformIntegrationTest'
./gradlew :sqlapp-core-dialect-test:dockerTest --tests 'com.sqlapp.data.db.dialect.test.postgres.Postgres17TransformIntegrationTest'
```

Transform container tests own PostgreSQL 14.22/15.17/16.13/17.9 instances and
remove their test schemas/privilege-test role and containers. They never use
external connection environment variables. Test-only JDBC metadata selects
Aurora identity while all SQL executes on upstream PostgreSQL. The common
contract also runs with ordinary PostgreSQL identity. This covers preservation,
rebuild refusal, lossless values/keys, lineage, privileges, locks, transaction
status, rollback and command/pipeline PUBLISH; Aurora cases additionally check
ownership separation and reader/read-only rejection. These tests do not emulate
AWS storage, managed roles, Serverless or failover. Actual Aurora Transform
execution remains unverified and `auroraExternalTest` is not run by these commands.

### Executed Transform upstream validation (2026-12-12)

Java 25 / repository Gradle Wrapper, using a task-local build output directory.
The Aurora-identity cases and ordinary-PostgreSQL regression all passed:

| Selected identity | Upstream server | Tests | Failures / errors / skips |
| --- | --- | ---: | --- |
| Aurora PostgreSQL 14 | PostgreSQL 14.22 | 15 | 0 / 0 / 0 |
| Aurora PostgreSQL 15 | PostgreSQL 15.17 | 15 | 0 / 0 / 0 |
| Aurora PostgreSQL 16 | PostgreSQL 16.13 | 15 | 0 / 0 / 0 |
| Aurora PostgreSQL 17 | PostgreSQL 17.9 | 15 | 0 / 0 / 0 |
| PostgreSQL 17 | PostgreSQL 17.9 | 12 | 0 / 0 / 0 |

Module verification also passed: 29 Aurora unit tests and 603 PostgreSQL tests;
19 existing opt-in external PostgreSQL/PostGIS/interval cases were skipped.
The Aurora `assemble` task passed. A concurrent verification attempt conflicted
on compilation outputs; the final container matrix was rerun sequentially and
succeeded. No AWS endpoint or pre-existing database was used.

### 日本語

Aurora PostgreSQL 14〜17のVIEW／TABLE／INCREMENTAL providerを実装しました。Postgresの
トランザクション・一時表・検証・advisory lock・権限検査を再利用し、新しい依存・ドライバー・
必須YAML設定は追加しません。既存のコマンド・Runner・Gradleタスク・pipelineを使います。

writer endpointへ接続し、read-writeトランザクションを使ってください。事前検証・run初期化・
モデル構築前にJDBCのread-onlyフラグ、pg_is_in_recovery、transaction_read_onlyを検査します。
readerや不明な状態では一時表や出力を変更する前に停止し、beginRun後も再確認します。
roleの固定やfailoverの防止、自動再接続／再実行を保証する検査ではありません。

通常はRunnerが所有する1つのトランザクションでモデルとデータテストを実行します。失敗時は
行・所有権・lineageコメントをrollbackします。TABLEは管理表の実体・依存VIEW・索引・権限・
コメントを維持し、既定のTRUNCATEまたは任意指定のDELETEで行を置換します。INCREMENTALは
完全なPKで追加・更新し、デルタにない行を維持します。列／PK／種別の自動変更はありません。
既定3秒のlock_timeoutとトランザクションadvisory lockはPostgresと同じ仕組みを使います。
アプリケーションの同時書込みや全入力の共通snapshotを保証するものではありません。

所有権はsqlapp-aurora-postgres-transform:1専用コメントで管理し、Postgresの既存マーカー形式は
変更しません。両provider間で既存出力を自動取得しません。実行結果にはAurora PostgreSQLの製品名、
top-level transaction ID、状態確認SQLなどを残します。commit不明やrollback未確認では安易に再実行せず、
出力・lineage・レポートと同一クラスタ／DBのwriter上のトランザクション状態を確認してください。

上流互換テストは使い捨てPostgreSQL 14〜17にテスト専用のAurora JDBC識別を適用して実行します。
通常のPostgresでも共通の検証項目を実行します。AWSのstorage・管理role・failover・Serverlessを
再現するテストではなく、AWS Aurora実機でのTransform検証は未実施です。

## Use

Add `com.sqlapp:sqlapp-core-aurora-postgres` at the same version as your other sqlapp
artifacts. The ordinary entry point stays unchanged:

```java
Dialect dialect = DialectResolver.getInstance().getDialect(connection);
```

On a PostgreSQL JDBC connection, automatic identification first checks
`pg_catalog.pg_settings` for the AWS `rds.extensions` / `aurora_stat_utils`
marker. Only after that marker exists does it locate and call the zero-argument
`aurora_version()` in `pg_catalog` or `public`. The function is qualified to
avoid search-path shadowing. An ordinary PostgreSQL or RDS PostgreSQL server
returns to normal PostgreSQL resolution without calling an absent function.
YSQL and Cockroach version banners bypass these queries.

The resolver performs read-only SELECTs and never changes autocommit, commits,
rolls back or creates savepoints. Query failures propagate with their cause;
there is no silent fallback after a failed probe. Detection needs visibility
of the AWS marker and function. A hidden marker cannot establish Aurora
identity and falls back to ordinary PostgreSQL. No endpoint-name guessing is
performed. Adding this artifact adds a catalog probe to ordinary PostgreSQL
connection-based dialect resolution; product-name-only resolution does not
access a database.

For offline generation, or explicitly selected Aurora identity:

```java
Dialect dialect = DialectResolver.getInstance()
    .getDialect("Aurora PostgreSQL", 16, 0, null);
```

Aliases are `Aurora PostgreSQL`, `Amazon Aurora PostgreSQL` and
`aurora-postgresql`. Supply the **PostgreSQL engine major**, not an unrelated
product release number. Unsupported majors fail clearly; 13 and earlier and
18 and later are outside this module's declared baseline. Aurora MySQL and
Aurora DSQL are separate products and do not match these aliases.

AWS documents the distinction between PostgreSQL and Aurora versions in
[Amazon Aurora versioning](https://docs.aws.amazon.com/AmazonRDS/latest/AuroraUserGuide/Aurora.VersionPolicy.Versioning.html)
and [aurora_version](https://docs.aws.amazon.com/AmazonRDS/latest/AuroraUserGuide/aurora_version.html).
The marker-before-function detection follows the approach in the AWS-owned
[pg-collector](https://github.com/awslabs/pg-collector/blob/main/pg_collector.sql).

## Implemented scope

The matching PostgreSQL 14–17 baseline supplies identifiers/quoting, types,
metadata and CREATE/ALTER/DROP factories. Dedicated ServiceLoader providers
preserve Aurora product identity while reusing PostgreSQL `COPY FROM STDIN`,
staging-table UPSERT and set-based migration snapshot executors. No separate
Aurora SQL builder or duplicate transaction implementation is introduced.
The existing option validation and error handling remain in force.

AWS cluster resources, endpoints, IAM authentication, failover/retry policy,
Serverless behavior, physical storage placement, parameter groups and AWS
extension provisioning are outside the Schema dialect scope. PostgreSQL
syntax inheritance does not guarantee Aurora permits privileged operations,
role/owner replay, arbitrary extensions or tablespace/filesystem operations.
These remain subject to Aurora restrictions and the caller's privileges.

## Verification

```shell
./gradlew :sqlapp-core-aurora-postgres:test :sqlapp-core-aurora-postgres:assemble
./gradlew :sqlapp-core-dialect-test:auroraPostgresCompatibilityTest
```

The matrix uses owned disposable **upstream PostgreSQL** containers pinned to
`postgres:14.22`, `postgres:15.17`, `postgres:16.13` and `postgres:17.9`.
It checks metadata for tables/indexes/sequences/views/functions, generated DDL
recreation, quoted identifiers, COPY text/null/empty/binary/array values,
staging UPSERT and caller-owned rollback, and safe ordinary-PostgreSQL
identification inside a transaction. Resolver unit tests additionally exercise
simulated Aurora identification; those mocks are not real-engine evidence.
Snapshot provider registration is unit-tested; Aurora snapshot execution is
not qualified by this matrix.

### Optional Aurora execution

The `auroraExternalTest` task is separate from unit tests, the Docker suite
and all compatibility aggregates. **It was not executed during implementation.**
Run it only after explicit authorization for a disposable writable Aurora
PostgreSQL database. It creates UUID-named schemas and drops those schemas
with CASCADE in cleanup, and tests INSERT/UPDATE and transaction rollback.
An interrupted process can leave its `sqlapp_aurora_...` schema behind.

Supply these environment variables without putting secrets in build files,
command arguments or logs:

- `SQLAPP_AURORA_JDBC_URL`: `jdbc:postgresql://.../disposable_database`
- `SQLAPP_AURORA_USER` and `SQLAPP_AURORA_PASSWORD`
- `SQLAPP_AURORA_ALLOW_DESTRUCTIVE_TESTS=true`: explicit test opt-in

The connection requests `sslmode=verify-full`; install the trusted AWS CA via
the driver's normal trust configuration. Use a writer endpoint. The test
requires successful automatic Aurora identification and fails on ordinary
PostgreSQL. No AWS resource is created or deleted by the task.

```shell
./gradlew :sqlapp-core-dialect-test:auroraExternalTest
```

Before removing experimental status, record engine and Aurora patch versions,
role/permission setup, identification, metadata/recreation and bulk results
on actual Aurora targets for every major version being qualified. Also
investigate managed-role and extension differences, and AWS driver/wrapper
compatibility if used. No performance or failover guarantee is implied.
