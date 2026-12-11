# Db2 LUW メタデータと DDL の再作成 {#db2-luw-metadata-and-ddl-recreation}

## 変更履歴 {#change-history}

日付付きの実装・検証の記録は[Db2 LUW メタデータと DDL の再作成の履歴](db2-dialect-parity-history.md)に移しました。
各項目は記録した時点の状態で、後の項目で置き換えられている場合があります。

## 共通パス {#common-path}

```java
var dialect = DialectResolver.getInstance().getDialect(connection);
var reader = dialect.getCatalogReader();
var catalog = reader.getAllFull(connection).getFirst();
String xml = catalog.asXml();

var registry = dialect.createSqlFactoryRegistry();
registry.getOptions().setDecorateSchemaName(true);
registry.getOptions().setCreateIfNotExists(false);
SqlFactory<Catalog> factory = registry.getSqlFactory(catalog, SqlType.CREATE);
var operations = factory.createSql(catalog);
```

生成は操作を返します。実行しません。実行前に、前提条件、オブジェクトの依存関係、ターゲット権限を確認してください。完全に保存された定義は、元の修飾識別子を保持します。含まれている Schema の名前を変更しても、保存されている任意の SQL は書き換えられません。

## 変更点と互換性 {#changes-and-compatibility}

 | エリア | 行動 | 
| --- | --- |
 | ビュー | 完全な定義は引き続き権威を持ちます。列は、通常のテーブルと同じバージョン固有のリーダーを使用するようになりました。 | 
 | SQLの手順 | 完全な `definition` が優先されます。 `statement` は完全な SQL ルーチン本体であり、`LANGUAGE SQL`、引用符で囲まれたパラメーター名の前のパラメーター モード、および SPECIFIC ID で発行されます。 | 
 | PL/SQL手順 | 既存の互換モードの本体/ラッパー パスとして `language="PLSQL"` を選択します。以前の暗黙的な PL/SQL 生成は、共通のデフォルトとしてネイティブ SQL に置き換えられます。 | 
 | SQL 関数 | 空の署名、スカラー/行/テーブルの戻り値、SQL データ アクセス、null 呼び出しの動作および決定論は、共有モデルから生成されます。完全な定義は、外部ルーチンおよび集約ルーチンに対して引き続き権限を持ちます。 | 
 | 関数メタデータ | スカラー戻り値の型は、既存のクエリの `SYSCAT.ROUTINEPARMS` から結合されます。返される列と集計状態の行は引数から除外されます。戻り列の解析では、引用符で囲まれた名前、エスケープされた引用符、コンマ、および入れ子になった型の括弧が処理されます。 | 
 | 日常的なアイデンティティ | メタデータは、ドットを含むリテラルの SPECIFIC 名を保持します。 DROP は、SPECIFIC FUNCTION/PROCEDURE を使用してオーバーロードを区別します。 | 
 | インデックス | キーの順序と INCLUDE 列は個別に生成されます。 INCLUDE には UNIQUE が必要です。クラスター化インデックスは CLUSTER を使用します。サポートされていないモデル化されたインデックスの種類は、通常のインデックスにならずに失敗します。 | 
 | インデックスの所有権 | メタデータの選択にはテーブル スキーマが使用されます。 `specifics.INDEX_SCHEMA` は、テーブルへの接続を許可しながら、独立して修飾されたインデックス スキーマを保持します。 | 
 | テーブル | インデックスは個別の CREATE INDEX 操作です。テーブル/列のコメントは個別の COMMENT ON 操作です。テーブル、インデックス、および LOB テーブルスペースは、IN、INDEX、IN、および LONG IN を使用します。 MySQL スタイルのテーブル COMMENT/AUTO_INCREMENT オプションは発行されません。 | 
 | 一時テーブル | フォローアップ インデックスは、構成されたプレフィックス/サフィックスを含む、SESSION で生成された名前をターゲットとします。 | 
 | 別名 | 共有シノニム オブジェクトは、`specifics.ALIAS_TYPE` (TABLE、SEQUENCE、または MODULE) を保持します。 CREATE および DROP ALIAS は、記録されたターゲットの種類を使用します。種類が見つからない場合、デフォルトは TABLE になります。リモート リンク ターゲットと無効な種類は明らかに失敗します。 | 
 | エイリアスのバージョン境界 | 9.7 より前では、クエリはテーブル エイリアスのみを読み取ります。 9.7+ クエリには、モジュールとシーケンスのエイリアスが含まれます。すべてのブランチは synonymName でフィルタリングされます。 | 
 | 特権 | テーブル/ビュー、列、および特定の関数/プロシージャの許可は、既存の Catalog コレクションに読み込まれます。各コレクションは、オブジェクト数に関係なく、1 つの一括クエリを使用します。システム生成の SYSIBM 付与は除外されます。 | 
 | ID を付与する | 付与者、被付与者、付与オプションおよび `specifics.GRANTEE_TYPE` (U/G/R) は保持されます。生成では、USER/GROUP/ROLE または PUBLIC を明示的に選択します。 PUBLIC 以外の手書きの権限受領者には、推測ではなくタイプが必要です。 | 
 | 役割 | CREATE ROLE および型付きロール メンバーシップ GRANT/REVOKE が登録されます。メンバーシップには ADMIN オプションが維持されます。ロールメンバーシップ SQL リソースの検索が修正されました。 | 
 | Catalog CREATE | 既存の工場は、登録された助成金工場で構成されます。ルーチン権限はオブジェクト作成後に組み込まれます。 XML とクローン作成では、既存のモデルと特定のペイロードが保存されます。 | 
 | MQT | `Schema.mviews` は、SYSCAT.VIEWS からの完全なネイティブ CREATE TABLE 定義、バージョン管理された列、インデックス、コメント、および作成コンテキストを保持します。通常のビューでは MQT は除外されます。 DROP は DROP TABLE を発行します。 MQT の自動置換は拒否されます。 | 
 | 制約メタデータ | 制約とインデックスの依存関係では、一致する名前を想定するのではなく、SYSCAT.CONSTDEP を使用します。インデックスのない情報制約は読み取り可能なままです。異なるテーブル上の同じ名前の PK/一意/CHECK/FK 制約は別々のままです。 | 
 | 制約 DDL | 論理キー リストでは、物理 ASC/DESC 属性が省略されます。バッキング インデックスを強制的に再度作成することはありません。 NOT ENFORCED 一意/主制約には 10.5+ が必要です。バッキングインデックスの名前/オプションは依然として補足的なものです。再作成された制約は、サーバーが選択したバッキング インデックスを受け取ることができます。 | 
 | 行の権限 | Db2 10.1+ は、所有する Schema 上の `db2.rowPermissions.v1` 内の明示的な権限、相関名、条件、有効/有効な状態、コメント、修飾子、および関数パスをキャプチャします。暗黙的な既定の権限は明示的に再作成されません。 | 
 | アクセス制御のアクティブ化 | 行と列のアクティブ化状態が、非アクティブ状態を含めて記録されます。すべての Catalog 権限は、スキーマ間のターゲットを含め、アクティブ化の前に作成されます。 | 
 | 行権限 ALTER | 登録された Schema/Catalog ALTER ファクトリは、ネイティブ オブジェクトの変更と明示的なアクティブ化遷移を使用して権限の削除/再作成を構成します。保持テーブルのアクティブ状態を削除するには、明示的なターゲット状態が必要です。省略しても DEACTIVATE が暗示されることはありません。 | 
 | 列マスク | Schema CREATE/ALTER には、共有マスク オブジェクトが含まれます。ネイティブ式は相関関係と作成コンテキストを保持し、完全な定義が優先され、生成時に 2 番目の CASE END が追加されることはありません。 | 
 | Schema 権限 | Catalog フルロードは、ALTERIN、CREATEIN、および DROPIN を 1 つの一括クエリで `Catalog.schemaPrivileges` にキャプチャします。 Db2 11.5.5+ は、SELECTIN、INSERTIN、UPDATEIN、DELETEIN、EXECUTEIN、および SCHEMAADM/ACCESSCTRL/DATAACCESS/LOAD 権限もキャプチャします。従来のクエリは、これらの新しい列を参照しません。 | 
 | Schema 特権 DDL | Catalog CREATE および ALTER は、ネイティブ型の GRANT/REVOKE ON SCHEMA を使用します。当局はPUBLICとGRANT OPTIONを拒否。新しい権限には、11.5.5+ Dialectが必要です。付与オプションの削減とプリンシパルの種類の変更には、黙って取り消しを拡大したり、古いプリンシパルを承認したままにするのではなく、明示的な取り消し/再認可計画が必要です。 | 
 | シーケンス/インデックス/サーバー権限 | 1 つの一括クエリは、シーケンス ALTER/USAGE、インデックス CONTROL、サーバー PASSTHRU を Catalog の `db2.objectPrivileges.v1` にキャプチャします。オブジェクトの種類、ID、プリンシパル タイプ、元の付与者および付与可能性は、XML およびクローン作成後も存続します。サーバー ID にはスキーマがありません。同じ名前のテーブル、シーケンス、インデックス、サーバーは区別されます。 | 
 | 追加のオブジェクト権限 (11.1+) | 同じ 1 クエリ拡張機能は、テーブル スペース USE、パッケージ CONTROL/BIND/EXECUTE、モジュール EXECUTE、グローバル変数 READ/WRITE、ワークロード USAGE および XSR USAGE も読み取ります。 Direct および Catalog GRANT/REVOKE/ALTER は、それぞれのネイティブ オブジェクト スコープを保持します。 | 
 | グローバル変数 (11.1+) | Schema 変数は 1 つのクエリで `Schema.constants` に読み込まれます。 DEFAULT/CONSTANT 式、型コンポーネント、文字列単位、バイナリ文字データ、コメント、作成コンテキストはネイティブ CREATE VARIABLE をサポートします。 DROP は RESTRICT を使用し、変更された変数には明示的な計画が必要です。 | 
 | 式/ランダムインデックス (11.1+) | インデックス キーは、詳細に ReferenceColumn.statement および RANDOM の順序で生の式を保持します。 INCLUDE 式、関数パス、コメント、圧縮、フリースペース/リバーススキャン/null キーのオプションが再作成されます。サポートされていない特殊な型には、完全なネイティブ定義が必要です。 | 
 | 関数マッピング (11.1+) | 2 つの一括クエリは、順序付けされたユーザー定義のフェデレーション マッピングとその関数/パラメーター オプションを `db2.functionMappings.v1` に読み取ります。特定の関数のマッピングは、表記法が解決された後のネイティブ生成をサポートします。完全な定義には、組み込みの署名とパラメータ オプションが含まれています。 | 
 | 型マッピング (11.1+) | 1 つの一括クエリは、`db2.typeMappings.v1` の順方向/逆方向マッピングとネイティブ タイプの条件を保持します。数値/日付/時刻のマッピング、前方リモート 10 進数範囲およびコメントは、ニックネームの前のネイティブ生成をサポートします。あいまいな条件には完全な定義が必要です。 | 
 | 範囲パーティション (9.1+) | メタデータは、2 つの一括クエリで低/高包含性、引用符で囲まれたキー、SQL 式、および NULL 順序付けを保持します。 CREATE TABLE は、モデル化された明示的な有限 EXCLUSIVE 境界を出力し、パーティションごとのデータ/インデックス/LOB 配置を保持します。 | 
 | 個別/配列型 (11.1+) | `Schema.domains` は、ネイティブ型の種類、強/弱ルール、チェック、null 可能性、ソースおよび配列のメタデータを保持します。ネイティブ CREATE/DROP TYPE および完全定義リプレイは、一般的なドメイン構文を置き換えます。インデックス型の長さが連想配列の基数と間違われることがなくなりました。 | 
 | 行タイプ (11.1+) | `Schema.types` および TypeColumn は、ネイティブのフィールド ID、順序、およびディメンション/単位を保持します。 CREATE TYPE AS ROW および DROP TYPE が登録されています。カーソル/構造化定義はそのまま再生でき、サポートされていない自動再構築は拒否されます。 | 
 | 拡張権限 DDL | Catalog CREATE は、ネイティブ オブジェクトの作成後に付与されます。 Catalog ALTER は、ネイティブの変更の前に削除を取り消し、その後の追加/アップグレードを許可します。シーケンス REVOKE には RESTRICT が含まれます。インデックス CONTROL は GRANT OPTION を拒否します。付与オプションの削減には、明示的な取り消し/再付与計画が必要です。 | 
 | データベース当局 | 1 つのクエリは、サポートされている SYSCAT.DBAUTH 列を `Catalog.userPrivileges` に読み取ります。個別のレガシー/9.1/9.7/10.1 クエリ リソースは、古いカタログの互換性を保持します。データベースレベルの権限には、サポートされているバージョン境界での DBADM、SECADM、ACCESSCTRL、DATAACCESS、SQLADM、WLMADM、EXPLAIN、および CREATE_SECURE_OBJECT が含まれます。 | 
 | データベース権限 DDL | ネイティブ GRANT/REVOKE ON DATABASE はプリンシパル タイプを保持します。 9.7+ の DBADM は、明示的に WITHOUT DATAACCESS WITHOUT ACCESSCTRL を使用します。個別に取得された権限は個別に再生されます。 PUBLIC の制限、サポートされていない ADMIN/GRANT OPTION および 9.7 間での DBADM 表現の変更は明らかに失敗します。 | 

パブリック メソッドのシグネチャ、依存関係のバージョン、モジュールの依存関係は変更されませんでした。共有マスク モデルは、既存のターゲット スキーマ/テーブル/列と有効なプロパティを比較してシリアル化するため、XML および diff 操作でマスク セマンティクスが失われることはありません。新しい属性は、オプションの既存の Schema プロパティです。古い XML は引き続き読み取り可能であり、既定では true が有効になります。参照セッターは、所有するテーブル内の列の名前を変更するのではなく、他の ID コンポーネントを保持し、再ターゲットする前に参照を切り離します。

共有 `UserPrivilegeCollection.addAll` メソッドは、個別の追加と同様に、個別の許可レコードを保存するようになりました。以前は、Catalog のクローン作成中の一括追加では、権限/被付与者の名前が一致した場合に、異なる付与者または補足プリンシパル ID を持つ付与が破棄されました。この修正にはデータベース固有の条件はなく、既存の XML モデルと親の所有権が保持されます。一括追加破棄許可レコードに依存していた呼び出し元は、提供されたすべてのレコードを受け取るようになります。 Db2 SQL の生成では、有効な許可が明示的に重複排除されます。

追加的な `Db2_1155` Dialectは 11.5 の動作を継承します。 12.1 がそれを継承するようになりました。リゾルバー入力 11.5.0 から 11.5.4 (および不明なリビジョン) は依然として 11.5 を選択しますが、11.5.5+ は 11.5.5 を選択します。既存のDialectタイプは、継承を通じて互換性を維持します。 `Db2CatalogReader.getSchemaPrivilegeReader()` はオプションの直接アクセスを提供します。通常の完全なカタログのロードには追加の構成は必要ありません。 Schema 権限は、付与者と被付与者のタイプの詳細を含め、既存の XML モデルを再利用します。新しい XML 形式やモジュールの依存関係は必要ありません。追加の `Db2_910` Dialectも同様に、9.1 から 9.4 を古い基本Dialectと区別します。 9.5はそれを継承しています。既存の 9.5+ 解像度はそのまま残ります。

明示的なスキーマ REVOKE は、Db2 の全付与者のセマンティクスに従います。付与者名は検査のために保持され、再生中に偽装されることはありません。 Catalog ALTER は、付与の追加/削除と GRANT OPTION の増加をサポートします。権限を取り消すと依存オブジェクトや他の付与者からの付与に影響を与える可能性があるため、削減には別途レビュー済みの REVOKE/regrant プランが必要です。ロールに付与された権限は、実行時に Db2 の間接 PUBLIC 制限も満たさなければなりません。

無効または不完全な DDL が修正された場合、生成された SQL と操作カウントが意図的に変更されます。呼び出し元は、最初のエントリだけを取得するのではなく、インデックスやコメントを含む完全な操作リストを実行する必要があります。

権限は Db2 の列ごとに付与できますが、列ごとに個別に取り消すことはできません。列 REVOKE は対処可能なエラーで失敗します。リクエストをテーブル全体の取り消しに拡大することはありません。意図した操作である場合は、テーブル スコープで明示的に取り消し、保持された列を再付与します。ルーチン REVOKE は RESTRICT を使用します。元の付与者チェーンはメタデータであり、偽装コマンドではありません。リプレイは実行ユーザーの権限で実行されます。

## データベース当局 {#database-authorities}

Catalog の完全なロードには、`getUserPrivilegeReader()` が自動的に含まれます。データベース権限は、プリンシパルの種類を保持する `specifics.GRANTEE_TYPE` とともに、ユーザー、グループ、およびロールの既存の `UserPrivilege` オブジェクトを使用します。これはデータベースのローカル権限のスナップショットであり、OS ユーザーやインスタンス レベルの SYSADM/SYSCTRL/SYSMAINT 権限のリストではありません。

基本クエリは、BINDADD、CONNECT、CREATETAB、DBADM、CREATE_NOT_FENCED_ROUTINE、IMPLICIT_SCHEMA、および LOAD を読み取ります。 9.1+ クエリは、さらに CREATE_EXTERNAL_ROUTINE、QUIESCE_CONNECT、および SECADM を読み取ります。 9.7+ クエリは、ACCESSCTRL、DATAACCESS、SQLADM、WLMADM、および EXPLAIN を追加します。 10.1+はCREATE_SECURE_OBJECTを追加します。予約済みの LIBRARYADMAUTH は、実行可能権限として扱われません。古い基本プロファイルは、意図的に、新しいプロファイルのカタログ列を読み取りません。

Catalog CREATE は、ロールの作成後に効果的なデータベース許可を発行します。 Catalog ALTER は、プリンシパルのタイプ、名前、および権限を比較し、重複したネイティブ許可を再実行せずに検査用に複数の許可者を保存します。同じ名前の USER プリンシパルと GROUP プリンシパルは別個のままです。付与者のみの変更は付与者になりすますことはありません。削除には、Db2 の全付与者 REVOKE セマンティクスが使用されます。 DBADM はその依存する権限よりも先に取り消され、CREATE_NOT_FENCED_ROUTINE は CREATE_EXTERNAL_ROUTINE よりも先に取り消されます。依存関係がわかっている場合、保持された DBADM によって暗示される権限 (または保持された非フェンス権限によって暗示される外部ルーチン権限) の削除は拒否されます。 SECADM を保持する USER を保持する要件を含め、より広範なロール/グループの継承と現在の承認がサーバーによってチェックされます。 9.7 より前の SECADM は、USER プリンシパルでのみサポートされます。

この実装では、データベース権限には ADMIN/GRANT OPTION がありません。これらのフラグは黙って無視されるのではなく、拒否されます。 PUBLIC は、DBADM、SECADM、ACCESSCTRL、DATAACCESS、CREATE_SECURE_OBJECT を受信できません。ロールの付与には 9.5+ が必要です。間接 PUBLIC 制限は実行時チェックのままです。

DBADM のデフォルトは、Db2 リリース間で変更されました。 9.7 から 11.5 では、ベア DBADM 許可により、デフォルトで DATAACCESS および ACCESSCTRL も許可されます。 12.1 ではそうではありません。 9.7+ ターゲットの場合、生成された SQL は常に両方に WITHOUT を指定し、個別にキャプチャされた DATAACCESS/ACCESSCTRL 許可を再実行します。これによって、宛先データベースにすでに保持されている追加の権限が取り消されることはありません。

メタデータは、`specifics.DBADM_MODEL` を LEGACY (9.7 より前) または SEPARATE (9.7+) として記録します。その境界を越えてキャプチャされた DBADM を許可するには、明示的な決定が必要です。必要に応じて、目的のターゲット DBADM_MODEL とモデル DATAACCESS および ACCESSCTRL を個別の許可として選択します。 ALTER プラン内でのこのソース モデル マーカーの変更は、ターゲット カタログが再読み込みされ、権限の変更が明示されるまで拒否されます。このマーカーのない手動で作成された DBADM は、9.7+ の明示的な最小スコープを持つ、ターゲット バージョンのネイティブ DBADM セマンティクスを使用します。日常的な権限継承における特別なビルド/レジストリのバリエーションは推論されません。

## シーケンスとインデックスの権限 {#sequence-and-index-privileges}

通常の完全な Catalog リーダーおよび Catalog CREATE/ALTER には、既存の Db2 LUW Dialectファミリーに対するこれらの許可が自動的に含まれます。このクエリでは、長年使用されている SYSCAT.SEQUENCEAUTH 列と SYSCAT.INDEXAUTH 列が使用されます。 SQL 生成では、新しいバージョンのカタログ列や外部接続は必要ありません。

```java
var snapshot = Db2ObjectPrivileges.get(catalog);
// Optional: replace these grants explicitly before generating Catalog SQL.
Db2ObjectPrivileges.set(catalog, snapshot.grants());
```

既存の共有 ObjectPrivilege モデルには、オブジェクトの種類の ID がありません。同じ名前のテーブル/シーケンス/インデックス許可を混在させると、比較中に衝突が発生します。型付き Catalog 拡張機能は、PostgreSQL で使用されるベンダー オブジェクト アプローチに従い、通常のテーブル許可を `Catalog.objectPrivileges` に保持します。そのパブリック `Grant` レコードは、オブジェクトの種類、アクション、プリンシパル タイプ、名前、および明示的な付与可能性を検証します。不正な形式または不明なペイロード フィールドは明らかに失敗します。共有モデル、依存関係、または既存の XML 形式の変更は必要ありません。

オプションの直接アクセスは、`Db2CatalogReader.getExtendedObjectPrivilegeReader()` から利用できます。 `getAllFull` の結果には `specifics.OBJECT_TYPE` および `GRANTEE_TYPE` が含まれます。 `Db2ObjectPrivileges.fromModel` で変換するか、`loadFull(connection, catalog)` を使用して拡張機能を設定します。これらを通常の table-grant コレクションにマージしないでください。直接 GRANT/REVOKE ファクトリーも、これらのタグ付けされた結果を認識します。

同じ有効な権限に対する複数の付与者がスナップショット内で利用可能なままになります。リプレイは、実行ユーザーの権限の下で、ソース許可が付与されている場合、GRANT OPTION を保持する 1 つの有効な許可を発行します。 Diff はそれらの有効な権限を比較します。付与者のみの変更では、別の付与者になりすましたり、破壊的な取り消しを発行したりすることはありません。削除すると、Db2 の全付与者の動作を使用して、型指定された特権全体が取り消されます。これらの操作では、PUBLIC、ロール、グループ、または管理権限を通じて継承された権限は削除されません。

制約に基づくインデックスは、テーブルの再作成中にサーバーが生成した新しい名前を受け取ることができます。 Catalog CREATE にそのようなテーブルとそのバッキング インデックスにキャプチャされた許可が含まれている場合、生成は明示的な物理インデックス プランニング エラーで失敗します。許可専用の Catalog は、呼び出し元が実際のターゲット ID を解決した後に許可を再実行できます。任意のテーブル/インデックスの再構築には、依然として依存関係と許可の再適用計画が必要です。この拡張機能はそれを推論しません。

## Db2 行および列のアクセス制御 {#db2-row-and-column-access-control}

通常の Catalog/Schema リーダーおよび CREATE/ALTER ファクトリには、Db2 LUW 10.1 以降のこれらのオブジェクトが自動的に含まれます。高度な呼び出し元は、別の SQL 実行 API を導入せずに、型指定されたスナップショットを検査または作成できます。

```java
var security = Db2RowPermissions.get(schema);
var permissions = security.permissions();
var tables = security.tables();
var ddl = Db2RowPermissions.createSql(schema);
var changes = Db2RowPermissions.diff(originalSchema, targetSchema);
```

`Db2RowPermissions.set(schema, permissions, tables)` は、スコープ、ID、必要なフラグ、重複 ID を検証します。 XML、クローン作成、および Schema 比較では、バージョン管理されたペイロードが保存されます。取得された無効な権限は再作成できません。メタデータは引き続き検査可能です。スキーマの名前変更では、保存されているセキュリティ オブジェクトがサイレントに再割り当てされることはありません。選択したスキーマごとに 2 つの一括クエリが、テーブルや権限の数に関係なく、権限とテーブルのアクティブ化をキャプチャします。アクティブ化状態と同じスキーマ権限は、選択したテーブル セットに従います。クロススキーマ権限ターゲットは、明示的に修飾された ID を保持します。

カタログ式テキストに非修飾参照が含まれているため、作成には記録された `CURRENT SCHEMA` および関数 `PATH` が必要になる場合があります。生成された操作リストには、明示的な SET ステートメントが含まれます。リスト全体を専用接続で実行します。これらのセッション設定は自動的には復元されません。パスは、任意の SQL として挿入されるのではなく、識別子リストとして解析されて引用符で囲まれます。許可条件と完全なネイティブ定義は信頼できるソース SQL のままです。列マスクと MQT は、同じ作成コンテキスト処理を使用します。

Schema/Catalog ALTER は、ネイティブ オブジェクトが変更される前に、削除または置換されたアクセス許可を削除し、変更されたアクセス許可を再作成し、明示的なアクティブ化の変更を適用します。アクティブなテーブルの権限を置き換えると、アクセスが一時的に拒否される場合があります。プランナはトランザクション/ロールバック保証をアサートしたり、RCAC をバイパスしたりしません。実行には適切な SECADM 権限が必要です。ソース所有者の偽装、テーブル データの移行、MQT の更新、依存オブジェクトの自動削除は行いません。 MQT の変更については、レビュー済みの DROP/CREATE 計画を明示的に調整します。

## 追加のオブジェクト権限 (Db2 LUW 11.1+) {#additional-object-privileges-db2-luw-111}

既存の `Db2ObjectPrivileges` API には、さらに 6 つの Kind 値が追加されました。スナップショット フィールドや既存の列挙値は変更されません。 11.1 より前のリーダーは元のクエリを使用します。 11.1+ クエリには、1 つの SELECT に UNION/結合を持つ 9 つのスコープすべてが含まれています。直接タグ付けされた GRANT/REVOKE および Catalog CREATE/ALTER には同じ検証が適用されます。古いDialectでの 6 つの新しいスコープの生成は明示的に失敗します。これは保守的な範囲の境界であり、機能の導入日について主張するものではありません。既存のペイロードは引き続き読み取り可能です。コンシューマは、これらのスコープを含むスナップショットを読み取る前に、新しい列挙値を理解する必要があります。古いバイナリはそれらの新しい値を解析できません。

 | 種類 | アクション | アイデンティティ | GRANT OPTION | 
| --- | --- | --- | --- |
 | TABLESPACE | USE | 資格なし。スキーマはnullである必要があります | はい。ネイティブ構文は USE OF TABLESPACE です | 
 | PACKAGE | CONTROL, BIND, EXECUTE | Schema + 名前 | BIND/EXECUTEのみ | 
 | MODULE | EXECUTE | Schema + 名前 | はい | 
 | VARIABLE | READ, WRITE | Schema + 名前 | はい | 
 | WORKLOAD | USAGE | 資格なし。スキーマはnullである必要があります | No | 
 | XSROBJECT | USAGE | Schema + 名前、OBJECTID 結合によって解決されます | No | 

スコープ間で同じ名前のオブジェクトは、XML/クローン作成を通じて区別されます。複数の付与者は、再生/差分が有効な権限を使用している間、検査メタデータを維持します。付与オプションの削減には、依然として明示的な取り消し/再付与計画が必要です。変数取り消しには、依存オブジェクトの無効化を防ぐための RESTRICT が含まれます。他の新しいスコープは、サポートされていない句を追加せずに、ネイティブの REVOKE 構文を使用します。 Schema フィルターは、サーバーと同様に、修飾されていないテーブル スペース/ワークロードを除外します。システム SYSIBM の許可は、既存のリーダーと一貫して除外されます。

モジュールメンバーは、モジュール EXECUTE 許可によって再作成されません。パッケージ バインド/バージョン 成果物、ワークロード定義、および XSR 登録もこの変更の対象外です。これらのオブジェクトは、許可が適用される前に存在する必要があります。モジュール変数は、カタログ ID によって VARIABLE 権限から除外され、モジュール レベルのアクセスによって管理されたままになります。既存のテーブル/列/ルーチンの付与は、共有 Catalog 権限コレクションを引き続き使用します。

## グローバル変数 (Db2 LUW 11.1+) {#global-variables-db2-luw-111}

登録された ConstantReader は、1 つのセット クエリで SYSCAT.VARIABLES からユーザー所有の非モジュール変数を読み取ります。データベース管理変数と SYSIBM オブジェクトは除外されます。 `Schema.constants` は、既存の共有名前付きオブジェクト コレクションです。Db2 エントリには、`specifics.DB2_OBJECT_TYPE=VARIABLE`、そのタイプ、スコープ、読み取り専用フラグが詳細に含まれ、その生のデフォルト式が `statement` に含まれます。これは、変更可能なセッション変数も表します。すべてのエントリが SQL CONSTANT 句を使用して作成されるという意味ではありません。

CREATE ファクトリは、サポートされる組み込みタイプに共有 Db2 タイプ ジェネレーターを使用し、READONLY に従って DEFAULT または CONSTANT を出力します。文字列単位の長さ、FOR BIT DATA 文字タイプ、10 進数の精度/位取り、コメント、および修飾子/関数のパスが保持されます。必要なディメンションが欠落している場合、または無効なフラグがある場合は、明示的に失敗します。文字列単位のないあいまいな Unicode/グラフィックの長さにも完全な定義が必要です。代わりに、`definition` には完全なネイティブ CREATE ステートメントを含めることができます。これは優先され、重複するタイプまたは式コンポーネントを必要としません。現在、ユーザー/モジュール タイプ、カーソル、VECTOR タイプ、およびサポートされていないスコープには、この完全な定義パスが必要です。このリーダーは式を評価したり、変数の現在のセッション値を読み取ったりすることはありません。

Schema CREATE は、変数をタイプとルーチンの後、テーブル/ビューの前に配置します。 Catalog 変数は、オブジェクトの作成後に付与されます。 SQL テキストは、任意の依存関係を推測するために解析されません。相互に依存するルーチン/変数、スキーマ間参照、および後で作成されるオブジェクトを呼び出すデフォルトには、明示的な順序付けされた計画が必要です。ターゲット データベースの照合順序/コード ページの互換性をチェックする必要があります。この変更によってデータベースの照合設定は変更されません。

DROP は DROP VARIABLE ... RESTRICT を出力します。変更された変数定義は自動 ALTER によって拒否されます。呼び出し元は、再作成と現在のセッション値を調整する必要があります。以前のリーダーは以前の動作を保持しており、グローバル変数を検出しません。ネイティブ変数の生成は、11.1 で意図的にゲートされます。

## 式と物理インデックスのメタデータ (Db2 LUW 11.1+) {#expression-and-physical-index-metadata-db2-luw-111}

11.1+ リーダーは、既存のセット クエリで INDEXCOLUSE.TEXT/VIRTUAL を投影します。 `ReferenceColumn.statement` は、SQL テキストをトリミングせずに 1 つの式を保存します。ローカル カタログの列名は補足的なもののままです。 `specifics.DB2_COLORDER=R` レコード RANDOM は、共有 Asc/Desc 列挙型では表現できません。ランダムなキーを順序付けされたキーに意図的に変更する場合は、このマーカーをクリアまたは変更します。 INCLUDE 式は、一意のキー式とは別に発行されます。関数パスは、式インデックスの作成前に発行されます。他のネイティブ式本体と同様に、呼び出し元は、キャプチャされた関数パスによって解決されない非修飾参照に対して、意図したスキーマ コンテキストを提供する必要があります。

PCTFREE/MINPCTUSED、逆スキャン、圧縮、除外された null キーおよびインデックス コメントが CREATE に参加するようになりました。無効な数値範囲とカタログ フラグは明示的に失敗します。以前のリーダーは、TEXT/VIRTUAL なしで元のクエリを保持します。統計ビューのキーと特殊な XML/テキスト/その他のネイティブ インデックス タイプには、権限のある `Index.definition` が必要です。それらは、黙って通常の B ツリー インデックスになることはなくなりました。完全な定義は、補足キー/オプションよりも優先されます。既存のベクター固有のファクトリは、サポートされているバージョンで引き続き使用されます。パーティション/ストレージ拡張機能と完全な特殊インデックス メタデータは依然として別個の作業です。完全な定義を指定しても、DDL は検出されません。

## フェデレーション ラッパーとサーバー {#federation-wrappers-and-servers}

Db2 LUW Catalog のフル ロードでは、オプションのないオブジェクトを含む 3 つの一括カタログ クエリでラッパー、サーバー、カテゴリのデフォルトを読み取るようになりました。リーダーは、新しいバージョン境界のないベースライン カタログ列を使用します。歴史的バージョンの実行は未検証のままです。 `Db2CatalogReader.federation().read(connection)` は、同じ型のスナップショットを直接返します。

`Db2Federation.get(catalog)` は、不変の `Wrapper`、`Server`、および `Defaults` レコードを公開します。 `Db2Federation.set(catalog, wrappers, servers, defaults)` は、バージョン管理されたスナップショットを `db2.federation.v1` に保存し、Schema XML およびクローン作成を通じて保存します。 Catalog CREATE は、スキーマの前にラッパー、カテゴリ オプション、およびサーバーを生成します。 Catalog ALTER は、オプション ADD/SET/DROP、サーバー バージョンの変更とコメントをサポートします。派生サーバー オプション DATE_COMPAT、NUMBER_COMPAT、SAME_DECFLT_ROUNDING、および VARCHAR2_COMPAT は個別に保持され、構成可能なオプションとして出力されることはありません。

既知の定義済みラッパーは、Db2 のデフォルト ライブラリを使用します。カスタム ラッパーはカタログ ライブラリを保持するため、ターゲット プラットフォームでその可用性を確認する必要があります。オプションの完全な CREATE 定義は、モデル化されたコンポーネントよりも優先されます。権限のある定義とともに埋め込みオプション/バージョンを変更するには、明示的なネイティブ プランが必要です。定義は信頼できる実行可能入力であり、識別子や資格情報を置き換えるために書き換えられることはありません。

Db2 ファミリ サーバーの作成には、12.1+ での明示的な SSO_AUTH='Y' を除き、意図した認可戦略を含む明示的な完全な定義が必要です。以前の SSO 構成では、完全な定義を使用できます。 Catalog メタデータはパスワードを回復しません。ユーザー マッピングは、11.1+ で個別に読み取られます。 CREATE SERVER はリモート ソースに接続できます。この作業中にフェデレーション SQL は実行されませんでした。

DROP は依存マッピングやニックネームも削除できるため、ラッパー/サーバーの自動削除または置換は拒否されます。ライブラリ、ラッパーの関連付け、サーバー タイプの変更には、明示的な再作成計画が必要です。 TYPE のないカテゴリのデフォルトは保持されますが、明示的なネイティブ プランがなければ再生できません。変更されていないスナップショットでは、依然として空の ALTER が生成されます。

### フェデレーションサーバーの権限 {#federation-server-privileges}

`Db2ObjectPrivileges.Kind.SERVER` は、既存のシーケンス/インデックス スナップショット フィールドを変更せずに、PASSTHRU 許可を追加します。データベース全体のサーバー ID には null スキーマを使用します。次に例を示します。

```java
new Db2ObjectPrivileges.Grant(Db2ObjectPrivileges.Kind.SERVER, null, "REMOTE",
    "PASSTHRU", null, Db2ObjectPrivileges.GranteeType.USER, "APPUSER", false);
```

既存の拡張特権リーダーには、1 つの一括クエリに SYSCAT.PASSTHRUAUTH が含まれています。サーバーごとに追加のクエリは実行されません。明示的スキーマ フィルターでは、サーバーにはスキーマがないため、サーバーが除外されます。 object-name フィルターは引き続き適用されます。 Catalog CREATE/ALTER は、サーバー作成後に PASSTHRU を付与します。許可を削除すると、サーバーをドロップせずに REVOKE が生成されます。直接タグ付けされた ObjectPrivilege GRANT/REVOKE は同じネイティブ構文を使用します。 USER/GROUP/ROLE/PUBLIC は異なります。複数の元の付与者は保持されますが、有効な付与ごとに 1 回再実行されます。 WITH GRANT OPTION およびスキーマ修飾されたサーバー ID は拒否されます。

この変更は、リゾルバー バージョンを追加するのではなく、カタログ列と PASSTHRU 構文を使用して、Db2 LUW の既存のDialect継承に適用されます。リゾルバーのルーティングと既存のシーケンス/インデックスの動作は変更されません。履歴カタログの実行とサーバー権限の再生には、引き続きライブ検証が必要です。新しい列挙メンバーを持たない古いクライアントは、SERVER を含むスナップショットを読み取ることができません。パススルー セッションまたはリモート SQL は、リーダーまたは単体テストによって開かれません。ニックネームの再構築については以下で説明します。任意の列オプションと非リレーショナル定義には、明示的な完全な定義が必要です。

### ユーザーマッピング (Db2 LUW 11.1 以降) {#user-mappings-db2-luw-111-and-later}

完全な Catalog ロードでは、表示されているすべてのマッピングに対して 1 つの追加クエリで SYSCAT.USEROPTIONS をキャプチャします。 `Db2CatalogReader.userMappings().read(connection)` は、型指定されたスナップショットを直接返します。 `Db2UserMappings.get(catalog)` および `Db2UserMappings.set(catalog, mappings)` は、別の `db2.userMappings.v1` 拡張機能を使用し、既存のフェデレーション スナップショット API/format を維持します。 USER および PUBLIC の ID、サーバー名、オプション、および使用不可オプション マーカーは、XML とクローン作成後も存続します。古いDialectは以前の読み込み動作を保持します。新しいリーダー/ジェネレーターは、11.1 より前の空でないユーザー マッピング プランを拒否します。これは、マッピングの導入バージョンではなく、保守的なカバレッジ境界です。

カタログには、暗号化された REMOTE_PASSWORD が保存されます。クエリはこのオプションに対して NULL を投影しますが、リーダーはその値をフェッチしません。代わりに、`unavailableOptions = ["REMOTE_PASSWORD"]` を記録します。 Catalog CREATE は、意図した値が明示的に指定されるか、完全な CREATE 定義が提供されるまで、そのようなスナップショットを拒否します。たとえば、スナップショットを読み取った後は次のようになります。

```java
var mappings = Db2UserMappings.get(catalog).mappings().stream()
    .map(mapping -> mapping.withOption("REMOTE_PASSWORD", intendedPassword))
    .toList();
Db2UserMappings.set(catalog, mappings);
```

各マッピングの意図された資格情報が異なる場合は、個別に解決します。指定されたオプション値は XML に保持され、SQL 文字列リテラルとして出力されます。これらは、秘密の参照や暗号化された資格情報ストアではありません。オプションの `definition` は、信頼できる完全な実行可能ファイル CREATE SQL であり、補足オプションより優先されます。自動 ALTER を通じてその定義またはその補足オプションを変更するには、明示的なネイティブ プランが必要です。

Catalog CREATE は、ラッパー/サーバー、ユーザー マッピング、次にスキーマ/ニックネームを順序付けします。 Catalog ALTER は、ADD/SET/DROP オプション、明示的なパスワード置換、および DROP USER MAPPING をサポートします。削除されたマッピングはフェデレーションの変更に先立ち、新しいマッピングまたは変更されたマッピングはニックネームの作成に先立ちます。 PUBLIC と個々のマッピングを切り替えると、置換を作成する前に古いマッピングが削除されます。 PUBLIC と個々のマッピングはサーバー上で共存できません。モデル化された PUBLIC マッピングも、FED_PROXY_USER サーバー オプションと競合します。権威サーバー定義内の SQL は、プロキシ構成を検出するために解析されません。

変更されずに使用できないパスワードは、通常のオプション変更中に保持されます。カタログ パスワード マーカーを解決すると、ADD ではなく SET が生成されます。パスワードの削除、既知のオプションの読み取り不可能なマーカーへの置き換え、不正な形式のオプション、および無効なカタログ プリンシパル タイプは、明示的に失敗します。 2 つの読み取り不可能なパスワードを比較することはできないため、これらのスナップショットからはパスワードのドリフト/ローテーションを検出できず、リバース ALTER は読み取り不可能な元のパスワードを復元できません。

外部のユーザー マッピング リポジトリ/プラグインは検査されません。接続された認証 ID に表示されるカタログ行のみがキャプチャされます。 DDL のマッピングはなく、リモート認証またはパススルー セッションは単体テストによって実行されます。ライブ 11.1/11.5/12.1 マッピングの往復は未検証のままです。

### ニックネーム（Db2 LUW 11.1以降） {#nicknames-db2-luw-111-and-later}

フル テーブル/Schema ロードには、共有 `Table` として SYSCAT.TABLES タイプ N が含まれるため、列、コメント、テーブル/列の許可、および Schema XML は既存のモデルを再利用します。 `Db2Nickname.get(table)` は、サーバー ID、リモート スキーマ/テーブル、ラッパー タイプ、キャッシュ、および不変テーブル/列オプション マップを `db2.nickname.v1` で公開します。 `Db2Nickname.isNickname(table)` は、これらのリモート オブジェクトをローカル テーブルから区別します。データ操作用にテーブルを選択するアプリケーションでは、この区別を考慮する必要があります。メタデータ読み取りでは、ローカル カタログのみがクエリされ、リモート データはクエリされません。

11.1+ テーブル クエリは、ニックネーム/サーバー/ラッパー カタログを結合します。テーブルと列のオプションは両方とも、要求されたニックネーム セットに対する 1 つの追加の UNION クエリとともにフェッチされます。スキーマ全体の 20 個のオブジェクトが依然として 1 つのクエリを使用しています。 11.1 より前のリーダーは以前のテーブル クエリを保持し、ニックネームを検出しません。これは保守的な適用範囲の境界であり、ニックネームやこれらの機能が 11.1 で導入されたという主張ではありません。 DialectResolver ルーティングは変更されません。

テーブル オプションや情報制約のないリレーショナル ラッパーの場合、CREATE は引用符で囲まれた CREATE NICKNAME FOR server.schema.table (または server.table) を出力し、ローカル列名、モデル化された列タイプ、およびキャッシュを復元します。ソースリモート列は、その ID と順序メンバーシップを保持する必要があります。生成されたローカル スペルが明確であるリモート列名のみが処理されます。つまり、最大 30 文字の通常の大文字名です。 LOCAL NAME の変更では、列名の交換を含め、最終的な名前の前に一時的な衝突のない名前が使用されます。 REMOTE_COLUMN_NAME は、SET へのオプションではなく、マッピング メタデータとして扱われます。コメントは次のとおりです。リモートインデックス仕様は検査メタデータのままであり、物理的な CREATE INDEX ステートメントとして出力されることはありません。

特殊/生成されたリモート名、ユーザー定義タイプ、情報制約、その他のニックネーム/列オプション、非リレーショナル ラッパー、および不完全なカタログ メタデータには、実行可能ステートメントの完全な順序付きリストである `Table.definition` が必要です。これには、CREATE NICKNAME および後続のネイティブ ALTER を含めることができます。

```java
table.getDefinition().add("CREATE NICKNAME ...");
table.getDefinition().add("ALTER NICKNAME ...");
```

その定義には権威があります。埋め込み列/オプション/インデックス仕様は、必須の重複ではなく、補足的なメタデータです。ステートメントは信頼できる入力であり、書き換えられません。ネイティブ DROP は DROP NICKNAME を使用します。変更されたニックネームは、ALTER TABLE または暗黙的な置換ではなく、Table/Schema/Catalog ALTER によって拒否されます。依存関係とリモートの名前付けを考慮した明示的なネイティブ プランを提供します。通常のテーブルは既存の動作を保持します。 CREATE NICKNAME はリモート データ ソースにアクセスできます。この検証ではニックネーム DDL は実行されませんでした。実際の 11.1/11.5/12.1 フェデレーションの往復は未検証のままです。

## 検証 {#verification}

```powershell
.\gradlew.bat :sqlapp-core-db2:test
.\gradlew.bat :sqlapp-core:test
.\gradlew.bat :sqlapp-core-dialect-test:compileDockerTestJava
.\gradlew.bat :sqlapp-command:test --tests "*GenerateHtmlDocsCommandTest" --tests "*MigrationSchemaDriftAssessorTest"
.\gradlew.bat :sqlapp-core-mysql:test --tests "*MySqlPrivilegeMetadataTest"
.\gradlew.bat :sqlapp-core-saphana:test --tests "*SapHanaSystemPrivilegeMetadataTest"
```

データベース権限サポート後の現在のローカル検証: コア 1,219 テスト、Db2 101 テスト、MySQL 特権メタデータ 13 テスト、SAP HANA システム特権メタデータ 2 テスト、および選択されたコマンド テスト 10 テストは、Java 21 に合格しました。その段階で、Docker テストのコンパイルと選択された Firebird 特権テストは、無関係の Firebird コンパイル エラーによってブロックされました。`FirebirdFunctionReader` は `NamedArgument.isNullable()` が不足しており、`Firebird30CreateFunctionFactory` は `FunctionReturning.isNotNull()` が不足しています。これらのソースはこの作業によって変更されませんでした。フェデレーション サポート後、`:sqlapp-core-db2:test` は 113 テスト (12 フェデレーション テストを含む) に合格し、`:sqlapp-core-dialect-test:compileDockerTestJava` は現在のワークスペース内のすべてのタスクを最新にして成功しました。以前の Firebird コンパイル ブロッカーはそのワークスペースには存在しなくなりました。これらのフェデレーションの変更により、Firebird ソースは変更されませんでした。 Docker/データベースのテストとフェデレーション DDL は実行されませんでした。生成された出力は手動で編集されていません。

PASSTHRU のサポート後、重点的なオブジェクト権限/モデル/リーダー/SQL テストに合格し、続いて `:sqlapp-core-db2:test` (116 テスト、失敗なし)、および Java 21 上の `:sqlapp-core-dialect-test:compileDockerTestJava` に合格しました。 3 つの新しいテストは、サーバー スナップショット/XML ID、1 つのクエリでの 20 サーバー許可、および Catalog CREATE/ALTER の順序付けと失効をカバーします。既存の直接 GRANT/REVOKE テストは、SERVER もカバーしています。 `git diff --check -- sqlapp-core-db2`は合格しました。外部データベースまたは Docker テストの実行は実行されませんでした。

ニックネームのサポート後、7 つの重点的な `*Db2Nickname*` テストが合格し、続いて `:sqlapp-core-db2:test` (123 テスト、失敗なし)、Java 21 の `:sqlapp-core-dialect-test:compileDockerTestJava` が合格しました。新しいテストは、11.1 カタログ境界、固定クエリ メタデータの読み込み、XML/クローン作成、名前の交換、ネイティブ CREATE/DROP、Schema/Catalog 構成、コメント、無視される物理インデックス DDL、およびサポートされていないマッピングまたは不正な形式のマッピングの明示的な拒否をカバーします。ライブ フェデレーション データベースまたはリモート データ ソースにはアクセスされませんでした。

ユーザー マッピングのサポート後、10 件の重点的な `*Db2UserMapping*` テストに合格し、続いて `:sqlapp-core-db2:test` (133 テスト、失敗なし)、および Java 21 の `:sqlapp-core-dialect-test:compileDockerTestJava` に合格しました。対象範囲には、1 つのクエリでの 20 マッピング、暗号化されたパスワード値の抑制、XML/クローン作成、PUBLIC 検証、失敗の伝播、資格情報の解決、リバース オプション ALTER、完全定義ガード、DROP の順序付け、サーバー/マッピング/ニックネームの構成が含まれます。 Docker/データベースのテストは実行されず、生成されたファイルは手動で編集されませんでした。

オブジェクト権限/グローバル変数/インデックスを組み合わせたバッチにより、15 に焦点を当てたテストが追加されます。最終的な Java 21 検証は、`:sqlapp-core-db2:test` (148 テスト、失敗なし)、`:sqlapp-core-dialect-test:compileDockerTestJava`、および選択されたコマンド テスト (`*GenerateHtmlDocsCommandTest`、`*MigrationSchemaDriftAssessorTest`: 10 テスト) に合格しました。クエリ数のケースでは、オブジェクトごとの SELECT を使用しない、120 の新しいスコープの許可、20 変数、および 20 の式インデックスがカバーされます。 XML/クローン作成、引用符で囲まれたアイデンティティ、バージョン境界、ネイティブ構文、付与可能性、文字列/バイナリ/10 進数タイプ、式キー、物理インデックス オプション、および完全定義フォールバックがカバーされています。外部データベースや Docker テストは実行されませんでした。生成された出力は手動で編集されていませんでした。依存関係/バージョンまたは共有コア API の変更はありません。

Java 21 は必須です。単体テストでは、XML/クローン保持、完全定義の優先順位、ネイティブ/PLSQL パス、オーバーロード DROP ID、戻り列解析、バージョン ルーティング、INCLUDE 検証、個別のインデックス/コメント、型付き付与、Catalog CREATE 統合、および 20 個のテーブルに対する固定 1 クエリ テーブル権限読み取りをカバーします。 Schema 付与テストは、1 つのクエリ内の 20 スキーマ、レガシー/11.5.5 カタログ境界、不正なフラグ、リゾルバー選択、XML/クローン作成、ネイティブ Catalog CREATE/ALTER、権限制限、および付与オプションの移行をカバーします。拡張付与テストは、1 つのクエリによる 20 シーケンスと 20 インデックス、同名スコープ分離、複数の付与者、不正な形式のスナップショット、引用符で囲まれた識別子、ネイティブ作成順序、順方向/逆方向 Catalog ALTER、および不安定なバッキング インデックス ID の拒否をカバーします。データベース権限テストでは、20 プリンシパル、バージョン管理されたカタログ列、不正なフラグ、9.1 解決、SECADM プリンシパル制限、9.7/11.5/12.1 DBADM デフォルト、境界を越えた拒否、複数の付与者、同じ名前の USER/GROUP の違い、ネイティブの取り消し順序、およびXML/クローン。共有コレクションには、一括追加、所有権、クローン、および XML テストに焦点が当てられています。

`Db2MetadataReaderTest` (12.1.5) および `Db2_1150MetadataReaderTest` (11.5) も `Db2RecreationAssertions` を呼び出します。専用コンテナー スキーマの読み取り、ビュー列とスカラー戻り値の保持、XML へのシリアル化、テーブル/インデックス/コメント、ビュー、エイリアスおよびルーチンの削除/再作成、テーブル/列/ルーチンの許可の再生、および再読み込み。同じテストでは、ソース適用インデックスの名前が異なる MQT と制約も再作成され (再作成されたバッキング インデックス名はサーバーによって選択されます)、Schema CREATE を通じて列マスクと行権限を適用し、表示データを検証し、Schema ALTER を通じて順方向/逆権限の変更を実行します。また、11.5.5+ でのみ SELECTIN を使用し、古いターゲットで ALTERIN を使用して、スキーマ権限をキャプチャ、取り消し、再実行します。スタンドアロン インデックスと同じ名前のシーケンスを再作成し、両方の権限スコープを再生し、Catalog ALTER を介して順方向/逆方向の権限変更を実行します。また、コンテナー テストでは、専用のロールを使用して、BINDADD データベース許可のキャプチャ、取り消し、再生、および ALTER の転送/逆転を行った後、そのロールを削除します。再作成 シナリオでは、DBADM/SECADM を付与または取り消しません。これらは別個の Docker テストであり、この作業の一部として実行されていません。単体テストでは外部データベースや運用データベースにはアクセスしません。

## SQL モジュールとモジュール エイリアス (LUW 11.1+) {#sql-modules-and-module-aliases-luw-111}

`Schema.packages` は、`SYSCAT.MODULES` の SQL モジュールと PL/SQL パッケージを表すようになりました。これは、`SYSCAT.PACKAGES` からバインドされた実行可能パッケージを表すものではありません。 `specifics.DB2_OBJECT_TYPE=MODULE` と `MODULETYPE=M/A/P` はその区別を明確にします。モジュール エイリアスは既存の `Schema.synonyms` パスを通じて 1 回読み取られるため、パッケージ リーダーとシノニム リーダーからの重複した CREATE 操作が防止されます。明示的にモデル化されたパッケージ エイリアスは、ネイティブ ファクトリによって引き続きサポートされます。モジュールリーダーは、Dialect、所有者、作成時間、コメント、メンバー数を保持します。 1 つの結合クエリは、スキーマ/パッケージ名フィルターを使用して、`SYSCAT.MODULEOBJECTS` からのカウントを含む、要求されたセット全体をフェッチします。 11.1 境界は、この実装のサポート境界であり、製品のモジュール導入バージョンではありません。古いDialectリーダーとリゾルバーの動作は変更されていません。

メンバー数が明示的にゼロの空の SQL モジュールは、`CREATE MODULE` を生成します。プライベート/パブリック モジュールのエイリアスは `CREATE [PUBLIC] ALIAS ... FOR MODULE` を使用し、エイリアスのコメントとドロップはオブジェクトの種類を保持します。空ではないモジュールと PL/SQL パッケージには、`Package.definition` 内の完全に順序付けされた実行可能ステートメントが必要です。カタログ リーダーは、カウントから完全なモジュール本体を推測しません。たとえば:

```java
var module = new com.sqlapp.data.schemas.Package("API").setSchemaName("APP");
module.getSpecifics().put("DB2_OBJECT_TYPE", "MODULE");
module.getSpecifics().put("MODULETYPE", "M");
module.getDefinition().add("CREATE MODULE APP.API");
module.getDefinition().add("ALTER MODULE APP.API PUBLISH PROCEDURE P() BEGIN END");
```

定義は、XML およびクローンを通じて順序を保持し、メンバーの再作成に対して権限を持ちます。欠落しているコンポーネントまたはサポートされていないコンポーネントは、空のモジュールをサイレントに生成するのではなく、対処可能なエラーで失敗します。 11.1+ のスタンドアロン関数/プロシージャ/引数および型/ドメイン クエリはモジュール メンバーを除外し、モジュール外での偶発的な再作成を防ぎます。グローバル変数クエリでは、すでにモジュール メンバーが除外されています。モジュール メンバーの本体、可視性、条件、依存関係の順序はまだ自動的には再構築されません。直接明示的な DROP がサポートされています。 DROP MODULE はすべてのメンバーを削除し、依存関係を無効にするため、自動変更または削除は拒否されます。

6 つの重点的なテストでは、一括クエリ数、バージョン境界、スタンドアロン メンバーのフィルタリング、引用符、ネイティブ エイリアス構文、完全定義 XML/クローン リプレイ、および置換ガードを検証します。 Java 21 `:sqlapp-core-db2:test` は、154 テストに失敗なしで合格しました。 `:sqlapp-core-dialect-test:compileDockerTestJava`も合格しました。これらのテストを実行するためにデータベースにアクセスすることはありませんでした。 Docker テストは実行ではなくコンパイルされました。

参照: [MODULES](https://www.ibm.com/docs/en/db2/11.1?topic=views-syscatmodules)、[MODULEOBJECTS](https://www.ibm.com/docs/en/db2/11.1?topic=views-syscatmoduleobjects)、[CREATE ALIAS](https://www.ibm.com/docs/en/ias?topic=statements-create-alias)、[COMMENT](https://www.ibm.com/docs/en/db2/11.1?topic=statements-comment)。

## フェデレーション機能マッピング (LUW 11.1+) {#federation-function-mappings-luw-111}

Catalog の完全なロードには `Db2CatalogReader.functionMappings()` が含まれます。 `FUNCMAPOPTIONS` に結合された `SYSCAT.FUNCMAPPINGS` を読み取り、2 番目のクエリですべて一致する `FUNCMAPPARMOPTIONS` を読み取ります。クエリ数はマッピング数とは無関係です。リーダーがリモート データ ソースに接続することはありません。システム所有の SYSIBM マッピングは除外されます。型指定された `Db2FunctionMappings` スナップショットは、XML およびクローンを通じて、マッピング ID、特定の関数 ID、サーバー/カテゴリ/バージョン/ラッパー スコープ、関数オプション、ローカル/リモート パラメーター オプション、およびコメントを保持します。

Db2 では後のマッピングが優先されるため、リストの順序は意味的です。クエリは CREATE_TIME 順に並べられ、作成時間が同じか欠落している場合は `orderKnown=false` マーカーを保持します。この場合、生成では呼び出し元が意図した順序を選択する必要があります。新しいマッピングの追加は、Catalog ALTER でサポートされています。削除、変更、または並べ替えには、優先順位がサイレントに変更されることを避けるために、明示的なネイティブ プランが必要です。この拡張機能は、ベンダー固有のペイロードの重複または汎用処理を防ぐために、複製された汎用 diff 入力から削除されます。

文書化されたカタログ フィールドでは、`WITH INFIX` が確実に公開されません。リーダーは `Mapping.infix=null` を保持します。通常の特定関数マッピングの場合、`mapping.withInfix(false)` (プレフィックス) または `true` (インフィックス) を使用して表記を明示的に解決します。 `mapping.withDefinition(completeCreateSql)` は、組み込み署名またはパラメーター オプションを再構築できない場合に、権限のある SQL を提供します。完全な定義には冗長なコンポーネントは必要ありません。情報が不足していると、対処可能なエラーが発生します。たとえば、表記と優先順位を検査した後は次のようになります。

```java
var snapshot = Db2FunctionMappings.get(catalog);
var resolved = snapshot.mappings().stream()
    .map(mapping -> mapping.withInfix(false)) // only when prefix notation is intended
    .toList();
Db2FunctionMappings.set(catalog, resolved); // explicitly selects this ordered list
```

Catalog CREATE は、スキーマとローカル関数の後、拡張オブジェクト許可の前にマッピングを作成します。 11.1+ スタンドアロン関数メタデータには、LANGUAGE フィールドが空白のテンプレート関数とソース関数が含まれるようになりました。 `ReaderOptions.readDefinition` が信頼できるカタログ DDL を保持できるようにします。日常的な身体は発明されません。 11.1 はこの実装の適用範囲境界であり、導入バージョンではありません。古い SQL リソースとDialect解決は変更されていません。公開された追加機能は、Db2 専用のヘルパー/リーダー API と、オプションの Catalog 固有のペイロードです。既存の API 署名、依存関係、共有 Schema XML 形式は変更されませんでした。

10 の重点テストでは、XML/クローン、無効なスナップショット/オプション、2 クエリ一括読み取り、表記法/順序解決、ネイティブ引用符、定義フォールバック、Catalog CREATE/ALTER 統合、テンプレート定義、および古いバージョンの拒否をカバーします。これらは単体テストです。実際のDb2の実行は未検証のままです。最終的な Java 21 検証は、`:sqlapp-core-db2:test` (164 テスト、失敗なし) および `:sqlapp-core-dialect-test:compileDockerTestJava` に合格しました。選択したコマンド テスト `GenerateHtmlDocsCommandTest` および `MigrationSchemaDriftAssessorTest` は、Gradle によって UP-TO-DATE として確認されました。中間テンプレートのテストは、テスト リーダーが定義の読み取りを有効にしていなかったため、失敗しました。文書化されたオプションを有効にすると成功しました。外部データベースや Docker テストの実行は実行されず、生成されたファイルは意図的に編集されませんでした。

参照: [CREATE FUNCTION MAPPING](https://www.ibm.com/docs/en/db2/11.1.0?topic=statements-create-function-mapping)、[FUNCMAPPINGS](https://www.ibm.com/docs/en/ias?topic=views-syscatfuncmappings)、[FUNCMAPPARMOPTIONS](https://www.ibm.com/docs/en/db2/11.1?topic=views-syscatfuncmapparmoptions)、[COMMENT](https://www.ibm.com/docs/en/ias?topic=statements-comment)。

## フェデレーション タイプのマッピング (LUW 11.1+) {#federation-type-mappings-luw-111}

Catalog の完全ロードには `Db2CatalogReader.typeMappings()` が含まれるようになりました。 1 つのローカル `SYSCAT.TYPEMAPPINGS` クエリは、SYSIBM が所有するエントリを除くすべてのユーザー定義マッピングを読み取ります。 `Db2TypeMappings.get(catalog)` は、`db2.typeMappings.v1` で不変の順序付きスナップショットを公開します。方向、型スキーマ/名前、長さ/精度、スケール、下限/上限、スケール/精度関係、ビットデータ フラグ、サーバー/カテゴリ/バージョン/ラッパー スコープ、および XML とクローンを介したリモート タイプ メタデータを保持します。ネイティブ属性は、自動生成でその条件を表現できない場合でも引き続き使用できます。リモート データ ソースには接続されません。

生成は、組み込み整数、REAL/DOUBLE、DATE/TIME、および正確なローカル DECIMAL/NUMERIC タイプをサポートします。ローカル宣言では、共有Dialectタイプ ジェネレーターを使用します。リモート DECIMAL/NUMERIC/NUMBER は、`NUMBER([10..38],2)` などの正確な精度/スケールおよび前方範囲をサポートします。逆マッピングには正確なリモート寸法が必要です。ネイティブ構文は、Db2 の方向規則を意図的に保持します。

```sql
CREATE TYPE MAPPING "ORACLE_DATE"
  FROM LOCAL TYPE DATE TO SERVER "ORACLE1" REMOTE TYPE DATE
CREATE TYPE MAPPING "ORACLE_DECIMAL"
  TO LOCAL TYPE DECIMAL(10,2) FROM SERVER "ORACLE1" REMOTE TYPE NUMBER(10,2)
```

Catalog CREATE および ALTER は、サーバーの作成後、Schema オブジェクト/ニックネームの前にタイプ マッピングを発行するため、ニックネームの登録には意図したマッピングが表示されます。コメントには`COMMENT ON TYPE MAPPING`を使用します。後のマッピングが優先されるため、作成順序は保持され、結合された/欠落した作成時間は未解決としてマークされます。 `Db2TypeMappings.set(catalog, mappings)` を通じて明示的な順序付きリストを指定すると、順序が解決されます。 Catalog ALTER はマッピングの追加をサポートします。削除、置換、または並べ替えには、明示的なネイティブ プランが必要です。汎用 Catalog diff は、この拡張機能が削除されたクローン入力を受け取り、重複した処理を防ぎます。

Character/グラフィック単位、ワイルドカード/既定の寸法、タイムスタンプの精度、ユーザーまたはベンダー固有のタイプ、サポートされていないローカル範囲、スケール/精度の関係、およびビットデータの場合には、`mapping.withDefinition(completeCreateSql)` が必要です。完全な定義には権威があり、重複するモデル化フィールドは必要ありません。コンポーネントがサイレントに近似されることはありません。ユーザー マッピング カタログに存在しない組み込みのデフォルトは合成されません。 11.1 境界は、この実装のサポート境界です。古いリーダーのリソースとDialectの解決は変更されていません。

関連する統合修正により、モジュール エイリアスはシノニム リーダー内にのみ保持され、エイリアスの種類ごとに CREATE/DROP 上の SYSPUBLIC エイリアスに PUBLIC キーワードが追加されます。 PUBLIC エイリアスには LUW 9.7+ が必要です。古いDialectは明らかに機能しません。共有パッケージ エイリアス ファクトリは、引き続き明示的なネイティブ モデルで使用できます。

9 つのタイプ マッピング テストと 1 つのパブリック エイリアス テストは、1 クエリの一括読み込み、指示、生の条件、XML/クローン、バージョン境界、数値範囲、完全な定義、優先順位ガード、および Catalog CREATE/ALTER 統合をカバーします。モジュール リーダー テストでは、さらに、素のモジュール/エイリアスの選択が強制されます。公開された追加機能は、Db2 固有のヘルパー/リーダー API とオプションの詳細です。既存の API 署名、共有 XML 形式、依存関係のバージョンまたはモジュールの依存関係は変更されていません。

Java 21 検証は `:sqlapp-core-db2:test` に合格しました (174 テスト、失敗なし)。 `:sqlapp-core-dialect-test:compileDockerTestJava`はUP-TO-DATEを確認しました。完全なモジュールが実行される前に、焦点を当てた型マッピング/エイリアス/モジュールリーダーのテストが合格しました。実際のデータベースや Docker テストは実行されず、生成されたファイルも意図的に編集されませんでした。ライブ カタログ/DDL の検証は未完了のままです。

参照: [TYPEMAPPINGS](https://www.ibm.com/docs/en/db2/11.1?topic=views-syscattypemappings)、[CREATE TYPE MAPPING](https://www.ibm.com/docs/en/db2/11.5.x?topic=statements-create-type-mapping)、[COMMENT](https://www.ibm.com/docs/ja/db2/11.1.0?topic=statements-comment)、[CREATE ALIAS](https://www.ibm.com/docs/en/ias?topic=statements-create-alias)。

## レンジパーティション再作成(LUW 9.1+) {#range-partition-recreation-luw-91}

範囲メタデータは、`SYSCAT.DATAPARTITIONS` から `LOWINCLUSIVE` と `HIGHINCLUSIVE` を保持するようになりました。無効または欠落しているカタログ フラグは明らかに失敗します。リーダーは、その結果から存在しない `PARTITION_EXPRESSION` 列を要求しなくなります。パーティション キーは、引き続き別のセットベースの `SYSCAT.DATAPARTITIONEXPRESSION` クエリから取得されます。引用符で囲まれたキーは、引用符を外した後に共有テーブル列に対して解決されます。他のカタログ SQL 式は、引用符で囲まれた列名になるのではなく、`ReferenceColumn.statement` に保持されます。 `NULLSFIRST=Y/N` は、共有 NULL 順序付けプロパティに明示的にマップされます。

生成では、CREATE TABLE によって使用される登録済みのパーティショニング ファクトリでこれらのプロパティが構成されます。有限の除外境界は `EXCLUSIVE` を出力します。含まれる境界は、Db2 の包括的なデフォルトを使用します。これにより、以前の下限フラグの反転と上限の除外の喪失が修正されます。 MINVALUE/MAXVALUE 境界では、除外キーワードが省略されます。有限/無限排他的タプルが混在している場合は、推測ではなく完全なテーブル DDL が必要です。 NULLS FIRST/LAST および生のキー式が構文として出力されます。データおよび LOB 表スペースはパーティションごとに引き続き使用できます。 INDEX IN は、9.7+ 境界を保持します。

LUW 範囲分割が利用できない場合、リーダーは 9.1 より前のDialectに対する範囲カタログ クエリをスキップします。新しいバージョンでは、既存の一括クエリ戦略が維持され、20 のテーブルが 1 つのキー クエリと 1 つのパーティション クエリを使用します。バージョン解決と SQL リソースは変更されません。非 RANGE 組織、サブパーティション化、キー/境界の欠落、DESC または INCLUDE キーは、ネイティブ範囲の生成で明らかに失敗します。 DPF 分散、混合 DPF/範囲組織、および任意のパーティション ALTER には、完全なネイティブ テーブル定義または個別の明示的なプランが必要です。これらはサイレントに RANGE に変換されません。

通常のテーブル CREATE は、コンポーネントの生成前に、順序付けされた完全な `Table.definition` ステートメントも受け入れるようになりました。 DDL の列、制約、構成には権威があります。個別にモデル化されたインデックスとコメントは、既存のパスを保持します。これにより、サポートされていない組織でも完全定義フォールバックを使用できるようになります。

8 つの新しいテストは、4 つの有限境界の組み合わせすべて、XML/クローン、引用符で囲まれたキー、生の式、NULL 順序付け、無限境界、無効なフラグ、パーティションごとのスペース、クエリ数、履歴境界、および完全定義の再生をカバーします。既存の CREATE TABLE SQL フィクスチャは、正しい有限の上位 `EXCLUSIVE` 句で意図的に更新されています。共有 Schema モデル、パブリック API 署名および依存関係は変更されません。

最終的な Java 21 検証は `:sqlapp-core-db2:test` に合格しました (182 テスト、失敗なし)。 Docker テストのコンパイルと選択された HTML-documentation/schema-drift コマンド テストが UP-TO-DATE で確認されました。中間のコンパイル/テストの失敗により、AbstractPartition API の不一致、あいまいなテスト セッター、キーワードのケーシング、および既存のパーティション ルーティング テストのレガシーDialectの前提が明らかになりました。この最終実行の前にすべて修正されました。実際のデータベースや Docker テストの実行は発生せず、生成されたファイルは意図的に編集されませんでした。

参照: [DATAPARTITIONEXPRESSION](https://www.ibm.com/docs/en/db2/11.1?topic=views-syscatdatapartitionexpression)、[DATAPARTITIONS](https://www.ibm.com/docs/ja/db2/11.1.0?topic=views-syscatdatapartitions)、[範囲の定義](https://www.ibm.com/docs/en/db2/11.1.0?topic=tables-defining-ranges)、[バージョンのサポートと組織](https://www.ibm.com/docs/en/db2/11.5.x?topic=tables-table-partitioning)。

## 個別型および配列型 (LUW 11.1+) {#distinct-and-array-types-luw-111}

既存の 1 クエリ ドメイン リーダーは、Db2 ネイティブ種類 (`METATYPE=T/A/L`) と `specifics.DB2_OBJECT_TYPE=DATA_TYPE` を保持するようになりました。ソーススキーマ/名前/モジュール、強い/弱い型ルール、ゼロスケール、Null 可能性、チェック式、文字列単位、配列カーディナリティ/インデックスメタデータ、および関数パスを保持します。最新のクエリでは、モジュール メンバーとシステム所有の型が除外されます。 11.1 より前のクエリ リソースとメタデータの動作は分離されたままです。 11.1 境界は、この実装の適用範囲境界であり、個別型または配列型の製品導入バージョンではありません。

個別型は、共有ドメインの null 可能性/チェック プロパティを使用します。通常の配列は最大カーディナリティを保持します。連想配列はインデックス タイプ情報を詳細に保持します。インデックス タイプの長さは、最大配列サイズとして設定されなくなりました。登録された Db2 ドメイン ファクトリは、次のようなネイティブ構文を出力します。

```sql
CREATE TYPE "APP"."POSITIVE" AS INTEGER WITH WEAK TYPE RULES
  NOT NULL CHECK (VALUE >= 0)
CREATE TYPE "APP"."AMOUNTS" AS DECIMAL(10,0) ARRAY[50]
CREATE TYPE "APP"."BY_ID" AS INTEGER ARRAY[INTEGER]
```

自動再構築は、宣言された次元と単位がわかっている場合、組み込み整数、REAL/DOUBLE、BOOLEAN、DATE/TIME、明示的な TIMESTAMP 精度、DECIMAL/NUMERIC、文字/グラフィック、バイナリ、および LOB ソース タイプをサポートします。ローカル ソースのスペルとディメンションは、共有マッピングで省略される明示的な Db2 LOB の長さを持つ共有Dialectタイプ ジェネレーターを使用します。強力なタイプは STRONG TYPE RULES を保持します。データ型制約は弱い型に対してのみ生成されます。通常の配列には明示的な正の基数が必要です。連想配列は、INTEGER インデックスと VARCHAR インデックスをサポートします。 VARCHAR インデックスの長さは、要素タイプや配列基数とは関係なく、存在する場合は個別に宣言されたインデックス文字列単位を使用します。 Catalog CREATE は、これらのネイティブ タイプを参照するテーブルの前にこれらのネイティブ タイプを作成します。コメントには COMMENT ON TYPE が使用され、明示的な直接ドロップには DROP TYPE が使用されます。

欠落または曖昧な文字/グラフィック・ストリング単位、DECFLOAT、ネスト/ユーザー定義要素タイプ、およびその他のサポートされていないコンポーネントには、完全に順序付けされた `Domain.definition` ステートメントが必要です。完全な定義には権威があり、重複するコンポーネントは必要ありません。マークのない汎用ドメインは、サポートされない CREATE DOMAIN 構文になるのではなく、明らかに失敗します。 11.1 以前のDialectでのこれらの新しいファクトリーの直接使用は拒否されます。この変更は、歴史的なタイプ DDL を認定するものではありません。依存する列とルーチンには明示的なネイティブ プランが必要であるため、自動変更/削除は拒否されます。追加では同じ CREATE ファクトリが使用されます。

7 つの重点テストは、20 タイプ/1 クエリの取得、ゼロ スケールと制約、インデックス長/カーディナリティの分離、XML/クローン、強/弱/配列 SQL、コメント、バージョン境界、完全な DDL、チェンジ ガード、Catalog の作成順序をカバーします。共有 Schema API、XML 形式、依存関係バージョン、またはモジュール依存関係が変更されていません。

Java 21 検証は `:sqlapp-core-db2:test` に合格しました (189 テスト、失敗なし)。 Docker テストのコンパイルと選択された HTML-documentation/schema-drift コマンド テストが UP-TO-DATE で確認されました。フォーカスされたリーダー テストは、モックに null 許容の数値/オブジェクト アクセサーがなかったため、最初は失敗しました。これらの模擬ギャップは修正され、完全なモジュールが実行される前に 7 つの集中テストがすべて合格しました。実際のデータベースや Docker テストの実行は発生せず、生成されたファイルは意図的に編集されませんでした。

参照: [CREATE TYPE 別個](https://www.ibm.com/docs/en/db2/11.1?topic=statements-create-type-distinct)、[CREATE TYPE 配列](https://www.ibm.com/docs/en/db2/11.1.0?topic=statements-create-type-array)、[DATATYPES](https://www.ibm.com/docs/en/db2-big-sql/7.1.0?topic=views-syscatdatatypes)。

### Character、LOB および連想インデックス拡張 {#character-lob-and-associative-index-extensions}

タイプ ファクトリと変数ファクトリは、同じパッケージ プライベート `Db2NativeTypeSql` レンダラーを構成するようになりました。 Unicode 宣言では、バイト LENGTH の代わりに STRINGUNITSLENGTH を使用し、OCTETS/CODEUNITS16/CODEUNITS32 をタイプ ファミリに対してチェックします。 FOR BIT DATA には OCTETS が必要です。互換性のないユニットは無視されるのではなく失敗します。 LOB 宣言は、変数パスとネイティブ型パスの両方でカタログ長を保持します。型宣言では、ネイティブの CREATE TABLE 文法と同様に、文字列単位の前にスペースを使用します (例: `VARCHAR(5 CODEUNITS32)`)。以前のカンマ区切りの出力と単体テストの期待値が修正されました。連想 VARCHAR インデックスは、利用可能な場合は ARRAYINDEXTYPE_STRINGUNITS および ARRAYINDEXTYPE_STRINGUNITSLENGTH を使用します。 null インデックス ユニットは、カタログの非 Unicode 長さのセマンティクスを保持します。不明な寸法または欠落している寸法は明らかに失敗します。

5 つの追加テストでは、カタログから XML へ、そして DDL への文字タイプ、グラフィック ユニット、両方のファクトリのバイナリ/LOB ソース、VARCHAR インデックス ユニット、および無効な組み合わせをカバーします。クエリ、パブリック API、共有モデル形式、依存関係の変更は追加されません。これは Db2 LUW 11.1+ の範囲のままです。 no type USAGE z/OS の Db2 または i の Db2 の許可構文が LUW Dialectに導入されます。

ネイティブ文法リファレンスは [CREATE TABLE](https://www.ibm.com/docs/en/db2/11.5.x?topic=statements-create-table) です。

最終的な Java 21 検証は `:sqlapp-core-db2:test` に合格しました (194 テスト、失敗なし)。選択したコマンド テストは、このバッチの前半で 10 テストに合格し、最後の実行で UP-TO-DATE であることが確認されました。 DockerテストのコンパイルもUP-TO-DATE確認されました。中間の LOB アサーションは、共有マッピングの省略された長さを公開し、Db2 ネイティブの修正後に渡されました。外部データベースや Docker テストは実行されず、生成されたファイルも意図的に編集されませんでした。

## 行、カーソル、および構造化タイプの再作成 (LUW 11.1+) {#row-cursor-and-structured-type-recreation-luw-111}

`Schema.types` には、Db2 CREATE/DROP/ALTER 工場が登録されました。行タイプは、順序付けられた TypeColumn フィールドから `CREATE TYPE ... AS ROW (...)` を生成します。フィールドは、数値次元、宣言された文字/グラフィック・ストリング単位、バイナリー/LOB の長さを保持しながら、特殊タイプ、配列、およびグローバル変数と同じネイティブ・タイプのレンダラーを使用します。名前とコメントはネイティブの識別子/リテラル引用符を使用します。整数フィールドを含む単純な共有モデル行タイプには、ベンダー固有のフィールド プロパティは必要ありません。

11.1+ タイプ リーダーは、ネイティブ METATYPE、作成/変更時間を保持し、モジュール メンバー/システム所有のオブジェクトを除外します。バージョン固有の列クエリは、フィールド スキーマ/モジュール ID、序数、ディメンション、コード ページ、文字列単位、照合メタデータを保持しながら、ATTRIBUTES と ROWFIELDS を 1 つの一括クエリで結合します。モジュールのメンバーは両方のブランチで除外されます。 20 のタイプと 40 のフィールドには、1 つのタイプ クエリと 1 つのフィールド クエリが必要です。タイプごとの SELECT はありません。従来のリソースは変更されません。 ROWFIELDS NULLS および DEFAULT 列は、Db2 によって予約されており、独立して復元可能な制約またはデフォルトとして解釈されません。

行フィールド SQL は、`DB2_TYPE_SCHEMA`/`DB2_TYPE_MODULE` の仕様を使用して、ネストされた型またはモジュール所有の型が誤って修飾されていない組み込み型になるのを防ぎます。ユーザー定義/ネストされたフィールド、フィールドのデフォルト/チェック/NOT NULL、配列次元およびサポートされていないフィールド記憶オプションには、完全な親 `Type.definition` が必要です。カーソルおよび構造化タイプには、完全に順序付けされた CREATE TYPE ステートメントも必要です。メンバーのメタデータだけでは、すべてのネイティブ オプションと依存関係を表すわけではありません。定義には権限があるため、定義を複製するためにオプションのフィールドは必要ありません。直接 DROP は DROP TYPE を発行します。自動置換/削除には、明示的なネイティブ依存関係計画が必要です。 Catalog CREATE は、型を使用するルーチンの前に型を配置します。

6 つの重点テストでは、一括クエリ数、行フィールド ID/順序/単位、モジュール分離、履歴クエリ選択、XML/クローン、ネイティブ SQL/コメント、フル定義フォールバック、チェンジ ガード、Catalog ルーチン順序付けをカバーします。パブリック API 署名、共有 Schema XML 形式、および依存関係は変更されません。実装範囲は 11.1 から始まります。これは、これらのタイプの製品導入バージョンに関する主張ではありません。

最終的な Java 21 検証は `:sqlapp-core-db2:test` に合格しました (200 テスト、失敗なし)。 6 つの集中的な行タイプのテストはすべて、モジュール全体の実行前に合格しました。 Docker テストのコンパイルと選択された HTML-documentation/schema-drift コマンド テストが UP-TO-DATE で確認されました。外部データベースや Docker テストは実行されず、生成されたファイルも意図的に編集されませんでした。

参照: [ROWFIELDS](https://www.ibm.com/docs/en/db2/11.1.0?topic=views-syscatrowfields)、[ATTRIBUTES](https://www.ibm.com/docs/en/db2/11.1?topic=views-syscatattributes)、[CREATE TYPE行](https://www.ibm.com/docs/en/db2/11.5.x?topic=statements-create-type-row)、[CREATE TYPE カーソル](https://www.ibm.com/docs/en/db2/11.1.0?topic=statements-create-type-cursor)。

## 残りのパリティギャップ {#remaining-parity-gaps}

PostgreSQL の一般的なベンダー オブジェクトの範囲はさらに広いです。フェデレーション外部ユーザー マッピング リポジトリ、完全に自動の複雑なニックネームの再作成と完全に自動の関数/型マッピングの再構築、自動ルーチン/型/PLSQL モジュール メンバーの再構築とメンバー コメント、セキュリティ ラベル、インスタンス レベルの権限、新しいスキーマ RCAC のバックアップ/復元権限とメソッド権限は、依然として個別の作業が必要です。サポートされていない XML フォーム/テキスト/その他の特殊なインデックスの自動再構築、すべての物理インデックス オプション、任意の依存関係計画、および包括的な ALTER ラウンド トリップにも別の作業が必要です。提供されたネイティブ Schema の順序を超える MQT/ビューの依存関係の順序は、SQL テキストから推論されません。既存の CREATE IF NOT EXISTS の動作は変わりません。この例では、ポータブル LUW の再作成のために明示的に無効にしています。 SQL 本文の解析は、一般的な Db2 SQL パーサーではありません。完全なカタログ定義は引き続き権威を持ちます。

PostgreSQL レベルのパリティを宣言する前に、11.5/12.1 でのライブ実行と履歴バージョンのカタログ チェックが引き続き必要です。ユニットの成功だけでは、サポートされているすべての Db2 バージョンに対してカタログ互換性や実行可能 DDL を確立することはできません。

## IBM リファレンス {#ibm-references}

- [SYSCAT.TBSPACEAUTH](https://www.ibm.com/docs/en/db2/11.1?topic=views-syscattbspaceauth)
- [SYSCAT.PACKAGEAUTH](https://www.ibm.com/docs/en/db2/11.1.0?topic=views-syscatpackageauth)
- [SYSCAT.MODULEAUTH](https://www.ibm.com/docs/en/db2/11.1?topic=views-syscatmoduleauth)
- [SYSCAT.VARIABLEAUTH](https://www.ibm.com/docs/en/db2/12.1.x?topic=views-syscatvariableauth)
- [SYSCAT.WORKLOADAUTH](https://www.ibm.com/docs/en/db2/11.5.x?topic=views-syscatworkloadauth)
- [SYSCAT.XSROBJECTAUTH](https://www.ibm.com/docs/en/db2-big-sql/7.1.0?topic=views-syscatxsrobjectauth)
- [SYSCAT.VARIABLES](https://www.ibm.com/docs/en/db2/12.1.x?topic=views-syscatvariables)
- [CREATE VARIABLE](https://www.ibm.com/docs/en/db2/11.5.x?topic=statements-create-variable)
- [GRANT 表スペース権限](https://www.ibm.com/docs/en/db2/11.1.0?topic=statements-grant-table-space-privileges)
- [GRANTモジュール権限](https://www.ibm.com/docs/en/db2/11.1.0?topic=statements-grant-module-privileges)
- [REVOKE グローバル変数権限](https://www.ibm.com/docs/en/ias?topic=statements-revoke-global-variable-privileges)
- [SYSCAT.INDEXCOLUSE 式と RANDOM](https://www.ibm.com/docs/ja/db2/11.1.0?topic=views-syscatindexcoluse)
- [インデックス空き領域オプション](https://www.redbooks.ibm.com/redbooks/pdfs/sg246437.pdf)

- [SYSCAT.WRAPPERS](https://www.ibm.com/docs/en/db2/11.1?topic=views-syscatwrappers)
- [SYSCAT.SERVEROPTIONS](https://www.ibm.com/docs/en/db2/11.1?topic=views-syscatserveroptions)
- [CREATE WRAPPER](https://www.ibm.com/docs/en/db2/12.1.0?topic=statements-create-wrapper)
- [CREATE SERVER](https://www.ibm.com/docs/en/db2/12.1.x?topic=statements-create-server)
- [Db2サーバー定義の登録](https://www.ibm.com/docs/en/db2/11.5.x?topic=sources-registering-server-definitions-db2-data)
- [ALTER SERVER](https://www.ibm.com/docs/ja/db2/11.1.0?topic=statements-alter-server)
- [SYSCAT.PASSTHRUAUTH](https://www.ibm.com/docs/en/db2/12.1.x?topic=views-syscatpassthruauth)
- [GRANT サーバー権限](https://www.ibm.com/docs/en/db2/11.1?topic=statements-grant-server-privileges)
- [REVOKE サーバー権限](https://www.ibm.com/docs/en/db2-as-a-service?topic=statements-revoke-server-privileges)
- [SYSCAT.NICKNAMES](https://www.ibm.com/docs/zh-tw/db2/11.1.0?topic=views-syscatnicknames)
- [SYSCAT.COLOPTIONS](https://www.ibm.com/docs/en/db2/11.1?topic=views-syscatcoloptions)
- [CREATE NICKNAME](https://www.ibm.com/docs/en/db2/11.1.0?topic=statements-create-nickname)
- [ALTER NICKNAME](https://www.ibm.com/docs/en/db2/11.5.x?topic=statements-alter-nickname)
- [生成されたニックネーム列名](https://www.ibm.com/docs/en/db2/12.1.0?topic=applications-preparing-potential-nickname-column-index-name-changes)
- [SYSCAT.USEROPTIONS](https://www.ibm.com/docs/en/db2/11.1?topic=views-syscatuseroptions)
- [ユーザーマッピングと暗号化されたカタログパスワード](https://www.ibm.com/docs/en/db2/11.1.0?topic=systems-user-mappings)
- [CREATE USER MAPPING](https://www.ibm.com/docs/en/db2/11.1.0?topic=statements-create-user-mapping)
- [ALTER USER MAPPING](https://www.ibm.com/docs/en/db2/11.1?topic=statements-alter-user-mapping)
- [パブリックマッピングの制限事項](https://public.dhe.ibm.com/ps/products/db2/info/vr101/pdf/en_US/iiympe1010.pdf)

- [SYSCAT.ROUTINEPARMS](https://www.ibm.com/docs/en/db2/12.1.0?topic=views-syscatroutineparms)
- [SYSCAT.ROUTINES](https://www.ibm.com/docs/en/db2/11.5.x?topic=views-syscatroutines)
- [SYSCAT.INDEXCOLUSE](https://www.ibm.com/docs/en/db2/11.5.x?topic=views-syscatindexcoluse)
- [CREATE INDEX](https://www.ibm.com/docs/en/db2/11.5.x?topic=statements-create-index)
- [CREATE ALIAS](https://www.ibm.com/docs/en/db2/11.1.0?topic=statements-create-alias)
- [CREATE PROCEDURE (PL/SQL)](https://www.ibm.com/docs/en/db2/11.1.0?topic=plsql-create-procedure-statement)
- [GRANT ROLE](https://www.ibm.com/docs/en/db2/11.5.x?topic=statements-grant-role)
- [SYSCAT.COLAUTH](https://public.dhe.ibm.com/ps/products/db2/info/vr6/htm/db2d0/db2d0287.htm)
- [SYSCAT.VIEWS](https://www.ibm.com/docs/en/db2/11.5?topic=views-syscatviews)
- [SYSCAT.CONSTDEP](https://www.ibm.com/docs/en/db2/11.1?topic=views-syscatconstdep)
- [SYSCAT.CONTROLS](https://www.ibm.com/docs/en/db2/12.1.x?topic=views-syscatcontrols)
- [SYSCAT.TABLES](https://www.ibm.com/docs/en/db2/11.5.x?topic=views-syscattables)
- [SYSCAT.SCHEMAAUTH](https://www.ibm.com/docs/en/db2/11.5.x?topic=views-syscatschemaauth)
- [11.5.5 セキュリティの強化](https://www.ibm.com/docs/en/db2/11.5.x?topic=1155-security-enhancements)
- [GRANT スキーマ権限](https://www.ibm.com/docs/en/db2/11.1.0?topic=statements-grant-schema-privileges)
- [SYSCAT.SEQUENCEAUTH](https://www.ibm.com/docs/en/db2/11.1.0?topic=views-syscatsequenceauth)
- [SYSCAT.INDEXAUTH](https://www.ibm.com/docs/en/db2/11.1?topic=views-syscatindexauth)
- [GRANT インデックス権限](https://www.ibm.com/docs/en/db2/11.5.x?topic=statements-grant-index-privileges)
- [REVOKE インデックス権限](https://www.ibm.com/docs/en/db2/11.1.0?topic=statements-revoke-index-privileges)
- [REVOKE シーケンス権限](https://www.ibm.com/docs/en/db2/11.1?topic=statements-revoke-sequence-privileges)
- [SYSCAT.DBAUTH](https://www.ibm.com/docs/en/db2/11.5.x?topic=views-syscatdbauth)
- [DBADM in 11.1](https://www.ibm.com/docs/en/db2/11.1.0?topic=authorities-database-administration-authority-dbadm)
- [DBADM in 12.1](https://www.ibm.com/docs/en/db2/12.1.x?topic=authorities-database-administration-authority-dbadm)
- [SECADM バージョンの違い](https://www.ibm.com/docs/en/db2/11.1.0?topic=authorities-security-administration-authority-secadm)
- [GRANT データベース権限](https://www.ibm.com/docs/en/db2/11.5.x?topic=statements-grant-database-authorities)
