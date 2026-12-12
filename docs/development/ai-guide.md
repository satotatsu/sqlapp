# AI reading guide and implementation map

[Documentation index](../README.md) · [Development index](README.md)

Use this guide to select a small, relevant context before generating usage code,
investigating behavior or changing the repository. The map is a starting point,
not a complete API inventory or a claim that the listed tests passed.

## Reading order

1. For repository changes, read the root [AGENTS.md](https://github.com/satotatsu/sqlapp/blob/main/AGENTS.md) and the
   nearest module instructions first, then [design principles](design-principles.md)
   for agreed decisions and the compatibility policy before 1.0. For library usage, start with the
   [use cases](../getting-started/use-cases.md) and choose the Java, command or
   Gradle path in the [documentation index](../README.md).
2. Read the feature guide in the map below. Follow its high-level entry point
   before choosing lower-level planners, stores or vendor hooks.
3. For changes, consult [architecture](architecture.md), then read the mapped
   implementation and representative test together. Search callers and sibling
   implementations before changing shared APIs. A command change also requires
   checking its Gradle task exposure.
4. Read [building and testing](build-and-test.md) and run the smallest relevant
   check. Expand to module and dependent tests when shared behavior changes.
   External database access requires explicit authorization.
5. Report executed checks, failures, skipped checks and database access separately.
   Read [site maintenance](../../site/README.md) when changing documentation.

## Resolving conflicting information

Repository build prerequisites come from the checked-in
[Java convention](../../build-logic/src/main/groovy/com.sqlapp.java-base-conventions.gradle)
and [root wrapper](../../gradle/wrapper/gradle-wrapper.properties): Java 25 and
Gradle 9.9.3. The [standalone example wrapper](../../examples/gradle/gradle/wrapper/gradle-wrapper.properties)
currently selects Gradle 9.8.1. Do not change dependencies or wrappers to resolve
an outdated prose statement.

English guides are canonical; Japanese pages are translations. Check the target
release before applying current repository behavior to a published artifact.
If prose and code disagree, inspect implementation, callers and tests, identify
the discrepancy and verify the behavior rather than silently choosing one.

Design proposals and roadmaps are not proof of available APIs. Read implementation
status and follow-up sections before using a proposed name. Dated verification
records describe that run's environment and scope; historical Java 21 statements
are not current prerequisites. The [compatibility matrix](../compatibility.md)
distinguishes implementation, configured suites and recorded engine evidence.

## Files that are not current guidance

- Redirect stubs: pages in `docs/` whose body starts with "This guide has moved
  to" exist only so that old GitHub links keep working. Read the linked guide
  instead. The root `.ignore` file excludes them, and their Japanese copies, from
  ripgrep-based searches.
- `memo.txt`: the maintainer's dated working notes (memos). Entries can be newer
  than the guides or already superseded. Use them as leads and verify against the
  code, tests and guides; do not treat them as specifications.
- [Migration TODO](TODO.md): open items with an "Updated" date. Items can be done
  without being checked off; confirm status in the code before acting on one.
- `*-history.md`: dated implementation and verification records moved out of
  long pages. Each entry describes the state when it was recorded. Start from the
  main page; read the history only for the background of a specific change.
- `.tmp-*` files in the repository root are obsolete temporary copies. Do not
  use them as sources.

## Feature implementation and test map

Links point to representative implementation and test files. Read the test setup
before execution: a file's presence proves neither coverage of every case nor a
successful current run. Vendor DDL and metadata changes need the matching dialect's
resolver, version-specific readers/factories and boundary tests; the PostgreSQL
row is an example, not a common implementation for all databases.

| Feature guide | Implementation / entry point | Representative test | Module |
|---|---|---|---|
| [Schema model and XML](../schema/model.md) | [Schema.java](../../sqlapp-core/src/main/java/com/sqlapp/data/schemas/Schema.java) | [SchemaTest.java](../../sqlapp-core/src/test/java/com/sqlapp/data/schemas/SchemaTest.java) | `sqlapp-core` |
| [Viewpoint name resolution](../schema/viewpoints.md) | [SchemaViewpointResolver.java](../../sqlapp-core/src/main/java/com/sqlapp/data/schemas/viewpoint/SchemaViewpointResolver.java) | [SchemaViewpointResolverTest.java](../../sqlapp-core/src/test/java/com/sqlapp/data/schemas/viewpoint/SchemaViewpointResolverTest.java) | `sqlapp-core` |
| [Dialect selection](../schema/jdbc-metadata.md) | [DialectResolver.java](../../sqlapp-core/src/main/java/com/sqlapp/data/db/dialect/DialectResolver.java) | [DialectResolverTest.java](../../sqlapp-core/src/test/java/com/sqlapp/data/db/dialect/DialectResolverTest.java) | `sqlapp-core` |
| [Vendor DDL (PostgreSQL example)](../schema/README.md) | [PostgresCreateTableFactory.java](../../sqlapp-core-postgres/src/main/java/com/sqlapp/data/db/dialect/postgres/sql/PostgresCreateTableFactory.java) | [PostgresCreateTableSqlFactoryTest.java](../../sqlapp-core-postgres/src/test/java/com/sqlapp/data/db/dialect/postgres/sql/PostgresCreateTableSqlFactoryTest.java) | `sqlapp-core-postgres` |
| [Metadata export](../schema/jdbc-metadata.md) | [ExportSchemaXmlCommand.java](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/ExportSchemaXmlCommand.java) | [ExportXmlCommandTest.java](../../sqlapp-command/src/test/java/com/sqlapp/data/db/command/ExportXmlCommandTest.java) | `sqlapp-command` |
| [HTML documentation](../schema/html-documentation.md) | [GenerateHtmlDocsCommand.java](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/html/GenerateHtmlDocsCommand.java) | [GenerateHtmlDocsCommandTest.java](../../sqlapp-command/src/test/java/com/sqlapp/data/db/command/html/GenerateHtmlDocsCommandTest.java) | `sqlapp-command` |
| [ER rendering](../../sqlapp-elk-svg/README.md) | [TableSvgCreator.java](../../sqlapp-elk-svg/src/main/java/com/sqlapp/elk/TableSvgCreator.java) | [TableSvgRenderingTest.java](../../sqlapp-elk-svg/src/test/java/com/sqlapp/elk/TableSvgRenderingTest.java) | `sqlapp-elk-svg` |
| [Value conversion](../data/converters.md) | [Converters.java](../../sqlapp-core/src/main/java/com/sqlapp/data/converter/Converters.java) | [ConvertersTest.java](../../sqlapp-core/src/test/java/com/sqlapp/data/converter/ConvertersTest.java) | `sqlapp-core` |
| [Generic batch INSERT](../data/bulk-insert.md) | [JdbcBatchBulkInsertExecutor.java](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/bulk/JdbcBatchBulkInsertExecutor.java) | [JdbcBatchBulkInsertExecutorTest.java](../../sqlapp-core/src/test/java/com/sqlapp/jdbc/bulk/JdbcBatchBulkInsertExecutorTest.java) | `sqlapp-core` |
| [Migration facade](../migration/verification-and-recovery.md) | [BulkMigration.java](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/migration/bulk/BulkMigration.java) | [BulkMigrationTest.java](../../sqlapp-command/src/test/java/com/sqlapp/data/db/command/migration/bulk/BulkMigrationTest.java) | `sqlapp-command` |
| [Multi-table job execution](../migration/jobs.md) | [BulkMigrationJobExecutor.java](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/bulk/BulkMigrationJobExecutor.java) | [BulkMigrationJobExecutorTest.java](../../sqlapp-core/src/test/java/com/sqlapp/jdbc/bulk/BulkMigrationJobExecutorTest.java) | `sqlapp-core` |
| [SELECT model planning](../gradle-plugin/migration-models.md) | [MigrationModelPlan.java](../../sqlapp-core/src/main/java/com/sqlapp/data/schemas/migration/MigrationModelPlan.java) | [MigrationModelPlanTest.java](../../sqlapp-core/src/test/java/com/sqlapp/data/schemas/migration/MigrationModelPlanTest.java) | `sqlapp-core` |
| [Hierarchical JDBC processing](../data/jdbc-tree-data-session.md) | [JdbcTreeDataSession.java](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/JdbcTreeDataSession.java) | [JdbcTreeDataSessionRestartTest.java](../../sqlapp-core/src/test/java/com/sqlapp/jdbc/sql/JdbcTreeDataSessionRestartTest.java) | `sqlapp-core` |
| [Gradle task registration](../gradle-plugin/task-reference.md) | [DbPlugin.java](../../sqlapp-gradle-plugin/src/main/java/com/sqlapp/gradle/plugins/DbPlugin.java) | [DbPluginTest.groovy](../../sqlapp-gradle-plugin/src/test/groovy/com/sqlapp/gradle/plugins/DbPluginTest.groovy) | `sqlapp-gradle-plugin` |

## Keeping the map current

When an entry point moves or behavior changes, update its guide, implementation
link and representative test together. Add rows for new major workflows rather
than listing every class. Keep proposals and historical evidence clearly labeled.
Run the [documentation checks](build-and-test.md#documentation-checks) and review
Japanese translations before updating their source hashes.
