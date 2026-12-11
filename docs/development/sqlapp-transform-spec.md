# sqlapp Transform specification

[Development index](README.md) · [Existing model guide](../gradle-plugin/migration-models.md)

Status: proposed specification, 2026-12-10. The feature name is agreed;
requirements below describe the target behavior, not a claim of implementation.
The first delivery extends existing models to PostgreSQL. Later deliveries are
explicitly separate. This document takes precedence over older design notes
for this proposal; current executable behavior remains defined by the code.

## Purpose

sqlapp Transform is the declarative data transformation feature of sqlapp.
Users express transformations as SELECT-defined models, and the shared engine
resolves dependencies, validates outputs, executes builds and exposes results.
It supports migration, integration and modernization without requiring a
different transformation program for each job.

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

sqlapp Transform is a feature name. Existing Java types, packages, YAML keys,
Gradle tasks and documentation paths remain compatible. No rename or alias is
required in the first delivery. In particular, executeMigrationModels remains
the standalone entry point and runMigrationPipeline remains the transfer workflow.
No dbt project, Jinja or dbt package compatibility is promised.

## Model contract

Existing configuration remains valid. Models choose a schema, SELECT query or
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

### Entry points and capability boundary

Add a PostgreSQL provider through the existing executor SPI. Select it from the
connected engine, without a new mandatory engine option. Keep the existing
DataSource, command and Gradle properties. Extend the existing pipeline through
its shared services; do not duplicate transfer or verification logic.

Before implementation, record the minimum supported PostgreSQL version against
the current DialectResolver and SQL requirements. Prefer the oldest version that
can honestly implement these semantics; isolate any newer syntax behind explicit
version capabilities. No new support range is asserted by this specification.

### Materialization

| Mode | Required behavior |
|---|---|
| VIEW | Persist the SELECT as a view; validate incompatible replacement before destructive work |
| TABLE | Rebuild the model-owned output from the complete SELECT result |
| INCREMENTAL | Create on first run; otherwise insert/update by the declared primary key |
| Full refresh | Rebuild an incremental model from the complete query; never silently infer a refresh |

TABLE outputs are owned by the model. They are not arbitrary business tables
whose manual schema, privileges and dependencies may be discarded. First
delivery must refuse existing outputs with unsupported dependencies or unmanaged
properties before changing selected models. It must state the supported ownership
policy and the treatment of indexes, privileges, triggers, policies and partitions.
Unknown ownership is not permission to overwrite an unrelated object.

Every persistent output, including VIEW, TABLE and INCREMENTAL, must carry a
versioned Transform ownership marker created atomically with it. The marker
identifies the model and its resolved database/schema/relation identity; it is
separate in meaning from the incremental lineage fingerprint. A relation comment
may hold a versioned envelope for both. Database-role ownership, a matching name,
configuration or an old incremental fingerprint alone is insufficient evidence.
Missing, malformed, unknown-version or mismatching ownership fails before mutation,
including full refresh. Rebuilding must restore the marker in the same transaction.
The marker is management evidence, not an authentication boundary against users
who can change database metadata.

First delivery creates absent outputs and reuses only matching managed outputs.
It does not automatically adopt existing or older unmarked outputs. Report their
resolved names and explain that they must be preserved, moved aside or removed
through a separately reviewed operation before creating managed outputs. No new
mandatory YAML property is needed; existing configuration syntax remains valid.
Ownership markers must not overwrite unrelated user comments. Reject unmanaged
indexes, explicit grants, triggers, policies, partitions and other unsupported
attributes rather than silently discard them; document any supported exceptions.

Never use cascading deletion to bypass dependencies. A name swap alone is not
a solution for foreign keys or views bound to the original relation. Handle
dependencies among selected models deliberately; reject unsupported external
dependencies. Existing business-table full replacement is a later capability.

Before mutation, resolve the selected models and their existing catalog
dependencies as one set. Support repeated builds of mixed model graphs, including
TABLE A -> VIEW B -> TABLE C and longer alternating chains. Remove affected selected
views in reverse dependency order of the existing catalog graph. Then build every
selected model, regardless of TABLE/VIEW/INCREMENTAL mode, in the new model plan's
dependency order. Recreate a removed view when its node is reached, before any
downstream table reads it; do not postpone all views until after all tables.
Use restrictive drops where required. All steps and
their ownership markers belong to the same transaction. A later failure restores
the original tables, views and markers. Do not evaluate a VIEW SELECT merely to
stage it; its contract is to persist the query.

Separate read-only preflight from transactional preparation. The existing
validateModels hook must not drop views or change persistent objects: the Runner
currently calls it before starting its transaction. Provide a backward-compatible
transactional preparation/lifecycle contract as needed. Only after the owner has
started the transaction may preparation remove views; each subsequent model build
must follow the mixed dependency order. Check that preparation failures and later
build/test failures roll back all preparation changes too.

Do not silently expand a partial selection. If rebuilding a selected output would
require removing an unselected dependent view, reject before mutation and name
the models that must be selected. Command modifiedOnly selection normally includes
declared downstream models; catalog-only dependencies must still be checked.
Unknown/external dependent views, foreign keys or other unsupported dependencies
also fail preflight without changes. An incremental upsert that does not replace
the relation need not remove its views. Test both repeated complete builds and
partial-selection refusal, not just the first build of an empty schema.

### Staging and validation

Evaluate each materialized SELECT once into a private temporary stage when needed.
Validation and publication must consume those same staged rows. Temporary stages
are execution details, not named models or persistent pipeline outputs. Use the
same physical JDBC connection, safe generated identifiers, qualified permanent
relations and transaction-scoped cleanup. Do not leave stages in pooled sessions.

Declared columns form a complete output contract. Reject missing/extra columns,
NULL in required/key columns, duplicate keys, overflow, excessive lengths and
value-changing implicit conversions. Preserve the existing lossless conversion
semantics; do not let a PostgreSQL cast silently round or truncate before checking.
Intentional rounding, truncation and other changes belong in user-authored SQL.
Do not silently alter a declared type to make data fit.

Incremental models require declared columns and a primary key. Support composite
keys, additions, updates and empty deltas. New rows must pass validation before
upsert. Preserve unselected rows; deletion propagation is not implied. Persist
rows and the lineage fingerprint atomically. Missing or changed required lineage
fails with an actionable request for full refresh.

### Transactions and concurrency

Use the existing Runner as transaction owner. All selected PostgreSQL models,
their transactional metadata and error-level data tests form one transaction.
An executor must not commit internally. A build failure, test failure or failed
test query requires rollback of the run; report it as rolled back only when
confirmed under the outcome rules below. Later queries may be marked not run
after a transaction-aborting error. Warning tests do not block commit.

The standalone Runner owns the entire connection transaction, not a nested part
of caller work. Its existing committing entry point must not be used to compose
an outer transaction. First delivery does not promise a borrowed-transaction API.

Transaction rollback does not promise rollback of PostgreSQL sequence values or
external effects of user functions. Those effects are outside the atomic output
guarantee. Model SQL must not be treated as sandboxed code.

Temporary stages do not provide a shared source snapshot or prevent concurrent
writers. First delivery assumes exclusive coordination of model-output writers
by the caller. State the isolation used; require a suitable snapshot when a
workflow claims consistent source reads across statements. Separate LOAD,
MODELS and PUBLISH phases are not one cross-database transaction.

### Results, errors and restart

Reuse existing per-model status, timings, data-test results, transaction flag,
fingerprints and pipeline reports. Convenience entry points must retain access
to detailed results. Do not expose row values through driver error messages.
Use existing redaction and exception handling conventions.

Transaction capability and observed transaction outcome are distinct. Expose
structured outcomes for confirmed commit, confirmed rollback, commit uncertain
and rollback failed/unconfirmed. Preserve existing result accessors and add
backward-compatible outcome evidence where needed. A commit exception after the
request may have reached the server is not proof of rollback; a later rollback
call cannot establish whether that commit took effect. Report confirmed rollback
only when no uncertain commit preceded it and rollback was acknowledged.

On uncertain commit or unconfirmed rollback, retain the run ID, engine identity,
selected outputs and definition fingerprints, attempted phase and safe error
details. Do not report successful publication or whole-run rollback, advance state
artifacts, start PUBLISH, or automatically retry/resume. Pipeline error handling
must preserve this outcome instead of flattening it into an ordinary retryable
failure. A database commit followed by a failed report/state-file write is also
not a rolled-back execution: distinguish confirmed data commit from artifact failure.
Interrupted RUNNING records likewise require inspection before replay when the
outcome cannot be established.

First delivery may require manual inspection rather than automatic recovery.
Document how the operator checks database outputs/metadata and retained reports
and explicitly resolves or abandons the run before a new reviewed execution.
Do not automatically clean up persistent evidence or assume incremental SQL is
idempotent. This reporting may require shared Runner/command changes; the scope
is not limited to the PostgreSQL executor class.

### Durable execution journal and API boundary

The PostgreSQL standalone command and pipeline must use a durable execution
journal, separate from the optional stateFile definition baseline. For the
standalone command, default the journal directory to .sqlapp-transform beside the
model configuration file; an optional workspaceDirectory override may select a
shared location. The pipeline uses its existing workspace for the journal and
reports. Expose the resolved directory to callers and logs without credentials.
No new mandatory setting is required for ordinary command use.

The journal's protection boundary is the chosen shared directory. Every command,
pipeline and journal-aware Java caller writing overlapping outputs in the same
engine must use the same journal directory. In particular, a standalone invocation
and a pipeline do not discover each other's default directory automatically.
Document this requirement and the override for combined use. Separate directories,
other machines without shared storage, deletion of the journal, or writes outside
the coordinated execution path are outside this guard; do not advertise a
database-wide retry lock. Retaining and sharing the journal is an operational
precondition, like excluding concurrent model-output writers.

Journal overlap checks use a versioned database-scope identity, distinct from
the existing connection fingerprint used for restart compatibility. The existing
hash of JDBC URL, catalog and default schema is not a database identity and must
not partition the overlap check: connection aliases, URL options, users and
default schemas must not hide the same fully qualified output. Identify outputs
by database scope plus their resolved schema/relation names, preserving actual
identifier case. Store the connection fingerprint separately as diagnostic and
restart evidence; its equality alone does not authorize journal admission.

For PostgreSQL, reuse the existing DatabaseIdentity concept where suitable:
cluster system identifier and database OID establish scope, with database name
retained as verification evidence. Read identity from the connected database,
not by normalizing the URL. The provider must validate identity completeness and
consistency for the supported server versions and privileges. If a reliable
identity cannot be read, require an explicit stable database-scope ID in runtime
configuration before any guarded mutation; report the missing capability and
how to supply it. Do not silently fall back to URL hashing or a random ID.

An explicit scope ID is an advanced operational assertion, shared by every
coordinated caller of the same database regardless of connection spelling. It
must not be derived from the default schema, run ID or model configuration path.
Persist its identity mode and known native identifiers, reject detected conflicts,
and require an audited identity reconciliation when switching modes or IDs with
existing journal history. A new scope ID is not a recovery bypass. Physical
clones can share native identifiers; independent clones require explicitly
distinct scopes, while aliases of one live database require one shared scope.
Do not claim automatic clone/alias detection when the available evidence cannot
establish it. This requirement leaves existing restart connection checks intact.

Before any model/ownership mutation, allocate a run ID and durably write a
RUNNING record with engine identity, resolved fully qualified output identities,
definition fingerprints and phase. Serialize admission/check/update operations
under a journal lock. Check all prior overlapping output sets, not just the same
configuration path or last run ID. An unresolved RUNNING, uncertain-commit or
unconfirmed-rollback record blocks execution and carry-over for those outputs,
even with fullRefresh, a new run ID or changed definitions. An unrelated output
set is not blocked. Reject unreadable/corrupt evidence or an unwritable journal
before mutation rather than starting without the guard.

One outer invocation owns journal admission and the root run ID. A standalone
command is that owner; in a pipeline the pipeline is the owner and admits the
model output set once before delegating MODELS. It passes an explicit execution
context to the internal ExecuteMigrationModelsCommand and journal-aware Runner.
The context binds the admitted root run, phase/transaction attempt, shared journal,
database-scope identity, output set and definition fingerprints. Internal calls
participate in that admitted execution: they must not independently allocate a
root run, select a default journal or reject their own parent's active reservation.

Participation is allowed only after validating the context against the active
admission, current connection identity, definitions and requested output subset.
A matching run-ID string alone is not a bypass. Independent callers require normal
admission and receive no self-run exemption. Refuse stale, resolved, foreign-journal
or mismatching participant contexts. The journal owner records phase transitions and closes the root run;
transaction owners report attempt outcomes through the context. This context
shares journal ownership, not a transaction across LOAD/MODELS/PUBLISH.

Persist pipeline lifecycle status separately from each phase's transaction
outcome. MODELS may be durably committed while PUBLISH is running or failed;
neither circumstance makes the model commit uncertain or rolled back. A root
RUNNING reservation blocks independent overlapping invocations while active;
only its validated participant may proceed. An interrupted root requires the
previously specified inspection/resolution before a new admission. When restarting
an eligible failed pipeline, the parent checks old journal outcomes under the
lock and admits the new root before passing a new context to its children.
Carried MODELS requires confirmed model commit, required successful tests and
the existing definition/identity/no-external-change conditions. Record its prior
run/attempt as the evidence source without sending another model commit or
reopening the old reservation. Unresolved relevant phase outcomes block carry-over.
LOAD/PUBLISH retain their existing transfer-specific outcome/recovery evidence;
do not overwrite their outcomes with the single MODELS transaction status.

Persist COMMIT_ATTEMPTED before sending commit, then the confirmed outcome after
its acknowledgement. Record rollback attempts and outcomes similarly. Journal
updates must be durable and atomically replaced; a failed pre-commit update stops
commit and requires rollback. If the acknowledgement or final journal update is
lost, retain the preceding unresolved record. The next process must stop for
inspection. A confirmed commit recorded in memory but not in the journal must be
reported to the current caller as committed with journal failure, while later
callers conservatively treat the persisted record as unresolved. Successful
definition-state files and publish eligibility never substitute for this journal.

Provide a documented journal-resolution operation under the same lock. It records
the run ID, inspection evidence/reference, operator identity, time and disposition
without deleting or rewriting historical evidence. A disposition may confirm
commit/rollback or abandon the run after the database was made safe for a new
execution. Abandonment alone does not prove rollback or permit carrying completed
steps; it must explicitly record remediation and release for a fresh execution.
An unresolved run cannot be bypassed by merely deleting a report or selecting a
new run. Automatic inference of outcome from configuration hashes is forbidden.

For Java use, distinguish the journal-aware high-level execution path from the
existing low-level connection-only Runner. Add an optional execution context or
high-level overload that accepts the shared journal and engine identity and has
the same admission, durable-outcome and resolution guarantees as the commands.
Keep the current Runner signatures source-compatible: without that context they
provide structured in-process outcome evidence but no persistence or cross-process
retry guard. Document that callers using them directly own durable recording and
safe retry decisions. Do not silently create a journal at a guessed working
directory or claim full recovery protection for the connection-only API.

Keep modified-model selection and downstream rebuild semantics. A definition
fingerprint identifies configuration, not database contents. First-delivery
pipeline restart retains the existing latest-failed-run, successful-leading-step,
definition and engine-identity checks. Reuse additionally requires the caller to
ensure that carried LOAD/model outputs and execution metadata have not changed
since that run, including between executions. Resuming is an explicit assertion
of that operational precondition, not a claim of automatic row-content validation.
State this in the API/task documentation and report the assumption when steps
are carried over. A caller unable to assert it must start a new reviewed run
without carrying steps; full refresh may also be necessary for changed or unknown
incremental state. Detected drift, or a previous unresolved transaction outcome,
blocks reuse. Automatic content fingerprints/drift detection are deferred. No
resume inside an interrupted SELECT is promised.

## Delivery 2: hierarchical transformations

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
suppressed in this path. Preserve standalone committing APIs and their behavior.
Do not expose borrowed-mode results as committed before the owner confirms the
outcome. If either component lacks this contract, reject atomic composition.
Checkpointed partial-commit mode is advanced and must expose durable progress;
it cannot claim whole-run rollback. TEMP inputs cannot survive a new connection
or a restart. Use persistent staging when those properties are required.

## Delivery 3: modernization verification and provenance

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

| Area | Required evidence for delivery 1 |
|---|---|
| Compatibility | Existing configuration/API tests; no new mandatory settings |
| Resolution | Provider and version boundaries; quoted and schema-qualified names |
| Builds | VIEW/TABLE creation and rebuild; supported model dependencies; unsafe outputs refused |
| Ownership | Markers on every persistent mode; missing/mismatched/legacy markers and unmanaged same-role tables refused, including full refresh |
| Dependencies | Mixed TABLE/VIEW/TABLE and alternating chains build twice in plan order; reverse catalog-order view removal; unselected/external dependents refused before writes; failure restores the original chain |
| Preparation | Preflight is read-only; view removal starts inside the owner transaction; preparation/build/test failures restore all original objects |
| Types | Boundary, NULL, length, precision, scale, duplicate-key and lossy-conversion failures |
| Incremental | Insert/update, composite keys, empty delta, fingerprint mismatch and full refresh |
| Atomicity | Later-model and data-test failures preserve prior output and lineage state |
| Uncertain outcomes | Lost commit acknowledgement, rollback failure and post-commit artifact failure remain distinguishable; unsafe publish/retry/resume and state advancement blocked |
| Journal | Standalone execution without stateFile survives process restart; RUNNING/COMMIT_ATTEMPTED and overlapping unresolved runs block new IDs/fullRefresh; corrupt/unwritable evidence fails closed; resolution is audited |
| Java boundary | Journal-aware Java execution has command-equivalent protection; existing connection-only APIs retain compatibility and clearly expose the absence of a durable retry guard |
| Database identity | URL aliases/options and different default schemas targeting the same outputs share the guard; distinct databases stay separate; unavailable native identity requires a stable explicit scope; identity-mode changes cannot bypass unresolved history |
| Nested execution | Pipeline admits once and passes a validated context; its internal command does not self-block or create another journal; independent overlapping calls and stale/mismatching participant contexts are refused |
| Phase outcomes | Confirmed MODELS commit remains distinct from PUBLISH failure and root lifecycle; eligible carry-over references old commit evidence without rebuilding; unresolved attempts block reuse |
| Staging | One evaluation, same connection, cleanup and pooled-connection isolation |
| Integration | Standalone command and pipeline load/build/test/publish, failure and restart |
| Restart precondition | Carried steps report the no-external-change assumption; new runs bypass carry-over; detected drift and unresolved outcomes refuse reuse |
| Regression | Relevant shared Runner and existing engine tests |

Delivery 2 additionally requires one atomic SQL-model/tree/SQL-model execution
whose later validation failure restores all output. Assert no internal commits
or connection ownership changes and distinguish provisional from committed
results. Standalone tree and model execution must retain their current behavior.

PostgreSQL SQL needs real PostgreSQL evidence in an authorized isolated environment;
tests against another engine do not establish PostgreSQL behavior. Test discovery
or implementation is not a passed execution. Report commands, server versions,
executed/unexecuted cases and limitations. Avoid N+1 catalog queries; collect
metadata for the selected object set in bulk and test query counts where practical.

Documentation must include dependencies, an executable example, supported version
range, ownership policy, transaction and concurrency boundaries, restart behavior
and limitations. Keep English canonical and Japanese counterparts aligned.

## Implementation ownership

| Module | Responsibility |
|---|---|
| sqlapp-core | Shared Schema concepts, model plans, executor contracts and comparison primitives |
| sqlapp-core-postgres | PostgreSQL executor/provider, catalog queries and vendor SQL |
| sqlapp-command | Configuration, orchestration, high-level commands and result artifacts |
| sqlapp-gradle-plugin | Properties and command invocation only |

Do not add module dependencies or change dependency versions without a concrete
need and impact explanation. The first delivery does not require a public rename,
a new workflow engine, Spring Batch integration, UUID tracking or tree-node YAML.
