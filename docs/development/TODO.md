# Migration TODO

Updated: 2026-12-12.

## Partition maintenance

Status on 2026-12-12, checked against the code and the maintainer's dated notes
in `memo.txt` (partition entry 2026-12-07, updated 2026-12-12). See the
[partition maintenance guide](../gradle-plugin/partition-maintenance.md).

Done for PostgreSQL 10 and later:

- [x] A separate `PartitionPolicy` describes maintenance intent. The Schema model
  keeps only the current database structure.
- [x] One plan/apply entry point in core, command and Gradle
  (`planPartitionMaintenance`, `applyPartitionMaintenance`). Plans retain the
  resolved identifiers, policy and state fingerprints and the planning time.
- [x] DAY and MONTH units, advance-creation and retention windows, and explicit
  opt-in for expiry operations (`allowedExpiryOperations`, none by default).
- [x] Revalidation before apply, idempotent re-apply, and explicit reporting of
  deferred, unsupported and uncertain outcomes.
- [x] Expiry stage 1, NORMAL DETACH, verified on PostgreSQL 10, 11 and 18.
- [x] Changed child partition bounds in a schema diff are reported as an error
  instead of being dropped.
- [x] Expiry stage 2, DETACH CONCURRENTLY with pending-state detection
  (PostgreSQL 14+), and record-based FINALIZE; documented in the user guide.
- [x] ARCHIVE (`SET SCHEMA`) and DROP (`RESTRICT`) of tables that sqlapp
  detached, from the run records
  ([partition-retirement.md](partition-retirement.md)); verified on PostgreSQL
  11.22, 14.22 and 18.4.
- [x] Foreign tables as partitions: an expired one is reported
  (`EXPIRED_NOT_AUTOMATIC`) and not detached, and a current one is not created
  again; rechecked on PostgreSQL 11.22 and 18.4 (`PostgresForeignPartitionTest`).
- [x] Decided (2026-12-12): partitions are maintained by partition policy. The
  schema diff leaves the partitions of an existing partitioned table out by
  default (`DefaultSchemaEqualsHandler#comparePartitions` compares them), so it
  no longer drops partitions that the maintenance created.
- [x] YugabyteDB YSQL 15 enabled on condition (transactional DDL; table-level
  locks for ARCHIVE and DROP; no CONCURRENTLY or FINALIZE), verified on 2025.2.0.0
  and 2026.1.2.0.
- [x] Moving rows of a new partition out of the default partition
  (`defaultPartition.moveRows` with `maxRows`, and `allowDefaultRowMove` on the
  task), PostgreSQL 11 and later; verified on 11.22, 14.22 and 18.4
  ([partition-default-rows.md](partition-default-rows.md)), and on YugabyteDB
  2025.2.0.0 and 2026.1.2.0 with table-level locks.
- [x] YugabyteDB clusters of several nodes: each node has its own
  `system_identifier`, so the cluster is identified by the `universe_uuid` of
  `yb_servers()`. Plans, applies and run records match through any node;
  verified on three nodes of 2025.2.0.0 and 2026.1.2.0
  (`YugabytePartitionMultiNodeTest`).
- [x] Decided and done (2026-12-12): a partition key is an ordered list of
  columns and expressions. An expression element is a `ReferenceColumn` with
  `expression` (`<column expression="date_trunc('month', created)"/>` in XML);
  PostgreSQL reads it so and creates it from the model in parentheses, checked
  on 10.23 and 18.4 (`PostgresPartitionOfRoundTripTest`). The whole-key
  `Partitioning.expression` (Vertica) is unchanged.
- [x] Done (2026-12-13): `HOUR` and `YEAR` intervals, fiscal years with
  `yearStartMonth`, retention as a number of periods (`hours`/`years` keys),
  `TIME_ZONE_NOT_FIXED` for `HOUR` on `timestamptz` in a zone with future
  offset changes, `MANY_PARTITIONS` (dialect warning, PostgreSQL 1,000;
  `maxPartitions` error), spec `docs/development/partition-intervals.md`.
  Docker `PostgresPartitionIntervalTest` on 10.23, 11.22, 16 and 18.4.
  Incompatible: `PartitionPolicy.retention` is an `Integer` of periods.
- [x] Done (2026-12-13, review fixes): a commit verified after a lost
  connection no longer reports success while later partitions or tables were
  not run (`NOT_APPLIED` naming them, for `CONCURRENTLY` detaches, archiving
  and dropping); a partition key keeps the same expression or column at each
  of its positions (model, XML, CREATE; Docker 18.4).
- [x] Done (2026-12-12): partition maintenance of a RANGE key of one expression
  on PostgreSQL, spec `docs/development/partition-expression-keys.md`:
  `date_trunc('month'|'day', created)` on `timestamp`, the same with
  `created AT TIME ZONE 'Area/Location'` on `timestamptz`, and from 16
  `date_trunc(unit, created, 'Area/Location')` with bounds computed by the
  database. Recognized from the `partexprs` node tree
  (`PostgresPartitionKeyRecognizer`); `KEY_UNIT_MISMATCH`,
  `KEY_TIME_ZONE_MISMATCH`, `BOUND_NOT_ALIGNED`, `KEY_BOUNDS_INVALID`. Docker:
  10.23, 11.22, 15 (3-argument key refused by PostgreSQL), 16 and 18.4
  (`PostgresPartitionExpressionKeyTest`). YugabyteDB reports expression keys as
  unsupported until checked. Also run on Docker (2026-12-13): the 23-hour and
  25-hour days of America/New_York with `AT TIME ZONE` (11.22, 18.4) and the
  3-argument form for days and a month (16, 18.4), `maxRows` exceeded
  (`DEFAULT_ROWS_OVER_LIMIT`, 18.4), and `CONCURRENTLY`, an interrupted
  concurrent detach and its `FINALIZE` (14, 18.4).
- [x] Partition maintenance on MySQL 8.0 and later
  (`docs/development/partition-mysql.md`, approved 2026-12-13). Stage 1, plan
  and creation, done 2026-12-18 and checked in Docker on 8.0, 8.4 and 9
  (`MySqlPartitionMaintenanceTest`). Stage 2, expiry by `EXCHANGE PARTITION`
  with records and recovery, `ARCHIVE` and `DROP`, done 2026-12-18
  (`MySqlPartitionExpiryTest`). Checked on 2026-12-19 in Docker on MySQL 8.4
  (`MySqlPartitionMaintenanceTest`): lost connection during DDL via
  JDBC-boundary fault injection (`VERIFIED_APPLIED`, `VERIFIED_NOT_APPLIED`,
  `NEEDS_REVIEW`) and Group Replication identity (`mysql-group:<group_name>`
  with `approvedPlanFile`).
- [x] Decided (2026-12-12): values read from the same database are parsed
  strictly (partition bounds use `StrictPartitionValueParser`); the general
  date converters stay lenient for data from other systems and migrations
  between databases. Dropping unread trailing text without a word is to be
  warned once converters can report warnings.

Open:

- [ ] Aurora, AlloyDB and EDB stay disabled: none of them is available to check.
  AlloyDB Omni works as PostgreSQL 17 in Docker but cannot be told apart from
  cloud AlloyDB reliably, so it is not enabled either. Enable each in
  `Postgres100#PARTITION_MAINTENANCE_DIALECTS` once checked. CockroachDB has no
  PARTITION OF and is not supported.
- [x] When partition maintenance is extended to Oracle or SQL Server, reuse the
  existing ALTER paths of the dialect instead of duplicating DDL generation:
  `OracleTablePartitionMaintenance` (ADD, DROP, SPLIT and MERGE PARTITION, used
  by `OracleAlterTableFactory`) and `SqlServer2005AlterPartitionFunctionFactory`
  (SPLIT and MERGE RANGE). Checked 2026-12-19: PostgreSQL and MySQL have no such
  path to reuse: `Postgres100CreateTableFactory` writes `PARTITION OF` from the textual bounds
  of the model, while `PostgresPartitionDdlFactory` writes typed bounds with
  their offsets; MySQL generates `ADD PARTITION` only in
  `MySqlPartitionDdlFactory`. They stay separate.
- [x] Partition maintenance on Oracle 18c (12.2+) and later (2026-12-19):
  implemented (`OraclePartitionKeys`, `OraclePartitionInspector`,
  `OraclePartitionDdlFactory`, `OraclePartitionApplySupport`, wired on
  `Oracle18c` and subclasses) reusing `OracleAlterTableFactory` /
  `OracleTablePartitionMaintenance` / `OracleLocalPartitionSplit` for `ADD`,
  `SPLIT` and `DROP PARTITION`, and `CREATE TABLE ... FOR EXCHANGE WITH TABLE` +
  `EXCHANGE PARTITION` + `DROP PARTITION` (tracked by `DATA_OBJECT_ID`) for
  expiry and `DROP TABLE ... PURGE` retirement (`ARCHIVE` is not supported on
  Oracle). Verified in Docker on Oracle 18c XE (18.4.0.0.0,
  `Oracle18cPartitionMaintenanceDockerTest`) and Oracle Free 23ai/26ai
  (`OraclePartitionMaintenanceDockerTest`).
- [x] Partition maintenance on SQL Server 2016 SP1 and later: approved spec
  [partition-sqlserver.md](partition-sqlserver.md) (2026-12-19). Implemented
  and verified in Docker on SQL Server 2017, 2019, 2022 and 2025
  (`SqlServerPartitionMaintenanceDockerTest`), reusing
  `SqlServer2005AlterPartitionFunctionFactory` for `SPLIT` and `MERGE RANGE`.
- [x] Schema diff: generate ATTACH and DETACH for a change of membership only
  (agreed, implemented, reviewed and verified on PostgreSQL 10, 14, 18 and
  YugabyteDB 2025.2 on 2026-12-19; MySQL `UNSUPPORTED` reporting and Oracle
  `EXCHANGE PARTITION` mapping implemented and verified in Docker on MySQL 8.4
  and Oracle 23ai on 2026-12-19). Add `ATTACH_PARTITION`
  and `DETACH_PARTITION` to `SqlType` in sqlapp-core. PostgreSQL and
  YugabyteDB generate them where `PostgresPartitionChanges` now stops: a table
  that becomes a partition (ATTACH, with the textual bound of the model, as
  `PARTITION OF` does) or stops being one (DETACH, sharing
  `PostgresPartitionDdlFactory.detachPartition`). A changed bound stays an
  error (DETACH plus ATTACH scans the rows and locks the default partition),
  at most behind an explicit option. MySQL has no detach and reports
  `UNSUPPORTED` (`MySqlPartitionChanges`); Oracle maps to its `EXCHANGE PARTITION`
  path (`OraclePartitionChanges`). Add DDL risk rules: ATTACH
  (row scan, default partition lock) and DETACH (ACCESS EXCLUSIVE, whether
  CONCURRENTLY can be used).
- [x] SQL Server lint (DDL risk diagnostics `DDL011`, 2026-12-19): warn about
  a partition function shared by several tables (through one or more schemes).
  Also add to a standalone schema lint once one exists.
- Not verified, accepted by the maintainer: TCP failure and failover during
  apply (only JDBC-boundary fault injection was used) and OS clock changes.
  Detailed apply cases ran on PostgreSQL 18.4 only.

## Session quoting policy

Verification: 129 selected tests across 17 modules passed, with no failures,
errors or skips. See the [verification record](sql-splitter-review.md#session-policy-verification-2026-10-25)
for the two execution scopes. The later DB2 follow-up also passed full test-source
compilation and all 257 module tests; the earlier compilation stall did not recur.

- [x] PostgreSQL: provide explicit initial `standardConformingStrings` policy;
  keep the existing modern default (`true`) and reject detectable SET/RESET,
  DISCARD ALL and relevant or indeterminate set_config calls with actionable
  configuration guidance.
- [x] MySQL / MariaDB: provide explicit initial `noBackslashEscapes` and
  `ansiQuotes` flags; reject sql_mode assignments, including executable comments,
  instead of guessing expression results or session state.
- [x] Keep settings fixed for each parse and retain the same policy when a
  splitter is reused. Shared callbacks contain no database-specific setting rules.

No open implementation items remain from this splitter review. Offline splitting
is not a SQL execution engine: it does not reconstruct transaction state or infer
session effects hidden in routines or dynamic SQL. Callers must supply the actual
initial quoting policy for each fixed-mode segment. The command/GUI preview uses
the documented defaults; advanced initial policies are available on the dialect
splitters. See the [policy and examples](sql-splitter-review.md#fixed-session-quoting-policy).

Full suites for all 17 reviewed modules passed: 5,245 tests including the previous
DB2 run, with zero failures, errors or skips. See the
[full-suite verification record](sql-splitter-review.md#full-module-suite-verification-2026-10-26).
External database verification remains unexecuted and requires explicit
authorization for its target and behavior.

## Completed SQL splitter work

Final follow-up verification: 122 selected tests across 17 modules passed, with
no failures, errors or skips. See the
[verification record](sql-splitter-review.md#additional-dialect-verification-2026-10-25)
for exact scopes, intermediate failures and remaining limits.

- [x] Protect inline comments and double-quoted tokens in the shared tokenizer.
- [x] SQL Server / Sybase: ignore GO inside strings, quoted identifiers and nested
  comments; preserve GO repetitions and reset state when a splitter is reused.
- [x] MySQL / MariaDB: protect backtick identifiers and default-mode escaped
  strings and DELIMITER directives.
- [x] HSQLDB: protect quoted identifiers and inline comments through the shared
  tokenizer.
- [x] Oracle: protect q/Q and nq/NQ alternative quotes, including slash lines
  inside anonymous-block literals, and report missing closing delimiters.
- [x] H2: protect dollar-quoted literals in ordinary SQL and ALIAS bodies.
- [x] SAP HANA: keep anonymous DO blocks together, including parameters, nested
  BEGIN, IF, WHILE, FOR and CASE constructs, quotes and comments. Reject missing
  block ends.


- [x] Fix the shared tokenizer consuming the first character after a delimiter
  when SQL statements are adjacent, including multi-character delimiters.
- [x] Add adjacent-statement regression tests in core, MySQL, DB2, Firebird and H2.
- [x] Review other dialect boundary strategies and run the selected splitter,
  PostgreSQL resolver, command inspection and Swing preview tests: 54 passed
  in the initial verification.
- [x] Update the Swing README and record compatibility boundaries, verification
  commands and remaining limitations in the [review record](sql-splitter-review.md).

## PostgreSQL anonymous DO block splitting

- [x] Fix anonymous `DO` blocks in the shared PostgreSQL SQL splitter.

Reproduction, currently checked by
[`MigrationSqlInspectionTest`](../../sqlapp-command/src/test/java/com/sqlapp/data/db/command/migration/schema/MigrationSqlInspectionTest.java):

```sql
DO $$ BEGIN PERFORM 1; PERFORM 2; END $$;
SELECT 3;
```

The fixed splitter returns two SQL parts: one
complete `DO` block followed by `SELECT 3`. This affects the offline editor's
boundary preview and any command/planning path using the same dialect splitter.
The preview currently exposes that output; it is not validation or execution approval.

Implementation location:
[`PostgresSqlSplitter`](../../sqlapp-core-postgres/src/main/java/com/sqlapp/data/db/dialect/postgres/util/PostgresSqlSplitter.java).
The shared dialect implementation now recognizes quoted tokens, including dollar
quotes, rather than special-casing CREATE FUNCTION. See the
[splitter review](sql-splitter-review.md) for version boundaries and other dialects.

Regression coverage:

- `$$` and tagged `$body$` bodies, optional language clauses and neighboring SQL.
- Internal semicolons, nested blocks, quoted strings and comments.
- Dollar-like text inside ordinary strings/comments, and missing closing tags.
- Existing `CREATE FUNCTION` behavior and supported older dialect resolution.
- The command inspection test asserts the corrected boundary count; the obsolete
  Swing README limitation has been removed.
- Parser-only regression tests remain separate from tests requiring a real database.

Initial verification: all 54 selected parser, resolver, command and preview tests passed.
See the [review record](sql-splitter-review.md#initial-verification-2026-10-25) for commands
and unexecuted scopes. No external database was used.

## Access complex columns

- [ ] Expand Access complex columns (attachment, multi-value, version history)
  into child tables. Blocked on Microsoft Access sample files to verify rename
  behavior. See [Access complex columns](access-complex-columns.md).

## sqlapp-jdbc

Status on 2026-12-19: stages 1 to 5 of [sqlapp-jdbc-spec.md](sqlapp-jdbc-spec.md)
are implemented and verified on H2, HSQLDB, SQLite, DuckDB, PostgreSQL 17,
MySQL 8.4, MariaDB 11.8, CockroachDB 25.4, YugabyteDB, Oracle 23ai,
SQL Server 2022, Db2 11.5, Firebird 5.0, Informix 14.10 and SAP HANA 2.0.

Open:

- [ ] Verify and enable `getNativeUpsertStrategy()` / `getCountSqlSyntax()` for
  remaining MERGE-capable dialects (Sybase / SAP ASE, Vertica, Spanner,
  Databricks, Db2 for i / z/OS).
- [ ] Verify streaming retrieval modes and measure large-result memory usage on
  newly added databases beyond the initial four server dialects.
- [ ] Evaluate automatic `count()` support for CTEs (`WITH ...`) and returning
  generated values from `merge()` where dialects support it.
- [ ] Deferred features from the specification: optimistic locking, Schema-to-Java
  entity generation, and arbitrary multi-parent object graphs.
