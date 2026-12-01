# Databricks dialect

Databricks SQL / Runtime dialect for **Unity Catalog**, using the shared sqlapp
Schema model, SQL factories, typed JDBC binders and batch executor. The production
module depends only on sqlapp-core; consumers supply their JDBC driver.
Generic Spark, Hive and `hive_metastore` are not supported.

## Getting started

Add `com.sqlapp:sqlapp-core-databricks` at the same version as sqlapp-core, plus a
Databricks JDBC driver, to the runtime classpath. Inside this repository:

```groovy
runtimeOnly project(':sqlapp-core-databricks')
```

Use the normal entry point; ServiceLoader registers both the Dialect resolver and
Bulk Insert and Bulk Upsert providers. Never put a token in a JDBC URL, source file or log.

```java
var dialect = com.sqlapp.data.db.dialect.DialectResolver.getInstance()
    .getDialect(connection);
var reader = dialect.getCatalogReader().getSchemaReader();
reader.setCatalogName("workspace");
reader.setSchemaName("my_schema");
var schema = reader.getAllFull(connection).getFirst();
var operations = dialect.createSqlFactoryRegistry()
    .createSql(schema, com.sqlapp.data.db.sql.SqlType.CREATE);
```

Catalog/schema/table/function/constraint filters are bound and normalized to
lowercase, matching Unity Catalog storage. Column names and nested field names
retain their case. Restrict catalog/schema on large metastores. Visibility depends
on the current user's privileges; absence in metadata does not prove absence.

## Resolution and version boundaries

JDBC product versions can identify the driver or Spark, not Databricks Runtime.
After recognizing the product/driver/URL, one `current_version()` query selects a
connection-specific profile. Only SQLSTATE `42883` (unresolved routine on old
Runtime versions) falls back to the conservative baseline; other failures propagate.

| Profile | Capabilities added | Validation |
| --- | --- | --- |
| `Databricks` | Runtime 10.4 LTS baseline, scalar/Delta SQL and full table/view definitions | Offline fixtures |
| `Databricks11_3` | Set-based PK/FK/UNIQUE metadata and SQL scalar functions | Boundary fixtures |
| `Databricks13_3` | `TIMESTAMP_NTZ` and PK/FK DDL | Boundary fixtures and modern Warehouse |
| `Databricks14_1` | Materialized view and streaming-table full-DDL metadata | MV live-tested; streaming fixtures only |
| `Databricks18_2` | Informational UNIQUE constraint DDL | Runtime boundary fixtures; SQL Warehouse validation below |

SQL Warehouse versions from 2026.46 onward use the 18.2 capability profile.
Versions from 2025 through 2026.45 conservatively use the 14.1 profile; earlier
SQL Warehouse versions use the baseline. This does not claim
that a SQL Warehouse runs a particular Runtime release. Exported Schema/Catalog
XML stores canonical Databricks identity and the actual `current_version()`
major/minor values, allowing offline resolution without a JDBC connection.

Product names `Databricks` and `Databricks SQL` are recognized directly. `Spark`,
`Apache Spark` and `SparkSQL` require a Databricks driver name or a
`jdbc:databricks:` URL. Ordinary Spark is never identified solely by its hostname
or Spark version. `DialectHolder.defaultDialect` is intentionally the old baseline;
prefer automatic connection resolution for a modern Warehouse.

## Metadata and recreation

- Catalogs, schemas, tables, views, ordered columns and native type expressions.
- PK/UNIQUE and FK column pairs are retrieved in set-based, ordered queries.
  Databricks keys are **not enforced**; `databricks.enforced=false` is retained in
  constraint specifics. A declared key does not establish actual data uniqueness.
- Table/view/MV `definition` contains executable `SHOW CREATE TABLE` output.
  It is authoritative for native storage, table properties, generated expressions,
  column defaults, identity, partitioning, schedules and view column declarations.
- Full table reads enrich identity start/step, generation expressions and column
  defaults from that already fetched DDL, without extra per-column queries.
- SQL scalar and table functions use `statement`, typed arguments and modeled
  scalar/table returns. Parameter defaults/comments, result-column names/comments,
  determinism and routine comments survive XML without a complete definition.
  Existing complete CREATE definitions remain supported and take precedence.
- Schema creation composes shared traversal, ordered as tables, functions, views
  and materialized views. Table dependency ordering uses the shared model.
- Full definitions survive Schema XML and take precedence during recreation.
  They retain original qualified names; changing model names does **not** relocate
  native definitions. External objects/dependencies must already exist or be
  included in a correctly ordered deployment.

Full DDL needs **one SHOW CREATE per relation** after the listing result set
closes. There is no bulk equivalent containing all native table/view attributes.
SQL functions additionally need **one DESCRIBE FUNCTION EXTENDED per function**:
`information_schema.parameters.parameter_default` is reserved NULL, and defaults
must not be silently lost. Routine and parameter listings use one joined query. Table-function result columns
use one additional query for the requested set, never one query per result column.
The live Warehouse reports table functions as `TABLE_TYPE`; both that value and
the documented `TABLE` value are recognized.
Both per-object exceptions are intentional; ordinary metadata and constraints are
set-based. Offline tests cover query counts and JDBC resource closure.

## SQL generation and value transfer

- Managed Delta tables from Schema columns: scalar/nested types, NOT NULL,
  IDENTITY, generated expressions, defaults, comments, PK/FK and CHECK.
  PK/FK DDL requires the 13.3 profile; catalog metadata is available from 11.3. CHECK constraints are emitted as subsequent ALTER operations. Default columns add the required
  `delta.feature.allowColumnDefaults` property on newly created tables.
- Full native table/view/MV/function definitions; regular catalog/schema creation;
  table/view/MV/function drop, empty-schema drop with RESTRICT, and table truncate.
- SELECT, INSERT, INSERT_ROWS, UPDATE, DELETE and row MERGE. UPDATE/DELETE/MERGE
  use the shared matching-key selection. MERGE requires a nonempty matching key;
  automatic MERGE into identity tables is rejected.
- ALTER: table/column rename, column add/drop, type/default/nullability/comment
  changes, table comments, and supported constraint add/drop. Server/table feature
  prerequisites still apply, for example Delta column mapping for rename/drop.
  ALTER never enables table features or silently converts/rebuilds existing data.
- Bulk Insert SPI delegates the shared JDBC batch path with the same exact typed
  binders. It explicitly reports **no caller-transaction atomicity guarantee**.
  Transaction/vendor flags unsupported by that path fail before writing.
- String literals escape quotes, backslashes, newline/tab and NUL; identifiers use
  doubled backticks. SQL splitting supports regular/raw literals and identifiers.

### Exact representations

| SQL type | Java/transport representation |
| --- | --- |
| Integral/boolean/floating types | Shared typed JDBC handlers |
| DECIMAL | BigDecimal; implicit scale reduction or overflow is rejected |
| STRING | String |
| BINARY | byte[] through exact hex text (the Statement API rejects BINARY parameters) |
| DATE | LocalDate, including pre-Gregorian dates |
| TIMESTAMP | Instant through UTC epoch microseconds; shared type TIMESTAMP_WITH_TIMEZONE |
| TIMESTAMP_NTZ | LocalDateTime, preserving wall-clock time |
| INTERVAL (13 standard year-month/day-time qualifiers) | Shared IntervalValue; exact text JDBC binding and projection |
| ARRAY / MAP / STRUCT | Canonical JSON text with the original native type expression |

Temporal handlers reject fractional precision beyond six digits rather than round.
JSON projection includes nested null fields, UTC timestamp interpretation and six
fractional digits. Reconstruction uses `from_json` with FAILFAST. Supply canonical
JSON for the declared type; this is not a general conversion of arbitrary JSON to
an unrelated target schema. Non-JDBC/custom SELECTs must use the handler's read
projection for temporal and binary values. The shared JdbcDynamicRowIteratorHandler selects
these projections automatically. For generated DML use
`dialect.createJdbcHandler(node).execute(connection, row)` so parameter binding
also retains the dialect; a manually constructed generic JdbcHandler needs its
Dialect set explicitly.

## Common API coverage compared with Phoenix and DuckDB

The common workflows use the same Schema model and SPI as the existing dialects.
Vendor-specific index, sequence and transaction features are not interchangeable.

| Workflow | Databricks implementation |
| --- | --- |
| Discovery and export | Catalog/schema/table/column/key/view/MV/SQL scalar/table-function readers; Schema XML recreation |
| DDL and differences | Delta CREATE/ALTER/DROP, generated/identity/default columns, PK/FK and CHECK; View query/name/comment changes and Function replacement |
| Application reads | Typed SELECT and native LIMIT/OFFSET paging, filtering, ordering, count queries |
| Row migration | State.Added/Modified/Deleted and explicit INSERT/UPDATE/DELETE for Row/RowCollection; UPDATE/DELETE require complete non-null modeled primary keys |
| Comments | Table/view/table-column/schema/catalog comments; null clears comments (columns use an empty comment) |
| Statistics | ANALYZE TABLE COMPUTE STATISTICS, scoped to the requested table |
| Bulk transfer | BulkInsertResolver and BulkUpsertResolver services with exact existing type handlers; MERGE_TABLE through shared source-table options |
| Unsupported operations | Explicit errors; no silent empty SQL fallback |
| Module packaging | ServiceLoader resources and the repository-convention module descriptor |

### Bulk Upsert

Use the shared high-level API. Specify match columns unless a modeled primary key
is available. The default transaction requirement is deliberately rejected:
Databricks staging DDL/loading and MERGE cannot share a caller transaction.

```java
var options = com.sqlapp.jdbc.bulk.BulkUpsertOption.builder()
    .keyColumn("id")
    .useTransaction(false)
    .build();
long affected = com.sqlapp.jdbc.bulk.BulkUpsertResolver.execute(connection, table, options);
```

The target model must include catalog, schema and table names. A new UUID-named
managed Delta staging table is created in that same schema, loaded with the shared
JDBC batch executor and removed in finally. One MERGE changes the target after
all source rows pass shared duplicate-key validation. Update-only, insert-only,
selected update columns and shared duplicate selection strategies are supported.
A custom staging name must be a simple identifier distinct from the target;
CREATE never replaces an existing table, and failed CREATE never drops it.
A cleanup failure is reported and retained as suppressed when another failure
already exists. Identity targets and transaction/lock/trigger/encryption options
without a verified contract fail explicitly. CREATE TABLE privilege in the target
schema is required. Streaming source memory/duplicate behavior follows the shared
BulkUpsertPlan, including its buffering for custom duplicate selection.

## Explicit boundaries

- No automatic relational index/sequence/temporary-table generation, cloud-file COPY
  optimization, atomic table replacement or snapshot provider. These are explicit
  implementation boundaries, not claims that every Databricks engine lacks them.
  Bulk Upsert is supported as described above; multi-statement atomicity is not.
- UNIQUE generation requires Runtime 18.2+ or SQL Warehouse 2026.46+; earlier
  profiles reject it. These are informational, non-enforced constraints and do
  not imply NOT NULL. SQL Warehouse selection uses a conservative verified
  boundary, rather than asserting when the service first introduced UNIQUE.
- Cross-catalog FK metadata cannot be represented reliably by the shared relation
  model: full-detail reads reject it explicitly rather than bind the wrong table.
  Standalone table listings still retain its complete native CREATE definition.
- CHECK/native physical properties remain authoritative in complete table DDL;
  they are not all expanded into separate metadata components. Automatic physical
  design/storage changes require reviewed native SQL.
- Python/Java/Scala function metadata, procedures, grants/policies,
  and newer types such as TIME, VARIANT and geospatial types have no inferred codec
  or automatic recreation contract. Unsupported routine reads fail explicitly.
- New external/non-Delta/streaming tables require complete native DDL. Streaming
  definitions can be read on the 14.1 profile, but have not been live-tested here.
- No cross-workspace ownership, dependency, privilege, transaction/snapshot or
  cross-version guarantee is inferred from one tested Warehouse. DDL rollback is
  explicitly unsupported. Multi-statement operations can partially succeed.

## Verification

Offline tests do not require credentials or access an external database:

```powershell
.\gradlew.bat :sqlapp-core-databricks:test
```

Live tests are separate from `test` / `check`. Set the following **process**
environment variables locally (TOKEN is the PAT, never a command-line argument):

- `SQLAPP_DATABRICKS_HOST` (hostname only)
- `SQLAPP_DATABRICKS_HTTP_PATH`
- `SQLAPP_DATABRICKS_TOKEN`
- `SQLAPP_DATABRICKS_CATALOG` (a catalog where disposable test schemas are allowed)

After explicitly authorizing DDL/DML for that target:

```powershell
.\gradlew.bat :sqlapp-core-databricks:integrationTest -PdatabricksAllowDdl=true
```

Every live scenario creates a new `sqlapp_verify_<UUID>` schema, writes only its
own synthetic objects/data, and drops that schema in `finally`. Results are never
reused from an earlier server run. The Databricks JDBC 3.3.3 dependency is limited
to this opt-in integration source set and is not published as a driver dependency.

Live verification used Java 25 / JDBC 3.3.3 / Free Edition SQL Warehouse
**2026.46**. The driver reported `SparkSQL` and product version
`3.3.3`; Spark `version()` was `4.2.0`. Only `current_version()` was used to select
Databricks capabilities. Verified scenarios cover Schema XML recreation with
PK/FK/views, SQL functions with parameter defaults/comments, identity/generated
columns, defaults, materialized view recreation, ALTER, scalar/nested JDBC batch
transfer, row MERGE/UPDATE/DELETE, and temporal values across UTC, Los Angeles and
Tokyo sessions. Old Runtime binaries were not available; those boundaries are
verified with fixtures, not claimed as live compatibility runs. Java 25 emits
Unsafe/native-access warnings from the driver; they did not prevent these checks.

## Primary references

- [Information schema](https://docs.databricks.com/aws/en/sql/language-manual/sql-ref-information-schema)
- [COLUMNS](https://docs.databricks.com/aws/en/sql/language-manual/information-schema/columns)
- [KEY_COLUMN_USAGE](https://docs.databricks.com/aws/en/sql/language-manual/information-schema/key_column_usage)
- [PARAMETERS](https://docs.databricks.com/aws/en/sql/language-manual/information-schema/parameters)
- [current_version](https://docs.databricks.com/aws/en/sql/language-manual/functions/current_version)
- [SHOW CREATE TABLE](https://docs.databricks.com/aws/en/sql/language-manual/sql-ref-syntax-aux-show-create-table)
- [Data types](https://docs.databricks.com/aws/en/sql/language-manual/sql-ref-datatypes)

### Verification result (2026-12-01)

All **73 offline tests** passed with zero failures/errors/skips against current
core sources. The initial full run exposed a clustering parser regression;
after the parser update, the three physical-layout tests and then the entire
offline suite were rerun successfully. These tests cover explicit and automatic
clustering boundaries and preservation of nested clustering expressions.

The full live suite passed **13 scenarios** on SQL Warehouse **2026.46**, with
zero failures/errors/skips and thirteen successful dedicated-schema cleanups.
This includes the UNIQUE extension: nullable composite keys, duplicate/null row
insertion, metadata reading through Schema XML, and recreation through canonical
model SQL generation after clearing the native definition. Runtime 18.2 itself
was not available for live testing.

Core and Databricks were rebuilt from current sources in
`build/databricks-verify-integration-1201`, without excluding core compilation or
using a previous core JAR. The earlier missing-`compareTo` compilation blocker is
resolved. Databricks JAR and Javadoc generation passed; Javadoc reports missing
comments (100 warnings), and the JDBC driver reports an Unsafe deprecation warning.
The final offline/JAR/Javadoc rerun also rebuilt the updated clustering parser.
Clustering DDL has offline coverage only; no live clustering claim is made here.

The live suite covers Schema XML recreation, PK/FK/views, SQL scalar/table
functions and replacement, nested routine field case, identity/generated/default
columns, materialized views, ALTER, application paging, comments, statistics,
CHECK enforcement, CRUD/MERGE_TABLE, bulk upsert, exact scalar/nested transfer,
13 interval qualifiers and their maximum supported values, and temporal values
across UTC, Los Angeles and Tokyo sessions. Negative subsecond intervals and
null interval values are included. Existing schemas/data were not modified.

```powershell
.\gradlew.bat :sqlapp-core-databricks:test :sqlapp-core-databricks:integrationTest :sqlapp-core-databricks:jar :sqlapp-core-databricks:javadoc -PdatabricksAllowDdl=true
```

Validation used a temporary Gradle init script with separate build/cache output
to avoid concurrent writers of the shared core JAR. The script was removed after
execution; no application configuration or dependency versions were changed.
Old Runtime binaries and the full documentation-site build were not executed.
The last site unit run passed 5 tests. The final repository-wide translation
consistency check passed with zero missing and zero stale/invalid translations.
The updated inventory translations preserve their code/identifiers.

References for the added operations:

- [Constraints](https://docs.databricks.com/aws/en/tables/constraints)
- [COMMENT ON](https://docs.databricks.com/aws/en/sql/language-manual/sql-ref-syntax-ddl-comment)
- [ANALYZE TABLE](https://docs.databricks.com/aws/en/sql/language-manual/sql-ref-syntax-aux-analyze-compute-statistics)
- [Delta MERGE](https://docs.databricks.com/aws/en/delta/merge)

### SQL routine and View completion

SQL function metadata uses the canonical model instead of an opaque CREATE string.
A manually constructed SQL Function needs a statement (the RETURN expression/query),
typed arguments, and a scalar return type or table return columns. Native ARRAY /
MAP / STRUCT types use their full type expressions. A complete native definition
is still required for non-SQL routines and semantics without a modeled contract.
Routine readers and SQL type builders retain the Databricks dialect during type
mapping, so nested field names keep their original case through XML and DDL.
Function ALTER and State.Modified generate CREATE OR REPLACE FUNCTION. Difference
updates reject renames/relocations instead of leaving the previous routine behind.

View ALTER accepts an explicit query in statement. Difference updates support
same-schema renames, query changes and comment changes; other changes fail before
SQL is returned. ALTER preserves the existing view rather than using DROP/CREATE.
A view represented only by complete DDL needs an explicit query for body changes.

MERGE_TABLE uses the shared TableOptions.tempTableName source resolution, matching
key selection and action options. Source and target must be distinct. Matching
keys are required and identity targets are rejected, as for row MERGE.

This scope does not infer captured session settings, ownership/privileges or
external dependencies from routine bodies. Non-default collation/session settings
require a reviewed deployment context. All external dependencies must exist.

- [SQL functions](https://docs.databricks.com/aws/en/sql/language-manual/sql-ref-syntax-ddl-create-sql-function)
- [Table-function columns](https://docs.databricks.com/aws/en/sql/language-manual/information-schema/routine_columns)
- [ALTER VIEW](https://docs.databricks.com/aws/en/sql/language-manual/sql-ref-syntax-ddl-alter-view)

### Interval values

The baseline SQL profile maps the 13 supported standard qualifiers from INTERVAL
YEAR through INTERVAL MINUTE TO SECOND. SQL generation uses native declarations
without unsupported leading/fractional precision syntax. Typed readers project
CAST(column AS STRING) and decode the native qualified interval literal. Writers
bind canonical family text through CAST, then resize the typed interval to its
requested qualifier. Year-month transport uses whole MONTH values; day-time
transport uses DAY TO SECOND. This avoids a verified Warehouse 2026.46 defect:
casting the string -0.000001 directly to INTERVAL SECOND changes its sign, while
parsing the wide day-time representation preserves it. The shared
StandardIntervalCodec is used for literals and JDBC values.

Year-month values must fit signed 32-bit months; day-time values must fit signed
64-bit microseconds. No month-to-day conversion, qualifier field truncation or
sub-microsecond rounding is permitted. Databricks defines a day as 24 hours for
day-time intervals; prepareInterval retains the shared CALENDAR_DAYS_AS_24_HOURS
warning when projecting calendar-day input. Use that result in migration planning
when this distinction matters. Arrays/nested JSON containing intervals are not
automatically inferred. Direct array dimensions and interval declarations with
precision syntax are rejected. Cross-dialect column adaptation clears unsupported
precision declarations while preserving per-value checks.

The SQL syntax/functions are documented for the Runtime 10.4 LTS baseline. Delta
interval persistence was verified on SQL Warehouse 2026.46; old Runtime Delta
writers have not been run. This is not a cross-version Delta protocol guarantee.

- [INTERVAL type](https://docs.databricks.com/aws/en/sql/language-manual/data-types/interval-type)
