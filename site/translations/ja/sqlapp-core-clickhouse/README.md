# ClickHouse の文字盤 {#clickhouse-dialect}

`sqlapp-core-clickhouse` ターゲット ClickHouse ** 24.8 LTS 以降**、Java 25. 古いサーバーは明示的に失敗します。 後でバージョンは 24.8 の実装に解決します。 実行時間依存性は `sqlapp-core` のみです。 アプリケーションは ClickHouse JDBC ドライバー ( `com.clickhouse.jdbc.ClickHouseDriver` ) を供給します。 Gradle プラグインとスイングアプリケーションには、そのドライバをバウンティングすることなく、このダイアレクトが含まれます。

## データベースの読み込みと再作成 {#read-and-recreate-a-database}

```java
ClickHouse dialect = (ClickHouse) DialectResolver.getInstance().getDialect(connection);
Schema schema = dialect.readSchema(connection, "analytics");
List<SqlOperation> ddl = dialect.createSqlFactoryRegistry().createSql(schema, SqlType.CREATE);
```

データベースは sqlapp `Schema` にマップします。 null のデータベースは、接続を切り替えることなく `currentDatabase()` を解決します。合成 `ClickHouse` カタログは共有型コンテナで、SQL の名前の一部ではありません。Schema /Catalog CREATE には子オブジェクトが含まれています。システムデータベース、セッション一時テーブル、EPHEMERAL 入力とMaterialized-view 内部ストレージテーブルは、補足 メタデータ から省略されます。SQL UDFs はグローバルであり、`default` 8 Schema に一度表示されます。

リーダーは、セットベースのカタログクエリを使用します。追加のテーブルは、テーブル、列、インデックス、またはプロジェクションごとに追加のクエリを引き起こしません。テーブル、ビュー、Materialized-view、SQL UDF `definition`フィールドは、完全な実行可能なCREATE SQLを保持します。埋め込まれたTTL、エンジン引数、コーデック、投影および新しい句は、authoritativeままです。 CREATEは定義を再再生します。したがって、オブジェクトの名前を変更または再設定する必要があります。 Server-redacted分岐に渡された秘密の構成は、DFの対象外でなければなりません。

投影は`system.projections`なしで24.8を含む完全なテーブルDDLから、抽出されます。 Schema IDはエスケープされた`table/name`のコンポーネント(`~`のための`~0`、`/`のための`~1`); `clickhouse.name`は物理的な名前を保持します。 異なるテーブル上のIdentical投射名は明確に残ります。 MergeTree主キーは物理的`clickhouse.primary_key`の特異物、決して関連の一意制約です。

## モデル化されたオブジェクトを作成する {#create-modeled-objects}

```java
Table table = new Table("events").setSchemaName("analytics");
table.setDialect(dialect);
table.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNullable(false));
Column attributes = new Column("attributes");
dialect.setDbType("Map(String, Array(Nullable(UInt64)))", null, null, attributes);
table.getColumns().add(attributes);
List<SqlOperation> ddl = dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE);
```

デフォルトは `ENGINE = MergeTree ORDER BY tuple()` です。 これは、独自性や重複排除を妨げません。 ネイティブ型の場合、Tuple フィールド名、Enum ラベル、ラッパー、精度およびタイムゾーンは、XML を存続させ、製品/バージョン メタデータ が enclosing Schema を識別するときにクローニングします。 以前に読み込まれたテーブルを列から再生するには、意図的に `definition` をクリアし、モデル化されたプロパティで必要なすべてのネイティブ句を保持します。

配列、地図と名前のTupleタイプは、共有カラム.typeStructure:Arrayマップをリストに表示し、MAPにマップし、Tupleという名前でSTRUCTフィールドを注文しました。SQLbuilder は、dataTypeName が省略されたときにのみ構造からこれらのタイプを生成できます。複雑なカラムには OTHER と nullable=false を使用します。Nullable/LowCardinality Wrappers、Enum ラベル、Decimal Precision および time ゾーンを含むネイティブスカラーの葉は正確な式を保持します。Postal Tuple、Nested、Variant、Dynamic および集合型は、フィールド名やユニオンタグを発明せずに独自の表現を保持しています。TypeStructure は補足的です。メタデータ; 既存の dataTypeName を保持します。JDBC/RowBinary 値輸送。コーデックやクロスベンダーの変換は追加されません。

両方の表現が供給されると、それらは同意しなければなりません。 コンクリートスカラーデータタイプとレガシー配列寸法の競合も失敗します。 固定アレイ、UNIONおよびexplicitフィールドのnullabilityは直接構造マッピングがなく、生成に失敗しません。 ネイティブNullableスカラーリーフとしてnullableタプルメンバーをエクスプレスします。 既存の完全なテーブル定義はauthoritative:編集された列から再生する前に明確な定義です。 メタデータXMLとクローンは、追加のカタログクエリなしで構造を保持します。

任意テーブルの指定はネイティブSQLの片を含んでいます:

| キーキー | 意味する |
|---|---|
| `clickhouse.engine`の特長 | エンジン式、例えば`ReplacingMergeTree(version)` |
| `clickhouse.order_by`の特長 | 並び替え式 |
| `clickhouse.partition_by`の特長 | パーティション式 |
| `clickhouse.primary_key`の特長 | 非ユニークなスパースの主流式 |
| `clickhouse.sample_by`の特長 | サンプリング式 |
| `clickhouse.ttl`の特長 | TTL式 |
| `clickhouse.settings`の特長 | エンジン設定 SQL |

スキャッピングインデックスは、CREATE と独立した CREATE/DROP をサポートしています。`Index.statement` を式に使用し、`clickhouse.type` をインデックスタイプとオプションの正 `clickhouse.granularity` (デフォルト 1 ) にします。プロジェクションクリエイト/DROP は関連するテーブルと SELECT `statement` 、または完全な `definition` を使用します。既存のデータ部品は、インデックスの変更後に自動的に MATERIALIZEd されません。

スタンドアロンインデックスALTERは、元の/ターゲットも受け入れますSchema式またはモデル化された列の変更、Clickhouse.type、clickhouse.granularityとインデックス名の違い。 DROP INDEXを返す前の置換を検証し、同じテーブルでADD INDEXが続行します。 モデリングされた列の編集前のクリアステートメント; 注文、プレフィックスの長さ、NULLオーダー、INCLUDEおよびそれらの列のオプションは拒否されます。 テーブル/スキーマ移動、他のプロパティと完全な定義は明示的なネイティブを必要としますSQL. 2つの操作はトランザクションではありません: ADDの失敗は、ベーステーブルの行が残っている間、インデックスをabsent残すことができます。 既存の部品は自動的にMATERIALIZEdされていません。 表を読むメタデータ変更を適用した後に、その正規のCREATE定義は現在のままになります。

投影ALTERは、SELECTだけに2つのモデルの投影の違いを受け入れます`statement`または物理的な名前の変更。読まれた投影の使用`clickhouse.name`物理的な名前として、その範囲だけを変更メタデータID はオブジェクトの名前を変更しません。その特定の使用をしないでプロジェクトを承認しました`name`. これは、非空白のSELECTを含む置換を検証します。, 元の物理的な名前のDROPを返す前に、同じテーブル上の交換のADDに従った. この再構築はアトミックではありません: ADD障害は投影剤を残すことができます, ベーステーブル行が残っている間. 既存の部品は自動的にMATERIALIZEdされていません. テーブルの動き, 他の特性と完全な`definition`変更は、明示的なネイティブを必要としますSQL. 読み込まれたプロジェクションの表 CREATE 定義は権威を維持します; 読むスキーマ再びテーブルを再調節する前に投影変更を適用した後.

## SQL 操作と値転送 {#sql-operations-and-value-transfer}

Factoriesは、データベースの CREATE/DROP、テーブル CREATE/DROP/TRUNCATE、メモリ一時テーブル、LIMIT/OFFSET、INSERT、タイプされたINSERT_ROWS、ビュー/マテリアル化ビュー/ SQL機能 CREATE/DROP、コメント、通常のOPIMIZEを含むSELECTをサポートしています。

SQLUDF ALTER は Function.statement のモデル化されたラムダ本体と、注文された名前のみの引数の違いを受け入れます。引数は空の引数リストを含む追加、削除、名前変更、または再配置できます。対象となる引数リストで 1 つの CREATE OR REPLACE FUNCTION を生成し、グローバル名を非修飾します。ALTER および state-based Function/ の説明Schema違いは、引数の順序だけの変更を含む同じ発電機を使用します。変更されていない関数/スキーマ空のリストを返します。ルーチンの引数の違いは、名前ベースの追加/削除を使用しており、テーブル列の名前の推論とは独立しているため、引数を削除して名前を変更すると、署名された置換に有効です。 空のボディと空白/重複する引数名が失敗する前にSQL返されます。引数型/default/direction/nullability/readonlyオプションと、省略するのではなくモデル化された CREATE や ALTER によって非デフォルト引数プロパティが拒否されます。関数の名前は、スキーマ動く、完全な定義および他の機能特性は残ります未対応;実行可能UDF構成はこの操作の外にあります。取り替えはありますDDL, トランザクションのロールバックや依存するクエリ上のロックなし. ダイアレクトは、以前に関数を使用して計算されたデータを分析しません.

関数は、Authoritative complete CREATE の定義を保持します。SQL UDFs をモデル化して比較するには、既存の lambda 引数/body と両方のスナップショットに関する明確な定義を明示的に供給します。実行後に メタデータ を再読み込みし、オブジェクトを完全な定義から再作成します。

ビューとMaterialized-viewコメントは、 SET_COMMENT をサポートし、コメントのみALTERの差分, デフォルトでは、変更された状態のルートが使用されますSchemadiffs. Null はコメントをクリアします。SQL生成は、完全なCREATEの定義を再生したり、ビューUUIDを置き換えることなく、ALTER TABLE ... MODIFY COMMENTを使用します。 定義、SELECTボディ、セキュリティ設定、列、名前を変更し、スキーマALTERプランの変更はできません。 読むメタデータその後、オブジェクトをrecreating前にauthoritative complete CREATE定義を更新します。 コメントの変更はDDLトランザクションロールバックを提供していません。

CREATE_TEMPORARY と TRUNCATE_TEMPORARY は、同じオプションの TableOptions.temporaryTableNamePrefix/temporaryTableNameSuffix 関数を使用します。データベースの修飾子や元のテーブルモデルの変更なしです。 Truncation は TRUNCATE TEMPORARY TABLE を発しますので、同じ名前のパーマスタテーブルをトルーンカットする代わりに、欠落したセッションテーブルが失敗します。このアプリケーションは同じサーバーセッションを保持し、作成、使用およびトランカレーションを行う必要があります。JDBC接続だけでは HTTP セッションを阻害しません。JDBC0.9.8各シリアルワークフローの custom_http_params で一意の session_id がテストされました。このダイアレクトはセッションを自動的に構成しません。

ALTER の差はコラム ADD/DROP/RENAME/MODIFY/order、デフォルト/formula 取り外し、CHECK を扱います制約, skipping-index DROP/ADD, コメントとテーブルの名前変更. カラムMODIFYには、Array/Map/named Tuple typeStructureの変更が含まれています, 同じタイプのレンダラーを使用して、一貫性はCREATEとしてチェックします. 構造を編集するときにdataTypeNameを更新またはクリア. モデル化された列としてdeliberately読み取りテーブルを比較するには, 両方の比較スナップショットの完全な定義をクリア. 変換は、クリックハウスALTER規則に従います;SQL生成は、すべての変換が無損失であることを検証しません。各放出されたALTERは独立しています。未知の物理的変化、コーデック/世代別の変化と完全な変更DDL明示的に失敗します。DDL複数の操作ALTERはトランザクションではありません。

Registry.createSql(beforeSchema.diff(afterSchema, new DefaultSchemaEqualsHandler()))))は、サポートされているテーブルの変更(インデックスを含む)、ビュー/マテリアル化ビューコメント、SQLUDF 引数/body の変更と独立した投影変更。SchemaALTERは、既存のALTER工場に明示的なSqlType.ALTERで動作します。 インデックスと投影変更状態の違いは、既存のALTER工場への経路です。 すべての子供SQL操作リストが返される前に生成され、検証されます。未対応子は世代全体の要求を拒否します。実行は独立した順序を残しますDDL以前の成功したステートメントのロールバックなしのステートメント。

Schema の違いは、既存のデータベース内のテーブル、通常/材料化されたビュー、SQL UDFs および映写を作成します。追加または削除を含む計画のために、供給されたスナップショットの静的な依存関係は順序を決定します: CREATE/ALTER の前に依存関係、DROP 前の依存関係。テーブル除去は、実行時にそのデータを削除します。プランナーは、暗黙のカスケーディング削除を追加しません。保持された dependency は、DREDDION を欠落させたり、プロジェクト全体を複製したりしません。

```java
Schema target = before.clone();
target.getViews().add(new View("event_ids")
    .setStatement("SELECT id FROM events"));
List<SqlOperation> operations = dialect.createSqlFactoryRegistry()
    .createSql(before.diff(target, new DefaultSchemaEqualsHandler()));
```

管理されたデータベースのスナップショットを完全で一貫性のある前後に供給し、データベースエンジン/セッティングを維持します。メタデータ子供のコレクションをクリアするとき。静的FROM/JOIN参照(コンマリストを含む)、参照でテーブル評価される、モデル化された投影所有権、ターゲットへのMVと呼び出しSQLスナップショットに含まれているUDFは分析されます。モデル化された CREATE/ALTER の静的な非修飾された参照SQL変更なしで供給されたデータベースと修飾されます、Schemaオブジェクト。 Authoritative completeDDL決して書き換えられず、その関係のアイデンティティおよび参照を明示的に修飾しなければなりません。 ライフサイクル計画はdecoateSchemaName=trueを必要としています。 未解決またはその他のデータベースリレーションが失敗します。 他の関数名は、既存の組み込み/外部関数として扱われます。SQLUDFs はグローバルで、リーダーはデフォルトでそれらを公開しています。別のデータベースのスナップショットを投稿するときに管理されたUDFが明示的に含まれています。提供されたスナップショットの外部の依存性はチェックされません。

非帰的リレーショナルCTEは、名前AS(SELECT ...)宣言を含むブロックで1つをサポートします。 後での宣言とメインSELECTは、以前のCTEを参照することができます。 定数、キャスト、集計を含む式(名称として押し出し)を持つスカラーリングは、これらのCTE宣言と混合される場合があります。 マネージドへの呼び出しSQLscalar 式内の UDFs は、依存関係のエッジを保持します。 Scalar aliases は値の名前のままです。 1 つをリレーションまたはコール可能な (テーブル参照としてパースされる IN オペランドを含む) として使用することは拒否されます。 Lambda 式とスカラーサブクエリは残ります未対応. 名前がローカルに残ります;物理的な参照だけはデータベースを受け取ります適合性検証. 名前が現在のか後でCTEと衝突するときに明示的に修飾された物理的関係を使用して下さい。影の物理的な関係が支えられる引用された名前およびCTEの名前。完全なネイティブDDL元の CTE のテキストを保ち、修飾された物理的な参照を要求して下さい。 各ブロックは限られます256宣言。 再帰的/自分自身/フォワード参照、ブロック付きネスト/マルチプル、明示的なCTE列リストおよびCTEクエリで操作を設定することは拒否されます。

これは保守的な依存性分析であり、完全なClickHouseではありませんSQLパサー。 ライフサイクル計画は、他のサブクエリ、テーブル機能、文字列ベースの辞書/joinの検索結果、リフレッシュ/スケジューラの依存関係、動的パラメータ、ドル引用テキスト、オンクスター、一時テーブル、クリエイトテーブルAS、およびメモリ/マージツリーファミリーエンジン以外のエンジンを拒否します。 非リテラルな操作で機能的なIN表現は拒否されます。 リスト内の文字化がサポートされています。 識別子の引用、エスケープされた引用符、文字、およびコメントは異なります。SQL依存性ネスティングは制限されます256レベル。これら制限は、ライフサイクルのスナップショットを分析する際にも変更されていないオブジェクトに適用されます。

データベースのプロパティ/名前、テーブルの名前/モフ、オブジェクト型置換、古い依存関係を削除しながら保持された dependent を再配線し、テーブルと既存のプロジェクションの同時変更が別々にレビューされた計画を必要としています。 サーバーカタログは再チェックはありません。DDLロック、クラスターの調整またはトランザクションロールバック。 呼び出し側は同時/外部の変更を調整しなければなりません。 変更されていないオブジェクトは生成しませんSQL. モデル化されたオブジェクトとして読み取りテーブルを編集するときは、スナップショットと再読の両方で完全な定義をクリアしますメタデータ実行後、Authoritative CREATE の定義を更新します。Schemaclones はソースを保存しますDialectコピーされた列を有効化する前に、ネイティブスカラー名と型分類はこのワークフローの間に安定しています。

UPDATE/DELETE は MergeTree のミューテーションをとります`mutations_sync = 2`. 発信者は論理的なキーの述語を供給しなければなりません;物理的な分類のキーは絶対に独特ではないです。使用可能な論理キーのないテーブルは失敗しますSQL世代別とともに`MissingWhereClauseKeyException`, ClickHouseから読み取るテーブルを含むメタデータ. 既知のソート/パーティションの列が失敗する更新。 これらの操作は、トランザクションロールバックまたは関連する影響を受ける保証を提供していません。

`BulkInsertResolver`はJDBCバッチプロバイダを発見します。 これは、ALIAS / MATERIALIZEDカラムを除外し、バッチサイズ/タイムアウトを表彰し、失敗を伝播します。 それは自動コミットを必要とし、未対応バルクオプションを拒否します。 以前のバッチは故障後にコミットされることがあります。 一般的なJDBC_BATCHパスもサポートされています。

ダイアレクトのJDBC読み取りプロジェクション(`Options.jdbcRead`;自動的に`JdbcDynamicRowIteratorHandler`で有効)を使用し、`setDialect(dialect)`で作成される`JdbcHandler`インスタンスを手動で設定します。文字列/FixedStringカラムは、HexadecimalトランスポートとVARBINARY/byte[]にマップして、無効なUTF- 8およびパディングを保存します。正確な整数/デシマルパラメータは、宣言されたタイプにキャストされます。タイムスタンプはUTCのインスタントを使用していて、DateTimeTimeTimeTimeS StringはVARCネイティブゾーンを生成します。

Array/Tuple/Map、Variant/Dynamic タグと総計ステートを含む複雑なOTHER値は、ネイティブタイプのシングル値 RowBinaryエンベロープを使用します。 ポータブルテキストフォームは、`sqlapp-clickhouse-rowbinary-v1:`. Binding は、サーバー側の RowBinary リーダーを使用する前にネイティブタイプを検証します。そのヘッダなしで任意の byte[] が拒否されます。Java の未加工コレクション値はランタイムを必要としますJDBC0.9.8パブリック RowBinary ライター API. ダイヤルはそれに対するコンパイラの依存性がありません。 タイプ変更には、明示的な変換が必要です。 任意のサーバーのバージョンを渡るアグレゲート状態の互換性は、一致するタイプ名で保証されていません。

INSERTは、タイプタグを保存するために、ネイティブな複雑な値に対してSELECTを使用します。 INSERT_ROWSは、共有されたSELECT/UNION all拡張で境界線グループをサポートしており、同じカラム-aware RowBinaryリーダーとバンダーがサポートされています。これにより、VALUES型推論を回避し、Variant/Dynamicタグ、総計状態、およびネストされたBytesが保持されます。ClickHouseのリテラルSELECTは、ゼロから生成されるDataSetを除外します。SQLリテラルは、正確な数値、バイナリ文字列、UUID、一時的値、Array/Tuple/Map をサポートし、ネイティブエンベロープをタイプしました。非タイプのあいまいなバリアント/ダイナミック/アグレゲートリテラルが失敗します。 BigDecimal と BigInteger のリテラルは、ストリングからキャストされます(デシミカルは、ネストされた値を含む)、フローティングポイントのリテラルラウンドを避けるためです。

DuckDB の相違点は非審議的である:

- リレーショナルPRIMARY KEY/UNIQUE/FOREIGNキー、アイデンティティまたはシーケンスエミュレーションなし。
- 一般的なバルク MERGE/UPSERT またはアトミック SCD2 スナップショットはありません。インプレメンタル モデルは、ステージ付きテーブルの交換によって論理キー UPSERT をサポートします。モデル実行は独立して公開します。ReplacingMergeTree は即時トランザクションのセマンティックスを供給しません。
- DDLロールバック、繰り返し読まれたスナップショット、自動FINAL/DEDUPLICATE、クラスターDDLまたはアプリケーションサーバー設定の変更はありません。

共有 API の追加は、後方互換 `Dialect.normalizeDataTypeName` と default-false `JdbcTypeHandler.supportsOtherJdbcBinding` hooks です。オブジェクトが添付されている場合、親 Dialect は優先されます。削除されたクローンは独自の Dialect を保持します。既存の設定と Schema XML 形式は変更されません。

## 移行モデル {#migration-models}

一般的な`executeMigrationModels`タスク/コマンドは、SPIを介してClickHouseモデルの実行者を発見します。ランタイムモジュールはまだコアに依存しています。その明示的な指定が必要なインテグレーションテストは、実際のYAMLパスを操作するためのコマンドに依存し、HSQLDBでは異なるエンジンに出版物を検証します。

モデルの依存関係は、明示的な`/*$ref('model')*/placeholder`参照からのみ来ます。モデルの実行は、上記のSchema -difference SQLの依存性パーサを使用しません:lambdas、スカラーサブクエリ、ネストされたまたは再帰的CTEは、リファレンス/テンプレートの解像度の後にClickHouseに渡され、サーバーのSQLサポートに従います。 彼らの使用は、パーサーの制限をトリガーしません。

VIEW、TABLE、INCREMENTALモデルは、共有依存性計画、パラメータ、インラインフィクスチャユニットテスト、データテスト、宣言された出力タイプ/論理キーおよび修正モデル選択をサポートしています。 Atomicデータベースと自動コミットが必要です。 各モデルは、ランダムなステージ名に基づいて構築され、EXCHANGE(既存の対象)またはRENAME(新しいターゲット)を使用して独立して検証および公開されます。 完全なSELECT結果は一度に段階化されます。 廃止されたタイプは、損失キャストを拒否し、オーバーフロート、過剰な長さ、LLNは、既存の鍵を置き換える前のモデルです。制約. 名前付けされたデータベースの欠損はアトミックとして作成されます。 宣言された文字列は有効なUTFを必要とします-8;バイナリ列は任意のバイトを保持します。生成されたターゲットマッピングは、UTF-として宣言された文字列をデコード8別のエンジンにコピーするとき。非トランザクションのClickHouseソースは、外部トランザクションなしで読み込みます。クロスクエリスナップショットの一貫性は約束されません。

包括的なモデルは、検証されたデルタを段階的にし、鍵がそれから浮上している古い行を保持し、デルタを追加し、その系統コメントで完全な置換を原子状に公開します。 複合キーと同じデルタを再試行するサポートされます。 古い行とスキーマあまりにもチェックされている; 欠落/変更されたリネンは、選択した出版物の前に完全リフレッシュを必要とします. 空のデルタは、古い行を保持します; フルリフレッシュは、空のテーブルを公開することができます. ネイティブ構造のコピーは、インクリメンタルラン中にインデックスを保存します, 投影と物理的な設計. これは、完全なテーブルを書き換えます, フルテーブルストレージ/I / Oではなく、場所の変異を提供することができます. 専門マージTreeエンジンが拒否されます. TABLE/fullrecreateの完全な出力を完了スキーマモデルから、手動で追加された物理的な設計を保ちません。タイプされた変数の符号化は材料化およびモデル単位のテストによって共有され、Decimal/を維持します256-bit整数精度、フローティングタイプとバイナリバイト。

実行中のトランザクション、ロールバック、または共有ソーススナップショットはありません。以前の出版物は後続の失敗を生き延びます。コマンドエラーと結果はこれを状態にします。 SUCCESSモデルは公開されず、失敗/スキップされたモデルが別々に報告されます。ビルド後のデータテストが実行されるので、障害のある葉は所定の場所で出力を公開しています。成功した状態とターゲットマッピングのアーティファクトは、故障では進んでいません。リトリーは、クエリ内で再開するのではなく、選択した出力を再構築します。同じエンジン/データコンポジションにスコープドし、外部ライターおよびUrunch/Urund/Urbases/Urund/DDL指紋はまだビルド前に撮影されたスナップショットと一致しなければなりません。ステージUUIDは、各成功したCREATE直後に記録されます。出版物は、結果UIDの所有権を検証し、UUIDが予想されるオブジェクトに一致するステージのみクリーンアップします。 これらのパー-DDLカタログは所有権を保護します;メタデータリーダーは、セットベースのクエリ動作を保持します。

依存した材料化されたビューまたは行のポリシーを持つターゲットは、モデルの執行者によって公開することはできません。 選択したモデルの完全なセットは、任意の出力変更の前にチェックされ、各ターゲットは出版物の直前に再びチェックされます。 クエリは、要求されたデータベース/テーブルのペアのためにバッチ化されています。 別のスキーマの関連名やポリシーがビルドをブロックしません。 ポリシーは削除されず、依存するビューは別のUIDにリバウンドされません。 自動出版モデルを使用する前に、そのようなターゲットを明示的に見直して解決します。 遅い再確認は、ソースを解除するか、またはロック解除します。

EXCHANGE/RENAME 例外は、成功後に失われた応答を含むすべてのステージクリーンアップをスキップします。 ClickHouseModelPublicationException.details() は、ターゲット、元のターゲット UUID、置換 UUID、パブリッシングステージ名、および保持または 未検証 ステージ名/ UUID を公開しています。 Runner とパイプラインの失敗メッセージは、SELECT テキスト、行値、または未加工ドライバー メッセージなしでこの安全な証拠を運ぶ。元の JDBC は、診断用の Java 発信者に直接使用できます。

| ステータス | 意味する |
| --- | --- |
| コンサート | 出版は試みられたが、所有権は確認されていない;再試行またはクリーンアップの前に両方の名前を点検して下さい。 |
| PUBLISHED_CLEANUP_FAILEDの特長 | 新規出力が確認されました。一部クリーンアップが失敗したり、UUIDが変更されたりしました。 |
| NOT_PUBLISHED_RETAINED(未塗装) | 出版は試みられなかった;安全に取り除かれることができない段階を残した失敗した造り。 |

replaceUuid/publishingStage は、あらゆる出版物の試みの前に null です。createUuid はオブジェクトを元々段階的に識別します。必ずしも EXCHANGE の後のその名前の下にあるオブジェクトです。元の TargetUuid と置換Uuid でライブ UUIDs を比較し、Uuid はクリーンアップタイムの観察だけではありません。名前は既に未確認の RENAME または DROP 後に absent することができます。以前の失敗から保持されたステージは、非公開ロールバックリザールなしで完全に削除されません。DDLchecks は楽観的であり、ライターをロックしたり、データのスナップショットを提供していません。同時並列の作家/ランスを調整します。突然のプロセス出口は結果ファイルの永続性を予感できます。ネイティブカタログと残りの _sqlapp_model_ オブジェクトを手動でチェックしてください。自動回復はありません。

直接ファイルソース, TABLE/VIEW 親切な変更と完全なトランザクションのマイグレーションパイプラインは、未対応 のままであり、出版物の前に失敗します。. executor API は、デフォルトのトランザクション/preflight/parameter ホックを追加します。; 既存の executors はトランザクションの動作を維持します。. Runner の結果は、トランザクションモードコンポーネントを追加し、既存の 3 つの引数コンストラクタを保存します。 YAML および状態のフォーマットは変更されません。. [共通ガイド](../docs/gradle-plugin/migration-models.md) を参照してください。.

## 移行パイプライン {#migration-pipeline}

共有 runMigrationPipeline コマンドは、同じパイプライン YAML と承認フィンガープリントで ClickHouse をサポートしています。デフォルトでは初期のコピーを空の入力テーブルにロードします。既存のバルク executor はファイルの進捗状況を使用しますチェックポイント自動チャンクなし再開またはリトリート。 重複保存検証は、ターゲットトランザクションや共有スナップショットなしで、個々のクエリ読み取りを使用します。 失敗したバッチは残っているかもしれません。 再試行では、占有対象のターゲットを拒否します:転送結果を調べて、意図された空の状態に影響を受けたすべての入力を明示的に復元します。 成功した LOADステップは、オンに実行することができます再開. クロスプロダクツ CREATE_MISSING は、ソーステーブルのコピーを変換し、元の/candidate XML と構造化された CHMIG 診断を保持します。非null プライマリキーは列をソートするようになります。一意性および参照的な整合性はエミュレートされません。数値可能なプライマリキーは tuple() に戻り、既存の値がコピーされると ID 属性は削除され、インデックス/パーティションの変換はオプションであり、明示的です。通常の CREATE は厳しいままです。 参照してください。[ClickHouse 転送設定](../docs/gradle-plugin/direct-transfer.md#clickhouse-migration-conversion). トランザクション STAGED_REPLACE と増分 LOAD は実行前に拒否されます。

繰り返し可能な LOAD のリフレッシュには、 targetPreparation: TABLE_REPLACE with schemaMode: REQUIRE_EXISTING と check: true を使用します。 1 つの Atomic データベースの plain MergeTree テーブルを既存のインデックス/プロジェクトでクローン化します。 すべてのステージは、個々の EXCHANGE 操作の前に共有された転送サービスを通してコピーされ検証されます。 依存したマテリアル化されたビューと行のポリシーが拒否されます。 UUID/DDLガードのドリフトとUUIDは、ガードのクリーンアップをチェックします。外部のライターをコーディネートします。出版物は、全ジョブのロールバックなしでテーブルあたりです。出版物-state.jsonレコードの遷移とUUIDが出版物の前後に記録されます。 PUBLISHING/UNCERTAIN後の両方の名前を尊重します。 失敗した段階/古い行は手動検査のために残っています。 パイプライン再開それらを削除しません。 新鮮なレビューは、最終的なものを空にすることなく再試すことができます。 共有された TablePublicationProvider SPI は、ネイティブなカタログ/DDLこのモジュールでは、レビュー/アウトカムは古いコンストラクターを保持し、オプションの出版物証拠を追加します。Javaレコードパターンの消費者は、追加のコンポーネントを考慮する必要があります。

モデルは独立して公開します。ビルド/データテストに失敗すると、PUBLISHが公開されたエンジン出力を停止します。パイプラインはモデルごとにreult.jsonとトランザクションモードをリンクします。失敗したモデルは再開で再構築されます。交換されていないモデルとテストは、PUBLISHが失敗したときに一緒に行われます。IDEMPOtent incremental SQLを使用して、再試行の前に不確実なDDL /networkの結果を検査します。エンジンテーブルへの外部の変更は検出されません。トランザクションを完全に保持するために、既存のトランザクションを制限することなく、トランザクションを完了してください。

ClickHouse は、JDBC 0.9.8 が必須の JDBC メタデータ リストを提供していないため、転送対象の メタデータ 用のネイティブ Schema リーダー認証を宣言しています。 共有された supportJdbcTableMetadata hook デフォルトでは、既存のダイアレクトに当てはまります。 生産ドライバーの依存性や YAML フォーマットの変更は導入されません。

## 認証情報 {#verification}

正規テストでは、サーバーやClickHouse JDBCドライバは使用できません。

```text
gradlew :sqlapp-core-clickhouse:test
```

実際のエンジンテストは`sqlapp-core-dialect-test/src/dockerTest`で動作し、Testcontainersを使用します。それらは通常の`test`、`check`および`build`タスクとは別です。 破棄可能な Dockerサーバーとテストデータベースの作成/削除を承認した後:

```text
gradlew :sqlapp-core-dialect-test:clickhouseCompatibilityTest
```

これは固定** 24.8.14.39 **と** 25.8.33.6 **の画像を実行します。 1つのベースラインを選択するには、そのモジュールで`clickhouse248CompatibilityTest`または`clickhouse258CompatibilityTest`を使用します。 各ベースラインは、ピアを自動的に開始し、他のバージョンへのネイティブ転送をテストします。 コンテナは、各テストクラス後に停止され、障害が発生します。 テストでは、サーバーを停止する前にランダムな`sqlapp_test_*`データベースが残らないことを確認しています。 外部のJDBC URL、資格情報やホストボリュームも使用されていません。 元 module-localTest タスクと接続環境変数は、これらのタスクに置き換えられました。

一般的な Docker モジュールは、Docker-test runtime クラスパス で JDBC 0.9.8 を供給します。`compileDockerTestJava` は Docker を起動せずにテストをコンパイルします。実験的な Variant/Dynamic の設定は、接続をテストするために終了します。このダイヤルはアプリケーションでは有効ではありません。[ドッカーテスト操作](../sqlapp-core-dialect-test/README.md) を参照してください。

検証済みサーバー:**24.8.14.39** と**25.8.33.6**、使用して下さいJDBC** ホテル **0.9.8**。 テスト カバーメタデータ/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/XML/DDL、縛られたレクリエーションメタデータクエリカウント、物理設計とALTER、同期変異、ストリーミングおよびポータブルテキスト転送、ジェネリックおよびネイティブバッチパス、無効なUTF-8, 大きい数値境界線, nanoseconds, ネイティブタグと総計状態. クロスバージョン転送は、両方の方向でテストされました. モデルテストはまた、TABLE/VIEWの交換をカバーします, インクリメンタルコンポジットキーの更新, リネン/フルリフレッシュ, 物理的な設計を保持しました, フィクスチャー, 正確なタイプされたパラメータ, 部分的失敗埋め込まれた HSQLDB にテキスト/デシムの出版物を宣言しました。 他の新しいタイプの式を保持することは、それらの値がテストされたことを主張しません。

## 参考文献 {#references}

- [テーブルとビューのアトミック・エクスチェンジ](https://clickhouse.com/docs/sql-reference/statements/exchange)の特長

- [ClickHouse システム.tables](https://clickhouse.com/docs/operations/system-tables/tables)の特長
- [ClickHouseシステム。列](https://clickhouse.com/docs/operations/system-tables/columns)の特長
- [ClickHouse JDBCドライバー](https://clickhouse.com/docs/integrations/language-clients/java/jdbc)の特長
- [24.8カタログの実装](https://github.com/ClickHouse/ClickHouse/tree/v24.8.14.39-lts/src/Storages/System)の特長
