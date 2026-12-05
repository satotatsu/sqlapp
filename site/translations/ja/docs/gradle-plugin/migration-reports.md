# 移行レポート Gradle タスク {#migration-report-gradle-tasks}

[ドキュメント一覧](../README.md)

### `generateBulkMigrationOperationalReport` {#generatebulkmigrationoperationalreport}

このタスクは、Java または Gradle プラグインで `BulkMigrationJobPlan` をアセンブルするビルドを対象としています。 `plan` とそれに対応する読み取り専用 `BulkMigrationJobStatus` を設定してから、`targetFile` を設定します。 `maintenanceState` および `progress` はオプションです。このタスクは JSON スナップショットのみを書き込みます。移行の実行、チェックポイントの変更、メンテナンスの回復は行いません。すべての複合値は、2 番目の移行計画ファイル形式ではなく、プログラムによるプロパティであり、ストアが Gradle の外部で変更される可能性があるため、タスクは意図的にビルド キャッシュ可能ではありません。オプションの `maxOperationalReportFileSizeBytes` は、生成された JSON を境界付けします。このコマンドは、レポートの書き込みと再読み取りをアトミックに行い、解析されたモデルを比較して、受け入れられた SHA-256 フィンガープリントを公開します。

### `generateBulkMigrationJobRepairPlanReport` {#generatebulkmigrationjobrepairplanreport}

このタスクは、プログラムでアセンブルされた `BulkMigrationJobRepairPlan` を承認および監査 JSON ファイルに書き込みます。 `plan`と`targetFile`を設定します。行の再生、UPSERT の実行、データベースの変更は行いません。計画は、タスクがレポートを書き込む前にデータベース/プロバイダーのプリフライトと依存関係の順序付けを実行する `BulkMigrationJobRepairPlanner` ですでに作成されている必要があります。

```groovy
generateBulkMigrationJobRepairPlanReport {
    plan = assembledRepairPlan
    targetFile = layout.buildDirectory.file('reports/migration/repair-plan.json')
    maxRepairPlanReportFileSizeBytes = 2 * 1024 * 1024L // optional
}
```

生成されたレポートはアトミックに書き込まれ、境界バイトのスナップショットから読み取られて、要求されたモデルと比較されます。このコマンドは、承認されたレポートとその SHA-256 フィンガープリントを承認ワークフロー用に公開します。

