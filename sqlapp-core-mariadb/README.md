# MariaDB dialect enhancement

## Transform models

MariaDB 10.5+ supports VIEW, TABLE and INCREMENTAL through the existing
`ExecuteMigrationModelsCommand`, `MigrationModelRunner`, Gradle
`executeMigrationModels` and `runMigrationPipeline` entry points. Add this
module at runtime; it already includes MariaDB Connector/J. No new mandatory
model configuration is required. Older MariaDB Dialects retain their existing
behavior and do not resolve a Transform executor. MySQL and Aurora providers
remain separate.

Select an existing default database and configure UTC and utf8mb4, for example:

```text
jdbc:mariadb://localhost:3306/work?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true
```

The session must report `time_zone='+00:00'`, `character_set_connection=utf8mb4`,
enabled `innodb_strict_mode`, STRICT_TRANS_TABLES or STRICT_ALL_TABLES,
NO_ZERO_DATE, NO_ZERO_IN_DATE, ERROR_FOR_DIVISION_BY_ZERO and
NO_ENGINE_SUBSTITUTION. ORACLE and EMPTY_STRING_IS_NULL modes are unsupported.
The executor validates these settings without changing them. Load inputs before
running models. Database names containing backticks are unsupported; identifiers
must fit 64 characters. `lower_case_table_names` controls table identity and is
retained by the inherited Schema reader for PUBLISH selection.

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

TABLE replaces rows while retaining the managed table and dependent views.
INCREMENTAL inserts new keys and updates matching complete primary keys without
deleting absent keys. Composite and key-only models, empty deltas, parameters,
`isIncremental`, fixtures and reviewed fullRefresh use the existing model
semantics. Schema/PK changes are refused even with fullRefresh. VIEW currently
requires parameter-free SQL and preserves compatible managed views only.

The MySQL-compatible staging/publication algorithm is shared in the existing
MySQL module; database-independent transaction and publication evidence are in
core. MariaDB supplies native table factories, `utf8mb4_nopad_bin`, float
comparison and catalog DEFAULT semantics. This reuses the existing module
dependency. Strings and keys preserve case and trailing spaces. TINYINT
inference remains numeric; BOOLEAN accepts 0/1. A SELECT is evaluated once into
a temporary InnoDB stage, copied into its typed stage and checked for value
changes before publication. Warning-producing statements and silent rounding,
truncation, padding, temporal precision loss and invalid/duplicate keys fail.
Use explicit casts in model SQL for intentional conversions. The scalar type
and length limits match the [MySQL Transform guide](../sqlapp-core-mysql/README.md).
FLOAT values are compared as DOUBLE because older MariaDB cannot CAST AS FLOAT.

MariaDB's unquoted catalog `NULL` means DEFAULT NULL and is accepted; the
string default `'NULL'` and other non-null defaults are refused. Ownership
markers use the separate `sqlapp-mariadb` namespace and output UUIDs. Lineage
is stored in each output database's `_sqlapp_transform_state`; rows and lineage
are published in one internal DML transaction. Missing/changed lineage requires
reviewed fullRefresh. No unmanaged output is adopted or dropped. Non-InnoDB,
system-versioned/sequence outputs, extra constraints/indexes, generated/invisible
columns, triggers, partitions and referencing FKs are refused. Output preflight
uses seven set-based catalog queries across the selected model set.

DDL commits independently. There is no whole-run rollback, shared snapshot or
concurrent-writer guarantee: later model/data-test failure does not undo earlier
publication. A first-build failure may leave a managed empty output/registry.
`MariadbModelPublicationException` distinguishes uncertain commit, unconfirmed
rollback, post-publication connection restoration and cleanup failures. On an
unconfirmed rollback, automatic cleanup and auto-commit restoration are skipped;
discard the connection and inspect outputs, ownership, lineage and reports
before retrying. Coordinate output writers and schema changes externally.

```shell
./gradlew :sqlapp-core-mariadb:test
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*Mariadb*TransformIntegrationTest'
```

The second command is opt-in and creates/removes disposable 10.5/11.4/11.8
containers, including an 11.4 run with `lower_case_table_names=1`. It covers
YAML commands, fixtures/data tests and pipeline PUBLISH to embedded HSQLDB.
Ordinary module tests do not require a database; existing geometry integration
tests remain separately opt-in. MariaDB 12.x Transform has not been run on a
real server.

### 日本語

MariaDB 10.5以降でVIEW／TABLE／INCREMENTALに対応します。既存のコマンド・Gradleタスク・
pipelineと同じYAMLを使用し、新しい必須設定はありません。旧版MariaDBの挙動は維持し、
Transform providerだけを対象外とします。接続先DBと入力を事前に用意し、上記のUTC・
utf8mb4・strict SQL mode・innodb_strict_modeを接続側で設定してください。ORACLE／
EMPTY_STRING_IS_NULLは非対応です。実行側で接続設定を黙って変更しません。

MySQLと一時表による検証・増分更新・lineage管理を共通化し、MariaDB固有のDDL factory、
utf8mb4_nopad_bin照合順序、FLOAT比較、DEFAULTのカタログ表現を差し替えます。既存の
モジュール依存を使い、新規依存は追加しません。文字列キーの大小文字と末尾空白を維持し、
暗黙の丸め・切捨て・精度落ち・警告を拒否します。意図的な変換はSELECTへ記述してください。
カタログのNULLは許容しますが、文字列デフォルトの'NULL'は拒否します。

TABLEは管理表の実体と依存VIEWを維持して行を置換し、INCREMENTALは完全なPKで追加・更新して
デルタにない行を維持します。削除伝播や列／PKの自動変更はありません。VIEWのパラメーターは
未対応です。所有権はsqlapp-mariadb専用マーカーとUUID、lineageは各DBの予約表で管理します。
無管理出力を自動取得・DROPせず、system-versioned表などの未対応構造は事前に拒否します。

DDLは個別commitし、全体rollbackは保証しません。各モデルの行とlineageは同じDMLトランザクションで
公開します。後続モデル／データテストの失敗で先行公開を取り消しません。commit不明・rollback未確認・
公開後の接続復元／cleanup失敗を例外とレポートで区別し、rollback未確認時はcleanupとauto-commit復元を
行いません。接続を破棄し、出力・所有権・lineage・レポートを確認してから再実行してください。
使い捨てDBテストの実行方法と検証対象版は上記のとおりです。12.xの実DB検証は未実施です。

## Existing dialect verification

Real-server tests live in `sqlapp-core-dialect-test` and use Testcontainers.
Run `:sqlapp-core-dialect-test:mariadbIntegrationTest` for the disposable
10.5/11.4/11.8 matrix, or `:sqlapp-core-dialect-test:dockerTest` for the general
suite including these scenarios on 11.8. Normal builds do not start Docker.
See [INTEGRATION_TESTS.md](INTEGRATION_TESTS.md) for scenarios, lifecycle and
historical qualification results.

The local pass includes period-key enrichment within the 11.4+ unique-constraint
reader, supporting direct reader use and optional filter extensions without
changing the shared default predicate policy. See
[ENHANCEMENT_STATUS.md](ENHANCEMENT_STATUS.md) for exact status and coverage limits.

MariaDB is the next target after the Phoenix local enhancement pass. Existing
SQL generators and MySQL inheritance are retained; this pass starts by checking
metadata preservation and recreation rather than treating shared MySQL coverage
as proof of MariaDB behavior.

## Initial fixes

- MariaDB 11.5+ sequence metadata now maps DATA_TYPE to the shared DataType as
  well as retaining its native name. The type survives Schema XML and CREATE.
- Sequence numeric metadata uses exact integer conversion. Unexpected
  fractional values fail rather than being silently truncated.
- CREATE SEQUENCE honors the existing createIfNotExists option instead of
  always emitting IF NOT EXISTS.
- CREATE SEQUENCE emits NOCACHE for cache=false or cacheSize=0. An unspecified
  enabled cache keeps server defaults; negative sizes and cache=false with a
  positive size fail explicitly. XML and version tests cover 10.3 through 12.1.
- CREATE_OPTIONS strips only standalone, unquoted partitioned catalog flags;
  quoted option strings, embedded commas/quotes and replacement characters
  retain their original text through XML and CREATE TABLE.
- CREATE SEQUENCE emits AS integer type only on 11.5+. On 10.3–11.4,
  explicit signed BIGINT uses the server's default type without AS; other
  explicit types fail with a version-specific error. Non-integer sequence types
  fail rather than producing invalid SQL. Catalog precision is not emitted as
  an integer display width, and unsigned types retain their signedness.
- The 10.2.7+ column reader uses locale-independent INVISIBLE detection.
  Regression tests cover Turkish locale, virtual/stored generated expressions,
  XML preservation and native default expressions.
- Temporal CREATE TABLE clauses distinguish the SYSTEM_TIME keyword from
  quoted application-period identifiers. Missing or repeated period boundary
  columns fail explicitly instead of silently omitting a requested period.
  These generator changes apply to the MariaDB registry used from 10.3 onward;
  callers remain responsible for choosing a server version supporting the
  requested temporal feature. XML and SQL regression tests use 11.5.
  CREATE and ALTER column-definition builder entry points both retain ROW
  START/ROW END roles after XML; ordinary columns receive no period role.
- MariaDB 11.4+ application-time periods use one INFORMATION_SCHEMA.PERIODS
  query and exact catalog/schema/table matching. Period names and start/end
  columns survive XML and CREATE TABLE. Pre-11.4 application periods remain
  outside this implementation. KEY_PERIOD_USAGE is fetched in one additional
  bulk query, and its period reference survives XML in constraint specifics
  (mariadb.withoutOverlapsPeriod). On 11.4+, modeled CREATE/ALTER replaces the
  trailing full start/end columns with the period WITHOUT OVERLAPS key part,
  preserving primary/unique semantics without modifying the source model.
  Unresolved periods, unsupported key shapes and older dialects fail explicitly.
  Ordinary unique constraints retain the inherited behavior.
- The 10.2.7+ CHECK metadata query joins by schema, constraint name and table
  name, preventing expressions from other tables with the same constraint name
  from being attached to the requested table. Retrieval remains one bulk query.
  Mocked reader/XML/DDL regression coverage includes 10.2.7, 10.5, 11.5 and 12.1.

Dialect changes stay in sqlapp-core-mariadb; a shared sqlapp-core XML value-element
fix preserves commas inside ENUM/SET values after serialization. Existing public signatures and
Schema XML formats, and add no dependencies. Resolver selection for 11.0–11.3
now uses the compatible 10.5 dialect/10.2.7 metadata readers rather than the 11.4
readers, avoiding unsupported PERIODS/KEY_PERIOD_USAGE and system-time columns.
Other selections are unchanged. INFORMATION_SCHEMA.SEQUENCES remains confined to 11.5+.
MariaDB 10.3–11.4 uses a separate reader: one filtered TABLES discovery followed
by UNION ALL batches of at most 100 sequence storage tables. It preserves start,
increment, bounds, cache size and cycle without advancing the sequence. Missing
storage rows and cache sizes exceeding the shared model's Integer range fail.
The cached allocation boundary is not treated as the last issued value.
Sequence-specific SELECT privileges are required; query failures propagate.
On 11.5+, the catalog header query is followed by UNION ALL batches of 100 to
read cache_size from sequence storage, retaining signed/unsigned catalog types.
The full reader therefore uses one catalog query plus ceil(count / 100) storage
queries on both legacy and modern paths. Cache values must fit the shared
Integer model; invalid/missing rows and values fail explicitly.
Batch boundary and malformed-row tests cover duplicate/invalid IDs, missing
rows, negative/overflowing cache sizes and fractional values. Application period
readers reject blank identities and repeated boundary columns.
ENGINE and COMMENT are retained by legacy discovery and by a qualified TABLES
join on 11.5+, without extra per-object queries, and emitted by CREATE SEQUENCE.
Invalid ENGINE tokens fail; comments use the existing SQL literal escaping.
Other sequence table options and current runtime position are not reconstructed.

Reference: [MariaDB INFORMATION_SCHEMA.SEQUENCES](https://mariadb.com/docs/server/reference/system-tables/information-schema/information-schema-tables/information-schema-sequences-table).
Sequence syntax: [MariaDB CREATE SEQUENCE](https://mariadb.com/docs/server/reference/sql-structure/sequences/create-sequence).
CHECK catalog reference: [MariaDB INFORMATION_SCHEMA.CHECK_CONSTRAINTS](https://mariadb.com/docs/server/reference/system-tables/information-schema/information-schema-tables/information-schema-check_constraints-table).

## Investigation scope

The 10.2.7+ table reader now uses a MariaDB-owned catalog query restricted to
BASE TABLE, SYSTEM VERSIONED and TEMPORARY. Views continue through ViewReader;
SEQUENCE rows are no longer also exposed as ordinary tables. Sequence metadata
before 11.5 is retrieved by the separate batched reader. Query rendering tests cover the type
filter and optional schema/table batches across 10.2, 10.3, 11.4, 11.5 and 12.1.
Older readers are unchanged; the 11.0–11.3 resolver boundary is corrected above.

Reference: [MariaDB INFORMATION_SCHEMA.TABLES](https://mariadb.com/docs/server/reference/system-tables/information-schema/information-schema-tables/information-schema-tables-table).

- Live verification of batched sequence storage reads on 10.3–11.4.
- Generated/invisible columns, CHECK constraints and MariaDB-specific metadata.
- Type, default, quoting and version boundaries inherited from MySQL.
- Metadata-to-XML-to-DDL behavior and explicit validation boundaries.

Unit tests use mocked metadata and SQL generation. Authorized local Docker
qualification covers 10.5, 11.4 and 11.8; other versions and production-like
privilege configurations remain unqualified.

The inherited index reader has dedicated MariaDB metadata/XML/DDL tests for
IGNORED state, same-named indexes on separate tables, compound key order and
prefix lengths, with one bulk metadata query. The absence of IGNORED on 10.5
keeps indexes enabled. No production change was required for this audit.
See [Ignored Indexes](https://mariadb.com/docs/server/ha-and-performance/optimization-and-tuning/optimization-and-indexes/ignored-indexes)
for the 10.6 feature boundary. Broader limitations are tracked in
[ENHANCEMENT_STATUS.md](ENHANCEMENT_STATUS.md).

Stored-object tests cover view algorithm/security/check/output names and routine
body/security/decimal returns/INOUT ENUM values through metadata, XML and DDL on
11.5. The shared XML fix keeps explicit value elements intact and retains legacy
comma-separated property input; XML output format is unchanged.

The MariaDB 10.3+ registry validates routine completeness before generating SQL:
missing/blank bodies and missing function return types fail with guidance to
check metadata privileges or supply complete CREATE definitions. Complete
definitions remain authoritative even when supplemental components are present.
Pre-10.3 factories are unchanged; Oracle/package syntax still requires separate
qualification.
Whitespace-only full definitions and function return definitions are rejected
as invalid input, including when a supplemental body is available.
