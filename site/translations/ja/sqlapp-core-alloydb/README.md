# 合金DB/合金DB Omniの方言 {#alloydb--alloydb-omni-dialect}

`sqlapp-core-alloydb` は、PostgreSQL エンジン ** 15、16 および 17 ** のベースラインを追加し、AlloyDB と AlloyDB Omni のベースラインを追加します。 これは、`sqlapp-core-postgres` リーダー、SQL 工場、バルク エクセクターを並列実装を維持する代わりに再利用します。 そのコアと PostgreSQL API の依存関係は、既存の共有モデルへのアクセスを保存します。 ドライバーや依存バージョンの変更はありません。

Omni 検証は、公式の `google/alloydbomni` コンテナを使用します。管理された Google Cloud AlloyDB は、**experimental / Real-service 未検証 **: Omni のテストでは、クラウドストレージ、パーミッション、拡張機能、接続性、またはフェイルオーバーを修飾しません。PostgreSQL 14 以前と 18 以降は、このモジュールの宣言されたベースラインの外にあります。パブリックドキュメンテーションでは、Omni 18 バージョンが言及していますが、テスト済みパブリックレジストリは `18.3.0` も `18.1.0` もありません。未実行されていない 18 ブランチはサポートとして宣伝されていません。

## 利用条件 {#use}

他の sqlapp のアーティファクトと同じバージョンで `com.sqlapp:sqlapp-core-alloydb` を追加します。既存の高レベルのエントリ ポイントを使用して続行します。

```java
Dialect dialect = DialectResolver.getInstance().getDialect(connection);
```

PostgreSQL JDBC 接続で `pg_catalog.pg_settings` に登録された `google_columnar_engine.enabled` フラグがチェックされます。フラグの存在感は、オン/オフ値ではなく、識別マーカーです。Omni 16.8.0 は通常の PostgreSQL `version()` 文字列を報告します。エンドポイント名とバージョンのバナーは、そのサーバーを識別できません。このカラムエンジンは、解像度によって有効化または変更されません。このプローブを迂回する YSQL/Cockroach バージョン バナーを知っています。

プローブは1つの読み取り専用 SELECTを実行し、そのステートメント/結果セットを閉じます。トランザクション設定を変更したり、コミットしたりロールバックしたりすることはありません。失敗は、SQL原因で伝播されます。マーカーが利用できなくなったり隠されていない場合、自動識別はAlloyDB IDおよび通常のPostgreSQLの解像度を確立できません。このアーティファクトを追加すると、カタログプローブが通常のPostgreSQL接続ベースの解像度に追加されます。製品名のみの解像度は、接続を開くことはありません。マーカーは、認証機関ではなく、OmniusDB認証メカニズムを区別しません。

オフライン生成または明示的に選択された合金DBのアイデンティティの場合:

```java
Dialect dialect = DialectResolver.getInstance()
    .getDialect("AlloyDB", 16, 0, null);
```

別名で:`AlloyDB`、`Google AlloyDB`、`AlloyDB for PostgreSQL`、`AlloyDB Omni`および`alloydb-omni`。PostgreSQLエンジンの主要部分を供給して下さい。サポートされていない専攻は明らかに失敗します。明示的なプロダクト選択はリモート・サーバーを検証しません。継承されたメタデータ読者はカタログ/Schemaプロダクト分野のJDBC -reported PostgreSQL製品名を保持します。生きている関係なしで輸出されたXMLからダイヤルを選ぶとき、そのアイデンティティが要求されるとすぐに合金DBを選びます;XXMLプロダクトはこの家族だけを識別できません。

## 地域スコープと境界 {#relational-scope-and-boundaries}

対応するPostgreSQLベースラインは、名前/引用、タイプ、メタデータおよびCREATE/ALTER/DROP工場を供給しています。 専用のServiceLoaderプロバイダは、PostgreSQLのCOPYをSTDINから再利用し、スタッギングテーブルUPSERTとセットベースのスナップショット実行中に保持します。 バルクオプション検証と呼び出し元が所有するトランザクションのセマティクスが保存されます。

カバー表/index/sequence/view/functionをテストして下さいメタデータ,SchemaXMLおよびテーブルのレクリエーション、生成されたALTER/DROP、COPYエスケープ/null/empty/binary/arrays、UPSERTおよびロールバック、COPYの失敗のロールバックおよび原子チェックポイント失敗/再開. オムニ固有のテストは、登録されていないカスタム設定プレースホルダーを含む、正規のPostgreSQLが偽の識別に対してガードをコントロールします。スナップショット実行テストでは、SCD2インサート、変更および欠落した列、変更されていない行、履歴タイムスタンプ/現在のフラグ、呼び出し主ロールバック、コミット時間監視障害と再試行に伴う重複ソース拒否もカバーしています。履歴テーブルは、共有された行を通して作成されますSchemaモデルとモデルSQL工場。

カラムの人口/キャッシュ状態、自動列化、高度なベクトル実行/調整、Google ML統合、物理的な配置、クラウド IAM/proxies、管理されたロール/オーナーシップ、レプリケーション、バックアップ、パフォーマンスおよびフェイルオーバーは、このベースラインの外にあります。これらは、テーブル固有の翻訳やDDLとして再生されません。通常のPostgreSQLの構文継承は、マネージドサービスで特権的な操作を付与したり、ベンダー拡張機能をインストールしません。

## ローカルテスト {#local-tests}

```shell
./gradlew :sqlapp-core-alloydb:test :sqlapp-core-alloydb:assemble
./gradlew :sqlapp-core-dialect-test:alloydbCompatibilityTest
```

固定行列は、公式`google/alloydbomni:15.17.0`、`google/alloydbomni:16.8.0`および`google/alloydbomni:17.9.0`、および上流`postgres:17.9`制御を使用します。個々のタスクは`alloydb15CompatibilityTest`、`alloydb16CompatibilityTest`、`alloydb17CompatibilityTest`および`alloydbPostgresControlTest`です。コンテナは破棄可能なで、匿名ストレージを使用し、外部データベースやGoogleクラウドの資格情報を必要としません。テストランナーは、256 MiB共有メモリを割り当てます。ホストの設定や特権コンテナのリクエストを変更しません。CPU、RAM、ディスク、Linuxの実行時にGoogleのインストール前提条件を満たしていると、機能的なプラットフォームはサポートされません。

2026-10-10 適合性検証は7モジュールテストを通過し、これら3つのOmni画像(24合計)と8 PostgreSQLコントロールケースのそれぞれにすべての8症例を渡しました。 アセンブリおよびローカル出版物メタデータ生成も通過します。 PostgreSQLの回帰と依存するalect/command/pluginスイートが渡されます。 詳細なコマンドと結果は[互換性のマトリックス](../docs/compatibility.md)で記録されています。

## 任意管理された合金DBのテスト {#optional-managed-alloydb-tests}

`alloydbExternalTest` はデフォルトテスト、`dockerTest` と互換性の集合から分離されます。実装中に実行されませんでした。明示的に認可された 破棄可能な 書き込み可能なデータベースとライターエンドポイントのみを使用します。 UUID スキーマ 、インサート/更新行、ロールバック/ チェックポイント 動作を練習し、CASCADE で スキーマ をドロップします。中断された実行は `sqlapp_alloydb_...` スキーマ を後ろに残すことができます。プリライトは、任意のテストが記述する前に合金DB ID を検証します。通常のPostgreSQL は対象外です。

ソースまたはログで認証情報を記録せずに環境変数を供給します。

- `SQLAPP_ALLOYDB_JDBC_URL` : `jdbc:postgresql://.../disposable_database`
- `SQLAPP_ALLOYDB_USER`と`SQLAPP_ALLOYDB_PASSWORD`
- `SQLAPP_ALLOYDB_ALLOW_DESTRUCTIVE_TESTS=true`の特長

フィクスチャーは`sslmode=verify-full`を要求します。PostgreSQLドライバの通常のメカニズムを使用して、信頼できる証明書とネットワークアクセスを設定します。クラウドプロキシ、コネクタ、IAMインテグレーションは、ダイアレクト自体によって供給されません。

```shell
./gradlew :sqlapp-core-dialect-test:alloydbExternalTest
```

管理されたAlloyDBを修飾する前に、PostgreSQLエンジンバージョン、サービス構成、識別、ロール/拡張差異、要求される各主要なメタデータ /recreation/bulk結果を記録します。 Google Cloudリソースはテストタスクによって作成、変更または削除されません。

## 参考文献 {#references}

- [オムニアミューズメントの概要](https://docs.cloud.google.com/alloydb/omni/docs)の特長
- [公式コンテナのインストール](https://docs.cloud.google.com/alloydb/omni/containers/17.9.0/docs/quickstart)の特長
- [合金DB の柱の旗](https://docs.cloud.google.com/alloydb/docs/reference/columnar-engine-flags)の特長
- [コンテナアーキテクチャとマネージドサービスの違い](https://docs.cloud.google.com/alloydb/omni/containers/current/docs/overview)の特長

## フォローアップ 適合性検証 {#follow-up-qualification}

SCD2 フォローアップは、Omni イメージ (27 合計) 全 9 PostgreSQL のコントロールケースと 7 モジュールのテスト 2026-10-10. ですべての 9 ケースを渡しました。

PostgreSQL ビルダーは、未使用のビルドを生成します。`VARCHAR`は、`LONGVARCHAR`配列を含む長さのない列、および明示的な保存`text`タイプとして`TEXT`. Explicit VARCHARの長さは、既存の動作を保持します。 これは、初期の無効を修正します`varchar(0)`フィクスチャ; SCD2テストは、元のアンバウンドモデルを使用します。別の生成-DDLケースチェック60,000-character日本語の文字列、空の要素と TEXT の配列。パブリック API、設定、またはメタデータ表現は変更されました。最終的な文字 -DDL回帰が全て通過10オムニ・イメージごとの場合(30合計)とすべて10PostgreSQL の制御。 高度なカラムチューニングと高度な ScaNN 機能は、上記のように推測されます。


## ScaNNテーブルインデックス {#scann-table-indexes}

AlloyDB 15/16/17は、専用のテーブルインデックスリーダーとCREATEファクトリーを選択します。 リレーショナルPostgreSQLバージョンブランチが保存されます。 通常のインデックスは継承された工場を経由しています。 アプリケーションは、`vector`および`alloydb_scann`の拡張機能を別々に適切な特権でインストールする必要があります。 メタデータを解決し、DDLを生成しても拡張子をインストールしません。

新しい ScaNN インデックスは、SQL フラグメントなしで共有モデルを使うことができます。

```java
Index index = new Index("embedding_scann");
index.getColumns().add("embedding");
index.setIndexType(IndexType.Vector);
index.setVectorDistanceType(VectorDistanceType.Cosine);
table.getIndexes().add(index);
SqlFactory<Index> factory = dialect.createSqlFactoryRegistry()
    .getSqlFactory(index, SqlType.CREATE);
```

サポートされている距離は、`Cosine`、`Euclidean`(L2)、および`DotProduct`または`InnerProduct`です。 新しいインデックスは、作成オプションが存在しないときにエンジンのデフォルトを使用します。 エンジンはトレーニング人口を検証します:テストされたOmni 15イメージは、少なくとも10、000行をデフォルト設定で要求します。 explicit `num_leaves='1'`は、より小さなポップアップしたテストテーブルで動作します。 デフォルトと最小の人口は、拡張バージョンによって異なる場合があります。 sqlappはサーバーエラーを非表示にしたり、`Index.specifics`の設定をサイレントに調整しません。

| キーキー | バリュー |
| --- | --- |
| `alloydb.index.method`の特長 | `scann`の特長 |
| `alloydb.scann.keys`の特長 | Server-deparsed キー スキーマ を含む SQL -qualified 演算子 クラス |
| `alloydb.scann.options`の特長 | たとえば`num_leaves='1', quantizer='FLAT'`のSQLエントリで作成する |

Metadata は、`IndexType.Vector` と共有距離プロパティを設定し、これらの特定の値でキー SQL /options を保持します。 Key SQL は、現時点での認可です。読み取りインデックスの式や距離を変更する場合は、この高度な値を更新/削除します。 それなしで、作成には 1 つのモデル化された列とサポートされている距離が必要です。 空のキー、未知のメソッド、未対応 距離、UNIQUE および INCLUDE は明確に拒否されます。 生成オプションは、バージョン固有の 検証 ドキュメント用のターゲットエンジンに渡されます。 同期オプションはありません。

リーダーは`pg_index`、`pg_class`、`pg_am`および`pg_opclass`に参加し、サーバーのデパサーを式に使用します。それはregexとCREATE INDEXを解析しません。 これは、要求されたスキーマ /table/indexセットのための一般的なインデックスクエリとほとんどの1つの補足ScaNNクエリで1つの通常のインデックスクエリを行い、インデックスの数とは独立しています。 通常既定のインデックスタイプには、補足クエリは必要ありません。 XMLはこれらの特定のものを保存します。 CREATEは、`USING scann`、演算子クラス、オプション、テーブル、プレファウンディングテーブル、およびプレファレンステーブル、およびプレッションテーブル、およびプレッショナブル・クラスのオプションを記述します。

ローカルスイートは、共有モデル、XML、DROP/CREATE、サーバ・デパレートの平等から新しいインデックス生成された部分的な述語とFLATの四重化式を3つの間隔で定義します。DDL. これは、インデックスのスキャンが無効にされている正確な最も近い隣接するクエリ結果を確認します, しかし、最適化者の選択した計画を認証しません, パフォーマンスやリコール. クエリカウントチェックは、1つのインデックスと6つのインデックスを比較し、通常のBツリーのみ読み取りをチェックします. 名前付きテーブルスペースSQLfilesystem-backed tablespace で動作しない、単体テスト済みです。Materialized-view ScaNNメタデータ, 自動調整/メンテナンスの動作, 新しいプレビューオプション, ScaNN固有のカラムの人口, クラウドエクステンションのパーミッションとマネージドサービスの実行は、未修飾のまま.

参考: [オムニ16.8ベクター検索](https://docs.cloud.google.com/alloydb/omni/containers/16.8.0/docs/ai/perform-vector-search) .


2026-10-10の最後のScaNN 適合性検証は、すべての10モジュールケース、オムニイメージ(33合計)とすべての10 PostgreSQLコントロールごとのすべての11ケースを渡しました。 アセンブリ、ソース/JavadocおよびSQL -resourceパッケージも通過しました。 マネージド/外部合金DB接続が使用されていません。


## 持続的な柱ターゲット構成(Omni) {#persistent-columnar-target-configuration-omni}

完全な合金DBのカタログは継承されたバッチ読まれた再使用を読みました`Catalog.settings`ポップアップする`Table.specifics["alloydb.columnar.columns"]`. これは、**zeroを追加JDBCquery**. Authoritative source は設定済みです。`google_columnar_engine.relations`フラグではなく、`g_columnar_columns`または現在のキャッシュコンテンツ。 名前付き列はコンマ区切りで、ケースに敏感です。`*`将来の列を含むすべての列を意味します。 不足している特定の手段は、キャプチャされた選択を保存しますが、`-`つまり、明示的に削除します(XMLで空の値が省略されます)。エンジンの有効化、メモリおよびオートコロンマライゼーションの設定は、すでに Catalog.settings/XMLに残ります。このAPIは、リレーションフラグのみの変更を生成します。

通常のカタログリーダーを使用して、テーブルを編集し、明示的な計画を確認します。

```java
String catalogName = connection.getCatalog();
Catalog catalog = dialect.getCatalogReader().getAllFull(connection).stream()
    .filter(c -> c.getName().equals(catalogName))
    .findFirst().orElseThrow();
Table table = catalog.getSchemas().get("public").getTables().get("orders");
AlloyDBColumnarConfiguration.setColumns(table, "order_id", "amount");
var plan = AlloyDBColumnarConfiguration.plan(catalog);
// Review plan.originalRelations(), plan.relations() and plan.sqlOperations().
```

カタログリーダーの`setCatalogName`を使用して、適切なときに読み取りを制限します。 `setAllColumns(table)`は関係全体を選択します。 `clear(table)`はそれを削除します。 列名は、正確なケースでモデルに存在しなければなりません。 XMLは、インスタンス全体のソース設定とパーテーブルの選択肢の両方を保持しています。

計画は、キャプチャされた現在のインスタンス全体のリレーション設定を Catalog.settings で要求します。 absent が空のインスタンスを仮定する代わりに失敗した場合。 これは、明示的な特定のテーブルだけをマージし、他の スキーマ 、未読のテーブル、材料化ビューエントリ、元のフラグから他のデータベースを保存します。 それは変更されていない選択のために SQL を放出しません。 ベースラインの設定をミュートしたり、接続を開き、SQL を適用したり、エンジンのコンプリートを有効にしたり、または再起動したり、アプリケーションを解除したりすることはできません。

変更されたプランには、`ALTER SYSTEM SET google_columnar_engine.relations`続く操作`SELECT pg_catalog.pg_reload_conf()`. 適切な特権および自動コミットと明示的に承認されたOmni単一サーバー管理接続を介してそれらを適用して下さい()`plan.requiresAutoCommit()`). チェックSQL失敗そして、リロード結果; それらはトランザクションのアトミックではありません。参照されたテーブル/列が存在することを確認します。そして、コントラエンジンは既に十分なメモリで有効になっています。それを有効にするには、別の再起動が必要です。通常のCREATE TABLEは、これらの操作を決して適用しません。管理されたGoogleクラウド合金DBはサービスレベルのフラグ管理を使用し、このためには資格がありませんSQLアプリケーションパス; このモジュールは、クラウド API やオーケストレーターを呼び起こさない。

テストされたリレーション フラグ grammar は、文字/数字/アンダースコア (初期の文字/アンダースコア) でケースに敏感な ASCII 識別子を受け入れます。 それは受け入れませんSQL二重引用語句:オムニ16クォートされた名前のフラグを格納したが、その人口のワーカーはそれを拒否しました。プランナーは、引用符、Unicode、スペース、句読点と重複/曖昧な関係エントリを必要とする名前を拒否し、後で失敗するコンフィギュレーションを生成します。無効/不完全なフラグの構文も明確に失敗します。これらは明示的なサポート境界ではありません。SQL識別子の引用は、ダイヤル内の他の場所で変更を変更します。

Omni の行列は別のものを使用します破棄可能なエンジンごとの柱式コンテナ,128MiB カラムメモリと無効な自動列選択。フィルタリングされたカタログを読み込み、未読テーブルを保存します。往復XML は、生成されたプランを適用し、所有するコンテナをリロードして再起動します。その後、設定したテーブルと3つの選択した列の両方が登録されていることを確認します。実際の Docker ポートのバインディングは、再起動後に更新されます。通常の Omni フィクスチャーは columnar-disabled にとどまり、ホスト/ローカル データベースの設定を変更しません。ランタイムキャッシュ状態は、目的の設定として永続的ではありません。パフォーマンス、リフレッシュ タイミング、未対応タイプ、生きているキャッシュの取り外し、materialized眺めメタデータ充実と管理サービスのプロビジョニングは、このテストの外に残っています。

参照: [オムニ・パーシステント・カラムターゲット](https://docs.cloud.google.com/alloydb/omni/containers/17.9.0/docs/columnar-engine/manage-content-manually)、[オムニの有効化とメモリ構成](https://docs.cloud.google.com/alloydb/omni/containers/17.9.0/docs/columnar-engine/configure)。
