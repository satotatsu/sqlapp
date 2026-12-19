# PostgreSQL スキーマオブジェクトのメタデータと再作成 {#postgresql-schema-object-metadata-and-recreation}

[開発指標](README.md) · [ロードマップ](roadmap.md)

PostgreSQL Catalog/Schema リーダーは、共有 Schema モデルに専用のコレクションがない追加のデータベース オブジェクトを保持します。これらは、`PostgresSchemaObjects.get(owner)` を介して型付き `PostgresSchemaObject` レコードとして公開されます。それらの信頼できる完全な DDL および補足属性は、所有する Schema または Catalog の既存の `specifics` エントリ `postgres.schemaObjects.v1` に保存されます。既存の Schema XML のシリアル化、クローン作成、および比較では、バージョン管理されたペイロードが保存されます。共有の XML 要素、依存関係、またはパブリック API は削除または変更されませんでした。

これは、PostgreSQL ローカルの表現であり、新しいデータベース間の照合、ポリシー、またはレプリケーション モデルではありません。既存の共有モデル クラスは、テーブル、ルーチン、ドメイン、タイプ、およびその他のモデル化されたオブジェクトの主要な表現のままです。

## 対象範囲 {#object-coverage}

 | オブジェクト | オーナー | 保持された定義 | 
| --- | --- | --- |
 | 延長 | Catalog | 名前、インストールスキーマ、バージョン、ソース所有者、およびコメント | 
 | 照合 | Schema | プロバイダー、libc ロケール カテゴリまたは ICU/組み込みロケール、決定論、ルール、バージョン、所有者、およびコメント | 
 | 外部データラッパー | Catalog | ハンドラー、バリデーター、オプション、所有者、コメント、および許可 | 
 | 外部サーバー | Catalog | ラッパーのリファレンス、タイプ/バージョン、オプション、所有者、コメント、および許可 | 
 | ユーザーマッピング | Catalog | ユーザー/PUBLIC、サーバーおよびオプション、外部シークレット置換あり | 
 | 外部テーブル | Schema | 列/型、デフォルト/生成された式、照合順序、Null 可能性、チェック、継承/パーティション参照、列/テーブル オプション、所有者、コメント、テーブル/列の許可 | 
 | RLSポリシー | Schema | テーブル修飾された ID、コマンド、ロール、許容/制限モード、USING/WITH CHECK 式およびコメント | 
 | 行セキュリティ状態 | Schema | 表 ENABLE/DISABLE および FORCE/NO FORCE の状態 | 
 | 拡張統計 | Schema | サーバー非解析統計の定義、ターゲット、所有者、およびコメント | 
 | 出版物 | Catalog | ALL TABLES、明示的なテーブル、列リスト/行フィルター、スキーマ メンバーシップおよびパブリケーション オプション | 
 | 定期購入 | Catalog | パブリケーション、スロット、サポートされているバージョン固有のオプション、所有者/コメント、および元の有効状態。外部から供給される接続 | 

新しいリーダーは、拡張機能、照合順序、および外部オブジェクトについては PostgreSQL 9.1、ポリシーについては 9.5、論理レプリケーションおよび拡張統計については 10 から始まります。助成金は 9.6 から `aclexplode` を使用します。 9.6 がこの新しい拡張機能の範囲外になる前に、再作成を許可してください。サポートされている古いDialectパスは、以前の動作を保持します。自動追加カタログ読み取りは PostgreSQL 自体に対して実行されます。派生製品は既存のメタデータの動作を維持します。

Catalog クエリは、10/12/15/16/17/18 照合順序の違い、15+ パブリケーション列フィルター/スキーマ メンバーシップ、18 生成列パブリケーション、および 14/15/16/17 サブスクリプションの追加を分離します。 PostgreSQL 14/15 のブール値ストリーミング フィールドは、16+ の文字値ストリーミング フィールドとは別に処理されます。

## 共通のエントリポイント {#common-entry-point}

```java
var dialect = DialectResolver.getInstance().getDialect(connection);
var reader = dialect.getCatalogReader();
String currentCatalog = connection.getCatalog();
reader.setCatalogName(currentCatalog);
var catalog = reader.getAllFull(connection).stream()
    .filter(c -> c.getName().equals(currentCatalog))
    .findFirst().orElseThrow();

var databaseObjects = PostgresSchemaObjects.get(catalog);
var schemaObjects = PostgresSchemaObjects.get(catalog.getSchemas().get("app"));
String xml = catalog.asXml();

var registry = dialect.createSqlFactoryRegistry();
registry.getOptions().setDecorateSchemaName(true);
SqlFactory<Catalog> factory = registry.getSqlFactory(catalog, SqlType.CREATE);
var operations = factory.createSql(catalog);
```

登録された PostgreSQL CREATE ファクトリは、追加の定義を使用して既存の共有ファクトリを構成します。スキーマは拡張機能のインストールの前に作成されます。照合順序はユーザータイプよりも優先されます。 FDW ハンドラー/バリデーターはラッパーおよびサーバーに先行します。通常のテーブルは継承された外部テーブルよりも前に置かれます。外部テーブルは依存ビューよりも前に置かれます。ポリシー/統計およびレプリケーション定義は、それらの前提条件に従います。ネイティブ拡張メンバーは `postgres.extension` でマークされ、Catalog/Schema CREATE によって再度再作成されることはありません。

スタンドアロン Schema CREATE は、拡張機能、サーバー、ロールなどのデータベース全体の前提条件が存在することを想定しています。スキーマ間またはデータベース全体の再作成には、完全な Catalog を選択します。リーダーは、他のデータベースやリモート FDW/パブリッシャー エンドポイントには接続しません。データベース全体のオブジェクトは、カタログ列挙が他の名前を返した場合でも、現在接続されているデータベースにのみ属します。

## 外部接続とシークレット値 {#external-connection-and-secret-values}

サブスクリプション接続文字列はモデルに読み込まれません。 FDW オプション名 `password`、`sslpassword`、`secret`、および `token` はプレースホルダーに置き換えられます。必要な外部値が欠落している場合、生成は失敗し、対処可能なエラーが表示されます。このセット外のベンダー固有のオプション名は、エクスポートされたメタデータを配布する前に呼び出し元によって確認される必要があります。

```java
var values = new HashMap<String, String>();
for (var object : PostgresSchemaObjects.get(catalog)) {
    if (object.kind() == PostgresSchemaObject.Kind.SUBSCRIPTION) {
        values.put(object.id(), suppliedConnectionInfo);
    }
    if (object.kind() == PostgresSchemaObject.Kind.USER_MAPPING) {
        values.put(object.id() + ":password", suppliedMappingPassword);
    }
}
var factory = (PostgresCreateCatalogFactory)
    registry.getSqlFactory(catalog, SqlType.CREATE);
var operations = factory.createSql(catalog, values);
```

外部値はエスケープされた SQL リテラルであり、Schema XML に書き戻されることはありません。 `PostgresSchemaObjects.createSql(object, values)` では、カスタム外部テーブル オプションを含む、個々のオブジェクトを明示的に生成することもできます。提供されたシークレットを含む生成された SQL は、機密出力として処理する必要があります。

サブスクリプションは、`connect=false`、`enabled=false`、`create_slot=false`、および `copy_data=false` で再作成されます。元の有効な状態は属性として保持されます。レプリケーションの開始、データのコピー、リモート スロットの作成、またはレプリケーションの進行状況の復元には、明示的な展開の決定が必要です。サブスクリプション DROP 定義は、サブスクリプションを無効にし、ローカル オブジェクトを削除する前にそのリモート スロットを切り離します。リモート スロットはクリーンアップされません。

## 変更、検証、および制限 {#changes-validation-and-limits}

完全な DDL が権威です。スキーマを移動/名前変更しても、不透明な定義は書き換えられません。古いスキーマ ID は拒否されます。重複した ID、不明なマニフェスト フィールド/バージョン、欠落している定義、および読み取り不可能なユーザー マッピング オプションは、明示的に失敗します。 SQL 実行エラーと権限エラーが伝播します。

登録された Schema および Catalog ALTER ファクトリーは、アイデンティティによってオブジェクトを比較し、それらの変更を共有モデルのテーブル、ルーチン、ビューの変更と組み合わせます。追加により CREATE が生成されます。削除すると、CASCADE なしで記録された DROP が生成されます。オブジェクトの順序付けだけでは、SQL は生成されません。拡張メンバーは、個別に削除または作成されるのではなく、その拡張によって処理されます。

サポートされている変更には次のものが含まれます。

- FDW ハンドラー/バリデーターおよび FDW/サーバー/ユーザー マッピング オプション (ADD、SET、DROP)、サーバー バージョン、所有者、コメント、および有効なテーブル/列権限。
- 外部テーブルの列、型/照合順序、デフォルト、NOT NULL、CHECK 制約、テーブル/列のオプション、および列のコメント、外部テーブル オブジェクトの保持。外部パーティションを再作成すると、ネイティブのパーティション化された親も再作成されます。 PostgreSQL 10+ テーブル CREATE は、共有パーティション化モデルから PARTITION BY を生成します。メタデータは、式、照合順序、および演算子クラスが再作成後も存続するように、サーバーで解析されないパーティション キーを含む `postgres.partitionBy` を保持します。編集された共有キー列からキーを再生成するには、そのオプションの詳細値を削除します。
- ポリシー ロール、USING および WITH CHECK 式。変更されたコマンド/許可または削除された式では、DROP/CREATE が使用されます。 RLS の変更には、ENABLE/DISABLE および FORCE/NO FORCE が含まれます。 RLS エントリを削除すると、両方のフラグがクリアされます。中間のポリシーギャップを避けるために、ポリシー置換を 1 つのトランザクションで実行します。
- 統計ターゲットは ALTER を使用します。変更された式/種類は DROP/CREATE を使用します。
- 拡張機能のバージョン UPDATE とインストール スキーマの変更。照合の所有権とコメント。拡張機能の更新には、サーバーにインストールされた更新パスが必要です。
- パブリケーションの明示的なテーブル/スキーマ メンバーシップ、行フィルター、列リスト、およびパブリッシュ設定。サブスクリプション出版物リストは `refresh=false` を使用します。サポートされている設定と明示的に変更された有効な属性は、サブスクリプションを置き換えたり、レプリケーションの進行状況をリセットしたりせずに、ALTER を使用します。

```java
var factory = (PostgresAlterCatalogFactory)
    registry.getSqlFactory(original, SqlType.ALTER);
var operations = factory.createDiffSql(original.diff(target));
// Optional secrets/connection replacement; the same keys as CREATE:
var operationsWithSecrets = factory.createDiffSql(original.diff(target), values);
```

Schema ALTER ファクトリには、同じ外部値のオーバーロードがあります。サブスクリプション接続を指定すると、CONNECTION の置換が明示的に要求されます。変更されていないプレースホルダーには資格情報は必要ありません。編集された FDW オプション値を指定すると、エクスポートされたプレースホルダーが変更されていない場合でも、そのオプションの SET が要求されます。生成された SQL は呼び出し元によって確認され、実行される必要があります。世代はデータベースに接続しません。 ALTER 入力は、リーダーの逆解析された CREATE 形式に従います。 SQL コメントは拒否され、引用符で囲まれた文字列/識別子、ドル引用符、およびネストされた式は、句の比較中に不透明に保たれます。

PostgreSQL には、照合ロケール/プロバイダー/決定論、サーバー TYPE/FDW、または外部テーブルのサーバーに対する直接の ALTER がありません。このような変更はオブジェクト ID によって失敗し、依存するオブジェクトを置き換えるのではなく、明示的な移行が必要になります。外部継承/パーティション接続、生成列式、および列の並べ替えの変更にも、明示的な移行が必要です。パブリケーション FOR ALL TABLES はそのままでは切り替えられません。以前に明示的に指定されたパブリケーション/サブスクリプション オプションのターゲット値が欠落している場合は、リセットが推測されるのではなく失敗します。 2 フェーズ サブスクリプション ALTER には PostgreSQL 18 が必要です。スロット/フェイルオーバー/2 フェーズの変更では、ターゲット サブスクリプションを無効にする必要があります。無効への遷移が最初に発行されます。フェイルオーバーと 2 フェーズの変更には、PostgreSQL 自動コミット/スロットの前提条件があります。プランナはトランザクション保証を推測したり、リモート スロットを変更したりしません。

CREATE ステートメントと `PostgresSchemaObjects.dropSql(owner)` は引き続き独立して使用できます。スタンドアロン DROP の順序は、格納された各所有者内で逆になります。所有者間の依存関係は呼び出し元によって調整される必要があります。 ALTER は、共通のスキーマ、拡張機能、ルーチン、FDW、外部テーブル、およびビューの依存関係を順序付けします。提供されたモデル外の追加の依存関係は、PostgreSQL の RESTRICT 動作によって強制されます。 CASCADE を追加したり、モデル化されていない依存オブジェクトを合成したりすることはありません。

再作成には、拡張機能バイナリと記録されたバージョン、互換性のあるロケール/ICU プロバイダー、参照されるロール、および適切なターゲット権限が必要です。 PostgreSQL には ALTER EXTENSION OWNER ステートメントがないため、拡張機能の所有者は補足的なメタデータです。所有権が一致する必要がある場合、必要な所有者として拡張機能の作成を実行します。付与の再作成では、元の付与者チェーンや関連のないターゲットのデフォルト権限ではなく、被付与者、権限、および付与オプションが保持されます。拡張構成テーブル データはメタデータ エクスポートの一部ではありません。専用の HTML オブジェクト ページとポータブル共有オブジェクト モデルは依然として別個の作業となります。ペイロードは、Schema の詳細を通じて引き続きアクセスできます。

## ネイティブパーティション {#native-partitions}

`PartitionParent` を持つ表 (子パーティション) は、PostgreSQL 10 以降で
`CREATE TABLE child PARTITION OF parent [ ( ... ) ] FOR VALUES ...` で作成します。

- 境界には、Reader が `postgres.partitionBound` に保持した式 (`DEFAULT`、HASH) を使います。
  ない場合は `FOR VALUES FROM (lowValue) TO (highValue)`、high value だけの場合は
  `FOR VALUES IN (highValue)` を使います。`DEFAULT` と HASH の境界には PostgreSQL 11 以降が必要です。
- Reader は、親から来た列、制約、索引に specifics の値 `postgres.inherited=true` を付けます
  (`attinhcount`、`coninhcount`/`conparentid`、`pg_inherits` の索引のパーティションから)。
  これらは改めて出力しません。列は常に親に任せ、子だけの NOT NULL や既定値
  (`postgres.partitionLocalNotNull`、`postgres.partitionLocalDefault`) は
  `column WITH OPTIONS ...` で出力します。子だけの制約は括弧内に、子だけの索引は別の文で出力します。
- さらに分割された子パーティションは `PARTITION BY` を保持し、その後に
  `WITH (fillfactor = ...)` と `TABLESPACE` が続きます。
- 表は多段でも親から順に作成し、逆順に削除します。
- 両側にあるパーティション分割された表のパーティションは、`DefaultSchemaEqualsHandler` に
  `comparePartitions` を設定しない限りスキーマ比較から外します。パーティションはパーティションポリシーで
  保守するためです。設定したときは、パーティションになった表を ATTACH し (モデルの境界で
  `ATTACH PARTITION`。ほかの変更の後)、パーティションでなくなった表を DETACH します
  (`DETACH PARTITION`。ほかの変更の前。SQL は `PostgresPartitionDdlFactory` と共通)。どちらも
  `SqlType.ATTACH_PARTITION` と `SqlType.DETACH_PARTITION` です。子パーティションの境界や親表の変更と、
  常にパーティション キーの変更は、スキーマ比較の SQL 生成を、該当する変更をすべて並べた
  `IllegalArgumentException` で止めます。境界は意味で比較します。
  `PostgresPartitionBoundParser` で解析し、キー列の型で読むため、同じ時刻を `+09` と `+00` で
  読んだ境界は変更になりません。式のキー、解析できない境界、型が分からない場合は、正規化した
  文字列で比較します。`DefaultSchemaEqualsHandler` の `skipPartitionChanges` を設定すると、
  これらの変更を除きます。除いた変更は、生成された SQL の前に `-- WARNING: not applied, ...`
  のコメント (`SqlType.COMMENT`) として書き出します。

## 検証 {#verification}

単体テストは、XML/クローンの保持、識別子のアイデンティティ、外部値、無効なペイロード、古いスキーマ名、ALTER の相違点と不変変更エラー、およびバージョン管理されたカタログ SQL をカバーします。使い捨ての PostgreSQL 18.4 および 14.23 統合テストは、オブジェクトの読み取り、XML のシリアル化/復元、DDL の再作成、再読み込み定義の比較、および通常の Catalog リーダー/ファクトリー パスの実行を行います。これには、拡張メンバーの除外、外部継承とビュー、テーブル/列の許可、パブリケーションのフィルタリング、およびスキーマのメンバーシップが含まれます。 ALTER 統合テストは、フォワード プランとリバース プランを実行し、再読み込みメタデータを比較し、ネイティブ テーブル/ビューと追加および削除された外部テーブルおよび照合順序を結合します。 PostgreSQL 9.6 および 10 回帰では、FDW、外部列、ポリシー、および RLS ALTER ラウンド トリップも実行されます。準備された SELECT 数は、オブジェクト数とは関係なく、これらのバージョンで要求されたスキーマ/データベース オブジェクト セットごとに 7 に固定されます。

```bat
.\gradlew.bat :sqlapp-core-postgres:test
.\gradlew.bat :sqlapp-core-dialect-test:dockerTest --tests "*PostgresSchemaObjectsRoundTripTest"
.\gradlew.bat :sqlapp-core-dialect-test:dockerTest --tests "*PostgresLegacyMetadataRegressionTest"
.\gradlew.bat :sqlapp-core-postgres:test :sqlapp-core-aurora-postgres:test :sqlapp-core-edb-oracle:test :sqlapp-core-alloydb:test :sqlapp-core-yugabyte:test :sqlapp-core-cockroach:test :sqlapp-core-dialect-test:dockerTest --tests "*PostgresSchemaObjectsRoundTripTest" --tests "*PostgresLegacyMetadataRegressionTest" --tests "*PostgresMetadataReaderTest"
```

サーバー カタログ参照: [照合](https://www.postgresql.org/docs/18/catalog-pg-collation.html)、[出版物](https://www.postgresql.org/docs/18/catalog-pg-publication.html)、[定期購入](https://www.postgresql.org/docs/18/catalog-pg-subscription.html)、[ポリシー](https://www.postgresql.org/docs/18/catalog-pg-policy.html)。

ALTER 構文リファレンス: [外部テーブル](https://www.postgresql.org/docs/18/sql-alterforeigntable.html)、[出版物](https://www.postgresql.org/docs/18/sql-alterpublication.html)、[購読 15](https://www.postgresql.org/docs/15/sql-altersubscription.html)、[購読 18](https://www.postgresql.org/docs/18/sql-altersubscription.html)、[延長](https://www.postgresql.org/docs/18/sql-alterextension.html)。
