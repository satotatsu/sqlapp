# SARIF reports for diagnostics

Status: implemented for `diagnoseDdlRisk` and `checkSchemaDrift`.

## 1. Purpose

The DDL risk diagnostics and the schema drift match check already write JSON,
Markdown and a console summary. CI systems such as GitHub code scanning read the
Static Analysis Results Interchange Format (SARIF) 2.1.0 instead. A SARIF report lets
a pull request show each finding next to the Schema XML it concerns, without a custom
script.

SARIF is an additional output. The JSON report stays the review evidence with its
fingerprints; the SARIF report is a view of the same result and has no fingerprint of
its own. The policy result (pass or fail of the task) does not change.

## 2. Entry points

- `DiagnoseDdlRiskCommand` and `CheckSchemaDriftCommand` get `sarifReportFile`.
- The YAML configuration files accept `sarifReportFile`, resolved against the
  configuration file like the other report paths.
- The Gradle tasks `diagnoseDdlRisk` and `checkSchemaDrift` get `sarifReportFile`.
- `sarifBaseDirectory` sets the directory that artifact paths are relative to. It is an
  environment setting, so it may be used together with `configFile`. The command
  defaults to the working directory; the Gradle tasks default to the root project
  directory, which is usually the repository root that CI uploads from.

The same file must not be given for two outputs or as an input, as for the other
reports.

A run that fails before the result exists (configuration, input or database error)
writes no SARIF file; the JSON failure report and the exception carry the error.
A policy failure still writes the SARIF report, then fails the build.

## 3. Mapping

One SARIF run per report.

| SARIF | Source |
| --- | --- |
| `tool.driver.name` | `sqlapp` |
| `tool.driver.version` | producer version (`unknown` when not packaged) |
| `tool.driver.rules` | ruleset rules: `id`, `shortDescription` = title, `defaultConfiguration.level`, `properties.ruleVersion`, `requiresLiveData`, `liveDataChecks` |
| `automationDetails.id` | `sqlapp/ddl-risk/` or `sqlapp/schema-drift/`, so both reports can be uploaded for one commit |
| `originalUriBaseIds.SRCROOT` | `sarifBaseDirectory` |
| `invocations[0].executionSuccessful` | `true`; a policy failure is a result, not a tool failure |
| `invocations[0].properties` | `policyPassed`, `policyReasons` |
| `invocations[0].toolConfigurationNotifications` | configuration diagnostics such as unused suppressions |
| `properties` of the run | ruleset id and version, summary counts, notice |

### 3.1 Findings

Every unsuppressed finding becomes a result.

- `ruleId`, `ruleIndex`.
- `level` from the effective severity: ERROR to `error`, WARNING to `warning`, INFO to
  `note`.
- `message.text`: the target display name, the reason and the action.
- `partialFingerprints["sqlappTarget/v1"]`: SHA-256 of the rule id and the target
  (catalog, schema, type, parent, name). It stays the same when unrelated lines of the
  file move, so code scanning keeps the alert open instead of reopening it.
- A finding suppressed by the policy is not a result. It is an accepted risk, not an
  alert, and GitHub code scanning opens an alert even for a result that carries an
  accepted SARIF `suppressions` entry (verified on this repository). The JSON and
  Markdown reports list it, and the run summary counts it in `suppressedFindings`.
- `properties`: finding id, change or item id, evidence, default severity and the
  live-data verification status.

### 3.2 Indeterminate outcomes

An in-scope `INDETERMINATE` evaluation becomes a result of its rule with message
"Could not decide: ..." and `properties.outcome = INDETERMINATE`. Its level is `error`
when the policy fails on indeterminate outcomes and `note` otherwise, so the alert
matches what fails the build. `NO_RISK_DETECTED` evaluations are not results.

### 3.3 Locations

Findings concern database objects, not lines of SQL. Each result points to the Schema
XML that a reviewer edits:

- DDL risk: the after Schema XML (`afterSchemaFile`).
- Schema drift: the expected Schema XML (`expectedSchemaFile`).

The region is the line of the element for the target. The locator reads the XML once
with StAX and follows the `catalog`, `schema`, `table` and `view` / `sequence`
elements by their `name`. A column, index or constraint is found among the elements
of its table. When the object is not in the file (for example a dropped column), the
nearest enclosing object is used (table, then schema, then catalog); when nothing
matches, line 1. A name that is not given in the target matches any name.

`logicalLocations` holds the fully qualified name and the target type in lower case,
so the object is named even when the line is only approximate.

The URI is relative to `SRCROOT` when the file is under `sarifBaseDirectory`, with
`/` as separator. Otherwise it is an absolute `file:` URI without a base id.

## 4. Not included

- The rehearsal (`rehearseDdl`) SARIF report. Its drift part can reuse this writer
  later.
- Posting comments to pull requests and automatic approval.
- Locations in SQL files.

## 5. Tests

- The level, fingerprint and indeterminate mappings; suppressed findings left out.
- The locator: table, column, constraint, missing object falling back to its table,
  unknown object to line 1.
- Relative and absolute URIs.
- The command writes the SARIF report with a policy failure and rejects a SARIF path
  equal to another output or an input.
- The configuration file key and the Gradle property.
- The output is valid JSON with `version` `2.1.0` and the required properties.
