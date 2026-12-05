# SQL世代の共有レビュー {#shared-sql-generation-review}

2026-11-27 時点のステータス: このレビューはユーザーのリクエストにより現在終了しています。最新の修正が実装されています。以下に説明するように、より広範な検証は依然として制限されています。これは、最新の完全なテスト実行が合格したという主張ではありません。

## 最新の修正と検証済みの範囲 {#latest-fixes-and-verified-scope}

- 条件ベースの `UPDATE_TABLE`、`UPDATE_FOR_APP`、および `DELETE_FOR_APP` は、使用可能なキーのないテーブルをサポートします。通常のキー付き UPDATE および DELETE には引き続き使用可能なキーが必要であり、使用可能なキーは UPDATE の割り当てから除外されたままになります。
- ルート行 DELETE は、複数の祖先レベルにわたって親エイリアスを割り当て、ルート行述語をルート エイリアスで修飾します。
- 以下のフォーカスされたコマンドは 7 つのテストすべてに合格しました。これには、新しい回帰テストと既存の親行 DELETE テストが含まれます。新しい実行テストでは、メモリ内の HSQLDB データベースを使用して、2 レベル、3 レベル、および 4 レベルの関係を検証します。削除は選択したルートに限定され、空のルート リストは削除されません。

```powershell
.\gradlew.bat :sqlapp-core:test --tests 'com.sqlapp.data.db.sql.ConditionBasedSqlFactoryTest' --tests 'com.sqlapp.data.db.sql.DeleteByParentRowsFactoryTest' --offline --console=plain
```

## 検証の制限事項 {#verification-limitations}

- 最新の `:sqlapp-core:test --offline --console=plain` の実行は、`sqlapp-core/build/test-results/test/binary/in-progress-results-generic.bin` の `java.nio.file.NoSuchFileException` で結果ファイルを処理中に失敗しました。ファイルが見つからない原因は特定されていません。最新の修正を完全に検証されたものとして扱う前に、完全な実行を繰り返す必要があります。
- 計画されていた PostgreSQL、HSQLDB、SQLite、SQL 生成テスト、および `GenerateSqlDialectOptionsTest` / `TransferSchemaSqlScriptTest` コマンド テストは、これらの最新の修正では実行されませんでした。自動承認レビューでは、使用制限によりレビューが完了できないため、起動が拒否されました。これはレビューサービスの失敗であり、その行為が安全でないと判断したわけではありません。
- 以前に成功したフルコアおよび依存モジュールの実行は、これらの最新の修正よりも前に行われたものであり、残りの検証の代わりにはなりません。
- 外部データベースまたは運用データベースにはアクセスしませんでした。ベンダー データベースのライブ検証は完了範囲外のままです。

## 遅延ビューカラムの調査 {#deferred-view-column-investigation}

ビュー生成の変更は行われませんでした。 `SELECT id AS renamed FROM items` などのステートメントはビュー列名をすでに保持しているため、モデル化された列リストを無条件に出力することは正当化されません。

モデル化された列 `renamed` とステートメント `SELECT id FROM items` を合成的に組み合わせると、モデル化された列名のないビューが生成されます。これをデータベースのラウンドトリップ障害として分類する前に、サポートされている MetadataReader が、明示的な列リストで定義された有効なビューに対して実際にその組み合わせを返すかどうかを確認してください。リーダーがエイリアスまたは完全な CREATE 定義を保持している場合、そのパスは影響を受けません。リーダーまたは SQL ジェネレーターに変更が必要かどうかを判断する前に、具体的なリーダーとデータベースのバージョンを調査してください。
