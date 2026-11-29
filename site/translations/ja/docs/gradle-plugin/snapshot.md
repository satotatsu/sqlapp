# スナップショット Gradle タスク {#snapshot-gradle-task}

[ドキュメント一覧](../README.md)

### `executeMigrationSnapshot` {#executemigrationsnapshot}

このタスクは、1 つの完全な SCD2 ソース スナップショットをアトミックに適用します。再開可能なチャンクは意図的に使用しません。欠落行の有効期限は、完全なソース スナップショットが 1 つの単位として評価される場合にのみ正しくなります。ターゲット Dialect は、サポートされている場合はセットベースのステージングを選択し、サポートされていない場合は境界付きメモリ JDBC フォールバックを使用します。

```groovy
executeMigrationSnapshot {
    configurationFile = file('migration/customer-snapshot.yaml')
    sourceDataSource { jdbcUrl = 'jdbc:postgresql://source/app' }
    dataSource { jdbcUrl = 'jdbc:postgresql://target/app' }
}
```

```yaml
schemaFile: schema.xml
sourceTable: public.customer
targetTable: public.customer_history
keyColumns: [customer_id]
trackedColumns: [name, department]
validFromColumn: valid_from
validToColumn: valid_to
currentColumn: is_current
expireMissingRows: true
effectiveAt: 2026-09-16T00:00:00Z
fetchSize: 10000
batchSize: 10000
# Optional: require a reviewed approval artifact to match this run.
approvalValidFor: PT24H
approvalReportFile: approvals/customer-snapshot.json
reportFile: reports/customer-snapshot.json
failureReportFile: reports/customer-snapshot-failure.json
lease:
  mode: DATABASE
  ownerId: nightly-migration-1
  durationSeconds: 300
  # Optional; defaults to SQLAPP_BULK_MIGRATION_LEASE.
  tableName: SQLAPP_BULK_MIGRATION_LEASE
```

`effectiveAt` は、再試行とレビュー済みの実行で同じビジネス タイムスタンプが保持されるようにするために必要です。 `schemaFile` およびオプションの `reportFile` は、YAML ファイルに対して相対的に解決されます。オプションの `approvalReportFile` も、YAML ファイルに相対的です。同じ構成フィンガープリントが含まれている必要があります。含まれていないと、データベース接続が開かれる前に実行が失敗します。オプションの `approvalValidFor` は ISO-8601 期間です。期限切れおよび将来の日付の承認は、接続前に拒否されます。レポートはデータベースの実行が成功した後にのみ書き込まれ、解決されたスナップショット ID、ソースおよびターゲット テーブル、有効なタイムスタンプ、選択されたエグゼキュータ、影響を受ける行数が含まれます。また、スナップショット定義、実行サイズ、解決されたソース/ターゲット テーブル形状をカバーする確定的な構成フィンガープリントも保持します。オプションの `lease` ブロックは、同じスナップショット ID の同時実行を防止します。 `DATABASE` モードは別の自動コミット ターゲット接続を使用するため、そのハートビートはスナップショット トランザクションから独立しています。代わりに、`FILE` モードでは、この YAML ファイルに関連して解決される `directory` が必要です。リース損失は、ターゲットの検証後、コミットの直前にチェックされます。損失が検出されると、すべてのスナップショットの変更がロールバックされます。リース所有者、保管場所、期間は運用上の調整設定であり、承認フィンガープリントは変更されません。

データベースを開かずに承認成果物を生成し、確認して、上記の YAML から参照します。

```groovy
generateMigrationSnapshotApprovalReport {
    configurationFile = layout.projectDirectory.file('snapshot.yaml')
    targetFile = layout.buildDirectory.file('migration-approvals/customer.json')
}
```

ジェネレーターは候補成果物の生成中に `approvalReportFile` を意図的に無視するため、そのファイルが存在する前に最初の承認を作成できます。 `executeMigrationSnapshot` は厳密な検証を実行します。その成功レポートには、承認の生成時間と、正確に検証された承認ファイルの SHA-256 が記録されます。また、実行開始と完了のタイムスタンプを個別に記録し、実行開始時に承認がアクティブであったことを検証します。

どちらのデータベースも開かずに、保存したペアを後で監査します。

```groovy
verifyMigrationSnapshotReport {
    reportFile = layout.buildDirectory.file('reports/customer-snapshot.json')
    approvalFile = layout.buildDirectory.file('migration-approvals/customer.json')
    // Optional: also verify the current resolved lease and configuration.
    configurationFile = layout.projectDirectory.file('snapshot.yaml')
}
```

検証では、正確なファイル ダイジェスト、承認生成時間、構成フィンガープリント、テーブル、列、タイムスタンプ、実行サイズがチェックされます。実行によって個別に構成された失敗成果物が生成された場合は、同じ方法でその正確な承認バインディングを確認します。

```groovy
verifyMigrationSnapshotFailureReport {
    reportFile = layout.buildDirectory.file('reports/customer-snapshot-failure.json')
    approvalFile = layout.buildDirectory.file('migration-approvals/customer.json')
}
```

障害検証者は、記録されたフェーズと時系列もチェックします。 `POST_COMMIT_FINALIZATION` と `SUCCESS_REPORT_WRITE` は両方とも、ターゲット データベースの作業がコミットされたことを意味します。後者は、具体的には、通常の成功成果物を公開できなかったことを意味します。

