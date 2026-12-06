# MySQL Dialectの比較と検証 {#mysql-dialect-comparison-and-verification}

[開発指標](README.md)

この比較では、共有 Schema モデルを保持し、SQL ファクトリ レジストリを通じてオブジェクトを再作成するための参照として PostgreSQL を使用します。 PostgreSQL の構文と機能は、MySQL の機能に置き換えられません。通常のエントリ ポイントは変更されません。

```java
var dialect = DialectResolver.getInstance().getDialect(connection);
var schemaReader = dialect.getCatalogReader().getSchemaReader();
schemaReader.setSchemaName("app");
var schema = schemaReader.getAllFull(connection).get(0);
var registry = dialect.createSqlFactoryRegistry();
var operations = registry.createSql(schema.getTables().get("orders"), SqlType.CREATE);
```

呼び出し元は返された操作を実行し、データベース障害を保持します。メタデータにアクセスするには、既存の各リーダーに必要なデータベース権限が引き続き必要です。

## 比較結果 {#comparison-outcome}

 | エリア | MySQL の結果 | 
|---|---|
 | ストアド関数、プロシージャ、トリガー | 以前に修正された本体の重複、決定性、SQL SECURITY、定義の優先順位、トリガー構文、および無効なコンポーネントの処理。 [保存されたオブジェクト DDL](mysql-stored-object-ddl.md)を参照 | 
 | ルーチンの種類 | 詳細型宣言では、符号なし型、長さ、数値および時間精度、ENUM/SET 値が保持されます。既知の共有モデルの制限事項は、ストアド オブジェクト ガイドに記載されています。 | 
 | ビュー | クエリは `statement` に残ります。個別にモデル化された出力名、オプションの ALGORITHM、SQL SECURITY および LOCAL/CASCADED CHECK OPTION はネイティブ DDL を生成します。完全な `definition` が上級パスのままです | 
 | 列メタデータの表示 | テーブルと同じバージョン固有の列リーダーを使用し、小数点以下の秒と最新の型処理を保持します。 | 
 | 主な制約と固有の制約 | 一括統計結合では、プレフィックスの長さ、順序、インデックス タイプ、コメント、および可視性が保持されます。ネイティブ DDL はこれらの属性を保持します | 
 | 機能的な一意のインデックス | キー部分が式である場合は、Index オブジェクトとして排他的に保持されます。部分的な UniqueConstraint は、テーブル作成中に完全なインデックスを抑制しなくなりました | 
 | インデックスの生成 | UNIQUE は保持され、プレフィックスの長さと降順は出力され、スタンドアロン インデックス名はテーブルに対してローカルのままで、DROP INDEX にはその所有者が含まれます。 | 
 | インデックスの検証 | サポートされていない機能/可視性機能、無効なプレフィックス、およびサポートされていない INCLUDE/NULL 順序の CREATE/ALTER 共有検証。カタログ RTREE インデックスはネイティブ SPATIAL INDEX を生成します | 
 | 物理的なオプションとコメント | テーブル ROW_FORMAT はバルク メタデータと CREATE/ALTER を維持します。エンジン/行形式のトークンと圧縮の一貫性が検証されます。テーブルのコメントを削除すると COMMENT が出力されます '' | 
 | オプションの FULLTEXT パーサー | 既存のインデックス固有のマップは、インストールされているパーサー プラグイン名を受け入れます。ネイティブ WITH PARSER はスタンドアロン、インライン、および ALTER 生成で構成されます | 
 | インデックスの可視性の変更 | MySQL 8+ 通常のインデックスの可視性のみの変更では、DROP/ADD ではなく ALTER INDEX VISIBLE/INVISIBLE を使用します。他のインデックス変更は完全な再作成を保持します | 
 | 外部キー | 複合キーの順序とアクションはモデル化されたままです。参照されるスキーマは、参照される制約のスキーマではなく、KEY_COLUMN_USAGE から取得されるようになりました (NULL の可能性があります)。 | 
 | CHECK 制約 | 実際のサーバーのバージョンは、MySQL 8.0.16 でカタログ アクセスをゲートします。 ALTER は、DROP CHECK および置換句を発行します。 MariaDB はカタログ クエリと DROP CONSTRAINT 構文を保持します | 
 | 生成された列 | ネイティブ GENERATED ALWAYS AS に加え、CREATE および ALTER の VIRTUAL/STORED。 MySQL 5.7+ Dialect機能により、INSERT/UPDATE/MERGE 書き込みからの除外が可能になります | 
 | 列のデフォルト | CURRENT_TIMESTAMP は実行可能のままです。 DEFAULT_GENERATED 式は文字リテラルになる代わりに括弧を保持します。通常の関数のようなリテラル文字列は引用符で囲まれたままになります | 
 | 列の属性 | ON UPDATE 抽出は他の EXTRA フラグを許容し、NULL EXTRA が受け入れられ、非表示/生成されたフラグはプロセス ロケールに依存しません。 | 
 | 列文字属性 | スタンドアロンの列定義は、明示的に構成された文字セット/照合順序を省略するのではなく出力します。 | 
 | テーブル文字のデフォルト | バルク テーブル メタデータは、照合カタログ結合を通じて文字セットを保持します。 CREATE は両方のデフォルトを保持し、ALTER はすべての列を暗黙的に変換せずにデフォルトを変更します | 
 | オブジェクト/グローバル/列権限 | 既存のリーダーはスコープとアカウント ID を保持します。ネイティブ MySQL GRANT/REVOKE 生成は、スコープ検証と MySQL 8+ 動的権限名を使用して、テーブル/ビュー、列、およびグローバル権限をカバーするようになりました。 | 
 | データベースレベルの権限 | フルカタログのロードには、既存の共有コレクション内のバッチ処理された SCHEMA_PRIVILEGES が含まれます。ネイティブ GRANT/REVOKE はソースのpartial_revokes解釈を保持し、宛先セマンティクスの一致を必要とします。 | 
 | アカウントとルーチン付与の ID | 完全な user@host ID、ルーチンの種類、および付与オプション。ネイティブ ルーチン GRANT/REVOKE の生成。 [特権メタデータ](mysql-privileges.md)を参照 | 
 | MySQL 8+ の役割 | バッチ化された既知の役割/直接メンバーシップのメタデータ。ネイティブ CREATE/DROP および GRANT/REVOKE。明示的な完全なセットのデフォルト復元 | 
 | メンテナンス | OPTIMIZE は、ANALYZE TABLE ではなく、OPTIMIZE TABLE に解決されます。 | 
 | 予定されているイベント | Schema/カタログ ID、間隔単位と複合値、引用スケジュールのタイムスタンプ、完了およびレプリカの無効化ステータス。完全な定義の優先順位と無効なスケジュールの検証 | 
 | ストアドオブジェクト定義者 | ビュー、ルーチン、トリガー、イベントは、利用可能な DEFINER ID を保持します。あいまいな未処理のアカウントには、引用符で囲まれた明示的なオーバーライドが必要です。完全な定義が優先される | 
 | トリガーコンポーネント | ターゲット スキーマは ON 句に保持されます。ボディ/ターゲットの欠落、サポートされていない WHEN またはステートメントの方向、無効な状態、およびカスタム行エイリアスは省略されるのではなく明らかに失敗します。 | 
 | ネイティブのスナップショットとコンテキスト | オプションの完全 DDL スナップショットでは、テーブル/ビューのネイティブ定義が保持されます。コンテキスト認識実行により、SQL_MODE、イベント TIME_ZONE、および現在のデータベースが復元されます。トリガーコレクションの作成では ACTION_ORDER が保持されます | 
 | 空間列 | ネイティブ ジオメトリ サブタイプ名、既存のジオメトリ JDBC ハンドラーおよび MySQL 8.0.3+ 列 SRID 制限はメタデータおよび CREATE/ALTER 生成後も存続します | 
 | 複数のインデックスを削除した ALTER | すでに削除された制約の対象となっているインデックスを削除しても、その後の無関係なインデックスの変更がスキップされなくなりました | 

これらの変更は `sqlapp-core-mysql` にあります。 `sqlapp-core-mariadb` は、継承された SQL 動作の回帰テストを追加します。新しい依存関係やパブリック メソッドのシグネチャの変更はありません。 `supportsColumnFormula()` は、MySQL 5.7 およびそれ以降のDialectで true を正しく返すようになりました。新しいビュー ファクトリ クラスと固有のキーは追加的です。 Schema メタデータには、以前は省略されていたビュー オプションとインデックス属性を含めることができるようになりました。生成された SQL はそれらを意図的に反映しています。

## 構成を表示する {#view-configuration}

通常のビューにはクエリのみが必要です。名前はDialectで引用されます。

```java
var view = new View("active orders");
view.setDialect(dialect);
view.setStatement("SELECT id FROM orders WHERE active = 1");
var operations = registry.createSql(view, SqlType.CREATE);
```

オプションの詳細設定では、既存の詳細マップを使用します。

```java
view.getSpecifics().put("security_type", "INVOKER"); // DEFINER or INVOKER
view.getSpecifics().put("check_option", "LOCAL");   // NONE, LOCAL or CASCADED
view.getSpecifics().put("algorithm", "MERGE");      // UNDEFINED, MERGE or TEMPTABLE
```

リーダーは、INFORMATION_SCHEMA.VIEWS からこれらの設定を入力します。無効な値と欠落しているクエリ/定義は明らかに失敗します。出力列が存在する場合、ビューの列リストを形成します。完全な `definition` はコンポーネントよりも優先されます。

MySQL INFORMATION_SCHEMA.VIEWS はセキュリティ/チェック設定を提供しますが、ALGORITHM 列はありません。そのリーダーは、クエリまたは更新可能性フラグからアルゴリズムを推測しません。既知の場合はオプションの `algorithm` 設定を指定するか、完全な定義を指定します。設定がない場合、SQL の生成はアルゴリズムの選択をサーバーに任せます。 3 つの値はすべて、大文字と小文字を区別せずに正規化されます。空白および不明な値は明らかに失敗します。 `TEMPTABLE` と LOCAL/CASCADED CHECK OPTION を組み合わせた場合も、そのようなビューは更新できないため失敗します。 SQL は、既存のクエリ列と出力列を保持しながら、DEFINER および SQL SECURITY の前に ALGORITHM を発行します。

MariaDB の継承されたビュー リーダーは、その列が既存の一括 `SELECT *` 結果に存在する場合、ALGORITHM を保持します。列のない古い結果も引き続き読み取ることができます。ビューごとのクエリ、クエリ テキストの解析、または MySQL のみのカタログ アクセスは追加されません。 `MySqlCreateViewFactory.ALGORITHM` は、既存の詳細マップの追加定数です。パブリック メソッドのシグネチャと既定の生成は変更されません。ソース名とクエリのマージ可能性については、ターゲット サーバーによる検証が必要です。アルゴリズム リクエストは、特定のクエリがマージ可能であることを保証できません。

[アルゴリズムを表示する](https://dev.mysql.com/doc/refman/8.0/en/view-algorithms.html)、[更新可能性を表示する](https://dev.mysql.com/doc/refman/8.4/en/view-updatability.html)、および [MariaDB VIEWS メタデータ](https://mariadb.com/docs/server/server-usage/views/information-schema-views-table) を参照してください。

ALGORITHM フォローアップでは、最初に焦点を当てた生成/メタデータ クラスを検証し、次にラッパー、`--no-daemon --offline --console=plain`、および承認された一時的な Java 25 ツールチェーン オーバーライドを使用して `:sqlapp-core-mysql:test :sqlapp-core-mariadb:test` を実行しました。最終実行では、失敗、エラー、スキップはなく、**234 MySQL テストおよび 45 MariaDB テスト** に合格しました。 7 つの新しい MySQL ケースでは、5.1/5.5/5.7/8.x/9.x、オプション構成、正規化、無効/競合する設定、および定義の優先順位にわたるすべてのアルゴリズムが実行されます。 2 つの MariaDB ケースでは、オプションの列の有無にかかわらず 1 つのクエリで 3 つのビューを読み取り、それらを再作成します。初期テストの期待値/戻り値のタイプのエラーは、実行が成功する前に修正されました。外部データベース、Docker、コマンド/プラグイン スイートは実行されませんでした。生成されたファイルは意図的に変更されていません。

## バージョン境界とクエリ動作 {#version-boundaries-and-query-behavior}

- 既存の DialectResolver マッピングは変更されません。レガシー リーダー、5.6.4 列の精度、5.7 生成された式、および 8.x/9.x リーダーの継承は残ります。
- 8.0.16からMySQL CHECK_CONSTRAINTSが存在します。古い実際のバージョンでは、8.0 Dialectを使用している場合でも、そのカタログをクエリせずに空のチェック リストが生成されます。 MariaDB は、この MySQL 固有のゲートから除外されます。
- MySQL で生成された列 SQL は、5.7+ Dialectファミリー (リリースされた 5.7 GA 以降) をターゲットとしています。 5.7 以前のDialectは、通常の列を生成するのではなく、式を拒否します。
- 式 DEFAULT 処理は、8.0 リーダー パス上の EXTRA メタデータを消費します。一般的な式のデフォルトには、MySQL 8.0.13+ が必要です。古いリーダーでは新しいカタログ列は選択されません。 CURRENT_TIMESTAMP の処理はベース リーダーに残ります。
- 一意の制約は、既存のセット クエリの STATISTICS に結合します。 NOT EXISTS カタログ述語は、新しい EXPRESSION 列を参照せずに、NULL 列名 (式キー部分) を持つ制約付きインデックスを除外します。
- ビュー、インデックス、一意制約、チェック、列権限、および外部キーでは、引き続きセットベースの取得が使用されます。オブジェクトごとの SHOW CREATE、メタデータ時間の式評価、またはオブジェクトごとの新しい SELECT ループは導入されません。

## 予定されているイベント {#scheduled-events}

既存の Schema `Event` および CREATE レジストリ エントリは、高レベルの API のままです。

```java
var event = new Event("cleanup");
event.setSchemaName("app");
event.setStatement("DELETE FROM audit_log WHERE expired = 1");
event.setIntervalValue(1);
event.setIntervalField("DAY");
var operations = registry.createSql(event, SqlType.CREATE);
```

ジェネレーターは `EVERY 1 DAY` または 1 回限りのイベントの `AT 'yyyy-MM-dd HH:mm:ss'` を発行するようになりました。 STARTS および ENDS も引用されています。イベント タイプは、スケジュールによって決定される場合は省略できます。明示的なタイプの競合、本体/スケジュールの欠落、正でない間隔、サポートされていないユニット、無効な完了/ステータス、または STARTS/ENDS の反転は明らかに失敗します。無条件の `IF NOT EXISTS` は追加されなくなりました。そのため、古い定義を黙って保持するのではなく、既存のイベントがサーバーによって報告されます。完全な `definition` はコンポーネント フィールドよりも優先されます。

既存の共有 Integer 間隔プロパティは、通常のスケジュールを処理します。オプションの `specifics["mysql_interval_value"]` は、正確な複合間隔テキスト (たとえば、`2:10` と MINUTE_SECOND)、または Integer の容量を超える値を保持します。存在する場合、`intervalValue` よりも優先されます。そのプロパティに戻すときは、特定のキーを削除してください。化合物の量は引用されています。ユニットはイベント文法に照らして検証されます。サーバー固有の数量制限は引き続き適用されます。メタデータリーダーは、このテキストを JDBC getInt で切り捨てるのではなく、保持します。

`specifics["mysql_event_status"]` は、オプションで SLAVESIDE_DISABLED を保持し、古い MySQL および MariaDB と互換性のある構文を使用して、DISABLE ON SLAVE を発行します。既存の有効化フラグと一致する必要があります。通常の有効/無効状態では、引き続きそのフラグのみが使用されます。メタデータは、既存の単一の INFORMATION_SCHEMA.EVENTS クエリを使用して、カタログ/スキーマ ID と LAST_EXECUTED も保持するようになりました。イベントごとの SHOW CREATE または追加の SELECT は追加されません。これらの修正は、既存の MySQL 5.5+ Dialectファミリーと継承された MariaDB イベント SQL を対象としています。 5.5 より前の履歴サーバーの実行は検証されていません。リゾルバー マッピングとカタログ列のバージョン境界は変更されません。

イベント DEFINER は生のメタデータとして保持され、コンポーネントの生成によって発行されます。 [定義者の保存](mysql-stored-object-ddl.md#definer-preservation)を参照してください。 SQL の生成だけではセッションは変更されません。追加の `MySqlStoredObjectContext.create` 実行パスを使用して、保存された TIME_ZONE および SQL_MODE を適用し、呼び出し元の設定を復元します。 [ネイティブ再作成](mysql-native-recreation.md)を参照してください。したがって、これらの変更は完全なイベント/セキュリティ バックアップを構成するものではありません。イベントの作成では、サーバーのイベント スケジューラが有効になったり、本体が実行されたりしません。公式の [CREATE EVENT 構文](https://dev.mysql.com/doc/refman/8.0/en/create-event.html) および [EVENTSメタデータ](https://dev.mysql.com/doc/refman/8.0/en/information-schema-events-table.html) を参照してください。

## 空間列と SRID の制限 {#spatial-columns-and-srid-restrictions}

MySQL の GEOMETRY、POINT、LINESTRING、POLYGON、MULTIPOINT、MULTILINESTRING、MULTIPOLYGON、および GEOMETRYCOLLECTION (およびその GEOMCOLLECTION エイリアス) は、共有 `DataType.GEOMETRY` 表現に解決されます。元のサブタイプは `dataTypeName` に残り、列およびルーチン タイプの MySQL ビルダーによって生成されます。 MySQL 8.0.11 によって導入された GEOMCOLLECTION は、以前の宛先バージョンとの互換性を保つために、同等の GEOMETRYCOLLECTION スペルとして生成されます。未指定のサブタイプは引き続き GEOMETRY を出力します。 MySQL は、既存のジオメトリ JDBC ハンドラーを直接登録するようになりました。以前のレガシー JTS パッケージ チェックでは、現在のジオメトリ ライブラリが既に依存関係として宣言されている場合でも、通知なく登録をスキップする可能性がありました。依存関係のバージョンや共有コア ユーティリティは変更されません。

MySQL 8.0.3 以降の場合、列リーダーは `COLUMNS.SRS_ID` をオプションの `specifics["mysql_srid"]` として保持します。存在しない制限は存在しないままになります。明示的な SRID 0 は制限のままであり、NULL と混同されることはありません。既存のバッチ処理された `c.*` クエリはすでにフィールドを提供しています。リーダーは実際の製品バージョンを使用し、8.0.3 より前の SRS_ID にはアクセスしません。新しいカタログ クエリや列ごとの SELECT は追加されません。テーブルとビューの列リーダーはこの動作を共有します。

既存のモデルと SQL レジストリがエントリ ポイントです。必要に応じて、明示的な制限を空間列に追加できます。

```java
var column = new Column("location");
dialect.setDbType("POINT", null, null, column);
column.getSpecifics().put("mysql_srid", "4326");
table.getColumns().add(column);
var operations = registry.createSql(table, SqlType.CREATE);
```

CREATE、生成列定義、および ALTER では制限が維持されます。特定の値のみを変更すると、列定義が再生成されます。これを削除すると、SRID のない定義が出力されます。受け入れられる値は、10 進数の符号なし 32 ビット整数 (0 ～ 4294967295) です。無効な値、非空間列、8.0 より前の MySQL Dialectおよび MariaDB は、MySQL 固有の制限をサイレントに削除するのではなく拒否します。 MariaDB は、継承されたパスを通じて通常の空間サブタイプのサポートを保持します。既存のパブリック メソッド シグネチャと Schema XML 形式は変更されません。固有のキーとバージョン対応の保護されたリーダー フックは追加的なものです。以前は OTHER にフォールバックしていたメタデータは、GEOMETRY に解決され、既存の MySQL バイナリ ジオメトリ JDBC ハンドラーを使用できるようになりました。

8.0 Dialectファミリーは、すべてのパッチ リリースを区別するわけではありません。そのDialectを使用して生成するには、呼び出し元が SRID を指定するときに MySQL 8.0.3+ をターゲットにする必要があります。実際のサーバーパッチ上のメタデータ読み取りゲート。この機能は、カスタム空間参照系の作成またはコピー、座標の変換、新しい SRID に対する既存のテーブル データの検証、または SPATIAL インデックスからの制限の推測を行いません。必要な SRS 定義が宛先にすでに存在している必要があります。サーバーの実行、地理軸の順序、空間インデックスのパフォーマンスは、これらの単体テストではまだ検証されていません。 [MySQL 8.0.3 リリースノート](https://dev.mysql.com/doc/relnotes/mysql/8.0/en/news-8-0-3.html)、[空間列セマンティクス](https://dev.mysql.com/doc/refman/8.0/en/spatial-type-overview.html)、および [SRID仕様](https://dev.mysql.com/worklog/task/?id=8592) を参照してください。 [8.0.11 リリースノート](https://dev.mysql.com/doc/relnotes/mysql/8.0/en/news-8-0-11.html) は、ジオメトリ コレクションのエイリアス境界を記述します。

## 検証 {#verification}

Java 21 およびリポジトリ Gradle ラッパーを実行します。

```powershell
.\gradlew.bat :sqlapp-core-mysql:test --tests '*MySqlSchemaMetadataRegressionTest' --offline --console=plain
.\gradlew.bat :sqlapp-core-mysql:test --tests '*MySqlSchemaDdlRegressionTest' --offline --console=plain
.\gradlew.bat :sqlapp-core-mariadb:test --tests '*MariadbInheritedSchemaSqlTest' --offline --console=plain
.\gradlew.bat :sqlapp-core-mysql:test --tests '*MySqlEventRoundTripTest' --offline --console=plain
.\gradlew.bat :sqlapp-core-mysql:test --tests '*MySqlSpatialColumnTest' --offline --console=plain
.\gradlew.bat :sqlapp-core-mysql:test :sqlapp-core-mariadb:test --offline --console=plain
```

焦点を絞ったテストでは、メモリ内の JDBC 行セットと実際のメタデータ マッピング メソッドを使用し、DDL を生成します。クエリ インターセプトでは、複合一意/外部キー行に対する 1 つのバッチ実行と、8.0.16 の前の CHECK カタログ実行が 0 であることを検証します。 SQL 生成テストは、CREATE/ALTER、インデックス DROP、式インデックス、INSERT、UPDATE、MERGE、OPTIMIZE、識別子の引用符、およびトルコ語ロケールのメタデータ フラグをカバーします。 MariaDB テストは、継承されたビュー/生成された列とその IGNORED および DROP CONSTRAINT 構文をチェックします。既存のモジュール スイートも実行されます。

以前のスキーマに重点を置いた実行では、失敗やテストのスキップはなく、**133 MySQL テストおよび 37 MariaDB テスト** に合格しました。 影響を受けるパスに `git diff --check` が渡されました。 スケジュールされたイベントのフォローアップも **174 MySQL テストおよび 39 MariaDB テスト** に合格し、失敗やテストのスキップはありませんでした。 そのフォーカスされた実行は、新しいイベント ケースを含む、すべての 16 イベント ケースとすべての 5 MariaDB 継承スキーマ ケースをパスしました。 検証中に Java 21 が使用できなくなった後、ユーザーはこの実行に対して Java 25 を明示的に選択しました。 フォーカスされたコマンドと完全なコマンドの両方で、`--no-daemon`、プロセスローカルの JAVA_HOME、JDK 25 を指す `-Dorg.gradle.java.home`、およびプロジェクト評価後に Java ツールチェーン 25 から JavaPluginExtension を選択する一時スクリプトを指す `--init-script` を含むラッパーを使用しました。 リポジトリの Java 21 ソース/ターゲット/ツールチェーン設定とローカル構成は変更されませんでした。 Gradle は、削除された Java 21 ランタイムを参照する古いデーモン診断を発行しました。それでも、最後の 2 つのテスト実行は BUILD SUCCESSFUL で終了しました。 初期のコンパイル/フィクスチャ/テスト場所のエラーは、実行前に修正されました。 後続の [定義者のフォローアップ](mysql-stored-object-ddl.md#definer-preservation) は、同じ一時的な Java 25 アプローチを使用して、失敗またはスキップなしで **180 MySQL テストおよび 39 MariaDB テスト** に合格しました。 既存のリポジトリ設定は変更されません。 6 つの新しい焦点を当てた定義者ケースも独立して合格しました。 空間追跡では、すべての 13 に焦点を当てた MySqlSpatialColumnTest ケースと 6 MariaDB 継承スキーマ ケースに合格し、その後、完全な 2 モジュールの実行で **193 MySQL テストおよび 40 MariaDB テスト** に合格し、失敗やスキップはありませんでした。 同じプロセスローカルの Java 25 セットアップとラッパー フラグを使用しました。 集中テストで見つかった最初のサブタイプ名の欠落は、最終的な実行が成功する前に修正されました。 対象範囲には、すべての空間サブタイプ名、既定の GEOMETRY 解像度、ジオメトリ JDBC ハンドラーの選択、ルーチン タイプ、NULL と SRID 0、符号なしの最大値、無効な値、生成された列、SRID のみの ALTER/削除、8.0.2/8.0.3 メタデータ境界、および 1 つが含まれます。 12 列のバッチ クエリ。 古いバージョンのテストでは、SRS_ID はアクセスされないと主張しています。 MariaDB は、通常の POINT の生成と、MySQL のみの SRID 制限の拒否をチェックします。 外部データベースのテストは実行されませんでした。 テーブル/列/グローバル権限 SQL のフォローアップは、同じ一時的な Java 25 セットアップを使用して、失敗またはスキップなしで **200 MySQL テストおよび 41 MariaDB テスト** に合格しました。 メタデータから DCL に焦点を当てた 7 つのケースも個別に可決されました。 [ネイティブ権限 SQL](mysql-privileges.md#table-column-and-global-grantrevoke)を参照してください。 データベース レベルの許可フォローアップは、同じ Java 25 ラッパー構成を使用して、失敗やスキップがなく、**209 MySQL テストおよび 41 MariaDB テスト** に合格しました。 カタログの読み込み、12 のスコープに対する 1 つのバッチ クエリ、実際のバージョンのクエリの選択、明示的なワイルドカード モードの処理など、9 つの重点テストも個別に合格しました。 [データベースの許可](mysql-privileges.md#database-level-grants)を参照してください。 生成されたビルド/テスト レポートは、通常のローカル Gradle 出力であり、意図的なソースまたはチェックインされた生成ファイルの変更ではありません。 コマンド/Gradle プラグイン スイートとオプトイン `sqlapp-core-dialect-test:dockerTest` スイートは、このDialectローカルの変更では実行されませんでした。

## データベース文字セットと照合順序 SQL {#database-character-set-and-collation-sql}

Schema モデルが文字セットと照合順序の両方を提供する場合、`MySqlCreateSchemaFactory` は両方のデフォルトを出力します。 `MySqlAlterSchemaFactory` は、共有スキーマ フックのオブジェクト差分キャストを回避して、スカラー差分を直接読み取ります。いずれかのデフォルトが変更されると、ALTER は指定されたすべてのターゲット デフォルトを出力するため、一方を変更しても他方はサーバーが選択した値に暗黙的にリセットされません。変更されていないスキーマとドキュメントのみの変更では、空の ALTER SQL は生成されません。子オブジェクトの差分では、引き続き共有ジェネレーターが使用されます。

これらの変更は、MySQL Dialectファミリーと、それらを継承する MariaDB ファクトリーに適用されます。既存の公開署名は引き続き利用できます。データベース名には既存の識別子の引用符が使用されますが、文字セットと照合順序の値はプレーンな名前トークンである必要があります。不明な名前と互換性のないペアは、ターゲット サーバーによって検証されます。既知のデフォルトを削除するには、明示的な置換が必要です。ジェネレーターは宛先サーバーのデフォルトを推測しません。 MySQL には ALTER DATABASE の名前変更操作がないため、データベースの名前変更の違いは明らかに失敗します。

データベースのデフォルトを変更しても、既存のテーブルまたは列のデータは変換されません。 [ALTER DATABASE](https://dev.mysql.com/doc/refman/8.4/en/alter-database.html) および [データベース文字セット](https://dev.mysql.com/doc/mysql-g11n-excerpt/5.7/en/charset-database.html) を参照してください。

検証では、以前に承認された一時的な Java 25 ツールチェーン オーバーライド `--no-daemon --offline --console=plain` を備えたリポジトリ ラッパーを使用しました。注目されている `MySqlSchemaDefaultsTest` は 7 件を通過し、`MariadbInheritedSchemaSqlTest` は 8 件を通過しました。最終的な `:sqlapp-core-mysql:test :sqlapp-core-mariadb:test` の実行は、失敗、エラー、スキップがゼロで、**216 MySQL テストおよび 42 MariaDB テスト** に合格しました。初期の実行では、テストのコンパイル エラーと、間違って配置された MariaDB リゾルバー テストが明らかになりました (MySQL テスト クラスパスには MariaDB 実装がありません)。両方とも、これらの成功した実行の前に修正されました。外部データベース テストやコマンド/プラグイン スイートは実行されず、生成されたファイルは意図的に変更されませんでした。

## テーブルの文字セットと照合順序 {#table-character-set-and-collation}

既存のテーブル リーダーは、単一のテーブル クエリで `INFORMATION_SCHEMA.COLLATIONS` を結合し、`TABLE_COLLATION` を `CHARACTER_SET_NAME` に解決します。照合文字列を分割して文字セット名を導出することなく、両方の値を共有テーブル モデルに保存します。 LEFT JOIN は、照合順序が NULL であるオブジェクトを保持します。既存のスキーマ/テーブル フィルターはバインドされたパラメーターのままになります。カタログ列は、MySQL 5.x などの既存の INFORMATION_SCHEMA リーダー パスで利用できます。新しい列のみの検索やテーブルごとの検索は導入されません。 MariaDB は同じクエリと世代の変更を継承します。

CREATE TABLE は、照合順序が指定されていない場合でも、構成されたテーブル文字セットを出力します。 ALTER TABLE は、どちらかが変更されると、指定されたターゲットのデフォルトを使用して `DEFAULT CHARACTER SET ... COLLATE ...` を発行します。以前は、未変更の列を変換し、そのデータ型を変更する可能性のある `CONVERT TO CHARACTER SET` を生成していました。テーブルのデフォルトは、将来の列のデフォルトを記述します。既存の列の文字セット/照合順序の変更は列モデルで表現する必要があり、列の変更として生成されます。テーブル プロパティの変更からは、包括的なデータ変換は推論されません。

パブリック署名や依存関係は変更されません。これにより、生成された ALTER の動作が意図的に変更されます。以前の暗黙的な変換に依存する呼び出し元は、ターゲットの Schema モデルで意図した列の変更をそれぞれ記述する必要があります。削除されたデフォルトには明示的な置換が必要で、不正なオプション トークンは明らかに失敗し、サーバーはサポートされている名前と互換性のある文字セット/照合順序のペアを検証します。ジェネレーターは、暗黙的にリセットされることを避けるために、明示的に提供された変更されていないターゲットのデフォルトを保持します。宛先サーバーのデフォルトは検査されません。

[テーブル文字セット](https://dev.mysql.com/doc/refman/8.4/en/charset-table.html?ff=nopfpls)、[COLLATIONSメタデータ](https://dev.mysql.com/doc/mysql-infoschema-excerpt/5.7/en/information-schema-collations-table.html)、および [ALTER TABLE変換](https://dev.mysql.com/doc/refman/8.0/en/alter-table.html) を参照してください。

検証では、最初に `MySqlTableDefaultsTest`、`MySqlSchemaMetadataRegressionTest`、`MySqlAlterTableFactoryTest`、および `MariadbInheritedSchemaSqlTest` が実行され、次に完全な `:sqlapp-core-mysql:test :sqlapp-core-mariadb:test` スコープが実行されました。どちらの実行も、リポジトリ ラッパー `--no-daemon --offline --console=plain` と承認された一時的な Java 25 ツールチェーン オーバーライドを使用して成功しました。最終レポートには **227 MySQL テストおよび 43 MariaDB テスト** が含まれており、失敗、エラー、スキップはありません。新しいケースには、MySQL 5.1/5.7/8.x/9.x、12 のテーブルに対する単一クエリ、NULL 照合順序、バインド フィルター、個別のデフォルト、変更されていない列文字設定、列/既定の同時変更、および無効/削除リクエストが含まれます。既存の ALTER SQL 期待リソースは意図的に更新されました。生成されたファイルは意図的に変更されていません。外部データベース、Docker、コマンド/プラグイン スイートは実行されませんでした。

## インデックス生成の検証 {#index-generation-validation}

スタンドアロン CREATE INDEX、インライン CREATE TABLE、および ALTER TABLE によるインデックスの追加では、同じDialectローカル検証が使用されます。一意/主制約は、そのバッキングインデックスも検証します。これらのチェックではパブリック署名が保持され、クエリ、依存関係、または Schema プロパティは追加されません。

- MySQL 5.x は、機能キー部分と非表示のインデックスを拒否します。 MySQL 8+ Dialectファミリーは、機能的な表現、一意性、順序、不可視性を保持しています。機能キー部分には少なくとも 8.0.13 の実際のサーバーが必要です。粗い 8.0 リゾルバ ファミリは、そのパッチ境界を区別できません。 MariaDB は、この MySQL 式構文を拒否します。モデル化された生成列と通常のインデックスを使用します。
- 空のキー、空白のキー名、正でないプレフィックス長、ファンクション キー プレフィックス、FULLTEXT/SPATIAL プレフィックス、一意の FULLTEXT/SPATIAL の組み合わせ、サポートされていないベンダー インデックス タイプ、INCLUDE 列、および明示的な NULLS FIRST/LAST は、無視またはサイレントに変更されるのではなく、アクション可能な例外で失敗します。
- 機能的一意キーは、既存の一意のインデックス表現を使用します。式のみのキー部分を持つ UniqueConstraint は、それらを引用符で囲まれた列名として出力するのではなく、明らかに失敗します。プライマリインデックスを非表示にしたり無視したりすることはできません。暗黙的な InnoDB 主キーの選択はサーバー検証のままです。
- STATISTICS は空間インデックスを RTREE として報告します。ジェネレーターは既存の RTree モデル値を受け入れ、`USING RTREE` を明示的に指定できない古い MySQL バージョンを含め、`SPATIAL INDEX` を出力します。メタデータのクエリや保存されたモデル表現の変更は必要ありません。

ストレージ エンジンの制限、式のセマンティクス、降順インデックスの動作、およびサーバー固有の制限は、ターゲット サーバーのチェックのままです。 MariaDB IGNORED 構文は変更されていません。呼び出し元は MariaDB 10.6+ をターゲットにする必要があります。既存の 10.5 Dialectファミリーは新しい 10.x リリースもカバーしているため、その正確な境界を強制することはできません。通常のインデックスとモデル化された生成列に対するインデックスは引き続き使用できます。

[MySQL CREATE INDEX](https://dev.mysql.com/doc/refman/8.0/en/create-index.html)、[目に見えないインデックス](https://dev.mysql.com/doc/refman/8.4/en/invisible-indexes.html)、および [MariaDB はインデックスを無視しました](https://mariadb.com/docs/server/ha-and-performance/optimization-and-tuning/optimization-and-indexes/ignored-indexes) を参照してください。

検証では、最初に `MySqlIndexValidationTest` (15 ケース) と `MariadbInheritedSchemaSqlTest` (10 ケース) が実行され、次にリポジトリ ラッパーを使用した `:sqlapp-core-mysql:test :sqlapp-core-mariadb:test`、`--no-daemon --offline --console=plain`、および承認された一時的な Java 25 ツールチェーン オーバーライドが実行されました。最終的な実行では、失敗、エラー、スキップはなく、**249 MySQL テストおよび 46 MariaDB テスト** に合格しました。テストでは、3 つの世代パス、古い/新しいDialectファミリー、保持される生成列インデックス、プレフィックス検証、サポートされていないベンダー属性、プライマリ可視性、およびネイティブ空間 SQL がカバーされます。最初のあいまいな null コンパイル エラーと SQL 空白の期待は、正常に実行される前に修正されました。外部データベース、Docker、コマンド/プラグイン スイートは実行されませんでした。生成されたファイルは意図的に変更されていません。

トリガー コンポーネントのフォローアップでは、必須フィールドとスキーマ修飾されたターゲットが検証されました。 [トリガーコンポーネント](mysql-stored-object-ddl.md#trigger-component-validation-and-target-identity)を参照してください。最後の Java 25 ラッパー チェックは成功し、UP-TO-DATE テスト結果 (**261 MySQL テストおよび 47 MariaDB テスト**) が保持され、失敗、エラー、スキップはありませんでした。そのチェックの前に、集中的なテストが実行されました。外部データベース、Docker、およびコマンド/プラグイン スイートは、このDialectローカルの変更では実行されないままになります。

## 物理的なオプション、コメント、インデックスの変更 {#physical-options-comments-and-index-changes}

テーブル リーダーは、詳細および既存の統計エントリの `ROW_FORMAT` を保持します。値は既存の TABLES 結果から取得されるため、追加のクエリ、新しいカタログ列、またはオブジェクトごとの検索は必要ありません。 CREATE および ALTER は、既存の `ENGINE` および `ROW_FORMAT` 設定を使用します。 CREATE は行形式の大文字と小文字を正規化しますが、メタデータはカタログのスペルを保持します。名前はプレーンなトークンである必要があります。不明なエンジン/フォーマットとストレージ エンジンの互換性は、引き続き宛先サーバーによってチェックされます。既存の ROW_FORMAT 統計は引き続き利用できます。

明示的な行フォーマットが指定されていない場合、`compression=true` は COMPRESSED を選択します。明示的に異なる形式と競合します。圧縮の変更により、ALTER SQL が生成されるようになりました。圧縮を無効にするには、ターゲット形式を推測するのではなく、明示的にターゲット形式を指定する必要があります。 ENGINE または ROW_FORMAT を削除するには、サポートされている場合は、意図的に選択された DEFAULT などの明示的な置換も同様に必要です。メタデータ派生ターゲットでは、ROW_FORMAT と一貫して圧縮フラグを変更します。これらの設定では、テーブルスペースの作成、エンジン データの外部への移行、サーバー変数の設定、サーバー固有の物理レイアウトの保証は行われません。 MariaDB はこれらの変更を継承し、独自の追加テーブル オプションを保持します。

テーブルのコメントを削除すると、列の変更と組み合わせた場合を含め、null または空のターゲットに対して `ALTER TABLE ... COMMENT ''` が生成されます。以前はクリアリクエストは省略されていました。既存のコメント テキストは引き続き SQL リテラル エンコーダを使用します。

インストールされた FULLTEXT パーサーの場合、既存のインデックス エントリ ポイントは残ります。

```java
index.setIndexType(IndexType.FullText);
index.getSpecifics().put(MySqlCreateIndexFactory.PARSER, "my_parser");
```

加算定数の名前は `mysql_parser` です。値はプラグイン識別子であり、埋め込まれたバッククォートがエスケープされた 1 つの識別子として引用されます。空白の値、制御文字、および非 FULLTEXT インデックスでの使用は明らかに失敗します。 CREATE INDEX、インライン CREATE TABLE および ALTER の追加/再作成はこの世代を共有します。パーサーのみを変更しても、インデックスのセマンティクスが変更されるため、インデックスが再作成されます。バルク STATISTICS メタデータはパーサー名を公開しません。呼び出し元は既知のオーバーライドまたは別の完全な復元ソースを提供する必要があります。インデックスごとの SHOW CREATE または SQL 解析は導入されません。パーサー プラグインには MySQL 5.1+ 構文が必要です。 InnoDB パーサーのサポートには MySQL 5.7.3+ (5.7 GA ファミリ) が必要ですが、サポートされている古いサーバーには MyISAM などの互換性のあるエンジンが必要です。 MariaDB エンジンとプラグインの制限もサーバーチェックのままです。ジェネレーターはプラグインをインストールせず、ngram が利用可能であるか、宛先にアクセスしていると想定します。

MySQL 8+ 通常の Index オブジェクトの場合、ENABLE のみを含む diff はネイティブ `ALTER TABLE ... ALTER INDEX ... VISIBLE/INVISIBLE` を出力し、インデックスを削除して再作成するのではなく保持します。コメント、キー、パーサーの変更などの他の属性は、既存の再作成パスを維持します。この最適化では、MariaDB および制約に基づく可視性の変更は除外されます。既存のパスは残ります。同じインデックス バリデーターがネイティブ操作の前に実行されます。パブリック メソッドのシグネチャ、依存関係、およびリゾルバー マッピングは変更されません。

「[CREATE TABLE 行フォーマット](https://dev.mysql.com/doc/refman/8.4/en/create-table.html)」、「[パーサープラグイン](https://dev.mysql.com/doc/extending-mysql/8.4/en/plugin-types.html)」、「[目に見えないインデックスの変更](https://dev.mysql.com/doc/refman/8.4/en/invisible-indexes.html)」、「[MariaDB CREATE INDEX](https://mariadb.com/docs/server/reference/sql-statements/data-definition/create/create-index)」を参照してください。

このバッチでは、最初に `MySqlPhysicalOptionsTest` (19 の新規ケース)、`MySqlSchemaMetadataRegressionTest` および `MariadbPhysicalOptionsTest` (3 の新規ケース) が実行されました。メタデータ ケースは引き続き 12 のテーブルに対して 1 つのクエリをアサートし、保持されている ROW_FORMAT、圧縮、および NULL の処理をチェックします。すべての集中テストに合格し、その後、**280 MySQL テストおよび 50 MariaDB テスト** を含む `:sqlapp-core-mysql:test :sqlapp-core-mariadb:test` の実行が成功し、失敗、エラー、スキップはありませんでした。どちらのコマンドも、リポジトリ ラッパー `--no-daemon --offline --console=plain` と、承認された一時的な Java 25 ツールチェーン オーバーライドを使用しました。このバッチでは失敗した実行はありませんでした。パブリック メソッドのシグネチャと依存関係は変更されません。パーサー定数は追加的です。生成されたファイルは意図的に変更されていません。外部データベース、Docker、コマンド/プラグイン スイートは実行されませんでした。

## ネイティブ再作成とDockerフォローアップ {#native-recreation-and-docker-follow-up}

[ネイティブ再作成](mysql-native-recreation.md) は、一括カタログから欠落しているテーブル/ビュー属性の明示的な完全 DDL スナップショット パス、保存された SQL_MODE および最終的な復元を伴うイベント TIME_ZONE の実行、および ACTION_ORDER ベースのトリガーの作成を追加します。完全なテーブル定義がビュー/ルーチン定義と同様に優先されるようになりました。通常の一括リーダー クエリは変更されません。明示的な SHOW CREATE 例外、コンテキスト制限、および失敗動作がそこに文書化されています。

最後の Java 25 スコープ チェックは、失敗、エラー、スキップもなく、**283 MySQL 単体テスト、50 MariaDB 単体テスト、および 50 Docker テスト** で成功しました。 Docker は、実際のネイティブ DDL 実行、トリガー効果、モード依存関数の結果、イベント スケジュールの保存、エラー パスの復元、一括ロード、ツリー セッションを含む、MySQL 5.7/8.0/8.4 および MariaDB 10.5/11.4/11.8 をカバーします。以前のインデックスカウントとフィクスチャ設定のエラーが修正されました。集約ビルドの無関係な SAP HANA 作業は、変更されるのではなく、一時的なテスト スコープで分離されました。正確な適用範囲と画像 ID については、ガイドを参照してください。運用データベースにはアクセスされませんでした。

## 残りの境界線 {#remaining-boundaries}

これは文書化された比較と一連の検証された正確性の改善であり、データベースの完全なバックアップや MySQL のすべての PostgreSQL 機能を主張するものではありません。

- 認可された使い捨て Docker 検証は、MySQL 5.7/8.0/8.4 および MariaDB 10.5/11.4/11.8 をカバーするようになりました。外部データベースまたは運用データベースにはアクセスしませんでした。他の SQL モードの組み合わせと過去のパッチ バイナリは未検証のままです。行使される範囲については、[ネイティブ再作成](mysql-native-recreation.md) を参照してください。
- MySQL ビュー ALGORITHM は、一括 INFORMATION_SCHEMA クエリでは回復されません。 SQL SECURITY および利用可能な生の DEFINER アイデンティティは保持されます。あいまいな生のアイデンティティには、明示的な `mysql_definer` アカウントまたは完全な定義が必要です。 [定義者の保存](mysql-stored-object-ddl.md#definer-preservation)を参照してください。既知の `algorithm` オーバーライドを指定するか、`MySqlSchemaSnapshot.read` を使用して、ALGORITHM および FULLTEXT パーサー句を含む完全なネイティブ テーブル/ビュー定義を保持します。この明示的なパスは、文書化された SHOW CREATE クエリを使用します。通常のバルクリーダーは変更されません。 MariaDB の使用可能な ALGORITHM 列は保持されます。
- [特権メタデータ](mysql-privileges.md) は、完全な user@host ID、明示的なルーチン許可、既知の MySQL 8+ ロール、および直接メンバーシップをカバーするようになりました。必須のロール、プロキシの付与、ランタイムのアクティブ化、正確なメンバーシップの同期、部分的な取り消し、および完全な認証メタデータは実装の範囲外のままです。動的グローバル権限名はすでに USER_PRIVILEGES を介して流れています。重複したグローバル許可クエリは必要ありません。
- カスタム空間参照システム定義、自動 FULLTEXT パーサー メタデータ、およびすべての物理ストレージ オプションは、この変更によって完全にはなりません。列 SRID の制限、明示的なパーサーのオーバーライド、および ROW_FORMAT については上で説明しています。
- リゾルバーの粗い 8.0 Dialectファミリーは、すべての SQL 機能の導入パッチを区別しません。メタデータ CHECK アクセスでは実際のバージョンが使用されます。 CHECK、式インデックス、または非表示列 DDL を生成する呼び出し元は、引き続きその機能をサポートするサーバー リリースをターゲットにする必要があります。
- MySQL には、PostgreSQL のネイティブ マテリアライズド ビュー、除外制約、範囲/複数範囲タイプ、シーケンス オブジェクト、または PostgreSQL 手続き型言語モデルがありません。これらの製品の違いについては、自動エミュレーションは導入されていません。

## 一次参考文献 {#primary-references}

- [CREATE VIEW](https://dev.mysql.com/doc/refman/8.4/en/create-view.html)
- [CHECK_CONSTRAINTS と 8.0.16 境界](https://dev.mysql.com/doc/refman/8.0/en/information-schema-check-constraints-table.html)
- [列のデフォルト式](https://dev.mysql.com/doc/refman/8.0/en/data-type-defaults.html)
- [INFORMATION_SCHEMA.COLUMNS](https://dev.mysql.com/doc/refman/8.4/en/information-schema-columns-table.html)
- [INFORMATION_SCHEMA.KEY_COLUMN_USAGE](https://dev.mysql.com/doc/refman/8.4/en/information-schema-key-column-usage-table.html)
- [CREATE INDEX](https://dev.mysql.com/doc/refman/8.4/en/create-index.html)
