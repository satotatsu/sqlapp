# パーティションの保守：HOUR と YEAR の単位

状態：2026-12-13 に承認・実装（PostgreSQL。10.23、11.22、16、18.4 で確認）。
[パーティションの保守のガイド](../gradle-plugin/partition-maintenance.md)と[パーティションの式のキー](partition-expression-keys.md)を前提にします。

## 問題 {#problem}

ポリシーの `interval` は `DAY` か `MONTH` だけです。表は時単位（ログ、イベント）や、年や年度単位（台帳、アーカイブ）でも分割されます。

## 提案 {#proposal}

```yaml
policies:
  - id: access-log-hourly
    table: public.access_log
    interval: HOUR
    timeZone: Asia/Tokyo
    ahead: 24
    retention:
      hours: 168
  - id: ledger-fiscal
    table: public.ledger
    interval: YEAR
    yearStartMonth: 4
    timeZone: Asia/Tokyo
    ahead: 1
    retention:
      years: 7
```

| 設定 | HOUR | YEAR |
|---|---|---|
| 区間 | `timeZone` の地域時刻の 1 時間 | 1 月 1 日、または `yearStartMonth` の 1 日から始まる暦の 1 年 |
| 既定の名前 | `{table}_p{start:yyyyMMddHH}` | `{table}_p{start:yyyy}`。区間が始まる年 |
| 保持期間 | `hours: n` | `years: n` |
| キーの型 | `timestamp`、`timestamp with time zone`。`date` のキーはエラー | `date`、`timestamp`、`timestamp with time zone` |
| 式のキー | 式のキーの形での `date_trunc('hour', ...)` | `date_trunc('year', ...)`。`yearStartMonth` が 1 か未指定のときだけ |

- `timeZone` は今までどおり必須なので、UTC と地域時刻のどちらを既定にするかは決める必要がありません。`timeZone: UTC` なら UTC の時と名前、`timeZone: Asia/Tokyo` なら日本の業務時間になります。
- `yearStartMonth` は任意で、1〜12、既定は 1、`YEAR` のときだけ指定できます。4 なら、区間 `2026` は 2026-04-01 から 2027-04-01 までです。
- 名前のテンプレートは区間を区別できなければなりません。計画は、現在、`ahead`、保持する区間の名前がすべて違うことを確認し、`HOUR` に `{table}_p{start:yyyyMMdd}` のようなテンプレートを使うと `NAME_IN_USE` を報告します。
- `java.time.Period` には時がないため、保持期間は `Period` ではなく単位の区間の数として持ちます。`PartitionPolicy` の Java API が変わります（1.0 より前なので許容）。YAML は `hours` と `years` のキーが増えるだけです。

## タイムゾーンと夏時間 {#time-zones-and-daylight-saving-time}

- `DAY`、`MONTH`、`YEAR`：変わりません。境界は 0:00 で、ほとんどのゾーンで 1 回だけ存在します（`America/New_York` の切り替えは 2:00）。0:00 に切り替わるゾーンでは、影響する区間だけが `LOCAL_TIME_NOT_UNIQUE` になります。
- `timestamp` のキー、または `AT TIME ZONE` の式の形での `HOUR`：キーは地域時刻なので、どの時の値も 1 回だけです。飛ばされた 1 時間は空のパーティションになり、2 回ある 1 時間は 1 つのパーティションを共有します。エラーにはしません。
- `timestamp with time zone` のキー、または 3 引数の `date_trunc(..., zone)` の形での `HOUR`：夏時間の切り替えは必ず時の境界に当たるので、表が年 2 回止まってしまいます。そこで、Java のタイムゾーンデータでそのゾーンに今後のオフセットの変更がある場合（`ZoneRules.nextTransition(now)` が null でない）、計画は最初から新しいエラー `TIME_ZONE_NOT_FIXED` でポリシーを拒否します。`UTC` か夏時間のないゾーンを使ってください。`Asia/Tokyo` と `UTC` は通り、`America/New_York` は拒否されます。過去の変更は数えません（日本には 1948〜1951 年に夏時間がありました）。`Asia/Kolkata` のように時単位でないオフセットのゾーンも通ります。地域時刻の 1 時間はやはり 1 時間だからです。

## パーティションの数 {#number-of-partitions}

`HOUR` はパーティションが多くなります。`ahead: 24` と `retention: hours: 168` で、付いているパーティションは約 190 個です。作成を制限する新しい設定は作らず、期限切れは今までどおり `maxPerRun` で制限します。

- ガイドでは、`HOUR` では適用を 1 時間に 1 回以上実行し、`ahead` を 2 以上にすることを勧めます。次の 1 時間がいつも用意されているようにするためです。
- パーティションが多いときの負担はデータベースによって違います。PostgreSQL はパーティションが増えると計画が遅くなりますが、ほかのデータベースは同じではありません。そのため、しきい値はコアではなく方言が決めます。方言のパーティションのサポートは、計画が警告（`MANY_PARTITIONS`）を出すパーティション数を返せます。表は止めません。PostgreSQL は 1,000 を返し、YugabyteDB はそれを引き継ぎます。何も返さない方言では確認しません。
- 任意のポリシー設定 `maxPartitions: n` を書くと、データベースに関係なくその表では確認がエラーになります。保持する区間（`ahead + 1` と保持期間の合計）が `n` を超えると、計画は表を止めます。制限するのはポリシーの区間で、実在するパーティション数ではありません。デフォルトパーティション、ポリシー外のパーティション、まだ切り離していないパーティションは数えません。

## 実装場所 {#implementation-places}

- `sqlapp-core`：`PartitionInterval.Unit` に `HOUR` と `YEAR`、年の開始月を追加します。切り捨て、加算、名前、区間の数としての保持期間、`TIME_ZONE_NOT_FIXED`、`MANY_PARTITIONS`。式のキーの確認で `hour` と `year` を受け付けます。
- `sqlapp-command`：ポリシーファイルの `interval`、`yearStartMonth`、`retention.hours`、`retention.years`。エラーは場所付きで報告します。
- `sqlapp-core-postgres`：認識で単位 `hour` と `year` を受け付けます。YugabyteDB は変更不要で、式のキーは引き続き未対応として報告します。

## テスト {#tests}

- 単体：年末、うるう日、年度の始まりをまたぐ切り捨てと加算、名前、保持期間。`America/New_York` では `TIME_ZONE_NOT_FIXED` になり、`Asia/Tokyo`、`UTC`、`Asia/Kolkata` ではならないこと。名前が重複するテンプレート、`MANY_PARTITIONS`、ポリシーファイルのエラー。
- PostgreSQL 10.23 と 18.4 の Docker：`timestamp` と `timestamptz` のキーでの時単位の作成と、変更のない 2 回目の実行。`hh:59:59.999999` の行、デフォルトの行の移動、時単位の期限切れ。年度の表。`date_trunc('hour', ...)` と `date_trunc('year', ...)` のキーと、16 と 18.4 での 3 引数の形。ニューヨークの切り替え日の日時を行に持つ `timestamp` のキー。

## 決定事項 {#decisions}

1. 2026-12-13 決定（メンテナー）：`TIME_ZONE_NOT_FIXED` は今後のオフセットの変更があれば出す。
2. 2026-12-13 決定（メンテナー）：`yearStartMonth` による年度は年の始まりを変えるだけなので、今回に含める。
3. 2026-12-13 決定（メンテナー。パーティションが多いと遅くなるのは一部のデータベースだけ、という指摘を受けて）：警告のしきい値は方言が決め（PostgreSQL は 1,000）、`maxPartitions` でポリシーごとにエラーにできる。
