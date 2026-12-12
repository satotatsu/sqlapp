# CockroachDB Dialect {#cockroachdb-dialect}

他のsqlappアーティファクトと同じバージョンの`com.sqlapp:sqlapp-core-cockroach`を追加してください。
`sqlapp-core-postgres`とそのPostgreSQL JDBCドライバーを再利用します。Cockroach専用ドライバーや共通Schema XMLの変更は不要です。

標準の高レベルAPIを使います。

```java
Dialect dialect = DialectResolver.getInstance().getDialect(connection);
```

ResolverはCockroachDBのリリースバナーを認識します。PostgreSQLドライバーが製品名をPostgreSQLとして返す接続も対象です。
必要な場合は、読み取り専用の`SELECT version()`を使います。認識できないCockroachDBバージョンは、明確なエラーになります。
明示的な解決では、通信プロトコルのPostgreSQLバージョンではなくCockroachのリリース番号を使います。

```java
Dialect dialect = DialectResolver.getInstance()
    .getDialect("CockroachDB", 25, 4, null);
```

## 検証済みの範囲 {#verified-scope}

最小リリースは24.3です。使い捨ての単一ノード検証マトリクスでは**v24.3.0**と**v25.4.0**を使い、各イメージで31件の実DBテストを実行しています。
それ以降のリリースも同じ基準実装に解決しますが、別途検証が必要です。

現在のデータベースのユーザースキーマ、表、列、主キー／一意／CHECK／外部キー制約、索引、ビュー、シーケンス、enum型、SQL／PLpgSQL関数に対応しています。
関数のオーバーロードは引数のシグネチャで識別し、再作成後も安定した識別情報として使います。

メタデータは、表、索引、ビュー、シーケンス、enum型、関数の実行可能なCREATE定義を保持します。
補助的な列・制約もSchemaモデルから参照できます。表定義はHash分割キー、隠し列・生成列、column family、STORING索引、述語を保持します。
Schema XMLと標準CREATE Factoryを使って、これらをまとめて再作成します。検証したビルドではSHOW CREATE TYPEを使えないため、enumのDDLは順序付きカタログラベルから再構成します。

完全な`definition`を正とします。補助フィールドを編集しても、そのSQLは書き換わりません。このようなオブジェクトを変更する場合は定義を編集してください。
定義を持たない新規モデルの表・索引・シーケンスには、互換性のあるPostgreSQL CREATEジェネレーターを使います。
移行先トポロジーの変換と循環外部キーの再構成は、CREATEの検証とは別の作業です。

## スキーマ差分、ALTER、DROP {#schema-differences-alter-and-drop}

新しく読み取った元のSchemaと、明示的に編集または別途読み取った移行先に対して、既存のレジストリAPIを使います。

```java
var registry = dialect.createSqlFactoryRegistry();
registry.getOptions().setDecorateSchemaName(true);
var operations = registry.createSql(original.diff(target));
```

生成結果はレビュー可能な操作で、生成自体はSQLを実行しません。
検証済みの変更には、表・列の名前変更、通常列の追加・削除、列の型・既定値・NULL制約、CHECK／UNIQUE／外部キー制約、STORING・述語付き索引、表・列・索引のコメントが含まれます。
検証した変更では既存行の値を保持します。既定値付きのNOT NULL列の追加にはCockroachDBのネイティブなバックフィルを使います。
既存列の変更時に、互換性のない値を自動で修復することはありません。

表のALTERは、保存済みCREATE定義があってもモデル化された構成要素を使います。定義だけを変更する表の差分は拒否します。
索引の構造変更には、更新した完全な定義を渡すか、明示的に定義を消してモデル化されたキー・INCLUDE列・述語を使う必要があります。
古い定義が編集内容を黙って上書きすることはありません。索引の置換はDROP後にCREATEし、依存オブジェクトがあると失敗する場合があります。
UNIQUEの削除は、それを所有する索引を対象にします。DROP操作でCASCADEを自動追加することはありません。

関数・ビューには移行先の完全なCREATE定義を使い、CREATE OR REPLACEで変更します。
関数の識別情報・シグネチャの変更には明示的な移行が必要で、サーバー側の戻り値の型・依存関係の制約も適用されます。
テストでは、置換中も他の関数オーバーロードと依存ビューを保持しています。
enumは、型を使う既存行を保持しながら、順序付きラベルの追加と1つのラベルの名前変更に対応します。削除・並べ替えは拒否します。

シーケンスのメタデータには、開始値、増分、最小値、最大値、循環、キャッシュサイズも含めます。
Readerは既存の定義取得クエリ内で、保存済みCREATE定義からキャッシュサイズを読みます。共通の整数フィールドの範囲を超える値は完全な定義に保持します。
ALTERは、現在値をリセットせず、増分、範囲、開始値、キャッシュ設定を変更できます。
同一スキーマ内の名前変更には、個別に明示的な`originalSequence.diff(renamedSequence)`を使ってください。1つの`ALTER SEQUENCE … RENAME TO`文を生成します。
適用前に依存する表の式を確認してください。CockroachDBの仕様では、新しいシーケンス名はそれを使う表へ伝播しません。

同じデータベース内の移動では、クローン上のスキーマ名だけを変更し、明示的なシーケンス差分をレジストリへ渡します。
生成する`ALTER SEQUENCE … SET SCHEMA`は元のシーケンスを修飾し、既存のスキーマを移動先とします。対象データベースへ接続した状態で実行してください。
[CockroachDBのALTER SEQUENCEリファレンス](https://www.cockroachlabs.com/docs/v24.3/alter-sequence)

キャッシュだけの変更では、クローンしたシーケンスの`Sequence.cacheSize`を変更します。
生成SQLは、元の定義に明示されたPER SESSIONまたはPER NODE句を保持します。キャッシュを無効にするには1を使います。範囲の変更には明示的なSQLが必要です。
列による所有は、シーケンス定義の個別の差分で設定・解除できます。同じCREATE SEQUENCE本体を保ち、末尾の`OWNED BY schema.table.column`句だけを編集してください。
解除には`OWNED BY NONE`を使います。レジストリはモデル化されたシーケンスを対象に1つのALTER文を生成します。
所有先の参照では、大文字小文字が混在する識別子や特殊な識別子を引用してください。所有先の表を作成した後に使います。
[CockroachDBの所有関係の仕様](https://www.cockroachlabs.com/docs/v24.3/alter-sequence)

通常のシーケンスでは、`dialect.createSequenceRestartSql(sequence, 42L)`が、次の発行値を42にするレビュー可能なALTER操作を返します。
スキーマ修飾されたシーケンスモデルを使い、対象のデータベースで実行してください。モデルに最小値・最大値があれば検査します。
移行先データから再開値を決め、同時実行の書き込みと調整してください。通常のスキーマ差分はSTART WITHを設定として扱い、最終値の変更は拒否します。
上限値の取得と自動再現は別の作業です。

`dialect.createSequenceOwnerChangeSql(sequence, "Reporting Owners")`で、レビュー可能な`ALTER SEQUENCE … OWNER TO`操作を生成します。
既存のロール名を渡してください。ジェネレーターは`CURRENT_USER`のような名前も含め、名前を文字どおりの識別子として引用します。
ロールの所有権は、Schema差分や列による所有関係とは別の明示的な操作です。
[CockroachDBのALTER SEQUENCEリファレンス](https://www.cockroachlabs.com/docs/v24.3/alter-sequence)

Schema差分では、ビュー・関数を表より前に、表をシーケンス・型より前に削除します。外部キーの子表は親表より前に削除します。
追加・変更では、検証した依存先より前に前提オブジェクトを処理します。これは通常の非循環依存の検証で、すべてのルーチン・ビュー間の依存や、キーと参照の同時変更を保証するものではありません。
主キーの変更、生成列・IDENTITY列の変更や追加、上記の明示的なシーケンス移動以外のオブジェクト移動、高度なストレージ変更、既存オブジェクトのlocality変更には明示的な移行が必要です。
未対応の変更は、空のSQLを黙って返すのではなく、生成時に失敗します。

複数のDDL文をまとめた原子性は保証しません。各操作を確認して実行し、失敗を報告してください。部分適用後に再試行する場合は、Schemaを読み直してください。

## 配置の固有情報 {#placement-specifics}

配置は共通のSchemaモデルとXMLに保持します。通常の用途では1つの値だけで設定できます。

```java
table.getSpecifics().put("COCKROACH_LOCALITY", "GLOBAL");
catalog.getSpecifics().put("COCKROACH_PRIMARY_REGION", "us-east1");
```

| オブジェクト | 固有情報 | 値 |
| --- | --- | --- |
| Table | `COCKROACH_LOCALITY` | `GLOBAL`、`REGIONAL BY TABLE [IN region]`、`REGIONAL BY ROW [AS column]` |
| Catalog | `COCKROACH_PRIMARY_REGION` | 通常のリージョン名 |
| Catalog | `COCKROACH_REGIONS` | プライマリリージョンを含む、通常のリージョン名の任意のJSON配列 |
| Catalog | `COCKROACH_SECONDARY_REGION` | 上記リストに含まれる、プライマリとは異なる任意のリージョン |
| Catalog | `COCKROACH_SURVIVAL_GOAL` | 任意の`ZONE`または`REGION` |

たとえば`COCKROACH_REGIONS`には`["us-east1","us-west1"]`を指定できます。
localityのSQL句のリージョンは、必要に応じて`REGIONAL BY TABLE IN "us-east1"`のように引用してください。
`IN PRIMARY REGION`と、引用された独自の行リージョン列にも対応します。
移行先に指定リージョンが既にあり、CockroachDBのレプリケーション、ライセンス、障害耐性目標の要件を満たしている必要があります。

表の読み取りでは、SHOW CREATEの外側のLOCALITY句を、既定値、引用名、コメントから区別して抽出します。
明示的なlocality固有情報は、保存済み定義の**その句だけを上書き**し、表本体とコメントは維持します。
保存済み定義がなければ、通常のモデル化されたCREATEに句を追加します。固有情報を削除しても保存済み定義のlocalityは残ります。
保存済みSQLから意図的に削除する場合は、定義を消去または編集してください。不正なlocality値は生成時に拒否します。
配置固有情報のCatalog／Table ALTERには、引き続き明示的な移行が必要です。

Catalogの読み取りでは、現在のデータベースに対してSHOW REGIONSとSHOW SURVIVAL GOALを使います。
CatalogのCREATEは、**既存の移行先データベース**にPRIMARY REGION、不足する追加リージョン、SECONDARY REGION、SURVIVEを適用し、その後で内容を生成します。
共通のCatalog APIと同じく、データベース自体の作成・選択はしません。対象のデータベースを選択した接続で実行してください。
Cockroachの`USE`やデータベース別のJDBC URLを使えます。PostgreSQL JDBCの`setCatalog`では切り替わりません。
既存リージョンは削除しません。配置固有情報がなければ通常のCatalogの動作を保ちます。
既定のCREATE-if-absentオプションでは、データベースのpublic Schemaの再利用も認めます。無効にすると厳密なスキーマ作成になります。

PRIMARY REGIONは`public.crdb_internal_region`を所有します。複数リージョンのデータベースでは、このエンジン管理のenumを個別に作成可能なTypeとしてモデル化しません。
依存列では修飾名を維持します。通常のデータベースや他のスキーマにユーザーが作成した同名の型は、引き続き読み取れます。

実DBマトリクスは、1つのリージョン・ゾーンを宣言した所有する単一ノードコンテナを使います。
3種類すべての表locality、独自の行リージョン列、固有情報による上書き、Catalog／TableのXML・DDL再作成、通常の非リージョン型データベースを検証します。
追加リージョン、セカンダリリージョン、REGION障害のSQLは生成テストで確認し、複数リージョン環境での実行は検証していません。
公式の[SHOW CREATEの例](https://www.cockroachlabs.com/docs/v24.3/show-create)を参照してください。

## データとトランザクション {#data-and-transactions}

通常のバルクAPIは専用Providerを自動選択します。COPYはPostgreSQLのストリーミング実装を再利用します。
Executorが所有するCOPYトランザクションは成功時にコミット、失敗時にロールバックし、自動コミットを復元します。
既存の呼び出し側トランザクションは、呼び出し側の所有のままです。

UPSERTは、CockroachDBの`ON CONFLICT`によるストリーミングJDBCバッチ、共通のバルクPlanner、キー検証、重複ポリシーを使います。
挿入・更新、挿入のみ、更新のみ、キーだけの表に対応します。JSON、組み込み配列、UUID、Unicode、バイナリ値、小数を検証しています。
PostgreSQLの一時テーブル構文`CREATE TABLE AS ... WITH NO DATA`は使いません。
この経路ではステージング表を作らないため、ステージング表名の指定は拒否します。未対応のバッチオプションには、引き続き対処方法を示す検証エラーを返します。

既定のExecutor所有のUPSERTトランザクションは原子的です。`useTransaction`を無効にすると、後続の失敗前に先行バッチがコミットされる場合があります。
Providerは呼び出し側のトランザクションをコミットもロールバックもしません。
SQLSTATE **40001**は呼び出し側へ伝播します。再実行可能な行ソースを使い、トランザクション全体を再試行してください。
消費済みストリームを自動で再試行することはありません。共通の移行チェックポイント／再開と、チャンク単位ロードも検証済みです。

1次元のenum配列について、メタデータ、Schema XML、保存済み・モデル化されたCREATE DDL、COPY、JDBC UPSERTを検証しています。
要素型には、組み込み型と衝突する名前も含め、引用したスキーマ・型名を保持します。
先頭のアンダースコアから推測せず、カタログの識別情報から配列要素を解決します。
テストはSQL NULL、空配列、NULL要素、文字列リテラル`NULL`を区別し、カンマ、引用符、Unicodeラベルを確認します。
不正なenum値はデータベースエラーを伝播し、Executor所有のバルクトランザクションをロールバックします。
任意のユーザー定義型や入れ子の配列は未検証です。[CockroachDB 24.3の配列リファレンス](https://www.cockroachlabs.com/docs/v24.3/array)を参照してください。

## テストと制限 {#tests-and-limits}

```shell
./gradlew :sqlapp-core-cockroach:test :sqlapp-core-cockroach:assemble
./gradlew :sqlapp-core-dialect-test:cockroachCompatibilityTest
```

このマトリクスは、所有するローカルTestcontainersを起動・削除し、UUIDのスキーマを使います。外部DBや本番DBへの接続を許可するものではありません。

未検証の範囲は、複数ノードの障害・再試行・性能、locality／リージョン／ゾーンのトポロジーマッピングと任意のゾーン構成、ACL・所有者の再現、プロシージャ、トリガー、domain、全データベースの列挙、シーケンス上限値のスナップショット、一般的なtransactional DDLの保証です。
これらは別の作業であり、PostgreSQL互換であることだけでは対応を示せません。
[互換性の証跡と未対応項目](../docs/compatibility-history.md#cockroachdb-dedicated-dialect)を参照してください。

表の名前変更では、明示的に`originalTable.diff(targetTable)`を生成してください。
Schema差分は名前で照合するため、同じ表IDを持つ削除・追加の組み合わせは、意図しないデータ損失を避けるため拒否します。
安定したIDがない場合は、削除・追加の操作を明示的にレビューしてください。Schema差分から名前変更の意図は推測できません。

メタデータの読み取りは、表・ビュー・シーケンスそれぞれの定義集合ごとに1つのクエリと、結合したENUMクエリを使います。索引定義は通常の索引クエリを再利用します。
クエリ数の回帰テストでは、オブジェクト数の増加を確認します。
[メタデータ監査の修正](../docs/compatibility-history.md#postgresql-family-metadata-audit-fixes-2026-10-11)を参照してください。

## マテリアライズドビュー {#materialized-views}

基準となる24.3では、`COMMENT ON TABLE`によるマテリアライズドビューへのコメントに対応していません。
CREATEは、ビューまたは列の`remarks`が設定されたモデルを拒否します。モデル化された`TABLESPACE`も拒否します。
サーバー側のResolverは`IsTable()`を必要とし、ビューを除外します。
[コメントのPlanner](https://github.com/cockroachdb/cockroach/blob/v24.3.0/pkg/sql/comment_on_table.go)と[記述子の型検査](https://github.com/cockroachdb/cockroach/blob/v24.3.0/pkg/sql/catalog/descpb/structured.go)を参照してください。

CockroachDB 24.3以降では、マテリアライズドビューを通常の表・ビューと分けて`Schema.mviews`へ読み取ります。
Readerはクエリを`statement`に保持し、列をまとめて取得します。CREATEは可視列の名前を順番どおりに使い、元の列リストの別名を保持します。
明示的に指定した完全なCREATE定義を優先します。マテリアライズドビューの定義取得クエリはスキーマ・オブジェクト名のフィルターをバインドし、要求した集合を1回のSELECTで取得します。

Schema差分は、通常ビューより後にマテリアライズドビューを作成し、通常ビューより前に削除します。複雑な依存グラフでは明示的な順序指定が必要です。
既存マテリアライズドビューの索引だけの変更にも対応し、表の索引と同じCREATE、DROP、置換ルールを使います。ビュー定義の変更には明示的な移行が必要です。
同じスキーマ内の名前変更には`registry.createSql(originalView.diff(renamedView))`を使います。
元の名前を修飾し、既存ビューを維持して名前を変更します。Schema差分は名前で照合し、名前の変更を削除・追加として表します。
メタデータはマテリアライズドビューのカタログIDをXML往復で保持します。同じIDを持つ削除・追加は名前変更の可能性があるため拒否します。
明示的な名前変更にはビュー単位の差分を使ってください。
同じデータベース内の移動では、最初に読み込んだビューをクローンして切り離した元のモデルを得ます。それをさらにクローンし、移行先のスキーマを設定します。
2つの独立したモデルの差分をレジストリへ渡すと、元のオブジェクトをスキーマ修飾した`ALTER MATERIALIZED VIEW … SET SCHEMA`を生成します。

```java
var original = schema.getMviews().get("totals").clone();
var target = original.clone().setSchemaName("archive");
var operations = registry.createSql(original.diff(target));
```

所有者の明示的な変更には`dialect.createMaterializedViewOwnerChangeSql(view, "Reporting Owners")`を使います。
既存のロール名と、スキーマを設定したビューを渡してください。メソッドは、呼び出し側が実行するSQLを返します。
Readerは現在のロールを、共通の`Mview.ownerName`プロパティへ記録し、XMLでは任意の`ownerName`属性としてシリアライズします。
CREATEはビューとその索引の作成後に指定された所有者を復元し、所有者だけの差分は`ALTER MATERIALIZED VIEW … OWNER TO`を生成します。ロールはあらかじめ存在している必要があります。
古いXMLの`specifics["COCKROACH_OWNER"]`は、`ownerName`がない場合にCockroachDBのCREATE Factoryが受け付けます。
明示的な`ownerName`があればそちらを優先し、新しいメタデータは共通プロパティを使います。
Readerはセカンダリ索引とそのCREATE定義を保持し、スキーマの作成ではマテリアライズドビューの後で索引を生成します。
主索引はCockroachDBがビューの作成時に生成します。
手動リフレッシュには`registry.createSql(view, SqlType.REFRESH)`を使います。ビュー名を修飾するには、レジストリの`decorateSchemaName`を有効にしてください。
呼び出しは、呼び出し側が実行するSQLを返します。

カタログメタデータからの再作成では、ビューのクエリからデータを格納します。リフレッシュのスケジュールや、元のデータ格納状態の保持は対象外です。
24.3.0／25.4.0のDockerマトリクスには、引用された別名とセカンダリ索引を読み、XML往復後に両方を再作成するケースが含まれます。

2026-11-11には、24.3.0と25.4.0のそれぞれでマテリアライズドビューのテスト3件が成功しました。
XML／CREATE／DROP、索引差分、手動リフレッシュ、名前変更、スキーマ移動、明示的なロール所有者の変更を確認しています。

```shell
./gradlew :sqlapp-core-dialect-test:cockroach24CompatibilityTest --tests '*MaterializedView*' :sqlapp-core-dialect-test:cockroach25CompatibilityTest --tests '*MaterializedView*'
```

## 明示的なSQL操作 {#explicit-sql-operations}

CockroachDBはPostgreSQLの`CHECKPOINT`に対応していません。レジストリでは`SqlType.CHECKPOINT`を未対応とし、`createSqlRequired(CHECKPOINT)`は実行前に失敗します。
標準の`COPY_FROM`、`COPY_TO`、制約検証には引き続き対応します。
新しいPostgreSQLのCOPYオプションは、継承するPostgreSQL 11の互換性基準に照らして検査します。

## sqlapp Transform {#sqlapp-transform}

VIEW、TABLE、INCREMENTALモデルは、PostgreSQLの検証・マテリアライズ処理を再利用し、CockroachDB専用の所有権マーカーを使います。
既定の`replacement=AUTO`はDELETEへ解決します。リレーションの同一性とトランザクション保証を保つため、明示的なTRUNCATEは拒否します。

Runnerには、読み書き可能なSERIALIZABLEトランザクションが必要です。
`autocommit_before_ddl=off`と`default_int_size=4`を**その実行内だけ**設定し、DDLが先行モデルをコミットすることを防ぎ、SchemaのINTの契約を保ちます。
設定はコミットまたはロールバックで元に戻ります。ステージ表には現在のスキーマ内の通常の一意な名前の表を使い、そのトランザクション内で作成・削除します。
実験的な一時テーブル機能は有効にしません。VIEWの所有権は、現在のスキーマ内にある内部管理表`_sqlapp_transform_views`で管理します。
キーはビューの記述子IDで、解決済みのモデル識別情報を保持します。最初のVIEWと同じトランザクション内で作成し、同名の無関係な表は拒否します。
以後の実行にはこの管理表へのSELECTが、VIEW作成にはINSERT／UPDATEも必要です。
実行間で同じcurrent schemaを使ってください。外部からビューを削除すると、内部管理表を明示的に整備するまで未使用の所有権行が残る場合があります。
現在のスキーマは存在している必要があり、実行ロールにはそこでのCREATE権限が必要です。内部の隠し列はモデルの列契約から除きます。

この経路ではPostgreSQLのadvisory lockを使いません。同時公開は、SERIALIZABLEの競合検出と通常のデータベースロックで制御します。
競合する実行はbeginRunで待機せず、SQLSTATE 40001で失敗する場合があります。モデルSQLや揮発性のある式を自動で再実行することはありません。
`lockTimeout`は事前に取得するadvisory lockではなく、データベースのロック待機に適用します。
モデルまたはデータテストの失敗時は、実行全体をロールバックします。低レベルExecutorの失敗を捕捉して、同じトランザクションで処理を続けないでください。
互換性のある既存表は、リレーションの同一性と依存ビューを保持します。構造変更と、安全に扱えない出力機能は拒否します。

トランザクションの証跡には、トランザクションIDやコミット後の状態照会クエリは含めません。
コミット応答を失った場合は結果が不確実なので照合が必要です。新しいモジュール依存やYAML形式は導入していません。
検証には使い捨ての単一ノード24.3／25.4コンテナを使います。複数ノードやクラウド環境は別途検証が必要です。
