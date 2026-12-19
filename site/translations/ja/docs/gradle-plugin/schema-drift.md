# スキーマドリフトの一致検査 {#schema-drift-match-check}

`checkSchemaDrift` は、DB がそれを記述しているはずの Schema XML とまだ一致しているかを
検査します。期待する Schema XML（契約。通常はリポジトリに置きます）と実際の DB を比べ、
テーブル、列、制約、索引、ビュー、マテリアライズドビュー、シーケンスについて、
欠落、想定外のオブジェクト、定義の違いを報告します。

実際側は、実 DB のメタデータか、その DB の Schema XML スナップショットです。
読むのはメタデータだけで、データの読み取りや DDL・DML の実行は行いません。

レポートは DB が一致していることの保証ではありません。規則が何を比べ、何を判定できず、
何が範囲外だったかを列挙するものです。

移行の互換性検査（`SchemaCompatibilityAnalyzer`）とは別の検査です。互換性検査は
移行をまだ実行できるかを問い、余分なオブジェクトを互換とみなします。ドリフトの一致検査は
DB が契約と同一かを問います。

## 最小構成の例 {#minimal-example}

```groovy
checkSchemaDrift {
    expectedSchemaFile = file("schema/expected.xml")
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    reportFile = layout.buildDirectory.file("reports/schema-drift.json")
    markdownReportFile = layout.buildDirectory.file("reports/schema-drift.md")
}
```

データソースを使わない場合は、`actualSchemaFile` に Schema XML のスナップショット
（たとえば `exportSchemaXml` で書き出したもの）を指定します。両方の指定はエラーです。
実 DB を読むには、期待側が Catalog または Schema の XML である必要があります。読むのは
そこに書かれたスキーマだけです。

タスクは概要を表示し、抑止されていない `ERROR` の finding があればレポートを書いた後で
ビルドを失敗させます（既定のポリシー）。DB 製品とバージョンは入力から取得します。
期待側の Schema XML に記録がない場合は `databaseProduct` と `databaseVersion` を設定します。

## 出力の例 {#example-output}

実 DB に期待する列が欠落しており、想定外の索引が存在する場合、コンソール概要にはポリシー判定、オブジェクト件数、差分が見つかった各オブジェクトが表示されます。

```text
Schema drift match check (sqlapp.schema-drift v1, PostgreSQL)
  policy: FAILED - unsuppressed ERROR finding(s): 1 (failOnSeverity=ERROR)
  objects: 12 (matched 10, different 0, missing 1, extra 1, name differs 0, out of scope 0)
  rule evaluations: 12 (drift 2, no drift detected 10, indeterminate 0)
  findings: 2 (error 1, warning 1, info 0, suppressed 0)
  ERROR DRIFT001 COLUMN shop.sales.customer.email: Expected column is missing from the actual database.
  WARNING DRIFT002 INDEX shop.sales.customer.idx_tmp_support: Unexpected index exists in the actual database.
```

Markdown レポート（`markdownReportFile`）には、各 finding ごとにそのまま貼り付けられる `policy.suppressions` の YAML スニペットが出力され、`INDETERMINATE` の式や範囲外のオブジェクト種別も独立したセクションに一覧化されます。

## 規則 {#rules}

| 規則 | 条件 | 既定の重要度 |
|---|---|---|
| `DRIFT001` | 期待するオブジェクトがない | ERROR |
| `DRIFT002` | 期待していないオブジェクトが DB にある | WARNING |
| `DRIFT003` | 列定義の違い: 型、長さ、スケール、NOT NULL、identity、生成列、照合順序 | ERROR |
| `DRIFT004` | 列の default の違い | WARNING |
| `DRIFT005` | 制約の違い: 主キー、一意、外部キー、CHECK | ERROR |
| `DRIFT006` | 索引の違い: 列、順序、一意性、種類、述語 | WARNING |
| `DRIFT007` | ビューまたはマテリアライズドビューの定義の違い | WARNING |
| `DRIFT008` | シーケンス属性の違い（現在値は除く） | WARNING |
| `DRIFT009` | 同じ制約または索引で名前だけが違う | INFO |
| `DRIFT010` | その他の属性の違い（コメント、格納オプション、列順など） | INFO |

オブジェクトは完全な名前で対応付け、名前変更は推測しません。片側にしかない制約または
索引が、反対側のちょうど一つのオブジェクトと同じ定義を持つ場合は、`DRIFT001` と
`DRIFT002` ではなく `DRIFT009` として一件で報告します。

比較したオブジェクトはすべて記録します。一致したオブジェクトは各規則で
`NO_RISK_DETECTED` になり、欠落または余分なオブジェクトは `DRIFT001` または `DRIFT002`
になります。レポートでは `RISK_DETECTED` を「ドリフト検出」と表示します。

### 式の文字列 {#expression-text}

default 値、CHECK 条件、ビューの文、索引の述語は文字列として比べます。引用符の外の空白と、
式全体を囲む括弧は無視し、それ以外は正規化しません。残った違いはドリフトではなく
`INDETERMINATE` とします。DB は与えられた式をよく書き換えるためです（例: `0` が
`'0'::integer` になる）。両方の文字列を記録します。このような違いで失敗させるには
`failOnIndeterminate = true` を設定します。片側にしかない default はドリフト
（`DRIFT004`）です。

### 範囲外 {#out-of-scope}

ルーチン、トリガー、シノニム、型、ドメイン、パッケージ、権限、ユーザーとロール、
表領域、パーティションは比較しません。こうしたオブジェクトに違いがある場合や片側にしか
ない場合は、`UNSUPPORTED_OBJECT_TYPE` の範囲外項目として列挙し、違いがあることは
見えるが判定はしていない状態にします。ビューの列はビューの文から導かれるため比較しません。

期待側の Schema XML が設定していない catalog 名やスキーマ名（たとえば外部キーの参照先
テーブルの catalog）は違いとして扱いません。

## ポリシーと抑止 {#policy-and-suppressions}

ポリシー、抑止、失敗条件は [DDL リスク診断](ddl-risk-diagnostics.md#policy-and-suppressions)
と同じです。

```yaml
failOnSeverity: ERROR
failOnIndeterminate: false
ruleSeverities:
  DRIFT002: ERROR
suppressions:
  - id: dba-monitoring-index
    ruleId: DRIFT002
    target:
      catalog: app
      schema: public
      type: INDEX
      parent: orders
      name: ix_orders_monitoring
    reason: Index added by the DBA team for monitoring
```

`policyFile` で指定するか、設定ファイルの `policy:` の下に書きます。finding の対象には
期待側の catalog 名とスキーマ名を使います。JSON と Markdown のレポートには、抑止されて
いない finding ごとに貼り付け用の抑止設定が含まれます。

## 設定ファイル {#configuration-file}

```yaml
expectedSchemaFile: schema/expected.xml
actualSchemaFile: build/actual.xml   # omit to read the task's data source
reportFile: reports/schema-drift.json
markdownReportFile: reports/schema-drift.md
sarifReportFile: reports/schema-drift.sarif   # for CI, see SARIF reports for CI
policy:
  failOnSeverity: ERROR
```

タスクのプロパティの代わりに `configFile` だけを設定します。両方で指定した設定はエラーです。
接続設定はこのファイルからは読まず、常にタスクの `dataSource` から取ります。

## CI 向けの SARIF {#sarif-for-ci}

`sarifReportFile` を設定すると、GitHub code scanning などの CI がプルリクエストに
表示できる SARIF 2.1.0 のレポートを書きます。[CI 向けの SARIF レポート](ci-sarif.md) を
参照してください。

## 失敗と JSON レポート {#failures-and-the-json-report}

| 状況 | 結果 |
|---|---|
| ポリシー失敗 | レポートを書いた後、`POLICY_FAILED` の `SchemaDriftCommandException` |
| 設定不正、`actualSchemaFile` とデータソースの両方またはどちらもない、DB 製品が不明 | `CONFIGURATION_ERROR` |
| Schema XML の破損、接続やメタデータ読み取りの失敗 | `INPUT_ERROR` |
| レポートを書けない | `IO_ERROR` |

JSON レポート（`artifactType: sqlapp.schema-drift-report`、`formatVersion: 1`）は
DDL リスクレポートと同じエンベロープと fingerprint を使います。`inputs` には期待側の
ファイルとその SHA-256、および実際側の取得元を記録します。取得元は、ファイルとその
SHA-256 を伴う `SCHEMA_XML` か、読み取り時刻を伴う `DATABASE_METADATA` です。
JDBC URL と認証情報は記録しません。DB 製品とバージョンは `database` にあります。

## Java API {#java-api}

```java
SchemaDriftResult result = SchemaDriftAnalyzer.analyze(expected, actual,
        SchemaDriftOptions.defaults().withPolicy(policy));
if (!result.policyPassed()) {
    result.findings().forEach(finding -> System.out.println(finding.ruleId() + " " + finding.reason()));
}
```

`expected` と `actual` はどちらも `Catalog`、`Schema` または `Table` です。診断器は
モデルを比べるだけで、DB の読み取りは `CheckSchemaDriftCommand` が行います。

設計は [スキーマドリフトの一致検査の設計](../development/schema-drift-match-check-design.md)
にあります。
