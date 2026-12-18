# Partition maintenance: HOUR and YEAR intervals

Status: approved and implemented 2026-12-13 (PostgreSQL; checked on 10.23,
11.22, 16 and 18.4).
Builds on the [partition maintenance guide](../gradle-plugin/partition-maintenance.md)
and [partition expression keys](partition-expression-keys.md).

## Problem

A policy `interval` is `DAY` or `MONTH`. Tables are also partitioned by hour
(logs, events) and by year or fiscal year (ledgers, archives).

## Proposal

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

| Setting | HOUR | YEAR |
|---|---|---|
| Period | One hour of the local time of `timeZone` | One calendar year from January 1, or from day 1 of `yearStartMonth` |
| Default name | `{table}_p{start:yyyyMMddHH}` | `{table}_p{start:yyyy}`, the year in which the period starts |
| Retention | `hours: n` | `years: n` |
| Key types | `timestamp`, `timestamp with time zone`; a `date` key is an error | `date`, `timestamp`, `timestamp with time zone` |
| Expression keys | `date_trunc('hour', ...)` in the shapes of the expression keys | `date_trunc('year', ...)`, only when `yearStartMonth` is 1 or not set |

- `timeZone` stays required, so there is no default between UTC and local
  time: `timeZone: UTC` gives UTC hours and names, `timeZone: Asia/Tokyo` gives
  the business hours of Japan.
- `yearStartMonth` is optional, 1 to 12, default 1, and only allowed with
  `YEAR`. With 4, the period `2026` runs from 2026-04-01 to 2027-04-01.
- A name template must tell the periods apart: the plan checks that the names
  of the current, `ahead` and retained periods are all different, and reports
  `NAME_IN_USE` for a template such as `{table}_p{start:yyyyMMdd}` with `HOUR`.
- Retention is kept as a number of periods of the interval, not a
  `java.time.Period`, because a `Period` has no hours. This changes the
  `PartitionPolicy` Java API (allowed before 1.0); the YAML only gains the
  `hours` and `years` keys.

## Time zones and daylight saving time

- `DAY`, `MONTH` and `YEAR`: unchanged. A boundary is midnight, which exists
  once in almost every zone (`America/New_York` switches at 02:00). A zone that
  switches at midnight makes only the affected period
  `LOCAL_TIME_NOT_UNIQUE`.
- `HOUR` with a `timestamp` key, or the `AT TIME ZONE` expression shape: the key
  is a local wall time, so every hour value exists once. The skipped hour gets
  an empty partition and both runs of the repeated hour share one partition.
  No error.
- `HOUR` with a `timestamp with time zone` key, or the 3-argument
  `date_trunc(..., zone)` shape: every daylight saving change falls on an hour
  boundary, so the table would stop twice a year. Instead the plan rejects the
  policy at once when the zone has any future offset change in the Java time
  zone data (`ZoneRules.nextTransition(now)` is not null), with the new error
  `TIME_ZONE_NOT_FIXED`: use `UTC` or a zone without daylight saving time.
  `Asia/Tokyo` and `UTC` pass; `America/New_York` is rejected. Past changes do
  not count (Japan had daylight saving time from 1948 to 1951). Zones with
  offsets that are not whole hours, such as `Asia/Kolkata`, pass: their local
  hours are still one hour long.

## Number of partitions

`HOUR` makes many partitions: `ahead: 24` and `retention: hours: 168` keep about
190 attached partitions. Nothing new limits creation; expiry keeps its
`maxPerRun`.

- The guide recommends running the apply at least once an hour with `ahead` of
  2 or more for `HOUR`, so the next hour is always ready.
- The cost of many partitions depends on the database: PostgreSQL plans
  slower as partitions grow, other databases differ. So the threshold comes
  from the dialect, not from the core: the partition support of a dialect may
  give a number of partitions above which the plan warns
  (`MANY_PARTITIONS`), without stopping the table. PostgreSQL gives 1,000;
  YugabyteDB inherits it; a dialect that gives none is not checked.
- An optional policy setting `maxPartitions: n` turns the check into an error
  for that table, whatever the database: the plan stops the table when the
  periods to keep, `ahead + 1` plus the retention, are more than `n`. It
  limits the periods of the policy, not the partitions that exist: a default
  partition, partitions outside the policy and partitions not yet detached are
  not counted.

## Implementation places

- `sqlapp-core`: `PartitionInterval.Unit` gains `HOUR` and `YEAR` and a year
  start month; floor, plus, names, retention as a count; `TIME_ZONE_NOT_FIXED`,
  `MANY_PARTITIONS`; the expression key check accepts `hour` and `year`.
- `sqlapp-command`: `interval`, `yearStartMonth`, `retention.hours` and
  `retention.years` in the policy file, with errors by place.
- `sqlapp-core-postgres`: the recognizer accepts the units `hour` and `year`.
  YugabyteDB needs no change; it still reports expression keys as unsupported.

## Tests

- Unit: floor and plus across a year end, a leap day and a fiscal year start;
  names; retention; `TIME_ZONE_NOT_FIXED` for `America/New_York`, not for
  `Asia/Tokyo`, `UTC` or `Asia/Kolkata`; a template that repeats names;
  `MANY_PARTITIONS`; policy file errors.
- Docker on PostgreSQL 10.23 and 18.4: hourly creation and a second run with no
  change on `timestamp` and `timestamptz` keys, rows at `hh:59:59.999999`,
  the moving of default rows and hourly expiry; a fiscal year table; the
  `date_trunc('hour', ...)` and `date_trunc('year', ...)` keys, and the
  3-argument shape on 16 and 18.4; a `timestamp` key over the New York change
  days, with the dates of the change as rows.

## Decisions

1. Decided 2026-12-13 (maintainer): `TIME_ZONE_NOT_FIXED` from any future
   offset change.
2. Decided 2026-12-13 (maintainer): fiscal years with `yearStartMonth` are part
   of this change, since they only change the start of the year.
3. Decided 2026-12-13 (maintainer), after noting that only some databases
   slow down with many partitions: the warning threshold comes from the dialect
   (PostgreSQL 1,000), and `maxPartitions` makes it an error per policy.
