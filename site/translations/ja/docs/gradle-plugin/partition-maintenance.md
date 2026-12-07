# パーティションの保守 {#partition-maintenance}

sqlapp は、表の日付パーティションを前もって用意しておけます。YAML のポリシーに表の時間による分割の仕方を書き、`planPartitionMaintenance` がポリシーとデータベースを比べて足りないものを報告し、`applyPartitionMaintenance` が足りないパーティションを作成します。

| タスク | 内容 | データベースへの影響 |
|---|---|---|
| `planPartitionMaintenance` | 現在の区間とその後の区間のパーティションを計画し、期限切れのパーティションを一覧にし、実行できないことを報告します | 読み取りのみ |
| `applyPartitionMaintenance` | 現在の区間とその後の区間で足りないパーティションを作成します | パーティションを作成します。切り離しや削除はしません |

期限切れのパーティションは報告するだけです。切り離し、削除、退避は、この版では行いません。

## 最小の例 {#minimal-example}

`partition-policies.yaml`:

```yaml
policies:
  - id: events-monthly
    table: public.events
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 3
    retention:
      months: 12
```

`build.gradle`:

```groovy
planPartitionMaintenance {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    policyFile = file('partition-policies.yaml')
    outputFile = layout.buildDirectory.file('partition/plan.json')
}

applyPartitionMaintenance {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    policyFile = file('partition-policies.yaml')
}
```

`gradlew planPartitionMaintenance` は計画を `build/partition/plan.json` に書き、要約をコンソールに出力します。`gradlew applyPartitionMaintenance` は計画し直してから、足りないパーティションを作成します。プラグインと JDBC ドライバーの設定は [はじめに](getting-started.md) を参照してください。

表は、`date`、`timestamp`、`timestamp with time zone` のいずれか 1 列で、すでに RANGE パーティション分割されている必要があります。例：

```sql
CREATE TABLE public.events (
    id bigint NOT NULL,
    created_at timestamptz NOT NULL
) PARTITION BY RANGE (created_at);
```

## ポリシーの設定 {#policy-settings}

| 設定 | 意味 |
|---|---|
| `id` | 必須。計画、記録、レポートで使う、変わらないポリシーの識別子です。ファイル内で重複できません。 |
| `table` | 必須。`schema.table`、または表が 1 つのスキーマにしかない場合は `table`。複数のスキーマに同じ名前がある場合はエラーです。 |
| `interval` | 必須。`DAY` または `MONTH`。暦の 1 日または 1 か月ごとに 1 つのパーティションです。 |
| `timeZone` | 必須。日と月の始まり、および現在の区間を決めるタイムゾーンで、`Asia/Tokyo` や `UTC` などです。必ず指定するので、結果はタスクを実行するマシンに左右されません。 |
| `ahead` | 現在の区間の後に用意しておく区間の数です。既定は `1`。`0` の場合は現在の区間だけです。 |
| `retention` | 任意。パーティションを残す期間で、現在の区間の始まりから数えます。`DAY` のポリシーでは `days: n`、`MONTH` のポリシーでは `months: n` で、`n` は 1 以上です。期限切れとして報告するパーティションを決めるだけで、どの操作も許可しません。 |
| `nameTemplate` | 任意。新しいパーティションの名前です。`{table}` は表の名前、`{start:pattern}` は区間の始まりを `DateTimeFormatter` のパターンで書いたものです。既定は、`MONTH` では `{table}_p{start:yyyyMM}`、`DAY` では `{table}_p{start:yyyyMMdd}` です。 |

パーティションのキーとその型は表から決まり、ポリシーでは指定しません。未知のキー、型の誤り、足りない値はエラーです。エラーはすべて、`policies[1].retention` のように場所付きで報告され、ファイルが正しくなるまでデータベースは読みません。

### 区間と境界 {#periods-and-bounds}

- 計画の対象は、現在の区間と、その後の `ahead` 個の区間です。`MONTH`、`ahead: 3` で 2026-12-05 に実行すると、区間は 2026-12、2027-01、2027-02、2027-03 です。過去の足りない区間は補いません。
- 境界は `timeZone` の暦に従います。1 日を 24 時間として数えることはしません。
- `date` のキーは日付を使います。`timestamp` のキーは `timeZone` の地域の日時を使います。`timestamp with time zone` のキーは、`timeZone` の地域の日時が表す瞬間を使い、`'2027-01-01 00:00:00+09:00'` のようにオフセット付きで書きます。そのため、セッションのタイムゾーンで境界が変わることはありません。
- `timestamp with time zone` のキーで、真夜中の夏時間の切り替えなどにより、区間の境界が地域の時刻に存在しない、または 2 回ある場合はエラーです（`LOCAL_TIME_NOT_UNIQUE`）。境界をずらすことはしません。
- 同じ境界を持つ既存のパーティションは、名前に関係なく作成済みの区間とみなします。複数の区間を含むパーティションは、構成の違いとして報告します（`COVERED_BY_LARGER_PARTITION`）。分割はしません。
- 上限が保持期間の境界以前のパーティションは期限切れです。境界をまたぐパーティションは残します。
- パーティションは表と別のスキーマにあってもかまいません。どのスキーマにあっても見つけます。

### パーティションの名前 {#partition-names}

新しい名前は、データベースの識別子の長さの上限と照らし合わせます。上限はデータベースから、そのエンコーディングのバイト数として読みます（PostgreSQL では `server_encoding` での `max_identifier_length` バイト）。長すぎる名前はエラーで（`NAME_TOO_LONG`）、短くすることはしません。上限またはエンコーディングが分からない場合、操作は準備できていないものとして適用しません。ほかの表が使っている名前はエラーです（`NAME_IN_USE`）。

## 計画の読み方 {#reading-the-plan}

ポリシーごとに 1 つの状態が付きます。

| 状態 | 意味 |
|---|---|
| `NO_CHANGE` | すべての区間にパーティションがあります。 |
| `CHANGES` | 作成するパーティションがあります。 |
| `UNSUPPORTED` | 表、そのキー、またはデータベースに対応していません。 |
| `VALIDATION_FAILED` | ポリシーまたはデータベースの状態が検証を通りませんでした。 |

`UNSUPPORTED` と `VALIDATION_FAILED` は成功として数えません。区間が既存のパーティションの一部と重なる場合や、既存のパーティションの境界を読めない場合は、その表全体を止めます（`stopped: true`）。その表には何も計画せず、問題の一覧に影響する区間を示します。ほかの表は計画します。

JSON の計画（`formatVersion: 1`）には、次のものが入ります。

| 部分 | 内容 |
|---|---|
| `baseTime`、`policies[].policy` | 計画の基準時刻と、既定値を解決したポリシー |
| `environment`、`database` | 製品、版、識別子の上限、データベースの識別情報 |
| `policies[].target` | 表、キーの列と型、現在の区間の始まり、表の OID |
| `policies[].operations` | 作成するパーティションの順序付きの一覧：名前、境界、SQL、その SQL をトランザクション内で実行できるか、前提条件、`ready` |
| `policies[].retention` | 保持期間の境界と期限切れのパーティション |
| `policies[].issues` | 各問題の重要度、コード、パーティション、区間、メッセージ |
| `summary` | 状態ごとのポリシーの数 |

前提条件の状態は `CONFIRMED`、`UNCONFIRMED`、`ENFORCED_BY_DDL` のいずれかです。SQL があり、`UNCONFIRMED` の前提条件がない操作は `ready` です。`ready` は成功を約束するものではありません。権限、ロック、タイムアウトは適用時に確認するためです。`ENFORCED_BY_DDL` は、DDL の実行時にデータベースが条件を確認することを表します。デフォルトパーティションがある場合、パーティションの追加は表のロックを持ったままデフォルトパーティションを走査し、新しい範囲の行があると失敗します。デフォルトパーティションが大きいと、ロックを長く持ちます。

| 値 | 用途 |
|---|---|
| `policyFingerprint` | 既定値を解決したポリシーの同一性 |
| `stateFingerprint` | 観測したデータベースの状態の同一性：製品、版、識別子の上限、表、キー、パーティション |
| `planId` | 計画の同一性：両方の fingerprint、基準時刻、解決した操作 |
| `baseTime` | 時刻に依存する判断の再現 |

`planPartitionMaintenance` は、`2026-12-05T00:00:00Z` のような ISO-8601 の時刻を `baseTime` に受け取り、別の時刻で計画できます。同じ `baseTime` で同じ計画になるのは、ポリシー、データベースの状態、sqlapp の版も同じ場合だけです。

## 適用 {#applying}

`applyPartitionMaintenance` は実行した時刻で計画し直し、表ごとに個別のトランザクションで次の処理を行います。

1. ロックと文のタイムアウトを設定します。
2. その表の実行ロックを、待たずに取得します。
3. 表を読み直し、ロックを持ったまま計画し直します。
4. 表が同じものか、指定されていれば承認済みの計画、前提条件、権限を確認します。
5. 開始を記録し、DDL を順に実行してコミットします。

失敗した表はロールバックし、ほかの表は続けます。その場合、タスクは失敗します。DDL を自動で再実行することはありません。

| 設定 | 意味 |
|---|---|
| `policyFile` | 必須。ポリシーファイルです。 |
| `approvedPlanFile` | 任意。`planPartitionMaintenance` が書いた JSON の計画で、これと照合して適用します。 |
| `runDirectory` | 実行記録のディレクトリです。既定は `<project directory>/partition-maintenance/runs` です。 |
| `lockTimeout` | 1 回のロックを待つ最長の時間で、ISO-8601 の期間で指定します。既定は `PT3S` です。 |
| `statementTimeout` | 1 つの文の最長の実行時間で、ISO-8601 の期間で指定します。既定は `PT30S` です。 |

タイムアウトは 1 ミリ秒から 1 日までです。1 日はこの版の制限です。タイムアウトはロック 1 回、文 1 つごとに適用されるので、作成するパーティションが多い表では、全体ではもっと長くかかることがあります。ロック待ちや文の時間切れは、`LOCK_TIMEOUT` または `STATEMENT_TIMEOUT` として SQLSTATE とともに報告します。

### 結果 {#results}

| 結果 | 意味 |
|---|---|
| `APPLIED` | パーティションを作成し、コミットしました。 |
| `NO_CHANGE` | 作成するものがありません。 |
| `NOT_APPLIED` | 適用していません：計画の問題、未確認の前提条件、権限、承認済みの計画、または差し替えられた表のためです。 |
| `DEFERRED_CONCURRENT` | 適用していません：別の実行がその表の実行ロックを持っていました。次の実行で計画し直します。 |
| `FAILED` | DDL または読み取りが失敗し、ロールバックしました。 |
| `COMMIT_UNCERTAIN` | コミットを送りましたが、その結果が分からず、確認もできませんでした。 |
| `VERIFIED_APPLIED` | コミットの結果が分かりませんでしたが、その後に計画したパーティションが見つかりました。この実行がコミットしたことの証明にはなりません。 |
| `VERIFIED_NOT_APPLIED` | コミットの結果が分かりませんでしたが、その後に表が変わっていないことを確認しました。 |
| `NEEDS_REVIEW` | コミットの結果が分からず、表はどちらの状態でもありません。次の実行の前に確認してください。 |

タスクが成功するのは、すべての表が `APPLIED`、`NO_CHANGE`、`VERIFIED_APPLIED` のいずれかで、すべての記録を書けた場合だけです。`DEFERRED_CONCURRENT` はタスクを失敗させます。

コミットの結果が分からない場合、その接続はコミットせずに `abort` でただちに終わらせ、プールに返し、二度と使いません。そのうえで新しい接続が実行ロックを最長 30 秒待って取得し、表を読みます。データベースが同じものだと示せない場合、結果は `COMMIT_UNCERTAIN` のままです。ドライバーが接続を終わらせられない場合、その接続には触れず、閉じもしません。ドライバーによっては、閉じることで開いたトランザクションをコミットしてしまうためです。

### 実行記録 {#run-records}

```text
partition-maintenance/runs/
  20261206T101530Z-<run id>/
    run.json
    <plan id>.json
```

実行ごとに新しいディレクトリを作り、既存の実行は書き換えません。`run.json` には、実行、データベースの識別情報、要約、接続の状態（`OPEN`、`DISCARDED_AND_CLOSED`、`DISCARDED`）が入ります。表ごとのファイルには、計画と fingerprint、実行した SQL、結果、失敗の種類、SQLSTATE が入ります。ファイルは一時ファイルを経由して一度に置き換えます。実行の開始と各表の開始は DDL の前に書き、書けない場合は何も適用しません。コミット後に記録を書けなかった場合は、データベースの結果とは別に報告します。記録にはパスワードや接続 URL を含めません。記録だけを根拠に再実行しないでください。次の実行は必ずデータベースを読みます。

### 承認済みの計画を適用する {#applying-an-approved-plan}

確認したものだけを適用するには、`planPartitionMaintenance` の JSON を保存し、`approvedPlanFile` に指定します。承認済みの計画は SQL の入力ではありません。タスクは実行ロックを持ったまま計画し直し、新しい計画が承認済みの計画とデータベースの識別情報、表の OID、`policyFingerprint`、`stateFingerprint`、作成するパーティション（境界、順序、前提条件を含む）で一致した場合だけ適用します。作成するものがない表も照合します。どれかが違う場合、たとえば翌月に入った後は、その表には何も適用しません。新しく計画してください。

データベースの識別情報は、PostgreSQL の `system_identifier`、データベースの OID、データベース名です。`system_identifier` は `pg_control_system()` から読みます。ユーザーがこれを実行できない場合、識別情報が不完全になり、承認済みの計画は使えません。データベースの版が変わる前に作った計画は、版が `stateFingerprint` に含まれるため、変更後には一致しません。クラスタの物理コピーは同じ `system_identifier` を持つので、並べて適用先にしないでください。

## 対応するデータベースと制限 {#supported-databases-and-limits}

| 項目 | 対応 |
|---|---|
| データベース | PostgreSQL の Dialect 10 から 19。PostgreSQL 10.23、11.22、18.4 で確認済みで、適用の詳細なケースは 18.4 で実行しました。 |
| PostgreSQL をもとにした製品 | Aurora、AlloyDB、EDB、YugabyteDB は確認するまで有効にしていません。CockroachDB には対応していません。これらは `UNSUPPORTED` として報告します。 |
| 表 | `date`、`timestamp`、`timestamp with time zone` のいずれか 1 列での RANGE パーティション分割 |
| 操作 | 現在の区間とその後の区間で足りないパーティションの作成 |
| 行わないこと | パーティション分割された表の作成、パーティションの分割、デフォルトパーティションからの行の移動、パーティションの切り離し、削除、退避 |

- `planPartitionMaintenance` はデータベースを何も変更しません。
- 表を読む間、セッションの `DateStyle` と `TimeZone` を `ISO, YMD` と `UTC` に設定し、読み終えたら元に戻します。設定できない場合は表を読みません。
- 実行ロックは、`pg_try_advisory_xact_lock` で取得する PostgreSQL のアドバイザリロックです。同じ表に対する sqlapp の実行どうしを分けるもので、ほかのプログラムは止めません。ほかのプログラムが同時に作成したパーティションは PostgreSQL が拒否し、DDL のエラーとして報告します。
- 接続ユーザーには、`SET ROLE` なしで表の所有者の権限があること（`pg_has_role(current_user, owner, 'USAGE')`）と、新しいパーティションのスキーマへの `CREATE` 権限が必要です。足りない場合や確認できない場合、その表には何も適用しません。
- タスクの接続は、それ自身のトランザクションの中にあってはいけません。適用は自分のトランザクションで実行します。

## cron からの実行 {#running-from-cron}

どちらのタスクも毎回実行され、`UP-TO-DATE` にはなりません。

```text
15 3 * * * cd /opt/app && ./gradlew --no-daemon applyPartitionMaintenance >> /var/log/partition-maintenance.log 2>&1
```

- `planPartitionMaintenance` は計画を書いた後、`UNSUPPORTED` または `VALIDATION_FAILED` のポリシーがあると失敗します。その場合もタスクを成功にしておくには `failOnProblems = false` を設定します。接続や出力の失敗は、それでも失敗します。
- `applyPartitionMaintenance` は、[結果](#results) で説明したとおり、すべての表が成功しない限り失敗します。
- タスクが失敗すると、Gradle は 0 以外の終了コードで終わります。cron のジョブやログで `$?` を確認し、表ごとの詳細は実行記録のディレクトリで確認してください。
- 別の実行が表を持っているのを見つけた実行は `DEFERRED_CONCURRENT` を報告して失敗します。実行が重なりうる場合は、間隔を空けてください。

## Java とコマンドの API {#java-and-command-apis}

タスクは `sqlapp-command` の `PlanPartitionMaintenanceCommand` と `ApplyPartitionMaintenanceCommand` を呼び出します。コマンドクラスを使わない場合は、`PartitionMaintenance.plan(catalog, policies, options)` が読み取った `Catalog` から計画し、`PartitionApplier` が接続、`PartitionCatalogLoader`、`PartitionRunRecorder` を使って適用します。`runDirectory` を指定しないコマンドの実行は、ポリシーファイルの隣の `partition-maintenance/runs` に記録します。`PartitionApplier` を直接使うプログラムは、自分の記録方法を渡します。
