# SAP HANADialect {#sap-hana-dialect}

HANA Dialectは、共有 Schema モデルと SQL ファクトリ レジストリを使用します。 2026-10-22 から 2026-10-24 までの機能強化では、`sqlapp-core-saphana` でのメタデータの正確性と SQL の再生成がカバーされています。モジュールの依存関係や構成形式の変更は必要ありません。

## バージョン {#versions}

既存のリゾルバー境界は変更されません。メジャー 4 より下の HDB バージョンは `SapHana` を使用し、メジャー 4 以降は `SapHanaCloud` を使用します。クラウド JSON、REAL_VECTOR、ベクトル インデックスおよびあいまい検索動作は、既存のクラウドのみのパスを保持します。この機能強化に使用される SQL/カタログ参照は、HANA プラットフォーム、2.0 および HANA クラウドです。古いプラットフォーム リゾルバー パスは保持されますが、この機能強化中に古いエンジンは実行されませんでした。

## サポートされているパス {#supported-paths}

 | エリア | 行動 | 
| --- | --- |
 | 識別子 | 予約語と先頭の数字は引用符で囲まれています。埋め込まれた二重引用符はエスケープされます。 | 
 | 数値型 | ネイティブ TINYINT は署名されていない `UTINYINT` にマップされます。署名された Schema `TINYINT` は SMALLINT を生成します。 Schema NUMERIC は DECIMAL を生成します。明示的な DECIMAL 精度は 1 ～ 38 に制限され、スケーリングは 0 – 精度になります。制約のない DECIMAL は保持されます。 | 
 | Identity列 | ALWAYS/BY DEFAULT、開始、増分、境界、サイクル、キャッシュ、および順序付けは、共有列プロパティから出力されます。ゼロ増分と負のキャッシュ サイズは明らかに失敗します。 | 
 | 生成された列 | `ALWAYS AS` カタログ式は `Column.formula` に設定されます。 CREATE は `GENERATED ALWAYS AS (...)` を出力します。 ID/既定の競合は明らかに失敗します。 | 
 | 列の変更 | ADD、DROP、および ALTER は、HANA 括弧で囲まれた構文を使用します。 Null 可能性/既定の変更とスタンドアロン RENAME COLUMN がサポートされています。 | 
 | テーブル名 | RENAME TABLE は、後続の列変更の前に置かれます。クロススキーマ プランには `decorateSchemaName=true` が必要なので、後続のすべての操作で宛先スキーマがアドレス指定されます。 | 
 | ルーチンとトリガー | CREATE ファクトリは、完全な実行可能カタログ `definition` DDL を再生するようになりました。補足引数は、その DDL に既に存在する情報を複製する必要はありません。 | 
 | モデル化された SQLScript ルーチン | IN/OUT/INOUT 署名とスカラー/テーブル関数の戻り値を引用符で囲みます。 `BEGIN ... END` ステートメントは `LANGUAGE SQLSCRIPT AS` を取得します。明示的な言語/セキュリティ/スキーマのサフィックスは、`statement` に保存できます。完全な `definition` が優先されます。 | 
 | テーブルのパラメータと戻り値 | パラメータ列は一括して結合され、ネイティブ TABLE タイプとしてレンダリングされます。テーブル関数の戻り列は、既存の `FunctionReturning` テーブル モデルを使用します。 | 
 | ユーザー定義のテーブルタイプ | TABLES/TABLE_COLUMNS は、1 つの結合クエリで `Type`/`TypeColumn` に読み込まれます。型は物理テーブルから除外されます。 CREATE TYPE は、XML 往復後に同じモデルを使用します。 | 
 | 日常的な特権 | 直接関数/プロシージャ EXECUTE 許可は、許可オプションとネイティブ GRANT/REVOKE を含む `RoutinePrivilege` を使用します。重複したリプレイを避けるために、同じ許可は ObjectPrivilege から除外されます。 | 
 | パーティション CREATE | シングルレベル HASH/RANGE/ROUNDROBIN;均一および異種 HASH-RANGE/RANGE-RANGE/RANGE-HASH;均一 HASH-HASH/ROUNDROBIN-RANGE は既存のパーティショニング モデルを使用します。 YEAR/MONTH/HOUR の単一列の日付式がサポートされています。 3 レベルのテーブルは、フラット化されたツリーではなく、実行可能な完全な DDL を保持します。 RANGE-RANGE-HASH および RANGE-RANGE-RANGE リプレイはライブテストされています。親固有の範囲と RANGE ～ HASH バケット数は保持されます。サポートされていないモデル化された組み合わせは明示的に失敗します。 | 
 | NSEストレージ | テーブルおよび列 PAGE/COLUMN ロード ユニットは、オプションのカタログ フィールドから保持されます。シングルレベル RANGE、RANGE-RANGE、RANGE-HASH、および HASH-RANGE の RANGE ノードは、異種構文を通じてパーティション ロード ユニットを保持します。 HASH バケットは親ユニットを継承します。独立した HASH ロードユニットのオーバーライドには、明示的な DDL が必要です。 | 
 | RANGE のポリシーと配置 | リーフ OTHERS 範囲は、動的な THRESHOLD/INTERVAL ポリシーと PAGE LOADABLE エージング ディスタンスを保持します。 RANGE パーティションは、INSERT ON/OFF、PERSISTENT MEMORY ON/OFF、GROUP NAME/TYPE/SUBTYPE、および検証された NUMA ノード設定を保持します。単一レベルの HASH NUMA 設定では、CREATE の後に順序 ALTER PARTITION 操作が続きます。サポートされていないストレージ、方向、可動性、およびマルチレベルの HASH 配置オーバーライドは明示的に失敗します。テスト対象範囲については、以下の継続検証を参照してください。 | 
 | シーケンス ALTER | 明示的な設定は、再起動、増分、境界、サイクル、キャッシュ、および RESET BY をサポートします。 Schema diff は、変更されていない開始値を再起動しません。 | 
 | 役割/オブジェクトの付与 | ロール メンバーシップは ADMIN OPTION をサポートします。ネイティブ オブジェクト/スキーマ権限は、GRANT OPTION をサポートします。名前が引用符で囲まれ、無効な特権トークンは失敗します。 | 
 | ユーザーとシステム権限 | ネイティブ CREATE/ALTER/DROP USER、制限付きユーザー CREATE、ローカル ロール CREATE/DROP、ユーザー/ロール システム特権リーダー、および ADMIN OPTION を備えた GRANT/REVOKE。資格情報は明示的に指定する必要があります。無効な許可はメタデータとして保持されますが、GRANT 再生によってサイレントに再アクティブ化することはできません。 | 
 | 列の権限境界 | 読者は保持しました。サポートされていない列 GRANT/REVOKE は明示的に失敗し、テーブル許可に拡張されません。ネイティブの PostgreSQL スタイルの候補者フォームは Express では失敗します。通常のオブジェクト許可を持つ投影ビューは、列制限されたアクセス パスとしてライブ テストされます。 | 
 | 外部キー | 複合列は順序と参照される所有者の ID を保持します。 1 つのカタログ クエリを使用して、別々のテーブル上の等価制約名は別々のままになります。 | 
 | メタデータフィルター | トリガー名とサブジェクト テーブル フィルターは独立しています。一意の制約では制約名フィルタが使用されます。 | 
 | Catalogの互換性 | 外部キーは存在しない MATCH_OPTION を読み取りません。プロシージャの引数は、存在しない文字セット/照合順序カタログ フィールドを読み取りません。 | 
 | 標準インデックス | BTREE、CPBTREE、および INVERTED 型は INDEX よりも前にあり、テーブル スキーマの装飾が尊重されます。サポートされていないインデックス タイプは明らかに失敗します。一意でない INVERTED HASH はクラウドでは拒否されます。 | 
 | 同義語 | CREATE SYNONYM は、モデル化されたソース スキーマ/オブジェクトを引用符とターゲットの欠落検証とともに使用します。 | 

## よくある使い方 {#common-usage}

```java
Dialect dialect = DialectResolver.getInstance().getDialect("HDB", 2, 0);
SqlFactoryRegistry registry = dialect.createSqlFactoryRegistry();

Table table = new Table("ITEMS");
table.getColumns().add("ID", c -> c.setDataType(DataType.BIGINT)
    .setIdentity(true).setIdentityGenerationType(IdentityGenerationType.ByDefault));
table.getColumns().add("PRICE", c -> c.setDataType(DataType.INT));
table.getColumns().add("QUANTITY", c -> c.setDataType(DataType.INT));
table.getColumns().add("TOTAL", c -> c.setDataType(DataType.INT)
    .setFormula("PRICE * QUANTITY"));
List<SqlOperation> create = registry.createSql(table, SqlType.CREATE);

Table target = table.clone();
target.getColumns().add("LABEL", c -> c.setDataType(DataType.NVARCHAR).setLength(100L));
List<SqlOperation> alter = registry.createSql(table.diff(target), SqlType.ALTER);
```

高度な ID オプションでは、既存の `Column.setIdentityStartValue`、`setIdentityStep`、`setIdentityMinValue`、`setIdentityMaxValue`、`setIdentityCycle`、`setIdentityCache`、`setIdentityCacheSize`、および `setIdentityOrder` を使用します。 HANA 固有のラッパーは必要ありません。

モデル化されたルーチンとテーブル タイプは同じエントリ ポイントを使用します。

```java
Function function = new Function("ITEM_ROWS");
function.getReturning().toTable().getTable().getColumns()
    .add("ID", c -> c.setDataType(DataType.INT));
function.setStatement("BEGIN RETURN SELECT 1 AS ID FROM DUMMY; END");
List<SqlOperation> routineSql = registry.createSql(function, SqlType.CREATE);

Type type = new Type("ITEM_TYPE");
type.getColumns().add(new TypeColumn("ID").setDataType(DataType.INT));
List<SqlOperation> typeSql = registry.createSql(type, SqlType.CREATE);
```

クロススキーマのエクスポート/再作成の場合は、親の ID が保持されるように、含まれている `Schema` をシリアル化し、`registry.getOptions().setDecorateSchemaName(true)` を有効にします。カタログ リーダーによって読み取られるダイレクト ルーチン EXECUTE 許可は、`RoutinePrivilege` として表されます。それらを `registry.createSql(grant, SqlType.GRANT)` または `SqlType.REVOKE` に渡します。リプレイは、現在のデータベース セッションの権限の下で実行されます。

## 互換性と制限 {#compatibility-and-limits}

パブリック メソッドのシグネチャと Schema XML/YAML 形式は変更されません。ネイティブ TINYINT メタデータには署名なしの Schema タイプが含まれるようになったため、新しく読み取ると、以前に保存された署名付きメタデータとは異なる可能性があります。識別子の引用符と修正されたインデックス構文によっても、生成されるテキストが変更される可能性があります。

HANA CREATE INDEX は、IF NOT EXISTS をサポートしません。共有の create-if-not-exists オプションが有効な場合でも、インデックス生成ではプレーン CREATE が生成されます。したがって、既存のインデックスは黙って受け入れられるのではなく、データベース エラーを生成します。 Schema `IndexType.Hash` は、HANA インデックスのスペルではありません。サポートされている場合は `InvertedHash` を使用するか、サポートされている BTREE/INVERTED タイプを使用します。

列のデフォルトを削除すると、DEFAULT NULL が出力されます。既存の ID シーケンス/生成モードまたは生成された式への変更には明示的な移行が必要であり、列 ALTER パスによって拒否されます。リモート シノニムは、ネイティブ 3 部構成の名前として `dbLinkName` とターゲット スキーマ/オブジェクトを使用します。 HANA 2+ メタデータは、現在のデータベースとリモート データベースを区別します。この機能強化は、PostgreSQL 固有の拡張機能を追加したり、すべての PostgreSQL 機能に HANA と同等の機能があると主張したりするものではありません。

最初の単体テストでは、合成カタログ行、SQL レンダリング、およびリゾルバー境界を使用します。以下の Docker のフォローアップでは、代表的な DDL と HANA Express 2.0 でのカタログ定義のラウンド トリップが追加で実行されます。 HANA クラウド、古いプラットフォームのリビジョンと、実行されたオブジェクト以外の機能は未検証のままです。運用データベースまたは外部でホストされているデータベースにはアクセスしていません。

## PostgreSQLの比較と残りの範囲 {#postgresql-comparison-and-remaining-scope}

このインベントリでは、登録されたリーダーと工場を比較します。共有ファクトリーは実装パスであり、すべての高度なベンダー オプションが機能することを証明するものではありません。

 | エリア | HANAの実装 | 残りの範囲 | 
| --- | --- | --- |
 | 解決、引用符、数値型 | プラットフォーム/クラウド リゾルバー テスト、SQL テスト、およびプラットフォーム Docker ラウンド トリップ | 実際の古いプラットフォームおよびクラウド エンジン | 
 | テーブル、列、キー、チェック、インデックス | ネイティブ リーダー、モデル化された単一/2 レベル パーティション、インデックスを含む 3 レベルの完全な DDL 再生、式/NSE/エージング オプション、単一レベル HASH NUMA 再作成、HANA CREATE/ALTER テーブル/インデックス パス | 3 レベルのツリーは不透明な完全な定義であり、編集可能なモデル化されたパーティション ツリーではありません。任意のモデル化された式、混合モデル化されたサブパーティション タイプ、および独立した HASH ロードユニット オーバーライドには、明示的な DDL が必要です。 Live Cloud ベクトル/ファジー オプションは検証されていません | 
 | ビュー、ルーチン、トリガー | Catalog DDL リプレイ、モデル化された SQLScript シグネチャ、および明示的なセキュリティ/デフォルト スキーマ句 | 非 SQLScript エンジンとオプションの外部言語ランタイム | 
 | ユーザー定義型 | HANA テーブル タイプは、共有 Type 列とネイティブ CREATE TYPE を使用します。 | PostgreSQL 列挙型/範囲/ドメイン型には自動 HANA 変換がありません | 
 | シーケンスと同義語 | CREATE/ALTER シーケンス、RESET BY リスタート フィクスチャ、ネイティブ シノニム ネームスペース、および共有 DROP パス | 実際のリモート データベース アクセスとクラウド/古いエンジンのライブ検証 | 
 | ユーザー、役割、権限 | パスワードとユーザーのライフサイクル、制限付きユーザーの作成、ローカル ロールのライフサイクル、ユーザー/ロールのシステム権限、オブジェクト/スキーマ/メンバー/ルーチンの付与、明示的な無効/列付与の境界 | 共有モデルで表されない外部認証プロバイダー、外部にマップされたロール、およびベンダー承認ポリシーには、明示的な DDL が必要です。列アクセスでは、許可をサイレントに拡張するのではなく、明示的な投影ビューを使用します。 | 
 | PostgreSQL 拡張機能と特別なオブジェクト | PostgreSQL 固有の拡張子/ドメイン/ルール/オペレーターのパスは、ここでは直接マッピングされません。 | PostgreSQL SQL の再利用ではなく、定義された HANA の機能と表現が必要です | 
 | 動作設定 | 共有操作と HANA ロック、一時テーブルおよびシーケンスのバッチ パス | PostgreSQL カタログ設定/メンテナンス操作では、HANA と同等の操作が確立されません | 

テストされたネイティブ ALTER COLUMN フォームは、置換 ID 設定と生成された式を拒否します。Dialectは、列を削除したりデータを失ったりする代わりに、これらの変更を拒否します。意図的なデータ移行は別のタスクです。

パブリック Schema API、XML 形式、構成フィールド、またはモジュールの依存関係は、テーブル タイプまたはテーブル値ルーチンに追加されませんでした。保存された完全な定義は、補足的なモデル化されたメタデータよりも引き続き優先されます。

## 2026-10-22での検証 {#verification-on-2026-10-22}

Java 21 およびリポジトリ Gradle Wrapper が使用されました。最終結果は、47 HANA テスト (20 追加)、604 コマンド テスト、および 83 Gradle プラグイン テストで、すべてスキップなしで合格しました。統合テストのソースが正常にコンパイルされました。この最初の単体検証では、統合/データベース テストは実行されませんでした。実装中の以前のコンパイル/テストの失敗は、最終的に正常に実行される前に修正されました。

```powershell
.\gradlew.bat :sqlapp-core-saphana:test :sqlapp-core-dialect-test:compileTestJava :sqlapp-command:test :sqlapp-gradle-plugin:test --continue --console=plain
.\gradlew.bat :sqlapp-core-saphana:test :sqlapp-gradle-plugin:test --rerun --console=plain
```

2 番目のコマンドは、最初の実行では最新だったプラグイン テスト タスクを再実行しました。 `git diff --check` は、変更された HANA ソースと継続ガイドに渡されました。生成された成果物は意図的に編集されたり、ソース管理に追加されたりしません。一時テーブルユニットフィクスチャは、サポートされていない汎用の HASH スペルではなく、HANA BTREE インデックスを使用するようになりました。

## 2026-10-22 に関する Docker のフォローアップ {#docker-follow-up-on-2026-10-22}

Rancher Desktop 上の Docker Engine 29.5.3 は、ngdbc 2.29.7 を使用して `saplabs/hanaexpress:2.00.088.00.20251110.1` を実行しました。使い捨てコンテナは、テスト専用の認証情報と分離されたテスト スキーマを使用します。既存のイメージのスタートアップには、SAP ライセンス受諾フラグが含まれています。

`SapHanaMetadataReaderTest` は両方のテストに合格しました。追加された実行テストでは、ネイティブの署名なし TINYINT、アイデンティティの開始/増分/キャッシュ、生成された式と計算値、ADD/ALTER/RENAME/DROP COLUMN、標準インデックスの作成、シノニムの作成とクエリ、および列メタデータの再読み取りを検証します。代表的なスキーマ テストは、パブリック SQL レジストリを通じて読み取りビュー、プロシージャ、関数、トリガーを削除して再作成し、再作成された関数を実行します。

`SapHanaBulkInsertTest` は、20 チャンクにわたる 5,000 LOB 行と、2,000 行の重複ロード、ID バッチ処理、ローカル ステージングと MERGE、チェックポイントの安全性、リース フェンシング、親子移行、および再検証による不一致修復を含む 7 つのテストすべてに合格しました。

`SapHanaJdbcTreeDataSessionTest` は、シーケンス キーの伝播と、関連するシーケンスを欠いて生成された ID の明確な拒否の両方に合格しました。

 | Docker class | テスト | 失敗/エラー/スキップ | 
| --- | ---: | --- |
 | SapHanaMetadataReaderTest | 2 | 0 / 0 / 0 | 
 | SapHanaBulkInsertTest | 7 | 0 / 0 / 0 | 
 | SapHanaJdbcTreeDataSessionTest | 2 | 0 / 0 / 0 | 
 | 合計 | 11 | 0 / 0 / 0 | 

メタデータの実行に成功するまでには 4 分 51 秒かかり、残りの 9 つのテストには 9 分 4 秒かかりました。ほとんどの時間は HANA コンテナーの初期化でした。これらの実行によって作成されたコンテナーは、Testcontainers によって削除されました。既存の停止した HANA コンテナはそのまま残されました。これらの Docker の実行の成功には、運用環境の実装の修正は必要ありませんでした。メタデータ Docker テストとこのガイドが更新されました。パブリック API、構成形式、依存関係は変更されていません。

最初の試行は、HANA SQL 検証の前に、MySQL プロバイダー クラス読み込みエラーにより失敗しました。同じクラスパスを使用するスタンドアロン プローブは成功しました。プロジェクト JAR/クラスが不変の一時ランタイム パスにコピーされた後、実行は成功しました。その後の無関係な MySQL ソース編集でもコンパイル失敗が発生したため、フォローアップ データ テストでは検証済みのコンパイル済みスナップショットを使用します。この作業によって MySQL ソースは変更されませんでした。これにより、HANA 検証が同時ワークスペース ビルドから分離され、変更するワークスペース全体が正常にビルドされるかどうかが確立されません。

安定したチェックアウトのための通常のコマンドは次のとおりです。

```powershell
.\gradlew.bat :sqlapp-core-dialect-test:dockerTest --tests '*saphana.*' --console=plain
```

分離された実行では、一時的な Gradle 初期化スクリプトが使用されました。

```powershell
.\gradlew.bat -I "$env:TEMP\sqlapp-hana-snapshot.init.gradle" :sqlapp-core-dialect-test:dockerTest --tests '*saphana.SapHanaMetadataReaderTest' --console=plain
.\gradlew.bat -I "$env:TEMP\sqlapp-hana-stable.init.gradle" :sqlapp-core-dialect-test:dockerTest --tests '*saphana.SapHanaBulkInsertTest' --tests '*saphana.SapHanaJdbcTreeDataSessionTest' --console=plain
```

## 2026-10-23で継続確認 {#continuation-verification-on-2026-10-23}

テーブル値ルーチン、テーブル タイプ、およびルーチン EXECUTE 権限のフォローアップは `sqlapp-core-saphana` に実装され、実際のデータベースは `sqlapp-core-dialect-test` に対応します。 Schema API の共有や構成の変更は必要ありません。ダイレクト ルーチン EXECUTE の許可は、ObjectPrivilege で複製されるのではなく、RoutinePrivilege に表示されるようになりました。他のルーチン権限は、既存の ObjectPrivilege 表現を保持します。

Java 21.0.11 および Gradle ラッパーは検証されました:

 | 範囲 | テスト | 結果 | 
| --- | ---: | --- |
 | HANA 単体テスト | 56 | 合格、失敗/エラー/スキップなし | 
 | HANA メタデータ Docker テスト | 6 | 合格、失敗/エラー/スキップなし | 
 | コマンド単体テスト | 604 | 実行されて合格しました。失敗/エラー/スキップはありません | 
 | Gradle プラグイン単体テスト | 83 | UP-TO-DATE;前回の合格結果が保持される | 

6 つの Docker テストは、上記で説明した同じ HANA Express 2.00.088 イメージを使用します。これらは、テーブル タイプのメタデータが物理テーブルから分離されていること、Schema XML ラウンド トリップと再作成された型の使用法、モデル化されたスカラー/テーブル関数とテーブル プロシージャ IN/OUT 引数と実際の戻り値、および分離されたロールによる GRANT/REVOKE (付与オプションを含む) を介した EXECUTE 特権 XML の再生を検証します。既存の代表的なメタデータ/DDL チェックとネイティブ ID/生成列 ALTER 拒否テストも合格します。最後の Docker の実行には 5 分 2 秒かかりました。 Testcontainers のクリーンアップ後、実行中のコンテナーは残りませんでした。

最初のテーブルを返すクエリは、誤って OUT を想定しました。実際の HANA メタデータは、匿名テーブルの戻り値に RETURN を使用します。最後のクエリは RETURN/OUT を処理し、通常の引数からの匿名テーブルの戻りを除外します。中間型テストでは、親化された型のみがエクスポートされ、その型を含むスキーマ ID が失われました。最後のテストでは、含まれる Schema をシリアル化します。以前のフィクスチャのコンパイル エラーは、最終実行が成功する前に修正されました。

```powershell
.\gradlew.bat :sqlapp-core-saphana:test :sqlapp-core-dialect-test:compileDockerTestJava --console=plain
.\gradlew.bat -I "$env:TEMP\sqlapp-hana-snapshot.init.gradle" :sqlapp-core-saphana:test :sqlapp-core-dialect-test:dockerTest --tests '*saphana.SapHanaMetadataReaderTest' --console=plain
.\gradlew.bat :sqlapp-command:test :sqlapp-gradle-plugin:test --console=plain
```

`git diff --check` は、HANA の実装、テスト、およびこのガイドに合格しました。ビルド出力と一時的なランタイム スナップショットは検証によって生成されたものであり、意図的に編集されたり、ソース管理に追加されたりしたものではありません。以前のバルク/ツリー Docker の結果は、このフォローアップでは再実行されませんでした。比較表内のクラウド、古いプラットフォーム リビジョン、および高度なオプションの組み合わせは未検証のままです。使い捨てのローカル データベースのみがアクセスされました。

## Java 25 (2026-10-23) による高度なオプションの検証 {#advanced-option-verification-with-java-25-2026-10-23}

フォローアップでは、曖昧な「高度な組み合わせ」の制限が、この具体的に実行されたマトリックスに置き換えられます。 `sqlapp-core-saphana`、その Docker テスト、およびこのガイドのみが変更されます。パブリック API、Schema XML 形式、依存関係、リポジトリ Java ツールチェーン設定は変更されません。

 | エリア | Platform Docker のカバレッジを実施 | 
| --- | --- |
 | ストレージ | ROW テーブルと COLUMN テーブル。テーブルレベル NSE PAGE LOADABLE;読み取り、Schema XML 往復、再作成および挿入 | 
 | 単一レベルのパーティショニング | 2 つのパーティションを持つ HASH および ROUNDROBIN。整数と DATE RANGE 境界と OTHERS | 
 | 均一な 2 レベルのパーティショニング | HASH～HASH、HASH～RANGE、RANGE～RANGE、ROUNDROBIN～RANGE。メタデータ、Schema XML、範囲にわたる再作成と挿入 | 
 | 全文 | FAST PREPROCESS ON と FUZZY SEARCH INDEX ON および SYNC、実際の CONTAINS の結果。 FAST PREPROCESS OFF LANGUAGE COLUMN および ASYNC FLUSH EVERY/AFTER;読み取り/再作成およびネイティブ DROP | 
 | シーケンス ALTER | 意図しない再起動を行わずに変更を増分/キャッシュします。明示的 RESTART WITH、制限付き CYCLE および NO CACHE | 
 | SQLScript 句 | DEFINER/INVOKER、DEFAULT SCHEMA、READS SQL DATA;テスト SYSTEM アカウントでの作成と呼び出し | 
 | 認可 | テーブル SELECT/UPDATE およびスキーマ SELECT、GRANT OPTION、ADMIN OPTION によるロールの継承、ロールの取り消し/再付与および有効な権利 | 

テーブル NSE は `table.getSpecifics().put("LOAD_UNIT", "PAGE")` を使用します。フルテキスト オプションでは、`SYNC_MODE` (`SYNC`/`ASYNC`) とオプションの正の `FLUSH_EVERY_MINUTES` / `FLUSH_AFTER_DOCUMENTS` を使用します。 ALTER に直接渡されたシーケンスは、指定された開始値を明示的な再起動として扱います。通常の変更には `original.diff(target)` を使用して、変更されていない開始が再生されないようにします。 Schema オブジェクト許可では、詳細とスキーマ名で `OBJECT_TYPE=SCHEMA` を使用します。欠落しているオブジェクト名はそのスキーマ ID から解決されます。

最終結果は次のとおりです。

 | 範囲 | テスト | 結果 | 
| --- | ---: | --- |
 | HANA 単体テスト | 69 | 実行され、合格しました。失敗/エラー/スキップなし | 
 | HANA メタデータ Docker テスト | 12 | 実行され、合格しました。失敗/エラー/スキップなし | 
 | コマンドテスト | 604 | 実行され、合格しました。失敗/エラー/スキップなし | 
 | Gradle プラグインのテスト | 83 | このフォローアップの前半で Java 25 で実行され、成功しました。最終再チェック UP-TO-DATE | 

これらすべての実行では Corretto 25.0.3 を使用し、一時的な Gradle 初期化スクリプトで Java 25 コンパイラーとテスト ランチャー、および `options.release=21` を選択しました。生成されたHANAクラスのメジャーバージョンは65(Java 21)として検証されました。最終的な Docker マトリックスは、既存の HANA Express 2.00.088 イメージで 5 分 19 秒かかりました。 Docker は、クリーンアップ後に実行中のコンテナが残っていないことを報告しました。使い捨て可能なローカル スキーマ/ロールおよび組み込みテスト データベースのみがアクセスされました。リモートデータベースは使用されませんでした。以前のバルク/ツリー Docker テストは、このフォローアップでは再実行されませんでした。

実行によって見つかった修正には、フルテキスト シャドウ/ソース列の混乱、DROP FULLTEXT INDEX 構文、同期センチネル (0/-1)、空の OTHERS 境界、および null OBJECT_NAME のスキーマ権限が含まれます。フルテキスト ソース列は INDEX_COLUMNS 結合から取得されるようになりました。インデックスごとのクエリはありません。明示的な FAST PREPROCESS ON と LANGUAGE COLUMN、および非正の非同期フラッシュしきい値は明らかに失敗します。 FAST PREPROCESS なしで LANGUAGE COLUMN が供給された場合、ジェネレーターは安全に OFF を選択します。

クラウド固有の単体テストでは、リーダーが削除された FULLTEXT_INDEXES ビューの代わりに INDEXES に結合された M_FUZZY_SEARCH_INDEXES を使用し、モード/MIME/トークン オプションを保持し、繰り返されるホスト/パーティション行を 1 つのクエリに折りたたむことをさらに検証します。通常のクラウド インデックス クエリでは、専用リーダーによって処理されるファジー/ベクター オブジェクトが除外されます。これはカタログ/SQL 検証であり、クラウドのライブ実行ではありません。 HANA 2+ シノニム メタデータは、現在のデータベース プレフィックスを省略しながら、リモート データベースの名前空間を保持します。古いプラットフォーム クエリは分離されたままになります。リモートの 3 部構成の名前と引用は、リモート ソースに接続せずに単体テストされます。

最初の試行では、欠落しているローカル Java 21 実行可能ファイルを使用できませんでした。ユーザーの指示に従って、ローカル設定を変更せずに検証が Java 25 に切り替わりました。中間ランタイム スナップショットも、DB テストが実行される前に、クラス ファイルを置き換える別のビルドと競合しました。最終ビルドでは、個別の一時出力ディレクトリと固定された実行時スナップショットが使用されます。上記の以前の SQL/フィクスチャの障害は、最終実行が成功する前に修正されました。

一時プロファイルでは次のコマンドが使用されました。

```powershell
$env:JAVA_HOME = 'C:\Program Files\Amazon Corretto\jdk25.0.3_9'
.\gradlew.bat --no-daemon "-Dorg.gradle.java.home=$env:JAVA_HOME" -I "$env:TEMP\sqlapp-hana-java25.init.gradle" -I "$env:TEMP\sqlapp-hana-isolated.init.gradle" -I "$env:TEMP\sqlapp-hana-snapshot.init.gradle" :sqlapp-core-saphana:test :sqlapp-core-dialect-test:dockerTest --tests '*saphana.SapHanaMetadataReaderTest' --console=plain
.\gradlew.bat --no-daemon "-Dorg.gradle.java.home=$env:JAVA_HOME" -Dsqlapp.hana.buildRoot=sqlapp-hana-dependent25 -I "$env:TEMP\sqlapp-hana-java25.init.gradle" -I "$env:TEMP\sqlapp-hana-isolated.init.gradle" :sqlapp-command:test :sqlapp-gradle-plugin:test --console=plain
.\gradlew.bat --no-daemon "-Dorg.gradle.java.home=$env:JAVA_HOME" -I "$env:TEMP\sqlapp-hana-java25.init.gradle" -I "$env:TEMP\sqlapp-hana-isolated.init.gradle" :sqlapp-core-saphana:test --console=plain
```

Java プロファイルは、Java プロジェクトごとにツールチェーン 25 とリリース 21 を選択します。出力プロファイルは、各プロジェクトのビルド ディレクトリをタスク固有の一時ツリーに割り当てます。スナップショット プロファイルは、Docker テストを起動する前に、結果のプロジェクト 成果物をコピーします。生成された出力は意図的に編集されたり、ソース管理に追加されたりしません。 `git diff --check` は HANA の変更に渡されました。

その検証時点では、残りの境界には、異種/3 レベルまたは式パーティションの再生成と、列ごと/パーティションごとの混合 NSE ロードユニット オーバーライド、データベース再起動時の RESET BY 動作、ライブ クラウド/リモート アクセス、および古いプラットフォーム エンジン リビジョンが含まれていました。以下の後続の NSE/RANGE の続きは、列/パーティションの範囲を拡張します。 SQLScript の呼び出し元権限の分離と非 SQLScript 外部ランタイムは実行されませんでした。 CREATE のサポートは、自動再パーティション化やストレージ変換を意味するものではありません。これらの ALTER の差分は、空のプランを返すのではなく、実用的な移行 DDL エラーで失敗するようになりました。

## NSE および異種 RANGE 継続 (Java 25) {#nse-and-heterogeneous-range-continuation-java-25}

列メタデータは、既存の一括列クエリを使用して、オプションの `TABLE_COLUMNS.LOAD_UNIT` フィールドを保持するようになりました。余分な SELECT は追加されません。このフィールドのないカタログは引き続き読み取り可能です。 CREATE は、明示的な PAGE/COLUMN 列のオーバーライドを保持します。 DEFAULT/TABLE は継承を保持します。無効なユニットと行ストア PAGE/COLUMN リクエストは明示的に失敗します。列ロードユニット ALTER の差分では、変更を失ったプランを返すのではなく、明示的な移行 DDL が必要です。

異種 RANGE 構文は、親ごとに異なる子の範囲または子の数を使用して、単一レベルのパーティション ロード ユニットと RANGE ～ RANGE レイアウトを再作成するようになりました。各リーフ範囲は PAGE/COLUMN オーバーライドを保持し、子のない親はリーフ パーティションのままになります。既存の Schema パーティション/SubPartition および特定の表現が再利用されます。パブリック API、XML 形式、依存関係は変更されていません。子を持つ親パーティションも、カタログから派生した個別の論理名を受け取るようになりました。以前は名前がなかったため、XML 逆シリアル化により、異なる親が同じオブジェクトに解決され、その境界が置き換えられる可能性がありました。バルクリーダー回帰テストには、異種ルート行が含まれ、2 つの SELECT と、XML を介した個別の親/子の範囲の保持がチェックされます。ルート (論理パーティション 0) はモデルから除外されます。親ノードの行は、リーフ行がすでに読み取られている場合でも、親の境界を更新し、ユニットをロードします。親ノードには物理的な PART_ID は必要ありません。 HASH/ROUNDROBIN ベースのスキームでの混合 NSE オーバーライドはサポートされていないままで、テーブルの継承されたユニットと異なる場合、明示的な DDL メッセージで失敗します。 3 レベル、式、混合サブパーティション タイプ、および異種 HASH レイアウトは、このジェネレーターがサポートするマトリックスの範囲外のままです。

Docker の対象範囲には、COLUMN 列オーバーライドを持つ PAGE テーブルと、PAGE/COLUMN パーティション オーバーライドを持つ異種 RANGE/RANGE-RANGE テーブルが含まれます。メタデータ、Schema XML シリアル化、DROP/CREATE 再生、SAP HANA Express 2.00.088 での境界/ロード ユニットの挿入と再読み込みをチェックします。外部データベースや運用データベースは関係しません。 Java 25 は、一時的な Gradle 初期化スクリプトによって選択されます。 Java コンパイルは依然としてリリース 21 をターゲットとしています。リポジトリ内で生成されたファイルやローカル設定が意図的に変更されることはありません。

集中した `SapHanaAdvancedOptionsTest`、`SapHanaMetadataRegressionTest`、`SapHanaPartitionRoutingTest` の実行は合格しました。最後の `:sqlapp-core-saphana:test` 実行では、失敗することなく 74 テストが実行されました。最初の Docker 再実行では、新しい列のオーバーライドを含むすべての 12 既存のテストに合格しました。その後の 13 テストの実行により、上記の親/ルートノードおよび名前のない親 XML の問題が明らかになり、その後修正されました。 `:sqlapp-command:test` および `:sqlapp-gradle-plugin:test` は、既存の UP-TO-DATE の結果 (前の Java 25 検証からの 604 および 83 テスト) を使用して正常に完了しました。最後の `:sqlapp-core-dialect-test:dockerTest --tests
'*saphana.SapHanaMetadataReaderTest'` 再実行は、修正後の 5 分 14 秒以内に失敗/エラー/スキップなしですべての 13 テストに合格しました。 Docker は、自動クリーンアップ後に実行中のコンテナがないことを報告しました。最後のスコープ付き `git diff --check` が合格しました。

## RANGE～HASH 続き（Java 25） {#range-hash-continuation-java-25}

RANGE-HASH CREATE は、異種パーティション文法を使用するようになりました。各親の SubPartition コレクションはその HASH バケット数を決定し、異なる範囲の下で異なるカウントを許可します。一部の親にバケットがある場合、空のコレクションはリーフ範囲を示します。バケット エントリがどこにもないカウントオンリー モデルの場合、明示的な正の `subPartitionSize` がすべての親に適用されます。 HASH サブパーティション化は複数の列名を受け入れ、それぞれをテーブル モデルに対して解決します。欠落している列、正でないカウント、HASH バケットの範囲境界、および親の継承されたユニットと競合するバケット ロード ユニットは、明示的に失敗します。親 PAGE/COLUMN ロード ユニットは引き続き使用可能です。 HASH バケットはそれらを個別にオーバーライドできません。

実装は HANA CREATE ジェネレーターに残り、既存の Schema モデル、パブリック API、および XML 形式を再利用します。メタデータの SELECT、依存関係、バージョン解像度の変更は導入されません。 Docker テストでは、複合 HASH キーを使用して、2 つのバケット、3 つのバケット、およびバケットのない範囲を作成します。メタデータ、Schema XML の再生をチェックし、3 つの範囲すべてに挿入し、ローカル HANA Express 2.00.088 上のバケット数と親 PAGE ロード ユニットを再読み取りします。

焦点を当てた `SapHanaAdvancedOptionsTest` の実行と Docker テストのコンパイルは成功しました。完全な `:sqlapp-core-saphana:test` の実行は、`release=21` でコンパイルし、Corretto 25.0.3 での 76 テストに合格しました。 `:sqlapp-command:test` および `:sqlapp-gradle-plugin:test` は正常に完了し、UP-TO-DATE の結果になりました。以前の Java 25 の実行では、それぞれ 604 および 83 テストがカバーされました。ビルド出力とランタイム クラスパスは、リポジトリ Gradle Wrapper と上記と同じ一時的な init スクリプトを使用して、一時ディレクトリに分離されました。外部/運用データベースやローカル設定は変更されませんでした。

最初の RANGE ～ HASH Docker の試行ではテスト メソッドが実行されませんでした。ホスト ドライブのスペースが不足した後、HANA の初期化がタイムアウトになりました。後続の TEMP クリーンアップでは、進行中の Gradle 結果ファイルと一時 init スクリプトも削除されました。スペースが解放された後、Java 25 初期化/スナップショット セットアップが再作成され、新しく分離されたビルド ルートが使用されました。 76 HANA 単体テストと Docker テスト コンパイルの別の成功した実行を含め、すべての 73 ビルド タスクは 1 分 32 秒で正常に実行されました。起動の失敗は環境の障害であり、検証された RANGE ～ HASH SQL の結果ではありません。 TEMP の回復後、コマンドの 604 テストと Gradle プラグインの 83 テストが Java 25 で再度実行され、失敗/エラーなしで合格しました。依存モジュールの検証は 2 分 34 秒で完了しました。これらの回復された結果は実行されたものであり、以前に削除されたビルド ルートから再利用されたものではありません。回復された `:sqlapp-core-dialect-test:dockerTest --tests
'*saphana.SapHanaMetadataReaderTest'` の実行は、RANGE ～ HASH リプレイを含む、5 分 39 秒で失敗/エラー/スキップなしで、すべての 14 テストに合格しました。新しいジェネレーターのクラスメジャーバージョンは、65 (Java 21 バイトコード) として検証されました。テスト プロセスが終了した後、実行中の Docker コンテナは残りませんでした。生成された出力やローカル設定はリポジトリ内で意図的に変更されていません。スコープ指定された `git diff --check` が合格しました。

3 レベル パーティションと式パーティション、異種 HASH ファースト スキーム、および混合サブパーティション タイプは、サポートされる生成行列の範囲外のままです。クラウドおよび古いプラットフォーム エンジンのリビジョンでは、依然として独自のライブ検証が必要です。

## 異種 HASH - 最初の継続 (Java 25) {#heterogeneous-hash-first-continuation-java-25}

HASH ～ RANGE CREATE は、各親バケット独自の RANGE 境界と PAGE/COLUMN 範囲ロード ユニットを保持するようになりました。統一 HASH ～ HASH は引き続きサポートされます。異なる HASH ～ HASH の子カウントは明示的に失敗します。複合 HASH キーがサポートされています。順序付けされた親コレクションは、論理序数によって HASH バケットを識別します。カタログ パーティション ID/名前は識別子として出力されません。

統一 HASH ファースト モデルは、前述のジェネレーター パスと SQL 構文を保持します。異種の HASH-RANGE パスは、異なる範囲または負荷単位に対して選択されます。無効な HASH 親範囲境界、空の HASH ～ RANGE 定義、および独立した HASH 親/バケット ロードユニットのオーバーライドは明示的に失敗します。カウントのみの均一モデルは引き続きサポートされます。変更は HANA ジェネレーター内に留まり、パブリック API、XML 形式、依存関係、メタデータ SELECT、または DialectResolver の変更はありません。

Docker カバレッジは、HANA Express 2.00.088 上に異種の HASH ～ RANGE テーブルを作成します: 異なる子範囲 (100/200)、複合 HASH キー、および PAGE RANGE オーバーライド。メタデータ、Schema XML シリアル化、DROP/CREATE 再生、範囲/カウント/ロード単位の挿入と再読み取りをチェックします。既存の均一パーティション テストでも、保存されたパスが実行されます。試行された不均衡な 2 レベルの HASH-HASH 構文は、2 番目の HASH 句の近くにある SQL エラー 257 により、このエンジンによって拒否されました。テストでは、そのエンジン境界を明示的に記録します。成功した HASH-HASH アンバランス リプレイは要求されません。使い捨て可能なローカル スキーマのみがアクセスされます。古いプラットフォーム エンジンとクラウド エンジンは未検証のままです。 3 レベル、式、混合サブパーティション タイプ スキーム、および不均衡 HASH ～ HASH は、このジェネレーターのサポート対象マトリックスの範囲外のままです。

重点的な `SapHanaAdvancedOptionsTest` と Docker テストのコンパイルに合格しました。完全な HANA ユニット実行では、失敗/エラーなしで 77 テストが実行されました。すべての実行では、リリース 21 コンパイルと分離された一時出力/実行時スナップショットを備えた Java 25 を使用しました。初期の Docker の起動は、最終検証に統一構文の互換性の改良を含めるために意図的に停止されました。 SQL テスト結果は提供されません。直接依存チェックは 1 分 36 秒で正常に完了しました。コマンドの 604 テストは失敗やエラーなしで再度実行されました。 Gradle プラグインは、以前の成功した 83 テスト結果 (UP-TO-DATE) を再利用しました。スコープ指定された `git diff --check` が合格しました。最終的な `:sqlapp-core-dialect-test:dockerTest --tests
'*saphana.SapHanaMetadataReaderTest'` の実行は、異種 HASH ～ RANGE のリプレイやアンバランスな HASH ～ HASH 構文拒否境界を含む、失敗/エラー/スキップなしで 4 分 59 秒ですべての 15 テストに合格しました。前の 15 テスト実行では、拒否された HASH ～ HASH CREATE が最初に肯定的なフィクスチャとして扱われたときに 1 回失敗しました。否定的なエンジン境界アサーションに修正され、ジェネレーターはサポートされていないモデルを拒否し続けます。クラスメジャーバージョン 65 は、Java 21 バイトコードを確認します。 Docker はクリーンアップ後に実行中のコンテナがないことを報告しました。生成された出力はリポジトリ内で意図的に編集されておらず、外部/運用データベースにはアクセスしていません。

## 日付パーティション式の継続 (Java 25) {#date-partition-expressions-continuation-java-25}

HANA ジェネレーターは、プレーンな列名、または文書化された単一列の `YEAR`、`MONTH`、または `HOUR` パーティション式を受け入れます。たとえば、既存のパーティション列コレクションには `YEAR("EventDate")` を含めることができます。同じリゾルバーが、HASH、RANGE、および異種スキームを含むサポートされるサブパーティション パスに使用されます。参照された列を解決し、許可リストに登録された関数トークンのみを発行し、Dialectビルダーを使用して実際の列識別子を引用します。指定された任意の式を実行することはありません。

引数は日付/タイムスタンプ列に解決される必要があります。 TIME のみの列と日付以外の列は明示的に失敗します。不明な関数、ネスト/複合式、欠落している列には、明示的な DDL が必要です。 YEAR/MONTH 境界には数値が使用されます。 HOUR 境界では、引用符で囲まれた時間単位の文字列が使用されます。完全なタイムスタンプとして返される異種カタログ境界は、その期間の開始位置に合わせて配置された場合にのみ、対応する年/月/時間の値に変換されます。整列されていない値は明示的に失敗します。既存のプレーンカラムの型認識境界引用符は変更されません。

一括リーダーは引き続き既存の式フィールドと SELECT を使用します。括弧を含む引用符で囲まれた識別子は引用符を保持するため、リテラル識別子が実行可能式と暗黙的に間違われることはありません。このエンジンは、列名に空白が含まれる関数の引数を拒否し (エラー 2048)、`"YEAR(D)"` などのリテラル列名を関数として解釈します (エラー 260)。これらのケースはジェネレーターで明示的に失敗します。引用符で囲まれた大文字と小文字の混合、予約語、および埋め込み引用符の引数名が、直接ローカルの SQL プローブで正常にチェックされました。その他のプレーンカラムの処理は変更されていません。パブリック API、XML スキーマ、依存関係は変更されていません。既存の参照名表現が再利用されます。

Docker のケースでは、YEAR/MONTH/HOUR RANGE、YEAR HASH、異種の HASH-RANGE および RANGE-RANGE 式、およびメタデータ全体にわたる埋め込み引用日付列 Schema XML をカバーしています。 DROP/CREATE はパーティション モデルを再生、挿入、再読み取りします。ローカルの HANA Express 2.00.088 のみが対象となります。クラウドおよび古いエンジンには独自のライブ検証が必要です。 3 レベルの任意の式は、このジェネレーターの範囲外のままです。

再作成では、TIMESTAMP の問題も明らかになりました。カタログ LENGTH 27 には表示幅が記述されており、`TIMESTAMP(27)` になってはなりません。 HANA TIMESTAMP は固定の DDL 形式を使用するようになり、テーブル列メタデータではその表示幅が省略されます。サポートされていない正の精度のリクエストは明示的に失敗します。固有精度 7 と従来のカタログ幅 27 はプレーン TIMESTAMP を生成します。型形式の修正は、Dialect型マッピングによるルーチンおよびテーブル型の生成にも適用されます。

新しいケースでは、最初の 2 つの Docker 実行が失敗しました。最初はスペースのある関数の引数で、次に関数のようなリテラル列で失敗しました。一時的に保持された 1 つのローカル コンテナーで SQL/XML/再生プローブを直接実行し、サポートされている 7 つのテーブル バリアントすべて、テーブルごとに 2 つの挿入、行数、および再読み取りパーティション モデルを確認しました。また、上記で修正された TIMESTAMP の表示幅と異種境界の問題も明らかになりました。診断コンテナは、最後の使い捨て Docker の実行前に明示的に削除されました。

焦点を当てた式/パーサー テストと Docker テストのコンパイルに合格しました。最後の `:sqlapp-core-saphana:test` 実行では、リリース 21 コンパイルを使用した Java 25 で失敗/エラーなしで 84 テストが実行されました。直接依存チェックは 58 秒で成功しました。コマンドは失敗/エラーなしで 604 テストを実行しました。 Gradle プラグインは、以前の成功した 83 テスト結果 (UP-TO-DATE) を再利用しました。出力と Docker ランタイム 成果物は一時ディレクトリに分離されたままになります。スコープ指定された `git diff --check` が合格しました。最終的な使い捨て `:sqlapp-core-dialect-test:dockerTest --tests
'*saphana.SapHanaMetadataReaderTest'` の実行は、5 分 56 秒で失敗/エラー/スキップなしですべての 16 テストに合格しました。 7 つの式テーブルは、XML の再生、挿入、および完全な再読み取りのパーティション モデル比較に合格しました。新しいクラス バイトコード メジャー バージョン 65 は、リリース 21 コンパイルを確認します。診断コンテナーの削除と最終的な自動クリーンアップの後、実行中のコンテナーは残りませんでした。外部データベースや運用データベースにはアクセスしておらず、生成されたリポジトリ出力は意図的に編集されていません。

## 第 3 レベルのメタデータ ガード (Java 25) {#third-level-metadata-guard-java-25}

このチェックポイントで、HANA リーダーは、カタログ行を 2 レベルの Schema モデルにマッピングする前に、宣言された第 3 レベルのパーティション タイプ、式、ポジティブ カウント、またはリーフ ID を拒否しました。これにより、Cloud の 3 レベル ツリーがサイレントにフラット化されることがなくなります。エラーはテーブルを識別し、呼び出し元に元の CREATE TABLE DDL を保持するよう求めます。古いカタログには省略可能な列がありません。空の宣言およびゼロのカウント/ID は引き続き受け入れられます。既存のセットベースの 2 クエリ リーダーは維持されます。パブリック API または Schema XML 形式は変更されません。

このガードは、[HANA クラウドの 3 レベルのパーティショニング](https://help.sap.com/docs/hana-cloud-database/sap-hana-cloud-sap-hana-database-administration-guide/partitioning-over-three-levels-17633d723f6c44ac9f00c06bd03cbdc7) について文書化された第 3 レベルのフィールドを公開するカタログをカバーします。 3 レベルのモデリングや SQL の生成は追加されません。このチェックポイントでは、ダイナミック レンジ ポリシー、パーティション INSERT コントロール、永続メモリの配置、および拡張ストレージは依然として個別の生成/再生検証が必要です。高度なオプションの範囲は完全ではありません。

検証では、リポジトリ ラッパーと一時出力ディレクトリを使用した Java 25 および release-21 コンパイルを使用しました。フォーカスされたルーティング クラスが合格し、`:sqlapp-core-saphana:test` がすべての 85 テストに合格しました。使い捨ての HANA Express 2.00.088 Docker の実行は、すべての 16 メタデータ テストに合格しました (失敗/エラー/スキップなし、合計 Gradle 呼び出しは 5 分 32 秒)。これにより、プラットフォーム上の既存の 2 レベルの動作が確認されます。第 3 レベルのクラウド拒否は、ライブ クラウド データベースではなく、カタログ行単体テストによってカバーされます。 `:sqlapp-command:test` は 604 を実行し、テストに合格しました。 `:sqlapp-gradle-plugin:test` は、成功した 83 テスト結果 (UP-TO-DATE) を再利用しました。実行中のコンテナは残りませんでした。これらの実行では TEMP 削除エラーは観察されず、外部データベースまたは運用データベースにはアクセスされませんでした。

## 結合された高度なパーティション検証 (Java 25) {#combined-advanced-partition-verification-java-25}

HANA RANGE 世代では、バランスの取れた異種レイアウト用に 1 つのオプション レンダラーを共有するようになりました。設定では、既存のパーティションの詳細マップと統計マップが使用されます。パブリックの API および Schema XML 形式は変更されていません。通常のテーブルには新たな設定は必要ありません。詳細オプションは次のとおりです。

 | 既存のモデルキー | 意味と検証 | 
| --- | --- |
 | 仕様 `INSERT` | TRUE/FALSE または ON/OFF。明示的な子 ON は親 OFF をオーバーライドします。必須の RANGE レイアウトは異種構文を使用します。既定の ON は、バランスのとれた構文では省略されます。 | 
 | 仕様 `IS_DYNAMIC` | TRUE は、NOT NULL キーを使用してリーフ OTHERS 範囲のポリシーを有効にします。 FALSE は、カタログ統計にしきい値が含まれている場合でも、ポリシーを非アクティブのままにします。 | 
 | 統計 `DYNAMIC_RANGE_THRESHOLD` | オプションの正の 64 ビット行しきい値。プレーン列のアクティブなポリシーにのみ使用されます。省略した場合はデータベースのデフォルトが適用されます。 | 
 | 仕様 `DYNAMIC_RANGE_INTERVAL` | 整数キーの正の整数間隔、またはキーの日付関数と一致する YEAR/MONTH/HOUR の間隔。 IS_DYNAMIC=TRUE が必要で、THRESHOLD と組み合わせることはできません。他の式/型の組み合わせには、明示的な DDL が必要です。 | 
 | 仕様 `PERSISTENT_MEMORY` | RANGE ノード上の TRUE/FALSE または ON/OFF の優先順位。これにより、要求された設定が保存されます。永続メモリ ハードウェアの可用性や使用は検証されません。 | 
 | 仕様 `GROUP_NAME`、`GROUP_TYPE`、`SUB_TYPE` | RANGE ノードの引用符で囲まれた配置グループの値。埋め込まれた一重引用符はエスケープされます。 `SUB_TYPE` は、カタログの実際の `SUBTYPE` 列を読み取ります。 | 

パーティション クエリでは、LEFT JOIN ID のテーブルのスキーマ/名前を最初に保ちながら、同じ名前のテーブル全体の列の前にパーティション固有の列が選択されるようになりました。これにより、グローバルしきい値が個別の HASH ～ RANGE ブランチ上の異なるしきい値をマスクするのを防ぎます。しきい値は、32 ビットに切り捨てられるのではなく、64 ビット値として読み取られます。 INSERT ON は、削除すると親 INSERT OFF の明示的なオーバーライドが失われるため、メタデータに保持されます。リーダーは依然として 2 つのセットベースのクエリを使用します。パーティションごとの SELECT は追加されませんでした。

デフォルト以外の EXTENDED ストレージ、NUMA 設定、動的エージング距離/負荷単位、増加しない動的方向、およびデフォルト以外の可動性には、明示的な DDL が必要であり、生成前に失敗します。オプションの新しいカタログ フィールドは、SQL SELECT リストに名前を付けずに存在する場合は保持され、古いカタログのクエリが保持されます。これらのガードは、クラウド配置や 3 レベルのパーティショニングを実装しません。サポートされている RANGE 文法で表現できない HASH バケット オプションも明示的に失敗します。

ネイティブ検証は、ローカルの使い捨て HANA Express 2.00.088.00.20251110.1 イメージを対象としています。最初の新しい Docker ケースでは、バランスの取れた構文で INSERT オプションを再生するときにエラー 7 が明らかになりました。自動異種ルーティングによってこの問題は解決されます。同じ一時診断コンテナーでの直接プローブにより、メタデータ、XML、生成された CREATE 実行、および完全なパーティション モデルの同等性を介して 9 つのソース テーブルが確認されました。これには、個別の THRESHOLD ポリシー、整数および YEAR/MONTH/HOUR INTERVAL ポリシー、親/子の INSERT オーバーライド、永続メモリ設定と引用符で囲まれたグループ化値の両方が含まれます。個別のプローブが確認されました。 `ADD PARTITION FROM OTHERS` は、挿入された行を失うことなく、整数間隔と YEAR 間隔の 3 番目の範囲を作成します。診断コンテナーは、最後の完全な Docker 実行前に明示的に削除されました。

文書化された構文とカタログの解釈は、[プラットフォーム TABLE_PARTITIONS リファレンス](https://help.sap.com/docs/PRODUCT_ID/4fe29514fd584807ac9f2a04f6754767/c81d9beea383495c99ad48789b983708.html) および [異種 CREATE パーティション句](https://help.sap.com/docs/hana-cloud-database/sap-hana-cloud-sap-hana-database-sql-reference-guide/heterogeneous-create-partition-clauses?locale=zh-TW&state=PRODUCTION&version=2026_1_QRC) に従います。古い HANA エンジンと HANA クラウドはライブテストされていません。バックグラウンドでの自動 THRESHOLD 分割と永続メモリ ハードウェアの動作は検証されていません。

最終検証では、リリース 21 コンパイルおよび一時ビルド出力を備えた Java 25 を使用しました。集中したルーティング/オプション テストに合格し、`:sqlapp-core-saphana:test` はすべての 90 テストに合格し、完全な HANA `:sqlapp-core-dialect-test:dockerTest
--tests '*saphana.SapHanaMetadataReaderTest'` 呼び出しはすべての 17 ケースに合格しました (失敗/エラー/スキップなし、Gradle の組み合わせ)発動5分18秒）。自動クリーンアップ後に実行中のコンテナーは残っておらず、TEMP 削除エラーも観察されませんでした。新しいケースでは、9 つのテーブル XML/再作成 モデルの比較、許可および拒否された INSERT、およびデータが保持された整数/YEAR `ADD PARTITION FROM OTHERS` の増加をチェックします。 `:sqlapp-command:test` は 604 を実行し、テストに合格しました。 `:sqlapp-gradle-plugin:test` は、成功した 83 テスト結果 (UP-TO-DATE) を再利用しました。新しいオプション クラスのバイトコード メジャー バージョンは 65 です。スコープ指定された `git diff --check` が合格しました。外部データベースや運用データベースにはアクセスしておらず、生成されたリポジトリ出力は意図的に編集されていません。

## 動的エージングと NUMA 継続 (Java 25) {#dynamic-aging-and-numa-continuation-java-25}

既存のパーティション オプション レンダラーは、前述のポリシー/配置オプションに加えて、動的なエージングと RANGE NUMA 設定をサポートするようになりました。実装は `sqlapp-core-saphana` のままです。 Docker 回帰フィクスチャは `sqlapp-core-dialect-test` にあります。パブリック API、Schema XML はありません。構成形式またはモジュールの依存関係は変更されません。

 | 既存の詳細キー | サポートされる動作 | 
| --- | --- |
 | `DYNAMIC_DISTANCE_INTERVAL` | 整数キーの正の整数距離、または日付式に一致する YEAR/MONTH/HOUR の正の距離。アクティブな動的リーフ OTHERS ポリシーが必要です。 `DISTANCE ... PAGE LOADABLE`を発します。 | 
 | `DYNAMIC_DISTANCE_LOAD_UNIT` | PAGE はサポートされているエージング先です。距離を指定してこの値を省略すると、固定された HANA 文法から PAGE が安全に推論されます。距離のない単位を指定したり、別の単位を指定したりすることはできません。 | 
 | `NUMA_NODE_INDEXES` | 検証された非負の 32 ビット ノード インデックスと昇順範囲 (`0, 1 TO 3, 6` など)。 Catalog コンパクト形式 `0TO1,3` が受け入れられます。 RANGE の生成では、各数値トークンが個別に引用されます (例: `NUMA NODE ('0' TO '1', '3')`)。 | 

動的エージングでは、最も近い明示的なロードユニット設定が検証されます。有効な COLUMN LOADABLE 設定では、エージングが防止され、明らかに失敗します。近いパーティション上の PAGE は、より遠いテーブルの優先設定をオーバーライドします。さまざまな HASH ～ RANGE 分岐は、異種構文を使用して独自の距離を保持します。間隔パーサーと距離パーサーは型/単位検証を共有し、生の SQL を挿入する代わりに、ゼロ、負、オーバーフロー、および不正な値を拒否します。

バランスのとれた RANGE は、不必要に異種構文に変換されることなく、永続メモリと NUMA の設定を組み合わせることができます。異種 RANGE NUMA と INSERT OFF は、HANA Express 2.00.088 でも検証されます。古いバランスのとれた構文も引き続き使用できます。実際の古いエンジンはライブテストされていません。 HASH バケット NUMA 配置、EXTENDED ストレージ、非増加動的方向および非デフォルト可動性は、このジェネレーターの明示的な DDL 境界のままです。

IS_DYNAMIC のない古いカタログの場合、リーダーは、パーティションごとの正のしきい値または空ではない間隔を持つ OTHERS 範囲に対してのみアクティブなポリシーを推論するようになりました。明示的な FALSE を保持し、境界範囲を変更しないままにし、両方のポリシー フィールドが存在しない場合はポリシーを推論しません。これらの互換性ブランチは合成メタデータを使用してテストされます。リーダーは引き続き 2 つの一括クエリを使用し、オブジェクトごとの SELECT を追加しません。

ネイティブ プローブは、NUMA 構文の詳細を公開および修正しました。引用符で囲まれていない数値トークンはエラー 257 で失敗し、引用符で囲まれた範囲/リスト全体は個別に引用符で囲まれた数値トークンと同等ではなく、メタデータはコンパクトな `TO` 範囲を使用します。次に、8 つのテーブルがカタログ/XML/生成された DDL/再読み取りパーティション モデル比較に合格しました: 整数間隔としきい値エージング、YEAR エージング、基本 NUMA、永続メモリと NUMA、NUMA 範囲/リスト、異種 NUMA と INSERT、およびHASH ～ RANGE は、エージング距離が異なるブランチです。別の手動の `ADD PARTITION FROM OTHERS` と `REFRESH DYNAMIC DISTANCE` プローブにより、挿入された両方の行を保持しながら、古いパーティションが PAGE に変更されました。最後の Docker ケースでは、生成された DDL の再生後にこの操作もチェックします。

固定された Express イメージでは、テストされた NOT MOVABLE、BIDIRECTIONAL 動的方向および HASH 親ごとの NUMA CREATE フォームがエラー 257 で失敗します。これはこれらのフォーム/バージョンの境界観察であり、すべての HANA バージョンまたは ALTER フォームがこれらの機能を拒否するという声明ではありません。クラウドはライブテストされていません。 NUMA メタデータ/再作成テストは、要求された設定を保存します。物理的な割り当てやパフォーマンスは検証されません。手動エージングは検証されますが、時間指定されたバックグラウンド エージング ジョブは実行されません。

最終的な Java 25/リリース 21 検証に合格しました。焦点を当てたルーティング/オプション クラスは 14 テストを実行しました。 `:sqlapp-core-saphana:test` は 94 テストを実行しました。および `:sqlapp-core-dialect-test:dockerTest --tests
'*saphana.SapHanaMetadataReaderTest'` は、失敗/エラー/スキップなしですべての 18 ケースを実行しました (Gradle 呼び出しの合計は 5 分 15 秒)。 `:sqlapp-command:test` は 604 を実行し、テストに合格しました。 `:sqlapp-gradle-plugin:test` は、成功した 83 テスト結果 (UP-TO-DATE) を再利用しました。新しい Docker ケースは、8 つのテーブルモデルのリプレイすべてに合格し、リプレイ後の手動エージングに合格しました。一時的な出力/実行時スナップショットが使用されました。生成されたリポジトリ出力は意図的に編集されていません。 TEMP 削除エラーは観察されず、外部データベースまたは運用データベースにはアクセスされませんでした。

スコープ指定された `git diff --check` が合格しました。最終クリーンアップ チェックの後、実行中の Docker コンテナは残りませんでした。

参照: [ダイナミックエイジング](https://help.sap.com/docs/HANA_CLOUD_DATABASE_CN/18561c097a0741adaa19a8e1df6cb0dc/97e7c96f8a9d43ed90fc448c0d0b7f09.html)、[プラットフォームパーティションのプロパティ](https://help.sap.com/docs/SAP_HANA_PLATFORM/6b94445c94ae495c83a19646e7c3fd56/0d5ada62bce443fd97853a47ed38ac4f.html?locale=en)、[SPS 08 NUMA 拡張機能](https://help.sap.com/docs/SAP_HANA_PLATFORM/42668af650f84f9384a3337bcd373692/c191ad6ad83b4877a6237688a7b27c10.html?locale=en-)。

## 統合された残りの範囲の作業 (2026-10-24、Java 25) {#consolidated-remaining-scope-work-2026-10-24-java-25}

実装作業には、テーブルの再作成、プリンシパルのライフサイクル、および既存のレジストリ/モデルのエントリ ポイントを介した承認が含まれます。 PostgreSQL のみのオブジェクトを無関係な HANA 機能と同一視するものではなく、ローカルで利用できないエンジンのライブ検証を主張するものでもありません。

 | 残りのアイテム | 結果 | 
| --- | --- |
 | 3 レベルのパーティション | Reader は、誤解を招く 2 レベルのパーティション ツリーを持たずに、完全な実行可能テーブル DDL を `Table.definition` に保存します。主キー/副インデックスを含む RANGE-RANGE-HASH および RANGE-RANGE-RANGE は、メタデータ、XML、および再作成を通じて実行されます。 | 
 | HASH NUMA の配置 | 単一レベルの HASH バケット設定では、CREATE に続いて序数の ALTER PARTITION ステートメントが生成されます。空ではないバケット コレクションは共有モデル内の数を定義し、その順序は新しく作成されたバケットの序数を定義します。 HASH バケットの RANGE 境界は拒否されます。マルチレベル HASH の配置には、依然として明示的な DDL が必要です。 | 
 | ユーザーのライフサイクル | パスワード ユーザー用の CREATE/ALTER/DROP、制限付きユーザー CREATE、パスワードの変更、有効期間チェック、アクティブ化/非アクティブ化、および明示的な初回パスワード変更ポリシー。ローカルロール CREATE/DROP も登録されています。 | 
 | システム権限とスキーマ権限 | ADMIN OPTION を含む、ユーザー/ロール システム権限用の個別のバルク リーダーと GRANT/REVOKE。システム権限は通常のオブジェクト権限から除外されます。 CREATE ANY を含む Schema 作成許可は、ネイティブ スコープと GRANT OPTION を保持します。 | 
 | 列の付与 | サポートされている読み取りパスは保持されますが、未実装/ネイティブ拒否された列 GRANT/REVOKE は明示的に失敗します。テーブル付与に対する自動拡張はありません。投影ビュー許可は、投影された列を読み取ることができるが、基礎となる非表示の列を読み取ることができないユーザー セッションで実行されます。 | 
 | RESET BY 再起動 | 使い捨てコンテナーの再起動フィクスチャは、シーケンス NEXTVAL が再起動前の 1 から、リセット クエリ テーブルの最大値が 99 に変更された後の 100 に変化することを検証します。 | 

### 完全なテーブル定義とメタデータクエリ例外 {#complete-table-definitions-and-the-metadata-query-exception}

`TABLES.PARTITION_SPEC` には、これらの複雑なテーブルの内部 `CompactPartitionSpec2` JSON ツリーが含まれています。実行可能パーティション SQL ではありません。 HANA の `GET_OBJECT_DEFINITION(schema, object)` は完全な実行可能ファイル DDL を返しますが、受け入れられるオブジェクトは 1 つです。このDialectで使用される同等の一括実行可能ファイル (DDL ソース) はありません。したがって、第 3 レベルのカタログ フィールドを持つテーブルのみが、テーブルごとに 1 つの追加のプロシージャ コールを必要とします。結果は、パーティション行の処理中にそのテーブルにキャッシュされます。クエリ数回帰により、8 つのパーティション行で必要な定義呼び出しは 1 つだけであることが検証されます。つまり、パーティションごとに 1 つの呼び出しではなく、合計で 3 つの呼び出しが必要になります。通常のテーブル/パーティションのメタデータは、既存の 2 つのセットベースのクエリを引き続き使用します。これは文書化されたオブジェクトごとの例外であり、すべてのテーブル、列、インデックスに対する追加のクエリではありません。

ネイティブ定義には、テーブル CREATE の後にセカンダリ インデックス DDL が含まれます。既存の HANA SQL スプリッターは、引用符で囲まれたセミコロンを保持しながら、実行可能な操作を分離します。補足のモデル化されたインデックス/制約は、定義パスに再度出力されません。モデル化された柱は引き続き検査に使用できますが、完全な定義は再作成に使用できます。定義に基づいたテーブルのテーブル ALTER の差分には、明示的な移行 DDL が必要です。ソーススキーマ/名前の来歴は「詳細」に保持されます。 DDL を明示的に更新せずに宛先 ID を変更すると、元のテーブルを別の場所にサイレントに作成するのではなく、来歴が失敗します。これは、3 レベルの共有パーティション ツリーの対話型編集ではなく、忠実な再生をサポートします。 Schema/XML API 拡張機能や新しい依存関係は必要ありませんでした。

### 主要なライフサイクルと認可セマンティクス {#principal-lifecycle-and-authorization-semantics}

同じ `registry.createSql(object, SqlType.CREATE/ALTER/DROP/GRANT/REVOKE)` エントリ ポイントがこれらのオブジェクトを処理します。 CREATE USER には指定されたパスワードが必要です。 USERS メタデータは再利用可能な認証情報を提供しないため、リーダーは認証情報をコピーしようとしません。たとえば:

```java
User user = new User("APP_USER").setPassword(System.getenv("APP_USER_PASSWORD"));
List<SqlOperation> operations = registry.createSql(user, SqlType.CREATE);
```

オプションのユーザー仕様は、`IS_RESTRICTED`、`IS_PASSWORD_ENABLED`、`PASSWORD_CHANGE_NEEDED`、`PASSWORD_LIFETIME_CHECK_ENABLED`、および `USER_DEACTIVATED` です。有効期間キーは、実際のカタログ列 `IS_PASSWORD_LIFETIME_CHECK_ENABLED` をマップします。設定が欠落している場合は、データベースのデフォルトが保持されます。外部認証、一般的な管理/有効期限/ロック フィールド、外部でマップされたロール、およびサポートされていない ID 変更には、明示的な DDL が必要です。制限付きユーザーを作成しても、クライアント接続は自動的には有効になりません。 DROP USER は CASCADE をサイレントに追加しません。

変更にはユーザー差分を使用してメタデータを読み取ります。変更されていないパスワードは省略されています。変更されていないライフサイクル設定は不必要に再実行されません。パスワード有効期間チェックを有効にすると、パスワード変更要件に影響を与える可能性があるため、要求された未変更の FALSE 要件には、指定された新しいパスワードと最終的な NO FORCE_FIRST_PASSWORD_CHANGE 操作が必要です。あいまいなオプションの削除は、明示的な TRUE/FALSE 命令では失敗します。ネイティブ テストでは、受け入れられた SQL テキストだけでなく、ログイン、非アクティブ化、再アクティブ化、パスワードの置換も実行されます。

システム権限メタデータは、IS_VALID と管理委任を保持します。無効なオブジェクト、ルーチン、およびシステム許可は、GRANT リプレイによってサイレントに再アクティブ化することはできません。明示的な REVOKE は引き続き可能です。 UserPrivilege/RolePrivilege は ADMIN OPTION を使用しますが、通常のオブジェクト/スキーマ許可は GRANT OPTION を使用します。 Schema のみの作成権限はテーブル付与として受け入れられません。実際のスキーマ CREATE ANY 許可は、ライフサイクル フィクスチャで読み取られて取り消されます。

固定された HANA Express イメージでは、PostgreSQL スタイルの `GRANT SELECT(A)`、`GRANT UPDATE(A)`、および `GRANT SELECT ON T(A)` がエラー 257 で失敗します。したがって、Dialectの列ファクトリは、空の SQL やより広範な許可ではなく、対処可能なエラーを返します。これは、行使された HANA フォームのテストされた境界であり、将来のすべての HANA 認可 API に関する主張ではありません。

### 検証境界 {#verification-boundary}

ネイティブ検証では、ローカルの使い捨て HANA Express 2.00.088.00.20251110.1 イメージを使用します。 Java 25 は release-21 バイトコードを実行します。リポジトリ設定の Java または依存関係のバージョンは変更されませんでした。再起動テストは最後に順番に実行されます。一時的なホスト ポートは変更される可能性があるため、再起動後に Docker の検査済みのホスト ポート マッピングを更新します。古いポートに対する最初の診断の再試行は、再起動プローブと完全なフィクスチャの実行が成功する前に、この方法で修正されました。

HANA クラウドおよび古い HANA エンジンはまだライブ テストされていません。接続されたツールまたは HANA 環境構成が見つからず、テスト ターゲット/バージョンと認証構成リファレンスが必要です。外部データベースまたは運用データベースにはアクセスされていません。リゾルバーとオプションのカタログの互換性は、引き続き単体テストでカバーされます。これらの実際の環境に代わるものではありません。

最終的なスコープ/スキーマ権限チェックは、105 HANA 単体テストとすべての 22 HANA Docker ケースに合格し、失敗/エラー/スキップはありませんでした。結合された Gradle 呼び出しは、実際のコンテナーの再起動を含めて 5 分 40 秒で完了しました。この続きの前半でコマンドが実行された 604 はテストに合格しました。最後の依存関係チェックでは、その結果と、前の成功した 83 テスト Gradle プラグインの結果 (UP-TO-DATE、両方とも 10 秒) が再利用されました。中間のコンパイル チェック、バケット数テストの期待値、および古いポートの診断の再試行は、これらの最終的な実行が成功する前に修正されました。 Schema CREATE ANY は、前の 104-unit/22-Docker チェックが成功した後に追加され、この最後の完全な再実行によって検証されました。

セッション専用の Java 25/release-21 と一時的なランタイム スナップショット初期化スクリプトを使用した最終的なコマンドは次のとおりです。

```powershell
.\gradlew.bat --no-daemon "-Dorg.gradle.java.home=$env:JAVA_HOME" -I "$env:TEMP\sqlapp-hana-recovery25.init.gradle" :sqlapp-core-saphana:test :sqlapp-core-dialect-test:compileDockerTestJava --rerun :sqlapp-core-dialect-test:dockerTest --tests '*saphana.SapHanaMetadataReaderTest' --console=plain
.\gradlew.bat --no-daemon "-Dorg.gradle.java.home=$env:JAVA_HOME" -I "$env:TEMP\sqlapp-hana-recovery25.init.gradle" :sqlapp-command:test :sqlapp-gradle-plugin:test --console=plain
```

影響を受けるモジュールは、`sqlapp-core-saphana`、`sqlapp-core-dialect-test` の HANA Docker フィクスチャ、およびこの開発ドキュメントです。既存のパブリック メソッド シグネチャと XML 形式は保持されます。完全なテーブル定義が CREATE で優先されるようになりました。サポートされていない/無効な権限と安全でないユーザー構成により、明示的なエラーが発生します。依存関係のバージョンや永続的なローカル設定は変更されません。生成されたリポジトリ出力は意図的に編集されておらず、TEMP 削除エラーも観察されず、クリーンアップ後に実行中の Docker コンテナも残されていませんでした。スコープ指定された `git diff --check` が合格しました。

参照: [HANA GRANT 構文とスキーマ権限](https://help.sap.com/docs/hana-cloud-database/sap-hana-cloud-sap-hana-database-sql-reference-guide/grant-statement-access-control)、[USERS カタログ フィールド](https://help.sap.com/docs/SAP_HANA_PLATFORM/4fe29514fd584807ac9f2a04f6754767/21026099751910148e0cdbddc75652b8.html)、[3 レベルのパーティショニング](https://help.sap.com/docs/hana-cloud-database/sap-hana-cloud-sap-hana-database-administration-guide/partitioning-over-three-levels-17633d723f6c44ac9f00c06bd03cbdc7)。

## 完全定義の整合性フォローアップ (2026-10-24) {#complete-definition-integrity-follow-up-2026-10-24}

CREATE は、XML ラウンドトリップ後を含め、完全な定義が削除された定義ベースのテーブルを拒否するようになりました。パーティション化されていないモデル化された CREATE にサイレントにフォールバックすることはできません。空白のみおよびコメントのみの定義も、空の操作リストを返すのではなく、明示的に失敗します。既存のパブリック API と XML 形式は変更されません。注目の `SapHanaDefinitionTableTest` は、Java 25 およびリリース 21 の 4 つのテストすべてに合格しました。

同じ Java 25/リリース 21 初期化を使用して実行された後続のラッパー、`:sqlapp-core-saphana:test :sqlapp-command:test :sqlapp-gradle-plugin:test` は 1 分 20 秒で成功しました: HANA 107 およびコマンド 604 テストに合格しました。プラグインは、83 テストの成功結果 (`UP-TO-DATE`) を再利用しました。この検証のみのガードに対して Docker は再実行されませんでした。前の 22-test ネイティブ実行は、最新のライブ結果のままです。外部データベースにはアクセスしませんでした。

## ALTER およびユーザー オプション境界のフォローアップ (2026-10-24) {#alter-and-user-option-boundary-follow-up-2026-10-24}

完全定義マーカーは、定義テキストが欠落している場合にも ALTER を保護します。このようなテーブルを変更したり、モデル化されたテーブルをマークされた定義ベースのターゲットに変換するには、明示的な移行 DDL が必要です。マーカーは、既存の完全定義 ALTER 境界をサイレントにバイパスすることはできません。

ユーザー ブール オプションの明示的な空白値は、存在しないのではなく無効です。`IS_RESTRICTED`、`IS_PASSWORD_ENABLED`、`PASSWORD_CHANGE_NEEDED`、`PASSWORD_LIFETIME_CHECK_ENABLED`、および `USER_DEACTIVATED` を指定するには、TRUE/FALSE または ON/OFF が必要です。オプションを省略すると、既存の既定の動作が保持されます。 2 つの焦点を当てた回帰クラスは、Java 25/リリース 21 で合格しました。後続の `:sqlapp-core-saphana:test` モジュールの実行は、108 テストで 14 秒で成功し、失敗やエラーはありませんでした。スコープ指定された `git diff --check` が合格しました。コマンド、プラグイン、および Docker は、これらの追加の検証境界に対して再実行されませんでした。以前の検証結果は別々のままです。外部データベース、依存関係バージョン、パブリック API または XML 形式は変更されていません。

## システム権限の一括読み取り回帰 (2026-10-24) {#system-privilege-bulk-read-regression-2026-10-24}

`SapHanaSystemPrivilegeMetadataTest` は、それぞれ 100 付与を使用して、ユーザーとロールのシステム権限リーダーを行使します。各リーダーは、行数に関係なくカタログ クエリを 1 つだけ実行し、USER/ROLE 識別子を保持し、被付与者、付与者、特権、管理者オプション、および無効な付与状態を保持する必要があります。 Java 25/リリース 21 で両方の集中テストに合格しました。これらは模擬リーダー テストです。これらは前述の Express 統合の実行を補足するものであり、古い HANA エンジンまたは HANA クラウドとのライブ互換性は確立されません。後続のラッパー `:sqlapp-core-saphana:test` の実行は、1 分 2 秒以内に失敗/エラーなしですべての 110 テストに合格しました。範囲指定された空白チェックに合格しました。このフォローアップでは、テストとドキュメントのみが変更されます。実稼働 API、XML 形式、依存関係、データベースの内容は変更されません。このテストのみの追加では、Docker、コマンド、およびプラグインは再実行されませんでした。

## 参考文献 {#references}

- [HANA 予約語](https://help.sap.com/docs/HANA_CLOUD_DATABASE_CN/e982e0f3783f4c099bb1d97cbe445673/28bcd6af3eb6437892719f7c27a8a285.html)
- [プラットフォーム TABLE_COLUMNS](https://help.sap.com/docs/SAP_HANA_PLATFORM/4fe29514fd584807ac9f2a04f6754767/2100d33a75191014868bbcd89274199c.html)
- [プラットフォーム REFERENTIAL_CONSTRAINTS](https://help.sap.com/docs/SAP_HANA_PLATFORM/4fe29514fd584807ac9f2a04f6754767/20ccc0a175191014901b88e6bc175c44.html)
- [プラットフォーム RENAME COLUMN](https://help.sap.com/docs/SAP_HANA_PLATFORM/4fe29514fd584807ac9f2a04f6754767/20fb2b8b7519101499d2c6bd37c81b32.html)
- [プラットフォーム RENAME TABLE](https://help.sap.com/docs/SAP_HANA_PLATFORM/4fe29514fd584807ac9f2a04f6754767/20fbadb2751910148b24d8d93aff01d4.html)
- [HANA CREATE SYNONYM](https://help.sap.com/docs/hana-cloud-database/sap-hana-cloud-sap-hana-database-sql-reference-guide/create-synonym-statement-data-definition)
- [クラウド非固有 INVERTED HASH の制限事項](https://help.sap.com/docs/hana-cloud/sap-hana-cloud-migration-guide/non-unique-inverted-hash-index)
- [プラットフォーム FUNCTION_PARAMETERS](https://help.sap.com/docs/SAP_HANA_PLATFORM/4fe29514fd584807ac9f2a04f6754767/20a4c5c17519101481f89740396d2e7d.html)
- [プラットフォーム CREATE TYPE](https://help.sap.com/docs/SAP_HANA_PLATFORM/de2486ee947e43e684d39702027f8a94/c4338e0143c14e46bf751437769cc81b.html)
- [プラットフォーム ALTER TABLE](https://help.sap.com/docs/SAP_HANA_PLATFORM/4fe29514fd584807ac9f2a04f6754767/20d329a6751910149d5fdbc4800f92ff.html)
- [HANA GRANT](https://help.sap.com/docs/hana-cloud-database/sap-hana-cloud-sap-hana-database-sql-reference-guide/grant-statement-access-control)
- [プラットフォームパーティション句](https://help.sap.com/docs/SAP_HANA_PLATFORM/4fe29514fd584807ac9f2a04f6754767/ca6a99bbfcd94be9ab8020a86f43caae.html)
- [HANA タイムスタンプの精度](https://help.sap.com/doc/a2e5971d49834708b52c0fbbebd6c85e/2.0.03/en-US/Remote_Data_Sync_Administration_Guide_en.pdf)
- [プラットフォーム NSE ロードユニット](https://help.sap.com/docs/SAP_HANA_PLATFORM/6b94445c94ae495c83a19646e7c3fd56/6599685a709c4dab85e5b33e56ec977d.html)
- [プラットフォーム NSE パーティション構文](https://help.sap.com/docs/SAP_HANA_PLATFORM/6b94445c94ae495c83a19646e7c3fd56/322bb45b63fd4d3c90ca4baf5e7558df.html)
- [RANGE-HASH 構文と HASH バケット セマンティクス](https://help.sap.com/docs/hana-cloud-database/sap-hana-cloud-sap-hana-database-administration-guide/truncating-partitions?locale=en-US)
- [全文同期モードのエンコーディング](https://help.sap.com/doc/PRODUCTION/95545fb91e744a87a43fae1ca08a61cf/2.0.00/en-US/SAP_HANA_Search_Developer_Guide_en.pdf)
- [プラットフォーム DROP FULLTEXT INDEX](https://help.sap.com/docs/PRODUCT_ID/4fe29514fd584807ac9f2a04f6754767/20d66989751910148a64a797565ad4dc.html)
- [クラウドから削除されたプラットフォーム機能](https://help.sap.com/docs/hana-cloud-database/sap-hana-cloud-sap-hana-database-sql-reference-guide/migration-related-impacts-to-sql-and-sqlscript-due-to-differences-in-feature-support)
- [クラウドファジーインデックスモニタリング](https://help.sap.com/docs/hana-cloud-database/sap-hana-cloud-sap-hana-database-search-developer-guide/monitoring-views?locale=en-US)
- [HANA ALTER SEQUENCE](https://help.sap.com/docs/hana-cloud-database/sap-hana-cloud-sap-hana-database-sql-reference-guide/alter-sequence-statement-data-definition)
- [プラットフォーム CURRENT_DATABASE](https://help.sap.com/docs/SAP_HANA_PLATFORM/4fe29514fd584807ac9f2a04f6754767/7ddcb499036a483ab18ecb19816e6708.html)
