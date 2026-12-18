# 実行可能な Gradle サンプル プロジェクト {#runnable-gradle-example-project}

[タスクガイド](README.md) · [はじめに](getting-started.md)

本リポジトリ内の [`sqlapp-gradle-example`](../../examples/gradle/README.md) は、このプラグインの実行可能な構成です。その [`build.gradle.kts`](../../examples/gradle/build.gradle.kts) には、`com.sqlapp.db` によって登録されたタスクとカスタム タスク タイプの登録の両方が含まれています。実用的なカタログとして使用してください。プロジェクトに必要なブロックのみをコピーします。プロジェクトは `examples/gradle/` にあり、独立したビルドです。プラグインとDialectは固定の `sqlappVersion` プロパティを共有します。ローカル開発版やサンプルDBの利用方法はREADMEを参照してください。

## プロジェクト構成 {#project-configuration}

[`gradle.properties`](../../examples/gradle/gradle.properties) は、データベース ファミリ、JDBC ドライバー、スキーマ エクスポート レベル、既定のエンコーディング、およびローカル データ ソース プロパティ ファイルへのパスを選択します。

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
 | データベースメタデータのエクスポート | `exportSchemaXml` | [Schemaモデル](../schema-model.md) |
 | スナップショットを比較し、移行 SQL を作成する | `diffSchemaXml`, `generateDiffSql`, `generateSql` | [Schema の差分](schema-sql-and-html.md) |
 | スキーマ変更のデータ損失と失敗のリスクを確認する | `diagnoseDdlRisk`（sqlapp 0.94.0 以降） | [DDL リスク診断](ddl-risk-diagnostics.md) |
 | バージョン付き SQL を適用する | `migration`、カスタム `migrationDown` | [移住](versioned-migrations.md) |
 | Access の移行を評価し、生成された DDL を確認する | `assessDatabaseMigration`, `verifyDatabaseMigrationDdlPhases` | [データベース移行の評価](database-migration-assessment.md) |
 | データベースドキュメントの生成 | `generateHtmlDocs`、カスタム `zipHtml` | [HTML ドキュメント](../html-documentation.md) |
 | 表示名辞書を維持する | カスタム `updateDictionaries`、`dictionariesToCsv` | [辞書](schema-sql-and-html.md) |
 | データベースに存在しない関係を追加する | 関連タスクに関する `foreignKeyDefinitionDirectory` | [論理外部キー](schema-sql-and-html.md) |
 | 行のエクスポートとインポート | カスタム `exportData`、`importData` | [データのインポート/エクスポート](file-transfer.md) |
 | データ形式を変換する | カスタム `toExcel`、`toJson`、`toYaml`、`toCsv` | [フォーマット変換](file-transfer.md) |
 | リレーショナル テスト データを生成する | カスタム `generateDataConfig`、`generateData` | [データ生成](../data/test-data-generation.md) |
 | 式と Java 関数をカスタマイズする | ジェネレーターとコンバーターのタスク | [MVEL および Java 拡張子](custom-tasks-and-migrations.md) |
| Javaのツリーステップでデータを変換する（PostgreSQL） | `src/transform/java` を使う `executeMigrationModels`（sqlapp 0.94.0 以降） | [YAMLのツリーステップ](migration-models.md#tree-steps-in-yaml) |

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
