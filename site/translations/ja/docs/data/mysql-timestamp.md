# MySQLファミリー TIMESTAMP精度 {#mysql-family-timestamp-precision}

MySQL は、タイムゾーン動作が異なる DATETIME とネイティブ TIMESTAMP を格納します。 sqlapp は、DATETIME には DataType.TIMESTAMP を使用し、ネイティブ MySQL TIMESTAMP には DataType.TIMESTAMPVERSION を使用します。後者は、MySQL 固有のタイムスタンプ ID です。その名前は、そのようなすべての列が自動行バージョン列であることを意味するものではありません。 DEFAULT および ON UPDATE は別個の列プロパティのままです。

## 修正 {#fixes}

MySQL 5.6.4 以降の場合、TIMESTAMP(0) から TIMESTAMP(6) は、Column.length の小数精度で TIMESTAMPVERSION として解決されるようになりました。以前は OTHER に戻りました。型付きタイムスタンプ変換、JDBC の読み取り/バインドと生成された TIMESTAMP(p) DDL はその精度を保持するようになりました。 DATETIMEは別タイプのままです。同じ登録は、MariaDB 10.x/11.x/12.x および Aurora MySQL 8.0/8.4 Dialectにも継承されます。 5.6.4 よりも古い MySQL は、非端数登録を保持します。

ベアモダン TIMESTAMP は、精度 0 (以前は null) で表され、TIMESTAMP(0) として出力されます。そのネイティブ型名と TIMESTAMPVERSION 型 ID は保持されます。精度のない既存のモデルは、最新のDialectでは依然として精度 0 を生成します。 TIMESTAMP(7) などの明示的にサポートされていない宣言は、サポートされるネイティブ型として一致しません。手動で作成されたモデル/他のデータベース タイプの一般的な精度の絞り込みポリシーは変更されません。

Null 許容のネイティブ TIMESTAMP 列は、明示的な NULL 修飾子を発行するようになりました。これを省略すると、古い MySQL サーバーが暗黙的な NOT NULL/デフォルト ルールを適用し、無効なゼロ デフォルトを持つ再作成されたテーブルを拒否する可能性があります。実際の MySQL 5.7 プローブは、修正前にその障害を再現しました。これは、共通ビルダー フックを通じて CREATE 列定義と ALTER 列定義の両方に適用されます。

ネイティブ TIMESTAMP ON UPDATE は、ベース MySQL ビルダーによって生成されます。これにより、CURRENT_TIMESTAMP(6) を正しく読み取ったが、再生成された DDL からサイレントにドロップした MariaDB ビルダー継承パスが修正されます。 MySQL 5.6.5+ の既存の一般的な日時 ON UPDATE 実装は保持されます。このパッチは、古い/共有ビルダー パスに DATETIME ON UPDATE サポートを追加しません。

## 実装/互換性 {#implementation--compatibility}

MySQL 固有の精度タイプは、TimestampType / PrecisionProperties を再利用し、論理タイプ TIMESTAMPVERSION を保持します。 TimestampVersionType、列挙型、共有 Boolean 変換、TINYINT オプション、およびデータベース タイプ サロゲートは変更されません。 DbDataTypeCollection.register はプロテクトからパブリックに拡張され、Dialectで特殊な型 **初期化中、型を解決する前** を登録できるようになりました。その登録ロジックは変更されていません。これはランタイム キャッシュ リフレッシュ API ではありません。コア内の新しいモジュールの依存関係やベンダー SQL は導入されません。

古いサイズのない TIMESTAMPVERSION クラスと登録は、古い MySQL Dialectに対して引き続き使用されます。精度対応サブタイプは、同じ JDBC タイムスタンプ値クラスとネイティブ TIMESTAMP 型名を持ちます。モデルの長さ/生成された SQL は、最新の TIMESTAMP 精度のために意図的に変更されています。共有設定や Schema XML 形式の変更は導入されません。

## 検証 {#verification}

回帰テストでは、MySQL 5.6.4/5.6.5/5.7/8.0/8.4/9 全体の精度 0..6、古い MySQL フォールバック、無効なネイティブ宣言、変換のマイクロ秒、NUMERIC TINYINT モードからの独立性、nullable および NOT NULL 定義、古いネイティブ TIMESTAMP ON をカバーします。 UPDATE および MariaDB/Aurora の継承された動作。精度が存在しない場合の古い MySql565 アサーションは、明示的な 0 に更新されました。小数部型のテストは、未変更の実装に対して OTHER で失敗しました。 Null 許容の DDL および MariaDB ON UPDATE の障害は、修正の前に回帰テストで個別に再現されました。

Java 25 およびオフライン リポジトリ ラッパーを使用して実行:

```
.\gradlew.bat :sqlapp-core-mysql:test --tests '*MySqlTimestampPrecisionTest' --tests '*MySql565Test' :sqlapp-core-mariadb:test --tests '*MariadbTimestampPrecisionTest' :sqlapp-core-aurora-mysql:test --tests '*AuroraMySqlTimestampPrecisionTest' --offline --console=plain
.\gradlew.bat :sqlapp-core:test :sqlapp-core-mysql:test :sqlapp-core-mariadb:test :sqlapp-core-aurora-mysql:test --offline --console=plain
```

Core の完全なスイートは、登録の可視性の変更後に渡されました。 3 つのDialectモジュール スイートは、後の SQL ビルダーの修正後に再実行されました。詳細なカウント: コア 1747 が合格。 MySQL 406 合格 / 4 スキップ、MariaDB 112 合格 / 4 スキップ、Aurora 27 合格。合計 2292 は合格しましたが、既存の 8 つの DB のみのジオメトリ テストはスキップされ、失敗はありませんでした。ローカル プローブ 成果物にはログが伴います。

使い捨て DB プローブ: MySQL 5.7.44/8.0.46/8.4.11 および MariaDB 10.5.29/11.4.12/11.8.8。コネクタ/J 9.7.0 および MariaDB コネクタ/J 3.5.9。明示的な Aurora 8.0/8.4 Dialectは、アップストリーム MySQL 8.0/8.4 でテストされます。プローブはメタデータを読み取り、CREATE TABLE を再生成して実行し、ネイティブ精度/ON UPDATE を再読み取り、ResultSetRowIteratorHandler を通じて行を読み取り、その後、通常の JDBC および LOAD DATA のコピーを SQL null セーフでチェックします。平等。値には、精度 0/3/6、.123456 マイクロ秒、DATETIME(6)、NULL、CURRENT_TIMESTAMP(6)、および ON UPDATE CURRENT_TIMESTAMP(6) が含まれます。 JVM および DB セッションは、明示的に UTC です。

プローブ ソース、ランナー、およびバージョンごとのログ: `C:/Users/satot/.codex/visualizations/2026/11/17/01a1e752-547f-7360-b6ee-49e6314aacb1/mysql-timestamp-fix/`。外部/実稼働データベースや永続ボリュームは使用されません。

## 残りの作業 {#remaining-work}

- TIMESTAMPVERSION には、暗黙的な共有 TIMESTAMP サロゲートがありません。サポートされているターゲットDialectについては、以下の明示的な列移行 API を使用してください。
- MariaDB 5.x は古い基本Dialectパスを使用し、ここでは部分的な TIMESTAMP 登録を受け取りません。以前の 5.3 機能境界をサポートするには、バージョン固有のDialect/リゾルバーを個別に変更する必要があります。 5.x ローカル イメージは使用できません。プレーン ネイティブ TIMESTAMP は、依然として明示的な NULL/ON UPDATE の恩恵を受けています。
- 実際の AWS Aurora、MySQL 5.6、MySQL 9 および MariaDB 12 DB の実行は利用できません。サポートされている場合、その継承/バージョン境界にはユニット カバレッジがあります。
- セッション間のタイムゾーンの違いと DST の移行には引き続きライブ テストが必要です。

## JVM とセッションのタイムゾーンが一致しません {#jvm-and-session-time-zone-mismatch}

アジア/東京 JVM、UTC データベース セッション、および `connectionTimeZone=UTC&preserveInstants=true` で構成された MySQL コネクタ/J 9.7.0 を使用すると、同じセッション内のコピーで、MySQL 5.7、8.0、および 8.4 で 2 つの相違点が再現されました。どちらのパスもマイクロ秒を保持しました。

 | パス | ネイティブ TIMESTAMP(6) | DATETIME(6) | 
|---|---|---|
 | JDBC 行の読み取りとバインド | 保存済み | −9時間ずらし | 
 | LOAD DATA LOCAL | +9 時間シフト | 保存済み | 

MariaDB 10.5、11.4、および 11.8 上の MariaDB コネクタ/J 3.5.9 を使用すると、同じプローブで、JDBC ではソースとターゲットの差は観察されず、LOAD DATA では両方のタイプで +9 時間の差が観察されました。これらの比較では、ソースとターゲットの読み取りに同じドライバーとセッションを使用します。

JDBC は、Java タイムスタンプをバインドするときにタイムゾーン ルールを適用します。 LOAD DATA は代わりに、バルク エンコーダーによって生成されたテキストを受信し、それを宛先セッションで解釈します。 [コネクタ/J時刻基準](https://dev.mysql.com/doc/connector-j/en/connector-j-time-instants.html)を参照してください。以前の UTC-JVM/UTC セッション プローブは、テストされた値の両方のパスを検証しました。一般的な修正では、ネイティブ TIMESTAMP のインスタントと DATETIME の壁時計フィールドを保存する必要があります。これには、両方のパスにわたる表現とターゲット セッションのタイムゾーン処理を定義する必要があります。

MySQL および Aurora MySQL の場合、JDBC DATETIME バインダーは、小数秒を含む `java.sql.Timestamp` 値を壁時計テキストとして送信するようになりました。 MySQL ファミリ リーダーは、ドライバーから `LocalDateTime` を要求し、それを既存の JDBC タイムスタンプ行表現に変換するようになりました。 MariaDB は同じリーダーとバインダーを使用します。これにより、JDBC およびバルク エンコーダーを通じてローカル フィールドが保存されます。 DATETIME が JVM DST ギャップに該当し、変換によって別の時間に正規化される場合、リーダーは SQL 状態 22007 を発生させます。

### LOAD DATA およびバルク UPSERT {#load-data-and-bulk-upsert}

宛先セッションが `+00:00` などの数値オフセットを報告すると、ネイティブ ローダーは、そのオフセットを使用してネイティブ TIMESTAMP 列の `java.sql.Timestamp` 値をフォーマットします。これにより、秒の小数部も含め、Java 値で表される瞬間が保存されます。書き込み可能なネイティブ TIMESTAMP 列が存在する場合、ローダーはロードごとにオフセットを 1 回読み取ります。ストリームが値を読み取るときにテキストとして表される値は、以前のエンコーディングを保持します。通常の `Row.put` API は、ロードする前に入力テキストを `Timestamp` に変換できます。その場合、結果のインスタントが使用されます。 MySQL 8.0.19+ およびサポートされている Aurora Dialectは、宛先セッション設定に関係なく、明示的な `+00:00` 値を送信します。また、バルク UPSERT は、ターゲットに割り当てるときにステージング TIMESTAMP を明示的な UTC テキストとして投影し、ローカル フィールドが一致する場合でも個別のインスタントを保持します。以前の MySQL および MariaDB は、明示的なオフセットに数値オフセット パスを使用し、固定の UTC 名 `UTC` および `Etc/UTC` を使用しました。 DATETIME リーダーの修正により、テストされた UTC セッションにおける MariaDB の一括不一致も解決されます。

ローカルのUTCセッションによる検証では、MySQL 5.7/8.0/8.4、MariaDB 10.5/11.4/11.8、およびアップストリームのMySQL 8.0/8.4上のAurora Dialectで、直接ロードと、一致する行・一致しない行の両方を含むバルクUPSERTを確認しました。UPSERTの検査は、NULLと秒の小数部を含め、通常のTIMESTAMP列とDATETIME列を対象としています。

MySQL 8.4 と `America/New_York` では、立ち下がり遷移中に 1 時間離れた 2 つの瞬間が両方とも 01:30:00.123456 として表示されます。直前に保存されたローカル テキストを 2 回挿入します。明示的な UTC パスは、直接ロード、および `America/New_York` および `SYSTEM` 上の MySQL 8.0/8.4 およびこれらのサーバー上の Aurora Dialectでの UPSERT についてテストされました。以前の MySQL および MariaDB の場合は、明示的な数値セッション オフセットまたは固定 UTC 名のいずれかを使用して、一括ロードを即時に保存します。 MySQL 5.7 および MariaDB 10.5/11.4/11.8 は警告 1265 を発行し、オフセット接尾辞のみが異なる入力に対して同じ値を保存しました。 DST の名前付きゾーン、または `SYSTEM` をレポートするセッションでは、ネイティブ タイムスタンプをロードする前に明示的なセッション設定が必要です。

これらのセッションの場合は、宛先接続に `@@session.time_zone` を保存し、ロードする前に `SET SESSION time_zone = '+00:00'` を実行します。ステージングからターゲットへの転送を含む、バルク UPSERT 全体を通じて UTC を維持します。失敗時を含め、操作後に同じ接続上で保存された設定を復元します。復元が失敗した場合は、接続をプールに返さずに破棄します。この手順では、入力 JDBC タイムスタンプ値がすでに正しい瞬間を表していることを前提としています。

セッションのタイムゾーン管理は呼び出し側の責任です。ローダーはセッション設定を変更したり、その設定に基づいてロードを拒否したりしません。

検証済みの回避策としては、UTC で JVM を実行し、ソース セッションと宛先セッションの両方を UTC に設定し、JDBC ドライバーがそれらのセッションを UTC として解釈するようにします。これは、元のラウンドトリップ プローブで使用される構成です。 MySQL ファミリのバルク UPSERT もステージングテーブルに LOAD DATA を使用するため、同じ注意事項がそのパスに適用されます。

JDBC バッチへの自動切り替えにより、実行コントラクトが変更されます。現在の JDBC バッチ エグゼキューターはネイティブの一括トランザクション オプション `useTransaction=true` を拒否し、一括 UPSERT はステージングのためにネイティブ プロバイダーを直接呼び出します。フォールバックでは、トランザクションの所有権を保持し、ステージングと直接挿入をカバーする必要があります。

推奨されるネイティブ設計は、読み取り境界でローカルの日付/時刻値から瞬間を区別し、それぞれを個別にエンコードすることです。インスタントには、夏時間の重複中に一意を維持する宛先表現が必要です。任意のセッション ゾーンでエポック秒を `FROM_UNIXTIME` でフォーマットしても、その保証は提供されません。 [MySQL 日付と時刻関数のリファレンス](https://dev.mysql.com/doc/refman/8.4/en/date-and-time-functions.html)を参照してください。互換性テストでは、従来のテキスト入力、小数秒、null、さまざまなソースおよび宛先セッション、DST のギャップとオーバーラップ、および直接ロードと段階的ロードの両方をカバーする必要があります。

## 一次参考文献 {#primary-references}

- https://dev.mysql.com/doc/refman/8.4/en/fractional-seconds.html
- https://downloads.mysql.com/docs/refman-5.6-en.pdf (5.6.4 からの小数サポート)
- https://dev.mysql.com/doc/refman/8.4/en/datetime.html
- https://mariadb.com/docs/server/reference/data-types/date-and-time-data-types/timestamp

## 別のDialectへの明示的な移行 {#explicit-migration-to-another-dialect}

```java
var result = ColumnMigration.convert(mysqlTimestampColumn, postgresDialect);
Column targetColumn = result.requireComplete();
```

`ColumnMigration` は `com.sqlapp.data.db.dialect` 内にあります。ターゲットDialectに提案を求め、ソース列をそのまま残します。 PostgreSQL は、ネイティブ MySQL ファミリ `TIMESTAMP` 列をソース精度で `TIMESTAMPTZ` にマップします。現時点のデフォルトを `statement_timestamp()` にマップし、[ステートメントの開始時間](https://www.postgresql.org/docs/current/functions-datetime.html#FUNCTIONS-DATETIME-CURRENT) を使用します。

ソース タイム ゾーンまたは手動変換を必要とするデフォルトについては `result.issues()` を、トリガーまたはアプリケーション ロジックを必要とする `ON UPDATE` については確認してください。 `requireComplete()` は不完全な提案を拒否します。 `result.candidate()` は検査と手動完了に利用できます。ルールのないターゲットは問題を返します。この API は列定義を変換します。呼び出し元は、結果の列をターゲット モデルに追加し、行データ、トリガー、依存制約を個別に処理します。

 | 対象となるDialect | 提案型 | 現時点のデフォルト | 
|---|---|---|
 | PostgreSQL | TIMESTAMPTZ(p) | `statement_timestamp()` | 
 | Oracle | TIMESTAMP(p) WITH TIME ZONE | `SYSTIMESTAMP` | 
 | SQL Server 2008以降 | DATETIMEOFFSET(p) | `SYSDATETIMEOFFSET()` | 
 | H2, HSQLDB 2.x, Vertica | TIMESTAMP(p) WITH TIME ZONE | 要レビュー | 
 | Firebird 4以降 | TIMESTAMP WITH TIME ZONE、固定 4 小数桁 | 要レビュー | 
 | DuckDB | TIMESTAMPTZ、固定 6 小数桁 | 要レビュー | 

固定ターゲット精度がソースと異なる場合、API はその違いを報告します。ターゲットがソース精度を保存できない場合、候補は省略されます。 SQLite など、承認されたネイティブ マッピングのないDialectでは、使用可能なルールがないと報告されます。ゾーンのないタイムスタンプにフォールバックする変換はありません。 Oracle および SQL Server に対して選択された現在時間関数は、ターゲット サーバー クロックを使用します。それらの評価動作はターゲット エンジンに従います。自動更新式では、依然として各ターゲットでの明示的な移行決定が必要です。

ストレージ制限は、[Firebird 言語リファレンス](https://firebirdsql.org/file/documentation/html/en/refdocs/fblangref40/firebird-40-language-reference.html) および [DuckDB タイムスタンプ リファレンス](https://duckdb.org/docs/current/sql/data_types/timestamp.html) によって決まります。

クロスDialect回帰テストでは、生成された型、既定の変換、サポートされていないバージョンと精度の境界をチェックします。また、埋め込まれた HSQLDB および DuckDB で変換された型を実行し、同じインスタントの異なるオフセットが 6 つの小数点以下の桁と等しいかどうかをチェックします。
