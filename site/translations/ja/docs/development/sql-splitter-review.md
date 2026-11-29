# SQL スプリッターのレビュー {#sql-splitter-review}

## PostgreSQL {#postgresql}

ドル引用符は、PostgreSQL 8.0 以降で使用できる字句構文です。匿名 DO ブロックは、9.0 以降で使用できます。参照: [8.0 文字列の構文](https://www.postgresql.org/docs/8.0/sql-syntax.html) および [9.0 DO](https://www.postgresql.org/docs/9.0/sql-do.html)。リゾルバーは、古いバージョンのフォールバック動作も含めて変更されません。パーサー テストは、8.0、8.2、8.4、9.0、9.6、15、および 18 のリゾルバー選択をカバーします。 DO のケースは、9.0 以降に適用されます。分割ではサーバーの機能は検証されません。

PostgreSQL トークナイザーは、ドル引用符、通常の文字列、E 文字列、引用符で囲まれた識別子、およびコメントをソース順にマークするようになりました。これらの範囲内のセミコロンはステートメントを分割できません。ドルタグでは大文字と小文字が区別されます。識別子に埋め込まれたタグはリテラルを開きません。ブロックコメントは入れ子になる場合があります。終了引用符、タグ、ブロック コメントが欠落していると、部分的な SQL 境界ではなくエラーが発生します。既存の CREATE FUNCTION フィクスチャは引き続き回帰テストです。これは、ステートメント固有の正規表現を追加せずに、式内の CREATE PROCEDURE 本体とドル リテラルもカバーします。

通常の文字列は、デフォルトで二重引用符エスケープを使用します。明示的な E 文字列は、さらにバックスラッシュ エスケープをサポートします。デフォルト以外の初期クォートは、以下で説明する固定セッション ポリシーを通じて利用できます。このスプリッターを継承する PostgreSQL 派生のDialectも語彙修正を継承します。すべての派生データベースで DO のサポートが確立されるわけではありません。

## その他のDialect {#other-dialects}

共有トークナイザーを確認したところ、off-by-one エラーが見つかりました。区切り文字の後、さらに 1 文字が消費されました。したがって、`SELECT 1;SELECT 2` は 2 番目の SELECT の S を失いました。共有修正では、カスタムの複数文字区切り文字を含め、その文字が保持されます。コア テストと MySQL、DB2、Firebird、および H2 テストは、隣接するステートメントをカバーします。Dialectの解決、SQL ファクトリーまたはメタデータ API の変更は必要ありません。保護されたトークナイザー フックは、新しいパブリック設定を必要とせずに、引用/コメントの認識とマーカーの登録を提供します。

 | Dialect | 境界戦略の見直し | 
| --- | --- |
 | MySQL / MariaDB | DELIMITER ディレクティブ。 MariaDB は MySQL の動作を継承します | 
 | DB2 | --#SET TERMINATOR ディレクティブ | 
 | Firebird | SET TERM ディレクティブ | 
 | SQL Server / サイベース | GO バッチと繰り返し数。パートはバッチです | 
 | Oracle | スラッシュで終了する匿名 PL/SQL およびストアド プログラムの処理 | 
 | HSQLDB | 複合ルーチンブロック追跡 | 
 | SQLite | 専用のトリガーと引用符付きトークンスキャナー | 
 | H2 | 通常の SQL および ALIAS ボディ内のドルで囲まれたリテラル | 
 | SAP HANA | CREATE/ALTER 処理と匿名 DO ブロック追跡 | 
 | Vertica | CREATE/ALTER ブロック認識 | 
 | スパナ | 共有セミコロントークナイザー | 

共通スキャナは、引用符で囲まれたトークンとコメントをソース順に認識します。インライン コメントはセミコロンを保護し、二重引用符で囲まれたトークンは不透明になります。Dialectは、コアにベンダー条件を配置するのではなく、保護されたフックを使用して引用フォームとコメント ルールを追加します。既存の保護されたエントリ ポイントはそのまま残ります。シリアル化されたモデルや依存関係の変更は必要ありません。初期引用ポリシーは、所有するDialectスプリッターのオプションの追加プロパティです。

SQL Server と Sybase は、引用符で囲まれたトークン (括弧で囲まれた識別子を含む) およびネストされたコメント内の GO を無視します。 GO の繰り返しでは、安定したバッチ スナップショットが使用されます。解析ごとの状態がリセットされるため、同じスプリッターを再利用できます。 MySQL および MariaDB は、バッククォート識別子、通常の/二重引用符で囲まれた文字列内のバックスラッシュ エスケープ、およびインライン # コメントを認識します。 MySQL -- コメントには次の空白が必要です。未使用の従来の --//@UNDO 規則は特別なディレクティブとして扱われません。古いフィクスチャは通常の MySQL コメントを使用するようになりました。引用符で囲まれた文字列内の DELIMITER テキストは区切り文字を変更しません。

Oracle q/Q および nq/NQ 引用符は、ペアになった []、()、{}、および <> 区切り文字と、空白以外の任意の区切り文字をサポートします。 H2 のドル引用符は、ALIAS ステートメントの外側を含めて語彙的です。終了引用符、ドル区切り記号、およびブロック コメントが欠落していると、部分的な分割結果が返される前に失敗します。 SAP HANA 匿名 DO ブロックは、パラメーター、ネストされた BEGIN/END、IF、WHILE、FOR、および CASE 構造を保持します。彼らの引用とコメントは共通のスキャナーを使用します。欠落しているブロックの端が報告されます。

変更は、各Dialectの既存のスプリッター エントリ ポイントに適用されます。リゾルバーは変更されません。パーサー回帰ケースは、H2 1.4/2.0/2.2/2.3、Oracle 9 通常の文字列と 10g/11g/19c/23ai 代替引用符、MariaDB 10/11/12 および SAP HANA 1 通常の SQL プラス HANA をカバーします。 2/クラウド匿名ブロック。分割はサーバーの機能を検証するものではありません。 HANA 匿名ブロック構文は、[HANA 2.0 SQLScript リファレンス](https://help.sap.com/doc/6254b3bb439c4f409a979dc407b49c9b/2.0.00/en-us/sap_hana_sql_script_reference_en.pdf)、[H2 文法](https://h2database.github.io/html/grammar.html) の H2 ドル リテラル、および [Oracleリファレンス](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/Literals.html) の Oracle 代替引用符に文書化されています。

これは、網羅的な SQL 文法検証ではありません。既存の CREATE/ALTER ブロック ヒューリスティックとクライアント ディレクティブには依然として制限があります。 SQL 実行効果、トランザクション状態、ルーチン、および動的 SQL は解釈されません。引用符は各入力セグメント内で固定されたままでなければなりません。

外部データベースは使用されず、メタデータ クエリ、依存関係、パブリック構成、生成された移行成果物も変更されません。

## 初期検証 (2026-10-25) {#initial-verification-2026-10-25}

Java 21 およびリポジトリ Gradle Wrapper は、次の選択されたオフライン スコープを正常に完了しました (54 テスト、結果の JUnit レポートでは失敗/エラーはありませんでした)。

- `:sqlapp-core:test --tests '*SqlSplitterTest'`
- `:sqlapp-core-{postgres,mysql,db2,firebird,h2,hsql,oracle,sqlserver,sybase,sqlite,spanner,saphana,virtica}:test --tests '*SqlSplitterTest'` (各モジュールは個別の Gradle タスクとして渡されました)。
- PostgreSQL 追加: `--tests '*resolver.DialectResolverTest'`。
- `:sqlapp-command:test --tests '*MigrationSqlInspectionTest'`.
- `:sqlapp-swing:test --tests '*SqlBoundaryPreviewTest' --tests '*SqlSplitPreviewPanelTest'`.

焦点を当てた PostgreSQL スプリッター スイートが最初に実行されました。最初の試行では、無効な既定の JAVA_HOME、増分コンパイルの失敗、一時的な Sybase クラスのロードの失敗、および誤ってエンコードされた新しい Unicode テスト フィクスチャが発生しました。有効なローカル Java 21 ランタイム、完全な再コンパイル、再実行、および UTF-8 ソース エンコーディングにより、これらの問題が解決されました。最後の結合呼び出しは成功しました。完全なモジュール スイートや外部データベース テストは実行されませんでした。生成されたファイルは意図的に変更されていません。ビルド出力は、Gradle チェックによってのみ生成されました。

## 追加のDialect検証 (2026-10-25) {#additional-dialect-verification-2026-10-25}

最終結果: BUILD SUCCESSFUL; 122 は、17 モジュール全体でテストを行い、分離された JUnit レポートで障害、エラー、スキップはありません。

フォローアップの実行では、再現された非 PostgreSQL エラー、デフォルトおよびレガシー リゾルバー パス、不完全な語彙トークン、空の入力、および既存の全行コメント拡張ポイントがカバーされます。選択されたオフライン スコープは次のとおりです。

- `:sqlapp-core:test --tests 'com.sqlapp.data.db.dialect.util.*Test'`.
- `mysql`、`mariadb`、`h2`、`hsql`、`sqlserver`、`sybase`、`oracle`、`saphana`、`postgres`、`db2`、`firebird`、`sqlite`、`spanner`、および`virtica`: `:sqlapp-core-<module>:test --tests '*SqlSplitter*Test' --tests '*resolver.*Test'`。
- `:sqlapp-command:test --tests '*MigrationSqlInspectionTest'`.
- `:sqlapp-swing:test --tests '*SqlBoundaryPreviewTest' --tests '*SqlSplitPreviewPanelTest'`.

すべてのコマンドは、リポジトリ Gradle ラッパーとローカル Java 21 ランタイムを使用します。通常のビルド出力では、検証中にクラス ファイルの消失が発生しました。最後の実行では、生成された init スクリプトと別のプロジェクト キャッシュを使用して、出力を `build/splitter-verification/outputs/<project>` に置きます。コアのコンパイルは、最終検証のための増分コンパイルなしで強制的に行われます。これらは検証専用の出力であり、リポジトリのビルド設定の変更ではありません。

中間実行では、新しいテストでの誤った空白の期待、時代遅れの --//@UNDO フィクスチャ、従来の全行コメント フックを保持する必要性、空入力の null 行回帰が検出されました。フィクスチャは通常のコメントに変換され、スキャナが修正され、明示的な回帰が追加されました。外部データベースのテストや完全なモジュール スイートは実行されませんでした。既存の SQLite 再作成テストは、組み込みデータベースのみを使用します。生成された移行成果物は意図的に変更されていません。

## セッション引用ポリシーを修正 {#fixed-session-quoting-policy}

解析では、1 つの明示的な初期引用ポリシーが使用されます。既定では以前の動作が維持されます。PostgreSQL 通常の文字列は標準の引用符を使用します。 MySQL/MariaDB の通常の文字列はバックスラッシュ エスケープを使用し、二重引用符は文字列です。ネイティブ PostgreSQL は、デフォルトを 9.1 の標準引用符に変更しました。レガシーセッションまたはデフォルト以外のセッションでは、バージョンのみの推測に依存するのではなく、初期ポリシーを設定する必要があります。 [PostgreSQL 9.1 の変更](https://wiki.postgresql.org/wiki/What%27s_new_in_PostgreSQL_9.1) および [MySQL 文字列リテラル](https://dev.mysql.com/doc/refman/8.0/en/string-literals.html) を参照してください。

デフォルト以外の固定モードのセグメントの場合:

```java
MySqlSqlSplitter mysql = (MySqlSqlSplitter) mysqlDialect.createSqlSplitter();
mysql.setNoBackslashEscapes(true); // NO_BACKSLASH_ESCAPES
mysql.setAnsiQuotes(true);        // ANSI_QUOTES
var mysqlParts = mysql.parse(sql);

PostgresSqlSplitter postgres = (PostgresSqlSplitter) postgresDialect.createSqlSplitter();
postgres.setStandardConformingStrings(false); // legacy/non-default escaping
var postgresParts = postgres.parse(sql);
```

一致する `isNoBackslashEscapes()`、`isAnsiQuotes()`、および `isStandardConformingStrings()` ゲッターは、構成されたポリシーを公開します。構成は、解析呼び出しが繰り返されても保持されます。解析によってこれらのプロパティは変更されません。明示的な PostgreSQL E 文字列は、どちらのポリシーでもバックスラッシュ エスケープを保持します。 ANSI_QUOTES の下の MySQL 二重引用符で囲まれた識別子とバックティック識別子は、文字列のバックスラッシュ エスケープを使用しません。

スプリッターは、認識された sql_mode 割り当て (複数変数 SET ステートメントおよび MySQL/MariaDB 実行可能コメントを含む)、standard_conforming_strings の PostgreSQL SET/RESET、RESET ALL および DISCARD ALL を拒否します。また、検出では、その設定をターゲットとする set_config 呼び出し、またはターゲットがプレーンでエスケープされていない定数文字列ではない set_config 呼び出しも拒否されます。無関係な設定に対する既知の呼び出しは引き続き許可されます。同様のテキストを含むコメント、文字列リテラル、および引用符で囲まれた識別子は、設定変更には含まれません。実行可能コメントのバージョン条件は実行されません。これらのコメント内の潜在的なモード割り当ては保守的に拒否されます。

このエラーは呼び出し元に、スクリプトを固定モードのセグメントに分割し、各セグメントの実際の初期モードを構成するように指示します。モード変更ステートメントは個別に処理します。初期モードを設定しても、これらのステートメントの解釈は選択されません。スプリッターは、SET 式をサイレントに評価したり、トランザクション境界の後にセッション状態を復元したり、サーバー/グローバルのデフォルトを推測したりすることはありません。引用に関係のない通常の設定は保持されます。これらのチェックに使用されるコールバックは、保護されたトークナイザー拡張機能です。データベース固有の検証は、所有するDialectモジュール内に残ります。

これは、以前はチェックされていなかったセッション モード ステートメントに対する意図的な互換性の変更です。これらのステートメントは、潜在的に間違った境界を返すのではなく、失敗するようになりました。既存のデフォルト モード入力とパブリック設定形式は変更されません。オプションのDialectスプリッター プロパティのみが追加されました。コマンド/GUI プレビューでは引き続きデフォルトが使用され、これらのエラーが表示されます。アドバンスト モードのコントロールは公開されません。これらのポリシーが必要な発信者は、Dialectスプリッター API を使用します。プロシージャ本体、動的に実行される SQL、またはサーバー側ルーチンの内部に隠された効果は、オフラインの字句スプリッターでは推論できません。呼び出し元は、送信されたセグメント全体で実際のセッションの引用が固定されたままであることを確認する必要があります。

## セッションポリシーの検証 (2026-10-25) {#session-policy-verification-2026-10-25}

最終集計: 17 モジュール全体にわたる 129 が選択したテスト。分離された JUnit レポートでは失敗、エラー、スキップはありません。 Java 21 およびリポジトリ Gradle Wrapper が使用されました。集中的な実行では、最初にコア トークナイザー ユーティリティと MySqlSqlSplitterSessionPolicyTest および PostgresSqlSplitterSessionPolicyTest に合格しました。

この広範な実行では、上記の追加のDialect検証と同じスコープが使用されました (`*SqlSplitter*Test` には、新しいセッション ポリシー テストも含まれています)。 MySQL/MariaDB 初期モード、再利用、設定変更の拒否、実行可能コメント、および false 陽性のケースを含む、コアから PostgreSQL までのスコープが正常に完了しました。その後、DB2 の完全なテストソースのコンパイルは進行を停止しました。特定された Java 21 デーモン スレッドは、javac Types.lub/merge/intersect 型推論フレームを繰り返し報告しました。この検証クライアントのラッパーとデーモンのみが停止されました。

残りの正常な呼び出しには以下が含まれます。

- DB2、Firebird、SQLite、スパナ、および Vertica スプリッタおよびリゾルバのテスト。
- MigrationSqlInspectionTest (セッション設定のエラー伝播を含む)。
- SqlBoundaryPreviewTestとSqlSplitPreviewPanelTest。

生成された検証初期スクリプトは、実行用に選択されたテストと一致するように、DB2 compileTestJava ソースを `**/util/*SqlSplitter*Test.java` および `**/resolver/*Test.java` に制限しました。この回避策では、DB2 製品またはテスト ソースは変更されませんでした。残りの呼び出しは BUILD SUCCESSFUL で完了しました。完全な DB2 テスト コンパイルと完全なモジュール スイートは検証済みとして主張されていません。最初の init スクリプトの試行では初期のタスク ルックアップが使用され、テストの前に失敗しました。遅延タスク構成により修正されました。

検証出力と初期スクリプトは、無視された `build/splitter-verification/` ディレクトリに残ります。リポジトリのビルド設定、依存関係のバージョン、生成された移行成果物、または外部データベースは変更されませんでした。

## DB2 コンパイルのフォローアップ (2026-10-25) {#db2-compilation-follow-up-2026-10-25}

以前のコンパイルの停止は再発しませんでした。アノテーション処理を無効にしたすべての DB2 テスト ソースのスタンドアロン Java 21 コンパイルが正常に完了しました。異種の関数/プロシージャおよびビュー/Mview リストの小さなプローブも正常にコンパイルされたため、推測的な型推論ソースの修正は行われませんでした。元の失速の原因は不明のままです。

DB2 テストソース フィルターなしで生成された init スクリプトを使用して、リポジトリ Gradle ラッパーは完全な `:sqlapp-core-db2:compileTestJava` テストと選択されたスプリッター/リゾルバー テスト (7 テスト) を完了しました。その後、完全な DB2 モジュール スイートが合格しました。70 クラスの 257 テスト、失敗、エラー、スキップはありませんでした。どちらの実行でも、Java 21、分離されたビルド出力とプロジェクト キャッシュ、および `--offline` を使用しました。このフォローアップでは、外部データベースへのアクセスやパブリック API、製品ソース、リポジトリのビルド設定は変更されませんでした。

コマンド (JAVA_HOME をインストールされた Java 21 ランタイムに設定):

```powershell
.\gradlew.bat :sqlapp-core-db2:test --tests '*SqlSplitter*Test' --tests '*resolver.*Test' --init-script build/splitter-verification/full-db2.gradle --project-cache-dir build/splitter-verification/cache --offline --console=plain
.\gradlew.bat :sqlapp-core-db2:test --init-script build/splitter-verification/full-db2.gradle --project-cache-dir build/splitter-verification/cache --offline --console=plain
```

これは、以前の完全 DB2 コンパイル検証の制限に取って代わります。影響を受ける他のモジュールと外部データベースのテストの完全なスイートは実行されないままです。フルスイートのログは無視される `build/splitter-verification/db2-full-suite.log` にあります。

## フルモジュールスイートの検証 (2026-10-26) {#full-module-suite-verification-2026-10-26}

17 でレビュー済みのすべてのモジュールは、完全なテスト スイートの実行に成功しました。5,245 テスト、失敗、エラー、スキップはゼロで、分離された JUnit XML レポートからカウントされます。この集計には、以前の 257 テスト DB2 の実行が含まれています。新しい 16 モジュールは、4,988 テストをカバーして実行されます。これらのカウントは、検証カバレッジの以前に選択されたテスト範囲を置き換えます。これらは、それに追加する独自のテストではありません。このフォローアップ中に実装の変更は必要ありませんでした。パブリック API と構成形式は変更されていません。

 | モジュール | テスト | 
| --- | ---: |
 | sqlapp-コア | 1226 | 
 | sqlapp-コマンド | 627 | 
 | sqlapp-スイング | 168 | 
 | sqlapp-コア-mysql | 291 | 
 | sqlapp-コア-マリアDB | 52 | 
 | sqlapp-コア-postgres | 305 | 
 | sqlapp-コア-オラクル | 514 | 
 | sqlapp-コア-SQLサーバー | 163 | 
 | sqlapp-コア-sybase | 33 | 
 | sqlapp-コア-サファナ | 113 | 
 | sqlapp-コア-h2 | 287 | 
 | sqlapp-コア-hsql | 166 | 
 | sqlapp-コア-ファイアバード | 162 | 
 | sqlapp-コア-sqlite | 811 | 
 | sqlapp-コア-スパナ | 40 | 
 | sqlapp-コア-virtica | 30 | 
 | sqlapp-コア-db2 | 257 | 

Java 21 およびリポジトリ Gradle ラッパーは、成功した完全な DB2 実行と同じ生成された分離初期スクリプトで使用されました。テストソースのフィルタリングは適用されませんでした。外部データベース接続は使用されませんでした。これらのユニット スイートでのデータベースの実行では、埋め込み H2/HSQLDB/SQLite またはテスト ダブルが使用されます。一時テスト ファイルと分離されたビルド出力は検証成果物です。移行成果物、依存関係のバージョン、リポジトリのビルド設定は変更されませんでした。

次の 3 つの呼び出しはすべて、BUILD SUCCESSFUL を完了しました (JAVA_HOME は、インストールされている Java 21 ランタイムに設定されます)。

```powershell
.\gradlew.bat :sqlapp-core-mysql:test :sqlapp-core-mariadb:test :sqlapp-core-postgres:test :sqlapp-core-oracle:test :sqlapp-core-sqlserver:test :sqlapp-core-sybase:test :sqlapp-core-saphana:test --init-script build/splitter-verification/full-db2.gradle --project-cache-dir build/splitter-verification/cache --offline --console=plain --continue
.\gradlew.bat :sqlapp-core-h2:test :sqlapp-core-hsql:test :sqlapp-core-firebird:test :sqlapp-core-sqlite:test :sqlapp-core-spanner:test :sqlapp-core-virtica:test --init-script build/splitter-verification/full-db2.gradle --project-cache-dir build/splitter-verification/cache --offline --console=plain --continue
.\gradlew.bat :sqlapp-core:test :sqlapp-command:test :sqlapp-swing:test --init-script build/splitter-verification/full-db2.gradle --project-cache-dir build/splitter-verification/cache --offline --console=plain --continue
```

ログは、無視された `build/splitter-verification/` ディレクトリ (`dialect-full-suites.log`、`remaining-dialect-full-suites.log`、および `shared-full-suites.log`) の下にあります。機械可読カウントは `full-suite-summary.json` です。 Gradle は非推奨の警告を報告しました。彼らはこれらの実行に失敗しませんでした。これは、これらのモジュールの未実行のフル スイートに関する以前の制限に取って代わります。他のリポジトリ モジュールと実際の外部サーバー/バージョンの統合テストは、この検証範囲外のままです。
