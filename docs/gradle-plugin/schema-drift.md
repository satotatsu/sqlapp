# Schema drift match check

`checkSchemaDrift` checks whether a database still matches the Schema XML that is
supposed to describe it. It compares the expected Schema XML (the contract, usually
kept in the repository) with the actual database, and reports missing objects,
unexpected objects and differing definitions of tables, columns, constraints,
indexes, views, materialized views and sequences.

The actual side is either the metadata of a live database or a Schema XML snapshot
of it. Only metadata is read: no data is read and no DDL or DML is run.

The report is not a guarantee that the database matches. It lists what the rules
compared, what they could not decide and what was out of scope.

This is a different check from the compatibility check of migrations
(`SchemaCompatibilityAnalyzer`), which asks whether a migration can still run and
treats extra objects as compatible. The drift match check asks whether the database
is identical to the contract.

## Minimal example

```groovy
checkSchemaDrift {
    expectedSchemaFile = file("schema/expected.xml")
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    reportFile = layout.buildDirectory.file("reports/schema-drift.json")
    markdownReportFile = layout.buildDirectory.file("reports/schema-drift.md")
}
```

Without a data source, set `actualSchemaFile` to a Schema XML snapshot, for example
one written by `exportSchemaXml`. Setting both is an error. Reading a live database
needs an expected Catalog or Schema XML; only the schemas named in it are read.

The task prints a summary and fails the build after writing the reports when an
unsuppressed finding is `ERROR` (the default policy). The database product and
version come from the inputs; set `databaseProduct` and `databaseVersion` when the
expected Schema XML does not record them.

## Example output

When an actual database is missing an expected column and has an unexpected
index, the console summary reports the policy status, object counts, and each
drifted object:

```text
Schema drift match check (sqlapp.schema-drift v1, PostgreSQL)
  policy: FAILED - unsuppressed ERROR finding(s): 1 (failOnSeverity=ERROR)
  objects: 12 (matched 10, different 0, missing 1, extra 1, name differs 0, out of scope 0)
  rule evaluations: 12 (drift 2, no drift detected 10, indeterminate 0)
  findings: 2 (error 1, warning 1, info 0, suppressed 0)
  ERROR DRIFT001 COLUMN shop.sales.customer.email: Expected column is missing from the actual database.
  WARNING DRIFT002 INDEX shop.sales.customer.idx_tmp_support: Unexpected index exists in the actual database.
```

The Markdown report (`markdownReportFile`) lists each finding with a
ready-to-paste `policy.suppressions` YAML snippet, plus separate sections for
`INDETERMINATE` expressions and out-of-scope object types.

## Rules

| Rule | Condition | Default severity |
|---|---|---|
| `DRIFT001` | An expected object is missing | ERROR |
| `DRIFT002` | The database has an object that is not expected | WARNING |
| `DRIFT003` | Column definition differs: type, length, scale, NOT NULL, identity, generated column, collation | ERROR |
| `DRIFT004` | Column default differs | WARNING |
| `DRIFT005` | Constraint differs: primary key, unique, foreign key, CHECK | ERROR |
| `DRIFT006` | Index differs: columns, order, uniqueness, type, predicate | WARNING |
| `DRIFT007` | View or materialized view definition differs | WARNING |
| `DRIFT008` | Sequence attributes differ (not the current value) | WARNING |
| `DRIFT009` | Same constraint or index under another name | INFO |
| `DRIFT010` | Other property differs, such as comments, storage options or column order | INFO |

Objects are matched by full name; renames are not inferred. A constraint or index
that exists only on one side but has the same definition as exactly one object on
the other side is reported once as `DRIFT009` instead of `DRIFT001` and `DRIFT002`.

Every compared object is recorded. A matching object gets `NO_RISK_DETECTED` from its
rules; a missing or extra object gets `DRIFT001` or `DRIFT002`. The report shows
`RISK_DETECTED` as "drift detected".

### Expression text

Default values, CHECK conditions, view statements and index predicates are compared
as text. Whitespace outside quoted text and parentheses around the whole expression
are ignored; nothing else is normalized. A remaining difference is `INDETERMINATE`,
not drift, because a database often rewrites an expression it was given, for
example `0` into `'0'::integer`. Both texts are recorded. Set
`failOnIndeterminate = true` to fail on such differences. A default that exists on
only one side is drift (`DRIFT004`).

### Out of scope

Routines, triggers, synonyms, types, domains, packages, privileges, users and roles,
tablespaces and partitions are not compared. When such an object differs or exists
on only one side, the report lists it as out of scope with
`UNSUPPORTED_OBJECT_TYPE`, so the difference is visible but not judged. View columns
are derived from the view statement and are not compared.

Catalog or schema names that the expected Schema XML leaves unset, for example the
catalog of a foreign key's referenced table, are not differences.

## Policy and suppressions

The policy, suppressions and failure conditions are the same as for
[DDL risk diagnostics](ddl-risk-diagnostics.md#policy-and-suppressions):

```yaml
failOnSeverity: ERROR
failOnIndeterminate: false
ruleSeverities:
  DRIFT002: ERROR
suppressions:
  - id: dba-monitoring-index
    ruleId: DRIFT002
    target:
      catalog: app
      schema: public
      type: INDEX
      parent: orders
      name: ix_orders_monitoring
    reason: Index added by the DBA team for monitoring
```

Set it with `policyFile`, or under `policy:` in a configuration file. The target of
a finding uses the catalog and schema names of the expected input. The JSON and
Markdown reports include a ready-to-paste suppression for every unsuppressed finding.

## Configuration file

```yaml
expectedSchemaFile: schema/expected.xml
actualSchemaFile: build/actual.xml   # omit to read the task's data source
reportFile: reports/schema-drift.json
markdownReportFile: reports/schema-drift.md
sarifReportFile: reports/schema-drift.sarif   # for CI, see SARIF reports for CI
policy:
  failOnSeverity: ERROR
```

Set only `configFile` instead of the task properties; a setting given both ways is an
error. Connection settings are never read from this file; they always come from the
task's `dataSource`.

## SARIF for CI

`sarifReportFile` writes a SARIF 2.1.0 report that CI systems such as GitHub code
scanning show on the pull request. See [SARIF reports for CI](ci-sarif.md).

## Failures and the JSON report

| Situation | Result |
|---|---|
| Policy failed | Reports written, then `SchemaDriftCommandException` with `POLICY_FAILED` |
| Invalid configuration, both or neither of `actualSchemaFile` and a data source, missing database product | `CONFIGURATION_ERROR` |
| Broken Schema XML, connection or metadata read failure | `INPUT_ERROR` |
| Report cannot be written | `IO_ERROR` |

The JSON report (`artifactType: sqlapp.schema-drift-report`, `formatVersion: 1`)
uses the envelope and fingerprints of the DDL risk report. Its `inputs` record the
expected file with its SHA-256 and the actual source: `SCHEMA_XML` with the file and
its SHA-256, or `DATABASE_METADATA` with the time of reading. The JDBC URL and
credentials are never recorded; the database product and versions are under
`database`.

## Java API

```java
SchemaDriftResult result = SchemaDriftAnalyzer.analyze(expected, actual,
        SchemaDriftOptions.defaults().withPolicy(policy));
if (!result.policyPassed()) {
    result.findings().forEach(finding -> System.out.println(finding.ruleId() + " " + finding.reason()));
}
```

`expected` and `actual` are both a `Catalog`, a `Schema` or a `Table`. The analyzer
compares models only; reading the database is done by `CheckSchemaDriftCommand`.

The design is in the
[schema drift match check design](../development/schema-drift-match-check-design.md).
