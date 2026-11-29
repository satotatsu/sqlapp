# 実行可能な Gradle サンプル プロジェクト {#runnable-gradle-example-project}

[タスクガイド](README.md) · [はじめに](getting-started.md)

コンパニオン [`sqlapp-gradle-example`](https://github.com/satotatsu/sqlapp-gradle-example) は、このプラグインの実行可能な構成です。その [`build.gradle`](https://github.com/satotatsu/sqlapp-gradle-example/blob/develop/build.gradle) には、`com.sqlapp.db` によって登録されたタスクとカスタム タスク タイプの登録の両方が含まれています。実用的なカタログとして使用してください。プロジェクトに必要なブロックのみをコピーします。このページは、リポジトリの `origin/develop` ブランチを追跡するローカル `develop` チェックアウトを反映しています。

## プロジェクト構成 {#project-configuration}

[`gradle.properties`](https://github.com/satotatsu/sqlapp-gradle-example/blob/develop/gradle.properties) は、データベース ファミリ、JDBC ドライバー、スキーマ エクスポート レベル、既定のエンコーディング、およびローカル データ ソース プロパティ ファイルへのパスを選択します。

```properties
db=hsql
jdbc_driver=org.hsqldb:hsqldb:2.7.4
schema_level=catalog
dataSourceProperties=./src/main/config/local/dataSource.properties
defaultEncoding=UTF-8
```

`db` は、`com.sqlapp:sqlapp-core-${db}` のサフィックスになります。この例でリストされているサポートされている値は、`db2`、`derby`、`firebird`、`h2`、`hsql`、`mariadb`、`mysql`、`oracle`、`postgres`、`saphana`、`sqlite`、`sqlserver`、および`sybase`。一致する JDBC 成果物を `jdbc_driver` に設定します。

参照されている `src/main/config/local/dataSource.properties` はローカル構成です。選択したデータベース用に作成し、資格情報をバージョン管理の対象外にします。タスク ブロックは `dataSource.properties(...)` を呼び出すため、1 つの接続ファイルがスキーマのエクスポート、移行、データの移動、およびテスト データの生成によって再利用されます。

## ワークフローマップ {#workflow-map}

 | 目標 | タスクの例 | 詳細ガイド | 
|---|---|---|
 | データベースメタデータのエクスポート | `exportSchemaXml` | [Schemaモデル](https://github.com/satotatsu/sqlapp-gradle-example/blob/develop/docs/schema-model.md) | 
 | スナップショットを比較し、移行 SQL を作成する | `diffSchemaXml`, `generateDiffSql`, `generateSql` | [Schema の差分](https://github.com/satotatsu/sqlapp-gradle-example/blob/develop/docs/schema-diff.md) | 
 | バージョン付き SQL を適用する | `migration`、カスタム `migrationDown` | [移住](https://github.com/satotatsu/sqlapp-gradle-example/blob/develop/docs/migration.md) | 
 | Access の移行を評価し、生成された DDL を確認する | `assessDatabaseMigration`, `verifyDatabaseMigrationDdlPhases` | [データベース移行の評価](database-migration-assessment.md) | 
 | データベースドキュメントの生成 | `generateHtmlDocs`、カスタム `zipHtml` | [HTML ドキュメント](https://github.com/satotatsu/sqlapp-gradle-example/blob/develop/docs/html-documentation.md) | 
 | 表示名辞書を維持する | カスタム `updateDictionaries`、`dictionariesToCsv` | [辞書](https://github.com/satotatsu/sqlapp-gradle-example/blob/develop/docs/dictionary.md) | 
 | データベースに存在しない関係を追加する | 関連タスクに関する `foreignKeyDefinitionDirectory` | [論理外部キー](https://github.com/satotatsu/sqlapp-gradle-example/blob/develop/docs/logical-foreign-keys.md) | 
 | 行のエクスポートとインポート | カスタム `exportData`、`importData` | [データのインポート/エクスポート](https://github.com/satotatsu/sqlapp-gradle-example/blob/develop/docs/data-import-export.md) | 
 | データ形式を変換する | カスタム `toExcel`、`toJson`、`toYaml`、`toToml`、`toCsv` | [フォーマット変換](https://github.com/satotatsu/sqlapp-gradle-example/blob/develop/docs/format-conversion.md) | 
 | リレーショナル テスト データを生成する | カスタム `generateDataConfig`、`generateData` | [データ生成](https://github.com/satotatsu/sqlapp-gradle-example/blob/develop/docs/data-generation.md) | 
 | 式と Java 関数をカスタマイズする | ジェネレーターとコンバーターのタスク | [MVEL および Java 拡張子](https://github.com/satotatsu/sqlapp-gradle-example/blob/develop/docs/mvel.md) | 

## この例で使用される Schema ライフサイクル {#schema-lifecycle-used-by-the-example}

```text
database
  -> exportSchemaXml
  -> schemas/latest/<schema_level>.xml
  -> review and promote to schemas/baseline/<schema_level>.xml
  -> generateDiffSql / generateSql
  -> reviewed versioned SQL
  -> migration

schemas/baseline/<schema_level>.xml
  -> updateDictionaries
  -> generateHtmlDocs
  -> html/
```

この例の `mvSchemaXml` タスクは、最新のファイルをベースラインの場所に移動することによってプロモーションを実行します。このタスクはファイルを直接削除または名前変更し、プロジェクト固有のものです。ベースラインの移行が表示され、回復可能な状態を維持できるように、CI でレビュー済みのコピーまたはバージョン管理の変更を優先します。

この例では、これらの操作を 1 つの自動タスク グラフに結び付けません。各レビュー境界を意図的に実行するか、自動再生成が意図されている場所にのみ `dependsOn` を追加します。特に、運用移行をライブ スキーマ エクスポートまたは新しく生成された SQL に暗黙的に依存させないでください。

## 便利なコマンド {#useful-commands}

サンプル プロジェクト ディレクトリから:

```shell
./gradlew tasks --all
./gradlew exportSchemaXml
./gradlew diffSchemaXml
./gradlew generateDiffSql
./gradlew generateHtmlDocs
```

Windows PowerShell では、`./gradlew` を `.\gradlew.bat` に置き換えます。データベースに接続するタスクは、構成されたデータ ソース ファイルを使用します。 XML の比較、保存された XML からの SQL の生成、フォーマット変換、および HTML の生成は、必要な入力ファイルがすべてすでに存在する場合、データベースなしで実行できます。
