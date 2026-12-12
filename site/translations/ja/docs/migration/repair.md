# 移行修復の計画と実行 {#migration-repair-planning-and-execution}

[ドキュメント一覧](../README.md) · [移行ワークフロー](README.md)

## 修理の計画と実行 {#repair-planning-and-execution}

```java
var verification = BulkMigrationVerifier.verify(expected, actual, 10_000);
var repair = BulkMigrationRepairExecutor.execute(targetConnection, expected,
		verification, BulkMigrationRepairOption.defaults());
var after = BulkMigrationVerifier.verify(expected, rereadTarget, 10_000);
```

JDBC ストリーミング ソースの場合は、同じ `BulkMigrationKeysetSource` を `execute` の keyset-source オーバーロードに渡します。修復では、ソース フィンガープリントが保持されていない結果は拒否され、キーの順序、トークン コーデック、またはフェッチ構成フィンガープリントが検証と異なるソースは拒否されます。不一致のチャンクごとに、最初からスキャンするのではなく、前のチャンクの予想される最後のキーの後でソースを開きます。再読み取り行数、ハッシュ、最初のキー、および最後のキーは、UPSERT より前の検証成果物と一致する必要があります。隣接する不一致のチャンクは 1 つのオープン ストリームを共有します。ギャップが一致すると、そのギャップの予期される最後のキーの直後に修復が再開されます。イテレータはフィンガープリント チェックに合格した後にのみ開かれ、ターゲットの書き込みが開始される前に閉じられます。

### 修理計画の検討 {#reviewing-a-repair-plan}

運用の予行演習では、最初に `BulkMigrationRepairPlan` を作成します。

```java
BulkMigrationRepairPlan plan = BulkMigrationRepairPlanner.plan(
        targetConnection, expectedSource, targetTable, verification, repairOption);

// Review mismatchChunks, estimatedReplayRows, key/staging/update columns,
// atomic, transactionBreakingStaging, stagingTableName and database identity.
BulkMigrationRepairResult result =
        BulkMigrationRepairExecutor.execute(targetConnection, plan);
```

### 列のマッピング {#column-mapping}

ソース列名とターゲット列名が異なる場合は、移行で使用されるのと同じ 1 対 1 マッピングを使用して修復を構成します。検証列はソース名のままです。 UPSERT キーとアップデートはターゲット名のままです。

```java
BulkMigrationRepairOption repairOption = BulkMigrationRepairOption.builder()
        .columnMappings(Map.of("ACCESS_ID", "CUSTOMER_ID"))
        .bulkUpsertOption(BulkUpsertOption.builder()
                .keyColumn("CUSTOMER_ID")
                .build())
        .build();
```

マッピングはターゲットにアクセスする前に検証され、計画フィンガープリントに含まれ、レビュー可能な修復計画 JSON に書き込まれます。

プランには SHA-256 構成のフィンガープリントがあります。ソース キーセット構成、ソースまたはターゲット Schema モデル、検証結果、修復オプション、データベース製品/バージョン、または選択した UPSERT プロバイダーが一致しなくなった場合、プランの実行は拒否されます。その後、ターゲットの書き込みが開始される前に、リプレイの準備中に、予期される行ハッシュとキー境界がチェックされます。ステージング DDL および MERGE SQL は実行時に選択されたDialectプロバイダーによって生成されるため、SQL テキストは意図的にコア プランに保存されません。代わりに、プランは、解決されたキー、ステージング、更新列と、レビューに必要な構成されたステージングテーブル名を公開します。

### 承認成果物の永続化 {#persisting-approval-artifacts}

`sqlapp-command` は、スナップショットをアトミックにレビューする UTF-8 JSON として永続化できます。

```java
BulkMigrationRepairPlanReportIO reportIO =
        new BulkMigrationRepairPlanReportIO();
reportIO.write(reportFile, plan);

BulkMigrationRepairPlanReport approved =
        reportIO.read(reportFile, plan.getFingerprint());
BulkMigrationRepairResult result = BulkMigrationRepairExecutor.execute(
        targetConnection, plan, approved.planFingerprint());
```

JSON は承認および監査成果物であり、シリアル化された実行可能プランではありません。資格情報、接続、行データ、または Java コールバックは含まれません。ライブ ソースとターゲットは呼び出し元によって再度解決されますが、現在の計画は、実行前にフィンガープリント、データベース ID、予期されるハッシュ、およびキー境界のチェックに合格する必要があります。

### マルチテーブルの修復 {#multi-table-repair}

複数テーブルの修復には同じレビュー境界があります。 `BulkMigrationJobRepairPlanner` は、書き込み前にすべてのタスクを検証し、ソース Schema の外部キー作成順序にタスクを並べ替えて、タスクごとに 1 つの不変の子プランを持つ `BulkMigrationJobRepairPlan` を返します。これにより、ターゲット テーブルの名前が変更されたときに、アクセスの依存関係の順序が維持されます。そのフィンガープリントには、順序付けされたタスク ID と子プランのフィンガープリントが含まれます。したがって、承認されたフィンガープリントは、レビュー済みの依存関係の注文と修復のセットを 1 つだけ承認できます。

```java
BulkMigrationJobRepairPlan jobPlan = BulkMigrationJobRepairPlanner.plan(
        targetConnection, repairTasks);
new BulkMigrationJobRepairPlanReportIO().write(reportFile, jobPlan);

BulkMigrationJobRepairPlanReport approved =
        new BulkMigrationJobRepairPlanReportIO().read(
                reportFile, jobPlan.getFingerprint());
BulkMigrationJobRepairResult result = BulkMigrationJobRepairExecutor.execute(
        targetConnection, jobPlan, approved.planFingerprint());
```

ジョブの実行では、最初のタスクが書き込む前に、すべての子プランとターゲット データベース/プロバイダーの ID が再検証されます。ジョブ JSON はさらに、一意のタスク ID、タスク順序、集計された不一致と再生回数、アトミック性、および集計されたフィンガープリントを検証します。リプレイなしタスクではプロバイダーによる解決が必要ないため、空の修復計画がレポートに使用できる状態に保たれます。

### データベース検証証拠 {#database-verification-evidence}

明示的ターゲット修復パスは、PostgreSQL 18、SQL Server 2022、MySQL 8.4、MariaDB 11.8、Firebird 5、Oracle 23ai/26ai、DB2 に対してカバーされます。 12.1.5、Informix 14.10、Vertica 25.1、Sybase ASE 16、および SAP HANA Express 2.0 (JDBC キーセット検証、境界のみの再読み取り、ベンダー バルク UPSERT、および修復後の検証を含む)。 Oracle、Vertica、Sybase、および SAP HANA テストは、ステージング DDL が周囲のトランザクションを中断するため、非アトミック修復を明示的にオプトインします。

### バッファリングとトランザクション境界 {#buffering-and-transaction-boundaries}

修復チャンク サイズは検証結果から取得されます。既定では、各再生は、選択された UPSERT プロバイダーにトランザクションを使用するように要求します。修復は、最初のターゲットの書き込み前に、選択されたすべての予期されるチャンクを検証してバッファリングします。予想外に大きな不一致セットが無制限のヒープを消費するのを許可するのではなく、書き込み前に安全に失敗するように、`BulkMigrationRepairOption.maxBufferedRows` を正の制限に設定します。ゼロは無制限のデフォルトを保持します。エグゼキューターは、選択された期待される各ハッシュを書き込む前に検証し、検証後にソースが変更された場合は停止します。検証で明示的な列サブセットが使用された場合、修復では同じ順序付きサブセットからこのガード ハッシュが再計算されます。未検証の列を変更しても、false ソース変更エラーは発生しません。後のチャンクが失敗した場合、すでに修復されたチャンクはコミットされたままになる可能性があります。より広範なトランザクションを必要とする呼び出し元は、選択したプロバイダーのトランザクション機能に応じて、非自動コミット接続を提供する場合があります。

### 手動による調整とフォローアップ検証 {#manual-reconciliation-and-follow-up-verification}

修復によってターゲット行が削除されることはありません。予想より多くの実際の行を含むチャンク、または対応する予想される行がないチャンクは、`requiresManualReconciliation()` によって報告されます。位置チャンクのハッシュにより、1 つの欠落行または余分な行が後のチャンク境界に移動する可能性もあります。修復後は必ずターゲットを読み直して検証してください。残りのターゲットのみの行を削除する前に、キー認識リコンシリエーションを使用してください。

ターゲットの書き込み前に、共有一括 UPSERT 選択ルールを使用して、選択されたすべてのリプレイ チャンクにわたって重複する一致キーが修復によって解決されます。 `ERROR` はチャンク間の重複を拒否します。 `KEEP_FIRST`、`KEEP_LAST`、および `CUSTOM` は、書き込み用に再パーティション化する前に、完全な再生セット全体で行を選択します。これは、一致した行の更新が無効になっている場合にも当てはまります。リプレイ セットには不一致のチャンクのみが含まれるため、選択されていないソース チャンク内の重複した候補は調整されません。
