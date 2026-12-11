# CockroachDB ダイアレクト {#cockroachdb-dialect}

他の sqlapp のアーティファクトと同じバージョンで `com.sqlapp:sqlapp-core-cockroach` を追加します。`sqlapp-core-postgres` とその PostgreSQL JDBC ドライバーを再利用します。Cockroach 固有のドライバや共有された Schema XML の変更は必要ありません。

標準的な高レベルの記入項目ポイントを使用して下さい:

```java
Dialect dialect = DialectResolver.getInstance().getDialect(connection);
```

PostgreSQL ドライバーが PostgreSQL を製品として報告するコネクションを含む、CootroachDB リリースバナーを認識します。必要に応じて 読み取り専用 `SELECT version()` を使用します。認識されていない CockroachDB バージョンは明確に失敗します。Explicit 解像度は、Wire プロトコルの PostgreSQL バージョンではなく、Cockroach リリースバージョンを使用しています:

```java
Dialect dialect = DialectResolver.getInstance()
    .getDialect("CockroachDB", 25, 4, null);
```

## 検証済みのスコープ {#verified-scope}

最小限のリリースは 24.3. 破棄可能な 単ノード 適合性検証 行列は、**v24 を使用します。3.0 ** と **v25。4.0 **、31 実エンジンのテストはイメージごとに行われます。その後のリリースは同じベースラインに解決しますが、別々の 適合性検証 が必要です。

現在のデータベースのユーザ スキーマ 、テーブル、カラム、プライマリ/unique/check および外部キー 制約、インデックス、ビュー、シーケンス、列タイプ、SQL /PLpgSQL関数がサポートされています。 機能オーバーロードは、レクリエーションを横断する安定したアイデンティティとして引数の署名を使用します。

Metadataは、テーブル、インデックス、ビュー、シーケンス、エンタムタイプ、機能の実行可能なCREATE定義を保持します。 補足カラムと制約はSchemaモデルで利用できます。 テーブル定義はハッシュシャードキー、隠し/生成された列、列ファミリー、ストリングインデックスおよび述語を保存します。 Schema XMLと標準のCREATEファクトリーは、これらのオブジェクトを一緒に再作成します。 Enum DDLは注文したカタログラベルから再構築されています。 SHOW CREATEはTYATEはTYPEDが使用できません。

完全な`definition`はauthoritativeです:補完フィールドを編集することは、そのSQLを書き換えません。そのようなオブジェクトを変更するときに定義を編集します。定義なしで新しいモデル化されたテーブル/インデックス/シーケンスは、互換性のあるPostgreSQL CREATEジェネレータを使用していません。ターゲットトポロジーの翻訳とサイクティックな外部キーの再構築は、CREATE 適合性検証とは別々に残ります。

## Schemaの差、ALTERおよびDROP {#schema-differences-alter-and-drop}

既存のレジストリのエントリ ポイントを使用して、元の Schema と明示的に編集または個別に読み取り対象を読んでください。

```java
var registry = dialect.createSqlFactoryRegistry();
registry.getOptions().setDecorateSchemaName(true);
var operations = registry.createSql(original.diff(target));
```

これは、レビュー可能な操作を返します。 生成自体はSQLを実行しません。 修飾された変更には、テーブルとカラムの名前、通常の列の追加/ドロップ、列タイプ/デフォルト/NULL 制約、CHECK/UNIQUE/foreign-key 制約、STORING/predicatesのインデックス、およびテーブル/column/indexコメントが含まれます。 既存の行の値がテストされた変更に保持されます。 既定では使用されていない NULL 列を追加することは、既定のデータを変更できません。

表ALTERは、保存されたCREATE定義が存在する場合でも、モデル化されたコンポーネントを消費します。 定義のみのテーブルの変更は拒否されます。 インデックス構造変更には、更新された完全な定義や、モデル化されたキー/includes/predicateを使用する前に明示的にクリアされたものが必要です。 規則の定義は、これらの編集をサイレントに上書きすることはできません。 インデックスの置換は、DROPが生成され、依存関係が存在するときに失敗することができます。 UNIQUE除去は独自のインデックスを対象としています。 DROP操作は、CASCADEを追加しません。

機能とビューは、CREATE OR REPLACE で完全なターゲット CREATE 定義を使用します。 関数のアイデンティティ/署名の変更には、明示的な移行が必要です。 サーバー側の戻り型および依存性制限が適用されます。 テストは、別の関数の積み過ぎと置換中の dependent ビューを保持します。 列をタイプを使用して保持しながら、注文ラベルの追加と1つのラベルの名前をサポートしています。 削除と再オーダーは拒否されます。

シーケンスメタデータは、モデルの起動、増分、最小値、最大値、サイクルおよびキャッシュサイズです。 リーダーは、既存の定義クエリ内で保存されたCREATE定義からキャッシュサイズを取ります。 共有整数フィールドの範囲を超えた値は、完全な定義に残ります。 ALTERは、現在の値をリセットすることなく、増分、範囲、開始、キャッシュ設定をサポートしています。 別のexplicit `originalSequence.diff(renamedSequence)`を同じスキーマの名前で使用してください。 1つの`ALTER SEQUENCE … RENAME TO`ステートメントを出力します。 それを適用する前に、依存したテーブルを見直し、新しい名前を付けることはしません。

現在のデータベース内の移動のために、クローン上のスキーマ名だけを変更し、レジストリに明示的なシーケンスdiffを渡します。 その結果、`ALTER SEQUENCE … SET SCHEMA`は元のシーケンスを修飾し、既存のスキーマをターゲットにします。 意図したデータベースへの接続でそれを実行します。 [CockroachDB ALTER SEQUENCE リファレンス](https://www.cockroachlabs.com/docs/v24.3/alter-sequence)

キャッシュのみの変更のためにクローニングされたシーケンスで`Sequence.cacheSize`を変更します。生成されたSQLは、ソース定義から明示的なPER SESSIONまたはPER NODE句を保存します。キャッシュを無効にするには、1を使用します。スコープを変更するには、explicit SQLが必要です。列の所有権は、別々のシーケンス定義の差分を設定またはクリアすることができます。同じCREATE SEQUENCEボディを保ち、`OWNED BY schema.table.column`節だけを編集してください。`OWNED BY NONE`を使用してレジストリを分離します。このモデルは、所有者に署名したモデルを識別するか、[CockroachDBの所有権管理](https://www.cockroachlabs.com/docs/v24.3/alter-sequence)を解除します。

通常のシーケンスでは、`dialect.createSequenceRestartSql(sequence, 42L)`は42を次の値として要求するレビュー可能なALTER操作を返します。 スキーマ -qualifiedシーケンスモデルを使用して、そのデータベースに対して実行します。 任意のモデル化された最小値と最大値がチェックされます。 ターゲットデータから再起動値を選択し、同時のライターで調整します。 通常スキーマディフューズは、設定としてSTARTを処理し、最後の値の変更を拒否します。 高水キャプチャと自動再生は別の作業のままです。

`dialect.createSequenceOwnerChangeSql(sequence, "Reporting Owners")` を使用して、レビュー可能な `ALTER SEQUENCE … OWNER TO` 操作を生成します。既存のロールの名前を渡します。ジェネレータは、`CURRENT_USER` などの名前を含む文字識別子として名を引用します。役割の所有権は、Schema diff と列の所有権とは別に明示的な操作です。 [CockroachDB ALTER SEQUENCE リファレンス](https://www.cockroachlabs.com/docs/v24.3/alter-sequence)

Schema の違いは、シーケンス/タイプの前にテーブルとテーブルの前にビュー/機能を削除します。 外部キーの子テーブルは両親を予感させます。 テストされた依存関係の前にプロセス前提条件の追加と変更プロセスの前提条件を追加します。 これは、通常の非周期的な依存性を修飾し、すべてのクロスオブジェクトのルーチン/ビューの依存性または同時キーおよび設定の変更が要求されます。 プライマリキーの変更、生成またはアイデンティティ列の変更/追加、オブジェクトは、上記の明示的な変更ではなく、SQLを超える移行を必要としています。

複数のDDLステートメントは、原子であることを保証するものではありません。 部分的なアプリケーションを再試行する前に、操作を審議的に見直して実行し、失敗を実行してSchemaを再読み込みします。

## 配置の特定 {#placement-specifics}

プレースメントは、共有SchemaモデルとXMLを介して保持されます。一般的なケースには1つの値だけが必要です:

```java
table.getSpecifics().put("COCKROACH_LOCALITY", "GLOBAL");
catalog.getSpecifics().put("COCKROACH_PRIMARY_REGION", "us-east1");
```

| オブジェクト | 仕様 | バリュー |
| --- | --- | --- |
| テーブルテーブル | `COCKROACH_LOCALITY`の特長 | `GLOBAL`、`REGIONAL BY TABLE [IN region]`、または`REGIONAL BY ROW [AS column]` |
| カタログ | `COCKROACH_PRIMARY_REGION`の特長 | 平野地域名 |
| カタログ | `COCKROACH_REGIONS`の特長 | プライマリ地域を含むプレーン地域の名を省略可能なJSON配列 |
| カタログ | `COCKROACH_SECONDARY_REGION`の特長 | そのリストからオプションの異なる領域 |
| カタログ | `COCKROACH_SURVIVAL_GOAL`の特長 | 任意`ZONE`か`REGION` |

たとえば、`COCKROACH_REGIONS` は `["us-east1","us-west1"]` であることができます。 局性 SQL 節の領域は、必要に応じて引用する必要があります。例えば `REGIONAL BY TABLE IN "us-east1"` 。 `IN PRIMARY REGION` と引用されたカスタム列領域カラムがサポートされています。 ターゲットは既に名前付き地域を提供し、CockroachDB のレプリケーション、ライセンス、および生存目標要件を満たす必要があります。

表の読み込みは、デフォルトから別々にShow CREATE、引用された名前とコメントから外側のLOCALITY句を抽出します。明示的なローカリティ固有の**オーバーライドは、保存された定義でその句だけ;テーブルボディとコメントはそのまま残っています。保存された定義なしで、通常のモデル化されたCREATEは節を追加します。特定の保持の定義は局所性を保持します。意図的に保存された削除したときに定義をクリアまたは編集するかSQL. 無効なローカリティ値が生成に失敗します。Schema/配置の特定のテーブルは、明示的な移行を必要とし続ける。

カタログ読み取りは、現在のデータベースの SHOW REGIONS および SHOW SURVIVAL GOAL を使用します。カタログ CREATE は、PRIMARY REGION を適用し、追加の領域を欠落させ、SECONDARY REGION と SURVIVE ** を既存のターゲットデータベースに** すると、そのコンテンツが生成されます。 共有カタログ API と同様に、意図したターゲット(Cockroach)を使用して既に接続を実行または選択しません。`USE`またはデータベース固有のものJDBCPostgreSQL の URLJDBC`setCatalog`選択しません)。既存の領域は削除されません。配置の特定無しで、通常のカタログ動作が保持されます。デフォルトのCREATE-if-absentオプションでは、データベースの公開を再利用することもできます。Schema;それを残すことは厳密な保持しますスキーマ制作。

PRIMARY REGION は `public.crdb_internal_region` を所有しています。リーダーは、このエンジン管理された enum を複数の正規データベースに別々の Creatable Type としてモデル化していません。依存するカラムは、その資格名を保持しています。通常のデータベースや他の スキーマ で同じ名前の型が表示されることはありません。

実質エンジンの行列は、宣言された領域/ゾーンを持つ所有する単一ノードコンテナを使用します。これは、3つのテーブルのローカリティモード、カスタムの行列、特異性オーバーライド、カタログ/テーブルXMLおよびDDLレクリエーション、通常の非正規データベースです。追加の調整/セカンダリ/REGION-failure SQLは生成テストで覆われており、マルチレギオンランタイム適合性検証ではありません。公式[クリエイティブ事例を見る](https://www.cockroachlabs.com/docs/v24.3/show-create)を参照してください。

## データと取引 {#data-and-transactions}

通常のバルク API は、専用のプロバイダーを自動的に選択します。COPY は PostgreSQL ストリーミングの実装を再利用します。 COPY トランザクションは、成功にコミットし、失敗に戻り、自動コミットを解除します。 既存の発信者取引は 呼び出し元が所有する のままです。

UPSERTは、CockroachDB `ON CONFLICT`、共有バルクプランナー、キー検証および重複ポリシーでJDBCバッチをストリーミング使用しています。 これは、インサート/更新、インサートのみ、アップデートオンとキーオンテーブルをサポートしています。 JSON、組み込み配列、UUID、Unicode、バイナリ値および小数が覆われています。 PostgreSQL一時テーブル`CREATE TABLE AS ... WITH NO DATA`は使用されていません。 このパスはステージングテーブルを作成しないため、設定されたステージング名は拒否されます。 サポートされていないアクションオプションは、検証エラーを保持します。

デフォルトの executor-owned UPSERT トランザクションはアトミックです。`useTransaction` をオフにすると、後で失敗した後にコミットされた初期のバッチを残すことができます。呼び出し元のトランザクションは、プロバイダによってコミットまたはロールバックされることはありません。SQLSTATE ** 40001 ** 伝播されます。発信者は再生可能な行ソースでトランザクション全体を再試行しなければなりません。消費されたストリームの自動再試行はありません。共有されたマイグレーション チェックポイント / 再開 およびチャンクされたロードパスも修飾されています。

1次元列列配列は、メタデータ,SchemaXML、保存およびモデル作成DDL、COPYおよびJDBCUPSERT. 要素のタイプは引用語りますスキーマ組み込み型で衝突する名前を含む名前とタイプ名。カタログIDは、アンダースコア接頭辞から推測するのではなく配列要素を解決します。テストは区別しますSQLNULL、空の配列、NULL要素およびリテラル`NULL`commas、引用符およびUnicodeラベルをカバーします。 Invalid enumはデータベースのエラーを表し、executorが所有するバルクトランザクションをロールバックします。 これは任意のユーザー定義タイプまたはネストされた配列を修飾しません。 参照してください[CockroachDB 24.3配列リファレンス](https://www.cockroachlabs.com/docs/v24.3/array). .


## 試験と限界 {#tests-and-limits}

```shell
./gradlew :sqlapp-core-cockroach:test :sqlapp-core-cockroach:assemble
./gradlew :sqlapp-core-dialect-test:cockroachCompatibilityTest
```

行列は、所有するローカル Testcontainers を開始して削除し、UID スキーマ を使用します。それは外部または生産データベースを承認しません。

未資格:マルチノードの故障/リトリー/パフォーマンス、ローカリティ/レギオン/ゾーントポロジマッピングと任意のゾーン構成、ACL /所有者再再生、手順、トリガー、ドメイン、全データベース列挙、シーケンスハイウォータースナップショットおよび一般的なトランザクションDDL保証。これらは別の作業のまま;PostgreSQLの互換性だけで、それらのためのサポートを確立しません。 [互換性の証拠とバックログ](../docs/compatibility-history.md#cockroachdb-dedicated-dialect)を参照してください。

テーブルの名前を変更するには、`originalTable.diff(targetTable)` を明示的に生成します。 Schema diff は名前にマッチします。同じテーブル ID を保持する削除/追加ペアは、誤ったデータ損失を避けるために拒否されます。 安定した ID がなければ、削除/追加操作を明示的に検討してください: Schema diff は、名前の反発を妨げません。

Metadata は、テーブル/ビュー/シーケンス定義セットと 1 つの ENUM クエリごとに 1 つのクエリを使用して読み込みます。インデックスの定義は、通常のインデックスクエリを再利用します。Query-count 回帰テストでは、オブジェクトセットが成長しています。 [メタデータ 監査修正](../docs/compatibility-history.md#postgresql-family-metadata-audit-fixes-2026-10-11) を参照してください。

## 加工された見解 {#materialized-views}

24.3ベースラインは、`COMMENT ON TABLE`を介して材料化されたビューコメントをサポートしていません。 CREATEは、ビューレベルまたは列レベルの`remarks`セットでモデルを拒否します。 また、モデル化された`TABLESPACE`を拒絶します。 サーバーリゾルバには、ビューを除外する`IsTable()`が必要です。 [コメントプランナー](https://github.com/cockroachdb/cockroach/blob/v24.3.0/pkg/sql/comment_on_table.go)と[記述子型チェック](https://github.com/cockroachdb/cockroach/blob/v24.3.0/pkg/sql/catalog/descpb/structured.go)を参照してください。

CockroachDB 24.3 +は、通常のテーブルとビューとは別に、`Schema.mviews`に材料化されたビューを読みます。 リーダーは、クエリを`statement`に保存し、列を一括で読み込みます。 CREATEは、元の列リストからエイリアスを保存するために、可視された列名を使用します。 明示的に供給された完全なCREATE定義は優先されます。 材料化されたビューの定義クエリは、スキーマとオブジェクトネームフィルタを結合し、単一のSELECTで要求されたセットをフェッチします。

Schemadiffsは、通常のビューの後に材料化されたビューを作成し、通常のビューの前にそれらをドロップします。より複雑な依存性グラフには明示的な注文が必要です。Schemadiffsは、既存の材料化されたビューに対するインデックスのみの変更をサポートしています。それらは同じCREATE、DROP、置換ルールをテーブルのインデックスとして使用しています。ビュー定義の変更には明示的な移行が必要です。リネームを生成します`registry.createSql(originalView.diff(renamedView))`同じを使用して下さいスキーマ. 名前は元の名前を修飾し、既存のビューを保存します。 ASchemadiff は、名前で材料化されたビューにマッチし、名前の変更を削除および追加として表します。メタデータは、XML を介して材料化されたビューのカタログ ID を保存します。 ASchemadiff は、削除を拒否し、同じ ID をできるだけ名前を付け加えます。ビューレベルの差分を使用して、明示的に名前を変更します。同じデータベース内の移動のために、最初に読み込まれたビューをクローンして、元に戻します。元のものだけを繰り返し、そのターゲットを設定しますスキーマ. 2つの切り離されたビューの差分をレジストリに渡します。 それは発生します`ALTER MATERIALIZED VIEW … SET SCHEMA`と、スキーマ-修飾された源。

```java
var original = schema.getMviews().get("totals").clone();
var target = original.clone().setSchemaName("archive");
var operations = registry.createSql(original.diff(target));
```

明示的な所有権変更を生成します。`dialect.createMaterializedViewOwnerChangeSql(view, "Reporting Owners")`. 既存のロール名とビューを渡すスキーマset. メソッドが返すSQL呼び出し元が実行できるようにします。リーダーは、共有中の現在のロールを記録します`Mview.ownerName`特性、任意としてシリアライズされる`ownerName`XML属性。クリエイトは、ビューとそのインデックスを作成した後に指定された所有者を復元し、所有権のみのdiffが生成します`ALTER MATERIALIZED VIEW … OWNER TO`. 役割は既に存在しなければなりません。レガシーXMLと`specifics["COCKROACH_OWNER"]`CockroachDB CREATEの工場によって受け入れられる時`ownerName`absent. 明示的`ownerName`優先します。. 新しいメタデータ一般的なプロパティを使用します。リーダーはセカンダリインデックスとCREATEの定義を保持します。Schema生成されたビューの後にそれらのインデックスを生成します。CockroachDBはビューを作成する部分としてプライマリインデックスを作成します。手動で更新を生成します`registry.createSql(view, SqlType.REFRESH)`. 有効`decorateSchemaName`レジストリでは、ビューの名前を修飾します。コールは戻りますSQL呼び出し元が実行できるようにします。

カタログメタデータから回復すると、そのクエリからビューが現れます。リフレッシュスケジュールを保存したり、元の人口状態がこのスコープの外に残ります。24.3.0と25.4.0 Docker行列には、引用されたエイリアスと二次インデックスを読み込むケース、往復をXMLで保存し、両方を再作成します。

2026-11-11では、24.3.0と25.4.0.のそれぞれに渡された3つの材料化されたビューテストがXML/CREATE/DROP、インデックスの違い、手動リフレッシュ、名前変更、スキーマの移動および明示的なロール所有権の変更をカバーしています。

```shell
./gradlew :sqlapp-core-dialect-test:cockroach24CompatibilityTest --tests '*MaterializedView*' :sqlapp-core-dialect-test:cockroach25CompatibilityTest --tests '*MaterializedView*'
```

## Explicit SQL 操作 {#explicit-sql-operations}

CockroachDBはPostgreSQL `CHECKPOINT`をサポートしていません。 そのレジストリは`SqlType.CHECKPOINT` 未対応を離れるので、`createSqlRequired(CHECKPOINT)`は実行前に失敗します。 標準の`COPY_FROM`、`COPY_TO`および制約 検証は利用できます。 新しいPostgreSQL COPYオプションは、継承されたPostgreSQL 11互換ベースラインに対してチェックされます。
