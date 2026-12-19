# DDL risk diagnostics and shared report contracts

Status: approved specification; first release implemented 2026-12-12 (see section 13). Approved: 2026-12-05.

This specification was approved after review. The English files in `docs/` are the
source for the user guides written after the implementation, and the Japanese
versions are placed at the matching translation paths.
Type and setting names in this document are proposals for new APIs and do not imply
that such APIs already exist.

## 1. Purpose and the first release

sqlapp is a general database tool, and migration is currently its main use.
DDL diagnostics are not limited to migrations between different database products.

In the first release, given the Schema before and after a change, the user gets a
structured list of changes, DDL risk diagnostics, coverage, suppressions and a
failure decision. The Java API, the command and Gradle use the same analyzer and
policy evaluator. Diagnostics run offline: they neither connect to a database nor
run DDL or DML.

The goal is not a safety guarantee but making it reviewable what was checked, what
could not be checked and what was deliberately allowed. Feature parity with Atlas,
or whether Atlas offers a particular live-data check, is not a premise of this
specification.

## 2. Current implementation and placement

| Current implementation | Confirmed role | Treatment in this specification |
|---|---|---|
| [MigrationAssessment](../../sqlapp-core/src/main/java/com/sqlapp/data/schemas/migration/assessment/MigrationAssessment.java) | `Finding` holds ruleId, severity, evidence, object, reason, action and reference | Keep the public record and enums; add an adapter to the shared contract |
| [VerifyDatabaseMigrationDdlPhasesCommand](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/migration/assessment/VerifyDatabaseMigrationDdlPhasesCommand.java) | Verifies the fingerprints and approval conditions of phased DDL artifacts | Distinct from diagnosing what DDL means. The verifier is not reused as a risk analyzer |
| [GenerateDiffSqlCommand](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/GenerateDiffSqlCommand.java) | Passes the Schema diff to the shared SQL factories and generates SQL | The same diff is the input of the diagnostics. The diff is never reconstructed from the generated SQL text |
| [SchemaCompatibilityAnalyzer](../../sqlapp-core/src/main/java/com/sqlapp/data/schemas/migration/SchemaCompatibilityAnalyzer.java) | Compatibility check centered on tables, columns and primary keys | Its meaning and default behavior are kept. A drift match check is a separate later feature |
| [MigrationSqlInspection](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/migration/schema/MigrationSqlInspection.java) | Preview of SQL statements and batch boundaries | Not presented as semantic SQL analysis or safety diagnostics |
| [PartitionPlanReport](../../sqlapp-core/src/main/java/com/sqlapp/data/db/partition/PartitionPlanReport.java) | Partition-specific JSON/text report | The existing format is kept. A future adapter to the shared contract is anticipated |

The shared diagnostic types live in `sqlapp-core`, outside the migration packages, in
the proposed package `com.sqlapp.data.diagnostics`. DDL-specific changes and rules go
in `com.sqlapp.data.schemas.diagnostics`.
core is required because the shared model is used by several entry points and by the
assessment. YAML/JSON file I/O, report output and the command belong to
`sqlapp-command`. Gradle only exposes lazy properties and calls the command.
The first release adds no new module dependency.

The assessment adapter maps `BLOCKER → ERROR`, `WARNING → WARNING` and `REVIEW → INFO`,
and keeps the original severity and evidence in the provenance.
This mapping is for display and does not change the blocker decision of the existing
assessment. The adapter must not invent "no risk detected" or "indeterminate"
results that the old API does not have.

## 3. Scope and the list of changes

The input of the first release is the Schema before and after a change, for the same
database product with compatible version conditions.
The command reads Schema XML. When the product or version is missing, it must be
given explicitly; contradictions and combinations of different products are
configuration errors. The Java API validates the same input conditions.

From the existing diff representation of the Schema, build a list of `SchemaChange`
entries that keep the full object IDs before and after the change. When SQL is
generated, it uses the same diff and the existing SQL factories.
Support for generating or running SQL must not be inferred from the diagnostics.

The first release diagnoses DROP TABLE, DROP COLUMN, column type and capacity changes,
making an existing column NOT NULL, adding a NOT NULL column, and adding a unique
constraint, primary key or unique index.
Other changes are not dropped from the list; the reason they are out of scope is
recorded. Cases where the model shows for certain that there are no existing rows,
such as constraints in a new table, are not subject to data-dependent risks.

A change explicitly expressed as a rename is kept as a rename.
A DROP and an ADD are never replaced by a rename only because the names are similar.
So that an object missing from the input is not mistaken for a deletion, the report
keeps the caller's statements and notes about the selected scope and the completeness
of the input. The existence of an XML file alone does not guarantee that the whole
database is covered.

Semantic analysis of hand-written SQL is out of scope for the first release.
Any `sqlFiles` can be given as an optional setting and are recorded as out of scope
per file, but SQL alone cannot start a diagnosis. When no file is given, the report
states explicitly that hand-written SQL was not checked.
Statements and changes in those files are not counted as if they had been analyzed.

## 4. Coverage, outcome, severity and evidence

These are separate axes.

| Axis | Values and meaning |
|---|---|
| Coverage | `IN_SCOPE` / `OUT_OF_SCOPE`. The latter requires a reason |
| Outcome | Only in scope: `RISK_DETECTED` / `NO_RISK_DETECTED` / `INDETERMINATE` |
| Severity | `INFO < WARNING < ERROR`. Both the default and the effective value are kept |
| Evidence method | `STATIC_SCHEMA` in the first release. `LIVE_DATA` and `REHEARSAL` can be added later |
| Verification status | `NOT_PERFORMED` / `PASSED` / `FAILED` / `INDETERMINATE`. Live-data verification is always `NOT_PERFORMED` in the first release |
| Execution status | `COMPLETED` / `FAILED`. A policy failure and a processing failure are different |

The unit of judgment is the pair of a change and an applicable rule.
The evaluation of each applicable rule is stored as a `RuleEvaluation`; when a risk is
detected, one or more `DiagnosticFinding` entries are associated with it.
A case that is in scope but cannot be compared, for example because the meaning of a
type's capacity is unknown, is `INDETERMINATE`.
Objects that are not implemented are not counted as diagnosed, which would inflate
the number of indeterminate results.

One change may have a detected risk and an indeterminate result from another rule at
the same time. There is no overall "safe" boolean. `NO_RISK_DETECTED` only means that
nothing was detected within the recorded rules and input conditions.

A finding requires a stable ruleId, a changeId, a structured target ID, the default
and effective severity, evidence, a reason and a recommended action. A reference URL
is optional. The target ID is split into catalog/schema/type/name/parent; a
dot-joined string is never used as an identifier. Ambiguous resolution of short names
is forbidden, and quoting and letter-case rules are preserved.

Data-dependent rules keep `requiresLiveData=true` and the kinds of checks they need.
Detecting a static hazard is not confused with proving a failure on real data.
Future check evidence can store the database identity, the time of the check, the
snapshot/isolation conditions, counts or measured values, and the method of the check.
Row values and sensitive data are not stored by default.

## 5. First-release rules

IDs are never changed or reused after the first release is published. An incompatible
change of meaning gets a new ID.
Artifacts keep the list of rules and each rule's ruleVersion.

| ruleId | Condition | Default severity | Meaning of the static diagnosis |
|---|---|---|---|
| `DDL001` | Dropping an existing table | ERROR | Stored data may be lost. Whether the table is empty is not verified |
| `DDL002` | Dropping an existing column | ERROR | The data of the column may be lost |
| `DDL003` | Narrowing the value range, or changing to another type family | WARNING | Overflow, truncation, information loss or conversion failure depending on the data |
| `DDL004` | Changing an existing column from nullable to NOT NULL | WARNING | May fail if NULLs remain |
| `DDL005` | Adding a unique constraint, primary key or unique index to an existing table | WARNING | May fail depending on duplicates, NULLs and the database's uniqueness rules |
| `DDL006` | Adding a NOT NULL column to an existing table | WARNING (when detected) | Detected, not detected or indeterminate depending on the default/identity classification |

Narrowing is not decided by simply comparing length/scale numbers.
DECIMAL considers the ranges of the integer and fractional parts, strings the length
unit, and numbers the sign and value range.
Start with the type relationships that the shared core can prove; DB-specific types,
unknown units, collation-dependent cases and conversions within the same family under
unknown conditions are `INDETERMINATE`.
A change to a different type family, such as VARCHAR → INTEGER or TIMESTAMP → DATE, is
`RISK_DETECTED`. This does not mean that failure is certain; it means a value-dependent
conversion failure or information loss is possible. When the type family itself cannot
be identified, the result is indeterminate.

DDL005 also covers unique indexes in the Schema model. When the same physical
uniqueness appears both as a constraint and as its backing index, duplicate findings
are avoided based on reliable association information.
For expression and partial indexes the added risk itself is detected, but live-data
verification of expression evaluation, predicates and NULL semantics remains not
performed.

DDL006 uses the following classification; the possibility of locks or rewrites is
separated from this rule.

| default / identity | Outcome | Conditions and limits |
|---|---|---|
| No default, no identity | RISK_DETECTED | Values for existing rows cannot be confirmed |
| Non-NULL constant literal default | NO_RISK_DETECTED | Only when it is statically confirmed to fit the target type. Example: DEFAULT 0 for INTEGER |
| DEFAULT NULL, or a constant that does not fit the type | RISK_DETECTED | Even a constant does not satisfy the NOT NULL or type condition |
| Function, volatile expression or unrecognized expression | INDETERMINATE | The expression is not run to check it. A text that looks like a constant is not treated as one |
| Identity | INDETERMINATE | How existing rows are numbered depends on product and version conditions and is not verified in the first release |
| The type fit or interpretation of the constant is unknown | INDETERMINATE | Implicit casts, SQL mode, character sets and similar are not guessed |

"No risk detected" for a constant default only concerns the values supplied to
existing rows; it does not guarantee that the DDL is supported, the locks or rewrites,
or that it runs successfully.
Explicit renames, known identical types and provable widenings can be "no risk
detected" for the related rules.

Product-specific diagnostics of locks, table rewrites, online DDL and implicit commits
come later; the first-release report lists them explicitly as not checked. Future
product-specific rules belong in the owning dialect.

## 6. Policy and suppressions

Configuration example (proposal, for standalone diagnosis in the first release):

```yaml
beforeSchemaFile: schema/before.xml
afterSchemaFile: schema/after.xml
reportFile: reports/ddl-risk.json
markdownReportFile: reports/ddl-risk.md
policy:
  failOnSeverity: ERROR
  failOnIndeterminate: false
  ruleSeverities:
    DDL003: ERROR
  suppressions:
    - id: remove-legacy-column
      ruleId: DDL002
      target:
        catalog: app
        schema: public
        type: COLUMN
        parent: customer
        name: legacy_code
      reason: Approved removal after the retention period
```

The minimum configuration is the two files, before and after. The JSON/text diagnosis
can be reviewed without a database connection.
`failOnSeverity` is `INFO` / `WARNING` / `ERROR` / `NONE`, ERROR by default.
`failOnIndeterminate` is false by default.
Out-of-scope results are not counted as indeterminate and are not a failure condition
on their own in the first release.
Even in strict use, the report states that failOnIndeterminate alone does not mean
that everything was checked.

A suppression matches by ruleId and the complete structured target ID, and a reason
is required.
The first release offers no globs, no suppression of all rules and no suppression by
arbitrary SQL comments.
Duplicate suppressions for the same ruleId/target, unknown ruleIds, invalid
severities, empty reasons and unknown configuration keys are configuration errors.
Unresolved short names are not guessed. A null in target is not a wildcard but the
exact value, such as an unset catalog.

Suppressions apply only to detected findings. Indeterminate results and processing
errors cannot be suppressed.
A suppressed result stays RISK_DETECTED, and the finding keeps the suppressionId and
the reason.
Severity changes and suppressions do not rewrite the input, the list of changes or
the original evaluation.

A suppression that matched no finding produces a WARNING
`CONFIG_UNUSED_SUPPRESSION`.
This warning cannot be suppressed and fails under the normal severity threshold.
When one suppression matches several findings for the same target and rule, all of
them are recorded.

The JSON/Markdown report gives each finding a copyable suppression YAML fragment
filled with the complete target (with nulls written out) and the ruleId. Names are
quoted and escaped correctly, id is a suggested value that does not collide, and
reason is an empty value for the user to fill in. The report states that it is a
configuration error while unfilled; a reason for allowing it is never invented.

## 7. Summary and failure conditions

The summary states its units and reports each of the following:

- The number of in-scope and out-of-scope changes, and the counts per out-of-scope
  reason.
- The number of rule evaluations and the counts per outcome.
- The number of findings (per effective severity, suppressed and unsuppressed).
- The number of unused suppressions and configuration diagnostics.
- Whether live-data verification was performed.

The numbers of changes, rule evaluations and findings need not match.
Hand-written SQL files are counted separately and are not added to the changes.
The summary must be recomputable from the stored details.

The policy fails when an unsuppressed finding or a configuration warning is at or
above the severity threshold, or when failOnIndeterminate=true and an in-scope
indeterminate result exists.
`NONE` only disables the severity condition; the indeterminate condition applies
independently.

Completion of the diagnosis and the policy result are returned in separate fields.
Even when the policy fails, the details and reports are completed before the command
fails.
The Java diagnostics API does not throw on a policy failure; the result has
policyPassed=false.
The command keeps the result and throws a policy exception, and Gradle turns it into a
build failure.
Where a process entry point exists, success is 0 and a policy failure or execution
failure is non-zero; the exact numbers follow the existing launcher contract. The
JSON failureKind distinguishes them reliably.

Invalid configuration, broken XML, ambiguous identifiers, I/O errors and internal
exceptions are execution failures and are never turned into INDETERMINATE. Only
controlled unsupported conditions are indeterminate.
On an execution failure a failure report with failureKind and the phase is written
when possible, but an incomplete analysis is never treated as COMPLETED. A failure to
write output is also an execution failure and keeps the original exception.
Output paths that collide with input files are rejected, and output uses UTF-8 and
atomic replacement.

## 8. Shared plan/report contract

Not every artifact is merged into one large type. Diagnostics, identifiers,
provenance and envelope conventions are shared, and domain payloads such as
DDL/assessment/partition are kept.

The common fields of new artifacts are artifactType, formatVersion, generatedAt (UTC),
producerVersion, input fingerprints, the configuration fingerprint, ruleset/version,
the target database conditions, the execution status, policyPassed, failureKind,
coverage, summary and findings.
The DDL payload contains the IDs before and after, the changeId and every rule
evaluation.
Future live verification extends this with added fields or a new formatVersion.

Fingerprint normalization investigates and reuses the existing implementation; no
independent canonical JSON scheme is introduced.
[MigrationPlanArtifact](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/migration/schema/MigrationPlanArtifact.java)
does not hash JSON bytes; it joins fields in a fixed order as `length:value;` and passes the
UTF-8 bytes to SHA-256. The formatting of display JSON is separate from the
fingerprint input representation.
This encoding and hashing is shared, with compatibility tests, and used by the new
artifacts too.
The existing length unit, null representation, order and the calculation for old
formatVersions are not changed at all.
For the new types, the field order, list order and the distinction between types and
null are specified as a versioned input contract; if the existing scheme is ambiguous,
the new types' encoding distinguishes the cases. This is kept separate from fixing old
hashes.
A fingerprint is `sha256:` followed by lowercase hex. An artifact's fingerprint covers
all of its content except the field itself, and states what is being approved.
The SHA-256 of an input file and the semantic fingerprint of a model are not
confused.
The first release keeps the SHA-256 of the exact input bytes and does no semantic
normalization.
The report fingerprint, which includes the time, is separate from the input and
configuration fingerprints, which are stable across runs.
A fingerprint is not a signature of authenticity; it is compared with an expected
value kept elsewhere.

The formatVersion and fingerprint calculations of the existing MigrationPlan,
execution report and partition JSON are not changed. The first release implements the
assessment adapter and the new DDL report; other adapters come later. No Schema XML
format change is needed.

## 9. Proposed API and entry points

The high-level entry point is `DdlRiskAnalyzer.analyze(before, after, options)`.
The result gives the list of changes, every evaluation, the findings, the coverage and
the policy result.
Ordinary users are not required to assemble planners, stores or listeners.
The input models are not changed, and the result is immutable.

The proposal adds `DiagnoseDdlRiskCommand` to the command module and
`diagnoseDdlRisk` / `DiagnoseDdlRiskTask` to Gradle. They take one configuration file,
or before/after and an optional policy.
The same setting given twice is an error instead of an ambiguous override.
When the XML records the database product and version, no extra input is needed. When
it does not, `databaseProduct` / `databaseVersion` can be stored once in the
configuration file or the Gradle task.
Information on one side alone is not silently copied to the other; an explicit setting
that applies to both inputs is required.
A contradiction between the XML and the settings is an error. The error for missing
information names what is missing and shows a configuration example.
File handling is gathered in the command, and Gradle uses the appropriate Input/Output
annotations and lazy types.
Diagnostics are not inserted automatically into the default behavior of the existing
migration / generateDiffSql.
Automatic integration with existing commands is added after this standalone path is
complete.

The first release outputs JSON, Markdown and a short console summary.
Every format shows the numbers of out-of-scope, indeterminate and suppressed results,
and that this is not a safety guarantee.
Markdown escapes identifiers and similar text. SARIF output is specified in
[SARIF reports](sarif-report-design.md); posting to pull requests and automatic
approval come later.

## 10. Boundaries of later features

1. Rehearsal and normalization on an isolated development database. Check and reuse
   the capabilities and dependencies of the existing sqlapp-docker; add no Docker
   dependency to core. Specified and implemented in [DDL rehearsal](ddl-rehearsal-design.md).
2. A strict drift match check of the whole database or an explicit scope. It does not
   replace the existing compatibility check.
3. Live-data checks such as NULLs, duplicates, maximum length and convertibility (see section 14).
   The connection is given explicitly, and nothing runs by default.
4. Declarative diffs of reference data, CI/SARIF adapters, and more adapters for
   existing plans and reports. SARIF output is implemented in
   [SARIF reports](sarif-report-design.md).
5. Data-dependent rules for adding CHECK constraints and foreign keys. In the first
   release they are stated as out of scope because the rules are not supported, and
   no conclusion is drawn that existing rows do not violate them.
6. A diagnostics view in Swing using the same high-level API. Not part of the first
   implementation.
7. Integration with shared definitions of default value functions and the dialect
   support table. CURRENT_TIMESTAMP, CURRENT_DATE and similar stay indeterminate in the
   first release; DDL006 is later extended to "no risk detected" only where values for
   existing rows are confirmed for the target product, version and type.
8. Dialect-specific decisions for adding identity columns. Support for the syntax and
   how existing rows are numbered are verified per product and version. The first
   release keeps them indeterminate.

Normalization records the database product/version, encoding, collation, SQL mode,
timezone, extensions and similar. A difference from the production conditions is a
warning, and conditions that cannot be read are shown as unknown.
A successful normalization or rehearsal does not guarantee production lock times or
performance.

## 11. Acceptance criteria and verification

- Verify detected, not detected and indeterminate for each rule with the necessary
  boundary cases, including DECIMAL integer parts, sign, unknown length units, columns
  with default/identity and empty new tables.
- VARCHAR → INTEGER and TIMESTAMP → DATE are detected as risks, and unknown types are
  indeterminate. Verify adding a unique index and the handling of duplicate backing
  indexes.
- Verify every row of the DDL006 default classification table, DEFAULT NULL, constants
  that do not fit the type and function expressions.
- Verify the round trip of the suppression YAML fragment, nulls and quoted names, and
  the rejection of an unfilled reason.
- Verify the product and version given in the XML or in stored settings, and the
  errors for missing or contradicting values.
- A risk and an indeterminate result can coexist for the same change, and the summary
  can be reproduced from the details.
- Hand-written SQL and unsupported objects do not disappear, and out of scope is
  distinguishable from indeterminate.
- Verify quoted names, names containing a dot, overlapping catalog/schema names and
  renames.
- Verify severity changes, keeping suppression reasons and the original diagnosis,
  unused suppressions, unknown rules and duplicate settings.
- The pass/fail results of the API, command and Gradle agree for combinations of
  threshold, indeterminate results and suppressions.
- Execution exceptions do not become indeterminate; verify the failure report, output
  collisions and atomic replacement.
- Verify the JSON round trip, detection of a tampered fingerprint, rejection of an
  unknown formatVersion and Markdown escaping.
- Golden fixture tests are required to show that hashes of existing artifacts,
  including old formatVersions, do not change when the fingerprint code is shared.
  Also confirm that formatting changes of display JSON do not change hashes.
- Verify that the assessment adapter does not change the existing Finding or blocker
  decision.
- First-release tests need no external database. Run the changed core tests, then the
  command, then Gradle.

The implementation updates the task reference, the Java/command guides, a runnable
Gradle example and the matching Japanese translations. Before the first release is
published, the actual public API names and settings are made consistent in the
documentation and tests.

## 12. Verification status of this specification

The existing code and module instructions were read to confirm the placement and
compatibility constraints.
When the specification was written, only this document was added; no work-in-progress
file, public API or artifact format was changed.
The specification itself was not built, tested or run against a database; the
implementation is described in section 13.
This English version is the source, and the Japanese version is its translation.

## 13. First-release implementation status (2026-12-12)

The user guide is [DDL risk diagnostics](../gradle-plugin/ddl-risk-diagnostics.md).

- core: `com.sqlapp.data.diagnostics` (the shared contract and `FingerprintBuilder`),
  `com.sqlapp.data.schemas.diagnostics` (`DdlRiskAnalyzer`, DDL001 to DDL006) and
  `MigrationAssessmentDiagnostics` (the assessment adapter).
- command: `DiagnoseDdlRiskCommand`, YAML configuration, and JSON / Markdown / console
  output.
- Gradle: `diagnoseDdlRisk` / `DiagnoseDdlRiskTask`.
- The fingerprints of `MigrationPlanArtifact` and `MigrationExecutionReport` moved to
  `FingerprintBuilder.addLegacy`. Golden fixture tests confirm that they match the old
  values.

Additions and decisions beyond the specification:

- The schema diff does not infer column renames by default
  (`ColumnRenameDetection.NONE`, decided 2026-12-12). A column whose name changed is
  diagnosed as a DROP + ADD (DDL002 and so on). When SQL generation uses `INFER`, set
  the same value for the diagnostics; an inferred rename is reported as `RENAME_COLUMN`
  with a note asking to confirm the intent. Explicit rename declarations (EXPLICIT) are
  implemented in [explicit column rename declarations](column-rename-declaration-design.md).
  A declared rename has `renameSource: DECLARED` and produces no DDL002.
- Each table of a dropped schema is diagnosed with DDL001.
- Assessment findings with DATABASE evidence are `STATIC_SCHEMA` too, and the original
  value is kept in the provenance (it is catalog information, not a measurement of
  real data).
- `AbstractColumn.equals` did not compare SCALE for types whose `isFixedScale()` is
  true (DECIMAL, NUMERIC and other types with a scale), because the condition was
  inverted. It now uses the same condition as writeXml, so a change of scale alone
  appears in the diff, the generated SQL and DDL003 (2026-12-12).
- Fractional seconds of TIME / TIMESTAMP are kept in length, so DDL003 compares length.

The Japanese translation (`site/translations/ja/`) and the runnable example in
`examples/gradle/` are done. Not yet done: the Swing view and automatic integration
with existing commands.

## 14. Live-data checks (2026-12-12)

Status: implemented 2026-12-12 (see 14.8); the decisions in 14.2 to 14.5 were
approved by the user on 2026-12-12. This section specifies item 3 of section 10. Nothing here changes the
static diagnosis of sections 3 to 7.

### 14.1 Purpose and boundary

A data-dependent finding of DDL003 to DDL006 only says that the change can fail
depending on the data. A live-data check connects to the database that the change will
be applied to and counts the rows that would make it fail. The result fills the
`liveDataVerification` slot of the finding that already exists; it never changes the
static outcome, the evidence method of the rule evaluation or the effective severity.

- Opt-in. Checks run only when a connection is given explicitly. Without one, every
  finding stays `NOT_PERFORMED`, exactly as in the first release.
- Read-only. Only `SELECT COUNT(*)` style queries are run. No DDL or DML, no lock
  statements. The connection is set read-only where the driver allows it, auto-commit
  is turned off and the transaction is rolled back at the end.
- Counts only. Row values, minimum/maximum values and sample rows are never stored.
  The report keeps the SQL text that was run (identifiers only, no data), the counts
  and the conditions of the check.
- A snapshot. `PASSED` means no violating rows were found at the time of the check.
  Rows written after the check, other sessions and replication lag are not covered.
- Whether Atlas or another tool offers similar checks is not stated or compared here.

### 14.2 Checks per rule

The connected database holds the state before the change, so every query uses the
names before the change (`previousTarget` for a rename).

| Rule | Check | `FAILED` when | `PASSED` when | `INDETERMINATE` when |
|---|---|---|---|---|
| DDL004 | `NULL_COUNT`: rows where the column is NULL | count > 0 | count = 0 | never, except the conditions of 14.3 |
| DDL005 primary key | `NULL_COUNT` over the key columns and `DUPLICATE_COUNT` | any NULL key or any duplicate key group | both are 0 | expression or partial definition |
| DDL005 unique constraint / index | `DUPLICATE_COUNT`: key groups with more than one row, split into groups without and with a NULL key column | a duplicate group without NULLs exists | no duplicate group at all | only duplicate groups that contain NULLs exist (the result depends on the product's NULL handling), or an expression / partial index |
| DDL006 | `ROW_COUNT` of the table | count > 0 | count = 0 (empty table) | never, except the conditions of 14.3 |
| DDL003 integer / decimal integer part | `VALUE_RANGE`: rows outside the new range | count > 0 | count = 0 | the new range is not known |
| DDL003 decimal fractional part | `SCALE_LOSS`: rows where `value <> ROUND(value, newScale)` | count > 0 | count = 0 | — |
| DDL003 character length | `MAX_LENGTH`: rows longer than the new length, in characters | count > 0 | count = 0 | the product has no known character length function in this release, or the length unit is not characters |
| DDL003 other cases | `CONVERTIBILITY` (type family change, national to non-national, fractional seconds, binary length, array dimension, approximate numbers) | — | — | always: not supported in this release |

Only findings (`RISK_DETECTED`) are checked. `NO_RISK_DETECTED` and `INDETERMINATE`
rule evaluations are not changed by live data in this release.
DDL001 and DDL002 stay `NOT_PERFORMED`: counting rows there measures how much data
would be lost, not whether the DDL fails, and is left for a later release.

The character length function comes from the dialect resolved from the connection
(`Dialect.getCharacterLengthFunction()`, `null` by default). The PostgreSQL (and
dialects derived from it), MySQL (and MariaDB), H2 and HSQLDB dialects return
`CHAR_LENGTH`. Other products are `INDETERMINATE` with that reason until their
dialect provides a verified function.
Identifiers are quoted with the dialect resolved from the connection, in the same way
as generated SQL.

### 14.3 Conditions, errors and the connected database

- The product name of the connection must match the product of the diagnosis
  (ignoring case); otherwise it is a configuration error and no query is run. A
  different version is recorded as a warning in the check conditions.
- A table or column that does not exist in the connected database is an execution
  failure (wrong database or wrong input), never `INDETERMINATE`.
- A query timeout (`SQLTimeoutException`, from the optional `queryTimeoutSeconds`) is
  a controlled condition: that check is `INDETERMINATE` with the reason. Every other
  `SQLException` is an execution failure.
- The result records the product name and version from the connection, the time of
  the check (UTC), the transaction isolation level and whether read-only was accepted.
  The JDBC URL and the user name are not recorded.

### 14.4 Result and report

`DdlRiskResult` gets a `liveData` part: whether checks ran, the conditions of 14.3 and
one `LiveDataCheck` per executed or skipped check (findingId, ruleId, changeId, check
kind, status, counts, SQL text, reason). The finding's `liveDataVerification` becomes
the combined status of its checks: `FAILED` if any check failed, otherwise
`INDETERMINATE` if any check was indeterminate, otherwise `PASSED`. The evidence of a
check is `LIVE_DATA`; the finding and the rule evaluation stay `STATIC_SCHEMA`.
The summary adds the number of findings per live-data status. The coverage
`liveDataVerification` becomes `PASSED`, `FAILED`, `INDETERMINATE` or `NOT_PERFORMED`
by the same combination over the checked findings.
The JSON report adds the fields to the same formatVersion: a report without a
`liveData` part still reads as "not performed".

### 14.5 Policy

- `failOnLiveDataFailure` (default `true`): an unsuppressed finding whose live-data
  verification is `FAILED` fails the policy, independently of `failOnSeverity`. A
  `FAILED` check is concrete evidence that the change fails on the current data.
- A suppressed finding with a `FAILED` check does not fail the policy; the report shows
  it next to the suppression so the accepted risk can be reviewed again.
- `PASSED` never lowers the severity, removes a finding or passes a policy that the
  static diagnosis fails. Accepting a risk is still done by a suppression with a
  reason.
- A live-data `INDETERMINATE` is not a failure condition and is not counted by
  `failOnIndeterminate`, which keeps its first-release meaning (rule outcomes).

### 14.6 Entry points

- Java: `DdlRiskOptions.withLiveData(LiveDataOptions)` with a `DataSource` and an
  optional query timeout. `DdlRiskAnalyzer.analyze` runs the static diagnosis first and
  the checks after it. The connection is opened once and closed at the end.
- Command: `DiagnoseDdlRiskCommand` accepts a `DataSource` (as other data-source
  commands do) and `liveData: { enabled: true, queryTimeoutSeconds: 60 }` in the
  configuration file. A data source without `enabled: true` is a configuration error,
  so that a connection is never used by accident.
- Gradle: `diagnoseDdlRisk` takes the optional `dataSource` block of the other database
  tasks and `liveDataEnabled` / `liveDataQueryTimeoutSeconds` / `failOnLiveDataFailure`.
  With a data source the task is never up to date.

### 14.7 Tests

Tests use a disposable in-memory HSQLDB database: for each check, rows that make it
`FAILED`, no such rows (`PASSED`), duplicate groups that contain NULLs (`INDETERMINATE`)
and an unsupported length function. Also verify the product mismatch, a missing table
as an execution failure, a timeout as `INDETERMINATE`, that no row values appear in the
report, that the static outcome and severity are unchanged, and the policy rules of
14.5 through the Java API, the command and Gradle.

### 14.8 Implementation status (2026-12-12)

- core: `LiveDataOptions`, `DdlRiskLiveData`, `DdlRiskLiveDataException` and the
  package-private `LiveDataChecks` in `com.sqlapp.data.schemas.diagnostics`;
  `LiveDataCheck` and `DiagnosticPolicy.failOnLiveDataFailure` in
  `com.sqlapp.data.diagnostics`; `FailureKind.DATABASE_ERROR`;
  `Dialect.getCharacterLengthFunction()`.
- `DdlRiskResult.liveData()`, `DdlRiskSummary.findingsByLiveDataVerification()` and
  the `liveData` part of the JSON report (same formatVersion). The configuration
  fingerprint changes only when live data is involved, so earlier fingerprints stay
  the same.
- command: `DiagnoseDdlRiskCommand` now extends `AbstractDataSourceCommand`;
  `liveData` in the configuration file and `failOnLiveDataFailure` in the policy.
- Gradle: `diagnoseDdlRisk` implements the optional `dataSource`.
- Tests use in-memory HSQLDB (core, command and Gradle). No external database was
  used.

## 15. Foreign key and CHECK constraint additions (2026-12-12)

Status: implemented 2026-12-12 (see 15.4); the decisions in 15.1 and 15.2 await
review. This section specifies item 5 of section 10. Until now these
additions were out of scope with `RULE_NOT_IMPLEMENTED`.

### 15.1 Rules

| ruleId | Condition | Default severity | Meaning of the static diagnosis |
|---|---|---|---|
| `DDL007` | Adding a foreign key to an existing table, or changing its columns, referenced table or match option | WARNING | Existing rows whose key has no matching referenced row make the change fail |
| `DDL008` | Adding a CHECK constraint to an existing table, or changing its expression | WARNING | Existing rows for which the expression is false make the change fail |

- A constraint of a new table stays out of scope (`NEW_OBJECT`), as before.
- A constraint that the model records as disabled (`enable` false) or not enforced
  (`enforced` false) is `NO_RISK_DETECTED` with that reason: the database does not
  validate existing rows. Product rules for validating later (such as PostgreSQL
  `NOT VALID` and `VALIDATE CONSTRAINT`) are not modeled and are not inferred.
- A changed foreign key action (`ON DELETE`, `ON UPDATE`) or deferrability alone is
  out of scope (`NO_APPLICABLE_RULE`). Dropping a constraint stays out of scope.
- The ruleset version becomes 2. `CHECK_CONSTRAINT_ADDITION` and
  `FOREIGN_KEY_ADDITION` are removed from the unchecked categories. DDL001 to DDL006
  keep their IDs and versions.

### 15.2 Live-data checks

The checks of section 14 are extended. The queries use the names before the change.

| Rule | Check | `FAILED` when | `PASSED` when | `INDETERMINATE` when |
|---|---|---|---|---|
| DDL007, MATCH SIMPLE or unknown match option | `ORPHAN_COUNT`: rows whose key columns are all non-NULL and have no referenced row (`NOT EXISTS`) | count > 0 | count = 0 | a key column of the referencing table does not exist before the change |
| DDL007, MATCH FULL | `ORPHAN_COUNT` as above, plus rows whose key is partly NULL | count > 0 | count = 0 | as above |
| DDL007, MATCH PARTIAL | — | — | — | always: not supported |
| DDL008 | `CHECK_VIOLATION_COUNT`: rows where `NOT (expression)` is true. A NULL result passes, as in a CHECK constraint | count > 0 | count = 0 | the query fails (see below) |

- When the referenced table is new in the same change, it has no rows: `ORPHAN_COUNT`
  counts the rows whose key is non-NULL (and, for MATCH FULL, partly NULL) instead.
- A key column of the referencing table that does not exist before the change is
  `INDETERMINATE` without a query, as for DDL005.
- The CHECK expression is taken from the Schema model after the change and is run as
  written. It can use product syntax, columns added or renamed by the same change, or
  functions that are not allowed in a query. The table is therefore counted first
  (`SELECT COUNT(*)`, an execution failure when it fails, as in 14.3); a failure of the
  expression query after that is `INDETERMINATE` with the SQL state and message,
  never a pass. A query timeout is `INDETERMINATE` as before.
- The expression runs in the read-only, rolled-back transaction of section 14.
  Expressions are not rewritten or parsed. The report keeps the SQL text, which
  contains the expression but no row values.

The policy rules of 14.5 apply unchanged.

### 15.3 Tests

In-memory HSQLDB: orphans and no orphans for single and composite keys, NULL keys
under SIMPLE and FULL, a new referenced table, PARTIAL as indeterminate, a disabled or
not-enforced constraint as no risk, a CHECK with violations, without violations and
with only NULL results, a CHECK expression that fails to run as indeterminate, and a
missing table as an execution failure.

### 15.4 Implementation status (2026-12-12)

- core: `DdlRiskRules.ADD_FOREIGN_KEY` (DDL007) and `DdlRiskRules.ADD_CHECK` (DDL008),
  ruleset version 2; `DdlRiskAnalyzer` resolves the referenced table in the schema
  before the change; `LiveDataChecks` counts orphans (`NOT EXISTS`) and CHECK
  violations (`WHERE NOT (expression)`).
- No change to command, Gradle or the JSON report format: the new rules and checks
  use the existing fields.
- Tests use in-memory HSQLDB (core). No external database was used.

## 16. Partition attach and detach (2026-12-19)

Status: implemented and verified 2026-12-19 (reviewed and verified on
PostgreSQL 10, 14, 18 and YugabyteDB 2025.2). The schema diff of PostgreSQL
and YugabyteDB now generates `ATTACH PARTITION` for a table that becomes a
partition and `DETACH PARTITION` for one that stops being one, when partitions
are compared (`comparePartitions`). Two rules cover them; the ruleset version
is 3.

| ruleId | Condition | Default severity | Meaning of the static diagnosis |
|---|---|---|---|
| `DDL009` | An existing table becomes a partition | WARNING | Every row is checked against the bound and the attach fails on a row outside it; the partitioned table is locked, and on some products a default partition is scanned for rows of the bound |
| `DDL010` | A partition becomes a table of its own | WARNING | The rows are kept but no longer read or written through the partitioned table; the partitioned table is locked |

- Both are static (`requiresLiveData` false, no live check): counting the rows
  outside a bound needs the typed bound, which the core does not read.
- The change is `ATTACH_PARTITION` or `DETACH_PARTITION`
  (`SchemaChangeKind`); the partition parent property is not reported again as
  an unsupported object.
- Partitions left out of the comparison (the default) are not diagnosed.
- A changed bound or parent stays out of the SQL generation and is not covered
  by these rules.

## 17. Shared partition function (2026-12-19)

Status: implemented 2026-12-19. Placing a new or modified table on a partition
function that is already used by another table (through the same partition
scheme or another scheme referencing the same function, as on SQL Server) is
diagnosed by `DDL011`; the ruleset version is 4.

| ruleId | Condition | Default severity | Meaning of the static diagnosis |
|---|---|---|---|
| `DDL011` | Table is placed on a partition function already used by another table | WARNING | Maintaining the shared partition function (`SPLIT` / `MERGE RANGE`) changes every table on it, and concurrent updates cause deadlocks |

- Static rule (`requiresLiveData` false, no live check).
- The change is `SHARE_PARTITION_FUNCTION` (`SchemaChangeKind`).
- Unrelated edits to a table that was already on the shared function do not
  re-emit `DDL011`.
