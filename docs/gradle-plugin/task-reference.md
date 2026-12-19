# Gradle plugin task reference

[Task guide](README.md) · [Getting started](getting-started.md) ·
[Custom task examples](custom-tasks-and-migrations.md)

The `com.sqlapp.db` plugin registers the tasks in the first table. Additional
public task types can be registered by a consuming build. Task names and
property names are user-facing API.

Data export and conversion accept `outputFileType = 'PARQUET'`; import detects
`.parquet`. See [Parquet data files](../data/parquet.md) for the supported types,
limitations and an executable task definition. Verified CSV transfer packages
remain a separate format.

“Database effect” describes the task's intended behavior. A read-only task may
still open a connection and execute metadata or SELECT statements. A mutating
task can issue DDL or DML and must be configured with the intended target.

## Tasks registered by `com.sqlapp.db`

Each task belongs to one of these groups, so `gradlew tasks` lists them by
purpose. Use `gradlew tasks --group "sqlapp migration"` to show one group.

| Group | Tasks |
|---|---|
| `sqlapp schema` | `countAllTables`, `exportSchemaXml`, `exportAccessSchemaXml`, `exportSqliteSchemaXml`, `diffSchemaXml`, `generateJavaSchema`, `generateDiffSql`, `diagnoseDdlRisk`, `checkSchemaDrift`, `rehearseDdl`, `generateSql`, `planPartitionMaintenance`, `applyPartitionMaintenance`, `generateHtmlDocs` |
| `sqlapp schema transformation` | `firstNormalForm`, `generateNormalizationPlan`, `columnRuleTransform` |
| `sqlapp migration` | `migration`, `migrationInsert`, `migrationRepair`, `migrationValidate`, `migrationPlan`, `migrationEnvironmentSnapshot`, `compareMigrationEnvironments`, `verifyMigrationExecutionReport` |
| `sqlapp migration assessment` | `assessMigration`, `assessDatabaseMigration`, `assessAccessOracleMigration`, `verifyDatabaseMigrationDdlPhases` |
| `sqlapp bulk migration` | `generateAccessBulkMigrationJobConfiguration`, `validateBulkMigrationTarget`, `executeBulkMigrationJob`, `generateBulkMigrationOperationalReport`, `verifyBulkMigrationEvidence`, `verifyBulkMigrationEvidenceReport`, `generateBulkMigrationJobRepairPlanReport`, `executeBulkMigrationJobRepair`, `verifyBulkMigrationJobRepairEvidence`, `verifyBulkMigrationJobRepairFailureEvidence`, `verifyBulkMigrationJobRepairOutcome`, `verifyBulkMigrationJobRepairOutcomeReport` |
| `sqlapp migration snapshot` | `generateMigrationSnapshotApprovalReport`, `executeMigrationSnapshot`, `verifyMigrationSnapshotReport`, `verifyMigrationSnapshotFailureReport` |
| `sqlapp migration model` | `executeMigrationModels`, `runMigrationPipeline` |
| `sqlapp transfer` | `transferDatabase`, `exportTransferFile`, `importTransferFile`, `compareTransferStaging`, `generateLogicMigrationRequest`, `importLogicMigrationResponse` |
| `sqlapp legacy migration` | `pliSchemaImport`, `cobolSchemaImport`, `extractCobolCsv`, `generateLegacyMigrationContract`, `generatePliCsvExtractor`, `generateLegacyRdbLoader`, `loadLegacyHierarchy` |

Task types registered by a consuming build have no group unless the build sets
one.

| Task name | Task class | Primary configuration | Result | Database effect |
|---|---|---|---|---|
| `assessDatabaseMigration` | `AssessDatabaseMigrationTask` | Required `inputFile`, `targetDatabase`, `targetVersion`, `outputFile`; optional `htmlOutputFile`, fingerprint-bound `mappingFile`, generated `mappingTemplateFile`, review-only `ddlOutputFile` and `ddlPhaseOutputDirectory`; `failOnBlockers` defaults to `true`; `scanData` defaults to `false` | [Database migration assessment](database-migration-assessment.md): Access to Oracle 19c/21c/23ai/26ai or SQL Server 2016/2017/2019/2022; source inventory and target-specific findings as JSON with optional standalone HTML, generated mapping skeleton, resolved target mapping and combined or phase-separated target DDL preview | Offline read-only Access metadata; optional scalar and bounded duplicate/orphan key checks; no linked sources or database connections |
| `verifyDatabaseMigrationDdlPhases` | `VerifyDatabaseMigrationDdlPhasesTask` | Required `directory` produced by `ddlPhaseOutputDirectory`; optional `assessmentReportFile`, expected assessment/manifest/source/mapping fingerprints, target database/version and `verificationReportFile`; `requireDeploymentReady`, `requireDataScan`, `requireRelationshipsCollected`, `requireApprovedFingerprints`, `failOnAssessmentBlockers`, `failOnIncompleteMapping`, `failOnUnresolvedAutoNumberStrategies` and `failOnMappingSemanticDifferences` default to `false` | Verifies all five artifact hashes, exact manifest membership, phase markers and common provenance; optional gates bind approved artifacts and require scanned Access data, relationships, complete mappings, resolved AutoNumber choices and no blockers; reviewed semantic differences remain in the evidence, with an optional zero-difference gate; can atomically write format 2 JSON evidence with effective policies and assessment counts | File-only; no database access |
| `generateAccessBulkMigrationJobConfiguration` | `GenerateAccessBulkMigrationJobConfigurationTask` | Required mapped `assessmentReportFile`, Access `schemaFile` and YAML `outputFile`; optional `jobId`, report paths, `checkpointDirectory`, `leaseOwnerId`, expected assessment and DDL-verification fingerprints, and `ddlVerificationReportFile`; `chunkSize=10000`, `resume=true`, `verification=true`, `operationalReport=true`, `checkpointMode=DATABASE`, `leaseDurationSeconds=300` | Generates an initial-load configuration for `executeBulkMigrationJob`; an optional DDL report gate requires matching deployment-ready verification | File-only; no database access |
| `assessAccessOracleMigration` | `AssessAccessOracleMigrationTask` | Compatibility alias of `assessDatabaseMigration` with `targetDatabase=oracle` fixed; other properties unchanged | Same report and blocker policy as the generic task | Same read-only behavior |
| `assessMigration` | `AssessMigrationTask` | Required `schemaFile`, `targetVersion`, `migrationMethod`, `outputFile`; optional `targetCharacterSet`, `dataSource`; `scanCharacterData` defaults to `false`; scan timeout defaults to 300 seconds; `failOnBlockers` defaults to `true` | [Oracle migration assessment](oracle-migration-assessment.md): inventory, database evidence and review actions as JSON; writes report before blocker failure | File-only when no DataSource; otherwise reads Oracle metadata and optionally character aggregates |
| `countAllTables` | `CountAllTableTask` | `dataSource`, schema/table filters, `outputFormatType` | Row counts on console/output | Read-only |
| `diagnoseDdlRisk` | `DiagnoseDdlRiskTask` | `beforeSchemaFile` and `afterSchemaFile`, or only `configFile`; optional `policyFile`, `reportFile`, `markdownReportFile`, `sarifReportFile`, `sarifBaseDirectory` (root project by default), `databaseProduct`, `databaseVersion`, `columnRenameDetection` (`NONE` by default), `columnRenamesFile` (with `EXPLICIT`), `failOnSeverity` (`ERROR` by default), `failOnIndeterminate` (`false` by default), `failOnLiveDataFailure` (`true` by default), `liveDataEnabled`, `liveDataQueryTimeoutSeconds`, `dataSource` (only with `liveDataEnabled`) and `sqlFiles` | [DDL risk diagnostics](ddl-risk-diagnostics.md): rules DDL001-DDL006 over the schema diff; JSON, Markdown and [SARIF](ci-sarif.md) reports with scope, outcomes, findings and suppressions; optional live-data counts for DDL003-DDL006; fails after writing when the policy fails | File-only by default; with `liveDataEnabled`, read-only counting queries on `dataSource` |
| `checkSchemaDrift` | `CheckSchemaDriftTask` | `expectedSchemaFile` with `actualSchemaFile` or a `dataSource`, or only `configFile` (connection still from `dataSource`); optional `policyFile`, `reportFile`, `markdownReportFile`, `sarifReportFile`, `sarifBaseDirectory` (root project by default), `databaseProduct`, `databaseVersion`, `failOnSeverity` (`ERROR` by default) and `failOnIndeterminate` (`false` by default) | [Schema drift match check](schema-drift.md): rules DRIFT001-DRIFT010 for missing, extra and differing tables, columns, constraints, indexes, views and sequences; JSON, Markdown and [SARIF](ci-sarif.md) reports; fails after writing when the policy fails | Reads metadata only when a data source is set; no data, DDL or DML |
| `rehearseDdl` | `RehearseDdlTask` | `beforeSchemaFile`, `afterSchemaFile`, `dataSource` and `rehearsalEnabled = true`; optional `sqlFiles`, `keepObjects` (`false`), `failOnIndeterminate` (`false`), `statementTimeoutSeconds`, `policyFile`, `reportFile`, `markdownReportFile` and `normalizedSchemaFile` | [DDL rehearsal](ddl-rehearsal.md): creates the schema before the change on an empty, disposable database, runs the generated diff SQL or `sqlFiles` statement by statement, compares the result with the schema after the change and drops what it created; JSON and Markdown reports; fails after writing when a statement fails or the result does not match | Runs DDL on the rehearsal database only; refuses a non-empty target and never drops objects it did not create |
| `planPartitionMaintenance` | `PlanPartitionMaintenanceTask` | `dataSource`, required `policyFile`; optional `outputFile` and `baseTime`; `runDirectory` defaults to `partition-maintenance/runs`; `failOnProblems` defaults to `true` | [Partition maintenance](partition-maintenance.md): partitions to create, expired partitions, tables to archive or drop and issues as JSON and console text; fails after writing when a policy is UNSUPPORTED or VALIDATION_FAILED, or an archive or drop has an error | Read-only; reads the run records |
| `applyPartitionMaintenance` | `ApplyPartitionMaintenanceTask` | `dataSource`, required `policyFile`; optional `approvedPlanFile`; `runDirectory` defaults to `partition-maintenance/runs`; `lockTimeout` `PT3S`, `statementTimeout` `PT30S`; `allowedExpiryOperations` none, `maxClockSkew` `PT5M`, `allowDefaultRowMove` `false` | [Partition maintenance](partition-maintenance.md#applying): creates missing partitions per table in its own transaction, detaches expired partitions, and archives or drops tables that sqlapp detached, when the policy and the task allow it, and records each run; fails unless every table and its expiry, archive and drop succeeded | Creates partitions; detaches, archives and drops only when allowed; drops only with `RESTRICT` |
| `migration` | `MigrationTask` | Shared `migration` extension | Applies pending versioned SQL | Mutates target |
| `migrationValidate` | `MigrationValidateTask` | Shared `migration` extension; existing `sqlDirectory` | Checks recorded up SQL checksums; reports unverified legacy entries | Reads history only; no DDL/DML |
| `migrationPlan` | `MigrationPlanTask` | Shared `migration` extension; existing `sqlDirectory`; optional `outputFile` and `dryRunOutputFile`; `failOnBlockers` defaults to `false` | Lists pending versions and known blockers; optionally writes versioned JSON/review SQL and fails as a CI gate | Reads history and SQL files only |
| `migrationEnvironmentSnapshot` | `MigrationEnvironmentSnapshotTask` | Shared `migration` extension; required `environmentId` and `outputFile` | Writes a fingerprinted snapshot of versioned and repeatable migration state | Reads migration history only |
| `compareMigrationEnvironments` | `CompareMigrationEnvironmentsTask` | At least two `snapshotFiles`; optional `baselineEnvironmentId`, `outputFile`; `failOnDifferences` defaults to `false` | Compares database product/version and migration state; optionally fails as a CI gate | File-only; no database access |
| `verifyMigrationExecutionReport` | `VerifyMigrationExecutionReportTask` | `reportFile`; optional report, plan and database connection fingerprints and `maxReportAgeSeconds`; `requireSuccessful` and `requireAllSelectedCommitted` default to `false` | Verifies report integrity, freshness, approved plan/target identity and optional completion policies | File-only; no database access |
| `migrationInsert` | `MigrationInsertTask` | Shared `migration` extension | Inserts migration-history state | Mutates history table |
| `migrationRepair` | `MigrationRepairTask` | Shared `migration` extension | Repairs migration-history state | Mutates history table |
| `generateBulkMigrationOperationalReport` | `GenerateBulkMigrationOperationalReportTask` | `plan`, `status`, optional maintenance/progress state, `targetFile` | JSON operational report | No database access by the task |
| `generateBulkMigrationJobRepairPlanReport` | `GenerateBulkMigrationJobRepairPlanReportTask` | `plan`, `targetFile` | JSON review artifact | No database access by the task |
| `executeBulkMigrationJobRepair` | `ExecuteBulkMigrationJobRepairTask` | `configurationFile`, `approvedRepairPlanFile`, source and target data sources; optional approved-plan SHA-256, age and byte-size gates plus an evidence-file byte-size gate; configuration, assessment, DDL-verification and fresh target-validation approval gates; concise `repairReportDirectory` or individual execution, failure, post-repair verification and outcome files | Approved repair result, optional replay-count or failure JSON, verification JSON, and unified outcome with artifact provenance | Re-verifies approval and data before writes, verifies repaired data, then can publish the unified result |
| `executeBulkMigrationJob` | `ExecuteBulkMigrationJobTask` | Exactly one of `plan` or `configurationFile`; target `dataSource`; source data source for declarative jobs; optional configuration, assessment, DDL-verification and fresh target-validation approval gates; optional `executionReportFile`, `executionFailureReportFile` and `maxExecutionReportFileSizeBytes` | Migration, checkpoints, mutually distinct success/failure execution reports and optional verification/operational reports with artifact provenance | Mutates target |
| `exportTransferFile` | `ExportTransferFileTask` | Required shared transfer `configurationFile`; source `dataSource`; FILE CSV/TSV/JSONL settings, optional name mapping and output directory in YAML | Unique package with canonical source Schema, original data fields, optional captured/pinned name mapping, actual counts, byte fingerprints and final manifest; always runs, caching disabled | Reads source in one read-only snapshot transaction (SERIALIZABLE, or REPEATABLE READ with snapshot isolation); no target access |
| `transferDatabase` | `TransferDatabaseTask` | Shared `configurationFile`, `sourceDataSource`, target `dataSource`; `allowExecution=false` by default, execution requires `expectedConfigurationFingerprint`; `workspaceDirectory` defaults to `build/sqlapp-transfer/direct` | Captured preparation, `transfer-review.json`, optional `transfer-result.json`; always runs, caching disabled | Reviews only by default; JDBC execution creates requested missing tables, INSERTs and optionally verifies. Keyless tables use non-resumable full-scan INSERT with multiset verification; `CREATE_MISSING_WITH_IDENTITY` optionally adds a target-only PK to new keyless tables. `SCHEMA_ONLY` creates missing table definitions; optional `APPLY_DIFFERENCES` changes existing selected tables. Data-impacting SQL additionally requires YAML `allowDestructiveSchemaChanges=true`; [guide](direct-transfer.md) |
| `compareTransferStaging` | `CompareTransferStagingTask` | Required `resultFile` from an unconfirmed staged replacement, sibling review and plan files, and target `dataSource`; optional `failOnDifference` (default `false`); `workspaceDirectory` defaults to `build/sqlapp-transfer/compare` | Separate `staging-comparison.json` in a new run folder; always runs, caching disabled | Reads the current target and staging in one snapshot. The historical result remains uncertain. [Guide](direct-transfer.md#compare-retained-staging-with-gradle) |
| `generateLogicMigrationRequest` | `GenerateLogicMigrationRequestTask` | Required `sourceSchemaFile` (Oracle Schema XML), `targetSchemaFile` (PostgreSQL Schema XML) and a new `workDir` that must not exist | [AI-assisted database logic migration](../development/ai-database-logic-migration.md): `request/` with manifest, instructions, metadata-only XML and table correspondences, plus `request-state.json`; always runs, caching disabled | File-only; no database or AI connection; inputs are not modified |
| `importLogicMigrationResponse` | `ImportLogicMigrationResponseTask` | Required `workDir` written by `generateLogicMigrationRequest` with the converter output in `response/` | [AI-assisted database logic migration](../development/ai-database-logic-migration.md): new `import/` with a frozen copy of the response, `import.json` evidence, `target-with-logic.xml` and regenerated `logic.sql`; refuses to overwrite an existing `import/`; always runs, caching disabled | File-only; no database or AI connection; the target dialect module must be on the classpath when candidates are accepted |
| `importTransferFile` | `ImportTransferFileTask` | Required `manifestFile`, `expectedManifestFingerprint`, target `dataSource`; explicit `allowExecution=true` (default false); `workspaceDirectory` defaults to `build/sqlapp-transfer/import` | Captured package and pinned name mapping, optional missing-table/target-only PK DDL, mapped INSERT chunks, default verification and `import-result.json`; always runs, caching disabled | May create missing ordinary tables per job, then inserts into empty targets; no source access; see [limits](file-transfer.md) |
| `validateBulkMigrationTarget` | `ValidateBulkMigrationTargetTask` | Required `configurationFile`, source `sourceDataSource` and target `dataSource`; optional `expectedConfigurationFingerprint`, `assessmentReportFile`, `ddlVerificationReportFile`, `targetEnvironmentId` and JSON `reportFile` | Resolves the same declarative plan as execution, verifies supplied approval artifacts, and validates target tables, mapped columns, non-null unique keys and `requireEmptyTarget` without migrating rows | Reads source configuration context and live target metadata/data; optionally writes atomic validation evidence with target database identity; no database mutations |
| `verifyBulkMigrationEvidence` | `VerifyBulkMigrationEvidenceTask` | Required operational and verification reports; optional configuration, assessment, DDL-verification and target-validation files, `expectedTargetEnvironmentId` and JSON `outputFile`; completion, data-match and provenance policies default to `true` | Verifies matching plans, provenance, target environment, success, data equality and supplied artifact fingerprints; optionally writes a format 1 audit artifact | File-only; no database access |
| `verifyBulkMigrationEvidenceReport` | `VerifyBulkMigrationEvidenceReportTask` | Required evidence, operational and verification report files; optional original configuration, assessment, DDL-verification and target-validation files, expected target environment, approved evidence, plan and configuration fingerprints, and `maxEvidenceAgeSeconds` | Revalidates the saved audit artifact against exact source reports, optional original artifacts, approved identities and freshness policy | File-only; no database access |
| `verifyBulkMigrationJobRepairEvidence` | `VerifyBulkMigrationJobRepairEvidenceTask` | Required approved repair plan and either `repairReportDirectory` or repair execution and post-repair verification report files; optional approved-plan file SHA/maximum age, execution-report, post-repair verification, migration-plan, repair-plan and configuration fingerprints and `maxEvidenceAgeSeconds` | Verifies the approved plan SHA, task order, repair execution, successful post-repair comparison, provenance and freshness | File-only; no database access |
| `verifyBulkMigrationJobRepairFailureEvidence` | `VerifyBulkMigrationJobRepairFailureEvidenceTask` | Required approved repair plan and either `repairReportDirectory` or repair failure report file; optional approved-plan file SHA/maximum age, post-repair verification, failure-report and post-verification-report fingerprints, migration-plan, repair-plan and configuration fingerprints, and `maxEvidenceAgeSeconds` | Verifies the approved plan SHA, completed task prefix, failed task or post-verification mismatch, provenance and freshness | File-only; no database access |
| `verifyBulkMigrationJobRepairOutcome` | `VerifyBulkMigrationJobRepairOutcomeTask` | Required approved repair plan; optional `repairReportDirectory` or conventional success, failure, post-repair verification and outcome files plus expected approved-plan/evidence fingerprints, approval/evidence age limits, identity checks and `expectedStatus` | Selects valid failure evidence when present, otherwise validates successful execution and post-repair verification; reports `SUCCEEDED`, `EXECUTION_FAILED` or `VERIFICATION_FAILED`, can atomically write one bounded outcome summary, and can enforce the expected state as a CI gate | File-only; no database access |
| `verifyBulkMigrationJobRepairOutcomeReport` | `VerifyBulkMigrationJobRepairOutcomeReportTask` | Required approved repair plan and either `repairReportDirectory` or saved outcome/source evidence paths; optional expected approved-plan/outcome SHA/status, approval/evidence age limits, plan and configuration identities | Re-runs strict outcome selection and binds every saved field to the authoritative reports, including temporal ordering and freshness | File-only; no database access |
| `generateMigrationSnapshotApprovalReport` | `GenerateMigrationSnapshotApprovalReportTask` | `configurationFile`, `targetFile` | Approval JSON | No database access |
| `executeMigrationSnapshot` | `ExecuteMigrationSnapshotTask` | `configurationFile`, source and target data sources | Atomic SCD2 snapshot and optional reports | Mutates target |
| `verifyMigrationSnapshotReport` | `VerifyMigrationSnapshotReportTask` | `reportFile`, `approvalFile`, optional `configurationFile` | Offline validation | No database access |
| `verifyMigrationSnapshotFailureReport` | `VerifyMigrationSnapshotFailureReportTask` | `reportFile`, `approvalFile`, optional `configurationFile` | Offline failure-artifact validation | No database access |
| `executeMigrationModels` | `ExecuteMigrationModelsTask` | `configurationFile` and a DuckDB, ClickHouse or PostgreSQL `dataSource`; optional `stateFile`, `modifiedOnly`, `unitTestsEnabled`, `testOnly`, `dataTestsEnabled`, `fullRefresh`, `strictReferences`, `targetMappingFile`, `replacement`, `lockTimeout`, `rebuildStructure`, `stepClasspath` | Unit-tested, dependency-ordered tables and views checked by data tests; optional state artifact | Mutates the connected engine; see [Migration models](migration-models.md) |
| `runMigrationPipeline` | `RunMigrationPipelineTask` | Pipeline `configurationFile`, engine `dataSource`, `sourceDataSource` with a load job, `targetDataSource`; `expectedConfigurationFingerprint` and `allowExecution` to execute; optional `resumeRun`, `previewLoad`, `strictReferences`, `replacement`, `lockTimeout`, `rebuildStructure`, `stepClasspath` | Review: the fingerprint to approve. Execution: loaded engine, built models, published tables, a report per run | Review only by default; execution mutates the engine and the target; see [Migration models](migration-models.md#one-job-runmigrationpipeline) |
| `exportSchemaXml` | `ExportSchemaXmlTask` | `dataSource`, `outputDirectory`, optional target and filters | Schema XML | Read-only unless vendor metadata access has side effects |
| `exportAccessSchemaXml` | `ExportAccessSchemaXmlTask` | `inputFile`, `outputFile` | Schema XML | Reads Access file |
| `exportSqliteSchemaXml` | `ExportSqliteSchemaXmlTask` | `inputFile`, `outputFile` | Schema XML | Reads SQLite file |
| `diffSchemaXml` | `DiffSchemaXmlTask` | `originalFile`, `targetFile`; optional `columnRenameDetection` and `columnRenamesFile` ([column rename declarations](column-renames.md)) | Logged schema differences | No database access |
| `generateJavaSchema` | `GenerateJavaSchemaTask` | `classNames`; optional `baselineFile`, `managedScopeFile`, `supplementFiles`, `dropsFile`, `columnRenamesFile` ([Java schema declarations](java-schema.md)) | Schema XML, change SQL, managed scope and report in `build/java-schema` | No database access |
| `generateDiffSql` | `GenerateDiffSqlTask` | `originalFile`, `targetFile`, SQL output properties, `withVersionDown`; optional `columnRenameDetection` and `columnRenamesFile` ([column rename declarations](column-renames.md)) | Versioned difference SQL or console SQL | No database access |
| `generateSql` | `GenerateSqlTask` | `targetFile`, SQL type/options and output properties | Generated SQL files or console SQL | No database access |
| `generateHtmlDocs` | `GenerateHtmlDocsTask` | `targetFile`, `outputDirectory`, optional dictionaries/viewpoints/foreign keys | HTML and ER diagrams | No database access |
| `firstNormalForm` | `FirstNormalFormTask` | `targetFile`, `outputDirectory`, normalization options | Transformed Schema XML and optional mapping | No database access |
| `generateNormalizationPlan` | `GenerateNormalizationPlanTask` | `targetFile`, `outputDirectory`, optional mapping and analysis thresholds | YAML plan and optional preview Schema XML | No database access |
| `columnRuleTransform` | `ColumnRuleTransformTask` | `targetFile`, `rulesFile`, `outputDirectory` | Transformed Schema XML and optional mapping | No database access |
| `pliSchemaImport` | `PliSchemaImportTask` | `configurationFile`, `targetFile`, `outputDirectory` | Schema XML and optional migration mapping | No database access |
| `cobolSchemaImport` | `CobolSchemaImportTask` | `configurationFile`, `targetFile`, `outputDirectory` | Schema XML and optional migration mapping with storage layout | No database access |
| `extractCobolCsv` | `ExtractCobolCsvTask` | `contractFile`, `configurationFile`, `dataFile`, `outputDirectory` | Contract CSV files read from a host data set | No database access; overwrites the CSV files |
| `generateLegacyMigrationContract` | `GenerateLegacyMigrationContractTask` | `mappingFile`, `outputDirectory` | Extraction/load contract | No database access |
| `generatePliCsvExtractor` | `GeneratePliCsvExtractorTask` | `contractFile`, `outputDirectory` | PL/I CSV extraction artifacts | No database access |
| `generateLegacyRdbLoader` | `GenerateLegacyRdbLoaderTask` | `contractFile`, `schemaFile`, `outputDirectory`, database identity/options | Load plan and optional runner template | No database access |
| `loadLegacyHierarchy` | `LoadLegacyHierarchyTask` | `loadPlanFile`, `schemaFile`, `dataSource` | Executes hierarchy load plan | Mutates target |

The source of truth for fixed registration is
[`DbPlugin`](../../sqlapp-gradle-plugin/src/main/java/com/sqlapp/gradle/plugins/DbPlugin.java).

## Shared task properties

All command-backed tasks inherit these properties from `AbstractTask`:

| Property | Gradle type | Purpose |
|---|---|---|
| `runtimeClasspath` | `ConfigurableFileCollection` | Dialects, JDBC drivers, and other runtime implementation classes |
| `debug` | `Property<Boolean>` | Enables command/task diagnostic output where supported |
| `parameters` | `MapProperty<String, Object>` | Command context parameters and placeholders |
| `consoleOutputLevel` | `Property<String>` | Command console-output level |

The Java plugin's resolvable `runtimeClasspath` is added automatically when it
exists. A custom configuration can be added explicitly for builds without the
Java plugin.

## Database connection properties

Tasks implementing `DataSourceTaskProperty` expose `dataSource { ... }`.
Declarative bulk and snapshot tasks may additionally expose a separate
`sourceDataSource { ... }`.

| Property | Gradle type | Purpose/default |
|---|---|---|
| `jdbcUrl` | `Property<String>` | JDBC connection URL |
| `driverClassName` | `Property<String>` | Optional explicit JDBC driver class |
| `username`, `password` | `Property<String>` | Credentials |
| `catalog`, `schema` | `Property<String>` | Optional default catalog/schema |
| `properties` | `ConfigurableFileCollection` | Hikari-compatible configuration files |
| `maximumPoolSize` | `Property<Integer>` | Extension fallback is 5 |
| `minimumIdle` | `Property<Integer>` | Extension fallback is 0 |
| `autoCommit` | `Property<Boolean>` | Optional connection setting |
| `connectionTimeout`, `validationTimeout`, `idleTimeout`, `maxLifetime` | `Property<Long>` | Optional Hikari timing settings |

Explicit extension values are applied after configuration-file values. Keep
credentials outside committed build files.

### Configure a data source from a file

Use the `properties(...)` method inside `dataSource` to load one or more
connection files:

```groovy
tasks.named('exportSchemaXml') {
    dataSource {
        properties file('src/main/config/local/dataSource.properties')
    }
    dumpRows = false
    outputDirectory = layout.buildDirectory.dir('schema')
}
```

The corresponding Java-properties file can contain Hikari property names:

```properties
driverClassName=org.postgresql.Driver
jdbcUrl=jdbc:postgresql://localhost:5432/app
username=app_user
password=local_password
maximumPoolSize=2
minimumIdle=0
```

The loader recognizes `.properties`, Java-properties `.xml`, `.json`, `.yaml`,
and `.yml`. Multiple files can be supplied; their maps are merged in the order
processed. Values assigned directly in the `dataSource` block are applied
after loaded files and therefore override them:

```groovy
dataSource {
    properties file('src/main/config/common/dataSource.yaml')
    properties file('src/main/config/local/dataSource.properties')
    username = providers.environmentVariable('SQLAPP_DB_USER')
    password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
}
```

The same form is used by custom tasks such as `ExportDataTask`,
`ImportDataTask`, and `SqlExecuteTask`. The companion example stores the path
in `gradle.properties` and reuses it:

```properties
dataSourceProperties=./src/main/config/local/dataSource.properties
```

```groovy
dataSource {
    properties "${dataSourceProperties}"
}
```

A missing path, a directory, an unsupported extension or an unreadable file now
stops the task with a message naming the file; earlier versions skipped missing
files silently. Parser errors do not echo file contents. Setting names HikariCP
does not know are still skipped, but are now reported as a build warning.

The desktop application reads the same files with the same rules (shared
`DataSourceConfigFiles` in sqlapp-command), so a connection loaded in a GUI
connection form behaves the same in Gradle. The GUI saves new connection files
as YAML:

```yaml
# src/main/config/sqlserver/dataSource.yaml
driverClassName: com.microsoft.sqlserver.jdbc.SQLServerDriver
jdbcUrl: jdbc:sqlserver://localhost;databaseName=master;encrypt=true
username: sa
passwordEnv: SQLSERVER_PASSWORD
```

#### Supplying the password

Use whichever fits; later options override earlier ones:

| Method | Example | Notes |
|---|---|---|
| In the file | `password: secret` | Simplest; keep such files out of version control |
| Second file | `properties file('config/sqlserver.yaml'), file("${System.getProperty('user.home')}/.sqlapp/sqlserver-secret.yaml")` | Later files override earlier keys, so the shared file can omit the password |
| Environment variable named in the file | `passwordEnv: SQLSERVER_PASSWORD` | Read when the task runs; an unset variable stops the task |
| Environment variable named in the build | `passwordEnv = 'SQLSERVER_PASSWORD'` | Same as above, set on the `dataSource` block |
| Explicit value | `password = providers.environmentVariable('SQLSERVER_PASSWORD')` | Always wins |

`dataSource.<name>` and `dataSourceProperties.<name>` keys (or a nested
`dataSourceProperties:` map in YAML/JSON) become JDBC driver properties, for
example `dataSource.cachePrepStmts=true`.

## Schema and table selection

Database and SQL-generation tasks reuse these list properties:

| Property | Gradle type | Purpose |
|---|---|---|
| `includeSchemas` | `ListProperty<String>` | Include matching schemas |
| `excludeSchemas` | `ListProperty<String>` | Exclude matching schemas |
| `includeTables` | `ListProperty<String>` | Include matching tables |
| `excludeTables` | `ListProperty<String>` | Exclude matching tables |
| `includeObjects` | `ListProperty<String>` | Include matching non-table object targets where supported |
| `excludeObjects` | `ListProperty<String>` | Exclude matching non-table object targets where supported |
| `onlyCurrentCatalog` | `Property<Boolean>` | Limit metadata/action to the current catalog |
| `onlyCurrentSchema` | `Property<Boolean>` | Limit metadata/action to the current schema |

An empty include list normally means “no include restriction.” Exclusions are
then applied by the owning command. Exact name matching and qualification rules
remain database/object specific.

For `exportSchemaXml`, `target` selects the metadata reader and XML root type.
See [Choose the metadata target](schema-sql-and-html.md#choose-the-metadata-target)
for common values, singular versus collection output, and dialect limitations.

## File and directory properties

Common file-processing properties are:

| Property | Gradle type | Purpose |
|---|---|---|
| `targetFile` | `RegularFileProperty` | Primary input or target Schema XML, depending on task |
| `originalFile` | `RegularFileProperty` | Original/baseline Schema XML |
| `directory` | `DirectoryProperty` | Input directory for directory tasks |
| `includes`, `excludes` | `ListProperty<String>` | Gradle file-tree patterns below `directory` |
| `outputDirectory` | `DirectoryProperty` | Generated-file destination |
| `encoding` | `Property<String>` | Text encoding; generated SQL commonly falls back to UTF-8 |
| `csvEncoding` | `Property<String>` | CSV-specific encoding |
| `recursive` | `Property<Boolean>` | Whether file conversion scans recursively |
| `removeOriginalFile` | `Property<Boolean>` | Whether conversion removes its source file |
| `fileDirectory` | `DirectoryProperty` | Supporting resource-file directory |

Property meaning is ultimately defined by the task class. For example,
`targetFile` is an input for SQL generation but an output for some
transformation tasks.

## SQL generation properties

`generateSql` and `generateDiffSql` share:

| Property | Type | Current behavior |
|---|---|---|
| `outputDirectory` | `DirectoryProperty` | Without it, SQL is written to standard output |
| `outputAsMultiFiles` | `Property<Boolean>` | Falls back to `true` |
| `outputFileExtension` | `Property<String>` | SQL filename suffix; current implementation falls back to `.sql` |
| `lastChangeNumber` | `Property<Object>` | Optional initial version number |
| `changeNumberStep` | `Property<Object>` | Falls back to 10 |
| `numberOfDigits` | `Property<Object>` | Falls back to 19 |
| `encoding` | `Property<String>` | Falls back to UTF-8 |
| `schemaOptions` | Nested options | Schema-level DDL behavior |
| `tableOptions` | Nested options | Table/DML behavior |

`generateSql` additionally exposes `sqlType` and schema/table filters.
`generateDiffSql` additionally requires `originalFile` and declares
`withVersionDown` as an input. See
[Schema XML, SQL and HTML tasks](schema-sql-and-html.md) for implementation
limitations around single-file difference output.

## Directory task command-line options

Classes derived from `AbstractDirectoryTask` support these Gradle options in
addition to build-script properties:

```shell
./gradlew <task> --dir path/to/input --include "**/*.csv" --exclude "**/skip-*"
```

`--include` and `--exclude` may be repeated. Patterns are evaluated by the
Gradle file tree rooted at `directory`.

## Migration extension

The registered `migration` task reads the project extension of the same name.

| Property | Type | Purpose |
|---|---|---|
| `dataSource` | Nested configuration | Migration target |
| `sqlDirectory` | `DirectoryProperty` | Version-up SQL |
| `downSqlDirectory` | `DirectoryProperty` | Version-down SQL |
| `setupSqlDirectory` | `DirectoryProperty` | SQL before normal version processing |
| `finalizeSqlDirectory` | `DirectoryProperty` | SQL after normal version processing |
| `fileDirectory` | `DirectoryProperty` | Files referenced by migration SQL/configuration |
| `lastChangeNumber` | `Property<String>` | Optional upper version bound |
| `showVersionOnly` | `Property<Boolean>` | Show current version instead of normal application |
| `withSeriesNumber` | `Property<Boolean>` | Enable series-number behavior |
| `placeholders`, `placeholderPrefix`, `placeholderSuffix` | Properties | Placeholder processing |
| `changeTable` | Nested configuration | Migration-history table and column names |
| `checksumValidation` | `Property<Boolean>` | Default `false`; opt-in checksum recording and validation during migration. Explicit `migrationValidate` checks regardless of this setting |
| `rejectOutOfOrder` | `Property<Boolean>` | Default `false`; reject pending versions below the latest completed migration |
| `rejectNonTransactional` | `Property<Boolean>` | Default `false`; reject migration files selected for non-transactional execution |
| `requireDownMigration` | `Property<Boolean>` | Default `false`; require down SQL for every selected migration |
| `repeatableMigrations` | `Property<Boolean>` | Default `false`; process `R__name.sql` after versioned migrations and rerun it when its checksum changes |
| `expectedPlanFile` | `RegularFileProperty` | Optional `migrationPlan` JSON that must match the execution selected by `migration` |
| `expectedPlanMaxAgeSeconds` | `Property<Long>` | Optional maximum age of `expectedPlanFile`; unlimited when omitted |
| `expectedPlanFingerprint` | `Property<String>` | Optional approved SHA-256 fingerprint required to match `expectedPlanFile` |
| `lockTimeoutSeconds` | `Property<Integer>` | Optional timeout for migration-history lock acquisition |
| `executionReportFile` | `RegularFileProperty` | Optional JSON audit report containing selected/committed versions and failure details |
| `preMigrationSchemaFile` | `RegularFileProperty` | Optional expected live Schema XML; `migration` blocks on breaking drift and `migrationPlan` reports it |

Custom `MigrationDownTask` and `MigrationSeriesDownTask` instances reuse this
extension. See [Custom tasks and versioned migrations](custom-tasks-and-migrations.md).

## Public task types without fixed names

These task classes are available after applying the plugin but are not
registered by `DbPlugin` under a fixed name:

| Task class | Typical purpose | Database effect |
|---|---|---|
| `AvailableFontsTask` | List fonts available to renderers | None |
| `ConvertDataTask` | Convert supported data files | File output; may remove input when configured |
| `ConvertGeneratorConfigTask` | Convert generator configuration formats | File output; may remove input when configured |
| `DropObjectsTask` | Drop selected objects/tables | Mutates target destructively |
| `ExportDataTask` | Export selected table rows | Read-only database; writes files |
| `GenerateDataConfigTask` | Generate data-generator configuration from metadata | Read-only database; writes files |
| `GenerateDataTask` | Generate/load relational test data; optionally preview samples | Mutates target unless `preview=true` |
| `ImportDataTask` | Import data files | Mutates target |
| `MigrationDownTask` | Apply down migrations | Mutates target destructively |
| `MigrationSeriesDownTask` | Apply series-based down migrations | Mutates target destructively |
| `SqlExecuteTask` | Execute SQL text or files | Depends on SQL; may mutate target |
| `SqlQueryTask` | Execute and format a query | Intended read-only use |
| `SynchronizeSchemaTask` | Synchronize a target schema | Mutates target |
| `TableSqlExecuteTask` | Execute generated table-oriented SQL | Mutates target |
| `UpdateDictionariesTask` | Generate or update documentation dictionaries | Writes files; may read metadata when configured |

Register a type with a project-specific name:

```groovy
import com.sqlapp.gradle.plugins.ExportDataTask

tasks.register('exportCustomerData', ExportDataTask) {
    // task properties
}
```

Registration alone does not add the task to `build` or make it depend on
another sqlapp task.

`GenerateDataTask` additionally accepts optional `randomSeed` (`Property<Long>`)
and `baseTime` (`Property<String>`, ISO local date/time, for example
`2026-01-02T03:04:00`). Both are `@Input` properties with no default value.
`countRowsBeforeInsert` (`Property<Boolean>`, `@Input`, convention `true`)
keeps the exact total/percentage display. Set it to `false` to skip count-only
source scans and display processed rows, elapsed time and throughput instead.
It is optional to configure and has no effect on Gradle task caching.

`preview` (`Property<Boolean>`, `@Input`, convention `false`) displays generated
sample values and runtime Java types without executing INSERT or lifecycle SQL.
`previewLimit` (`Property<Integer>`, `@Input`, convention `10`) limits samples
per generator configuration and must be positive in preview mode. Preview skips
count-only scans regardless of `countRowsBeforeInsert`. StartValueSQL and used
Query/File lookups still run; row monitors and commit callbacks do not run.
Preview also displays advisory column diagnostics for explicit NOT NULL/null
mismatches, known character lengths and exact DECIMAL/NUMERIC precision/scale.
Diagnostics do not reject samples or change normal insertion.
See [the executable preview example](../examples/generator-preview/preview.init.gradle)
and [preview behavior and limits](../data/generator-reproducibility.md#preview-generated-values).


`randomSeed` controls RANDOM lookup selection, including weighted selection,
and the random helpers such as `nextAlphaNumeric` and `nextUUID`;
`baseTime` is exposed as `_baseTime` in generator expressions. See
[generator validation and reproducibility](../data/generator-reproducibility.md).


## Safety and caching

Command-backed task implementations are disabled for Gradle build caching by
default. Database state and external checkpoint/lease stores can change without
a corresponding Gradle input change.

Before running a mutating task:

1. inspect the resolved target URL and schema filters;
2. confirm the task's input files and task dependencies;
3. review generated SQL, migration plan, or approval artifact where available;
4. use a disposable database first;
5. retain reports and fingerprints needed for diagnosis and audit.

`--dry-run` shows Gradle task ordering. It does not validate database
credentials, inspect SQL semantics, or simulate database changes.

## Detailed workflow references

- [Schema XML, SQL, and HTML](schema-sql-and-html.md)
- [Custom tasks and versioned migrations](custom-tasks-and-migrations.md)
- [Normalization and legacy migration](normalization-and-legacy-migration.md)
- [Bulk migration](bulk-migration.md)
- [Type-2 snapshots](snapshot.md)
- [Migration reports](migration-reports.md)
- [Runnable example project](example-project.md)

Transform tasks use `replacement = 'AUTO'` by default: PostgreSQL, Aurora
PostgreSQL and AlloyDB use TRUNCATE; YugabyteDB and CockroachDB use DELETE.
Explicit unsupported operations fail before output changes. See
[Migration models](migration-models.md#distributed-postgresql-compatible-engines).
