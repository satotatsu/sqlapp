# Schema drift match check

Status: draft specification for review (2026-12-12). First release implemented on the same day; see section 9.

Type and setting names in this document are proposals for new APIs and do not imply
that such APIs already exist.

## 1. Purpose

The drift match check answers one question: does a database still match the Schema
that is supposed to describe it? It compares an expected Schema (the contract, usually
Schema XML kept in the repository) with the actual Schema read from the database, and
reports every difference it can prove, every difference it could not judge and every
object it did not check.

It is a separate feature from
[SchemaCompatibilityAnalyzer](../../sqlapp-core/src/main/java/com/sqlapp/data/schemas/migration/SchemaCompatibilityAnalyzer.java).

| | Compatibility check (existing) | Drift match check (this specification) |
|---|---|---|
| Question | Can a migration still run against the live target? | Is the live target identical to the contract? |
| Objects | Tables, columns, primary keys | Tables, columns, constraints, indexes, views, sequences (section 4) |
| Extra objects | Mostly compatible | Drift |
| Result | `COMPATIBLE` / `CONDITIONAL` / `BREAKING` | Shared diagnostics contract |

The existing analyzer, its meaning and its callers
([MigrationSchemaDriftAssessor](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/migration/schema/MigrationSchemaDriftAssessor.java))
are not changed.

Like the DDL risk diagnostics, the result is not a guarantee. `NO_RISK_DETECTED` means
only that the recorded rule found no difference under the recorded conditions.

## 2. Inputs

- Expected: a `Catalog`, `Schema` or `Table`, read from Schema XML by the command.
- Actual: the same kind of object. The command reads it either from a Schema XML
  snapshot (`actualSchemaFile`) or from a live connection through the existing
  metadata readers, as `SynchronizeSchemaCommand` does. Only metadata is read; no data
  is read and no DDL or DML is run.
- The comparison itself is offline and lives in core; the connection is handled only by
  the command.

The scope is the expected objects plus the actual objects in the same containers. When
the expected input is a Schema, extra tables of that schema in the actual database are
compared; other schemas are not read. The report records the scope and states that
objects outside it were not checked.

Expected and actual must be the same database product. A different product is a
configuration error (use the migration assessment for that). Product and version are
taken from the inputs or from `databaseProduct` / `databaseVersion`, with the same rules
as the DDL risk diagnostics. The actual product and version read from a live connection
are recorded in the report.

## 3. Matching and comparison

The comparison uses the existing schema diff (`DbObject.diff` with an `EqualsHandler`),
not new comparison code, so that the drift check and SQL generation agree on what
"equal" means. The default handler is `DefaultSchemaEqualsHandler`, which already
ignores creation times, statistics, row counts and sequence current values.
Partition definitions are skipped by default (`skipPartitionChanges`), because
partition maintenance changes them over time.

Objects are matched by their full name (catalog, schema, parent, name). Renames are not
inferred. When a constraint or index exists only on one side but an object with the
same definition and a different name exists only on the other side, the pair is
reported once as a name difference (DRIFT009) instead of a missing and an extra object.
Pairing is only done when exactly one candidate matches.

Expression text is not normalized in this release. When a default value, CHECK
condition, view statement or index expression differs only as text, sqlapp cannot tell
a real change from the database's own rewriting of the same expression. Such a
difference is `INDETERMINATE` with both texts recorded, not drift. Normalization
through an isolated development database comes later; it can then turn these into
decided outcomes. Users who want such differences to fail set
`failOnIndeterminate: true`.

## 4. Rules

| ruleId | Condition | Default severity |
|---|---|---|
| `DRIFT001` | An expected object is missing in the actual database | ERROR |
| `DRIFT002` | The actual database has an object that is not expected | WARNING |
| `DRIFT003` | Column definition differs: data type, length, scale, NOT NULL, identity, generated column | ERROR |
| `DRIFT004` | Column default differs (text-only difference: INDETERMINATE) | WARNING |
| `DRIFT005` | Constraint differs: primary key, unique, foreign key (columns, referenced table and columns, cascade rules), CHECK (text-only: INDETERMINATE) | ERROR |
| `DRIFT006` | Index differs: columns, order, uniqueness, index type, predicate/expressions (text-only: INDETERMINATE) | WARNING |
| `DRIFT007` | View or materialized view definition differs (text-only: INDETERMINATE) | WARNING |
| `DRIFT008` | Sequence attributes differ (start, increment, min, max, cycle, cache; not the current value) | WARNING |
| `DRIFT009` | Same constraint or index under a different name | INFO |
| `DRIFT010` | Other property of a checked object differs, such as comments or column order | INFO |

DRIFT001 and DRIFT002 apply to every in-scope object type in this list (tables,
columns, constraints, indexes, views, materialized views, sequences).
An object present on both sides produces one `RuleEvaluation` per content rule of its
type (for example DRIFT003, DRIFT004 and DRIFT010 for a column), so a matching object
is recorded as `NO_RISK_DETECTED`, not omitted. An object on only one side is evaluated
by DRIFT001 or DRIFT002; the children of a missing or extra table are not listed one
by one. A finding records the property name and both values.

Out of scope in this release, listed with `OUT_OF_SCOPE` and a reason, never silently
dropped: routines, triggers, synonyms, types, domains, packages, privileges, users and
roles, tablespaces, partitions and other object types. When such an object exists on
only one side or differs, the out-of-scope entry says so, so the user can see that a
difference exists but was not judged.

## 5. Policy, report and failure

The policy, suppressions, failure conditions, execution failures and the JSON/Markdown
report follow the DDL risk diagnostics specification
([sections 6 to 8](ddl-risk-diagnostics-design.md#6-policy-and-suppressions)) without
change: `failOnSeverity` (default ERROR), `failOnIndeterminate` (default false),
`ruleSeverities`, suppressions by ruleId and exact target with a required reason,
unused-suppression warnings, and the separation of policy failure from execution
failure. A failure to connect or read metadata is an execution failure
(`INPUT_ERROR`), never `INDETERMINATE`.

The report is a new artifact type (`sqlapp.schema-drift-report`) with the shared envelope. In
addition to the DDL risk fields it records the source of the actual side (file with its
SHA-256, or connection with product/version and the time of reading, without the
password or URL credentials) and the equals-handler settings. Displays say "drift
detected" for `RISK_DETECTED`; the stored enum value stays the shared one.

## 6. API and entry points

- core: `SchemaDriftAnalyzer.analyze(expected, actual, options)` in
  `com.sqlapp.data.schemas.diagnostics`, returning an immutable `SchemaDriftResult`.
- command: `CheckSchemaDriftCommand` with a YAML configuration
  (`expectedSchemaFile`, `actualSchemaFile` or a data source, `reportFile`,
  `markdownReportFile`, `policy`).
- Gradle: `checkSchemaDrift` / `CheckSchemaDriftTask`, calling the command.

```yaml
expectedSchemaFile: schema/expected.xml
actualSchemaFile: build/actual.xml
reportFile: reports/schema-drift.json
markdownReportFile: reports/schema-drift.md
policy:
  failOnSeverity: ERROR
  failOnIndeterminate: false
  ruleSeverities:
    DRIFT002: ERROR
  suppressions:
    - id: dba-monitoring-index
      ruleId: DRIFT002
      target:
        catalog: null
        schema: public
        type: INDEX
        parent: orders
        name: ix_orders_monitoring
      reason: Index added by the DBA team for monitoring
```

Giving both `actualSchemaFile` and a data source is a configuration error.

## 7. Later work

- Normalization of expected and actual through an isolated development database, so
  that text-only differences become decided outcomes.
- More object types: routines, triggers, synonyms, privileges.
- An option that lets `MigrationSchemaDriftAssessor` also run the match check.
- CI/SARIF output with the other diagnostics (implemented: [SARIF reports](sarif-report-design.md)).

## 8. Acceptance criteria

- Each rule: drift detected, not detected and indeterminate (where it applies).
- Missing and extra objects at every level; name-difference pairing with one and with
  several candidates.
- Text-only expression differences are INDETERMINATE; identical text is
  NO_RISK_DETECTED.
- Out-of-scope object types appear in the report with their reason.
- Suppressions, severity overrides, unused suppressions and the failure conditions
  agree between the Java API, the command and Gradle.
- File input and live input give the same result for the same database (live test on
  the local PostgreSQL used by other integration tests; the other tests need no
  database).
- A connection or read failure is an execution failure with a failure report.

## 9. First-release implementation status (2026-12-12)

The user guide is [Schema drift match check](../gradle-plugin/schema-drift.md).

- core: `SchemaDriftAnalyzer`, `SchemaDriftRules` (DRIFT001 to DRIFT010) and the
  result types in `com.sqlapp.data.schemas.diagnostics`. The database condition
  resolution of the DDL risk diagnostics is shared.
- command: `CheckSchemaDriftCommand`, YAML configuration, and JSON / Markdown /
  console output (`SchemaDriftReport`).
- Gradle: `checkSchemaDrift` / `CheckSchemaDriftTask`, with an optional data source.

Decisions made during the implementation:

- Text comparison ignores only whitespace outside quoted text and parentheses that
  enclose the whole expression; letter case is kept. Statements stored as lines are
  joined with line breaks before comparing.
- A live database is read only for an expected Catalog or Schema, and only the schemas
  named in it. For a Table, use `actualSchemaFile`. A schema the database does not
  have is reported as missing.
- Connection settings are never read from the YAML configuration; they always come
  from the command's data source or the task's `dataSource`. The report records the
  time of reading and the product/version, never the JDBC URL.
- Identity properties (name, catalog, schema, table name) of matched objects are not
  compared. A qualifying catalog or schema name that the expected input leaves unset,
  such as the referenced table's catalog of a foreign key, is not a difference.
- Collation and character set are column definition (DRIFT003). Remarks are DRIFT010.
  Index storage options (table space, compression, partitioning) and the backing index
  name of a constraint are DRIFT010.
- View columns, constraints and indexes of views are derived from the statement and
  not compared. Partition children of an actual table are out of scope.
- DRIFT009 pairing ignores DRIFT010 properties, so a renamed index with a different
  comment is still paired.

Verification: core unit tests, command tests including an HSQLDB database read live
and as a snapshot with the same result, and Gradle task tests. Other products are not
yet verified against a real database.
