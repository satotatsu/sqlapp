# MySQL ファミリ TINYINT(1) の値 {#mysql-family-tinyint1-values}

TINYINT(1) 列が 2、-1、または 127 などの数値を保持する必要がある場合は、ソース接続で `mysql.tinyInt1Mapping=NUMERIC` を使用します。同じオプションは、MySQL、MariaDB、および Aurora MySQL Dialectでもサポートされています。既存のアプリケーションおよび Schema 表現との互換性のために、デフォルトは `BOOLEAN` のままです。

```groovy
dataSource {
    dialectOptions.put('mysql.tinyInt1Mapping', 'NUMERIC')
}
```

データ ソース YAML ファイルでは、既存の `dialect` セクションが使用されます。

```yaml
dialect:
  mysql:
    tinyInt1Mapping: NUMERIC
```

Java 発信者または切断された SQL 世代の場合:

```java
var dialect = DialectResolver.getInstance().getDialect(
    "mysql", 8, 4, 0, Map.of("mysql.tinyInt1Mapping", "NUMERIC"));
// Existing schemas can select the same dialect variant:
var configured = DialectResolver.getInstance().applyDialectOptions(
    dialect, Map.of("mysql.tinyInt1Mapping", "BOOLEAN"));
```

 | 設定 | 物理的に署名された TINYINT(1) メタデータ | Java値 | 
|---|---|---|
 | `BOOLEAN` (デフォルト) | `DataType.BOOLEAN` | `Boolean` | 
 | `NUMERIC` | `DataType.TINYINT` | `Byte`、-128 から 127 を保持 | 

TINYINT UNSIGNED は `DataType.UTINYINT` のままです (`Short`、0 ～ 255)。 JDBC の読み取りと数値 TINYINT の読み取りは、どちらのモードでもドライバーの Boolean 変換をバイパスするようになりました。これにより、Schema モデルがすでに数値であるにもかかわらず、符号なし列に対して Boolean を返す MariaDB Connector/J も修正されます。 NULL は `wasNull` を通じて保存されます。予期しない範囲外の数値結果は、絞り込み/切り捨てではなく SQLDataException を発生させます。

入力された数値の読み取りは、Connector/J の `tinyInt1isBit` および `transformedBitIsBoolean` 設定とは無関係です。 `tinyInt1isBit=false` の設定のみは、NUMERIC メタデータ モードの代わりにはなりません。従来の BOOLEAN 列は、行ストレージに到達する前に Integer 2 を null に変換できます。 `tinyInt1isBit=true` では、従来の Boolean 読み取りにより、代わりに 2 が true に減らされ、1 として書き戻される場合があります。

オプション **ソースのメタデータと行を読み取る前に** を適用します。行、CSV または Schema XML ですでに変換されている値を回復することはできません。 BOOLEAN として明示的にモデル化された既存の Schema XML 列は Boolean のままです。メタデータを再生成するか、値を読み取る前に意図的な列オーバーライドを適用します。接続不要の `applyDialectOptions` は正しいバリアントを選択します。格納されている Schema 列の型を再解釈したり、以前の変換を元に戻したりすることはありません。

MySQL/MariaDB BOOLEAN および BOOL は、TINYINT(1) の物理エイリアスです。したがって、NUMERIC モードは、そのようなデータベース列も数値として読み取ります。元の宣言ではアプリケーションの意図を確実に区別できません。明示的な `DataType.BOOLEAN` および `BOOLEAN`/`BOOL` SQL 生成は引き続き利用可能です。共有 BooleanConverter、XML/構成 Boolean 解析、または既定の Boolean 変換ポリシーの変更は含まれません。厳密な Boolean 検証と将来の既定の変更は、互換性を個別に決定します。

構成されたバリアントは、同じデータベース製品、具体的なバージョン、および次のバージョンのチェーンを保持します。それらのタイプ コレクションと同等のアイデンティティは既定のバリアントから分離されているため、あるソースのモードを選択しても、別のソースのデフォルトが変更されることはありません。不明なオプション、無効な値、大文字と小文字が異なるだけの重複したオプション名は、明示的に失敗します。

## 検証 {#verification}

最初に回帰テストが追加されました。未変更のコードは、サポートされていない数値モードと非可逆数値ハンドラーに関する 5 つのテストに不合格でした。追加されたチェックでは、NULL、符号付き/符号なし境界、列ラベル/インデックス、数値範囲の失敗、大文字と小文字を区別しない構成、無効なオプション、製品/バージョンの保持、次のバージョンのチェーン、独立した等価性/構成のアイデンティティもカバーされます。

Java 25、リポジトリ Gradle ラッパー、オフライン:

```
.\gradlew.bat :sqlapp-core-mysql:test --tests '*MySqlTinyIntMappingTest' :sqlapp-core-mariadb:test --tests '*MariadbTinyIntMappingTest' :sqlapp-core-aurora-mysql:test --tests '*AuroraMySqlTinyIntMappingTest' --offline --console=plain
.\gradlew.bat :sqlapp-core-mysql:test :sqlapp-core-mariadb:test :sqlapp-core-aurora-mysql:test --offline --console=plain
```

3 つのDialectモジュール スイートが合格しました: 536 は成功したテスト、8 つの既存の DB のみのジオメトリ テストはスキップされました (404 MySQL / 114 MariaDB / 26 Aurora 合計ケース)。共有リゾルバー/コンバーターおよびコマンド構成/SQL オプション チェックが追加されました。 31 成功テスト: 最終関連スコープでの 567 成功、失敗なし。フォローアップコマンドは次のとおりです。

```
.\gradlew.bat :sqlapp-core:test --tests '*DialectResolverTest' --tests '*ConverterRegressionTest' :sqlapp-command:test --tests '*GenerateSqlDialectOptionsTest' --tests '*DataSourceConfigFilesTest' --offline --console=plain
```

ライブプローブは、使い捨てローカル MySQL 5.7.44/8.0.46/8.4.11 および MariaDB 10.5.29/11.4.12/11.8.8、コネクタ/J 9.7.0 / MariaDB コネクタ/J 3.5.9 を使用します。ターゲットごとに渡される 2 つのドライバー フラグの 4 つの組み合わせ: 32 は、8 つのサーバー/Dialectターゲットにわたってプロファイルします。使い捨て容器はすべて撤去されました。明示的な Aurora MySQL 8.0/8.4 Dialectは、アップストリーム MySQL 8.0/8.4 に対して実行されます。実際の AWS Aurora クラスターは使用できません。サポートされている古いリリース、MySQL 9 および MariaDB 12 にはリゾルバー/ユニットのカバレッジがありますが、使用可能なローカル DB イメージはありません。

ライブ パスは、メタデータリーダー -> ResultSetRowIteratorHandler -> 行 -> 通常の JDBC INSERT および LOAD DATA -> SQL 数値の再読み取りです。これには、BOOLEAN エイリアス、TINYINT(4)、符号付き -128/-1/0/1/2/127、符号なし 0/1/2/127/255 および NULL が含まれます。すべてのソース/ターゲット値は、SQL null の安全な等価性と比較されます。

プローブソース、ランナー、およびバージョンごとのログ: `C:/Users/satot/.codex/visualizations/2026/11/17/01a1e752-547f-7360-b6ee-49e6314aacb1/mysql-tinyint-fix/`。外部/実稼働データベースや永続ボリュームは使用されません。
