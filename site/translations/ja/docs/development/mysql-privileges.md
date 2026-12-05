# MySQL アカウントと権限のメタデータ {#mysql-account-and-privilege-metadata}

[MySQL Dialectの比較](mysql-dialect-parity.md)

既存のカタログ リーダーを使用して、ユーザー、明示的なルーチン権限、および MySQL 8+ の既知のロールと直接ロール メンバーシップを取得します。

```java
var dialect = DialectResolver.getInstance().getDialect(connection);
var reader = dialect.getCatalogReader();
var catalog = reader.getAllFull(connection).get(0);
var routineGrants = catalog.getRoutinePrivileges();
var memberships = catalog.getRoleMembers();
```

ルーチン許可のみの場合、`reader.getRoutinePrivilegeReader().getAllFull(connection)` はカタログ全体の読み取りを必要とせずに同じメタデータ マッピングを使用します。このリーダーはMySQLのみに登録されています。 MariaDB の既存のロール リーダーとルーチン メタデータの可用性は変更されません。

## アカウントのアイデンティティと互換性 {#account-identity-and-compatibility}

MySQL アカウントにはユーザーとホストが含まれます。同じ名前で異なるホストを持つユーザーを 1 つの Schema ユーザーにまとめてはなりません。 MySQL ユーザー名は正規 ID `'user'@'host'` を使用するようになり、ロール メンバーシップおよびグローバル/テーブル/列/ルーチンの付与で保持される ID と一致します。このリーダーによって取得されるメタデータについては、古い単純なルックアップ `catalog.getUsers().get("reader")` は `catalog.getUsers().get("'reader'@'localhost'")` になる必要があります。 `MySqlAccount.name(user, host)` は、引用符で囲まれた名前、バックスラッシュ、匿名ユーザーを含む正規の ID を構築します。

これは意図的な **メタデータ表現の変更** です。 Java 署名と XML プロパティ名は変更されません。既存の格納済み Schema XML は上書きされません。新しく読み取られたカタログと比較すると、アカウント ID の変更が示される場合があります。 MariaDB の既存のユーザー名表現は保持されます。

ユーザー フィルターは引き続き単純な名前を受け入れ、一致するすべてのホストを返します。また、空の匿名ユーザー名を含む、完全に引用されたアカウントを使用して、ユーザーとホストを 1 つだけ選択することもできます。ロール名フィルターは同じ規則に従います。ロールメンバーシップ被付与者フィルターには完全なアカウントが必要です。アカウント フィルターは、JDBC メタデータからのテーブル識別子の大文字と小文字の折りたたみを採用するのではなく、大文字と小文字を保持します。

`INFORMATION_SCHEMA` は、エスケープされていないユーザー/ホスト コンポーネントを **生の** から GRANTEE にフォーマットします。その文字列は、SQL リテラルとして解析されません。リーダーは生のセパレータを認識し、各コンポーネントを正規化します。あいまいな区切り記号が繰り返されると、アカウントを推測するというよりも明らかに失敗します。内部的に正規のアカウント文字列にはエスケープされたコンポーネントがあります。生成されたルーチン GRANT/REVOKE は、文字列リテラル SQL モードとは関係なく、ユーザーとホストの両方に個別にエスケープされたバッククォート識別子を使用します。暗黙的なホストを持つベア権限受領者は、DCL ファクトリによって拒否されます。

## 定期的な助成金 {#routine-grants}

`MySqlRoutinePrivilegeReader` は、明示的な `mysql.procs_priv` 行を 1 つのバッチで読み取ります。 MySQL 5.0.3 の前でゲートされます。クエリでは、Host、User、Db、Routine_name、Routine_type、および Proc_priv のみが選択されます。認証フィールドは読み込まれず、ルーチンごとに SHOW GRANTS または SELECT を発行しません。権限の欠落などの読み取り失敗は、呼び出し元に伝播します。

EXECUTE と ALTER ROUTINE は別の `RoutinePrivilege` オブジェクトになります。これらの権限では、ネイティブの許可フラグは `grantable=true` になります。それが唯一のフラグの場合、GRANT OPTION 権限によってその状態が保持されます。不明なフラグやルーチンの種類は、何も通知せずに情報を失う代わりに失敗します。 FUNCTION/PROCEDURE の種類は `specifics["ROUTINE_KIND"]` および `specificName` (`FUNCTION:name` または `PROCEDURE:name`) に保持されるため、同じ名前の関数とプロシージャはカタログ コレクション内で区別されます。廃止された Grantor/Timestamp 列は、信頼できる出所として解釈されません。

既存の SQL ファクトリ レジストリは、このモデルからネイティブ ステートメントを生成します。

```java
var registry = dialect.createSqlFactoryRegistry();
var operations = registry.createSql(routineGrants.get(0), SqlType.GRANT);
// Or SqlType.REVOKE. These calls generate SQL; they do not execute it.
```

手動で構築した `RoutinePrivilege` の場合は、スキーマ、ルーチン名、権限、完全な被付与者アカウント、および ROUTINE_KIND=FUNCTION または PROCEDURE を指定します。この種類には安全なデフォルトはありません。両方の種類が同じ名前で共存できます。 Schema およびルーチン識別子は引用符で囲まれ、スキーマ修飾されます。サポートされていない権限、アイデンティティの欠落、要求された GRANT/REVOKE と競合する権限状態は明らかに失敗します。共有階層フラグには MySQL 構文がなく、出力されません。このリーダーからのメタデータにより false が設定されます。

## テーブル、列、およびグローバル GRANT/REVOKE {#table-column-and-global-grantrevoke}

MySQL は、`ObjectPrivilege` (テーブルまたはビュー)、`ColumnPrivilege` および `UserPrivilege` (グローバル スコープ) のネイティブ GRANT および REVOKE ファクトリを登録します。同じレジストリをルーチン権限として使用します。

```java
var privilege = new ColumnPrivilege();
privilege.setSchemaName("app");
privilege.setObjectName("orders");
privilege.setColumnName("amount");
privilege.setPrivilege("SELECT");
privilege.setGranteeName("'reader'@'localhost'");
var operations = dialect.createSqlFactoryRegistry().createSql(privilege, SqlType.GRANT);
```

これにより、`GRANT SELECT (` が生成され、その後に引用された列、スキーマ/テーブル、および個別に引用されたアカウント コンポーネントが続きます。テーブル/ビューのターゲットには常に明示的なスキーマが必要です。グローバル UserPrivilege は `ON *.*` を使用します。 ObjectPrivilege と objectName `*` はリテラル識別子として引用され、暗黙的にデータベース全体の許可になることはありません。各モデルは 1 つの特権を表します。複数の権限または列を付与するときに、レジストリを通じてコレクションを生成します。

テーブル/ビュー権限は、MySQL のテーブル権限セットに対して検証されます。列権限では、SELECT、INSERT、UPDATE、および REFERENCES のみが許可されます。静的グローバル名は、マルチワード名を含むネイティブ グローバル スコープを使用します。 MySQL 8+ は、BINLOG_ADMIN や CUSTOM_PLUGIN_ADMIN などの単一識別子の動的権限名をさらに受け入れます。宛先サーバーはその名前を登録し、サポートする必要があります。動的名と CREATE/DROP ROLE は、古いDialectファミリーでは拒否されます。 PROXY および ALL ショートカットは、特権名のリストまたは SQL フラグメントと同様、これらのファクトリによって意図的にサポートされていません。 SQL 生成では、有効な権限を推測したり、ロールを拡張したりしません。

付与可能なフラグは、GRANT で WITH GRANT OPTION を発行し、REVOKE には追加されません。競合する明示的な PrivilegeState は、要求された操作を元に戻す代わりに失敗します。 UserPrivilege.admin はサポートされていません。MySQL の許可オプションには Grantable を使用してください。 MySQL は対応する SQL 句をサポートしていないため、共有 ObjectPrivilege 階層フラグは発行されません。識別子の欠落、不完全なアカウント、サポートされていないスコープ/権限の組み合わせは明らかに失敗します。

ファクトリは MySQL に対してのみ登録されます。 MariaDB の以前の選択とメタデータ アカウントの表現は変更されません。既存のメソッド シグネチャ、Schema XML、およびリーダー クエリは変更されません。新しい工場は付加的なものです。これらは既存の MySQL 5.5/5.7 および 8.x/9.x Dialectファミリーをカバーしており、動的権限は 8+ に制限されています。新しい SELECT、SHOW GRANTS ループ、grant-table 書き込み、認証句、依存関係は導入されません。

これらの API は SQL のみを生成します。受信者アカウントは宛先にすでに存在している必要があり、実行アカウントには必要な権限が付与されている必要があります。古い MySQL GRANT ステートメントでは、サーバー設定によっては欠落したアカウントが作成される可能性があります。この SQL ジェネレーターは、存在チェックを実行したり、それらの設定を変更したりしません。プロキシ許可、部分的取り消し制限、アカウント作成、宛先許可の正確な同期は、この機能の範囲外のままです。公式の [GRANT スコープ](https://dev.mysql.com/doc/refman/8.4/en/grant.html) および [REVOKE 構文](https://dev.mysql.com/doc/refman/8.4/en/revoke.html) を参照してください。

## データベースレベルの許可 {#database-level-grants}

通常のフルカタログ リーダーには、既存の Schema モデルの `catalog.getSchemaPrivileges()` コレクションも含まれるようになりました。同じ SQL レジストリを通じて、これらの `SchemaPrivilege` オブジェクトの GRANT/REVOKE を生成します。 `ON ` が生成され、その後に個別に引用されたデータベース スコープと `.*` が続きます。ワイルドカード テーブル プレースホルダーや新しいモデル クラスは必要ありません。

```java
var grants = catalog.getSchemaPrivileges();
var operations = dialect.createSqlFactoryRegistry().createSql(grants.get(0), SqlType.GRANT);
```

集中読み取りの場合、`MySqlCatalogReader.getSchemaPrivilegeReader()` は、オプションの schemaName フィルターを使用して同じリーダーを公開します。フィルターは、具体的なデータベースに一致する可能性のあるすべてのパターンではなく、保存されたデータベースの許可スコープに正確に一致します。フルカタログロードは、ユーザーとロールが使用可能になった後、要求されたセット全体に対して INFORMATION_SCHEMA.SCHEMA_PRIVILEGES を 1 回クエリします。付与では、カタログ、データベース スコープ、完全なアカウント ID と付与権限が保持され、利用可能な場合はカタログの既存のユーザーへのリンクが保持されます。 MySQL が IS_GRANTABLE=YES で USAGE としてレポートする付与オプションのみの行は、明示的な GRANT OPTION 権限になります。

データベース スコープには重要なサーバー依存の解釈があります。`partial_revokes=OFF` では、エスケープされていない `_` と `%` はパターン文字です。 ON はリテラル文字です。したがって、リーダーは各許可のソース設定を `specifics["mysql_partial_revokes"]` (`true` または `false`) として保存します。 MySQL 8.0.16+ は、同じ SELECT 内の実際の設定を取得します。古いクエリは、存在しないシステム変数を参照せずに既知の OFF 動作を使用します。 5.0 より前のサーバーは、この新しいクエリを完全にスキップします。バックスラッシュを含む生の TABLE_SCHEMA 許可スコープは、展開、エスケープ解除、大文字と小文字の変換を行わずに保持されます。

**宛先のpartial_revokes設定が記録された値と一致する必要があります**世代。ジェネレーターは宛先に接続したり、変数を設定したり、モード間でパターンを変換したりしません。特に、OFF の宛先に対して ON で記録された許可を実行すると、`_` または `%` を含む範囲が広がる可能性があります。返された操作を適用する前に設定を確認してください。データベース名に `_`、`%`、またはバックスラッシュが含まれる手動で構築された許可の場合は、この特定の値を明示的に設定します。それ以外の場合は、スコープを推測する代わりに生成が失敗します。 `app` などの単純な名前には追加の構成は必要ありません。 true 値は、8.0 以前のDialectでは拒否されます。粗い 8.0 ファミリを使用する場合、実際のターゲットは変数 (8.0.16+) をサポートする必要があります。

Schema 権限は、ルーチン、イベント、一時テーブルの権限を含む、MySQL のデータベース レベルの静的権限を受け入れます。グローバルのみの権限または動的権限は、このスコープでは拒否されます。ファクトリと自動カタログ フックは、MySQL に対してのみ有効です。 MariaDB は、以前のリーダー/ファクトリーの選択を保持します。既存の公開署名と Schema XML は変更されません。Dialect固有のリーダーゲッターとモードキーは追加的です。依存関係やデータベースごとの SELECT ループは導入されません。新しい読み取りは、通常の INFORMATION_SCHEMA 可視性の影響を受けます。権限の低い接続では、その接続自体の許可のみが表示される場合があります。クエリの失敗と無効なカタログ フラグは、一見完全に空の結果になるのではなく、伝播します。ポジティブ スキーマ許可には、mysql.user.User_attributes に記録された部分取り消し制限は含まれず、そのような制限は合成されません。 [SCHEMA_PRIVILEGES](https://dev.mysql.com/doc/refman/8.4/en/information-schema-schema-privileges-table.html)、[部分的な取り消しの解釈](https://dev.mysql.com/doc/refman/8.0/en/partial-revokes.html)、および [データベース許可のサーバーマッピング](https://github.com/mysql/mysql-server/blob/8.0/sql/auth/sql_authorization.cc) を参照してください。

## MySQL 8 以降のロール {#roles-on-mysql-8-and-later}

既存の MySqlCatalog800Reader は、バージョン固有のロール リーダーを選択します。古い MySQL バージョンと MariaDB は、MySQL のロール テーブルをクエリしません。

- ロール リストは、role_edges ソース アカウントとdefault_roles 参照アカウントに対するセット クエリです。ロックされたすべてのアカウントではなく、アカウント **役割として使用されることが知られています** がリストされます。 MySQL は、アカウント ロックまたは認証属性によって、一度も付与されていないロールと通常のアカウントを確実に区別しません。
- メンバーシップは、1 つのクエリで role_edges と LEFT JOIN default_roles を読み取ります。 FROM_USER/ FROM_HOST は、付与されたロールを識別します。 TO_USER/TO_HOST は受信者を識別します。 4 つのコンポーネントはすべて結合に参加します。管理オプションとエッジごとのデフォルト フラグにより、既存の RoleMember プロパティが設定されます。
- 直接エッジは、他のロールに付与されたロールを含めてグラフのままです。再帰的な拡張や実効的な特権の推論は実行されません。
- 明示的なロール エッジのない必須ロール設定のみを参照するデフォルトは、直接付与に合成されません。必須のロール、ランタイム アクティベーション、および activate_all_roles_on_login は、この表現の範囲外です。

MySQL 8.0+ は、ネイティブ `Role` CREATE/DROP および `RoleMember` GRANT/REVOKE ファクトリを登録します。これらには、引用符で囲まれた完全なアカウント ID、役割と受信者の名前を独立してエスケープし、付与時に WITH ADMIN OPTION を保持する必要があります。古い MySQL および MariaDB は、以前の工場出荷時の選択を保持します。通常のメンバーシップの生成は追加的なものであり、既定のロールが変更されることはありません。

明示的なデフォルト復元の場合は、ネイティブ GRANT ファクトリを取得し、**含まれる受信者ごとに設定された完全な直接メンバーシップ** を指定します。

```java
MySqlGrantRoleMemberFactory factory = (MySqlGrantRoleMemberFactory)
    dialect.createSqlFactoryRegistry().getSqlFactory(new RoleMember(), SqlType.GRANT);
List<SqlOperation> operations = factory.createRestoreSql(catalog.getRoleMembers());
```

これにより、最初にすべての許可が生成され、次に受信者ごとに 1 つの `SET DEFAULT ROLE role1, role2 TO account` が生成され、既定のメンバーシップがない場合は `NONE` が生成されます。デフォルトは置き換えられるため、フィルターされたメンバーシップ コレクションが完全なものとして表示されることはできません。重複する同一のエッジは折りたたまれます。 admin/default フラグが競合すると失敗します。 SQL の順序は決定的です。モデル化されたメンバーシップを持たないアカウントを含め、省略された受信者はそのまま残ります。入力に含まれていない既存の許可または管理オプションは取り消されません。受信者のアカウントはすでに存在している必要があります。これらの操作を適用する前に、レジストリを使用して必要な役割を作成してください。これらの API は SQL のみを生成し、トランザクション保証や自動アカウント作成は提供しません。認証のデフォルトは推測されません。公式[SET DEFAULT ROLE セマンティクス](https://dev.mysql.com/doc/refman/8.0/en/set-default-role.html)を参照してください。

動的グローバル権限は、既存の USER_PRIVILEGES パスにすでに表示されています。このリーダーは、プラグイン定義のものを含む任意の権限名を保持するため、重複する global_grants クエリは追加されません。

## データベースへのアクセスと検証 {#database-access-and-verification}

フルカタログの読み取りには、以前に必要であったメタデータ アクセスに加えて、SELECT から mysql.procs_priv へのアクセス、および MySQL 8+、mysql.role_edges、および mysql.default_roles へのアクセスも必要になりました。補助金は自動的に発行されません。スキーマのみのリーダーは、スキーマ オブジェクトのみが必要な場合に引き続き使用できます。付与テーブル アクセスが欠落している場合は、空の完全な付与リストではなく、実行の失敗です。資格情報、認証プラグイン、パスワード設定は変更されません。

Java 21 およびリポジトリ Gradle Wrapper は次の目的で使用されました。

```powershell
.\gradlew.bat :sqlapp-core-mysql:test --tests '*MySqlPrivilegeMetadataTest' --tests '*MySqlRoutinePrivilegeSqlTest' --offline --console=plain
.\gradlew.bat :sqlapp-core-mysql:test --tests '*MySqlRoleSqlTest' --offline --console=plain
.\gradlew.bat :sqlapp-core-mysql:test --tests '*MySqlPrivilegeDclTest' --offline --console=plain
.\gradlew.bat :sqlapp-core-mysql:test --tests '*MySqlSchemaPrivilegeTest' --offline --console=plain
.\gradlew.bat :sqlapp-core-mysql:test :sqlapp-core-mariadb:test --offline --console=plain
```

テストではメモリ内の JDBC 行セットを使用します。これらは、アカウントのラウンド トリップとホストの衝突、生の GRANTEE フォーマット、明示的なフィルターと匿名アカウント、大文字と小文字を区別する名前、ネイティブ ルーチン DCL、同名のルーチンの種類、付与可能性、ロール エッジの方向/管理者/デフォルト、バージョン ルーティング、12 のルーチンに対する 1 つのクエリ、および障害の伝播をカバーします。 MariaDB テストでは、ネイティブ ロール リーダーが選択されたままであること、およびそこで有効になっている MySQL ロール カタログまたはルーチン リーダーがないことを確認します。

以前のロール SQL モジュールの実行では、失敗やテストのスキップはなく、**158 MySQL テストおよび 38 MariaDB テスト** に合格しました。影響を受けるパスに `git diff --check` が渡されました。後続のテーブル/列/グローバル DCL フォローアップでは、すべての 7 に焦点を当てた MySqlPrivilegeDclTest ケースに合格し、その後、完全な 2 モジュールの実行で **200 MySQL テストおよび 41 MariaDB テスト** に合格し、失敗やスキップはありませんでした。ユーザーが選択した Java 25 と、`--offline --console=plain --no-daemon` を備えたリポジトリ ラッパー、プロセス ローカル JAVA_HOME、コマンドライン `org.gradle.java.home`、および一時的な初期化スクリプト選択ツールチェーン 25 を使用しました。リポジトリ設定と依存関係のバージョンは変更されませんでした。このテストでは、SQL 生成前の実際のメタデータ マッピング、エスケープされた識別子/アカウント、権限付与、両方の操作、サポートされるスコープ、状態の競合、明示的なターゲット、動的名、および古いバージョンの拒否を実行します。 MariaDB は、新しいファクトリが既存の選択を置き換えないことを検証します。データベース許可のフォローアップでは、ユーザーが選択した同じ Java 25 ラッパー設定を使用して、9 に焦点を当てたすべての MySqlSchemaPrivilegeTest ケース、次に **209 MySQL テストおよび 41 MariaDB テスト** を失敗またはスキップなしで合格しました。 12 のデータベース スコープに対する 1 つのクエリ、バインドされたフィルター、5.0 より前のクエリ抑制、8.0.15/8.0.16 システム変数境界、カタログ統合とユーザー リンク、同じ権限受領者の複数のスキーマ、クローン保存、ネイティブ GRANT/REVOKE、付与オプションのみの行、あいまいなスコープ解釈、無効なフラグ、および失敗の伝播をカバーします。 MariaDB は、MySQL スキーマ特権リーダーまたはファクトリーが選択されていないこともチェックします。チェックインされた生成ファイルは意図的に変更されていません。コマンド、Gradle-plugin およびオプトイン外部/データベース スイートは実行されませんでした。

実際のデータベース、実稼働システム、または Docker データベースにはアクセスしていません。サーバーの実行、クロスバージョンの付与テーブル権限、部分的な取り消し、および完全なアカウント/セキュリティの再構築は未検証のままであるか、この変更の対象外です。

## 情報源 {#sources}

- [MySQL 付与テーブル](https://dev.mysql.com/doc/refman/8.0/en/grant-tables.html)
- [MySQL GRANT 構文とルーチンのスコープ](https://dev.mysql.com/doc/refman/8.4/en/grant.html)
- [MySQL の役割とアカウント](https://dev.mysql.com/doc/refman/8.0/en/roles.html)
- [MySQL サーバーのロールテーブルの実装](https://github.com/mysql/mysql-server/blob/8.0/sql/auth/role_tables.cc)
- [MySQL サーバー特権行と生の GRANTEE 構造](https://github.com/mysql/mysql-server/blob/8.0/sql/auth/sql_authorization.cc)
