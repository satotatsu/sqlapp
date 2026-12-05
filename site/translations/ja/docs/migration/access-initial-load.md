# 初期アクセスデータロード {#initial-access-data-load}

[ドキュメント一覧](../README.md) · [移行ワークフロー](README.md)

## このページでは {#on-this-page}

- [ロードする前にターゲットを検証する](#validate-the-target-before-loading)
- [承認された検証証拠を使用して実行する](#execute-with-approved-validation-evidence)
- [ロード後の証拠を検証する](#verify-post-load-evidence)
- [エンドツーエンドのワークフロー](#end-to-end-workflow)
- [導入準備ポリシー](#deployment-readiness-policies)
- [生成されたロード順序と行数のベースライン](#generated-load-order-and-row-count-baselines)
- [ID とターゲット列のオプションのマッピング](#mapping-identity-and-target-column-options)
- [ターゲットタイプの検証と失敗](#target-type-validation-and-failures)


## 初期データロードジョブを生成する {#generate-an-initial-data-load-job}

マップされた評価を確認した後、既存の `executeBulkMigrationJob` タスクの YAML 構成を生成します。

```groovy
tasks.named('generateAccessBulkMigrationJobConfiguration') {
    assessmentReportFile = layout.buildDirectory.file('reports/migration.json')
    schemaFile = layout.buildDirectory.file('schema/access.xml')
    outputFile = layout.buildDirectory.file('reports/access-load.yaml')
}
```

生成されたジョブは、ロード後の行数と順序付けされたチャンク ハッシュの検証をデフォルトで有効にし、不一致がある場合はジョブを失敗させ、ジョブ YAML の横に `<job-name>-verification.json` を書き込みます。その証拠を別の場所に保存するには `verificationReportFile` を設定するか、検証が個別に実行される場合にのみ `verification = false` を設定します。また、タスクとチャンクの進行状況、完了、失敗の詳細を `<job-name>-operations.json` に書き込みます。そのパスを変更するには `operationalReportFile` を設定するか、別の運用レポート リスナーが設定されている場合は `operationalReport = false` を設定します。

生成されたジョブは、再開可能な 10,000 行 `INSERT` チャンクを使用し、ソース Schema XML に基づいて Access AutoNumber 値を保持します。これには、Identity列ではなくターゲット シーケンスとの将来の値を実装するマッピングが含まれます。 `chunkSize`、`resume`、`jobId` はオプションです。 各タスクは、ソースおよびターゲット チェックポイント ID として、評価ソース フィンガープリントと解決されたマッピング フィンガープリントを保持します。 したがって、再開されたジョブは、キャプチャされたアクセス ソースまたはレビュー済みのマッピングが変更された場合に拒否されます。 タスク ID では、修飾された Access テーブル名 (`access:Sales.Customers` など) が使用されるため、操作レポートと検証レポートでは、生成されたシーケンス番号に依存せずに元の Access オブジェクトが識別されます。 永続的な `migrationId` は `<jobId>:<qualified Access table>` として名前空間化されているため、明示的に名前が付けられた異なるジョブは、同じターゲット チェックポイント テーブル内のチェックポイントの進行状況を共有しません。 ターゲット データベースが複数の Access 移行をホストする場合は、安定した一意の `jobId` を設定します。 解決された Access の主キー列は、宣言された順序で各タスクの `keysetColumns` に書き込まれるため、ユーザー構成を追加せずに再開キーを確認できるようになります。 ジェネレーターはまた、ロード可能な非計算 Access 列を `verificationColumns` に書き込みます。 これにより、正確に順序付けされたチャンク ハッシュ比較スコープが YAML で表示されるようになります。非表示列と数式列は、バルク ライターで一貫して除外されます。 `checkpointMode` のデフォルトは `DATABASE` で、各データ チャンクとそのチェックポイントがターゲット接続上でアトミックにコミットされます。 選択したターゲット一括プロバイダーがそのトランザクションに参加できない場合にのみ、`FILE` に設定します。 既定のファイル ディレクトリは `<job-name>-checkpoints` です。 `checkpointDirectory` はこれをオーバーライドできます。 `CUSTOM` は、プログラムによる一括 API を通じてのみ利用可能です。 `leaseOwnerId` を安定したワーカーまたはデプロイメント ランナー ID に設定して、ターゲット データベース リースを追加し、同じジョブとプランの同時実行を拒否します。 オフライン ファイルからは正当な所有者 ID を推測できないため、リースはオプションです。 既定の期間は 300 秒で、`leaseDurationSeconds` で変更できます。ジョブがアクティブな間、エグゼキュータがそれを更新します。 承認制御パイプラインの場合、`expectedAssessmentReportFingerprint` を承認済み評価 JSON の小文字の `sha256:...` 値に設定します。 その後、ジェネレーターはジョブを解析または生成する前に、変更されたレポートを拒否します。 このゲートは、単純な対話型ワークフローではオプションです。 承認済みのDDLを待ってからデータをロードする必要がある場合は、`verifyDatabaseMigrationDdlPhases`が生成した形式2のJSON検証証跡を`ddlVerificationReportFile`に指定してください。 ジェネレーターには、`VERIFIED`、`DEPLOYMENT_READY` ポリシー、正確な評価レポート、ソース、マッピング、ターゲット製品およびターゲット バージョンの出所が必要です。 ゲートは、別の制御されたプロセスによってターゲットをプロビジョニングするワークフローではオプションです。 検証レポート自体が承認された成果物である場合、`expectedDdlVerificationReportFingerprint` を承認された小文字の `sha256:...` 値に設定します。 ジェネレーターは解析する前に完全なファイルをチェックするため、DDL 証拠を置き換えるには新たな承認が必要です。 このオプションには `ddlVerificationReportFile` が必要ですが、単純なワークフローではオプションのままです。 生成された YAML は、評価レポートのフィンガープリントを記録し、DDL ゲートが使用されている場合は、`provenance` の下に DDL 検証レポートのフィンガープリントを記録します。 これらの値により、実行時に承認ゲートを必須にすることなく、レビュー済みの入力を追跡可能になります。 生成された YAML を確認した後、展開自動化は `executeBulkMigrationJob.expectedConfigurationFingerprint` を承認された小文字の `sha256:...` 値に設定できます。 エグゼキュータは、構成ファイル全体を解析してからソース接続を開く前に検証します。 この最終ゲートは、インタラクティブな実行ではオプションです。



## ロードする前にターゲットを検証する {#validate-the-target-before-loading}

ロード ウィンドウの前に、行を移動せずに、ライブ ターゲットに対して正確な YAML を検証します。

```groovy
tasks.named('validateBulkMigrationTarget') {
    configurationFile = layout.buildDirectory.file('reports/access-load.yaml')
    sourceDataSource { jdbcUrl = 'jdbc:ucanaccess:///data/source.accdb' }
    dataSource {
        jdbcUrl = 'jdbc:oracle:thin:@//target.example:1521/app'
        username = providers.gradleProperty('dbUser')
        password = providers.gradleProperty('dbPassword')
    }
    expectedConfigurationFingerprint = providers.gradleProperty('approvedJobFingerprint')
    assessmentReportFile = layout.buildDirectory.file('reports/migration.json')
    ddlVerificationReportFile = layout.buildDirectory.file('reports/ddl-verification.json')
    reportFile = layout.buildDirectory.file('reports/target-validation.json')
    targetEnvironmentId = 'production-oracle'
}
```

このタスクは、エグゼキューターの構成リゾルバーを使用して、ターゲット テーブル ID、名前変更された列、非 null 主キーまたは一意キー、および生成された `requireEmptyTarget: true` 条件を検証します。ライブ ターゲット メタデータを読み取り、空のターゲット条件の場合は、最大でも最初に順序付けされたターゲット行を読み取ります。チェックポイント、リース、移行された行は作成されません。 3 つの承認プロパティとレポート出力はオプションのままです。承認ファイルが提供される場合、その完全なファイルの SHA-256 値は YAML の出自と一致する必要があります。成功したレポートには、CI の構成、計画、ジョブ、タスク、および来歴の ID がアトミックに記録されます。また、データベースの製品、バージョン、カタログ、スキーマも記録されます。別の環境が同じデータベース ID 値を公開する場合は、オプションの `targetEnvironmentId` を設定します。



## 承認された検証証拠を使用して実行する {#execute-with-approved-validation-evidence}

ロードを実行するときにその証拠を要求します。

```groovy
tasks.named('executeBulkMigrationJob') {
    configurationFile = layout.buildDirectory.file('reports/access-load.yaml')
    sourceDataSource { jdbcUrl = 'jdbc:ucanaccess:///data/source.accdb' }
    dataSource { jdbcUrl = 'jdbc:oracle:thin:@//target.example:1521/app' }
    targetValidationReportFile = layout.buildDirectory.file('reports/target-validation.json')
    expectedTargetValidationReportFingerprint = providers.gradleProperty('approvedTargetValidationFingerprint')
    maxTargetValidationAgeSeconds = 3600L
    targetEnvironmentId = 'production-oracle'
}
```

許容可能な間隔は展開プロセスに依存するため、年齢制限には暗黙のデフォルトはありません。レポートのフィンガープリントはオプションです。このゲートを使用した場合でも、実行では、最初のライフサイクル操作または行の書き込みの前に、ライブ メタデータ、キー、および空のターゲットのチェックが繰り返されます。また、記録されたデータベース製品、バージョン、カタログ、スキーマ、およびオプションの環境 ID を現在のターゲット接続と比較します。デプロイの自動化では、`executeBulkMigrationJob` に `assessmentReportFile` および `ddlVerificationReportFile` を設定することもできます。どちらかのファイルが存在する場合、エグゼキュータはその SHA-256 を再計算し、データを移動する前に YAML `provenance` オブジェクトの下の対応する値と完全に一致する必要があります。どちらの入力もオプションであり、個別に選択可能な承認ゲートです。通常の対話型実行では、生成された YAML とその Schema XML のみが必要になります。宣言型ジョブの場合、実行プログラムは、構成フィンガープリントとオプションの評価、DDL 検証およびターゲット検証レポートのフィンガープリントを、生成された JSON 成果物の両方に組み込みます。運用レポート形式 3 とロード後検証レポート形式 6 は同じ `provenance` オブジェクトを公開し、レビュー済みの入力、実行された計画、進捗状況、および検証結果を監査で結び付けることができます。読者は、運用レポート形式 2 および検証レポート形式 5 を引き続き受け入れます。これらの古いレポートには出所フィールドがありません。



## ロード後の証拠を検証する {#verify-post-load-evidence}

ロード後、`verifyBulkMigrationEvidence` は対応するオフライン監査を実行します。

```groovy
tasks.named('verifyBulkMigrationEvidence') {
    operationalReportFile = layout.buildDirectory.file('reports/access-load-operations.json')
    verificationReportFile = layout.buildDirectory.file('reports/access-load-verification.json')
    configurationFile = layout.buildDirectory.file('reports/access-load.yaml')
    assessmentReportFile = layout.buildDirectory.file('reports/migration.json')
    ddlVerificationReportFile = layout.buildDirectory.file('reports/ddl-verification.json')
    targetValidationReportFile = layout.buildDirectory.file('reports/target-validation.json')
    expectedTargetEnvironmentId = 'production-oracle'
    outputFile = layout.buildDirectory.file('reports/access-load-evidence.json')
}
```

完了したジョブ、一致する移行データ、同じ計画のフィンガープリント、両方のレポートの同一の出所が必要です。提供されたソース 成果物は再度ハッシュされ、その出所と比較されます。 3 つのソース ファイルはオプションです。 2 つのレポートが必要です。来歴はレビュー済みの入力へのリンクであるため、デフォルトで必須です。 `requireProvenance = false` は、古いレポートまたはプログラムで生成されたレポートを検査する場合にのみ設定します。 `requireSuccessfulExecution` および `requireMatchingData` も同様に、障害調査のために緩和できます。このタスクはファイルのみであり、データベース接続を開くことはありません。 `outputFile` はオプションです。存在する場合、タスクはプランとジョブ ID、両方の入力レポートのフィンガープリント、有効な検証ポリシー、チェックされた成果物、最終的な実行とデータ一致の状態、および共通の出所を含む形式 1 JSON 監査成果物をアトミックに書き込みます。 `targetValidationReportFile` が提供されると、オフライン監査でもその正確なバイトが検証され、そのジョブ、計画、構成、および承認の来歴が実行証拠と一致することが確認されます。記録された検証時刻は運用レポートより遅くなってはならず、検証されたタスク ID は実行されたタスク ID と正確に一致する必要があります。別のデプロイメント環境用に作成された有効な証拠を拒否するように `expectedTargetEnvironmentId` を設定します。



## エンドツーエンドのワークフロー {#end-to-end-workflow}

したがって、サポートされる完全なワークフローは次のとおりです。ジョブの生成またはレビュー、`validateBulkMigrationTarget` の実行、承認されたターゲット検証フィンガープリントを使用した実行、構成されたロード後の検証の実行、`verifyBulkMigrationEvidence` を使用して監査 JSON を作成し、後で `verifyBulkMigrationEvidenceReport` を使用して保存された監査を再検証します。統合スイートは、Access で名前が付けられたソース テーブル、名前が変更されたターゲット テーブルと列、ライブ データ転送、正確な出所、改ざんの拒否など、このチェーン全体を実行します。 `BulkMigrationEvidenceReportIO.read(evidence, operations, verification)` は、保存された監査成果物に対して、ソース レポートのハッシュとその計画、状態、来歴の両方を後で再検証できます。また、読み取りでは、記録された結果と一致しないポリシー、不明なポリシーまたは成果物名、ソース レポート エントリが欠落しているポリシーも拒否されます。同じチェックが、デプロイおよびアーカイブ パイプラインの `verifyBulkMigrationEvidenceReport` として公開されます。

```groovy
tasks.named('verifyBulkMigrationEvidenceReport') {
    evidenceReportFile = layout.buildDirectory.file('reports/access-load-evidence.json')
    operationalReportFile = layout.buildDirectory.file('reports/access-load-operations.json')
    verificationReportFile = layout.buildDirectory.file('reports/access-load-verification.json')
    targetValidationReportFile = layout.buildDirectory.file('reports/target-validation.json')
    expectedTargetEnvironmentId = 'production-oracle'
    expectedEvidenceReportFingerprint = providers.environmentVariable('APPROVED_EVIDENCE_SHA256')
    expectedPlanFingerprint = providers.environmentVariable('APPROVED_PLAN_ID')
    expectedConfigurationFingerprint = providers.environmentVariable('APPROVED_JOB_SHA256')
    maxEvidenceAgeSeconds = 86400
}
```

`expectedEvidenceReportFingerprint` はオプションです。 指定された場合、タスクは解析する前に、監査 JSON の正確な小文字の `sha256:...` ID をチェックします。 `expectedPlanFingerprint` および `expectedConfigurationFingerprint` は、必要に応じて、承認された実行計画と生成されたジョブ YAML に監査をバインドします。 `maxEvidenceAgeSeconds` は期限切れの証拠と将来のタイムスタンプを拒否します。アーカイブ保持要件は展開によって異なるため、デフォルトはありません。 構成ファイル、評価ファイル、および DDL 検証ファイルもオプションです。 提供される場合、各ファイルは元の監査中に `verifiedArtifacts` に記録されている必要があり、その現在の SHA-256 は保存された出所と一致する必要があります。 このタスクはファイルのみであり、移行ソースまたはターゲット データベースは必要ありません。 生成には、ブロッカー、マップされていないテーブルまたは列、未解決の AutoNumber 戦略を含まない形式 3 アクセス評価が必要です。 ジョブ ジェネレーターは、評価にソース フィンガープリントが含まれ、別のソース ファイルが拒否された場合、提供された Schema XML SHA-256 も再計算します。 レポートのターゲット製品とバージョンは、解決されたマッピング ターゲットと一致する必要があり、その移行方法は `LOGICAL_MIGRATION` のままである必要があります。 生成された YAML はその値を `schemaFingerprint` として保持するため、`executeBulkMigrationJob` は計画を解決する前にチェックを繰り返します。 `schemaFingerprint` はオプションであるため、既存の手書きバルク YAML は互換性を維持します。 一括実行プログラムは、オプションのタスクごとの `targetTable` 値を介して、別のターゲット スキーマまたはテーブル名を受け入れます。 単純な 1 対 1 の列名変更は、オプションの `columnMappings` マップによって表されます。 生成された構成または手書きの構成内の列リスト (`keysetColumns`、`keyColumns`、`updateColumns`、`verificationColumns` など) は、ソース Schema 名を使用します。 リゾルバーは、`columnMappings` をターゲット側の UPSERT および検証操作に適用するため、アクセス名はユーザーが作成した構成全体で引き続き使用できます。 不明な列と重複した解決された列は実行前に拒否されます。 重複キー ポリシーは、ターゲットの行の名前が変更される前に、対応するソース値に対して評価されます。 これは、チャンクの境界を越えて、カウントベースの再開履歴に適用されます。 再開トークンより前の行は `KEEP_FIRST`、`ERROR`、またはカスタム選択履歴の再構築に使用できないため、再開された JDBC キーセット移行には依然として `KEEP_LAST` が必要です。 マッピング `conversion` 式は `columnConversions` としてジョブに書き込まれ、ソース行の読み取り中に適用されるため、コピーと検証では同じ変換された値が使用されます。 マップされたすべてのテーブルと列は、指定された Schema XML と一致する必要があり、各テーブルには再開可能なキーセット読み取り用の主キーが必要です。また、ジェネレーターはすべての主キー列が解決されて `NOT NULL` であることを要求し、他のマッピングを明示的に拒否します。 ターゲット JDBC ドライバーによって実行される型変換には、引き続き非運用検証が必要です。 `executeBulkMigrationJob` でアクセス ソース データ ソースとターゲット データ ソースを個別に構成し、このファイルを `configurationFile` として渡します。 ライフサイクル操作または行の書き込みが開始される前に、実行では、解決されたすべてのターゲット テーブルとマップされた列の JDBC メタデータがチェックされます。 テーブルが欠落しているか曖昧な場合、または列が欠落している場合、ジョブは拒否されます。 再開可能なキー列も `NOT NULL` であり、実際のターゲットの主キーまたは一意のインデックスによって裏付けられている必要があります。 失敗にはタスク ID が含まれ、レポートの設定時に操作レポートに拒否として書き込まれます。 生成された Access 初期ロード タスクも `requireEmptyTarget: true` を設定します。 プリフライトは、順序付けされたターゲット読み取りを開き、行を含むテーブルを拒否します。 手書きの汎用ジョブでは、このオプションがデフォルトで `false` に設定され、追加および更新/挿入のワークフローが維持されます。他の初期読み込みジョブに対して明示的に有効にします。



## 導入準備ポリシー {#deployment-readiness-policies}

共通の展開パスとして `requireDeploymentReady` を `true` に設定します。 これは、以下のブロッカー、不完全マッピング、および未解決の AutoNumber ゲートを組み合わせており、評価には Access データをスキャンし、その集計 `dataProfile` を保持し、その関係を収集する必要があります。 現在の評価ステータスは `REVIEW_REQUIRED` である必要があります。 `BLOCKED`、欠落ステータスおよび不明ステータスは拒否されます。 マップされた評価では `formatVersion=3` を使用する必要があります。値は検証証拠の `assessmentFormatVersion` にコピーされます。 `sourceProduct` は `access` である必要があり、`targetProduct` はマップされた DDL ターゲットと一致する必要があります。両方とも検証証拠に保持されます。 また、`expectedAssessmentReportFingerprint` と `expectedManifestFingerprint` の両方が必要なため、検証されたファイルは承認された成果物になります。 互換性のためにデフォルトは `false` であり、`assessmentReportFile` が必要です。 他の展開準備ゲートを有効にせずに、`dataScanned=true` を要求するには、`requireDataScan` を単独で設定します。 成功した検証レポートには、`dataScanned` 値が保持され、この条件が適用されたときの `verificationPolicies` に `DATA_SCAN` が含まれます。 他の準備ゲートなしで `relationshipsCollected=true` を要求するには、`requireRelationshipsCollected` を単独で設定します。 成功した検証レポートはこの値を保持し、適用されると `RELATIONSHIPS_COLLECTED` を記録します。 これにより、孤立レコードのチェックに必要なソース関係メタデータが確実に含まれるようになります。 データおよびマッピングの準備ゲートを有効にせずに、承認された SHA-256 値の両方を要求するには、`requireApprovedFingerprints` を単独で設定します。 この条件が適用されると、レポートが成功すると、`APPROVED_FINGERPRINTS` が `verificationPolicies` に追加されます。 評価インベントリに、ターゲット `identity` 選択が `null` であるマップされた Access AutoNumber 列がまだ含まれている間に、展開検証を拒否するには、`failOnUnresolvedAutoNumberStrategies` を `true` に設定します。 デフォルトは互換性のため `false` で、有効にするには `assessmentReportFile` が必要です。 `unmappedTables` または `unmappedColumnsInMappedTables` がゼロより大きい場合に検証を拒否するには、`failOnIncompleteMapping` を `true` に設定します。 このゲートのデフォルトは `false` であり、`assessmentReportFile` が必要です。これにより、無効のままであれば明示的に範囲を指定した部分的な移行が可能になります。 `mappingSemanticDifferences` の在庫数がゼロになるようにするには、`failOnMappingSemanticDifferences` を `true` に設定します。 レビューするときは無効のままにしておきます。NULL 処理、デフォルト、検証式、計算フィールドなどのターゲットへのアクセスの変更は意図的なものです。その数は検証レポートに残ります。 カスケードや `IgnoreNulls` などのレビュー済みのアクセス セマンティクスは意図的に異なるままである可能性があるため、`requireDeploymentReady` はこのゼロカウント ゲートを意味しません。承認された評価フィンガープリントは、レビュー済みの結果を展開に結び付けます。 ステータスが `BLOCKED` である評価を拒否するには、`failOnAssessmentBlockers` を `true` に設定します。 これは、重複キー、孤立行、観測されたターゲット容量違反などのデータ検出結果を含む、3 つの重点インベントリ以外の障害をカバーします。 ゲートのデフォルトは `false` で、`assessmentReportFile` が必要です。 ソース主キーは、そのすべての列がマップされると発行されます。 外部キーは、両方のテーブルと参加するすべての列がマップされ、その参照キーが発行された主キーまたは安全な非 null 非一意性制約である場合に、テーブルの作成後に発行されます。 これにより、外部キーがプレビューで意図的に省略された null 許容の一意のキーを参照するのを防ぎます。 省略されたソース主キー、一意の制約、およびインデックスは、マッピングされていない参加列や NULL 許容の一意の列などの理由とともに、DDL の末尾のコメントにリストされます。 アクセス `IgnoreNulls` インデックスとスタンドアロンの一意のインデックスは、通常のターゲット インデックスにサイレントに変換されません。これらは、ターゲット固有の null および一意性の設計のためにリストされます。 `IgnoreNulls` は `migration.mapping.index-null-handling` レビュー結果も生成しますが、各スタンドアロンの一意のインデックスは `migration.mapping.unique-index-design` を生成します。 省略されたすべてのソース外部キーは、マップされていない参照テーブル、矛盾またはマップされていない列、発行されなかった参照キーなど、その理由とともにリストされます。 アクセス制約とインデックスの省略はフェーズ 3 の前に承認ゲートとして繰り返され、リレーションシップの省略はフェーズ 4 の前に繰り返されるため、生成されたスクリプトでは実行時に不完全なターゲット設計が隠蔽されません。 アクセス制約名とインデックス名は、空白ではなく、ターゲット スキーマ内で一意で、ターゲット識別子の制限内で、制御文字が含まれていない場合に保持されます。 引用符では、スペース、Unicode、およびターゲット区切り文字が保持されます。 使用できない名前または重複した名前は、両方のターゲット制限内で決定論的な ASCII `PK_`、`UK_`、`FK_`、または `IX_` ハッシュにフォールバックします。 各フォールバックは、DDL の末尾のコメントにリストされています。 発行されたすべての主キー、一意制約、インデックス、および外部キーも、変更せずに保持されるアクセス名や決定論的に生成された名前を含む、ソースからターゲットへの名前マッピングにリストされます。 別のマッピングには、マッピングされたすべての Access テーブルと列がスキーマ修飾されたターゲット名とともにリストされます。 マップされていない Access テーブルとマップされたテーブル内の列は、ターゲット DDL から省略されたものとして個別にリストされます。 アクセス テーブルとフィールドの説明は、移行レビューのために DDL 付録にサニタイズされたコメントとして保持されます。 レポートでは、説明テキストをコピーせずに、`accessTablesWithDescriptions` および `accessColumnsWithDescriptions` としてその存在を一覧表示します。 DDL には、マップされた各列の Access ネイティブ タイプ (またはネイティブの証拠が利用できない場合は正規の Schema タイプ)、ターゲット タイプ、および明示的な変換式もリストされます。 同じエントリで、ソースとターゲットの NULL 可能性、ID 生成、および既定の式を比較します。存在しないターゲットの選択肢は、`unspecified` または `<none>` として明示的に残ります。 これら 3 つの列セマンティクスの違いは別のレビュー セクションに収集されるため、緩和された制約、新しい負荷制限、削除または変更された生成動作が表示されます。 JSON および HTML レポートは、`migration.mapping.nullability-change`、`migration.mapping.identity-change`、および `migration.mapping.default-change` のレビュー結果と同じケースを、在庫合計が `mappingSemanticDifferences` で公開します。 マップされたデフォルトが異なる場合、フェーズ 2 完了ゲートでは、承認された動作のターゲット側挿入テストが必要になります。 ターゲット ID の選択が存在しない AutoNumber または false の場合、ID の検出では、レビュー担当者に Access の増分とランダムの設定 (または GUID の生成) を確認し、選択したターゲット戦略を文書化し、ロード後に最初に新しく生成された行をテストするように特に要求されます。 `unresolvedAutoNumberStrategies` インベントリ数レポートは、`identity` 値が `null` のままであるアクセス AutoNumber 列にマップされます。 明示的な `false` は、未解決の選択肢ではなく、検討済みの選択肢としてカウントされます。 `scanData=true` では、ターゲット ID にマップされた数値アクセス AutoNumber で負の値が観察されると、`migration.mapping.observed-negative-autonumber` が生成されます。 これは、アクセスランダム設定を確認し、順次ターゲット生成に対する変更を承認する必要があるデータベースの証拠です。 これらのコメントでは制御文字がエスケープされます。 非プライマリの一意制約は、参加しているすべての列がマップされ、ソース Schema とターゲット マッピングの両方で必要な場合にのみ発行されます。 Access、Oracle、および SQL Server は同一の NULL 一意性セマンティクスを共有しないため、Null 許容の一意キーはレビュー項目のままになります。 完全にマップされた非一意のセカンダリ インデックスはテーブルの後に出力され、列の順序と降順キーが維持されます。 ターゲット名は決定論的な ASCII ハッシュを使用するため、Access 名を信頼せずに Oracle と SQL Server の両方の識別子の制限に適合します。 ソースのデフォルトが自動的にコピーされることはありません。マッピングからレビュー済みのターゲットの既定のみが出力されます。 変換式とカスケード ルールは除外されたままで、SQL はその範囲を示すコメントで始まります。 このコマンドはこの SQL を実行しません。 マッピング検証で無効なターゲット タイプまたは別のマッピング ブロッカーが見つかった場合、JSON/HTML の証拠は公開されますが、既存の DDL プレビューは変更されません。



## 生成されたロード順序と行数のベースライン {#generated-load-order-and-row-count-baselines}

DDL は、発行する完全にマップされた外部キーから派生した推奨データ ロード順序で終了します。親テーブルは子テーブルに先行します。自己参照はテーブルの順序には影響しません。外部キー サイクル内のテーブルは、そのサイクルに依存するテーブルとともに、段階的読み込み、遅延制約、または別の検討された読み込み戦略を必要とするため、個別にリストされます。同じセクションでは、マップされたすべてのテーブルのロード後の行数ベースラインを提供します。 `scanData=true` を使用すると、プロファイルにキャプチャされたアクセス行数が記録されます。それ以外の場合は、ゼロ行ソースを意味するのではなく、`not scanned` と表示されます。各ベースラインの後には、ターゲット テーブルに対するコメントとDialect引用符で囲まれた `SELECT COUNT(*)` ステートメントが続きます。データをロードした後にのみコピーするかコメントを解除し、その結果を記録されたソース数と比較します。これらのチェックは、キー、孤立、または値レベルの調整を置き換えるものではありません。列プロファイリングが使用可能な場合、DDL は、マップされた各ソース列の NULL カウントと引用符で囲まれたターゲット `SELECT COUNT(*) ... WHERE ... IS NULL` クエリも記録します。未スキャンの列には `not scanned` と表示されます。スキャンされたがサポートされていない列には、`unavailable` と表示されます。これにより、リコンシリエーション中に、変換、デフォルト、またはロード動作によって生じる NULL の変更が明示的に行われます。 NULL 以外の値が観測されたスキャンされた数値列と日付/時刻列の場合、DDL はソースの最小値と最大値を記録し、引用符で囲まれたターゲット `SELECT MIN(...), MAX(...)` クエリを提供します。これらの極値を比較すると、テーブルと NULL のカウントが一致する場合でも、範囲、符号、または日付の変換エラーが明らかになる可能性があります。ターゲット照合によって順序が変更されるため、テキストの極値は除外されます。各主キーと発行された NULL 非許容の一意制約ごとに、DDL はコメント化された `GROUP BY ... HAVING COUNT(*) > 1` クエリを追加します。発行された各外部キーは、プリフライトの孤立チェックのスコープと一致する、NULL キー コンポーネントを持つ子行を除外するコメント化されたアンチ結合カウントを取得します。これらをロード後に実行して、変換またはロード動作によって導入されたターゲットの重複と孤立行を検出します。 DDL から省略されたキーは、これらのクエリからも省略されます。



## ID とターゲット列のオプションのマッピング {#mapping-identity-and-target-column-options}

一般的なケースでは、ソース ID に必要なのは `sourceTable` と `sourceColumn` のみです。照合では大文字と小文字が区別されません。短いテーブル名は、正確に 1 つのローカル テーブルに解決される必要があります。曖昧さをなくすために、`sourceSchema` を追加し、必要に応じて `sourceCatalog` を追加します。 `targetTable` および `targetColumn` は、デフォルトで解決されたソース名になります。 `targetType` はマップされた列ごとに必要です。ターゲットのテーブルと列の ID は、大文字と小文字を区別しない比較で一意である必要があります。ターゲットのテーブルと列の識別子、およびターゲット スキーマを指定する場合は、空白以外にする必要があり、改行などの制御文字を含めることはできません。無効な識別子は、既存のレポートまたは DDL プレビューが置き換えられる前に失敗します。各テーブルは少なくとも 1 つの列をマップする必要があります。部分的なマッピングも受け入れられるため、チームは難しいオブジェクトを段階的にレビューできます。レポートは、省略された各テーブルの `migration.mapping.unmapped-table` レビュー結果と、マップされたテーブル内の省略された各列の `migration.mapping.unmapped-column` 結果を出力します。在庫エントリ `unmappedTables` および `unmappedColumnsInMappedTables` は合計を提供します。省略されたテーブルに属する列は、個々の結果として繰り返されません。これらの発見は、意図的な部分的な移行を妨げるものではありません。レビュー中に範囲の決定を記録します。生成された DDL に省略された Access テーブルまたはフィールドがある場合、フェーズ 1 はこの要件を繰り返し、ターゲット テーブルを作成する前に付録スコープを承認するようにレビュー担当者に指示します。

`nullable` はオプションです。 `false` の場合、`scanData=true` は観測されたソース NULL をブロッカーに変換します。完全なスカラー カバレッジがない場合、NULL が存在しないと主張するのではなく、レビュー項目が生成されます。 `conversion` は、JSON および HTML に記録され、生成された初期ロード ジョブによって適用される MVEL 式です。この評価タスクはそれを検証するだけです。少なくとも 1 つの変換が存在する場合、フェーズ 2 完了ゲートでは、承認された変換結果に対して代表値、境界値、および NULL 値をチェックする必要があります。

`defaultExpression` はオプションのレビュー済みターゲット SQL 式です。 Access 関数と式の構文は移植性がないため、ソースの既定値は自動的にコピーされません。式は JSON/HTML に保持され、DDL プレビューのターゲット タイプの後に出力されます。セミコロンまたは SQL コメントのない単一行である必要があり、`identity` と組み合わせることはできません。この字句ガードにより、マッピング エントリが別の SQL ステートメントを追加することが防止されます。ターゲットの構文とセマンティクスはまだ検討する必要があります。

`checkExpressions` はオプションで、レビュー済みのテーブルレベルのターゲット SQL 述語を記録します。各式は JSON/HTML に保持され、名前のない `CHECK` 制約として出力され、移植性のない Access 制約名が回避されます。アクセス検証ルールが自動的にコピーされることはありません。 `defaultExpression` と同様に、すべてのエントリは空白ではなく、単一行で、コメントがなく、セミコロンが含まれていない必要があります。列参照ではターゲット名が使用され、その引用はマッピング作成者の責任となります。ターゲット データベースは式を検証する必要があります。



## ターゲットタイプの検証と失敗 {#target-type-validation-and-failures}

Oracle 検証は、明示的な `NUMBER`、長さのある文字タイプ、`DATE`、`TIMESTAMP`、LOB、`RAW`、バイナリ浮動小数点タイプ、およびバージョンに応じた `BOOLEAN` を受け入れます。 SQL Server 検証は、明示的な 10 進数/数値、サイズ指定された文字およびバイナリ型、整数/浮動小数点型、`date`、`datetime`、`datetime2`、`bit`、および `uniqueidentifier` を受け入れます。無効またはサポートされていないターゲット タイプのスペルはブロッカーです。データ スキャンにより、プロバイダーは、観察されたテキストの長さ、10 進整数/スケール要件、小数部の日付精度、NOT NULL の互換性、SQL Server `datetime` の 1753 下限もチェックします。 `VARCHAR2(... BYTE)` チェックは、観察された UTF-8 バイトを参照としてのみ使用し、実際の Oracle 文字セットに対する検証を必要とします。 SQL Server `varchar` も同様に、ターゲットの照合順序/コード ページに対する検証が必要です。

構成エラー、名前のあいまいまたは欠落、ターゲットの重複、フィンガープリントの不一致、およびターゲットの不一致は、レポートを置き換える前に失敗します。マッピング ファイルは、同時編集を検出するために評価後に再度フィンガープリントされます。

ルールと制限については、[Oracle へのアクセスの範囲](../gradle-plugin/access-oracle-migration-assessment.md) および [SQL Server へのアクセスの範囲](../gradle-plugin/access-sqlserver-migration-assessment.md) を参照してください。 Access ファイルは読み取り専用です。 `scanData=true` では行は読み取り専用です。リンクされたソースは決して読まれません。フォーム、レポート、VBA、マクロ、データ調整、および移行の実行は、この評価の対象外のままです。
