# Upgrading sqlapp

Upgrade all sqlapp modules as one tested unit. A change in the Schema model,
metadata reader, dialect, command layer, or Gradle task can affect generated
XML and SQL even when application source still compiles.

This guide describes consumer-side verification. It does not require a live
production database and does not replace database-vendor upgrade guidance.


## TOML root values

Jackson 3.3 now rejects root-level arrays when writing TOML instead of producing
invalid TOML. When calling `TomlConverter.toJsonString`, place lists under a named
key, for example `Map.of("items", rows)`. The command row-export format already
uses object roots and requires no configuration change.

## Apache POI 6

`sqlapp-core` and `sqlapp-command` now expose Apache POI 6.0.1 instead of 5.5.1.
POI 6 removes deprecated APIs and requires Java 17 or later; sqlapp already
requires Java 25. Recompile integrations that use POI types exposed by sqlapp
and update calls to removed POI APIs. sqlapp's Excel formula reader continues
to evaluate formulas rather than relying on cached cell values. There is no
sqlapp configuration or Schema XML change.

## Offline HTML assets

Generated HTML now uses native JavaScript for table controls and bundled syntax
highlighters. Remove `cdnScheme` and `withJquery` from Java `RenderOptions` and
Gradle `RenderOptionExtension` configuration; those properties and their accessors
have been removed. No replacement settings are required. `HighlightMethod.getJs()`,
`getCss()` and `getCommonPath()` now return local `assets/` paths instead of CDN
URLs. Custom templates must use page-relative asset paths (`../` for detail pages).
Keep the generated `assets/` directory, including `NOTICE.txt`, both `LICENSE`
files and `SOURCES.sha256`, when publishing or copying the documentation.

## Transform replacement defaults


`MigrationModelExecutionSettings.DEFAULT`, model commands and Gradle tasks now
use `Replacement.AUTO` instead of an explicit `TRUNCATE`. PostgreSQL, Aurora
PostgreSQL and AlloyDB resolve AUTO to TRUNCATE; YugabyteDB and CockroachDB resolve
it to DELETE. Execution evidence records the resolved operation. Explicit
TRUNCATE is rejected on the latter engines. No model YAML change is required.
Update exhaustive switches over `Replacement`, default-value assertions and
custom executors that inspect settings. `isDefault()` now identifies AUTO with
the default lock timeout; an explicit replacement is an override.

## Transform publication outcomes

MySQL and MariaDB Transform publication exceptions now share
`com.sqlapp.jdbc.bulk.MigrationModelPublicationException.Outcome`. The
MySQL-specific exception class and the meaning of `outcome()` and `target()`
are retained, but the enum's binary name and the return type of `outcome()`
have moved from `MySqlModelPublicationException.Outcome` to the shared type.
Update explicit imports to the shared enum and recompile consumers with all
updated sqlapp modules. Existing model YAML and MySQL ownership/lineage markers
are unchanged; MariaDB uses its own ownership namespace.

## Schema diff

The schema diff no longer guesses column renames. When one column disappears and
another appears at the same position, the diff now reports a DROP and an ADD, and
`generateDiffSql` generates them, instead of a `RENAME COLUMN`. A wrong guess used to
keep the old values in a column with a different meaning; a DROP is now visible, and
`diagnoseDdlRisk` reports it as `DDL002`. Most databases cannot add a column in the
middle of a table, so the position was weak evidence for a rename.

To keep the previous behavior, set the rename detection of the equals handler to
`INFER`:

```groovy
generateDiffSql {
    equalsHandler {
        setColumnRenameDetection(com.sqlapp.data.schemas.ColumnRenameDetection.INFER)
    }
}
```

In Java, use `new DefaultSchemaEqualsHandler().setColumnRenameDetection(ColumnRenameDetection.INFER)`.
With `NONE`, the Firebird and H2 ALTER factories no longer reject a table diff that
has both a dropped and an added column. With `INFER`, the previous ambiguity checks
still apply.

To rename columns without guessing, declare the renames in a YAML file and set
`columnRenameDetection` to `EXPLICIT` with `columnRenamesFile` on `generateDiffSql`,
`diffSchemaXml` and `diagnoseDdlRisk`. Only the declared pairs become renames; see
[column rename declarations](gradle-plugin/column-renames.md).

The diff now also compares the scale of types that have one, such as DECIMAL and
NUMERIC. A change of only the scale used to be ignored and is now a difference that
generates SQL.

## SQL generation

The generic JDBC column reader now rejects generated columns when their expression
cannot be preserved. Use a vendor metadata reader that reads the generation formula
or complete table DDL. A derived reader can populate `Column.formula` in
`createColumn` or `completeColumn`; the latter runs before validation and allows
Access metadata to supply calculated-column expressions from its native file.
Readers that enrich metadata in bulk can override
`validateGeneratedColumn` and validate after enrichment.

For standard JDBC TIME and TIMESTAMP declarations, column and routine-argument display widths are
converted to fractional-second precision. Unrecognized widths fail with an
actionable error rather than producing an invalid precision. Vendor-specific
datetime declarations remain the responsibility of their metadata reader.

Quoted user type names retain their quotes, case and internal whitespace through
Schema XML and SQL generation. SQL line comments recognize CR, LF and CRLF line
endings while literal values retain their original characters.

Unique indexes with expressions or unresolved key components are excluded from
row-key selection instead of using only their resolved columns. Explicit
`NOT_NULL_UNIQUE_INDEX` selection now throws `MissingWhereClauseKeyException`
when no usable index exists, preventing an unconditional UPDATE or DELETE.
Constraint deletion accompanying a table rename uses the renamed owner.

Condition-based `UPDATE_TABLE`, `UPDATE_FOR_APP` and `DELETE_FOR_APP` generation
also supports tables without a usable key. Available keys remain excluded from
UPDATE assignments; ordinary keyed UPDATE and DELETE still require a usable key.
Root-row DELETE generation now uses distinct parent aliases across multiple
ancestor levels, including the root-row predicate.

Partial unique indexes are no longer used as unconditional row keys by the
shared SQL factories. Provide a primary key or a full-table unique key when
generating keyed UPDATE, DELETE, MERGE or INSERT SELECT NOT EXISTS statements.
UPDATE generation now throws `IllegalArgumentException` when no updatable
non-key columns remain, instead of returning SQL with an empty SET clause.
Table differences follow foreign-key dependency order for creation and deletion;
combined column renames and definition changes rename the column first.
Public method signatures and Schema XML formats are unchanged.

## JDBC SQL template execution

`JdbcBatchUpdateHandler` now rejects dynamic templates on its default fast batch
path instead of reusing the first row's SQL structure for later rows. Fixed SQL
continues to use `reEval()`. Set `evaluateSqlPerRow` through
`setEvaluateSqlPerRow(true)` when using conditionals, loops, variable-length bind
lists, SQL replacement/output, includes, custom nodes or parameter operator
overrides. See [JDBC SQL templates](data/jdbc-sql.md) for examples and transaction
boundaries. Batch size 1 or less already evaluates every row independently.

Generated-key callbacks supplied in handler constructors now run on ordinary
context-based execution. SQL registry single-string registration, cache loading,
include expansion, conditional branches, mixed JDBC results and INOUT binding
also have corrected behavior. Collection clones now have independent bind
parameter containers; their values and stream references remain shared.
Public method signatures and Schema XML formats are preserved.

## Legacy Graphviz renderer removal

The legacy `sqlapp-graphviz` module has been removed from this source tree and
will no longer be built or published by it. Applications importing
`com.sqlapp.graphviz` must migrate their rendering code to `sqlapp-elk-svg`;
the ELK API is not a drop-in replacement. Current HTML documentation and ER
diagram commands already use ELK and require no renderer configuration change.
Previously published Graphviz artifacts are not deleted by this change.

## 1. Record the current inputs

Before changing versions, record:

- the current sqlapp plugin and module version;
- Java and Gradle or Maven versions;
- the database product and exact server version;
- the JDBC driver coordinate and resolved version;
- the resolved sqlapp dialect class;
- relevant task or command configuration; and
- a reviewed Schema XML snapshot from the current version.

Keep credentials and row data out of the record. For a metadata-only baseline,
export with `dumpRows = false`. The Schema snapshot captures what the current
metadata reader understood, not just what dependencies were declared.

## 2. Align every sqlapp version

Use one version for the Gradle plugin, core, command, renderer, test support,
and dialect artifacts.

```groovy
plugins {
    id 'com.sqlapp.db' version '<sqlapp-version>'
}

def sqlappVersion = '<sqlapp-version>'

dependencies {
    implementation "com.sqlapp:sqlapp-core:${sqlappVersion}"
    runtimeOnly "com.sqlapp:sqlapp-core-postgres:${sqlappVersion}"
}
```

Gradle's `plugins` block requires a literal or settings-provided plugin version,
so keep it visibly aligned with the dependency property.

```xml
<properties>
  <sqlapp.version>YOUR_SQLAPP_VERSION</sqlapp.version>
</properties>
```

Use `${sqlapp.version}` for every Maven sqlapp dependency. sqlapp does not
currently provide a BOM, so a shared property prevents an old dialect or
command JAR from remaining on the runtime classpath.

## 3. Keep the JDBC driver decision explicit

Declare the driver directly instead of letting a dialect's current transitive
dependencies silently choose it. Decide whether to upgrade the driver in the
same change.

For a sensitive database, consider verifying separately:

1. new sqlapp with the existing driver;
2. existing sqlapp with the new driver; and
3. the final combined versions.

The [compatibility matrix](compatibility.md) records versions used by repository
tests. It is evidence, not an automatic guarantee for another environment.

## 4. Inspect dependency resolution

Gradle:

```shell
./gradlew dependencies --configuration runtimeClasspath
./gradlew dependencyInsight --dependency sqlapp-core --configuration runtimeClasspath
```

Maven:

```shell
./mvnw dependency:tree "-Dincludes=com.sqlapp:*"
```

Confirm that one sqlapp version is selected and that the intended dialect and
driver are present. Check the packaged application as well as the compile
classpath; dialects are discovered at runtime through service descriptors.

## 5. Verify without changing data

Start with read-only or file-only operations:

1. compile the build configuration and resolve dependencies;
2. connect to a disposable or authorized non-production database;
3. confirm the resolved dialect;
4. export metadata with `dumpRows = false`; and
5. generate HTML or SQL from saved XML without executing it.

Do not begin verification with migration, SQL execution, import, repair, or
bulk-load tasks.

## 6. Compare Schema XML

Export the same database with old and new versions using identical filters.
Keep the outputs separate, for example `verification/old/Catalog.xml` and
`verification/new/Catalog.xml`.

Review changes in:

- catalog, schema, table, and column identity;
- type, length, precision, scale, and nullability;
- primary, unique, foreign-key, and check constraints;
- indexes, sequences, defaults, and generated values;
- views, routines, and dialect-specific objects; and
- product metadata used for offline dialect selection.

Formatting or ordering can create a large textual diff. Use schema comparison
or targeted object inspection to separate semantic changes from serialization
order. A metadata improvement may legitimately change representation; verify
that the new model can document or recreate the intended object correctly.

## 7. Review generated SQL

Generate SQL into a new empty directory. Compare every `SqlOperation`, including
statements before or after the main table DDL.

Check identifier quoting, type mapping, defaults, generated values,
identity/sequence behavior, constraints, indexes, vendor clauses, transaction
operations, and statements absent because a dialect has no factory.

Apply the result only to a disposable database first, then read its metadata
back and compare it with the intended model.

## 8. Verify database-changing workflows

For migrations, imports, synchronization, loaders, and bulk operations, test
both success and forced failure. Confirm:

- transaction boundaries and partial commits;
- retry and resume behavior;
- checkpoint, lease, fingerprint, and approval validation;
- rollback or restoration behavior;
- idempotency of an intentional rerun; and
- reports after success and failure.

Do not copy old checkpoints or approvals into a new-version test unless their
compatibility is what the test is intended to prove.

## 9. Update reviewed baselines deliberately

Replace committed Schema XML, generated SQL, or approval artifacts only after
their semantic changes are understood. Keep the old artifact in source history
for review.

Do not automatically feed a fresh metadata export into a production migration.
Keep fresh metadata, reviewed desired state, generated plan, and execution
approval as separate stages.

## Rollback plan

Retain the previous pinned coordinates, reviewed XML and SQL, application
artifact, migration reports, and database backup/restore procedure. Rolling
back application dependencies does not reverse DDL or migrated data; database
rollback must be designed and verified separately.

## Upgrade checklist

- [ ] Java and build-tool versions satisfy the new baseline.
- [ ] All sqlapp artifacts resolve to one version.
- [ ] The JDBC driver version is explicit.
- [ ] The expected dialect resolves from target server metadata.
- [ ] Old and new Schema XML were compared.
- [ ] Generated SQL was reviewed on a disposable database.
- [ ] Outputs were written to separate directories.
- [ ] Success, failure, and rerun behavior were tested.
- [ ] Credentials and production row data are absent from artifacts.
- [ ] Application and database rollback procedures are ready.

See [Published artifacts](artifacts.md), [Compatibility](compatibility.md), and
[Logging and diagnostics](logging-and-diagnostics.md) for supporting details.
