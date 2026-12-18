# Runnable Gradle example project

[Task guide](README.md) · [Getting started](getting-started.md)

The in-repository
[`sqlapp-gradle-example`](../../examples/gradle/README.md)
is the runnable configuration for this plugin. Its
[`build.gradle.kts`](../../examples/gradle/build.gradle.kts)
contains both the tasks registered by `com.sqlapp.db` and custom task-type
registrations. Use it as a working catalog; copy only the blocks needed by
your project. The project lives in `examples/gradle/` and remains an independent build.
Both the plugin and dialect use the pinned `sqlappVersion` property.
See its README for local artifact development and the local sample database.

## Project configuration

[`gradle.properties`](../../examples/gradle/gradle.properties)
selects the database family, JDBC driver, schema export level, default encoding,
and the path to the local data-source properties file:

```properties
db=hsql
jdbc_driver=org.hsqldb:hsqldb:2.7.4
schema_level=catalog
dataSourceProperties=./src/main/config/local/dataSource.properties
defaultEncoding=UTF-8
```

`db` becomes the suffix of `com.sqlapp:sqlapp-core-${db}`. Supported values
listed by the example are `db2`, `derby`, `firebird`, `h2`, `hsql`, `mariadb`,
`mysql`, `oracle`, `postgres`, `saphana`, `sqlite`, `sqlserver`, and `sybase`.
Set a matching JDBC artifact in `jdbc_driver`.

The referenced `src/main/config/local/dataSource.properties` is local
configuration. Create it for the selected database and keep credentials out of
version control. The task blocks call `dataSource.properties(...)`, so one
connection file is reused by schema export, migration, data movement, and test
data generation.

## Workflow map

| Goal | Example tasks | Detailed guide |
|---|---|---|
| Export database metadata | `exportSchemaXml` | [Schema model](../schema-model.md) |
| Compare snapshots and create migration SQL | `diffSchemaXml`, `generateDiffSql`, `generateSql` | [Schema diff](schema-sql-and-html.md) |
| Check a schema change for data loss and failure risks | `diagnoseDdlRisk` (sqlapp 0.94.0 or later) | [DDL risk diagnostics](ddl-risk-diagnostics.md) |
| Apply versioned SQL | `migration`, custom `migrationDown` | [Migration](versioned-migrations.md) |
| Assess an Access migration and verify generated DDL | `assessDatabaseMigration`, `verifyDatabaseMigrationDdlPhases` | [Database migration assessment](database-migration-assessment.md) |
| Generate database documentation | `generateHtmlDocs`, custom `zipHtml` | [HTML documentation](../html-documentation.md) |
| Maintain display-name dictionaries | custom `updateDictionaries`, `dictionariesToCsv` | [Dictionary](schema-sql-and-html.md) |
| Add relationships absent from the database | `foreignKeyDefinitionDirectory` on relevant tasks | [Logical foreign keys](schema-sql-and-html.md) |
| Export and import rows | custom `exportData`, `importData` | [Data import/export](file-transfer.md) |
| Convert data formats | custom `toExcel`, `toJson`, `toYaml`, `toCsv` | [Format conversion](file-transfer.md) |
| Generate relational test data | custom `generateDataConfig`, `generateData` | [Data generation](../data/test-data-generation.md) |
| Customize expressions and Java functions | generator and converter tasks | [MVEL and Java extensions](custom-tasks-and-migrations.md) |
| Transform data with a Java tree step (PostgreSQL) | `executeMigrationModels` with `src/transform/java` (sqlapp 0.94.0 or later) | [Tree steps in YAML](migration-models.md#tree-steps-in-yaml) |

## Schema lifecycle used by the example

```text
database
  -> exportSchemaXml
  -> schemas/latest/<schema_level>.xml
  -> review and promote to schemas/baseline/<schema_level>.xml
  -> generateDiffSql / generateSql
  -> reviewed versioned SQL
  -> migration

schemas/baseline/<schema_level>.xml
  -> updateDictionaries
  -> generateHtmlDocs
  -> html/
```

The example's `mvSchemaXml` task performs the promotion by moving the latest
file to the baseline location. That task directly deletes or renames files and
is project-specific; prefer a reviewed copy or version-control change in CI so
the baseline transition remains visible and recoverable.

The example does not wire these operations into one automatic task graph.
Run each review boundary deliberately, or add `dependsOn` only where automatic
regeneration is intended. In particular, do not make production migration
implicitly depend on a live schema export or newly generated SQL.

## Useful commands

From the example project directory:

```shell
./gradlew tasks --all
./gradlew exportSchemaXml
./gradlew diffSchemaXml
./gradlew generateDiffSql
./gradlew generateHtmlDocs
```

On Windows PowerShell, replace `./gradlew` with `.\gradlew.bat`. Tasks that
connect to a database use the configured data-source file. XML comparison,
SQL generation from saved XML, format conversion, and HTML generation can run
without a database when all required input files already exist.
