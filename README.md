# sqlapp

**Document any database in depth, generate relational test data at scale, and
move data with proof—all from one Schema model.**

sqlapp reads a database once into a shared Schema model and reuses it for every
job: offline HTML documentation with clickable ER diagrams and RDB-specific
objects, relational test-data generation, verified data migration, change SQL,
and pre-deploy schema risk review. It runs as the `com.sqlapp.db` Gradle plugin,
as Java libraries (including the experimental `sqlapp-jdbc` SQL client), or in
the [Swing desktop app](sqlapp-swing/README.md), across 30 database dialects.

[Official documentation](https://sqlapp.github.io/sqlapp/) ·
[日本語](README.ja.md) ·
[Live demos](https://sqlapp.github.io/sqlapp/demos.html) ·
[Why sqlapp](docs/getting-started/why-sqlapp.md) ·
[Supported databases and evidence](docs/compatibility.md)

This documentation follows the current source (`0.94.0`), which can be ahead of
the latest release on the [Plugin Portal](https://plugins.gradle.org/plugin/com.sqlapp.db).
Check the Portal for published versions; newer APIs may be missing from older releases.

## Why sqlapp

- **Generate deeper database documentation and navigable ER diagrams.** Go beyond
  tables and foreign keys: capture partitioning, inheritance, tablespaces,
  sequences, views, materialized views, triggers, and dialect-specific `CREATE`
  DDL in an offline HTML site. Click any table heading in the SVG ER diagram to
  jump straight to its definition, toggle physical/logical names, filter large
  schemas with viewpoints, or export Mermaid `.mmd` sources.
- **Generate relational test data at scale from Excel rules.** Create Excel
  rule workbooks from database metadata, connect parent/child values with SQL
  or file lookups, and load million-row datasets via JDBC batches or native
  bulk insert (`COPY`, `LOAD DATA`, SQL Server bulk copy) without storing rows
  in Excel.
- **Move data and prove the result.** Transfer related tables in dependency
  order, then compare source and target with row counts and ordered row hashes,
  so a changed value is caught even when the counts match. Modernize legacy
  schemas step by step with **Schema Modernization with Staged Migration**
  (Load into a work database → Transform with SQL models and tests → Publish).
- **Use one model across 30 products—in Gradle, Java, or a desktop GUI.** Cover
  major open-source, commercial, and cloud databases alongside products few
  tools support, such as HiRDB, Dr.Sum, Db2 for i, Db2 for z/OS, and Microsoft
  Access. Run transfers visually in [sqlapp-swing](sqlapp-swing/README.md), or
  embed the Schema API and experimental [`sqlapp-jdbc`](docs/data/sqlapp-jdbc.md)
  2-way SQL & object-tree client in Java.
- **Catch risky schema changes before they ship.** Generate dialect-specific
  diff SQL, check for data-loss or existing-row failure risks with DDL risk
  diagnostics, rehearse changes on a disposable database, detect schema drift,
  and show findings on pull requests as SARIF.

See [how sqlapp compares with SchemaSpy, tbls, Flyway, Liquibase, dbt, MyBatis and ETL tools](docs/getting-started/why-sqlapp.md#how-sqlapp-relates-to-other-tools)
and [when it is not the right tool](docs/getting-started/why-sqlapp.md#when-sqlapp-is-not-the-right-tool).

## What you can do

| Your goal | What you get | Start here |
|---|---|---|
| Understand and share an existing database | Schema XML snapshot, offline HTML reference with RDB-specific objects (partitions, tablespaces, views, DDL), clickable SVG ER diagrams, viewpoints, and Mermaid export | [HTML & ER documentation](docs/schema/html-documentation.md) |
| Generate large relational test datasets | Excel rule workbooks from DB metadata, FK-aware SQL/file lookups, MVEL value rules, and JDBC batch or native bulk loading | [Test-data generator](docs/data/test-data-generation.md) |
| Move related data and verify the result | Dependency-ordered migration, optional resume, row-count and ordered row-hash verification, and reviewable repair plans | [Move and verify data](docs/getting-started/use-cases.md#move-related-data-and-verify-it) |
| Modernize a legacy schema step by step | Load legacy data into a work database, build and test the new schema with Transform SQL models, then publish to the target | [Staged Migration](docs/gradle-plugin/migration-models.md#staged-migration) |
| Run transfers & comparisons visually | Direct JDBC, CSV/TSV/JSONL, and Access transfers plus schema comparison without writing YAML | [Desktop GUI (sqlapp-swing)](sqlapp-swing/README.md) |
| Run 2-way SQL, Schema CRUD & tree writes in Java *(experimental)* | Runnable SQL comment templates, built-in `count()`/`stream()`, Schema-backed native UPSERT, and parent/child object-tree inserts & sessions | [sqlapp-jdbc SQL client](docs/data/sqlapp-jdbc.md) |
| Review schema changes & catch risks in CI | Snapshot diff SQL, versioned migrations, DDL risk diagnostics, live-data checks, disposable rehearsals, drift checks, and PR SARIF | [DDL risk diagnostics](docs/gradle-plugin/ddl-risk-diagnostics.md) |

Database support and transaction guarantees depend on the dialect and workflow.
See the [compatibility evidence](docs/compatibility.md) for tested versions.

## See the outputs

These previews are generated by the customer/order demos using fictional data
and HSQLDB. They show the output format; database support varies by dialect.

**Understand the structure.** The generated Mermaid diagram shows the foreign
key between customers and orders. The HTML documentation also includes a
clickable SVG diagram that navigates directly to each table's detail and DDL
page, plus tabs for partitions, tablespaces, and vendor metadata when present.

<!-- demo-preview:diagram:start -->

```mermaid
erDiagram
    t0["Sales demo.PUBLIC.CUSTOMER"]
    t0 {
        BIGINT CUSTOMER_ID PK "NOT NULL"
        VARCHAR CUSTOMER_NAME "NOT NULL"
    }
    t1["Sales demo.PUBLIC.CUSTOMER_ORDER"]
    t1 {
        BIGINT ORDER_ID PK "NOT NULL"
        BIGINT CUSTOMER_ID FK "NOT NULL"
        DATE ORDER_DATE "NOT NULL"
    }
    t0 ||..o{ t1 : "FK_ORDER_CUSTOMER"
```

<!-- demo-preview:diagram:end -->

**Review a change.** Adding a nullable email column produces this change SQL.
The demo generates it for review without executing it.

<!-- demo-preview:sql:start -->

```sql
-- Generated HSQL change SQL for review; not executed.
ALTER TABLE PUBLIC.CUSTOMER ADD COLUMN EMAIL VARCHAR(254);
```

<!-- demo-preview:sql:end -->

**Check transferred data.** The migration first matches, then detects a changed
customer name even though row counts stay the same. No repair is executed.

<!-- demo-preview:migration:start -->

```text
Initial migration: MATCH; 2 tables; 5 source rows; 5 target rows
After changing CUSTOMER name: MISMATCH; 1 table; 5 source rows; 5 target rows
Detection uses ordered row hashes as well as counts. No repair was executed.
```

<!-- demo-preview:migration:end -->

The [diagram source](docs/examples/previews/customer-order.mmd),
[change SQL](docs/examples/previews/change.sql), and
[migration summary](docs/examples/previews/migration-summary.txt) are saved as
text files. Run the tour below to browse the full HTML and JSON reports.

For a larger example, explore the [generated business database reference](docs/getting-started/gradle-html-example.md):
20 tables with whole-schema and order-viewpoint diagrams, table details, and DDL.

## Try sqlapp

Run all three customer/order demos from this repository with Java 25:

```shell
./gradlew --init-script docs/examples/offline-html/demo.init.gradle demoSqlapp
```

Open `build/docs/demo/index.html` to browse the generated HTML and ER diagram,
compare a schema change with its SQL, and inspect a real migration verification
and deliberately detected mismatch. No external database is required.

On Windows, use `.\gradlew.bat` in place of `./gradlew`. See the
[guided demo tour](docs/getting-started/demo-tour.md) for dependencies, individual
demos, and how to read the results.

For your own database, follow the quick start below: export metadata, generate the
HTML site, and open its `index.html`. For an existing Schema XML file, the
[HTML-only workflow](docs/gradle-plugin/getting-started.md#3-generate-html-from-the-xml)
needs no database connection.

## More ways to use the same model

| When you need to... | sqlapp provides | Guide |
|---|---|---|
| Make a large schema easier to discuss | Logical names, virtual foreign keys, and named table viewpoints | [HTML and ER documentation](docs/schema/html-documentation.md#viewpoints-and-dictionaries) |
| Port parent/child business processing to Java | Record-oriented loops with grouped child reads, buffered writes, and execution results | [Hierarchical processing](docs/getting-started/use-cases.md#process-parent-and-child-records-together) |
| Evaluate an Access replacement before loading data | Offline assessment, reviewed target mappings, and DDL verification for supported Oracle/SQL Server targets | [Migration assessment](docs/gradle-plugin/database-migration-assessment.md) |
| Extract and reshape legacy data | Normalization planning, PL/I import, extraction contracts, and hierarchy loading | [Legacy workflows](docs/gradle-plugin/normalization-and-legacy-migration.md) |
| Keep date partitions created ahead of time | A YAML policy, a read-only plan, and creation of missing partitions | [Partition maintenance](docs/gradle-plugin/partition-maintenance.md) |
| Exchange data files | Import/export and format conversion | [Data task guide](docs/gradle-plugin/custom-tasks-and-migrations.md) |

See [how the workflows fit together](docs/getting-started/use-cases.md#choose-the-operation-you-actually-need)
before selecting advanced migration options.

## Gradle plugin quick start

The following Groovy DSL example exports PostgreSQL metadata and generates
a browsable database reference. It exports structure only (`dumpRows = false`).
Replace the JDBC driver version and connection values for your environment.

```groovy
plugins {
    id 'java'
    id 'com.sqlapp.db' version '<sqlapp-version>'
}

repositories {
    mavenCentral()
}

dependencies {
    runtimeOnly 'com.sqlapp:sqlapp-core-postgres:<sqlapp-version>'
    runtimeOnly 'org.postgresql:postgresql:<jdbc-driver-version>'
}

tasks.named('exportSchemaXml') {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    includeSchemas.add('public')
    target = 'catalog'
    dumpRows = false
    outputDirectory = layout.buildDirectory.dir('schema')
    outputFileName = 'Catalog.xml'
}

tasks.named('generateHtmlDocs') {
    dependsOn(tasks.named('exportSchemaXml'))
    targetFile = layout.buildDirectory.file('schema/Catalog.xml')
    outputDirectory = layout.buildDirectory.dir('docs/database')
}
```

Run it with the project wrapper:

```shell
./gradlew generateHtmlDocs
```

On Windows PowerShell, use `.\gradlew.bat generateHtmlDocs`.
Open `build/docs/database/index.html` to browse tables and their DDL, then use
`relationships.html` for clickable ER diagrams. The metadata snapshot is saved
as `build/schema/Catalog.xml`; keep it to regenerate the site without another
export. Diagram contents depend on the relationships captured in the model.

Credentials should come from environment variables, a local untracked properties
file, or another secret provider; do not commit them to the build script.

Continue with the [Gradle plugin getting-started guide](docs/gradle-plugin/getting-started.md)
to generate HTML documentation and SQL from the saved XML. A complete runnable
configuration is available in
[`sqlapp-gradle-example`](examples/gradle/README.md).

## Requirements and dependencies

- Java 25
- A JDBC driver for the database being accessed; declare it explicitly so its
  version remains under your control
- A matching `sqlapp-core-{db}` dialect module for database-specific metadata
  and SQL behavior
- Gradle, preferably through a Gradle Wrapper, when using the Gradle plugin

Modules are published under the `com.sqlapp` group; keep their versions aligned.
See [Published artifacts and dependency selection](docs/artifacts.md) for Gradle
and Maven declarations of the Java libraries, dialect artifact names and current
JDBC dependency behavior, and [Java API getting started](docs/getting-started/java-api.md)
for using the Schema model and SQL APIs directly.

## Supported databases

The repository contains dialect modules for Db2 (LUW), ClickHouse,
Databricks, DuckDB, Firebird, H2, HSQLDB, Informix, Access/MDB, MariaDB, MySQL,
Oracle, Phoenix, PostgreSQL, AlloyDB / AlloyDB Omni, YugabyteDB YSQL, CockroachDB,
SAP HANA, Cloud Spanner, SQLite, SQL Server, Sybase ASE and Vertica. Experimental
modules cover Db2 for i, Db2 for z/OS, Dr.Sum, HiRDB, Aurora PostgreSQL,
Aurora MySQL and EDB Postgres Advanced Server.

A module being present does not guarantee every feature on every server
version. The [compatibility and verification matrix](docs/compatibility.md)
records version boundaries, real-engine test evidence and the scope of each
cloud and experimental module.

## Documentation

- [Why sqlapp](docs/getting-started/why-sqlapp.md): what it does differently and how it relates to other tools.
- [Use cases and example outputs](docs/getting-started/use-cases.md): see what each workflow produces.
- [Documentation index](docs/README.md): choose a guide by goal.
- [HTML and ER documentation](docs/schema/html-documentation.md): offline reference, clickable ER diagrams, viewpoints, and RDB objects.
- [Relational test-data generation](docs/data/test-data-generation.md): Excel rule templates, lookups, and batch/bulk loading.
- [Data movement and migration](docs/migration/README.md): assessment, loading, verification, and recovery.
- [Gradle plugin](docs/gradle-plugin/README.md): setup, tasks, and workflows.
- [Java API getting started](docs/getting-started/java-api.md): Schema model, SQL APIs, and [sqlapp-jdbc](docs/data/sqlapp-jdbc.md).
- [Compatibility](docs/compatibility.md): version boundaries and verification evidence.

The companion [`sqlapp-gradle-example`](examples/gradle/README.md) contains
runnable configurations for schema export, schema comparison, SQL generation,
migrations, HTML documentation, dictionaries, logical foreign keys, data
import/export, format conversion, and test-data generation.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) and
[Building and testing](docs/development/build-and-test.md) for the repository's
development and testing rules. Build with Java 25 and the checked-in wrapper
(`./gradlew build`, or `.\gradlew.bat build` on Windows). Bug reports and
focused pull requests should include the affected module, database product and
version when relevant, expected behavior, actual behavior, and a minimal
reproduction.

## License

Copyright © 2007–2026 Tatsuo Satoh.

sqlapp is free software licensed under the
[GNU Lesser General Public License, version 3 or later](LICENSE.md). Individual
modules include their license notice and copies of the GNU LGPL and GPL terms.
There is no warranty; see the license terms for details.
