# SQL Server 移行評価へのアクセス {#access-to-sql-server-migration-assessment}

[一般的なタスクとセットアップ](database-migration-assessment.md) · [タスクリファレンス](task-reference.md)

`assessDatabaseMigration` を `targetDatabase = 'sqlserver'` および `2016`、`2017`、`2019`、または `2022` の明示的な `targetVersion` とともに使用します。一致する `sqlapp-core-sqlserver` モジュールをタスク ランタイム クラスパスに追加します。汎用タスクのプロパティ、JSON 形式、およびブロッカー ポリシーは変更されません。新しい専用タスクやデータベース接続は必要ありません。

```groovy
dependencies {
    runtimeOnly 'com.sqlapp:sqlapp-core-sqlserver:<sqlapp-version>'
}

tasks.named('assessDatabaseMigration') {
    inputFile = layout.projectDirectory.file('input/customer.accdb')
    targetDatabase = 'sqlserver'
    targetVersion = '2022'
    outputFile = layout.buildDirectory.file('reports/access-sqlserver.json')
    htmlOutputFile = layout.buildDirectory.file('reports/access-sqlserver.html')
    mappingFile = layout.projectDirectory.file('migration/access-sqlserver.yaml')
    mappingTemplateFile = layout.buildDirectory.file('reports/access-sqlserver-template.yaml')
    // Set ddlOutputFile after supplying a reviewed mappingFile.
}
```

Java 25 と、`java` および `com.sqlapp.db` を適用するビルドを使用して、Windows で `gradlew.bat assessDatabaseMigration` を実行します。スタンドアロン Java の場合は、同じプロパティを持つ `AssessDatabaseMigrationCommand` を使用し、実行時に MDB モジュールと SQL Server モジュールの両方を含めます。 SQL Server モジュールの既存の JDBC ドライバーの依存関係は変更されていません。評価では接続にそれを使用しません。

## 診断範囲 {#diagnostic-coverage}

プロバイダーは、共有 Schema およびアクセス ネイティブ タイプ ID を使用します。 Schema を変更したり、変換 SQL を生成したりすることはありません。すべての型の提案はレビュー項目であり、選択したターゲット マッピングがすべてのソース値を保持していることを証明するものではありません。

 | ソースの種類 | 候補者とレビュー | 
|---|---|
 | はい/いいえ | `bit`;明示的な真理値変換とクライアントの動作 | 
 | バイト / Integer / Long / 大きい数 | `tinyint` / `smallint` / `int` / `bigint`;範囲と参照キーのチェック | 
 | 通貨/10進数 | `decimal(19,4)` / `decimal(p,s)`;正確さと合計 | 
 | シングル / Double | `real` / `float(53)`;比較許容差 | 
 | 日付/時刻 / 日付/時刻の延長 | `datetime2(p)`;小数部精度とクライアント互換性 | 
 | Short テキスト / Long テキスト | `nvarchar(n)` / `nvarchar(max)`; Unicode のサイズ設定、書式設定、照合順序 | 
 | GUID | `uniqueidentifier`;安定したキー表現 | 
 | バイナリ / OLE | `varbinary(n)` または `varbinary(max)`;ペイロードのサイズ設定と OLE コンテナの処理 | 

ルール ID は `access.sqlserver.` で始まります。

- `type`、`datetime`、`text-semantics`: 変換候補と未検証の値のセマンティクス。テキスト レビューでは、Oracle の空文字列ルールを適用するのではなく、NULL と空文字列の区別が保持されます。 `nvarchar` のサイズ設定は、UTF-16 バイトペアを考慮する必要があります。日付に関するアドバイスでは、従来の `datetime` を選択する前に `datetime2` を確認することを推奨します。タイムゾーンの仮定は推測されません。
- `autonumber`: 数値キーには、乱数ソースの動作を考慮した、明示的な ID/ロード/再シード計画が必要です。 GUID AutoNumber は、数値 `IDENTITY_INSERT` レシピの代わりに、GUID 生成アドバイスを受け取ります。
- `key`、`index-nulls`、`index-size`: 安定したキー、null 許容の一意性、IgnoreNulls、およびターゲット キー幅チェックが欠落しています。フィルターされたインデックス、特に複合キーの場合、明示的な設計が必要です。レポートでは、データと解決されたターゲット マッピングがない場合、重複や実際のキー幅のオーバーフローはアサートされません。
- `foreign-key`、`cascade`: マップされたタイプ/サイズと親キーのチェックに加えて、カスケード グラフのレビュー。 SQL Server はカスケード更新/削除をサポートしています。サイクル、複数のパス、トリガーの相互作用は検証が必要です。
- `check-expression`、`column-expression`: アクセス式には、T-SQL またはアプリケーション ルールの変換および回帰テストが必要です。
- `identifier`、`identifier-length`: 命名/エスケープのレビューと、128 文字を超える名前のブロッカー。予約語、名前の衝突、照合順序は環境レビュー項目のままであり、ここでは徹底的に検証されていません。
- `complex-type`: 添付ファイル/複数値列は、明示的な抽出マッピングが存在するまでスカラー移行をブロックします。ネイティブ型が欠落しているか不明である場合も、`type` でブロックされます。
- `environment`: ターゲット リリース、エディション、互換性レベル、データベース/スキーマ マッピング、照合順序、クライアント サポート、権限、およびカットオーバーは未検証のままです。

このレポートには、リンク テーブル、保存されたクエリ、および省略されたアプリケーション アセットに関するソース プロバイダーの検出結果も保持されます。行サンプル、テキスト内容、SQL 本体、およびリンクされた接続の詳細は含まれません。リンクは開かれていません。リンク テーブルが存在する場合、リレーションシップの収集はスキップされ、明示的にレポートされます。行は既定では検査されません。フォーム、レポート、VBA、マクロは検査されません。移行とロード後の調整は実行されません。

数値/日付の極値を含む共有スカラー集計と必要な NULL ブロッカーを備えたバージョン 2 レポートの `scanData=true` を有効にします。追加の `access.sqlserver.observed-legacy-datetime-range` 警告は、1753 より前の観察された日付を特定します。従来の `datetime` が適合すると仮定するのではなく、`datetime2` を確認してください。サポートされているフィールド、除外されたタイプ、および依然として手動レビューが必要なチェックについては、[データプリフライトカバレッジ](database-migration-assessment.md#optional-data-preflight) を参照してください。このスキャンでは、サポートされている宣言されたキーと関係に対して、ソース重複キー、孤立行、および主キー NULL ブロッカーも追加されます。 NULL の処理、テキスト キーの除外、および制限されたメモリ制限については、[完全性の適用範囲](database-migration-assessment.md#duplicate-keys-and-orphan-rows) を参照してください。

サポートされているターゲット バージョンは、Microsoft のサポート ライフサイクルやアップグレードの推奨事項ではなく、診断範囲を示しています。既存の DialectResolver、メタデータリーダー、および SQL ファクトリーは変更されません。他のバージョン (含む)
2025) および Azure SQL は明示的な追加カバレッジを必要とするため、拒否されます。

## 導入準備完了の DDL 検証 {#deployment-ready-ddl-verification}

マッピング作業中に、生成されたファイルは最初にそのディレクトリのみで確認できます。

```groovy
tasks.named('verifyDatabaseMigrationDdlPhases') {
    directory = layout.buildDirectory.dir('reports/access-sqlserver-phases')
}
```

これにより、フィンガープリントや評価レポートを必要とせずにフェーズ ファイルとマニフェストがチェックされます。デプロイメントゲートのみに以下の承認設定を追加します。

Access-to-SQL Server マッピングを確認した後、データスキャンされた評価からフェーズ分離された DDL を生成し、デプロイメント検証を承認された成果物にバインドします。

```groovy
tasks.named('assessDatabaseMigration') {
    scanData = true
    mappingFile = layout.projectDirectory.file('migration/access-sqlserver.yaml')
    ddlPhaseOutputDirectory = layout.buildDirectory.dir('reports/access-sqlserver-phases')
}

tasks.named('verifyDatabaseMigrationDdlPhases') {
    directory = layout.buildDirectory.dir('reports/access-sqlserver-phases')
    assessmentReportFile = layout.buildDirectory.file('reports/access-sqlserver.json')
    expectedAssessmentReportFingerprint = 'sha256:<approved-assessment-sha256>'
    expectedManifestFingerprint = 'sha256:<approved-manifest-sha256>'
    requireDeploymentReady = true
    verificationReportFile = layout.buildDirectory.file('reports/access-sqlserver-ddl-verification.json')
}
```

ゲートには、完全なマッピング、解決された Access AutoNumber の選択肢、ブロッカーなし、Access データ スキャン、収集された関係、および両方の承認フィンガープリントが必要です。レビュー済みの意味論的な差異は証拠に残り、承認された評価フィンガープリントによって拘束されます。検証はオフラインであり、`IDENTITY_INSERT`、`DBCC CHECKIDENT`、またはその他の SQL Server コマンドは実行されません。個々の例外ゲートと検証レポートのフィールドについては、[一般的な DDL 検証リファレンス](database-migration-assessment.md) を参照してください。

## 初期アクセスデータロード {#initial-access-data-load}

完全な 1 対 1 マッピングを行うには、既存のバルク移行タスクの初期読み込みジョブを生成します。

マップされたターゲット スキーマとテーブルの名前は、生成された YAML でオプションの `targetTable` プロパティに書き込まれ、列の名前が `columnMappings` に変更されます。

```groovy
tasks.named('generateAccessBulkMigrationJobConfiguration') {
    assessmentReportFile = layout.buildDirectory.file('reports/access-sqlserver.json')
    schemaFile = layout.buildDirectory.file('schema/access.xml')
    outputFile = layout.buildDirectory.file('reports/access-sqlserver-load.yaml')
}
```

承認制御された展開の場合は、承認された評価と展開の準備ができた DDL 検証証拠に生成をバインドします。

```groovy
tasks.named('generateAccessBulkMigrationJobConfiguration') {
    ddlVerificationReportFile = layout.buildDirectory.file('reports/ddl-verification.json')
    expectedAssessmentReportFingerprint = 'sha256:<approved-assessment-sha256>'
    expectedDdlVerificationReportFingerprint = 'sha256:<approved-ddl-verification-sha256>'
}
```

これらのフィンガープリントはオプションです。単純なレビュー ワークフロー用に最初の構成を保持します。ファイルが CI または展開自動化で承認された成果物である場合は、追加のプロパティを使用します。

YAML を確認し、承認された DDL から SQL Server オブジェクトを作成し、個別に構成されたアクセス ソース データ ソースと SQL Server ターゲット データ ソースを使用してそれを `executeBulkMigrationJob.configurationFile` に提供します。生成されたジョブは、再開可能な `INSERT` チャンクを使用し、ソース Schema XML からの既存の Access AutoNumber 値を保持します。世代が SQL Server に接続されることはありません。ロード後のカウントと順序付けされたチャンクハッシュ検証はデフォルトで有効になっており、JSON 証拠を書き込みます。別の運用レポート JSON に進行状況と失敗が記録されます。再開チェックポイントは、キャプチャされたアクセス ソースとレビュー済みのマッピング フィンガープリントにバインドされます。タスク ID には修飾された Access テーブル名が保持されますが、チェックポイント ID には `jobId` も含まれます。識別子の名前変更は `columnMappings` になり、変換式は `columnConversions` になります。提供された Schema XML も、存在する場合は評価ソースのフィンガープリントと照合されます。

次のルールについてチェックされた参照: [アクセス/SQL Serverタイプ](https://support.microsoft.com/en-us/access/comparing-access-and-sql-server-data-types)、[アクセスの非互換性](https://learn.microsoft.com/en-us/sql/ssma/access/incompatible-access-features-accesstosql)、[日時2](https://learn.microsoft.com/en-us/sql/t-sql/data-types/datetime2-transact-sql)、[Unicode テキスト](https://learn.microsoft.com/en-us/sql/t-sql/data-types/nchar-and-nvarchar-transact-sql)、[主要な制約](https://learn.microsoft.com/en-us/sql/relational-databases/tables/primary-and-foreign-key-constraints)、[容量制限](https://learn.microsoft.com/en-us/sql/sql-server/maximum-capacity-specifications-for-sql-server)。
