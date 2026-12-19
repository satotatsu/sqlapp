# sqlapp {#sqlapp}

**どんなデータベースも深く文書化し、リレーションを考慮した大量テストデータを生成し、検証付きでデータを移行する——すべてをひとつのSchemaモデルで。**

sqlappはデータベースを一度だけ読み取って共通のSchemaモデルにし、そのモデルをすべての作業に再利用します。
クリック可能なER図とRDB固有オブジェクトまで収録したオフラインHTMLドキュメント、リレーション整合性のあるテストデータ生成、検証付きデータ移行、差分SQL、適用前のスキーマ変更リスク確認までカバーします。
`com.sqlapp.db` Gradle Plugin、Javaライブラリ（実験的な`sqlapp-jdbc` SQLクライアントを含む）、または[Swingデスクトップアプリ](sqlapp-swing/README.md)として、30のDialectで動きます。

[公式ドキュメント](https://sqlapp.github.io/sqlapp/) ·
[日本語](README.ja.md) ·
[ライブデモ](https://sqlapp.github.io/sqlapp/demos.html) ·
[sqlappを選ぶ理由](docs/getting-started/why-sqlapp.md) ·
[対応DBと検証の根拠](docs/compatibility.md)

このドキュメントは現在のソース(`0.94.0`)に合わせているため、[Plugin Portal](https://plugins.gradle.org/plugin/com.sqlapp.db)の最新リリースより新しい場合があります。
公開済みのバージョンはPortalで確認してください。新しいAPIは古いリリースにない場合があります。

## sqlappを選ぶ理由 {#why-sqlapp}

- **RDB固有オブジェクトまで網羅したHTMLドキュメントと操作できるER図を生成します。**
  テーブルと外部キーだけに留まらず、パーティション、継承、表領域、シーケンス、ビュー、マテリアライズドビュー、トリガー、Dialect固有の`CREATE` DDLまでオフラインHTMLに収録します。
  SVG ER図のテーブル見出しをクリックすれば定義詳細へ直接移動でき、物理名・論理名の切替、観点（viewpoint）による大規模スキーマの絞り込み、Mermaid `.mmd` の書き出しにも対応します。
- **Excelルールからリレーション整合性のある大量テストデータを生成します。**
  データベースのメタデータからExcelのルール用ワークブックを自動生成し、SQLまたはファイルルックアップで親子・参照関係を保ったまま、Excelに全行を並べることなくJDBCバッチやネイティブバルク挿入（`COPY`、`LOAD DATA`、SQL Server bulk copy）で数百万件規模のデータ投入を設計できます。
- **データを移し、結果を証明します。**
  関連するテーブルを依存関係の順に転送し、行数と順序付きの行ハッシュで移行元と移行先を比較します。そのため、件数が同じでも値の変化を見つけられます。
  レガシーなスキーマの段階的刷新には **Schema Modernization with Staged Migration**（作業用データベースへLoad → SQLモデルとテストでTransform → 移行先へPublish）が使えます。
- **ひとつのモデルで30製品を扱い、Gradle・Java・デスクトップGUIから使えます。**
  主要なOSS・商用・クラウドDBに加え、HiRDB、Dr.Sum、Db2 for i、Db2 for z/OS、Microsoft Accessのように対応ツールの少ない製品もカバーします。
  [sqlapp-swing](sqlapp-swing/README.md)でGUIから転送を実行することも、JavaアプリにSchema APIや実験的な[`sqlapp-jdbc`](docs/data/sqlapp-jdbc.md)（2-way SQL・オブジェクトツリー書き込みクライアント）を組み込むこともできます。
- **スキーマ変更の危険を適用前に見つけます。**
  Dialect固有の差分SQLを生成し、DDLリスク診断でデータ消失や既存行での失敗リスクを報告します。
  使い捨てDBでのリハーサル、スキーマドリフト検知、プルリクエストへのSARIF表示にも対応します。

[SchemaSpy、tbls、Flyway、Liquibase、dbt、MyBatis、ETLツールとの比較](docs/getting-started/why-sqlapp.md#how-sqlapp-relates-to-other-tools)と、
[sqlappが向かない用途](docs/getting-started/why-sqlapp.md#when-sqlapp-is-not-the-right-tool)も参照してください。

## できること {#what-you-can-do}

| 目的 | 得られるもの | 始め方 |
|---|---|---|
| 既存のデータベースを理解し、共有する | Schema XMLスナップショット、RDB固有オブジェクト（パーティション、表領域、ビュー、DDL）を含むオフラインHTML、クリック可能なSVG ER図、観点、Mermaid出力 | [HTML・ER図ドキュメント](docs/schema/html-documentation.md) |
| リレーション整合性のある大量テストデータを生成する | DBメタデータからのExcelルールテンプレート、FK対応のSQL・ファイルルックアップ、MVEL値生成ルール、JDBCバッチおよびネイティブバルク投入 | [テストデータ生成](docs/data/test-data-generation.md) |
| 関連するデータを移し、結果を確かめる | 依存関係の順に並べた移行、必要に応じた再開、行数・順序付き行ハッシュによる検証、確認できる修復計画 | [データを移して検証する](docs/getting-started/use-cases.md#move-related-data-and-verify-it) |
| レガシーなスキーマを段階的にモダナイズする | レガシーデータを作業用DBに取り込み、TransformのSQLモデルで新スキーマを構築・テストしてから移行先へ公開 | [Staged Migration](docs/gradle-plugin/migration-models.md#staged-migration) |
| GUIで転送・比較を行う | YAMLを書かずに実行できる直接JDBC転送、CSV/TSV/JSONL・Access移行、スキーマ比較 | [デスクトップGUI（sqlapp-swing）](sqlapp-swing/README.md) |
| Javaから2-way SQL・Schema連携CRUD・ツリー書き込みを行う *(実験的)* | そのまま実行できるコメントテンプレートSQL、組み込みの`count()`/`stream()`、SchemaベースのネイティブUPSERT、親子オブジェクトツリーの挿入・セッション | [sqlapp-jdbc SQLクライアント](docs/data/sqlapp-jdbc.md) |
| スキーマ変更を確認し、CIでリスクを検知する | スナップショット差分SQL、バージョン管理移行、DDLリスク診断、実データ確認、使い捨てDBリハーサル、ドリフト検知、PR向けSARIF | [DDLリスク診断](docs/gradle-plugin/ddl-risk-diagnostics.md) |

データベースの対応範囲やトランザクションの保証はDialectとワークフローによって異なります。
テスト済みのバージョンは[対応DBと検証の根拠](docs/compatibility.md)を参照してください。

## 出力を見る {#see-the-outputs}

以下のプレビューは、架空データとHSQLDBを使った顧客・注文デモで生成したものです。出力形式の例であり、データベースの対応範囲はDialectごとに異なります。

**構造を理解する。** 生成したMermaid図は顧客と注文の外部キーを示します。
HTMLドキュメントには各テーブルの詳細・DDLページへ直接遷移できるクリック可能なSVG図も含まれ、パーティションや表領域、ベンダー固有のメタデータがある場合は専用タブに表示されます。

<!-- demo-preview:diagram:start -->

```mermaid
erDiagram
    t0["Sales demo.PUBLIC.CUSTOMER"]
    t0 {
        BIGINT CUSTOMER_ID PK "NOT NULL"
        VARCHAR CUSTOMER_NAME "NOT NULL"
    }
    t1["Sales demo.PUBLIC.CUSTOMER_ORDER"]
    t1 {
        BIGINT ORDER_ID PK "NOT NULL"
        BIGINT CUSTOMER_ID FK "NOT NULL"
        DATE ORDER_DATE "NOT NULL"
    }
    t0 ||..o{ t1 : "FK_ORDER_CUSTOMER"
```

<!-- demo-preview:diagram:end -->

**変更を確認する。** NULLを許容するemail列を追加すると、次の変更SQLが生成されます。
デモは確認用に生成するだけで、実行はしません。

<!-- demo-preview:sql:start -->

```sql
-- Generated HSQL change SQL for review; not executed.
ALTER TABLE PUBLIC.CUSTOMER ADD COLUMN EMAIL VARCHAR(254);
```

<!-- demo-preview:sql:end -->

**転送したデータを確認する。** 最初の移行では一致し、その後に顧客名を変更すると、行数が同じでも不一致を検出します。修復は実行しません。

<!-- demo-preview:migration:start -->

```text
Initial migration: MATCH; 2 tables; 5 source rows; 5 target rows
After changing CUSTOMER name: MISMATCH; 1 table; 5 source rows; 5 target rows
Detection uses ordered row hashes as well as counts. No repair was executed.
```

<!-- demo-preview:migration:end -->

[図のソース](docs/examples/previews/customer-order.mmd)、[変更SQL](docs/examples/previews/change.sql)、
[移行の要約](docs/examples/previews/migration-summary.txt)はテキストファイルとして保存してあります。
完全なHTMLとJSONレポートを閲覧するには、下のデモを実行してください。

より大きな例として、[生成した業務データベースのリファレンス](docs/getting-started/gradle-html-example.md)も確認できます。
20テーブルに対するスキーマ全体と注文の観点の図、テーブル詳細、DDLが含まれています。

## sqlappを試す {#try-sqlapp}

このリポジトリでJava 25を使って、3つの顧客・注文デモをまとめて実行できます。

```shell
./gradlew --init-script docs/examples/offline-html/demo.init.gradle demoSqlapp
```

`build/docs/demo/index.html`を開くと、生成したHTMLとER図、スキーマ変更とそのSQLの比較、実際の移行検証と意図的に検出した不一致を確認できます。外部データベースは不要です。

Windowsでは`./gradlew`の代わりに`.\gradlew.bat`を使います。依存関係、個別のデモ、結果の読み方は[ガイド付きデモツアー](docs/getting-started/demo-tour.md)を参照してください。

自分のデータベースで試す場合は、下のクイックスタートに沿ってメタデータをエクスポートし、HTMLサイトを生成して`index.html`を開きます。
すでにSchema XMLファイルがある場合は、データベース接続が不要な[HTMLだけのワークフロー](docs/gradle-plugin/getting-started.md#3-generate-html-from-the-xml)を使えます。

## 同じモデルのそのほかの使い方 {#more-ways-to-use-the-same-model}

| こういうときに | sqlappが提供するもの | ガイド |
|---|---|---|
| 大きなスキーマを議論しやすくしたい | 論理名、仮想の外部キー、名前付きのテーブル観点 | [HTMLとERドキュメント](docs/schema/html-documentation.md#viewpoints-and-dictionaries) |
| 親子レコードの業務処理をJavaに移植したい | 子レコードのまとめ読み、書き込みのバッファリング、実行結果を備えたレコード指向ループ | [階層処理](docs/getting-started/use-cases.md#process-parent-and-child-records-together) |
| データ投入の前にAccessの置き換えを評価したい | オフライン評価、確認可能な移行先マッピング、対応するOracle・SQL Server向けのDDL検証 | [移行アセスメント](docs/gradle-plugin/database-migration-assessment.md) |
| レガシーデータを抽出して整形したい | 正規化計画、PL/I取り込み、抽出契約、階層ロード | [レガシーワークフロー](docs/gradle-plugin/normalization-and-legacy-migration.md) |
| 日付パーティションを先回りして作りたい | YAMLポリシー、読み取りだけの計画、不足パーティションの作成 | [パーティション保守](docs/gradle-plugin/partition-maintenance.md) |
| データファイルをやり取りしたい | インポート・エクスポートと形式変換 | [データタスクガイド](docs/gradle-plugin/custom-tasks-and-migrations.md) |

高度な移行オプションを選ぶ前に、[ワークフロー全体のつながり](docs/getting-started/use-cases.md#choose-the-operation-you-actually-need)を確認してください。

## Gradle Pluginクイックスタート {#gradle-plugin-quick-start}

次のGroovy DSLの例は、PostgreSQLのメタデータをエクスポートし、閲覧できるデータベースリファレンスを生成します。
構造だけをエクスポートします(`dumpRows = false`)。JDBCドライバーのバージョンと接続設定は自分の環境に合わせて置き換えてください。

```groovy
plugins {
    id 'java'
    id 'com.sqlapp.db' version '<sqlapp-version>'
}

repositories {
    mavenCentral()
}

dependencies {
    runtimeOnly 'com.sqlapp:sqlapp-core-postgres:<sqlapp-version>'
    runtimeOnly 'org.postgresql:postgresql:<jdbc-driver-version>'
}

tasks.named('exportSchemaXml') {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    includeSchemas.add('public')
    target = 'catalog'
    dumpRows = false
    outputDirectory = layout.buildDirectory.dir('schema')
    outputFileName = 'Catalog.xml'
}

tasks.named('generateHtmlDocs') {
    dependsOn(tasks.named('exportSchemaXml'))
    targetFile = layout.buildDirectory.file('schema/Catalog.xml')
    outputDirectory = layout.buildDirectory.dir('docs/database')
}
```

プロジェクトのWrapperで実行します。

```shell
./gradlew generateHtmlDocs
```

Windows PowerShellでは`.\gradlew.bat generateHtmlDocs`を使います。
`build/docs/database/index.html`を開くとテーブルとそのDDLを閲覧でき、`relationships.html`ではクリック可能なER図を確認できます。
メタデータのスナップショットは`build/schema/Catalog.xml`に保存されます。これを残しておけば、再エクスポートせずにサイトを生成し直せます。図の内容はモデルに取り込まれたリレーションに依存します。

認証情報は環境変数、Gitで追跡しないローカルのプロパティファイル、またはシークレットプロバイダーから渡してください。ビルドスクリプトにコミットしないでください。

保存したXMLからHTMLドキュメントやSQLを生成する手順は[Gradle Plugin入門](docs/gradle-plugin/getting-started.md)に続きます。
そのまま実行できる設定例は[`sqlapp-gradle-example`](examples/gradle/README.md)にあります。

## 要件と依存関係 {#requirements-and-dependencies}

- Java 25
- 接続するデータベースのJDBCドライバー。バージョンを自分で管理できるよう、明示的に宣言してください
- データベースごとのメタデータとSQLの動作を提供する、対応する`sqlapp-core-{db}` Dialectモジュール
- Gradle Pluginを使う場合はGradle（Gradle Wrapperの利用を推奨）

モジュールは`com.sqlapp`グループで公開しています。バージョンは揃えてください。
JavaライブラリのGradle・Maven宣言、Dialectの成果物名、現在のJDBC依存関係の扱いは[成果物と依存関係](docs/artifacts.md)を、
SchemaモデルとSQL APIを直接使う方法は[Java API入門](docs/getting-started/java-api.md)を参照してください。

## 対応データベース {#supported-databases}

このリポジトリには、Db2 (LUW)、ClickHouse、Databricks、DuckDB、Firebird、H2、HSQLDB、Informix、Access/MDB、MariaDB、MySQL、Oracle、Phoenix、PostgreSQL、AlloyDB / AlloyDB Omni、YugabyteDB YSQL、CockroachDB、SAP HANA、Cloud Spanner、SQLite、SQL Server、Sybase ASE、VerticaのDialectモジュールがあります。
実験的なモジュールとして、Db2 for i、Db2 for z/OS、Dr.Sum、HiRDB、Aurora PostgreSQL、Aurora MySQL、EDB Postgres Advanced Serverがあります。

モジュールがあるからといって、すべてのサーバーバージョンですべての機能が動作する保証はありません。
バージョン境界、実機テストの根拠、クラウド向けおよび実験的モジュールの範囲は[対応状況と検証マトリクス](docs/compatibility.md)に記録しています。

## ドキュメント {#documentation}

- [sqlappを選ぶ理由](docs/getting-started/why-sqlapp.md)：ほかのツールとの違いと関係。
- [ユースケースと出力例](docs/getting-started/use-cases.md)：各ワークフローが生成するもの。
- [ドキュメント一覧](docs/README.md)：目的からガイドを選ぶ。
- [HTML・ER図ドキュメント](docs/schema/html-documentation.md)：オフラインリファレンス、クリック可能なER図、観点、RDB固有オブジェクト。
- [テストデータ生成](docs/data/test-data-generation.md)：Excelルールテンプレート、ルックアップ、バッチ・バルク投入。
- [データ移動と移行](docs/migration/README.md)：評価、ロード、検証、リカバリ。
- [Gradle Plugin](docs/gradle-plugin/README.md)：設定、タスク、ワークフロー。
- [Java API入門](docs/getting-started/java-api.md)：Schemaモデル、SQL API、および[sqlapp-jdbc](docs/data/sqlapp-jdbc.md)。
- [対応状況](docs/compatibility.md)：バージョン境界と検証の根拠。

付属の[`sqlapp-gradle-example`](examples/gradle/README.md)には、スキーマエクスポート、スキーマ比較、SQL生成、移行、HTMLドキュメント、辞書、論理外部キー、データのインポート・エクスポート、形式変換、テストデータ生成の実行可能な設定が含まれています。

## コントリビュート {#contributing}

このリポジトリの開発とテストのルールは[CONTRIBUTING.md](CONTRIBUTING.md)と[ビルドとテスト](docs/development/build-and-test.md)を参照してください。
Java 25とチェックイン済みのWrapperでビルドします（`./gradlew build`、Windowsでは`.\gradlew.bat build`）。
バグ報告や範囲を絞ったプルリクエストには、対象モジュール、関係するデータベース製品とバージョン、期待する動作、実際の動作、最小の再現手順を含めてください。

## ライセンス {#license}

Copyright © 2007–2026 Tatsuo Satoh.

sqlappは[GNU Lesser General Public License, version 3 or later](LICENSE.md)のもとでライセンスされたフリーソフトウェアです。
各モジュールにはライセンス表記とGNU LGPLおよびGPLの全文が含まれています。
無保証です。詳細はライセンス条項を参照してください。
