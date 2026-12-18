# sqlapp Transform specification

[Development index](README.md) · [Existing model guide](../gradle-plugin/migration-models.md)

Status: deliveries 1a and 1b implemented on 2026-12-12; delivery 2 and its YAML, pipeline and Gradle form implemented on 2026-12-13 for PostgreSQL; delivery 3 proposed.
The feature name is agreed. Requirements describe target behavior, not a claim of implementation.
Only the approved 1a scope and its applicable shared requirements and acceptance
criteria gate the current implementation; proposed deliveries do not.
The first delivery extends existing models to PostgreSQL. Later deliveries are
explicitly separate. This document takes precedence over older design notes
for this specification; current executable behavior remains defined by the code.

## Purpose

sqlapp Transform is the declarative data transformation feature of sqlapp.
Users express transformations as SELECT-defined models, and the shared engine
resolves dependencies, validates outputs, executes builds and exposes results.
It supports migration, integration and modernization without requiring a
different transformation program for each job.

Transform is the middle stage of **Staged Migration**, sqlapp's flow for moving
data from an existing schema to a new one through a work schema: Load copies the
source into the work schema, Transform builds and tests the new schema there, and
Publish loads the result into the target (RunMigrationPipelineCommand runs all
three). User-facing introductions call the overall capability **Schema
Modernization with Staged Migration**; specifications and technical text use
Staged Migration for the flow and Transform for this stage. Transform can also
run on its own.

The common path is one model configuration and one engine DataSource. Loading
inputs and publishing outputs are optional surrounding workflows. Hierarchical
loading, provenance and reconciliation are extensions, not mandatory settings.

## Existing assets and compatibility

| Asset | Reuse and boundary |
|---|---|
| MigrationModel and MigrationModelPlan | SELECT definitions, explicit references, dependency order and fingerprints |
| MigrationModelRunner | Unit tests, builds, data tests and engine-specific transaction semantics |
| MigrationModelExecutor SPI | Dialect-owned materialization; existing DuckDB and ClickHouse providers |
| TransferDatabaseCommand | Input transfer and output publication, contracts and verification |
| RunMigrationPipelineCommand | LOAD, MODELS, DATA_TESTS and PUBLISH, reports and reviewed restart |
| BulkMigrationVerifier / BulkMigrationUnorderedVerifier | Ordered chunk comparison and duplicate-preserving unordered comparison |
| JdbcTreeDataSession / JdbcTreeDataCopySession | Hierarchical transformation, generated-key propagation and row expansion |

sqlapp Transform is a feature name, not a requirement to rename existing APIs.
Before 1.0, prefer correct design and naming over compatibility, following the
[agreed principles](design-principles.md#compatibility-before-10). Update affected
callers together and report incompatible changes. Compatibility overloads, aliases
and deprecated parallel paths are not required. Reuse executeMigrationModels and
runMigrationPipeline where appropriate. No dbt/Jinja/project compatibility is promised.

## Model contract

Existing model configuration is the starting point. Models choose a schema, SELECT query or
SQL file, materialization, optional parameters, declared columns and primary key.
Dependencies come from existing explicit model/source reference syntax. Missing,
ambiguous, duplicate and cyclic references fail before mutation. Undeclared
references retain the existing warning/strict-reference behavior.

```yaml
sources:
  - name: legacy_orders
    table: legacy.orders
models:
  - name: customer_totals
    schema: modern
    materialized: table
    columns:
      - {name: customer_id, type: INT}
      - {name: total, type: "DECIMAL(12,2)"}
    primaryKey: [customer_id]
    query: |
      SELECT customer_id, CAST(SUM(amount) AS DECIMAL(12,2)) AS total
      FROM /*$source*/legacy_orders
      GROUP BY customer_id
```

This illustrates the existing configuration shape; PostgreSQL execution is a
delivery requirement. Model SQL uses the selected database's syntax. Portability
of the configuration does not imply portability of arbitrary SELECT SQL.
The explicit cast above is user-authored conversion, not a lossless guarantee
about the values before that expression.

The Schema model is canonical. PostgreSQL SQL generation uses existing factories
where possible; unavoidable vendor SQL stays in the PostgreSQL module. There
must not be a parallel table/type model solely for this feature.

## Delivery 1: PostgreSQL executor

Delivery 1 is deliberately split into 1a and 1b. The objective of 1a is a thin
PostgreSQL implementation of existing model execution, not a new recovery platform.
The earlier external-journal requirements are superseded by this scope.

Status: deliveries 1a and 1b implemented on 2026-12-12.

### Entry points and capability boundary

Reuse the model plan, Runner, tests, executor SPI and PostgreSQL Dialect. SQL and
catalog queries stay in the dialect; the command and Gradle task expose ordinary
configuration and detailed results. Shared lifecycle changes are allowed when
needed for transactions and locks, but do not duplicate orchestration in the adapter.

The Transform model executor requires PostgreSQL 10 or later, so every supported
Transform server has a transaction-status lookup function. This is a feature-level
minimum, not removal of older PostgreSQL Dialects or metadata/SQL support. The
current provider still resolves PostgreSQL 9.5+; implementation must update its
feature gate, tests and compatibility matrix together and reject older engines
before model mutation. This specification does not claim that change is implemented.
Direct file sources are not part of this adapter: load them into database tables
first. Unsupported capabilities fail with an actionable explanation.

### Materialization

These are the delivery 1a materialization requirements.

| Mode | Required behavior |
|---|---|
| VIEW | Create a persistent view; use compatible in-place replacement for an existing managed view |
| TABLE | Evaluate the complete query once; create an absent output or replace data in the existing compatible table |
| INCREMENTAL | Create initially; otherwise insert/update by declared PK, preserving other rows |
| Full refresh | Evaluate an incremental model's complete query and replace data; do not imply a schema migration |

All persistent outputs are model-owned and carry a versioned management marker
written at creation with stable model identity only, not run/attempt IDs. Create
the relation and marker atomically. Return run/attempt and transaction IDs as
execution evidence; do not update relation comments for each data replacement
or incremental run. Refuse unrelated or unmarked existing outputs rather than
adopt them implicitly; do not overwrite unrelated comments. No external registry
is needed. Existing marked outputs remain subject to schema and safety validation.

Distinguish bootstrap/schema privileges from routine data privileges. Creating
outputs/markers and replacing VIEW definitions require ownership or equivalent
DDL authority. Reusing an existing compatible managed TABLE needs only the
privileges for actual source/stage access and its data operation (TRUNCATE/INSERT,
DELETE/INSERT, or incremental upsert as selected); do not require ownership or
issue COMMENT ON solely for attempt tracking. The incremental lineage fingerprint
is separate metadata: do not rewrite it when unchanged. If fullRefresh changes
that fingerprint, preflight must require authority to update its metadata and
explain the extra privilege before output mutation; routine data grants alone do
not authorize metadata changes. See [PostgreSQL COMMENT](https://www.postgresql.org/docs/current/sql-comment.html).

For an existing table, compare the proposed complete column/PK contract with its
actual Schema metadata. Include order, names, native type semantics, length,
precision/scale, nullability and PK; undeclared outputs use the staged result's
inferred schema and the existing model semantics. If structurally compatible,
keep the relation itself and replace rows. Preserve ordinary indexes, grants,
comments and dependent views. Extra uniqueness/check constraints remain effective;
constraint failures roll back rather than silently remove a constraint.

In 1a, refuse incoming foreign keys on written table outputs, including self-FKs,
regardless of DELETE/TRUNCATE choice or referential action. Never disable FK
checks, cascade deletion or expand the operation to referencing tables. Also
reject unsupported write-altering triggers, row policies, inheritance, partitions
and generated/identity behavior rather than guess their semantics. This is an
explicit initial capability boundary, not a requirement to support every existing
business table. Ordinary indexes and grants alone are not rejection reasons.

Schema changes, incompatible VIEW replacement and TABLE/VIEW kind changes fail
before selected outputs change, with an explanation that 1a does not migrate
structure. Do not drop/recreate outputs automatically, even with fullRefresh.
Those paths belong to 1b. This removes the need to detach dependent views in 1a.
Selected TABLE/VIEW/INCREMENTAL nodes still run in the plan's mixed dependency order.

### Data replacement policy

Use TRUNCATE followed by INSERT as the default for existing compatible TABLE and
full-refresh outputs. Provide one optional rebuild setting to choose DELETE
followed by INSERT when continued reader access is preferred. Use explicit column
lists and the validated TEMP rows. The setting concerns full replacement only,
not incremental upsert. Its public property name is to be finalized in implementation;
do not invent an executable YAML option in this specification.

| Choice | Behavior and trade-off |
|---|---|
| TRUNCATE (default) | Fast space reclamation; ACCESS EXCLUSIVE blocks other access, including reads through dependent views, from acquisition until the whole model run commits/rolls back, including downstream models and data tests; use RESTRICT and CONTINUE IDENTITY |
| DELETE (optional) | More row/WAL work and dead tuples; ordinary snapshot readers can keep seeing old committed rows; subsequent vacuum may be needed |

Never use CASCADE or silently switch methods on failure. State lock/time limits
and report the chosen method. TRUNCATE is transactional but is not MVCC-safe for
older snapshots; it is not merely a faster DELETE. DELETE does not guarantee
freedom from all blocking, and other DDL/metadata operations may still need locks.
A missing TRUNCATE privilege produces an actionable error, not an implicit fallback.
See [PostgreSQL TRUNCATE](https://www.postgresql.org/docs/current/sql-truncate.html).

A long-running reader can delay TRUNCATE's lock acquisition; later conflicting
readers can queue behind the waiting request. This can interrupt new reads before
TRUNCATE itself starts. Apply a transaction-local lock_timeout of 3 seconds by
default, matching the existing partition apply lock-wait default. Allow a positive
finite duration override and report the effective value. Set it before operations
that can wait for locks; do not change session/global defaults or implicitly retry
after timeout. A timeout fails the run and requires rollback. lock_timeout bounds
each lock wait, not the run duration or how long an acquired lock is held; it does
not cap the reader outage after acquisition. See [PostgreSQL lock_timeout](https://www.postgresql.org/docs/current/runtime-config-client.html#GUC-LOCK-TIMEOUT).

### Staging and validation

Freeze each materialized SELECT once into a private TEMP stage. Validate and
publish the same rows on the same physical connection, with transactional cleanup.
Do not execute VIEW queries merely to stage them. Existing explicit references,
fixture unit tests, data tests, strict-reference mode and modified-model selection
remain the basis for execution. The Schema model is canonical.

Declared columns describe the complete output. Check missing/extra columns,
NULL, duplicate PKs, overflow, character/byte length as applicable, precision and
scale, and value-changing implicit conversion before modifying the output.
Preserve existing lossless declared-contract checks; intentional conversions belong
in model SQL. Reuse existing factories and keep unavoidable vendor SQL local.

Incremental execution supports composite PKs, additions, updates and empty deltas.
Rows and lineage fingerprints commit together. Missing/changed lineage requires
an explicit fullRefresh; deletion propagation and schema migration are not implied.

### Transactions and concurrency

The Runner owns one transaction for selected models, newly created ownership markers,
lineage and error-level data tests. The Executor does not commit. A build/test
failure requires rollback; report confirmed rollback only when it is confirmed.
Warning tests do not block commit; a failed test query does. Sequence consumption
and external function effects are outside rollback guarantees. The committing
Runner is not a nested transaction API for caller-owned work.

Use PostgreSQL transaction-scoped advisory locks, following the existing partition
apply pattern. Resolve output schemas/names before deriving deterministic lock
keys; use a Transform namespace and one consistent key order for multiple outputs.
Acquire all required locks before output mutation and recheck relevant metadata
under them. Existing validateModels remains read-only; lock acquisition and
mutation occur inside the owner transaction. Lock failure rejects the run before
output writes; timeout/retry behavior must be explicit. Hash collisions may cause
conservative contention, never unsafe admission. Do not base keys on relation OIDs
that can change on recreation, connection URLs or the default schema string.

The same database coordinates aliases and different machines through these locks;
no external journal directory or DB-scope ID is required. All Transform writers
must follow the same lock convention. Advisory locks do not prevent ordinary
application writes or guarantee a consistent source snapshot. Document caller
coordination and isolation assumptions. LOAD/MODELS/PUBLISH remain separate
transactions, and locks for MODELS end with its transaction. Existing transfer
safety/recovery rules remain in effect for LOAD and PUBLISH.
See [PostgreSQL advisory locks](https://www.postgresql.org/docs/current/explicit-locking.html#ADVISORY-LOCKS).

### Results, errors and restart

In 1a, reuse model results and add the run/attempt ID, server version, replacement
method and top-level transaction ID/type when available. Capture the transaction
ID on the executing connection before COMMIT, and make the attempt/ID available
through diagnostics or a callback before attempting COMMIT, as well as on returned
results/exceptions. Do not use a subtransaction/savepoint ID or truncate a 64-bit
ID. Unit-test-only or preflight failures need no invented write-transaction ID.
No durable external journal or automatic crash recovery is promised.

| Server | Capture top-level ID | Manual status lookup on a new connection to the same primary/database |
|---|---|---|
| PostgreSQL 13+ | pg_current_xact_id(), retain xid8 losslessly | pg_xact_status(xid8) |
| PostgreSQL 10-12 | txid_current(), retain the full bigint | txid_status(bigint) |

Document committed, aborted and in progress as committed, rolled back and still
unresolved respectively. NULL means status no longer available; connection,
permission and query failures mean lookup unavailable, never aborted. Check the
original primary/database; a transaction ID alone does not identify its server.
Do not require track_commit_timestamp. These functions are documented in
[PostgreSQL 13](https://www.postgresql.org/docs/13/functions-info.html) and
[PostgreSQL 10](https://www.postgresql.org/docs/10/functions-info.html).

For example, replace the example ID with the captured top-level ID and execute
the appropriate query on a new connection to the original primary/database:

```sql
-- PostgreSQL 13+
SELECT pg_xact_status('123456789'::xid8);
-- PostgreSQL 10-12
SELECT txid_status(123456789::bigint);
```

A lost COMMIT acknowledgement or failed rollback returns structured uncertain
outcome evidence and must not automatically retry, advance successful definition
state, or start PUBLISH. In 1a the operator retains the attempt/transaction ID and
uses the documented lookup procedure. If the process died before diagnostics
were retained, or status is unavailable, require inspection; a stable management
marker identifies the model, not the execution outcome. A committed transaction does not prove
outputs were not subsequently changed. Report/state-file errors after confirmed
commit do not turn the data commit into a rollback. Keep driver data values out
of errors. None of this requires a journal-based admission or resolution service.

### Delivery 1b: structural rebuild and recovery integration

Status: implemented on 2026-12-12 for PostgreSQL; scope narrowed to two items on 2026-12-12.

1b adds exactly two capabilities: structural rebuild and restart after an uncertain
commit. Other findings are deferred or unsupported, as listed at the end of this section.

#### Structural rebuild

A TABLE whose columns or primary key change, a TABLE/VIEW kind change and an
incompatible VIEW replacement are rebuilt by dropping and recreating the relation
inside the model transaction, only when the user sets an explicit rebuild option.
Without the option, the 1a rejection remains.

- Plan every catalog change before the first change. Every relation that depends
  on a rebuilt output must be a selected, sqlapp-managed VIEW of the same run; any
  other dependency is rejected. Never use CASCADE and never widen a partial selection.
- Detach only the affected dependent views, in reverse order of the existing
  dependencies. Then build every selected model in the new plan order, mixing TABLE
  and VIEW nodes, so that `TABLE -> VIEW -> TABLE` works. Do not recreate the
  detached views together at the end.
- Dropping a table loses its indexes, grants, non-marker comments and other
  attached objects that sqlapp does not recreate. The pre-run review report lists
  each of them, and the explicit option allows their loss. Use the existing review
  and fingerprint path; do not add a new approval system.
- Markers, lineage and rows commit or roll back with the rest of the run.

Implementation: the option is `rebuildStructure` in
`MigrationModelExecutionSettings`, `executeMigrationModels` and
`runMigrationPipeline`. The pipeline adds it to the configuration fingerprint,
and its review lists the known rebuilds when the engine data source is given.
`MigrationModelExecutor.reviewModels` returns one line per rebuild known from the
catalog (kind change, declared structure change) with the views it recreates and
what it loses; `beginRun` plans each of them again under the output locks and
refuses before the first change. An incompatible VIEW replacement and a changed
result of a TABLE without declared columns are found when the model is built;
they are planned and checked at that point, before their first change, and any
refusal rolls the run back. `buildNote` adds the actual rebuild and losses to the
model result. Only `PostgresMigrationModelExecutor` itself enables the option;
products built on it reject it until verified.

#### Restart after an uncertain commit

When the MODELS step ends with an uncertain commit, its model result stores
structured evidence: run and attempt IDs, the top-level transaction ID and type,
the server version, and the fact that the commit was attempted after every model
was built and every required data test passed. A transaction ID alone is not enough.

Resuming such a run keeps the existing checks (latest run, same definitions, same
engine) and then looks up the transaction on a new connection with the
version-specific status function.

| Status | Action |
|---|---|
| committed | Carry over MODELS and DATA_TESTS, as for a succeeded step |
| aborted | Build MODELS again |
| in progress, NULL or lookup failure | Refuse to resume and show the manual procedure |

`committed` proves that the earlier transaction committed, not what the outputs
contain now. Like any carried-over successful step, the carry-over assumes no
external change and does not detect one.

Implementation: the pipeline writes `models-uncertain-commit.json` next to the
model result only when the commit was sent after a complete build with passing
required data tests (`MigrationModelRunner.CommitAttempt` carries the model
results and data test summary). `MigrationModelExecutor.transactionStatus` runs
the bound status query; PostgreSQL uses `pg_xact_status(xid8)` on 13 or later and
`txid_status(bigint)` on 10 to 12.

The pipeline may pass run, attempt and phase information to its internal command
for result correlation only. Keep a confirmed MODELS commit distinct from a PUBLISH
failure and from the overall run status. A failed report write does not imply rollback.

#### Deferred and unsupported

Deferred: keeping user-created indexes and grants across a structural rebuild;
checking the metadata-update privilege for fullRefresh during preflight (it needs
an executor SPI change, and the run rolls back meanwhile); unifying run records.

Unsupported: CASCADE or implicit inclusion of external dependents; classifying
commit failures by SQLSTATE, which the status lookup replaces; structural rebuild
on other dialects, which follows their own work.

### Execution records {#durable-execution-journal-and-api-boundary}

The former mandatory external journal, shared-directory admission, database-scope
IDs, nested journal contexts and audited resolution service are removed from 1a.
Reports may be saved for diagnostics, but files are not the safety authority.
Review common responsibilities across STAGED_REPLACE, partition run recording
and Transform before adding reusable core abstractions; do not build a third
recovery platform. Completing a unified run-record system is not a prerequisite
for PostgreSQL support. Do not weaken the existing tools' recovery guarantees.

## Delivery 2: hierarchical transformations

Status: Java composition path and YAML, pipeline and Gradle form implemented on
2026-12-13 for PostgreSQL.

Integrate JdbcTreeDataSession as a database-independent execution step alongside
SQL models. It consumes declared model/source inputs and writes declared target
tables. Reuse existing hierarchy resolution, generated-key propagation, batching,
normalization and copy behavior; do not recreate them inside the Postgres executor.

Use a Java composition path first. Design a concise declarative form only after
the required inputs and transaction behavior are verified. Do not introduce a
speculative YAML node type in delivery 1.

The shared plan must know read/write sets, reject ambiguous writers and cycles,
and prevent downstream SQL from running before tree output is ready. For atomic
composition, one outer coordinator owns the connection transaction and final
commit/rollback. Both model execution and TreeDataSession need an explicit
borrowed-transaction path that flushes writes and returns provisional results
without committing, rolling back the outer transaction, closing the connection
or changing its auto-commit/isolation settings. Failure propagates to the owner,
which must roll back the atomic run. Disabling periodic commits is insufficient:
the tree session's final commit and the model Runner's final commit must also be
suppressed in this path. Keep a clear standalone committing path; before 1.0,
update affected callers together rather than require compatibility overloads.
Do not expose borrowed-mode results as committed before the owner confirms the
outcome. If either component lacks this contract, reject atomic composition.
Checkpointed partial-commit mode is advanced and must expose durable progress;
it cannot claim whole-run rollback. TEMP inputs cannot survive a new connection
or a restart. Use persistent staging when those properties are required.

### Delivery 2 design (proposal, 2026-12-13)

Status: reviewed and implemented on 2026-12-13 for PostgreSQL.

Scope: a Java composition path that runs JdbcTreeDataSession steps and SQL
models in one transaction. No YAML node, Gradle property or pipeline step is
added in delivery 2.

**Coordinator.** `MigrationModelRunner` stays the only owner of the
connection's transaction. A run takes a mixed plan of SQL models and tree steps,
builds them in dependency order, runs the data tests and commits once. It
already owns auto-commit, the final commit or rollback, the commit evidence and
the uncertain-commit handling of 1b; tree steps reuse all of it. No second
coordinator is added.

**Borrowed transaction in JdbcTreeDataSession.** A new entry point, for example
`executeInTransaction(work)`, runs the work on a transaction the caller owns:

- It requires auto-commit off and never commits, rolls back, closes the
  connection or changes auto-commit or isolation.
- It flushes every pending batch before it returns, so later SQL sees the rows.
- It rejects periodic commits (`setCommitEveryRootBatches`), restart modes
  other than `none()` and checkpoints before any SQL runs, instead of silently
  ignoring them.
- Its result reports the remaining transaction as `PENDING`, a new
  `TransactionOutcome` value. On failure it releases session resources and
  rethrows with the same evidence; the owner rolls back. The Runner reports a
  step as committed or rolled back only after its own outcome is known.
- The standalone `execute(work)` keeps its committing behavior.
  `JdbcTreeDataCopySession` gets no borrowed path in delivery 2.

**Step declaration.** A tree step is a plan node with:

- a unique name, sharing the namespace of models and sources;
- `reads`: the models and sources it reads, by name. Inside the work, a context
  resolves each name to the executor's relation, as `/*$ref*/` does for SQL;
- `writes`: the tables it writes, as schema-qualified table names. The tables
  must already exist; a step does not create or alter schema objects;
- `replacement`: required, with no default, because the written tables already
  exist and declaring them must not by itself allow deleting their rows.
  `REPLACE` deletes every row of every written table in the run transaction
  before the work, children first by foreign key. It replaces the whole content
  so that rows do not accumulate across runs; it does not make generated values
  (identity, sequence, UUID or time values) the same on a rerun. `APPEND` keeps
  existing rows, and the work's table operation modes (insert, upsert and so on)
  decide what happens;
- `version`: a string that the caller changes when the Java logic changes. It
  stands in for the SQL text in fingerprints, lineage and `modifiedOnly`,
  because sqlapp cannot fingerprint Java code;
- the work, which receives a `JdbcTreeDataSession` on the run connection.

**Plan rules.** The plan resolves read and write sets before any change:

- A model or step that reads a source whose table is a step's written table
  depends on that step. A step that reads a model or source depends on it.
- Rejected before any change: a table written by two steps; a step writing a
  model output or a table that a selected model writes; a step writing a source
  table that the plan also reads without depending on that step; cycles across
  models and steps.
- With `REPLACE`, the delete must not reach outside the written tables. The plan
  rejects, before any change: a foreign key from a table outside `writes` that
  references a written table (whatever its ON DELETE action); a trigger on a
  written table, other than internal constraint triggers, because it can change
  undeclared tables; a rule on a written table; and a foreign key cycle among the
  written tables, which delivery 2 does not support.
- `modifiedOnly` and partial selection treat steps like models: a selected
  step's downstream models and steps are selected too, and a step is never
  selected implicitly upstream.

**Engines.** Only an executor that supports transactions accepts tree steps.
On PostgreSQL, `beginRun` takes the transaction advisory locks for the union of
the model outputs and the tables written by steps, with the same key rule
(resolved schema and relation name) and in the same sorted order, before any
change. A step never takes a lock later, so two runs cannot lock in opposite
orders. Each step runs inside a savepoint, like a model. Other engines that report
transaction support are enabled only after a test on that engine; YugabyteDB,
CockroachDB, Aurora PostgreSQL, AlloyDB, HSQLDB, H2, ClickHouse and the MySQL
family reject tree steps until then.

**Results.** Each step adds a result to the run with its status, elapsed time
and the tree execution evidence (operations, root batches, affected counts),
without row values. A failure is redacted like a model failure.

**Implementation.** `MigrationTreeStep` and `MigrationTransformPlan` (core) hold
the steps and the mixed order;
`MigrationModelRunner.run(connection, MigrationTransformPlan, ...)` builds the
nodes; the executor SPI gained
`beginRun(..., steps, ...)` and `buildTreeStep`, which only
`PostgresMigrationModelExecutor` itself implements. Beyond the review items,
`REPLACE` also refuses row security and inheritance children on the written
tables, since a delete would then not empty them, and the plan rejects an
incremental model downstream of a step, because its lineage cannot cover the
Java logic. Partial selection is `MigrationTransformPlan.selectWithDownstream`;
`modifiedOnly` and the state file belong to the YAML commands and do not apply
to the Java path yet.

**Deferred.** Data tests on step output tables, a declarative YAML form,
pipeline and Gradle integration (proposed in
[the next section](#tree-steps-yaml-pipeline-and-gradle)), borrowed copy
sessions, and checkpointed partial-commit mode.

### YAML, pipeline and Gradle form (proposal, 2026-12-13) {#tree-steps-yaml-pipeline-and-gradle}

Status: reviewed and implemented on 2026-12-13 for PostgreSQL.

**Implementation.** `MigrationStepClasses` (command) loads and digests the step
class path; `MigrationModelConfigurationResolver` returns the transform plan with
the steps; `MigrationTransformPlan.nodeManifest()` and `modifiedAndDownstream`
cover steps; the executor SPI gained `supportsTreeSteps()`, which the pipeline
checks before LOAD. A plan without steps keeps the model plan's fingerprint, so
existing approvals and state files stay valid. The guide is
[Tree steps in YAML](../gradle-plugin/migration-models.md#tree-steps-in-yaml).

Scope: tree steps become usable from the model YAML, from `executeMigrationModels`
and from `runMigrationPipeline`, and they can have data tests. The business logic stays
Java: the YAML only names it and declares what it reads and writes. Tree steps
stay PostgreSQL only, as in delivery 2.

**YAML form.** A new top-level `steps` list sits beside `models` and `sources`:

```yaml
sources:
  - name: lines
    table: mart.order_lines        # written by the step, read by summary
steps:
  - name: explode
    class: com.example.migration.ExplodeOrders
    version: "3"
    reads: [input]
    writes: [mart.orders, mart.order_lines]
    replacement: replace
    parameters:
      minimumTotal: 100
    dataTests:
      - table: mart.order_lines
        notNull: [order_id, amount]
      - table: mart.order_lines
        relationships: { column: order_id, to: mart.orders, field: id }
models:
  - name: input
    query: SELECT id, value FROM raw.orders
  - name: summary
    materialized: table
    query: SELECT sum(amount) AS amount FROM /*$source('lines')*/x
```

- `class` names a class that implements `MigrationTreeStep.Work` and has a
  public no-argument constructor. A run creates one instance per step.
- `version`, `writes` and `replacement` are required, as in Java, with no
  default. `replacement` is `replace` or `append`.
- `writes` entries must be schema-qualified (`schema.table`). The tables already
  exist, so the connection's default schema is not a safe guess.
- `reads` names models and sources, as in Java. A model or step that reads a
  source whose table a step writes runs after that step.
- `parameters` is optional. The work receives the values through a new
  `context.parameters()`, and they are part of the fingerprint.

**Tables.** A YAML step does not declare columns. The Runner reads the written
tables from the engine with sqlapp's metadata reader, after `beginRun` has
taken the locks, so the checks, the metadata and the writes see the same
tables. The engine's foreign keys define the tree. The work gets the tables
through a new `context.table("mart.orders")`, which accepts only names in
`writes`. In the Java API, `MigrationTreeStep.tables` becomes optional. When it
is empty, the tables are read in the same way. The tables must still exist
before the run: a step does not create or alter schema objects.

**Data tests.** A step's `dataTests` use the rules of model data tests
(`notNull`, `unique`, `acceptedValues`, `relationships`, `expression`,
`rowCount`, `sql`) and the same `severity`.

- `table` names one of the step's `writes`. It is required when the step writes
  more than one table.
- `relationships.to` may name a model, a source, or a table that the same step
  writes.
- The tests run with the model data tests, before the commit. A failing `error`
  test rolls the whole run back, including the step's rows.

Unit tests of steps are deferred. Test the Java logic with the project's own
JUnit tests.

**Class path.** `executeMigrationModels` and `runMigrationPipeline` get a
`stepClasspath` property: a `ConfigurableFileCollection` in Gradle and a
`List<File>` on the command. In Gradle it usually holds the output of a source
set with the project's step sources, so Gradle compiles them before the run.
The Gradle tasks pass only the entries that exist, because a source set output
also lists directories that are created only when they have content; the
command rejects an entry that does not exist.

- The classes are loaded by a child class loader whose parent is sqlapp's own,
  so the work and sqlapp share the sqlapp types.
- An entry that contains sqlapp classes (`com/sqlapp/`) is rejected, because a
  second copy of the API could not be used safely.
- Each class is loaded without initialization (`Class.forName(name, false,
  loader)`) and checked before any connection, also in pipeline review mode:
  it implements `Work`, is not abstract, and has a public no-argument
  constructor. Review never runs static initializers or constructors. The
  instance is created only when a run builds the step.
- The loader is closed after the run.

A step class that is not found, or a `steps` list without `stepClasspath`
while the class is not on sqlapp's own class path, fails with the step name and
the class name.

**Fingerprint, state and `modifiedOnly`.** A step's definition fingerprint
covers its name, class, version, reads, writes, replacement, parameters and
data tests. It also covers a digest of the step class path: SHA-256 over each
entry, in order, with each file's relative path and bytes.

- sqlapp cannot tell which class a change affects, so any change of the class
  path marks every step as modified. This is conservative within the step
  class path.
- Only `stepClasspath` is digested. A work class on sqlapp's own class path,
  and libraries there that the work uses, are not: when that logic changes,
  change `version`. Otherwise `modifiedOnly` and a pipeline resume treat the
  step as unchanged.
- `version` stays required, so the state file and the report say which logic
  ran. Changing only `version` also marks the step as modified.
- The state file (`stateFile`) records steps as nodes. `modifiedOnly` selects
  modified steps and models and everything downstream of them, as
  `MigrationTransformPlan.selectWithDownstream` does.
- A selected `append` step appends again. `modifiedOnly` logs a warning for each
  selected `append` step.
- The existing switches keep their meaning for steps: `testOnly` runs no step,
  every data test runs also with `modifiedOnly`, and `dataTestsEnabled = false`
  also turns off step data tests.

Keep the step class path to the project's own classes and the libraries the
work needs; a large class path makes the digest slow to compute.

**Command and report.** Each step is logged like a model, for example:

```text
Migration step explode [REPLACE] SUCCESS 120ms tree step REPLACE: 4 operations, 2 root batches
```

Failures are redacted like model failures. Engines other than PostgreSQL reject
a configuration with steps before any change, as in delivery 2.

**Pipeline.** The pipeline fingerprint covers the steps, their data tests and the
class path digest, so a change needs a new approval. Each step checks again that
its definition is still the approved one.

- With steps, the pipeline checks that the engine accepts them before LOAD, so
  a run does not load and then stop at MODELS.
- MODELS builds the steps with the models in one transaction. DATA_TESTS
  reports the step data tests with the model data tests.
- A lost commit acknowledgement is resolved as in 1b. The uncertain-commit file
  lists steps as nodes; a committed run is carried over, an aborted one runs
  again.
- A resume carries MODELS over only when the step definitions and the class
  path digest are unchanged.
- PUBLISH can copy step tables. List them in the publish job's `tables`. The
  contract mapping of the run covers only models with declared columns. A step
  table has the columns that its engine table has.

**Deferred.** Unit tests of steps; a step that creates its tables from a Schema
XML in the run transaction; declarative steps without Java (for example a root
SQL with column mappings); borrowed copy sessions; engines other than
PostgreSQL.

## Delivery 3: modernization verification and provenance

Status: proposed; outside delivery 1a acceptance.

Support Legacy, Modern and Reconciliation as logical data sets, optionally three
schemas. Forward and reconstruction transformations are ordinary Transform
definitions, with independently tested SQL. Reconstruction is not an automatically
derived inverse.

Validate both migration round trips and results after identical business inputs.
Define comparison keys, selected columns, normalization, intentional differences
and source-state coordination. Reuse existing comparison engines; add detailed
diagnostics as needed without interpreting a hash mismatch as its cause.
An equal round trip alone does not prove the Modern model is correct. Business
invariants, independent expected results and external side effects need checks.

Optional input UUIDs are stable within a captured data set and retained on retry.
Identity includes capture/run context where necessary. A generated output row has
its own identity; split, join and aggregate relationships require explicit
many-to-many provenance, not one representative source UUID. Store provenance
separately when business tables cannot accept tracking columns. Keep output and
its key correspondence atomic where they share a transaction.

Start with model-level lineage and opt-in row provenance. Unbounded aggregate
lineage must not be captured by default. Do not promise automatic complete row
lineage from arbitrary SQL. AI can inspect definitions, selected evidence and
diffs to propose causes; automatic correction/execution is outside this delivery.

## Acceptance and delivery evidence

Classify each new review finding as required for 1a, deferred to 1b/later, or an
explicitly unsupported case. Prefer narrowing an honest guarantee over adding
another subsystem. Requirements beyond this scope need a concrete use case and
maintainer agreement before becoming a delivery gate.

| Area | Required evidence for 1a |
|---|---|
| Resolution | Provider/version boundaries, qualified/quoted identifiers, unsupported file inputs |
| Builds | VIEW/TABLE/INCREMENTAL, unchanged-schema rebuilds and repeated mixed DAG execution |
| Preservation | Data-only rebuild retains ordinary indexes, grants and dependent views |
| Privileges | Owner-created markers can be reused by a non-owner with required data privileges; no per-run COMMENT; unchanged lineage needs no metadata write; changed lineage requires explicit authority |
| Boundaries | Incoming/self-FKs, unsupported write effects, structural/kind changes refused without output changes |
| Replacement | Default TRUNCATE and optional DELETE, empty result, rollback, lock timeout and missing privileges; no CASCADE/fallback |
| Types | Existing contract boundaries, lossy conversion, NULL, duplicate and composite PK failures |
| Incremental | Add/update, empty delta, lineage mismatch and fullRefresh without implicit structure migration |
| Locks | Same qualified output through URL aliases/default-schema differences contends; lock-set ordering and concurrent rejection; TRUNCATE holds its lock through downstream models/tests; default 3-second lock wait and rollback release queued readers |
| Atomicity | Later model/data-test failures restore output and any newly created ownership or changed lineage metadata; attempts remain result evidence |
| Outcome evidence | Full top-level ID captured before commit; lost acknowledgement and rollback failure remain uncertain; no automatic retry/PUBLISH/state advance |
| Diagnostics | Version-correct manual status queries; in progress/NULL/unavailable are not rollback; post-commit report failure remains distinct |
| Integration | Standalone command/task and existing pipeline successful path; ordinary failure stops publication; relevant existing-engine regressions |

1b acceptance covers schema-changing mixed DAG reconstruction, native-status
recovery, and restart/carry-over after confirmed model commit. Delivery 2 requires
an atomic SQL/tree/SQL run whose later validation failure restores all output,
without internal commits or misleading committed results. Delivery 3 requires
independent business expectations as well as round-trip comparisons.

Use Java 25 and the Gradle Wrapper. PostgreSQL-specific SQL needs an authorized
isolated PostgreSQL run; another engine or mock test is not real-engine evidence.
Report executed commands, server versions, passes/failures, unexecuted cases and
limitations. Use set-based catalog retrieval and avoid N+1 metadata queries.
Document ordinary usage first, then optional replacement policy and recovery
limits. Keep English canonical and Japanese counterparts aligned. This is a
specification; it does not assert that these tests or capabilities already exist.

## Implementation ownership

| Module | Responsibility |
|---|---|
| sqlapp-core | Shared Schema concepts, model plans, executor contracts and comparison primitives |
| sqlapp-core-postgres | PostgreSQL executor/provider, catalog queries and vendor SQL |
| sqlapp-command | Configuration, orchestration, high-level commands and result artifacts |
| sqlapp-gradle-plugin | Properties and command invocation only |

Do not add module dependencies or change dependency versions without a concrete
need and impact explanation. The first delivery does not require a public rename,
a new workflow engine, an external recovery journal, DB-scope IDs, Spring Batch
integration, UUID tracking or tree-node YAML.
