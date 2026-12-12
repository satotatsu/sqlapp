# MySQL MERGE SQL 世代 {#mysql-merge-sql-generation}

`SqlType.MERGE` は、単一の `INSERT ... ON DUPLICATE KEY UPDATE` ステートメントを生成します。 MySQL で定義されているように、主キーまたは一意キーの値が重複すると更新が発生する可能性があります。マージ キー列を選択すると、更新リストから除外する列が制御されます。サーバーの競合検出がそのキーに限定されるわけではありません。複数の一意のキーを持つテーブルの追加の拒否は実行されません。テーブル設計者は、引き続きこれらの一意性ルールに対して責任を負います。

## 挿入された行参照 {#inserted-row-references}

 | Dialect バージョン | 挿入された値への参照 | 
|---|---|
 | MySQL 前 8.0.19 | `VALUES(column)` | 
 | MySQL 8.0.19 以降 (8.1 ～ 8.3、8.4、9.x を含む) | 行と列のエイリアス (`sqlapp_new_row.sqlapp_value_1` など) | 
 | MySQL 8.0 パッチ バージョンが不明 | 古いパッチとの互換性のための `VALUES(column)` | 
 | MariaDB | `VALUES(column)` | 
 | Aurora MySQL 3.x / MySQL 8.0 および Aurora MySQL 8.4 | 行の別名 | 

MySQL は、[8.0.19](https://dev.mysql.com/doc/refman/8.0/en/insert-on-duplicate.html) で行エイリアスを導入し、[8.0.20](https://dev.mysql.com/doc/relnotes/mysql/8.0/en/news-8-0-20.html) で `VALUES(column)` 関数を非推奨にしました。挿入された行を提供する `VALUES (...)` 句は引き続きサポートされます。 Aurora MySQL 3.x は [MySQL 8.0.23の互換性](https://docs.aws.amazon.com/AmazonRDS/latest/AuroraUserGuide/AuroraMySQL.MySQL80.html) から始まります。

MySQL リゾルバーは、8.0.19 境界に `MySql8019` を使用します。通常のDialectチェーンと数値の TINYINT(1) Dialectチェーンの両方にこれが含まれます。これは付加的なDialectクラスです。既存のパブリック メソッドと構成形式は変更されません。サポートされている新しいバージョンでは、生成された SQL テキストが変更されますが、挿入/更新セマンティクス、オプティミスティック ロック式、および空の更新処理は保持されます。

挿入された行の別名は、ターゲットのテーブル名と一致する場合に変更されます。列の別名を個別に挿入すると、テーブルの列名との衝突が回避され、格納された行を参照する既存の非修飾式が保持されます。 MariaDB は、バージョン番号に関係なく、既存の構文を保持します。
