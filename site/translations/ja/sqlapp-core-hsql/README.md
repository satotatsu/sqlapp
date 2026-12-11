# HSQLDB Dialect {#hsqldb-dialect}

## 明示的なチェックポイント {#explicit-checkpoints}

HSQLDB 2.xでは、`dialect.createSqlFactoryRegistry().createSqlRequired(SqlType.CHECKPOINT)`で接続中のDBのチェックポイントSQLを生成できます。返される操作は1件で、`CHECKPOINT`とタグ付けされ、単純な`CHECKPOINT`を含みます。CatalogとTableのターゲットは未対応です。DBの切り替えやモデル名からのDB推測は行いません。

factoryはSQLの生成だけを行います。実行、権限、接続、トランザクションは呼び出し元の責任です。DB本来のチェックポイントの意味に従い、トランザクション、シャットダウン、圧縮の文を追加しません。高度な形式（`SYNC`、`DEFRAG`、期間）は自動選択しません。[HSQLDBのチェックポイント文書](https://www.hsqldb.org/doc/2.0/guide/management-chapt.html)を参照してください。

HSQLDBのCHECKPOINTは、実行セッションの現在のトランザクションをコミットします。ロールバック可能な状態を保つ必要のある処理内では実行しないでください。他のセッションのコミットやロールバックを待つ場合があります。破棄可能なファイルDBを使ったテストで、HSQLDB 2.7.4のコミット動作を検証しています。
