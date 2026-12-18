# 移行 TODO {#migration-todo}

更新日: 2026-12-12。

## パーティションメンテナンス {#partition-maintenance}

2026-12-12時点の状況です。コードと、メンテナーの日付付きメモ`memo.txt`(パーティションの
記録は2026-12-07、2026-12-12に更新)で確認しました。
[パーティションメンテナンスのガイド](../gradle-plugin/partition-maintenance.md)も参照してください。

PostgreSQL 10以降で完了:

- [x] メンテナンスの意図は独立した`PartitionPolicy`で表す。Schemaモデルは現在のDB構造だけを持つ。
- [x] core・コマンド・Gradleで共通のplan/applyの入口
  (`planPartitionMaintenance`、`applyPartitionMaintenance`)。計画には解決済みの識別子、
  ポリシーと状態のフィンガープリント、計画時刻を保持する。
- [x] DAY・MONTHの区間、先行作成と保持の期間、期限切れ操作の明示的な許可
  (`allowedExpiryOperations`、既定はなし)。
- [x] apply前の再検証、繰り返し適用しても同じ結果になること、見送り・未対応・結果不明の明示的な報告。
- [x] 期限切れの第1段階(NORMAL DETACH)。PostgreSQL 10、11、18で検証済み。
- [x] スキーマ差分で子パーティションの境界が変わった場合、黙って捨てずにエラーとして報告する。
- [x] 期限切れの第2段階: 保留状態を検出するDETACH CONCURRENTLY(PostgreSQL 14以降)と、
  記録に基づくFINALIZE。ユーザーガイドに記載済み。
- [x] sqlappが切り離した表の退避(`SET SCHEMA`)と削除(`RESTRICT`)を実行記録から行う
  ([partition-retirement.md](partition-retirement.md))。PostgreSQL 11.22、14.22、18.4で検証済み。
- [x] 外部テーブルのパーティション: 期限切れのものは報告して(`EXPIRED_NOT_AUTOMATIC`)切り離さず、
  現在の区間のものは作り直さない。PostgreSQL 11.22と18.4で再確認済み(`PostgresForeignPartitionTest`)。
- [x] 決定(2026-12-12): パーティションはパーティションポリシーで保守する。スキーマ差分は既存の
  パーティション分割された表のパーティションを既定で比較から外す(`DefaultSchemaEqualsHandler#comparePartitions`
  で比較する)ので、保守で作ったパーティションを削除しなくなった。
- [x] YugabyteDB YSQL 15を条件付きで有効にした(トランザクション内のDDL、退避と削除には
  テーブル単位のロック、CONCURRENTLYとFINALIZEはなし)。2025.2.0.0と2026.1.2.0で検証済み。
- [x] 新しいパーティションの行をデフォルトパーティションから移す(`defaultPartition.moveRows`と`maxRows`、
  タスクの`allowDefaultRowMove`)。PostgreSQL 11以降で、11.22、14.22、18.4で検証済み
  ([partition-default-rows.md](partition-default-rows.md))。YugabyteDB 2025.2.0.0と2026.1.2.0でも
  テーブル単位のロックありで検証済み。
- [x] 複数ノードの YugabyteDB クラスター: ノードごとに `system_identifier` が違うため、
  `yb_servers()` の `universe_uuid` でクラスターを識別する。計画、適用、実行記録はどのノード経由でも
  一致する。2025.2.0.0 と 2026.1.2.0 の 3 ノードで検証済み(`YugabytePartitionMultiNodeTest`)。
- [x] 決定・対応済み(2026-12-12): パーティションキーは列と式の順序付きの並びとする。式の要素は
  `expression` を持つ `ReferenceColumn`(XML では `<column expression="date_trunc('month', created)"/>`)。
  PostgreSQL ではそのように読み取り、モデルから括弧付きで作成する。10.23 と 18.4 で確認済み
  (`PostgresPartitionOfRoundTripTest`)。キー全体を表す `Partitioning.expression`(Vertica)は変えない。
- [x] 対応済み(2026-12-13): `HOUR` と `YEAR` の単位、`yearStartMonth` による年度、区間の数としての保持期間
  (`hours`/`years` のキー)、今後オフセットが変わるゾーンでの `timestamptz` の `HOUR` に対する `TIME_ZONE_NOT_FIXED`、
  `MANY_PARTITIONS`(方言の警告、PostgreSQL は 1,000。`maxPartitions` でエラー)。仕様は
  `docs/development/partition-intervals.md`。Docker `PostgresPartitionIntervalTest` を 10.23、11.22、16、18.4 で確認。
  非互換: `PartitionPolicy.retention` は区間の数の `Integer` になった。
- [x] 対応済み(2026-12-13、レビュー指摘): 接続喪失後にコミットを確認できても、後続のパーティションや表が未実行なら成功を
  返さない(残りを示す `NOT_APPLIED`。`CONCURRENTLY` での切り離し、アーカイブ、削除)。パーティションキーは同じ式や列を
  位置ごとに保持する(モデル、XML、CREATE。Docker 18.4)。
- [x] 対応済み(2026-12-12): PostgreSQL で式 1 つの RANGE キーのパーティション保守。仕様は
  `docs/development/partition-expression-keys.md`。`timestamp` の `date_trunc('month'|'day', created)`、
  `timestamptz` の `created AT TIME ZONE 'Area/Location'` 付きの同じ形、16 以降の
  `date_trunc(unit, created, 'Area/Location')`(境界はデータベースが計算)。`partexprs` のノードツリーから認識する
  (`PostgresPartitionKeyRecognizer`)。`KEY_UNIT_MISMATCH`、`KEY_TIME_ZONE_MISMATCH`、`BOUND_NOT_ALIGNED`、
  `KEY_BOUNDS_INVALID`。Docker: 10.23、11.22、15(3 引数のキーは PostgreSQL が拒否)、16、18.4
  (`PostgresPartitionExpressionKeyTest`)。YugabyteDB は確認するまで式のキーを未対応として報告する。
  Docker でも確認済み(2026-12-13): America/New_York の 23 時間と 25 時間の日を `AT TIME ZONE` で(11.22、18.4)、3 引数形式で日と月を(16、18.4)、
  `maxRows` 超過(`DEFAULT_ROWS_OVER_LIMIT`、18.4)、`CONCURRENTLY`、中断した並行切り離しとその `FINALIZE`(14、18.4)。
- [ ] MySQL 8.0 以降でのパーティションの保守
  (`docs/development/partition-mysql.md`、2026-12-13 承認)。第 1 段階の計画と作成は 2026-12-18 に完了し、
  Docker の 8.0、8.4、9 で確認済み(`MySqlPartitionMaintenanceTest`)。第 2 段階の、記録と回復を伴う
  `EXCHANGE PARTITION` による期限切れ、`ARCHIVE`、`DROP` も 2026-12-18 に完了(`MySqlPartitionExpiryTest`)。
  未確認: DDL 中の接続切断、Group Replication の識別。
- [x] 決定(2026-12-12): 同じデータベースから読んだ値は厳密に解析する(パーティション境界は
  `StrictPartitionValueParser` を使う)。一般の日付変換は、他システムからのデータや DB 間の移行のため
  寛容なままにする。読み残した末尾の文字を黙って捨てる点は、変換が警告を出せるようになったら警告にする。

未完了:

- [ ] Aurora、AlloyDB、EDBは無効のまま。どれも確認できる環境がない。AlloyDB OmniはDockerで
  PostgreSQL 17と同じように動くが、クラウドのAlloyDBと確実に見分けられないため有効にしない。
  確認できたものから`Postgres100#PARTITION_MAINTENANCE_DIALECTS`で有効にする。
  CockroachDBにはPARTITION OFがないため対象外。
- [ ] パーティションの保守をPostgreSQL以外に広げるときは、DDL生成を重複させず、Dialectの既存の
  パーティションのALTER経路(ADD/DROP PARTITION)を再利用する。
- [ ] 未決定事項: SQL ServerのRANGE LEFT/RIGHTと、上限を含まない`PartitionBound`の規則の関係
  (SQL Serverに対応するとき)。
- 未検証(メンテナーが了承済み): apply中のTCP障害とフェイルオーバー(JDBC境界での障害注入だけを
  使った)とOSの時計の変更。詳細なapplyケースはPostgreSQL 18.4でだけ実行した。

## セッションクォートポリシー {#session-quoting-policy}

検証: 17 モジュール全体にわたる 129 の選択されたテストが、失敗、エラー、スキップなしで合格しました。 2 つの実行スコープについては、[検証記録](sql-splitter-review.md#session-policy-verification-2026-10-25) を参照してください。後の DB2 フォローアップでも、完全なテストソース コンパイルとすべての 257 モジュール テストに合格しました。以前のコンパイルの停止は再発しませんでした。

- [x] PostgreSQL: 明示的な初期 `standardConformingStrings` ポリシーを提供します。既存の最新のデフォルト (`true`) を維持し、検出可能な SET/RESET、DISCARD ALL、および関連するまたは不定の set_config 呼び出しを実用的な構成ガイダンスとともに拒否します。
- [x] MySQL / MariaDB: 明示的な初期 `noBackslashEscapes` および `ansiQuotes` フラグを提供します。式の結果やセッション状態を推測する代わりに、実行可能コメントを含む sql_mode の割り当てを拒否します。
- [x] 解析ごとに設定を固定し、スプリッターが再利用されるときに同じポリシーを保持します。共有コールバックには、データベース固有の設定ルールは含まれません。

このスプリッターのレビューでは、未解決の実装項目は残りません。オフライン分割は、SQL 実行エンジンではありません。トランザクション状態を再構築したり、ルーチンまたは動的 SQL に隠されたセッション効果を推測したりしません。呼び出し元は、各固定モード セグメントに対して実際の初期引用ポリシーを提供する必要があります。コマンド/GUI プレビューでは、文書化されたデフォルトが使用されます。高度な初期ポリシーはDialectスプリッターで利用できます。 [方針と事例](sql-splitter-review.md#fixed-session-quoting-policy)を参照してください。

すべての 17 レビュー済みモジュールの完全なスイートが合格しました: 前回の DB2 実行を含む 5,245 テストで、失敗、エラー、スキップはありません。 [フルスイート検証記録](sql-splitter-review.md#full-module-suite-verification-2026-10-26)を参照してください。外部データベース検証は実行されないままであり、そのターゲットと動作に対して明示的な承認が必要です。

## SQLスプリッター工事完了 {#completed-sql-splitter-work}

最終フォローアップ検証: 17 モジュール全体にわたる 122 の選択されたテストが、失敗、エラー、スキップなしで合格しました。正確な範囲、中間障害、残りの制限については、[検証記録](sql-splitter-review.md#additional-dialect-verification-2026-10-25) を参照してください。

- [x] 共有トークナイザー内のインライン コメントと二重引用符で囲まれたトークンを保護します。
- [x] SQL Server / Sybase: 文字列、引用符で囲まれた識別子、ネストされたコメント内の GO を無視します。 GO の繰り返しを保持し、スプリッターが再利用されるときに状態をリセットします。
- [x] MySQL / MariaDB: バッククォート識別子、デフォルト モードのエスケープ文字列、および DELIMITER ディレクティブを保護します。
- [x] HSQLDB: 共有トークナイザーを通じて引用符で囲まれた識別子とインライン コメントを保護します。
- [x] Oracle: 匿名ブロック リテラル内のスラッシュ行を含む、q/Q および nq/NQ の代替引用符を保護し、終了区切り文字の欠落を報告します。
- [x] H2: 通常の SQL および ALIAS ボディ内のドルで囲まれたリテラルを保護します。
- [x] SAP HANA: パラメーター、ネストされた BEGIN、IF、WHILE、FOR、および CASE 構造、引用符、コメントを含む、匿名の DO ブロックをまとめて保持します。欠落しているブロックの端を拒否します。


- [x] SQL ステートメントが隣接している場合 (複数文字の区切り文字を含む)、区切り文字の後の最初の文字を消費する共有トークナイザーを修正しました。
- [x] コア、MySQL、DB2、Firebird、H2 に隣接ステートメント回帰テストを追加します。
- [x] 他のDialect境界戦略を確認し、選択したスプリッター、PostgreSQL リゾルバー、コマンド インスペクション、および Swing プレビュー テストを実行します。54 は初期検証に合格しました。
- [x] Swing README を更新し、互換性境界、検証コマンド、および残りの制限を [レビュー記録](sql-splitter-review.md) に記録します。

## PostgreSQL 匿名 DO ブロック分割 {#postgresql-anonymous-do-block-splitting}

- [x] 共有 PostgreSQL SQL スプリッター内の匿名 `DO` ブロックを修正します。

複製、現在 [`MigrationSqlInspectionTest`](../../sqlapp-command/src/test/java/com/sqlapp/data/db/command/migration/schema/MigrationSqlInspectionTest.java) によってチェックされています:

```sql
DO $$ BEGIN PERFORM 1; PERFORM 2; END $$;
SELECT 3;
```

固定スプリッターは 2 つの SQL 部分、つまり 1 つの完全な `DO` ブロックとそれに続く `SELECT 3` を返します。これは、オフライン エディターの境界プレビューと、同じDialectスプリッターを使用するコマンド/プランニング パスに影響します。現在、プレビューではその出力が公開されています。検証や実行の承認ではありません。

実装場所：[`PostgresSqlSplitter`](../../sqlapp-core-postgres/src/main/java/com/sqlapp/data/db/dialect/postgres/util/PostgresSqlSplitter.java)。共有Dialectの実装では、特殊なケースの CREATE FUNCTION ではなく、ドル引用符を含む引用符で囲まれたトークンが認識されるようになりました。バージョン境界およびその他のDialectについては、[スプリッターのレビュー](sql-splitter-review.md) を参照してください。

回帰カバレッジ:

- `$$` とタグ付けされた `$body$` 本体、オプションの言語句、および隣接する SQL。
- 内部セミコロン、ネストされたブロック、引用符で囲まれた文字列およびコメント。
- 通常の文字列/コメント内のドルのようなテキスト、および終了タグの欠落。
- 既存の `CREATE FUNCTION` の動作とサポートされている古いDialectの解決。
- コマンド検査テストでは、修正された境界カウントがアサートされます。廃止された Swing README の制限は削除されました。
- パーサーのみの回帰テストは、実際のデータベースを必要とするテストとは分離されたままになります。

初期検証: すべての 54 で選択されたパーサー、リゾルバー、コマンド、およびプレビュー テストに合格しました。コマンドと未実行のスコープについては、[レビュー記録](sql-splitter-review.md#initial-verification-2026-10-25) を参照してください。外部データベースは使用されませんでした。

## 複雑な列にアクセスする {#access-complex-columns}

- [ ] Access の複雑な列 (添付ファイル、複数値、バージョン履歴) を子テーブルに展開します。名前変更の動作を確認するために、Microsoft Access サンプル ファイルをブロックしました。 [複雑な列にアクセスする](access-complex-columns.md)を参照してください。
