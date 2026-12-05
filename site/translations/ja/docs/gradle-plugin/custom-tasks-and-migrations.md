# カスタムタスクとバージョン管理された移行 {#custom-tasks-and-versioned-migrations}

[タスクガイド](README.md) · [ランタイムと接続のセットアップ](getting-started.md)

このガイドでは、カスタム タスクの登録、データ エクスポート、ファイル変換、SQL の実行について説明します。移行の拡張、計画、チェックサム、障害回復、および環境の比較には、[バージョン付きの SQL 移行](versioned-migrations.md) を使用します。

プラグインは、タスク ガイドにリストされている名前を登録します。他のパブリック タスク クラスは、プロジェクト固有の名前で登録できます。以下のすべてのタスク タイプは `com.sqlapp.gradle.plugins` にあります。プラグインを適用すると、それらのクラスが Groovy ビルド スクリプトで使用できるようになります。

コンパニオンの例では、`exportData`、`importData`、`toExcel`、`toJson`、`toYaml`、`toCsv`、`generateDataConfig`、`generateData`、およびいくつかのクエリ タスクを登録します。ソースの場所と対応するドキュメントについては、[プロジェクトマップの例](example-project.md) を参照してください。

Excel 生成テンプレート、柔軟な値ルール、大規模なテスト データセットの JDBC バッチ ロードについては、[テストデータ生成ガイド](../data/test-data-generation.md) を参照してください。

## テーブルデータのエクスポート {#export-table-data}

```groovy
import com.sqlapp.gradle.plugins.ExportDataTask

tasks.register('exportCustomerData', ExportDataTask) {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    includeSchemas.add('public')
    includeTables.add('customer')
    outputDirectory = layout.buildDirectory.dir('data/customer')
    outputFileType = 'csv'
    csvEncoding = 'UTF-8'
}
```

`./gradlew exportCustomerData` を実行します。このタスクは、構成されたデータベースからテーブル データを読み取ります。また、より特殊なエクスポート ニーズに対応するため、`excludeSchemas`、`excludeTables`、`fetchSize`、`sheetName`、`useSchemaNameDirectory`、および `converters` も公開されています。変換動作については、[コンバーター](../data/converters.md) を参照してください。エクスポートされた行は、[スキーマガイド](schema-sql-and-html.md) のメタデータのみのワークフローとは異なります。

## 保存したデータファイルを変換する {#convert-saved-data-files}

型指定された Parquet のエクスポート/インポートおよび変換の場合は、`outputFileType = 'PARQUET'` を使用します。サポートされている型、精度チェック、依存関係の影響については、[Parquet データ ファイル](../data/parquet.md) を参照してください。

```groovy
import com.sqlapp.gradle.plugins.ConvertDataTask

tasks.register('convertDataToJson', ConvertDataTask) {
    directory = layout.projectDirectory.dir('data/input')
    outputDirectory = layout.buildDirectory.dir('data/json')
    outputFileType = 'json'
    recursive = false
    removeOriginalFile = false
}
```

`./gradlew convertDataToJson` を実行します。 `directory` は入力ディレクトリを識別します。 `outputDirectory` は宛先を識別します。 `includes` および `excludes` は、ディレクトリ タスクの基本クラスから継承された入力ファイル パターンのリストです。このタスクは、JDBC 接続を使用せずに、サポートされているデータ ファイルを変換します。この例では、ソース ファイルを明示的に保持します。

## SQL ファイルを実行する {#execute-sql-files}

```groovy
import com.sqlapp.gradle.plugins.SqlExecuteTask

tasks.register('applyReviewedSql', SqlExecuteTask) {
    directory = layout.projectDirectory.dir('sql/reviewed')
    encoding = 'UTF-8'
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
}
```

`./gradlew applyReviewedSql` は、そのデータベースに対して選択された SQL を実行します。 `generateSql` とは異なり、ファイルに DDL または DML が含まれている場合、これはデータベース変更操作です。変更履歴の追跡が必要な場合は、バージョン管理された移行を使用します。 `SqlExecuteTask` は、直接 SQL および `placeholders`、`placeholderPrefix`、および `placeholderSuffix` のプレースホルダー処理用に `sqlText` も公開します。

## バージョン管理された移行 {#versioned-migrations}

[バージョン付きの SQL 移行](versioned-migrations.md#versioned-migrations)を参照してください。

### 同時移行実行 {#concurrent-migration-execution}

[バージョン付きの SQL 移行](versioned-migrations.md#concurrent-migration-execution)を参照してください。

### 故障診断と復旧 {#failure-diagnosis-and-recovery}

[バージョン付きの SQL 移行](versioned-migrations.md#failure-diagnosis-and-recovery)を参照してください。

### オプションのチェックサム検証 {#optional-checksum-validation}

[バージョン付きの SQL 移行](versioned-migrations.md#optional-checksum-validation)を参照してください。

### 移行前にライブスキーマを確認する {#check-the-live-schema-before-migration}

[バージョン付きの SQL 移行](versioned-migrations.md#check-the-live-schema-before-migration)を参照してください。

## 環境間の移行状態を比較する {#compare-migration-state-across-environments}

[バージョン付きの SQL 移行](versioned-migrations.md#compare-migration-state-across-environments)を参照してください。

## 追加のタスクの種類 {#additional-task-types}

これらのクラスは、`DbPlugin` によって固定名で登録されません。それらのデータベース効果は [タスクリファレンス](task-reference.md#public-task-types-without-fixed-names) にリストされています。

 | タスクの種類 | 目的 | 
|---|---|
 | `ExportDataTask` | 選択したテーブル行をデータ ファイルにエクスポートします | 
 | `ImportDataTask` | データファイルをデータベースにロードする | 
 | `GenerateDataConfigTask` | テストデータ構成の生成 | 
 | `GenerateDataTask` | テストデータの生成 | 
 | `ConvertDataTask` | サポートされている形式間でデータ ファイルを変換する | 
 | `ConvertGeneratorConfigTask` | ジェネレーター構成ファイルを変換する | 
 | `SqlExecuteTask` | SQL テキストまたはファイルを実行する | 
 | `SqlQueryTask` | SQL クエリを実行する | 
 | `TableSqlExecuteTask` | テーブル指向のSQLを実行する | 
 | `DropObjectsTask` | 選択したデータベース オブジェクトを削除します | 
 | `SynchronizeSchemaTask` | スキーマオブジェクトを同期する | 
 | `MigrationDownTask` | ダウンマイグレーションを実行する | 
 | `MigrationSeriesDownTask` | シリーズ指向のダウンマイグレーションを実行する | 
 | `UpdateDictionariesTask` | ドキュメント辞書を更新する | 
 | `AvailableFontsTask` | 利用可能なフォントをリストする | 

それぞれを `tasks.register('yourName', TaskType)` に登録し、実行前に入力を構成します。登録では、データベース変更タスクが `build` に依存することはありません。意図した場合にのみタスクの依存関係を追加してください。

## 実装とテストのリファレンス {#implementation-and-test-references}

- [DbPluginタスク登録](../../sqlapp-gradle-plugin/src/main/java/com/sqlapp/gradle/plugins/DbPlugin.java)
- [ExportDataTaskTest](../../sqlapp-gradle-plugin/src/test/groovy/com/sqlapp/gradle/plugins/ExportDataTaskTest.groovy)
- [ConvertDataTaskTest](../../sqlapp-gradle-plugin/src/test/groovy/com/sqlapp/gradle/plugins/ConvertDataTaskTest.groovy)
- [SqlExecuteTaskTest](../../sqlapp-gradle-plugin/src/test/groovy/com/sqlapp/gradle/plugins/SqlExecuteTaskTest.groovy)
- [MigrationExtension](../../sqlapp-gradle-plugin/src/main/java/com/sqlapp/gradle/plugins/extension/MigrationExtension.java) および [MigrationTaskTest](../../sqlapp-gradle-plugin/src/test/groovy/com/sqlapp/gradle/plugins/MigrationTaskTest.groovy)
