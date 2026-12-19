---
title: はじめる
description: 自分のデータベースから2つのGradleタスクでHTMLリファレンスとクリック可能なER図を生成するか、外部DBなしでオフラインデモを試せます。
---
# はじめる

## 1. 自分のDBを2つのGradleタスクでドキュメント化する

sqlappの効果を最も早く体感できるのは、既存DBのメタデータを一度だけSchema XMLに書き出し（`dumpRows = false`）、クリック可能なSVG ER図と`CREATE` DDLを含むオフラインHTMLを生成する手順です。

Java 25のGradleプロジェクトで、`com.sqlapp.db`プラグイン、利用するDBの`sqlapp-core-{db}` Dialect、JDBCドライバーを設定します（`build.gradle`）：

```groovy
plugins {
    id 'java'
    id 'com.sqlapp.db' version '<sqlapp-version>'
}

repositories {
    mavenCentral()
}

dependencies {
    // PostgreSQLの例。対象DBに合わせてDialectとJDBCドライバーを置き換えます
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

環境変数 `SQLAPP_JDBC_URL`、`SQLAPP_DB_USER`、`SQLAPP_DB_PASSWORD` を設定して実行します：

```shell
./gradlew generateHtmlDocs
```

Windows PowerShellの場合：

```powershell
.\gradlew.bat generateHtmlDocs
```

`build/docs/database/index.html` でテーブル・列・パーティション・インデックス・DDLを、`build/docs/database/relationships.html` でクリック可能なSVG ER図を閲覧できます。一度 `build/schema/Catalog.xml` を保存しておけば、以後はDBに再接続せずにHTMLの再生成、論理名や観点（viewpoint）の追加、変更差分の比較ができます。

Kotlin DSL（`build.gradle.kts`）、DataSource設定ファイル、他DBのDialect名は[Gradle設定ガイド](docs/gradle-plugin/getting-started.md)、[Kotlin DSLガイド](docs/gradle-plugin/kotlin-dsl.md)、[成果物と依存関係](docs/artifacts.md)を参照してください。

::: warning ソースのドキュメントと公開版
このガイドは現在のソースを基準にしているため、[Plugin Portal](https://plugins.gradle.org/plugin/com.sqlapp.db)の最新リリースより新しい場合があります。`<sqlapp-version>` は利用したいタスクを含む公開バージョンに置換し、DBごとの検証状況は[対応状況と検証根拠](docs/compatibility.md)で確認してください。
:::

## 2. DBサーバーなしで今すぐ試す

ローカル環境で現在の実装をオフラインで試す場合は、リポジトリをチェックアウトしてJava 25と付属のGradle Wrapperで実行します：

```shell
./gradlew --init-script docs/examples/offline-html/demo.init.gradle demoSqlapp
```

Windows PowerShellの場合：

```powershell
.\gradlew.bat --init-script docs/examples/offline-html/demo.init.gradle demoSqlapp
```

`build/docs/demo/index.html` を開くと、HTML・クリック可能なER図、変更前後のスキーマと差分SQL、実際のHSQLDB移行と行ハッシュ検証レポートを確認できます。架空データとインメモリDBを使うため、外部の認証情報は不要です。

ローカルで実行せずに[ブラウザでLive Demoを閲覧](demos.md)することもできます。

## 3. 次に試すワークフロー

- **論理名・仮想外部キー・観点(viewpoint)でER図を使いやすくする**：[HTMLデータベースドキュメント](docs/schema/html-documentation.md)
- **Excelルールからリレーション整合性のある大量テストデータを生成する**：[テストデータ生成](docs/data/test-data-generation.md)
- **関連テーブルをハッシュ検証付きで移行する・Staged Migrationを使う**：[データ移動と移行](docs/migration/README.md) · [Staged Migration](docs/gradle-plugin/migration-models.md#staged-migration)
- **YAMLを書かずにデスクトップGUIから操作する**：[sqlapp Swingデスクトップアプリ](sqlapp-swing/README.md)
- **Javaアプリに組み込む（Schema API・実験的`sqlapp-jdbc`）**：[Java API入門](docs/getting-started/java-api.md) · [sqlapp-jdbc SQLクライアント](docs/data/sqlapp-jdbc.md)
- **CIでDDLリスク診断・スキーマドリフト検知・SARIF出力を行う**：[DDLリスク診断](docs/gradle-plugin/ddl-risk-diagnostics.md) · [タスクリファレンス](docs/gradle-plugin/task-reference.md)
