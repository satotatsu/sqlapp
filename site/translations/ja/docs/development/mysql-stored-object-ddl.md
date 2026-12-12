# MySQL 格納オブジェクト DDL {#mysql-stored-object-ddl}

PostgreSQL Dialectのストアド オブジェクト ファクトリは、完全な実行可能 `definition`、または個別にモデル化された引数と特性を備えた `statement` 本体という 2 つの再作成パスの参照を提供します。 MySQL は、関数とプロシージャの両方のパスをたどるようになりました。トリガーは、共有トリガー ファクトリを通じて完全な定義をすでに受け入れています。

## よくある使い方 {#common-usage}

既存の Schema モデルと工場出荷時のレジストリを使用します。新しい構成やモジュールの依存関係は必要ありません。

```java
var dialect = DialectResolver.getInstance().getDialect("MySql", 8, 4, 0);
var function = new Function("constant_value");
function.setDialect(dialect);
function.getReturning().setDataType(DataType.INT);
function.setDeterministic(true);
function.setSqlDataAccess("NO SQL");
function.setSqlSecurity(SqlSecurity.Invoker);
function.setStatement("RETURN 1");
var operations = dialect.createSqlFactoryRegistry().createSql(function, SqlType.CREATE);
```

関数本体は、特性とインライン コメントの後に一度発行されます。明示的な決定論では、`DETERMINISTIC` または `NOT DETERMINISTIC` が生成されます。値が指定されていない場合、句は省略されたままになります。関数とプロシージャは両方とも、MySQL `SQL SECURITY DEFINER` / `SQL SECURITY INVOKER` 構文を出力します。

モデル化されたコンポーネントでは完全に表現できない高度な宣言の場合は、`definition` を完全な実行可能な CREATE ステートメントに設定します。これは、本体、引数、特性よりも優先されます。オブジェクトの名前を変更する場合は、その定義に埋め込まれた名前を編集する必要があります。ファクトリでは、クライアント側の `DELIMITER` コマンドは追加されません。通常どおり、JDBC を通じて返された操作を実行します。

モデル化された MySQL トリガーには、1 つの `INSERT`、`UPDATE`、または `DELETE` イベントと、`BEFORE` または `AFTER` タイミングが必要です。サポートされていないイベント、欠落しているイベント、複数のイベント、および無効なタイミングは、無効な SQL を生成したり、1 つのイベントだけをサイレントに保持したりするのではなく、実用的な例外で失敗するようになりました。完全なトリガー定義はコンポーネントの生成をバイパスします。

### コンポーネントの検証とターゲット ID をトリガーする {#trigger-component-validation-and-target-identity}

モデル化されたトリガーには、空白以外の名前、ターゲット テーブル、および本体も必要です。省略された方向は ROW を意味します。明示的な方向は ROW である必要があります。 WHEN/actionCondition、無効状態、およびカスタム OLD/NEW 行エイリアスは、サイレントに省略されたり、アクティブな無条件トリガーに変換されたりするのではなく、明らかに失敗します。必要に応じて、条件付きロジックを本体内に配置します。完全な定義は、これらのコンポーネント チェックよりも優先されます。

ON ターゲットは、モデルがそのスキーマまたはトリガーのスキーマを提供するたびにスキーマ修飾されます。ターゲット テーブル スキーマのみの場合、装飾されたトリガー名は、モデルを変更することなく、同じ明確なスキーマを使用します。明示的に異なるトリガー/テーブル スキーマ名を指定すると失敗します。両方の ID に同じ解決されたスキーマ スペルを使用します。 decorateSchemaName オプションは引き続きトリガー名の装飾を制御します。どちらのスキーマも指定されていない場合は、通常の現在のデータベース解決が引き続き利用可能です。

これらのチェックは、MariaDB によって継承された MySQL ファクトリ内にあります。本文の解析、PostgreSQL トリガー条件の変換、クライアント DELIMITER コマンドの導入、またはメタデータ クエリ/バージョン解決の変更は行いません。ステートメントの制限、SQL モード、トリガーの実行順序、および権限については、引き続き個別の処理が必要です。

フォローアップでは、リポジトリ ラッパーと認可された一時的な Java 25 ツールチェーン オーバーライドを使用して、フォーカスされたトリガー、定義者ラウンドトリップ、および継承された MariaDB テストを実行しました。 12 の新しい MySQL ケースは、5.1/5.5/5.7/8.x/9.x、必須コンポーネント、サポートされていない条件/方向/状態/エイリアス、スキーマ解決、装飾、および完全定義の優先順位をカバーします。継承されたMariaDBトリガーケースも合格しました。最初の無効モデル テストでは、setTableName(null) が既存の参照をクリアしたと誤って想定されました。名前のないターゲットを構築するように修正されました。

完全な `:sqlapp-core-mysql:test :sqlapp-core-mariadb:test` スコープが `--no-daemon --offline --console=plain` で要求されました。そのプロセス セッションが利用できなくなった後、最終ラッパー チェックは UP ～ TO ～ DATE の両方のテスト タスクで正常に完了しました。保持されるレポートには、失敗、エラー、またはスキップがゼロの **261 MySQL テストおよび 47 MariaDB テスト** が含まれます。実際のデータベース、Docker、コマンド/プラグイン スイートは実行されませんでした。生成されたファイルは意図的に変更されていません。

## 範囲と互換性 {#scope-and-compatibility}

`sqlapp-core-mysql` 実装のみが変更されます。既存の API 署名、構成形式、メタデータ クエリ、およびバージョン解決は変更されません。これらの構文修正では、新しいカタログ フィールドやバージョン固有の SQL を導入せずに、既存の MySQL ストアド オブジェクト構文を使用します。パラメーター化された SQL 生成テストは、解決された MySQL 5.5、5.7、8.0、8.4、および 9.0 Dialectをカバーします。 MariaDB はこれらのファクトリを継承しているため、そのモジュール テストも検証に含まれます。

この作業では、確認された再現上の欠陥に対処します。完全な PostgreSQL 機能同等ではありません。手続き型言語、具体化されたビュー、除外制約などの PostgreSQL 固有の機能は、MySQL にはマップされません。ルーチン定義者は、以下のフォローアップによって保持されます。後の [ネイティブ再作成のフォローアップ](mysql-native-recreation.md) は作成コンテキストとトリガー順序を保持し、Docker 検証を実行します。このガイドに記載されている以前の SQL 世代のみの結果は、サーバー実行の証拠ではなく、歴史的な証拠として残ります。

## 定義者の保存 {#definer-preservation}

ビュー、関数、プロシージャ、トリガー、イベントの CREATE 生成では、実行アカウントをサイレントに割り当てるのではなく、使用可能な DEFINER が保存されるようになりました。ビュー、トリガー、および MySQL 5.5.3+ ルーチン リーダーは、生のカタログ値を `specifics["mysql_raw_definer"]` に保持します。イベントは、既存の生の `definer` プロパティを保持します。既存のセットクエリではすでにフィールドが選択されています。追加の SELECT、mysql.user アクセス、または新しいバージョン固有のカタログ列は必要ありません。従来の 5.5.3 より前のルーチン リーダーと DialectResolver マッピングは変更されていません。

通常の生の `owner@localhost` 値は明確に分割され、`DEFINER = ` として出力され、その後にバッククォートで囲まれた個別のユーザー識別子とホスト識別子が続きます。生のカタログ テキスト内の引用符、バックスラッシュ、およびバックティックは、SQL リテラル エスケープとしてではなく、アカウント文字として扱われます。トリミングや大文字小文字の変換は適用されません。定義者がモデル化されていない場合、句は以前と同様に存在しないままになります。

オプションの明示的なアカウントは、既存の詳細マップを使用して、これらのオブジェクト タイプのカタログ ID をオーバーライドします。

```java
function.getSpecifics().put("mysql_definer", "'owner@work'@'localhost'");
```

明示的な値には、MySQL 権限生成と同じアカウント構文を使用して、ユーザー コンポーネントとホスト コンポーネントを個別に引用する必要があります。引用符で囲まれていない単一の名前は、ホストを推測せずに失敗します。複数の `@` 文字を含む生のメタデータはあいまいであり、リーダーによって変更されずに保持されます。その後、コンポーネントの生成は失敗し、この明示的なアカウントまたは完全な定義を指定する指示が表示されます。どの `@` がユーザーとホストを区切っているのかを推測することはありません。明示的に空の文字列を指定しても、句は無効になりません。意図した変更である場合は、定義者メタデータを意図的に削除してください。完全な `definition` は、すべての定義者オプションよりも優先されます。

宛先アカウントが存在する必要があり、実行アカウントには、その DEFINER を割り当てるために必要なサーバー バージョン固有の権限が必要です。ライブラリは、アカウントの作成、権限の付与、生成された SQL の実行を行いません。後の `MySqlStoredObjectContext.create` パスは、保存されたイベント TIME_ZONE とルーチン SQL_MODE を適用し、成功または失敗時にセッションを復元します。接続文字エンコーディングは呼び出し側の責任となります。 [ネイティブ再作成](mysql-native-recreation.md)を参照してください。 MariaDB はネイティブ生成パスを継承します。イベント回帰テストでは、定義者の保存もチェックします。

`MySqlDefinerRoundTripTest` は、5 つの MySQL Dialectファミリー、カタログから DDL へのラウンドトリップ、異常なアカウント文字、アイデンティティの不在、明示的なオーバーライド、あいまいな値、および 5 つのオブジェクト タイプすべてにわたる定義の優先順位をカバーしています。 `MySqlEventRoundTripTest` は、実際のイベント リーダー パスが既存のイベント定義子を CREATE 生成に渡すことをさらに検証します。 [保存されたオブジェクトのアクセス制御](https://dev.mysql.com/doc/refman/8.0/en/stored-objects-security.html) および [INFORMATION_SCHEMA VIEWS 定義](https://dev.mysql.com/doc/refman/8.0/en/information-schema-views-table.html) を参照してください。

定義者のフォローアップでは、ユーザーが選択した Java 25 をリポジトリ ラッパーとともに使用しました。フォーカスされたコマンド `:sqlapp-core-mysql:test --tests '*MySqlDefinerRoundTripTest'` は、すべての 6 ケースをパスしました。後続の `:sqlapp-core-mysql:test :sqlapp-core-mariadb:test` の実行では、失敗やスキップはなく、**180 MySQL テストおよび 39 MariaDB テスト** に合格しました。どちらのコマンドにも、`--offline --console=plain --no-daemon`、Java 25 を指すコマンドライン `org.gradle.java.home`、および [比較検証](mysql-dialect-parity.md#verification) で説明されているツールチェーン 25 を選択する一時的な初期化スクリプトが含まれていました。リポジトリ ツールチェーン/依存関係の設定はなく、生成されたソースまたはローカル設定は意図的に変更されませんでした。 `git diff --check`が合格しました。 Java 21、外部データベース、Docker、コマンド、および Gradle プラグイン スイートは、このフォローアップでは実行されませんでした。

## ルーチンタイプのメタデータ {#routine-type-metadata}

MySQL 5.5.3+ ルーチンとパラメーター リーダーは、ベア `DATA_TYPE` よりも `DTD_IDENTIFIER` を優先し、詳細な宣言が空の場合は後者に戻ります。既存の `SELECT *` カタログ クエリはすでにこのフィールドを取得しているため、追加のクエリやルーチンごとの SELECT は導入されません。 5.5.3 より前のリーダー パスとリゾルバーは変更されません。

共有Dialect型パーサーは、DATETIME/TIME 型宣言でエンコードされた符号なし整数、DECIMAL の精度と位取り、文字長、小数秒を保持します。 ENUM/SET 引数値は、Schema モデルの順序付き値リストに残ります。 MySQL ローカルのリテラル パーサーは、値内のカンマ、二重アポストロフィ、およびバックスラッシュ エスケープを保持します。ビルダーは、それらのリテラルを再度エスケープせずに発行します。空のモデル化された ENUM/SET 引数リストは明らかに失敗します。

`FunctionReturning` には値リスト プロパティがありません。したがって、ENUM/SET 戻り値の型の場合、その既存の `definition` プロパティは実行可能型の宣言を保持しますが、`dataType` は引き続き型を識別します。 MySQL のビルダーは、この戻り値の型定義を尊重します。このような戻り型を編集するには、その定義も更新する必要があります。これは、生成された Schema メタデータの表現変更であり、新しい XML プロパティやパブリック API はありません。

ルーチンの引数名には、予約語、スペース、バックティック、Unicode などのDialectの識別子の引用符が使用されます。 OUT/INOUT の方向はそのまま残ります。モデルによって公開される Character セットと照合順序は、ルーチン文字タイプに対して出力されます。共有モデルは現在、ゲッターを通じて ENUM/SET 引数の文字セットと照合順序を非表示にしています。この変更では、個別の共有モデルの制限は解決されません。 ENUM/SET 戻り属性は引き続き利用可能です。 SQL モード依存のエスケープ解釈は、実行 SQL モード間で変換されず、読み取りとして保持されます。

`MySqlRoutineTypeMetadataTest` は、メモリ内の JDBC 行セットを使用して実際のリーダー メソッドを実行し、関数/プロシージャ DDL を作成します。 MySQL 5.5.3、5.6.4、5.7、8.0、8.4、および 9.0 の解像度をカバーします。これには、詳細型フォールバック、符号なし整数、値リスト リテラル、小数精度、およびそれらをサポートするDialectの DATETIME/TIME の小数秒が含まれます。

## 検証 {#verification}

Java 21 およびリポジトリ Gradle ラッパーの場合:

```powershell
.\gradlew.bat :sqlapp-core-mysql:test --tests '*MySqlStoredObjectDdlTest' --offline --console=plain
.\gradlew.bat :sqlapp-core-mysql:test --tests '*MySqlRoutineTypeMetadataTest' --offline --console=plain
.\gradlew.bat :sqlapp-core-mysql:test :sqlapp-core-mariadb:test --offline --console=plain
```

これらのコマンドは成功しました。テストではインプロセス モデルと SQL 文字列を使用します。外部データベースは必要ありません。

構文リファレンス: [CREATE PROCEDURE / FUNCTION](https://dev.mysql.com/doc/mysql/8.0/en/create-procedure.html) および [CREATE TRIGGER](https://dev.mysql.com/doc/refman/8.4/en/create-trigger.html)。メタデータ参照: [PARAMETERS](https://dev.mysql.com/doc/refman/8.4/en/information-schema-parameters-table.html) および [ROUTINES](https://dev.mysql.com/doc/refman/8.4/en/information-schema-routines-table.html)。
