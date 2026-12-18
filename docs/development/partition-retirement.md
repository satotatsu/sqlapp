# Partition retirement: ARCHIVE and DROP

Status: agreed design, 2026-12-12. Implemented for PostgreSQL 10 and later, and for YugabyteDB YSQL 15 on
condition (see below).
Builds on expiry stage 1 (NORMAL DETACH), stage 2 (CONCURRENTLY) and the
record-backed FINALIZE. Review notes from Codex (2026-12-12) are folded in.

## Scope

After a partition is detached it is an ordinary table. Retirement handles those
tables in later runs:

- ARCHIVE moves the table to another schema (`ALTER TABLE ... SET SCHEMA`).
- DROP removes it (`DROP TABLE ... RESTRICT`, never `CASCADE`).

Only tables that sqlapp detached are touched. A table detached by hand, or by
a run whose records are in another records directory, is never archived or
dropped automatically.

## Policy

```yaml
expiry:
  action: DETACH
  mode: NORMAL
  maxPerRun: 1
  archive:
    schema: archive        # must exist; not created by sqlapp
    maxPerRun: 1           # default 1
  drop:
    after: {months: 3}     # days or months, counted from detachedAt
    maxPerRun: 1           # default 1
```

`archive` and `drop` are optional and independent. The apply must also allow
them: `allowedExpiryOperations` takes `ARCHIVE` and `DROP`. A configured
operation that the apply does not allow is `NOT_ALLOWED` and fails the run.

## Eligible tables

A table is a candidate only when all of these hold:

1. A record of an earlier run in the same records directory confirms that
   sqlapp detached it: a DETACH target confirmed detached (`APPLIED` or
   `VERIFIED_APPLIED`), or a FINALIZE that succeeded. A detach that is still
   pending, failed or unknown does not count. Records of the current run never
   count, so a table detached in this run is retired in a later run and a plan
   made before the run lists the same operations.
2. The record matches the database identity and the parent OID.
3. Looked up by its OID, the table exists, has the recorded name, is an
   ordinary table (`relkind r`), is not a partition, has no inheritance parent
   or children, and is in the recorded schema or the archive schema.
4. No record shows a DROP of the same OID that succeeded (OID reuse after a
   DROP is never taken for the old table), and no ARCHIVE or DROP of the table
   ended unfinished or unknown (`STARTED`, `COMMIT_UNCERTAIN`, `NEEDS_REVIEW`).
   Such a table needs review by hand.

When a record cannot be read, nothing is archived or dropped for the table
(as for FINALIZE): the reason and the manual steps are in the result.

The recorded bounds are history. They do not prove what rows the table holds
now; a detached table that is written to or reused for something else must be
renamed or moved out of the recorded schemas by its owner, which takes it out
of retirement (rule 3).

### detachedAt

`detachedAt` is the time sqlapp first confirmed the detach (the clock of the
apply, after the clock check). It is written per table in the detach or
FINALIZE result and never changed by later runs, ARCHIVE or a re-run. With
several records for the same OID the earliest confirmation counts. A record
without `detachedAt` allows ARCHIVE but not DROP (warning).

## ARCHIVE and DROP rules

- ARCHIVE candidates: tables in the recorded (original) schema, oldest
  `detachedAt` first, then bound and name, at most `archive.maxPerRun`.
- DROP candidates: `detachedAt + drop.after` at or before now, oldest first, at
  most `drop.maxPerRun`. When `archive` is configured, only tables already in the
  archive schema are dropped: a table that was not archived, because ARCHIVE
  failed, was not allowed or is waiting for its turn, is not dropped. There is
  no option to bypass this in this version. In a run, DROP runs only when the
  ARCHIVE of the table succeeded or had nothing to do; when it was not allowed,
  not applied or failed, DROP is `NOT_APPLIED`.
- A table moves at most one step per run (ARCHIVE in one run, DROP in a later
  one), so an approved plan lists every DDL the apply will run.
- ARCHIVE checks name collisions in the archive schema for everything
  `SET SCHEMA` moves: the table, its indexes, sequences owned by its columns
  (serial and identity) and its row and array types. A collision or a missing
  archive schema is a planning error for that table.
- Expiry operations with a fixed `baseTime` do not run, and the clock check
  (`maxClockSkew`) must pass, as for DETACH.

## Apply

Order in a table: FINALIZE, creation, DETACH, ARCHIVE, DROP. ARCHIVE and DROP
run only when the creation and the expiry of the table succeeded; a failed or
unknown step stops the later steps of that table.

Each table runs in its own transaction:

1. set the timeouts, resolve the parent and take the run lock (transaction
   advisory lock, same key as the other steps) without waiting;
2. read the table by OID and check rule 3;
3. `LOCK TABLE ... IN ACCESS EXCLUSIVE MODE` (bounded by `lock_timeout`): the
   advisory lock does not stop other programs;
4. read the table by OID again and check rule 3, the name collisions (ARCHIVE)
   and the permissions;
5. record the start, run the DDL and commit.

Permissions are strict: the user must have the privileges of the table owner
(PostgreSQL also lets a schema owner drop, sqlapp does not rely on it), USAGE on
the schema of the table and, for ARCHIVE, CREATE on the archive schema.

A failure stops the rest of the table. A commit with an unknown result follows
the existing procedure: discard the connection, open a new one, check the
database identity, take the run lock with `verificationLockWait`, then read the
table by OID. ARCHIVE is `VERIFIED_APPLIED` when the table is in the archive
schema and `VERIFIED_NOT_APPLIED` when it is still in the original schema. DROP
is `VERIFIED_APPLIED` only when the OID is gone after those steps, and
`VERIFIED_NOT_APPLIED` when the table is still there. Anything else is
`NEEDS_REVIEW`.

## Plan and approval

`planPartitionMaintenance` reads the same records directory (default
`partition-maintenance/runs`, next to the policy file for the command and in
the project directory for the Gradle task, as for the apply) and lists
`ARCHIVE_TABLE` and `DROP_TABLE` operations after the detaches, with the table
OID, its current schema and name, and the recorded bounds. With an approved
plan the apply compares these operations exactly; any difference, such as a
DROP that became due after planning, is `NOT_APPLIED` and needs a new plan.

## Results

The result of a table has `archive` and `drop` beside `expiry`, with the same
statuses. Each lists the tables it handled with an outcome and time. Success is
counted as for expiry: `NONE`, `APPLIED`, `NO_CHANGE`, `VERIFIED_APPLIED`.
Tables left by `maxPerRun` do not fail the run.

## YugabyteDB

Checked on YugabyteDB 2025.2.0.0 and 2026.1.2.0 (YSQL 15) in Docker. Partition maintenance is
enabled for the YSQL 15 dialect on condition; YSQL 11 stays disabled.

- An apply starts only when `yb_ddl_transaction_block_enabled` is on (the
  `ysql_yb_ddl_transaction_block_enabled` flag of the tablet servers, 2025.1 or
  later). Otherwise every change of the run is `NOT_APPLIED` with the reason;
  a plan is still made. With it on, DETACH, SET SCHEMA and DROP roll back with
  the transaction (checked).
- ARCHIVE and DROP need table-level locks (`enable_object_locking_for_table_locks`
  on the masters and the tablet servers): without them
  `LOCK TABLE ... IN ACCESS EXCLUSIVE MODE` fails with `0A000` and the table is
  `FAILED` with nothing changed.
- On 2025.2, lock waits ignore `lock_timeout`: `LOCK TABLE` and
  `pg_advisory_xact_lock` end after about 2 seconds with `XX000` ("Timed out
  waiting ..."), which sqlapp classifies as `LOCK_TIMEOUT`. On 2026.1.2,
  `LOCK TABLE` ends at `lock_timeout` with `55P03`. The run lock wait of the commit verification
  (`verificationLockWait`) tries `pg_try_advisory_xact_lock` repeatedly instead.
- `CONCURRENTLY` and `FINALIZE` are not offered (`FINALIZE` fails with
  `0A000`; a concurrent detach is not verified), so a policy with
  `mode: CONCURRENTLY` is `UNSUPPORTED_OPERATION`.
- Not checked: multi-node clusters (the identity from `pg_control_system()`
  read through another node may differ, which makes a commit verification
  `COMMIT_UNCERTAIN`), and versions other than 2025.2.0.0 and 2026.1.2.0.

## Not covered

- Other databases. Aurora, AlloyDB (cloud and Omni) and EDB stay disabled
  (see `docs/development/TODO.md`); CockroachDB is not supported.
- Restoring an archived table.
