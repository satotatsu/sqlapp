# Why sqlapp

[Documentation index](../README.md) · [Use cases](use-cases.md)

Most database tools do one job well: one draws ER diagrams, another generates
test fixtures, another copies data, another runs migration scripts. sqlapp reads
a database once into a shared Schema model and uses that model for every job:
deep HTML/ER documentation, relational test-data generation, verified data
migration, change SQL, and pre-deploy change review. A team can work from one
canonical artifact—a Schema XML file kept in the repository—instead of
maintaining separate definitions for every tool.

## What sqlapp does differently

**It generates deeper database documentation and interactive ER diagrams.**
Unlike documentation tools that stop at tables, columns, and foreign keys,
[HTML database documentation](../schema/html-documentation.md) captures
RDB-specific objects as well: partitioning, table inheritance, tablespaces,
sequences, views, materialized views, projections, triggers, packages, synonyms,
and dialect-specific `CREATE` DDL. Embedded SVG ER diagrams let you click any
table heading to jump directly to its detail and DDL page—and browser Back
restores your zoom, pan, search, and highlight state. Large schemas stay
readable with physical/logical name toggles, virtual foreign keys, named
[viewpoints](../schema/viewpoints.md), and downloadable Mermaid `.mmd` sources,
all in a zero-CDN offline HTML site.

**It generates relational test data at scale from Excel rules.**
[Test-data generation](../data/test-data-generation.md) exports an Excel rule
workbook directly from database metadata—describing generation rules and
lookup groups rather than storing rows in spreadsheets. Foreign-key-aware SQL
and file lookups pull consistent related values from parent tables, and the
loader writes million-row datasets through JDBC batches or native bulk insert
(`COPY`, `LOAD DATA`, SQL Server bulk copy).

**It moves data and proves the result—and modernizes legacy schemas step by step.**
[Data migration](../migration/README.md) transfers related tables in dependency
order and compares source and target with row counts and ordered row hashes, so
a changed value is caught even when row counts match. Plans, checkpoints,
verification results, and repair plans remain reviewable; resume and repair run
only when configured. For legacy replacements,
[Schema Modernization with Staged Migration](../gradle-plugin/migration-models.md#staged-migration)
loads legacy data into a work database, builds and tests the new schema there
with Transform SQL models, and publishes the tested tables to the target.

**It covers 30 database products—from Gradle, Java, or a desktop GUI.**
The repository contains 30 dialect modules, 7 of them experimental. They cover
common open-source, commercial, cloud, and distributed databases alongside
products few tools support, such as HiRDB, Dr.Sum, Db2 for i, Db2 for z/OS, and
Microsoft Access. The [compatibility matrix](../compatibility.md) records which
versions and features have been tested against a real engine. Users who prefer
a visual workflow can run transfers and schema comparisons without writing YAML
in the [Swing desktop app](../../sqlapp-swing/README.md), while Java
applications can use the Schema API or the experimental
[`sqlapp-jdbc`](../data/sqlapp-jdbc.md) 2-way SQL and object-tree client.

**It catches risky schema changes before they ship.**
[DDL risk diagnostics](../gradle-plugin/ddl-risk-diagnostics.md) compares before
and after Schema XML snapshots and reports changes that can lose data or fail
on existing rows, with optional live-data row counts. A
[DDL rehearsal](../gradle-plugin/ddl-rehearsal.md) runs the change on an empty,
disposable database, and a [schema drift check](../gradle-plugin/schema-drift.md)
verifies whether a database still matches its Schema XML. Findings can be shown
on pull requests as [SARIF reports](../gradle-plugin/ci-sarif.md).

## How sqlapp relates to other tools

sqlapp does not ask you to replace tools that already work for you. The
comparison below describes the usual focus of each kind of tool, not every
feature of a specific product.

| If you use... | Its usual focus | What sqlapp adds |
|---|---|---|
| A schema documentation generator such as SchemaSpy or tbls | Browsable documentation and ER diagrams of tables and foreign keys | Support for partitioning, inheritance, tablespaces, sequences, triggers, projections, and other RDB-specific objects; clickable SVG ER diagrams that jump directly to table definitions with zoom/pan/search state preserved on Back; logical names, virtual foreign keys, and named [viewpoints](../schema/viewpoints.md)—all from the same Schema XML that drives SQL generation and migration. |
| Hand-written fixtures or random-data scripts | Small unit-test fixtures or single-table synthetic data | Metadata-driven Excel rule workbooks with FK-aware SQL/file lookups for relational consistency and JDBC batch or native bulk loading for million-row datasets. |
| A data copy or ETL tool | Moving rows between systems | Dependency-ordered transfer between different database products with type mapping, ordered row-hash verification, reviewable repair plans, and a desktop GUI that runs without YAML. |
| A SQL transformation tool such as dbt | Building analytical tables from SQL models in a warehouse | Transform models used inside a migration: load legacy data into a work database, build and test the new schema, then publish it to another database product. |
| A Java SQL mapper such as MyBatis | XML/annotation mappers and dynamic SQL for application queries | *(Experimental)* [`sqlapp-jdbc`](../data/sqlapp-jdbc.md) uses 2-way SQL comment templates that stay directly runnable in any SQL editor, derives `count()`/`stream()`/`prepare()` from the same query, performs Schema-backed CRUD and native single-statement UPSERT without writing mapper XML, and supports parent/child object-tree inserts and traversal. |
| A migration runner such as Flyway or Liquibase | Applying ordered change scripts and recording which ones ran | Change SQL generated from the difference of two Schema XML files, risk diagnostics and rehearsal before the change, and drift checks after it. sqlapp can also run [versioned SQL migrations](../gradle-plugin/versioned-migrations.md) itself. |

## When sqlapp is not the right tool

- You need continuous replication or change data capture between live
  databases. sqlapp runs planned jobs; it does not stream changes.
- You need a guarantee that a change is safe. Diagnostics, rehearsals and drift
  checks are review evidence: each report lists what it checked, what it could
  not decide and what was out of scope.
- You need a feature on a database version that the
  [compatibility matrix](../compatibility.md) does not list as tested. A dialect
  module being present does not mean that every feature works on every version.
- You need a mature, production-hardened ORM or full MyBatis replacement today.
  `sqlapp-jdbc` is experimental; APIs may change
  before 1.0 and features such as second-level caching or arbitrary nested
  join `resultMap`s are not its goal.

## Next steps

- See the outputs without a database server: [guided demo tour](demo-tour.md).
- Generate HTML & ER docs from your own DB: [Gradle plugin getting started](../gradle-plugin/getting-started.md).
- Generate relational test data at scale: [test-data generation](../data/test-data-generation.md).
- Choose a workflow: [use cases and example outputs](use-cases.md).
