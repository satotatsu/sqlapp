---
title: Get started
description: Generate clickable ER diagrams and HTML database documentation from your own database in two Gradle tasks, or run the offline demo with zero database setup.
---
# Get started

## 1. Document your own database in two Gradle tasks

The fastest way to see sqlapp on a real schema is to export metadata once to Schema XML (`dumpRows = false`) and generate the offline HTML reference with clickable SVG ER diagrams and `CREATE` DDL.

In a Gradle project using Java 25, add the `com.sqlapp.db` plugin, your database's `sqlapp-core-{db}` dialect, and its JDBC driver (`build.gradle`):

```groovy
plugins {
    id 'java'
    id 'com.sqlapp.db' version '<sqlapp-version>'
}

repositories {
    mavenCentral()
}

dependencies {
    // Example for PostgreSQL; swap the dialect and JDBC driver for your database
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

Set `SQLAPP_JDBC_URL`, `SQLAPP_DB_USER`, and `SQLAPP_DB_PASSWORD`, then run:

```shell
./gradlew generateHtmlDocs
```

On Windows PowerShell:

```powershell
.\gradlew.bat generateHtmlDocs
```

Open `build/docs/database/index.html` for tables, columns, partitions, indexes, and DDL, or `build/docs/database/relationships.html` for interactive SVG ER diagrams. Once `build/schema/Catalog.xml` is saved, you can regenerate HTML, add logical names or viewpoints, and compare changes without reconnecting to the database.

Need Kotlin DSL (`build.gradle.kts`), DataSource files, or another database dialect? See the [Gradle setup guide](docs/gradle-plugin/getting-started.md), [Kotlin DSL guide](docs/gradle-plugin/kotlin-dsl.md), and [artifact selection](docs/artifacts.md).

::: warning Source documentation and published versions
These guides track the current source checkout, which can be ahead of the latest release on the [Plugin Portal](https://plugins.gradle.org/plugin/com.sqlapp.db). Replace `<sqlapp-version>` with a published version that includes the tasks you use, and check the [database compatibility matrix](docs/compatibility.md) for tested database versions.
:::

## 2. Try sqlapp without a database server

Want to test the current source checkout offline first? Use Java 25 and the checked-in Gradle Wrapper:

```shell
./gradlew --init-script docs/examples/offline-html/demo.init.gradle demoSqlapp
```

On Windows PowerShell:

```powershell
.\gradlew.bat --init-script docs/examples/offline-html/demo.init.gradle demoSqlapp
```

Open `build/docs/demo/index.html`. You get HTML and clickable ER diagrams, before/after schema references with diff SQL, and actual HSQLDB migration and row-hash verification reports—using fictional fixtures and in-memory databases with no external credentials.

Or skip running anything locally and [browse the live generated demos now](demos.md).

## 3. Pick your next workflow

- **Enrich ER diagrams with logical names, virtual FKs, and viewpoints**: [HTML database documentation](docs/schema/html-documentation.md)
- **Generate relational test data at scale from Excel rules**: [Relational test-data generation](docs/data/test-data-generation.md)
- **Move related tables with row-hash verification or Staged Migration**: [Data movement and migration](docs/migration/README.md) · [Staged Migration](docs/gradle-plugin/migration-models.md#staged-migration)
- **Use a desktop GUI without writing YAML**: [sqlapp Swing desktop app](sqlapp-swing/README.md)
- **Embed sqlapp in Java (Schema API or experimental `sqlapp-jdbc`)**: [Java API getting started](docs/getting-started/java-api.md) · [sqlapp-jdbc SQL client](docs/data/sqlapp-jdbc.md)
- **Add DDL risk diagnostics, drift checks, or SARIF to CI**: [DDL risk diagnostics](docs/gradle-plugin/ddl-risk-diagnostics.md) · [Task reference](docs/gradle-plugin/task-reference.md)
