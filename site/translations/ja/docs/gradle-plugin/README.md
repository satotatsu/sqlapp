# Gradle プラグイン タスク ガイド {#gradle-plugin-task-guide}

`com.sqlapp.db` プラグインは、sqlapp コマンドを Gradle タスクとして公開します。このドキュメントはワークフローのインデックスです。 [タスクリファレンス](task-reference.md) は、タスク名、タイプ、入力、出力、およびデータベース効果を所有します。実行可能なプロジェクト構成は、[`sqlapp-gradle-example`](../../examples/gradle/README.md) で維持されます。このガイドの例は、そのプロジェクトの `build.gradle.kts` および `gradle.properties` レイアウトに対してもチェックされています。

## ドキュメントマップ {#documentation-map}

依存関係、接続構成、および完全な Schema XML から HTML のワークフローについては、[はじめに](getting-started.md) から始めます。例では Groovy DSL (`build.gradle`) を使用し、このチェックアウトでの実装について説明します。必要なタスクが含まれるプラグイン リリースを使用してください。

### セットアップとリファレンス {#setup-and-reference}

| ガイド | 内容 |
|---|---|
| [はじめに](getting-started.md) | プラグインのセットアップ、JDBC ランタイム、認証情報、タスクの依存関係、トラブルシューティング |
| [Kotlin DSL](kotlin-dsl.md) | 型付きの `build.gradle.kts` セットアップ、遅延プロパティ、DataSource ファイル、タスク登録 |
| [タスクリファレンス](task-reference.md) | 登録名、タスク クラス、主な入出力、データベース効果、共通プロパティ |
| [実行可能なサンプルプロジェクト](example-project.md) | コンパニオン プロジェクトの構成と各ワークフローを示すタスク |
| [トラブルシューティング](troubleshooting.md) | タスク検出、クラスパス、Dialect、DataSource ファイル、パス、出力、診断コマンド |

### ドキュメント、テストデータ、データファイル {#documentation-test-data-and-data-files}

| ガイド | 内容 |
|---|---|
| [HTMLデータベースドキュメント](../schema/html-documentation.md) | オフライン HTML サイト、クリック可能な SVG ER 図、RDB 固有オブジェクト、観点、Mermaid 出力 |
| [Schema、SQL、HTML](schema-sql-and-html.md) | XML エクスポート、比較、DDL 生成、辞書、ドキュメント生成タスク |
| [テストデータの生成](../data/test-data-generation.md) | Excel ルールテンプレート、FK 対応ルックアップ、MVEL 式、JDBC バッチ、ネイティブバルク投入 |
| [カスタムタスク](custom-tasks-and-migrations.md) | データエクスポート、ファイル変換、SQL 実行、タスク登録 |

### データ移行、モデル、レガシー評価 {#data-migration-models-and-legacy-assessment}

| ガイド | 内容 |
|---|---|
| [移行の概念と Java API](../migration/README.md) | バルク移行、検証、修復、切り替えの共通ワークフロー概要 |
| [バルク移行タスク](bulk-migration.md) | 複数テーブルジョブ、承認ゲート、リース、検証、修復 |
| [移行モデルと Staged Migration](migration-models.md) | Staged Migration（Load → Transform → Publish）、SELECT 定義モデル、DuckDB・PostgreSQL・ClickHouse・SQL Server 上の単体・データテスト |
| [JDBC 直接転送](direct-transfer.md) | 共有転送ジョブ、2 つのランタイム接続、レビューのみの既定動作、明示的なコピー・検証と監査 |
| [CSV パッケージ転送](file-transfer.md) | 共有転送ジョブ、ソースのみのエクスポート、ターゲットのみのインポート、検証と監査結果 |
| [移行レポート](migration-reports.md) | 運用レポートおよび修復計画レポート |
| [スナップショットタスク](snapshot.md) | SCD2 の構成と実行レポート |
| [正規化とレガシー移行](normalization-and-legacy-migration.md) | 正規化、PL/I インポート、抽出契約、階層ロード |
| [データベース移行の評価](database-migration-assessment.md) | Access 移行の汎用診断、マッピング、データチェック、DDL プレビューと検証 |
| [Access から Oracle へ](access-oracle-migration-assessment.md) | Oracle 固有のマッピング、レビューポイント、展開準備完了の DDL 検証 |
| [Access から SQL Server へ](access-sqlserver-migration-assessment.md) | SQL Server 固有のマッピング、レビューポイント、展開準備完了の DDL 検証 |
| [Oracle 移行評価](oracle-migration-assessment.md) | 26ai ターゲット向けオフライン事前点検、オブジェクト一覧、根拠、手動確認 |

### スキーマ変更、CI 診断、保守 {#schema-changes-ci-diagnostics-and-maintenance}

| ガイド | 内容 |
|---|---|
| [バージョン付きの SQL 移行](versioned-migrations.md) | 移行拡張、計画、同時実行、リカバリ、チェックサム、環境比較 |
| [DDL リスク診断](ddl-risk-diagnostics.md) | 適用前にデータ消失や既存行での失敗リスクを検出。ポリシー抑止や実データ検査に対応 |
| [スキーマドリフトの一致検査](schema-drift.md) | 実 DB またはスナップショットが期待する Schema XML と一致しているか検証 |
| [DDL リハーサル](ddl-rehearsal.md) | 空の使い捨て DB で候補のスキーマ変更を事前に試行 |
| [CI 向け SARIF レポート](ci-sarif.md) | DDL リスク診断とスキーマドリフトの結果を GitHub コードスキャンやプルリクエストに表示 |
| [JavaによるSchema宣言](java-schema.md) | アノテーション付きのJavaクラスでテーブルを宣言し、確認用の変更SQLを生成 |
| [列のリネーム宣言](column-renames.md) | 意図した列名変更を宣言し、差分 SQL やリスク診断で削除＋追加と区別 |
| [パーティションの保守](partition-maintenance.md) | 日付パーティションのポリシー、計画、不足パーティションの作成、実行記録、cron 利用 |

## プラグインの適用 {#applying-the-plugin}

```groovy
plugins {
    id 'com.sqlapp.db' version '<sqlapp-version>'
}
```

Gradle ラッパーおよび Java 25 を使用します。 `gradlew tasks` (Windows: `gradlew.bat tasks`) を実行して、プロジェクトで使用可能なタスクを検査します。

## プラグインによって登録されたタスク {#tasks-registered-by-the-plugin}

タスク名、タイプ、入力、出力、データベース効果の完全なカタログについては、[タスクリファレンス](task-reference.md) を参照してください。

### `generateBulkMigrationOperationalReport` {#generatebulkmigrationoperationalreport}

[移行レポート Gradle タスク](migration-reports.md#generatebulkmigrationoperationalreport)を参照してください。

### `generateBulkMigrationJobRepairPlanReport` {#generatebulkmigrationjobrepairplanreport}

[移行レポート Gradle タスク](migration-reports.md#generatebulkmigrationjobrepairplanreport)を参照してください。

### `executeMigrationSnapshot` {#executemigrationsnapshot}

[スナップショット Gradle タスク](snapshot.md#executemigrationsnapshot)を参照してください。

### `executeBulkMigrationJob` {#executebulkmigrationjob}

[バルク移行 Gradle タスク](bulk-migration.md#executebulkmigrationjob)を参照してください。

## ワークフローを選択する {#choose-a-workflow}

- Schema XML、SQL、移行、HTML、辞書: [`sqlapp-gradle-example`](../../examples/gradle/README.md)
- 正規化とレガシー移行: [正規化およびレガシー移行タスク](normalization-and-legacy-migration.md)
- Schema 視点: [Schemaの視点](../schema/viewpoints.md)
- sqlapp 自体のビルドとテスト: [ビルドとテスト](../development/build-and-test.md)

## 構成規則 {#configuration-conventions}

タスク名とプロパティは、ユーザー向けのパブリック API です。ファイルとディレクトリのプロパティは Gradle の遅延プロパティ タイプを使用しますが、Groovy ビルド スクリプトは通常の割り当て構文を使用する場合があります。

```groovy
generateNormalizationPlan {
    targetFile = file('schemas/legacy.xml')
    outputDirectory = file('build/normalization-plan')
}
```

規則としてリストされている値は、ビルドでプロパティが構成されない場合にのみ使用されます。タスクを実行する前に、必要なファイルとディレクトリを設定する必要があります。相対パスは、Gradle プロジェクト ディレクトリに対して解決されます。

### Access ファイルをエクスポートする {#export-an-access-file}

```groovy
exportAccessSchemaXml {
    inputFile = file('customer.accdb')
    outputFile = layout.buildDirectory.file('schema/customer.xml')
    schemaName = 'public'
    dumpRows = true
    includeRowDumpTables.addAll('顧客', '受注')
}
```

`inputFile` および `outputFile` は必須です。 `schemaName` と行フィルターはオプションです。 `dumpRows` のデフォルトは `true` です。暗号化されたファイルと、添付ファイルや複数値フィールドなどの複雑な列にアクセスすることはサポートされていません。

### SQLite ファイルをエクスポートする {#export-a-sqlite-file}

```groovy
exportSqliteSchemaXml {
    inputFile = file('customer.sqlite3')
    outputFile = layout.buildDirectory.file('schema/customer.xml')
    schemaName = 'public'
    dumpRows = true
    includeRowDumpTables.addAll('顧客', '受注')
}
```

`inputFile` および `outputFile` は必須です。 `.db`、`.sqlite`、または `.sqlite3` で終わるファイルがサポートされています。有効な暗号化されていない SQLite ヘッダーでは、任意の拡張子も許可されます。 `schemaName` は、エクスポートされた Schema モデルの名前を変更します。接続されている SQLite データベースは選択されません。行フィルターはオプションで、`dumpRows` のデフォルトは `true` です。ソース ファイルは読み取り専用で開かれます。暗号化された SQLite ファイルは明示的に診断されますが、暗号化対応の別の JDBC ドライバーが必要であり、このタスクでは復号化されません。

接続されたデータベースが必要な Java 呼び出し元は、`SqliteFileLoader.loadSchema(primaryFile, databaseName, attachments)` を使用できます。各遅延行読み取り接続は同じ添付ファイルを再適用するため、選択したデータベースからメタデータと行データが一貫して読み取られます。

## 文書の保守 {#documentation-maintenance}

タスクが追加されるか、そのユーザー向けプロパティが変更されると、次のようになります。

1. このインデックスと該当するタスク参照を更新します。
2. `examples/gradle/` で実行可能な構成を更新します。
3. プロパティ名、タイプ、規則、必要な入力、および出力をタスクの実装に対して検証します。
