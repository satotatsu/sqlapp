# MySQL dialect

## Transform models

MySQL 8.0.19+ has a `MigrationModelExecutor` provider for VIEW, TABLE and
INCREMENTAL. Add this module at runtime and use the existing
`executeMigrationModels`, `ExecuteMigrationModelsCommand`, `MigrationModelRunner`
or `runMigrationPipeline` entry point. This module already depends on Connector/J.
No new mandatory YAML property or engine selector is added. Older MySQL Dialects
retain their existing behavior but do not resolve a Transform executor. MariaDB
and Aurora MySQL are separate products and are not implicitly enabled.

Select a default database in the JDBC URL, for example:

```text
jdbc:mysql://localhost:3306/work?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true
```

The session must use `time_zone='+00:00'`, `character_set_connection=utf8mb4`,
`innodb_strict_mode`, STRICT_TRANS_TABLES or STRICT_ALL_TABLES, NO_ZERO_DATE,
NO_ZERO_IN_DATE, ERROR_FOR_DIVISION_BY_ZERO and NO_ENGINE_SUBSTITUTION. Missing
conditions fail with an actionable error; the executor does not change session
settings to guess transaction or conversion guarantees. Databases and inputs
must already exist. `schema` means a MySQL database. Database names containing
backticks are unsupported. Identifiers must fit 64 characters.

Schema metadata records `lower_case_table_names`: mode 0 preserves case-sensitive
table identity; modes 1 and 2 resolve table aliases without case sensitivity.
PUBLISH uses that captured policy and still rejects ambiguous selections.

```yaml
sources:
  - name: orders
    table: raw_orders
models:
  - name: clean_orders
    materialized: incremental
    columns:
      - {name: id, type: INT}
      - {name: amount, type: "DECIMAL(12,2)"}
    primaryKey: [id]
    query: SELECT id, amount FROM /*$source*/orders
```

The example reads the complete source on each build. Optional `isIncremental`
template branches can select a reviewed delta. Model SQL uses MySQL syntax;
arbitrary SELECT statements are not translated between products. File sources
must be loaded first. VIEW parameters remain unsupported; TABLE/INCREMENTAL
accept existing sqlapp parameters. Unit-test fixtures use UNION ALL and UTF-8
hex literals, independent of NO_BACKSLASH_ESCAPES.

### Builds and ownership

TABLE replaces all rows of its managed InnoDB output. INCREMENTAL inserts and
updates by the complete declared PK, preserving rows absent from the delta.
Composite keys, key-only models and empty deltas use the same configuration.
Deletion propagation is not implied. Full refresh replaces all rows and lineage;
it does not change an existing schema or PK. Existing table identity and dependent
views remain intact. A schema/PK mismatch requires preserving or moving the
output aside through a separate reviewed operation before recreating it.

A SELECT is evaluated once into a private InnoDB temporary stage with an internal
row ordinal. The same rows are inserted into a typed stage, checked against
their original values and published. The ordinal is not an output column.
Implicit rounding, truncation, invalid conversion, character/binary changes,
NULL keys, duplicate keys and database warnings fail before target row changes.
Intentional conversions belong in user-authored SQL. Output column definitions
use the canonical Schema model and MySQL SQL factories.

Declared scalar types include signed/unsigned integer types, DECIMAL/NUMERIC,
REAL/DOUBLE, BOOLEAN, CHAR/VARCHAR/NCHAR/NVARCHAR, BINARY/VARBINARY, DATE, TIME and
TIMESTAMP (MySQL DATETIME). Decimal precision is 1..65, scale 0..30, temporal
precision at most 6. Binary columns require lengths; CHAR is limited to 255,
VARCHAR to 16383 utf8mb4 characters, BINARY to 255 and VARBINARY to 65535 bytes.
Native row/key-size limits still apply. Floating PKs are refused. Other types
require an explicit supported conversion in the SELECT. TABLE can infer supported
scalar types without declarations, but inferred columns need simple aliases.
TINYINT inference is numeric, retaining values such as 2; declared BOOLEAN admits
only 0/1. Character outputs use utf8mb4_0900_bin, preserving case and trailing
spaces in VARCHAR keys. Fixed CHAR/BINARY padding that changes values is refused.

Every table has a versioned ownership comment containing a resolved database/name
identity digest and an output UUID, created with the table. Incremental lineage
is separate: `_sqlapp_transform_state` is created automatically in each output
database. Its ownership, engine and exact structure are checked before use.
Lineage rows refer to the output UUID, so a recreated output cannot reuse an old
row. Missing/changed lineage requires reviewed fullRefresh. Publishing an
incremental output as TABLE clears its lineage in the same DML transaction.

VIEW has a versioned ownership marker in a constant predicate of its stored
definition, with no extra output columns. It uses SQL SECURITY INVOKER and the
default view algorithm. A private view first validates the definition and output
shape without evaluating its rows. Compatible managed views use CREATE OR
REPLACE; changed columns are refused even if fullRefresh is set. Unmanaged views,
WITH CHECK OPTION and DEFINER-security views are refused. Manual algorithm changes
are unsupported and are not retained by a rebuild. Private validation views are
dropped after the operation; a connection failure can require manual inspection.

No existing unmanaged output is adopted or dropped. Table/view mode changes,
non-InnoDB outputs, extra constraints/indexes, defaults, generated/invisible
columns, triggers, partitions and referencing foreign keys are refused. Catalog
preflight uses seven set-based queries for the complete selected set, not one
query per existing object. Ownership is management evidence, not authentication
against someone who can change the metadata or stored definition.

### Transactions and recovery

MySQL DDL commits independently. `transactional()` is false: a later model or
data-test failure leaves earlier publications intact. Each TABLE/INCREMENTAL
model publishes rows and lineage in one internal InnoDB DML transaction. No
whole-run/distributed transaction or shared source snapshot is promised. Callers
must exclusively coordinate output writers and schema changes.

New output/registry creation precedes DML publication. A first-build failure can
leave a managed empty table or registry. Do not interpret failure as proof that
no changes occurred. `MySqlModelPublicationException` distinguishes uncertain
commit, unconfirmed rollback, connection-restore failure after publication and
cleanup failure after publication. Safe categories reach Runner/pipeline reports
without driver row values. An uncertain commit remains uncertain even after a
later rollback acknowledgement. Unconfirmed rollback disables auto-commit
restoration and cleanup; close/discard that connection. Inspect output, ownership,
lineage and reports before a reviewed retry/resume. No automatic recovery is added.

### Verification

Publication outcomes now use the shared
`com.sqlapp.jdbc.bulk.MigrationModelPublicationException.Outcome` enum.
`MySqlModelPublicationException` remains the MySQL-specific exception subtype,
and `outcome()`/`target()` retain their meaning. Recompile clients using the old
nested enum binary name together with the updated modules.

Opt-in tests create and remove disposable MySQL containers; they never read
external connection environment variables:

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest --tests 'com.sqlapp.data.db.dialect.test.mysql.*TransformIntegrationTest'
```

The ordinary module tests require no database. Real-engine verification uses
MySQL 8.0.46 and 8.4.11; 8.0.19 itself and MySQL 9.x have not been executed.

### 日本語

MySQL 8.0.19以降のVIEW／TABLE／INCREMENTALに対応します。既存のCommand・Runner・
Gradleタスク・pipelineとYAMLを使い、新しい必須設定はありません。MySQLの旧版、
MariaDB、Aurora MySQLへの対応範囲は自動拡張しません。

既定DBと入力を事前に用意し、接続はUTC・utf8mb4・strict SQL modeで設定してください。
必要条件は上記のとおりで、実行側が黙って接続設定を変更することはありません。
schemaはMySQLのDBを意味し、バッククォートを含むDB名には対応しません。
Schemaには`lower_case_table_names`の名前解決方針も保存します。0では表名の大小文字を
区別し、1／2では区別せずにPUBLISH対象を解決します。曖昧な選択は拒否します。
ファイルは先にロードします。VIEWのパラメーターは未対応ですが、TABLEとINCREMENTALは
既存のパラメーターとisIncremental分岐を使えます。fixtureはNO_BACKSLASH_ESCAPESに
依存しないUTF-8の16進リテラルとUNION ALLで生成します。

TABLEは既存表の実体・列・PK・依存VIEWを維持して全行を置換します。INCREMENTALは
宣言PKで追加・更新し、デルタにない行を維持します。複合PK・PKのみのモデル・空デルタに
対応し、削除伝播はありません。fullRefreshでも列やPKは自動変更しません。
SELECTを一度だけ一時表へ評価し、型付き一時表へ入れた同じ行を元値と比較して公開します。
内部の行番号は出力へ出しません。暗黙の丸め・切捨て・文字列／バイナリの変化・NULL／
重複キー・DB警告は拒否します。意図的な変換はSELECTへ記述してください。
対応型と長さ・精度の上限は上記のとおりです。TINYINTの推論は数値を維持し、宣言BOOLEANは
0/1だけを許容します。文字列はutf8mb4_0900_binを使い、VARCHARキーの大小文字と末尾空白を
維持します。固定長の埋め合わせで値が変わる変換は拒否します。

TABLEの所有権はDB・表名の識別ハッシュとUUIDを持つコメントに保存し、lineageは各DBの
予約表_sqlapp_transform_stateへ別保存します。管理表の所有権・構造・InnoDBを検査し、
出力を再作成した場合に古いUUIDのlineageを使いません。lineageの欠落・変更には確認済みの
fullRefreshを要求します。TABLEとして公開した場合は古い増分lineageも同時に消去します。

VIEWは定義内の定数条件に所有権を保存し、余計な出力列を作りません。SQL SECURITY INVOKERと
既定algorithmを使い、行を評価せずに一時的なVIEWで定義・列を検証します。互換性のある
管理VIEWだけをCREATE OR REPLACEし、列変更・無管理VIEW・CHECK OPTION・DEFINERは拒否します。
手動algorithm変更の維持は保証しません。無管理出力を自動取得・DROPせず、非InnoDB・追加制約／
索引・デフォルト・生成列／不可視列・トリガー・partition・参照FKがある表を拒否します。
既存出力のカタログ検査は選択全体に対する7クエリで行います。

DDLは個別commitするため全体rollbackは保証しません。各TABLE／INCREMENTALの行とlineageは
1つの内部DMLトランザクションで公開しますが、後続モデル・データテストの失敗で先行公開を
取り消しません。全体スナップショットや同時書込みは保証せず、呼出側で排他調整してください。
初回失敗後に管理対象の空表が残る場合があります。commit不明・rollback未確認・公開後の接続復元／
cleanup失敗はMySqlModelPublicationExceptionとレポートで区別します。rollback未確認時は
auto-commit復元・cleanupを行わず、接続を破棄してください。行・所有権・lineage・レポートを
確認してから再実行／resumeし、自動復旧は行いません。実DBテストは許可した使い捨てコンテナだけを
使用し、MySQL 8.0.46／8.4.11で検証します。8.0.19そのものと9.xは未実行です。
