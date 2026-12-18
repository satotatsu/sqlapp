# Partition maintenance: moving rows out of the default partition

Status: implemented 2026-12-12. PostgreSQL 11 and later (default partitions
exist from 11). The user guide is
[Moving rows out of the default partition](../gradle-plugin/partition-maintenance.md#moving-rows-out-of-the-default-partition).

## Problem

When a table has a default partition, rows of a period without a partition go
there. Creating the partition of that period later fails: PostgreSQL rejects
`CREATE TABLE ... PARTITION OF` with SQLSTATE `23514` ("updated partition
constraint for default partition would be violated") while the default
partition holds rows of the new range. Today the plan only warns
(`DEFAULT_PARTITION_PRESENT`) and the apply fails at the DDL.

## Scope

- Only for creating the partition of a current or coming period, which is what
  partition maintenance creates. The rows of that range are moved from the
  default partition into the new partition in the same transaction.
- Only an ordinary default partition (`relkind r`) of a RANGE table. Moving rows
  of expired periods, or rows that belong to no period of the policy, is not
  covered.
- Not CockroachDB or the other products built on PostgreSQL until each is
  checked. YugabyteDB YSQL 15 offers it, checked on 2025.2.0.0 and 2026.1.2.0:
  the `LOCK TABLE` needs table-level locks (`enable_object_locking_for_table_locks`),
  without which it fails with `0A000` and the transaction rolls back.

## Policy and apply

```yaml
policies:
  - id: events-monthly
    table: public.events
    # ...
    defaultPartition:
      moveRows: true
      maxRows: 100000      # required with moveRows
```

```groovy
applyPartitionMaintenance {
    // ...
    allowDefaultRowMove = true   // default false
}
```

Both sides must allow it, as for expiry operations. `maxRows` is required: it is
the most rows moved for one new partition, and there is no honest default for
how many rows a run may rewrite under a lock. Without `moveRows`, nothing
changes, except that the plan reports rows of a new range in the default
partition as an error (below) instead of letting the apply fail at the DDL.

## Plan

For each partition to create while a default partition exists, the plan counts
the rows of the new range in the default partition, at most `maxRows + 1`
(`SELECT count(*) FROM (SELECT 1 FROM <default> WHERE <range> LIMIT n)`). This
reads the default partition but changes nothing.

- No rows: the creation is planned as today (`CREATE_RANGE`).
- Rows and `moveRows`: the creation is planned as `CREATE_RANGE_MOVING_DEFAULT_ROWS`,
  with the row count and the SQL of every step. The count is information; the
  apply counts again.
- Rows without `moveRows`: error `DEFAULT_PARTITION_HAS_ROWS`; the table is
  stopped. Without `moveRows` the plan reads only whether a row exists
  (`LIMIT 1`).
- More than `maxRows`: error `DEFAULT_ROWS_OVER_LIMIT`; the table is stopped.

Preconditions, each a planning error that stops the table when it fails:

1. No foreign key references the partitioned table or the default partition.
   A `DELETE` from the default partition would otherwise fire `ON DELETE`
   actions (`CASCADE`, `SET NULL`) on other tables.
2. The default partition and the partitioned table have no user row triggers
   and no rules. The `DELETE` would fire triggers of the default partition, and
   the `INSERT` into the new table fires none, so triggers could not be kept
   consistent.
3. The default partition is an ordinary table, not a foreign or partitioned
   table.
4. No publication that publishes deletes covers the table or the default
   partition while the default partition has no replica identity (a primary key
   with `REPLICA IDENTITY DEFAULT`, the index of `USING INDEX`, or `FULL`).
   PostgreSQL rejects the `DELETE` then. Other rules of publications, such as
   PostgreSQL 18 rejecting `REPLICA IDENTITY FULL` with unpublished generated
   columns, are left to the database: the move then fails and rolls back.

A failed precondition is the error `DEFAULT_ROWS_NOT_MOVABLE`.
Logical replication (publications) sees the move as a `DELETE` and an `INSERT`;
this is reported as a warning when the partitioned table is published.

## Apply

In the transaction of the creation of the table, under the run lock, for each
such partition:

1. Lock the default partition with `LOCK TABLE <default> IN SHARE ROW EXCLUSIVE
   MODE` (bounded by `lock_timeout`). Reads go on; writes to the default
   partition wait, so a row of the new range cannot arrive during the move.
2. Check the preconditions again and count the rows of the range again; more
   than `maxRows` fails the table without changes.
3. Create the new partition as a standalone table:
   `CREATE TABLE <new> (LIKE <parent> INCLUDING DEFAULTS INCLUDING CONSTRAINTS
   INCLUDING GENERATED INCLUDING STORAGE INCLUDING COMMENTS)` (`INCLUDING
   GENERATED` from PostgreSQL 12), and add a `CHECK` constraint equal to the
   bound, so that attaching it does not scan it again.
4. Move the rows with one statement, listing the columns of the parent
   (generated columns left out, `OVERRIDING SYSTEM VALUE` for identity columns):
   `WITH moved AS (DELETE FROM <default> WHERE <range> RETURNING <columns>)
   INSERT INTO <new> (<columns>) SELECT <columns> FROM moved`. The number of
   moved rows must equal the count of step 2.
5. `ALTER TABLE <parent> ATTACH PARTITION <new> FOR VALUES FROM (...) TO (...)`.
   PostgreSQL scans the default partition to check that no row of the range is
   left, and creates or attaches the indexes of the parent on the new partition.
6. Drop the `CHECK` constraint of step 3 and commit.

Any failure rolls the whole transaction back: the rows stay in the default
partition and no partition is created. A commit whose result is not known is
checked as for the creation: a new connection, the identity, the run lock, then
`VERIFIED_APPLIED` when the partition exists with the planned bound and no row of
the range is left in the default partition, `VERIFIED_NOT_APPLIED` when the
partition does not exist and the rows are still in the default partition, and
`NEEDS_REVIEW` otherwise.

Lock and time: the default partition is locked for the whole move, and the
attach takes an `ACCESS EXCLUSIVE` lock on it to scan it (PostgreSQL 11 also on
the partitioned table; 12 and later take `SHARE UPDATE EXCLUSIVE` there). A large
default partition keeps these locks for the time of a full scan, which
`statementTimeout` bounds.

## Approval and records

- An approved plan lists the operation `CREATE_PARTITION_MOVING_DEFAULT_ROWS`
  for the partition (the dialect operation is `CREATE_RANGE_MOVING_DEFAULT_ROWS`),
  with `defaultRowMove` giving the default partition, its OID, the rows counted
  and the columns. An approved plan with `CREATE_PARTITION` for a partition that
  now needs a move, or the reverse, does not match and nothing is applied for
  the table. The row count is not compared.
- The start record lists, under `defaultRowMoves`, the partition, the range, the
  default partition and its OID, the counted rows and `maxRows`; the table
  record lists `movedRows`.

## Results

The creation result of the table reports, per partition, `movedRows` with the
same statuses as today. A run that is not allowed to move rows
(`allowDefaultRowMove` false while the policy has `moveRows`) is `NOT_ALLOWED`
for the table and fails the run; nothing is created for that table.

## Tests

- Unit (`PartitionDefaultRowsPlannerTest`, `PostgresPartitionDdlFactoryTest`,
  `PartitionPolicyFileTest`): plan statuses and errors, preconditions, the
  publication warning, the operation of the approved plan, the SQL of each step
  and of the count, and the policy file.
- PostgreSQL 11.22, 14.22 and 18.4 in Docker (`PostgresPartitionDefaultRowsTest`):
  rows moved with an approved plan and an extra row, indexes attached, identity
  values kept, generated columns (12 and later). On 18.4: not allowed by the
  task, rows without `moveRows`, `maxRows` exceeded, a trigger on the default
  partition, a referencing foreign key, a publication without and with a
  replica identity, a writer holding a lock (`LOCK_TIMEOUT`, nothing changed),
  and a failure of the attach after the move that rolls back.
- Commit-unknown verification on 18.4: a commit that applied is
  `VERIFIED_APPLIED`, a commit that was rolled back is `VERIFIED_NOT_APPLIED`
  (a connection whose `commit` fails after the real commit or rollback).
- YugabyteDB 2025.2.0.0 and 2026.1.2.0 in Docker
  (`YugabytePartitionMaintenanceTest`): rows moved, a writer holding a lock
  (`LOCK_TIMEOUT`, nothing changed), and `0A000` without table-level locks
  (nothing changed).

## Decisions

Decided (2026-12-12):

- Writers of the default partition wait on `SHARE ROW EXCLUSIVE` up to
  `lock_timeout`; the move does not use `NOWAIT`.
- A parent table in a publication gives a warning, not an error.
