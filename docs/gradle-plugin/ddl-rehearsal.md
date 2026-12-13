# DDL rehearsal

[Documentation index](../README.md) · [Task reference](task-reference.md)

`rehearseDdl` runs a schema change on an empty, disposable database before it
reaches a shared one. It creates the schema before the change, runs the migration
statements one by one, reads the database back and compares it with the schema after
the change. Then it drops what it created.

A rehearsal finds statements that the product or version does not accept, a wrong
order (for example a foreign key before its referenced table) and hand-written SQL
that does not produce the intended schema. It does not find lock times, performance
problems or failures that depend on existing rows: the tables are empty. Use
[live-data checks](ddl-risk-diagnostics.md#live-data-checks) for those.

## Running a rehearsal

```groovy
rehearseDdl {
    beforeSchemaFile = file("schema/before.xml")
    afterSchemaFile = file("schema/after.xml")
    rehearsalEnabled = true
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_REHEARSAL_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_REHEARSAL_USER')
        password = providers.environmentVariable('SQLAPP_REHEARSAL_PASSWORD')
    }
    reportFile = layout.buildDirectory.file("reports/ddl-rehearsal.json")
    markdownReportFile = layout.buildDirectory.file("reports/ddl-rehearsal.md")
}
```

By default the statements are those that `generateDiffSql` would generate, for the
product and version of the connected database. To rehearse hand-written migration
files instead, list them in order:

```groovy
rehearseDdl {
    sqlFiles.from("src/main/resources/db/migration/V2__add_email.sql")
}
```

The files are split into statements with the dialect of the connected database. Each
statement is recorded as `file#n`.

## The rehearsal database

The data source must point to an empty, disposable database. Start one with the
compose files in `sqlapp-docker`, a container in CI or any other throwaway instance.

- Without `rehearsalEnabled = true` the task stops with a configuration error.
- Every schema named in the two Schema XML files must be empty or missing. If any
  table, view, sequence, routine, trigger, type, domain or synonym is found, the task
  stops before running anything and lists the objects. sqlapp never drops an object
  that it did not create.
- A missing schema is created and dropped again at the end.
- The connected product must be the product of the Schema XML; another major version
  is a warning in the report.

After the rehearsal, everything it created is dropped, also after a failure. Set
`keepObjects = true` to keep the objects for inspection.

## Result

| Status | Meaning | Task |
|---|---|---|
| `PASSED` | Every statement ran and the database matches the schema after the change | passes |
| `FAILED` | A statement failed (the rest are `NOT_RUN`), or the database does not match | fails after writing the reports |
| `INDETERMINATE` | The schema before the change could not be created, so the migration was not tried | passes unless `failOnIndeterminate = true` |

The comparison uses the rules of the [schema drift match check](schema-drift.md) and
its policy (`policyFile`). A property that the expected Schema XML leaves unset is
treated as the database default and not compared, and the index that backs an
expected primary key or unique constraint of the same name is not reported as extra.

The JSON report (`artifactType: sqlapp.ddl-rehearsal-report`, `formatVersion: 1`)
keeps the connected product and version, each statement with its source, outcome,
SQLState, message and time, the comparison, the created schemas and the cleanup
result. It keeps no JDBC URL or credentials. The Markdown report shows the first
failing statement and the comparison.

Set `normalizedSchemaFile` to write the schema read back after the migration as
Schema XML: this is how the database itself spells the schema after the change.

## Verified databases

| Database | Versions | Notes |
|---|---|---|
| PostgreSQL | 16 | |
| MySQL | 8.0, 8.4, 9.7 | A schema is a database: the rehearsal creates and drops the databases named in the Schema XML, so the user needs `CREATE` and `DROP` on them |
| MariaDB | 10.11, 11.8 | As for MySQL |
| HSQLDB | in-memory | Used by the automated tests |

The real-database tests run only when their connection is set:
`SQLAPP_TEST_POSTGRES_REHEARSAL_URL`, `SQLAPP_TEST_MYSQL_REHEARSAL_URL` or
`SQLAPP_TEST_MARIADB_REHEARSAL_URL`, each with `_USER` and `_PASSWORD`. Other
databases are not verified yet.

## Options

| Property | Default | Meaning |
|---|---|---|
| `beforeSchemaFile`, `afterSchemaFile` | required | Schema XML before and after the change |
| `rehearsalEnabled` | `false` | Confirms that the data source is a disposable database |
| `sqlFiles` | empty | Hand-written statements to rehearse instead of the generated diff |
| `keepObjects` | `false` | Keeps the created objects |
| `failOnIndeterminate` | `false` | Fails when the schema before the change cannot be created |
| `statementTimeoutSeconds` | none | Timeout of each statement |
| `policyFile` | default policy | Policy of the comparison, as for `checkSchemaDrift` |
| `reportFile`, `markdownReportFile` | none | Reports |
| `normalizedSchemaFile` | none | Schema XML of the database after the migration |

See the [DDL rehearsal design](../development/ddl-rehearsal-design.md) for the
decisions behind the task.
