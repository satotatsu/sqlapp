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
`timestamp with time zone` column, for example:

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
| `interval` | Required. `DAY` or `MONTH`: one partition per calendar day or month. |
| `timeZone` | Required. Time zone, such as `Asia/Tokyo` or `UTC`, that decides where days and months start and which period is current. It is always given, so the result does not depend on the machine that runs the task. |
| `ahead` | Number of periods to have after the current one. Default `1`. `0` keeps only the current period. |
| `retention` | Optional. How long partitions are kept, counted back from the start of the current period: `days: n` for a `DAY` policy, `months: n` for a `MONTH` policy, with `n` of 1 or more. It only decides which partitions are expired; by itself it allows no operation. |
| `expiry` | Optional. What to do with expired partitions; needs `retention`. See [Detaching expired partitions](#detaching-expired-partitions). |
| `nameTemplate` | Optional. Name of a new partition. `{table}` is the table name and `{start:pattern}` is the start of the period in a `DateTimeFormatter` pattern. Default `{table}_p{start:yyyyMM}` for `MONTH` and `{table}_p{start:yyyyMMdd}` for `DAY`. |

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
- An existing partition with the same bound is a created period, whatever its
  name. A partition that holds more than one period is reported as a layout
  difference (`COVERED_BY_LARGER_PARTITION`); it is not split.
- A partition whose upper bound is at or before the retention boundary is
  expired. A partition across the boundary is kept.
- Partitions can be in another schema than their table; they are found in any
  schema.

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
partition while it holds the lock on the table, and fails when the default
partition has rows of the new range; a large default partition keeps the lock
long.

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
| `allowedExpiryOperations` | Expiry operations the task may run: `DETACH`, and `FINALIZE` to finish a pending detach. Default none. |
| `maxClockSkew` | Largest difference between the clocks of the database and the task for new detaches to run, as an ISO-8601 duration. Default `PT5M`; it cannot be turned off. Finishing an already pending detach does not use this clock check. |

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
targets.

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

## Supported databases and limits

| Item | Support |
|---|---|
| Databases | PostgreSQL dialects 10 to 19. Checked on PostgreSQL 10.23, 11.22, 14.22 and 18.4; the detailed apply cases ran on 18.4. `CONCURRENTLY` and `FINALIZE` need PostgreSQL 14 or later. |
| Products built on PostgreSQL | Aurora, AlloyDB, EDB and YugabyteDB are not enabled until checked; CockroachDB is not supported. They are reported as `UNSUPPORTED`. |
| Tables | RANGE partitioning on one `date`, `timestamp` or `timestamp with time zone` column |
| Operations | Creating missing partitions of the current and coming periods; detaching expired ordinary partitions; finishing a pending detach that sqlapp started |
| Not done | Creating the partitioned table, splitting partitions, moving rows out of a default partition, dropping or archiving partitions, detaching default, foreign or sub-partitioned partitions |

- `planPartitionMaintenance` changes nothing in the database.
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
