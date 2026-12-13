# DDL rehearsal on a development database

Status: approved 2026-12-12 (the proposals of section 9); first release implemented
the same day, see section 10.

## 1. Purpose

Static DDL risk diagnostics read only Schema models, and live-data checks only count
rows. Neither runs the DDL. A rehearsal answers a different question: does the
migration actually run on this product and version, in this order, and does the
database end up matching the Schema after the change?

A rehearsal builds the schema before the change in an isolated, disposable database,
runs the migration DDL there statement by statement, reads the result back and
compares it with the Schema after the change. It is item 1 of section 10 of
[DDL risk diagnostics](ddl-risk-diagnostics-design.md).

## 2. What a rehearsal shows and does not show

| Shows | Does not show |
|---|---|
| Syntax and support of each statement on the connected product and version | Lock duration, rewrite time or performance on production volumes |
| Statement order and dependencies (for example a foreign key before its referenced table) | Failures that depend on existing rows: use live-data checks |
| Whether the database after the migration matches the Schema after the change | Behavior under concurrent sessions |
| How the database spells expressions, defaults and types after a round trip | Differences between the rehearsal database and production settings, beyond what is recorded |

A successful rehearsal is evidence for the recorded conditions only. It never lowers
the severity of a static finding.

## 3. Disposable target

The rehearsal target is given explicitly as a data source and is never inferred.

- Rehearsal runs only with `rehearsalEnabled` set. Without it the command stops
  with a configuration error, as for live-data checks.
- Before anything runs, every schema that the Schema before the change names must be
  empty in the target: no tables, views, sequences, routines, triggers or types that
  the dialect reader can see. A non-empty schema is a configuration error that lists
  the objects found. sqlapp never drops objects that it did not create.
- A schema that does not exist is created and recorded, so that cleanup can drop it.
- The connected product must match the product of the Schema models, as for
  live-data checks; another major version is a warning.

Starting the database is not part of sqlapp-core. The compose files in
`sqlapp-docker` or any other disposable instance can be used; no Docker dependency
is added to core, command or the Gradle plugin.

## 4. Steps

| Step | What happens | A failure is |
|---|---|---|
| `CHECK_TARGET` | Product, version and emptiness checks of section 3 | a configuration error |
| `CREATE_BEFORE` | The Schema before the change is created with the shared SQL factories | a setup failure: the rehearsal is `INDETERMINATE` |
| `APPLY` | The migration statements run one by one with auto-commit | a rehearsal failure (`FAILED`) |
| `READ_BACK` | The dialect reader reads the target schemas | an execution failure |
| `COMPARE` | `SchemaDriftAnalyzer` compares the Schema after the change (expected) with the schema read back (actual) | — |
| `CLEANUP` | Objects and schemas created by the rehearsal are dropped in reverse order | an execution failure, reported after the result |

The migration statements are, by default, the statements that `generateDiffSql`
generates for the two Schema models. When `sqlFiles` is given, those files are
rehearsed instead, split with the existing SQL splitter, in the order given; each
statement's source is `file#n`. Generated statements use the dialect of the connected
database, so they match its product and version; the inputs are not changed. Both
cases record each statement's text, outcome, SQLState, message and elapsed time.
`APPLY` stops at the first failing statement; later statements are recorded as
`NOT_RUN`.

Tables are created empty. Data-dependent failures are the job of live-data checks
(section 14 of the DDL risk design); seeding rows is later work.

Cleanup runs even after a failure. `keepObjects: true` skips it for inspection; the
report then lists what was left.

## 5. Result

```text
DdlRehearsalResult
  status: PASSED | FAILED | INDETERMINATE
  database: product, version, observed conditions (encoding, collation, time zone when readable)
  statements: [index, source (GENERATED | file:line), sql, outcome (SUCCEEDED | FAILED | NOT_RUN), sqlState, message, elapsedMillis]
  drift: SchemaDriftResult of COMPARE (absent when APPLY failed)
  createdObjects, cleanup: DROPPED | KEPT | FAILED
```

- `PASSED`: every statement succeeded and `COMPARE` found no drift at or above the
  drift policy threshold.
- `FAILED`: a statement failed, or `COMPARE` found such drift.
- `INDETERMINATE`: `CREATE_BEFORE` failed, so the migration could not be tried.

Evidence is `REHEARSAL`. The JSON report keeps the statements and SQL text but no row
values (there are none) and no JDBC URL or user name. A Markdown report shows the
first failing statement and the drift findings.

Policy: the task fails after writing the reports when the status is `FAILED`, or when
it is `INDETERMINATE` and `failOnIndeterminate` is true (false by default).

## 6. Normalized schema

The schema read back after `APPLY` is the database's own spelling of the Schema after
the change. With `normalizedSchemaFile` it is written as Schema XML. A later release
of `checkSchemaDrift` can compare production with this file instead of the
hand-written Schema, so that text-only expression differences become decided
outcomes (section 7 of the drift design).

## 7. Entry points

- core: `DdlRehearsal.run(before, after, DdlRehearsalOptions)` with a `DataSource`,
  optional statements and policy, returning `DdlRehearsalResult`. Product-specific
  behavior stays in the dialect (SQL factories, reader); core has no product
  conditionals.
- command: `RehearseDdlCommand`, with properties (`beforeSchemaFile`,
  `afterSchemaFile`, `sqlFiles`, `rehearsalEnabled`, `keepObjects`,
  `failOnIndeterminate`, `statementTimeoutSeconds`, `policyFile`, reports and
  `normalizedSchemaFile`). A YAML configuration file is later work.
- Gradle: `rehearseDdl` in the `sqlapp schema` group; never up to date.

## 8. Tests

- In-memory HSQLDB: passing generated diff, a failing statement and `NOT_RUN`,
  hand-written `sqlFiles`, drift after a hand-written file that misses a change,
  non-empty target rejected, missing schema created and dropped, cleanup after
  failure, `keepObjects`, product mismatch.
- PostgreSQL in the cloud environment (local service) for one end-to-end case,
  including the normalized schema file. No external or production database.
- MySQL and MariaDB in the cloud environment (local service and Docker): foreign keys,
  indexes, changed, dropped and added columns, unique and check constraints, added
  and dropped tables, a declared column rename and a failing statement.

## 9. Decisions

Approved by the maintainer on 2026-12-12:

1. Disposable target: empty schemas are required; existing objects are never
   dropped.
2. Statements: the generated diff by default, `sqlFiles` instead when given.
3. Cleanup by default; `keepObjects` keeps the objects.
4. Empty tables in the first release; seeded rows are later work.

## 10. Implementation status (2026-12-12)

- core: `DdlRehearsal`, `DdlRehearsalOptions`, `DdlRehearsalResult` and
  `DdlRehearsalException` in `com.sqlapp.data.schemas.diagnostics`.
- The comparison uses `SchemaDriftAnalyzer` with the new option
  `SchemaDriftOptions.unsetExpectedMatches`: a property that the expected Schema
  leaves unset (null, or an empty collection or map, also inside modified children
  such as the columns of a constraint) is treated as the database default, and the
  index that backs an expected primary key or unique constraint of the same name is
  not extra. `checkSchemaDrift` keeps the strict default.
- Cleanup drops the objects of each target schema in repeated passes until none is
  left, then drops the schemas the rehearsal created.
- command: `RehearseDdlCommand`, `DdlRehearsalReport` (JSON
  `sqlapp.ddl-rehearsal-report` format 1, Markdown, console text) and
  `DdlRehearsalCommandException`. Gradle: `rehearseDdl`, never up to date.
- Tests: in-memory HSQLDB (core via `sqlapp-core-hsql`, command, Gradle) and
  PostgreSQL 16 in the cloud environment
  (`PostgresDdlRehearsalIntegrationTest`, enabled by
  `SQLAPP_TEST_POSTGRES_REHEARSAL_URL`). No external or production database.
- Found while testing on PostgreSQL: SQL generated from a Schema model whose product
  version does not resolve to the PostgreSQL dialect failed in
  `PostgresAlterTableFactory`. Fixed on 2026-12-12: a missing minor version resolves
  to the product, and the registry keeps its dialect.

## 11. Verification on MySQL and MariaDB (2026-12-13)

- `MySqlDdlRehearsalIntegrationTest` and `MariadbDdlRehearsalIntegrationTest`
  (enabled by `SQLAPP_TEST_MYSQL_REHEARSAL_URL` and
  `SQLAPP_TEST_MARIADB_REHEARSAL_URL`) passed on MySQL 8.0.46, 8.4.13 and 9.7.4 and on
  MariaDB 10.11.14 and 11.8.10. A schema is a database there; the rehearsal creates and
  drops the databases named in the Schema XML.
- Found: `DbObjectDifferenceCollection.toMap` failed with a NullPointerException for an
  added object (it read the name of the missing original), which broke the MySQL diff
  SQL as soon as a table gained an index or constraint. Fixed in core.
