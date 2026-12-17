# SQLiteのデータ型回帰チェック {#sqlite-data-type-regression-checks}

ネイティブのINTEGERは、移植用のTINYINT／SMALLINT／INT登録と競合せず、共通の64ビットBIGINTモデルに解決します。
移植用の整数モデルは明示的な論理型を保持し、INTEGERを生成します。
メタデータと生成クエリのバインドでは、以前のINTに代わってBIGINTを報告する場合があります。保存済みのSchemaモデルは自動で書き換えません。

ネイティブのDOUBLE、DOUBLE PRECISION、FLOATはDOUBLEに解決し、REALを生成します。
共通のDOUBLEモデルも、元のDOUBLE／DOUBLE PRECISION名を保持したままREALを生成します。
これらの変更は、メソッドのシグネチャ、設定形式、依存バージョン、resolverの境界、メタデータクエリを変更しません。

`SqliteDataTypeMatrixTest`は、resolverの3.15、3.37、3.53の選択で型解決と公開CREATE TABLE生成を検証します。
生成した通常表とSTRICT表のDDLは、同梱のSQLite JDBCエンジンを使ってインメモリで実行します。
これは古いエンジンの実行検証ではありません。

`SqliteDataTypeMetadataTest`は、古い経路と新しい経路の列リーダー、Long.MIN_VALUE／Long.MAX_VALUE、
8／32ビットを超える値のsqlapp JDBC型ハンドラー経由の処理を確認します。
SQLiteの型親和性の優先順位（FLOATING POINTのINTEGER親和性を含む）、BLOBとNUMERICのフォールバック、元の宣言の保持も確認します。
既存のSTRICT ANYテストは、動的な値を別途検証します。

## 検証 {#validation}

Java 25とリポジトリのGradle Wrapperで実行してください。

```powershell
.\gradlew.bat :sqlapp-core-sqlite:test --tests '*SqliteDataType*Test' --tests '*SqliteExplainBuilderTest' --console=plain
.\gradlew.bat :sqlapp-core-sqlite:test --console=plain
.\gradlew.bat :sqlapp-gradle-plugin:test --tests '*ExportSqliteSchemaXmlTaskTest' --tests '*BulkMigrationFacadeIntegrationTest' --console=plain
```

テストはインメモリまたは一時的なローカルSQLite DBを使います。
外部DBや本番DBへの接続、追跡対象の生成ファイルの意図的な変更はありません。

2026-11-01の検証では、SQLiteモジュール全827件と選択したGradleプラグイン統合・エクスポートテスト9件が、失敗・スキップなしで成功しました。
SQLiteの新しい型マトリクス・メタデータテストは16ケースです。
既存の生成キーのバインドテストでは、ネイティブSQLite INT列に対してBIGINTを期待します。

参照：[SQLiteのストレージクラスと型親和性](https://www.sqlite.org/datatype3.html)、
[STRICT表](https://www.sqlite.org/stricttables.html)。

## sqlapp Transform {#sqlapp-transform}

SQLite **3.37以降**では、標準の[モデル用コマンドとGradleタスク](../docs/gradle-plugin/migration-models.md)から
VIEW、TABLE、INCREMENTALを実行できます。既存のJDBC依存を使い、同梱のSQLite 3.53.1エンジンで検証しています。
古いSQLite Dialectとメタデータ・SQLの動作は変更せず、この機能は出力変更前に接続先のエンジンを確認します。

通常は、既存のソース表を読むモデルのクエリだけで実行できます。

```yaml
models:
  - name: staged
    materialized: table
    query: SELECT ID, AMOUNT FROM EVENTS
```

出力はmainに作成します。スキーマは省略するかmainを指定してください。スキーマを省略した表ソースもmainを使います。
明示的に修飾したアタッチ済みDBのソースは読み取り可能です。ファイルは先にソース表へロードしてください。
VIEWのクエリはパラメーターなしに限ります。クエリはSELECT、WITH、VALUESのいずれか1文で、出力ラベルは空でなく重複がないことが必要です。
識別子の引用符で囲まれた文字列自体をラベルにせず、通常の出力別名を使ってください。
名前はSQLiteのASCIIの大文字小文字変換に従います。一時リレーションが、mainで修飾した生成出力や既定のソース参照を隠すことはありません。

### 値とスキーマ {#values-and-schema}

SQLiteには動的なストレージクラスがあります。型を宣言しない出力はSTRICT ANY列とし、
各値のネイティブな整数、実数、文字列、blob、nullのクラスを保持します。
数値に見える文字列、末尾空白、バイナリのゼロバイトも保持します。初回の結果が空でも後続の列型を推測しません。
値をバインド・消費せずにラベルを取得し、クエリはセッション専用のSTRICT ANYステージへ1回だけ実行します。
ストリームを含むSQLテンプレートのパラメーターも、その実行時だけバインドします。

宣言可能な列型はBOOLEAN、TINYINT、SMALLINT、INT、BIGINT、DOUBLE、VARCHAR／NVARCHAR、
CLOB／NCLOB、VARBINARY／BLOB、ANY_DATAです。ネイティブの宣言にはINTEGER、REAL、TEXT、BLOB、ANYを使い、制約をSchemaモデルで表現します。
公開前に入力のストレージクラス、整数・真偽値の範囲、null許可、宣言した文字数・blob長を確認します。
文字列を暗黙に数値として解釈しません。変換が必要ならモデルのクエリに明示的なCASTを書いてください。
DOUBLEはネイティブの実数とbinary64で整数が正確に表現できる範囲（±2^53）の整数入力を受け付けます。
浮動小数点のキーと、実数値を持つANYキーは拒否します。複合主キーとキーだけの増分モデルにも対応します。
入力のnullキー・重複キーは、出力行を変更する前に失敗します。
長さの指定は文字列とblobだけに適用します。その他の長さとすべてのスケール指定は、無視せず拒否します。

DECIMAL／NUMERIC、固定長CHAR／BINARY、REAL（移植用の単精度型）、日付・時刻、タイムゾーン、その他の特殊な宣言型は現在拒否します。
正確な小数にはスケール付き整数や文字列、時刻にはISO文字列など、対応する型への明示的な射影を使ってください。
SQLiteのlength(TEXT)はNULで停止するため、長さを制限した文字列にNULがある場合は、未検証の末尾を受け入れずに拒否します。
ANYと長さ制限のないTEXTは埋め込みNULを保持します。

### 公開と所有権 {#publication-and-ownership}

RunnerはDDL、モデルの行、所有権、増分リネージ、データテストを含む1つのトランザクションを所有します。
失敗時は全体をロールバックし、executor自身はコミットしません。
互換性のある表は、リレーションの同一性、通常・一意索引、依存ビューを保持します。
AUTOとDELETEは既存表をDELETE／INSERTで再投入します。増分モデルはINSERT ON CONFLICT DO UPDATEを使い、
キーだけの出力ではDO NOTHINGを使います。管理対象のビューはトランザクション内で削除・再作成します。

各オブジェクトのCREATE定義に所有権トークンを保持します。
mainの予約表`_sqlapp_transform_state`に、保存された正確な定義、列・キーの契約、リネージを記録します。
管理対象外、削除・名前変更済み、種別変更済み、構造変更済みの出力は拒否します。
追加されたトリガー（TEMPトリガーを含む）と参照元・参照先の外部キーも拒否します。
フルリフレッシュは行とリネージを置換し、列やキーを暗黙に変更しません。リネージの変更にはフルリフレッシュが必要です。
所有権のメタデータやCREATEのマーカーは編集しないでください。
同じ宣言列・キーを持つ既存の管理対象TABLEは、明示的なフルリフレッシュでリネージを確定し、INCREMENTALとして引き継げます。

モデルのクエリを評価する前に、SQLiteのDB書き込みロックを取得します。
同時書き込みや古いスナップショットの昇格はSQLITE_BUSYで失敗する場合があります。
実行全体のロールバックを確認した後なら、呼び出し側で再試行できます。既存の接続のbusy timeoutは保持します。
明示的なTRUNCATEとTransform独自のロック待機時間は拒否します。
書き込み可能な接続とquery_only=OFF、ignore_check_constraints=OFFが必要で、設定を自動変更しません。
executorを直接使う場合は、モデルを検証して自動コミットをオフにし、実行ごとにbeginRunを呼んでからコミットまたはロールバックしてください。
選択が空なら所有権表は作成しません。DBトランザクションIDや結果照会APIは提供しません。
共通のRunnerが不確実なコミットや未確認のロールバックを報告した場合は、出力とリネージを照合してください。
ユーザー関数のその他の副作用は、SQLiteとその関数の意味に従います。

### Transformの検証 {#transform-verification}

```shell
./gradlew :sqlapp-core-sqlite:test --tests '*SqliteMigrationModelExecutorTest'
./gradlew :sqlapp-core-sqlite:test
./gradlew :sqlapp-command:test --tests '*SqliteMigrationModelsTest'
./gradlew :sqlapp-command:test --tests '*migration.model.*Test' --tests '*RunMigrationPipeline*Test'
./gradlew :sqlapp-gradle-plugin:test --tests '*MigrationModelReplacementTaskTest'
```

新しいインメモリDBと一時ファイルだけを使います。
ネイティブの公開・ロールバック、依存関係・索引の保持、増分リネージ、混在するストレージクラス、範囲・長さ、
パラメーター・ストリーム、1回だけの評価、カタログのクエリ数、所有権・機能の境界、書き込み競合、YAML／Runnerの入口を検証します。
外部DBや既存のDBファイルにはアクセスしません。SQLiteの意味は
[STRICT ANY](https://www.sqlite.org/stricttables.html)、[UPSERT](https://www.sqlite.org/lang_upsert.html)、
[トランザクション](https://www.sqlite.org/lang_transaction.html)を参照してください。

2026-12-13にSQLite 3.53.1で検証し、Transform executorの22件を含むSQLiteモジュール全878件が成功しました。
広いTransform／Pipelineコマンドの検証は、行あり・空の単体テストfixtureを含むSQLiteコマンド5件を含め、88件が成功しています。
任意のPostgreSQL統合テスト11件はスキップされました。選択したGradleタスクのテスト、SQLiteのassemble、翻訳検証、
サイトスクリプトのテスト6件も成功しています。古いSQLiteバイナリは実行しておらず、機能の版ゲートとresolver境界の確認は実エンジンの実行証拠とは区別します。
