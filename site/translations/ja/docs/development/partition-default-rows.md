# パーティションの保守: デフォルトパーティションからの行の移動 {#partition-maintenance-moving-rows-out-of-the-default-partition}

状態: 2026-12-12 実装済み。PostgreSQL 11 以降(デフォルトパーティションは 11 から)。利用者向けの説明は
[デフォルトパーティションからの行の移動](../gradle-plugin/partition-maintenance.md#moving-rows-out-of-the-default-partition)
にあります。

## 問題 {#problem}

表にデフォルトパーティションがあると、パーティションのない区間の行はそこに入ります。その区間の
パーティションを後から作ると失敗します。デフォルトパーティションに新しい範囲の行があるあいだ、
PostgreSQL は `CREATE TABLE ... PARTITION OF` を SQLSTATE `23514`("updated partition
constraint for default partition would be violated")で拒否します。いまは計画が警告する
(`DEFAULT_PARTITION_PRESENT`)だけで、適用は DDL で失敗します。

## 対象 {#scope}

- パーティションの保守が作る、現在の区間とその後の区間のパーティションの作成だけです。その範囲の
  行を、同じトランザクションでデフォルトパーティションから新しいパーティションへ移します。
- RANGE の表の、通常の表(`relkind r`)であるデフォルトパーティションだけです。期限切れの区間の行や、
  ポリシーのどの区間にも属さない行の移動は対象外です。
- CockroachDB と、PostgreSQL をもとにしたほかの製品は、それぞれ確認するまで対象外です。YugabyteDB YSQL 15 では
  提供し、2025.2.0.0 と 2026.1.2.0 で確認しました。`LOCK TABLE` にはテーブル単位のロック
  (`enable_object_locking_for_table_locks`)が必要で、ないと `0A000` で失敗してトランザクションをロールバックします。

## ポリシーと適用 {#policy-and-apply}

```yaml
policies:
  - id: events-monthly
    table: public.events
    # ...
    defaultPartition:
      moveRows: true
      maxRows: 100000      # required with moveRows
```

```groovy
applyPartitionMaintenance {
    // ...
    allowDefaultRowMove = true   // default false
}
```

期限切れの操作と同じく、両側で許可が必要です。`maxRows` は必須です。新しいパーティション 1 つあたりに
移す行の上限で、1 回の実行がロックを持ったまま書き換えてよい行数に正直な既定値はないためです。
`moveRows` がなければ何も変わりません。ただし、新しい範囲の行がデフォルトパーティションにあると、
適用が DDL で失敗するのを待たずに、計画がエラー(下記)として報告します。

## 計画 {#plan}

デフォルトパーティションがあるときは、作成するパーティションごとに、デフォルトパーティションにある
新しい範囲の行を最大 `maxRows + 1` 件まで数えます
(`SELECT count(*) FROM (SELECT 1 FROM <default> WHERE <range> LIMIT n)`)。
デフォルトパーティションを読みますが、何も変更しません。

- 行がない: 作成はいまと同じ計画です(`CREATE_RANGE`)。
- 行があり `moveRows`: 作成を `CREATE_RANGE_MOVING_DEFAULT_ROWS` として、行数とすべての手順の SQL を
  付けて計画します。行数は参考で、適用はもう一度数えます。
- 行があり `moveRows` なし: エラー `DEFAULT_PARTITION_HAS_ROWS`。その表は止めます。`moveRows` がないときは、
  行があるかどうかだけを読みます(`LIMIT 1`)。
- `maxRows` を超える: エラー `DEFAULT_ROWS_OVER_LIMIT`。その表は止めます。

前提条件です。満たさないものはそれぞれ計画のエラーで、その表を止めます。

1. パーティション分割された表にもデフォルトパーティションにも、参照する外部キーがない。
   ないと、デフォルトパーティションからの `DELETE` が、ほかの表の `ON DELETE` の動作
   (`CASCADE`、`SET NULL`)を起こします。
2. デフォルトパーティションとパーティション分割された表に、ユーザーの行トリガーもルールもない。
   `DELETE` はデフォルトパーティションのトリガーを起こし、新しい表への `INSERT` は何も起こさないので、
   トリガーの整合を保てません。
3. デフォルトパーティションが通常の表で、外部テーブルやパーティション分割された表ではない。
4. 削除を公開するパブリケーションが表またはデフォルトパーティションを含むとき、デフォルトパーティションに
   レプリカ識別子(`REPLICA IDENTITY DEFAULT` の主キー、`USING INDEX` のインデックス、または `FULL`)がある。
   ないと PostgreSQL は `DELETE` を拒否します。生成列を公開しない `REPLICA IDENTITY FULL` を PostgreSQL 18 が
   拒否するなど、パブリケーションのほかの規則はデータベースに任せます。その場合、移動は失敗してロールバックします。

満たさない前提条件は、エラー `DEFAULT_ROWS_NOT_MOVABLE` になります。

論理レプリケーション(パブリケーション)からは、移動は `DELETE` と `INSERT` に見えます。
パーティション分割された表がパブリッシュされているときは、警告として報告します。

## 適用 {#apply}

その表の作成のトランザクションで、実行ロックのもと、該当するパーティションごとに次を行います。

1. `LOCK TABLE <default> IN SHARE ROW EXCLUSIVE
   MODE` でデフォルトパーティションをロックします(`lock_timeout` で上限)。読み取りは続けられ、
   デフォルトパーティションへの書き込みは待つので、移動中に新しい範囲の行が入ることはありません。
2. 前提条件をもう一度確認し、範囲の行をもう一度数えます。`maxRows` を超えれば、何も変えずにその表を
   失敗にします。
3. 新しいパーティションを単独の表として作ります:
   `CREATE TABLE <new> (LIKE <parent> INCLUDING DEFAULTS INCLUDING CONSTRAINTS
   INCLUDING GENERATED INCLUDING STORAGE INCLUDING COMMENTS)`(`INCLUDING
   GENERATED` は PostgreSQL 12 から)。境界と同じ `CHECK` 制約を付け、接続のときにもう一度走査しないように
   します。
4. 親の列を並べた 1 つの文で行を移します(生成列は除き、ID 列には `OVERRIDING SYSTEM VALUE`):
   `WITH moved AS (DELETE FROM <default> WHERE <range> RETURNING <columns>)
   INSERT INTO <new> (<columns>) SELECT <columns> FROM moved`。移した行数は手順 2 の行数と
   一致しなければなりません。
5. `ALTER TABLE <parent> ATTACH PARTITION <new> FOR VALUES FROM (...) TO (...)`。
   PostgreSQL はデフォルトパーティションを走査して範囲の行が残っていないことを確かめ、親のインデックスを
   新しいパーティションに作成または接続します。
6. 手順 3 の `CHECK` 制約を削除してコミットします。

どこで失敗してもトランザクション全体をロールバックします。行はデフォルトパーティションに残り、
パーティションは作られません。コミットの結果がわからないときは、作成と同じく確認します。新しい接続、
識別情報、実行ロックのあと、計画した境界のパーティションがあり、デフォルトパーティションに範囲の行が
残っていなければ `VERIFIED_APPLIED`、パーティションがなく行がデフォルトパーティションに残っていれば
`VERIFIED_NOT_APPLIED`、それ以外は `NEEDS_REVIEW` です。

ロックと時間: 移動のあいだずっとデフォルトパーティションをロックし、接続のときはそれを走査するために
`ACCESS EXCLUSIVE` のロックを取ります(PostgreSQL 11 ではパーティション分割された表にも。12 以降は
そちらは `SHARE UPDATE EXCLUSIVE`)。デフォルトパーティションが大きいと、全体を走査するあいだこれらの
ロックが続きます。上限は `statementTimeout` です。

## 承認と記録 {#approval-and-records}

- 承認済みの計画には、そのパーティションの操作 `CREATE_PARTITION_MOVING_DEFAULT_ROWS` が載ります
  (方言の操作は `CREATE_RANGE_MOVING_DEFAULT_ROWS`)。`defaultRowMove` に、デフォルトパーティション、その OID、
  数えた行数、列が入ります。いま移動が必要なパーティションに承認済みの計画が `CREATE_PARTITION` を載せている
  場合、またはその逆の場合は一致せず、その表には何も適用しません。行数は比べません。
- 開始の記録には、`defaultRowMoves` に、パーティション、範囲、デフォルトパーティションとその OID、数えた行数、
  `maxRows` を書きます。表の記録には `movedRows` を書きます。

## 結果 {#results}

表の作成の結果は、パーティションごとに `movedRows` を、いまと同じ状態とともに報告します。
行の移動を許可されていない実行(ポリシーに `moveRows` があり `allowDefaultRowMove` が false)は、
その表について `NOT_ALLOWED` になり、実行を失敗させます。その表には何も作りません。

## テスト {#tests}

- 単体(`PartitionDefaultRowsPlannerTest`、`PostgresPartitionDdlFactoryTest`、`PartitionPolicyFileTest`):
  計画の状態とエラー、前提条件、パブリケーションの警告、承認済みの計画の操作、各手順と行数を数える SQL、
  ポリシーファイル。
- Docker の PostgreSQL 11.22、14.22、18.4(`PostgresPartitionDefaultRowsTest`): 承認済みの計画と追加の 1 行での
  行の移動、インデックスの接続、識別列の値の保持、生成列(12 以降)。18.4 では、タスクが許可しない場合、
  `moveRows` なしの行、`maxRows` の超過、デフォルトパーティションのトリガー、参照する外部キー、レプリカ識別子の
  ないパブリケーションとあるパブリケーション、ロックを持つ書き込み(`LOCK_TIMEOUT`、変更なし)、移動の後の
  ATTACH の失敗によるロールバック。
- 18.4 での結果不明のコミットの確認: 反映されたコミットは `VERIFIED_APPLIED`、ロールバックされたコミットは
  `VERIFIED_NOT_APPLIED`(実際のコミットまたはロールバックの後で `commit` が失敗する接続を使う)。
- Docker の YugabyteDB 2025.2.0.0 と 2026.1.2.0(`YugabytePartitionMaintenanceTest`): 行の移動、ロックを持つ書き込み
  (`LOCK_TIMEOUT`、変更なし)、テーブル単位のロックがない場合の `0A000`(変更なし)。

## 決定事項 {#decisions}

決定(2026-12-12):

- デフォルトパーティションへの書き込みは、`SHARE ROW EXCLUSIVE` で `lock_timeout` まで
  待たせる。移動に `NOWAIT` は使わない。
- パブリケーションに含まれる親表は、エラーではなく警告とする。
