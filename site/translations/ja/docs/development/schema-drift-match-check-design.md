# スキーマドリフトの一致検査 {#schema-drift-match-check}

状態: レビュー用の仕様ドラフト（2026-12-12）。初版は同日に実装（第9節を参照）。

ここに記載する型名・設定名は新規 API の提案であり、既存 API の存在を示さない。

## 1. 目的 {#1-purpose}

ドリフトの一致検査は、「DB が、それを記述しているはずの Schema とまだ一致しているか」
という一つの問いに答える。期待する Schema（契約。通常はリポジトリに置いた Schema XML）と、
DB から読み取った実際の Schema を比べ、証明できた差分、判定できなかった差分、
検査しなかったオブジェクトをすべて報告する。

[SchemaCompatibilityAnalyzer](../../sqlapp-core/src/main/java/com/sqlapp/data/schemas/migration/SchemaCompatibilityAnalyzer.java)
とは別の機能とする。

| | 互換性検査（既存） | ドリフトの一致検査（本仕様） |
|---|---|---|
| 問い | 実環境に対して移行をまだ実行できるか | 実環境は契約と同一か |
| 対象 | テーブル、列、主キー | テーブル、列、制約、索引、ビュー、シーケンス（第4節） |
| 余分なオブジェクト | おおむね互換 | ドリフト |
| 結果 | `COMPATIBLE` / `CONDITIONAL` / `BREAKING` | 共通診断契約 |

既存の診断器、その意味、および呼び出し元
（[MigrationSchemaDriftAssessor](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/migration/schema/MigrationSchemaDriftAssessor.java)）
は変更しない。

DDL リスク診断と同様に、結果は保証ではない。`NO_RISK_DETECTED` は、記録した規則が
記録した条件の下で差分を見つけなかったことだけを意味する。

## 2. 入力 {#2-inputs}

- 期待側: `Catalog`、`Schema` または `Table`。command は Schema XML から読む。
- 実際側: 同じ種類のオブジェクト。command は Schema XML のスナップショット
  （`actualSchemaFile`）から読むか、`SynchronizeSchemaCommand` と同じく既存の
  メタデータリーダーで実 DB に接続して読む。読むのはメタデータだけで、データの読み取りや
  DDL・DML の実行は行わない。
- 比較そのものはオフラインで core に置く。接続を扱うのは command だけとする。

範囲は、期待側のオブジェクトと、同じ入れ物に属する実際側のオブジェクトとする。
期待側が Schema なら、実 DB のそのスキーマにある余分なテーブルも比較し、
他のスキーマは読まない。レポートには範囲を記録し、範囲外のオブジェクトは検査して
いないことを明記する。

期待側と実際側は同じ DB 製品でなければならない。製品が異なる場合は設定エラーとする
（その用途には移行 assessment を使う）。製品とバージョンは入力または
`databaseProduct` / `databaseVersion` から、DDL リスク診断と同じ規則で決める。
実 DB から読んだ製品とバージョンはレポートに記録する。

## 3. 対応付けと比較 {#3-matching-and-comparison}

比較には新しい比較コードではなく既存の Schema 差分（`DbObject.diff` と `EqualsHandler`）を
使い、ドリフト検査と SQL 生成で「等しい」の意味を揃える。既定のハンドラーは
`DefaultSchemaEqualsHandler` で、作成日時、統計情報、行数、シーケンスの現在値はすでに
無視される。パーティション定義はパーティションメンテナンスで時間とともに変わるため、
既定では比較しない（`skipPartitionChanges`）。

オブジェクトは完全な名前（catalog、schema、parent、name）で対応付ける。名前変更は
推測しない。制約または索引が片側にしかなく、定義が同じで名前だけ違うオブジェクトが
反対側にしかない場合は、欠落と余分の二件ではなく名前の違い（DRIFT009）として一件で
報告する。対応付けるのは候補がちょうど一つのときだけとする。

本リリースでは式の文字列を正規化しない。default 値、CHECK 条件、ビューの文、索引の式が
文字列としてだけ異なる場合、本当の変更なのか DB が同じ式を書き換えたのかを sqlapp は
区別できない。このような差分はドリフトではなく `INDETERMINATE` とし、両方の文字列を
記録する。隔離した開発用 DB による正規化は後続で行い、その時点でこれらを判定済みの結果に
できる。このような差分を失敗にしたい利用者は `failOnIndeterminate: true` を設定する。

## 4. 規則 {#4-rules}

| ruleId | 条件 | 既定の重要度 |
|---|---|---|
| `DRIFT001` | 期待するオブジェクトが実 DB にない | ERROR |
| `DRIFT002` | 期待していないオブジェクトが実 DB にある | WARNING |
| `DRIFT003` | 列定義の違い: データ型、長さ、スケール、NOT NULL、identity、生成列 | ERROR |
| `DRIFT004` | 列の default の違い（文字列だけの違いは INDETERMINATE） | WARNING |
| `DRIFT005` | 制約の違い: 主キー、一意、外部キー（列、参照先テーブルと列、カスケード規則）、CHECK（文字列だけの違いは INDETERMINATE） | ERROR |
| `DRIFT006` | 索引の違い: 列、順序、一意性、索引の種類、述語・式（文字列だけの違いは INDETERMINATE） | WARNING |
| `DRIFT007` | ビューまたはマテリアライズドビューの定義の違い（文字列だけの違いは INDETERMINATE） | WARNING |
| `DRIFT008` | シーケンス属性の違い（開始値、増分、最小、最大、循環、キャッシュ。現在値は除く） | WARNING |
| `DRIFT009` | 同じ制約または索引で名前だけが違う | INFO |
| `DRIFT010` | 検査対象オブジェクトのその他の属性の違い（コメント、列順など） | INFO |

DRIFT001 と DRIFT002 は、この表の対象種類（テーブル、列、制約、索引、ビュー、
マテリアライズドビュー、シーケンス）すべてに適用する。
両側にあるオブジェクトは、その種類の内容規則ごとに一つの `RuleEvaluation` を作る
（たとえば列なら DRIFT003、DRIFT004、DRIFT010）。一致したオブジェクトも省かず
`NO_RISK_DETECTED` として記録する。片側にしかないオブジェクトは DRIFT001 または DRIFT002 で
評価し、欠落または余分なテーブルの子は一つずつ列挙しない。
finding には属性名と両側の値を記録する。

本リリースで範囲外とするもの（`OUT_OF_SCOPE` と理由を付けて列挙し、黙って落とさない）:
ルーチン、トリガー、シノニム、型、ドメイン、パッケージ、権限、ユーザーとロール、
表領域、パーティション、その他の種類。こうしたオブジェクトが片側にしかない場合や
違いがある場合は範囲外の項目にその旨を書き、差分はあるが判定していないことが
利用者に分かるようにする。

## 5. ポリシー、レポート、失敗 {#5-policy-report-and-failure}

ポリシー、抑止、失敗条件、実行失敗、JSON・Markdown レポートは DDL リスク診断の仕様
（[第6節〜第8節](ddl-risk-diagnostics-design.md#6-policy-and-suppressions)）に変更なく従う。
`failOnSeverity`（既定 ERROR）、`failOnIndeterminate`（既定 false）、`ruleSeverities`、
ruleId と完全なターゲットによる理由必須の抑止、未使用の抑止の警告、ポリシー失敗と
実行失敗の区別がそのまま適用される。接続やメタデータ読み取りの失敗は実行失敗
（`INPUT_ERROR`）であり、`INDETERMINATE` にはしない。

レポートは共通エンベロープを持つ新しい成果物種別（`sqlapp.schema-drift-report`）とする。
DDL リスク診断の項目に加えて、実際側の取得元（ファイルとその SHA-256、または接続先の
製品・バージョンと読み取り時刻。パスワードや URL 内の認証情報は含めない）と
equals ハンドラーの設定を記録する。表示では `RISK_DETECTED` を「ドリフト検出」と書き、
保存する enum 値は共通のものを使う。

## 6. API と入口 {#6-api-and-entry-points}

- core: `com.sqlapp.data.schemas.diagnostics` の
  `SchemaDriftAnalyzer.analyze(expected, actual, options)`。不変の `SchemaDriftResult` を返す。
- command: YAML 設定（`expectedSchemaFile`、`actualSchemaFile` またはデータソース、
  `reportFile`、`markdownReportFile`、`policy`）を受け取る `CheckSchemaDriftCommand`。
- Gradle: command を呼び出す `checkSchemaDrift` / `CheckSchemaDriftTask`。

```yaml
expectedSchemaFile: schema/expected.xml
actualSchemaFile: build/actual.xml
reportFile: reports/schema-drift.json
markdownReportFile: reports/schema-drift.md
policy:
  failOnSeverity: ERROR
  failOnIndeterminate: false
  ruleSeverities:
    DRIFT002: ERROR
  suppressions:
    - id: dba-monitoring-index
      ruleId: DRIFT002
      target:
        catalog: null
        schema: public
        type: INDEX
        parent: orders
        name: ix_orders_monitoring
      reason: Index added by the DBA team for monitoring
```

`actualSchemaFile` とデータソースの両方を指定した場合は設定エラーとする。

## 7. 後続の作業 {#7-later-work}

- 隔離した開発用 DB で期待側と実際側を正規化し、文字列だけの差分を判定済みの結果にする。
- 対象種類の追加: ルーチン、トリガー、シノニム、権限。
- `MigrationSchemaDriftAssessor` から一致検査も実行できるオプション。
- 他の診断と合わせた CI・SARIF 出力（実装済み：[SARIF レポート](sarif-report-design.md)）。

## 8. 受け入れ基準 {#8-acceptance-criteria}

- 各規則について、ドリフト検出・検出なし・判定不能（該当する場合）。
- すべての階層での欠落と余分。名前違いの対応付けを候補一つ・複数の両方で確認する。
- 式の文字列だけの違いは INDETERMINATE、同じ文字列は NO_RISK_DETECTED。
- 範囲外の種類が理由付きでレポートに出る。
- 抑止、重要度の変更、未使用の抑止、失敗条件の結果が Java API・command・Gradle で一致する。
- 同じ DB に対して、ファイル入力と実 DB 入力が同じ結果になる（実 DB のテストは他の
  統合テストと同じローカル PostgreSQL を使い、他のテストは DB を必要としない）。
- 接続や読み取りの失敗は、失敗レポート付きの実行失敗になる。

## 9. 初版の実装状況（2026-12-12） {#9-first-release-implementation-status-2026-12-12}

利用者向けガイドは [スキーマドリフトの一致検査](../gradle-plugin/schema-drift.md) にある。

- core: `com.sqlapp.data.schemas.diagnostics` の `SchemaDriftAnalyzer`、`SchemaDriftRules`
  （DRIFT001〜DRIFT010）と結果の型。DB 条件の解決は DDL リスク診断と共有する。
- command: `CheckSchemaDriftCommand`、YAML 設定、JSON・Markdown・コンソール出力
  （`SchemaDriftReport`）。
- Gradle: `checkSchemaDrift` / `CheckSchemaDriftTask`。データソースは任意。

実装中に決めたこと:

- 文字列比較で無視するのは、引用符の外の空白と式全体を囲む括弧だけで、大文字小文字は
  区別する。行の並びとして保存された文は改行でつないでから比べる。
- 実 DB を読むのは期待側が Catalog または Schema のときだけで、そこに書かれたスキーマだけを
  読む。Table の場合は `actualSchemaFile` を使う。DB にないスキーマは欠落として報告する。
- 接続設定は YAML 設定からは読まず、常に command のデータソースまたはタスクの `dataSource`
  から取る。レポートには読み取り時刻と製品・バージョンを記録し、JDBC URL は記録しない。
- 対応付けたオブジェクトの識別属性（名前、catalog、スキーマ、テーブル名）は比較しない。
  期待側が設定していない修飾用の catalog 名やスキーマ名（外部キーの参照先テーブルの
  catalog など）は違いとしない。
- 照合順序と文字セットは列定義（DRIFT003）、コメントは DRIFT010 とする。索引の格納
  オプション（表領域、圧縮、パーティション）と制約の背後の索引名は DRIFT010 とする。
- ビューの列、ビューの制約と索引は文から導かれるため比較しない。実際側のテーブルの
  パーティション子テーブルは範囲外とする。
- DRIFT009 の対応付けでは DRIFT010 の属性を無視する。コメントだけが違う名前変更済みの
  索引も対応付ける。

検証: core の単体テスト、HSQLDB を実 DB とスナップショットの両方で読んで同じ結果になる
command のテスト、Gradle タスクのテスト。他の製品の実 DB では未検証。
