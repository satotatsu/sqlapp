# DDL リスク診断 {#ddl-risk-diagnostics}

sqlapp は、スキーマ変更を適用する前にそのリスクを診断します。変更前と変更後の
Schema XML を渡すと、`diagnoseDdlRisk` は `generateDiffSql` と同じスキーマ差分で
両者を比較し、データを失う変更や既存の行で失敗する変更を報告します。既定では DB を
読まず、SQL も実行しません。任意の[実データ検査](#live-data-checks)を有効にすると、
変更を失敗させる行を数えます。

レポートはレビューの根拠であり、安全の保証ではありません。ルールが検査した内容、
判定できなかった内容、範囲外だった内容を一覧にします。実データ検査をしない場合、
リスクの検出は「行によっては失敗する、またはデータを失う」という意味で、「必ず
失敗する」という意味ではありません。

## 最小の例 {#minimal-example}

```groovy
diagnoseDdlRisk {
    beforeSchemaFile = file("schema/before.xml")
    afterSchemaFile = file("schema/after.xml")
    reportFile = layout.buildDirectory.file("reports/ddl-risk.json")
    markdownReportFile = layout.buildDirectory.file("reports/ddl-risk.md")
}
```

タスクは要約を表示し、抑止されていない finding が `ERROR` のとき（既定のポリシー）、
レポートを書いてからビルドを失敗させます。Schema XML には DB 製品とバージョンが
記録されている必要があります。`exportSchemaXml` で出力したファイルには記録されて
います。記録がない場合は `databaseProduct` と `databaseVersion` を設定してください。
片方のファイルにだけ記録された値を、もう片方へ写すことはしません。

[実行できるサンプルプロジェクト](example-project.md)では、
`examples/gradle/src/main/ddl-risk/` にある架空の変更に対して `diagnoseDdlRisk` を
設定しています。ポリシーで、意図した2件の削除を許可しています。

## 出力の例 {#example-output}

`customer.fax_number` の削除、`customer_name` の `VARCHAR(200)` から `VARCHAR(100)` への縮小、`email` の `NOT NULL` 化を含むスキーマ変更では、コンソール要約にポリシー判定とすべての finding が表示されます。

```text
DDL risk diagnostics (sqlapp.ddl-risk v1, PostgreSQL)
  policy: FAILED - unsuppressed ERROR finding(s): 1 (failOnSeverity=ERROR)
  changes: 3 (in scope 3, out of scope 0)
  rule evaluations: 3 (risk 3, no risk detected 0, indeterminate 0)
  findings: 3 (error 1, warning 2, info 0, suppressed 0)
  hand-written SQL: NOT_ANALYZED
  live data: NOT_PERFORMED
  ERROR DDL002 COLUMN shop.sales.customer.fax_number: Column dropped; existing values will be lost.
  WARNING DDL003 COLUMN shop.sales.customer.customer_name: Column length narrows from 200 to 100.
  WARNING DDL004 COLUMN shop.sales.customer.email: Column becomes NOT NULL; fails if NULL values exist.
```

Markdown レポート（`markdownReportFile`）には、要約テーブル、推奨アクションに加え、抑止されていない各 finding に対してそのまま貼り付けられる `policy.suppressions` の YAML ブロックが含まれるため、意図した削除を理由付きで承認できます。プルリクエスト上に結果を表示するには[CI 向け SARIF レポート](ci-sarif.md)を参照してください。

## ルール {#rules}

| ルール | 変更 | 既定の重要度 | 意味 |
|---|---|---|---|
| `DDL001` | 既存テーブルの削除 | ERROR | 行が失われる。空かどうかは検証しない |
| `DDL002` | 既存列の削除 | ERROR | 値が失われる |
| `DDL003` | 列の型の縮小、または型の系統の変更 | WARNING | 値のあふれ・切り捨て・変換の失敗が起こりうる |
| `DDL004` | 既存列の NOT NULL 化 | WARNING | NULL が残っていると失敗する |
| `DDL005` | 既存テーブルへの一意制約・主キー・一意インデックスの追加 | WARNING | キーの重複（や NULL）があると失敗する |
| `DDL006` | 既存テーブルへの NOT NULL 列の追加 | WARNING | 既存の行に値が必要 |
| `DDL007` | 既存テーブルへの外部キーの追加、またはその列・参照先テーブル・MATCH オプションの変更 | WARNING | 参照先の行がないキーを持つ行があると失敗する |
| `DDL008` | 既存テーブルへの CHECK 制約の追加、またはその式の変更 | WARNING | 式が偽になる行があると失敗する |
| `DDL009` | 既存テーブルがパーティションになる (パーティションを比較するときだけ) | WARNING | すべての行を境界に照らして検査し、外れる行があると失敗する。パーティション分割された表をロックし、製品によってはデフォルトパーティションも読む |
| `DDL010` | パーティションが単独の表になる (パーティションを比較するときだけ) | WARNING | 行は残るが、パーティション分割された表からは読み書きされなくなる。パーティション分割された表をロックする |
| `DDL011` | 他の表がすでに使用しているパーティション関数に表を配置する | WARNING | 共有されたパーティション関数の保守（`SPLIT` / `MERGE RANGE`）が配下の全表に影響し、更新と並行するとデッドロックの原因になる |

ルール ID は変更も再利用もしません。対象内の変更に対する各ルールの評価は、次の
3つのいずれかになります。

- `RISK_DETECTED`：ルールがリスクを見つけ、finding を記録した。
- `NO_RISK_DETECTED`：記録した条件の範囲でルールが何も見つけなかった。安全の
  証明ではありません。
- `INDETERMINATE`：静的には判定できない。製品固有の型、不明な長さの単位、
  `DEFAULT CURRENT_TIMESTAMP`、新しい identity 列などです。

どのルールも扱わない変更は、理由付きで範囲外として残します。新しいテーブル
（`NEW_OBJECT`）、NULL 可能な列やインデックスの削除のような変更
（`NO_APPLICABLE_RULE`）、EXCLUDE 制約（`RULE_NOT_IMPLEMENTED`）、ビューのようなオブジェクト型（`UNSUPPORTED_OBJECT_TYPE`）です。範囲外の変更は
判定不能には数えません。モデル上で無効（disabled）または強制しない（not enforced）と
記録された外部キーや CHECK 制約は `NO_RISK_DETECTED` になり、外部キーのアクションや
遅延可否だけの変更は `NO_APPLICABLE_RULE` になります。

ロック、テーブルの書き換え、オンライン DDL、暗黙のコミット、手書きの SQL は検査
しません。`sqlFiles` に指定したファイルは、未解析としてレポートに載ります。

## ポリシーと抑止 {#policy-and-suppressions}

```yaml
failOnSeverity: ERROR        # INFO, WARNING, ERROR or NONE
failOnIndeterminate: false
ruleSeverities:
  DDL003: ERROR
suppressions:
  - id: remove-legacy-column
    ruleId: DDL002
    target:
      catalog: app
      schema: public
      type: COLUMN
      parent: customer
      name: legacy_code
    reason: Approved removal after the retention period
```

`policyFile` で指定するか、設定ファイルの `policy:` の下に書きます。抑止されて
いない finding または設定の診断が `failOnSeverity` 以上のとき、あるいは
`failOnIndeterminate` が `true` で対象内の評価が `INDETERMINATE` のとき、
ポリシーは失敗します。2つの条件は独立していて、`NONE` は1つ目の条件だけを
無効にします。

抑止は、1つのルールと完全に一致する1つの対象に適用されます。`null` や省略した
対象の部分は「未設定」を意味し、「何でもよい」という意味にはなりません。理由は
必須です。抑止した finding は理由とともにレポートに残り、`RISK_DETECTED` の
判定も変わりません。ポリシーを失敗させなくなるだけです。どれにも一致しなかった
抑止は `CONFIG_UNUSED_SUPPRESSION` の警告になります。JSON と Markdown の
レポートには、抑止されていない各 finding について、そのまま貼れる抑止の設定が
付きます。理由は空欄なので、記入する必要があります。

## 実データ検査 {#live-data-checks}

実データ検査は明示的に有効にしたときだけ動きます。変更を適用する DB（変更前の状態）
を `dataSource` に設定し、検査を有効にします。

```groovy
diagnoseDdlRisk {
    beforeSchemaFile = file("schema/before.xml")
    afterSchemaFile = file("schema/after.xml")
    reportFile = layout.buildDirectory.file("reports/ddl-risk.json")
    liveDataEnabled = true
    liveDataQueryTimeoutSeconds = 60
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
}
```

`liveDataEnabled`（設定ファイルでは `liveData.enabled`）なしで `dataSource` を
指定すると設定エラーになり、接続が意図せず使われることはありません。DataSource を
指定した場合、タスクは UP-TO-DATE になりません。

検査するのは DDL003〜DDL008 の finding だけで、実行するのは件数を数える問合せだけです。

| ルール | 検査 | 失敗する条件 |
|---|---|---|
| `DDL004` | `NULL_COUNT` | NULL の行がある |
| `DDL005` | `DUPLICATE_COUNT`（主キーでは `NULL_COUNT` も） | NULL を含まないキー値が2回以上ある、または主キー列が NULL |
| `DDL006` | `ROW_COUNT` | 表に行がある |
| `DDL003` | `VALUE_RANGE`、`SCALE_LOSS`、`MAX_LENGTH` | 値が新しい整数・DECIMAL の範囲外、新しい scale より小数桁が多い、または新しい文字長より長い |
| `DDL007` | `ORPHAN_COUNT` | NULL を含まないキー（MATCH FULL では一部が NULL のキーも）に参照先の行がない。参照先テーブルが新規の場合はそのようなキーすべて |
| `DDL008` | `CHECK_VIOLATION_COUNT` | ある行で `NOT (expression)` が真になる。結果が NULL なら合格 |

各検査は `PASSED`、`FAILED`、`INDETERMINATE` のいずれかになり、finding の
`liveDataVerification` はそれらをまとめた値です（優先順は `FAILED`、`INDETERMINATE`、
`PASSED`）。`INDETERMINATE` になるのは、NULL を含む
重複キー（製品の NULL の扱いで結果が変わる）、式索引・部分索引、型の系統変更などの
変換、検証済みの文字長関数を持たない Dialect での文字長（PostgreSQL、MySQL、MariaDB、
H2、HSQLDB は対応済み）、MATCH PARTIAL の外部キー、問合せとして実行できない CHECK 式
（式は書かれたとおりに実行し、その前に表自体の件数を数えます）、問合せのタイムアウトです。DDL001 と DDL002 は
`NOT_PERFORMED` のままです。

静的な診断は変わりません。判定結果、根拠（`STATIC_SCHEMA`）、重要度はそのままで、
各検査は根拠 `LIVE_DATA` として記録します。検査が `FAILED` の抑止されていない
finding は、重要度に関係なくポリシーを失敗させます（`failOnLiveDataFailure` を
`false` にした場合を除く）。抑止済みの finding は失敗させませんが、Markdown
レポートでは抑止と並べて検査の失敗を示します。`PASSED` は重要度を下げず、静的診断で
失敗するポリシーを合格にもしません。検査はその時点のスナップショットで、後から
書き込まれた行は対象外だからです。

接続はドライバが許す範囲で読み取り専用にし、自動コミットを切り、トランザクションは
ロールバックします。レポートには件数、実行した SQL、接続先の製品とバージョン、時刻、
分離レベルを残します。行の値、最小値・最大値、JDBC URL、ユーザー名は保存しません。
別の製品への接続は設定エラー、別のバージョンは警告です。表や列がない場合と、
タイムアウト以外の SQL エラーは `DATABASE_ERROR` の実行失敗です。

## 設定ファイル {#configuration-file}

タスクのプロパティの代わりに、`configFile` だけを設定することもできます。相対パスは
設定ファイルのディレクトリを基準に解決し、未知のキーはエラーにします。

```yaml
beforeSchemaFile: schema/before.xml
afterSchemaFile: schema/after.xml
reportFile: reports/ddl-risk.json
markdownReportFile: reports/ddl-risk.md
sarifReportFile: reports/ddl-risk.sarif   # for CI, see SARIF reports for CI
databaseProduct: PostgreSQL   # only when the Schema XML does not record it
databaseVersion: "16"
columnRenameDetection: NONE   # NONE (default), INFER or EXPLICIT, as used to generate the SQL
columnRenamesFile: schema/renames.yaml   # declared renames, only with EXPLICIT
sqlFiles: [migrations/V3__manual.sql]
policy:
  failOnSeverity: ERROR
  failOnLiveDataFailure: true   # default
liveData:                       # opt-in, needs the task's dataSource
  enabled: true
  queryTimeoutSeconds: 60
```

同じ設定を設定ファイルとタスクのプロパティの両方で指定するとエラーです。設定は
合成しません。

## CI 向けの SARIF {#sarif-for-ci}

`sarifReportFile` を設定すると、GitHub code scanning などの CI がプルリクエストに
表示できる SARIF 2.1.0 のレポートを書きます。[CI 向けの SARIF レポート](ci-sarif.md) を
参照してください。

## 失敗と JSON レポート {#failures-and-the-json-report}

| 状況 | 結果 |
|---|---|
| ポリシーが失敗した | レポートを書いた後、`POLICY_FAILED` の `DdlRiskCommandException` |
| 設定が不正、DB 製品やバージョンがない、rename の宣言が不正または矛盾している | `CONFIGURATION_ERROR` |
| Schema XML や rename の宣言ファイルが壊れている、読めない | `INPUT_ERROR` |
| 実データ検査の接続や問合せが失敗した、または接続先 DB に表や列がない | `DATABASE_ERROR` |
| レポートを書けない | `IO_ERROR` |

実行の失敗を判定不能に変えることはありません。可能な場合は、
`execution.status: FAILED` の失敗レポートを `reportFile` に書きます。レポートは
UTF-8 で、置き換えが一度に済む方式で書き込みます。入力と同じパスのレポートは
拒否します。

JSON レポート（`artifactType: sqlapp.ddl-risk-report`、`formatVersion: 1`）には、
入力とその SHA-256（`columnRenamesFile` を含む）、ルールセット、DB の条件、適用されたポリシー、検査範囲、要約、
すべての変更、すべてのルール評価、finding、設定の診断、`liveData`（検査を実行したか、
その条件、すべての検査）が入ります。要約は明細から再計算できます。`reportFingerprint` は自分自身を除くレポート全体を対象とし、
値が変われば変わりますが、JSON の整形だけでは変わりません。
`configurationFingerprint` は、同じ設定で実行する限り変わりません。

## Java API {#java-api}

```java
DdlRiskResult result = DdlRiskAnalyzer.analyze(before, after,
        DdlRiskOptions.defaults().withPolicy(policy));
if (!result.policyPassed()) {
    result.findings().forEach(finding -> System.out.println(finding.ruleId() + " " + finding.reason()));
}
```

`before` と `after` は、どちらも `Catalog`、`Schema`、`Table` のいずれかです。
ポリシーが失敗しても API は例外を投げず、`policyPassed() == false` を返します。
実データ検査を行うには `.withLiveData(new LiveDataOptions(dataSource, 60))` を足します。
結果は `result.liveData()` で参照できます。

## 補足 {#notes}

- スキーマ差分は既定では列の rename を推定しないため、名前を変えた列は削除された列
  （`DDL002`）と追加された列として診断されます。値を残すには rename を宣言し、
  `generateDiffSql` と `diagnoseDdlRisk` の両方で `columnRenameDetection` を
  `EXPLICIT` にして `columnRenamesFile` を指定します。
  [列の rename の宣言](column-renames.md)を参照してください。宣言した rename は
  `RENAME_COLUMN`、`renameSource` が `DECLARED` として報告し、`DDL002` は出しません。
  SQL を `INFER` で生成する場合は、ここにも同じ値を設定してください。推定した
  rename は `renameSource` を `INFERRED` として報告し、rename で正しいかを確認するよう
  注記します。
- 差分は1つの DB の2つの状態を比較します。製品をまたぐ移行には
  [DB 移行アセスメント](database-migration-assessment.md)を使ってください。
- 設計と今後の段階は [DDL リスク診断の設計](../development/ddl-risk-diagnostics-design.md)
  にあります。
