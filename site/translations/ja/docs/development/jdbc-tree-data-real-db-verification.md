# JDBC ツリー データ セッションの実データベースの検証 {#jdbc-tree-data-session-real-database-verification}

[ドキュメント一覧](../README.md) · [セクション一覧](README.md)

次のテストは、Java 21 および Gradle ラッパーを使用して 2026-10-08 で実行されました。使い捨てのテストコンテナはローカルの Docker イメージを使用しました。既存のデータベース、実稼働データ、永続ボリュームは使用されませんでした。テストは、コンテナ内にフィクスチャ テーブルを作成および削除します。その後実行され続けた検証コンテナはありませんでした。

 | 画像 | テストクラス | 合格 | 
| --- | --- | ---: |
 | `postgres:18.4` | PostgresJdbcTreeDataSessionTest | 10 | 
 | `mysql:8.4` | MySqlJdbcTreeDataSessionTest | 9 | 
 | `mariadb:11.8` | MariadbJdbcTreeDataSessionTest | 9 | 
 | `gvenzl/oracle-free:23-slim-faststart` | OracleJdbcTreeDataSessionTest | 10 | 
 | `mcr.microsoft.com/mssql/server:2022-CU20-ubuntu-22.04` | SqlServerJdbcTreeDataSessionTest | 2 | 

最終的な実行では、失敗、エラー、スキップされたテストはなく、すべての 40 テストに合格しました。イメージタグは使用されたターゲットを記録します。可変タグは、将来のコンテンツを固定しません。

## 適用範囲 {#coverage}

既存のテストは、生成されたキーの取得と親子キーの伝播、明示的な ID 値、複数のルート バッチ、不均等な子の数、別の接続からのコミットの可視性、および各テスト クラスに適用可能なオープン SELECT による階層 INSERT をカバーしています。適用範囲は製品によって異なります。既存の SQL Server テストは、オープン SELECT を含む階層 INSERT をカバーします。

5 つの製品すべてに `testSessionSelectCursorSurvivesPeriodicCommitsAndFinalPartialBatch` が含まれるようになりました。 `rootBatchSize = 2` および `commitEveryRootBatches = 1` を使用して 3 つの親と 6 つの子を読み取り、更新し、次のことを確認します。

- セッションのルート SELECT は、中間コミット後も引き続き使用できます。
- 子の SELECT は各バッチ内の親と一致し、3 つの親と 6 つの子すべてを処理します。
- 1 つの親を含む最後のバッチが処理され、2 つの完了したバッチと 2 つのコミットが生成されます。
- 親と子の両方の更新がデータベースに保存されます。

最初の実行では、既存の SQL Server テストに欠落している `autoCommit=false` 設定が明らかになり、現在の API の前提条件に失敗しました。テスト設定が修正され、再実行に合格しました。追加されたテストの最初のコンパイルでは、Oracle フィクスチャの初期化引数を修正することも必要でした。この検証には製品コードの変更は必要ありませんでした。

## テストを再実行する {#rerunning-the-tests}

Docker を使用可能な状態でリポジトリ ルートから実行します。既定の構成では、コンテナーの再利用が無効になり、その後テスト コンテナーが停止および削除されます。

```powershell
.\gradlew.bat :sqlapp-core-dialect-test:dockerTest `
  --tests '*PostgresJdbcTreeDataSessionTest' `
  --tests '*MySqlJdbcTreeDataSessionTest' `
  --tests '*MariadbJdbcTreeDataSessionTest' `
  --tests '*SqlServerJdbcTreeDataSessionTest' `
  --tests '*OracleJdbcTreeDataSessionTest' --console=plain
```

結果は `sqlapp-core-dialect-test/build/reports/tests/dockerTest/index.html` および `sqlapp-core-dialect-test/build/test-results/dockerTest/` で入手できます。

DB2、Firebird、Informix、SAP HANA などの他の製品、他のバージョン、フォールト挿入、同時競合、およびパフォーマンス測定は、この実行の範囲外でした。追加されたテストは、定期的なコミットと SELECT の継続性をカバーします。子カーソルとカスタム SELECT の 3 つの H2 回帰はすべての製品に移植されません。
