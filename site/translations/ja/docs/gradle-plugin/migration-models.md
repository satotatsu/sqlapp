# 移行モデル Gradle タスク {#migration-model-gradle-task}

[ドキュメント一覧](../README.md) · [Gradleプラグイン](README.md)

移行モデルは、テーブルまたはビューを定義する 1 つの `SELECT` ステートメントです。モデルは名前で相互に参照し、sqlapp がビルド順序を計算し、セット全体が 1 つのデータベース エンジン内にビルドされます。**DuckDB** はトランザクション内の構築とCSV／Parquetの直接読み取りに対応します。**ClickHouse 24.8以降** はモデルごとに独立して公開するVIEW／TABLE／INCREMENTALモデルに対応します。[ClickHouseモデル](#clickhouse-models)を参照してください。**PostgreSQL 10以降** はトランザクション内で構築できます。[PostgreSQLモデル](#postgresql-models)を参照してください。モデルSQLは選択したエンジンの構文を使います。

**SQL Server 2016以降** はVIEW／TABLE／INCREMENTALをトランザクション内で構築できます。既定はrowstoreで、任意でcolumnstoreを指定できます。[SQL Serverモデル](#sql-server-models)を参照してください。

## Staged Migration {#staged-migration}

Schema Modernization with Staged Migration（段階移行によるスキーマのモダナイゼーション）は、作業用DBを経由して、既存のスキーマから新しいスキーマへデータを移します。次の3段階で進めます。

1. **Load**：移行元（レガシー）のデータを作業用DBへコピーするか、参照できるようにします。
2. **Transform**：移行モデルで新しいスキーマのテーブルを構築し、単体テストとデータテストで確認します。
3. **Publish**：テスト済みのテーブルを、既存の転送タスクまたはバルク移行タスクで移行先へロードします。

```mermaid
flowchart LR
    S[("Source schema<br/>(legacy)")]
    subgraph W["Work database"]
        R["Loaded source tables"] -->|"Transform:<br/>models, unit and data tests"| N["New schema tables"]
    end
    T[("Target schema<br/>(new)")]
    S -->|Load| R
    N -->|Publish| T
```

このページで説明するのはTransformの段階で、単独でも実行できます。[`runMigrationPipeline`](#one-job-runmigrationpipeline)は3段階を1つのジョブとして実行します。[転送タスクのエンドツーエンド](#end-to-end-with-the-transfer-task)では、同じ流れを個別のタスクで示します。

## `executeMigrationModels` {#executemigrationmodels}

```groovy
dependencies {
    runtimeOnly 'com.sqlapp:sqlapp-core-duckdb:<sqlapp-version>'
    runtimeOnly 'org.duckdb:duckdb_jdbc:<duckdb-version>'
}

executeMigrationModels {
    configurationFile = file('migration/models.yaml')
    dataSource { jdbcUrl = 'jdbc:duckdb:build/migration/work.duckdb' }
}
```

Java プラグインを使用しないビルドでは、[はじめに](getting-started.md) で説明されているように、明示的な構成を通じてこれらを提供します。

タスクは最初に単体テストを実行し、すべてのテストに合格した場合にのみモデルを構築してから、構築されたモデルの [データテスト](#data-tests) を実行します。

 | プロパティ | 種類 | 必須 | 既定 | 説明 | 
|---|---|---:|---|---|
 | `configurationFile` | `RegularFileProperty` | はい | — | 型式 YAML | 
 | `dataSource` | データソースブロック | はい | — | モデルを構築するエンジン。DuckDB、ClickHouse、PostgreSQL |
 | `stateFile` | `RegularFileProperty` | no | — | ビルド完了後に書き込まれた状態成果物 | 
 | `modifiedOnly` | `Property<Boolean>` | はい | `false` | `stateFile` 以降に変更されたモデルとそのダウンストリーム モデルのみをビルドします | 
 | `unitTestsEnabled` | `Property<Boolean>` | はい | `true` | ビルドする前に単体テストを実行する | 
 | `testOnly` | `Property<Boolean>` | はい | `false` | 単体テストを実行して何もビルドしない | 
 | `dataTestsEnabled` | `Property<Boolean>` | はい | `true` | 構築したモデルを検証する。ロールバックはエンジンのトランザクション対応による | 
 | `fullRefresh` | `Property<Boolean>` | はい | `false` | すべての行から [インクリメンタルモデル](#incremental-models) を再構築します | 
| `strictReferences` | `Property<Boolean>` | はい | `false` | 参照なしでリレーションを読むと構築前に失敗。YAML の同名キーでも有効 |
 | `targetMappingFile` | `RegularFileProperty` | no | — | 完全なビルド後に書き込まれた、[宣言された列の型](#declared-columns) による名前マッピングの転送 | 

## 構成 {#configuration}

```yaml
sources:
  - name: raw_customer
    file: data/customer.csv        # relative to this YAML
  - name: raw_order
    table: main.raw_order          # table that already exists in the engine

models:
  - name: stg_customer             # view is the default
    query: |
      SELECT id, upper(name) AS name
      FROM /*$source*/raw_customer
  - name: customer_sales
    sql: models/customer_sales.sql # relative to this YAML
    materialized: table
    parameters:
      minimumAmount: 100
```

 | キー | 説明 | 
|---|---|
 | `models[].name` | リレーション名とノード ID。文字、数字、`_` および `$`。大文字と小文字を無視する固有の | 
 | `models[].sql` / `query` | SQL ファイルまたはインライン SQL;正確に 1 つが必要です | 
 | `models[].materialized` | `view` (デフォルト) または `table` | 
 | `models[].schema` | オプションのスキーマ。行方不明時に作成される | 
 | `models[].parameters` | SQL の sqlapp コメント テンプレート パラメーターの値 | 
| `strictReferences` | `true` は参照なしでモデル・ソースを読むと構築前に失敗 |
 | `sources[].table` | 既存のテーブル、`table` または `schema.table`。名前にドットが含まれる場合は、`schema` を個別に使用してください | 
 | `sources[].file` | データ ファイルはその場で読み取られます。 `data/*.parquet` などのグロブがエンジンに渡されます | 
 | `sources[].format` | ファイル拡張子が識別できない場合は、`parquet`、`csv`、`tsv`、または `json` | 

不明なキーは拒否されます。

## モデル SQL と参考資料 {#model-sql-and-references}

モデル SQL は、通常の sqlapp コメント テンプレートです。参照は、置換コメントの後にプレースホルダー識別子が続くものであるため、モデル構築済みのデータベースに対して通常の SQL として実行できます。

```sql
-- models/customer_sales.sql
WITH big AS (
  SELECT customer_id, amount
  FROM /*$ref*/stg_order
  WHERE amount >= /*minimumAmount*/0
)
SELECT c.id, c.name, sum(big.amount) AS total
FROM /*$ref*/stg_customer c
JOIN big ON big.customer_id = c.id
GROUP BY c.id, c.name
```

- `/*$ref*/placeholder` は最後の部分を名前に持つモデルを読み、依存関係にします。ビルド順は参照だけで決まります。`staging.stg_order` などの修飾名は、モデルが `schema` を指定していればそのスキーマを使います。
- `/*$source*/placeholder` は宣言ソースを読みます。ソース名かテーブル（`erp.orders`、一意なら `orders`）を指定できます。
- 長形式 `/*$ref('model')*/placeholder` と `/*$source('source')*/placeholder` は名前を明示します。開発用テーブルなどプレースホルダーが異なる場合に使います。ファイルソースはテーブル名を持たないのでソース名を使います。
- プレースホルダーは実際のリレーションに置換されます。修飾（`main.raw_order`）または二重引用符を使用できます。
- 参照は SQL 内だけで認識し、コメントや文字列内では依存関係になりません。行コメントでは評価前に参照のコメント記号を除去し、コメントアウトした SQL を実行させません。
- `/*minimumAmount*/0` などは従来どおり `parameters` の値を使います。`ref` と `source` は予約名です。
- `CREATE` 文への埋め込みのため、コメントが続く場合も末尾の `;` は除去します。

不明な参照、一致しない・複数一致するソース、`ref` でのソース参照（逆も同じ）、自己参照、重複名、循環依存は接続前に拒否します。データテストの参照も同様です。

名前だけで読んだリレーションは依存関係にならず、後で構築されたり変更がリネージに伝わらなかったりします。`FROM`、`JOIN`、`FROM` リストのカンマの後に他モデル・自己・宣言ソースのテーブルがあると、`Model report reads model stg_order as stg_order without a reference ...
Write /*$ref*/stg_order.` などを警告して続行します。パイプラインは `MODELS` ステップに警告を追加します。字句検査なので CTE 名、テーブル関数、サブクエリを無視し、動的な名前は見つけられません。

CI などでは YAML 最上位の `strictReferences: true` またはタスクの `strictReferences` を指定すると、接続前に警告を一つのエラーにまとめ、何も構築しません。

短形式と長形式は同じリレーションを構築しますが、フィンガープリントは SQL テキストを含みます。増分モデルまたはその参照先の書き換え後には一度 `fullRefresh` が必要です。`modifiedOnly` は書き換えたモデルを一度再構築します。ファイルソースは解決後のパスでなく YAML のパスで識別するので、移動でフィンガープリントは変わりません。

## マテリアライズとトランザクション {#materialization-and-transactions}

DuckDBの場合：

 | `materialized` | 声明 | 行動 | 
|---|---|---|
 | `view` | `CREATE OR REPLACE VIEW` | クエリのみを保存します | 
 | `table` | `CREATE OR REPLACE TABLE ... AS` | 実行ごとにすべての行を置き換えます | 
 | `incremental` | `INSERT ... ON CONFLICT DO UPDATE` | 主キーによって新しい行をマージします。 [インクリメンタルモデル](#incremental-models)を参照 | 

ビューとテーブルの間で変更されるリレーションは削除され、再作成されます。

DuckDBの実行は1つのトランザクションです。モデルは依存関係の順序で構築され、すべての [データテスト](#data-tests) が同じ接続上で実行され、トランザクションはすべてのモデルが構築され、`error` テストが失敗しなかった場合にのみコミットされます。それ以外の場合は、増分テーブルにマージされた行や記録されたフィンガープリントを含め、実行によって変更されたすべてがロールバックされるため、エンジンは最後に成功した実行の状態を保持します。最初に失敗したモデルはビルドを停止します。次のモデルは `SKIPPED` として報告され、すでにビルドされているモデルは `ROLLED_BACK` として報告されます。 `stateFile` と `targetMappingFile` はコミット後にのみ書き込まれます。

### ClickHouseモデル {#clickhouse-models}

同じタスクとYAMLを、ClickHouse接続で使用できます。

```groovy
dependencies {
    runtimeOnly 'com.sqlapp:sqlapp-core-clickhouse:<sqlapp-version>'
    runtimeOnly 'com.clickhouse:clickhouse-jdbc:<clickhouse-jdbc-version>:all'
}

executeMigrationModels {
    configurationFile = file('migration/models.yaml')
    dataSource { jdbcUrl = 'jdbc:clickhouse:http://localhost:8123/analytics' }
    stateFile = file('build/migration/clickhouse-model-state.json')
}
```

Atomicデータベースとauto-commit接続が必要です。指定したデータベースがなければAtomicとして作成します。TABLEモデルは別のMergeTreeステージを構築し、宣言列のNULL・テキストのUTF-8妥当性・文字列／バイナリ長・値を失わない型変換・論理キー重複を公開前に検証します。SELECTはステージへ一度だけ評価します。論理主キーは今回の構築に対する検証であり、公開後の書き込みを防ぐリレーショナル制約ではありません。VIEWも別ステージを使用します。既存の出力はAtomicのEXCHANGE、存在しない出力はRENAMEで1つずつ公開します。

既存の出力先に依存マテリアライズドビューや行ポリシーがある場合、選択したどのモデルも
変更する前に拒否します。選択全体を集合ベースのカタログクエリで検査し、データベースと
テーブルの組を正確に照合します。別スキーマにある同名の未選択テーブルは対象外です。
公開直前にも再検査するため、構築中に追加された保護対象も拒否します。ポリシーの削除や
依存ビューを別UUIDへ付け替える操作は行いません。再構築の前に明示的に解決してください。
これらの検査は同時書き込みやDDLをロックしません。

公開前にターゲットのUUIDとDDLフィンガープリントを再検査します。公開前の通常の失敗では、
UUIDで所有を確認できるステージだけを削除します。EXCHANGE/RENAMEの例外では、
サーバーで変更が完了していても応答を失った可能性があるため、全ステージを保持します。
JavaからはClickHouseModelPublicationException.details()で構造化された情報を取得できます。
runner／パイプラインのメッセージにも、行の値・SELECT本文・生のドライバーメッセージを含めず、
名前とUUIDの復旧情報を残します。

| 状態 | 復旧上の意味 |
| --- | --- |
| UNCERTAIN | 公開を試行したものの未確認です。再試行・削除の前にターゲットと公開ステージのUUIDを調べます。 |
| PUBLISHED_CLEANUP_FAILED | 新しい出力の公開は確認済みですが、削除の失敗またはUUIDの相違がありました。 |
| NOT_PUBLISHED_RETAINED | 公開は試行しておらず、安全に削除できなかったステージがあります。 |

実際のオブジェクトをoriginalTargetUuidとreplacementUuidで照合してください。
公開を試行していない場合、replacementUuid/publishingStageはnullです。
ステージのcreatedUuidは最初に構築したオブジェクトを表し、EXCHANGE後の同名ステージには
旧ターゲットが存在する場合があります。observedUuidは削除時点の観測値にすぎません。
応答を失ったRENAME/DROPにより、名前が既になくなっている場合もあります。失敗と報告された
モデルが公開済みの可能性もあり、新しい実行で以前の保持ステージを削除することはありません。
検査は楽観的で、書き込みロックや共有のデータスナップショットはありません。同時書き込み・
実行は外部で調整してください。プロセス終了が結果保存より先に起こることもあるため、
その場合はネイティブメタデータと_sqlapp_model_ステージを手動で調べます。
自動ロールバックや自動復旧は提供しません。

ClickHouseの増分モデルは、後述する宣言列、主キー、条件付きSQL、fullRefreshを使います。新しい行を検証し、既存行とキーでマージした完全な置換ステージを構築して、系譜フィンガープリントとともに1回のEXCHANGEで公開します。複合キー、更新、追加に対応し、同じ差分を再試行してもキーは重複しません。既存行とスキーマも検証し、有限値でない浮動小数点キーは拒否します。系譜がない場合や変更された場合は、選択したモデルを1つでも公開する前にfullRefreshを要求します。空の差分は既存行を維持し、全件更新は空の結果を含めて全行を置換します。増分実行では既存のテーブル構造をコピーし、ネイティブのインデックス、プロジェクション、物理設計を維持します。

増分実行ごとに出力テーブル全体を書き直すため、対応するストレージとI/Oのコストがかかります。出力モデルは通常のMergeTreeテーブルに限り、特殊なMergeTreeエンジンは拒否します。TABLEの再構築と全件更新は出力スキーマ全体をモデルから作り直すため、手動で追加した物理設計を維持しません。大きな数値とバイナリのパラメーターは構築と単体テストの両方で型付きJDBC式を使い、型のない数値リテラルの丸めやUTF-8への変換を避けます。
実行全体のトランザクションや共有するソースのスナップショットはありません。後続の構築やデータテストが失敗しても、それまでの公開結果は残ります。SUCCESSは公開済み、FAILEDは失敗モデル、後続はSKIPPEDを示し、ROLLED_BACKとは報告しません。Javaの結果は`transactional()`と`hasPublishedModels()`を公開し、失敗時にも永続化済みの変更を確認できます。構築後のデータテストは実行を失敗にできますが、モデルの公開は取り消せません。

`stateFile`と`targetMappingFile`は全体成功時だけ更新します。状態成果物は同じエンジン・データベース専用にしてください。再試行では選択したモデルを再構築し、SELECTの途中からは再開しません。同時実行やモデル出力への他の書き込みは外部で調整してください。タスクはデータベース全体のロックを取りません。

生成する移行先マッピングは、別のエンジンへコピーする際も宣言した文字列型と小数型の契約を維持します。宣言したテキストはUTF-8として厳密に復号します。トランザクションを持たないClickHouseの移行元は外側のトランザクションなしで読み取るため、転送の各クエリで共有するスナップショットは保証しません。

ファイルソースの直接読み取り、既存のTABLE／VIEW間の種別変更、Atomic以外のデータベースは未対応です。未対応の計画は公開前に失敗します。`executeMigrationModels`で単独実行するか、`runMigrationPipeline`で一連の処理を実行できます。[ClickHouseパイプライン](#clickhouse-pipeline)を参照してください。

### エラーメッセージ {#failure-messages}

データベースのメッセージには、キャストできない文字列など、行の値が含まれる場合があります。そのため、失敗したモデルやテストクエリはそのメッセージを除いて報告します。ログ、エラー、レポートには、エラーの種類、例外型、SQLSTATE、エラーコードを記録します（例：`Conversion Error (SQLException, SQLSTATE 22018, error
code 0)`）。完全なメッセージを見るにはエンジンでステートメントを実行してください。SQL自体のエラーはデータではなくステートメントに関する内容なので、メッセージを保持します。DuckDBでは `Parser`、`Syntax`、`Catalog`、`Binder`、`Not implemented`、`Permission` が該当し、存在しないテーブルなどが例です。

## 宣言された列 {#declared-columns}

`table` モデルは、出力列と主キーを宣言できます。宣言はオプションですが、存在する場合はすべての列に対する契約になります。クエリは宣言された列を正確に返す必要があります。内部モデルを宣言しないままにして、別のデータベースにロードされるすべてのモデルを宣言します。

```yaml
models:
  - name: CUSTOMER_SALES
    materialized: table
    sql: models/customer_sales.sql
    columns:
      - name: CUSTOMER_ID
        type: INT
      - name: NAME
        type: VARCHAR(50)
        notNull: true
      - name: TOTAL
        type: DECIMAL(12,2)
    primaryKey: [CUSTOMER_ID]
```

`type` は、転送マッピング ファイルと同じ表記法で、オプションの長さとスケールを備えた sqlapp `DataType` です。 CHAR、VARCHAR、NCHAR、NVARCHARには長さが必要です。 YAML フロー スタイルでは、カンマを含むタイプを引用符で囲みます: `{name: TOTAL, type: "DECIMAL(12,2)"}`。

モデル クエリは一時テーブルに対して 1 回実行されます。そこで行がチェックされ、宣言された列、NOT NULL 制約、主キー、文字列の長さチェックを使用して作成されたテーブルに同じ行が挿入されます。適合しない行は、ターゲットに到達する前にモデルに失敗し、前のテーブルが保持されます。

- 宣言された型が変更するか保持できない値: 宣言されたスケールよりも小数桁が多い DECIMAL、整数型としては小数または大きすぎる数値、正確な値がスケールよりも多くの桁を持つ `0.1 + 0.2` などの DOUBLE、DATE の時間を含む TIMESTAMP、宣言された型の正規形式ではないテキスト。
- 宣言された長さより長い文字列。
- `notNull` 内の NULL、主キー列、または重複キー。
- 宣言されていない列、または宣言されていない列を返すクエリ。

値は、宣言された型にキャストして同じ値を返すときに受け入れられるため、整数を拡張したり、末尾のゼロを削除したり、`'2026-11-20'` を DATE として解析したりしても問題ありません。値を変更する変換はモデル SQL に属し、そこで表示および確認できます。

```sql
SELECT customer_id, ROUND(total, 2) AS total, CAST(ordered_at AS DATE) AS order_date
FROM /*$ref*/stg_order
```

エラーでは、モデル、列、行数、タイプの名前が示されます。データ値は含まれていません。主キー列は常に NOT NULL です。

DuckDB はタイプ、NOT NULL および主キーを保持しますが、文字列の長さは保持しません (`VARCHAR(n)` は DuckDB には影響しません)。 `targetMappingFile` を使用すると、タスクは宣言された型を転送名マッピングとして書き込み、ターゲットへの転送でその型を使用して列を作成します。次のセクションを参照してください。

## 単体テスト {#unit-tests}

単体テストでは、実際の入力ではなく、インライン行に対して 1 つのモデル クエリを実行します。データベースには何も作成されません。

```yaml
unitTests:
  - name: sums-orders-above-minimum
    model: customer_sales
    given:
      stg_customer:
        columns: [id, name]
        rows:
          - [1, ALICE]
          - [2, BOB]
      stg_order:
        sql: SELECT * FROM (VALUES (1, 150), (1, 50), (2, 99)) AS v(customer_id, amount)
    expect:
      rows:
        - [1, ALICE, 150]
    # ordered: true
```

- `given` には、モデルごとに 1 つのフィクスチャが含まれ、テストされたモデル参照のソースが含まれる必要があります。その他のフィクスチャは含まれません。
- フィクスチャは、`columns` と `rows`、または `sql` のいずれかです。リテラル行には、エンジンが数値、ブール値、テキストから推測した型のみが保持されます。日付や小数など、正確な型が重要な場合は、明示的なキャストで `sql` を使用します。
- `expect.rows` はクエリ列の順序でテキストとして比較されます。 YAML 形式がデータベース テキストと異なる `'1.50'` などの値を引用符で囲みます。 `ordered: true` でない限り、行の順序は無視されます。
- フィクスチャは、参照にちなんで名付けられた共通テーブル式として提供されるため、モデル内のテーブル エイリアスと列修飾子は引き続き機能します。

## データテスト {#data-tests}

単体テストでは、SQL をフィクスチャに対してチェックします。データ テストでは、構築されたモデルを実際のデータと照合してチェックします。各ルールは、それを破る行のクエリであり、何もない場合はテストに合格します。

```yaml
models:
  - name: ORDER_FACT
    materialized: table
    query: ...
    dataTests:
      - notNull: [CUSTOMER_ID, AMOUNT]
      - unique: [ORDER_ID]
      - acceptedValues: {column: STATUS, values: [NEW, SHIPPED]}
      - relationships: {column: CUSTOMER_ID, to: customer, field: ID}
      - expression: AMOUNT >= 0
      - rowCount: {min: 1}
      - name: no-cancelled
        severity: warn
        sql: SELECT * FROM /*$ref*/ORDER_FACT WHERE STATUS = 'CANCELLED'
```

 | ルール | 失敗した行 | 
|---|---|
 | `notNull: [columns]` | いずれかの列に NULL がある行 | 
 | `unique: [columns]` | 複数回出現するキー。 NULL を持つキーは比較されません | 
 | `acceptedValues: {column, values}` | リスト外の NULL 以外の値。 `notNull` を追加して NULL を拒否します | 
 | `relationships: {column, to, field}` | モデルまたはソース `to` に一致する行がない非 NULL 値。複合キーの場合は `columns` および `fields` | 
 | `expression: condition` | 条件が true ではない行 (NULL を含む) | 
 | `rowCount: {min, max}` | 行数が範囲外です。どちらの境界もオプションです | 
 | `sql: query` | クエリが返す行。 `$ref` および `$source` はモデルと同様に機能します | 

各テストにはルールが 1 つだけあります。 `name` は、モデル、ルール、およびその列 (`ORDER_FACT.unique(ORDER_ID)` など) のデフォルトであり、一意である必要があります。 `severity: error` (デフォルト) はタスクに失敗します。 `severity: warn` はレポートのみです。実行できないテスト クエリは、重大度に関係なくタスクは失敗します。ルールによって命名された列は、モデル [列を宣言します](#declared-columns) のときに宣言する必要があります。

テストは全モデルの構築後、ビルドと同じ接続で実行するため、テスト対象より後で構築したモデルを含め、その実行のすべてのモデルを読み取れます。`error` テストが失敗するとタスクが失敗します。DuckDBでは全モデルをロールバックし、ClickHouseでは前述のとおり公開済みモデルを維持します。テストクエリの失敗はトランザクションを中止する場合があり、以後のテストは `NOT_RUN` と報告します。ログとエラーにはテストごとの不一致行数を示し、値は示しません。テストクエリの失敗は[エラーメッセージ](#failure-messages)に従って報告します。`modifiedOnly` でもすべてのデータテストを実行するため、モデルを再構築しなくても変更したテストは実行します。

## インクリメンタルモデル {#incremental-models}

増分モデルはDuckDBとClickHouseに対応します。DuckDBは既存テーブルを更新し、ClickHouseは下記のとおり全体を再構築して置換します。[ClickHouseモデル](#clickhouse-models)も参照してください。

インクリメンタル モデルはテーブルを保持し、テーブルに追加します。 dbt と同様に、モデル SQL は追加する行を選択し、マテリアライゼーションによってそれらがマージされます。

```yaml
models:
  - name: ORDER_FACT
    materialized: incremental
    columns:
      - {name: ORDER_ID, type: INT}
      - {name: AMOUNT, type: "DECIMAL(12,2)"}
      - {name: UPDATED_AT, type: TIMESTAMP}
    primaryKey: [ORDER_ID]
    query: |
      SELECT ORDER_ID, AMOUNT, UPDATED_AT FROM /*$ref*/stg_order
      /*if isIncremental*/
      WHERE UPDATED_AT > (SELECT max(UPDATED_AT) FROM /*$ref*/ORDER_FACT)
      /*end*/
```

- インクリメンタル モデルには、宣言された列と主キーが必要です。
- これは、それ自体への参照を含む独自の既存のテーブルを読み取ります。これは、増分モデルのみが行うことができます。
- テンプレート パラメーター `isIncremental` は、テーブルがすべての行から作成される場合は `false` となり、行が追加される場合は `true` になります。
- 最初の実行、または `fullRefresh` を使用した実行では、すべての行からテーブルが構築されます。後の実行では、選択された行が一度ステージングされ、NULL と、宣言された型によって変更される可能性のある重複したキーと値 (カウントのみ、値なし) が拒否され、主キーによって行がマージされます。つまり、既存のキーが更新され、新しいキーが挿入されます。
- 行は決して削除されません。ソースから削除された行は、`fullRefresh` までテーブルに残ります。

**変更された定義。** テーブル コメントには、リネージ フィンガープリント (`sqlapp-model:1:sha256:…`) が記録されます。これは、直接または上流モデルを通じて読み取られるモデル、すべてのモデルとソースの定義ですが、行は記録されません。上流の計算、宣言された列、ソースのテーブルなど、それらのいずれかに変更を加えると、古い定義によって計算された古い行が残ることになります。その後、実行が停止し、`fullRefresh` を要求します。また、手書きのテーブルなど、読み取り可能な指紋のないテーブルでも停止します。 SQL は正規化されていません。変更されたコメントまたは空白も変更としてカウントされます。無関係なモデルへの変更は変更されません。

**データが遅れました。** 最新のタイムスタンプのフィルターは、古いタイムスタンプで遅れて到着する行をスキップします。重なっているウィンドウを再度読み取ります。キーによるマージにより、これが安全になります。

```sql
/*if isIncremental*/
WHERE UPDATED_AT > (SELECT max(UPDATED_AT) - INTERVAL 3 DAY FROM /*$ref*/ORDER_FACT)
/*end*/
```

**失敗した後。** モデルまたは `error` データ テストが失敗すると、マージされた行がロールバックされるため、テーブル内の最新のタイムスタンプは移動せず、次回の実行で同じ行が再度選択されます。

単体テストでは、デフォルトで最初のビルドとして増分モデルが実行されます。 `incremental: true` を使用すると、行が追加されたときと同じように実行され、モデルにちなんで名付けられたフィクスチャは既存のテーブルを表します。

```yaml
unitTests:
  - name: adds-newer-rows
    model: ORDER_FACT
    incremental: true
    given:
      stg_order: {sql: "SELECT 1 AS ORDER_ID, 10.00 AS AMOUNT, TIMESTAMP '2026-01-02' AS UPDATED_AT"}
      ORDER_FACT: {sql: "SELECT TIMESTAMP '2026-01-01' AS UPDATED_AT"}
    expect:
      rows:
        - [1, '10.00', '2026-01-02 00:00:00.0']
```

## 変更されたものだけを構築する {#building-only-what-changed}

```groovy
executeMigrationModels {
    configurationFile = file('migration/models.yaml')
    stateFile = layout.buildDirectory.file('migration/models-state.json')
    modifiedOnly = true
    dataSource { jdbcUrl = 'jdbc:duckdb:build/migration/work.duckdb' }
}
```

`stateFile` は、すべてのモデルのフィンガープリント (その SQL、実体化、スキーマ、パラメーター、および読み取ったソースの定義) を記録します。 `modifiedOnly` では、追加または変更されたモデルとその下流のすべてのみが構築されます。選択されていない上流関係は、エンジン内にすでに存在している必要があります。 `modifiedOnly` には既存の `stateFile` が必要です。最初にそれなしで一度実行してください。

フィンガープリントが変更されたということは、*定義*が変更されたことを意味します。新しいソース データは検出されないため、定期的なデータ更新のために `modifiedOnly` をオフにしておきます。

## 転送タスクのエンドツーエンド {#end-to-end-with-the-transfer-task}

モデル ステップは 2 つの `transferDatabase` ジョブの間にあります。 DuckDB は最初のジョブのターゲットであり、2 番目のジョブのソースです。

```groovy
tasks.register('loadWork', TransferDatabaseTask) {      // source -> DuckDB
    configurationFile = file('migration/load.yaml')
    sourceDataSource { jdbcUrl = 'jdbc:oracle:thin:@source/app' }
    dataSource { jdbcUrl = 'jdbc:duckdb:build/migration/work.duckdb' }
}
executeMigrationModels {                                  // models in DuckDB
    configurationFile = file('migration/models.yaml')
    dataSource { jdbcUrl = 'jdbc:duckdb:build/migration/work.duckdb' }
}
tasks.register('unloadWork', TransferDatabaseTask) {    // DuckDB -> target
    configurationFile = file('migration/unload.yaml')
    sourceDataSource { jdbcUrl = 'jdbc:duckdb:build/migration/work.duckdb' }
    dataSource { jdbcUrl = 'jdbc:postgresql://target/app' }
}
```

```yaml
# load.yaml
formatVersion: 1
source: src
target: work
tables: [CUSTOMER, ORDERS]
schemaMode: CREATE_MISSING
```

```groovy
executeMigrationModels {
    configurationFile = file('migration/models.yaml')
    targetMappingFile = layout.buildDirectory.file('migration/model-types.yaml')
    dataSource { jdbcUrl = 'jdbc:duckdb:build/migration/work.duckdb' }
}
```

```yaml
# unload.yaml
formatVersion: 1
source: work
target: dst
tables: [CUSTOMER_SALES]
schemaMode: CREATE_MISSING
mappingFile: ../build/migration/model-types.yaml   # relative to this file
```

行は、DuckDB アペンダーを使用して DuckDB に書き込まれます ([バルク INSERT](../data/bulk-insert.md#duckdb) を参照)。 [直接転送](direct-transfer.md) で説明されているように、各転送にはレビュー済みの `expectedConfigurationFingerprint` および `allowExecution` が依然として必要です。

どちらの転送でも、コピーされた行が検証されます。 DuckDB は、JDBC を介した SERIALIZABLE 分離を提供しません。その REPEATABLE READ はスナップショット分離であり、DuckDB Dialectが宣言および検証で使用します。

ターゲット テーブルは、宣言された型 NOT NULL と主キーを取得します。宣言された列なしでロードされたモデル テーブルには文字列の長さがなく、ターゲット テーブルの作成は失敗します。列を宣言するか、ターゲット テーブルを自分で作成して `schemaMode: REQUIRE_EXISTING` を使用します。

## 既存のテーブルへのパブリッシュ {#publishing-into-existing-tables}

`targetMappingFile` によって書き込まれたマッピングは、すべてのテーブルをコントラクト (`contract: true`) としてマークします。ターゲットテーブルがすでに存在する場合、転送は、何かが書き込まれる前に、レビュー中にそのテーブルをコントラクトと照合してチェックし、問題が見つかるたびに停止します。

 | 契約書 | 既存のターゲットテーブルには次のものが必要です | 
|---|---|
 | `VARCHAR(n)`, `CHAR(n)` | 少なくとも `n` の文字列、または無制限の文字列 | 
 | `DECIMAL(p,s)` | 少なくとも `s` および少なくとも `p - s` 整数桁のスケール。常に保持できる `s = 0` および `p` のみの整数列 | 
 | `INT`, `BIGINT`, … | 少なくとも同じ幅の整数列、または十分な整数桁を持つ 10 進数 | 
 | `DOUBLE`, `REAL` | 少なくとも同じ幅の浮動小数点列 | 
 | `DATE`, `TIMESTAMP`, `TIME` | `DATE`、`TIMESTAMP`、または `DATETIME`;少なくとも宣言された小数秒 | 
 | NULL 可能な列 | NULL 可能な列 | 
 | 主キー | 主キー列を含まない一意のキーがない | 
 | — | 既定のない NOT NULL 列は他にありません | 

幅の広い列は問題ありません。転送によって作成されるテーブルはコントラクトから作成され、チェックされません。

長さはターゲット自身の単位の数値として比較されます。バイト セマンティクスを備えた Oracle など、バイトをカウントするターゲットは、`VARCHAR2(20)` のチェックを受け入れますが、20 個のマルチバイト文字を含む行を拒否することができます。その行はロードに失敗します。すでにデータを保持しているテーブルにパブリッシュするには、`targetPreparation: STAGED_REPLACE` を使用します。

```yaml
# unload.yaml
formatVersion: 1
source: work
target: dst
tables: [CUSTOMER_SALES, CUSTOMER_NAMES]
schemaMode: CREATE_MISSING
targetPreparation: STAGED_REPLACE
mappingFile: ../build/migration/model-types.yaml
```

行はステージングテーブルにコピーされて検証され、1 つのトランザクションで既存の行を置き換えます。ターゲットが行を拒否すると、トランザクションはロールバックされ、パブリッシュされた行はそのまま残ります。ジョブが新しいモデル用に作成したテーブルは空のままになります。 `STAGED_REPLACE` を使用しない場合、ターゲットは空である必要があり、拒否された行の前にコミットされたチャンクの行が残ります。ターゲットが拒否する代わりに短縮した値は、検証中にソースと一致しないため (`verify: true`、デフォルト)、転送は成功を報告せずに失敗します。

転送ジョブ内のマッピングのすべてのテーブルを選択します。選択したテーブルの外にあるマッピング エントリは拒否されます。

## 1 つのジョブ: `runMigrationPipeline` {#one-job-runmigrationpipeline}

`runMigrationPipeline` は、[Staged Migration](#staged-migration)の3段階、つまりロード転送、単体テストとモデルのビルド（Transform）、公開転送を1つのジョブとして実行します。パイプライン ファイルは 3 つの定義に名前を付けます。パスはそれに対する相対パスです。

```yaml
# migration/pipeline.yaml
formatVersion: 1
load: load.yaml        # optional: source -> DuckDB
models: models.yaml
publish: publish.yaml  # DuckDB -> target, without mappingFile
```

`load` は1つのジョブまたは順番に実行するジョブのリストを指定します。`targetPreparation` はジョブ単位の設定なので、複数のジョブを使うとテーブルごとにロード方法を変えられます。

```yaml
load: [load-incremental.yaml, load-replace.yaml]
```

各テーブルをロードするジョブは1つだけです。2つのジョブに同じテーブルがあれば拒否します。複数のジョブでは、レポートのLOADステップの `jobs` に各ジョブの状態、転送レポート、フィンガープリントを記録します。

関連するテーブルは1つのジョブにまとめてください。1つのジョブは全テーブルを移行元の同じスナップショットから読みますが、ジョブごとのスナップショットは異なる時刻のものです。たとえば、ジョブの間に作成された顧客の注文など、後のジョブの行が、前のジョブでは見えなかった行を参照する場合があります。エンジンのテーブルにはこれを防ぐ外部キーがありません。1つの `INCREMENTAL` ジョブでカーソルのあるテーブルとないテーブルの両方を処理し（ない場合は全体を置換）、種類ごとに分割する必要はありません。複数のジョブを実行する前に、パイプラインは移行元の外部キーを読み、別ジョブのテーブルを参照するものをログとLOADの `detail` に警告として報告します。`relationships` [データテスト](#data-tests)で、そのような行がモデルに入った場合にパブリッシュ前に実行を停止できます。

```groovy
runMigrationPipeline {
    configurationFile = file('migration/pipeline.yaml')
    dataSource { jdbcUrl = 'jdbc:duckdb:build/migration/work.duckdb' }  // engine
    sourceDataSource { jdbcUrl = 'jdbc:oracle:thin:@source/app' }
    targetDataSource { jdbcUrl = 'jdbc:postgresql://target/app' }
    // expectedConfigurationFingerprint = 'sha256:...'
    // allowExecution = true
}
```

 | プロパティ | 種類 | 必須 | 既定 | 説明 | 
|---|---|---:|---|---|
 | `configurationFile` | `RegularFileProperty` | はい | — | パイプラインファイル | 
 | `dataSource` | データソースブロック | はい | — | エンジン。DuckDB、ClickHouse、PostgreSQLデータベース |
 | `sourceDataSource` | データソースブロック | `load`と | — | ロードジョブによって読み取られたデータベース | 
 | `targetDataSource` | データソースブロック | 実行する | — | パブリッシュジョブによって書き込まれたデータベース | 
 | `expectedConfigurationFingerprint` | `Property<String>` | 実行する | — | 承認された指紋 | 
 | `allowExecution` | `Property<Boolean>` | はい | `false` | パイプラインをレビューする代わりに実行する | 
 | `fullRefresh` | `Property<Boolean>` | はい | `false` | すべての行から増分モデルを再構築する | 
| `resumeRun` | `Property<String>` | いいえ | — | 再開する失敗した実行のID。[失敗した実行の再開](#resuming-a-failed-run)を参照 |
 | `previewLoad` | `Property<Boolean>` | はい | `false` | レビュー時だけ、移行元とエンジンに対してロードジョブもレビュー。後述を参照 |
| `strictReferences` | `Property<Boolean>` | はい | `false` | 参照なしでリレーションを読むと構築前に `MODELS` を失敗させる |
| `workspaceDirectory` | `DirectoryProperty` | はい | `build/sqlapp-migration/pipeline` | 実行ごとに 1 つのディレクトリ |

`allowExecution` がない場合、タスクは接続せずに定義を読み取り、承認するフィンガープリントをログに記録します。`previewLoad = true` では、実行時と同様に各ロードジョブを移行元とエンジンに対してレビューしますが、行のコピーや実行の記録はしません。各 `INCREMENTAL` テーブルのウィンドウ（`rows with UPDATED_AT >= …`）やロードジョブをまたぐ外部キーなど、レビューの警告をログに記録します。レビューはワークスペースの `previews` 配下に保持します。この場合は `sourceDataSource` とエンジンの `dataSource` が必要で、`targetDataSource` は使いません。フィンガープリントはパイプラインファイル、両方の転送ジョブ、モデルYAML、SQLファイルを含むすべてのモデル定義を対象とします。変更には新たな承認が必要で、各ステップで定義が引き続き承認済みのものかを確認します。

ステップは順番に実行され、最初の失敗で実行が停止します。

1. **LOAD** はロードジョブを検証付きで順番に実行し、最初のジョブの失敗で停止します。
2. **MODELS** は単体テスト、すべてのモデルの構築、データテストを実行します。トランザクション対応エンジンでは1つのトランザクションを使います。ビルド後に、モデル定義がビルド中に変更されていないかどうかがチェックされます。
3. **DATA_TESTS** は、その構築の [データテスト](#data-tests) を報告します。モデルに何もない場合は `SKIPPED` です。DuckDBでテストが失敗すると、MODELS は `FAILED` と `Rolled back: data tests failed.` になり、実行はここで停止します。
4. **PUBLISH** は、この実行のすべてのモデルが構築され、すべての `error` データ テストに合格した後にのみ開始されます。この実行の宣言された列は、パブリッシュされたテーブルの [コントラクトマッピング](#publishing-into-existing-tables) として実行ディレクトリに書き込まれ、パブリッシュ ジョブはそれを使用して検証とともに実行されます。

ロードジョブとパブリッシュジョブは行を直接コピーする必要があり、検証をオフにしてはなりません。パイプラインが実行の 1 つを提供するため、パブリッシュ ジョブでは `mappingFile` という名前を付けることはできません。パブリッシュ ジョブで `targetPreparation: STAGED_REPLACE` を使用して、既存のテーブルの行を置き換えます。すべての行から増分モデルを再構築するには、タスクに `fullRefresh = true` を設定します。

`STAGED_REPLACE` は、実行の行だけでなく、モデル テーブルのすべての行をパブリッシュします。モデルがコミットされた後に公開が失敗した場合、次の実行では、新しいものをマージしない場合でも、失敗した実行によってマージされた行も公開されます。

失敗した置換ではステージングテーブル (`SQLAPP_STG_…`) が保持され、転送ではそれらが再利用されません。パブリッシュする前に、パイプラインはパブリッシュが失敗した最新の以前の実行を検索し、その転送結果を読み取ります。

- 置換が完了すると (`NOT_STARTED`、`STAGING_FAILED`、`STAGE_VERIFIED`、`ROLLED_BACK`、または `COMMITTED_STAGE_CLEANUP_FAILED`)、ターゲット行が認識され、ステージにはターゲットが必要とするものは何も保持されません。パイプラインは、結果で指定されたステージを削除し、`released staging of run 20261127T… (ROLLED_BACK):
  SQLAPP_STG_…` などの PUBLISH 詳細に記録します。
- `COMMIT_UNCERTAIN` または `ROLLBACK_FAILED` の後、実行は停止します。 [保持されたステージングを比較する](direct-transfer.md#compare-retained-staging-with-gradle) で説明されているようにステージとターゲットを比較し、自分でドロップします。
- 結果に記録されたジョブのフィンガープリントに基づく名前のみが削除され、結果が記録されたデータベース上でのみ削除されます。別のデータベースでは何も削除されません。存在しないステージはスキップされます。

パイプラインの外側では、`TransferStagedReplacement.releaseSettledStage(resultFile,
target)` は保存された `transfer-result.json` に対して同じことを行います。

実行ごとに開始時刻にちなんだ独自のディレクトリを作成し、`pipeline-report.json` を格納します。レポートは各ステップの後に書き換え、状態（`SUCCEEDED`、`FAILED`、`NOT_RUN`、`SKIPPED`）、開始時刻、所要時間、実行した定義のフィンガープリント、転送レビューと結果レポート、件数、失敗メッセージを記録します。失敗後のステップは `NOT_RUN` のままです。エンジン接続のフィンガープリント（`engineIdentity`）も記録します。メッセージは失敗したステップに由来し、データベースのエラーメッセージには失敗した行の値が含まれる場合があります。

### ClickHouseパイプライン {#clickhouse-pipeline}

ClickHouseのエンジン接続で、同じパイプラインYAMLとタスクを使用できます。モデル出力にはAtomicデータベースが必要です。移行元にClickHouseで再現できないリレーショナルキーや制約がある場合などは、意図したネイティブ型で入力データベースと空の入力テーブルを準備してください。代表的なロードジョブは次のとおりです。

```yaml
formatVersion: 1
source: src
target: work
sourceSchema: PUBLIC
targetSchema: analytics
tables: [RAW]
schemaMode: REQUIRE_EXISTING
```

LOADは既定で空テーブルへの初回コピーを行います。CREATE_MISSINGは、既存データベース内にネイティブSQLジェネレーターで表現できるテーブル定義を作成できますが、未対応の移行元制約を捨てることはしません。完全なネイティブCREATE定義の場合も、オブジェクトの識別子を維持するため、ターゲットを別途準備してください。トランザクションを必要とするSTAGED_REPLACEと増分LOADはパイプライン開始前に拒否します。これはLOADの制限であり、増分モデルには引き続き対応します。

入力を繰り返し更新する場合は、上のLOADジョブへtargetPreparation: TABLE_REPLACEを追加します。全ステージをコピー・照合した後にテーブル単位で公開します。既存ターゲットは1つのAtomicデータベース内の通常のMergeTreeで、依存マテリアライズドビューや行ポリシーがないことが必要です。複数テーブルのロールバックはありません。失敗や状態不明の場合は、新しいレビューの前にpublication-state.jsonと残ったUUIDを確認してください。パイプラインの再開でこれらのステージを自動削除しません。[テーブル単位の置換](direct-transfer.md#clickhouse-initial-copies)を参照してください。

コピーには既存のストリーミング一括挿入と、重複数も含めて比較する順序非依存の照合を使います。ファイルのチェックポイントは進捗の証跡であり、厳密に一度だけコピーを再開できるという保証ではありません。チャンクの自動再開・再試行は無効です。ターゲットのトランザクションや共有スナップショットはないため、同時書き込みは外部で調整してください。REQUIRE_EMPTYのLOADが失敗すると、完了バッチと失敗バッチの一部が残る場合があります。再試行では占有済みテーブルを拒否して重複の追記を防ぎます。転送結果を確認し、影響した入力テーブルすべてを意図した空の状態へ明示的に復旧してから再試行してください。パイプラインが自動で空にすることはありません。成功したLOADは、定義が変わっていなければ再開時に引き継げます。

MODELSはモデルごとに独立して公開します。後続モデルやデータテストが失敗しても先行出力は残り、PUBLISHは実行しません。実行結果が得られた場合は、部分的な構築やデータテスト失敗時もMODELSレポートからmodels-result.jsonへリンクし、各モデルの状態とトランザクションモードを記録します。事前検証や単体テストの失敗では、モデル結果の成果物がない場合があります。公開済み出力をロールバックしたとは報告しません。MODELS／DATA_TESTSが失敗した実行の再開では、モデルを再構築してテストを再実行します。増分SQLは繰り返しても安全なものを使い、DDLやネットワークの結果が不確かな場合は先に確認してください。PUBLISHだけが失敗した場合は、定義が変わっていない成功済みモデルとデータテストをまとめて引き継げます。ロード済み・構築済みテーブルへの外部変更は検出しません。

PUBLISHはすべてのモデルと必要なテストの成功後だけ開始します。転送先の既存の保証は維持するため、トランザクション対応ターゲットではステージング後の置換も使用できます。パイプライン全体を覆うトランザクションはありません。

### 失敗した実行の再開 {#resuming-a-failed-run}

最初からやり直さずに続行するには、失敗した実行のID（そのディレクトリ名）を `resumeRun` に指定します。

```groovy
runMigrationPipeline {
    // ...
    resumeRun = '20261129T073000123Z-1a2b3c4d'
}
```

再開は独自のディレクトリとレポートを持つ新しい実行となり、`resumedFrom` に失敗した実行を記録します。その実行で成功し、定義が現在も変わっていない先頭から連続するステップを引き継ぎ、それ以外を実行します。

- **LOAD** は成功済みでロードジョブが変わっていなければ引き継ぎます。複数のロードジョブでは、先頭から連続して成功し、変更のないジョブをそれぞれ `carriedFrom` 付きで引き継ぎ、それ以外を再実行します。全ジョブを引き継いだ場合はLOAD全体を引き継ぎます。ジョブの照合にはファイル名と `load` 内の位置を使用します。
- **MODELS** と **DATA_TESTS** は、LOADを引き継いだ場合（またはロードジョブがない場合）に、MODELSが成功済みでモデル定義が変わらず、必要なデータテストがすべて成功した場合（または設定されていない場合）に引き継ぎます。検証済みの出力とテストをまとめて引き継ぎます。MODELSがコミット応答の喪失だけで失敗した場合は、代わりにそのトランザクションの結果を照会します。[トランザクションとコミット応答の喪失](#transactions-and-lost-commits)を参照してください。
- **PUBLISH** は必ず実行します。失敗したパブリッシュで保持したステージングテーブルを前述の方法で解放します。失敗したステージングロードジョブ（`STAGED_REPLACE` または `INCREMENTAL`）のステージも、そのジョブを再実行する前に解放します。

変更したステップは新しい定義で再実行し、それ以後のステップも、その出力を読むため再実行します。MODELSで失敗した実行のモデルを修正して再開すると、ロード済みの行を保持してモデルを再構築します。引き継いだステップは実際に実行した回のレポートを保持し、`carriedFrom` にその実行を記録します。再開した実行をさらに再開することもできます。

定義は通常の実行と同様にレビュー・承認します。次の場合は再開を拒否し、実行ディレクトリも作成しません。

- ワークスペースの最新の実行ではない場合。後の実行がエンジンを変更している可能性があります。
- 失敗した実行ではない場合。`SUCCEEDED` に再開する処理はなく、`RUNNING` はまだ実行中か、レポートを残さず停止した可能性があります。
- エンジンが、その実行で使ったものとは別のデータベースである場合。
- MODELSを引き継ぐ条件で `fullRefresh` を指定した場合。

失敗後にパイプラインの外部からエンジンに加えられた変更は確認しません。直前の実行で失敗したノードを再実行する `dbt retry` と異なり、再開は定義に基づいて判断します。定義を変更したステップは完了済みとして扱いません。

## 現在の制限事項 {#current-limitations}

- 移行パイプラインはDuckDBとClickHouseに対応し、トランザクションとLOADの保証範囲が異なります。[ClickHouseパイプライン](#clickhouse-pipeline)を参照してください。`executeMigrationModels`による単独実行も可能です。
- DuckDBで同じエンジンのパイプラインを再実行するには、ロードジョブに `targetPreparation: STAGED_REPLACE`（全行を1つのトランザクションで置換）または `INCREMENTAL`（カーソル列による新しい行のウィンドウのみ）を設定し、それぞれに `createForeignKeys: false` を指定して、種類ごとにジョブを分けます。[ステージング後の置換](direct-transfer.md#replace-existing-rows-after-staging)と[新しい行だけのコピー](direct-transfer.md#copy-only-the-newer-rows-incremental)を参照してください。いずれも指定しないと、既に行のあるエンジンテーブルでロードが停止します。増分モデルはエンジンにマージします。[増分モデル](#incremental-models)を参照してください。
- 列を宣言できるのは `table` と `incremental` モデルです。ビューモデルにはエンジンがクエリから導出する型を使用します。
- 宣言した長さは文字数で確認します（DuckDBの `length()`）。長さをバイト単位で測る移行先では、ロード時にマルチバイト文字列を拒否する場合があります。[既存テーブルへのパブリッシュ](#publishing-into-existing-tables)を参照してください。

計画されているフォローアップ作業については、[デザインノート](../development/migration-models-design.md) を参照してください。

## PostgreSQLモデル {#postgresql-models}

PostgreSQL 10以降のVIEW、TABLE、INCREMENTALに、`sqlapp-core-postgres`で対応します
（sqlapp Transformの第1a段階）。PostgreSQLのDialect自体は旧バージョンのサーバーにも
引き続き対応します。10以降が必要なのはモデル実行だけです。

```groovy
dependencies {
    runtimeOnly 'com.sqlapp:sqlapp-core-postgres:<sqlapp-version>'
}

executeMigrationModels {
    configurationFile = file('migration/models.yaml')
    dataSource { jdbcUrl = 'jdbc:postgresql://localhost:5432/migration' }
}
```

YAML、SQLパラメータ、参照、単体テスト、データテストは同じものを使え、PostgreSQL専用の
設定は不要です。ファイルの入力は先にロードしてください。ファイルを直接読むことには対応しません。
モデルのスキーマがなければ作成します。スキーマを指定しない場合は、接続のカレントスキーマを
使います。引用した名前は大文字小文字を保持し、UTF-8で63バイト以内にする必要があります。
SELECTの別名は宣言した列名と完全に一致させてください。

### 実行で変わるもの {#what-a-run-changes}

初回の実行は各出力を作成し、`sqlapp-transform:1 model=fact schema=mart relation=fact`
のようなコメントで印（管理マーカー）を付けます。増分モデルではリネージのフィンガープリントも
含めます。2回目以降は、マーカーがモデル・スキーマ・リレーション名と一致する出力だけを
再利用します。マーカーのない既存のリレーションや、名前変更・移動されたリレーションは
引き継ぎません。確認したうえで削除または移動してから、もう一度実行してください。

2回目以降もリレーション自体は残します。TABLEモデルと、`fullRefresh`で全件から作り直す
増分モデルは、検証済みの結果でテーブルの行だけを置き換えます。そのため、通常の索引、
権限、コメント、追加の制約、テーブルを読むビューはそのまま残ります。VIEWモデルは
`CREATE OR REPLACE VIEW`を使います。何も削除せず、CASCADEも使いません。

次の構造変更は、`rebuildStructure`を指定しない限り、出力を変更する前に拒否します
（[構造再構築](#structural-rebuild)を参照）。

- 列または主キーが宣言と異なるテーブル（列を宣言しないTABLEモデルでは、クエリが返す列と
  異なるテーブル）。`fullRefresh`でも同じです
- 列の名前・型・順序が変わるビュー
- ビューとテーブルの間で種類が変わるモデル

次の場合は常に、出力を変更する前に拒否します。手作業での変更が必要です。

- 外部キーから参照されるテーブル（自己参照を含む）、またはトリガー、ルール、行セキュリティや
  ポリシー、継承やパーティション、IDENTITY列や生成列、所有されたシーケンス（serial）を持つテーブル

モデルのテーブルから別のテーブルを参照する外部キーは使えます。CHECKなどの追加の制約は
有効なままで、違反する行があれば実行は失敗します。

### 置換方式とロック {#replacement-and-locks}

`replacement`の既定値は`AUTO`です。PostgreSQL／Aurora PostgreSQL／AlloyDBでは
TRUNCATE、YugabyteDB／CockroachDBではDELETEを使います。後者の2製品では明示的な
TRUNCATEを拒否します。次の表はPostgreSQLでの動作です。

| `replacement` | 動作 |
|---|---|
| `TRUNCATE`（既定） | 高速で領域を回収します。ACCESS EXCLUSIVEロックを取るため、依存ビュー経由の読み取りを含むテーブルへの他のアクセスは、そのモデルの構築中だけでなく、実行全体がコミットまたはロールバックされるまで待ちます。`RESTRICT`と`CONTINUE IDENTITY`を使います。 |
| `DELETE` | 行の処理とWALが増え、不要な行がvacuum待ちで残ります。スナップショットの読み取りは、実行がコミットされるまで以前の確定した行を読み続けられます。 |

実行は自身のトランザクションだけに`lock_timeout`を設定します。既定は3秒です
（`lockTimeout`）。制限するのはロックを待つ時間で、ロックを保持する時間ではありません。
長い読み取りがあるとTRUNCATEが待たされ、その後ろに新しい読み取りが並ぶことがあります。
制限に達すると実行は失敗してロールバックされ、並んでいた読み取りは再開します。
タイムアウト後に自動で再試行したり、方式を自動で切り替えたりはしません。

```groovy
executeMigrationModels {
    replacement = 'DELETE'      // optional; AUTO uses the engine default
    lockTimeout = 'PT10S'       // ISO-8601; default 3 seconds
}
```

各実行は、何かを変更する前に、出力ごとのトランザクション単位advisory lockを決まった順序で
取得し、ロックの下で出力を再確認します。ロックのキーは解決済みのスキーマ名とリレーション名
なので、別のJDBC URL・ユーザー・search_pathや別のマシンから同じ出力に書き込む実行どうしも
排他されます。`lockTimeout`以内にロックを取れない実行は、変更前に失敗します。このロックは
sqlappの実行どうしを調整するだけで、他のプログラムによる書き込みは止めず、入力の一貫した
スナップショットも保証しません。

### 構造再構築 {#structural-rebuild}

`rebuildStructure`を指定すると、種類や構造が変わった出力を実行がDROPして再作成できます。
既定では無効で、PostgreSQLとSQL Serverに対応しています。
SQL Serverの依存関係と安全性の制限は[SQL Serverの節](#sql-server-models)を参照してください。
以下のPostgreSQL固有のカタログ例は、引き続きPostgreSQLを対象としています。

```groovy
executeMigrationModels {
    rebuildStructure = true     // drops and recreates changed outputs; review the log first
}
```

再構築はモデルのトランザクション内で行うので、マーカーやリネージを含め、実行の他の変更と
ともにコミットまたはロールバックされます。

1. 最初の変更より前に、出力に直接または他のビュー経由で依存するビューを集めます。
   いずれも、この実行で選択されたモデルのsqlapp管理ビューで、まだ構築されていない
   ものでなければなりません。それ以外の依存オブジェクトがあれば再構築を拒否します。
   管理外や未選択のビュー、マテリアライズドビュー、関数、行型を使うテーブル列などです。
   CASCADEは使わず、選択範囲も広げません。
2. 実行がそのモデルに達すると、依存ビューを深いものから順にDROPし、続いて出力をDROPして
   作り直します。
3. 以降のモデルは通常どおり計画順に構築します。DROPしたビューは自分の順番が来たときに
   再作成されるので、`TABLE -> VIEW -> TABLE`の連鎖も扱えます。依存ビューが計画で出力より
   後になるよう、`/*$ref*/`で参照を宣言してください。

再構築では、sqlappが再作成しないものが失われます。索引、宣言した主キー以外の制約、権限、
列コメント、ストレージオプション、DROPしたビューのトリガー、実行ユーザー以外の所有者です。
コマンドは実行前に分かっている再構築を、再作成するビューと失われるものとともにログに
出します。例:

```text
[WARN] Migration model rebuild "mart"."fact" (its columns or primary key differ from the declaration of model fact); recreates views ["mart"."fact_summary"]; loses [index mart.fact_extra, privileges on mart.fact_summary {app=arwdDxt/app,report=r/app}]
```

再構築した各モデルの結果にも同じ内容が入ります。置換が非互換と分かるビューや、列を宣言
しないTABLEモデルでクエリの返す列が変わった場合は、構築するまで判明しないため、失われる
ものはモデルの結果にだけ示されます。必要なもの（権限や索引など）は実行後に作り直すか、
後続のマイグレーションで管理してください。

再構築が必要な増分モデルには`fullRefresh`も必要です。YugabyteDB、CockroachDB、
Aurora PostgreSQL、AlloyDBは、検証されるまで`rebuildStructure`を拒否します。

### 権限 {#privileges}

出力の作成、変更されたリネージの記録、ビューの置換には、出力の所有者の権限が必要です。
定義が変わらない2回目以降の実行に必要なのはデータの権限だけです。入力のSELECT、INSERT、
増分のマージにはUPDATE、そして`replacement`に応じてTRUNCATEまたはDELETEです。権限が
足りなければ、出力を変更する前に失敗します。リネージが変わらない間はコメントを書きません。

### トランザクションとコミット応答の喪失 {#transactions-and-lost-commits}

Runnerは1つの物理JDBC接続と、全モデルの構築とデータテストを含む1つのトランザクションを
所有します。成功時だけコミットし、失敗時は出力、新しいマーカー、変更されたリネージを
まとめてロールバックします。Executorはコミットしません。単体テストはこのトランザクションの
前に実行します。モデルSQLが消費したシーケンス値や関数の副作用はロールバックされません。

コミットを送る前に、コマンドは実行ID、試行ID、最上位トランザクションIDをログに出します。例:

```text
Migration model run 4f1c... attempt 9b2e... committing transaction 123456789 (xid8) on PostgreSQL 17.2, replacement TRUNCATE, lock timeout 3000ms; outcome query: SELECT pg_xact_status('123456789'::xid8)
```

コミットの応答が失われた場合や、ロールバックの応答が確認できない場合、実行は同じIDを示して
失敗し、`stateFile`と`targetMappingFile`を書きません。結果は不明です。確認するまで、再試行、
公開、状態の更新をしないでください。同じプライマリ・同じデータベースへの新しい接続で、
サーバーのバージョンに応じたクエリを実行します。

| サーバー | クエリ |
|---|---|
| PostgreSQL 13以降 | `SELECT pg_xact_status('<id>'::xid8)` |
| PostgreSQL 10〜12 | `SELECT txid_status(<id>::bigint)` |

`committed`はモデルがコミットされたこと、`aborted`はロールバックされたことを意味します。
`in progress`はトランザクションがまだ終わっていないので、後でもう一度確認してください。
NULLは、サーバーがもう状態を保持していないことを意味します。その場合は出力を調べてください。
接続・権限・クエリの失敗は`aborted`ではありません。ID だけではサーバーを特定できないので、
同じプライマリ・同じデータベースに照会してください。コミットが確認できても、その後に出力が
変更されていないことまでは示しません。

`runMigrationPipeline`はこの照会を自動で行います。全モデルの構築と必要な全データテストの
成功後にコミット応答が失われてMODELS段階が失敗した場合、実行ディレクトリに
`models-uncertain-commit.json`が残ります。実行ID・試行ID、トランザクションIDとその型、
サーバーバージョンを含みます。`resumeRun`でその実行を再開すると、通常の確認（最新の実行、
定義の一致、接続先の一致）の後、新しい接続でトランザクションを照会します。

| 状態 | 再開時の動作 |
|---|---|
| `committed` | 成功した段階と同様に、MODELSとDATA_TESTSを引き継ぐ |
| `aborted` | MODELSを再構築する |
| `in progress`、NULL、照会の失敗 | 手動で実行するクエリを示して拒否する |

`committed`が証明するのは過去のトランザクションが確定したことであり、現在の出力内容では
ありません。他の引き継ぎと同様に、その後出力が変更されていないことを前提とし、確認は
しません。

### パイプライン {#pipeline}

`runMigrationPipeline`は同じExecutorを使い、同じ`replacement`、`lockTimeout`、
`rebuildStructure`を受け付けます。`rebuildStructure`は構成フィンガープリントに含まれるので、
フィンガープリントの承認が再構築の承認になります。`allowExecution`なしのレビューでは、
エンジンの`dataSource`があれば、カタログから分かる再構築と失われるものを一覧表示します。
既存のLOAD、検証済みのPUBLISH、接続先の同一性、再開、レポート、転送の
安全確認は維持します。公開は別の転送トランザクションであり、分散トランザクションでは
ありません。

### ツリーステップ（Java） {#tree-steps}

実行では、SQLモデルの間に階層変換のツリーステップ（`MigrationTreeStep`）も1つのトランザクションで構築できます。Java APIでの使い方を示します。ステップは
[`executeInTransaction`](../data/jdbc-tree-data-session.md#running-on-the-callers-transaction)
で実行トランザクション上の`JdbcTreeDataSession`を実行するので、その行はモデルとともにコミットまたはロールバックされます。

```java
var step = new MigrationTreeStep("explode", "1", List.of("input"),
        List.of(TableName.of("mart", "orders"), TableName.of("mart", "order_lines")),
        Replacement.REPLACE, List.of(orders, lines),
        (session, context) -> {
            // read context.relation("input"), write rows with session.newRow(...)
        });
var plan = MigrationTransformPlan.of(models, List.of(step));
MigrationModelRunner.run(connection, plan, MigrationModelRunner.Options.DEFAULT);
```

- `reads`はステップが読むモデルとソースの名前で、`context.relation(name)`で解決します。
  ステップが書くテーブルをソースとして読むモデルやステップは、そのステップの後に実行します。
- `writes`は既存のテーブルの名前です。ステップはスキーマオブジェクトを作りません。テーブルの
  書き手は1つだけで、2つのステップ、またはステップとモデルが同じテーブルに書くことはできません。
- `replacement`は必須です。`REPLACE`はステップの前に、書き込み先の全行を子から順に削除します。
  他のテーブルからの外部キー参照、トリガー、ルール、行セキュリティ、継承の子、外部キーの循環が
  あれば、変更前に拒否します。内容を置き換えるので行は累積しませんが、生成される値
  （IDENTITY、シーケンス、UUID、時刻）は再実行で変わります。`APPEND`は既存の行を残します。
- `version`は計画のフィンガープリントでJavaのロジックの代わりになります。ロジックを変えたら
  変更してください。ステップの下流にある増分モデルは、リネージがJavaのロジックを扱えないため
  拒否します。
- 書き込み先は、変更前にモデルの出力と同じ順序でadvisory lockに加わります。各ステップは
  セーブポイント内で実行します。
- `MigrationTransformPlan.selectWithDownstream`は、ステップやモデルとその下流をすべて選択します。

ツリーステップはPostgreSQLでのみ動作します。YugabyteDB、CockroachDB、Aurora PostgreSQL、
AlloyDBを含む他のエンジンは、ステップを含む計画を変更前に拒否します。モデルYAML、
`executeMigrationModels`、`runMigrationPipeline`でもステップを宣言できます。
[YAMLのツリーステップ](#tree-steps-in-yaml)を参照してください。

### YAMLのツリーステップ {#tree-steps-in-yaml}

モデルYAMLでは、`steps`リストでツリーステップを宣言できます。ワークはJavaクラスのままで、
ビルドでコンパイルします。YAMLはそれを名前で指定し、何を読み、何に書くかを宣言します。

```yaml
sources:
  - name: lines
    table: mart.order_lines        # written by the step, read by summary
steps:
  - name: explode
    class: com.example.migration.ExplodeOrders
    version: "3"
    reads: [input]
    writes: [mart.orders, mart.order_lines]
    replacement: replace
    parameters:
      minimumTotal: 100
    dataTests:
      - table: mart.order_lines
        relationships: { column: order_id, to: mart.orders, field: id }
      - table: mart.orders
        rowCount: { min: 1 }
models:
  - name: input
    query: SELECT id, value FROM raw.orders
  - name: summary
    materialized: table
    query: SELECT sum(amount) AS amount FROM /*$source('lines')*/x
```

```java
public class ExplodeOrders implements MigrationTreeStep.Work {
    @Override
    public void run(JdbcTreeDataSession session, MigrationTreeStep.Context context) throws SQLException {
        var orders = context.table("orders");           // a table of writes
        var lines = context.table("order_lines");
        var minimum = (Number) context.parameters().get("minimumTotal");
        // read context.relation("input") on context.connection(), write rows with session.newRow(...)
    }
}
```

クラスは、データジェネレーターの[Java拡張](custom-tasks-and-migrations.md)と同じく
プロジェクト自身のJavaソースに書き、そのソースセットのコンパイル結果をタスクに渡します。
Gradleがタスクの実行前にソースをコンパイルするので、編集したクラスは次の実行で使われます。

```groovy
sourceSets { transform }                              // src/transform/java

dependencies {
    transformCompileOnly "com.sqlapp:sqlapp-core:$sqlappVersion"   // MigrationTreeStep, JdbcTreeDataSession
}

executeMigrationModels {
    configurationFile = file('src/transform/models.yaml')
    stepClasspath.from(sourceSets.transform.output)   // the step classes
    dataSource { jdbcUrl = 'jdbc:postgresql://localhost/work' }
}
```

[サンプルプロジェクト](example-project.md)には実行できる例があります。
`src/transform/java`の`BuildOrders`ステップが、PostgreSQL上で旧システムの平坦な受注明細を
受注とその明細に変換します。

- `class`には、`MigrationTreeStep.Work`を実装し、引数なしのpublicコンストラクタを持つ
  publicクラスを指定します。`version`、`writes`、`replacement`（`replace`か`append`）は
  必須です。`writes`の各項目は`schema.table`で書きます。
- ステップは列を宣言しません。実行はロックを取った後に書き込み先のテーブルをエンジンから読み、
  ツリーはエンジンの外部キーで決まります。テーブルは実行前に存在している必要があります。
  `context.table(name)`はそのテーブルを返し、`context.parameters()`は`parameters`を返します。
- ステップの`dataTests`は、モデルの[データテスト](#data-tests)と同じ規則です。`table`は
  検査するテーブルで、ステップが2つ以上のテーブルに書くときは必須です。`relationships.to`には、
  同じステップが書くテーブルも指定できます。`error`のテストが失敗すると、ステップの行も含めて
  実行全体をロールバックします。
- `stepClasspath`（`executeMigrationModels`と`runMigrationPipeline`）には、ステップの
  クラスのディレクトリとjarファイルを指定します。sqlappのクラスローダーを親とする子クラスローダーで
  読み込むので、sqlappのクラスを含めてはいけません。sqlappに対しては、ソースセットの
  `implementation`ではなく`compileOnly`でコンパイルしてください。`sqlapp-core-postgres`などの
  方言は`sqlapp-core`を実行時にしか提供しないので、コンパイル用に`sqlapp-core`を宣言します。
  タスクは、ビルドがまだ作っていないディレクトリ（リソースのないソースセットのリソース
  ディレクトリなど）を除外します。コマンド自体は存在しない項目を拒否します。クラスは初期化せずに検査し、パイプラインの
  レビューでも同じです。インスタンスを作るのは、実行がステップを構築するときだけです。
  `stepClasspath`がないときは、クラスがsqlapp自身のクラスパスにある必要があります。
- ステップのフィンガープリントは、ステップの定義と`stepClasspath`の全ファイルのダイジェストを
  含みます。そのため、そこが少しでも変わると、`modifiedOnly`ではすべてのステップを再構築し、
  パイプラインでは新しい承認が必要です。sqlapp自身のクラスパスにあるロジックは対象外なので、
  それを変えたときは`version`を変えてください。`stepClasspath`は、プロジェクトのステップの
  クラスと、それが必要とするライブラリだけにしてください。
- 状態ファイルと`modifiedOnly`はステップも扱います。変更されたステップは、その下流すべてと
  ともにもう一度実行します。もう一度実行する`append`のステップは、もう一度追記します。
  `modifiedOnly`はその警告をログに出します。`testOnly`ではステップを実行しません。
  `modifiedOnly`でもデータテストはすべて実行します。`dataTestsEnabled = false`は
  ステップのデータテストも止めます。
- コマンドは各ステップをモデルと同じようにログに出します。例：
  `Migration step explode [REPLACE] SUCCESS 120ms tree step REPLACE: 4 operations, 2 root batches`。

パラメータのフィンガープリントは、入れ子のMapやリスト内でも数値と文字列を区別し、Mapの
キーの並び順だけの変更は無視します。以前のツリーステップのフィンガープリント形式から
更新すると、パラメータを持つステップは`modifiedOnly`で一度再選択されます。
再実行する前に`append`のステップを確認してください。

`runMigrationPipeline`では、フィンガープリントがステップと`stepClasspath`のダイジェストを
含みます。ステップがあるときはLOADの前にエンジンを確かめるので、ツリーステップを実行できない
エンジンでは、ロードする前に止まります。MODELSはステップとモデルを1つのトランザクションで構築し、
再開でMODELSを引き継ぐのは、ステップとダイジェストが変わっていないときだけです。ステップの
テーブルを公開するには、公開ジョブの`tables`に列挙してください。実行の契約マッピングが扱うのは、
列を宣言したモデルだけです。

### 実PostgreSQLでのテスト {#real-postgresql-tests}

実PostgreSQLのテストは、`SQLAPP_TEST_POSTGRES_MODELS_URL`、
`SQLAPP_TEST_POSTGRES_MODELS_USER`、`SQLAPP_TEST_POSTGRES_MODELS_PASSWORD`を
設定したときだけ実行します。明示的に許可された使い捨てのデータベースだけを使ってください。
テストは一意な名前のスキーマを作り、ロック・権限・コマンドのテストではそこへコミットし、
最後に削除します。権限のテストはロール`sqlapp_model_writer`を作成・削除します。組み込みの
代替DBではPostgreSQL SQLを検証できません。

第1a段階の検証（2026-12-12）: Linux上のDockerのPostgreSQL 10.21と17.12、Java 25、
Gradle Wrapper。各サーバーで、Executorの単体テスト8件、Executorの統合テスト11件、
コマンド／パイプラインの統合テスト6件が、スキップなしで成功しました。第1a段階では他の
メジャーバージョンは実行していません。

## SQL Serverモデル {#sql-server-models}

実行時クラスパスに `sqlapp-core-sqlserver` を追加し、SQL ServerのJDBC接続を使用します。通常のモデルコマンドとGradleタスクが実行エンジンを選択します。通常のテーブルはrowstoreです。クラスター化columnstoreインデックスを使用するには、TABLEまたはINCREMENTALモデルに `storage: columnstore` を指定します。

```yaml
models:
  - name: sales
    schema: mart
    materialized: incremental
    storage: columnstore
    columns:
      - {name: id, type: BIGINT, notNull: true}
      - {name: amount, type: DECIMAL(18,2)}
    primaryKey: [id]
    query: SELECT id, amount FROM dbo.raw_sales
```

スキーマは事前に作成してください。`storage` は `default`、`rowstore`、`columnstore` を受け付け、省略時は従来の計画フィンガープリントを維持します。明示的なストレージ指定に対応しないエンジンやVIEWモデルでは拒否します。columnstoreの主キーは別の非クラスター化B-treeインデックスを使用します。分析処理を対象に実測して選択してください。少量の更新が頻繁に発生する場合はrowstoreが適することがあります。SQL Server 2016のcolumnstoreではMAX長の文字列／バイナリ列を拒否します。

データテストの失敗を含め、DDL・行・差分フィンガープリントは実行全体でコミットまたはロールバックします。既存の出力にはsqlappの所有権拡張プロパティが必要です。TABLEの既定はDELETE／INSERTで、TRUNCATEも明示指定できます。INCREMENTALは排他的なテーブルロックの下でUPDATEの後にINSERTを実行します。スキーマのアプリケーションロックでsqlapp間の実行を直列化し、テーブルロックで通常の書き込みを待機させます。ロックの待機時間は既定で3秒です。必要なセッションSETオプションと待機時間は、コミットまたはロールバックの確定後に復元します。結果が不明な場合は接続を破棄してください。サーバートランザクションIDや確定的な結果照会は提供しません。

接続にはデータベースのVIEW DEFINITION、および入力の読み取り、出力の作成／変更、拡張プロパティ管理の権限が必要です。未管理のオブジェクト、トリガー、外部キー、行レベルセキュリティ、temporal／graph／ledgerなど未対応の出力機能は公開前に拒否します。構造変更には `rebuildStructure` の明示指定が必要で、差分モデルでは `fullRefresh` も必要です。削除・再作成できる依存ビューは、今回選択されていて後から構築する管理対象のビューだけです。追加索引、CHECK制約、権限、コメント、統計情報、明示的な所有者、独自のストレージ設定は復元しないため、報告される損失を確認してください。ステージの検証を終えてからDROPし、データテストの失敗時は元のオブジェクトとメタデータへロールバックします。依存関係の確認範囲は現在のデータベース内で、ローカルのシノニムと現在のDBを指定した3部名も含みます。外部DDL、別DBからの参照、動的SQLは網羅的に検出できないため、別途調整してください。意図的な丸め、文字コードの変更、バイナリと非バイナリの相互変換はSELECT内に明示してください。情報が失われる暗黙の出力キャストは拒否します。実装の範囲と任意実行のテストについては[Dialectリファレンス](../../sqlapp-core-sqlserver/README.md#sqlapp-transform)を参照してください。

fixtureを使った単体テストとデータテストはSQL Serverの構文を使用し、Unicodeと真偽値の許容値に対応します。条件式テストはfalseとNULLの両方を失敗として扱います。

## HSQLDBでの実行 {#hsqldb-execution}

HSQLDB 2.7以降では、同じコマンドとGradleタスクからVIEW、TABLE、INCREMENTALモデルを実行できます。
既定のAUTOはDELETEを使い、明示的なTRUNCATEと独自のロック待機時間は拒否します。
DDLは非トランザクション操作です。各モデルの行と増分リネージはまとめて公開しますが、後続モデルやデータテストの失敗後も、先行する公開結果は残ります。
書き込み可能な自動コミット接続、既存のスキーマ、大文字小文字を区別する既定の照合順序を使ってください。
他の出力ライターやスキーマ変更との調整は呼び出し側で行います。
対応するスカラー型、パラメーター処理、所有権、失敗時の復旧は[HSQLDB Transformガイド](../../sqlapp-core-hsql/README.md#sqlapp-transform)を参照してください。

## SQLiteでの実行 {#sqlite-execution}

SQLite 3.37以降では、同じコマンドとタスクからmainにVIEW、TABLE、INCREMENTALモデルを作成できます。
AUTOはDELETEを使います。RunnerはDDL、行、所有権、リネージ、データテストを含む1つのトランザクションを所有し、
モデルの評価前にDBの書き込みロックを取得します。型を宣言しない出力はSTRICT ANYとし、ネイティブのストレージクラスを保持します。
宣言したスカラー型は公開前に検証し、正確な小数や時刻の宣言には対応する型への明示的な射影が必要です。
TRUNCATE、独自のロック待機時間、アタッチ済みDBへの出力は拒否します。
型、所有権、パラメーター、同時実行、ロールバックの詳細は[SQLite Transformガイド](../../sqlapp-core-sqlite/README.md#sqlapp-transform)を参照してください。

## 分散PostgreSQL互換エンジン {#distributed-postgresql-compatible-engines}

YugabyteDB（PG15 YSQL）とCockroachDB 24.3以降では、同じコマンドからVIEW、TABLE、
INCREMENTALモデルを実行できます。`replacement`を省略すると（`AUTO`）、DELETEを使い、
明示的なTRUNCATEは拒否します。データテストを含むモデル実行全体をまとめてコミットまたは
ロールバックします。構造再構築（`rebuildStructure`）には対応していません。

YSQLでは、サーバーでtransactional DDLとadvisory lockを明示的に有効にする必要があります。
sqlappは機能フラグを変更せず、利用できるか確認します。advisory try-lockで、出力への
書き込み実行どうしを`lockTimeout`の範囲で調整します。CockroachDBでは読み書き可能な
SERIALIZABLEトランザクションを使い、通常の作業テーブルと内部の`_sqlapp_transform_views`
所有権管理表を利用し、トランザクション内だけDDLの自動コミットを無効にします。
advisory lockは取得せず、競合する実行はSQLSTATE 40001で失敗する場合があるため、
再実行前に結果を確認してください。モデルSQLを自動で再実行することはありません。
`lockTimeout`はデータベースのロック待機を制限します。

どちらのアダプターも、分散トランザクションの`transactionId`や`statusQuery`を返しません。
コミット応答が失われた場合は結果が不確実なため、照合が必要です。PostgreSQLのローカル
トランザクションIDから分散コミットの成否を推定しないでください。サーバーの要件、
検証したバージョン、権限の制約は、[YSQLガイド](../../sqlapp-core-yugabyte/README.md#sqlapp-transform)と
[CockroachDBガイド](../../sqlapp-core-cockroach/README.md#sqlapp-transform)を参照してください。
