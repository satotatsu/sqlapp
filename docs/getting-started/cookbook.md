# Practical recipes (Cookbook)

[Documentation index](../README.md) · [Getting started](README.md) · [Use cases](use-cases.md)

Copy-pasteable, end-to-end recipes for the five most common ways teams adopt
sqlapp. Every recipe uses the same shared Schema model and can be adopted
independently—start with the one that solves your immediate problem.

All examples use Java 25 and replace `<sqlapp-version>` and
`<jdbc-driver-version>` with released versions. On Windows PowerShell, use
`.\gradlew.bat` in place of `./gradlew`.

## On this page

- [1. Auto-publish offline HTML and clickable ER diagrams in CI](#1-auto-publish-offline-html-and-clickable-er-diagrams-in-ci)
- [2. Generate million-row relational test data from Excel rules](#2-generate-million-row-relational-test-data-from-excel-rules)
- [3. Migrate related tables with row-hash proof (or modernize a legacy schema)](#3-migrate-related-tables-with-row-hash-proof-or-modernize-a-legacy-schema)
- [4. Query, UPSERT, and write parent/child trees from Java (`sqlapp-jdbc`)](#4-query-upsert-and-write-parentchild-trees-from-java-sqlapp-jdbc)
- [5. Block risky DDL changes and schema drift on pull requests](#5-block-risky-ddl-changes-and-schema-drift-on-pull-requests)

---

## 1. Auto-publish offline HTML and clickable ER diagrams in CI

**Goal:** Keep an up-to-date, zero-CDN database reference that includes
partitions, tablespaces, sequences, views, triggers, `CREATE` DDL, logical
names, virtual foreign keys, and domain-focused ER viewpoints—generated from a
saved Schema XML snapshot.

### Step 1: Export metadata once and enrich with viewpoints

`viewpoints.yaml` splits a large database into readable domain tabs without
changing the underlying Schema XML:

```yaml
format: sqlapp-schema-viewpoints
version: 1
viewpoints:
  - id: order-flow
    name: Order flow
    description: Core customer and order tables
    color: "#dbeafe"
    tables:
      - public.customer
      - public.customer_order
      - public.order_line
```

Configure `build.gradle`:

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
    outputDirectory = layout.projectDirectory.dir('schemas')
    outputFileName = 'Catalog.xml'
}

tasks.named('generateHtmlDocs') {
    targetFile = layout.projectDirectory.file('schemas/Catalog.xml')
    outputDirectory = layout.buildDirectory.dir('docs/database')
    // Optional: add logical names, virtual FKs, and viewpoint tabs
    dictionaryFileDirectory = layout.projectDirectory.dir('docs-config/dictionaries')
    foreignKeyDefinitionDirectory = layout.projectDirectory.dir('docs-config/foreign-keys')
    viewpointsFile = layout.projectDirectory.file('docs-config/viewpoints.yaml')
}
```

### Step 2: Regenerate in CI without touching the live database

Commit `schemas/Catalog.xml` and `docs-config/` to Git, then run
`./gradlew generateHtmlDocs` in CI (no database credentials needed during doc
builds):

```yaml
- name: Generate database HTML reference
  run: ./gradlew generateHtmlDocs
- name: Upload static reference
  uses: actions/upload-artifact@v4
  with:
    name: database-docs
    path: build/docs/database
```

Open `build/docs/database/relationships.html` and click any table heading in
the SVG ER diagram to jump directly to its detail and DDL page. Browser Back
restores zoom, pan, search, and selection state.

- Deep dive: [HTML database documentation](../schema/html-documentation.md) · [Schema viewpoints](../schema/viewpoints.md)

---

## 2. Generate million-row relational test data from Excel rules

**Goal:** Populate a disposable test or performance database with realistic,
foreign-key-consistent datasets—without putting a million rows into Excel.

### Step 1: Register the two separate tasks

Keep template generation (`GenerateDataConfigTask`) separate from data loading
(`GenerateDataTask`) so rerunning a load never overwrites your edited rules:

```groovy
tasks.register('generateDataConfig', com.sqlapp.gradle.plugins.GenerateDataConfigTask) {
    dataSource {
        properties file('config/test-datasource.properties')
    }
    outputDirectory = file('src/main/generator')
    fileType = 'EXCEL'
    sqlType = 'INSERT'
    overwriteMode = 'SKIP'
    onlyCurrentSchema = true
}

tasks.register('generateData', com.sqlapp.gradle.plugins.GenerateDataTask) {
    dataSource {
        properties file('config/test-datasource.properties')
    }
    directory = file('src/main/generator')
    includes.add('**/*.xlsx')
    onlyCurrentSchema = true
    dmlBatchSize = 1000
    insertMethod = 'AUTO'
}
```

### Step 2: Generate templates, edit rules, then scale up

1. Run `./gradlew generateDataConfig` to create one `.xlsx` rule workbook per
   table from live metadata.
2. Edit the generated workbooks:
   - **`Table` sheet:** set `dataSourceExpression` (for example `iterator(1000)`
     first, then `iterator(1000000)` once verified—note that iterations multiply
     by the starting rows returned by `startValueSql`).
   - **`Column` sheet:** define `minValue`, `maxValue`, MVEL `nextValue` /
     `formatExpression`, or candidate `values`.
   - **`Query` / `File` sheets:** define lookup groups so child columns draw
     consistent parent keys and related attributes from the same lookup row.
3. Run `./gradlew generateData` against a small dataset first, check counts and
   foreign keys, then scale up. Setting `insertMethod = 'AUTO'` uses native
   bulk insert (PostgreSQL `COPY`, MySQL `LOAD DATA`, SQL Server bulk copy)
   when compatible and falls back to JDBC batches otherwise.

- Deep dive: [Test-data generation](../data/test-data-generation.md) · [Reproducibility](../data/generator-reproducibility.md)

---

## 3. Migrate related tables with row-hash proof (or modernize a legacy schema)

**Goal:** Move related tables in dependency order, verify that values match
even when row counts are equal, or reshape a legacy schema before publishing it
to a new database.

### Option A: Zero-YAML visual transfer (`sqlapp-swing`)

When you want to inspect connections, preview plans, or migrate Access
(`MDB` / `ACCDB`) or CSV/TSV/JSONL packages without writing YAML:

```shell
./gradlew :sqlapp-swing:run
```

See the [sqlapp Swing desktop guide](../../sqlapp-swing/README.md) for direct
JDBC transfer, driver downloads from Maven, and saved verification reports.

### Option B: Verified multi-table migration in Java (`BulkMigration`)

```java
import com.sqlapp.data.db.command.migration.bulk.BulkMigration;

BulkMigration migration = BulkMigration.of(sourceDataSource, targetDataSource, schema);
BulkMigration.Execution execution = migration.run();
```

`BulkMigration` orders parent tables before children, transfers rows, and
compares source and target with both row counts and ordered row hashes. If a
value differs, `run()` fails while preserving detailed execution and
verification results so you can review a repair plan before replaying.

### Option C: Modernize a legacy schema with Staged Migration

Load legacy data into a work database (for example DuckDB, PostgreSQL, or SQL
Server), define the new target tables as SQL models with unit and data tests,
then publish the verified tables to the target database:

```groovy
dependencies {
    runtimeOnly 'com.sqlapp:sqlapp-core-duckdb:<sqlapp-version>'
    runtimeOnly 'org.duckdb:duckdb_jdbc:<duckdb-version>'
}

executeMigrationModels {
    configurationFile = file('migration/models.yaml')
    dataSource { jdbcUrl = 'jdbc:duckdb:build/migration/work.duckdb' }
}
```

- Deep dive: [Data movement and migration](../migration/README.md) · [Staged Migration & SQL models](../gradle-plugin/migration-models.md#staged-migration)

---

## 4. Query, UPSERT, and write parent/child trees from Java (`sqlapp-jdbc`)

**Goal:** Write ordinary SQL that stays runnable in your SQL client, get
`count()` and `stream()` without duplicating queries, and perform Schema-backed
native UPSERT and parent/child inserts without XML mappers.

> **Status:** `sqlapp-jdbc` is experimental (APIs
> may change before 1.0). See [Compared with MyBatis](../data/sqlapp-jdbc.md#compared-with-mybatis)
> for strengths and current boundaries.

```java
var jdbc = SqlappJdbcClient.builder(dataSource)
    .schema(catalog)
    .register(Employee.class, Order.class, OrderDetail.class)
    .build();

// 1. 2-way SQL comment template: runnable as-is in any SQL editor
var query = jdbc.sql("""
    SELECT employee_id, employee_name
    FROM employee
    WHERE 1 = 1
    /*if departmentId != null*/
      AND department_id = /*departmentId*/0
    /*end*/
    ORDER BY employee_id
    """)
    .param("departmentId", departmentId)
    .query(EmployeeSummary.class);

List<EmployeeSummary> employees = query.list();
long total = query.count();

// 2. Schema-backed native single-statement UPSERT (MERGE / ON CONFLICT / ON DUPLICATE KEY UPDATE)
jdbc.merge(employee);

// 3. Parent/child object tree: inserts parent first and propagates generated order_id to details
var order = new Order("alice", new OrderDetail("pen", 2), new OrderDetail("ink", 1));
TreeWriteResult treeResult = jdbc.insertTree(order);
```

- Deep dive: [sqlapp-jdbc SQL client](../data/sqlapp-jdbc.md) · [Hierarchical JDBC tree session](../data/jdbc-tree-data-session.md)

---

## 5. Block risky DDL changes and schema drift on pull requests

**Goal:** Catch destructive or failure-prone schema changes (`DDL001`–`DDL010`)
and unexpected database drift (`DRIFT001`–`DRIFT010`) automatically in CI, and
surface findings directly on the pull request diff via SARIF.

### Step 1: Configure `diagnoseDdlRisk` in `build.gradle`

```groovy
diagnoseDdlRisk {
    beforeSchemaFile = file('schemas/before.xml')
    afterSchemaFile = file('schemas/after.xml')
    policyFile = file('config/ddl-risk-policy.yaml')
    reportFile = layout.buildDirectory.file('reports/ddl-risk.json')
    markdownReportFile = layout.buildDirectory.file('reports/ddl-risk.md')
    sarifReportFile = layout.buildDirectory.file('reports/ddl-risk.sarif')
}
```

### Step 2: Accept intentional drops explicitly in `ddl-risk-policy.yaml`

Every unsuppressed finding in the Markdown report includes a ready-to-paste
suppression block; fill in `reason` to record reviewer sign-off:

```yaml
failOnSeverity: ERROR
failOnIndeterminate: false
suppressions:
  - id: remove-fax-number
    ruleId: DDL002
    target:
      catalog: shop
      schema: sales
      type: COLUMN
      parent: customer
      name: fax_number
    reason: Approved removal after customer export archive
```

### Step 3: Upload SARIF in GitHub Actions even when the policy fails

```yaml
- name: Diagnose DDL risks
  run: ./gradlew diagnoseDdlRisk
- name: Upload SARIF
  if: always()
  uses: github/codeql-action/upload-sarif@v4
  with:
    sarif_file: build/reports/ddl-risk.sarif
```

- Deep dive: [DDL risk diagnostics](../gradle-plugin/ddl-risk-diagnostics.md) · [Schema drift](../gradle-plugin/schema-drift.md) · [SARIF reports for CI](../gradle-plugin/ci-sarif.md)
