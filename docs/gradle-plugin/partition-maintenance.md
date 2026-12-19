# Partition maintenance

sqlapp keeps date partitions of a table ready ahead of time. A YAML policy says
how the table is partitioned over time; `planPartitionMaintenance` compares the
policy with the database and reports what is missing, and
`applyPartitionMaintenance` creates the missing partitions. When a policy and
the task both allow it, the apply also detaches expired partitions.

| Task | What it does | Database effect |
|---|---|---|
| `planPartitionMaintenance` | Plans the partitions of the current period and the coming periods, lists expired partitions and reports what cannot be done | Read-only |
| `applyPartitionMaintenance` | Creates the missing partitions of the current and coming periods, and detaches expired partitions when allowed | Creates partitions; detaches partitions only when both the policy and the task allow it; never drops |

Without an `expiry` setting, expired partitions are only reported. A detached
partition stays as an ordinary table with its rows. Dropping and archiving are
not done by this version. See [Detaching expired partitions](#detaching-expired-partitions).

## Minimal example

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

`gradlew planPartitionMaintenance` writes the plan to `build/partition/plan.json`
and a summary to the console. `gradlew applyPartitionMaintenance` plans again
and creates the missing partitions. See [Getting started](getting-started.md)
for the plugin and JDBC driver setup.

The table must already be partitioned by RANGE on one `date`, `timestamp` or
`timestamp with time zone` column, or on one of the
[expression keys](#expression-keys), for example:

```sql
CREATE TABLE public.events (
    id bigint NOT NULL,
    created_at timestamptz NOT NULL
) PARTITION BY RANGE (created_at);
```

## Policy settings

| Setting | Meaning |
|---|---|
| `id` | Required. Stable identifier of the policy in plans, records and reports. It must be unique in the file. |
| `table` | Required. `schema.table`, or `table` when it is in exactly one schema. A name found in several schemas is an error. |
| `interval` | Required. `HOUR`, `DAY`, `MONTH` or `YEAR`: one partition per hour of local time, or per calendar day, month or year. |
| `yearStartMonth` | Optional, only with `YEAR`. First month of the year, 1 to 12; default `1`. With `4` the year `2026` runs from 2026-04-01 to 2027-04-01, a fiscal year. |
| `timeZone` | Required. Time zone, such as `Asia/Tokyo` or `UTC`, that decides where days and months start and which period is current. It is always given, so the result does not depend on the machine that runs the task. |
| `ahead` | Number of periods to have after the current one. Default `1`. `0` keeps only the current period. |
| `retention` | Optional. How long partitions are kept, counted back from the start of the current period: `hours: n`, `days: n`, `months: n` or `years: n` in the unit of `interval`, with `n` of 1 or more. It only decides which partitions are expired; by itself it allows no operation. |
| `expiry` | Optional. What to do with expired partitions; needs `retention`. See [Detaching expired partitions](#detaching-expired-partitions). |
| `maxPartitions` | Optional. Most periods to keep, `ahead + 1` plus `retention`; a policy that keeps more stops its table (`MANY_PARTITIONS`). It counts the periods of the policy, not the partitions that exist: a default partition, partitions outside the policy and partitions not yet detached are not counted. Without it, PostgreSQL warns above 1,000, because planning gets slower with many partitions. |
| `defaultPartition` | Optional. `moveRows: true` with `maxRows: n` moves the rows of a new partition out of the default partition. See [Moving rows out of the default partition](#moving-rows-out-of-the-default-partition). |
| `fileGroup` | Optional (SQL Server). Target filegroup for `ALTER PARTITION SCHEME ... NEXT USED`. When omitted, the filegroup of the last partition is reused. |
| `nameTemplate` | Optional. Name of a new partition. `{table}` is the table name and `{start:pattern}` is the start of the period in a `DateTimeFormatter` pattern. Default `{table}_p{start:yyyyMMddHH}` for `HOUR`, `{table}_p{start:yyyyMMdd}` for `DAY`, `{table}_p{start:yyyyMM}` for `MONTH` and `{table}_p{start:yyyy}` for `YEAR` (the year in which the period starts). The names of the current, `ahead` and retained periods must all differ (`NAME_IN_USE`). |

The partition key and its type come from the table; they are not set in the
policy. Unknown keys, values of the wrong type and missing values are errors.
Every error is reported with its place, such as `policies[1].retention`, and
the database is not read until the file is valid.

### Periods and bounds

- The plan covers the current period and `ahead` periods after it. With
  `MONTH`, `ahead: 3` and a run on 2026-12-05, the periods are 2026-12, 2027-01,
  2027-02 and 2027-03. Missing past periods are not filled.
- Bounds follow the calendar of `timeZone`; a day is not counted as 24 hours.
- `date` keys use the dates. `timestamp` keys use the local date and time of
  `timeZone`. `timestamp with time zone` keys use the instant of the local
  date and time in `timeZone`, written with its offset, such as
  `'2027-01-01 00:00:00+09:00'`, so the session time zone does not change it.
- For a `timestamp with time zone` key, a period boundary that does not exist
  or exists twice in local time, around a daylight saving change at midnight,
  is an error (`LOCAL_TIME_NOT_UNIQUE`). It is not moved.
- `HOUR` needs a `timestamp` or `timestamp with time zone` key. With a
  `timestamp with time zone` key, every daylight saving change falls on an hour
  boundary, so a time zone with any future offset change, such as
  `America/New_York`, stops the table (`TIME_ZONE_NOT_FIXED`); use `UTC` or a
  zone without such changes, such as `Asia/Tokyo`. A `timestamp` key holds local
  wall time and may use any zone: a skipped hour gets an empty partition and a
  repeated hour shares one. For `HOUR`, run the apply at least once an hour with
  `ahead` of 2 or more. The design is in
  [partition-intervals.md](../development/partition-intervals.md).
- An existing partition with the same bound is a created period, whatever its
  name. A partition that holds more than one period is reported as a layout
  difference (`COVERED_BY_LARGER_PARTITION`); it is not split.
- A partition whose upper bound is at or before the retention boundary is
  expired. A partition across the boundary is kept.
- Partitions can be in another schema than their table; they are found in any
  schema.

### Expression keys

On PostgreSQL the key may also be one expression of these shapes, with
`hour`, `day`, `month` or `year` equal to `interval` (a `YEAR` with
`yearStartMonth` other than 1 matches no expression):

```sql
PARTITION BY RANGE (date_trunc('month', created))
PARTITION BY RANGE (date_trunc('day', created AT TIME ZONE 'Asia/Tokyo'))
PARTITION BY RANGE (date_trunc('month', created, 'Asia/Tokyo'))
```

- The first takes a `timestamp` column. The second and third take a
  `timestamp with time zone` column; the third needs PostgreSQL 16 or later,
  where that `date_trunc` is `IMMUTABLE` (PostgreSQL 15 and earlier refuse to
  create such a key). `date_trunc('month', created)` on a
  `timestamp with time zone` or `date` column is refused by PostgreSQL itself.
- The zone in the key must be `timeZone` of the policy, written as an IANA
  region name such as `Asia/Tokyo`, or `UTC`. Abbreviations, offsets such as
  `+09` and `Etc/` names are not supported.
- The key is recognized from the catalog by function, argument types,
  constants, column and operator class, never from its text. A function of
  the same name in another schema, a cast, another unit or any other shape is
  `UNSUPPORTED_KEY` with the reason. A unit other than `interval` is
  `KEY_UNIT_MISMATCH`; another zone is `KEY_TIME_ZONE_MISMATCH`.
- Bounds are values of the key, such as `'2026-12-01 00:00:00'`. For the third
  shape the database computes the bounds and the retention boundary with the
  unit and zone of the key; the plan keeps them as UTC instants, and bounds that
  repeat or go backwards stop the table (`KEY_BOUNDS_INVALID`).
- An existing partition whose bound is not at the start of a month or day of
  the key cannot be matched to the periods and stops the table
  (`BOUND_NOT_ALIGNED`).
- Moving rows out of the default partition compares the key expression,
  written by sqlapp with `pg_catalog` functions, with the bounds. A row whose
  key is `NULL` stays in the default partition.
- The plan target shows the key (`key`: kind, shape, column, unit, zone and
  operator class), and a change of the key changes `stateFingerprint`.
- YugabyteDB reports expression keys as `UNSUPPORTED_KEY` until they are
  checked there. The design is in
  [partition-expression-keys.md](../development/partition-expression-keys.md).

### Partition names

A new name is checked against the identifier length limit of the database,
which is read from the database in bytes of its encoding (PostgreSQL:
`max_identifier_length` bytes of `server_encoding`). A name that is too long is
an error (`NAME_TOO_LONG`); it is not shortened. When the limit or the encoding
is not known, the operation is not ready and is not applied. A name used by
another table is an error (`NAME_IN_USE`).

## Reading the plan

Each policy gets one status.

| Status | Meaning |
|---|---|
| `NO_CHANGE` | Every period has a partition. |
| `CHANGES` | Partitions are to be created, detached, or have a pending detach finished. |
| `UNSUPPORTED` | The table, its key or the database is not supported. |
| `VALIDATION_FAILED` | The policy or the database state did not pass the checks. |

`UNSUPPORTED` and `VALIDATION_FAILED` are never counted as success. When a
period overlaps part of an existing partition, or a bound of an existing
partition cannot be read, the whole table is stopped (`stopped: true`):
nothing is planned for it, and the issues name the affected periods. Other
tables are still planned.

The JSON plan (`formatVersion: 1`) holds:

| Part | Contents |
|---|---|
| `baseTime`, `policies[].policy` | Time the plan was made for and the policy with its defaults resolved |
| `environment`, `database` | Product, version, identifier limit and database identity |
| `policies[].target` | Table, key column and type, start of the current period, table OID |
| `policies[].operations` | Operations in the order they run: `FINALIZE_PARTITION`, then `CREATE_PARTITION`, then `DETACH_PARTITION`, each with name, bounds, SQL, whether the SQL can run in a transaction, preconditions and `ready` |
| `policies[].retention` | Retention boundary, expired partitions, and `deferredByLimit`: expired partitions left for later runs by `maxPerRun` |
| `policies[].issues` | Severity, code, partition, period and message of each problem |
| `summary` | Number of policies by status |

A precondition is `CONFIRMED`, `UNCONFIRMED` or `ENFORCED_BY_DDL`. An operation
is `ready` when it has SQL and no precondition is `UNCONFIRMED`; `ready` does
not promise success, because permissions, locks and timeouts are checked when
it is applied. `ENFORCED_BY_DDL` means the database checks the condition when
the DDL runs. With a default partition, adding a partition scans the default
partition while it holds the lock on the table; a large default partition keeps
the lock long. The plan reads whether the default partition has rows of each
new range: such rows are the error `DEFAULT_PARTITION_HAS_ROWS` unless the
policy moves them.

| Value | Use |
|---|---|
| `policyFingerprint` | Identity of the policy with its defaults resolved |
| `stateFingerprint` | Identity of the observed database state: product, version, identifier limit, table, key and partitions |
| `planId` | Identity of the plan: both fingerprints, the base time and the resolved operations |
| `baseTime` | Repeats decisions that depend on time |

`planPartitionMaintenance` accepts `baseTime`, an ISO-8601 instant such as
`2026-12-05T00:00:00Z`, to plan for another time. The same `baseTime` gives the
same plan only with the same policy, database state and sqlapp version.

## Applying

`applyPartitionMaintenance` plans again at the time it runs and, for each
table in its own transaction:

1. sets the lock and statement timeouts,
2. takes the run lock of the table without waiting,
3. reads the table again and plans again under the lock,
4. checks that the table is the same one, an approved plan if given, the
   preconditions and the permissions,
5. records the start, runs the DDL in order and commits.

Expired partitions are detached after that, in their own step; see
[Detaching expired partitions](#detaching-expired-partitions). A table that
fails is rolled back and the other tables go on; the task then fails. The DDL
is never run again automatically.

| Setting | Meaning |
|---|---|
| `policyFile` | Required. The policy file. |
| `approvedPlanFile` | Optional. A JSON plan written by `planPartitionMaintenance` to apply against. |
| `runDirectory` | Directory of the run records. Default `<project directory>/partition-maintenance/runs`. |
| `lockTimeout` | Longest wait for one lock, as an ISO-8601 duration. Default `PT3S`. |
| `statementTimeout` | Longest time of one statement, as an ISO-8601 duration. Default `PT30S`. |
| `allowedExpiryOperations` | Expiry operations the task may run: `DETACH`, `FINALIZE` to finish a pending detach, and `ARCHIVE` and `DROP` for [detached tables](#archiving-and-dropping-detached-partitions). Default none. |
| `maxClockSkew` | Largest difference between the clocks of the database and the task for new detaches to run, as an ISO-8601 duration. Default `PT5M`; it cannot be turned off. Finishing an already pending detach does not use this clock check. |
| `allowDefaultRowMove` | Allows moving rows out of the default partition when a policy asks for it. Default `false`. |

Timeouts are from 1 millisecond to one day; one day is a limit of this
version. They apply to each lock and each statement, so a table with several
partitions to create can take longer in total. A lock wait or a statement that
runs out of time is reported as `LOCK_TIMEOUT` or `STATEMENT_TIMEOUT` with its
SQLSTATE.

### Results

| Result | Meaning |
|---|---|
| `APPLIED` | The partitions were created and committed. |
| `NO_CHANGE` | Nothing to create. |
| `NOT_APPLIED` | Not applied: a plan issue, an unconfirmed precondition, a permission, an approved plan or a replaced table. |
| `NOT_ALLOWED` | Not applied: the plan moves rows out of the default partition and `allowDefaultRowMove` is not set. Nothing is created for the table. |
| `DEFERRED_CONCURRENT` | Not applied: another run holds the run lock of the table. The next run plans again. |
| `FAILED` | The DDL or a read failed and was rolled back. |
| `COMMIT_UNCERTAIN` | The commit was sent, but its result is not known and could not be checked. |
| `VERIFIED_APPLIED` | The commit result was not known; the planned partitions were found afterwards. This does not prove that this run committed them. |
| `VERIFIED_NOT_APPLIED` | The commit result was not known; the table was found unchanged. |
| `NEEDS_REVIEW` | The commit result was not known, and the table is in neither state. Check it before the next run. |

The task succeeds only when every table is `APPLIED`, `NO_CHANGE` or
`VERIFIED_APPLIED`, its expiry and pending-detach results are successful as
described in [Expiry results](#expiry-results), and every record was written.
`DEFERRED_CONCURRENT` fails the task.

When the commit result is not known, the connection is ended at once with
`abort`, without commit, and given back to the pool; it is never used again.
A new connection then takes the run lock, waiting at most 30 seconds, and
reads the table. When the database cannot be shown to be the same one, the
result stays `COMMIT_UNCERTAIN`. When the driver cannot end the connection,
the connection is left as it is and not closed, because closing it could
commit an open transaction with some drivers.

### Run records

```text
partition-maintenance/runs/
  20261206T101530Z-<run id>/
    run.json
    <plan id>.json
```

Each run gets a new directory; an existing run is never written. `run.json`
holds the run, the database identity, the summary and the state of the
connection (`OPEN`, `DISCARDED_AND_CLOSED` or `DISCARDED`). Each table file
holds the plan and fingerprints, the SQL that ran, the result, the failure kind
and SQLSTATE. The partitions about to be detached or finished are written to it
before their DDL, with their OIDs and typed bounds (status `EXPIRY_STARTED` or
`RECOVERY_STARTED`); the result replaces them when the table finishes. Files are replaced in one step through a temporary file. The start
of a run and of each table is written before any DDL; when it cannot be
written, nothing is applied. A record that cannot be written after a commit is
reported apart from the database result. Records hold no password or connection
URL. Do not run again from a record alone: the next run always reads the
database.

### Applying an approved plan

To apply only what was reviewed, keep the JSON from `planPartitionMaintenance`
and pass it as `approvedPlanFile`. The approved plan is not the input of the
SQL: the task plans again under the run lock and applies only when the new plan
matches the approved one in the database identity, the table OID,
`policyFingerprint`, `stateFingerprint` and the operations, with their bounds,
order and preconditions. A table with nothing to create is checked too.
Partitions to detach are compared again before they are detached; a pending
detach to finish must be in the approved plan, and after it is finished the
creation and the detaches are compared as described in
[Finishing a pending detach](#finishing-a-pending-detach).
When anything differs, for example after the next month starts, nothing is
applied for that table; make a new plan.

The database identity is the PostgreSQL `system_identifier`, the database OID
and the database name. `system_identifier` comes from `pg_control_system()`;
when the user cannot run it, the identity is incomplete and an approved plan
cannot be used. A plan made before a database version change does not match
after it, because the version is part of `stateFingerprint`. Physical copies of
a cluster keep the same `system_identifier`, so do not use them side by side as
targets. On YugabyteDB each node has its own `system_identifier`, so the
`universe_uuid` of `yb_servers()` takes its place: a plan made through one node
applies through another, and connections of one run may reach different nodes.

## Detaching expired partitions

An `expiry` setting detaches expired partitions:

```yaml
policies:
  - id: events-monthly
    table: public.events
    interval: MONTH
    timeZone: Asia/Tokyo
    retention:
      months: 12
    expiry:
      action: DETACH
      mode: NORMAL        # or CONCURRENTLY
      maxPerRun: 1
      finalizePending: false
```

```groovy
applyPartitionMaintenance {
    // ...
    allowedExpiryOperations = ['DETACH']
}
```

| Setting | Meaning |
|---|---|
| `action` | Required. `DETACH`. The partition stays as an ordinary table with its rows. |
| `mode` | Required. `NORMAL` detaches in a transaction and takes an `ACCESS EXCLUSIVE` lock on the table. `CONCURRENTLY` runs outside a transaction with a weaker parent lock, but still needs an exclusive child lock to finish and can wait for other transactions. It needs PostgreSQL 14 or later and no default partition. |
| `maxPerRun` | Most partitions of the table to detach, or to finish, in one run. Default `1`. |
| `finalizePending` | `true` to finish, before anything else, a concurrent detach that sqlapp started and that was interrupted. Default `false`. See [Finishing a pending detach](#finishing-a-pending-detach). |

Both sides must allow an operation: the policy with `expiry`, and the task with
`allowedExpiryOperations`. A policy operation that the task does not allow is
`NOT_ALLOWED` and fails the task; nothing is detached.

- The oldest partitions go first, by upper bound, then schema and name. Expired
  partitions left by `maxPerRun` are reported as `deferredByLimit`; they do not
  fail the task and are taken by later runs.
- Only ordinary tables that are direct partitions of the table are detached. A
  partition whose lower bound is `MINVALUE`, a foreign table or a partitioned
  partition is reported (`EXPIRED_NOT_AUTOMATIC`) and left to be handled by
  hand. A default partition is never expired.
- Detaching runs after the creation of the same table and only when it
  succeeded; a failed detach does not undo the creation.
- Before the DDL, the task takes the run lock again, plans again, checks an
  approved plan, the permissions and that each partition is still attached by
  its OID, then records the partitions. Foreign keys that reference the table
  are checked by PostgreSQL when it detaches; a detach they reject is `FAILED`.
- The clock of the database (`clock_timestamp()`) must be within
  `maxClockSkew` of the clock of the task; otherwise nothing is detached. A run
  with a fixed `baseTime` never detaches.
- With `CONCURRENTLY`, `mode` is never changed to `NORMAL`. A default partition
  is an error (`CONCURRENT_DETACH_WITH_DEFAULT`) that stops the table, as does a
  database older than PostgreSQL 14 (`UNSUPPORTED_OPERATION`). The run lock is
  held for the session, and `lockTimeout` and `statementTimeout` are set for the
  session while the DDL runs, then put back; when they cannot be shown to be
  back, the connection is discarded. `statementTimeout` limits the wait of
  `CONCURRENTLY` for other transactions too.
- A concurrent detach that is interrupted, for example by `statementTimeout`,
  may stay pending in PostgreSQL. While a detach of the table is pending, no new
  partition of it is detached (`PENDING_DETACH`), in either mode.

### Finishing a pending detach

A pending detach is finished with `ALTER TABLE ... DETACH PARTITION ... FINALIZE`. sqlapp does it only when all of these hold:

1. the policy has `finalizePending: true`,
2. the task allows `FINALIZE` in `allowedExpiryOperations`,
3. a start record of a concurrent detach by sqlapp is found under the same
   `runDirectory`, of the same database, table OID, partition OID, name and
   bounds; records of runs that did not finish or whose result is not known
   count,
4. with an approved plan, the plan lists the finish (`FINALIZE_PARTITION`).

The finish runs first, before the creation and new detaches, and counts toward
`maxPerRun`. Under the run lock it checks again the plan, the approved plan,
that only that partition is pending, its OID and the permissions. When a record
is missing, cannot be read or does not agree, the detach is not finished: the
result gives the reason and asks you to check the partition and run `FINALIZE`
by hand. A record in another `runDirectory` is not found, so a detach started
with other records is finished by hand. A finish that ran and did not succeed,
or whose result is not known, stops every other operation of the table in that
run.

When recovery is refused before its DDL, creation may still proceed, but the
task fails and no new detach starts while the pending detach remains. A fixed
`baseTime` also prevents automatic recovery.

With an approved plan made while the detach was pending, the finish is checked
against the whole plan. After the finish, the creation is compared without
`stateFingerprint`, which the finish changed, and nothing may be left to
finish; the detaches are compared after taking off the finishes from
`maxPerRun`, which is what the plan listed. No operation outside the approved
plan is added.

### Expiry results

The expiry result and the pending-detach result of each table are reported
apart from its creation result, in the console, the table record and
`run.json` (`expiryStatus`, `recoveryStatus`).

| Result | Meaning |
|---|---|
| `NONE` | The policy has no such operation. |
| `APPLIED` | The partitions were detached, or the pending detach was finished. |
| `NO_CHANGE` | Nothing to do. |
| `NOT_ALLOWED` | The policy asks for an operation that the task does not allow. |
| `NOT_APPLIED` | Not run: the creation failed, the clocks differ, a fixed `baseTime`, the plan, an approved plan, a permission, a partition that changed, or the records. |
| `DEFERRED_CONCURRENT` | Another run holds the run lock of the table. |
| `PENDING_DETACH` | A detach of the table is pending and needs `FINALIZE`. |
| `FAILED` | The DDL failed. |
| `COMMIT_UNCERTAIN`, `VERIFIED_APPLIED`, `VERIFIED_NOT_APPLIED`, `NEEDS_REVIEW` | As for the creation; the partitions are read again by OID. |

`NONE`, `APPLIED`, `NO_CHANGE` and `VERIFIED_APPLIED` are successful; every
other result fails the task.

When the connection is lost after a commit and the reconnect verifies that
commit, the run does not go on with the next partition or table, because the
discarded connection no longer holds the run lock. If targets are left, the
result is `NOT_APPLIED` and names them, so the task fails; the verified
targets keep their own result and the next run takes the rest. This applies
to `CONCURRENTLY` detaches and to archiving and dropping.

## Archiving and dropping detached partitions

A detached partition stays as an ordinary table. `archive` and `drop` in
`expiry` handle those tables in later runs:

```yaml
    expiry:
      action: DETACH
      mode: NORMAL
      archive:
        schema: archive      # must exist; sqlapp does not create it
        maxPerRun: 1
      drop:
        after:
          months: 3          # or days, counted from the detach
        maxPerRun: 1
```

```groovy
applyPartitionMaintenance {
    // ...
    allowedExpiryOperations = ['DETACH', 'ARCHIVE', 'DROP']
}
```

| Setting | Meaning |
|---|---|
| `archive.schema` | Schema the table is moved to with `ALTER TABLE ... SET SCHEMA`. Its indexes, owned sequences and types move with it. |
| `archive.maxPerRun` | Most tables of the policy to archive in one run. Default `1`. |
| `drop.after` | `days` or `months`, positive. A table is dropped with `DROP TABLE ... RESTRICT` once this has passed since sqlapp confirmed its detach. |
| `drop.maxPerRun` | Most tables of the policy to drop in one run. Default `1`. |

- Only tables that sqlapp detached are touched: a record of an earlier run in
  the same `runDirectory` must confirm the detach, for the same database and
  table. A table detached by hand, or with other records, is never archived or
  dropped. A table detached in a run is archived or dropped in a later run.
- The table is looked up by its OID. It must still have the recorded name, be
  in the recorded schema or the archive schema, and be an ordinary table that
  is not a partition and has no inheritance. A table that was renamed or moved
  elsewhere is left alone.
- With `archive`, only tables in the archive schema are dropped. A table moves
  at most one step in a run, and the drop runs only when the archive of the
  table succeeded or had nothing to do.
- A name in the archive schema that the move would take (`ARCHIVE_NAME_IN_USE`)
  or a missing archive schema is a planning error. A dependent view or foreign
  key makes the drop `FAILED` (`RESTRICT`); nothing is dropped with `CASCADE`.
- Each table runs in its own transaction: the run lock, a check by OID, the
  permissions, `LOCK TABLE ... IN ACCESS EXCLUSIVE MODE` (bounded by
  `lockTimeout`), the same checks again, then the start record and the DDL.
  The user needs the privileges of the owner of the table, `USAGE` on its schema
  and, to archive, `CREATE` on the archive schema.
- A commit whose result is not known is checked as for a detach: a new
  connection, the identity, the run lock, then the table by OID.
- Records whose archive or drop did not finish, or whose result is not known,
  stop the table for review (`RETIRE_NEEDS_REVIEW`).
- `planPartitionMaintenance` reads the same records (its `runDirectory`, with
  the same default as the apply) and lists
  `ARCHIVE_TABLE` and `DROP_TABLE` with the table OID. An approved plan must list
  the same operations.

The table record and `run.json` give `archive` and `drop` results
(`archiveStatus`, `dropStatus`) with the results of [Expiry results](#expiry-results).
The design is in
[partition-retirement.md](../development/partition-retirement.md).

## Moving rows out of the default partition

Rows of a period without a partition go to the default partition. The
partition of that period can then be created only when those rows move out of
the default partition, which sqlapp does when both the policy and the task
allow it:

```yaml
    defaultPartition:
      moveRows: true
      maxRows: 100000      # required with moveRows
```

```groovy
applyPartitionMaintenance {
    // ...
    allowDefaultRowMove = true
}
```

- `maxRows` is the most rows moved into one new partition. More rows are the
  planning error `DEFAULT_ROWS_OVER_LIMIT`, and nothing is created for the
  table.
- The plan counts the rows of each new range in the default partition, at most
  `maxRows + 1`, and lists the partition as `CREATE_PARTITION_MOVING_DEFAULT_ROWS`
  with the rows counted (`defaultRowMove`). An approved plan must list the same
  operation; the number of rows is not compared.
- Rows are not moved, with the planning error `DEFAULT_ROWS_NOT_MOVABLE`, when a
  foreign key references the table or the default partition, the table or the
  default partition has row triggers or rules, the default partition is not an
  ordinary table, or a publication publishes deletes of a default partition
  without a replica identity. A published table is the warning
  `DEFAULT_PARTITION_PUBLISHED`: logical replication sees the move as a delete
  and an insert.
- In the transaction of the table, for each such partition:
  `LOCK TABLE <default> IN SHARE ROW EXCLUSIVE MODE`, bounded by `lockTimeout`
  (reads go on, writers of the default partition wait); the same checks and the
  count again;
  `CREATE TABLE ... (LIKE <table> INCLUDING DEFAULTS INCLUDING CONSTRAINTS INCLUDING GENERATED INCLUDING STORAGE INCLUDING COMMENTS)`
  with a `CHECK` constraint equal to the bound; one
  `WITH moved AS (DELETE ... RETURNING ...) INSERT ... OVERRIDING SYSTEM VALUE`
  statement whose row count must equal the count; `ATTACH PARTITION`; and the
  drop of the `CHECK` constraint. Generated columns are computed again; identity
  values are kept.
- Any failure rolls the transaction back: the rows stay in the default partition
  and no partition is created. The attach scans the default partition under an
  `ACCESS EXCLUSIVE` lock, which `statementTimeout` bounds.
- The result gives `movedRows` for each partition, also in the table record,
  and the start record lists the default partition, its OID and the counted
  rows.

PostgreSQL 11 or later, and YugabyteDB YSQL 15 with table-level locks
(`enable_object_locking_for_table_locks`; without them the lock fails with
`0A000` and nothing changes). The design is in
[partition-default-rows.md](../development/partition-default-rows.md).

## MySQL

MySQL 8.0 and later plans and creates partitions and detaches, archives and
drops expired ones (checked on 8.0, 8.4 and 9). Name the table
`database.table`; the policy file and the tasks are the same.

| Key | Column | Intervals |
|---|---|---|
| `RANGE COLUMNS(col)` | `DATE` or `DATETIME` | as for a `date` or `timestamp` column |
| `RANGE (TO_DAYS(col))` | `DATE` or `DATETIME` | `DAY` or longer |
| `RANGE (TO_SECONDS(col))` | `DATE` or `DATETIME` | all |
| `RANGE (UNIX_TIMESTAMP(col))` | `TIMESTAMP` | all; bounds are the starts of periods in `timeZone` |
| `RANGE (YEAR(col))` | `DATE` or `DATETIME` | `YEAR` without `yearStartMonth` |
| `RANGE (EXTRACT(YEAR_MONTH FROM col))` | `DATE` or `DATETIME` | `MONTH` or longer |

Other keys, several key columns and subpartitions are `UNSUPPORTED_KEY`.

- A MySQL partition has only an upper bound, and new partitions can be added
  only above the highest one. They are added with
  `ALTER TABLE ... ALGORITHM=INPLACE, LOCK=NONE, ADD PARTITION`: writes go on.
  Periods missing between the highest bound and the current period are created
  first, one partition each; when more are missing than the policy keeps, the
  table stops (`PERIODS_MISSING`).
- Without a `MAXVALUE` partition, MySQL refuses a row above the highest bound
  (error 1526). Choose an `ahead` that covers the time between two runs with a
  margin, for example `ahead: 3` for a daily run by month.
- With a `MAXVALUE` partition, each new partition is made by
  `REORGANIZE PARTITION`, which copies every row of the `MAXVALUE` partition
  and blocks writes while it runs (`LOCK=SHARED`). The plan warns
  (`DEFAULT_PARTITION_PRESENT`). Keep it empty by creating partitions ahead.
  When it has rows, it is handled like a default partition (see
  [Moving rows out of the default partition](#moving-rows-out-of-the-default-partition)):
  `moveRows`, `maxRows` and `allowDefaultRowMove` are needed, and `maxRows`
  counts all its rows, because all of them are copied.
- The lowest partition takes every older value, `NULL` included.
- Each DDL statement commits on its own. When one fails, the partitions created
  before it stay; the result is `FAILED` and its message names them. The next
  run goes on from the highest bound.
- `lockTimeout` sets `lock_wait_timeout`, rounded up to whole seconds.
  `statementTimeout` limits the reads with `max_execution_time` and each DDL
  statement with the JDBC query timeout, also in whole seconds; a stopped DDL
  statement is rolled back as a whole.
- The run lock is `GET_LOCK`, held by the session.
- The user needs `ALTER` on the table, granted to the user on the table, its
  database or globally. Privileges given through roles are not seen; the
  operation is then not applied. The table is known by its name: a table that
  was dropped and created again under the same name is not told apart, and
  each run plans from the table as it is.
- `expiry` takes `mode: NORMAL` only. MySQL has no detach: the rows of the
  partition are exchanged into a new table with its name, in the same database,
  and the empty partition is dropped, under `LOCK TABLES` of both tables
  (writes to the table wait for the exchange and the drop, both of which change
  only metadata). The detached table keeps the indexes. The lowest partition is
  detached too; the next one then takes every older value.
- The statements of a detach commit one by one. A detach that stops part way
  leaves a table with the name of the partition while the partition exists; it
  is reported as pending (`DETACH_PENDING`), and nothing else is detached until
  it is finished. With `finalizePending: true` and `FINALIZE` allowed, the next
  run finishes it from the run records, running only the steps not done yet.
- `ARCHIVE` moves a detached table with `RENAME TABLE`; `DROP` drops it with
  `DROP TABLE`. A table that a view uses is neither moved nor dropped, and a
  table with triggers is not moved.
- Expiry needs the `PROCESS` privilege, to read the InnoDB `TABLE_ID` that
  names partitions and detached tables, and `LOCK TABLES` and `CREATE` on the
  database. Database, table and partition names must be letters, digits, `_`
  and `$`.
- MariaDB and Aurora MySQL are not enabled.

The design is in [partition-mysql.md](../development/partition-mysql.md).

## SQL Server

SQL Server 2016 SP1 and later (verified in Docker on 2017, 2019, 2022 and 2025)
supports planning, creation, detach by `SWITCH PARTITION` + `MERGE RANGE`,
archive (`ALTER SCHEMA ... TRANSFER`) and drop (`DROP TABLE`). Name the table
`schema.table`.

```yaml
policies:
  - id: orders-monthly
    table: dbo.orders
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 3
    fileGroup: FG_ORDERS
    retention:
      months: 24
    expiry:
      action: DETACH
      mode: NORMAL
      maxPerRun: 1
      archive:
        schema: archive
      drop:
        after:
          months: 3
```

- Only `RANGE RIGHT` partition functions on a single `date`, `datetime`,
  `datetime2` or `datetimeoffset` column are supported. `RANGE LEFT`,
  `smalldatetime`, computed columns, and partition functions shared by more than
  one scheme or table (`PARTITION_FUNCTION_SHARED`) are reported as
  `UNSUPPORTED`.
- Each new boundary is added above the highest existing boundary with
  `ALTER PARTITION SCHEME ... NEXT USED` (using `fileGroup` if set, otherwise
  the last partition's filegroup) followed by
  `ALTER PARTITION FUNCTION ... SPLIT RANGE (...)`. Missing periods below the
  highest boundary are reported (`PERIODS_MISSING`) and not filled.
- The last partition holds every value at or above the highest boundary. Rows at
  or above the new boundary are counted with `TOP (maxRows + 1)`; without
  `defaultPartition.moveRows`, `maxRows` and `allowDefaultRowMove`, non-empty
  splits stop the table (`DEFAULT_PARTITION_HAS_ROWS`).
- Expiry runs in one transaction (`mode: NORMAL`; `CONCURRENTLY` and `FINALIZE`
  are not offered because there is no pending state): creates staging table
  `<table>_x<boundary>` on the partition's filegroup with aligned indexes, runs
  `ALTER TABLE ... SWITCH PARTITION n TO staging`, and merges the empty
  partition with `ALTER PARTITION FUNCTION ... MERGE RANGE (...)`. After the
  lowest partition is merged, the first partition takes older values. Tables
  with non-aligned indexes, indexed views or unaligned columnstore indexes
  report `NOT_SWITCHABLE` for expiry while creation still runs.
- Run lock uses `sp_getapplock` (`Exclusive`, `Transaction`), `lockTimeout` sets
  `SET LOCK_TIMEOUT` (restored afterwards; error `1222` is `LOCK_TIMEOUT`), and
  `statementTimeout` uses the JDBC query timeout. Clock uses
  `SYSDATETIMEOFFSET()`, identifier names are checked against the 128-character
  `sysname` limit, and permissions (`ALTER` on table/scheme/function,
  `CREATE TABLE` / `ALTER` on schema) are checked with `HAS_PERMS_BY_NAME`.
- Database identity uses `database_guid` + `DB_NAME()` so records survive
  Always On Availability Group failover. Azure SQL Database and Managed Instance
  stay disabled until verified.

The design is in [partition-sqlserver.md](../development/partition-sqlserver.md).

## Oracle

Oracle 18c (12.2+ dialect model) and later (verified in Docker on Oracle 18c XE
18.4 and Oracle Free 23ai/26ai) supports planning, creation, detach by
`EXCHANGE PARTITION` + `DROP PARTITION` with `FINALIZE` recovery, and `DROP`
retirement (`DROP TABLE ... PURGE`). Name the table `SCHEMA.TABLE`.

```yaml
policies:
  - id: orders-monthly
    table: APP.ORDERS
    interval: MONTH
    timeZone: Asia/Tokyo
    ahead: 3
    nameTemplate: "ORDERS_P{start:yyyyMM}"
    retention:
      months: 24
    expiry:
      action: DETACH
      mode: NORMAL
      maxPerRun: 1
      finalizePending: true
      drop:
        after:
          months: 3
```

- Only single-column `RANGE` partitioning on `DATE` or `TIMESTAMP` (without time
  zone) is supported. Composite partitioning (subpartitions), interval-partitioned
  tables (managed automatically by Oracle), expression keys, multi-column keys,
  `TIMESTAMP WITH [LOCAL] TIME ZONE` and table-level compressed partitioned
  tables are reported as `UNSUPPORTED` / `UNSUPPORTED_OPERATION`.
- Partitions have upper bounds only (`VALUES LESS THAN`). New partitions are
  added above the highest bound via `ALTER TABLE ... ADD PARTITION`, reusing
  Oracle's partition maintenance DDL path.
- With a `MAXVALUE` partition, new partitions are created via
  `ALTER TABLE ... SPLIT PARTITION` (maintaining local indexes with
  `UPDATE INDEXES`, or `UPDATE GLOBAL INDEXES` on index-organized tables). Rows
  in the `MAXVALUE` partition are counted with `ROWNUM <= maxRows + 1`; when
  rows are present, `defaultPartition.moveRows`, `maxRows` and
  `allowDefaultRowMove` are required (`DEFAULT_PARTITION_HAS_ROWS` otherwise).
- Each Oracle DDL statement auto-commits, so creation and detach run outside a
  database transaction.
- `expiry` supports `mode: NORMAL` only (`CONCURRENTLY` is not offered) and
  `DROP` retirement (`DROP TABLE ... PURGE`). `ARCHIVE` is not supported because
  Oracle has no cross-schema table rename.
- Detach runs in three auto-committing steps:
  1. `CREATE TABLE schema.p FOR EXCHANGE WITH TABLE schema.parent`
  2. `ALTER TABLE schema.parent EXCHANGE PARTITION p WITH TABLE schema.p WITH VALIDATION UPDATE [GLOBAL] INDEXES`
  3. `ALTER TABLE schema.parent DROP PARTITION p UPDATE [GLOBAL] INDEXES`
  An interrupted detach leaves a standalone table with the partition's name
  while the partition still exists (`DETACH_PENDING`). With
  `finalizePending: true` and `FINALIZE` allowed, the next run checks live state
  and finishes only the remaining steps from run records (stopping if both the
  partition and the standalone table contain rows).
- Detached tables are tracked by `DATA_OBJECT_ID` (falling back to `OBJECT_ID`)
  for `DROP` retirement.
- Run lock uses `DBMS_LOCK` when granted, falling back to an in-JVM cooperative
  lock otherwise. `lockTimeout` sets
  `ALTER SESSION SET DDL_LOCK_TIMEOUT = <seconds>` (restored afterwards;
  `ORA-00054`, `ORA-04021` and `ORA-30006` are `LOCK_TIMEOUT`), and
  `statementTimeout` uses the JDBC query timeout (`ORA-01013` is
  `STATEMENT_TIMEOUT`).
- Database identity uses `SYS_CONTEXT('USERENV', 'DB_UNIQUE_NAME')` and
  `CON_NAME`; parent identity uses `ALL_OBJECTS.OBJECT_ID`; clock uses
  `SYSTIMESTAMP`. Identifiers are checked against Oracle's 128-byte UTF-8 limit,
  and policies above 1,000 partitions warn (`MANY_PARTITIONS`).
- The connection user must own the table's schema or hold `ALTER ANY TABLE`
  (creation), `CREATE ANY TABLE` (detach) and `DROP ANY TABLE` (drop).

## Supported databases and limits

| Item | Support |
|---|---|
| Databases | PostgreSQL dialects 10 to 19. Checked on PostgreSQL 10.23, 11.22, 14.22 and 18.4; the detailed apply cases ran on 18.4. `CONCURRENTLY` and `FINALIZE` need PostgreSQL 14 or later. |
| YugabyteDB | YSQL 15, checked on 2025.2.0.0 and 2026.1.2.0. An apply changes nothing unless `yb_ddl_transaction_block_enabled` is on; archive, drop and moving rows out of the default partition also need table-level locks (`enable_object_locking_for_table_locks`). `CONCURRENTLY` and `FINALIZE` are not offered. On 2025.2 a lock wait ends after about 2 seconds with `XX000` whatever `lockTimeout` is. The cluster is identified by its `universe_uuid`, checked on three nodes. YSQL 11 is not enabled. |
| Other products built on PostgreSQL | Aurora, AlloyDB (cloud and Omni) and EDB are not enabled: they could not be checked, and AlloyDB Omni cannot be told apart from cloud AlloyDB reliably. CockroachDB is not supported. They are reported as `UNSUPPORTED`. |
| MySQL | 8.0 and later, checked on 8.0, 8.4 and 9: creation, detach by exchange, archive and drop. See [MySQL](#mysql). |
| SQL Server | 2016 SP1 and later (checked in Docker on 2017, 2019, 2022 and 2025): `RANGE RIGHT` creation (`NEXT USED` + `SPLIT RANGE`), detach (`SWITCH PARTITION` + `MERGE RANGE`), archive and drop. See [SQL Server](#sql-server). |
| Oracle | 18c (12.2+ dialect model) and later (checked in Docker on 18c XE and Free 23ai/26ai): `RANGE` creation (`ADD` / `SPLIT PARTITION`), detach (`FOR EXCHANGE` + `EXCHANGE PARTITION` + `DROP PARTITION` with `FINALIZE`) and `DROP TABLE ... PURGE` retirement (no `ARCHIVE`). See [Oracle](#oracle). |
| Tables | RANGE partitioning on one `date`, `timestamp` or `timestamp with time zone` column, or on one [expression key](#expression-keys) (PostgreSQL; checked on 10.23, 11.22, 16 and 18.4, and refused by PostgreSQL 15 for the 3-argument form) |
| Operations | Creating missing partitions of the current and coming periods, moving their rows out of the default partition when allowed (PostgreSQL 11 or later); detaching expired ordinary partitions; finishing a pending detach that sqlapp started; archiving and dropping tables that sqlapp detached |
| Not done | Creating the partitioned table, splitting partitions, moving rows of expired periods or of no period out of a default partition, archiving or dropping tables detached by hand, restoring an archived table, detaching default, foreign or sub-partitioned partitions |

- `planPartitionMaintenance` changes nothing in the database.
- Schema comparisons (`diffSchemaXml`, `generateDiffSql`) leave the partitions
  of an existing partitioned table out by default, so they do not drop the
  partitions that the maintenance created. See
  [Schema XML, SQL and HTML tasks](schema-sql-and-html.md); `comparePartitions` compares
  them.
- While the tables are read, `DateStyle` and `TimeZone` are set to
  `ISO, YMD` and `UTC` for the session and put back afterwards. When they cannot
  be set, the tables are not read.
- The run lock is a PostgreSQL advisory lock taken with
  `pg_try_advisory_xact_lock` for creation and normal detach, or
  `pg_try_advisory_lock` for concurrent detach and recovery, using the same key.
  It keeps sqlapp runs on the same table apart; it
  does not stop other programs. A partition created by another program at the
  same time is rejected by PostgreSQL and reported as a DDL error.
- The connection user needs the privileges of the owner of the table without
  `SET ROLE` (`pg_has_role(current_user, owner, 'USAGE')`) and `CREATE` on the
  schema of the new partitions. Detaching needs the same owner privileges on the
  table and `USAGE` on the schema of the partition; the partition itself need
  not be owned. When a permission is missing or cannot be checked, the affected
  operation is not applied; a failed detach does not undo successful creation.
- Foreign tables are read as partitions too, so a foreign partition is never
  created again; it is not detached automatically.
- The task connection must not be in a transaction of its own; the apply runs
  its own transactions.

## Running from cron

Both tasks always run; they are never `UP-TO-DATE`.

```text
15 3 * * * cd /opt/app && ./gradlew --no-daemon applyPartitionMaintenance >> /var/log/partition-maintenance.log 2>&1
```

- `planPartitionMaintenance` writes the plan, then fails when a policy is
  `UNSUPPORTED` or `VALIDATION_FAILED`. Set `failOnProblems = false` to keep
  the task successful in that case; connection and output failures still fail
  it.
- `applyPartitionMaintenance` fails unless every table succeeded, as described
  in [Results](#results).
- A failed task makes Gradle exit with a non-zero code; check `$?` in the cron
  job or the log, and the run directory for the details of each table.
- A run that finds another run holding a table reports `DEFERRED_CONCURRENT`
  and fails; when runs can overlap, schedule them further apart.

## Java and command APIs

The tasks call `PlanPartitionMaintenanceCommand` and
`ApplyPartitionMaintenanceCommand` in `sqlapp-command`. Without the command
classes, `PartitionMaintenance.plan(catalog, policies, options)` plans from a
read `Catalog`, and `PartitionApplier` applies with a connection, a
`PartitionCatalogLoader` and a `PartitionRunRecorder`. A command run without a
`runDirectory` records under `partition-maintenance/runs` next to the policy
file; a program using `PartitionApplier` directly gives its own recorder.
