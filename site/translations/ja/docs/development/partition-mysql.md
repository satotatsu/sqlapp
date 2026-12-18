# パーティションの保守：MySQL

状態：提案（2026-12-13）。未実装です。特に断りのない事実は、Docker の MySQL 8.4.13 で確認しました。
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
- パーティションは 1 つ前の上限までのすべてを含むので、計画は既存の最も高い上限から上へ、期間ごとにしか作りません。最も高い上限が期間の終わりでなければ、表を止めます（`BOUND_NOT_ALIGNED`）。最も高い上限と現在の期間の間に抜けている期間があれば、それも 1 期間 1 パーティションで作り、新しいパーティションが 2 期間以上を含まないようにします。

### `MAXVALUE` パーティション {#a-maxvalue-partition}

`MAXVALUE` パーティションは、最も高い上限より上の値だけを受け取る、MySQL 版のデフォルトパーティションです。この場合、新しいパーティションはそれを分割して作ります。

```sql
ALTER TABLE shop.orders ALGORITHM=INPLACE, LOCK=SHARED,
  REORGANIZE PARTITION pmax INTO (
    PARTITION orders_p202701 VALUES LESS THAN ('2027-02-01'),
    PARTITION pmax VALUES LESS THAN (MAXVALUE))
```

`REORGANIZE` は新しい範囲の行だけでなく `MAXVALUE` パーティションのすべての行をコピーし、その間は書き込みを止めます（確認済み：`LOCK=NONE` はエラー 1845 で拒否され、`LOCK=SHARED` は動く）。そこで、

- 空の `MAXVALUE` パーティションは、オプションなしで分割します。コピーは空です。
- 行のある `MAXVALUE` パーティションには、PostgreSQL と同じく既存のポリシーオプション `defaultPartition: {moveRows: true, maxRows: n}` とタスクオプション `allowDefaultRowMove` が必要です。すべての行がコピーされるので、`maxRows` は `MAXVALUE` パーティションの全行を制限します（超えると `DEFAULT_ROWS_OVER_LIMIT`）。

### 期限切れ {#expiry}

`expiry.action` の意味は変わりません。`mode: NORMAL` だけです。

- `DETACH` は、行をパーティションと同じ名前の普通の表として、同じデータベースに残します。
  1. `CREATE TABLE db.orders_p202401 LIKE db.orders`
  2. `ALTER TABLE db.orders_p202401 REMOVE PARTITIONING`
  3. `ALTER TABLE db.orders EXCHANGE PARTITION orders_p202401 WITH TABLE db.orders_p202401`
  4. `ALTER TABLE db.orders DROP PARTITION orders_p202401`（空になったもの）
- `ARCHIVE` は、sqlapp が切り離した表を `RENAME TABLE` で別のデータベースに移します。
- `DROP` は、PostgreSQL と同じく sqlapp が切り離した表を削除します。ポリシーが行ごとパーティションを 1 段階で削除することはできません。

4 つの文は 1 つずつコミットします。各段階は後から見分けられる（その名前の空の表がある、パーティションが空で表が行を持つ、パーティションがない）ので、実行は段階ごとに記録し、次の実行が記録から中断した切り離しを完了させます。PostgreSQL の `FINALIZE` と同じ扱いです（`expiry.finalizePending` と、タスクの `FINALIZE` の許可）。3 の前にパーティションと表を読み直し、パーティションが計画した `TABLE_ID` であること、新しい表が空で構造が一致することを確認します（MySQL も確認します）。

最も低いパーティションを削除すると、次のパーティションがそれより古い値をすべて受け取ります。保持期間より古い行が後から書かれると、拒否されずに最も古いパーティションに入ります。ガイドにそう書き、sqlapp は検査制約を加えません。

### ロック、タイムアウト、識別 {#locks-timeouts-and-identity}

- 実行ロック：`GET_LOCK(name, 0)` で取り、`RELEASE_LOCK` で放します。名前は 64 文字まで（確認済み：エラー 4163）なので、`sqlapp:partition:` にデータベースと表のハッシュを付けます。ロックはセッションに属するので、PostgreSQL のセッションのアドバイザリロックと同じく、接続が切れれば放されます。
- `lockTimeout` はセッションの `lock_wait_timeout` に設定し、秒単位に切り上げます（最小 1 秒。切り上げは計画に示します）。設定は PostgreSQL と同じく後で戻します。
- `statementTimeout`：MySQL には DDL の文タイムアウトがありません。JDBC のクエリタイムアウトを使い、文を中止させます。途中で中止したアトミックな DDL 文はロールバックされます。
- 接続が切れた場合：DDL は全体としてコミットされたかされていないかなので、`information_schema.PARTITIONS` と `INNODB_TABLES` から結果を読み戻します（`VERIFIED_APPLIED` などの結果の意味は同じ）。
- データベースの識別：`@@server_uuid`。Group Replication のメンバーなら `group_replication_group_name` を使い、YugabyteDB のユニバースと同じく 1 つのグループのメンバーが記録を共有できるようにします。
- 時計：`UTC_TIMESTAMP(6)`。
- 親表の識別：データベース名と表名に、操作が触るすべてのパーティションの `TABLE_ID` を加えます。同じ名前で作り直した表はパーティション ID で見つかります。
- 権限：表への `ALTER`。`DETACH` には `CREATE`、`INSERT`、`ALTER`、`DROP`。`ARCHIVE` には元のデータベースでの `DROP` と移動先での `CREATE`。`information_schema` の権限が読めれば確認し、読めなければ不明と報告します。
- パーティションの数：MySQL は 1 表あたり 8,192 パーティションまでです。方言は PostgreSQL と同じく 1,000 を超えると警告し（`MANY_PARTITIONS`）、`maxPartitions` でエラーにもできます。

### 製品とバージョン {#products-and-versions}

- MySQL 8.0 以降（`MySql800` 以降）：アトミックな DDL とデータディクショナリが必要なので、5.7 は理由を付けて拒否します。テストは 8.0（最新）、8.4、9.x で行います。
- MariaDB は別の方言で、本物の切り離しである `ALTER TABLE ... CONVERT PARTITION ... TO TABLE`（10.7 以降）を持ちます。別に設計するまで無効のままです。
- Aurora MySQL は、Aurora PostgreSQL と同じくここではテストできないので無効のままです。

## 実装場所 {#implementation-places}

- `sqlapp-core-mysql`：`MySqlPartitionDdlFactory`、`MySqlPartitionInspector`、`MySqlPartitionApplySupport`、キーの認識。`MySql800` がそれらを返します。
- `sqlapp-core`：計画に「上限だけ」のパーティション（`PartitionDdlFactory` の能力）、最も高い上限からの作成、`MAXVALUE` の分割、記録付きの多段階の切り離しを加えます。コアに製品固有のものは入れません。
- `sqlapp-command`、Gradle：新しい設定はありません。
- ガイドとこの仕様（英語・日本語）。

## テスト {#tests}

- 単体：キーの表の各行の認識、上限、作成の順序、抜けている期間、`MAXVALUE` の分割、切り離しの各段階とその回復。
- Docker の MySQL 8.0、8.4、9.x：キーごとの計画と適用、保持されたメタデータロック（エラー 1205）、空と行ありの `MAXVALUE` パーティション、切り離し、各段階の後で止めて次の実行で完了する切り離し、アーカイブと削除、接続の切断、Group Replication の識別（Docker でグループを起動できれば）。

## 未決事項 {#open-questions}

1. 期限切れは上記の `EXCHANGE` と `DROP PARTITION` にするか、行を消す `DROP PARTITION` だけにするか。推奨：PostgreSQL と同じく、どのポリシーも 1 段階で行を消さないように `EXCHANGE`。
2. 行のある `MAXVALUE` パーティションの分割は `moveRows` があるときだけにし、`maxRows` でその全行を数えるか。推奨：はい。
3. 最も低いパーティションを削除した後に書かれた古い行は、文書化だけにするか、最も低いパーティションがそれを受け取る間はポリシーを拒否するか。推奨：文書化だけ。
4. バージョンは MySQL 8.0 以降か、8.4 以降だけか（8.0 は 2026 年 4 月にサポート終了）。推奨：8.0 以降とし、最後の 8.0 でテストする。
