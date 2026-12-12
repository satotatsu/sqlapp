# HSQLDB Dialect {#hsqldb-dialect}

## 明示的なチェックポイント {#explicit-checkpoints}

HSQLDB 2.xでは、`dialect.createSqlFactoryRegistry().createSqlRequired(SqlType.CHECKPOINT)`で接続中のDBのチェックポイントSQLを生成できます。返される操作は1件で、`CHECKPOINT`とタグ付けされ、単純な`CHECKPOINT`を含みます。CatalogとTableのターゲットは未対応です。DBの切り替えやモデル名からのDB推測は行いません。

factoryはSQLの生成だけを行います。実行、権限、接続、トランザクションは呼び出し元の責任です。DB本来のチェックポイントの意味に従い、トランザクション、シャットダウン、圧縮の文を追加しません。高度な形式（`SYNC`、`DEFRAG`、期間）は自動選択しません。[HSQLDBのチェックポイント文書](https://www.hsqldb.org/doc/2.0/guide/management-chapt.html)を参照してください。

HSQLDBのCHECKPOINTは、実行セッションの現在のトランザクションをコミットします。ロールバック可能な状態を保つ必要のある処理内では実行しないでください。他のセッションのコミットやロールバックを待つ場合があります。破棄可能なファイルDBを使ったテストで、HSQLDB 2.7.4のコミット動作を検証しています。

## sqlapp Transform {#sqlapp-transform}

HSQLDB **2.7以降**は、標準の[モデルコマンドとGradleタスク](../docs/gradle-plugin/migration-models.md)からVIEW、TABLE、INCREMENTALモデルを実行できます。
既存の埋め込み**2.7.4**ドライバーで検証しています。古い2.xのDialect解決とメタデータ・SQLの対応は変更せず、Transformは古い接続を出力変更前に拒否します。
依存関係やモデルYAMLの変更は不要です。

通常の設定では、既存の移行元表とエンジンの既定値を使います。

```yaml
models:
  - name: sales
    materialized: table
    query: SELECT ID, AMOUNT FROM EVENTS
```

`replacement`は省略（`AUTO`）するか、`DELETE`を選びます。明示的な`TRUNCATE`と独自の`lockTimeout`は拒否します。
自動コミットが有効な書き込み可能接続と、既存の移行先スキーマを使ってください。
通常の既定値である`sql.default_collation=SQL_TEXT`と`sql.ignore_case=false`が必要で、sqlappは設定を変更せず確認します。
ファイルソースは先に表へロードしてください。VIEWのSQLにはパラメーターを指定できません。TABLEとINCREMENTALでは、通常の型付きバインドとコメントテンプレートの条件を使えます。

### 公開と失敗時の境界 {#publication-and-failure-boundaries}

DDLは独立してコミットするため、**実行全体のロールバックはできません**。
互換性のある既存表は、リレーションの同一性、索引、権限、依存ビューを保持します。
各モデルはDELETE／INSERTまたはネイティブMERGEとリネージを、モデル自身が所有する1つのDMLトランザクションで公開します。
後続モデルやデータテストの失敗後も、それ以前の公開結果は残り、実行結果は非トランザクションとして報告します。
初期作成のDDLに失敗すると、空の出力やマーカーのないオブジェクトが残る場合があります。何も作成されなかったと決め付けず、状態を確認してください。

`SESSION`内のセッション専用宣言でクエリ結果を固定します。SELECTを実行せずにメタデータを取得し、実際のクエリは未変換ステージへの挿入時に1回だけ実行します。
可変長のステージは、末尾空白やバイナリのゼロバイトを含め、長いパラメーターを検証前に保持します。
型を宣言しない出力はJDBCメタデータに従います。メタデータがパラメーターの実際のサイズより小さい場合は、損失を許容せず、出力幅を宣言するか明示的なCASTを使ってください。
セッション表には`ON COMMIT PRESERVE ROWS`を指定し、成功または確認済みのロールバック後に削除します。接続を閉じた場合も消えます。
ロールバックが確認できなかった場合、片付けのDDLや自動コミットの復元は実行しません。

表には製品固有の所有権コメントとUUIDを記録します。
増分のリネージは各出力スキーマの予約表`_sqlapp_transform_state`に保存し、行と原子的に公開します。
管理対象でない出力、名前変更・移動済みの出力、互換性のない出力、契約が変更された管理表や管理対象でない管理表は拒否します。
フルリフレッシュは行を置換し、スキーマは変更しません。重複・NULLキーや損失を伴うキャストは公開前に失敗します。
既存のCHECK／UNIQUE制約と通常の索引は有効なまま保持します。
参照元・参照先の外部キー、トリガー、既定値、生成列・IDENTITY列・domain列、既定と異なる列の照合順序、読み取り専用・TEXT・一時表の出力は拒否します。

互換性のある管理対象VIEWにはネイティブのALTER VIEWを使い、定義変更に失敗した場合は元のビューを保持します。
表と増分の出力型は、一般的な数値、真偽値、文字列、バイナリ、日付・時刻、タイムゾーン付きのスカラー値に対応します。
LOB、配列、intervalなどの複雑な値は、対応するスカラー型へ明示的に射影してください。浮動小数点の主キーは拒否します。

呼び出し側で、出力への書き込みとスキーマ変更を排他的に調整してください。
実行間のadvisory lock、入力の一貫したスナップショット、実行全体のトランザクションID・状態照会クエリは提供しません。
公開例外では、行の値を含めず、COMMIT_UNCERTAIN、ROLLBACK_UNCONFIRMED、または公開確認後の片付け・接続復元の失敗を報告します。
結果が不確実な場合は、再試行前に行とリネージを照合してください。

### 検証 {#verification}

```shell
./gradlew :sqlapp-core-hsql:test --tests '*HsqlMigrationModelExecutorTest'
./gradlew :sqlapp-core-h2:test --tests '*MigrationModel*Test'
./gradlew :sqlapp-command:test --tests '*HsqlMigrationModelsTest' --tests '*H2MigrationModelsTest'
./gradlew :sqlapp-core:test :sqlapp-core-hsql:test :sqlapp-core-h2:test
```

これらのテストは、新規のインメモリDBだけを使います。
ネイティブのマテリアライズ、依存関係の保持、複合キー・キーだけの増分マージ、精度・サイズの損失、長いパラメーター、所有権、機能の境界、
カタログのクエリ数が増加しないこと、公開失敗、YAML／Runnerの動作を確認します。外部DBや本番DBは使いません。

HSQLDB 2.7.4で、Transformの17件を含むHSQLモジュール全236件が除外なしで成功しました。
以前に除外したルーチン移行テスト
`mutualFunctionsAndViewCyclesMigrateAndRecoverUsingFailClosedBodies` も成功しています。
遅延の原因は、列権限を一括追加する際に、重複判定の線形検索を繰り返していたことです。
新規のHSQLDBでもシステム表の列権限を1,002件返します。共通の列権限コレクションは一括追加と通常のfindの両方で候補を索引化し、
最終的な照合規則と先頭の一致を返す順序は維持します。スキーマ名・表名・列名の変更や構造の変更で索引を無効化し、
次の検索で必要になった時に再構築します。cloneやデシリアライズ後に索引のキャッシュを共有することもありません。
一括追加の修正を単独検証した際、該当テストは修正前の25.7秒から9.0秒に短縮しました。これは個別実行の計測値で、ベンチマークの保証値ではありません。

回帰検証はcoreの2,617件が成功（既存の無効化テスト1件はスキップ）、H2の386件とHSQL／H2コマンド統合テスト10件が成功しました。
以前のコマンドの広い検証では83件が成功し、任意のPostgreSQLテスト7件がスキップされています。
HSQLのassembleと翻訳チェックも成功しています。検証には専用の組み込みDBだけを使いました。
