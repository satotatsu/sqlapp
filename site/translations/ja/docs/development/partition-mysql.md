# パーティションの保守：MySQL

状態：承認済み（2026-12-13、[決定事項](#decisions)を参照）。2026-12-18 に、計画と作成、続いて期限切れの 2 段階で実装しました。[実装の状況](#implementation-status)を参照してください。特に断りのない事実は、Docker の MySQL 8.4.13 で確認しました。
[パーティションの保守のガイド](../gradle-plugin/partition-maintenance.md)、[パーティションの退役](partition-retirement.md)、[パーティションの単位](partition-intervals.md)を前提にします。

## 問題 {#problem}

パーティションの保守は PostgreSQL と YugabyteDB でしか動きません。MySQL の表も日付で分割されることが多く、同じポリシーファイルで保守したい、つまり先のパーティションを作り、古いものを退役させたい、というものです。

MySQL のパーティションは、計画と安全確認が変わる点で PostgreSQL と違います。

| PostgreSQL | MySQL（8.4.13 で確認） |
|---|---|
| パーティションは下限と上限を持つ表です。 | パーティションは 1 つの表の一部です。`RANGE` パーティションは上限（`VALUES LESS THAN`）だけを持ち、下限は 1 つ前のパーティションの上限です。 |
| 空いている範囲ならどこにでも作れます。 | `ADD PARTITION` は最も高い上限より上にしか追加できません。それより下の範囲には `REORGANIZE PARTITION` が必要です。抜けている期間の後に追加したパーティションは、その期間も含みます。 |
| どのパーティションにも入らない行は、デフォルトパーティションに入るかエラーです。 | 最も低いパーティションが、その上限より下の値をすべて（`NULL` も）受け取ります。最も高い上限より上の値は、`MAXVALUE` パーティションがなければエラー（1526）です。 |
| `DETACH PARTITION` で行を表として残せます。 | 切り離しはありません。`EXCHANGE PARTITION ... WITH TABLE` でパーティションの行を同じ構造の空の表と入れ替え、`DROP PARTITION` で空になったパーティションを消します。 |
| DDL はトランザクションの中で動きます。 | DDL はそれぞれ単独でコミットします。8.0 からは DDL 文ごとにアトミックです。 |
| `lock_timeout`、`statement_timeout`。 | `lock_wait_timeout` が秒単位の整数（メタデータロック。確認済み：表を読んだまま開いているトランザクションがあると `ADD PARTITION` は待ち、エラー 1205 で失敗）。DDL の文タイムアウトはありません。 |
| 表には変わらない OID があります。 | パーティション表には変わらない表 ID がありません。`information_schema.TABLES.CREATE_TIME` は `ALTER` のたびに変わります。`information_schema.INNODB_TABLES` にはパーティションごとの `TABLE_ID`（`db/table#p#name`）があり、`ADD PARTITION` はほかのパーティションの ID を保ち、`REORGANIZE` は組み替えたパーティションに新しい ID を付けます。 |
| パーティション表を外部キーで参照できます。 | パーティション化した InnoDB の表は外部キーを持てません。 |

## 提案 {#proposal}

ポリシーファイルもタスクも同じです。MySQL の表は `database.table` で指定し、データベースがスキーマに当たります。

```yaml
policies:
  - id: orders-monthly
    table: shop.orders
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 3
    retention:
      months: 24
    expiry:
      action: DETACH
      mode: NORMAL
```

### キー {#keys}

保守するのは、キーの要素が 1 つの `RANGE` と `RANGE COLUMNS` だけです。キーは `information_schema.PARTITIONS`（`PARTITION_METHOD`、`PARTITION_EXPRESSION`）と列の型から認識します。

| キー | 列 | 単位 | 書く上限 |
|---|---|---|---|
| `RANGE COLUMNS(col)` | `DATE` | `DAY`、`MONTH`、`YEAR` | `'2027-01-01'` |
| `RANGE COLUMNS(col)` | `DATETIME` | すべて | `'2027-01-01 00:00:00'` |
| `RANGE (TO_DAYS(col))` | `DATE`、`DATETIME` | `DAY`、`MONTH`、`YEAR` | 日の番号 |
| `RANGE (TO_SECONDS(col))` | `DATE`、`DATETIME` | すべて | 秒 |
| `RANGE (UNIX_TIMESTAMP(col))` | 小数秒のない `TIMESTAMP` | すべて | `timeZone` での開始時刻のエポック秒 |
| `RANGE (YEAR(col))` | `DATE`、`DATETIME` | `yearStartMonth` のない `YEAR` | 年 |
| `RANGE (EXTRACT(YEAR_MONTH FROM col))` | `DATE`、`DATETIME` | `MONTH` | `202701` |

- `DATE` と `DATETIME` は、PostgreSQL の `timestamp` と同じく壁時計の値です。`timeZone` は現在の期間を決めるだけです。
- `UNIX_TIMESTAMP` を通した `TIMESTAMP` は、`timestamptz` と同じく時点です。上限は `timeZone` での期間の開始で、今後オフセットが変わるゾーンでの `HOUR` は PostgreSQL と同じく `TIME_ZONE_NOT_FIXED` です。MySQL は `TIMESTAMP(6)` への `UNIX_TIMESTAMP`（エラー 1491）と、`RANGE COLUMNS` での `TIMESTAMP`（エラー 1659）を拒否します。
- `LIST`、`HASH`、`KEY`、複数のキー列、サブパーティション、ほかの式は `UNSUPPORTED_KEY` で、メッセージに式を示します。
- 既存の上限は次のパーティションの下限として読み戻し、PostgreSQL と同じく単位に揃っているかを確認します（`BOUND_NOT_ALIGNED`）。

### 作成 {#creation}

- パーティションは `ALTER TABLE ... ALGORITHM=INPLACE, LOCK=NONE, ADD PARTITION (...)` で順に追加します（確認済み：書き込みは止まらず、既存のパーティション ID は保たれる）。
- パーティションは 1 つ前の上限までのすべてを含むので、計画は既存の最も高い上限から上へ、期間ごとにしか作りません。最も高い上限が期間の終わりでなければ、表を止めます（`BOUND_NOT_ALIGNED`）。最も高い上限と現在の期間の間に抜けている期間があれば、それも 1 期間 1 パーティションで作り、新しいパーティションが 2 期間以上を含まないようにします。ポリシーが保つ数（`ahead + 1`、または `retention` の方が長ければそれ）より多く抜けていれば、すべてを作らずに表を止めます（`PERIODS_MISSING`）。
- 名前が使われているなどで作れない期間があれば、その上の期間も止めます（`PERIODS_MISSING`）。抜けた期間の上のパーティションは、その期間も含んでしまうためです。
- 文はそれぞれ単独でコミットします。文が失敗しても、それより前に作ったパーティションは残り、結果はそれらを挙げた `FAILED` です。次の実行は最も高い上限から続けます。接続が切れた場合は、PostgreSQL でコミットの結果が失われたときと同じく、新しい接続で表を読み直します。

### `MAXVALUE` パーティション {#a-maxvalue-partition}

`MAXVALUE` パーティションは、最も高い上限より上の値だけを受け取る、MySQL 版のデフォルトパーティションです。この場合、新しいパーティションはそれを分割して作ります。

```sql
ALTER TABLE shop.orders LOCK=SHARED,
  REORGANIZE PARTITION pmax INTO (
    PARTITION orders_p202701 VALUES LESS THAN ('2027-02-01'),
    PARTITION pmax VALUES LESS THAN (MAXVALUE))
```

`REORGANIZE` は新しい範囲の行だけでなく `MAXVALUE` パーティションのすべての行をコピーし、その間は書き込みを止めます（確認済み：`LOCK=NONE` はエラー 1845 で拒否され、`LOCK=SHARED` は動く）。そこで、

- `MAXVALUE` パーティションがある計画はすべて警告し（`DEFAULT_PARTITION_PRESENT`）、分割の前にその行を `maxRows + 1` まで数えます（`NO_UNBOUNDED_ROWS`）。
- 空の `MAXVALUE` パーティションは、オプションなしで分割します。コピーは空です。
- 行のある `MAXVALUE` パーティションには、PostgreSQL と同じく既存のポリシーオプション `defaultPartition: {moveRows: true, maxRows: n}` とタスクオプション `allowDefaultRowMove` が必要です。すべての行がコピーされるので、`maxRows` は `MAXVALUE` パーティションの全行を制限します（超えると `DEFAULT_ROWS_OVER_LIMIT`）。

### 期限切れ {#expiry}

`expiry.action` の意味は変わりません。`mode: NORMAL` だけです。それより古い値をすべて受け取る最も低いパーティションも、ほかと同じく切り離します。

- `DETACH` は、行をパーティションと同じ名前の普通の表として、同じデータベースに残します。
  1. `CREATE TABLE db.orders_p202401 LIKE db.orders`
  2. `ALTER TABLE db.orders_p202401 REMOVE PARTITIONING`
  3. `LOCK TABLES db.orders WRITE, db.orders_p202401 WRITE`
  4. `ALTER TABLE db.orders EXCHANGE PARTITION orders_p202401 WITH TABLE db.orders_p202401`
  5. `ALTER TABLE db.orders DROP PARTITION orders_p202401`（空になったもの）
  6. `UNLOCK TABLES`
- `ARCHIVE` は、sqlapp が切り離した表を `RENAME TABLE` で別のデータベースに移します（確認済み：`TABLE_ID` は変わらない）。
- `DROP` は、PostgreSQL と同じく sqlapp が切り離した表を `DROP TABLE` で削除します。ポリシーが行ごとパーティションを 1 段階で削除することはできません。

文は 1 つずつコミットするので、切り離しは PostgreSQL の並行の切り離しと同じく、トランザクションの外で、セッションの実行ロックの下で、開始の記録を付けて実行します。段階の間で表を確認します。

- 新しい表のパーティション分割を外す前に、その表が空であることを確認します。
- `LOCK TABLES` の間は、ほかのセッションはどちらの表にも書き込めません。新しい表が空のときだけパーティションを交換します。交換の後でパーティションが空であることを確認してから、ロックを持ったまま削除するので、その間に書かれた行が一緒に削除されることはありません。
- ロックは最後に、エラーの後も放します。

各段階は後から見分けられます。パーティションがまだあるのに、その名前の表があれば途中です。そのようなパーティションは保留中の切り離し（`DETACH_PENDING`）として報告し、それが終わるまでほかは切り離しません。`expiry.finalizePending` とタスクの `FINALIZE` の許可があれば、次の実行が PostgreSQL と同じく記録から完了させます。開始の記録がデータベース、表、パーティション、その境界と一致しなければならず、まだ済んでいない段階だけを実行します（確認済み：交換の前で止まった切り離しと、後で止まった切り離し）。パーティションと新しい表の両方に行があれば、自動では完了させません。

`EXCHANGE PARTITION` はパーティションと表の `TABLE_ID` を入れ替えます（8.4 で確認）。PostgreSQL で切り離したパーティションが OID を保つのと同じく、切り離した表はパーティションの ID を保ちます。記録は切り離した表をこの ID で示し、退避と削除はそれを確認します。

最も低いパーティションを削除すると、次のパーティションがそれより古い値をすべて受け取ります。保持期間より古い行が後から書かれると、拒否されずに最も古いパーティションに入ります。ガイドにそう書き、sqlapp は検査制約を加えません。

### ロック、タイムアウト、識別 {#locks-timeouts-and-identity}

- 実行ロック：`GET_LOCK(name, 0)` で取り、`RELEASE_LOCK` で放します。名前は 64 文字まで（確認済み：エラー 4163）なので、`sqlapp:partition:` にデータベースと表のハッシュを付けます。ロックはセッションに属するので、PostgreSQL のセッションのアドバイザリロックと同じく、接続が切れれば放されます。
- `lockTimeout` はセッションの `lock_wait_timeout` に設定し、秒単位に切り上げます（最小 1 秒）。設定は PostgreSQL と同じく後で戻します。
- `statementTimeout`：MySQL には DDL の文タイムアウトがありません（`max_execution_time` は `SELECT` だけを制限します）。読み取りには `max_execution_time` を、DDL 文には秒単位に切り上げた JDBC のクエリタイムアウトを設定します。Connector/J がその文を中止させ（`KILL QUERY`）、途中で中止したアトミックな DDL 文はロールバックされます（確認済み：メタデータロックを待つ文は 1 秒後に `STATEMENT_TIMEOUT` で止まる）。
- 接続が切れた場合：DDL は全体としてコミットされたかされていないかなので、`information_schema.PARTITIONS` から結果を読み戻します（`VERIFIED_APPLIED` などの結果の意味は同じ）。
- データベースの識別：`@@server_uuid`。Group Replication のメンバーなら `group_replication_group_name` を使い、YugabyteDB のユニバースと同じく 1 つのグループのメンバーが記録を共有できるようにします。
- 時計：`UTC_TIMESTAMP(6)`。
- 親表の識別：データベース名と表名だけです（ID は 0）。パーティション分割された表の ID で、保守を通して変わらないものはありません。パーティションごとに `TABLE_ID` があり、`REORGANIZE` は新しい ID を与え、期限切れで最も低いパーティションが削除されます。そのため、同じ名前で削除して作り直した表は見分けられません。各実行は、実行ロックの下で読んだ表から計画します。
- パーティションと切り離した表：`INNODB_TABLES` にあるその `TABLE_ID` で、読むには `PROCESS` 権限が必要です。期限切れには必要で、作成には不要です。`PROCESS` ではほかのセッションの文も見えます。
- 権限（ユーザーに直接与えたもの）：作成には表への `ALTER`。`DETACH` には `PROCESS`、表への `ALTER`、`DROP`、`INSERT`、`SELECT`、そのデータベースへの `CREATE` と `LOCK TABLES`。`DROP` には `DROP`、`SELECT`、`LOCK TABLES`、`ARCHIVE` にはさらに `ALTER` と、退避先のデータベースへの `CREATE` と `INSERT`。`information_schema` にある `CURRENT_USER()` のユーザー、スキーマ、表の権限から確認します。ロールを通した権限は見えないので、確認は不明となり、その操作は適用しません。
- 退避と削除：もう一度確認する前に、表を `LOCK TABLES ... WRITE` でロックします。ビューが使う表は移動も削除もしません（MySQL はビューを残し、そのビューは失敗するようになります。`VIEW_TABLE_USAGE` から読み、MySQL 8.0.13 以降）。MySQL はトリガーを別のデータベースへ移さないので、トリガーのある表は移動しません。退避先のデータベースで名前が使われている表も移動しません。期限切れには、`INNODB_TABLES` での形が確かな、英字、数字、`_`、`$` だけのデータベース名、表名、パーティション名が必要です。
- パーティションの数：MySQL は 1 表あたり 8,192 パーティションまでです。方言は PostgreSQL と同じく 1,000 を超えると警告し（`MANY_PARTITIONS`）、`maxPartitions` でエラーにもできます。

### 製品とバージョン {#products-and-versions}

- MySQL 8.0 以降（`MySql800` 以降）：アトミックな DDL とデータディクショナリが必要なので、5.7 は理由を付けて拒否します。テストは 8.0（最新）、8.4、9.x で行います。
- MariaDB は別の方言で、本物の切り離しである `ALTER TABLE ... CONVERT PARTITION ... TO TABLE`（10.7 以降）を持ちます。別に設計するまで無効のままです。
- Aurora MySQL は、Aurora PostgreSQL と同じくここではテストできないので無効のままです。

## 実装場所 {#implementation-places}

- `sqlapp-core-mysql`：`MySqlPartitionDdlFactory`、`MySqlPartitionInspector`、`MySqlPartitionApplySupport`、キーの認識。`MySql800` がそれらを返します。
- `sqlapp-core`：計画に「上限だけ」のパーティション（`PartitionDdlFactory` の能力）、最も高い上限からの作成、`MAXVALUE` の分割、記録付きの多段階の切り離しを加えます。`requiresNoTransaction` が真の切り離しは並行の切り離しと同じく実行し、その段階は `PartitionApplySupport.executeDetach` が実行します。コアに製品固有のものは入れません。
- `sqlapp-command`、Gradle：新しい設定はありません。
- ガイドとこの仕様（英語・日本語）。

## テスト {#tests}

- 単体：キーの表の各行の認識、上限、作成の順序、抜けている期間、`MAXVALUE` の分割、切り離しの各段階とその回復。
- Docker の MySQL 8.0、8.4、9.x：キーごとの計画と適用、保持されたメタデータロック（エラー 1205）、空と行ありの `MAXVALUE` パーティション、切り離し、各段階の後で止めて次の実行で完了する切り離し、アーカイブと削除、接続の切断、Group Replication の識別（Docker でグループを起動できれば）。

## 決定事項 {#decisions}

2026-12-13 にメンテナーがすべて推奨どおりに承認しました。

1. 期限切れは `EXCHANGE` と `DROP PARTITION` で行い、PostgreSQL と同じく、どのポリシーも 1 段階で行を消さないようにします。
2. 行のある `MAXVALUE` パーティションは `moveRows` があるときだけ分割し、`maxRows` はその全行を数えます。
3. 最も低いパーティションを削除した後に書かれた古い行は、文書化だけにします。
4. MySQL 8.0 以降とし、最後の 8.0 でテストします。

## 実装の状況 {#implementation-status}

第 1 段階（2026-12-18）：キーの表のすべてのキーでの計画と作成、`MAXVALUE` の分割、抜けている期間、実行ロック、タイムアウト、識別、権限。Docker の MySQL 8.0、8.4、9 で確認しました（`MySqlPartitionMaintenanceTest`、19 件）。3 つすべてで最も高い上限より上への追加、各キー、`Asia/Tokyo` での `UNIX_TIMESTAMP`、抜けている月、空と行ありの `MAXVALUE` パーティション（`DEFAULT_PARTITION_HAS_ROWS`、`DEFAULT_ROWS_OVER_LIMIT`、`NOT_ALLOWED`、その後の移動）、保持されたメタデータロック（エラー 1205、`LOCK_TIMEOUT`、実行ロックの解放）、文タイムアウト、セッション設定の復元、最も低いパーティションの切り離しの計画。

第 2 段階（2026-12-18）：期限切れ。Docker で確認しました（`MySqlPartitionExpiryTest`、8 件）。8.0、8.4、9 での後の実行にわたる切り離し、退避、削除（行、インデックス、`TABLE_ID` が保たれ、ロックが残らない）、保持されたメタデータロックで交換の前に止まった切り離しが保留として報告され、`finalizePending` か `FINALIZE` の許可がなければ拒否され、その後に完了すること、交換の後で止まった切り離しが削除だけで完了すること、両方の表に行がある場合は完了しないこと、`PROCESS` のないユーザー、削除を止めるビュー。

MySQL 8.4 Docker での追加確認（2026-12-19、`MySqlPartitionMaintenanceTest`）：JDBC 境界のフォールトインジェクションによる DDL 実行中の接続切断（`VERIFIED_APPLIED`、`VERIFIED_NOT_APPLIED`、`NEEDS_REVIEW`）、および Group Replication の識別子（`START GROUP_REPLICATION` 前の `mysql-server:<uuid>`、`ONLINE` 後の `mysql-group:<group_name>`、および `approvedPlanFile` との照合）。
