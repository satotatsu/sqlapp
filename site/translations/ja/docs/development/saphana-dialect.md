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

## 変更履歴 {#change-history}

日付付きの実装・検証の記録は[SAP HANA Dialectの履歴](saphana-dialect-history.md)に移しました。
各項目は記録した時点の状態で、後の項目で置き換えられている場合があります。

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
