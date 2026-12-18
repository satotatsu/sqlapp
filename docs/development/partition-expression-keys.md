# Partition maintenance: a RANGE key of one expression

Status: approved 2026-12-12 with the changes below; implemented 2026-12-12
(PostgreSQL; checked on 10.23, 11.22, 15, 16 and 18.4).
PostgreSQL only at first.
Builds on the [partition maintenance guide](../gradle-plugin/partition-maintenance.md)
and [moving rows out of the default partition](partition-default-rows.md).

## Problem

Partition maintenance plans and applies only a RANGE key of one `date`,
`timestamp` or `timestamptz` column. Tables are also partitioned by the period
of a column, for example:

```sql
CREATE TABLE public.events (
    id bigint,
    created timestamp NOT NULL
) PARTITION BY RANGE (date_trunc('month', created));
```

Such a table gets `UNSUPPORTED_KEY` ("the partition key is an expression"). The
Schema model already reads, writes and creates keys of columns and expressions;
this proposal is about planning and applying partitions for them.

## Facts checked on PostgreSQL 10.23 and 18.4

- A partition key may use only `IMMUTABLE` functions. `date_trunc(text,
  timestamptz)` is `STABLE` (it depends on the `TimeZone` setting), so
  `date_trunc('month', created)` on a `timestamptz` column is rejected by
  PostgreSQL itself. On a `date` column it resolves to the same function and is
  rejected too.
- `date_trunc(text, timestamp)` (OID 2020) and `timezone(text, timestamptz)`,
  that is `created AT TIME ZONE 'Asia/Tokyo'` (OID 1159), are `IMMUTABLE`. Both
  give `timestamp without time zone`.
- `date_trunc(text, timestamptz, text)` (OID 1284) exists from PostgreSQL 12
  and gives `timestamptz`, but it is `STABLE` in 12 to 15 and `IMMUTABLE` from
  16. Checked on 15.20 (`STABLE`, a key with it is rejected) and 16.16
  (`IMMUTABLE`, accepted).
- `pg_get_partkeydef` text depends on the version and on `search_path`: the
  `AT TIME ZONE` form is written `timezone('Asia/Tokyo'::text, created)` by 10
  and `(created AT TIME ZONE 'Asia/Tokyo'::text)` by 18, and with `public`
  before `pg_catalog` in `search_path` the built-in function is written
  `pg_catalog.date_trunc(...)` while a user function `public.date_trunc` is
  written `date_trunc(...)`. The text cannot identify the function.
- `pg_partitioned_table.partexprs` (a node tree) names the function by OID
  (`:funcid 2020`), the constants by type and bytes and the column by
  `:varattno`, in the same form on 10 and 18. `partclass` gives the operator
  class (`timestamp_ops`, `timestamptz_ops`).
- PostgreSQL accepts a bound that the expression can never produce, such as
  `FROM ('2027-01-01 00:00:01')` for a monthly key. Rows of that month then
  have no partition (or go to the default partition).

## Scope

Supported key shapes, one key element only:

| Key | Column type | Key type | Interval | Version |
|---|---|---|---|---|
| `date_trunc('month', created)` | `timestamp` | `timestamp` | `MONTH` | 10+ |
| `date_trunc('day', created)` | `timestamp` | `timestamp` | `DAY` | 10+ |
| `date_trunc('month', created AT TIME ZONE 'Asia/Tokyo')` | `timestamptz` | `timestamp` | `MONTH` | 10+ |
| `date_trunc('day', created AT TIME ZONE 'Asia/Tokyo')` | `timestamptz` | `timestamp` | `DAY` | 10+ |
| `date_trunc('month', created, 'Asia/Tokyo')` | `timestamptz` | `timestamptz` | `MONTH` | 16+ |
| `date_trunc('day', created, 'Asia/Tokyo')` | `timestamptz` | `timestamptz` | `DAY` | 16+ |

Shapes PostgreSQL itself does not accept as a key, kept in the error text and
in negative tests: the 2-argument `date_trunc` on a `timestamptz` or a `date`
column (`STABLE`), and the 3-argument form before 16 (`STABLE`).

Not supported, with `UNSUPPORTED_KEY` naming the reason: any other function,
operator or cast, a user function of the same name, other units (`week`,
`year`, `hour`), a key of more than one element, and LIST or HASH keys.
YugabyteDB and other products built on PostgreSQL stay on column keys until
each is checked.

## Policy

Nothing new. The key comes from the database, not from the policy:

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

- The unit of the key must equal `interval`: a `month` key with `DAY`, or a
  `day` key with `MONTH`, is a configuration error. (A `day` key with `MONTH`
  would be correct, but is left out until someone needs it.)
- `timeZone` still only decides the current period from the base time.
- With a time zone in the key, it must be an IANA region name (`Area/Location`,
  such as `Asia/Tokyo`) or `UTC`, and equal to `timeZone`. Abbreviations,
  offsets and `Etc/` names such as `JST`, `+09` or `Etc/GMT-9` are rejected:
  PostgreSQL reads `+09` in POSIX style, nine hours west of UTC. No other
  spelling is taken as the same zone.

## Recognizing the key

The PostgreSQL support reads `partexprs` and `partclass` with the table, in the
same catalog query as today, and accepts the key only when all of these hold:

1. There is one key element and it is an expression (`partattrs` is `0`).
2. The top node is a `FUNCEXPR` whose `funcid` is
   `'pg_catalog.date_trunc(text,timestamp without time zone)'::regprocedure`
   or, on 16+, `'pg_catalog.date_trunc(text,timestamp with time zone,text)'::regprocedure`
   whose `provolatile` is `i` on the server, resolved by signature in the same
   query, not by a fixed OID.
3. The unit is a `CONST` of type `text` whose value is `month` or `day`.
4. The value is a `VAR` of the partitioned table of type `timestamp`, or a
   `FUNCEXPR` of `'pg_catalog.timezone(text,timestamp with time zone)'::regprocedure`
   on a `CONST` zone and a `VAR` of type `timestamptz`. The 3-argument form takes
   the `VAR` of type `timestamptz` and a `CONST` zone.
5. The operator class is the default one of the key type (`timestamp_ops` or
   `timestamptz_ops`).
6. The argument structure, column number, column type, constant types and
   values and the result type all match; the function OID alone is not
   enough.

Anything else is unsupported. The node tree is an internal format: reading it
stays in the PostgreSQL dialect module, is tested on every supported version,
and an unknown node type or a missing field makes the key unsupported rather
than guessed. The key is
never recognized from `pg_get_partkeydef` text.

The resolved key is a new core value (kind `EXPRESSION`, function, unit, column,
column type, key type, time zone, operator class) next to today's column key,
so the planner shares one bound calculation for both.

## Bounds

Bounds are half-open ranges of the key value, not of the column. With base time
2026-12-05 in Tokyo and `ahead: 2`:

| Period | Lower | Upper |
|---|---|---|
| December | `2026-12-01 00:00:00` | `2027-01-01 00:00:00` |
| January | `2027-01-01 00:00:00` | `2027-02-01 00:00:00` |
| February | `2027-02-01 00:00:00` | `2027-03-01 00:00:00` |

```sql
CREATE TABLE public.events_p202612 PARTITION OF public.events
    FOR VALUES FROM ('2026-12-01 00:00:00') TO ('2027-01-01 00:00:00');
```

A row with `created = 2026-12-31 23:59:59.999999` has the key `2026-12-01` and
goes to December. Nothing is converted back to the column.

- For the `timestamp` key shapes the bounds are local date-times, computed as
  today for a `timestamp` column. They need no time zone arithmetic: a local
  midnight that a time zone skips is still a valid bound.
- For the 3-argument form the bounds and the retention boundary are instants
  computed by the database with the unit and zone of the key: for each period
  the planner sends an instant inside the period (noon of the day, or the 15th
  of the month, in the zone) to `pg_catalog.date_trunc(unit, value, zone)`. A
  difference between the time zone data of the JVM and of the server therefore
  cannot shift a bound, and a midnight that a daylight saving change skips is
  the instant the database chooses. The plan keeps them as UTC instants. Bounds
  that repeat, go backwards or leave an empty range stop the table. The apply
  computes them again; when they differ from the approved plan, the approved
  plan is rejected.
- Existing partition bounds are read strictly, as today. A finite bound that is
  not at the start of a `month` or `day` of the key (for the 3-argument form,
  checked by the database) stops the table with a new error,
  `BOUND_NOT_ALIGNED`: such a partition cannot be matched to the calendar
  periods of the policy. Larger aligned partitions, unbounded partitions and
  overlaps keep today's handling.

## Expiry, archive and drop

Unchanged. Expiry compares the partition's upper bound with the retention
boundary, both values of the key; for the supported shapes a whole month or
day of the key is a whole month or day of the period. `NORMAL`, `CONCURRENTLY`,
`FINALIZE`, the run records, archive and drop work on tables, not on the key.

## Default partition rows

The plan counts and the apply moves rows of the default partition with the key
expression, generated by sqlapp from the recognized shape, with every function
qualified by `pg_catalog`:

```sql
SELECT count(*) FROM (SELECT 1 FROM public.events_default
    WHERE pg_catalog.date_trunc('month', created) >= '2026-12-01 00:00:00'
      AND pg_catalog.date_trunc('month', created) <  '2027-01-01 00:00:00'
    LIMIT 11) t;
```

The count, the selection of the rows to move, the `CHECK` constraint added
before the attach and the check that no row is left all use this condition,
built from the resolved key with typed bounds. The allowance
(`allowDefaultRowMove`), the locks, the transaction and the checks under the
lock are the same as for a column key. A row whose key is `NULL` (a nullable
column) matches no range and stays in the default partition. No text
read from the database is put into SQL, so `search_path` and user functions
cannot change what runs. Because the bounds are aligned, the condition on the
key is the same as `created >= lower AND created < upper` for the `timestamp`
shapes; using the column form so that an index on `created` helps is a later
optimization, not part of this proposal.

## Plan, approved plan and records

- The plan shows the key: kind `COLUMN` or `EXPRESSION`, the recognized shape
  (`date_trunc(month, column)`, `date_trunc(day, column AT TIME ZONE zone)`,
  ...), column and type, key type, unit, zone, operator class and, for an
  unsupported key, the reason.
- `stateFingerprint` includes the resolved key (function signature, unit,
  column, types, zone, operator class), so a change to the key after the plan
  rejects the approved plan.
- The apply resolves the key again after taking the run lock and stops the
  table if it differs. An approved plan written before this change has no key
  section and is rejected with a request to plan again.

## Implementation places

- `sqlapp-core`: the resolved key value, the shared bound calculation, unit
  check, `BOUND_NOT_ALIGNED`, plan report fields and fingerprint.
- `sqlapp-core-postgres`: catalog query additions, node tree reading and
  recognition, `countRows` and `moveDefaultRows` with the key expression, and
  the database-computed bounds of the 3-argument form. YugabyteDB reports
  expression keys as unsupported until checked.
- No new YAML keys.

## Tests

- Unit: recognition of each shape from node trees of 10 and 18; rejection of a
  user `public.date_trunc`, other units, casts, operators, other zones,
  abbreviations and offsets; unit mismatch; `BOUND_NOT_ALIGNED`; fingerprint
  change on a changed key.
- Docker on PostgreSQL 10.23 and 18.4, and for the 3-argument form 15 (rejected
  by PostgreSQL) and 16 and 18.4 (planned and applied): monthly
  and daily creation and a second run with no change; rows at 23:59:59.999999
  of a month's last day, on 29 February and across a year end; the
  `AT TIME ZONE` form on rows near midnight in Tokyo and in a zone with daylight
  saving time; `search_path` with a user `date_trunc` first; a misaligned
  existing partition; default partition rows counted, moved and rejected over
  `maxRows`; `NORMAL` detach, `CONCURRENTLY` and `FINALIZE` after an
  interrupted detach (14+); an approved plan rejected after the key changed.

## Decisions (maintainer, 2026-12-12)

1. The 3-argument `date_trunc(unit, column, zone)` form is in the first
   version, from PostgreSQL 16, with the function signature and
   `provolatile = 'i'` checked on the server and database-computed bounds.
2. The key unit must equal `interval`: `month` with `MONTH`, `day` with `DAY`.
   A mismatch is a configuration error.
3. Default partition rows are moved for expression keys, with the allowance,
   locks, transaction and checks of the column key and a generated condition.
