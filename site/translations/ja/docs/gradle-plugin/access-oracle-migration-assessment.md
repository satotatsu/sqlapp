# Oracle 移行評価へのアクセス {#access-to-oracle-migration-assessment}

[タスクガイド](README.md) · [タスクリファレンス](task-reference.md)

[`assessDatabaseMigration`](database-migration-assessment.md) と `targetDatabase = 'oracle'` は、ローカルの MDB/ACCDB メタデータを読み取り、アトミックな UTF-8 JSON プリフライト レポートを書き込みます。 Access ファイルの安定したコピーを使用してください。 Access も Oracle もインストールする必要はありません。 JDBC/ODBC 接続は開かれず、リンクされたソースは決してたどられず、入力は読み取り専用で開かれます。

```groovy
tasks.named('assessDatabaseMigration') {
    inputFile = layout.projectDirectory.file('input/customer.accdb')
    targetDatabase = 'oracle'
    targetVersion = '19c'
    outputFile = layout.buildDirectory.file('reports/access-oracle.json')
    htmlOutputFile = layout.buildDirectory.file('reports/access-oracle.html')
}
```

Java 25 およびこの機能を含む対応する sqlapp プラグイン バージョンを使用して、`./gradlew assessDatabaseMigration` (Windows: `gradlew.bat assessDatabaseMigration`) を実行します。このタスクには、DataSource やその前の Schema XML エクスポートは必要ありません。 [一般的なタスクのセットアップ](database-migration-assessment.md) に示すように、Oracle モジュールを `runtimeClasspath` に追加します。プラグインには MDB パーサーが含まれています。スタンドアロンの Java アプリケーションには、実行時に両方のDialectモジュールが必要です。このコマンドは、Dialectに直接依存したり、Oracle JDBC ドライバーを追加したりすることはありません。既存の `assessMigration` Oracle から Oracle への動作は変更されていません。

 | プロパティ | 種類 | 要件/デフォルト | 
|---|---|---|
 | `inputFile` | `RegularFileProperty` | 既存の `.mdb` または `.accdb` が必要です | 
 | `targetDatabase` | `Property<String>` | 必須: `oracle` | 
 | `targetVersion` | `Property<String>` | 必須: `19c`、`21c`、`23ai`、または `26ai` (大文字と小文字は区別されません)。推測されたデフォルトはありません | 
 | `outputFile` | `RegularFileProperty` | 入力とは異なる、必須の JSON 宛先 | 
 | `htmlOutputFile` | `RegularFileProperty` | 入力および JSON 出力とは異なる、オプションのスタンドアロン HTML レビュー レポート | 
 | `mappingFile` | `RegularFileProperty` | オプションのフィンガープリント バインドされたターゲット テーブル/列/型マッピング YAML | 
 | `mappingTemplateFile` | `RegularFileProperty` | Oracle タイプの提案を含む、オプションの完全な編集可能なマッピング スケルトン | 
 | `ddlOutputFile` | `RegularFileProperty` | オプションのレビュー専用 Oracle `CREATE TABLE` プレビュー。 `mappingFile`が必要です | 
 | `failOnBlockers` | `Property<Boolean>` | デフォルトは `true` です。レポートはブロッカーで失敗する前に作成されます | 
 | `scanData` | `Property<Boolean>` | デフォルトは `false` です。有効にするとローカルのスカラー値をスキャンします | 

タスクは常に失敗ポリシーを再実行します。 `failOnBlockers = false` はインベントリ収集をサポートしますが、レポートからブロッカーを削除しません。無効な構成、暗号化された/サポートされていない/破損したファイル、および読み取り/書き込みエラーは引き続き失敗します。以前のレポートは、評価の失敗に関しては変更されていません。失敗した呼び出しを新たな成功レポートとして扱ってはなりません。

## 証拠と報道 {#evidence-and-coverage}

バージョン 1 レポートには、SHA-256 ソース フィンガープリント、明示的なソース製品とターゲット製品、ターゲット バージョン、論理移行方法、カバレッジ フラグ、インベントリ数、および安定したルール ID と構造化オブジェクト ID を含む検出結果が記録されます。複雑または不明なネイティブ型の場合は `BLOCKED` を報告し、それ以外の場合は `REVIEW_REQUIRED` を報告します。どちらのステータスも移行の準備が整っていることを証明するものではありません。

- ローカル テーブル、列、キー、インデックス、および利用可能な関係は、共有 Schema モデルを通じて評価されます。アクセス ネイティブ タイプは、評価スナップショットの `access.sourceType` 列の詳細に保持されます。既存のエクスポートと通常のファイル ローダーは変更されません。
- 型アドバイスには、Boolean、整数、通貨/10 進数、浮動小数点、日付/時刻、短文/長文、GUID、バイナリ、および OLE が含まれます。アドバイスはマッピング候補であり、実行可能な DDL や自動変換計画ではありません。 SQL BOOLEAN アドバイスは 19c/21c と 23ai/26ai で異なります。クライアントサポートはまだ検証が必要です。
- 調査結果には、空の文字列/NULL セマンティクス、AutoNumber 連続性、Access 式、主キーの欠如、インデックス セマンティクス、カスケード キー更新、および命名/引用の決定が含まれます。予約語、正確な識別子のバイト制限、衝突、ターゲット文字セット、および照合順序については、個別のチェックが必要です。
- Access パーサーによって返されるすべての保存済みクエリ タイプ (非表示クエリ、アクション クエリ、パラメータ化クエリなど) がインベントリされます。それぞれの名前、タイプ、フラグが検出結果に保持されます。クエリ SQL は解析、変換、または実行されません。
- リンクされたテーブルはローカル名のみを保持します。存在する場合は、リンクされたデータベースを間接的に開くことを回避するための **すべての関係収集がスキップされます**。 `relationshipsCollected=false` と調査結果がこれを説明しています。カウントがゼロであっても、ソースに関係がないという証拠にはなりません。
- 既定では、行データはスキャンされません (`dataScanned=false`)。空の値、バイト長、数値/日付範囲、重複、孤立、ロード後の調整は未検証のままです。行の値、SQL テキスト、接続文字列、リンクされたファイル パスはレポートに含まれません。
- オプションの `scanData=true` は、バージョン 2 集約プロファイル、必須の NULL ブロッカー、および短いテキストの `access.oracle.observed-empty-string` 結果を出力します。必須列に空の短いテキストを入れるとブロッカーになります。それ以外の場合は警告です。 Long-text/LOB の処理には、マッピングの決定がまだ必要です。レポートに保持される除外されたタイプおよび数値/日付の極値を含む、[データプリフライトカバレッジ](database-migration-assessment.md#optional-data-preflight) を参照してください。
- 同じスキャン チェックでは、宣言されたキーとローカル関係がサポートされていました。ソース重複キー、孤立行、および主キー NULL のブロッカーは、Oracle にも適用されます。制限されたキー予算を超えるテキストキーとチェックは、個別にレビューする必要があります。 [完全性の適用範囲](database-migration-assessment.md#duplicate-keys-and-orphan-rows)を参照してください。
- フォーム、レポート、VBA、およびマクロはインベントリされません。永続的な対象範囲の調査結果には、アプリケーション インベントリとフロントエンド/カットオーバー テストが必要です。

添付ファイルと複数値フィールドには、明示的な抽出と子テーブルまたはバイナリコンテンツのマッピングが必要です。診断ではメタデータにフラグを付けることができます。抽出は実装されていません。暗号化/パスワードのサポートは提供されません。

## Java エントリーポイント {#java-entry-point}

```java
var command = new AssessDatabaseMigrationCommand();
command.setInputFile(new File("input/customer.accdb"));
command.setTargetDatabase("oracle");
command.setTargetVersion("19c");
command.setOutputFile(new File("reports/access-oracle.json"));
command.setHtmlOutputFile(new File("reports/access-oracle.html")); // optional
command.setMappingFile(new File("migration/access-oracle.yaml")); // optional
command.setMappingTemplateFile(new File("reports/access-oracle-template.yaml")); // optional
command.run();
var report = command.getReport();
```

`com.sqlapp.data.db.command.migration.assessment` からコマンドをインポートします。 `getReport()` は各実行の開始時にリセットされ、レポートが書き込まれた後にのみ設定されます。その後ブロッカー ゲートが失敗した場合でも、引き続き利用できます。

以前の `assessAccessOracleMigration` タスクと `AssessAccessOracleMigrationCommand` は、同じ汎用実装の Oracle プリセット互換性エイリアスのままです。

## 導入準備完了の DDL 検証 {#deployment-ready-ddl-verification}

マッピング作業中に、生成されたファイルは最初にそのディレクトリのみで確認できます。

```groovy
tasks.named('verifyDatabaseMigrationDdlPhases') {
    directory = layout.buildDirectory.dir('reports/access-oracle-phases')
}
```

これにより、フィンガープリントや評価レポートを必要とせずにフェーズ ファイルとマニフェストがチェックされます。デプロイメントゲートのみに以下の承認設定を追加します。

レビュー済みのアクセス マッピングの場合、`scanData` を有効にし、フェーズ ディレクトリを生成し、その作成に使用された評価 JSON を保存します。

```groovy
tasks.named('assessDatabaseMigration') {
    scanData = true
    mappingFile = layout.projectDirectory.file('migration/access-oracle.yaml')
    ddlPhaseOutputDirectory = layout.buildDirectory.dir('reports/access-oracle-phases')
}

tasks.named('verifyDatabaseMigrationDdlPhases') {
    directory = layout.buildDirectory.dir('reports/access-oracle-phases')
    assessmentReportFile = layout.buildDirectory.file('reports/access-oracle.json')
    expectedAssessmentReportFingerprint = 'sha256:<approved-assessment-sha256>'
    expectedManifestFingerprint = 'sha256:<approved-manifest-sha256>'
    requireDeploymentReady = true
    verificationReportFile = layout.buildDirectory.file('reports/access-oracle-ddl-verification.json')
}
```

Readiness Gate には、完全なマッピング、解決された Access AutoNumber の選択肢、ブロッカーなし、完了した Access データ スキャン、収集された関係、および両方の承認フィンガープリントが必要です。レビュー済みのセマンティックの違いは証拠に残り、承認された評価のフィンガープリントによって拘束されます。 Oracle に接続したり、生成された DDL を実行したりしません。承認された例外が必要な場合は、個々のゲートに [一般的な DDL 検証リファレンス](database-migration-assessment.md) を使用します。

## 初期アクセスデータロード {#initial-access-data-load}

完全な 1 対 1 マッピングを行うには、既存のバルク移行タスクの初期読み込みジョブを生成します。

マップされたターゲット スキーマとテーブルの名前は、生成された YAML でオプションの `targetTable` プロパティに書き込まれ、列の名前が `columnMappings` に変更されます。

```groovy
tasks.named('generateAccessBulkMigrationJobConfiguration') {
    assessmentReportFile = layout.buildDirectory.file('reports/access-oracle.json')
    schemaFile = layout.buildDirectory.file('schema/access.xml')
    outputFile = layout.buildDirectory.file('reports/access-oracle-load.yaml')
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

YAML を確認し、承認された DDL から Oracle オブジェクトを作成し、個別に構成されたアクセス ソース データ ソースと Oracle ターゲット データ ソースを使用して YAML を `executeBulkMigrationJob.configurationFile` に提供します。生成されたジョブは、再開可能な `INSERT` チャンクを使用し、将来の Oracle 値がシーケンスを使用する場合でも、既存の Access AutoNumber 値を保持し、動作およびフェイルオン不一致のロード後の検証 JSON レポートを有効にします。再開可能なチェックポイントを、キャプチャされたアクセス ソースとレビュー済みのマッピング フィンガープリントにバインドします。 Qualified Access テーブル名はタスク ID に保持され、チェックポイント ID はさらに `jobId` によって名前空間化されます。生成ではジョブは実行されません。提供された Schema XML が存在する場合、評価ソースのフィンガープリントと照合されます。識別子の名前変更は `columnMappings` になり、変換式は `columnConversions` になり、ソース行の読み取り中に適用されるため、検証では変換された値が比較されます。

タイプ参照: [Oracle 19cタイプ](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlqr/Data-Types.html)、[Oracle NULL の動作](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/Nulls.html)、[Oracle 23 SQL BOOLEAN](https://docs.oracle.com/en/database/oracle/oracle-database/23/nfcoa/oracle-database-23c-new-features-guide.pdf)。
