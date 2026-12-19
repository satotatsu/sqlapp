# Partition maintenance: SQL Server

Status: implemented and verified (2026-12-19). Decisions 1 to 7 are made by the
maintainer (see [Decisions](#decisions)), and the implementation is verified in
Docker on SQL Server 2017, 2019, 2022 and 2025
(`SqlServerPartitionMaintenanceDockerTest`). Builds on the
[partition maintenance guide](../gradle-plugin/partition-maintenance.md),
[partition retirement](partition-retirement.md),
[partition intervals](partition-intervals.md) and the
[MySQL design](partition-mysql.md), which has the same shape of problem: a
partition is part of one table, not a table of its own.

## Problem

SQL Server tables are often partitioned by date, and the same policy file
should keep them. SQL Server partitions differ from PostgreSQL partitions:

| PostgreSQL | SQL Server |
|---|---|
| A partition is a table with a lower and an upper bound. | A table is stored on a partition scheme, which maps the partitions of a partition function to filegroups. A partition is a number. The function holds the boundary values; `RANGE RIGHT` puts a boundary value into the partition on its right, `RANGE LEFT` into the one on its left. |
| A partition can be created for any free range. | A boundary is added with `ALTER PARTITION SCHEME ... NEXT USED` and `ALTER PARTITION FUNCTION ... SPLIT RANGE (v)`. The split partition is divided; when both sides have rows, the rows are moved under a schema modification lock. |
| Rows outside every partition go to the default partition or fail. | The first partition takes every value below the lowest boundary and the last every value from the highest; there is no gap and no default partition. |
| `DETACH PARTITION` keeps the rows as a table. | No detach. `ALTER TABLE ... SWITCH PARTITION n TO staging` moves the rows of a partition into an empty table of the same structure on the same filegroup; `MERGE RANGE (v)` then removes the boundary. |
| A partition function is the table's own. | One function can be used by several schemes, and one scheme by several tables and indexes. `SPLIT` and `MERGE` change every one of them. |
| DDL runs in a transaction. | DDL runs in a transaction too (to check for `SPLIT`, `MERGE` and `SWITCH` together). |
| `lock_timeout`, `statement_timeout`. | `SET LOCK_TIMEOUT` in milliseconds for the session; no statement timeout in the server, so the JDBC query timeout is used, as on MySQL. |
| Tables have a stable OID. | `object_id` stays through `SPLIT`, `MERGE` and `SWITCH` (to check); partitions have `partition_number` and `partition_id`, which change. |

## Proposal

The same policy file and the same tasks. A table is named `schema.table`.

```yaml
policies:
  - id: orders-monthly
    table: dbo.orders
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 3
    retention:
      months: 24
    expiry:
      action: DETACH
      mode: NORMAL
```

### Tables that are maintained

- The table is on a partition scheme of a `RANGE RIGHT` function with one
  parameter. A `RANGE LEFT` function is `UNSUPPORTED` with the reason
  (decision 1); boundaries such as `'2026-12-31 23:59:59.997'` are not guessed.
- The function is used by one scheme only, and the scheme by this table and
  its own indexes only. Otherwise the table is `UNSUPPORTED`
  (`PARTITION_FUNCTION_SHARED`, decision 2), because a `SPLIT` or `MERGE` would
  change other tables too. Sharing a function between tables is not
  recommended: maintaining them causes deadlocks while the tables are updated.
- Key types: `date` (`DAY`, `MONTH`, `YEAR`), `datetime2(n)` and `datetime`
  (all intervals), `datetimeoffset(n)` (all intervals, bounds written with
  their offset, compared on the time line). `smalldatetime`, numbers that hold
  dates (`yyyymmdd`) and computed columns are `UNSUPPORTED` in the first
  version.
- Bounds are read from `sys.partition_range_values` with the type of the
  function parameter, through `StrictPartitionValueParser`.

### Creation

- A period is a boundary. Its partition is `[boundary, next boundary)`. The plan
  lists the missing boundaries up to `ahead`, as on MySQL: only above the
  highest boundary (`PERIODS_MISSING` for a missing period below it, which is
  reported and not filled).
- For each new boundary, in ascending order:
  `ALTER PARTITION SCHEME s NEXT USED [fg]` and
  `ALTER PARTITION FUNCTION f() SPLIT RANGE (v)`.
- Filegroup: the filegroup of the last partition, unless the policy names one
  (`fileGroup`, open question 3).
- The last partition takes every value from the highest boundary. When it has
  rows at or above the new boundary, the split moves them. As with the MySQL
  `MAXVALUE` partition, this is the default-row move: without `moveRows` it is
  `DEFAULT_PARTITION_HAS_ROWS` and the table is stopped; with `moveRows` and
  `maxRows` the split runs and moves at most `maxRows` rows (decision on MySQL
  2, open question 4 for SQL Server). The plan counts the rows in one query
  with `TOP (maxRows + 1)`.
- The rows below the new boundary stay where they are; a split of an empty
  range is metadata only (to check with `sys.dm_db_partition_stats` before and
  after).

### Expiry

- The lowest partitions go first. The first partition holds every value below
  the lowest boundary; the partition expired is the one from the lowest
  boundary up, as on MySQL: after it is removed, the first partition takes its
  values (documented, as on MySQL).
- Detach, in one transaction:
  1. create the staging table `<table>_x<boundary>` with the structure of the
     table, on the filegroup of the partition (open question 5: how the
     structure is made),
  2. create the same clustered index and the aligned indexes on it,
  3. `ALTER TABLE t SWITCH PARTITION n TO staging`,
  4. `ALTER PARTITION FUNCTION f() MERGE RANGE (v)`, which joins the now empty
     partition to the one below without moving rows (to check),
  5. commit.
  `SWITCH` refuses a staging table that does not match (to check which errors);
  the transaction is rolled back and nothing has moved.
- A table with non-aligned indexes, indexed views, or a columnstore index not
  on the scheme cannot switch; it is `UNSUPPORTED` for expiry
  (`NOT_SWITCHABLE`), creation still runs.
- The detached table keeps its rows and is archived and dropped as on
  PostgreSQL: `ALTER SCHEMA archive TRANSFER t` and `DROP TABLE t`, only for
  tables that sqlapp detached, by records.
- `WAIT_AT_LOW_PRIORITY` (2014 and later) is not used in the first version; the
  lock wait is bounded by `LOCK_TIMEOUT`.
- `CONCURRENTLY` and `FINALIZE` are not offered: the detach is one transaction,
  so there is nothing pending.

### Locks, timeouts and identity

- Run lock: `sp_getapplock @Resource = 'sqlapp:partition:<object_id>',
  @LockMode = 'Exclusive', @LockOwner = 'Transaction', @LockTimeout = 0`; a
  result below 0 is `DEFERRED_CONCURRENT`.
- `SET LOCK_TIMEOUT` for the run, put back afterwards and read again with
  `@@LOCK_TIMEOUT`; error 1222 is `LOCK_TIMEOUT`. The JDBC query timeout is the
  statement timeout (`STATEMENT_TIMEOUT`), as on MySQL.
- Clock: `SYSDATETIMEOFFSET()` against the clock of the run, as `maxClockSkew`.
- Identity: `SERVERPROPERTY('ServerName')`, `DB_ID()`, `DB_NAME()` and
  `database_guid` of `sys.database_recovery_status`. Open question 6:
  Always On availability groups, where a database moves between replicas.
- Permissions: `ALTER` on the table, `ALTER` on the partition function and
  scheme (`ALTER ANY DATASPACE`), `CREATE TABLE` and `ALTER` on the schema of
  the staging table; checked with `HAS_PERMS_BY_NAME` before the DDL.
- Name limit: 128 characters (`sysname`).

### Products and versions

- SQL Server 2016 SP1 and later (`SqlServer2016Sp1` and up): partitioning is in
  every edition from 2016 SP1. Docker images exist for 2017 and later only, so
  2016 SP1 is enabled on the documentation and tested from 2017 (open
  question 7).
- Azure SQL Database and Azure SQL Managed Instance stay disabled until
  checked, as Aurora.

## Implementation places

- `sqlapp-core-sqlserver`: `SqlServerPartitionDdlFactory`,
  `SqlServerPartitionInspector`, `SqlServerPartitionApplySupport`; the DDL
  reuses `SqlServer2005AlterPartitionFunctionFactory` for `SPLIT` and `MERGE
  RANGE` where it fits (see the TODO on reusing ALTER paths).
- `sqlapp-core`: the core already has upper-bound-only partitions, missing
  periods and the default-row move from MySQL. New: a partition that is a
  number (a period is a boundary of a function), and a detach that runs in one
  transaction but leaves a new table.
- Reader: `SqlServer2005PartitionFunctionReader` and
  `SqlServer2005PartitionSchemeReader` give the functions and schemes; the
  table reader gives the scheme and the key column.

## Tests

- Unit: key recognition, `RANGE LEFT` refused, a shared function refused, the
  boundaries planned, the default-row count, the detach steps.
- Docker on SQL Server 2017, 2019, 2022 and 2025: plan and creation for each
  key type, a split of an empty and a non-empty last partition, a held lock
  (1222), the query timeout, the session `LOCK_TIMEOUT` put back, the run lock;
  expiry with `SWITCH` and `MERGE` (rows kept, indexes, `object_id` kept), a
  staging table that does not match, archive and drop, a lost connection.

## Decisions

Made by the maintainer on 2026-12-19:

1. `RANGE RIGHT` only. `RANGE LEFT` is `UNSUPPORTED` with the reason.
2. A partition function used by more than this table is `UNSUPPORTED`. Sharing
   a function between tables is not recommended (deadlocks while the tables
   are updated); a lint rule is to warn about it (see TODO).
3. Filegroup of a new partition: defaults to the filegroup of the last
   partition, with an optional `fileGroup` override in the policy.
4. Non-empty last partition: same default-row move as MySQL (stop by default
   with `DEFAULT_PARTITION_HAS_ROWS`; move when `moveRows` and `maxRows` are
   explicitly set, counting with `TOP (maxRows + 1)`).
5. Staging table structure for `SWITCH PARTITION`: generated from the read
   table model using the dialect `CREATE TABLE` and index factories, leaving
   exact structural validation to `SWITCH` inside the transaction.
6. Identity on an availability group: `database_guid` + `DB_NAME()` is the
   primary database identity so records remain matched across AG failover
   (`SERVERPROPERTY('ServerName')` is recorded as informational metadata /
   fallback when `database_guid` is null).
7. Minimum version: enable from SQL Server 2016 SP1 based on documentation,
   and test in Docker from SQL Server 2017 onward (2017, 2019, 2022, 2025).
