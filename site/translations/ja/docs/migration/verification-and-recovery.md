# 移行の検証とリカバリ {#migration-verification-and-recovery}

[ドキュメント一覧](../README.md) · [移行ワークフロー](README.md)

## 移行の検証 {#migration-verification}

`BulkMigrationVerifier` は、順序付けられた 2 つの Schema `Table` 行ストリームを比較します。これは、期待される合計カウントと実際のカウントに加えて、各チャンクの SHA-256 ダイジェストを返します。 `BulkMigrationVerificationResult.getMismatches()` は、詳細な調査または再生が必要な正確なチャンク インデックスを識別します。予期されるテーブルと実際のテーブルは JDBC 行反復子ハンドラーを使用する可能性があるため、検証ではメモリ内に行データの最大 2 つのチャンクが保持されます。修復と診断のために、チャンクごとに 1 つのコンパクトなカウント/ハッシュの概要が保持されます。

予想されるストリームと実際の JDBC ストリームは同時に使用できる必要があります。ソース接続とターゲット接続を別々に使用します。 Firebird JDBC などのドライバーは、接続上でアクティブなストリーミング結果セットを 1 つだけ許可し、それ以外の場合は 2 番目のストリームが開かれたときに最初のストリームを閉じます。

検証では、予期されるテーブル列の順序を使用し、実際の列を名前で解決します。両方の行ストリームは、同じ決定論的な順序付けを使用する必要があります。チャンク ハッシュは、移行の差異を検出することを目的としています。これらは認証値やデジタル署名値ではありません。

### 不一致のチャンクを修復する {#repairing-mismatched-chunks}

`BulkMigrationRepairExecutor` は、`BulkMigrationVerificationResult.getMismatches()` によって報告されたチャンクから予期される側の行のみを再生します。修復では UPSERT を使用するため、ハッシュがすでに一致しているチャンクを書き換えることなく、変更されたターゲット値と欠落しているターゲット行を修正できます。

### クイックスタート {#quick-start}

一般的な Java ワークフローの場合、`sqlapp-command` は `BulkMigration` ファサードを提供します。ソース/ターゲット接続の有効期間を所有し、ジョブ タスク、キーセット ソース、依存関係の並べ替え、チェックポイント ストア、検証タスク、および修復プランナーの配線を非表示にします。

```java
import com.sqlapp.data.db.command.migration.bulk.BulkMigration;

BulkMigration migration = BulkMigration.of(sourceDataSource, targetDataSource, schema);
BulkMigration.Execution execution = migration.run();
```

おすすめのエントリーポイントです。 UPSERT に続いて検証を実行し、不一致で失敗し、すべての Schema テーブルを外部キーの順序で移行し、詳細な移行結果と検証結果の両方を返します。以下の要件によりオプションが必要になる場合を除き、このフォームから始めてください。

### 共通オプション {#common-options}

テーブルまたは実行動作を選択する必要がある場合にのみ、ビルダーに切り替えます。

```java
BulkMigration migration = BulkMigration.builder()
        .source(sourceDataSource)
        .target(targetDataSource)
        .schema(schema)
        .tables("CUSTOMERS", "ORDERS")
        .mode(BulkMigrationMode.UPSERT)
        .build();

BulkMigration.Execution execution = migration.run();
BulkMigrationOperationalReport plan = migration.dryRun();
BulkMigrationJobStatus status = migration.status();
BulkMigrationJobVerificationResult verification = execution.verification();

// Or use planRepair(verification) when an existing result should be reused.
Path repairPlanFile = Path.of("build/reports/migration/repair.json");
BulkMigration.Repair repair = migration.verifyAndWriteRepairPlan(repairPlanFile);
if (!repair.isRequired()) {
    return;
}
BulkMigrationJobRepairResult repaired = repair.executeApproved(repairPlanFile);
```

UPSERT、10,000 行チャンク、検証用に移行された列、主キー キーセット トラバーサル、データベース チェックポイント、および Schema 外部キー順序がデフォルトです。提供された Schema 内のすべてのテーブルを使用するには、`tables` を省略します。 Schema フィンガープリントはソース データが変更されていないことを証明するものではないため、ファサードのデフォルトは `resume` から false です。再開を有効にするには、明示的なソースとターゲットのフィンガープリント (`.resume(true).fingerprints(sourceVersion,
targetVersion)` など) が必要です。高度なチェックポイント、再試行、リスナー、リース、ライフサイクル、カスタム キーセット、およびテーブルごとの UPSERT 構成は、基礎となる API および宣言型ジョブ構成を通じて引き続き利用できます。

 | 要件 | 標準ビルダーに追加 | 
|---|---|
 | 中断後の再開 | `resume(true)` および安定した `fingerprints(...)` | 
 | 制御状態をターゲット DB の範囲外に保つ | `fileCheckpoints(directory)` | 
 | 同時ワーカーの防止 | `databaseLease(owner)` or `fileLease(owner, directory)` | 
 | クラッシュ後にベンダーの準備を回復する | `databaseMaintenance()` or `fileMaintenance(directory)` | 
 | 運用証拠または検証証拠を保持する | `operationalReport(file)` or `verificationReport(file)` | 
 | コミットされた行/チャンクの結果を保持する | `executionReport(file)` | 
 | 選択したテーブルへの移行を制限する | `tables(...)` | 
 | 1 つのテーブルのみをオーバーライドする | `tableOption(table, option)` | 
 | ターゲットのテーブルまたは列の名前を変更する | `tableOption(table, BulkMigrationTableOption.builder().targetTable(...).columnMappings(...).build())` | 

名前がターゲットと異なる Access モデルの場合は、ソース名を Schema およびテーブルごとの列リストに保持します。ファサードは、実行、検証、および承認された修復のためにターゲット名を解決します。

```java
BulkMigration migration = BulkMigration.builder()
        .source(accessDataSource)
        .target(targetDataSource)
        .schema(accessSchema)
        .tableOption("ACCESS_CUSTOMERS", BulkMigrationTableOption.builder()
                .targetTable("APP.CUSTOMERS")
                .columnMappings(Map.of("ACCESS_ID", "CUSTOMER_ID"))
                .upsertOption(BulkUpsertOption.builder()
                        .keyColumn("ACCESS_ID")
                        .build())
                .build())
        .build();
```

複数のマップされたテーブルの場合は、アクセス外部キーをソース Schema に保持します。移行と修復はどちらも、すべてのターゲット テーブルと外部キー列の名前が異なる場合でも、ソース関係グラフから親から子の順序を導き出します。軽量ターゲット プロジェクションには、DML に必要なマップされた列と主キーが含まれています。ソース関係オブジェクトのクローンは作成されません。

### 運用フローと高度なフロー {#operational-and-advanced-flows}

### ドライランと再起動の確認 {#dry-runs-and-reviewed-restart}

承認画面で、解決されたタスク順序、ライフサイクル操作、コア オプション、現在のステータス、再現性のフィンガープリントの切り離されたスナップショットが必要な場合は、実行前に `dryRun()` を呼び出します。これは、`execute()` によって使用される同じジョブを検証しますが、接続バインドされたエグゼキューターの公開、ライフサイクル操作の実行、またはチェックポイント ストレージの作成は行いません。同じスナップショットを JSON としても書き込む必要がある場合は、`dryRun(reportFile)` を使用します。 `status()` は、高度な統合で基礎となるチェックポイント ステータス オブジェクトが必要な場合にのみ使用してください。保守的な 1 コールの運用決定には、`resumeReadiness()` を使用します。読み取り専用チェックポイント スナップショットと構成されたファイルまたはデータベース リースを組み合わせます。単に検査するためだけにデータベース リース テーブルを作成することはありません。

再開可能なジョブを意図的に再開するには、`dryRun(reportFile)` を作成してレビューし、そのファイルを `resetCheckpoints(reportFile)` に渡します。レポートは再読み込みされ、書き込み可能なチェックポイント ストアが作成される前に、そのフィンガープリントが新たに解決された読み取り専用ライブ プランと一致する必要があります。この方法では、チェックポイントのみを削除し、構成されたジョブ リースを再利用して同時実行を除外します。書き込み可能なチェックポイント ストアの準備と削除は両方ともそのリース内で行われます。アクティブな競合リースは、チェックポイントが変更される前にリセットを拒否します。ターゲット行は決して削除されません。 INSERT モードでは、再実行する前にこれらの行を個別にクリアまたはリコンサイルする必要があります。そうしないと、重複または制約エラーが発生する可能性があります。 `resetCheckpointsWithFingerprint(value)` は、レポート ファイルが使用されない場合、明示的に承認されたフィンガープリントを受け入れます。外部に保存された承認の場合は、`resetCheckpoints(reportFile, expectedReportFingerprint, maxEvidenceFileSizeBytes)` を使用します。境界のあるバイトのスナップショットを 1 つ読み取り、データベース接続を開く前に SHA-256 フィンガープリントを検証し、受け入れられた値を `getApprovedOperationalReportFingerprint()` を通じて公開します。

### チェックポイントストア {#checkpoint-stores}

データベース チェックポイントがデフォルトです。永続的ファイル ストアは、追加のビルダー呼び出しの 1 つであり、ターゲット データベースに sqlapp コントロール テーブルを含めてはならない場合に役立ちます。

```java
BulkMigration migration = BulkMigration.builder()
        .source(sourceDataSource)
        .target(targetDataSource)
        .schema(schema)
        .resume(true)
        .fingerprints(sourceVersion, targetVersion)
        .fileCheckpoints(checkpointDirectory)
        .build();
```

`.customCheckpointStore(store)` は、アプリケーションが独自の耐久性メカニズムを必要とする場合にのみ使用してください。 1 つのテーブルでは、代わりに `BulkMigrationTableOption` に `checkpointStore` を設定できます。他のテーブルはグローバル/デフォルト ストアを保持します。カスタム ストアの `load` 実装は、`status()` および `dryRun()` が呼び出すため、読み取り専用である必要があります。ファイル検査も同様に、ディレクトリやターゲット データベース テーブルを作成せずに、既存のチェックポイントを読み取ります。

### 同時実行保護 {#concurrent-execution-protection}

同時実行保護もオプトインです。ワーカーがファイルシステムを共有する場合は `.fileLease(workerId, leaseDirectory)` を使用し、ターゲット データベースのみを共有する場合は `.databaseLease(workerId)` を使用します。 5 分間の更新可能なリースのデフォルトは、共通パスに適しています。所有者、期間、テーブル名、またはディレクトリを明示的に制御する必要がある場合は、ビルダーを通じて `BulkMigrationJobLeaseConfiguration` を渡します。データベースのリースでは別のターゲット接続が使用されるため、リースの更新はチャンク トランザクションから独立しています。 `status()` は読み取り専用のチェックポイント スナップショットのままです。ライブ/期限切れのリース状態を含む運用再開の評価は、詳細な運用レポート API から引き続き利用できます。

### メンテナンスと中断されたジョブの回復 {#maintenance-and-interrupted-job-recovery}

`.lifecycle(existingLifecycle)` を使用して、ベンダー固有の準備と復元を追加できます。ファサードにはそのライフサイクルが不変プランに含まれているため、その構成フィンガープリントと計画された操作はドライラン検証の一部として残ります。ライフサイクルは `execute()` によってのみ呼び出されます。 `dryRun()`、`status()`、および `verify()` は、データベース オブジェクトを準備、無効化、または復元しません。プロセスのクラッシュ後に回復する必要がある場合は、基礎となる API の永続的なライフサイクルを使用します。

一般的なファイルベースのケースでは、`.fileMaintenance(sharedDirectory)` により、呼び出し元がストアとラッパーをアセンブルする必要がなく、耐久性が追加されます。実行はライフサイクルの遷移を記録しますが、`dryRun()` は一致する状態を変更せずに運用レポートに読み取ります。ディレクトリは耐久性があり、同じ移行を再開または検査できるすべてのワーカーによって共有される必要があります。ワーカーがターゲット データベースのみを共有する場合は、`.databaseMaintenance()` を使用します。オーバーロードはカスタム コントロール テーブル名を受け入れます。実行では、チャンク トランザクションとは関係なく、専用の自動コミット ターゲット接続を通じてメンテナンス状態が書き込まれます。 `dryRun()` は非変異 JDBC リーダーを使用するため、メンテナンス テーブルの作成も修復も行いません。計画を確認した後、`recoverMaintenanceWithFingerprint(approvedFingerprint)` を呼び出して中断されたライフサイクルを復元するか、`recoverMaintenance(approvedDryRunReport)` を呼び出して保存されたレポートのフィンガープリントを使用します。リカバリは変更された計画を拒否し、永続状態が `RESTORED` または `COMPLETE` になるとべき等になります。 `recoverMaintenance(reportFile, expectedReportFingerprint,
maxEvidenceFileSizeBytes)` は、チェックポイント リセットで使用されるのと同じ境界ファイルと予想される SHA ゲートを追加します。実行は、ジョブ リースを取得した後に同じ永続状態プリフライトを実行し、`PREPARING`、`PREPARED`、`POST_PROCESSING`、`RESTORING`、または `RESTORE_FAILED` の上書きを拒否します。最初に明示的リカバリ API を使用してください。 `RESTORED` および `COMPLETE` は安全な終了状態であり、後の実行をブロックしません。低レベルのジョブ エグゼキューターが直接使用される場合にも、同じガードが適用されます。拒否されたプリフライトは、`JOB_STARTED` の発行や復元の呼び出しを行わずに、`JOB_REJECTED` を発行するため、実行開始後の動作レポートでは、安全な拒否と失敗が区別されます。

### 実行および検証レポート {#execution-and-verification-reports}

`.operationalReport(reportFile)` を追加して、各ジョブとテーブルの境界で既存の JSON 運用レポートをアトミックに更新します。レポート出力はデフォルトで無効になっており、レポート書き込みエラーは黙って無視されるのではなく、移行に失敗します。詳細コマンド API は、移行の続行を許可しながら障害の報告を観察する必要がある場合に引き続き使用できます。ファイルまたはデータベースのメンテナンスが有効になっている場合、レポートの自動更新ごとに永続的な状態も読み取られます。したがって、タスク境界は `PREPARED` を公開し、成功したジョブは `COMPLETE` で終了し、失敗したジョブは結果の `RESTORED` または `RESTORE_FAILED` 状態を報告します。メンテナンス読み取り失敗は、同じレポート失敗ポリシーに従い、サイレントに欠落状態として表示されることはありません。 `migration.dryRun(reportFile)` を呼び出して、実行前に同じ操作形式を書き込み、返します。 `dryRun()` と同様、これは読み取り専用です。データベース チェックポイント テーブルの作成またはアップグレード、ファイル チェックポイント ディレクトリの作成、移行ライフサイクルの呼び出しは行いません。

`.executionReport(reportFile)` を追加して、移行エグゼキュータがコミットした後に簡潔な結果を公開します。そのオーバーロードは最大バイト サイズを受け入れます。レポートは、アクセス/ソース タスク ID を保持しながら、テーブルごとに以前および現在処理された行、完了したチャンク、すでに完了した状態、および解決されたプランのフィンガープリントを記録します。 `getExecutionReport()` と `getExecutionReportFingerprint()` は、受け入れられたモデルと SHA-256 を返します。パブリケーションに失敗すると、コミットされた移行結果を含む `BulkMigrationExecutionReportException` がスローされ、新しい試行ではデータベースの実行が開始される前に古い結果ファイルが削除されます。

`.verificationReport(reportFile)` を追加して、すべての明示的な `verify()` 結果を既存の制限された JSON 検証成果物として保存します。 `executeAndVerify()` の検証フェーズにも適用されます。 既定では、最大 1,000 の不一致チャンクの詳細が保持されます。別の正の境界が必要な場合は、`.verificationReport(reportFile, limit)` を使用します。 `execute()` を呼び出すだけでは、検証は実行されず、このレポートも作成されません。 検証では、デフォルトで各接続の現在の動作が使用されます。 ソースとターゲットの両方のトランザクション内ですべての検証読み取りを実行するには、`.verificationIsolation(REPEATABLE_READ)` (または `READ_COMMITTED` / `SERIALIZABLE`) を設定します。 ファサードはそれらのトランザクションをロールバックし、元の接続設定を復元します。 これにより、各データベース内で安定したスナップショットが提供されますが、2 つの独立したデータベースに同じ実測スナップショットを公開させることはできません。書き込みを静止するか、データベース固有のスナップショット調整を使用して、より強力な保証を実現します。 不一致により呼び出しワークフローが失敗する必要がある場合は、`verifyOrThrow()` または `run()` を使用します。 `BulkMigrationVerificationMismatchException` は完全な検証結果を保持します。 `run()` との不一致も、コミットされた移行結果を保持します。検証のみの不一致は、移行結果が存在しないことを報告します。 構成された検証レポートは、例外が発生する前に書き込まれます。 非スローメソッドは対話型レビューに引き続き役立ちます。返された結果 (および `Execution.requireMatch()`) により、呼び出し元はポリシーを明示的に選択できます。 移行がコミットされても検証自体が完了できない場合、`run()` は `BulkMigrationPostExecutionException` をスローします。 その移行結果によりコミットされた作業が明示的になりますが、`getCause()` は検証 SQL、接続、またはレポートの失敗を保持します。 `run()` が不一致をスローする前にレビュー可能な修復計画を作成する必要がある場合は、`.repairPlanOnMismatch(path)` を追加します。 これにより、失敗した検証結果そのものが再利用され、修復は実行されません。 `executeApproved(path)` は引き続き必須です。 `verifyAndWriteRepairPlan(path)` は、最も短い安全なファイルベースの修復エントリ ポイントです。 これは検証し、レビュー可能な計画を作成し、不一致が存在するかどうかをレポートする `isRequired()` ハンドルを持つ `Repair` ハンドルを返します。 意図的に修復を実行しません。`executeApproved(path)` はレビューとフィンガープリントによる承認ゲートを保持します。 結果を確認した後にのみ計画を作成する必要がある場合は `verifyAndPlanRepair()` を使用し、適切な結果を再利用する場合は `planRepair(existingVerification)` を使用します。 `run()` を運用レポートで使用すると、検証の不一致または検証の失敗により、移行フェーズの `JOB_COMPLETED` イベントが `JOB_FAILED` に置き換えられます。 コミットされた移行行はコミットされたままになります。このイベントは、実行と検証を組み合わせたワークフローの結果を表します。 `executeAndVerify()` は、対話型処理のために意図的に `JOB_COMPLETED` を保持し、不一致を返します。 `run()` は通常の同期パスで、移行結果と検証結果の両方を返します。 検証を個別にスケジュールする必要がある場合は `execute()` を使用し、対話型呼び出し元が例外なく不一致を処理したい場合は `executeAndVerify()` を使用します。 `executeApproved(Path)` は、レビュー済みの JSON を再度読み取り、新しく解決されたライブ プランと照合して修復を実行するため、発信者はフィンガープリントを手動でコピーする必要がありません。 承認ストレージが予想される SHA-256 値、保持期間、またはファイル サイズ制限も提供する場合は、`executeApproved(path, expectedReportFingerprint, maxReportAgeSeconds,
maxReportFileSizeBytes)` を使用します。 検証はデータベース接続が開かれる前に完了します。 受け入れられた SHA-256 値は、移行では `getApprovedRepairPlanReportFingerprint()`、修復ハンドルでは `getReportFingerprint()` から入手できます。

### 状態を認識した再実行 {#state-aware-reruns}

状態を認識した再実行は、同じ成果物 パターンに従います。 `writeNodeManifest(path)` は、現在のテーブルごとの状態をアトミックに書き込み、その SHA-256 値を `getNodeManifestFingerprint()` 経由で公開します。シンプルな `executeModified(path)` エントリ ポイントは引き続き使用できます。外部承認ストレージに保存されているマニフェストの場合は、データベース接続を開く前に、`executeModified(path, expectedManifestFingerprint,
maxNodeManifestFileSizeBytes)` を使用して 1 つの境界バイト スナップショットを検証します。受け入れられた値は、`getApprovedNodeManifestFingerprint()` を通じて入手できます。通常の繰り返しワークフローの場合、`executeModifiedAndWriteManifest(previousPath, currentPath)` は依存関係が閉じられた変更セットを実行し、次の実行で使用される状態をアトミックに書き込みます。そのオーバーロードは、予期される以前のマニフェスト SHA-256 値と入力サイズ制限を受け入れます。成功後、`getApprovedNodeManifestFingerprint()` は入力 SHA となり、`getNodeManifestFingerprint()` は新しく書き込まれた出力 SHA になります。

## カットオーバーの評価と承認 {#cutover-assessment-and-approval}

[移行カットオーバーの評価と承認](cutover.md)を参照してください。

### テーブルごとのオーバーライド {#per-table-overrides}

高度な動作が必要なテーブルが 1 つだけの場合は、共通ビルダーを変更せずにそのテーブルに `BulkMigrationTableOption` を追加します。

```java
.tableOption("ORDERS", BulkMigrationTableOption.builder()
        .migrationId("orders-v2")
        .chunkSize(2_000)
		.verificationChunkSize(1_000)
        .keysetColumns(List.of("TENANT_ID", "ORDER_ID"))
        .verificationColumns(List.of("TENANT_ID", "ORDER_ID", "STATUS"))
        .upsertOption(orderUpsertOption)
		.retryOption(orderRetryOption)
        .build())
```

指定されていないテーブルはファサードのデフォルトを保持します。テーブルと列のオーバーライドは、`build()` 中に Schema モデルに対して解決されます。不明、曖昧、重複、null、または空の識別子は、データベース接続が使用される前に失敗します。カスタム キーセット列は、モデル化された主キー、一意の制約、または一意のインデックスを識別する必要があり、共有キーセット ソースによって検証されます。検証では、デフォルトで各テーブルの有効な移行 `chunkSize` が使用されます。すべてのテーブルに 1 つの独立したサイズを使用するようにファサード レベルの `verificationChunkSize` を設定するか、単一テーブル オーバーライドの場合はテーブル オプションの `verificationChunkSize` を設定します。構成されたサイズはすべて正の値である必要があります。グローバル `bulkOption`、`upsertOption`、および `retryOption` はすべてのテーブルに適用されます。 `BulkMigrationTableOption` は、1 つのテーブルに対してそれぞれをオーバーライドできます。 `bulkOption` は INSERT を制御し、`upsertOption` にネストされた一括コピー設定は UPSERT ステージングを制御します。オプションの `jobListener` および `chunkListener` ビルダー プロパティは、既定のリスナーなしパスを変更せずに、既存の進行状況、一時停止、キャンセル、およびメトリクス コールバックを公開します。 `verificationColumns` が省略された場合、検証は解決された書き込み計画に従います。非表示列と生成/式列は除外され、INSERT Identity列は `keepIdentity` が有効な場合にのみ含まれます。 UPSERT は、解決されたステージング列を使用します。テーブルごとの明示的な `verificationColumns` リストは、引き続きこのデフォルトをオーバーライドします。 `status()` および `dryRun()` は、`JdbcBulkMigrationCheckpointStore.readOnly(connection, tableName)` によって返されたストアを使用します。チェックポイント テーブルが存在しない場合は、`NOT_STARTED` を報告し、そのテーブルを作成またはアップグレードしません。既存のテーブルにはすべてのチェックポイント列が含まれており、唯一の主キー列として `MIGRATION_ID` を使用する必要があります。あいまいな同名のメタデータ、古いテーブル、一貫性のない永続的な進行状況は、検査中に変更されたりチェックポイントが存在しないものとして扱われたりせず、エラーとして報告されます。

## 修理の計画と実行 {#repair-planning-and-execution}

[移行修復の計画と実行](repair.md)を参照してください。
