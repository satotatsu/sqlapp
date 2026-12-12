# Migration models: design notes

[Development index](README.md) · [User guide](../gradle-plugin/migration-models.md)

Updated: 2026-11-23 (incremental models). This document separates what is implemented from what is
planned. Planned items are not commitments.

## Goal

Add dbt-style transformation to sqlapp migrations: SELECT-defined models with
explicit references, dependency-ordered builds, unit tests and selective
rebuilds. sqlapp already had the surrounding pieces (SCD2 snapshots, data
tests, freshness checks, transformation tests, node manifests); the missing
part was the model itself.

## Decisions

| Topic | Decision | Reason |
|---|---|---|
| Execution engine | DuckDB first; the target database later as a second engine | One SQL dialect for model SQL regardless of source and target products; reads CSV/Parquet in place; unit tests and previews need no server |
| Template language | The existing sqlapp comment-template, not Jinja | Reuses the parser, parameters and conventions users already know; model files stay executable SQL |
| Dependencies | Only from `/*$ref*/placeholder` and `/*$source*/placeholder` (long forms `/*$ref('name')*/placeholder` and `/*$source('name')*/placeholder`) | sqlapp has no full SQL parser; explicit references are unambiguous across dialects. The short form takes the name from the placeholder, so the name is written once and the file runs as written |
| Reference resolution | A lexical pass before the template parser that skips comments, string literals, quoted identifiers and dollar-quoted strings | No change to the shared, compatibility-sensitive template parser; commented-out references are not dependencies |
| Dialect SQL | `MigrationModelExecutor` SPI in `sqlapp-core`, implemented per dialect | CREATE/REPLACE semantics and file readers differ by product and belong to the dialect module |
| State selection | Reuses `MigrationNodeManifest` and `MigrationNodeStateSelector` | Same artifact and semantics as bulk migration tasks |
| Unit tests | Resolved to `MigrationTransformationTest` and run by the existing runner | One comparison rule for all transformation tests |
| Transactions | One commit per model; downstream of a failure is skipped | A full-refresh table is independent of the others; partial progress stays inspectable |
| dbt compatibility | None: no Jinja, no dbt project files, no packages | Cost is high and the Schema-model-centred design differs |

## Implemented

| Layer | Types |
|---|---|
| `sqlapp-core`, `com.sqlapp.data.schemas.migration` | `MigrationModel`, `MigrationModelSource`, `MigrationModelReferences`, `MigrationModelPlan`, `MigrationModelUnitTest` |
| `sqlapp-core`, `com.sqlapp.jdbc.bulk` | `MigrationModelExecutor`, `AbstractMigrationModelExecutor`, `MigrationModelExecutorProvider`, `MigrationModelExecutorResolver` |
| `sqlapp-core-duckdb` | `DuckDbMigrationModelExecutor` and its provider |
| `sqlapp-command`, `...command.migration.model` | `MigrationModelConfiguration`, `MigrationModelConfigurationResolver`, `MigrationModelRunner`, `ExecuteMigrationModelsCommand` |
| `sqlapp-command`, `...command.migration.pipeline` | `MigrationPipelineConfiguration`, `MigrationPipelineReport`, `RunMigrationPipelineCommand` |
| `sqlapp-gradle-plugin` | `ExecuteMigrationModelsTask` and `RunMigrationPipelineTask`, registered as `executeMigrationModels` and `runMigrationPipeline` |

`sqlapp-command` gains `sqlapp-core-duckdb` and the DuckDB JDBC driver as
**test** dependencies only. At run time the executor is discovered through
`ServiceLoader`, so consumers add the DuckDB module and driver themselves.

Verification: unit tests in `sqlapp-core`, executor tests against embedded
DuckDB in `sqlapp-core-duckdb`, and command tests against an embedded DuckDB
file in `sqlapp-command`. No external database is involved.

## Planned

1. **Source ingestion and target load.** Verified 2026-11-16 with the existing
   `transferDatabase` command (HSQLDB to DuckDB, models, DuckDB to HSQLDB;
   `MigrationModelPipelineTest`). Two fixes were needed: transfer phases treat
   `setReadOnly(true)` as a JDBC hint because DuckDB rejects it per connection,
   and the DuckDB DDL no longer writes the `NONE` referential action. Bulk
   INSERT into DuckDB uses the Appender.
   - Verification into DuckDB (decided 2026-11-17): `Dialect` declares whether
     REPEATABLE READ is snapshot isolation; DuckDB does, and transfer
     verification accepts it where SERIALIZABLE is not offered.
   - Target types (decided 2026-11-17): table models declare output columns and
     a primary key. DuckDB creates the table with them and a length CHECK, and
     `targetMappingFile` hands the declared types to the transfer, because
     DuckDB keeps no string lengths. Converting unbounded strings to a
     per-target maximum was rejected: row-size limits (MySQL, Firebird) and LOB
     restrictions (Oracle CLOB, SQL Server MAX) make it unsafe.
   - Lossless declared types (decided 2026-11-20): `columns` is an optional
     contract for all columns. A declared type never changes a value: the
     query result is staged once in a temporary table, every value must
     survive a cast to the declared type and back, and the same staged rows
     are inserted. Rounding, truncation, overflow and failed conversions are
     errors that report counts but no values; conversions belong in the model
     SQL. There is no lenient mode, because the feature was not released with
     rounding.
   - Publishing conditions (decided 2026-11-20, implemented 2026-11-22): an existing
     target table must accept the declared data without changing it (type,
     length in the target's unit, precision and scale, NOT NULL, the whole
     primary key), otherwise the load stops before it starts; a new table is
     created as declared. Byte-length overflow is left to the load, which must
     fail and leave published data unchanged; truncated values are never
     published. Rollback of the data and whether a newly created table remains
     are verified separately.
     Implementation: the model mapping marks tables `contract: true`;
     `TransferTargetContract` compares the projected contract table with the
     target metadata during review. A unique key passes when it contains the
     declared key, because rows unique on the key are then unique on it too.
     `MigrationModelPublishTest` covers the check and a byte-length rejection
     under `STAGED_REPLACE` (published rows kept, the new table left empty);
     that path also needed the snapshot isolation of decision 1A for a DuckDB
     source during the final verification.
   - Single job (implemented 2026-11-22): `RunMigrationPipelineCommand` and
     the `runMigrationPipeline` task. One approved fingerprint covers the
     pipeline file, both transfer jobs, the model YAML and the model plan
     fingerprint; each step re-checks its own definition. The declared columns
     of the successful model run are written into the run directory as the
     contract mapping, and a derived publish job points at it, so a previous
     mapping can never be published. Each run has its own directory and a
     report rewritten after each step. Resuming came later (see Pipeline
     resume below); it relies on the latest-run and engine-identity rules
     instead of proof of the engine contents.
   - Data tests (implemented 2026-11-22): `dataTests` on a model, with the
     rules notNull, unique, acceptedValues, relationships, expression,
     rowCount and sql. Each rule is compiled into a failing-rows query and
     only the count is reported, following the no-values rule of the declared
     type check. NULL handling follows dbt and SQL constraints: unique ignores
     keys with a NULL, acceptedValues and relationships ignore NULL,
     expression treats NULL as failing. `severity: warn` reports without
     failing; a query that cannot run always fails and is reported by error
     category only, since driver messages can quote values. Every test runs
     with `modifiedOnly` too, so a changed test is never skipped. The
     pipeline runs them as the DATA_TESTS step between MODELS and PUBLISH.
   - Pipeline resume (decided 2026-11-29): `resumeRun` starts a new run that
     carries over the leading steps of the latest failed run that succeeded
     with unchanged definitions (LOAD, then MODELS with DATA_TESTS) and runs
     the rest with the current, approved definitions. Unlike `dbt retry`,
     which looks only at the previous results, a changed definition is never
     treated as done. Only the latest run, only a FAILED run, and only on the
     engine recorded in its report (`engineIdentity`); `fullRefresh` cannot be
     combined with carried models. PUBLISH always runs.
   - Reloading the engine (decided 2026-11-29): full reloads use the existing
     STAGED_REPLACE with a DuckDB provider, not a new snapshot-diff load.
     Row hashes are computed in Java after reading, so a Teleport-style diff
     would read and transfer every row anyway and save only engine writes.
     DuckDB cannot delete a referenced row in the transaction that deleted
     the referencing rows, so engine tables are created without foreign keys
     (`createForeignKeys: false`); relationships are checked by data tests.
   - Incremental loads (decided 2026-11-29): `targetPreparation: INCREMENTAL`
     with a cursor per table, like a Fivetran or Airbyte cursor sync but with
     a window: the window of the source (a `rowFilter` on the keyset source)
     is staged and verified, then one transaction replaces the target rows at
     or above max(cursor) − lookback, and the rows whose key the stage holds,
     and verifies the window against the stage. Plain upsert was rejected
     because a source row deleted inside the window would fail verification
     on every run. A first version deleted the window and then copied in
     chunks; a failed copy could lose rows, because the copy runs in key order
     and an early row with a recent cursor raised the next bound. The staged
     window keeps the target unchanged on failure, so the bound from the
     target needs no state file. A table without a cursor has the whole table
     as window, which is a full staged replacement. Drafts propose cursors from names and types
     (`TransferIncrementalDefaults`); nothing is inferred at run time.
   - Several load jobs (decided 2026-11-30): `load` takes a list, so tables
     can load differently while `targetPreparation` stays per job. A
     per-table override inside a job was rejected: STAGED_REPLACE and
     INCREMENTAL would share one job's review, execution and retained
     stages. Jobs run in order inside LOAD, each reported under `jobs`; a
     resume carries the leading jobs that succeeded unchanged. A table may
     be loaded by one job only. One job keeps the earlier report and
     fingerprint.
     Jobs read the source in separate snapshots, so related tables belong
     in one job; the pipeline warns about source foreign keys across jobs.
     Splitting tables without a cursor into a STAGED_REPLACE job was
     dropped: an INCREMENTAL job already replaces them whole, in the same
     snapshot and transaction as the windows.
   - Failure messages (decided 2026-11-29): a failed model statement follows
     the same rule as a failed test query. `MigrationModelFailures` reports
     the error kind, exception type, SQLSTATE and error code; the executor
     decides through `describeFailure` which messages name only the SQL and
     can be kept whole (DuckDB: Parser, Syntax, Catalog, Binder, Not
     implemented, Permission). Data errors such as Conversion or Constraint
     errors never show the driver message.
   - Commit rule (decided 2026-11-23): a run builds the selected models in
     dependency order and runs every data test on the same connection in the
     same transaction; it commits only when every model was built and no
     ERROR test failed. Tests may read models built after the tested one
     (relationships, sql), which a per-model commit would get wrong on the
     first run and misjudge against the previous table later. The pipeline
     MODELS step uses the same transaction and reports DATA_TESTS from it.
     A failed test query can abort a DuckDB transaction, so later tests are
     NOT_RUN.
   - Incremental models (decided 2026-11-23, following dbt with two
     additions): `materialized: incremental` merges the staged rows by the
     declared primary key (`INSERT ... ON CONFLICT DO UPDATE`); the SQL selects
     the rows inside `/*if isIncremental*/` and reads its own table through a
     self reference. Additions to dbt: (A) a lineage fingerprint of the model,
     every upstream model and every referenced source definition, recorded as a
     versioned table comment in the build transaction; a missing, unreadable
     or different fingerprint stops the run until `fullRefresh`, so old rows
     computed by old definitions never mix silently, and a full rebuild never
     happens by itself (it could drop rows a source no longer has). SQL is not
     normalized, because comments carry template directives. (C) NULL and
     duplicated keys of the new rows fail before the merge, on the same staged
     rows. Not adopted: declarative lookback (documented as SQL), comparison
     with a full rebuild (expensive and noisy), deletes, microbatch,
     incremental loading. Publishing stays a full STAGED_REPLACE of the model
     tables, so rows merged before a failed publish are published by the next
     run.
   - Retained staging after a failed publish (decided 2026-11-27): dbt drops
     its own temporary relations at the start of the next run and keeps no
     evidence; sqlapp keeps them for an unconfirmed commit. Compromise: the
     pipeline drops the stages of the latest failed publish only when its
     recorded state is settled (not started, rolled back, or committed with a
     failed cleanup), the names follow from the recorded job fingerprint and
     the connection reaches the recorded database. COMMIT_UNCERTAIN and
     ROLLBACK_FAILED still stop for inspection. Implemented as
     `TransferStagedReplacement.releaseSettledStage`.
2. **Types.** Declared columns cover the target types of table models. Still
   open: byte-length targets (lengths are checked in characters), CHAR padding,
   time zones, and declared columns for views.
3. **Tests in configuration.** Expose the existing `MigrationDataTest`
   (not-null, unique, relationships, accepted values, custom SQL) and
   `MigrationFreshnessCheck` in model YAML and run them after a build.
4. **Incremental materialization.** Produce the delta in DuckDB and apply it
   with the existing UPSERT path; then implement the remaining
   `BulkMigrationIncrementalStrategy` values, DELETE_INSERT and FULL_REPLACE
   first.
5. **Target engine.** A second `MigrationModelExecutor` for models that should
   run inside the target database, selected per model.
6. **Documentation and GUI.** Model lineage in the HTML documentation; model
   list, dependency view and preview execution in sqlapp-swing.

## Open points

- Working-file location, memory limit and temporary-directory settings for
  DuckDB are left to the JDBC URL and DuckDB settings for now.
- A run report artifact (per-model status, timings, fingerprints) is not written
  yet; results are available from the command object and the task log.
- Row counts are not collected, to avoid an extra scan per model.

## PostgreSQL implementation status

`PostgresMigrationModelExecutor` and its SPI provider in `sqlapp-core-postgres`
support PostgreSQL 9.5+. They reuse the shared Runner, model plan, fingerprints,
unit/data tests and pipeline. Typed DDL uses the shared Schema model and SQL
factory; staging, catalog preflight, lossless cast checks and UPSERT remain in
the PostgreSQL module. The Runner owns commits. Savepoint rollback removes
TEMP on model failure; run-wide rollback also restores output and lineage.
Selected output metadata (kind, fingerprint, columns, PK and unsafe features)
is fetched in one catalog query and cached for this executor/run/connection.
Incremental merge verifies both staged rows and existing target declarations.
Rebuild uses DROP RESTRICT, not renames. See [PostgreSQL models](../gradle-plugin/migration-models.md#postgresql-models)
for dependencies, restrictions and opt-in real-engine tests. One run still uses
one engine; selecting an engine per model is not implemented.

Some older extension items above are historical: YAML data tests, incremental
UPSERT, pipeline reports and resume are already implemented. Standalone model
execution exposes command results and state. Compilation or skipped integration
tests are not evidence of a successful PostgreSQL run.
