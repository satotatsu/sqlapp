# sqlapp {#sqlapp}

**データベース移行・スキーマ管理・データエンジニアリングのフレームワーク**

sqlappは、スキーマの調査、変更の確認、検証付きのデータ移行、SQLベースのデータ加工を、1つの共通Schemaモデルでつなぎます。
`com.sqlapp.db` Gradle Pluginから始めることも、Java APIを組み込むことも、[Swingの移行支援GUI](sqlapp-swing/README.md)で移行計画を確認することもできます。

[公式ドキュメント](https://satotatsu.github.io/sqlapp/) ·
[日本語](README.ja.md) ·
[ライブデモ](https://satotatsu.github.io/sqlapp/demos.html) ·
[対応DBと検証の根拠](docs/compatibility.md)

このドキュメントは現在のソース(`0.94.0`)に合わせているため、[Plugin Portal](https://plugins.gradle.org/plugin/com.sqlapp.db)の最新リリースより新しい場合があります。
公開済みのバージョンはPortalで確認してください。新しいAPIは古いリリースにない場合があります。

## できること {#what-you-can-do}

| 目的 | 得られるもの | 始め方 |
|---|---|---|
| 既存のデータベースを理解し、共有する | 保存したSchema XMLスナップショット、閲覧できるHTML、クリックできるER図、テーブルのDDL | [データベースのドキュメントを生成する](docs/getting-started/use-cases.md#understand-and-share-a-database) |
| スキーマ変更を確認し、管理する | スナップショットの比較、データベースに合わせた変更SQL、バージョン管理されたSQL移行タスク | [スキーマ変更を確認する](docs/getting-started/use-cases.md#review-and-manage-schema-changes) |
| 関連するデータを移し、結果を確かめる | 依存関係の順に並べた移行、必要に応じた再開、行数・ハッシュによる検証、確認できる修復計画 | [データを移して検証する](docs/getting-started/use-cases.md#move-related-data-and-verify-it) |

## sqlappを使う理由 {#why-use-sqlapp}

- **同じデータベース表現を使い回せます。** メタデータの読み取り、SQL生成、ドキュメント、移行が、すべて共通のSchemaモデルを使います。
  スナップショットを一度取れば、元のデータベースに接続し直さなくてもドキュメントやSQLを生成できます。
- **データベース作業を繰り返し実行できます。** ビルドの中でGradleタスクとして使うことも、自分のツールにJava APIを組み込むこともできます。
  Schema XML、生成したSQL、設定したレポートを、それを作ったワークフローと一緒に、確認できる成果物として残せます。
- **移行の結果が見えます。** 詳しい計画、チェックポイント、検証結果、任意の実行レポートで、何が完了し、何に対応が必要かが分かります。
  再開と承認済みの修復は、明示的に設定した場合に使えます。

対応するデータベースとトランザクションの保証は、Dialectとワークフローによって異なります。
対応範囲と例は、[互換性の根拠](docs/compatibility.md)と[ユースケースガイド](docs/getting-started/use-cases.md)を参照してください。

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
| レガシーなスキーマをモダナイズする | **Schema Modernization with Staged Migration**：移行元を作業用DBへ取り込み、Transformのモデルで新しいスキーマを構築・テストしてから、移行先へ公開します | [Staged Migration](docs/gradle-plugin/migration-models.md#staged-migration) |
| レガシーデータを取り出し、形を整える | 正規化の計画、PL/Iの取り込み、抽出の取り決め、階層データの投入 | [レガシー移行の手順](docs/gradle-plugin/normalization-and-legacy-migration.md) |
| 大量のリレーショナルなテストデータを作る | Excelのルールテンプレート、SQLやファイルからのルックアップ、JDBCのバッチ挿入 | [テストデータ生成](docs/data/test-data-generation.md) |
| データファイルをやり取りする | インポート・エクスポートと形式変換 | [データタスクのガイド](docs/gradle-plugin/custom-tasks-and-migrations.md) |
| 大きなスキーマを話し合いやすくする | 論理名、仮想の外部キー、名前付きのテーブルの観点(viewpoint) | [HTMLとER図のドキュメント](docs/schema/html-documentation.md#viewpoints-and-dictionaries) |

高度な移行オプションを選ぶ前に、[ワークフローどうしの関係](docs/getting-started/use-cases.md#choose-the-operation-you-actually-need)を確認してください。

## 必要なもの {#requirements}

- Java 25
- 接続するデータベースのJDBCドライバー。ドライバーのバージョンをアプリケーション側で管理できるよう、アプリケーションで明示的に宣言してください
- データベース固有のメタデータとSQLの動作を受け持つ、対応する`sqlapp-core-{db}` Dialectモジュール
- Gradle Pluginを使う場合はGradle(できればGradle Wrapper経由)

JDBCドライバーとsqlappのDialectは役割が異なり、JDBCを使うワークフローでは両方が必要です。
一部のDialect成果物は今のところドライバーを実行時の依存関係として持っていますが、ドライバーのバージョン方針としてそれに頼らないでください。
Gradle Pluginは、移行先データベースのドライバーを一般には選びません。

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

## Javaライブラリとして使う {#java-library-dependency}

Java APIを直接使う場合は、コアのモデルと、アプリケーションに必要なDialectを追加します。Gradleでは次のとおりです。

```groovy
dependencies {
    implementation 'com.sqlapp:sqlapp-core:<sqlapp-version>'
    runtimeOnly 'com.sqlapp:sqlapp-core-postgres:<sqlapp-version>'
    runtimeOnly 'org.postgresql:postgresql:<jdbc-driver-version>'
}
```


Mavenでは次のとおりです。

```xml
<dependencies>
  <dependency>
    <groupId>com.sqlapp</groupId>
    <artifactId>sqlapp-core</artifactId>
    <version>sqlapp-version</version>
  </dependency>
  <dependency>
    <groupId>com.sqlapp</groupId>
    <artifactId>sqlapp-core-postgres</artifactId>
    <version>sqlapp-version</version>
    <scope>runtime</scope>
  </dependency>
</dependencies>
```


データベースベンダーのJDBCドライバーは別に追加してください。モジュールは`com.sqlapp`グループで公開しています。
リリースノートで別途示していない限り、sqlappのモジュールはすべて同じバージョンに揃えてください。

## プロジェクトのモジュール {#project-modules}

| モジュール | 役割 |
|---|---|
| `sqlapp-core` | Schemaモデル、JDBCの基盤、共通のメタデータAPIとSQL API |
| `sqlapp-command` | ドキュメント、データ処理、生成、同期、移行のコマンド |
| `sqlapp-gradle-plugin` | `sqlapp-command`を使うGradleタスク |
| `sqlapp-core-{db}` | データベース固有のメタデータ読み取り、Dialectの判定、データ型、SQL生成 |
| `sqlapp-elk-svg` | ELKを使ったSVGのER図の描画 |
| `sqlapp-core-test` | 共通のテスト支援。アプリケーションの実行時には不要 |

現在、リポジトリにはDb2(LUW)、ClickHouse、Databricks、DuckDB、Firebird、H2、HSQLDB、Informix、Access/MDB、MariaDB、MySQL、Oracle、Phoenix、PostgreSQL、AlloyDB / AlloyDB Omni、YugabyteDB YSQL、CockroachDB、SAP HANA、Cloud Spanner、SQLite、SQL Server、Sybase ASE、VerticaのDialectモジュールがあります。
実験的なモジュールとして、Db2 for i、Db2 for z/OS、Dr.Sum、HiRDB、Aurora PostgreSQL、Aurora MySQL、EDB Postgres Advanced Serverもあります。
モジュールがあっても、すべてのサーバーバージョンですべての機能が使えるとは限りません。本番で使う前に、該当するDialectのドキュメントとリリースノートを確認してください。

AlloyDB / AlloyDB Omni 15〜17については、[使い方と検証範囲](sqlapp-core-alloydb/README.md)を参照してください。
マネージドのGoogle Cloud AlloyDBは未検証です。

EDB Postgres Advanced Server 14〜18(Oracle互換製品、実験的)については、[EDB Oracle Dialectの対応範囲と検証](sqlapp-core-edb-oracle/README.md)を参照してください。

Aurora PostgreSQL 14〜17(実験的、Auroraでの実行は未検証)については、[使い方と検証の範囲](sqlapp-core-aurora-postgres/README.md)を参照してください。

Aurora MySQL 3.x / 8.4(実験的、Auroraでの実行は未検証)については、[使い方と検証の範囲](sqlapp-core-aurora-mysql/README.md)を参照してください。

CockroachDB 24.3/25.4については、[使い方、検証範囲、制限](sqlapp-core-cockroach/README.md)を参照してください。

YSQL 11/15については、[使い方、検証範囲、制限](sqlapp-core-yugabyte/README.md)を参照してください。

成果物の一覧、よく使う依存関係の組み合わせ、Dialectの成果物名、JDBC依存関係の現在の扱いは、[公開している成果物と依存関係の選び方](docs/artifacts.md)を参照してください。
JavaとGradleの前提、Dialectのバージョンの境界、実エンジンでのテストの根拠は、[互換性と検証のマトリックス](docs/compatibility.md)を参照してください。

## ドキュメント {#documentation}

- [ユースケースと出力例](docs/getting-started/use-cases.md): 各ワークフローで何が得られるかを確認します。
- [ドキュメント一覧](docs/README.md): 目的からガイドを選びます。
- [Gradle Plugin](docs/gradle-plugin/README.md): 設定、タスク、ワークフロー。
- [Java API入門](docs/getting-started/java-api.md): SchemaモデルとSQL API。
- [データの移動と移行](docs/migration/README.md): 評価、投入、検証、復旧。
- [互換性](docs/compatibility.md): バージョンの境界と検証の根拠。
- [ビルドとテスト](docs/development/build-and-test.md): 開発に参加する人向けの準備と検証。

あわせて使う[`sqlapp-gradle-example`](examples/gradle/README.md)には、スキーマの出力、スキーマ比較、SQL生成、移行、HTMLドキュメント、辞書、論理外部キー、データのインポート・エクスポート、形式変換、テストデータ生成の、そのまま動く設定があります。

## このリポジトリのビルド {#building-this-repository}

Java 25と、リポジトリにあるWrapperを使います。

```shell
./gradlew build
```


Windows PowerShellでは次のとおりです。

```powershell
.\gradlew.bat build
```


一部のDialectの結合テストは専用のデータベース環境が必要で、このコマンドには含まれません。
テストや例を本番データベースに向けないでください。

## 貢献 {#contributing}

開発とテストのルールは[CONTRIBUTING.md](CONTRIBUTING.md)を参照してください。
バグ報告や的を絞ったプルリクエストには、関係するモジュール、(該当する場合)データベース製品とバージョン、期待する動作、実際の動作、最小の再現手順を含めてください。

## ライセンス {#license}

Copyright © 2007–2026 Tatsuo Satoh.

sqlappは[GNU Lesser General Public License version 3以降](LICENSE.md)のもとで公開しているフリーソフトウェアです。
各モジュールには、ライセンス表示と、GNU LGPLおよびGPLの条文の写しが含まれます。
無保証です。詳しくはライセンスの条文を参照してください。
