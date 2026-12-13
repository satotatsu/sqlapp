# 診断の SARIF レポート {#sarif-reports-for-diagnostics}

状態：`diagnoseDdlRisk` と `checkSchemaDrift` で実装済み。

## 1. 目的 {#1-purpose}

DDL リスク診断とスキーマドリフトの一致検査は、すでに JSON、Markdown、コンソールの
要約を書く。GitHub code scanning などの CI は、代わりに Static Analysis Results
Interchange Format（SARIF）2.1.0 を読む。SARIF レポートがあれば、独自のスクリプトなしに、
プルリクエスト上で各 finding を関係する Schema XML の隣に表示できる。

SARIF は追加の出力である。JSON レポートは fingerprint を持つレビューの証拠のままで、
SARIF レポートは同じ結果の表示であり、独自の fingerprint を持たない。ポリシーの結果
（タスクの成否）は変わらない。

## 2. 入口 {#2-entry-points}

- `DiagnoseDdlRiskCommand` と `CheckSchemaDriftCommand` に `sarifReportFile` を追加する。
- YAML 設定ファイルは `sarifReportFile` を受け付け、他のレポートのパスと同じく
  設定ファイルを基準に解決する。
- Gradle タスク `diagnoseDdlRisk` と `checkSchemaDrift` に `sarifReportFile` を追加する。
- `sarifBaseDirectory` は、成果物のパスの基準となるディレクトリを設定する。実行環境の
  設定なので、`configFile` と一緒に使ってよい。既定は、コマンドでは作業ディレクトリ、
  Gradle タスクではルートプロジェクトのディレクトリで、通常は CI がアップロードする
  リポジトリのルートである。

他のレポートと同じく、同じファイルを2つの出力に指定したり、入力と同じファイルを
指定したりすることはできない。

結果ができる前に失敗した実行（設定・入力・データベースのエラー）は SARIF ファイルを
書かない。エラーは JSON の失敗レポートと例外が伝える。
ポリシーの失敗では SARIF レポートを書いてから、ビルドを失敗させる。

## 3. 対応 {#3-mapping}

1つのレポートにつき SARIF の run を1つ作る。

| SARIF | 元 |
| --- | --- |
| `tool.driver.name` | `sqlapp` |
| `tool.driver.version` | producer のバージョン（パッケージされていないときは `unknown`） |
| `tool.driver.rules` | ルールセットのルール：`id`、`shortDescription` = タイトル、`defaultConfiguration.level`、`properties.ruleVersion`、`requiresLiveData`、`liveDataChecks` |
| `automationDetails.id` | `sqlapp/ddl-risk/` または `sqlapp/schema-drift/`。1つのコミットに両方のレポートをアップロードできる |
| `originalUriBaseIds.SRCROOT` | `sarifBaseDirectory` |
| `invocations[0].executionSuccessful` | `true`。ポリシーの失敗は結果であり、ツールの失敗ではない |
| `invocations[0].properties` | `policyPassed`、`policyReasons` |
| `invocations[0].toolConfigurationNotifications` | 使われなかった抑止などの設定の診断 |
| run の `properties` | ルールセットの ID とバージョン、要約の件数、注意書き |

### 3.1 finding {#31-findings}

抑止されていない各 finding を1つの結果にする。

- `ruleId`、`ruleIndex`。
- `level` は実効の重大度から：ERROR は `error`、WARNING は `warning`、INFO は `note`。
- `message.text`：対象の表示名、理由、対処。
- `partialFingerprints["sqlappTarget/v1"]`：ルール ID と対象（catalog、schema、type、
  parent、name）の SHA-256。ファイルの無関係な行が動いても変わらないので、code
  scanning はアラートを再オープンせず、開いたままにする。
- ポリシーで抑止した finding は結果にしない。受け入れたリスクでありアラートではない。
  また GitHub code scanning は、受け入れ済みの SARIF の `suppressions` を持つ結果にも
  アラートを開く（このリポジトリで確認済み）。JSON と Markdown のレポートには載り、
  run の要約では `suppressedFindings` に数える。
- `properties`：finding の ID、変更または項目の ID、根拠、既定の重大度、実データ検証の状態。

### 3.2 判定不能 {#32-indeterminate-outcomes}

範囲内の `INDETERMINATE` の評価は、そのルールの結果にし、メッセージを
"Could not decide: ..."、`properties.outcome = INDETERMINATE` とする。レベルは、
ポリシーが判定不能で失敗する設定なら `error`、そうでなければ `note` で、アラートが
ビルドを失敗させるものと一致する。`NO_RISK_DETECTED` の評価は結果にしない。

### 3.3 位置 {#33-locations}

finding は SQL の行ではなくデータベースのオブジェクトに関するものである。各結果は、
レビュー担当者が編集する Schema XML を指す。

- DDL リスク：変更後の Schema XML（`afterSchemaFile`）。
- スキーマドリフト：期待する Schema XML（`expectedSchemaFile`）。

領域は対象の要素の行である。位置の特定では XML を StAX で1回読み、`catalog`、
`schema`、`table`、`view` / `sequence` の要素を `name` でたどる。列・索引・制約は
そのテーブルの要素の中から探す。オブジェクトがファイルにないとき（例えば削除した列）は、
最も近い外側のオブジェクト（テーブル、次にスキーマ、次にカタログ）を使い、何も一致
しなければ1行目とする。対象で指定されていない名前は、どの名前とも一致する。

`logicalLocations` には完全修飾名と、対象の種類を小文字にしたものを入れ、行が
おおよそでもオブジェクトが分かるようにする。

URI は、ファイルが `sarifBaseDirectory` の下にあれば `SRCROOT` からの相対で、区切りは
`/` とする。そうでなければ base id なしの絶対 `file:` URI とする。

## 4. 含めないもの {#4-not-included}

- リハーサル（`rehearseDdl`）の SARIF レポート。そのドリフト部分は後でこの出力を
  再利用できる。
- プルリクエストへのコメント投稿と自動承認。
- SQL ファイル内の位置。

## 5. テスト {#5-tests}

- レベル、fingerprint、判定不能の対応。抑止した finding を含めないこと。
- 位置の特定：テーブル、列、制約、テーブルに戻る存在しないオブジェクト、1行目になる
  不明なオブジェクト。
- 相対と絶対の URI。
- ポリシーの失敗でもコマンドが SARIF レポートを書くこと、SARIF のパスが他の出力や
  入力と同じときに拒否すること。
- 設定ファイルのキーと Gradle のプロパティ。
- 出力が `version` `2.1.0` と必須のプロパティを持つ正しい JSON であること。
