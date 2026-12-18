# sqlapp {#sqlapp}

**危険なスキーマ変更を適用前に見つけ、データを検証付きで移し、すべてをひとつのSchemaモデルで文書化します。**

sqlappはデータベースを一度だけ読み取って共通のSchemaモデルにし、そのモデルをドキュメントとER図、変更SQL、変更リスクの確認、データ移行、データの検証のすべてに使います。
`com.sqlapp.db` Gradle Plugin、Javaライブラリ、[Swingの移行支援GUI](sqlapp-swing/README.md)として、30のDialectで動きます。

[公式ドキュメント](https://sqlapp.github.io/sqlapp/) ·
[日本語](README.ja.md) ·
[ライブデモ](https://sqlapp.github.io/sqlapp/demos.html) ·
[sqlappを選ぶ理由](docs/getting-started/why-sqlapp.md) ·
[対応DBと検証の根拠](docs/compatibility.md)

このドキュメントは現在のソース(`0.94.0`)に合わせているため、[Plugin Portal](https://plugins.gradle.org/plugin/com.sqlapp.db)の最新リリースより新しい場合があります。
公開済みのバージョンはPortalで確認してください。新しいAPIは古いリリースにない場合があります。

## sqlappを選ぶ理由 {#why-sqlapp}

- **スキーマ変更の危険を適用前に見つけます。** DDLリスク診断は、データが失われる変更や既存の行で失敗しうる変更を報告します。
  リハーサルは使い捨てのデータベースで変更を実行し、ドリフト検知はデータベースがまだSchema XMLと一致しているかを教えます。
  結果はSARIFとしてプルリクエストに表示できます。
- **データを移し、結果を証明します。** 関連するテーブルを依存関係の順に転送し、行数と順序付きの行ハッシュで比べます。
  そのため、件数が同じでも値の変化を見つけられます。
- **レガシーなスキーマを段階的にモダナイズします。** **Schema Modernization with Staged
  Migration**は、レガシーデータを作業用データベースに取り込み、Transformのモデルで新しいスキーマを構築・テストしてから、移行先へ公開します。
- **ひとつのモデルで多くの製品を扱えます。** 主要なOSSと商用のデータベース、クラウドと分散データベースに加え、
  HiRDB、Dr.Sum、Db2 for i、Db2 for z/OS、Microsoft Accessのように対応するツールが少ない製品も扱えます。
- **ビルドの中で動きます。** Schema XML、生成したSQL、レポートはファイルなので、プルリクエストで確認し、CIで生成し直せます。

[Flyway、Liquibase、SchemaSpy、dbt、ETLツールとの関係](docs/getting-started/why-sqlapp.md#how-sqlapp-relates-to-other-tools)と、
[sqlappが向かない用途](docs/getting-started/why-sqlapp.md#when-sqlapp-is-not-the-right-tool)も参照してください。

## できること {#what-you-can-do}

| 目的 | 得られるもの | 始め方 |
|---|---|---|
| 既存のデータベースを理解し、共有する | 保存したSchema XMLスナップショット、閲覧できるHTML、クリックできるER図、テーブルのDDL | [データベースのドキュメントを生成する](docs/getting-started/use-cases.md#understand-and-share-a-database) |
| スキーマ変更を確認し、管理する | スナップショットの比較、データベースに合わせた変更SQL、バージョン管理されたSQL移行タスク | [スキーマ変更を確認する](docs/getting-started/use-cases.md#review-and-manage-schema-changes) |
| 共有データベースに出す前に変更を確かめる | データ消失と失敗のリスクの報告、任意の実データの行数確認、使い捨てデータベースでのリハーサル、ドリフト検知、CI向けのSARIF | [DDLリスク診断](docs/gradle-plugin/ddl-risk-diagnostics.md) |
| 関連するデータを移し、結果を確かめる | 依存関係の順に並べた移行、必要に応じた再開、行数・ハッシュによる検証、確認できる修復計画 | [データを移して検証する](docs/getting-started/use-cases.md#move-related-data-and-verify-it) |
| レガシーなスキーマをモダナイズする | 移行元を作業用データベースへ取り込み、Transformのモデルで新しいスキーマを構築・テストしてから、移行先へ公開します | [Staged Migration](docs/gradle-plugin/migration-models.md#staged-migration) |

データベースの対応範囲とトランザクションの保証は、Dialectとワークフローによって異なります。
テスト済みのバージョンは[互換性の根拠](docs/compatibility.md)を参照してください。

## 出力を見る {#see-the-outputs}

以下のプレビューは、架空のデータとHSQLDBを使った顧客・注文のデモで生成したものです。
出力の形式を示すもので、対応範囲はDialectによって異なります。

**構造を理解する。** 生成したMermaid図は、顧客と注文の間の外部キーを表しています。
HTMLドキュメントには、クリックできるSVGの図、テーブルの詳細、DDLも含まれます。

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

**変更を確認する。** NULLを許すメールアドレス列を追加すると、次の変更SQLが生成されます。
デモは確認用にSQLを生成するだけで、実行はしません。

<!-- demo-preview:sql:start -->

```sql
-- Generated HSQL change SQL for review; not executed.
ALTER TABLE PUBLIC.CUSTOMER ADD COLUMN EMAIL VARCHAR(254);
```


<!-- demo-preview:sql:end -->

**移したデータを確かめる。** 最初の移行では一致し、その後で顧客名を変えると、行数が同じままでも不一致を検出します。
修復は実行しません。

<!-- demo-preview:migration:start -->

```text
Initial migration: MATCH; 2 tables; 5 source rows; 5 target rows
After changing CUSTOMER name: MISMATCH; 1 table; 5 source rows; 5 target rows
Detection uses ordered row hashes as well as counts. No repair was executed.
```


<!-- demo-preview:migration:end -->

[図のソース](docs/examples/previews/customer-order.mmd)、
[変更SQL](docs/examples/previews/change.sql)、
[移行結果の要約](docs/examples/previews/migration-summary.txt)はテキストファイルとして保存しています。
HTMLとJSONのレポート全体を見るには、次のツアーを実行してください。

もっと大きな例として、[生成した業務データベースのリファレンス](docs/getting-started/gradle-html-example.md)もあります。
20テーブル分の、スキーマ全体と注文の観点のER図、テーブルの詳細、DDLを見られます。

## sqlappを試す {#try-sqlapp}

Java 25で、このリポジトリから顧客・注文の3つのデモをまとめて実行します。

```shell
./gradlew --init-script docs/examples/offline-html/demo.init.gradle demoSqlapp
```


`build/docs/demo/index.html`を開くと、生成したHTMLとER図、スキーマ変更とそのSQL、実際の移行検証と、わざと起こした不一致の検出を確認できます。
外部のデータベースは要りません。

Windowsでは、`./gradlew`の代わりに`.\gradlew.bat`を使います。
必要なもの、デモを個別に動かす方法、結果の読み方は、[デモツアー](docs/getting-started/demo-tour.md)を参照してください。

自分のデータベースで試すときは、次のクイックスタートに沿って、メタデータを出力し、HTMLサイトを生成して、その`index.html`を開きます。
Schema XMLファイルがすでにあれば、[HTMLだけを生成する手順](docs/gradle-plugin/getting-started.md#3-generate-html-from-the-xml)はデータベースに接続しません。

## 同じモデルのほかの使い方 {#more-ways-to-use-the-same-model}

| やりたいこと | sqlappが提供するもの | ガイド |
|---|---|---|
| 親子関係のある業務処理をJavaに移す | レコード単位のループ、子レコードのまとめ読み、バッファ付きの書き込み、実行結果 | [階層データの処理](docs/getting-started/use-cases.md#process-parent-and-child-records-together) |
| データを移す前に、Accessからの移行を評価する | オフラインの評価、確認済みの移行先マッピング、対応するOracle/SQL Server向けのDDL検証 | [移行の評価](docs/gradle-plugin/database-migration-assessment.md) |
| レガシーデータを取り出し、形を整える | 正規化の計画、PL/Iの取り込み、抽出の取り決め、階層データの投入 | [レガシー移行の手順](docs/gradle-plugin/normalization-and-legacy-migration.md) |
| 日付パーティションを先回りして作る | YAMLのポリシー、読み取りだけの計画、不足しているパーティションの作成 | [パーティション保守](docs/gradle-plugin/partition-maintenance.md) |
| 大量のリレーショナルなテストデータを作る | Excelのルールテンプレート、SQLやファイルからのルックアップ、JDBCのバッチ挿入 | [テストデータ生成](docs/data/test-data-generation.md) |
| データファイルをやり取りする | インポート・エクスポートと形式変換 | [データタスクのガイド](docs/gradle-plugin/custom-tasks-and-migrations.md) |
| 大きなスキーマを話し合いやすくする | 論理名、仮想の外部キー、名前付きのテーブルの観点(viewpoint) | [HTMLとER図のドキュメント](docs/schema/html-documentation.md#viewpoints-and-dictionaries) |

高度な移行オプションを選ぶ前に、[ワークフローどうしの関係](docs/getting-started/use-cases.md#choose-the-operation-you-actually-need)を確認してください。

## Gradle Pluginのクイックスタート {#gradle-plugin-quick-start}

次のGroovy DSLの例は、PostgreSQLのメタデータを出力し、閲覧できるデータベースリファレンスを生成します。
出力するのは構造だけです(`dumpRows = false`)。JDBCドライバーのバージョンと接続情報は、自分の環境に合わせて置き換えてください。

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
`build/docs/database/index.html`を開くとテーブルとそのDDLを閲覧でき、`relationships.html`ではクリックできるER図を見られます。
メタデータのスナップショットは`build/schema/Catalog.xml`に保存されます。これを残しておけば、もう一度出力しなくてもサイトを作り直せます。
図の内容は、モデルに取り込まれた関連によって決まります。

接続情報は、環境変数、バージョン管理しないローカルのプロパティファイル、その他の秘密情報の管理手段から渡してください。ビルドスクリプトにコミットしないでください。

保存したXMLからHTMLドキュメントやSQLを生成する方法は、[Gradle Plugin入門](docs/gradle-plugin/getting-started.md)に続きます。
そのまま動く設定一式は[`sqlapp-gradle-example`](examples/gradle/README.md)にあります。

## 必要なものと依存関係 {#requirements-and-dependencies}

- Java 25
- 接続するデータベースのJDBCドライバー。バージョンを自分で管理できるよう、明示的に宣言してください
- データベース固有のメタデータとSQLの動作を受け持つ、対応する`sqlapp-core-{db}` Dialectモジュール
- Gradle Pluginを使う場合はGradle(できればGradle Wrapper経由)

モジュールは`com.sqlapp`グループで公開しています。バージョンは揃えてください。
Javaライブラリを使うときのGradleとMavenの宣言、Dialectの成果物名、JDBC依存関係の現在の扱いは[公開している成果物と依存関係の選び方](docs/artifacts.md)を、
SchemaモデルとSQL APIを直接使う方法は[Java API入門](docs/getting-started/java-api.md)を参照してください。

## 対応データベース {#supported-databases}

リポジトリには、Db2(LUW)、ClickHouse、Databricks、DuckDB、Firebird、H2、HSQLDB、Informix、Access/MDB、MariaDB、MySQL、Oracle、Phoenix、PostgreSQL、AlloyDB / AlloyDB Omni、YugabyteDB YSQL、CockroachDB、SAP HANA、Cloud Spanner、SQLite、SQL Server、Sybase ASE、VerticaのDialectモジュールがあります。
実験的なモジュールとして、Db2 for i、Db2 for z/OS、Dr.Sum、HiRDB、Aurora PostgreSQL、Aurora MySQL、EDB Postgres Advanced Serverもあります。

モジュールがあっても、すべてのサーバーバージョンですべての機能が使えるとは限りません。
[互換性と検証のマトリックス](docs/compatibility.md)に、バージョンの境界、実エンジンでのテストの根拠、クラウド製品と実験的なモジュールそれぞれの範囲を記録しています。

## ドキュメント {#documentation}

- [sqlappを選ぶ理由](docs/getting-started/why-sqlapp.md): ほかと何が違うか、ほかのツールとどう関係するか。
- [ユースケースと出力例](docs/getting-started/use-cases.md): 各ワークフローで何が得られるかを確認します。
- [ドキュメント一覧](docs/README.md): 目的からガイドを選びます。
- [Gradle Plugin](docs/gradle-plugin/README.md): 設定、タスク、ワークフロー。
- [Java API入門](docs/getting-started/java-api.md): SchemaモデルとSQL API。
- [データの移動と移行](docs/migration/README.md): 評価、投入、検証、復旧。
- [互換性](docs/compatibility.md): バージョンの境界と検証の根拠。

あわせて使う[`sqlapp-gradle-example`](examples/gradle/README.md)には、スキーマの出力、スキーマ比較、SQL生成、移行、HTMLドキュメント、辞書、論理外部キー、データのインポート・エクスポート、形式変換、テストデータ生成の、そのまま動く設定があります。

## 貢献 {#contributing}

開発とテストのルールは[CONTRIBUTING.md](CONTRIBUTING.md)と[ビルドとテスト](docs/development/build-and-test.md)を参照してください。
ビルドにはJava 25とリポジトリにあるWrapperを使います(`./gradlew build`、Windowsでは`.\gradlew.bat build`)。
バグ報告や的を絞ったプルリクエストには、関係するモジュール、(該当する場合)データベース製品とバージョン、期待する動作、実際の動作、最小の再現手順を含めてください。

## ライセンス {#license}

Copyright © 2007–2026 Tatsuo Satoh.

sqlappは[GNU Lesser General Public License version 3以降](LICENSE.md)のもとで公開しているフリーソフトウェアです。
各モジュールには、ライセンス表示と、GNU LGPLおよびGPLの条文の写しが含まれます。
無保証です。詳しくはライセンスの条文を参照してください。
