# H2 dialect

## Transform models

H2 2.x supports VIEW, TABLE and INCREMENTAL through its `MigrationModelExecutor`
provider. Add this module and an H2 JDBC driver at runtime, then use the existing
`executeMigrationModels` task, `ExecuteMigrationModelsCommand` or
`MigrationModelRunner`. No new engine setting or YAML property is required.
H2 1.x resolver behavior is unchanged and is not selected for Transform.
Embedded verification uses H2 2.3.232; older 2.x releases were not executed.

```yaml
models:
  - name: CUSTOMER_TOTALS
    schema: PUBLIC
    materialized: incremental
    columns:
      - {name: CUSTOMER_ID, type: INT}
      - {name: TOTAL, type: "DECIMAL(12,2)"}
    primaryKey: [CUSTOMER_ID]
    query: |
      SELECT CUSTOMER_ID, CAST(SUM(AMOUNT) AS DECIMAL(12,2)) AS TOTAL
      FROM ORDERS GROUP BY CUSTOMER_ID
```

Schemas and inputs must already exist. The SELECT uses H2 syntax. Quoted model
names preserve case; declared columns match SELECT aliases uniquely without
regard to case, then use their declared spelling in outputs.
CASE_INSENSITIVE_IDENTIFIERS and IGNORECASE must be false. Direct file sources and parameters
on VIEW models remain unsupported. TABLE and INCREMENTAL accept existing sqlapp
comment-template parameters and incremental `isIncremental` branches.

### Table builds and contracts

TABLE replaces all rows of its managed output. INCREMENTAL first creates a table,
then uses MERGE with its declared primary key to insert/update the staged delta.
Unselected rows remain; deletion propagation is not implied. Empty deltas and
composite keys are supported. Full refresh replaces all rows and records the
new lineage fingerprint. It does not alter an existing table's schema.

The query runs once into a unique connection-local temporary stage. Declared
outputs are checked for complete columns, lossless casts, character/binary
lengths, required values and unique keys before persistent target changes.
The same staged rows are published. Invalid conversions, overflow, rounding,
truncation, NULL keys and duplicate keys fail; intentional changes belong in the
SELECT. Private stages are dropped after confirmed completion/rollback.

Column definitions use the canonical Schema model and H2 SQL factories. Supported
declared scalar types are TINYINT, SMALLINT, INT, BIGINT, DECIMAL, NUMERIC, REAL,
DOUBLE, BOOLEAN, CHAR, VARCHAR, NCHAR, NVARCHAR, BINARY, VARBINARY, DATE, TIME,
TIMESTAMP, TIME_WITH_TIMEZONE and TIMESTAMP_WITH_TIMEZONE. Floating primary keys
are refused. Declared binary columns require an explicit length; changing actual
bytes through fixed-width zero padding is refused too. Other types require a
separate conversion design and fail clearly.
Without declarations TABLE infers supported scalar columns from the stage;
ambiguous labels and types such as untyped NULL require explicit declarations.

Existing tables retain their identity, declared schema, PK and dependent views.
A schema/PK mismatch fails even with fullRefresh: preserve or move the output
aside through a separately reviewed operation before recreating it. Unmanaged
outputs and table/view mode changes are refused. Defaults, identities, generated
columns, domains, extra constraints/indexes, triggers and referencing foreign
keys are rejected before building selected outputs. Catalog preflight is batched
across the selection. VIEW retains CREATE OR REPLACE without FORCE or CASCADE.

### Lineage, transactions and failure

A table comment holds versioned model ownership with catalog/schema/name and an
output UUID. Ownership is distinct from the lineage fingerprint; it is management
evidence, not authentication. Incremental lineage is stored in the automatically
created, reserved `_sqlapp_transform_state` table in each output schema. The
registry's ownership and structure are checked before use. An unmanaged or
modified registry is never adopted. A recreated output UUID cannot reuse an old
lineage row. Missing/changed incremental lineage requires reviewed fullRefresh.
Publishing the same output as TABLE clears its incremental lineage atomically.

H2 DDL commits independently. The Runner therefore requires auto-commit and
reports `transactional() == false`: later models or data tests cannot roll back
previous publications. For each TABLE/INCREMENTAL model, target row changes and
lineage updates share one internal DML transaction. An acknowledged rollback
preserves existing rows and lineage. No distributed transaction, whole-run
rollback, shared source snapshot or concurrent-writer safety is promised. Callers
must exclusively coordinate output writers and schema changes.

Initial output/registry creation and ownership comments are separate DDL steps.
A failed first build can leave a managed empty table, an empty registry or an
unmarked object. Inspect these before retrying; unmarked objects are not adopted.
Existing outputs are never dropped to work around dependencies.

`H2ModelPublicationException` exposes COMMIT_UNCERTAIN, ROLLBACK_UNCONFIRMED,
PUBLISHED_CLEANUP_FAILED or PUBLISHED_CONNECTION_RESTORE_FAILED. Reports preserve
these safe categories without driver row values. A failed commit acknowledgement
is not proof of rollback. After an unconfirmed rollback, the executor neither
enables auto-commit nor executes cleanup DDL, since either could commit pending
writes. Close/discard that connection; its local stages disappear on close.
Inspect rows, ownership, lineage and the run report before a reviewed retry.
There is no automatic recovery. A cleanup failure after commit does not imply
that publication was undone.

### 日本語

H2 2.xはVIEW／TABLE／INCREMENTALに対応します。既存のタスク・Command・Runnerと
YAMLを使い、新しい必須設定はありません。実行検証はH2 2.3.232で行い、H2 1.xの
既存Resolverには影響しません。スキーマと入力は事前作成し、出力識別子は引用します。
宣言列とSELECT別名は大文字小文字を区別せず一意に対応させ、宣言した名前で出力します。
CASE_INSENSITIVE_IDENTIFIERSとIGNORECASEはfalseが必要です。ファイルの直接参照とVIEWの
パラメーターは未対応ですが、TABLEとINCREMENTALは既存のパラメーターと
isIncremental分岐を利用できます。

TABLEは全行を置換し、INCREMENTALは宣言PKで追加・更新します。複合PK・空デルタに
対応し、対象外行は維持します。削除伝播はありません。SELECTを接続ローカルの
一時表へ一度だけ評価し、列・型の可逆変換・長さ・NULL・重複キーを検証した同じ行を
公開します。丸めや切り捨ては拒否し、意図的な変換はSELECTに記述します。
SchemaモデルとH2のSQL factoryで列定義を生成します。対応型は上記のスカラー型で、
浮動小数点PKは拒否します。宣言するバイナリ列には長さを要求し、固定長のゼロ埋めで
実際のバイト列が変わる変換も拒否します。TABLEの型推論は対応型に限り、曖昧な列やNULL型は宣言が必要です。

既存TABLEはDROPせず、実体・列・PK・依存VIEWを維持します。列／PKの変更は
fullRefreshでも自動適用しません。別途確認した操作で既存出力を保全・退避してください。
無管理出力、TABLE／VIEW間の切替、デフォルト・identity・生成列・domain・追加の
制約／索引・トリガー・参照FKがある出力は拒否します。既存出力のカタログ検査は一括実行します。

所有権コメントはcatalog・schema・モデル名と出力UUIDを持ち、認証には使いません。
lineageは各出力スキーマの予約表`_sqlapp_transform_state`へ自動保存します。
管理表の所有権と構造も検査し、無管理・変更済みの表は流用しません。出力の再作成時には
古いUUIDのlineageを使いません。lineage欠落・変更には確認済みのfullRefreshが必要です。
同じ出力をTABLEとして公開すると、古い増分lineageも同時に消去します。

H2のDDLは個別commitするためauto-commitを要求し、実行結果のtransactional()はfalseです。
各TABLE／INCREMENTALの行とlineageは1つの内部DMLトランザクションで公開します。
rollbackが確認できた場合は既存行とlineageを保ちますが、後続モデルやデータテストの失敗で
先行公開を取り消しません。全体rollback・共通の入力スナップショット・同時書込みは保証せず、
出力書込みとスキーマ変更は呼出側で排他調整してください。

初回の表作成とコメント保存は別DDLです。初回失敗後に管理対象の空表・管理表や無印の
オブジェクトが残る場合があるため、再実行前に確認してください。無印出力は自動取得しません。
commit応答不明、rollback未確認、公開後のcleanup失敗、接続状態の復元失敗は
H2ModelPublicationExceptionで区別し、行の値を含まない分類をレポートに残します。
rollback未確認時は暗黙commitを防ぐためauto-commit復元とDROPを行いません。
接続を破棄し、行・所有権・lineage・レポートを確認してから再実行してください。
自動復旧は行いません。

## Explicit checkpoints

For H2 1.x and 2.x, generate a checkpoint of the connected database with
`dialect.createSqlFactoryRegistry().createSqlRequired(SqlType.CHECKPOINT)`.
The single returned operation is tagged `CHECKPOINT` and contains plain
`CHECKPOINT`. Catalog and Table targets are unsupported: the operation does
not switch databases or infer a database from a model name.

The factory generates SQL only. The caller owns execution, permissions,
connections and transactions. Native checkpoint semantics apply; the generator
adds no transaction, shutdown or compaction statements. Advanced variants
(`SYNC`, `DEFRAG` or a duration) are not selected automatically.
See the [H2 checkpoint documentation](https://h2database.github.io/html/commands.html#checkpoint).

A disposable file-database test with H2 2.3.232 verifies that caller changes
can still be rolled back after CHECKPOINT.
