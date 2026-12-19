# DDL リスク診断と共通レポート契約 {#ddl-risk-diagnostics-and-shared-report-contracts}

状態: 承認済み仕様。初版は 2026-12-12 に実装（第13節を参照）。承認日: 2026-12-05。

本書はレビュー承認済みの仕様である。実装後の利用者向けガイドは
`docs/` の英語を正本とし、日本語版は対応する翻訳パスに配置する。
ここに記載する型名・設定名は新規 API の提案であり、既存 API の存在を示さない。

## 1. 目的と初版の完成形 {#1-purpose-and-the-first-release}

sqlapp は汎用 DB ツールであり、マイグレーションは現在の主な対象である。
DDL 診断を異種 DB 移行だけの機能にはしない。

初版では、変更前・変更後の Schema を指定すると、構造化された変更一覧と
DDL リスク診断、適用範囲、抑止、失敗判定を得られるようにする。
Java API、command、Gradle は同一の診断器とポリシー評価器を利用する。
診断はオフラインで完結し、DB 接続・DDL/DML 実行は行わない。

安全性の保証ではなく、何を検査し、何を検査できず、何を意図的に許可したかを
レビュー可能にすることが目的である。Atlas との機能同等性や、Atlas が特定の
実データ検査を提供していないことは、本仕様の前提としない。

## 2. 現在の実装と配置方針 {#2-current-implementation-and-placement}

| 現在の実装 | 確認できた役割 | 本仕様での扱い |
|---|---|---|
| [MigrationAssessment](../../sqlapp-core/src/main/java/com/sqlapp/data/schemas/migration/assessment/MigrationAssessment.java) | `Finding` に ruleId、severity、evidence、object、reason、action、reference を保持 | 公開 record と enum を維持し、共通契約への adapter を追加 |
| [VerifyDatabaseMigrationDdlPhasesCommand](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/migration/assessment/VerifyDatabaseMigrationDdlPhasesCommand.java) | フェーズ別 DDL 成果物の fingerprint と承認条件を検証 | DDL の意味を診断する機能とは区別。検証器をリスク診断器に転用しない |
| [GenerateDiffSqlCommand](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/GenerateDiffSqlCommand.java) | Schema 差分を共有 SQL Factory に渡して SQL を生成 | 同じ差分を診断へ入力。生成 SQL の文字列から差分を逆推定しない |
| [SchemaCompatibilityAnalyzer](../../sqlapp-core/src/main/java/com/sqlapp/data/schemas/migration/SchemaCompatibilityAnalyzer.java) | テーブル・列・主キーを中心とした互換性検査 | 意味と既定動作を維持。一致検査は後続の別機能 |
| [MigrationSqlInspection](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/migration/schema/MigrationSqlInspection.java) | SQL 文・バッチ境界のプレビュー | SQL の意味解析や安全性診断として表示しない |
| [PartitionPlanReport](../../sqlapp-core/src/main/java/com/sqlapp/data/db/partition/PartitionPlanReport.java) | パーティション専用 JSON/text レポート | 既存形式を維持。共通契約への将来の adapter を想定 |

共通の診断型は `sqlapp-core` の移行パッケージ外、提案パッケージ
`com.sqlapp.data.diagnostics` に配置する。DDL 固有の変更・ルールは
`com.sqlapp.data.schemas.diagnostics` に置く。
共有モデルを複数の利用経路と assessment から利用するため core が必要である。
YAML/JSON ファイル I/O、レポート出力と command は `sqlapp-command` が担当する。
Gradle は lazy property の公開と command 呼び出しだけを担当する。
新しいモジュール依存は初版では追加しない。

assessment adapter は `BLOCKER → ERROR`、`WARNING → WARNING`、`REVIEW → INFO`
と変換し、元の重要度・evidence を provenance に保持する。
これは表示用の変換であり、既存 assessment の blocker 判定を変更しない。
旧 API が持たない「検出なし」「判定不能」の結果を adapter が作り出してはならない。

## 3. 対象範囲と変更一覧 {#3-scope-and-the-list-of-changes}

初版の入力は、同じ DB 製品・互換なバージョン条件の変更前後 Schema とする。
command は Schema XML を読み込む。製品・バージョン情報が欠ける場合は
明示指定を要求し、矛盾や異種 DB の組み合わせは設定エラーにする。
Java API も同じ入力条件を検証する。

Schema の既存差分表現から、変更前後の完全なオブジェクト ID を保持した
`SchemaChange` 一覧を作る。SQL を生成する場合は同じ差分と既存 SQL Factory を使う。
SQL の生成・実行に対応していることを診断結果から推論してはならない。

初版は DROP TABLE、DROP COLUMN、列の型・容量変更、既存列の NOT NULL 化、
NOT NULL 列追加、一意制約・主キー・一意インデックス追加を診断する。
その他の変更は一覧から落とさず、範囲外の理由を記録する。
新規テーブル内の制約など、既存行を持たないことがモデルから確実なケースは
データ依存リスクの対象にしない。

明示的に rename と表現された変更は rename として保持する。
類似した名前だけで DROP と ADD を rename に置き換えない。
入力の取得漏れを「削除」と誤認しないよう、選択範囲と入力完全性に関する
呼出側の宣言・注意事項をレポートに残す。XML の存在だけで DB 全体の完全性を保証しない。

手書き SQL の意味解析は初版の範囲外。
任意の `sqlFiles` を任意設定として受け取り、そのファイルごとに範囲外を記録できるが、
SQL 単独では診断を開始できない。ファイル未指定時は「手書き SQL 未検査」を明示する。
ファイルに含まれる文数・変更数を解析できたかのように数えない。

## 4. 適用範囲・判定・重要度・根拠 {#4-coverage-outcome-severity-and-evidence}

以下は別々の軸とする。

| 軸 | 値と意味 |
|---|---|
| 適用範囲 | `IN_SCOPE` / `OUT_OF_SCOPE`。後者には理由を必須とする |
| 判定状態 | 対象内のみ `RISK_DETECTED` / `NO_RISK_DETECTED` / `INDETERMINATE` |
| 重要度 | `INFO < WARNING < ERROR`。既定値と変更後の値を両方保持 |
| 根拠の方式 | 初版は `STATIC_SCHEMA`。後続で `LIVE_DATA`、`REHEARSAL` を追加可能 |
| 検証状態 | `NOT_PERFORMED` / `PASSED` / `FAILED` / `INDETERMINATE`。初版の実データ検証は必ず `NOT_PERFORMED` |
| 実行状態 | `COMPLETED` / `FAILED`。ポリシー不合格と処理失敗は別 |

判定の単位は「対象変更と適用ルール」の組とする。
適用可能なルールの評価を `RuleEvaluation` として保存し、リスク検出時は
一つ以上の `DiagnosticFinding` を関連付ける。
対象内だが型容量の意味を比較できないなどのケースは `INDETERMINATE` とする。
未実装オブジェクトを診断対象に含めたことにして判定不能件数を膨らませない。

一つの変更でリスク検出と別ルールの判定不能が同時に存在してよい。
全体に「安全」という bool を設けない。`NO_RISK_DETECTED` は、記録したルールと
入力条件の範囲で検出がなかったことだけを意味する。

Finding の必須情報は、安定した ruleId、changeId、構造化対象 ID、
既定/実効重要度、根拠、理由、推奨対応とする。参照 URL は任意。
対象 ID は catalog/schema/type/name/parent の分離形式で、ドット結合文字列を
識別子として使わない。短名の曖昧解決を禁止し、引用・大小文字規則を維持する。

データ依存ルールは `requiresLiveData=true` と必要な検査種別を保持する。
静的な危険性の検出と、実データ上の失敗の立証を混同しない。
将来の検査証跡には DB identity、検査時刻、snapshot/isolation 条件、件数や測定値、
検査方法を格納できるようにする。行値・機密データは既定で保存しない。

## 5. 初版のルール {#5-first-release-rules}

ID は初版公開後に変更・再利用しない。意味の非互換変更は新 ID とする。
ルール一覧と個別の ruleVersion を成果物に保持する。

| ruleId | 条件 | 既定重要度 | 静的診断の意味 |
|---|---|---|---|
| `DDL001` | 既存テーブル削除 | ERROR | 格納データを失う可能性。空であることは未検証 |
| `DDL002` | 既存列削除 | ERROR | 当該列のデータを失う可能性 |
| `DDL003` | 値域縮小または型の系統をまたぐ変更 | WARNING | 桁あふれ・切捨て・情報損失・変換失敗がデータ次第で発生 |
| `DDL004` | 既存列の nullable → NOT NULL | WARNING | NULL が残っていれば失敗する可能性 |
| `DDL005` | 既存テーブルへの一意制約・主キー・一意インデックス追加 | WARNING | 重複や NULL、DB の一意性規則次第で失敗する可能性 |
| `DDL006` | 既存テーブルへの NOT NULL 列追加 | WARNING（検出時） | default/identity の分類により検出・非検出・判定不能を分ける |

型縮小は単に length/scale の数値比較で判定しない。
DECIMAL は整数部と小数部の表現範囲、文字列は長さ単位、数値は符号と値域を考慮する。
共通 core で証明できる型の関係から始め、DB 固有型、単位不明、照合条件依存、
比較条件不明の同系統変換は `INDETERMINATE` とする。
VARCHAR → INTEGER、TIMESTAMP → DATE など、異なる型の系統への変更は
`RISK_DETECTED` とする。失敗が確定したという意味ではなく、値依存の変換失敗や
情報損失の可能性を検出したものとする。型の系統自体を識別できない場合は判定不能。

DDL005 は Schema モデルの一意インデックスも対象にする。同じ物理的な一意性が
制約と backing index の両方に現れる場合は、確実な関連情報に基づいて重複診断を避ける。
式・部分インデックスも追加のリスク自体は検出するが、式評価・predicate・NULL の
意味に関する実データ検証は未実施として残す。

DDL006 は次の分類とし、ロック・書換えの可能性はこのルールから分離する。

| default / identity | 判定 | 条件・限界 |
|---|---|---|
| default なし、identity なし | RISK_DETECTED | 既存行への値供給を確認できない |
| 非 NULL の定数リテラル default | NO_RISK_DETECTED | 対象型で表現可能と静的に確認できるもの。例：INTEGER に DEFAULT 0 |
| DEFAULT NULL または型に収まらない定数 | RISK_DETECTED | 定数であっても NOT NULL/型の条件を満たさない |
| 関数・揮発的な式・認識できない式 | INDETERMINATE | 式を実行して確認しない。文字列の見た目だけで定数扱いしない |
| identity あり | INDETERMINATE | 既存行への採番動作は製品・バージョン条件に依存し、初版では未検証 |
| 定数の型適合性・解釈が不明 | INDETERMINATE | 暗黙 cast、SQL mode、文字コード等を推測しない |

定数 default による検出なしは、既存行に供給する値の観点だけの判定であり、
DDL の対応可否、ロック・書換え、実行成功を保証しない。
明示 rename、既知の同型、証明できる拡張は関連ルールで検出なしにできる。

ロック、テーブル書換え、オンライン DDL、暗黙 commit の製品別診断は後続とし、
初版レポートでは未検査項目として明示する。将来の製品別ルールは owning dialect に置く。

## 6. ポリシーと抑止 {#6-policy-and-suppressions}

設定例（提案、初版の単独診断用）：

```yaml
beforeSchemaFile: schema/before.xml
afterSchemaFile: schema/after.xml
reportFile: reports/ddl-risk.json
markdownReportFile: reports/ddl-risk.md
policy:
  failOnSeverity: ERROR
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

最小設定は before/after の二つ。JSON/text の診断を確認でき、DB 接続不要。
`failOnSeverity` は `INFO` / `WARNING` / `ERROR` / `NONE`、既定は ERROR。
`failOnIndeterminate` の既定は false。
範囲外は判定不能に含めず、初版では単独の失敗条件にしない。
厳格運用でも failOnIndeterminate だけで全範囲が検査済みになるわけではないことを表示する。

抑止は ruleId と完全な構造化対象 ID の一致で評価し、理由を必須とする。
初版は glob、全ルール抑止、任意 SQL コメントによる抑止を提供しない。
同じ ruleId/target の重複抑止、未知 ruleId、不正な重要度、空理由、未知設定キーは設定エラー。
未解決の短名は推測しない。target の null は wildcard ではなく未設定 catalog 等の厳密値。

抑止は検出された finding にのみ適用する。判定不能と処理エラーは抑止できない。
抑止済みでも判定は RISK_DETECTED のまま、finding に suppressionId と理由を保持する。
重要度変更と抑止によって入力・変更一覧・元の評価を書き換えない。

finding に一件も一致しなかった抑止は `CONFIG_UNUSED_SUPPRESSION` の WARNING を出す。
この警告は抑止対象外であり、通常の重要度閾値では失敗対象になる。
一つの抑止が同一対象・ルールの複数 finding に一致する場合は全件を記録する。

各 finding の JSON/Markdown レポートに、完全な target（null を明示）と ruleId を
埋めたコピー可能な抑止 YAML 断片を付ける。名前の引用・escape を正しく行い、
id は重複しない提案値、reason は利用者が記入する空値とする。未記入のままでは
設定エラーとなることを表示し、許可理由を自動で捏造しない。

## 7. 集計と失敗条件 {#7-summary-and-failure-conditions}

集計は単位を明示し、次をそれぞれ出力する。

- 対象内/範囲外の変更数、範囲外理由別件数。
- ルール評価数と三つの判定状態別件数。
- finding 数（実効重要度別、抑止済み/未抑止別）。
- 未使用抑止数と設定診断数。
- 実データ検証の実施状態。

変更数とルール評価数と finding 数は一致しなくてよい。
手書き SQL ファイル数は別枠にし、変更数に足さない。
集計を保存済み明細から再計算できることを要件とする。

ポリシー不合格は、未抑止 finding または設定警告が重要度閾値以上、
あるいは failOnIndeterminate=true で対象内の判定不能が存在する場合。
`NONE` は重要度条件だけを無効化し、判定不能条件は独立して適用する。

診断完了とポリシー合否を別フィールドで返す。
ポリシー不合格でも明細とレポートを完成させてから command を失敗させる。
Java の診断 API はポリシー不合格で例外を投げず、結果に policyPassed=false を返す。
command は結果を保持してポリシー例外を送出し、Gradle はビルド失敗へ変換する。
プロセス起動経路がある場合は成功=0、不合格・実行失敗=非0とし、数値の区別は
既存 launcher の契約に合わせる。JSON の failureKind で確実に区別できるようにする。

設定不正、XML 破損、識別子の曖昧性、I/O エラー、内部例外は実行失敗であり、
INDETERMINATE に変換しない。制御された未対応条件だけを判定不能とする。
実行失敗時は可能なら failureKind と段階を持つ失敗レポートを出すが、
不完全な解析を COMPLETED として扱わない。書出し失敗も実行失敗とし元の例外を保持する。
出力先と入力ファイルの衝突を拒否し、UTF-8 と atomic replacement を使う。

## 8. 共通 plan/report 契約 {#8-shared-planreport-contract}

全成果物を一つの巨大な型に統合しない。診断・識別子・provenance と envelope 規約を
共有し、DDL/assessment/partition などのドメイン payload は維持する。

新規成果物の共通項目は artifactType、formatVersion、generatedAt (UTC)、
producerVersion、入力 fingerprints、設定 fingerprint、ruleset/version、
対象 DB 条件、実行状態、policyPassed、failureKind、coverage、summary、findings とする。
DDL payload は変更前後の ID、changeId と全ルール評価を含む。
将来の live verification は追加フィールド/新 formatVersion で拡張する。

fingerprint の正規化は既存実装を調査・再利用し、独立した canonical JSON 方式を新設しない。
[MigrationPlanArtifact](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/migration/schema/MigrationPlanArtifact.java)
は JSON の bytes ではなく、固定順のフィールドを `length:value;` で連結して UTF-8 で
SHA-256 に渡している。表示用 JSON の整形と fingerprint 入力表現を分離する。
このエンコード・hash 処理を互換性テスト付きで共通化し、新規成果物でも利用する。
既存の長さの単位、null 表現、順序、旧 formatVersion の計算は一切変更しない。
新規型のフィールド順とリスト順、型・null の区別はバージョン化した入力契約として
明記し、既存方式に曖昧さがあれば新規型のエンコードで区別する。旧 hash の修正とは分離する。
fingerprint は `sha256:` と小文字 hex。成果物の fingerprint は自己フィールドを除く
全内容を対象とし、承認対象が何であるかを明記する。
入力ファイルの SHA-256 とモデルの意味的 fingerprint は混同しない。
初版は正確な入力 bytes の SHA-256 を保持し、意味的正規化は行わない。
時刻を含む report fingerprint と、再実行で安定する入力/設定 fingerprint を分ける。
fingerprint は真正性の署名ではなく、外部に保持した期待値と照合して使う。

既存 MigrationPlan、実行 report、partition JSON の formatVersion・fingerprint 計算は
変更しない。初版は assessment adapter と新規 DDL report までを実装対象にし、
他の adapter は後続とする。Schema XML の形式変更は不要。

## 9. 提案 API と利用経路 {#9-proposed-api-and-entry-points}

高レベル入口は `DdlRiskAnalyzer.analyze(before, after, options)`。
結果から変更一覧、全評価、finding、coverage、policy 結果を取得できる。
通常利用者に planner/store/listener の組立てを要求しない。
入力モデルは変更せず、結果は immutable とする。

command は `DiagnoseDdlRiskCommand`、Gradle は `diagnoseDdlRisk` / `DiagnoseDdlRiskTask`
を追加する案とする。設定ファイル一つ、または before/after と任意の policy を指定できる。
同じ設定を二重指定した場合は曖昧な上書きをせずエラーにする。
DB 製品・バージョンは XML にあれば追加入力を不要とする。欠ける場合に使う
`databaseProduct` / `databaseVersion` は設定ファイルまたは Gradle task に一度保存できる。
片側に情報があるだけでは他方へ黙って補完せず、両入力へ適用する明示設定を要求する。
XML と設定の矛盾はエラー。欠落時のエラーには不足項目と設定例を表示する。
ファイルは command に集約し、Gradle は適切な Input/Output annotation と lazy 型を使う。
既存の migration / generateDiffSql の既定挙動には診断を自動挿入しない。
既存コマンドとの自動連携はこの単独経路の完成後に追加する。

初版の出力は JSON、Markdown と簡潔な console summary。
全形式で範囲外・判定不能・抑止済み件数と「安全保証ではない」を表示する。
Markdown は識別子等を escape する。SARIF 出力は [SARIF レポート](sarif-report-design.md) で
定める。PR 投稿、自動承認は後続。

## 10. 後続の機能境界 {#10-boundaries-of-later-features}

1. 隔離した開発用 DB によるリハーサルと正規化。既存 sqlapp-docker の能力と
   依存を確認して再利用し、core に Docker 依存を追加しない。仕様は
   [DDL リハーサル](ddl-rehearsal-design.md)（実装済み）。
2. DB 全体または明示範囲の厳密なドリフト一致検査。既存互換性検査を置換しない。
3. NULL/重複/最大長/変換可能性等の実データ検査。接続は明示指定、既定で実行しない。
4. 参照データの宣言的差分、CI/SARIF の adapter、既存 plan/report の追加 adapter。
   SARIF 出力は [SARIF レポート](sarif-report-design.md) で実装済み。
5. CHECK 制約・外部キー追加のデータ依存ルール。初版では未対応ルールによる
   範囲外として明示し、既存行に違反がないと推論しない。
6. Swing から同じ高レベル API を利用する診断表示。初版の実装には含めない。
7. 共通のデフォルト値関数定義と Dialect 対応表との連携。CURRENT_TIMESTAMP、
   CURRENT_DATE 等は初版では判定不能を維持し、対象製品・バージョン・型に対する
   既存行への値供給が確認できたものだけ、後続で DDL006 の検出なしへ拡張する。
8. identity 列追加の Dialect 別判定。追加構文の対応可否と既存行への採番動作を
   製品・バージョン別に検証する。初版は判定不能を維持する。

正規化では DB 製品/バージョン、encoding、collation、SQL mode、timezone、拡張等を
記録する。本番条件との差異が判明したら警告し、条件を取得できない場合も不明として表示。
正規化・リハーサル成功から本番のロック時間や性能を保証しない。

## 11. 受入条件と検証 {#11-acceptance-criteria-and-verification}

- 各ルールで検出/非検出/判定不能を必要な境界例で検証する。DECIMAL の整数部、
  符号、不明な長さ単位、default/identity 付き列、空の新規テーブルを含む。
- VARCHAR → INTEGER と TIMESTAMP → DATE をリスク検出し、未知型は判定不能になる。
  一意インデックス追加と backing index の重複処理を検証する。
- DDL006 の default 分類表の全行、DEFAULT NULL、定数の型不適合、関数式を検証する。
- 抑止 YAML 断片の round-trip と null/引用名、reason 未記入の拒否を検証する。
- 製品・バージョンの XML 内指定、保存設定での指定、欠落・矛盾のエラーを検証する。
- 同一変更でリスクと判定不能が併存し、集計が明細から再現できる。
- 手書き SQL と未対応オブジェクトが消失せず、範囲外と判定不能を区別できる。
- 引用名、ドットを含む名前、catalog/schema の重複、rename を検証する。
- 重要度変更、抑止理由・原診断の保持、未使用抑止、未知ルール、重複設定を検証する。
- 閾値 × 判定不能 × 抑止の組合せで API/command/Gradle の合否が一致する。
- 実行例外が判定不能にならず、失敗時のレポート・出力衝突・atomic replacement を検証する。
- JSON round-trip、fingerprint 改変検知、formatVersion 拒否、Markdown escaping を検証する。
- fingerprint 共通化前後で、旧 formatVersion を含む既存成果物の hash が変わらない
  golden fixture テストを必須とする。表示用 JSON の整形変更で hash が変わらないことも確認する。
- assessment adapter が既存の Finding と blocker 判定を変更しないことを検証する。
- 初版テストに外部 DB は不要。core の変更テスト、command、Gradle の順に実行する。

実装時は task reference、Java/command ガイド、実行可能な Gradle 例、対応する日本語翻訳を
更新する。初版公開前に実際の public API 名と設定をドキュメント・テストで一致させる。

## 12. この仕様の検証状況 {#12-verification-status-of-this-specification}

既存コードとモジュール指示を読み、配置と互換性の制約を確認した。
仕様の執筆時点では本書のみを追加し、既存の作業中ファイル・公開 API・成果物形式は変更していない。
仕様の執筆時点では、実装・ビルド・テスト・DB 接続は実施していない。実装の状況は第13節に記す。
英語版が正本で、本書はその翻訳である。

## 13. 初版の実装状況 (2026-12-12) {#13-first-release-implementation-status-2026-12-12}

利用者向けガイドは [DDL risk diagnostics](../gradle-plugin/ddl-risk-diagnostics.md)。

- core: `com.sqlapp.data.diagnostics`（共通契約と `FingerprintBuilder`）、
  `com.sqlapp.data.schemas.diagnostics`（`DdlRiskAnalyzer`、DDL001〜006）、
  `MigrationAssessmentDiagnostics`（assessment adapter）。
- command: `DiagnoseDdlRiskCommand`、YAML 設定、JSON / Markdown / console 出力。
- Gradle: `diagnoseDdlRisk` / `DiagnoseDdlRiskTask`。
- `MigrationPlanArtifact` と `MigrationExecutionReport` の fingerprint は
  `FingerprintBuilder.addLegacy` に移した。golden fixture テストで旧値と一致することを確認。

仕様からの補足・判断:

- schema diff の列 rename 推定は既定で行わない（`ColumnRenameDetection.NONE`、2026-12-12 決定）。
  名前の変わった列は DROP + ADD（DDL002 など）として診断する。SQL 生成で `INFER` を
  使う場合は診断にも同じ値を設定し、推定された rename は `RENAME_COLUMN` として
  意図の確認を note に残す。明示的な rename の宣言（EXPLICIT）は
  [列の rename の明示宣言](column-rename-declaration-design.md) で実装した。
  宣言による rename は `renameSource: DECLARED` とし、DDL002 は出さない。
- 削除されたスキーマの表はそれぞれ DDL001 で診断する。
- DATABASE evidence の assessment finding も `STATIC_SCHEMA` とし、元の値は provenance に残す
  （カタログ情報であり実データ測定ではないため）。
- `AbstractColumn.equals` は `isFixedScale()` が true の型（scale を持つ DECIMAL・NUMERIC など）で
  SCALE を比較していなかった（条件が逆）。writeXml と同じ条件に直し、scale だけの変更も
  diff・SQL 生成・DDL003 に現れるようにした（2026-12-12）。
- TIME / TIMESTAMP の秒の小数桁は length に保持されているため、DDL003 は length で比較する。

日本語翻訳（`site/translations/ja/`）と `examples/gradle/` の実行例は対応済み。
未対応: Swing 表示、既存コマンドとの自動連携。


## 14. 実データ検査（2026-12-12） {#14-live-data-checks-2026-12-12}

状態：2026-12-12 に実装済み（14.8）。14.2〜14.5 の判断は 2026-12-12 にユーザーが承認した。第10節の3を
具体化する。第3節〜第7節の静的診断は変更しない。

### 14.1 目的と境界 {#141-purpose-and-boundary}

DDL003〜DDL006 のデータ依存の検出結果は、「データ次第で失敗しうる」ことしか示さない。
実データ検査は、変更を適用する DB に接続し、変更を失敗させる行を数える。
結果は既存の検出結果の `liveDataVerification` 枠に入れる。静的な判定結果、ルール評価の
根拠方式、実効重要度は変更しない。

- 明示的に有効化したときだけ動く。接続を明示指定したときだけ検査し、指定がなければ
  初版と同じく全件 `NOT_PERFORMED` のままとする。
- 読み取り専用。実行するのは `SELECT COUNT(*)` 形式の問合せだけで、DDL・DML・ロック文は
  実行しない。ドライバが許す範囲で接続を読み取り専用にし、自動コミットを切り、最後に
  ロールバックする。
- 件数だけを記録する。行の値、最小値・最大値、サンプル行は保存しない。レポートには
  実行した SQL 文（識別子のみでデータを含まない）、件数、検査条件を残す。
- スナップショットである。`PASSED` は検査時点で違反行が見つからなかったことだけを示し、
  検査後の書き込み、他セッション、レプリケーション遅延は対象外とする。
- Atlas など他ツールに同等の検査があるかどうかは、ここでは述べず比較もしない。

### 14.2 ルールごとの検査 {#142-checks-per-rule}

接続先 DB は変更前の状態を持つので、問合せはすべて変更前の名前を使う（名前変更では
`previousTarget`）。

| ルール | 検査 | `FAILED` の条件 | `PASSED` の条件 | `INDETERMINATE` の条件 |
|---|---|---|---|---|
| DDL004 | `NULL_COUNT`：列が NULL の行 | 件数 > 0 | 件数 = 0 | 14.3 の条件以外ではない |
| DDL005 主キー | キー列の `NULL_COUNT` と `DUPLICATE_COUNT` | NULL キーまたは重複キーのグループがある | 両方 0 | 式または部分定義 |
| DDL005 一意制約・一意索引 | `DUPLICATE_COUNT`：2行以上あるキーのグループを、NULL のキー列を含まないものと含むものに分けて数える | NULL を含まない重複グループがある | 重複グループがまったくない | NULL を含む重複グループだけがある（製品の NULL の扱いで結果が変わる）、または式索引・部分索引 |
| DDL006 | 表の `ROW_COUNT` | 件数 > 0 | 件数 = 0（空の表） | 14.3 の条件以外ではない |
| DDL003 整数・DECIMAL 整数部 | `VALUE_RANGE`：新しい範囲外の行 | 件数 > 0 | 件数 = 0 | 新しい範囲が不明 |
| DDL003 DECIMAL 小数部 | `SCALE_LOSS`：`value <> ROUND(value, newScale)` の行 | 件数 > 0 | 件数 = 0 | — |
| DDL003 文字長 | `MAX_LENGTH`：新しい長さ（文字数）を超える行 | 件数 > 0 | 件数 = 0 | 本リリースでは製品の文字長関数が既知でない、または長さの単位が文字でない |
| DDL003 その他 | `CONVERTIBILITY`（型の系統変更、各国語文字から非各国語文字、秒の小数部、バイナリ長、配列次元、近似数値） | — | — | 常に：本リリースでは未対応 |

検査するのは検出結果（`RISK_DETECTED`）だけである。`NO_RISK_DETECTED` と
`INDETERMINATE` のルール評価は、本リリースでは実データで変更しない。
DDL001 と DDL002 は `NOT_PERFORMED` のままとする。そこで行を数えても、DDL が失敗するか
ではなく失われるデータ量を測ることになるため、後続のリリースに回す。

文字長関数は、接続から解決した Dialect から得る（`Dialect.getCharacterLengthFunction()`、
既定は `null`）。PostgreSQL（とその派生 Dialect）、MySQL（と MariaDB）、H2、HSQLDB の
Dialect は `CHAR_LENGTH` を返す。その他の製品は、Dialect が検証済みの関数を提供するまで、
その理由を付けて `INDETERMINATE` とする。
識別子は、生成 SQL と同じく、接続から解決した Dialect でクォートする。

### 14.3 条件、エラー、接続先 DB {#143-conditions-errors-and-the-connected-database}

- 接続の製品名は、診断の製品と（大文字小文字を無視して）一致しなければならない。一致しない
  場合は設定エラーとし、問合せは実行しない。バージョンの違いは検査条件に警告として記録する。
- 接続先 DB に表や列が存在しない場合は実行失敗（接続先または入力の誤り）とし、
  `INDETERMINATE` にはしない。
- 問合せのタイムアウト（任意設定 `queryTimeoutSeconds` による `SQLTimeoutException`）は
  制御された条件として、その検査を理由付きの `INDETERMINATE` にする。それ以外の
  `SQLException` は実行失敗とする。
- 結果には、接続から得た製品名とバージョン、検査時刻（UTC）、トランザクション分離レベル、
  読み取り専用が受け入れられたかを記録する。JDBC URL とユーザー名は記録しない。

### 14.4 結果とレポート {#144-result-and-report}

`DdlRiskResult` に `liveData` 部を追加する。検査を実行したか、14.3 の条件、検査ごとの
`LiveDataCheck`（実行したものも省略したものも。findingId、ruleId、changeId、検査種別、
状態、件数、SQL 文、理由）を持つ。検出結果の `liveDataVerification` は、その検査の状態を
まとめた値とする。いずれかが失敗なら `FAILED`、そうでなくいずれかが判定不能なら
`INDETERMINATE`、それ以外は `PASSED`。検査の根拠は `LIVE_DATA` で、検出結果とルール評価は
`STATIC_SCHEMA` のままとする。
集計には実データ検証状態ごとの検出結果数を追加する。coverage の `liveDataVerification` は、
検査した検出結果に同じまとめ方を適用して `PASSED`、`FAILED`、`INDETERMINATE`、
`NOT_PERFORMED` のいずれかにする。
JSON レポートは同じ formatVersion のままフィールドを追加する。`liveData` 部のない
レポートは「未実施」として読む。

### 14.5 ポリシー {#145-policy}

- `failOnLiveDataFailure`（既定 `true`）：実データ検証が `FAILED` の抑止されていない
  検出結果は、`failOnSeverity` と独立してポリシーを失敗させる。`FAILED` の検査は、
  現在のデータで変更が失敗する具体的な根拠だからである。
- 抑止済みの検出結果で検査が `FAILED` の場合はポリシーを失敗させない。受け入れたリスクを
  見直せるよう、レポートでは抑止と並べて示す。
- `PASSED` は重要度を下げず、検出結果を消さず、静的診断で失敗するポリシーを合格にもしない。
  リスクの受け入れは、引き続き理由付きの抑止で行う。
- 実データの `INDETERMINATE` は失敗条件ではなく、`failOnIndeterminate` の数にも入れない。
  この設定は初版の意味（ルールの判定結果）を保つ。

### 14.6 利用経路 {#146-entry-points}

- Java：`DdlRiskOptions.withLiveData(LiveDataOptions)` に `DataSource` と任意の問合せ
  タイムアウトを渡す。`DdlRiskAnalyzer.analyze` は静的診断を先に行い、その後に検査する。
  接続は1回だけ開き、最後に閉じる。
- command：`DiagnoseDdlRiskCommand` は他の DataSource 系 command と同じく `DataSource` を
  受け取り、設定ファイルの `liveData: { enabled: true, queryTimeoutSeconds: 60 }` で有効にする。
  `enabled: true` のない DataSource 指定は設定エラーとし、接続が意図せず使われないようにする。
- Gradle：`diagnoseDdlRisk` は他の DB タスクと同じ任意の `dataSource` ブロックと、
  `liveDataEnabled` / `liveDataQueryTimeoutSeconds` / `failOnLiveDataFailure` を受け取る。
  DataSource を指定した場合、タスクは UP-TO-DATE にならない。

### 14.7 テスト {#147-tests}

テストは使い捨てのインメモリ HSQLDB を使う。各検査について、`FAILED` になる行、該当行が
ない場合（`PASSED`）、NULL を含む重複グループ（`INDETERMINATE`）、未対応の文字長関数を
検証する。あわせて、製品の不一致、表がない場合の実行失敗、タイムアウトの
`INDETERMINATE`、レポートに行の値が出ないこと、静的な判定結果と重要度が変わらないこと、
14.5 のポリシー規則を Java API・command・Gradle で検証する。

### 14.8 実装状況 (2026-12-12) {#148-implementation-status-2026-12-12}

- core：`com.sqlapp.data.schemas.diagnostics` に `LiveDataOptions`、`DdlRiskLiveData`、
  `DdlRiskLiveDataException` と package-private の `LiveDataChecks`。
  `com.sqlapp.data.diagnostics` に `LiveDataCheck` と `DiagnosticPolicy.failOnLiveDataFailure`。
  `FailureKind.DATABASE_ERROR`。`Dialect.getCharacterLengthFunction()`。
- `DdlRiskResult.liveData()`、`DdlRiskSummary.findingsByLiveDataVerification()`、JSON
  レポートの `liveData` 部（formatVersion は同じ）。configuration fingerprint は
  実データが関わるときだけ変わるので、以前の fingerprint は変わらない。
- command：`DiagnoseDdlRiskCommand` は `AbstractDataSourceCommand` を継承する。設定ファイルの
  `liveData` とポリシーの `failOnLiveDataFailure`。
- Gradle：`diagnoseDdlRisk` は任意の `dataSource` を実装する。
- テストはインメモリ HSQLDB を使う（core、command、Gradle）。外部 DB は使っていない。

## 15. 外部キーと CHECK 制約の追加（2026-12-12） {#15-foreign-key-and-check-constraint-additions-2026-12-12}

状態：2026-12-12 に実装済み（15.4）。15.1 と 15.2 の判断はレビュー待ち。この節は第10節の5を
具体化する。これまでこれらの追加は `RULE_NOT_IMPLEMENTED` として範囲外だった。

### 15.1 ルール {#151-rules}

| ruleId | 条件 | 既定の重要度 | 静的診断の意味 |
|---|---|---|---|
| `DDL007` | 既存テーブルへの外部キーの追加、またはその列・参照先テーブル・MATCH オプションの変更 | WARNING | 参照先の行がないキーを持つ既存行があると変更が失敗する |
| `DDL008` | 既存テーブルへの CHECK 制約の追加、またはその式の変更 | WARNING | 式が偽になる既存行があると変更が失敗する |

- 新しいテーブルの制約は従来どおり範囲外（`NEW_OBJECT`）。
- モデルが無効（`enable` が false）または強制しない（`enforced` が false）と記録した
  制約は、その理由付きで `NO_RISK_DETECTED` とする。DB が既存行を検証しないため。
  後から検証する製品の仕組み（PostgreSQL の `NOT VALID` と `VALIDATE CONSTRAINT` など）は
  モデル化しておらず、推測もしない。
- 外部キーのアクション（`ON DELETE`、`ON UPDATE`）や遅延可否だけの変更は範囲外
  （`NO_APPLICABLE_RULE`）。制約の削除も範囲外のまま。
- ルールセットのバージョンは 2 になる。`CHECK_CONSTRAINT_ADDITION` と
  `FOREIGN_KEY_ADDITION` は未検査カテゴリから外す。DDL001〜DDL006 の ID とバージョンは
  変えない。

### 15.2 実データ検査 {#152-live-data-checks}

第14節の検査を拡張する。問合せは変更前の名前を使う。

| ルール | 検査 | `FAILED` の条件 | `PASSED` の条件 | `INDETERMINATE` の条件 |
|---|---|---|---|---|
| DDL007、MATCH SIMPLE または不明な MATCH オプション | `ORPHAN_COUNT`：キー列がすべて非 NULL で、参照先の行がない（`NOT EXISTS`）行 | 件数 > 0 | 件数 = 0 | 参照元テーブルのキー列が変更前に存在しない |
| DDL007、MATCH FULL | 上記の `ORPHAN_COUNT` に加え、キーの一部が NULL の行 | 件数 > 0 | 件数 = 0 | 同上 |
| DDL007、MATCH PARTIAL | — | — | — | 常に。未対応 |
| DDL008 | `CHECK_VIOLATION_COUNT`：`NOT (expression)` が真になる行。CHECK 制約と同じく、結果が NULL なら合格 | 件数 > 0 | 件数 = 0 | 問合せが失敗する（下記） |

- 参照先テーブルが同じ変更で新規に作られる場合、そのテーブルに行はない。このとき
  `ORPHAN_COUNT` は代わりに、キーが非 NULL の行（MATCH FULL では一部が NULL の行も）を数える。
- 参照元テーブルのキー列が変更前に存在しない場合は、DDL005 と同じく問合せをせずに
  `INDETERMINATE` とする。
- CHECK の式は変更後の Schema モデルから取り、書かれたとおりに実行する。式には製品固有の
  構文、同じ変更で追加・改名された列、問合せでは使えない関数が含まれうる。そのため先に表を
  数え（`SELECT COUNT(*)`。失敗したら 14.3 と同じく実行失敗）、その後の式の問合せの失敗は
  SQL state とメッセージ付きの `INDETERMINATE` とし、合格にはしない。問合せのタイムアウトは
  従来どおり `INDETERMINATE`。
- 式は第14節の読み取り専用でロールバックするトランザクションの中で実行する。式の書き換えや
  構文解析はしない。レポートには SQL 文が残り、それは式を含むが行の値は含まない。

14.5 のポリシーの規則はそのまま適用する。

### 15.3 テスト {#153-tests}

インメモリ HSQLDB で次を確認する。単一キーと複合キーでの孤立行の有無、SIMPLE と FULL での
NULL キー、新しい参照先テーブル、PARTIAL が判定不能になること、無効または強制しない制約が
リスクなしになること、CHECK の違反あり・違反なし・結果が NULL だけの場合、実行できない
CHECK 式が判定不能になること、表がない場合の実行失敗。

### 15.4 実装状況 (2026-12-12) {#154-implementation-status-2026-12-12}

- core：`DdlRiskRules.ADD_FOREIGN_KEY`（DDL007）と `DdlRiskRules.ADD_CHECK`（DDL008）。
  ルールセットのバージョンは 2。`DdlRiskAnalyzer` は変更前のスキーマで参照先テーブルを
  解決する。`LiveDataChecks` は孤立行（`NOT EXISTS`）と CHECK 違反（`WHERE NOT (expression)`）
  を数える。
- command、Gradle、JSON レポートの形式は変更なし。新しいルールと検査は既存の項目を使う。
- テストはインメモリ HSQLDB を使う（core）。外部 DB は使っていない。

## 16. パーティションの ATTACH と DETACH（2026-12-19） {#16-partition-attach-and-detach-2026-12-19}

状態：2026-12-19 に実装・レビュー・実機確認済み（PostgreSQL 10 / 14 / 18、YugabyteDB 2025.2）。PostgreSQL と YugabyteDB のスキーマ差分は、パーティションを比較するとき（`comparePartitions`）、パーティションになった表に `ATTACH PARTITION` を、パーティションでなくなった表に `DETACH PARTITION` を生成するようになった。これを 2 つのルールで扱う。ルールセットの版は 3。

| ruleId | 条件 | 既定の重要度 | 静的な診断の意味 |
|---|---|---|---|
| `DDL009` | 既存テーブルがパーティションになる | WARNING | すべての行を境界に照らして検査し、外れる行があると ATTACH が失敗する。パーティション分割された表をロックし、製品によってはデフォルトパーティションからも境界の行を探す |
| `DDL010` | パーティションが単独の表になる | WARNING | 行は残るが、パーティション分割された表からは読み書きされなくなる。パーティション分割された表をロックする |

- どちらも静的なルール（`requiresLiveData` は false、実データ検査なし）。境界から外れる行を数えるには型付きの境界が要り、core はそれを読まないため。
- 変更は `ATTACH_PARTITION` または `DETACH_PARTITION`（`SchemaChangeKind`）。パーティションの親のプロパティを、対応していないオブジェクトとして重ねて報告しない。
- 比較から外したパーティション（既定）は診断しない。
- 境界や親表の変更は SQL を生成しないままで、これらのルールの対象外。

## 17. 共有パーティション関数（2026-12-19） {#17-shared-partition-function-2026-12-19}

状態：2026-12-19 に実装。新規または変更された表を、別の表がすでに使っているパーティション関数（同一パーティション構成、または同じ関数を参照する別の構成経由。SQL Server など）に配置する変更を `DDL011` で診断する。ルールセットの版は 4。

| ruleId | 条件 | 既定の重要度 | 静的な診断の意味 |
|---|---|---|---|
| `DDL011` | 他の表がすでに使用しているパーティション関数に表を配置する | WARNING | 共有されたパーティション関数の保守（`SPLIT` / `MERGE RANGE`）が配下の全表に影響し、更新と並行するとデッドロックの原因になる |

- 静的なルール（`requiresLiveData` は false、実データ検査なし）。
- 変更は `SHARE_PARTITION_FUNCTION`（`SchemaChangeKind`）。
- すでに共有関数上にある表への無関係な変更では `DDL011` を再出力しない。
