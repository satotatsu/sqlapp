# バルク移行 Gradle タスク {#bulk-migration-gradle-tasks}

[ドキュメント一覧](../README.md)

## このページでは {#on-this-page}

- [宣言的な構成](#declarative-configuration)
- [実行レポート](#execution-reports)
- [ターゲット検証の承認ゲート](#target-validation-approval-gates)
- [導入期間の前に検証する](#validate-before-the-deployment-window)
- [列の型と値の変換](#column-types-and-value-conversions)
- [ジョブ ID とチェックポイントの構成](#job-identity-and-checkpoint-configuration)
- [運用報告書](#operational-reports)
- [移行後の検証](#post-migration-verification)
- [承認された修理を実行する](#execute-an-approved-repair)
- [修理失敗の証拠を確認する](#verify-repair-failure-evidence)
- [統合された修理結果](#unified-repair-outcome)
- [保存された修復結果を確認する](#verify-a-saved-repair-outcome)
- [検証列とリース構成](#verification-columns-and-lease-configuration)


### `executeBulkMigrationJob` {#executebulkmigrationjob}

このタスクは、プログラムでアセンブルされた `BulkMigrationJobPlan` または YAML `configurationFile` をターゲット `dataSource` に対して同期的に実行します。 `plan` および `configurationFile` のいずれかを正確に指定します。宣言型ジョブには `sourceDataSource` も必要です。それらの `schemaFile` は、YAML ファイルに対して相対的に解決されます。データベース リース モードは別のターゲット接続を取得するため、リース トランザクションは移行された行に使用される接続を共有しません。このタスクは外部データベースを変更するため、ビルド キャッシュできません。

SQLiteのコミット時のリースフェンスは、現在の所有者、取得トークン、計画のフィンガープリント、保存された有効期限をUPDATEせずに読み取ります。移行行のトランザクションが既にSQLiteの書き込みロックを保持しているためです。この確認ではリースを延長しません。通常のハートビート更新とチャンク境界での更新は引き続き有効です。SQLiteのチャンクは、次のハートビート更新までに完了する大きさにしてください。更新がブロックされた場合やリースが期限切れ・置換された場合は、所有権の確認を省略せず、チャンクを失敗させます。

```groovy
executeBulkMigrationJob {
    dataSource {
        jdbcUrl = 'jdbc:postgresql://localhost/app'
        username = providers.gradleProperty('dbUser')
        password = providers.gradleProperty('dbPassword')
    }
    plan = assembledBulkMigrationPlan
    leaseConfiguration = BulkMigrationJobLeaseConfiguration.database('worker-1')
}
```



## 宣言的な構成 {#declarative-configuration}

同等の宣言タスクは、独立したソース接続とターゲット接続を使用します。

```groovy
executeBulkMigrationJob {
    configurationFile = file('migration/job.yaml')
    sourceDataSource { jdbcUrl = 'jdbc:postgresql://source/app' }
    dataSource { jdbcUrl = 'jdbc:postgresql://target/app' }
    executionReportFile = layout.buildDirectory.file('reports/migration-execution.json')
    executionFailureReportFile = layout.buildDirectory.file('reports/migration-failure.json')
}
```



## 実行レポート {#execution-reports}

`executionReportFile` は、コミットされた作業の簡潔な結果です。ジョブとプランのフィンガープリント、合計処理行数、すでに完了したタスク数、テーブルごとの前/現在の行とチャンク数が依存関係の順序で記録されます。ファイルは新しい試行の前に削除され、移行実行プログラムが戻った直後、オプションの検証が開始される前にアトミックに書き込まれます。生成されたファイルに明示的なバインドが必要な場合は、`maxExecutionReportFileSizeBytes` を設定します。レポートの公開に失敗すると `BulkMigrationExecutionReportException` が発生し、その移行結果からデータベース作業がすでに完了していることがわかります。 `executionFailureReportFile` は、`FAILED` または `PAUSED`、停止した Access タスク ID (使用可能な場合)、制限付き例外の詳細、および正常に完了した依存関係順序プレフィックスを記録します。成功と失敗では別のファイルが使用されます。有効な新しい実行試行が開始されると、以前の出力は両方とも削除されます。障害レポートのパブリケーション エラーは抑制された例外として添付されるため、元のデータベースまたは一時停止の障害はプライマリのままになります。



## ターゲット検証の承認ゲート {#target-validation-approval-gates}

実行中にレビュー済みのライブ ターゲット チェックを要求するには、その証拠と明示的な鮮度制限を追加します。

```groovy
executeBulkMigrationJob {
    configurationFile = file('migration/job.yaml')
    sourceDataSource { jdbcUrl = 'jdbc:ucanaccess:///data/source.accdb' }
    dataSource { jdbcUrl = 'jdbc:oracle:thin:@//target.example:1521/app' }
    targetValidationReportFile = layout.buildDirectory.file('reports/target-validation.json')
    expectedTargetValidationReportFingerprint = providers.gradleProperty('approvedTargetValidationFingerprint')
    maxTargetValidationAgeSeconds = 3600L
    maxConfigurationFileSizeBytes = 1048576L
    maxSchemaFileSizeBytes = 4194304L
    maxTargetValidationReportFileSizeBytes = 2097152L
    maxApprovalArtifactFileSizeBytes = 8388608L
    targetEnvironmentId = 'production-oracle'
}
```

レポートは、解決された構成フィンガープリント、計画、ジョブ、順序付けされたアクセス タスク ID、および来歴と一致する必要があります。レポート ゲートが有効になっている場合、年齢制限は必須です。レポートのフィンガープリントはオプションのままです。実行では、データベース製品、バージョン、カタログ、スキーマ、およびオプションの環境 ID も比較され、行を書き込む前にライブ ターゲット チェックが繰り返されます。予期される構成またはターゲット レポートのフィンガープリントが指定されると、SHA-256 および解析されたモデルは同じバイト スナップショットから派生します。受け入れられたターゲット レポートのフィンガープリントは、運用および修復の来歴で再利用されるため、承認と証拠生成の間のファイル置換では、異なるコンテンツを承認することはできません。実行によって生成された検証ファイルと不一致修復計画ファイルも、アトミックな書き込み後に読み戻され、モデル チェックが行われます。受け入れられた SHA-256 値は、CI ハンドオフの `ExecuteBulkMigrationJobCommand` から引き続き利用できます。 3 バイト制限はオプションであり、暗黙的なデフォルトはありません。構成すると、サイズ超過の YAML、Schema XML、またはターゲット証拠を解析前に拒否し、境界付き読み取りでは、最初のサイズ チェック後に増大するファイルも検出します。修復を実行すると、同じプロパティが公開されます。 Schema 指紋検証と XML 解析は、同じ境界バイト スナップショットを使用します。

オフラインの `verifyBulkMigrationEvidence` および `verifyBulkMigrationEvidenceReport` タスクは、`maxEvidenceFileSizeBytes`、`maxApprovalArtifactFileSizeBytes`、および `maxTargetValidationReportFileSizeBytes` も受け入れます。運用、検証、保存された証拠、およびターゲット検証 JSON はそれぞれ、1 つの境界バイト スナップショットから解析され、フィンガープリントが取得されます。生成された証拠レポートはアトミックに書き込まれ、受け入れられた SHA-256 がコマンドによって公開される前に読み戻されます。



## 導入期間の前に検証する {#validate-before-the-deployment-window}

導入ウィンドウの前に、同じ計画解決とターゲット チェックを実行します。

```groovy
validateBulkMigrationTarget {
    configurationFile = file('migration/job.yaml')
    sourceDataSource { jdbcUrl = 'jdbc:ucanaccess:///data/source.accdb' }
    dataSource {
        jdbcUrl = 'jdbc:oracle:thin:@//target.example:1521/app'
        username = providers.gradleProperty('dbUser')
        password = providers.gradleProperty('dbPassword')
    }
    expectedConfigurationFingerprint = providers.gradleProperty('approvedJobFingerprint')
    maxConfigurationFileSizeBytes = 1048576L
    maxSchemaFileSizeBytes = 4194304L
    assessmentReportFile = file('migration/assessment.json')
    ddlVerificationReportFile = file('migration/ddl-verification.json')
    maxApprovalArtifactFileSizeBytes = 8388608L
    reportFile = layout.buildDirectory.file('reports/target-validation.json')
    maxTargetValidationReportFileSizeBytes = 2097152L
    targetEnvironmentId = 'production-oracle'
}
```

このタスクは移行書き込みを実行しません。解決された各ターゲット テーブル、マップされた列、非 null 主キーまたは一意キー、およびオプションの `requireEmptyTarget` 初期ロード条件を検証します。コマンドの結果が成功すると、構成フィンガープリント、プラン フィンガープリント、および Access 派生タスク ID が保持されます。承認ファイルと JSON レポートはオプションです。指定された場合、その SHA-256 値は YAML の出所と一致する必要があり、レポートにはアトミック ファイル置換を使用して検証された構成、計画、ジョブ、およびタスクの ID が記録されます。 `targetEnvironmentId` はオプションであり、それ以外の場合は同じデータベース製品、カタログ、スキーマを公開する環境を区別します。ターゲット検証では、実行と同じ制限された構成と Schema スナップショットを使用します。 JSON レポートをアトミックに書き込んだ後、レポートを読み戻し、生成されたモデルと比較し、結果の SHA-256 をコマンド結果に保持します。 `maxTargetValidationReportFileSizeBytes` は、このライトバック検証とその後の実行時の読み取りに適用されます。 `maxApprovalArtifactFileSizeBytes` は、オプションで、評価成果物と DDL 検証成果物の両方に 1 つのストリーミング バイト制限を適用します。 SHA-256 の読み取り中に成果物が制限を超えると、ベリファイアは停止して成果物を拒否します。

```yaml
jobId: nightly-customer-migration
schemaFile: schema.xml
lease:
  mode: DATABASE
  ownerId: migration-worker-1
  durationSeconds: 300
# tableName defaults to SQLAPP_BULK_MIGRATION_JOB_LEASE
report:
  targetFile: reports/migration-status.json
  failurePolicy: FAIL_JOB
verification:
  enabled: true
  chunkSize: 10000
  failOnMismatch: true
  maxReportedMismatches: 1000
  repairPlanOnMismatchFile: reports/repair-plan.json
  isolation: REPEATABLE_READ
  targetFile: reports/verification.json
tasks:
  - id: customers
    table: public.customers
    keysetColumns: [customer_id]
    migrationId: customers-v1
    chunkSize: 10000
    mode: UPSERT
    resume: true
    checkpointMode: DATABASE
    checkpointTableName: SQLAPP_BULK_MIGRATION_CHECKPOINT
    sourceFingerprint: source-schema-v1
    targetFingerprint: target-schema-v1
    keyColumns: [customer_id]
    verificationColumns: [customer_id, customer_name, status]
    duplicateKeyStrategy: LAST
    bulk:
      batchSize: 5000
      keepNulls: true
      tableLock: true
    retry:
      maxRetries: 3
      initialBackoffMillis: 1000
      backoffMultiplier: 2.0
      maxBackoffMillis: 30000
      sqlStates: ['40001']
```



## 列の型と値の変換 {#column-types-and-value-conversions}

タスクは、`columnTypes` を使用して列のコピー タイプを変更し、`columnConversions` を使用してソース値を変換できます。どちらもソース列名をキーにしています。

```yaml
tasks:
  - id: customers
    table: public.customers
    columnTypes:
      status: "VARCHAR(10)"
    columnConversions:
      customer_name: "value == null ? null : value.trim()"
      status: "value == 'A' ? 'ACTIVE' : 'INACTIVE'"
```

列タイプは、`VARCHAR(10)` や `DECIMAL(12,2)` など、オプションの長さとスケールを備えた sqlapp `DataType` です。行は、Schema XML タイプで読み取られ、ターゲット モデル、チェックポイント チャンク ハッシュ、検証および修復にも使用されるコピー タイプに投影されます。コピー タイプで表現できない NULL 以外の値は、NULL になる代わりにジョブを停止します。このタスクはターゲット テーブルを作成または変更しません。それらの定義は別途用意してください。

式は、`value` (この列のソース値)、`column` (ソース列名)、および `row` (すべての未変換ソース値の読み取り専用マップ) を受け取ります。結果は、列のコピー タイプを通じて保存されます。変換はソース行が読み取られる場所に適用されるため、コピー、チェックポイント チャンク ハッシュ、検証、および修復計画はすべて変換された値を使用します。式は決定論的である必要があります。非決定的な結果は検証の不一致として現れます。
計算（生成）された移行元列は、移行先で計算する前提で既定では書き込みません。移行先が通常列の場合は `writeComputedColumns` に移行元の列を指定すると、その値をほかの列と同様にコピー・検証します。

```yaml
    writeComputedColumns: [numeric_code]
```



タスクは `rowFilter` でコピー・検証する行を制限できます。移行元と、マッピング後の列を使用する移行先の両方で、NOT NULLの `column` が `lowerBound` 以上の行を対象にします。境界値は `2026-01-01T00:00:00` や `100` など、その列の型で読み取れるテキストです。フィルターは計画のフィンガープリントに含まれ、`fullScan` や変換・型変更された列とは併用できません。[増分転送](direct-transfer.md#copy-only-the-newer-rows-incremental)がこのフィルターを生成します。

```yaml
    rowFilter: {column: updated_at, lowerBound: "2026-01-01T00:00:00"}
```

主キー、`keysetColumns` および `keyColumns` 列は、再入力も変換もできません。ジョブの解決中に、不明な列、無効な型、空白またはコンパイル不可能な式が失敗します。タイプと式のフィンガープリントは、有効な `sourceFingerprint` (構成された値の後の `columnConversions=sha256:...`) に追加されるため、プランのフィンガープリントと保存されたチェックポイントの一部になります。タイプまたは式を変更すると、`resume` は古い値と新しい値を混在させるのではなく、以前のチェックポイントを拒否します。以前の作業を新しい設定に置き換える必要がある場合は、チェックポイントを意図的にリセットします。式は移行プロセスの権限で実行されます。それらを含むジョブ ファイルをコードとして扱います。

## ジョブ ID とチェックポイントの構成 {#job-identity-and-checkpoint-configuration}

`jobId` はオプションですが、定期的なジョブには安定した明示的な値を使用することをお勧めします。タスク オプションが変更された場合でも、同じ論理ジョブに関連付けられたリース、メンテナンス リカバリ、運用レポートが保持されます。省略した場合、プランは最初の内容から ID を導出します。

修飾されていないテーブル名は、Schema XML 内で一意である場合にのみ受け入れられます。 YAML では実行可能なセレクター コードを安全に表現できないため、`CUSTOM` の重複選択はプログラム的なままになります。ネストされた `bulk` ブロックは、INSERT と UPSERT によって共有されます。ネストされた `retry` ブロックは、完全なトランザクション チャンクの再試行を制御し、一時的な例外、SQLStates、およびベンダー エラー コードを選択する場合があります。

ファイル チェックポイントの場合は、`checkpointMode: FILE` および `checkpointDirectory: checkpoints` を設定します。相対チェックポイント ディレクトリは、YAML の場所から解決されます。ファイル チェックポイントは少なくとも 1 回の再生を提供します。したがって、チャンクの再試行はトランザクションの DATABASE チェックポイントに限定されます。 `CUSTOM` チェックポイント ストアは、引き続きプログラマティック プランでのみ利用可能です。



## 運用報告書 {#operational-reports}

オプションのトップレベル `report` ブロックは、ジョブとタスクの境界で運用中の JSON レポートを更新します。そのパスは、YAML ファイルに対する相対パスです。 `FAIL_JOB` は厳密なレポートを保持します。 `CONTINUE_JOB` は、データ移行を停止せずにレポートの失敗を記録します。



## 移行後の検証 {#post-migration-verification}

オプションの `verification` ブロックは、移行後に、構成された一意のキーセット順序でソースとターゲットを再読み取りし、チャンクごとの合計数と正規化された SHA-256 ハッシュを比較します。 `failOnMismatch: true` は、コミットされた移行とその検証結果を保持した後、タスクに失敗します。 `false` は、実行に失敗することなく、`ExecuteBulkMigrationJobCommand.verificationResult` を通じて不一致を返します。 `targetFile` が設定されている場合、カウントと不一致チャンク ハッシュのみを含む制限された JSON サマリーは、不一致エラーが発生する前にアトミックに置き換えられるため、CI は証拠を保持します。レポートは `BulkMigrationVerificationReportIO.read` で読むことができます。プランのフィンガープリントを受け入れるオーバーロードは、古い成果物を拒否します。 `repairPlanOnMismatchFile` が設定されている場合、不一致により、`failOnMismatch` が評価される前にレビュー専用のジョブ修復計画も書き込まれます。このプランでは、ライブ検証境界、ソース名列マッピング、UPSERT ポリシー、およびソース Schema 依存関係の順序を再利用します。修復は決して実行されません。オペレーターは JSON を確認し、修理実行者を通じて承認されたフィンガープリントを使用する必要があります。


## 承認された修理を実行する {#execute-an-approved-repair}

登録された `executeBulkMigrationJobRepair` タスクは、その最後のステップを実行します。元の YAML を解決し、検証を再実行し、ライブ修復計画を再構築します。また、書き込む前に、レビュー済みの JSON フィンガープリントが一致する必要があります。

```groovy
tasks.named('executeBulkMigrationJobRepair') {
    configurationFile = layout.buildDirectory.file('reports/access-load.yaml')
    approvedRepairPlanFile = layout.buildDirectory.file('reports/access-load-repair-plan.json')
    expectedApprovedRepairPlanFileFingerprint = providers.gradleProperty('approvedRepairPlanFileFingerprint')
    maxApprovedRepairPlanAgeSeconds = 86400L
    maxApprovedRepairPlanFileSizeBytes = 10 * 1024 * 1024L
    maxEvidenceFileSizeBytes = 20 * 1024 * 1024L
    repairReportDirectory = layout.buildDirectory.dir('reports/access-load-repair')
    expectedConfigurationFingerprint = providers.gradleProperty('approvedJobFingerprint')
    assessmentReportFile = layout.buildDirectory.file('reports/migration.json')
    ddlVerificationReportFile = layout.buildDirectory.file('reports/ddl-verification.json')
    targetValidationReportFile = layout.buildDirectory.file('reports/target-validation.json')
    expectedTargetValidationReportFingerprint = providers.gradleProperty('approvedTargetValidationFingerprint')
    maxTargetValidationAgeSeconds = 3600L
    targetEnvironmentId = 'production-oracle'
    sourceDataSource { jdbcUrl = 'jdbc:ucanaccess:///data/source.accdb' }
    dataSource { jdbcUrl = 'jdbc:oracle:thin:@//target.example:1521/app' }
}
```

ソース データ、ターゲット データ、検証境界、マッピング、またはジョブ オプションがレビュー後に変更された場合、再生成されたフィンガープリントは異なり、修復は拒否されます。承認されたチャンクを適用した後、タスクは常に YAML 設定を使用して検証を繰り返し、ソースとターゲットが一致しない限り失敗します。オプションの `repairExecutionReportFile` は、承認された計画ファイルのフィンガープリントとタスクレベルの再生回数を記録します。 `postRepairVerificationReportFile` は、最終的なデータ比較の証拠を保持します。どちらも単純な実行パスの場合はオプションです。 `repairFailureReportFile` もオプションです。修復プリフライトまたはタスクが失敗すると、失敗フェーズとタスク、および完了したタスクのプレフィックスが記録されます。以前の実行で構成された結果ファイルは、再生の直前にクリアされます。結果パスは、相互に、また承認入力ファイルからも区別される必要があります。障害レポート書き込みエラーは、元の修復エラーに付加されます。これは独特の形式であり、正常に実行されたものと間違われることはありません。 `repairOutcomeReportFile` は統合監査オプションです。設定すると、実行タスクは同じ厳密な結果検証機能を実行し、戻る前に `SUCCEEDED`、`EXECUTION_FAILED`、または `VERIFICATION_FAILED` をアトミックにパブリッシュします。 SHA-256 値が制限された結果によって参照される信頼できる証拠であるため、3 つの詳細レポート パスすべてが必要です。障害状態の証拠の公開の失敗は、元の修復例外に添付されます。成功状態のパブリケーション エラーは、修復されたデータと詳細な証拠がすでに書き込まれた後でタスクに失敗します。 `repairReportDirectory` は一般的な簡潔な構成です。そのディレクトリ内で `repair-execution.json`、`repair-failure.json`、`post-repair-verification.json`、および `repair-outcome.json` を提供します。個別に構成されたレポート ファイルは、一致する既定のみをオーバーライドし、通常のケースを複雑にすることなくカスタム CI レイアウトを利用可能な状態に保ちます。通常のファイルとしてすでに存在するパスは、データベースにアクセスする前に拒否されます。ファイルのみの `verifyBulkMigrationJobRepairEvidence` タスクは、承認された計画、実行レポート、および成功した修復後の検証を、どちらのデータベースにも再接続せずに 1 つの監査チェックにバインドできます。

```groovy
verifyBulkMigrationJobRepairEvidence {
    approvedRepairPlanFile = layout.buildDirectory.file('reports/access-load-repair-plan.json')
    expectedApprovedRepairPlanFileFingerprint = providers.gradleProperty('approvedRepairPlanFileFingerprint')
    maxApprovedRepairPlanAgeSeconds = 86400L
    repairReportDirectory = layout.buildDirectory.dir('reports/access-load-repair')
    expectedRepairExecutionReportFingerprint = providers.gradleProperty('approvedRepairExecutionFingerprint')
    expectedPostRepairVerificationReportFingerprint = providers.gradleProperty('approvedPostRepairVerificationFingerprint')
    maxEvidenceAgeSeconds = 86400L
}
```



## 修理失敗の証拠を確認する {#verify-repair-failure-evidence}

失敗した実行は、成功または修復後の検証レポートを必要とせずに、個別にチェックできます。

```groovy
verifyBulkMigrationJobRepairFailureEvidence {
    approvedRepairPlanFile = layout.buildDirectory.file('reports/access-load-repair-plan.json')
    expectedApprovedRepairPlanFileFingerprint = providers.gradleProperty('approvedRepairPlanFileFingerprint')
    maxApprovedRepairPlanAgeSeconds = 86400L
    repairReportDirectory = layout.buildDirectory.dir('reports/access-load-repair')
    expectedPostRepairVerificationReportFingerprint = providers.gradleProperty('approvedFailedVerificationFingerprint')
    maxEvidenceAgeSeconds = 86400
}
```

これにより、承認された計画ファイル SHA、修復計画のフィンガープリント、完了したタスクのプレフィックス、失敗したタスクの位置、オプションで予想されるフィンガープリント、来歴および証拠の年齢がチェックされます。 `POST_VERIFICATION` 障害の場合は、修復中にレポートが構成されたときに、参照された不一致レポートもチェックします。オプションの予期される修復後の検証フィンガープリントは、障害証拠内に保存されている SHA に加えて、外部から供給される 2 番目のピンを提供します。どちらの証拠タスクも、修復の実行で使用される同じ `repairReportDirectory` を受け入れます。個々のレポート ファイルのプロパティは引き続きオーバーライドとして使用できます。



## 統合された修理結果 {#unified-repair-outcome}

共通監査パスの場合、`verifyBulkMigrationJobRepairOutcome` は障害レポートが存在する場合はそれを選択します。それ以外の場合は、実行レポートと修復後の検証レポートを検証します。すべてのチェックを厳密な検証者に委任しながら、`SUCCEEDED`、`EXECUTION_FAILED`、または `VERIFICATION_FAILED` を返します。

```groovy
verifyBulkMigrationJobRepairOutcome {
    approvedRepairPlanFile = layout.buildDirectory.file('reports/access-load-repair-plan.json')
    expectedApprovedRepairPlanFileFingerprint = providers.gradleProperty('approvedRepairPlanFileFingerprint')
    maxApprovedRepairPlanAgeSeconds = 86400L
    repairReportDirectory = layout.buildDirectory.dir('reports/access-load-repair')
    expectedStatus = 'SUCCEEDED'
    maxEvidenceAgeSeconds = 86400
}
```

3 つの従来の結果パスはすべて一緒に構成できます。 Gradle タスクは代替ファイルをオプションのファイル入力として扱うため、成功時に失敗ファイルが意図的に存在しなかったり、実行失敗時に成功ファイルが存在しなかったりしても、結果の選択前に Gradle の入力検証が停止することはありません。実行の失敗は、既存の成功側の成果物を矛盾する証拠として拒否します。検証の失敗は、フィンガープリント、タスクの結果、来歴、およびタイムスタンプによって、利用可能な実行レポートを失敗および不一致レポートにバインドします。対応する証拠ファイルが存在しない場合、予期されたフィンガープリントは満足されたものとして扱われません。 `outcomeReportFile` が設定されている場合、タスクは検証が成功した後、1 つの制限された JSON サマリーをアトミックに書き込みます。選択されたステータス、移行および修復の ID、正確な証拠の SHA-256 フィンガープリント、オプションの障害フェーズとタスク、および共有の出所が記録されます。これにより、CI には 3 つの結果すべてに対して 1 つの安定した成果物が与えられますが、詳細に関しては入力レポートが信頼できるままになります。出力パスは、すべての入力レポートとは異なる必要があります。プロパティを省略すると、ログのみの検証が保持されます。構成すると、検証が開始される前に古い結果ファイルが削除されるため、検証が失敗しても、CI が以前の決定を利用できるようにすることはできません。 `expectedStatus` はオプションです。デプロイメント ゲートの場合は `SUCCEEDED` に設定します。検証された実行または検証後の失敗により、実際の結果レポートが書き込まれ、実際のステータスと予期されたステータスの両方でタスクが失敗します。検証された 3 つの状態がすべて有効な監査結果である場合は、未設定のままにしておきます。無効なステータス値は、既存の結果出力が削除される前に拒否されます。



## 保存された修復結果を確認する {#verify-a-saved-repair-outcome}

保存された概要を後で、または別の CI ステージで使用する場合は、`verifyBulkMigrationJobRepairOutcomeReport` を使用します。

```groovy
verifyBulkMigrationJobRepairOutcomeReport {
    approvedRepairPlanFile = layout.buildDirectory.file('reports/access-load-repair-plan.json')
    expectedApprovedRepairPlanFileFingerprint = providers.gradleProperty('approvedRepairPlanFileFingerprint')
    maxApprovedRepairPlanAgeSeconds = 86400L
    repairReportDirectory = layout.buildDirectory.dir('reports/access-load-repair')
    expectedStatus = 'SUCCEEDED'
    expectedOutcomeReportFingerprint = providers.gradleProperty('approvedRepairOutcomeFingerprint')
    maxEvidenceAgeSeconds = 86400
}
```

検証者は、厳格なソース証拠検証者を通じて結果の選択を再計算し、保存されているすべての ID、ソース SHA、障害参照、および来歴フィールドを比較します。また、将来の結果または期限切れの結果、および選択したソース レポートに先行する結果のタイムスタンプも拒否します。代替ソース パスは、生成タスクと同じオプション ファイルの動作を使用します。どちらの結果タスクも `repairReportDirectory` を受け入れ、修復の実行として同じ 4 つの名前を使用します。個々のファイル プロパティは、選択的なオーバーライドとして引き続き使用できます。すべての修復実行および証拠検証タスクは、`expectedApprovedRepairPlanFileFingerprint` も受け入れます。構成すると、修復の実行または証拠の選択が続行される前に、小文字の `sha256:` 値が正確にレビュー済みの計画ファイルに対してチェックされます。オプションの `maxApprovedRepairPlanAgeSeconds` は、古い承認計画を拒否します。将来の日付の計画は常に拒否されます。オプションの `maxApprovedRepairPlanFileSizeBytes` は、JSON が解析する前に、予想外に大きな承認ファイルを拒否します。デフォルトがないため、共通の構成は変更されません。演算子または CI ポリシーが適切な境界を定義する場所に設定します。オプションの `maxEvidenceFileSizeBytes` は、修復の実行、失敗、修復後の検証、および保存された結果 JSON に同じ制限付き読み取り動作を適用します。また、既定では設定されておらず、すべての修復証拠検証者によって共有されます。修復の実行では、承認された計画 SHA を一度キャプチャし、すべての詳細で統合された結果成果物をそれにバインドします。統合された結果のパブリケーションは、取得された値に対して最新計画ファイルを再チェックします。承認ファイルはバイトとして 1 回読み取られ、その SHA と解析されたモデルの両方がそのスナップショットから取得されます。モデルは、実際のプランの比較のために保持されます。実行、失敗、修復後の検証、保存された結果の証拠は同じ単一スナップショット ルールを使用するため、予想される SHA チェックと JSON 検証では、置き換えられたファイルの異なるバージョンを観察できません。保存された結果の順序付けチェックでは、すでに受け入れられた検証モデルを再度開くのではなく、再利用します。また、修復の実行では、アトミックな書き込みの直後に生成された各証拠ファイルを再度読み取り、モデルが生成されたモデルと等しいことを要求し、受け入れられた SHA を統合結果検証に固定します。証拠検証では、承認タイムスタンプに続く実行タイムスタンプと失敗タイムスタンプが必要です。

評価、DDL、およびターゲット検証承認プロパティは、`executeBulkMigrationJob` と同じ意味を持ちます。提供されると、修復は修復行の読み取りまたは書き込みの前に、フィンガープリント、鮮度、環境 ID、および接続されたデータベース ID を検証します。それらの出所は最終検証レポートに保持されます。各タスク エントリは、順序付けされた比較列と、その数および不一致のチャンク ハッシュを記録します。レポートの最上位の `isolation` フィールドには、選択した JDBC 整合性レベルが記録されます。不一致エントリには、ソースとターゲットの最初/最後のキーセット トークンも含まれます。これらのトークンはビジネス キーの値を公開する可能性があるため、この成果物を移行データとして扱います。タスク エントリは、キーセットとソースの両方の構成フィンガープリントも記録するため、自動化により、異なるキー順序またはコーデックによって作成されたトークンを拒否できます。 `maxReportedMismatches` のデフォルトは 1000 で、タスクごとに保存される不一致の詳細が制限されます。各タスクは依然として、上限のない合計である `mismatchedChunks` を記録します。検証が失敗した場合、運用レポートの最終実行イベントは `JOB_FAILED` に更新されます。これにより、移行によってすでにコミットされたチャンクはロールバックされません。 `isolation` のデフォルトは `DEFAULT` です。 `READ_COMMITTED`、`REPEATABLE_READ`、および `SERIALIZABLE` は、対応する JDBC トランザクション分離を選択します。より強力なレベルでは、各データベースの検証ビューが安定しますが、ソースとターゲット全体に分散されたスナップショットではありません。アトミックなデータベース間の比較が必要な場合、アプリケーションの書き込みは静止します。



## 検証列とリース構成 {#verification-columns-and-lease-configuration}

タスクごとの `verificationColumns` は、値が同一でなければならない列への比較を制限する場合があります。省略した場合、INSERT は書き込み可能な挿入列を検証し、UPSERT はステージング列を検証します。移行によって保持されない非表示列、式列、およびターゲット生成の Identity列は、デフォルトで除外されます。

`FILE` リース モードの場合は、`tableName` を `directory` に置き換えます。相対リース ディレクトリは、ジョブ YAML の場所から解決されます。リース構成は、YAML またはタスクの `leaseConfiguration` プロパティを通じて指定できますが、両方を指定することはできません。

### INSERT トランスポートの選択 {#insert-transport-selection}

INSERT タスクの場合、オプションの `bulk.insertMethod` は `AUTO` (デフォルト)、`NATIVE`、および `JDBC_BATCH` を受け入れます。 AUTO はデータベース プロバイダーを優先し、それ以外の場合は移植可能な JDBC バッチを使用します。 NATIVE にはプロバイダーが必要です。 JDBC_BATCH は、共有プリペアドステートメントエグゼキューターを選択します。現在、UPSERT タスクの明示的なトランスポート選択は、黙って無視されるのではなく拒否されます。既存の一括オプションは、選択したエグゼキュータによって検証されます。選択は計画のフィンガープリントに含まれます。これを省略すると、以前の既定の指紋エンコーディングが保持されます。 Java 呼び出し元は、`BulkOption.builder().insertMethod(...)` と新しいリゾルバー オーバーロードを使用できます。既存の 1 引数の `BulkInsertResolver.resolve` オーバーロードは、以前のプロバイダーに必要な動作を保持します。高レベルの転送定義では、生成されたバルクタスク構成を必要とする代わりに、簡潔な `insertMethod` フィールドが使用されます。
