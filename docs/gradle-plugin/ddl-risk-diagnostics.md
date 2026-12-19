# DDL risk diagnostics

sqlapp diagnoses the risks of a schema change before it is applied. Give it the
Schema XML before and after the change; `diagnoseDdlRisk` compares the two with
the same schema diff that `generateDiffSql` uses and reports the changes that can
lose data or fail on existing rows. By default no database is read and no SQL is
run; the optional [live-data checks](#live-data-checks) count the rows that would
make a change fail.

The report is review evidence, not a safety guarantee. It lists what the rules
checked, what they could not decide and what was out of scope. Without live-data
checks a detected risk means "this can fail or lose data, depending on the rows",
not "this will fail".

## Minimal example

```groovy
diagnoseDdlRisk {
    beforeSchemaFile = file("schema/before.xml")
    afterSchemaFile = file("schema/after.xml")
    reportFile = layout.buildDirectory.file("reports/ddl-risk.json")
    markdownReportFile = layout.buildDirectory.file("reports/ddl-risk.md")
}
```

The task prints a summary and fails the build after writing the reports when an
unsuppressed finding is `ERROR` (the default policy). The Schema XML files must
record the database product and version, as files exported by `exportSchemaXml`
do. Otherwise set `databaseProduct` and `databaseVersion`; a value recorded in
only one of the two files is not copied to the other.

The [runnable example project](example-project.md) configures `diagnoseDdlRisk`
for a fictional change in `examples/gradle/src/main/ddl-risk/`, with a policy that
accepts the two intended drops.

## Example output

For a schema change that drops `customer.fax_number`, narrows `customer_name`
from `VARCHAR(200)` to `VARCHAR(100)`, and makes `email` `NOT NULL`, the console
summary highlights the policy verdict and every finding:

```text
DDL risk diagnostics (sqlapp.ddl-risk v1, PostgreSQL)
  policy: FAILED - unsuppressed ERROR finding(s): 1 (failOnSeverity=ERROR)
  changes: 3 (in scope 3, out of scope 0)
  rule evaluations: 3 (risk 3, no risk detected 0, indeterminate 0)
  findings: 3 (error 1, warning 2, info 0, suppressed 0)
  hand-written SQL: NOT_ANALYZED
  live data: NOT_PERFORMED
  ERROR DDL002 COLUMN shop.sales.customer.fax_number: Column dropped; existing values will be lost.
  WARNING DDL003 COLUMN shop.sales.customer.customer_name: Column length narrows from 200 to 100.
  WARNING DDL004 COLUMN shop.sales.customer.email: Column becomes NOT NULL; fails if NULL values exist.
```

The Markdown report (`markdownReportFile`) adds a summary table, recommended
action, and a ready-to-paste `policy.suppressions` YAML block for each
unsuppressed finding so reviewers can accept intentional drops with a recorded
reason. See [SARIF reports for CI](ci-sarif.md) to surface these findings on
pull requests.

## Rules

| Rule | Change | Default severity | Meaning |
|---|---|---|---|
| `DDL001` | Existing table dropped | ERROR | Its rows are lost; whether it is empty is not verified |
| `DDL002` | Existing column dropped | ERROR | Its values are lost |
| `DDL003` | Column type narrows or changes type family | WARNING | Values can overflow, be truncated or fail to convert |
| `DDL004` | Existing column becomes NOT NULL | WARNING | Fails while NULL values remain |
| `DDL005` | Unique constraint, primary key or unique index added to an existing table | WARNING | Fails on duplicate (or NULL) keys |
| `DDL006` | NOT NULL column added to an existing table | WARNING | Needs a value for existing rows |
| `DDL007` | Foreign key added to an existing table, or its columns, referenced table or match option changed | WARNING | Fails on rows whose key has no referenced row |
| `DDL008` | CHECK constraint added to an existing table, or its expression changed | WARNING | Fails on rows for which the expression is false |
| `DDL009` | Existing table becomes a partition (only when partitions are compared) | WARNING | Every row is checked against the bound and the attach fails on a row outside it; the partitioned table is locked, and on some products a default partition is scanned |
| `DDL010` | Partition becomes a table of its own (only when partitions are compared) | WARNING | Its rows are kept but no longer read or written through the partitioned table; the partitioned table is locked |
| `DDL011` | Table is placed on a partition function already used by another table | WARNING | Maintaining the shared partition function (`SPLIT` / `MERGE RANGE`) modifies every table on it, and concurrent updates cause deadlocks |

Rule IDs never change or get reused. Each rule evaluation of an in-scope change
has one of three outcomes:

- `RISK_DETECTED`: the rule found a risk and records a finding.
- `NO_RISK_DETECTED`: the rule found nothing under the recorded conditions. This is
  not proof of safety.
- `INDETERMINATE`: the rule cannot decide statically, for example a product-specific
  type, an unknown length unit, `DEFAULT CURRENT_TIMESTAMP` or a new identity
  column.

A change that no rule covers is kept as out of scope with a reason: a new table
(`NEW_OBJECT`), a change such as a nullable column or a dropped index
(`NO_APPLICABLE_RULE`), an EXCLUDE constraint (`RULE_NOT_IMPLEMENTED`) or an
object type such as a view (`UNSUPPORTED_OBJECT_TYPE`). Out-of-scope changes
are not counted as indeterminate. A foreign key or CHECK constraint that the model
records as disabled or not enforced is `NO_RISK_DETECTED`, and a change of the
foreign key actions or deferrability alone is `NO_APPLICABLE_RULE`.

Locking, table rewrites, online DDL, implicit commits and hand-written SQL are not
checked. Files listed in `sqlFiles` appear in the report as not analyzed.

## Policy and suppressions

```yaml
failOnSeverity: ERROR        # INFO, WARNING, ERROR or NONE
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

Set it with `policyFile`, or under `policy:` in a configuration file. The policy
fails when an unsuppressed finding or a configuration diagnostic is at or above
`failOnSeverity`, or when `failOnIndeterminate` is `true` and an in-scope outcome is
`INDETERMINATE`. The two conditions are independent; `NONE` disables only the
first.

A suppression matches one rule and one exact target. `null` or a missing target
part means "not set", never "any". A reason is required. A suppressed finding stays
in the report with its reason and keeps its `RISK_DETECTED` outcome; it only stops
failing the policy. A suppression that matches nothing produces a
`CONFIG_UNUSED_SUPPRESSION` warning. The JSON and Markdown reports include a
ready-to-paste suppression for every unsuppressed finding, with an empty reason
that must be filled in.

## Live-data checks

Live-data checks are opt-in. Configure `dataSource` for the database that the
change will be applied to, in its state before the change, and enable the checks:

```groovy
diagnoseDdlRisk {
    beforeSchemaFile = file("schema/before.xml")
    afterSchemaFile = file("schema/after.xml")
    reportFile = layout.buildDirectory.file("reports/ddl-risk.json")
    liveDataEnabled = true
    liveDataQueryTimeoutSeconds = 60
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
}
```

A `dataSource` without `liveDataEnabled` (or `liveData.enabled` in a configuration
file) is a configuration error, so a connection is never used by accident. With a
data source the task is never up to date.

Only findings of DDL003 to DDL008 are checked, and only with counting queries:

| Rule | Check | Fails when |
|---|---|---|
| `DDL004` | `NULL_COUNT` | a row is NULL |
| `DDL005` | `DUPLICATE_COUNT` (and `NULL_COUNT` for a primary key) | a key value without NULLs occurs twice, or a primary key column is NULL |
| `DDL006` | `ROW_COUNT` | the table has rows |
| `DDL003` | `VALUE_RANGE`, `SCALE_LOSS`, `MAX_LENGTH` | a value is outside the new integer or decimal range, has more fractional digits than the new scale, or is longer than the new character length |
| `DDL007` | `ORPHAN_COUNT` | a key without NULLs (under MATCH FULL, also a partly NULL key) has no referenced row; when the referenced table is new, any such key |
| `DDL008` | `CHECK_VIOLATION_COUNT` | `NOT (expression)` is true for a row; a NULL result passes |

Each check is `PASSED`, `FAILED` or `INDETERMINATE`, and the finding's
`liveDataVerification` combines them (`FAILED` before `INDETERMINATE` before
`PASSED`). `INDETERMINATE` covers repeated keys that contain NULLs (the result
depends on the product's NULL handling), expression and partial indexes, type
family and other conversions, character lengths on a dialect without a verified
length function (PostgreSQL, MySQL, MariaDB, H2 and HSQLDB have one), foreign keys
with MATCH PARTIAL, CHECK expressions that fail to run as a query (the expression
is run as written, after the table itself was counted) and query timeouts. DDL001 and DDL002 stay `NOT_PERFORMED`.

The static diagnosis does not change: outcomes, evidence (`STATIC_SCHEMA`) and
severities stay as they are, and each check is recorded with evidence `LIVE_DATA`.
An unsuppressed finding whose check `FAILED` fails the policy whatever its
severity, unless `failOnLiveDataFailure` is `false`. A suppressed finding does not
fail, but the Markdown report points out the failed check next to the suppression.
`PASSED` never lowers a severity or passes a policy that the static diagnosis
fails: the check is a snapshot, and rows written later are not covered.

The connection is set read-only where the driver allows it, auto-commit is turned
off and the transaction is rolled back. The report keeps the counts, the SQL that
was run, the connected product and version, the time and the isolation level. Row
values, minimum and maximum values, the JDBC URL and the user name are not stored.
A connection to another product is a configuration error; another version is a
warning. A missing table or column and any SQL error other than a timeout are
`DATABASE_ERROR` execution failures.

## Configuration file

Instead of the task properties, set only `configFile`. Relative paths are resolved
against the file's directory; unknown keys are errors.

```yaml
beforeSchemaFile: schema/before.xml
afterSchemaFile: schema/after.xml
reportFile: reports/ddl-risk.json
markdownReportFile: reports/ddl-risk.md
sarifReportFile: reports/ddl-risk.sarif   # for CI, see SARIF reports for CI
databaseProduct: PostgreSQL   # only when the Schema XML does not record it
databaseVersion: "16"
columnRenameDetection: NONE   # NONE (default), INFER or EXPLICIT, as used to generate the SQL
columnRenamesFile: schema/renames.yaml   # declared renames, only with EXPLICIT
sqlFiles: [migrations/V3__manual.sql]
policy:
  failOnSeverity: ERROR
  failOnLiveDataFailure: true   # default
liveData:                       # opt-in, needs the task's dataSource
  enabled: true
  queryTimeoutSeconds: 60
```

A setting given in both the configuration file and a task property is an error;
settings are not merged.

## SARIF for CI

`sarifReportFile` writes a SARIF 2.1.0 report that CI systems such as GitHub code
scanning show on the pull request. See [SARIF reports for CI](ci-sarif.md).

## Failures and the JSON report

| Situation | Result |
|---|---|
| Policy failed | Reports written, then `DdlRiskCommandException` with `POLICY_FAILED` |
| Invalid configuration, missing database product or version, invalid or contradicting rename declarations | `CONFIGURATION_ERROR` |
| Broken or unreadable Schema XML or rename declaration file | `INPUT_ERROR` |
| Live-data connection or query failed, or a table or column is missing in the connected database | `DATABASE_ERROR` |
| Report cannot be written | `IO_ERROR` |

Execution failures are never turned into an indeterminate outcome. When possible a
failure report with `execution.status: FAILED` is written to `reportFile`. Reports
are written atomically in UTF-8, and a report path equal to an input is rejected.

The JSON report (`artifactType: sqlapp.ddl-risk-report`, `formatVersion: 1`)
contains the inputs with their SHA-256 (including `columnRenamesFile`), the ruleset, the database conditions, the
effective policy, coverage, a summary, every change, every rule evaluation, the
findings, the configuration diagnostics and `liveData` (whether the checks ran,
their conditions and every check). The summary can be recomputed from the
details. `reportFingerprint` covers the whole report except itself and changes when
any value changes, but not when the JSON is reformatted; `configurationFingerprint`
stays the same across runs with the same settings.

## Java API

```java
DdlRiskResult result = DdlRiskAnalyzer.analyze(before, after,
        DdlRiskOptions.defaults().withPolicy(policy));
if (!result.policyPassed()) {
    result.findings().forEach(finding -> System.out.println(finding.ruleId() + " " + finding.reason()));
}
```

`before` and `after` are both a `Catalog`, a `Schema` or a `Table`. The API never
throws for a failed policy; it returns `policyPassed() == false`. Add
`.withLiveData(new LiveDataOptions(dataSource, 60))` to run the live-data checks;
`result.liveData()` holds them.

## Notes

- The schema diff does not infer column renames by default, so a renamed column is
  diagnosed as a dropped column (`DDL002`) and an added one. To keep its values,
  declare the rename and use `columnRenameDetection` `EXPLICIT` with
  `columnRenamesFile`, for both `generateDiffSql` and `diagnoseDdlRisk`; see
  [column rename declarations](column-renames.md). A declared rename is reported as
  `RENAME_COLUMN` with `renameSource` `DECLARED` and no `DDL002`. If the SQL is
  generated with `INFER`, set the same value here; inferred renames are reported
  with `renameSource` `INFERRED` and a note to confirm that a rename is intended.
- The diff compares two states of one database. For a migration between products,
  use the [database migration assessment](database-migration-assessment.md).
- The design and later stages are in the
  [DDL risk diagnostics design](../development/ddl-risk-diagnostics-design.md).
