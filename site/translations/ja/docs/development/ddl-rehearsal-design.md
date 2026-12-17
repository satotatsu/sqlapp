# 開発用データベースでの DDL リハーサル {#ddl-rehearsal-on-a-development-database}

状態：2026-12-12 に承認（第9節の案）。初版は同日に実装済み（第10節を参照）。

## 1. 目的 {#1-purpose}

静的な DDL リスク診断は Schema モデルだけを読み、実データ検査は行を数えるだけです。
どちらも DDL は実行しません。リハーサルは別の問いに答えます。この製品・バージョンで、
この順序で移行が実際に動くか、そして移行後のデータベースが変更後の Schema と一致するか、です。

リハーサルは、隔離された使い捨てのデータベースに変更前のスキーマを作り、移行の DDL を
1文ずつ実行し、結果を読み戻して変更後の Schema と比較します。
[DDL リスク診断](ddl-risk-diagnostics-design.md) の第10節の1にあたります。

## 2. リハーサルでわかること、わからないこと {#2-what-a-rehearsal-shows-and-does-not-show}

| わかること | わからないこと |
|---|---|
| 接続した製品・バージョンでの各文の構文と対応可否 | 本番規模でのロック時間、書き換え時間、性能 |
| 文の順序と依存関係（参照先テーブルより先に外部キーを作る、など） | 既存の行に依存する失敗。これは実データ検査で確認する |
| 移行後のデータベースが変更後の Schema と一致するか | 同時実行セッションの下での動作 |
| 往復した後に DB が式・既定値・型をどう表記するか | 記録した範囲を超える、リハーサル用 DB と本番の設定の違い |

リハーサルの成功は、記録した条件の下での根拠にすぎません。静的な検出結果の重要度を
下げることはありません。

## 3. 使い捨ての接続先 {#3-disposable-target}

リハーサルの接続先はデータソースとして明示的に指定し、推測はしません。

- リハーサルは `rehearsalEnabled` を指定したときだけ実行します。指定がなければ、実データ
  検査と同じく設定エラーで止まります。
- 何かを実行する前に、変更前の Schema が名前を挙げるすべてのスキーマが接続先で空で
  なければなりません。つまり、Dialect のリーダーから見えるテーブル、ビュー、シーケンス、
  ルーチン、トリガー、型がないことです。空でないスキーマは、見つかったオブジェクトを
  列挙した設定エラーになります。sqlapp は自分が作っていないオブジェクトを削除しません。
- 存在しないスキーマは作成して記録し、後片付けで削除できるようにします。
- 接続先の製品は、実データ検査と同じく Schema モデルの製品と一致しなければなりません。
  メジャーバージョンが異なる場合は警告です。

データベースの起動は sqlapp-core の役割ではありません。`sqlapp-docker` の compose
ファイルや、ほかの使い捨てのインスタンスを使えます。core、command、Gradle プラグインに
Docker への依存は追加しません。

## 4. 手順 {#4-steps}

| 手順 | 内容 | 失敗の扱い |
|---|---|---|
| `CHECK_TARGET` | 第3節の製品・バージョン・空であることの確認 | 設定エラー |
| `CREATE_BEFORE` | 共通の SQL ファクトリで変更前の Schema を作成 | 準備の失敗。リハーサルは `INDETERMINATE` |
| `APPLY` | 移行の文を自動コミットで1文ずつ実行 | リハーサルの失敗（`FAILED`） |
| `READ_BACK` | Dialect のリーダーで接続先のスキーマを読む | 実行失敗 |
| `COMPARE` | `SchemaDriftAnalyzer` で変更後の Schema（期待）と読み戻したスキーマ（実際）を比較 | — |
| `CLEANUP` | リハーサルが作ったオブジェクトとスキーマを逆順に削除 | 実行失敗。結果の後に報告 |

移行の文は、既定では `generateDiffSql` が2つの Schema モデルから生成する文です。
`sqlFiles` を指定した場合は、代わりにそのファイルを既存の SQL 分割処理で分割し、指定した
順にリハーサルします。各文の出どころは `file#n` です。生成する文は接続先データベースの
Dialect を使うので、その製品とバージョンに合った文になります。入力は変更しません。どちらの場合も、各文のテキスト、結果、SQLState、メッセージ、
経過時間を記録します。`APPLY` は最初に失敗した文で止まり、残りの文は `NOT_RUN` として
記録します。

テーブルは空のまま作成します。データに依存する失敗は実データ検査（DDL リスク設計の
第14節）の役割で、行の投入は今後の課題です。

後片付けは失敗の後でも実行します。`keepObjects: true` にすると調査のために省略し、
レポートには残したものを列挙します。

## 5. 結果 {#5-result}

```text
DdlRehearsalResult
  status: PASSED | FAILED | INDETERMINATE
  database: product, version, observed conditions (encoding, collation, time zone when readable)
  statements: [index, source (GENERATED | file:line), sql, outcome (SUCCEEDED | FAILED | NOT_RUN), sqlState, message, elapsedMillis]
  drift: SchemaDriftResult of COMPARE (absent when APPLY failed)
  createdObjects, cleanup: DROPPED | KEPT | FAILED
```

- `PASSED`：すべての文が成功し、`COMPARE` でドリフトポリシーのしきい値以上の差分が
  見つからなかった。
- `FAILED`：文が失敗した、または `COMPARE` でそのような差分が見つかった。
- `INDETERMINATE`：`CREATE_BEFORE` が失敗し、移行を試せなかった。

根拠は `REHEARSAL` です。JSON レポートには文と SQL テキストを残しますが、行の値
（そもそもありません）、JDBC URL、ユーザー名は残しません。Markdown レポートには最初に
失敗した文とドリフトの検出結果を示します。

ポリシー：状態が `FAILED` のとき、または `INDETERMINATE` で `failOnIndeterminate` が
true（既定は false）のとき、レポートを書いた後でタスクを失敗させます。

## 6. 正規化したスキーマ {#6-normalized-schema}

`APPLY` の後に読み戻したスキーマは、変更後の Schema をそのデータベース自身が表記した
ものです。`normalizedSchemaFile` を指定すると Schema XML として書き出します。今後の
`checkSchemaDrift` では、手書きの Schema の代わりにこのファイルと本番を比較できるように
し、表記だけが違う式の差分を判定済みの結果にします（ドリフト設計の第7節）。

## 7. 利用経路 {#7-entry-points}

- core：`DdlRehearsal.run(before, after, DdlRehearsalOptions)`。`DataSource`、任意の文と
  ポリシーを受け取り、`DdlRehearsalResult` を返します。製品固有の動作は Dialect（SQL
  ファクトリ、リーダー）に置き、core に製品の条件分岐は置きません。
- command：`RehearseDdlCommand`。プロパティ（`beforeSchemaFile`、`afterSchemaFile`、
  `sqlFiles`、`rehearsalEnabled`、`keepObjects`、`failOnIndeterminate`、
  `statementTimeoutSeconds`、`policyFile`、レポート、`normalizedSchemaFile`）で指定します。
  YAML の設定ファイルは今後の課題です。
- Gradle：`sqlapp schema` グループの `rehearseDdl`。UP-TO-DATE にはなりません。

## 8. テスト {#8-tests}

- インメモリ HSQLDB：生成した差分での成功、失敗する文と `NOT_RUN`、手書きの `sqlFiles`、
  変更を漏らした手書きファイルによるドリフト、空でない接続先の拒否、存在しないスキーマの
  作成と削除、失敗後の後片付け、`keepObjects`、製品の不一致。
- クラウド環境の PostgreSQL（ローカルのサービス）で、正規化したスキーマファイルを含む
  一連の流れを1件。外部 DB や本番 DB は使いません。
- クラウド環境の MySQL と MariaDB（ローカルのサービスと Docker）：外部キー、インデックス、
  列の変更・削除・追加、一意制約とチェック制約、テーブルの追加と削除、宣言した列名の変更、
  失敗する文。

## 9. 決定事項 {#9-decisions}

2026-12-12 にメンテナーが承認しました。

1. 使い捨ての接続先：空のスキーマを必須とし、既存のオブジェクトは削除しない。
2. 実行する文：既定は生成した差分で、`sqlFiles` を指定したらそれに置き換える。
3. 既定で後片付けする。`keepObjects` でオブジェクトを残せる。
4. 初版は空のテーブル。行の投入は今後の課題。

## 10. 実装状況 (2026-12-12) {#10-implementation-status-2026-12-12}

- core：`com.sqlapp.data.schemas.diagnostics` に `DdlRehearsal`、`DdlRehearsalOptions`、
  `DdlRehearsalResult`、`DdlRehearsalException`。
- 比較には `SchemaDriftAnalyzer` を新しいオプション
  `SchemaDriftOptions.unsetExpectedMatches` 付きで使う。期待する Schema が設定していない
  プロパティ（null、または空のコレクションやマップ。制約の列のような変更された子の中も含む）は
  データベースの既定値とみなし、期待する主キーや一意制約と同じ名前でそれを支えるインデックスは
  余分なものとしない。`checkSchemaDrift` は厳密な既定のまま。
- 後片付けでは、対象の各スキーマのオブジェクトがなくなるまで削除を繰り返し、その後に
  リハーサルが作ったスキーマを削除する。
- command：`RehearseDdlCommand`、`DdlRehearsalReport`（JSON
  `sqlapp.ddl-rehearsal-report` 形式1、Markdown、コンソールのテキスト）、
  `DdlRehearsalCommandException`。Gradle：`rehearseDdl`。UP-TO-DATE にはならない。
- テスト：インメモリ HSQLDB（`sqlapp-core-hsql` 経由の core、command、Gradle）と、クラウド
  環境の PostgreSQL 16（`PostgresDdlRehearsalIntegrationTest`。
  `SQLAPP_TEST_POSTGRES_REHEARSAL_URL` で有効になる）。外部 DB や本番 DB は使っていない。
- PostgreSQL での確認中に見つかったこと：製品バージョンが PostgreSQL の Dialect に解決されない
  Schema モデルから生成した SQL が `PostgresAlterTableFactory` で失敗していた。2026-12-12 に
  修正済み：マイナーバージョンがなくても製品に解決し、レジストリは自分の Dialect を保つ。

## 11. MySQL と MariaDB での確認 (2026-12-13) {#11-verification-on-mysql-and-mariadb-2026-12-13}

- `MySqlDdlRehearsalIntegrationTest` と `MariadbDdlRehearsalIntegrationTest`
  （`SQLAPP_TEST_MYSQL_REHEARSAL_URL` と `SQLAPP_TEST_MARIADB_REHEARSAL_URL` で有効になる）が、
  MySQL 8.0.46、8.4.13、9.7.4 と MariaDB 10.11.14、11.8.10 で成功した。これらではスキーマは
  データベースであり、リハーサルは Schema XML にあるデータベースを作成・削除する。
- 見つかったこと：`DbObjectDifferenceCollection.toMap` が追加されたオブジェクトに対して
  NullPointerException で失敗していた（存在しない変更前の名前を読んでいた）。そのため、
  テーブルにインデックスや制約が増えるとすぐに MySQL の差分 SQL が失敗した。core で修正した。
