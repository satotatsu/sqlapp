# CI 向けの SARIF レポート {#sarif-reports-for-ci}

`diagnoseDdlRisk` と `checkSchemaDrift` は、JSON と Markdown のレポートに加えて
SARIF 2.1.0 のレポートを書けます。GitHub code scanning など SARIF を読む CI は、
各 finding を、それに関係する Schema XML の行に表示します。

SARIF レポートは同じ結果の別の表示です。レビューの証拠は引き続き fingerprint を持つ
JSON レポートで、ポリシーが失敗すればタスクはこれまでどおりビルドを失敗させます。

## Gradle {#gradle}

```groovy
diagnoseDdlRisk {
    beforeSchemaFile = file("schema/before.xml")
    afterSchemaFile = file("schema/after.xml")
    sarifReportFile = layout.buildDirectory.file("reports/ddl-risk.sarif")
}

checkSchemaDrift {
    expectedSchemaFile = file("schema/expected.xml")
    actualSchemaFile = file("build/actual.xml")
    sarifReportFile = layout.buildDirectory.file("reports/schema-drift.sarif")
}
```

設定ファイルでのキーは `sarifReportFile` で、他のレポートと同じく設定ファイルの
ディレクトリを基準に解決します。

レポート内のファイルのパスは `sarifBaseDirectory` からの相対パスで、既定はルート
プロジェクトのディレクトリです。Gradle のビルドが、CI がチェックアウトする
リポジトリのルートにない場合に設定します。

```groovy
diagnoseDdlRisk {
    sarifBaseDirectory = layout.projectDirectory.dir("..")
}
```

このディレクトリの外にあるファイルは、絶対パスの `file:` URI で書きます。

## レポートの内容 {#what-the-report-contains}

| SARIF | 内容 |
|---|---|
| ルール | ルールセットの各ルール。タイトルと既定のレベル付き |
| 結果 | 各 finding。レベルは実効の重大度から `error`、`warning`、`note` |
| 位置 | 変更後の Schema XML（`diagnoseDdlRisk`）または期待する Schema XML（`checkSchemaDrift`）の、そのオブジェクトの行。オブジェクトがファイルにないときはそのテーブルまたはスキーマの行 |
| 論理的な位置 | オブジェクトの修飾名と種類 |
| 抑止 | ポリシーで抑止した finding は受け入れたリスクなので含めない。JSON と Markdown のレポートには載る |
| 判定不能 | 判定できなかったルールは `INDETERMINATE` の印を付けた結果にする。ポリシーが判定不能で失敗する設定なら `error`、そうでなければ `note` |
| 実行 | ポリシーが通ったか、その理由、設定の診断 |

カテゴリ（`automationDetails.id`）は `sqlapp/ddl-risk/` または
`sqlapp/schema-drift/` なので、同じコミットに両方のレポートをアップロードできます。
設定エラーのように結果ができる前に失敗した実行では、SARIF レポートは書きません。

## GitHub Actions {#github-actions}

タスクがビルドを失敗させたときもレポートをアップロードして、finding が
プルリクエストに表示されるようにします。

```yaml
- name: Diagnose DDL risks
  run: ./gradlew diagnoseDdlRisk
- name: Upload SARIF
  if: always()
  uses: github/codeql-action/upload-sarif@v4
  with:
    sarif_file: build/reports/ddl-risk.sarif
```

ジョブには `security-events: write` の権限が必要です。プライベートリポジトリで
code scanning を使うには GitHub Advanced Security が必要です。

## このリポジトリでの例 {#example-in-this-repository}

ワークフロー `.github/workflows/diagnostics-sarif.yml` は、`docs/examples/diagnostics-ci`
にある架空のスキーマ変更（`before.xml`、`after.xml` と、ずれのあるスナップショット
`actual.xml`）に対して両方の検査を実行します。両方のレポートを公式の SARIF 2.1.0
スキーマで検証し、code scanning にアップロードします。例のポリシーは、
削除する列の1つを理由付きで受け入れるのでその finding はアラートにならず、ドリフトの
ルールを `WARNING` に下げるので、例を変更するプルリクエストの code scanning の
チェックは失敗しません。
ローカルでは次のように実行します。

```bash
./gradlew --init-script docs/examples/diagnostics-ci/diagnostics.init.gradle exampleDiagnosticsSarif
```

レポートは `build/reports/diagnostics` に書かれます。

対応の全体は [SARIF レポートの設計](../development/sarif-report-design.md) を
参照してください。
