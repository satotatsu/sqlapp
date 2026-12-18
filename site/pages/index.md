---
layout: home
title: Catch risky schema changes. Move data with proof.
description: sqlapp reads a database once into a shared Schema model and uses it for documentation, change SQL, schema change risk review, data migration and verification, across 30 database dialects.
hero:
  name: sqlapp
  text: Catch risky schema changes. Move data with proof.
  tagline: One Schema model for documentation, change review, migration and verification, across 30 database dialects, in Gradle or Java.
  actions:
    - theme: brand
      text: Get started with Gradle
      link: /start
    - theme: alt
      text: Explore live demos
      link: /demos
    - theme: alt
      text: Why sqlapp
      link: /docs/getting-started/why-sqlapp
features:
  - title: Check changes before they ship
    details: Report schema changes that can lose data or fail on existing rows, rehearse them on a disposable database, detect drift, and show findings on pull requests as SARIF.
    link: /docs/gradle-plugin/ddl-risk-diagnostics
  - title: Migrate data with proof
    details: Move related tables in dependency order, then compare source and target with row counts and ordered row hashes. Plans, checkpoints and repair plans stay reviewable.
    link: /docs/migration/README
  - title: Schema Modernization with Staged Migration
    details: Load legacy data into a work database, build and test the new schema there with Transform models, then publish it to the target.
    link: /docs/gradle-plugin/migration-models#staged-migration
  - title: Document any database
    details: Generate browsable HTML, table and column details, DDL and clickable SVG ER diagrams from one saved Schema XML, with logical names and viewpoints for large schemas.
    link: /docs/schema/html-documentation
  - title: 30 database dialects
    details: From PostgreSQL, Oracle and SQL Server to cloud and distributed databases, and products few tools support, such as HiRDB, Dr.Sum, Db2 for i and Access.
    link: /docs/compatibility#database-dialect-matrix
  - title: Built for your build
    details: Every workflow is a Gradle task or a Java API. Schema XML, generated SQL and reports are files you review in pull requests and regenerate in CI.
    link: /docs/gradle-plugin/README
---

## See it without a database server

[Browse the generated HTML, ER diagrams, change SQL and migration verification reports](/demos).
The customer/order examples use fictional data and require no external database.

## Also in the toolbox

[Versioned SQL migrations](/docs/gradle-plugin/versioned-migrations),
[partition maintenance](/docs/gradle-plugin/partition-maintenance),
[data import/export](/docs/gradle-plugin/file-transfer),
[relational test-data generation](/docs/data/test-data-generation),
[SQL models with unit and data tests on DuckDB](/docs/gradle-plugin/migration-models) and a
[desktop migration assistant](/sqlapp-swing/README).

## How it fits with your tools

sqlapp works alongside migration runners, documentation generators and ETL
tools. See [how it relates to them, and when it is not the right tool](/docs/getting-started/why-sqlapp).

## Before you choose

The [Compatibility Matrix](/docs/compatibility#database-dialect-matrix) records the
tested versions and verification evidence of every dialect; 7 of the 30 modules
are experimental. The repository targets Java 25; published releases may differ, so use the
documentation matching your selected release. sqlapp is open source under the [license](/LICENSE).
