# Aurora MySQL dialect (experimental)

`sqlapp-core-aurora-mysql` supports Aurora MySQL 3.x (MySQL 8.0 compatibility)
and Aurora MySQL 8.4. Aurora 1.x/2.x and other compatibility versions are excluded.
Actual AWS Aurora execution is unverified; upstream MySQL tests do not establish service compatibility.

## Transform models (experimental)

The Aurora MySQL 3.x / 8.4 providers implement VIEW, TABLE and INCREMENTAL using
the MySQL/MariaDB shared staging and InnoDB publication path. Use the existing
`ExecuteMigrationModelsCommand`, `MigrationModelRunner`, Gradle
`executeMigrationModels` or `runMigrationPipeline` entry point. No new module
dependency, driver or mandatory YAML property is added. Existing Aurora version
resolution and the exclusion of Aurora 1.x/2.x are unchanged. Adding the Aurora
module does not select its provider for ordinary MySQL or MariaDB connections.

```yaml
models:
  - name: order_totals
    materialized: incremental
    columns:
      - {name: id, type: INT}
      - {name: amount, type: "DECIMAL(12,2)"}
    primaryKey: [id]
    query: SELECT id, amount FROM incoming_orders
```

Connect to the writer endpoint, select an existing default database and use the
[MySQL Transform session requirements and scalar type limits](../sqlapp-core-mysql/README.md).
For example, use a JDBC URL ending in
`?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true`, with utf8mb4,
strict SQL mode and `innodb_strict_mode` configured by the caller. The executor
does not modify session settings. Files must already be loaded into input tables.

The Aurora hook rejects JDBC read-only connections and checks
`SELECT @@global.innodb_read_only` before model preflight and whenever a model
uses that preflight. A reader or an unavailable/invalid status fails before
staging or output creation. The role is rechecked even when the same connection
and model have already been validated. This follows
[AWS's writer/reader guidance](https://docs.aws.amazon.com/AmazonRDS/latest/AuroraUserGuide/AuroraMySQL.BestPractices.html);
it is not a role lock or a guarantee against a failover between the check and a
statement. No automatic reconnect, failover or statement retry is performed.

TABLE preserves the managed table and compatible dependent views while replacing
its rows. INCREMENTAL uses the complete declared primary key for updates/inserts;
absent keys remain, including for empty deltas. Composite/key-only models,
parameters, `isIncremental`, fixtures/data tests and reviewed fullRefresh reuse
the common path. Column/PK drift is refused even with fullRefresh. VIEW keeps
SQL SECURITY INVOKER and currently requires parameter-free SQL and unchanged
output columns. Strings use `utf8mb4_0900_bin` to preserve key case and trailing
spaces. A SELECT is evaluated once and typed-stage checks reject warnings and
implicit value changes before publication. Existing output preflight remains
seven set-based catalog queries; the extra role query checks connection state,
not each table/column/index.

Ownership uses the separate `sqlapp-aurora-mysql` namespace, resolved identity
digest and output UUID. Lineage lives in each database's reserved
`_sqlapp_transform_state` table and is published in the same DML transaction as
the rows. Missing/changed lineage requires reviewed fullRefresh. Outputs or
registries bearing MySQL/MariaDB ownership are not adopted, even if their SQL
shape is compatible: keep them separate or preserve/move them aside after
review. Unmanaged outputs, schema/mode changes, non-InnoDB tables, unsupported
constraints/indexes/defaults/generated or invisible columns, triggers,
partitions and referencing FKs are refused by the common preflight.

DDL commits independently. There is no run-wide rollback, shared source snapshot
or concurrent-writer guarantee. Later model/data-test failure does not undo an
earlier publication; first-build failure can leave a managed empty table or
registry. `AuroraMySqlModelPublicationException` retains the common uncertain
commit, unconfirmed rollback and post-publication connection restoration/cleanup
outcomes without exposing driver row values. On unconfirmed rollback, cleanup
and auto-commit restoration are skipped: discard the connection and reconcile
outputs, ownership, lineage and reports before a reviewed retry. A lost
connection during failover can leave publication uncertain. These outcomes do
not add an automatic recovery service.

```shell
./gradlew :sqlapp-core-aurora-mysql:test
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*AuroraMySql*TransformIntegrationTest'
```

The second command creates/removes local `mysql:8.0` and `mysql:8.4` containers,
including an 8.4 case-folding run. A test-only JDBC metadata wrapper selects
Aurora identity for the shared command/pipeline assertions. Every SQL statement
still executes on upstream MySQL; the wrapper does not emulate Aurora storage,
service permissions, role transitions, failover or Serverless. Native MySQL
resolution is separately checked to retain its own provider. Positive/negative
writer-status checks are also covered by mock JDBC tests. AWS Aurora Transform
qualification remains outstanding.

### Executed Transform upstream validation (2026-12-12)

Java 25 / repository Gradle Wrapper; the dedicated build output was isolated
from other builds in the shared checkout. All cases below passed without skips:

| Upstream server | lower_case_table_names | Tests | Failures / errors / skips |
| --- | ---: | ---: | --- |
| MySQL 8.0.46 | 0 | 15 | 0 / 0 / 0 |
| MySQL 8.4.11 | 0 | 15 | 0 / 0 / 0 |
| MySQL 8.4.11 | 1 | 15 | 0 / 0 / 0 |

### 日本語

Aurora MySQL 3.x／8.4のVIEW／TABLE／INCREMENTALを実装しました。MySQL／MariaDBの一時表検証・
増分更新・lineage公開を再利用し、新しい依存・ドライバー・必須YAML設定は追加しません。
既存のコマンド・Gradleタスク・pipelineを使います。対象版の解決とAurora 1.x／2.xの除外は
維持します。通常のMySQL接続がAurora providerへ切り替わることはありません。

writer endpointへ接続し、既定DBと入力を事前に用意してください。セッション条件と型の制限は
MySQL Transformと共通です。JDBCのread-onlyフラグとinnodb_read_onlyを公開前に検査し、
同じモデルを事前検証済みでも再確認します。readerや不明な状態では一時表を作る前に停止します。
検査はroleを固定しないため、検査後のfailoverを防ぐ保証や自動再接続／再実行はありません。

所有権はsqlapp-aurora-mysql専用マーカーとUUIDで管理し、行とlineageを同じDMLトランザクションで
公開します。MySQL／MariaDBの所有権を持つ既存出力や管理表は自動取得しません。全体rollback、
列／PKの自動変更、同時書込みの整合性は保証しません。VIEWのパラメーターは未対応です。
commit不明・rollback未確認・公開後の接続復元／cleanup失敗を例外とレポートで区別します。
rollback未確認時は接続を破棄し、出力・所有権・lineage・レポートを確認してから再実行してください。

ローカル検証は使い捨てMySQL 8.0／8.4を使い、テスト専用のJDBCメタデータラッパーでAuroraを
選択して実行します。AWS Auroraそのものを再現するテストではなく、サービス固有の権限・
storage・failover・Serverlessの確認は含みません。AWS実機でのTransform検証は未実施です。

## Use

Add `com.sqlapp:sqlapp-core-aurora-mysql` at the same version as other sqlapp artifacts.
The dependency on `sqlapp-core-mysql` reuses its Schema model, metadata readers,
SQL factories and bulk executors without a new driver requirement.

```java
Dialect dialect = DialectResolver.getInstance().getDialect(connection);
// Offline: supply the MySQL compatibility version, not the Aurora 3.x release.
Dialect offline = DialectResolver.getInstance().getDialect("Aurora MySQL", 8, 0, null);
Dialect lts = DialectResolver.getInstance().getDialect("aurora-mysql", 8, 4, null);
```

Aliases: `Aurora MySQL`, `Amazon Aurora MySQL`, `aurora-mysql`.
Installing this module adds one read-only `SHOW VARIABLES WHERE Variable_name = 'aurora_version'`
probe to connection-based resolution of JDBC product `MySQL`. An absent variable
falls back to MySQL. A blank, unsupported or inconsistent release fails clearly,
as do SQL errors. No transaction settings, commits, rollbacks or endpoint heuristics
are used. Explicit product-name resolution performs no queries. Connection-specific
identification does not change the ordinary MySQL product-name cache.

MySQL 8.0 uses the existing MySql8019 baseline; 8.4 uses MySql840. Schema metadata
readers and general DDL generation retain the inherited implementation. Snapshot execution uses the
inherited MySQL provider; dedicated insert/upsert providers retain Aurora identity.
MySQL syntax inheritance does not establish permission to replay privileged
objects, users, grants, plugins or storage options on Aurora.
AWS resource management, IAM authentication, failover/retry, Serverless behavior,
and cluster/parameter provisioning are outside this dialect's scope.

## Validation

```shell
./gradlew :sqlapp-core-aurora-mysql:test :sqlapp-core-aurora-mysql:assemble :sqlapp-core-mysql:test
```

The opt-in upstream compatibility matrix uses disposable local MySQL 8.0 and 8.4
containers, never an AWS endpoint:

```shell
./gradlew :sqlapp-core-dialect-test:auroraMySqlCompatibilityTest
# Individual baselines:
./gradlew :sqlapp-core-dialect-test:auroraMySql80CompatibilityTest
./gradlew :sqlapp-core-dialect-test:auroraMySql84CompatibilityTest
```

These tests explicitly select the Aurora dialect while executing inherited SQL on
ordinary MySQL. They cover native/portable types through column metadata and
regenerated DDL, table primary keys and view recreation, LOAD DATA preservation of
escapes/Unicode/NULL/empty/binary values, and INSERT/UPSERT rollback inside a
caller-owned transaction. Owned-transaction UPSERT is also checked for restored
autocommit and committed changes visible from a second connection. Actual JDBC identification on ordinary MySQL must fall
back to MySQL without committing, rolling back or changing autocommit.
The `sqlapp-core-dialect-test` dependency is test infrastructure only; it adds no
production dependency to the Aurora module.

### Executed upstream validation (2026-11-03)

Java 25 / repository Gradle Wrapper:

```powershell
.\gradlew.bat :sqlapp-core-dialect-test:auroraMySql80CompatibilityTest --console=plain
.\gradlew.bat :sqlapp-core-dialect-test:auroraMySqlCompatibilityTest :sqlapp-core-aurora-mysql:test --console=plain
```

| Container tag | Observed server | Tests | Failures / errors / skips |
| --- | --- | ---: | --- |
| `mysql:8.0` | 8.0.46 | 6 | 0 / 0 / 0 |
| `mysql:8.4` | 8.4.11 | 6 | 0 / 0 / 0 |

The first baseline run passed five tests; the final matrix above includes the
additional owned-transaction UPSERT test and stronger recreation assertions.
The final build succeeded; the 21 Aurora unit tests were UP-TO-DATE from their
previous successful run, not re-executed. No production code or dependency
versions changed for this validation. Generated build outputs are ignored.

Image digests observed for this run (tags may move):

- MySQL 8.0: `sha256:7dcddc01f13bab2f15cde676d44d01f61fc9f99fe7785e86196dfc07d358ae2b`
- MySQL 8.4: `sha256:b3b90af2a6552ae30c266fdb7d5dd55f3afb72404bb78d37fe8a23eb857fd3fb`

### Remaining qualification

No external database is used by unit tests. Actual Aurora qualification remains
required for Aurora-specific catalog differences, permissions, privileged objects,
grants and service restrictions. Positive Aurora identification is covered by
mock JDBC unit tests; upstream containers cannot verify the AWS variable itself.
No real-service compatibility is claimed.

AWS version reference:
https://docs.aws.amazon.com/AmazonRDS/latest/AuroraUserGuide/AuroraMySQL.Updates.Versions.html
