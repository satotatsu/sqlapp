# Bulk migration Gradle tasks

[Documentation index](../README.md)

## On this page

- [Declarative configuration](#declarative-configuration)
- [Execution reports](#execution-reports)
- [Target-validation approval gates](#target-validation-approval-gates)
- [Validate before the deployment window](#validate-before-the-deployment-window)
- [Column types and value conversions](#column-types-and-value-conversions)
- [Job identity and checkpoint configuration](#job-identity-and-checkpoint-configuration)
- [Operational reports](#operational-reports)
- [Post-migration verification](#post-migration-verification)
- [Execute an approved repair](#execute-an-approved-repair)
- [Verify repair failure evidence](#verify-repair-failure-evidence)
- [Unified repair outcome](#unified-repair-outcome)
- [Verify a saved repair outcome](#verify-a-saved-repair-outcome)
- [Verification columns and lease configuration](#verification-columns-and-lease-configuration)


### `executeBulkMigrationJob`

This task synchronously executes either a programmatically assembled
`BulkMigrationJobPlan` or a YAML `configurationFile` against its target
`dataSource`. Specify exactly one of `plan` and `configurationFile`. Declarative
jobs also require `sourceDataSource`; their `schemaFile` is resolved relative
to the YAML file. Database lease mode obtains a separate target connection so
lease transactions never share the connection used for migrated rows. The task
is not build-cacheable because it mutates an external database.

SQLite's commit-time lease fence reads the current owner, acquisition token,
plan fingerprint and stored expiry without UPDATE: the migrated-row transaction
already holds SQLite's writer lock. This check does not extend the lease.
Regular heartbeat renewal and renewal at chunk boundaries remain enabled.
Size SQLite chunks to finish before the next heartbeat renewal; a blocked renewal
or expired/replaced lease fails the chunk rather than bypassing ownership checks.

```groovy
executeBulkMigrationJob {
    dataSource {
        jdbcUrl = 'jdbc:postgresql://localhost/app'
        username = providers.gradleProperty('dbUser')
        password = providers.gradleProperty('dbPassword')
    }
    plan = assembledBulkMigrationPlan
    leaseConfiguration = BulkMigrationJobLeaseConfiguration.database('worker-1')
}
```



## Declarative configuration

The equivalent declarative task uses independent source and target connections:

```groovy
executeBulkMigrationJob {
    configurationFile = file('migration/job.yaml')
    sourceDataSource { jdbcUrl = 'jdbc:postgresql://source/app' }
    dataSource { jdbcUrl = 'jdbc:postgresql://target/app' }
    executionReportFile = layout.buildDirectory.file('reports/migration-execution.json')
    executionFailureReportFile = layout.buildDirectory.file('reports/migration-failure.json')
}
```



## Execution reports

`executionReportFile` is the concise committed-work result: it records the job
and plan fingerprints, total processed rows, already-complete task count, and
per-table previous/current row and chunk counts in dependency order. The file
is removed before a new attempt, then written atomically immediately after the
migration executor returns and before optional verification starts. Set
`maxExecutionReportFileSizeBytes` when the generated file must have an explicit
bound. A report-publication failure raises
`BulkMigrationExecutionReportException`, whose migration result makes clear
that the database work already completed.
`executionFailureReportFile` records `FAILED` or `PAUSED`, the stopped Access
task ID when available, bounded exception details, and the successfully
completed dependency-order prefix. Success and failure use separate files;
both previous outputs are removed when a valid new execution attempt begins.
Failure-report publication errors are attached as suppressed exceptions so the
original database or pause failure remains primary.



## Target-validation approval gates

To require the reviewed live-target check during execution, add its evidence
and an explicit freshness limit:

```groovy
executeBulkMigrationJob {
    configurationFile = file('migration/job.yaml')
    sourceDataSource { jdbcUrl = 'jdbc:ucanaccess:///data/source.accdb' }
    dataSource { jdbcUrl = 'jdbc:oracle:thin:@//target.example:1521/app' }
    targetValidationReportFile = layout.buildDirectory.file('reports/target-validation.json')
    expectedTargetValidationReportFingerprint = providers.gradleProperty('approvedTargetValidationFingerprint')
    maxTargetValidationAgeSeconds = 3600L
    maxConfigurationFileSizeBytes = 1048576L
    maxSchemaFileSizeBytes = 4194304L
    maxTargetValidationReportFileSizeBytes = 2097152L
    maxApprovalArtifactFileSizeBytes = 8388608L
    targetEnvironmentId = 'production-oracle'
}
```

The report must match the resolved configuration fingerprint, plan, job,
ordered Access task IDs and provenance. Its age limit is mandatory when the
report gate is enabled; the report fingerprint remains optional. Execution
also compares the database product, version, catalog, schema and optional
environment ID, then repeats the live target checks before writing rows.
When an expected configuration or target-report fingerprint is supplied, the
SHA-256 and parsed model are derived from the same byte snapshot. The accepted
target-report fingerprint is reused in operational and repair provenance, so a
file replacement between approval and evidence generation cannot authorize
different content.
Execution-generated verification and mismatch repair-plan files are also read
back and model-checked after their atomic write. Their accepted SHA-256 values
remain available from `ExecuteBulkMigrationJobCommand` for CI handoff.
The three byte limits are optional and have no implicit default. When
configured, they reject oversized YAML, Schema XML, or target evidence before
parsing, and the bounded read also detects a file that grows after its initial
size check. Repair execution exposes the same properties. Schema fingerprint
verification and XML parsing use the same bounded byte snapshot.

The offline `verifyBulkMigrationEvidence` and
`verifyBulkMigrationEvidenceReport` tasks also accept
`maxEvidenceFileSizeBytes`, `maxApprovalArtifactFileSizeBytes`, and
`maxTargetValidationReportFileSizeBytes`. Operational, verification, saved
evidence, and target-validation JSON are each parsed and fingerprinted from one
bounded byte snapshot. A generated evidence report is atomically written and
read back before its accepted SHA-256 is exposed by the command.



## Validate before the deployment window

Run the same plan resolution and target checks before the deployment window:

```groovy
validateBulkMigrationTarget {
    configurationFile = file('migration/job.yaml')
    sourceDataSource { jdbcUrl = 'jdbc:ucanaccess:///data/source.accdb' }
    dataSource {
        jdbcUrl = 'jdbc:oracle:thin:@//target.example:1521/app'
        username = providers.gradleProperty('dbUser')
        password = providers.gradleProperty('dbPassword')
    }
    expectedConfigurationFingerprint = providers.gradleProperty('approvedJobFingerprint')
    maxConfigurationFileSizeBytes = 1048576L
    maxSchemaFileSizeBytes = 4194304L
    assessmentReportFile = file('migration/assessment.json')
    ddlVerificationReportFile = file('migration/ddl-verification.json')
    maxApprovalArtifactFileSizeBytes = 8388608L
    reportFile = layout.buildDirectory.file('reports/target-validation.json')
    maxTargetValidationReportFileSizeBytes = 2097152L
    targetEnvironmentId = 'production-oracle'
}
```

This task performs no migration writes. It validates each resolved target table,
mapped column, non-null primary or unique key, and the optional
`requireEmptyTarget` initial-load condition. A successful command result retains
the configuration fingerprint, plan fingerprint and Access-derived task IDs.
The approval files and JSON report are optional. When supplied, their SHA-256
values must match the YAML provenance and the report records the validated
configuration, plan, job and task identities using atomic file replacement.
`targetEnvironmentId` is optional and distinguishes environments that otherwise
expose the same database product, catalog and schema.
Target validation uses the same bounded configuration and Schema snapshots as
execution. After atomically writing its JSON report, it reads the report back,
compares it with the generated model, and retains the resulting SHA-256 on the
command result. `maxTargetValidationReportFileSizeBytes` applies to this
write-back verification as well as later execution-time reads.
`maxApprovalArtifactFileSizeBytes` optionally applies one streaming byte limit
to both the assessment and DDL-verification artifacts. The verifier stops and
rejects the artifact if it crosses the limit while its SHA-256 is being read.

```yaml
jobId: nightly-customer-migration
schemaFile: schema.xml
lease:
  mode: DATABASE
  ownerId: migration-worker-1
  durationSeconds: 300
# tableName defaults to SQLAPP_BULK_MIGRATION_JOB_LEASE
report:
  targetFile: reports/migration-status.json
  failurePolicy: FAIL_JOB
verification:
  enabled: true
  chunkSize: 10000
  failOnMismatch: true
  maxReportedMismatches: 1000
  repairPlanOnMismatchFile: reports/repair-plan.json
  isolation: REPEATABLE_READ
  targetFile: reports/verification.json
tasks:
  - id: customers
    table: public.customers
    keysetColumns: [customer_id]
    migrationId: customers-v1
    chunkSize: 10000
    mode: UPSERT
    resume: true
    checkpointMode: DATABASE
    checkpointTableName: SQLAPP_BULK_MIGRATION_CHECKPOINT
    sourceFingerprint: source-schema-v1
    targetFingerprint: target-schema-v1
    keyColumns: [customer_id]
    verificationColumns: [customer_id, customer_name, status]
    duplicateKeyStrategy: LAST
    bulk:
      batchSize: 5000
      keepNulls: true
      tableLock: true
    retry:
      maxRetries: 3
      initialBackoffMillis: 1000
      backoffMultiplier: 2.0
      maxBackoffMillis: 30000
      sqlStates: ['40001']
```



## Column types and value conversions

A task can change the copy type of a column with `columnTypes` and convert source
values with `columnConversions`, both keyed by source column name.

```yaml
tasks:
  - id: customers
    table: public.customers
    columnTypes:
      status: "VARCHAR(10)"
    columnConversions:
      customer_name: "value == null ? null : value.trim()"
      status: "value == 'A' ? 'ACTIVE' : 'INACTIVE'"
```

A column type is a sqlapp `DataType` with optional length and scale, such as
`VARCHAR(10)` or `DECIMAL(12,2)`. Rows are read with the Schema XML types and
then projected into the copy types, which are also used for the target model,
checkpoint chunk hashes, verification and repair. A non-NULL value that cannot be
represented in its copy type stops the job instead of becoming NULL. The task does
not create or alter target tables; prepare their definitions separately.

Expressions receive `value` (this column's source value), `column` (the source
column name) and `row` (a read-only map of all unconverted source values). The
result is stored through the column's copy type. Conversions are applied where
source rows are read, so the copy, checkpoint chunk hashes, verification and repair
planning all use the converted values. Expressions must be deterministic;
non-deterministic results appear as verification mismatches.

Computed (generated) source columns are not written by default: the target is
expected to compute them. When the target column is a regular column instead,
list the source column under `writeComputedColumns`; its source values are then
copied and verified like any other column.

```yaml
    writeComputedColumns: [numeric_code]
```

A task can limit the rows that it copies and verifies with `rowFilter`: the rows
whose NOT NULL `column` is at or above `lowerBound`, on the source and, with
the mapped target column, on the target. The bound is text that the column's
type reads, such as `2026-01-01T00:00:00` or `100`. The filter is part of the
plan fingerprint; it cannot be combined with `fullScan` or with a converted or
retyped column. [Incremental transfers](direct-transfer.md#copy-only-the-newer-rows-incremental)
generate it.

```yaml
    rowFilter: {column: updated_at, lowerBound: "2026-01-01T00:00:00"}
```

Primary-key, `keysetColumns` and `keyColumns` columns can be neither retyped nor
converted. Unknown columns, invalid types and blank or uncompilable expressions
fail while resolving the job. The fingerprint of the types and expressions is
appended to the effective `sourceFingerprint` (`columnConversions=sha256:...`,
after any configured value), so it is part of the plan fingerprint and of saved
checkpoints: changing a type or expression makes `resume` reject the earlier
checkpoint instead of mixing old and new values. Reset the checkpoint deliberately
when new settings should replace earlier work. Expressions run with the privileges
of the migration process; treat job files that contain them as code.

## Job identity and checkpoint configuration

`jobId` is optional, but a stable explicit value is recommended for recurring
jobs. It keeps leases, maintenance recovery, and operational reports associated
with the same logical job when task options change. When omitted, the plan derives
an ID from its initial contents.

Unqualified table names are accepted only when unique in the Schema XML.
`CUSTOM` duplicate selection remains programmatic because executable selector
code cannot be represented safely in YAML. The nested `bulk` block is shared by
INSERT and UPSERT; the nested `retry` block controls retry of a complete,
transactional chunk and may select transient exceptions, SQLStates, and vendor
error codes.

For file checkpoints, set `checkpointMode: FILE` and
`checkpointDirectory: checkpoints`. Relative checkpoint directories are
resolved from the YAML location. File checkpoints provide at-least-once replay;
chunk retry is therefore limited to transactional DATABASE checkpoints.
`CUSTOM` checkpoint stores remain available only to programmatic plans.



## Operational reports

The optional top-level `report` block refreshes the operational JSON report at
job and task boundaries. Its path is relative to the YAML file. `FAIL_JOB`
preserves strict reporting; `CONTINUE_JOB` records a reporting failure without
stopping data migration.



## Post-migration verification

The optional `verification` block re-reads source and target in the configured
unique keyset order after migration, then compares total counts and normalized
SHA-256 hashes per chunk. `failOnMismatch: true` fails the task after retaining
the committed migration and its verification result; `false` returns the
mismatch through `ExecuteBulkMigrationJobCommand.verificationResult` without
failing execution. When `targetFile` is set, a bounded JSON summary containing
counts and only mismatched chunk hashes is atomically replaced before mismatch
failure is raised, so CI retains the evidence. The report can be read with
`BulkMigrationVerificationReportIO.read`; the overload accepting a plan
fingerprint rejects stale artifacts.
When `repairPlanOnMismatchFile` is set, a mismatch also writes a review-only
job repair plan before `failOnMismatch` is evaluated. The plan reuses the live
verification boundaries, source-name column mappings, UPSERT policy, and
source Schema dependency order. It never executes repair; an operator must
review the JSON and use an approved fingerprint through the repair executor.


## Execute an approved repair

The registered `executeBulkMigrationJobRepair` task performs that final step.
It resolves the original YAML, re-runs verification, rebuilds the live repair
plan, and requires the reviewed JSON fingerprint to match before writing:

```groovy
tasks.named('executeBulkMigrationJobRepair') {
    configurationFile = layout.buildDirectory.file('reports/access-load.yaml')
    approvedRepairPlanFile = layout.buildDirectory.file('reports/access-load-repair-plan.json')
    expectedApprovedRepairPlanFileFingerprint = providers.gradleProperty('approvedRepairPlanFileFingerprint')
    maxApprovedRepairPlanAgeSeconds = 86400L
    maxApprovedRepairPlanFileSizeBytes = 10 * 1024 * 1024L
    maxEvidenceFileSizeBytes = 20 * 1024 * 1024L
    repairReportDirectory = layout.buildDirectory.dir('reports/access-load-repair')
    expectedConfigurationFingerprint = providers.gradleProperty('approvedJobFingerprint')
    assessmentReportFile = layout.buildDirectory.file('reports/migration.json')
    ddlVerificationReportFile = layout.buildDirectory.file('reports/ddl-verification.json')
    targetValidationReportFile = layout.buildDirectory.file('reports/target-validation.json')
    expectedTargetValidationReportFingerprint = providers.gradleProperty('approvedTargetValidationFingerprint')
    maxTargetValidationAgeSeconds = 3600L
    targetEnvironmentId = 'production-oracle'
    sourceDataSource { jdbcUrl = 'jdbc:ucanaccess:///data/source.accdb' }
    dataSource { jdbcUrl = 'jdbc:oracle:thin:@//target.example:1521/app' }
}
```

If source data, target data, verification boundaries, mappings, or job options
changed after review, the regenerated fingerprint differs and repair is rejected.
After applying the approved chunks, the task always repeats verification with
the YAML settings and fails unless source and target match. The optional
`repairExecutionReportFile` records the approved plan file fingerprint and
task-level replay counts. `postRepairVerificationReportFile` persists the final
data-comparison evidence. Both are optional for the simple execution path.
`repairFailureReportFile` is also optional. When repair preflight or a task
fails, it records the failure phase and task plus the completed task prefix;
configured outcome files from an earlier run are cleared immediately before
replay. Outcome paths must be distinct from each other and from approval input
files. A failure-report write error is attached to the original repair error.
it is a distinct format and cannot be mistaken for successful execution.
`repairOutcomeReportFile` is the integrated audit option. When set, the
execution task runs the same strict outcome verifier and atomically publishes
`SUCCEEDED`, `EXECUTION_FAILED`, or `VERIFICATION_FAILED` before returning.
It requires all three detailed report paths because their SHA-256 values are
the authoritative evidence referenced by the bounded outcome. A failure to
publish failure-state evidence is attached to the original repair exception;
a success-state publication error fails the task after repaired data and
detailed evidence have already been written.
`repairReportDirectory` is the common concise configuration. It supplies
`repair-execution.json`, `repair-failure.json`,
`post-repair-verification.json`, and `repair-outcome.json` within that
directory. Any individually configured report file overrides only its matching
default, keeping custom CI layouts available without complicating the normal
case. A path that already exists as a regular file is rejected before database
access.
The file-only `verifyBulkMigrationJobRepairEvidence` task can later bind the
approved plan, execution report, and successful post-repair verification into
one audit check without reconnecting to either database:

```groovy
verifyBulkMigrationJobRepairEvidence {
    approvedRepairPlanFile = layout.buildDirectory.file('reports/access-load-repair-plan.json')
    expectedApprovedRepairPlanFileFingerprint = providers.gradleProperty('approvedRepairPlanFileFingerprint')
    maxApprovedRepairPlanAgeSeconds = 86400L
    repairReportDirectory = layout.buildDirectory.dir('reports/access-load-repair')
    expectedRepairExecutionReportFingerprint = providers.gradleProperty('approvedRepairExecutionFingerprint')
    expectedPostRepairVerificationReportFingerprint = providers.gradleProperty('approvedPostRepairVerificationFingerprint')
    maxEvidenceAgeSeconds = 86400L
}
```



## Verify repair failure evidence

Failed runs can be checked independently, without requiring a success or
post-repair verification report:

```groovy
verifyBulkMigrationJobRepairFailureEvidence {
    approvedRepairPlanFile = layout.buildDirectory.file('reports/access-load-repair-plan.json')
    expectedApprovedRepairPlanFileFingerprint = providers.gradleProperty('approvedRepairPlanFileFingerprint')
    maxApprovedRepairPlanAgeSeconds = 86400L
    repairReportDirectory = layout.buildDirectory.dir('reports/access-load-repair')
    expectedPostRepairVerificationReportFingerprint = providers.gradleProperty('approvedFailedVerificationFingerprint')
    maxEvidenceAgeSeconds = 86400
}
```

This checks the approved-plan file SHA, repair-plan fingerprint, completed task
prefix, failed task position, optional expected fingerprints, provenance and
evidence age. For `POST_VERIFICATION` failures, it also checks the referenced
mismatch report when that report was configured during repair.
The optional expected post-repair verification fingerprint provides a second,
externally supplied pin in addition to the SHA stored inside failure evidence.
Both evidence tasks accept the same `repairReportDirectory` used by repair
execution. Individual report-file properties remain available as overrides.



## Unified repair outcome

For the common audit path, `verifyBulkMigrationJobRepairOutcome` selects the
failure report when it exists; otherwise it verifies the execution and
post-repair verification reports. It returns `SUCCEEDED`, `EXECUTION_FAILED`,
or `VERIFICATION_FAILED` while delegating all checks to the strict verifiers:

```groovy
verifyBulkMigrationJobRepairOutcome {
    approvedRepairPlanFile = layout.buildDirectory.file('reports/access-load-repair-plan.json')
    expectedApprovedRepairPlanFileFingerprint = providers.gradleProperty('approvedRepairPlanFileFingerprint')
    maxApprovedRepairPlanAgeSeconds = 86400L
    repairReportDirectory = layout.buildDirectory.dir('reports/access-load-repair')
    expectedStatus = 'SUCCEEDED'
    maxEvidenceAgeSeconds = 86400
}
```

All three conventional outcome paths may be configured together. The Gradle
task treats the alternatives as optional file inputs, so the intentionally
absent failure file on success, or absent success files on execution failure,
does not cause Gradle input validation to stop before outcome selection.
An execution failure rejects any existing success-side artifact as conflicting
evidence. A verification failure also binds an available execution report to
the failure and mismatch reports by fingerprints, task results, provenance and
timestamps. Expected fingerprints are never treated as satisfied when their
corresponding evidence file is absent.
When `outcomeReportFile` is set, the task atomically writes one bounded JSON
summary after successful verification. It records the selected status,
migration and repair identities, exact evidence SHA-256 fingerprints, optional
failure phase and task, and shared provenance. This gives CI one stable
artifact for all three outcomes while the input reports remain authoritative
for details. The output path must differ from every input report. Omitting the
property preserves log-only verification.
When configured, a stale outcome file is removed before validation starts, so
a failed validation cannot leave a previous decision available to CI.
`expectedStatus` is optional. Set it to `SUCCEEDED` for a deployment gate; a
verified execution or post-verification failure then writes the actual outcome
report and fails the task with both actual and expected statuses. Leave it
unset when all three verified states are valid audit results. An invalid status
value is rejected before an existing outcome output is removed.



## Verify a saved repair outcome

Use `verifyBulkMigrationJobRepairOutcomeReport` when consuming that saved
summary later or in a separate CI stage:

```groovy
verifyBulkMigrationJobRepairOutcomeReport {
    approvedRepairPlanFile = layout.buildDirectory.file('reports/access-load-repair-plan.json')
    expectedApprovedRepairPlanFileFingerprint = providers.gradleProperty('approvedRepairPlanFileFingerprint')
    maxApprovedRepairPlanAgeSeconds = 86400L
    repairReportDirectory = layout.buildDirectory.dir('reports/access-load-repair')
    expectedStatus = 'SUCCEEDED'
    expectedOutcomeReportFingerprint = providers.gradleProperty('approvedRepairOutcomeFingerprint')
    maxEvidenceAgeSeconds = 86400
}
```

The verifier recalculates outcome selection through the strict source-evidence
verifiers and compares every saved identity, source SHA, failure reference and
provenance field. It also rejects a future or expired outcome and an outcome
timestamp preceding any selected source report. Alternative source paths use
the same optional-file behavior as the generating task.
Both outcome tasks accept `repairReportDirectory` and use the same four names
as repair execution. Individual file properties remain available as selective
overrides.
All repair execution and evidence-verification tasks also accept
`expectedApprovedRepairPlanFileFingerprint`. When configured, the lowercase
`sha256:` value is checked against the exact reviewed plan file before repair
execution or evidence selection proceeds. Optional
`maxApprovedRepairPlanAgeSeconds` rejects stale approval plans; a plan dated in
the future is always rejected. Optional
`maxApprovedRepairPlanFileSizeBytes` rejects an unexpectedly large approval
file before JSON parsing. It has no default, so the common configuration stays
unchanged; set it where an operator or CI policy defines an appropriate bound.
Optional `maxEvidenceFileSizeBytes` applies the same bounded-read behavior to
repair execution, failure, post-repair verification, and saved outcome JSON.
It is also unset by default and is shared by all repair evidence verifiers.
Repair execution captures the accepted plan SHA once and binds every detailed
and unified outcome artifact to it. Integrated outcome publication rechecks the
current plan file against that captured value.
The approval file is read once as bytes, and both its SHA and parsed model come
from that snapshot. The model is retained for the live plan comparison.
Execution, failure, post-repair verification, and saved outcome evidence use
the same single-snapshot rule, so expected SHA checks and JSON validation
cannot observe different versions of a replaced file. Saved-outcome ordering
checks reuse the already accepted verification model instead of reopening it.
Repair execution also rereads each generated evidence file immediately after
its atomic write, requires the model to equal the generated model, and pins the
accepted SHA into integrated outcome verification.
Evidence verification requires execution and failure timestamps to follow the
approval timestamp.

The assessment, DDL and target-validation approval properties have the same
meaning as on `executeBulkMigrationJob`. When supplied, repair validates their
fingerprints, freshness, environment ID and connected database identity before
reading or writing repair rows. Their provenance is retained in the final
verification report.
Each task entry records the ordered comparison columns as well as its counts
and mismatched chunk hashes. The report's top-level `isolation` field records
the selected JDBC consistency level. Mismatch entries also include source and
target first/last keyset tokens. Treat this artifact as migration data because
those tokens may expose business-key values.
The task entry also records both keyset-source configuration fingerprints so
automation can reject tokens created by a different key order or codec.
`maxReportedMismatches` defaults to 1000 and limits the mismatch details stored
per task. Each task still records `mismatchedChunks`, the uncapped total.
If verification fails, the operational report's final execution event is
updated to `JOB_FAILED`; this does not roll back chunks already committed by
the migration.
`isolation` defaults to `DEFAULT`. `READ_COMMITTED`, `REPEATABLE_READ`, and
`SERIALIZABLE` select the corresponding JDBC transaction isolation. A stronger
level stabilizes each database's verification view but is not a distributed
snapshot across the source and target; quiesce application writes when an
atomic cross-database comparison is required.



## Verification columns and lease configuration

Per-task `verificationColumns` may restrict comparison to columns whose values
must be identical. When omitted, INSERT verifies writable inserted columns and
UPSERT verifies staging columns. Hidden columns, formula columns, and target-
generated identity columns not retained by the migration are excluded by
default.

For `FILE` lease mode, replace `tableName` with `directory`. A relative lease
directory is resolved from the job YAML location. Lease configuration may be
supplied either in YAML or through the task's `leaseConfiguration` property,
but not both.

### INSERT transport selection

For INSERT tasks, optional `bulk.insertMethod` accepts `AUTO` (default),
`NATIVE`, and `JDBC_BATCH`. AUTO prefers a database provider and otherwise uses
portable JDBC batches; NATIVE requires a provider; JDBC_BATCH selects the shared
prepared-statement executor. Explicit transport selection is currently rejected
for UPSERT tasks rather than being silently ignored. Existing bulk options are
validated by the selected executor. The choice is included in plan fingerprints;
omitting it preserves the previous default fingerprint encoding. Java callers
can use `BulkOption.builder().insertMethod(...)` and the new resolver overloads.
Existing one-argument `BulkInsertResolver.resolve` overloads retain their previous
provider-required behavior. The high-level transfer definition uses the concise
`insertMethod` field instead of requiring generated bulk-task configuration.
