# Gradle プラグイン タスク リファレンス {#gradle-plugin-task-reference}

[タスクガイド](README.md) · [はじめに](getting-started.md) · [カスタムタスクの例](custom-tasks-and-migrations.md)

`com.sqlapp.db` プラグインは、最初のテーブルにタスクを登録します。追加のパブリック タスク タイプは、使用するビルドによって登録できます。タスク名とプロパティ名はユーザー向けの API です。

データのエクスポートと変換は `outputFileType = 'PARQUET'` を受け入れます。 import は `.parquet` を検出します。サポートされているタイプ、制限事項、および実行可能なタスクの定義については、「[Parquet データ ファイル](../data/parquet.md)」を参照してください。 CSV 転送パッケージは別の形式のままであることが確認されました。

「データベース効果」は、タスクの意図された動作を説明します。読み取り専用タスクは引き続き接続を開いてメタデータまたは SELECT ステートメントを実行する可能性があります。変更タスクは DDL または DML を発行でき、目的のターゲットで構成する必要があります。

## `com.sqlapp.db` によって登録されたタスク {#tasks-registered-by-comsqlappdb}

各タスクはこれらのグループのいずれかに属しているため、`gradlew tasks` では目的別にリストされています。 1 つのグループを表示するには、`gradlew tasks --group "sqlapp migration"` を使用します。

 | グループ | タスク | 
|---|---|
 | `sqlapp schema` | `countAllTables`, `exportSchemaXml`, `exportAccessSchemaXml`, `exportSqliteSchemaXml`, `diffSchemaXml`, `generateJavaSchema`, `generateDiffSql`, `diagnoseDdlRisk`, `checkSchemaDrift`, `rehearseDdl`, `generateSql`, `planPartitionMaintenance`, `applyPartitionMaintenance`, `generateHtmlDocs` | 
 | `sqlapp schema transformation` | `firstNormalForm`, `generateNormalizationPlan`, `columnRuleTransform` | 
 | `sqlapp migration` | `migration`, `migrationInsert`, `migrationRepair`, `migrationValidate`, `migrationPlan`, `migrationEnvironmentSnapshot`, `compareMigrationEnvironments`, `verifyMigrationExecutionReport` | 
 | `sqlapp migration assessment` | `assessMigration`, `assessDatabaseMigration`, `assessAccessOracleMigration`, `verifyDatabaseMigrationDdlPhases` | 
 | `sqlapp bulk migration` | `generateAccessBulkMigrationJobConfiguration`, `validateBulkMigrationTarget`, `executeBulkMigrationJob`, `generateBulkMigrationOperationalReport`, `verifyBulkMigrationEvidence`, `verifyBulkMigrationEvidenceReport`, `generateBulkMigrationJobRepairPlanReport`, `executeBulkMigrationJobRepair`, `verifyBulkMigrationJobRepairEvidence`, `verifyBulkMigrationJobRepairFailureEvidence`, `verifyBulkMigrationJobRepairOutcome`, `verifyBulkMigrationJobRepairOutcomeReport` | 
 | `sqlapp migration snapshot` | `generateMigrationSnapshotApprovalReport`, `executeMigrationSnapshot`, `verifyMigrationSnapshotReport`, `verifyMigrationSnapshotFailureReport` | 
 | `sqlapp migration model` | `executeMigrationModels`, `runMigrationPipeline` | 
 | `sqlapp transfer` | `transferDatabase`, `exportTransferFile`, `importTransferFile`, `compareTransferStaging`, `generateLogicMigrationRequest`, `importLogicMigrationResponse` | 
 | `sqlapp legacy migration` | `pliSchemaImport`, `cobolSchemaImport`, `extractCobolCsv`, `generateLegacyMigrationContract`, `generatePliCsvExtractor`, `generateLegacyRdbLoader`, `loadLegacyHierarchy` | 

使用するビルドによって登録されたタスク タイプには、ビルドがグループを設定しない限り、グループがありません。

 | タスク名 | タスククラス | 一次構成 | 結果 | データベース効果 | 
|---|---|---|---|---|
 | `assessDatabaseMigration` | `AssessDatabaseMigrationTask` | 必須 `inputFile`、`targetDatabase`、`targetVersion`、`outputFile`。オプションの `htmlOutputFile`、指紋バインドされた `mappingFile`、生成された `mappingTemplateFile`、レビュー専用の `ddlOutputFile` および `ddlPhaseOutputDirectory`。 `failOnBlockers` のデフォルトは `true` です。 `scanData` のデフォルトは `false` | [データベース移行の評価](database-migration-assessment.md): Oracle 19c/21c/23ai/26ai または SQL Server 2016/2017/2019/2022 へのアクセス。ソース インベントリとターゲット固有の検出結果 (オプションのスタンドアロン HTML を備えた JSON、生成されたマッピング スケルトン、解決されたターゲット マッピング、および結合またはフェーズ分離されたターゲット DDL プレビュー) | オフライン読み取り専用メタデータにアクセスします。オプションのスカラーおよび制限された重複/孤立キーのチェック。リンクされたソースやデータベース接続がない | 
 | `verifyDatabaseMigrationDdlPhases` | `VerifyDatabaseMigrationDdlPhasesTask` | `ddlPhaseOutputDirectory` によって生成された `directory` が必要です。オプションの `assessmentReportFile`、予想される評価/マニフェスト/ソース/マッピング フィンガープリント、ターゲット データベース/バージョン、および `verificationReportFile`; `requireDeploymentReady`、`requireDataScan`、`requireRelationshipsCollected`、`requireApprovedFingerprints`、`failOnAssessmentBlockers`、`failOnIncompleteMapping`、`failOnUnresolvedAutoNumberStrategies`、および `failOnMappingSemanticDifferences` のデフォルトは `false` | 5 つの成果物 ハッシュすべて、正確なマニフェスト メンバーシップ、フェーズ マーカー、および共通の出所を検証します。オプションのゲートは承認された成果物をバインドし、スキャンされたアクセス データ、関係、完全なマッピング、解決された AutoNumber の選択肢を必要とし、ブロッカーはありません。レビュー済みの意味論的な差異は証拠に残り、オプションのゼロ差分ゲートが使用されます。有効なポリシーと評価数を含む 2 JSON 形式の証拠をアトミックに書き込むことができます | ファイルのみ。データベースにアクセスできない | 
 | `generateAccessBulkMigrationJobConfiguration` | `GenerateAccessBulkMigrationJobConfigurationTask` | 必須のマッピングされた `assessmentReportFile`、アクセス `schemaFile` および YAML `outputFile`。オプションの `jobId`、レポート パス、`checkpointDirectory`、`leaseOwnerId`、予想される評価および DDL 検証フィンガープリント、および `ddlVerificationReportFile`。 `chunkSize=10000`、`resume=true`、`verification=true`、`operationalReport=true`、`checkpointMode=DATABASE`、`leaseDurationSeconds=300` | `executeBulkMigrationJob` の初期ロード構成を生成します。オプションの DDL レポート ゲートには、一致する展開準備完了検証が必要です | ファイルのみ。データベースにアクセスできない | 
 | `assessAccessOracleMigration` | `AssessAccessOracleMigrationTask` | `assessDatabaseMigration` と `targetDatabase=oracle` の互換性エイリアスが修正されました。他のプロパティは変更されません | 一般的なタスクと同じレポートおよびブロッカー ポリシー | 同じ読み取り専用動作 | 
 | `assessMigration` | `AssessMigrationTask` | 必須 `schemaFile`、`targetVersion`、`migrationMethod`、`outputFile`。オプションの`targetCharacterSet`、`dataSource`; `scanCharacterData` のデフォルトは `false` です。スキャン タイムアウトのデフォルトは 300 秒です。 `failOnBlockers` のデフォルトは `true` | [Oracle 移行評価](oracle-migration-assessment.md): JSON としてのインベントリ、データベース証拠、レビュー アクション。ブロッカーが失敗する前にレポートを書き込みます | DataSource がない場合はファイルのみ。それ以外の場合は、Oracle メタデータとオプションで文字集合体を読み取ります。 | 
 | `countAllTables` | `CountAllTableTask` | `dataSource`、スキーマ/テーブル フィルター、`outputFormatType` | コンソール/出力の行数 | 読み取り専用 | 
 | `diagnoseDdlRisk` | `DiagnoseDdlRiskTask` | `beforeSchemaFile` と `afterSchemaFile`、または `configFile` のみ。任意の `policyFile`、`reportFile`、`markdownReportFile`、`sarifReportFile`、`sarifBaseDirectory`（既定はルートプロジェクト）、`databaseProduct`、`databaseVersion`、`columnRenameDetection`（既定は `NONE`）、`columnRenamesFile`（`EXPLICIT` のとき）、`failOnSeverity`（既定は `ERROR`）、`failOnIndeterminate`（既定は `false`）、`failOnLiveDataFailure`（既定は `true`）、`liveDataEnabled`、`liveDataQueryTimeoutSeconds`、`dataSource`（`liveDataEnabled` のときのみ）、`sqlFiles` | [DDL リスク診断](ddl-risk-diagnostics.md)：スキーマ差分に対するルール DDL001-DDL006。範囲・判定・finding・抑止を含む JSON、Markdown、[SARIF](ci-sarif.md) のレポート。DDL003-DDL006 の任意の実データ件数検査。ポリシーが失敗するとレポートを書いた後に失敗 | 既定はファイルのみ。`liveDataEnabled` のときは `dataSource` に読み取り専用の件数問合せ | 
 | `checkSchemaDrift` | `CheckSchemaDriftTask` | `expectedSchemaFile` と `actualSchemaFile` または `dataSource`、または `configFile` のみ（接続は常に `dataSource`）。任意の `policyFile`、`reportFile`、`markdownReportFile`、`sarifReportFile`、`sarifBaseDirectory`（既定はルートプロジェクト）、`databaseProduct`、`databaseVersion`、`failOnSeverity`（既定は `ERROR`）、`failOnIndeterminate`（既定は `false`） | [スキーマドリフトの一致検査](schema-drift.md)：テーブル・列・制約・索引・ビュー・シーケンスの欠落・余分・違いに対するルール DRIFT001-DRIFT010。JSON、Markdown、[SARIF](ci-sarif.md) のレポート。ポリシーが失敗するとレポートを書いた後に失敗 | データソース指定時はメタデータのみ読む。データの読み取り・DDL・DML は行わない | 
 | `rehearseDdl` | `RehearseDdlTask` | `beforeSchemaFile`、`afterSchemaFile`、`dataSource` と `rehearsalEnabled = true`。任意の `sqlFiles`、`keepObjects`（`false`）、`failOnIndeterminate`（`false`）、`statementTimeoutSeconds`、`policyFile`、`reportFile`、`markdownReportFile`、`normalizedSchemaFile` | [DDL リハーサル](ddl-rehearsal.md)：空の使い捨てのデータベースに変更前のスキーマを作り、生成した差分 SQL または `sqlFiles` を1文ずつ実行し、結果を変更後のスキーマと比較して、作ったものを削除する。JSON と Markdown のレポート。文が失敗するか結果が一致しない場合はレポートを書いた後で失敗する | リハーサル用のデータベースでだけ DDL を実行する。空でない接続先は拒否し、自分が作っていないオブジェクトは削除しない |
 | `planPartitionMaintenance` | `PlanPartitionMaintenanceTask` | `dataSource`、必須の `policyFile`。任意の `outputFile` と `baseTime`。`runDirectory` の既定は `partition-maintenance/runs`。`failOnProblems` の既定は `true` | [パーティションの保守](partition-maintenance.md)：作成するパーティション、期限切れのパーティション、退避または削除する表、問題を JSON とコンソールのテキストで出力。UNSUPPORTED または VALIDATION_FAILED のポリシーがあるか、退避または削除にエラーがあると、書き出した後に失敗 | 読み取り専用。実行記録を読む | 
 | `applyPartitionMaintenance` | `ApplyPartitionMaintenanceTask` | `dataSource`、必須の `policyFile`。任意の `approvedPlanFile`。`runDirectory` の既定は `partition-maintenance/runs`。`lockTimeout` は `PT3S`、`statementTimeout` は `PT30S`。`allowedExpiryOperations` の既定はなし、`maxClockSkew` は `PT5M`、`allowDefaultRowMove` は `false` | [パーティションの保守](partition-maintenance.md#applying)：表ごとに個別のトランザクションで足りないパーティションを作成し、ポリシーとタスクが許可すれば期限切れのパーティションを切り離し、sqlapp が切り離した表を退避または削除し、実行を記録。すべての表とその期限切れの操作、退避、削除が成功しない限り失敗 | パーティションを作成。切り離し、退避、削除は許可された場合だけ。削除は `RESTRICT` だけ |
 | `migration` | `MigrationTask` | 共有 `migration` 拡張子 | 保留中のバージョンの SQL を適用します | ターゲットを変異させます | 
 | `migrationValidate` | `MigrationValidateTask` | 共有 `migration` 拡張子。既存の`sqlDirectory` | チェックは SQL チェックサムを記録しました。未検証のレガシーエントリをレポートします | 履歴のみを読み取ります。いいえ DDL/DML | 
 | `migrationPlan` | `MigrationPlanTask` | 共有 `migration` 拡張子。既存の `sqlDirectory`;オプションの`outputFile`および`dryRunOutputFile`; `failOnBlockers` のデフォルトは `false` | 保留中のバージョンと既知のブロッカーをリストします。オプションでバージョン付き JSON/レビュー SQL を書き込み、CI ゲートとして失敗します | 履歴とSQLファイルのみを読み取ります | 
 | `migrationEnvironmentSnapshot` | `MigrationEnvironmentSnapshotTask` | 共有 `migration` 拡張子。 `environmentId` および `outputFile` が必要です | バージョン管理され再現可能な移行状態のフィンガープリントされたスナップショットを書き込みます | 移行履歴のみを読み取ります | 
 | `compareMigrationEnvironments` | `CompareMigrationEnvironmentsTask` | 少なくとも 2 つの `snapshotFiles`。オプションの`baselineEnvironmentId`、`outputFile`; `failOnDifferences` のデフォルトは `false` | データベースの製品/バージョンと移行状態を比較します。オプションで CI ゲートとして失敗します | ファイルのみ。データベースにアクセスできない | 
 | `verifyMigrationExecutionReport` | `VerifyMigrationExecutionReportTask` | `reportFile`;オプションのレポート、プラン、データベース接続フィンガープリントと `maxReportAgeSeconds`。 `requireSuccessful` および `requireAllSelectedCommitted` のデフォルトは `false` | レポートの整合性、最新性、承認された計画/ターゲットのアイデンティティ、およびオプションの完了ポリシーを検証します。 | ファイルのみ。データベースにアクセスできない | 
 | `migrationInsert` | `MigrationInsertTask` | 共有 `migration` 拡張子 | 移行履歴の状態を挿入します | 履歴テーブルを変更します | 
 | `migrationRepair` | `MigrationRepairTask` | 共有 `migration` 拡張子 | 移行履歴の状態を修復します | 履歴テーブルを変更します | 
 | `generateBulkMigrationOperationalReport` | `GenerateBulkMigrationOperationalReportTask` | `plan`、`status`、オプションのメンテナンス/進行状況、`targetFile` | JSON運用レポート | タスクによるデータベースアクセスなし | 
 | `generateBulkMigrationJobRepairPlanReport` | `GenerateBulkMigrationJobRepairPlanReportTask` | `plan`, `targetFile` | JSON レビュー 成果物 | タスクによるデータベースアクセスなし | 
 | `executeBulkMigrationJobRepair` | `ExecuteBulkMigrationJobRepairTask` | `configurationFile`、`approvedRepairPlanFile`、ソース データ ソースとターゲット データ ソース。オプションの承認済みプラン SHA-256、年齢ゲートとバイトサイズ ゲート、および証拠ファイルのバイトサイズ ゲート。構成、評価、DDL 検証、および新規ターゲット検証承認ゲート。簡潔な `repairReportDirectory` または個別の実行、失敗、修復後の検証および結果ファイル | 承認された修復結果、オプションのリプレイ回数または失敗 JSON、検証 JSON、および成果物の出所を含む統合された結果 | 書き込み前に承認とデータを再検証し、修復されたデータを検証して、統合された結果を公開できます | 
 | `executeBulkMigrationJob` | `ExecuteBulkMigrationJobTask` | `plan` または `configurationFile` のいずれか。ターゲット `dataSource`;宣言的ジョブのソース データ ソース。オプションの構成、評価、DDL 検証、および新規ターゲット検証承認ゲート。オプションの`executionReportFile`、`executionFailureReportFile`、`maxExecutionReportFileSizeBytes` | 移行、チェックポイント、相互に異なる成功/失敗実行レポート、および成果物の出所を含むオプションの検証/運用レポート | ターゲットを変異させます | 
 | `exportTransferFile` | `ExportTransferFileTask` | 必須の共有転送 `configurationFile`;ソース`dataSource`; FILE CSV/TSV/JSONL 設定、オプションの名前マッピング、および YAML の出力ディレクトリ | 正規ソース Schema、元のデータ フィールド、オプションでキャプチャ/固定された名前マッピング、実際のカウント、バイト フィンガープリント、および最終マニフェストを含む独自のパッケージ。常に実行され、キャッシュは無効になります | 1つの読み取り専用スナップショットトランザクション（SERIALIZABLE、またはスナップショット分離のREPEATABLE READ）で移行元を読み取る。移行先へのアクセスなし |
 | `transferDatabase` | `TransferDatabaseTask` | 共有 `configurationFile`、`sourceDataSource`、ターゲット `dataSource`。既定では `allowExecution=false`、実行には `expectedConfigurationFingerprint` が必要です。 `workspaceDirectory` のデフォルトは `build/sqlapp-transfer/direct` | キャプチャされた準備、`transfer-review.json`、オプションの `transfer-result.json`。常に実行され、キャッシュは無効になります | 既定ではレビューのみ。 JDBC の実行では、要求された欠落テーブル、INSERT が作成され、必要に応じて検証されます。キーレステーブルは、マルチセット検証を備えた再開不可能なフルスキャン INSERT を使用します。 `CREATE_MISSING_WITH_IDENTITY` は、オプションでターゲット専用の PK を新しいキーレス テーブルに追加します。 `SCHEMA_ONLY` は欠落しているテーブル定義を作成します。オプションの `APPLY_DIFFERENCES` は、選択されている既存のテーブルを変更します。データに影響を与える SQL には、さらに YAML `allowDestructiveSchemaChanges=true` が必要です。 [ガイド](direct-transfer.md) | 
 | `compareTransferStaging` | `CompareTransferStagingTask` | 未確認の段階的交換から必要な `resultFile`、兄弟レビューおよび計画ファイル、およびターゲット `dataSource`。オプションの `failOnDifference` (デフォルトは `false`); `workspaceDirectory` のデフォルトは `build/sqlapp-transfer/compare` | `staging-comparison.json` を新しい実行フォルダーに分離します。常に実行され、キャッシュは無効になります | 現在のターゲットとステージングを 1 つのスナップショットで読み取ります。歴史的な結果は依然として不確実である。 [ガイド](direct-transfer.md#compare-retained-staging-with-gradle) | 
 | `generateLogicMigrationRequest` | `GenerateLogicMigrationRequestTask` | 必須の `sourceSchemaFile` (Oracle Schema XML)、`targetSchemaFile` (PostgreSQL Schema XML)、および存在してはいけない新しい `workDir` | [AI によるデータベース ロジックの移行](../development/ai-database-logic-migration.md): マニフェスト、命令、メタデータのみの XML およびテーブル対応を含む `request/`、さらに `request-state.json`。常に実行され、キャッシュは無効になります | ファイルのみ。データベースまたは AI 接続はありません。入力は変更されません | 
 | `importLogicMigrationResponse` | `ImportLogicMigrationResponseTask` | `response/` のコンバータ出力を使用して `generateLogicMigrationRequest` によって書き込まれた必須の `workDir` | [AI によるデータベース ロジックの移行](../development/ai-database-logic-migration.md): 応答の凍結コピーを含む新しい `import/`、`import.json` 証拠、`target-with-logic.xml`、および再生成された `logic.sql`。既存の `import/` の上書きを拒否します。常に実行され、キャッシュは無効になります | ファイルのみ。データベースまたは AI 接続はありません。候補が受け入れられるとき、ターゲットのDialectモジュールはクラスパス上に存在する必要があります | 
 | `importTransferFile` | `ImportTransferFileTask` | 必須 `manifestFile`、`expectedManifestFingerprint`、ターゲット `dataSource`。明示的な `allowExecution=true` (デフォルト false); `workspaceDirectory` のデフォルトは `build/sqlapp-transfer/import` | キャプチャされたパッケージと固定された名前のマッピング、オプションの欠落テーブル/ターゲットのみの PK DDL、マップされた INSERT チャンク、既定の検証および `import-result.json`。常に実行され、キャッシュは無効になります | ジョブごとに不足している通常のテーブルを作成し、空のターゲットに挿入する可能性があります。ソースへのアクセスはありません。 [限界](file-transfer.md)を参照 | 
 | `validateBulkMigrationTarget` | `ValidateBulkMigrationTargetTask` | 必須の `configurationFile`、ソース `sourceDataSource`、ターゲット `dataSource`。オプションの `expectedConfigurationFingerprint`、`assessmentReportFile`、`ddlVerificationReportFile`、`targetEnvironmentId` および JSON `reportFile` | 実行と同じ宣言的プランを解決し、指定された承認成果物を検証し、行を移行せずにターゲット テーブル、マップされた列、非 null 一意キー、および `requireEmptyTarget` を検証します。 | ソース構成コンテキストとライブターゲットメタデータ/データを読み取ります。オプションで、ターゲット データベース ID を使用してアトミック検証証拠を書き込みます。データベースの突然変異はありません | 
 | `verifyBulkMigrationEvidence` | `VerifyBulkMigrationEvidenceTask` | 必要な運用および検証レポート。オプションの構成、評価、DDL 検証およびターゲット検証ファイル、`expectedTargetEnvironmentId` および JSON `outputFile`。完了、データ一致、来歴ポリシーのデフォルトは `true` | マッチング計画、来歴、ターゲット環境、成功、データの同等性、提供された成果物のフィンガープリントを検証します。オプションで、1 形式の監査成果物を書き込みます | ファイルのみ。データベースにアクセスできない | 
 | `verifyBulkMigrationEvidenceReport` | `VerifyBulkMigrationEvidenceReportTask` | 必要な証拠、運用および検証レポート ファイル。オプションの元の構成、評価、DDL 検証およびターゲット検証ファイル、予想されるターゲット環境、承認された証拠、計画および構成のフィンガープリント、および `maxEvidenceAgeSeconds` | 保存された監査成果物を、正確なソース レポート、オプションのオリジナル 成果物、承認された ID および鮮度ポリシーに対して再検証します。 | ファイルのみ。データベースにアクセスできない | 
 | `verifyBulkMigrationJobRepairEvidence` | `VerifyBulkMigrationJobRepairEvidenceTask` | 承認された修理計画と、`repairReportDirectory` または修理の実行と修理後の検証レポート ファイルが必要です。オプションの承認済み計画ファイル SHA/最大経過期間、実行レポート、修復後の検証、移行計画、修復計画、構成フィンガープリント、および `maxEvidenceAgeSeconds` | 承認された計画 SHA、タスクの順序、修復の実行、成功した修復後の比較、出所と最新性を検証します。 | ファイルのみ。データベースにアクセスできない | 
 | `verifyBulkMigrationJobRepairFailureEvidence` | `VerifyBulkMigrationJobRepairFailureEvidenceTask` | 承認された修理計画と、`repairReportDirectory` または修理失敗レポート ファイルが必要です。オプションの承認済み計画ファイル SHA/最大経過期間、修復後の検証、障害レポートおよび検証後レポートのフィンガープリント、移行計画、修復計画および構成のフィンガープリント、および `maxEvidenceAgeSeconds` | 承認された計画 SHA、完了したタスクのプレフィックス、失敗したタスクまたは検証後の不一致、来歴と最新性を検証します。 | ファイルのみ。データベースにアクセスできない | 
 | `verifyBulkMigrationJobRepairOutcome` | `VerifyBulkMigrationJobRepairOutcomeTask` | 承認された修理計画が必要です。オプションの `repairReportDirectory` または従来の成功、失敗、修復後の検証および結果ファイルに加えて、予想される承認済み計画/証拠のフィンガープリント、承認/証拠の年齢制限、身元確認、および `expectedStatus` | 有効な障害の証拠が存在する場合は選択し、そうでない場合は実行の成功と修復後の検証を検証します。 `SUCCEEDED`、`EXECUTION_FAILED`、または `VERIFICATION_FAILED` をレポートし、1 つの制限された結果の概要をアトミックに書き込み、予想される状態を CI ゲートとして強制できます。 | ファイルのみ。データベースにアクセスできない | 
 | `verifyBulkMigrationJobRepairOutcomeReport` | `VerifyBulkMigrationJobRepairOutcomeReportTask` | 承認された修理計画と `repairReportDirectory` または保存された結果/ソース証拠パスが必要です。オプションの予想承認済み計画/結果 SHA/ステータス、承認/証拠の年齢制限、計画と構成の ID | 厳格な結果選択を再実行し、保存されたすべてのフィールドを、時間的順序や鮮度を含めて信頼できるレポートにバインドします。 | ファイルのみ。データベースにアクセスできない | 
 | `generateMigrationSnapshotApprovalReport` | `GenerateMigrationSnapshotApprovalReportTask` | `configurationFile`, `targetFile` | 承認 JSON | データベースアクセスなし | 
 | `executeMigrationSnapshot` | `ExecuteMigrationSnapshotTask` | `configurationFile`、ソース データ ソースとターゲット データ ソース | アトミック SCD2 スナップショットとオプションのレポート | ターゲットを変異させます | 
 | `verifyMigrationSnapshotReport` | `VerifyMigrationSnapshotReportTask` | `reportFile`、`approvalFile`、オプションの`configurationFile` | オフライン検証 | データベースアクセスなし | 
 | `verifyMigrationSnapshotFailureReport` | `VerifyMigrationSnapshotFailureReportTask` | `reportFile`、`approvalFile`、オプションの`configurationFile` | オフライン障害成果物検証 | データベースアクセスなし | 
 | `executeMigrationModels` | `ExecuteMigrationModelsTask` | `configurationFile` およびDuckDB、ClickHouse、PostgreSQLの `dataSource`。オプションの`stateFile`、`modifiedOnly`、`unitTestsEnabled`、`testOnly`、`dataTestsEnabled`、`fullRefresh`、`strictReferences`、`targetMappingFile`、`replacement`、`lockTimeout`、`rebuildStructure`、`stepClasspath` | 単体テストが行われ、依存関係が順序付けされたテーブルとビューがデータ テストによってチェックされます。オプションの状態成果物 | 接続されたエンジンを変更します。 [移行モデル](migration-models.md)を参照 |
 | `runMigrationPipeline` | `RunMigrationPipelineTask` | パイプライン `configurationFile`、エンジン `dataSource`、ロード ジョブ付き `sourceDataSource`、`targetDataSource`。実行する `expectedConfigurationFingerprint` および `allowExecution`。任意の `resumeRun`、`previewLoad`、`strictReferences`、`replacement`、`lockTimeout`、`rebuildStructure`、`stepClasspath` | レビュー: 承認するフィンガープリント。実行: ロードされたエンジン、構築されたモデル、公開されたテーブル、実行ごとのレポート | デフォルトでのみレビューします。実行するとエンジンとターゲットが変化します。 [移行モデル](migration-models.md#one-job-runmigrationpipeline)を参照 |
 | `exportSchemaXml` | `ExportSchemaXmlTask` | `dataSource`、`outputDirectory`、オプションのターゲットとフィルター | Schema XML | ベンダー メタデータ アクセスに副作用がある場合を除き、読み取り専用 | 
 | `exportAccessSchemaXml` | `ExportAccessSchemaXmlTask` | `inputFile`, `outputFile` | Schema XML | アクセスファイルの読み取り | 
 | `exportSqliteSchemaXml` | `ExportSqliteSchemaXmlTask` | `inputFile`, `outputFile` | Schema XML | SQLite ファイルを読み取ります | 
 | `diffSchemaXml` | `DiffSchemaXmlTask` | `originalFile`, `targetFile`。任意で `columnRenameDetection` と `columnRenamesFile`（[列の rename の宣言](column-renames.md)） | ログに記録されたスキーマの相違点 | データベースアクセスなし | 
 | `generateJavaSchema` | `GenerateJavaSchemaTask` | `classNames`。任意で `baselineFile`、`managedScopeFile`、`supplementFiles`、`dropsFile`、`columnRenamesFile`（[JavaによるSchema宣言](java-schema.md)） | `build/java-schema` のSchema XML、変更SQL、管理範囲、レポート | データベースアクセスなし | 
 | `generateDiffSql` | `GenerateDiffSqlTask` | `originalFile`、`targetFile`、SQL 出力プロパティ、`withVersionDown`。任意で `columnRenameDetection` と `columnRenamesFile`（[列の rename の宣言](column-renames.md)） | バージョンの違い SQL またはコンソール SQL | データベースアクセスなし | 
 | `generateSql` | `GenerateSqlTask` | `targetFile`、SQL のタイプ/オプションと出力プロパティ | 生成された SQL ファイルまたはコンソール SQL | データベースアクセスなし | 
 | `generateHtmlDocs` | `GenerateHtmlDocsTask` | `targetFile`、`outputDirectory`、オプションの辞書/ビューポイント/外部キー | HTML および ER の図 | データベースアクセスなし | 
 | `firstNormalForm` | `FirstNormalFormTask` | `targetFile`、`outputDirectory`、正規化オプション | 変換された Schema XML とオプションのマッピング | データベースアクセスなし | 
 | `generateNormalizationPlan` | `GenerateNormalizationPlanTask` | `targetFile`、`outputDirectory`、オプションのマッピングおよび分析しきい値 | YAML プランとオプションのプレビュー Schema XML | データベースアクセスなし | 
 | `columnRuleTransform` | `ColumnRuleTransformTask` | `targetFile`, `rulesFile`, `outputDirectory` | 変換された Schema XML とオプションのマッピング | データベースアクセスなし | 
 | `pliSchemaImport` | `PliSchemaImportTask` | `configurationFile`, `targetFile`, `outputDirectory` | Schema XML およびオプションの移行マッピング | データベースアクセスなし | 
 | `cobolSchemaImport` | `CobolSchemaImportTask` | `configurationFile`, `targetFile`, `outputDirectory` | Schema XML およびストレージ レイアウトを使用したオプションの移行マッピング | データベースアクセスなし | 
 | `extractCobolCsv` | `ExtractCobolCsvTask` | `contractFile`, `configurationFile`, `dataFile`, `outputDirectory` | ホスト データセットから読み取られたコントラクト CSV ファイル | データベースへのアクセスはありません。 CSV ファイルを上書きします | 
 | `generateLegacyMigrationContract` | `GenerateLegacyMigrationContractTask` | `mappingFile`, `outputDirectory` | 抽出・ロード契約 | データベースアクセスなし | 
 | `generatePliCsvExtractor` | `GeneratePliCsvExtractorTask` | `contractFile`, `outputDirectory` | PL/I CSV 抽出成果物 | データベースアクセスなし | 
 | `generateLegacyRdbLoader` | `GenerateLegacyRdbLoaderTask` | `contractFile`、`schemaFile`、`outputDirectory`、データベース ID/オプション | ロードプランとオプションのランナーテンプレート | データベースアクセスなし | 
 | `loadLegacyHierarchy` | `LoadLegacyHierarchyTask` | `loadPlanFile`, `schemaFile`, `dataSource` | 階層ロード計画を実行します | ターゲットを変異させます | 

固定登録の信頼できる情報源は [`DbPlugin`](../../sqlapp-gradle-plugin/src/main/java/com/sqlapp/gradle/plugins/DbPlugin.java) です。

## 共有タスクのプロパティ {#shared-task-properties}

すべてのコマンドベースのタスクは、`AbstractTask` から次のプロパティを継承します。

 | プロパティ | Gradle型 | 目的 | 
|---|---|---|
 | `runtimeClasspath` | `ConfigurableFileCollection` | Dialect、JDBC ドライバー、およびその他のランタイム実装クラス | 
 | `debug` | `Property<Boolean>` | サポートされている場合はコマンド/タスクの診断出力を有効にします | 
 | `parameters` | `MapProperty<String, Object>` | コマンドコンテキストパラメータとプレースホルダ | 
 | `consoleOutputLevel` | `Property<String>` | コマンドコンソールの出力レベル | 

Java プラグインの解決可能な `runtimeClasspath` が存在する場合は、自動的に追加されます。カスタム構成は、Java プラグインを使用しないビルドに明示的に追加できます。

## データベース接続プロパティ {#database-connection-properties}

`DataSourceTaskProperty` を実装するタスクは `dataSource { ... }` を公開します。宣言的なバルク タスクとスナップショット タスクは、さらに別の `sourceDataSource { ... }` を公開する場合があります。

 | プロパティ | Gradle型 | 目的/デフォルト | 
|---|---|---|
 | `jdbcUrl` | `Property<String>` | JDBC接続 URL | 
 | `driverClassName` | `Property<String>` | オプションの明示的な JDBC ドライバー クラス | 
 | `username`, `password` | `Property<String>` | 資格情報 | 
 | `catalog`, `schema` | `Property<String>` | オプションの既定のカタログ/スキーマ | 
 | `properties` | `ConfigurableFileCollection` | Hikari 互換の設定ファイル | 
 | `maximumPoolSize` | `Property<Integer>` | 拡張機能のフォールバックは 5 です | 
 | `minimumIdle` | `Property<Integer>` | 拡張機能のフォールバックは 0 です | 
 | `autoCommit` | `Property<Boolean>` | オプションの接続設定 | 
 | `connectionTimeout`, `validationTimeout`, `idleTimeout`, `maxLifetime` | `Property<Long>` | オプションのHikariタイミング設定 | 

明示的な拡張値は、構成ファイルの値の後に適用されます。認証情報はコミットされたビルド ファイルの外に保管してください。

### ファイルからデータソースを構成する {#configure-a-data-source-from-a-file}

`dataSource` 内で `properties(...)` メソッドを使用して、1 つ以上の接続ファイルをロードします。

```groovy
tasks.named('exportSchemaXml') {
    dataSource {
        properties file('src/main/config/local/dataSource.properties')
    }
    dumpRows = false
    outputDirectory = layout.buildDirectory.dir('schema')
}
```

対応する Java プロパティ ファイルには、Hikari プロパティ名を含めることができます。

```properties
driverClassName=org.postgresql.Driver
jdbcUrl=jdbc:postgresql://localhost:5432/app
username=app_user
password=local_password
maximumPoolSize=2
minimumIdle=0
```

ローダーは、`.properties`、Java プロパティ `.xml`、`.json`、`.yaml`、および `.yml` を認識します。複数のファイルを指定できます。それらのマップは処理された順序でマージされます。 `dataSource` ブロックで直接割り当てられた値は、ファイルが読み込まれた後に適用されるため、値は上書きされます。

```groovy
dataSource {
    properties file('src/main/config/common/dataSource.yaml')
    properties file('src/main/config/local/dataSource.properties')
    username = providers.environmentVariable('SQLAPP_DB_USER')
    password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
}
```

同じフォームは、`ExportDataTask`、`ImportDataTask`、`SqlExecuteTask` などのカスタム タスクでも使用されます。関連する例では、パスを `gradle.properties` に保存し、それを再利用します。

```properties
dataSourceProperties=./src/main/config/local/dataSource.properties
```

```groovy
dataSource {
    properties "${dataSourceProperties}"
}
```

パス、ディレクトリ、サポートされていない拡張子、または読み取り不可能なファイルがあると、そのファイルを指定するメッセージが表示されてタスクが停止するようになりました。以前のバージョンでは、不足しているファイルをサイレントにスキップしていました。パーサー エラーはファイルの内容をエコーしません。 HikariCP が知らない設定名は引き続きスキップされますが、ビルド警告として報告されるようになりました。

デスクトップ アプリケーションは同じファイルを同じルール (sqlapp コマンドで共有 `DataSourceConfigFiles`) で読み取るため、GUI 接続フォームにロードされた接続は Gradle でも同じように動作します。 GUI は、新しい接続ファイルを YAML として保存します。

```yaml
# src/main/config/sqlserver/dataSource.yaml
driverClassName: com.microsoft.sqlserver.jdbc.SQLServerDriver
jdbcUrl: jdbc:sqlserver://localhost;databaseName=master;encrypt=true
username: sa
passwordEnv: SQLSERVER_PASSWORD
```

#### パスワードの入力 {#supplying-the-password}

適合するものを使用してください。後のオプションは前のオプションをオーバーライドします。

 | 方法 | 例 | 注意事項 | 
|---|---|---|
 | ファイル内 | `password: secret` | 最も単純です。そのようなファイルをバージョン管理の対象から外してください | 
 | 2番目のファイル | `properties file('config/sqlserver.yaml'), file("${System.getProperty('user.home')}/.sqlapp/sqlserver-secret.yaml")` | 後のファイルは前のキーをオーバーライドするため、共有ファイルはパスワードを省略できます | 
 | ファイル内で指定された環境変数 | `passwordEnv: SQLSERVER_PASSWORD` | タスクの実行時に読み取ります。変数が設定されていないとタスクが停止します | 
 | ビルドで指定された環境変数 | `passwordEnv = 'SQLSERVER_PASSWORD'` | 上記と同様、`dataSource`ブロックに設定 | 
 | 明示的な値 | `password = providers.environmentVariable('SQLSERVER_PASSWORD')` | 常に勝ちます | 

`dataSource.<name>` および `dataSourceProperties.<name>` キー (または YAML/JSON のネストされた `dataSourceProperties:` マップ) は、JDBC ドライバー プロパティ (たとえば、`dataSource.cachePrepStmts=true`) になります。

## Schema とテーブルの選択 {#schema-and-table-selection}

データベースおよび SQL 生成タスクは、次のリスト プロパティを再利用します。

 | プロパティ | Gradle型 | 目的 | 
|---|---|---|
 | `includeSchemas` | `ListProperty<String>` | 一致するスキーマを含める | 
 | `excludeSchemas` | `ListProperty<String>` | 一致するスキーマを除外する | 
 | `includeTables` | `ListProperty<String>` | 一致するテーブルを含める | 
 | `excludeTables` | `ListProperty<String>` | 一致するテーブルを除外する | 
 | `includeObjects` | `ListProperty<String>` | サポートされている場合は、一致する非テーブル オブジェクト ターゲットを含めます | 
 | `excludeObjects` | `ListProperty<String>` | サポートされている場合、一致する非テーブル オブジェクト ターゲットを除外する | 
 | `onlyCurrentCatalog` | `Property<Boolean>` | メタデータ/アクションを現在のカタログに制限する | 
 | `onlyCurrentSchema` | `Property<Boolean>` | メタデータ/アクションを現在のスキーマに制限する | 

空のインクルード リストは通常、「インクルード制限がない」ことを意味します。その後、所有者のコマンドによって除外が適用されます。正確な名前の一致と修飾ルールはデータベース/オブジェクト固有のままです。

`exportSchemaXml` の場合、`target` はメタデータリーダーと XML ルート タイプを選択します。共通値、単数出力とコレクション出力、およびDialectの制限については、「[メタデータターゲットの選択](schema-sql-and-html.md#choose-the-metadata-target)」を参照してください。

## ファイルとディレクトリのプロパティ {#file-and-directory-properties}

一般的なファイル処理プロパティは次のとおりです。

 | プロパティ | Gradle型 | 目的 | 
|---|---|---|
 | `targetFile` | `RegularFileProperty` | タスクに応じてプライマリ入力またはターゲット Schema XML | 
 | `originalFile` | `RegularFileProperty` | オリジナル/ベースライン Schema XML | 
 | `directory` | `DirectoryProperty` | ディレクトリタスクの入力ディレクトリ | 
 | `includes`, `excludes` | `ListProperty<String>` | `directory` の下の Gradle ファイルツリー パターン | 
 | `outputDirectory` | `DirectoryProperty` | 生成ファイルの保存先 | 
 | `encoding` | `Property<String>` | テキストエンコーディング。生成された SQL は通常、UTF-8 にフォールバックします | 
 | `csvEncoding` | `Property<String>` | CSV 固有のエンコーディング | 
 | `recursive` | `Property<Boolean>` | ファイル変換を再帰的にスキャンするかどうか | 
 | `removeOriginalFile` | `Property<Boolean>` | 変換によりソースファイルが削除されるかどうか | 
 | `fileDirectory` | `DirectoryProperty` | サポートするリソースファイルディレクトリ | 

プロパティの意味は最終的にはタスク クラスによって定義されます。たとえば、`targetFile` は SQL 生成の入力ですが、一部の変換タスクの出力です。

## SQL 生成プロパティ {#sql-generation-properties}

`generateSql` と `generateDiffSql` の共有:

 | プロパティ | 種類 | 現在の動作 | 
|---|---|---|
 | `outputDirectory` | `DirectoryProperty` | これがないと、SQL が標準出力に書き込まれます。 | 
 | `outputAsMultiFiles` | `Property<Boolean>` | `true` にフォールバックします | 
 | `outputFileExtension` | `Property<String>` | SQL ファイル名の接尾辞。現在の実装は `.sql` にフォールバックします | 
 | `lastChangeNumber` | `Property<Object>` | オプションの初期バージョン番号 | 
 | `changeNumberStep` | `Property<Object>` | 10 にフォールバックします | 
 | `numberOfDigits` | `Property<Object>` | 19 にフォールバックします | 
 | `encoding` | `Property<String>` | UTF-8 にフォールバックします | 
 | `schemaOptions` | ネストされたオプション | Schema レベルの DDL の動作 | 
 | `tableOptions` | ネストされたオプション | テーブル/DML の動作 | 

`generateSql` は、`sqlType` とスキーマ/テーブル フィルターをさらに公開します。 `generateDiffSql` はさらに `originalFile` を必要とし、入力として `withVersionDown` を宣言します。単一ファイルの差分出力に関する実装上の制限については、[Schema XML、SQL、および HTML タスク](schema-sql-and-html.md) を参照してください。

## ディレクトリタスクのコマンドラインオプション {#directory-task-command-line-options}

`AbstractDirectoryTask` から派生したクラスは、ビルド スクリプト プロパティに加えて、次の Gradle オプションをサポートします。

```shell
./gradlew <task> --dir path/to/input --include "**/*.csv" --exclude "**/skip-*"
```

`--include` と `--exclude` は繰り返される場合があります。パターンは、`directory` をルートとする Gradle ファイル ツリーによって評価されます。

## 移行の拡張 {#migration-extension}

登録された `migration` タスクは、同じ名前のプロジェクト拡張を読み取ります。

 | プロパティ | 種類 | 目的 | 
|---|---|---|
 | `dataSource` | ネストされた構成 | 移行対象 | 
 | `sqlDirectory` | `DirectoryProperty` | バージョンアップ SQL | 
 | `downSqlDirectory` | `DirectoryProperty` | バージョンダウン SQL | 
 | `setupSqlDirectory` | `DirectoryProperty` | 通常版処理前のSQL | 
 | `finalizeSqlDirectory` | `DirectoryProperty` | 通常バージョン処理後のSQL | 
 | `fileDirectory` | `DirectoryProperty` | 移行によって参照されるファイル SQL/configuration | 
 | `lastChangeNumber` | `Property<String>` | オプションの上限バージョン境界 | 
 | `showVersionOnly` | `Property<Boolean>` | 通常のアプリケーションの代わりに現在のバージョンを表示します | 
 | `withSeriesNumber` | `Property<Boolean>` | シリーズ番号の動作を有効にする | 
 | `placeholders`, `placeholderPrefix`, `placeholderSuffix` | プロパティ | プレースホルダーの処理 | 
 | `changeTable` | ネストされた構成 | 移行履歴テーブルと列の名前 | 
 | `checksumValidation` | `Property<Boolean>` | 既定の`false`。移行中のチェックサムの記録と検証をオプトインします。この設定に関係なく、明示的な `migrationValidate` チェックが行われます。 | 
 | `rejectOutOfOrder` | `Property<Boolean>` | 既定の`false`。最後に完了した移行より下の保留中のバージョンを拒否する | 
 | `rejectNonTransactional` | `Property<Boolean>` | 既定の`false`。非トランザクション実行用に選択された移行ファイルを拒否する | 
 | `requireDownMigration` | `Property<Boolean>` | 既定の`false`。選択した移行ごとに SQL をダウンする必要があります | 
 | `repeatableMigrations` | `Property<Boolean>` | 既定の`false`。バージョン管理された移行後に `R__name.sql` を処理し、チェックサムが変更されたときに再実行します | 
 | `expectedPlanFile` | `RegularFileProperty` | オプションの `migrationPlan` JSON は、`migration` によって選択された実行と一致する必要があります | 
 | `expectedPlanMaxAgeSeconds` | `Property<Long>` | オプションの最大有効期間は `expectedPlanFile` です。省略時は無制限 | 
 | `expectedPlanFingerprint` | `Property<String>` | `expectedPlanFile` と一致するには、オプションの承認済み SHA-256 指紋が必要です | 
 | `lockTimeoutSeconds` | `Property<Integer>` | 移行履歴ロック取得のオプションのタイムアウト | 
 | `executionReportFile` | `RegularFileProperty` | 選択/コミットされたバージョンと障害の詳細を含むオプションの JSON 監査レポート | 
 | `preMigrationSchemaFile` | `RegularFileProperty` | オプションで予想されるライブ Schema XML。 `migration` がドリフトの解消をブロックし、`migrationPlan` がそれを報告します | 

カスタム `MigrationDownTask` および `MigrationSeriesDownTask` インスタンスは、この拡張機能を再利用します。 [カスタムタスクとバージョン管理された移行](custom-tasks-and-migrations.md)を参照してください。

## 固定名のないパブリックタスクタイプ {#public-task-types-without-fixed-names}

これらのタスク クラスは、プラグインの適用後に使用可能になりますが、`DbPlugin` によって固定名で登録されません。

 | タスククラス | 代表的な目的 | データベース効果 | 
|---|---|---|
 | `AvailableFontsTask` | レンダラで使用できるフォントのリストを表示する | なし | 
 | `ConvertDataTask` | サポートされているデータ ファイルを変換する | ファイル出力。設定時に入力が削除される場合があります | 
 | `ConvertGeneratorConfigTask` | ジェネレーター構成フォーマットを変換する | ファイル出力。設定時に入力が削除される場合があります | 
 | `DropObjectsTask` | 選択したオブジェクト/テーブルを削除します | ターゲットを破壊的に変異させる | 
 | `ExportDataTask` | 選択したテーブル行をエクスポートする | 読み取り専用データベース。ファイルを書き込みます | 
 | `GenerateDataConfigTask` | メタデータからデータジェネレーター構成を生成する | 読み取り専用データベース。ファイルを書き込みます | 
 | `GenerateDataTask` | リレーショナル テスト データを生成/ロードします。オプションでサンプルをプレビューする | `preview=true` でない限りターゲットを変更します | 
 | `ImportDataTask` | データファイルをインポートする | ターゲットを変異させます | 
 | `MigrationDownTask` | ダウンマイグレーションを適用する | ターゲットを破壊的に変異させる | 
 | `MigrationSeriesDownTask` | シリーズベースのダウンマイグレーションを適用する | ターゲットを破壊的に変異させる | 
 | `SqlExecuteTask` | SQL テキストまたはファイルを実行する | SQL に依存します。ターゲットを変異させる可能性がある | 
 | `SqlQueryTask` | クエリを実行してフォーマットする | 読み取り専用での使用を目的としています | 
 | `SynchronizeSchemaTask` | ターゲットスキーマを同期する | ターゲットを変異させます | 
 | `TableSqlExecuteTask` | 生成されたテーブル指向のSQLを実行する | ターゲットを変異させます | 
 | `UpdateDictionariesTask` | ドキュメント辞書を生成または更新する | ファイルを書き込みます。設定時にメタデータを読み取る可能性があります | 

プロジェクト固有の名前でタイプを登録します。

```groovy
import com.sqlapp.gradle.plugins.ExportDataTask

tasks.register('exportCustomerData', ExportDataTask) {
    // task properties
}
```

登録だけでは、タスクが `build` に追加されたり、別の sqlapp タスクに依存したりすることはありません。

`GenerateDataTask` は、オプションの `randomSeed` (`Property<Long>`) および `baseTime` (`Property<String>`、ISO ローカル日付/時刻、たとえば `2026-01-02T03:04:00`) をさらに受け入れます。どちらも、デフォルト値のない `@Input` プロパティです。 `countRowsBeforeInsert` (`Property<Boolean>`、`@Input`、従来の `true`) は、正確な合計/パーセント表示を維持します。 `false` に設定すると、カウントのみのソース スキャンをスキップし、代わりに処理された行、経過時間、およびスループットを表示します。構成はオプションであり、Gradle タスクのキャッシュには影響しません。

`preview` (`Property<Boolean>`、`@Input`、慣例 `false`) は、INSERT またはライフサイクル SQL を実行せずに、生成されたサンプル値とランタイム Java タイプを表示します。 `previewLimit` (`Property<Integer>`、`@Input`、従来の `10`) はジェネレーター構成ごとにサンプルを制限しており、プレビュー モードではプラスである必要があります。プレビューは、`countRowsBeforeInsert` に関係なくカウントオンリー スキャンをスキップします。 StartValueSQL および使用されたクエリ/ファイル ルックアップは引き続き実行されます。行モニターとコミットコールバックは実行されません。プレビューには、明示的な NOT NULL/null の不一致、既知の文字長、および正確な DECIMAL/NUMERIC 精度/スケールに関するアドバイス列診断も表示されます。診断ではサンプルが拒否されたり、通常の挿入が変更されたりすることはありません。 [実行可能ファイルのプレビューの例](../examples/generator-preview/preview.init.gradle) および [プレビューの動作と制限](../data/generator-reproducibility.md#preview-generated-values) を参照してください。


`randomSeed` は、加重選択を含む RANDOM ルックアップ選択と、`nextAlphaNumeric` や `nextUUID` などの乱数ヘルパーを制御します。 `baseTime` は、ジェネレーター式では `_baseTime` として公開されます。 [ジェネレーターの検証と再現性](../data/generator-reproducibility.md)を参照してください。


## 安全性とキャッシュ {#safety-and-caching}

コマンドベースのタスク実装は、既定では、Gradle ビルド キャッシュに対して無効になっています。データベースの状態と外部チェックポイント/リース ストアは、対応する Gradle 入力の変更がなくても変更される可能性があります。

変更タスクを実行する前に:

1. 解決されたターゲット URL とスキーマ フィルターを検査します。
2. タスクの入力ファイルとタスクの依存関係を確認します。
3. 生成された SQL、移行計画、または承認成果物 (利用可能な場合) を確認します。
4. 最初に使い捨てデータベースを使用します。
5. 診断と監査に必要なレポートとフィンガープリントを保持します。

`--dry-run` は、Gradle タスクの順序を示します。データベース資格情報の検証、SQL セマンティクスの検査、データベース変更のシミュレーションは行いません。

## ワークフローの詳細なリファレンス {#detailed-workflow-references}

- [Schema XML、SQL、および HTML](schema-sql-and-html.md)
- [カスタムタスクとバージョン管理された移行](custom-tasks-and-migrations.md)
- [正規化とレガシー移行](normalization-and-legacy-migration.md)
- [バルク移行](bulk-migration.md)
- [タイプ-2 スナップショット](snapshot.md)
- [移行レポート](migration-reports.md)
- [実行可能なサンプルプロジェクト](example-project.md)

Transformタスクの既定値は`replacement = 'AUTO'`です。PostgreSQL、Aurora PostgreSQL、
AlloyDBではTRUNCATE、YugabyteDBとCockroachDBではDELETEを使います。対応していない方式を
明示的に指定すると出力変更前に失敗します。
[モデルの実行](migration-models.md#distributed-postgresql-compatible-engines)を参照してください。
