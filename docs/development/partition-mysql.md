# Partition maintenance: MySQL

Status: proposal (2026-12-13), not implemented. The facts below were checked
on MySQL 8.4.13 in Docker unless marked otherwise.
Builds on the [partition maintenance guide](../gradle-plugin/partition-maintenance.md),
[partition retirement](partition-retirement.md) and
[partition intervals](partition-intervals.md).

## Problem

Partition maintenance runs on PostgreSQL and YugabyteDB only. MySQL tables are
often partitioned by date too, and the same policy file should keep them: create
partitions ahead, and retire old ones.

MySQL partitions differ from PostgreSQL partitions in ways that change the
plan and the safety checks:

| PostgreSQL | MySQL (checked on 8.4.13) |
|---|---|
| A partition is a table with a lower and an upper bound. | A partition is part of one table. A `RANGE` partition has only an upper bound (`VALUES LESS THAN`); its lower bound is the bound of the partition before it. |
| A partition can be created for any free range. | `ADD PARTITION` adds only above the highest bound. A range below it needs `REORGANIZE PARTITION`. A partition added after a missing period covers that period too. |
| Rows outside every partition go to the default partition or fail. | The lowest partition takes every value below its bound, `NULL` included. Values above the highest bound fail (error 1526) unless a `MAXVALUE` partition exists. |
| `DETACH PARTITION` keeps the rows as a table. | No detach. `EXCHANGE PARTITION ... WITH TABLE` swaps the rows of a partition with an empty table of the same structure; `DROP PARTITION` then removes the empty partition. |
| DDL runs in a transaction. | DDL commits on its own. Since 8.0 each DDL statement is atomic. |
| `lock_timeout`, `statement_timeout`. | `lock_wait_timeout` in whole seconds (metadata locks; checked: `ADD PARTITION` waits for an open transaction that read the table and fails with error 1205). There is no statement timeout for DDL. |
| Tables have a stable OID. | There is no stable table id for a partitioned table. `information_schema.TABLES.CREATE_TIME` changes with every `ALTER`. `information_schema.INNODB_TABLES` has a `TABLE_ID` for each partition (`db/table#p#name`); `ADD PARTITION` keeps the ids of the other partitions, `REORGANIZE` gives the reorganized ones new ids. |
| Foreign keys may refer to a partitioned table. | Partitioned InnoDB tables have no foreign keys. |

## Proposal

The same policy file and the same tasks. A MySQL table is named
`database.table`; the database is the schema.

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

### Keys

Only `RANGE` and `RANGE COLUMNS` with one key element are maintained. The key
is recognized from `information_schema.PARTITIONS` (`PARTITION_METHOD`,
`PARTITION_EXPRESSION`) and the column type:

| Key | Column | Intervals | Bound written |
|---|---|---|---|
| `RANGE COLUMNS(col)` | `DATE` | `DAY`, `MONTH`, `YEAR` | `'2027-01-01'` |
| `RANGE COLUMNS(col)` | `DATETIME` | all | `'2027-01-01 00:00:00'` |
| `RANGE (TO_DAYS(col))` | `DATE`, `DATETIME` | `DAY`, `MONTH`, `YEAR` | day number |
| `RANGE (TO_SECONDS(col))` | `DATE`, `DATETIME` | all | seconds |
| `RANGE (UNIX_TIMESTAMP(col))` | `TIMESTAMP` without fractions | all | epoch seconds of the start in `timeZone` |
| `RANGE (YEAR(col))` | `DATE`, `DATETIME` | `YEAR` without `yearStartMonth` | year |
| `RANGE (EXTRACT(YEAR_MONTH FROM col))` | `DATE`, `DATETIME` | `MONTH` | `202701` |

- `DATE` and `DATETIME` are wall-clock values, like PostgreSQL `timestamp`:
  `timeZone` decides only the current period.
- `TIMESTAMP` through `UNIX_TIMESTAMP` is an instant, like `timestamptz`:
  bounds are the starts of periods in `timeZone`, and `HOUR` in a zone with a
  future offset change is `TIME_ZONE_NOT_FIXED`, as on PostgreSQL. MySQL
  refuses `UNIX_TIMESTAMP` on `TIMESTAMP(6)` (error 1491) and `TIMESTAMP` in
  `RANGE COLUMNS` (error 1659).
- `LIST`, `HASH`, `KEY`, several key columns, subpartitions and other
  expressions are `UNSUPPORTED_KEY`, with the expression in the message.
- Existing bounds are read back as the lower bound of the next partition and
  checked against the interval (`BOUND_NOT_ALIGNED`), as on PostgreSQL.

### Creation

- Partitions are added in order with
  `ALTER TABLE ... ALGORITHM=INPLACE, LOCK=NONE, ADD PARTITION (...)`
  (checked: writes go on; existing partition ids are kept).
- Because a partition covers everything down to the bound before it, the plan
  creates only from the highest existing bound up, period by period. If the
  highest bound is not the end of a period, the table stops
  (`BOUND_NOT_ALIGNED`). If periods between the highest bound and the current
  period are missing, they are created too, one partition each, so a new
  partition never covers more than one period.

### A `MAXVALUE` partition

A `MAXVALUE` partition is the MySQL counterpart of the default partition, for
values above the highest bound only. A new partition is then made by splitting
it:

```sql
ALTER TABLE shop.orders ALGORITHM=INPLACE, LOCK=SHARED,
  REORGANIZE PARTITION pmax INTO (
    PARTITION orders_p202701 VALUES LESS THAN ('2027-02-01'),
    PARTITION pmax VALUES LESS THAN (MAXVALUE))
```

`REORGANIZE` copies every row of the `MAXVALUE` partition, not only the rows of
the new range, and blocks writes while it runs (checked: `LOCK=NONE` is refused
with error 1845; `LOCK=SHARED` works). So:

- An empty `MAXVALUE` partition is split without an option: the copy is empty.
- A `MAXVALUE` partition with rows needs the existing policy option
  `defaultPartition: {moveRows: true, maxRows: n}` and the task option
  `allowDefaultRowMove`, as on PostgreSQL. `maxRows` limits all rows of the
  `MAXVALUE` partition, because all of them are copied
  (`DEFAULT_ROWS_OVER_LIMIT` above it).

### Expiry

`expiry.action` keeps its meaning; only `mode: NORMAL` exists.

- `DETACH` keeps the rows as an ordinary table named like the partition, in the
  same database:
  1. `CREATE TABLE db.orders_p202401 LIKE db.orders`
  2. `ALTER TABLE db.orders_p202401 REMOVE PARTITIONING`
  3. `ALTER TABLE db.orders EXCHANGE PARTITION orders_p202401 WITH TABLE db.orders_p202401`
  4. `ALTER TABLE db.orders DROP PARTITION orders_p202401` (now empty)
- `ARCHIVE` moves a table sqlapp detached to another database with
  `RENAME TABLE`.
- `DROP` drops a table sqlapp detached, as on PostgreSQL. A policy cannot drop a
  partition with its rows in one step.

The four statements commit one by one. Each step can be recognized afterwards
(an empty table of the name exists; the partition is empty and the table holds
the rows; the partition is gone), so the run records each step and the next run
finishes an interrupted detach from the records, like `FINALIZE` on
PostgreSQL (`expiry.finalizePending` and the `FINALIZE` permission of the
task). Before step 3 the partition and the table are read again: the partition
must have the planned `TABLE_ID`, and the new table must be empty and match the
structure (MySQL checks this too).

After the lowest partition is dropped, the next one takes every older value.
Rows older than the retention that are written later are kept in the oldest
partition instead of being refused. The guide will say so; sqlapp does not add
a check constraint.

### Locks, timeouts and identity

- Run lock: `GET_LOCK(name, 0)`, released with `RELEASE_LOCK`. Names are at
  most 64 characters (checked: error 4163), so the name is
  `sqlapp:partition:` plus a hash of database and table. The lock belongs to
  the session, so a lost connection releases it, as with the session advisory
  lock on PostgreSQL.
- `lockTimeout` sets `lock_wait_timeout` for the session, rounded up to whole
  seconds (at least 1 second; the plan reports the rounding). Settings are put
  back afterwards, as on PostgreSQL.
- `statementTimeout`: MySQL has no statement timeout for DDL. The JDBC query
  timeout is used, which kills the statement; an atomic DDL statement killed
  part way is rolled back.
- A lost connection: the DDL committed or not as a whole; the result is read
  back from `information_schema.PARTITIONS` and `INNODB_TABLES`
  (`VERIFIED_APPLIED` and the other results keep their meaning).
- Database identity: `@@server_uuid`, or `group_replication_group_name` when
  the server is a Group Replication member, so that the members of one group
  share records, as with the universe of YugabyteDB.
- Clock: `UTC_TIMESTAMP(6)`.
- Parent identity: the database and table name, plus the `TABLE_ID` of every
  partition an operation touches. A table that was dropped and created again
  under the same name is caught by the partition ids.
- Permissions: `ALTER` on the table; `CREATE`, `INSERT`, `ALTER` and `DROP` for
  `DETACH`; `DROP` on the source and `CREATE` on the target database for
  `ARCHIVE`. Checked from `information_schema` privileges where they can be read,
  otherwise reported as unknown.
- Many partitions: MySQL allows at most 8,192 partitions a table. The dialect
  warns above 1,000 (`MANY_PARTITIONS`), as PostgreSQL does, and
  `maxPartitions` still makes it an error.

### Products and versions

- MySQL 8.0 and later (`MySql800` and up): atomic DDL and the data dictionary
  are required, so 5.7 is refused with a reason. Tested on 8.0 (latest), 8.4 and
  9.x.
- MariaDB has its own dialect and
  `ALTER TABLE ... CONVERT PARTITION ... TO TABLE` (10.7 and later), a real
  detach. It stays disabled until it is
  designed on its own.
- Aurora MySQL stays disabled: it cannot be tested here, as with Aurora
  PostgreSQL.

## Implementation places

- `sqlapp-core-mysql`: `MySqlPartitionDdlFactory`, `MySqlPartitionInspector`,
  `MySqlPartitionApplySupport`, a key recognizer; `MySql800` returns them.
- `sqlapp-core`: the planner learns "upper bound only" partitions (a
  `PartitionDdlFactory` capability), creation from the highest bound, the
  `MAXVALUE` split, and the multi-step detach with records. Nothing
  product-specific in the core.
- `sqlapp-command`, Gradle: no new settings.
- Guide and this spec (en and ja).

## Tests

- Unit: key recognition for each row of the key table, bounds, the creation
  order, missing periods, the `MAXVALUE` split, the detach steps and their
  recovery.
- Docker on MySQL 8.0, 8.4 and 9.x: plan and apply for each key, a held
  metadata lock (error 1205), a `MAXVALUE` partition empty and with rows,
  detach, a detach stopped after each step and finished by the next run, archive
  and drop, a lost connection, Group Replication identity (if a group can be
  started in Docker).

## Open questions

1. Expiry by `EXCHANGE` plus `DROP PARTITION` (above), or `DROP PARTITION`
   alone with the rows deleted? Recommended: `EXCHANGE`, so that no policy
   deletes rows in one step, as on PostgreSQL.
2. Split a non-empty `MAXVALUE` partition only with `moveRows`, with `maxRows`
   counting all its rows? Recommended: yes.
3. Older rows written after the lowest partition was dropped: document only,
   or refuse the policy while the lowest partition would take them?
   Recommended: document only.
4. Versions: MySQL 8.0 and later, or 8.4 and later only (8.0 is past its end of
   life, April 2026)? Recommended: 8.0 and later, tested on the last 8.0.
