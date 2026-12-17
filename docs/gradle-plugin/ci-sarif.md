# SARIF reports for CI

`diagnoseDdlRisk` and `checkSchemaDrift` can write a SARIF 2.1.0 report next to the
JSON and Markdown reports. CI systems that read SARIF, such as GitHub code scanning,
then show each finding on the line of the Schema XML that it concerns.

The SARIF report is a view of the same result. The JSON report remains the review
evidence with its fingerprints, and the task still fails the build when the policy
fails.

## Gradle

```groovy
diagnoseDdlRisk {
    beforeSchemaFile = file("schema/before.xml")
    afterSchemaFile = file("schema/after.xml")
    sarifReportFile = layout.buildDirectory.file("reports/ddl-risk.sarif")
}

checkSchemaDrift {
    expectedSchemaFile = file("schema/expected.xml")
    actualSchemaFile = file("build/actual.xml")
    sarifReportFile = layout.buildDirectory.file("reports/schema-drift.sarif")
}
```

In a configuration file the key is `sarifReportFile`, resolved against the file's
directory like the other reports.

File paths in the report are relative to `sarifBaseDirectory`, which is the root
project directory by default. Set it when the Gradle build is not at the root of the
repository that CI checks out:

```groovy
diagnoseDdlRisk {
    sarifBaseDirectory = layout.projectDirectory.dir("..")
}
```

A file outside that directory is written as an absolute `file:` URI.

## What the report contains

| SARIF | Content |
|---|---|
| Rule | Each rule of the ruleset, with its title and default level |
| Result | Each finding, with level `error`, `warning` or `note` from its effective severity |
| Location | The after Schema XML (`diagnoseDdlRisk`) or the expected Schema XML (`checkSchemaDrift`), at the line of the object, or of its table or schema when the object is not in the file |
| Logical location | The qualified name and type of the object |
| Suppression | A finding suppressed by the policy is left out, since it is an accepted risk; the JSON and Markdown reports still list it |
| Indeterminate | A rule that could not decide is a result marked `INDETERMINATE`, at level `error` when the policy fails on indeterminate outcomes and `note` otherwise |
| Invocation | Whether the policy passed, its reasons and the configuration diagnostics |

The category (`automationDetails.id`) is `sqlapp/ddl-risk/` or
`sqlapp/schema-drift/`, so both reports can be uploaded for the same commit.
A run that fails before the result exists, such as on a configuration error, writes
no SARIF report.

## GitHub Actions

Upload the report even when the task failed the build, so that the findings are
shown on the pull request:

```yaml
- name: Diagnose DDL risks
  run: ./gradlew diagnoseDdlRisk
- name: Upload SARIF
  if: always()
  uses: github/codeql-action/upload-sarif@v4
  with:
    sarif_file: build/reports/ddl-risk.sarif
```

The job needs the `security-events: write` permission. Code scanning on a private
repository requires GitHub Advanced Security.

## Example in this repository

The workflow `.github/workflows/diagnostics-sarif.yml` runs both checks on the
fictional schema change in `docs/examples/diagnostics-ci` (`before.xml`, `after.xml`
and the drifted snapshot `actual.xml`). It validates both reports against the
official SARIF 2.1.0 schema and uploads them to code scanning. The example policies
accept one dropped column with a reason, so it is not an alert, and lower the drift
rules to `WARNING`, so that the code scanning check of a pull request that changes
the example does not fail. Run it locally with:

```bash
./gradlew --init-script docs/examples/diagnostics-ci/diagnostics.init.gradle exampleDiagnosticsSarif
```

The reports are written to `build/reports/diagnostics`.

See the [SARIF report design](../development/sarif-report-design.md) for the full
mapping.
