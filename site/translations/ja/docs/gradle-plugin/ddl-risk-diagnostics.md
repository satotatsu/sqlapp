# DDL リスク診断 {#ddl-risk-diagnostics}

sqlapp は、スキーマ変更を適用する前にそのリスクを診断します。変更前と変更後の
Schema XML を渡すと、`diagnoseDdlRisk` は `generateDiffSql` と同じスキーマ差分で
両者を比較し、データを失う変更や既存の行で失敗する変更を報告します。DB は読まず、
SQL も実行しません。

レポートはレビューの根拠であり、安全の保証ではありません。ルールが検査した内容、
判定できなかった内容、範囲外だった内容を一覧にします。このリリースでは実データを
検査しないため、リスクの検出は「行によっては失敗する、またはデータを失う」という
意味で、「必ず失敗する」という意味ではありません。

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

## ルール {#rules}

| ルール | 変更 | 既定の重要度 | 意味 |
|---|---|---|---|
| `DDL001` | 既存テーブルの削除 | ERROR | 行が失われる。空かどうかは検証しない |
| `DDL002` | 既存列の削除 | ERROR | 値が失われる |
| `DDL003` | 列の型の縮小、または型の系統の変更 | WARNING | 値のあふれ・切り捨て・変換の失敗が起こりうる |
| `DDL004` | 既存列の NOT NULL 化 | WARNING | NULL が残っていると失敗する |
| `DDL005` | 既存テーブルへの一意制約・主キー・一意インデックスの追加 | WARNING | キーの重複（や NULL）があると失敗する |
| `DDL006` | 既存テーブルへの NOT NULL 列の追加 | WARNING | 既存の行に値が必要 |

ルール ID は変更も再利用もしません。対象内の変更に対する各ルールの評価は、次の
3つのいずれかになります。

- `RISK_DETECTED`：ルールがリスクを見つけ、finding を記録した。
- `NO_RISK_DETECTED`：記録した条件の範囲でルールが何も見つけなかった。安全の
  証明ではありません。
- `INDETERMINATE`：静的には判定できない。製品固有の型、不明な長さの単位、
  `DEFAULT CURRENT_TIMESTAMP`、新しい identity 列などです。

どのルールも扱わない変更は、理由付きで範囲外として残します。新しいテーブル
（`NEW_OBJECT`）、NULL 可能な列やインデックスの削除のような変更
（`NO_APPLICABLE_RULE`）、CHECK や FOREIGN KEY の追加（`RULE_NOT_IMPLEMENTED`）、
ビューのようなオブジェクト型（`UNSUPPORTED_OBJECT_TYPE`）です。範囲外の変更は
判定不能には数えません。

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

## 設定ファイル {#configuration-file}

タスクのプロパティの代わりに、`configFile` だけを設定することもできます。相対パスは
設定ファイルのディレクトリを基準に解決し、未知のキーはエラーにします。

```yaml
beforeSchemaFile: schema/before.xml
afterSchemaFile: schema/after.xml
reportFile: reports/ddl-risk.json
markdownReportFile: reports/ddl-risk.md
databaseProduct: PostgreSQL   # only when the Schema XML does not record it
databaseVersion: "16"
columnRenameDetection: NONE   # NONE (default), INFER or EXPLICIT, as used to generate the SQL
columnRenamesFile: schema/renames.yaml   # declared renames, only with EXPLICIT
sqlFiles: [migrations/V3__manual.sql]
policy:
  failOnSeverity: ERROR
```

同じ設定を設定ファイルとタスクのプロパティの両方で指定するとエラーです。設定は
合成しません。

## 失敗と JSON レポート {#failures-and-the-json-report}

| 状況 | 結果 |
|---|---|
| ポリシーが失敗した | レポートを書いた後、`POLICY_FAILED` の `DdlRiskCommandException` |
| 設定が不正、DB 製品やバージョンがない、rename の宣言が不正または矛盾している | `CONFIGURATION_ERROR` |
| Schema XML や rename の宣言ファイルが壊れている、読めない | `INPUT_ERROR` |
| レポートを書けない | `IO_ERROR` |

実行の失敗を判定不能に変えることはありません。可能な場合は、
`execution.status: FAILED` の失敗レポートを `reportFile` に書きます。レポートは
UTF-8 で、置き換えが一度に済む方式で書き込みます。入力と同じパスのレポートは
拒否します。

JSON レポート（`artifactType: sqlapp.ddl-risk-report`、`formatVersion: 1`）には、
入力とその SHA-256（`columnRenamesFile` を含む）、ルールセット、DB の条件、適用されたポリシー、検査範囲、要約、
すべての変更、すべてのルール評価、finding、設定の診断が入ります。要約は明細から
再計算できます。`reportFingerprint` は自分自身を除くレポート全体を対象とし、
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
