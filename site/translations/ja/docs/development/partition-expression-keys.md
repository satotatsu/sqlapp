# パーティションの保守：式 1 つの RANGE キー {#partition-maintenance-a-range-key-of-one-expression}

状態：2026-12-12 に下記の変更付きで承認、2026-12-12 に実装（PostgreSQL。10.23、11.22、15、16、18.4 で確認）。最初は PostgreSQL だけ。
[パーティションの保守のガイド](../gradle-plugin/partition-maintenance.md)と
[デフォルトパーティションからの行の移動](partition-default-rows.md)を前提にします。

## 問題 {#problem}

パーティションの保守が計画・適用するのは、`date`、`timestamp`、`timestamptz` の列 1 つの
RANGE キーだけです。表は列の期間で分割されることもあります。例：

```sql
CREATE TABLE public.events (
    id bigint,
    created timestamp NOT NULL
) PARTITION BY RANGE (date_trunc('month', created));
```

このような表は `UNSUPPORTED_KEY`(キーが式)になります。Schema モデルは列と式のキーをすでに
読み取り・書き出し・作成できます。この提案は、そのキーのパーティションを計画・適用する話です。

## PostgreSQL 10.23 と 18.4 で確認した事実 {#facts-checked-on-postgresql-1023-and-184}

- パーティションキーには `IMMUTABLE` の関数しか使えません。`date_trunc(text,
  timestamptz)` は `STABLE`(`TimeZone` 設定に依存)なので、`timestamptz` 列への
  `date_trunc('month', created)` は PostgreSQL 自身が拒否します。`date` 列でも同じ関数に解決され、
  拒否されます。
- `date_trunc(text, timestamp)`(OID 2020)と `timezone(text, timestamptz)`、つまり
  `created AT TIME ZONE 'Asia/Tokyo'`(OID 1159)は `IMMUTABLE` です。どちらも
  `timestamp without time zone` を返します。
- `date_trunc(text, timestamptz, text)`(OID 1284)は PostgreSQL 12 からあり、`timestamptz` を返しますが、
  12〜15 では `STABLE`、16 から `IMMUTABLE` です。15.20(`STABLE`、これを使うキーは拒否される)と
  16.16(`IMMUTABLE`、受け付けられる)で確認しました。
- `pg_get_partkeydef` の文字列は版と `search_path` で変わります。`AT TIME ZONE` の形は、10 では
  `timezone('Asia/Tokyo'::text, created)`、18 では `(created AT TIME ZONE 'Asia/Tokyo'::text)` と書かれます。
  `search_path` で `public` が `pg_catalog` より前にあると、組み込み関数は
  `pg_catalog.date_trunc(...)`、ユーザー関数 `public.date_trunc` は `date_trunc(...)` と書かれます。
  文字列では関数を特定できません。
- `pg_partitioned_table.partexprs`(ノードツリー)は、関数を OID(`:funcid 2020`)、定数を型とバイト列、
  列を `:varattno` で表し、10 と 18 で同じ形です。`partclass` は演算子クラス(`timestamp_ops`、
  `timestamptz_ops`)を示します。
- PostgreSQL は、式が決して返さない境界も受け付けます。たとえば月単位のキーに
  `FROM ('2027-01-01 00:00:01')` です。その月の行は行き先のパーティションがなくなります
  (またはデフォルトパーティションに入ります)。

## 対象範囲 {#scope}

対応するキーの形(キーの要素は 1 つだけ)：

| キー | 列の型 | キーの型 | 間隔 | 版 |
|---|---|---|---|---|
| `date_trunc('month', created)` | `timestamp` | `timestamp` | `MONTH` | 10 以降 |
| `date_trunc('day', created)` | `timestamp` | `timestamp` | `DAY` | 10 以降 |
| `date_trunc('month', created AT TIME ZONE 'Asia/Tokyo')` | `timestamptz` | `timestamp` | `MONTH` | 10 以降 |
| `date_trunc('day', created AT TIME ZONE 'Asia/Tokyo')` | `timestamptz` | `timestamp` | `DAY` | 10 以降 |
| `date_trunc('month', created, 'Asia/Tokyo')` | `timestamptz` | `timestamptz` | `MONTH` | 16 以降 |
| `date_trunc('day', created, 'Asia/Tokyo')` | `timestamptz` | `timestamptz` | `DAY` | 16 以降 |

PostgreSQL 自身がキーとして受け付けない形は、エラーの説明と負のテストに残します：`timestamptz` 列や
`date` 列への 2 引数の `date_trunc`(`STABLE`)と、16 より前の 3 引数の形(`STABLE`)です。

対象外(理由を付けて `UNSUPPORTED_KEY`)：ほかの関数・演算子・キャスト、同名のユーザー関数、
ほかの単位(`week`、`year`、`hour`)、要素が 2 つ以上のキー、LIST や HASH のキー。
YugabyteDB などの PostgreSQL 派生製品は、それぞれ確認するまで列のキーだけのままです。

## ポリシー {#policy}

追加はありません。キーはポリシーではなくデータベースから取ります：

```yaml
policies:
  - id: events-monthly
    table: public.events
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 2
    retention:
      months: 12
```

- キーの単位は `interval` と一致が必須です。`month` のキーに `DAY`、`day` のキーに `MONTH` は
  設定エラーです(`day` のキーに `MONTH` は正しく動きますが、必要になるまで対象外にします)。
- `timeZone` は、これまでどおり基準時刻から現在の期間を決めるためだけに使います。
- キーにタイムゾーンがある場合は、IANA の地域名(`Asia/Tokyo` のような `Area/Location`)か `UTC` で、
  `timeZone` と同じであることが必須です。`JST`、`+09`、`Etc/GMT-9` のような略称、オフセット、`Etc/` の名前は
  拒否します。PostgreSQL は `+09` を POSIX 式に、UTC の 9 時間西と読みます。ほかの書き方を同じタイムゾーンとは
  みなしません。

## キーの認識 {#recognizing-the-key}

PostgreSQL のサポートは、これまでと同じカタログクエリで表と一緒に `partexprs` と `partclass` を読み、
次をすべて満たすときだけキーを受け付けます：

1. キーの要素が 1 つで、それが式である(`partattrs` が `0`)。
2. 最上位のノードが `FUNCEXPR` で、その `funcid` が
   `'pg_catalog.date_trunc(text,timestamp without time zone)'::regprocedure`、
   または 16 以降で、サーバー上の `provolatile` が `i` の
   `'pg_catalog.date_trunc(text,timestamp with time zone,text)'::regprocedure` である。
   固定の OID ではなく、同じクエリでシグネチャから解決する。
3. 単位が `text` 型の `CONST` で、値が `month` か `day`。
4. 値が、パーティション分割された表の `timestamp` 型の `VAR`、または `CONST` のタイムゾーンと
   `timestamptz` 型の `VAR` に対する
   `'pg_catalog.timezone(text,timestamp with time zone)'::regprocedure` の `FUNCEXPR`。
   3 引数の形は、`timestamptz` 型の `VAR` と `CONST` のタイムゾーンを取る。
5. 演算子クラスが、キーの型の既定のもの(`timestamp_ops` または `timestamptz_ops`)。
6. 引数の構造、列番号、列の型、定数の型と値、結果の型がすべて一致する。関数の OID だけでは足りない。

それ以外は対象外です。ノードツリーは内部形式なので、読み取りは PostgreSQL の Dialect モジュールに閉じ、
対応するすべての版でテストします。知らないノードの種類や欠けた項目があれば、推測せずに対象外にします。
`pg_get_partkeydef` の文字列からキーを認識することはしません。

解決したキーは core の新しい値(種別 `EXPRESSION`、関数、単位、列、列の型、キーの型、
タイムゾーン、演算子クラス)として、今の列のキーと並べて持ちます。計画は両方で 1 つの境界計算を
共有します。

## 境界 {#bounds}

境界は、列ではなくキーの値に対する半開区間です。東京で基準時刻 2026-12-05、`ahead: 2` の場合：

| 期間 | 下限 | 上限 |
|---|---|---|
| 12 月 | `2026-12-01 00:00:00` | `2027-01-01 00:00:00` |
| 1 月 | `2027-01-01 00:00:00` | `2027-02-01 00:00:00` |
| 2 月 | `2027-02-01 00:00:00` | `2027-03-01 00:00:00` |

```sql
CREATE TABLE public.events_p202612 PARTITION OF public.events
    FOR VALUES FROM ('2026-12-01 00:00:00') TO ('2027-01-01 00:00:00');
```

`created = 2026-12-31 23:59:59.999999` の行はキーが `2026-12-01` になり、12 月に入ります。
列の値に戻す変換はしません。

- `timestamp` のキーの形では、境界は地域の日時で、今の `timestamp` 列と同じように計算します。
  タイムゾーンの計算は要りません。タイムゾーンが飛ばす真夜中も、境界としては有効です。
- 3 引数の形では、境界と保持期間の境界は、キーの単位とタイムゾーンを使ってデータベースが計算する時点です。
  計画は各期間について、その期間の中の時点(そのタイムゾーンでの日の正午、または月の 15 日)を
  `pg_catalog.date_trunc(unit, value, zone)` に渡します。これで JVM とサーバーのタイムゾーンデータの違いが
  境界をずらすことはなく、夏時間で飛ばされる真夜中もデータベースが選ぶ時点になります。計画には UTC の
  時点として保存します。重複、逆転、空の区間になる境界は、その表を止めます。適用は境界を計算し直し、
  承認済みの計画と違えば承認済みの計画を拒否します。
- 既存のパーティションの境界は、これまでどおり厳密に読みます。キーの `month` や `day` の開始でない有限の境界
  (3 引数の形ではデータベースで確認)は、新しいエラー `BOUND_NOT_ALIGNED` でその表を止めます。
  そのようなパーティションは、ポリシーの暦の期間との対応を保証できないためです。単位に揃った広いパーティション、
  上限・下限のないパーティション、重なりは今の扱いのままです。

## 期限切れ、退避、削除 {#expiry-archive-and-drop}

変更しません。期限切れの判定は、パーティションの上限と保持期間の境界(どちらもキーの値)を比べます。
対応する形では、キーの 1 か月・1 日はそのまま期間の 1 か月・1 日です。`NORMAL`、`CONCURRENTLY`、
`FINALIZE`、実行記録、退避、削除はキーではなく表に対して働きます。

## デフォルトパーティションの行 {#default-partition-rows}

計画での件数の確認と、適用での行の移動は、認識した形から sqlapp が生成するキーの式で行います。
関数はすべて `pg_catalog` で修飾します：

```sql
SELECT count(*) FROM (SELECT 1 FROM public.events_default
    WHERE pg_catalog.date_trunc('month', created) >= '2026-12-01 00:00:00'
      AND pg_catalog.date_trunc('month', created) <  '2027-01-01 00:00:00'
    LIMIT 11) t;
```

件数の確認、移動する行の抽出、アタッチ前に付ける `CHECK` 制約、移動後に行が残っていないことの確認は、
すべて解決したキーと型付きの境界から作るこの条件を使います。許可(`allowDefaultRowMove`)、ロック、
トランザクション、ロック後の確認は列のキーと同じです。キーが `NULL` の行(NULL を許す列)はどの範囲にも
一致せず、デフォルトパーティションに残ります。データベースから読んだ文字列は SQL に入れないので、
`search_path` やユーザー関数で実行内容が変わることはありません。境界が単位に揃っているため、
`timestamp` の形ではキーへの条件は `created >= lower AND created < upper` と同じです。`created` の
インデックスが効くよう列の形を使うのは後の最適化で、この提案には含めません。

## 計画、承認済みの計画、記録 {#plan-approved-plan-and-records}

- 計画はキーを示します：種別 `COLUMN` または `EXPRESSION`、認識した形
  (`date_trunc(month, column)`、`date_trunc(day, column AT TIME ZONE zone)` など)、列とその型、
  キーの型、単位、タイムゾーン、演算子クラス、対象外のキーならその理由。
- `stateFingerprint` に解決したキー(関数のシグネチャ、単位、列、型、タイムゾーン、演算子クラス)を
  含めるので、計画後にキーが変われば承認済みの計画は拒否されます。
- 適用は、実行ロックを取った後にキーを解決し直し、違っていればその表を止めます。この変更より前に
  書かれた承認済みの計画にはキーの項目がないので、計画の作り直しを求めて拒否します。

## 実装場所 {#implementation-places}

- `sqlapp-core`：解決したキーの値、共通の境界計算、単位の確認、`BOUND_NOT_ALIGNED`、
  計画レポートの項目とフィンガープリント。
- `sqlapp-core-postgres`：カタログクエリの追加、ノードツリーの読み取りと認識、キーの式を使う
  `countRows` と `moveDefaultRows`、3 引数の形のデータベースで計算する境界。YugabyteDB は確認するまで
  式のキーを対象外と報告します。
- YAML のキーは追加しません。

## テスト {#tests}

- ユニット：10 と 18 のノードツリーからの各形の認識。ユーザーの `public.date_trunc`、ほかの単位、
  キャスト、演算子、ほかのタイムゾーン、略称、オフセットの拒否。単位の不一致。`BOUND_NOT_ALIGNED`。
  キーが変わったときのフィンガープリントの変化。
- PostgreSQL 10.23 と 18.4 の Docker。3 引数の形は 15(PostgreSQL が拒否)と 16、18.4(計画と適用)：月次・日次の作成と、変化のない
  2 回目の実行。月末日・2 月 29 日・年越しの 23:59:59.999999 の行。東京と夏時間のあるタイムゾーンでの、
  真夜中付近の行に対する `AT TIME ZONE` の形。ユーザーの `date_trunc` を先に置いた `search_path`。
  単位に揃わない既存のパーティション。デフォルトパーティションの行の件数確認、移動、`maxRows` 超過での拒否。
  `NORMAL` の切り離し、`CONCURRENTLY`、中断した切り離しの後の `FINALIZE`(14 以降)。キーを変えた後の
  承認済みの計画の拒否。

## 決定(メンテナー、2026-12-12) {#decisions-maintainer-2026-12-12}

1. 3 引数の `date_trunc(unit, column, zone)` の形は、PostgreSQL 16 以降で最初の版に含める。サーバー上で
   関数のシグネチャと `provolatile = 'i'` を確認し、境界はデータベースで計算する。
2. キーの単位は `interval` と一致が必須：`month` は `MONTH`、`day` は `DAY`。不一致は設定エラー。
3. 式のキーでもデフォルトパーティションの行を移動する。許可、ロック、トランザクション、確認は列のキーと同じで、
   条件は生成する。
