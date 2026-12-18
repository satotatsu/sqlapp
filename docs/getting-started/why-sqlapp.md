# Why sqlapp

[Documentation index](../README.md) · [Use cases](use-cases.md)

Most database tools do one job well: one runs migration scripts, another draws
ER diagrams, another copies data. sqlapp reads a database once into a shared
Schema model and uses that model for every job: documentation, change SQL,
change review, data movement and data verification. A team can then work with
one artifact, a Schema XML file kept in the repository, instead of several tools
that each describe the database in their own way.

## What sqlapp does differently

**It finds the risks of a schema change before it is applied.**
[DDL risk diagnostics](../gradle-plugin/ddl-risk-diagnostics.md) compares the
Schema XML before and after a change and reports the changes that can lose data
or fail on existing rows. Optional live-data checks count the rows that would
make a change fail. A [DDL rehearsal](../gradle-plugin/ddl-rehearsal.md) runs the
change on an empty, disposable database, and a
[schema drift check](../gradle-plugin/schema-drift.md) reports whether a database
still matches its Schema XML. Findings can be shown on pull requests as
[SARIF reports](../gradle-plugin/ci-sarif.md).

**It moves data and proves the result.**
[Data migration](../migration/README.md) transfers related tables in dependency
order and compares source and target with row counts and ordered row hashes, so
a changed value is found even when the counts match. Plans, checkpoints,
verification results and repair plans stay available for review; resume and
repair run only when configured.

**It modernizes a legacy schema step by step.**
[Schema Modernization with Staged Migration](../gradle-plugin/migration-models.md#staged-migration)
loads the legacy data into a work database, builds and tests the new schema there
with Transform models, and publishes the tested tables to the target.

**It covers many database products with one model.**
The repository contains 30 dialect modules, 7 of them experimental. They include
the common open-source and commercial databases, cloud and distributed
databases, and products that few tools support, such as HiRDB, Dr.Sum, Db2 for i,
Db2 for z/OS and Microsoft Access. The
[compatibility matrix](../compatibility.md) records which versions and features
have been tested against a real engine.

**It runs where your build runs.**
Every workflow is a Gradle task or a Java API. Schema XML, generated SQL and
reports are files that can be reviewed in a pull request and regenerated in CI.

## How sqlapp relates to other tools

sqlapp does not ask you to replace tools that already work for you. The
comparison below describes the usual focus of each kind of tool, not every
feature of a specific product.

| If you use... | Its usual focus | What sqlapp adds |
|---|---|---|
| A migration runner such as Flyway or Liquibase | Applying ordered change scripts and recording which ones ran | Change SQL generated from the difference of two Schema XML files, risk diagnostics and rehearsal before the change, and drift checks after it. sqlapp can also run [versioned SQL migrations](../gradle-plugin/versioned-migrations.md) itself. |
| A schema documentation generator such as SchemaSpy or tbls | Browsable documentation of one database | The same documentation from the Schema XML that also drives SQL generation and migration, with logical names, virtual foreign keys and named [viewpoints](../schema-viewpoints.md) for large schemas. |
| A SQL transformation tool such as dbt | Building analytical tables from SQL models in a warehouse | Transform models used inside a migration: load legacy data, build and test the new schema, then publish it to another database product. |
| A data copy or ETL tool | Moving rows between systems | Dependency-ordered transfer between different database products with type mapping and row-hash verification of the result. |

## When sqlapp is not the right tool

- You need continuous replication or change data capture between live
  databases. sqlapp runs planned jobs; it does not stream changes.
- You need a guarantee that a change is safe. Diagnostics, rehearsals and drift
  checks are review evidence: each report lists what it checked, what it could
  not decide and what was out of scope.
- You need a feature on a database version that the
  [compatibility matrix](../compatibility.md) does not list as tested. A dialect
  module being present does not mean that every feature works on every version.

## Next steps

- See the outputs without a database server: [guided demo tour](demo-tour.md).
- Choose a workflow: [use cases and example outputs](use-cases.md).
- Add sqlapp to a build: [Gradle plugin getting started](../gradle-plugin/getting-started.md).
