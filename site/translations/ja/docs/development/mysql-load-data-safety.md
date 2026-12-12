# MySQLファミリー LOAD DATA 安全性 {#mysql-family-load-data-safety}

## 範囲と動作 {#scope-and-behavior}

MySQL エグゼキューターは、共通の LOAD DATA 実装を所有するようになりました。 MariaDB は Connector/J 入力ストリーム バインディングのみをオーバーライドします。 Aurora MySQL は、MySQL エグゼキュータを継承します。共有 BooleanConverter、メタデータ タイプ マッピング、リゾルバー、または UPSERT マッチキー コントラクトの変更は含まれません。

- Boolean 値は `1` / `0` としてエンコードされます。 null は `\N` のままです。
- BIT 値は、モデル化された幅 (デフォルト 1、最大 64) に対して検証され、ユーザー変数を通じてロードされ、`CAST(CONV(...,2,10) AS UNSIGNED)` で変換されます。無効な値や幅の広い値は切り捨てられずに失敗します。 BIT(64) 符号なし最大値は、符号付き Java ロングを通過することはありません。
- バイナリ値は 16 進数/UNHEX 変換を保持します。 BigDecimal はプレーン 10 進テキストを使用します。
- エスケープ構文は `X'5C'` を使用し、`NO_BACKSLASH_ESCAPES` で動作します。
- `max_error_count=0` によって詳細が抑制されている警告を含め、すべての SQL 警告は失敗です。エグゼキューターは、ロード直後、無関係な SQL またはストリームの切り離しの前に、JDBC 警告とサーバー警告数をチェックします。
- 入力は完全に消費され、影響を受ける大きな行数がエンコードされた行数と等しくなければなりません。ステージング ロードの障害により、最終的な UPSERT DML が妨げられます。

## トランザクションと失敗契約 {#transactions-and-failure-contract}

パブリック エグゼキューターの署名、返されるロング カウント、および BulkOption のデフォルトは変更されません。 `useTransaction` のデフォルトは false です。したがって、警告検出により、自動コミット下で障害 **部分的な行がすでにコミットされた後** が報告される可能性があります。失敗は、自動的に再試行するように指示されるものではありません。

検証可能なInnoDBの移行先で、`useTransaction=true`に新たに対応しました。information_schemaへの1回の問い合わせで、ロード前に不明なエンジン、NDBを含む他のエンジン、一時テーブルを拒否します。自動コミットの初期値がtrueの場合、実行処理がトランザクションを開始し、ロードの検証とリソースの切り離し・クローズを行ってからコミットします。失敗時には、自身が所有するトランザクションだけをロールバックします。初期値がfalseの場合は、コミット、ロールバック、自動コミット設定の変更を一切行いません。復旧は呼び出し元の責任です。InnoDBの検査対象は移行先であり、トランザクションに含まれないトリガーの副作用までは対象にしません。同時に行われるDDLやエンジンの変更、トリガーによる書き込みには、アプリケーション側の調整が必要です。

SQLException メッセージには、エンコードされた/影響を受けたカウント、入力完了ステータスおよび結果 (AUTOCOMMIT、CALLER_TRANSACTION、ROLLED_BACK、ROLLBACK_FAILED、COMMIT_UNKNOWN、または COMMITTED) が含まれます。 JDBC SQLState/ベンダー コード、原因、およびクリーンアップの失敗は保持されます。ロールバックが失敗した後、自動コミットは復元されません (復元すると、残りの作業がコミットされる可能性があります)。コミットが失敗すると、その後のロールバックが成功した場合でも結果は不明です。コミット成功後のリセット失敗は、COMMITTED として明示的に報告されます。やみくもに再試行するのではなく、不確実な接続を検査/破棄します。

これは、LOAD DATA より前に行コンバーターによってすでに null に変換された値を回復しません。 TINYINT(1)/BooleanConverter ポリシーは、別個の互換性タスクのままです。

## 検証 {#verification}

最初に回帰テストが追加されました。11 の失敗が古いコードに対して再現されました。ストリームおよびエグゼキュータのテストは、Boolean/BIT/NULL、オーバーサイズの BIT、一致するカウントの警告、警告の詳細の欠落、不一致のカウント、不完全な入力、トランザクション所有権、コミット/リセットの不確実性、ロールバックとデタッチの失敗、コミット前のリソースのクリーンアップ、エンジンの拒否、ステージング障害の伝播をカバーします。既存のカタログ UPSERT テストは 2 倍になり、実際の入力消費量をシミュレートするようになりました。すべての 504 モジュール テストに合格しました (MySQL 370、MariaDB 109、Aurora MySQL 25)。

コマンド (Java 25、リポジトリ ラッパー、オフライン):

```
.\gradlew.bat :sqlapp-core-mysql:test --tests '*MySqlBulkDataInputStreamTest' --tests '*MySqlBulkInsertSafetyTest' --offline --console=plain
.\gradlew.bat :sqlapp-core-mysql:test :sqlapp-core-mariadb:test :sqlapp-core-aurora-mysql:test --offline --console=plain
```

使い捨てローカル Docker データベース: MySQL 5.7.44、8.0.46、8.4.11。 MariaDB 10.5.29、11.4.12、11.8.8。コネクタ/J 9.7.0 および MariaDB コネクタ/J 3.5.9。チェックには、Boolean/NULL、BIT(64) 最大値、NO_BACKSLASH_ESCAPES、所有者のコミットの成功、重複警告ロールバック、呼び出し元ロールバック、max_error_count=0、および挿入数と送信数が一致する場合でも切り捨て警告が含まれます。 Aurora Dialectは、上流の MySQL 8.0/8.4 に対して実行されました。実際の AWS Aurora クラスターは使用できませんでした。サポートされている古いリリースと MySQL 9 は、ローカル DB イメージとして利用できませんでした。新しいサーバー構文/バージョン境界は導入されません。外部/実稼働データベースまたは永続データベース ボリュームは使用されません。

プローブ ソース、引数ファイル、使い捨てコンテナ ランナー、およびバージョンごとのログ: `C:/Users/satot/.codex/visualizations/2026/11/17/01a1e752-547f-7360-b6ee-49e6314aacb1/mysql-load-data/`。
