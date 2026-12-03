# 分析用DBのスキーマメタデータ

共通Schemaモデルは、任意の制約強制状態、匿名の複合型、テーブル保存情報を保持します。
これらはXML、clone、等価性、スキーマ差分の対象です。属性のない既存XMLは未指定値として
読み込め、未指定値は出力されません。新しい属性を旧版sqlappで読み込める保証はありません。

## 制約の強制状態 {#constraint-enforcement}

`Constraint.getEnforced()`はnullableな`Boolean`を返します。`true`はDBが制約を強制し、
`false`は情報として宣言される制約、`null`は不明または未指定です。
`enable`、`deferrability`とは独立しています。既存データの検証済み状態や、
オプティマイザが信頼できる状態は表しません。キー宣言だけから強制状態を推定しません。

DatabricksのPK/FK Readerは`enforced=false`を設定します。DatabricksのSQL生成は、
強制を指定したPK/FKと、非強制を指定したCHECKを拒否します。既存の
`databricks.enforced`もSQL生成時に受け付けますが、共通値との矛盾はエラーにします。
共通の制約Factoryは、Dialectによる実装がない非強制制約を拒否します。

## 匿名の複合型 {#anonymous-nested-types}

`AbstractColumn.getTypeStructure()`は匿名型の再帰構造を任意で保持します。
名前付きのスキーマ`Type`や元の`dataTypeName`とは別の情報です。
スカラーの末端型名はDB固有の表記を保持するため、DB間の型の自動変換機能ではありません。

```java
TypeStructure payloadType = TypeStructure.struct(List.of(
    new TypeStructure.Field("tags", TypeStructure.list(TypeStructure.scalar("VARCHAR"))),
    new TypeStructure.Field("scores", TypeStructure.array(TypeStructure.scalar("INTEGER"), 3))));
Column payload = new Column("payload")
    .setDataType(DataType.OTHER)
    .setTypeStructure(payloadType);
```

不変の構造として、`SCALAR`、可変長`LIST`、固定長`ARRAY`、`MAP`、順序付きの`STRUCT`
フィールド、名前付き`UNION`選択肢を扱えます。フィールドのnull許可状態にはnullableな
`Boolean`を使い、`null`は不明を表します。フィールド名の重複、引数個数の不整合、
正でない固定長はエラーです。通常はファクトリメソッドで作成し、リストは防御的にコピーします。

XMLでは任意の`typeStructure`属性に簡潔なメタデータ表記を保存します。
スカラー名とフィールド名を二重引用符で囲み、内部の引用符は二重化します。
`TypeStructure.parse()`は`toString()`の出力表記を読み込みます。
この表記は実行用SQLではありません。解析時のネスト上限は128段です。
元の`dataTypeName`もDB固有の再作成用に保持します。
既存のJDBC・bulk値転送は引き続き`dataTypeName`を使うため、複合値を転送するときは
保持してください。構造情報だけで新しい行データのcodecを追加するものではありません。

Databricksの可変長ARRAYは`LIST`に対応します。DuckDBは`T[]`と`T[n]`を区別し、
MAP、STRUCT、UNIONのメンバーも保持します。両DBの列Readerは複合型に構造を追加します。
SQL Builderは、構造だけから対応する型を生成するか、既存の型名との一致を検証したうえで
その表記を保持します。型を編集するときは元の型名も更新するかクリアしてください。
Databricksは固定長ARRAYとUNIONを拒否します。DuckDBは型構文で表せない
ネストしたフィールドの明示的なnull許可状態を拒否します。
未対応のスカラー型生成は、任意のSQLを出力せずエラーにします。
他の共通SQL Builderで型構造を使うにはDialectの実装が必要です。
DuckDBは、具体的なスカラーの`dataType`や`arrayDimension`と矛盾する構造DDL型も拒否します。
既存の正確なINTERVAL配列表現は引き続き利用できます。


ClickHouse 24.8以降はArray、Map、名前付きTupleをLIST、MAP、STRUCTへ対応付けます。
SQL Builderは共通構造からこれらの形を生成し、ネイティブ型名、具体的なスカラー型、
従来の配列次元数との矛盾を拒否します。複合列にはOTHERとnullable=falseを使います。
スカラーの末端にはラッパー、Enumラベル、精度、タイムゾーンのネイティブ表記を保持します。
位置指定のTupleや特殊型はネイティブ式のままとし、フィールド名やunionタグを推測しません。
構造からの生成では固定長ARRAY、名前付きUNION、フィールドの明示的なnull許可状態を
拒否します。Tupleフィールドのnull許可にはネイティブのNullable末端型を使います。
既存のJDBC/RowBinary値codecにはネイティブ型名を保持し、編集した列構造から再生成するときは
テーブルの完全なdefinitionをクリアしてください。読み取りのSQLクエリは増えません。
24.8と25.8のDockerテストでネイティブ定義・XML・モデルからの再作成を検証します。
ClickHouseの列ALTERも、同じ型レンダラーと矛盾検査を使って構造の変更を扱います。
構造を編集するときはネイティブ型名も更新するかクリアしてください。読み取ったテーブルを
意図的にモデルの差分として比較する場合は、両スナップショットの完全なdefinitionを
クリアします。ALTERにはDBの変換規則が適用されます。生成処理は無損失変換を検証せず、
複数列の操作を1つのトランザクションにもまとめません。両対応バージョンで
Array・Map・Tupleの要素型を拡張し、元の値が保たれることをテストします。

ClickHouseのINSERT_ROWSも型付きネイティブ値に対応し、1つのINSERT内で行ごとの
SELECT/UNION ALLを使います。各分岐は列情報を持つネイティブ読み取り式を保持し、
Variant/Dynamicのタグと集約状態を維持します。入力テーブルにはネイティブ型名と、
JDBC読み取りプロジェクションなどから得た、件数を制限した型付き行集合を保持してください。
生成列と除外指定列は含めません。空の行集合、ネイティブ型名の欠落、バイナリの型ヘッダーの
不一致は明示的なエラーです。既存APIで共通テンプレートを評価します。

```java
var node = dialect.createSqlFactoryRegistry()
    .createSqlNodes(table, SqlType.INSERT_ROWS).getFirst();
var handler = new JdbcHandler(node);
handler.setDialect(dialect);
handler.execute(connection, table.getRows());
```

これは1つの文であり、自動チャンク分割・再試行・追加のトランザクション保証はありません。
大量データやストリーミングコピーにはBulkInsertResolverを使います。両ClickHouseバージョンで、
NULL、空コンテナ、不正UTF-8、FixedStringのパディング、ナノ秒日時、生成列を含む
行全体のRowBinaryを比較します。

## テーブル保存情報 {#table-storage}

任意の`Table`プロパティは、それぞれ異なる情報を表します。

| プロパティ | 意味 |
| --- | --- |
| `storageManagement` | `MANAGED`または`EXTERNAL`。未指定は不明 |
| `tableFormat` | Delta、Icebergなどのテーブル形式 |
| `fileFormat` | Parquet、ORCなどのファイル形式 |
| `storageLocation` | DB固有の保存URIまたはパス。認証情報の保存先ではない |

```java
Table events = new Table("events")
    .setStorageManagement("EXTERNAL")
    .setTableFormat("DELTA")
    .setStorageLocation("s3://example-data/events");
events.getColumns().add(new Column("id").setDataType(DataType.BIGINT));
```

これらは`TableType`、`TableDataStoreType`、tablespace、パーティショニングを置き換えません。
DB固有のチューニング設定は`Specifics`に残します。Phoenixのsalting、column family、
WAL設定、トランザクションプロバイダを一般的な分散配置やクラスタリングとは解釈しません。

Databricks Readerはテーブルメタデータから管理方式と形式を、取得済みの完全DDLから保存場所を
設定します。追加のメタデータクエリはありません。Databricksの作成では完全な`definition`が
引き続き優先されるため、モデルを編集してSQLを生成するときはクリアしてください。
複合型や制約の編集にも同じルールが適用されます。テーブル形式・種別の互換性のために
元のDB固有情報も保持し、明示的な共通値との矛盾はエラーにします。

モデルからDatabricksを作成する場合、保存情報の未指定時はmanaged Deltaになります。
外部テーブルの作成には、明示的なexternal管理方式と保存場所の両方が必要です。
未対応の形式やオプションには完全なDB固有DDLを指定します。
Databricksの単一のUSING形式では、テーブル形式とファイル形式の両プロパティを表現できません。
共通の自動ALTERによる保存情報の変更は拒否し、明示的な確認済みDDLを求めます。
共通CREATE FactoryもDialectが実装するまで保存情報を拒否し、黙って欠落させません。

DatabricksのResolverとバージョン境界は維持します。テーブルReaderは引き続き
Runtime 10.4 LTS以降を対象とし、キー制約の既存バージョン判定も維持します。
DuckDBの型構造読み取りは既存の型メタデータを使い、新しいカタログ列やResolverの
バージョン要件を追加しません。未対応の組み合わせは完全なDB固有定義で保持します。


## 物理配置 {#physical-layout}

物理クラスタリング、ノード間の分散配置、パーティション変換は独立した任意のメタデータです。
インデックスを作成したり、Phoenixのsaltingを別の意味に解釈したりしません。
配置情報が未指定なら、従来の出力と既存XMLのデフォルトを維持します。

```java
Table events = new Table("events");
events.getColumns().add(new Column("customer_id").setDataType(DataType.BIGINT));
events.getColumns().add(new Column("event_time").setDataType(DataType.TIMESTAMP));
events.setClustering(Clustering.byColumns("customer_id"));
```

Verticaでは、同じテーブルに分散配置とパーティション式も設定できます。

```java
events.setDistribution(Distribution.hash("customer_id"));
events.setPartitioning(new Partitioning()
    .setExpression("date_trunc('day', event_time)"));
```

この例は独立した設定を示すもので、対象Dialectによっては組み合わせが禁止されます。
特にDatabricksのliquid clusteringとパーティショニングは併用できません。
式の構文は対象Dialectに属し、DB間で自動変換されません。

クラスタリングには`EXPLICIT`、`AUTO`、`NONE`モードと、任意の`LIQUID`または`SORTED`
方式があります。通常は`Clustering.byColumns(...)`を使います。高度な用途では
`Clustering.automatic()`、`Clustering.none()`、列キーに代わる式を選択できます。
`Distribution.hash(...)`はHASHキー、`Distribution.replicated()`は複製を指定します。
モデルは分散方式として`ROUND_ROBIN`、`AUTO`、`NONE`、`EXPRESSION`も保持できます。
DB固有のsegmentation式には`EXPRESSION`を使い、HASHキーの列リストを推測しません。
任意の`bucketCount`は正の値で、HASH分散だけで使えます。PhoenixのSALT_BUCKETSとは別です。
現時点のSQL生成では、表現できないbucket数を拒否します。

キーは所有するTableの列に解決し、不明な列や重複したキーはエラーにします。
配置オブジェクトの所有者は一つです。別の所有者へ渡す前にcloneしてください。
XML・clone・差分はキーの順序、ソート方向、方式、モード、式を保持します。
同じ列集合でも順序の変更は差分です。新しい配置オブジェクト以外では、
既存の参照列コレクションの比較動作を維持します。

`Partitioning.getExpression()`は、既存のパーティション種別と列キー表現の代替です。
対応DBの日付変換やbucket構文を含む完全なパーティションキー式を保持します。
パーティション種別や列キーとの併用はエラーです。名前付き範囲、パーティション数、
サブパーティション設定を式から推測しません。共通モデルで独自の移植用変換言語を作ったり、
任意のDB固有SQLから列参照を推測したりしません。

Databricksは取得済みのCREATE定義からクラスタリングを読み込みます。
単純なキーは列参照にし、通常の列として表せないネストしたキーやDB固有キーは式で保持します。
モデルからの作成はRuntime 13.3 LTS以降の明示的なliquid clusteringに対応します。
自動クラスタリングは解決したRuntime情報から15.4以降と確認できる場合に対応し、
その根拠がない保守的なプロファイルでは拒否します。CREATE時のNONEはクラスタリング句を省略します。
DB固有の式や未対応形式には引き続き完全DDLが必要です。
[Databricksのクラスタリング構文](https://docs.databricks.com/aws/en/sql/language-manual/sql-ref-syntax-ddl-cluster-by)を参照してください。

Verticaのモデルからの作成では、明示的なソートクラスタリングをORDER BY、HASHまたは
DB固有式の分散をSEGMENTED BY ... ALL NODES、複製をUNSEGMENTED ALL NODES、
パーティション式をPARTITION BYとして生成できます。CREATE TABLEのソートは昇順の列キーのみを
受け付け、式、降順、null順序修飾は拒否します。
[VerticaのCREATE TABLE構文](https://docs.vertica.com/26.1.x/en/sql-reference/statements/create-statements/create-table/)を参照してください。
テーブルReaderは既存の
パーティション式メタデータを共通モデルにも保持し、旧来のDB固有情報も残します。
Projection Readerは既知のsegmentation式を`Projection.getDistribution()`に保持します。
unsegmentedフラグだけで複製や全ノード配置を推測しません。Projectionの完全な再作成は
引き続きDB固有の完全定義を使います。既存のカタログクエリと対応バージョン境界は変えません。
[Verticaのパーティショニングとsegmentation](https://docs.vertica.com/24.2.x/en/admin/partitioning-tables/partitioning-and-segmentation/)を参照してください。

共通CREATE・CREATE_TEMPORARY FactoryはDialectが未実装の配置指定を拒否します。
自動ALTERはクラスタリング、分散配置、パーティション式の変更を黙って省略せず拒否します。
完全なDB固有`definition`は、従来どおり補足的な配置情報より優先します。
DB固有DDLを編集・確認するか、対応するモデルからのテーブル生成を求める前にクリアしてください。
今回の変更によるモジュール依存やDB接続要件の追加はありません。
パーティションの維持管理Policyと従来のパーティションALTERの互換性は、
[TODO](TODO.md#partition-policy-and-existing-alter-behavior)で別途管理します。


## 検証 {#verification}

回帰テストは、制約強制の未指定・真・偽、XML・clone・差分、引用符を含むネスト名と固定長、
元の型名との矛盾、型SQL生成、Databricks保存情報の検証、未対応の自動ALTERを確認します。
既存DuckDBモジュールテストは組み込みDBを使います。
DatabricksとPhoenixの単体テストは実サーバー互換性を立証するものではありません。
外部DBの統合テストには別途承認が必要です。
