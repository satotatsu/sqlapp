# MySQL TEXT タイプ境界 {#mysql-text-type-boundaries}

MySQL、MariaDB、および Aurora MySQL Dialectは、次の TEXT タイプの容量を登録します。 `LONGVARCHAR` と要求された長さから型を生成するとき、Dialectはそれに対応できる最小の登録済み型を選択します。

 | 種類 | 登録最大値 | 
|---|---:|
 | TINYTEXT | 255 | 
 | TEXT | 65,535 | 
 | MEDIUMTEXT | 16,777,215 | 
 | LONGTEXT | 4,294,967,295 | 

特に、要求された長さの 16,777,216 では、`MEDIUMTEXT` ではなく `LONGTEXT` が選択されます。これらはストレージの上限であり、すべてのキャラクタ セットでこれだけの数のキャラクタを格納できることを保証するものではありません。マルチバイト文字は実効容量を減らします。パケット制限や利用可能なメモリによっても、大きな値が制限されます。 [MySQL 文字列型リファレンス](https://dev.mysql.com/doc/refman/8.4/en/string-type-syntax.html)を参照してください。

これにより、すべての MySQL 派生Dialectによって継承される MEDIUMTEXT および LONGTEXT の登録が修正されます。パブリック API、構成形式、または明示的に指定されたネイティブ型名は変更されません。また、利用可能な最大の型を超えるリクエストに対する厳密な検証は追加されません。

## MySQL バージョンの解像度 {#mysql-version-resolution}

MySQL 8.1 から 8.3 は、最も近い先行実装である `MySql8019` を使用します。 MySQL パッチ バージョンが不明な 8.0.0 および 8.0 は `MySql800` を保持します。 8.0.1 および 8.0.18 までのパッチ バージョンは `MySql801` を使用します。 8.0.19以降は`MySql8019`を使用します。 MySQL 8.4 以降の 8.x バージョンは `MySql840` を保持し、9.x は `MySql900` を保持します。

`MySql801` は、`MySql800` を超える動作を追加しません。 `MySql8019` は [MERGE 行エイリアスの構文](mysql-merge.md) を有効にします。 MariaDB および Aurora MySQL は、独自のリゾルバー境界を保持します。
