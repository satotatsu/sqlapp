# Schema XML, SQL and HTML tasks

[Task guide](README.md) · [Setup and connection configuration](getting-started.md)

Schema XML is the shared representation between these tasks. Keep database
product/version information in the XML so SQL generation can resolve the
appropriate dialect. Examples below assume the plugin and runtime dependencies
from the setup guide have already been configured.

The companion example uses `schemas/latest` for a fresh export and
`schemas/baseline` for the reviewed snapshot. Its `generateDiffSql` compares
those locations, while `generateSql` and `generateHtmlDocs` consume the
baseline. This separation is useful because exporting metadata does not
silently change the input used for documentation or migration generation.

## Export database metadata

`exportSchemaXml` reads the configured database and writes Schema XML.

```groovy
tasks.named('exportSchemaXml') {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    includeSchemas.add('public')
    excludeTables.add('temporary_work')
    target = 'catalog'
    dumpRows = false
    outputDirectory = layout.buildDirectory.dir('schema')
    outputFileName = 'Catalog.xml'
}
```

| Property | Type | Behavior |
|---|---|---|
| `dataSource` | Nested configuration | Database to inspect |
| `target` | `Property<String>` | Metadata root; command default is `catalog` |
| `outputDirectory` | `DirectoryProperty` | XML destination directory; set explicitly for predictable output |
| `outputFileName` | `Property<String>` | Filename within the output directory; specify it when another task consumes the file |
| `includeSchemas`, `excludeSchemas` | `ListProperty<String>` | Schema selection |
| `includeTables`, `excludeTables` | `ListProperty<String>` | Table selection |
| `dumpRows` | `Property<Boolean>` | Command default `true`; use `false` to export metadata only |
| `includeRowDumpTables`, `excludeRowDumpTables` | `ListProperty<String>` | Additional selection for row dumping, separate from metadata selection |

Row-dump selections accept case-sensitive table names (`CUSTOMER`) or
schema-qualified names (`PUBLIC.CUSTOMER`). Use `*` to match any sequence of
characters, for example `CUSTOMER*`, `PUBLIC.*`, or `APP*.CUSTOMER*`.
Exclusions take precedence over inclusions. An unset or empty task inclusion
list does not restrict row dumping; use `dumpRows = false` to disable it.

### Choose the metadata target

`target` selects a `MetadataReader`; it is not an arbitrary XML element name.
The default and safest full snapshot is `catalog`. Use a narrower target when
the output contract intentionally contains only that object type.

Common targets are:

| Scope | Singular examples | Collection examples |
|---|---|---|
| Database hierarchy | `catalog`, `schema`, `table` | `catalogs`, `schemas`, `tables` |
| Schema objects | `view`, `mview`, `sequence`, `domain`, `type`, `synonym`, `function`, `procedure`, `trigger`, `externalTable` | Corresponding plural name, such as `views`, `sequences`, or `procedures` |
| Catalog objects | `tableSpace`, `user`, `role`, `setting`, `objectPrivilege`, `routinePrivilege` | Corresponding plural name |
| Table children | `column`, `uniqueConstraint`, `checkConstraint`, `foreignKeyConstraint` | Corresponding plural name |

Additional readers include packages, package bodies, database links, public
synonyms, table links, rules, constants, XML schemas, operators, dimensions,
events, masks, partition functions/schemes, assemblies, and privilege/member
objects. Availability depends on the selected dialect and server version. A
target fails when the resolved dialect does not provide the requested reader.

The singular form writes returned objects directly. Use it only when selection
and database scope guarantee the expected single root object. The plural form
adds a collection root and is appropriate when multiple objects can match. For
example:

```groovy
tasks.named('exportSchemaXml') {
    target = 'tables'
    includeSchemas.add('public')
    includeTables.addAll('customer', 'orders')
    dumpRows = false
    outputDirectory = layout.buildDirectory.dir('schema')
    outputFileName = 'Tables.xml'
}
```

Prefer `catalog` or `schema` when later SQL, documentation, relationship, or
migration work needs surrounding ownership and product metadata. A table-only
or column-only export is useful for focused inspection but may omit context
needed to resolve cross-schema relationships or choose a dialect offline.

`exportAccessSchemaXml` and `exportSqliteSchemaXml` take `inputFile` and
`outputFile` instead of this JDBC export's output directory and filename.
See the [file export examples](README.md#export-an-access-file) for their
configuration and limitations.

## Compare two schema snapshots

```groovy
tasks.named('diffSchemaXml') {
    originalFile = layout.projectDirectory.file('schemas/before.xml')
    targetFile = layout.projectDirectory.file('schemas/after.xml')
}
```

Run `./gradlew diffSchemaXml`. Both properties are `RegularFileProperty`
inputs: `originalFile` is the old schema and `targetFile` the desired schema.
The task reports the comparison through command logging. It does not write a
migration SQL file. Advanced callers can set `equalsHandler` to customize
schema equality; use the same comparison rules when generating corresponding SQL.

Sequence and identity next values (`lastValue`, `identityLastValue`) advance
with every insert, so they are not compared by default. To verify a migration
or to generate `RESTART` statements, compare them explicitly; use the same
setting for `diffSchemaXml`, `generateDiffSql` and `synchronizeSchema`:

```groovy
tasks.named('generateDiffSql') {
    equalsHandler { compareSequenceValues = true }
}
```

A changed next value then becomes `ALTER SEQUENCE ... RESTART WITH` on
PostgreSQL, H2 and HSQLDB, and `RESTART START WITH` on Oracle 18c and later.
Databases that cannot restart in place (Oracle before 18c, DuckDB) and Db2,
which never restarts automatically, fail with the sequence name instead of
skipping it. CREATE starts a sequence at its next value when one is known:
Oracle and DuckDB use it as `START WITH`; PostgreSQL, H2 and HSQLDB keep the
original `START WITH` and add the restart; Firebird sets the generator. Db2
CREATE never applies it.

Schema reading fills these next values where the database exposes them
without consuming a value. Values ahead of the real counter because of
caching are allowed; a value never falls behind it.

| Read | Sequences | Identity / auto-increment |
|---|---|---|
| Next value | PostgreSQL (and YugabyteDB), Oracle, Db2, H2, HSQLDB, DuckDB, Firebird, SQL Server, MariaDB (`next_not_cached_value`), CockroachDB, SAP HANA (`M_SEQUENCES`) | PostgreSQL, Oracle 12c+, Db2, H2, HSQLDB, SQL Server, Firebird 3+, MySQL, SAP ASE (`next_identity`), SQLite `AUTOINCREMENT` (`sqlite_sequence`) |
| Left unknown | Vertica (its catalog reports how many values were distributed, not the counter), Phoenix (CREATE takes an explicit `startValue` instead) | SQLite rowid keys without `AUTOINCREMENT`, which follow the inserted keys |

A next value the reader may not see (missing privileges on the sequence) stays
unknown instead of failing the read. MySQL 8.0.3+ reads `AUTO_INCREMENT` with
`information_schema_stats_expiry` set to 0 for the read, so the cached table
statistics do not hide recent inserts.

Partitions are maintained with a partition policy
([Partition maintenance](partition-maintenance.md)), so by default a comparison
leaves out the partitions of a partitioned table that exists on both sides:
PostgreSQL partitions (`PARTITION OF` tables) and the partition lists of other
databases. Otherwise a comparison with a fixed schema would drop the partitions
that the maintenance created, with their rows. A new partitioned table is still
created with its partitions, and a changed partition key is still compared. To
create, change and drop partitions with the comparison, set:

```groovy
tasks.named('generateDiffSql') {
    equalsHandler { comparePartitions = true }
}
```

With `comparePartitions`, a PostgreSQL table that becomes a partition is
attached (`ALTER TABLE parent ATTACH PARTITION table FOR VALUES ...`, with the
bound of the schema, after the other changes), and a partition that becomes a
table of its own is detached (`ALTER TABLE parent DETACH PARTITION table`,
before them). The other partition changes (a changed partition key, and with
`comparePartitions` a changed bound or parent of a partition) stop the SQL
generation with an error that lists every such change: a new bound by DETACH
and ATTACH would check every row and lock a default partition. Bounds are compared by meaning,
so a bound read in another time zone (`+09` and `+00` for the same instant) is not
a change. To leave the changes out and generate the rest, set:

```groovy
tasks.named('generateDiffSql') {
    equalsHandler { skipPartitionChanges = true }
}
```

Each skipped change is then written as a `-- WARNING: not applied, ...` comment
(`SqlType.COMMENT`) at the start of the generated SQL.

## Generate CREATE SQL

```groovy
tasks.named('generateSql') {
    targetFile = layout.projectDirectory.file('schemas/after.xml')
    sqlType = 'CREATE'
    outputDirectory = layout.buildDirectory.dir('sql/create')
    outputAsMultiFiles = true
    encoding = 'UTF-8'
}
```

Run `./gradlew generateSql`. `targetFile` is required for this workflow.
`sqlType` is a string mapped to sqlapp's SQL type; the command default is
`CREATE`. `includeSchemas`, `excludeSchemas`, `includeTables` and
`excludeTables` can filter generated operations. Available operations depend
on the object and database dialect.

## Generate change SQL

```groovy
tasks.named('generateDiffSql') {
    originalFile = layout.projectDirectory.file('schemas/before.xml')
    targetFile = layout.projectDirectory.file('schemas/after.xml')
    outputDirectory = layout.buildDirectory.dir('sql/diff')
    outputAsMultiFiles = true
    withVersionDown = false
    encoding = 'UTF-8'
}
```

Run `./gradlew generateDiffSql`. Both XML inputs are needed. Set
`withVersionDown` explicitly: it is declared as a non-optional task input
without a convention. With no schema changes, no SQL files are generated.
Both SQL generators write SQL to files or standard output; they do not apply
the generated statements to the database. Review the output before using it
in a migration, especially when removing or changing columns.

A trigger, view, function or procedure whose definition changed is replaced:
SQL Server 2016 SP1 and later use `CREATE OR ALTER`, which keeps its
permissions; products without their own ALTER for the object drop it and
create it again, so permissions granted on it must be granted again. Before
this, such changes produced no SQL on SQL Server, MySQL, H2 and other products,
and the target kept the old definition.

### SQL output options

| Property | Type | Behavior when omitted |
|---|---|---|
| `outputDirectory` | `DirectoryProperty` | SQL is sent to standard output |
| `outputAsMultiFiles` | `Property<Boolean>` | `true`: one file per SQL operation |
| `encoding` | `Property<String>` | `UTF-8` for generated SQL files |
| `changeNumberStep` | `Property<Object>` converted to a number | 10 between generated change numbers |
| `numberOfDigits` | `Property<Object>` converted to a number | 19 digits, padded with zeros |
| `lastChangeNumber` | `Property<Object>` converted to a number | Uses the latest existing SQL version in the output directory, otherwise a timestamp-derived number |

An existing output directory's SQL versions take precedence over
`lastChangeNumber`. Generation into a directory with earlier output can
therefore allocate new numbers on subsequent runs. Use a dedicated directory
for each reviewed change set rather than treating it as a deterministic
single-file overwrite.

`generateSql` supports `outputAsMultiFiles = false` to combine operations into
one numbered file. For `generateDiffSql`, prefer the multi-file example above:
its single-file implementation distinguishes an existing directory from a
nonexistent path, while Gradle declares the property as an output directory.
`withVersionDown` is only used by its single-file branch; it has no effect in
multi-file mode. These are current implementation limitations.

## Generate HTML documentation and ER diagrams

```groovy
tasks.named('generateHtmlDocs') {
    targetFile = layout.projectDirectory.file('schemas/after.xml')
    outputDirectory = layout.buildDirectory.dir('docs/database')
}
```

Run `./gradlew generateHtmlDocs`, then inspect the HTML output directory.
The output includes local `assets/` for syntax highlighting and third-party
license notices; table controls and browsing require no CDN connection.
This task consumes saved metadata and can run independently of the database.
See [HTML database documentation](../schema/html-documentation.md) for the generated
site's pages, table details, ER navigation and output layout.

| Property | Type | Purpose |
|---|---|---|
| `targetFile` | `RegularFileProperty` | Input Schema XML for the single-file workflow |
| `outputDirectory` | `DirectoryProperty` | Generated documentation destination |
| `dictionaryFileDirectory` | `DirectoryProperty` | Optional dictionary files for documentation |
| `foreignKeyDefinitionDirectory` | `DirectoryProperty` | Optional virtual foreign-key definitions |
| `viewpointsFile` | `RegularFileProperty` | Optional external viewpoint definitions |
| `viewpointId` | `Property<String>` | Select a named viewpoint |
| `multiThread` | `Property<Boolean>` | Optional command threading override |
| `renderOptions` | `Property<RenderOptionExtension>` | Advanced rendering configuration |

For a viewpoint-specific document, add the following to the task:

```groovy
viewpointsFile = layout.projectDirectory.file('viewpoints.yaml')
viewpointId = 'sales'
```

See [Schema viewpoints](../schema/viewpoints.md) for the YAML format, table
resolution rules, and reuse with Loader generation. A viewpoint can include
tables from the shared Schema model without changing the underlying XML.

### Downloading Mermaid ER diagrams

HTML generation also writes UTF-8 Mermaid ER source (`.mmd`) next to every
SVG in `diagrams/`. Use the **Mermaid (.mmd)** download link above an ER diagram
to retrieve its source. This applies to catalog, schema and viewpoint diagrams,
including physical/logical names and compact/detail column selections.
No additional configuration or Mermaid installation is needed to generate files;
relationship pages and schema details continue to display SVG. Table detail pages
do not embed relationship or viewpoint diagrams.

Open the downloaded source with a Mermaid renderer supporting ER entity aliases
(see the [Mermaid ER syntax](https://mermaid.js.org/syntax/entityRelationshipDiagram)).
The repository includes a complete [Mermaid output sample](../examples/sqlapp-er-diagram.mmd)
covering columns, key markers, foreign keys, inheritance and partition tables.
Tables have generated IDs and qualified display labels so equal table names in
different schemas remain distinct. Column names remain unchanged when Mermaid
syntax permits it. Normalized names receive a numeric suffix only when they would
otherwise collide. Comments contain only details lost during normalization and
`NOT NULL`, avoiding repetition of the displayed name and type. Primary, foreign
and unique keys are marked. Foreign keys are emitted
only when both tables are included, with nullability and uniqueness determining
cardinality. Composite keys produce one relationship per constraint.

Inheritance and partition-table relationships are also emitted when both endpoints
are selected, using `child }o..o{ parent : "inherits"` and
`child }o..|| parent : "partition of"`. These labels describe table structure, not
foreign keys: their endpoint markers represent table-level multiplicities, not
row cardinalities. Inheritance allows multiple parents; a partition table has one
immediate partition parent. Generated source includes this explanation as comments.
When the same parent is recorded as both inheritance and partition metadata, only
`partition of` is emitted. Multi-level partitions emit each selected child/parent
pair.
Partitions that are not modeled as separate Schema tables are not synthesized
as entities. SVG layout/style information is not exported.

For Java callers, `new TableMermaidCreator().generate(tables)` in `sqlapp-elk-svg`
generates source directly from Schema tables. Pass `NameMode.LOGICAL` to its
constructor for logical names. `TableSvgCreator.generateMermaid(tables)` additionally
uses that SVG creator's column selection and table overrides. These are additive
APIs; existing task properties and SVG output formats are unchanged.

### Table DDL

Each table detail page has a **DDL** tab containing escaped, SQL-highlighted
`CREATE` DDL generated from the same Schema table. The generator selects the
database dialect from the catalog product metadata. Schema XML without product
metadata uses sqlapp's default dialect, allowing standalone documentation
generation without a database connection. DDL generation failures fail the HTML
command instead of producing an empty or misleading tab.

## Implementation and test references

- [ExportSchemaXmlTask](../../sqlapp-gradle-plugin/src/main/java/com/sqlapp/gradle/plugins/ExportSchemaXmlTask.java)
  and [export test](../../sqlapp-gradle-plugin/src/test/groovy/com/sqlapp/gradle/plugins/ExportSchemaXmlTaskTest.groovy)
- [GenerateSqlTask](../../sqlapp-gradle-plugin/src/main/java/com/sqlapp/gradle/plugins/GenerateSqlTask.java)
  and [SQL generation test](../../sqlapp-gradle-plugin/src/test/groovy/com/sqlapp/gradle/plugins/GenerateSqlTaskTest.groovy)
- [GenerateDiffSqlTask](../../sqlapp-gradle-plugin/src/main/java/com/sqlapp/gradle/plugins/GenerateDiffSqlTask.java)
- [GenerateHtmlDocsTask](../../sqlapp-gradle-plugin/src/main/java/com/sqlapp/gradle/plugins/GenerateHtmlDocsTask.java)
  and [HTML generation test](../../sqlapp-gradle-plugin/src/test/groovy/com/sqlapp/gradle/plugins/GenerateHtmlDocsTaskTest.groovy)
