# MySQL SQL 世代の回帰 {#mysql-sql-generation-regressions}

MySQL Dialectとその MariaDB および Aurora MySQL サブクラスは、以下を生成するようになりました。

- 一時テーブルをクリアし、操作がトランザクションに参加できるように DELETE の既存の使用を維持するための `DELETE FROM table`。
- ポータブル `DataType.UUID` の `BINARY(16)` は、既存のバイナリ JDBC ハンドラーと一致します。モデルタイプはUUIDのままです。
- `TINYBLOB` は、ネイティブ TINYBLOB 列を再作成するときに、BLOB に拡張するのではなく、255 バイトの容量を保持します。
- 変更可能な列がない場合の `ON DUPLICATE KEY UPDATE` の列の自己割り当て。生成された列は除外され、`updateableColumn` 構成が尊重されます。通常の MERGE 割り当ては変更されません。

no-op 割り当てでは、依然として MySQL の重複キー UPDATE 操作が使用されます。 UPDATE トリガーとドライバーの影響を受ける行の規則は引き続き適用されます。この変更により、どの一意キーの競合がその操作をトリガーするかは変わりません。

パブリック Java API、構成形式、依存関係、およびリゾルバー境界は変更されていません。 UUID DDL は、サポートされていないネイティブ型から既存のバイナリ表現に変更されます。既存のデータベース オブジェクトは自動的には変更されません。本番環境の変更は `sqlapp-core-mysql` に限定されます。 MariaDB および Aurora MySQL モジュールは、継承された動作の回帰テストを追加します。

## 検証 {#validation}

回帰テストは、実装が変更される前に追加されました。修正前は、MySQL、MariaDB、Aurora MySQL の 4 つの欠陥すべてで失敗していました。

MySQL SQL 世代のテストは、基本 5.x Dialect、5.6.4、5.6.5、5.7、8.0、8.0.1、8.4、および 9.0 をカバーします。 MERGE のケースには、単一キーと複合キー、キーと一緒に生成された列、引用符で囲まれた識別子、明示的に除外された更新が含まれます。 MariaDB テストは、代表的な 10.x、11.x、および 12.x バージョンをカバーします。 Aurora テストは、8.0 および 8.4 互換性Dialectをカバーします。

Java 25 およびリポジトリ ラッパーを使用して、関連するモジュール スイートを実行します。

```powershell
.\gradlew.bat :sqlapp-core-mysql:test :sqlapp-core-mariadb:test :sqlapp-core-aurora-mysql:test --offline --console=plain
```

2026-11-17 では、これらのスイートは MySQL 335 テスト、MariaDB 103 テスト、および Aurora MySQL 23 テストに合格し、失敗、エラー、テストのスキップはありませんでした。

生成したSQLは、MySQL 5.7.44、8.0.46、8.4.11とMariaDB 11.4.12を使う、ネットワークから分離した使い捨てのローカルコンテナー上でも実行しました。BINARY(16)/TINYBLOBのカタログ上の型、保存されたバイナリの長さ、キー列のみ・複合キーによるMERGEの挿入と再実行、生成列の値、重複するMERGEで更新対象から除外したペイロードの保持、一時テーブルの消去とロールバックを確認しました。MariaDBでの実行には、MySQL 8.4のDialectが生成した共通のSQLを使用しました。独自のレジストリーパスはMariaDBの単体テストで確認しています。既存のイメージのみを使い、ポートの公開や永続ボリュームは使用せず、テスト用コンテナーは終了後に削除しました。

外部データベースや実際の Aurora クラスターは使用されませんでした。 MySQL 9.x および古い 5.x 境界は、ライブ サーバーではなく SQL 世代を通じてチェックされました。
