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
| `Databricks14_1` | Materialized view and streaming-table full-DDL metadata | Modern SQL Warehouse live-tested |
| `Databricks18_2` | Informational UNIQUE constraint DDL | Runtime boundary fixtures; SQL Warehouse validation below |

Connection-specific Dialect equality and hashing include the concrete profile,
canonical server major/minor version and SQL Warehouse identity. Databricks
ordering compares Runtime profiles first, then SQL Warehouse profiles, with
versions ordered numerically within each family. A bare profile with unspecified
server identity is distinct from a resolved connection profile, because its
conservative capabilities can differ. Equal resolved identities still compare
equal after Schema XML recreation.

Catalog-qualified relation names require a schema. A model containing a catalog
but no schema is rejected during SQL generation, including FK references,
instead of emitting an ambiguous two-part name. Unqualified names and ordinary
`schema.object` names remain supported; catalog/schema creation keeps its existing
two-part namespace syntax. No catalog-to-schema mapping is guessed for models
imported from other database products.

SQL Warehouse versions from 2026.46 onward use the 18.2 capability profile.
Versions from 2025 through 2026.45 conservatively use the 14.1 profile; earlier
SQL Warehouse versions use the baseline. This does not claim
that a SQL Warehouse runs a particular Runtime release. Exported Schema/Catalog
XML stores canonical Databricks identity and the actual `current_version()`
major/minor values for dotted versions, allowing offline resolution without a
JDBC connection. Unified Runtime notation is also accepted: `18`, `18 LTS`,
`18.x-scala2.13`, `19`, and corresponding major-only/API forms. Unified 18 is
normalized to numeric **18.3**, matching its documented API version; unified 19+
uses major.0. This preserves capability resolution through existing numeric XML
fields, rather than treating 18 LTS as the older 18.0 release. The original display
label is not retained. SQL Warehouse versions still require dotted year/week
notation; unknown or ambiguous legacy major-only forms are rejected.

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
- FK references retain target catalog identity through Schema XML and generated
  REFERENCES clauses, including same-named tables in different catalogs. A
  foreign target is not rebound to a local table solely by schema/table name.
  The shared `ForeignKeyConstraint.getRelatedTableCatalogName()` is a read-only,
  derived external-catalog property (null for relative references or unidentified owner catalog),
  and participates in equality and diffs. Target columns remain bound to their
  referenced table; no additional metadata query is required.
- Table/view/MV `definition` contains executable `SHOW CREATE TABLE` output.
  It is authoritative for native storage, table properties, generated expressions,
  column defaults, identity, partitioning, schedules and view column declarations.
- Full table reads enrich identity start/step, generation expressions and column
  defaults from that already fetched DDL, without extra per-column queries.
- Liquid clustering is modeled in `Table.clustering` and survives XML. Explicit
  column keys generate `CLUSTER BY` on Runtime 13.3+ profiles. `CLUSTER BY AUTO`
  generation requires a resolved Runtime 15.4+ or SQL Warehouse 2026.46+; the
  Warehouse boundary is conservative and live-verified. Older Warehouse profiles
  continue to reject automatic generation. Complete native DDL remains usable.
- Streaming tables retain their complete executable CREATE in `definition`.
  Creation and recreation use that definition; no source query, schedule or
  background refresh policy is inferred from an ordinary table model.
- VARIANT requires a resolved Runtime 15.3+ or SQL Warehouse 2026.46+ (a
  conservative Warehouse boundary). Native names, including nested VARIANT
  leaves, survive XML. Top-level values use typed JSON envelopes such as
  `{"type":"DATE","value":"2026-12-03"}` through the existing JDBC/bulk APIs.
  Supported tags are STRING, BIGINT, BOOLEAN, FLOAT, DOUBLE, DECIMAL(p,s), DATE,
  TIMESTAMP, TIMESTAMP_NTZ, BINARY and VOID. Non-null values are JSON strings;
  BINARY uses hex, TIMESTAMP uses signed epoch microseconds, and TIMESTAMP_NTZ
  uses local ISO date/time with at most six fractional digits. Native VARIANT
  normalization (such as numeric type/decimal precision normalization) still
  applies; readers export the actual native type tag. Java null means SQL NULL,
  `{"type":"VOID","value":null}` means VARIANT null, and STRING `"null"` remains
  a string. ARRAY envelopes have a JSON array of typed child nodes in `value`;
  OBJECT envelopes have a JSON object mapping field names to typed child nodes.
  For example, `{"type":"ARRAY","value":[{"type":"DATE","value":"2026-12-03"}]}`
  retains its DATE child. Empty containers, heterogeneous arrays and arbitrary
  valid Unicode field names are preserved. Object fields normalize to sorted
  order; native VARIANT objects have no field-order contract. Unknown/duplicate
  envelope fields, untagged/null child nodes and invalid/overflowing leaves fail
  before binding or literal rendering (use a VOID node for a variant null child).
  Trees default to depth 32 (root depth 0) and 1024 total nodes, including containers;
  oversized/deeper values fail explicitly on read and before writing. The same
  typed values can occur inside SQL ARRAY/MAP/STRUCT columns: each VARIANT leaf
  is a typed envelope object, while JSON null at that position is SQL NULL.
  For `ARRAY<VARIANT>`, `[null,{"type":"VOID","value":null},{"type":"DATE","value":"2026-12-03"}]`
  preserves all three cases. SQL MAP keys on this path support STRING, integral types, TIME and
  standard INTERVAL qualifiers. The configured Warehouse rejects MAP expressions
  with VARIANT/GEOMETRY/GEOGRAPHY keys (including those types nested in a key)
  with `INVALID_MAP_KEY_TYPE`. Empty-table CREATE accepts these declarations, so
  metadata/XML/DDL recreation remains available; automatic data reads/writes fail
  before execution with the native restriction explained. Tree
  limits apply separately to each VARIANT value. A plain untyped
  `to_json`/`parse_json` round trip is never used as an automatic fallback.
  Optional per-column budgets can be applied after resolving its native type:

  ```java
  new DatabricksVariantLimits(40, 2048).applyTo(column);
  ```

  Import `com.sqlapp.data.db.dialect.databricks.util.DatabricksVariantLimits`.
  The same settings govern client validation, JDBC read/write projections,
  literals and INSERT/MERGE/INSERT_ROWS, including every nested VARIANT leaf.
  Allowed depth is 1..64 and total nodes 1..16384; these implementation caps bound
  recursive validation and server reconstruction work. Native engine size/depth
  limits still apply, and increasing budgets can increase SQL execution cost.
  Overrides are stored in column `specifics` as `databricks.variant.maxDepth`
  and `databricks.variant.maxNodes`; omitted keys use their respective defaults.
  Invalid settings fail explicitly, including for SQL NULL inputs. Overrides
  survive model cloning and Schema XML, and do not change CREATE/ALTER DDL.
  They are transport settings, not database properties: apply them again to a
  fresh metadata model when reading values that exceed the default budgets.
- TIME uses `DataType.TIME`, with fractional precision 0..6 in `Column.length`
  (default 6), and `LocalTime` or ISO local-time text for values. The resolved
  SQL Warehouse 2026.46+ profile supports model-based DDL, typed JDBC transport
  and literals. Numeric Runtime versions 18.3+ use the same capability; the
  pre-unified 18.0/18.1/18.2 profiles remain disabled. Unified Runtime spellings
  have offline resolver/XML coverage; old Runtime binaries were not verified.
  Reads use a STRING projection and writes bind exact text with an explicit
  TIME(p) cast. Values requiring truncation are rejected before binding or
  literal rendering; offsets and dates are rejected. Nested TIME transport in
  ARRAY/STRUCT and STRING-, TIME- or INTERVAL-key MAP values is also supported: input time leaves
  are checked against their declared precision and normalized to six fractional
  digits before JDBC binding or literal rendering. Exact decimal/integer values
  are preserved while normalizing JSON; duplicate fields and invalid shapes fail
  explicitly. TIME map keys are converted through a STRING-key JSON schema; keys
  normalizing to the same time are rejected before binding, including null-valued
  entries. Higher-order key conversion runs in INSERT SELECT projections, outside
  VALUES row constructors. Adding TIME to an existing Delta table may require
  explicitly enabling `delta.feature.timeType`; it is never enabled implicitly.
- Spatial columns use `DataType.GEOMETRY` / `DataType.GEOGRAPHY` with a required
  native `dataTypeName` such as `GEOMETRY(3857)` or `GEOGRAPHY(4326)`. A resolved
  Runtime 17.1+ or SQL Warehouse 2026.46+ enables these mappings; the functions
  require non-Classic SQL compute, and GEOGRAPHY is a platform preview feature.
  Values are `byte[]`: GEOMETRY uses EWKB with its original SRID; GEOGRAPHY uses
  WKB with the fixed SRID 4326. Read projections return little-endian binary via
  hex, and writes bind hex text, bypassing driver BINARY parameters and Java
  geometry-library conversion. Coordinates and Z/M dimensions are retained;
  input byte order may be normalized. Geometry SRID mismatches and geography
  EWKB with embedded SRID fail before binding. No coordinate transformation or
  implicit SRID substitution is performed. Native ARRAY/STRUCT/MAP expressions
  also support fixed-SRID spatial leaves. Their JSON values are hexadecimal EWKB
  (geometry) or WKB (geography) strings; parser schemas use STRING leaves and
  SQL projections call the same native constructors/exporters as scalar values.
  Reads normalize to little-endian NDR hex. Spatial headers and declared SRIDs
  are checked before binding/literal rendering, including inside nested values.
  Persisted ANY and arbitrary Java geometry objects are unsupported. Spatial MAP
  key declarations retain metadata/DDL support, but data expressions are rejected
  by Databricks; sqlapp reports `INVALID_MAP_KEY_TYPE` before data operations; malformed full binaries
  and unsupported SRID codes are additionally validated by Databricks.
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
  Use Schema/Catalog XML with product/version identity for model-based recreation
  of case-sensitive nested fields. Standalone Table XML without that identity can
  fall back to generic case normalization; complete native definitions still take
  precedence, but clearing them is not a safe substitute for Schema XML.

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
- `SELECT_FOR_APP` native LIMIT/OFFSET paging requires the Runtime 11.3+ profile
  or a compatible SQL Warehouse profile. The 10.4 baseline rejects this paging
  factory before SQL execution; ordinary SELECT/SELECT_TABLE remains available.
- SQL splitting preserves native `$$ ... $$` function bodies and complete
  BEGIN/END scripts, including nested blocks, CASE expressions/statements,
  control-flow END suffixes, labels, regular/raw literals, quoted identifiers
  and nested comments. Unclosed bodies/blocks fail before partial script
  execution. This is statement-boundary handling, not a complete SQL grammar
  validator or a promise of multi-statement atomicity. BEGIN TRANSACTION/WORK
  remains a separate statement.
- SELECT, INSERT, INSERT_ROWS, UPDATE, DELETE and row MERGE. UPDATE/DELETE/MERGE
  use the shared matching-key selection. MERGE requires a nonempty matching key;
  automatic MERGE into identity tables is rejected.
- ALTER: table/column rename, column add/drop, type/default/nullability/comment
  changes, table comments, and supported constraint add/drop. Server/table feature
  prerequisites still apply, for example Delta column mapping for rename/drop.
  ALTER never enables table features or silently converts/rebuilds existing data.
- Schema differences compose existing table/function/view/MV factories and schema
  comment changes, retaining each factory's supported-operation limits, without
  dropping or recreating the namespace. Use
  `registry.createSql(before.diff(after), SqlType.ALTER)`; direct Schema ALTER
  applies its comment only. Collection traversal follows tables, functions, views
  and MVs, matching schema creation. Child operations must retain qualified names
  (`decorateSchemaName=true`, the default). Unsupported namespace/storage/owner
  changes and unsupported child operations fail explicitly during SQL generation.
  Cross-object query dependencies are not inferred, and the resulting statements
  have no multi-statement atomicity guarantee.
- Bulk Insert SPI uses bounded multirow INSERT for AUTO/NATIVE, composed from the
  shared INSERT_ROWS generator and exact typed binders. Explicit JDBC_BATCH keeps
  the shared batch path. It reports **no caller-transaction atomicity guarantee**.
  Unsupported transaction/vendor flags fail before writing. See the deployment
  and transport section below for bounds and failure behavior.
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

DECIMAL precision and scale default to 10 and 0 when omitted, matching generated
DDL. Exact-value checks apply those defaults too: fractional values requiring
rounding and precision overflow fail before JDBC binding, bulk insertion or
literal rendering. The same exact-value checks apply to DECIMAL/NUMERIC leaves
at every depth of ARRAY, MAP values and STRUCT fields, including native default
precision/scale. Nested decimals use JSON numbers (or JSON null), not quoted
numeric strings. Ordinary decimal-only JSON retains its original formatting;
existing TIME, interval, spatial, VARIANT and integral-key conversions still
normalize their typed leaves. Specify an explicit scale when fractional values
are intended.

JSON MAP transport supports STRING, TINYINT, SMALLINT, INT/INTEGER, BIGINT, TIME
and standard INTERVAL keys. Integral keys use JSON object-key strings and are
canonicalized before writing (`"+001"` becomes `"1"`). Overflow, fractional key
text and duplicate keys after normalization fail explicitly, including duplicate
keys with NULL values. The JSON parser uses STRING keys and higher-order SQL
restores the declared native integral type. Nested maps and typed VARIANT leaves
use the same path. Other native MAP key declarations retain metadata/XML/DDL
support, but automatic JSON data transfer fails before execution.

Column metadata filters compare names case-insensitively and retain their original
spelling in the model. Quoted namespace identifiers containing parentheses are
parsed without confusing those characters with the table column list.

Shared column differences retain a single original/target pair for an unambiguous
rename, including other attribute changes and a rename between unchanged columns.
Databricks applies follow-up ALTER operations to the new name. A comparison with
multiple possible unmatched column pairings fails explicitly; split renames from
column additions/deletions rather than allowing inferred destructive DROP/ADD.
This shared correction also applies to other Dialects; public APIs and XML formats
are unchanged.

Temporal handlers reject fractional precision beyond six digits rather than round.
JSON projection includes nested null fields, UTC timestamp interpretation and six
fractional digits. Reconstruction uses `from_json` with FAILFAST. Supply canonical
JSON for the declared type. STRUCT field names must match their declared spelling
exactly: unknown fields and case mismatches fail before JDBC/bulk/literal writes,
including STRUCTs inside arrays and maps. Omitted fields and JSON nulls remain
supported. Ordinary STRING MAP keys and dynamic typed VARIANT object members
are unaffected. Duplicate JSON keys and invalid container shapes also fail
before writing. Use `dialect.setDbType(nativeType, null, null, column)` to retain
native field-name case when constructing nested columns.
This is not a general conversion of arbitrary JSON to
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
managed Delta staging table is created in that same schema, loaded through the
Databricks Bulk Insert provider and removed in finally. One MERGE changes the target after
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
- Cross-catalog FK XML requires owner catalog identity, supplied by Schema/Catalog
  metadata. Only external references emit `catalogName` on `relatedTable`; old
  same-catalog XML is unchanged. Consume those new cross-catalog exports with the
  updated sqlapp-core: older readers did not retain the target catalog. Referenced
  catalogs/schemas/tables must already exist when not included in the deployment.
  Cross-catalog behavior has metadata/XML/DDL fixture coverage, not live coverage
  across two catalogs in the current single-catalog verification setup.
- CHECK/native physical properties remain authoritative in complete table DDL;
  they are not all expanded into separate metadata components. Automatic physical
  design/storage changes require reviewed native SQL.
- Python/Java/Scala function metadata, procedures and grants/policies have no
  automatic recreation contract. Unsupported routine reads fail explicitly.
  VARIANT supports schema recreation and bounded typed trees at top level or in SQL
  complex types; trees exceeding the stated limits have no transfer contract.
- New external/non-Delta/streaming tables require complete native DDL. Streaming
  definitions can be read on the 14.1 profile. Streaming creation, refresh and
  full-DDL recreation were live-tested on SQL Warehouse 2026.46 using a dedicated
  Delta source table, without external storage or a refresh schedule.
- No cross-workspace ownership, dependency, privilege, transaction/snapshot or
  cross-version guarantee is inferred from one tested Warehouse. DDL rollback is
  explicitly unsupported. Multi-statement operations can partially succeed.

## Ordinary Dialect coverage

The acceptance scope is the shared Dialect contract also used by ordinary
database modules such as Phoenix: metadata readers, Schema XML, SQL factories,
typed JDBC and bulk SPIs. DuckDB's transformation-oriented extensions do not
define additional requirements for this module. Compare supported operations and
their semantics rather than the number of factory classes.

| Area | Databricks implementation | Evidence and boundary |
| --- | --- | --- |
| Discovery and resolution | ServiceLoader, JDBC identification, one server-version query, offline product identity | Live Warehouse and resolver fixtures; generic Spark is excluded |
| Catalog/schema metadata | Names, ownership, comments, bound filters | Live schema reads and query-count fixtures |
| Catalog/schema DDL | CREATE CATALOG/SCHEMA, DROP SCHEMA RESTRICT, comments | Schema lifecycle live; catalog creation/comments are SQL fixtures only |
| Table/column metadata | Ordered native types, nullability, comments, identity/default/generated values | Live metadata and XML recreation; native definition retains additional properties |
| Table DDL | Managed Delta CREATE, bounded ALTER, DROP, TRUNCATE | Common factories; automatic storage/namespace changes fail explicitly |
| Constraints | PK/FK/UNIQUE metadata and DDL; CHECK creation/enforcement | Live; version-gated; keys are informational; CHECK readback uses complete DDL |
| Views | CREATE, bounded ALTER, DROP, complete native metadata | Live; native DDL preserves column declarations |
| SQL functions | Scalar/table arguments, defaults, returns, body, CREATE/replace/DROP | Live and XML fixtures; non-SQL routines are rejected |
| Materialized/streaming relations | Complete executable definition, columns, recreation | Live; no invented source query or refresh schedule |
| Row operations | INSERT, SELECT, UPDATE, DELETE, MERGE, row-state SQL | Live; row UPDATE/DELETE require complete non-null modeled keys |
| Table MERGE | Shared key/action options and distinct source table | Live; unsupported identity/atomicity assumptions are rejected |
| Application reads | Bound predicates, LIMIT/OFFSET, count path | SQL fixtures and live paging |
| Bulk SPI | Exact bounded multirow/JDBC batch INSERT and owned-stage MERGE upsert | Live, including cleanup and failure paths; no multi-statement transaction guarantee |
| Scalar values | Numeric/decimal, text, binary, DATE, timestamp/NTZ, TIME, 13 interval qualifiers | Live; excess precision is rejected rather than truncated |
| Nested values | ARRAY/MAP/STRUCT native type expressions and exact supported JSON transport, including TIME, INTERVAL and fixed-SRID spatial leaves | Live; general VARIANT value transport is excluded |
| VARIANT | Metadata/XML/DDL and typed scalar/ARRAY/OBJECT envelopes, including SQL complex-type leaves | Live bounded tree and nested SQL transfer/recreation |
| Spatial values | Fixed-SRID GEOMETRY EWKB and GEOGRAPHY WKB; metadata/XML/DDL and typed byte[] transport | Live scalar/nested ZM geometry and Z geography; spatial keys/ANY persistence are excluded |
| Quoting and case | Backtick escaping, string escaping, qualified names, nested field case | Offline boundary tests and live recreation |
| Utility SQL | Comments and ANALYZE | Live for table/column comments and statistics; other comment targets have SQL fixtures |
| Unsupported operations | Explicit exception before unsupported automatic generation | Offline tests; no silent empty factory fallback |

Ordinary coverage does not imply support for all vendor objects. Remaining
functional limits include non-SQL routines,
procedures, grants/policies, VARIANT trees exceeding the stated limits, and
VARIANT/spatial MAP data expressions (an engine restriction). These limits do not block use of the supported
table/view/function and data-operation paths. Sequence/index/temporary-table
generation and transformation extensions remain outside this completion scope.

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

### Native MAP key restriction verification (2026-12-03)

The configured Warehouse rejects MAP expressions whose key type is or contains
VARIANT, GEOMETRY or GEOGRAPHY with SQLSTATE 42K09 /
DATATYPE_MISMATCH.INVALID_MAP_KEY_TYPE. An initial probe showed that the same
Warehouse accepts these declarations in empty-table CREATE statements. Schema
metadata/XML/model-only CREATE recreation must therefore remain supported even
though automatic data operations are unsupported.

The JSON codec now reports the native MAP-expression restriction before data
read/write/binding rather than only listing supported JSON key types. This also
covers forbidden types inside ARRAY/STRUCT keys and maps inside complex values.
It does not reject legitimate VARIANT/spatial map values or fields whose names
happen to match type keywords. No schema parser, metadata query, version resolver
or DDL rejection was added.

Final isolated `databricks-map-key-restrictions` verification passed **116 offline
tests and four live scenarios**, with zero failures/errors/skips. The new live
regression verifies native expression rejection for VARIANT, GEOMETRY(3857),
GEOGRAPHY(4326), `ARRAY<VARIANT>` and `STRUCT<g:GEOMETRY(3857)>` keys, checking the
specific SQLSTATE/error class. It creates all five empty tables, fetches their
metadata as one requested table set, round-trips Schema XML, clears native
CREATE definitions and successfully drops/recreates each table from its model.
Automatic INSERT generation fails before execution with the native reason.
Existing SQL-nested VARIANT, nested GEOMETRY and INTERVAL map-key transfer cases
passed alongside it. All four final schemas logged successful cleanup; the
initial probe schema also cleaned up.

Commands ran focused `*DatabricksMapKeyRestrictionTest`, all module tests, and
selected integration methods `preservesSchemaForEngineRejectedMapKeys`,
`preservesSqlNestedVariantsAcrossBatchMergeAndRecreation`,
`preservesNestedGeometryAcrossJsonBatchMergeAndRecreation`, and
`preservesIntervalMapKeysAcrossBatchMergeAndRecreation`, plus `jar`/`javadoc`.
Javadoc retains comment warnings and JDBC retains its existing Unsafe warning.
The temporary init script was removed. Changes are confined to
sqlapp-core-databricks; public APIs/configuration formats and supported metadata/
DDL behavior remain intact. Existing database objects, dependencies and
credentials were not changed. Older Runtime binaries, other external databases
and remaining live cases were not rerun. The confirmed Warehouse restriction
is not a promise about error codes in unverified server versions. VARIANT tree
limits (depth 32 / 1024 nodes) and old Runtime live verification remain separate
limitations.

### SQL nested VARIANT verification (2026-12-03)

SQL ARRAY/MAP/STRUCT columns now support VARIANT leaves using the same typed
scalar/tree envelopes as top-level VARIANT. Each leaf is a JSON envelope object;
a JSON null at that SQL position is SQL NULL, while a VOID envelope is a native
VARIANT null. Object-valued envelopes remain ordinary typed objects rather than
strings in public row values. Internal SQL read projections serialize envelopes
to STRING leaves; a dedicated read normalization path decodes those strings.
Public write validation rejects encoded envelope strings and untagged data, so
ordinary string values cannot be implicitly interpreted as type instructions.

The existing JSON bridge composes native VARIANT reconstruction with TIME,
INTERVAL and spatial conversion hooks. STRING/TIME/INTERVAL MAP keys retain their
existing semantics; VARIANT/spatial keys are rejected. VARIANT tree bounds remain
32 depth (root 0) and 1024 nodes per individual VARIANT value. Existing public
entry points, scalar formats and Schema/configuration formats are unchanged.
No shared core or dependency changes were needed.

Verification passed **113 offline tests and four live scenarios**, with zero
failures/errors/skips. The four-scenario run covered
`preservesSqlNestedVariantsAcrossBatchMergeAndRecreation`,
`preservesTypedVariantTreesAcrossBatchMergeAndRecreation`,
`preservesIntervalMapKeysAcrossBatchMergeAndRecreation`, and
`preservesNestedGeometryAcrossJsonBatchMergeAndRecreation`. After separating
read-only envelope-string decoding from public write validation, the complete
113-test offline suite and the affected SQL nested VARIANT scenario passed
again. The other three scenarios do not use that newly separated branch.

The new live case covers `ARRAY<VARIANT>`, STRUCT/ARRAY/MAP nesting, SQL NULL versus
VARIANT null in array elements/map values, DATE/BINARY and complex typed trees,
TIME/INTERVAL keys, exact DECIMAL(38,12), field case, typed batch INSERT,
INSERT_ROWS, prepared MERGE, UTC/Tokyo reads, Schema XML/model-only DDL recreation
and literal reinsert. Independent native SQL checks confirm DATE leaf types and
both null identities after recreation. All dedicated schemas from the initial,
four-scenario and final focused runs logged successful cleanup.

Commands ran focused `*DatabricksNestedVariantTest`/`*DatabricksVariantTest`, all
module tests, the selected integration methods above, `jar` and `javadoc`, with
isolated build/cache output `databricks-nested-variant`. All tasks passed; Javadoc
retains comment warnings and JDBC retains its existing Unsafe warning. The
temporary init script was removed. No existing database objects or credentials
changed. The existing Runtime 15.3+/conservative Warehouse 2026.46+ VARIANT profile
boundary remains in place, with modern TIME requirements where TIME is used.
Live evidence is from the configured Warehouse; old Runtime binaries, other
external databases and remaining live methods were not rerun.

### Typed VARIANT tree verification (2026-12-03)

Top-level VARIANT values now support typed ARRAY/OBJECT envelopes, including
heterogeneous arrays with DATE/BINARY/datetime/decimal children. Scalar envelopes
retain their existing format. Container `value` fields contain typed child nodes
rather than an untyped JSON serialization of the original data. Object keys are
data strings, not interpolated JSON paths, preserving case, quotes, backslashes,
NUL and Unicode. Empty arrays/objects and variant null children remain distinct.

Public ARRAY/MAP casts expose each native child VARIANT without discarding its
type. A bounded higher-order walk enumerates nodes, then a child-first fold
reconstructs typed envelopes on read or native VARIANT values on write. All work
stays within one SQL expression per column; JDBC markers remain unique. No
per-node SELECT, installed function, private binary codec or driver-specific
VARIANT object is required. The existing Runtime 15.3+ profile boundary remains;
newer VARIANT mutation functions are not required.

Trees support root depth 0 through depth 32 and at most 1024 total nodes,
including containers. Client validation rejects excessive depth/size before
binding/literal generation; server read projections explicitly reject excessive
source trees. No truncation/fallback is used. These fixed bounds limit SQL fold
work; larger/deeper VARIANT values remain unsupported. SQL complex-type VARIANT
leaves were added later (see the newer verification above). Untagged child values must be replaced with
typed envelopes; use VOID for a variant null child.

The isolated `databricks-variant-tree` verification passed **109 offline tests
and four final live regressions**, with zero failures/errors/skips. An earlier
live primitive probe verified ARRAY/MAP casts, DATE/BINARY child types, object
reassembly and complex JSON-to-STRING bridge parsing. The new tree case covers
heterogeneous arrays/objects, native leaf-type checks, exact DECIMAL(38,12), nulls,
empty containers and unusual keys, typed batch INSERT, INSERT_ROWS, prepared
MERGE, UTC/Tokyo reads, Schema XML/model-only DDL recreation and literal reinsert.
Read-side depth/node limit errors are checked for the intended sqlapp messages.
Existing scalar VARIANT, VARIANT metadata recreation and ordinary scalar/nested
mutation scenarios passed alongside it. All four final schemas logged successful
cleanup; the earlier isolated probe/tree-run schemas also cleaned up.

Commands ran focused `*DatabricksVariantTreeTest`/`*DatabricksVariantScalarTest`,
all module tests, selected integration methods
`preservesTypedVariantTreesAcrossBatchMergeAndRecreation`,
`preservesTypedScalarVariantsAcrossBatchMergeAndRecreation`,
`recreatesVariantMetadataWithoutLossyJsonConversion`, and
`transfersScalarAndNestedValuesAndExecutesMutations`, plus `jar`/`javadoc`.
Javadoc retains comment warnings and JDBC retains its existing Unsafe warning.
The temporary init script was removed. Only sqlapp-core-databricks changed; no
shared model, public entry point, dependency, credential or existing database
object changed. The typed container value format is additive. Old Runtime
binaries, other external databases and remaining live methods were not rerun.

### Typed scalar VARIANT verification (2026-12-03)

Top-level VARIANT scalars now round-trip through typed JSON envelopes. DATE,
TIMESTAMP, TIMESTAMP_NTZ and BINARY retain native types; SQL NULL, VARIANT null
and the STRING value "null" remain distinct. TIMESTAMP payloads are epoch
microsecond strings; NTZ values are local ISO text. Exact BIGINT/DECIMAL values,
FLOAT/DOUBLE (including signed zero, NaN and infinities), boolean and strings
use explicit native casts. Decimal SQL branches cover scales 0..38 and client
checks reject rounding/overflow. Raw JSON objects/arrays and unknown envelope
fields are rejected before binding. ARRAY/OBJECT values were excluded from that
initial scalar run; see the newer bounded tree verification above. Nested SQL
VARIANT columns still reject transfer generation.
There is no plain-JSON fallback or internal-driver binary dependency.

The isolated `databricks-variant-scalar` verification passed **105 offline tests
and four live tests**, with zero failures/errors/skips. The new live case uses
18 native scalar fixtures, including negative epoch microseconds, binary zero/
non-ASCII bytes, 38-digit decimals, scale 38, FLOAT/DOUBLE special values and
escaped Unicode/NUL strings. It verifies typed batch INSERT, prepared MERGE,
INSERT_ROWS, UTC/Tokyo reads, native schema/value comparisons, Schema XML/model-only
DDL recreation, reloading and literal reinsert. It also verifies explicit
ARRAY/OBJECT failures. Existing VARIANT metadata recreation and its DATE-to-STRING
plain-JSON loss demonstration, INTERVAL map keys, and ordinary scalar/nested
mutations passed. All four schemas reported successful cleanup.

Commands ran focused `*DatabricksVariantScalarTest`/`*DatabricksVariantTest`, all
module tests, and selected integration methods
`preservesTypedScalarVariantsAcrossBatchMergeAndRecreation`,
`recreatesVariantMetadataWithoutLossyJsonConversion`,
`preservesIntervalMapKeysAcrossBatchMergeAndRecreation`, and
`transfersScalarAndNestedValuesAndExecutesMutations`, plus `jar`/`javadoc`.
The final unit task was up to date after the preceding successful complete run.
Javadoc retains comment warnings and JDBC retains its existing Unsafe warning.
The temporary init script was removed.

Changes are confined to sqlapp-core-databricks. Existing public entry points,
Schema/configuration formats and dependencies remain intact; typed scalar JSON
is an additional value format for previously unsupported VARIANT transfer. The
new codec is package-private and composes the existing JSON/bulk conversion path.
The Runtime 15.3+/conservative Warehouse 2026.46+ profile boundary remains in
place. Live evidence is from the configured Warehouse; old Runtime binaries,
other external databases and remaining live methods were not rerun. No existing
database objects or credentials changed. ARRAY/OBJECT support was added later
within the bounds above; nested SQL VARIANT transport was added later (see newer
verification above). Spatial/VARIANT map keys and persisted spatial ANY remain limitations.

Sources: [VARIANT cast rules](https://docs.databricks.com/aws/en/sql/language-manual/functions/cast),
[schema_of_variant](https://docs.databricks.com/aws/en/sql/language-manual/functions/schema_of_variant),
[VARIANT and JSON differences](https://docs.databricks.com/aws/en/semi-structured/variant-json-diff).

### INTERVAL map key verification (2026-12-03)

All 13 standard INTERVAL qualifiers now support MAP keys, including maps nested
inside ARRAY/STRUCT and other MAP values. Keys normalize through the existing
exact interval codec to MONTH or DAY TO SECOND SQL literal strings. Semantic
duplicates are rejected before JDBC binding/literal rendering, including null
map values (for example MONTH keys 12 and P1Y). Overflow, precision loss and
incompatible nonzero interval families fail explicitly.

The JSON bridge uses STRING keys and restores the declared interval qualifier
with transform_keys and the existing wide-family CAST. Negative one-microsecond
keys retain their sign. Reads cast native keys to text and normalize them back
to the same representation. Existing INSERT SELECT/INSERT_ROWS projections keep
higher-order conversions outside inline VALUES and retain one bind expression
per source column.

The final isolated `databricks-interval-map-key` run passed **101 offline tests
and four live tests**, with zero failures/errors/skips. The new live case covers
all 13 qualifiers, maximum int32 months/int64 microseconds, negative one-microsecond
keys, zero/null-valued entries, nested maps in ARRAY/STRUCT, field case, exact
DECIMAL(38,12), TIME values, typed batch INSERT, INSERT_ROWS, prepared MERGE,
UTC/Tokyo reads, Schema XML/model-only DDL recreation and literal reinsert.
An independent key lookup confirms the negative key after recreation. Existing
nested TIME, INTERVAL values and GEOMETRY scenarios passed together. All four
schemas reported successful cleanup.

Commands ran focused `*DatabricksIntervalMapKeyTest`/`*DatabricksNestedIntervalTest`,
all module tests, selected integration methods
`preservesIntervalMapKeysAcrossBatchMergeAndRecreation`,
`preservesNestedIntervalsAcrossBatchMergeAndRecreation`,
`preservesNestedTimesThroughJsonBatchMergeAndRecreation`, and
`preservesNestedGeometryAcrossJsonBatchMergeAndRecreation`, plus `jar`/`javadoc`.
Javadoc retains comment warnings and JDBC retains its existing Unsafe warning.
The temporary init script was removed. Changes are confined to
sqlapp-core-databricks; no shared model, dependencies, credentials or existing
database objects changed.

Existing high-level APIs and configuration formats are unchanged;
requiresMapKeyConversion now also identifies newly supported INTERVAL keys.
The Runtime 10.4 baseline profile retains offline SQL-generation coverage;
live evidence is from the configured SQL Warehouse, with existing modern TIME
requirements for TIME values/keys. Old Runtime binaries, other external databases
and remaining live methods were not rerun. Spatial MAP keys, persisted ANY and
general VARIANT value transport remain limitations.

### Nested spatial verification (2026-12-03)

Native ARRAY/STRUCT/MAP value expressions now support fixed-SRID GEOMETRY and
GEOGRAPHY leaves using hexadecimal EWKB/WKB JSON strings. The existing scalar
spatial codec checks binary headers and declared SRIDs before binding/literal
rendering and supplies SQL constructors/exporters. JSON parser schemas contain
STRING leaves; SELECT projections restore native types. Reads export NDR
little-endian hex and normalize its letter case. Byte order may change, while
coordinates, Z/M dimensions and SRIDs are retained. Complete binary validity and
supported SRID codes are additionally checked by Databricks.

The isolated `databricks-nested-spatial` verification passed **98 offline tests
and five live tests**, with zero failures/errors/skips. New live cases cover
nested GEOMETRY(3857) ZM and GEOGRAPHY(4326) Z points, ARRAY/STRUCT/MAP values,
nested nulls, field case, TIME keys, negative one-microsecond INTERVAL values,
exact DECIMAL(38,12), typed batch INSERT, INSERT_ROWS, prepared MERGE, UTC/Tokyo
reads, Schema XML/model-only DDL recreation, and literal reinsert. Independent
SQL checks confirm SRID and NDR binary equality after recreation. All five
schemas reported successful cleanup. Existing nested TIME/INTERVAL and ordinary
scalar/nested mutation cases passed alongside the two new cases.

Commands ran focused `*DatabricksNestedSpatialTest`, all module tests, and
selected integration methods `preservesNestedGeometryAcrossJsonBatchMergeAndRecreation`,
`preservesNestedGeographyAcrossJsonBatchMergeAndRecreation`,
`preservesNestedIntervalsAcrossBatchMergeAndRecreation`,
`preservesNestedTimesThroughJsonBatchMergeAndRecreation`, and
`transfersScalarAndNestedValuesAndExecutesMutations`, plus `jar`/`javadoc`.
The final offline/artifact rerun includes a multiline spatial declaration boundary
check. Javadoc retains comment warnings and JDBC retains its existing Unsafe
warning. The temporary init script was removed.

Changes are confined to sqlapp-core-databricks. The type parser/containsSpatial
helper adds fixed-SRID spatial leaves; existing JSON bridge APIs handle them
without new required configuration. DML/literal generation now checks resolved
profile capabilities as DDL already did. Runtime 17.1+ and SQL Warehouse 2026.46+
spatial profile boundaries remain unchanged, including the non-Classic compute
requirement and the GEOGRAPHY preview status. Existing public entry points,
Schema model/configuration formats and dependencies remain intact. No existing
database objects or credentials were modified. Old Runtime binaries, Classic
warehouses, other external databases and remaining live methods were not rerun.
INTERVAL map keys were added later (see the newer verification above). Spatial
map keys, persisted ANY and general VARIANT value transport remain limitations.

### Nested INTERVAL verification (2026-12-03)

All 13 standard INTERVAL qualifiers now support ARRAY/STRUCT/MAP value transport.
Client normalization uses the existing StandardIntervalCodec and Databricks
physical bounds before JDBC binding or literal rendering. JSON retains exact
integer/decimal values, field case and nested nulls. That run excluded INTERVAL
map keys; see the newer verification above for their added support.

The first live attempt found that direct from_json parsing of INTERVAL SECOND
turns -0.000001 positive. The final bridge uses STRING parser leaves and a
canonical MONTH or DAY TO SECOND SQL literal, parses that wide family first,
then resizes the typed result to the declared qualifier. No month-to-day
conversion, qualifier truncation or sub-microsecond rounding is permitted.
Single and multi-row INSERT use the existing SELECT conversion path, so the
higher-order expressions stay outside inline VALUES rows.

The final isolated `databricks-nested-interval` run passed **94 offline tests and
four live tests**, with zero failures/errors/skips. The new live case covers all
13 qualifiers, maximum int32 months/int64 microseconds, negative one-microsecond
values, nested ARRAY/STRUCT/MAP containers, TIME keys, exact DECIMAL(38,12), nulls,
typed batch INSERT, INSERT_ROWS, prepared MERGE, UTC/Tokyo reads, Schema XML and
model-only DDL recreation, and literal reinsert. Existing scalar interval,
nested TIME and ordinary scalar/nested mutation cases also passed. All four
schemas reported successful cleanup.

Commands ran focused `*DatabricksNestedIntervalTest` and `*DatabricksNestedTimeTest`,
all module tests, and selected integration methods
`preservesNestedIntervalsAcrossBatchMergeAndRecreation`,
`preservesAllIntervalQualifiersAcrossTypedBatchAndMerge`,
`preservesNestedTimesThroughJsonBatchMergeAndRecreation`, and
`transfersScalarAndNestedValuesAndExecutesMutations`, followed by `jar`/`javadoc`.
Javadoc retains comment warnings and JDBC retains its existing Unsafe warning.
The temporary init script was removed. No shared core/dependency/configuration or
credential changes were needed; existing database objects were not modified.

The type parser adds supported nested INTERVAL declarations. JsonHandler adds
optional `requiresJsonConversion`/`restoreJsonTypes` helpers; existing public
entry points and map-key helper methods remain available. The baseline Runtime
10.4 SQL profile is retained; live evidence is from the configured SQL Warehouse.
TIME keys still require the existing modern TIME profile. Old Runtime binaries,
other external databases and remaining live methods were not rerun. Nested spatial values were added later (see newer verification above). General
VARIANT value transport and spatial map keys remain limitations. INTERVAL map
keys were added later (see the newer verification above).

### TIME-key MAP verification (2026-12-02)

TIME-key MAP transport now supports top-level maps and maps nested in ARRAY,
STRUCT and other supported MAP values. JSON keys pass through STRING-key parser
schemas and are restored with `transform_keys`; reads convert keys to strings
and normalize their precision. Input keys are validated before binding/literal
rendering. Equivalent spellings of the same time are rejected as duplicates,
including entries whose values are null. Nested null containers remain null.

Databricks rejects higher-order expressions inside inline VALUES rows. Single
INSERT and literal row INSERT therefore use SELECT projections when key
conversion is needed. INSERT_ROWS keeps its shared row expansion/binders and
restores keys in a SELECT outside the VALUES table. Ordinary INSERT shapes are
unchanged. Each column expression retains one JDBC parameter.

The final isolated `databricks-time-map-key` run passed **90 offline tests and
four live tests**, with zero failures/errors/skips. Live coverage includes
TIME(0/3/6) keys/values, nested ARRAY/STRUCT/MAP containers and nulls, typed batch
INSERT, two-row INSERT_ROWS, prepared MERGE, UTC/Tokyo reads, Schema XML/model-only
DDL recreation and literal reinsert. Scalar TIME, ordinary scalar/nested values,
mutations, identity and generated columns also passed. All four temporary
schemas logged successful cleanup.

Commands ran the focused `*DatabricksNestedTimeTest`, all module tests, selected
`integrationTest` methods (`preservesNestedTimesThroughJsonBatchMergeAndRecreation`,
`preservesTimePrecisionAcrossBatchMergeAndXml`,
`transfersScalarAndNestedValuesAndExecutesMutations`,
`generatesAndReadsIdentityAndGeneratedColumns`), `jar` and `javadoc`.
Initial live attempts exposed the VALUES limitation and a verification query's
TIME(6)/TIME(3) key mismatch; both were corrected before the final passing run.
Javadoc retains comment warnings and JDBC retains its Unsafe warning.

Changes are confined to sqlapp-core-databricks; no shared model, configuration,
dependencies or credentials changed. JsonHandler adds optional SQL codec helpers
(`requiresMapKeyConversion`, `jsonSchema`, `restoreMapKeys`); ordinary callers
continue using existing high-level APIs. This retains the existing modern TIME
profile requirement. Old Runtime binaries and the remaining live suite were not
rerun. Nested intervals were outside that run; see the newer nested INTERVAL verification.
Nested spatial values were added later (see newer verification above). General VARIANT value transport remains outside this codec. See [transform_keys](https://docs.databricks.com/aws/en/sql/language-manual/functions/transform_keys)
and [from_json](https://docs.databricks.com/aws/en/sql/language-manual/functions/from_json).

### Cross-catalog FK verification (2026-12-02)

The shared model now preserves external target catalogs in reference binding,
Schema XML, equality and diffs. Explicit target columns remain bound to their
actual table when set or added to an already attached FK, even when local column
names match. Same-catalog XML still omits the catalog attribute and retains
relative comparison behavior. A new read-only property/interface and
`SchemaProperties.RELATED_TABLE_CATALOG_NAME` expose the derived external
catalog without adding duplicate configuration state. Legacy models without
owner catalog identity retain their previous resolution behavior; new XML with
an explicit target catalog requires identified owner context and fails clearly
when it is missing. This is an additive shared core API and optional XML
attribute; cross-catalog exports require the updated core reader.

Final verification passed the following offline suites with zero failures/errors:

| Module | Passed | Skipped |
| --- | ---: | ---: |
| sqlapp-core | 2292 | 1 |
| sqlapp-core-databricks | 89 | 0 |
| sqlapp-core-sqlserver | 265 | 4 |
| sqlapp-core-postgres | 498 | 0 |
| sqlapp-core-mysql | 431 | 0 |

The core skip is the existing script evaluator test; SQL Server skips are its
conditional native-type server tests. IntegrationTest/ServerTest classes for the
three other databases were explicitly excluded, and PostgreSQL's existing known-bug
tag policy was retained. No external database other than the authorized
Databricks workspace was accessed. Databricks additionally passed **2 live
regressions** (Schema/PK/FK/XML recreation and the common API lifecycle), with both
dedicated schemas removed. Actual cross-catalog database execution was not run:
the verification environment and DDL authorization cover only the workspace
catalog. A one-query metadata fixture verifies cross-catalog readback, same-name
collision avoidance, XML, full Schema CREATE, and FK replacement ALTER SQL.

Commands ran focused FK/model/property tests first, then full tests in all five
modules, the two selected Databricks live methods, core/Databricks JARs, and
Databricks Javadoc. All final tasks passed with isolated build/cache output
`databricks-crosscatalog`; the temporary init script was removed. Javadoc retains
comment warnings and JDBC its Unsafe warning. Core compilation retains existing
unchecked formatter warnings. Changes affect sqlapp-core and sqlapp-core-databricks
only, with no dependency/version or credential changes. Existing database objects
were not modified. Old Runtime binaries and the full site build were not tested.

### Spatial verification (2026-12-02)

All **88 offline tests** passed with zero failures/errors/skips. Both new live
scenarios passed on the configured Warehouse: GEOMETRY(3857) with a four-dimensional
ZM point and GEOGRAPHY(4326) with a Z point. Each covers binary batch INSERT,
prepared MERGE, NULL literal INSERT, exact little-endian binary readback, native
metadata, Schema XML, model-based recreation, literal re-insertion, and SRID plus
binary verification. Both dedicated schemas were removed successfully.

The first geometry probe demonstrated that Databricks cannot CAST GEOMETRY(ANY)
from `st_geomfromewkb` to a fixed SRID type. Geometry writes therefore use
`st_setsrid` with a literal SRID equal to the already client-validated EWKB SRID,
which pins the SQL type without changing coordinates or accepting a mismatched
SRID. Geography construction directly returns GEOGRAPHY(4326).

Verification ran the focused `*DatabricksSpatialTest`, then all module tests,
the two selected live methods, JAR and Javadoc, with isolated build/cache output
`databricks-spatial`. All final tasks passed. Javadoc has its comment warnings and
JDBC its existing Unsafe warning. The temporary init script was removed. This
change is confined to the Databricks module and adds no dependencies or shared
core API/configuration changes. No existing database objects were modified.
Previous live cases, Classic SQL warehouses, arbitrary SRID codes, nested spatial
types, other geometry families and old Runtime binaries were not live-tested.

Sources: [GEOMETRY](https://docs.databricks.com/aws/en/sql/language-manual/data-types/geometry-type),
[GEOGRAPHY](https://docs.databricks.com/aws/en/sql/language-manual/data-types/geography-type),
[EWKB import](https://docs.databricks.com/aws/en/sql/language-manual/functions/st_geomfromewkb),
[literal SRID typing](https://docs.databricks.com/aws/en/sql/language-manual/functions/st_setsrid).

### Nested TIME verification (2026-12-02)

All **85 offline tests** passed with zero failures/errors/skips. The final live
run passed **3 scenarios**: new nested TIME transport, existing scalar/nested
value transfer, and scalar TIME precision. All three dedicated schemas were
removed. The new case covers ARRAY, STRUCT and STRING-key MAP values, TIME(0/3/6),
null containers/elements/map values, mixed-case field names, microseconds near
midnight, a 38-digit decimal, batch INSERT, prepared MERGE, UTC/Tokyo reads,
Schema XML, model-based recreation, literal re-insertion and exact readback.

Nested time strings are normalized through the existing transitive Jackson
dependency with exact BigDecimal/BigInteger handling. Precision loss is rejected
before JDBC binding or literal rendering; duplicate JSON fields are rejected.
Payloads without TIME retain the existing JSON path and original input text.
Keyword case/spacing and TIME's default precision are compared semantically when
checking a native name against TypeStructure; field names remain case-sensitive.
The initial recreation test exposed that standalone Table XML lacks product
identity for nested field case; the supported round trip uses Schema XML.

Commands ran the focused `*DatabricksNestedTimeTest`, all module tests, the three
selected live methods, `jar`, and `javadoc`, with isolated output
`databricks-nested-time`. All final tasks passed; the final unit task was up to
date after its preceding successful full run. Javadoc still has comment warnings,
and JDBC reports its existing Unsafe warning. The temporary init script was
removed. No shared core, dependency versions, credentials or existing database
objects were changed. Older live cases outside those three and old Runtime
binaries were not rerun. TIME map keys were unsupported in that run; see the newer
TIME-key MAP verification above. Nested interval support was added later (see the newer verification above); general VARIANT value transport remains unsupported. See [JSON timeFormat options](https://docs.databricks.com/aws/en/spark/api-options).

### Final ordinary Dialect regression (2026-12-02)

The complete current suite passed together: **81 offline tests and all 17 live
scenarios**, with zero failures/errors/skips. The live output contained no
`UNAVAILABLE` early-return markers, and all **17 dedicated schemas were removed**.
JAR and Javadoc generation passed in the same invocation against rebuilt core
and Databricks sources. Javadoc reports 100 comment warnings; the JDBC driver
reports its existing Unsafe warning.

After that full run, the common-API scenario was extended to execute the shared
TRUNCATE factory, verify zero rows, insert again through row-state SQL, execute
the shared DROP factory, and verify absence through the metadata reader. That
scenario was recompiled and rerun successfully, including one further successful
schema cleanup. This was a test-only extension; production sources were unchanged
between the full run and the focused rerun. Thus the final verification performed
17 live scenarios together plus one strengthened scenario rerun, with **18 schema
cleanups** across the two invocations.

Commands used a temporary init script and isolated build/cache output
`databricks-final-1202`:

```powershell
.\gradlew.bat :sqlapp-core-databricks:test :sqlapp-core-databricks:integrationTest :sqlapp-core-databricks:jar :sqlapp-core-databricks:javadoc -PdatabricksAllowDdl=true
.\gradlew.bat :sqlapp-core-databricks:test :sqlapp-core-databricks:integrationTest --tests '*supportsCommonPagingCommentsConstraintsAndStatistics' -PdatabricksAllowDdl=true
```

The init script was removed. Database writes were confined to new UUID-named
`workspace.sqlapp_verify_*` schemas; no existing schemas/data were changed.
This finishing pass changed only the integration test and this coverage/evidence
document, with no public API, dependency or configuration-format changes.
Old Runtime binaries, new catalog creation, external storage and the full site
build were not executed. The coverage table above defines the completed ordinary
Dialect scope; remaining type/vendor-object limits are explicit, not promises of
future implicit support. All older verification entries below are historical.

### Unified Runtime version verification (2026-12-02)

All **81 offline tests** passed with zero failures/errors/skips. Added coverage
includes unified 18/19 display and API forms, numeric XML normalization, restored
TIME DDL generation, preservation of pre-unified 18.0/18.1/18.2 boundaries,
unchanged SQL Warehouse parsing, malformed/null version failures, and exactly
one `current_version()` query with resource closure in the JDBC metadata fixture.

Commands ran `:sqlapp-core-databricks:test` (first the focused
`*DatabricksVersionTest`, then the entire module), `jar`, and `javadoc`, with
isolated build/cache output `databricks-verify-runtime`. All passed. Javadoc
still reports comment warnings. The temporary init script was removed. No
external database was accessed: unified Runtime binaries are unavailable in
the configured Free Edition environment, so version responses were simulated.
No shared core APIs, XML format, dependencies or credentials were changed.

The normalized numeric identity follows the documented
[unified Runtime lifecycle](https://docs.databricks.com/aws/en/release-notes/runtime/18)
and [18 LTS API version mapping](https://docs.databricks.com/aws/en/compute/custom-containers-standard).
It does not detect feature-preview enrollment or individual weekly updates.

### TIME verification (2026-12-02)

All **78 offline tests** passed with zero failures/errors/skips. The new live
TIME scenario passed on the configured SQL Warehouse: TIME(0), TIME(3), TIME(6),
typed batch INSERT, prepared MERGE, midnight-adjacent microseconds, NULL values,
UTC/Tokyo session reads, metadata precision, XML restoration and model-based
recreation. Its dedicated schema was removed successfully. Offline tests also
cover all seven precisions, literal precision checks, invalid times/offsets,
excess fractional digits, version boundaries and the unchanged legacy type
fallback. General JDBC TIME conversion is bypassed to preserve fractions.

Commands ran `:sqlapp-core-databricks:test`, opt-in `integrationTest` selected
with `--tests '*preservesTimePrecisionAcrossBatchMergeAndXml'`, `jar`, and
`javadoc`, using isolated build/cache output `databricks-verify-time`. All passed;
Javadoc has comment warnings and the JDBC driver reports its existing Unsafe
warning. The temporary init script was removed. No shared core, dependencies,
credentials or existing schemas/data were changed. Earlier live scenarios,
old Runtime binaries and the full documentation-site build were not rerun.
TIME inside complex JSON types and automatic enabling of an existing table's
timeType feature remain outside this implementation.

See [TIME type](https://docs.databricks.com/aws/en/sql/language-manual/data-types/time-type).

### VARIANT schema verification (2026-12-02)

All **76 offline tests** passed with zero failures/errors/skips. One new live
scenario on SQL Warehouse **2026.46** passed: model-based VARIANT CREATE, SQL NULL
versus VARIANT null, native metadata, XML restoration, clearing native DDL, and
model-based recreation. The dedicated schema was removed successfully.
The live probe also proved why general JSON transport is rejected: a DATE inside
VARIANT becomes STRING after `parse_json(to_json(value))`. The earlier live test
failed only because native `full_data_type` returned lowercase `variant`; the
comparison now ignores keyword case while the model preserves the native text.

Validation ran `:sqlapp-core-databricks:test`, the opt-in integration test selected
with `--tests '*recreatesVariantMetadataWithoutLossyJsonConversion'`,
`:sqlapp-core-databricks:jar`, and `:sqlapp-core-databricks:javadoc`, using isolated
build/cache output `databricks-verify-variant`. All tasks succeeded. Javadoc still
has comment warnings; the JDBC driver still reports its Unsafe warning. The
temporary init script was removed. No shared core, dependencies, credentials or
existing database objects were changed. Earlier live scenarios were not rerun.
Nested VARIANT type expressions and transfer rejection have offline coverage;
the live scenario covers a top-level VARIANT. Old Runtime binaries and the full
documentation-site build were not executed.

See [VARIANT type](https://docs.databricks.com/aws/en/sql/language-manual/data-types/variant-type)
and [VARIANT and JSON differences](https://docs.databricks.com/aws/en/semi-structured/variant-json-diff).

### Verification result (2026-12-01)

All **74 offline tests** passed with zero failures/errors/skips against current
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

The subsequent clustering/streaming extension passed **2 additional live
scenarios**, followed by successful cleanup of both dedicated schemas:

- Explicit liquid clustering and `CLUSTER BY AUTO`: model-based CREATE, metadata
  reading, XML restoration, clearing native DDL, and model-based recreation.
- Streaming table: initial ingestion from a dedicated Delta source, append and
  synchronous REFRESH, metadata/XML restoration, and complete-DDL recreation
  with the expected rows reloaded. No external storage or schedule was used.

The final extension run used `build/databricks-verify-live-layout`, ran all 74
offline tests plus those two live methods, and generated JAR/Javadoc successfully.
The previous 13 live scenarios were not repeated after this narrowly scoped
automatic-clustering capability change. Thus 15 distinct live scenarios have
passed across the two runs, rather than in one final 15-scenario invocation.
The initial clustering test used a space-containing column name and was rejected
because Delta requires Column Mapping for such identifiers; the test now uses
ordinary mixed-case identifiers without enabling additional table features.
Large-data layout/performance and old Runtime binaries were not tested.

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
when this distinction matters. Nested interval values use native `dataTypeName`
expressions such as `ARRAY<INTERVAL SECOND>` or `MAP<STRING,INTERVAL YEAR TO MONTH>`.
JSON input accepts exact declared-qualifier payload strings or compatible qualified
SQL interval literals; the declared qualifier is checked before conversion.
Reads normalize to whole-MONTH or DAY-TO-SECOND SQL literal strings. For example,
`ARRAY<INTERVAL SECOND>` can round-trip
`["INTERVAL '-0 00:00:00.000001' DAY TO SECOND",null]`.
The JSON parser uses STRING leaves, followed by a wide-family CAST and an exact
resize to the declared qualifier. This preserves negative sub-second values.
Nested nulls, field case and exact large decimals remain intact. MAP keys in
these temporal JSON structures can be STRING, supported TIME or any of the 13
standard INTERVAL qualifiers. INTERVAL keys use the same wide-family JSON text
as values. Equivalent spellings (for example 12 months and P1Y for a MONTH key)
are rejected as duplicate keys before binding/literal rendering, even when the
first value is null. Precision loss, overflow and mixed-family conversions fail. Direct array dimensions and interval declarations with
precision syntax are rejected. Cross-dialect column adaptation clears unsupported
precision declarations while preserving per-value checks.

The SQL syntax/functions are documented for the Runtime 10.4 LTS baseline. Delta
interval persistence was verified on SQL Warehouse 2026.46; old Runtime Delta
writers have not been run. This is not a cross-version Delta protocol guarantee.

- [INTERVAL type](https://docs.databricks.com/aws/en/sql/language-manual/data-types/interval-type)

### Configurable VARIANT transfer budgets (2026-12-03)

`DatabricksVariantLimits` adds optional column-specific budgets without changing
existing defaults, database version resolution or native DDL. Client validation,
read/write SQL and nested VARIANT leaves share the resolved immutable limits.
Overrides persist through Schema XML and cloning; changing only these settings
produces no ALTER statements. Fresh database metadata needs the desired transport
settings applied separately, since they are not database properties.

Isolated `databricks-variant-limits` verification passed **121 offline tests and
three live scenarios**, with no failures, errors or skips. The new live scenario
round-trips depth-33 trees and 1025-node arrays through prepared write/read
projections for both VARIANT and `ARRAY<VARIANT>`, using limits of 40/2048. A tighter
node limit fails explicitly on native reads. Existing typed-tree and SQL-nested
VARIANT batch/MERGE/recreation scenarios also passed with default limits.
All three disposable schemas were removed. The module JAR and Javadoc tasks
completed; existing missing-comment warnings and the JDBC driver's Unsafe warning
remain. No old Runtime, native maximum-size guarantee or performance benchmark
is claimed; native engine restrictions still apply when budgets are increased.

### Schema differences and repaired live regressions (2026-12-04)

`DatabricksAlterSchemaFactory` enables the existing Schema difference entry point:

```java
var operations = dialect.createSqlFactoryRegistry()
    .createSql(before.diff(after), SqlType.ALTER);
```

Schema comments, including removal with NULL, delegate to the existing comment
factory. Table/function/view/MV collections delegate to the existing shared
collection traversal and vendor factories, with tables before functions and
views. Modified-state resolution now selects the Schema ALTER factory. No shared
public API, configuration format, metadata query or version resolver changed;
the SQL syntax remains within the existing Unity Catalog dialect profiles.
Schema renaming/relocation, unsupported attributes and unsupported child
operations fail explicitly. Child operations require the default qualified-name
option. There is no inferred query-dependency graph or DDL transaction guarantee.
See the official [COMMENT ON reference](https://docs.databricks.com/aws/en/sql/language-manual/sql-ref-syntax-ddl-comment).

The existing integration source contained split identifiers and damaged literals
that prevented compilation. Those test sections were repaired without removing
assertions or scenarios. String constants in the six repaired transfer scenarios
were checked against the previous successful compiled reference. Initial compile
failures, including a new test's fluent View assignment, were corrected before
live verification; the failed compilations made no database changes.

Java 25 / repository Gradle Wrapper verification used isolated
`build/databricks-schema-alter` output and a separate project cache:

- `:sqlapp-core-databricks:test --tests '*DatabricksSchemaAlterTest'`: all four
  focused tests passed, including quoting, NULL comments, unsupported changes,
  modified-state resolution and table-before-function ordering.
- `:sqlapp-core-databricks:test`: **125 tests passed**, no failures/errors/skips.
- Selected `:sqlapp-core-databricks:integrationTest -PdatabricksAllowDdl=true`:
  **nine distinct live scenarios passed**, no failures/errors/skips. They cover
  Schema differences and Schema recreation, native MAP-key restrictions,
  SQL-nested VARIANT, configured VARIANT budgets, typed VARIANT trees/scalars,
  native VARIANT container primitives and nested TIME transfer.
- After adding table-before-function ordering, the Schema difference scenario
  was rerun successfully with a new SQL function referencing the newly created
  table. Seven generated operations preserve existing data, add/drop/alter the
  requested tables, replace the existing function, create the dependent function,
  alter the view and change the schema comment. A subsequent difference removes
  the comment. The final full offline run again passed all 125 tests.
- `:sqlapp-core-databricks:jar` and `:sqlapp-core-databricks:javadoc` completed.
  Existing missing-comment warnings and the JDBC driver's Unsafe warning remain.

All ten disposable schemas across the initial run and focused rerun were removed.
Only the explicitly authorized dedicated schemas in the configured Warehouse
were modified. Old Runtime live verification is excluded at the user's request;
other databases, external storage and cross-catalog live coverage were not run.
The temporary Gradle init script was removed. No generated files are included in
the source changes, and no site/dependent-module checks were needed for this
Databricks-only change.

### Review correctness fixes (2026-12-04)

All six independently reproduced review findings are addressed:

- Shared column comparison removes provisional DROP/ADD entries when the
  original and target form one matched pair. A unique changed slot between common
  columns is matched before the next anchor, so first/middle/last renames behave
  consistently. Multiple possible pairings fail with an actionable error rather
  than guessing destructive operations. The core and command tests cover both
  directions, ordinary additions/deletions, unique ownership and ambiguity.
- Follow-up Databricks ALTER statements address the renamed target column.
- DECIMAL exactness validation resolves omitted precision/scale as 10/0, matching
  DDL; default decimals reject fractional rounding and overflow before JDBC,
  bulk and literal writes.
- The DDL attribute parser skips quoted identifiers/literals when locating the
  column list, supporting namespace identifiers containing parentheses.
- Integral MAP keys are validated/canonicalized on the client, parsed as STRING
  JSON keys and restored with typed higher-order SQL casts. TINYINT, SMALLINT,
  INT/INTEGER and BIGINT keys work inside SQL containers and alongside typed
  VARIANT/TIME leaves. Other unsupported JSON MAP keys fail before execution.
- Column metadata filters lowercase both the parameter and comparison expression;
  returned column spelling and the existing set-based query shape are retained.

Production changes are limited to `sqlapp-core` and `sqlapp-core-databricks`.
`sqlapp-command` adds regression tests only; H2's native ALTER test now executes
an unambiguous combined rename/type change and verifies data and metadata instead
of expecting the former rejection. No H2 production code, public API, XML format,
version resolver, dependency version or connection configuration changed. The
intentional behavior changes reject implicit decimal rounding and ambiguous
column correspondence. Existing unrelated working-tree changes are preserved.

Java 25.0.3 / Gradle Wrapper 9.8.1 verification used offline dependency resolution,
`build/databricks-review-fixes` output and a separate project cache. Focused new
classes were run before the complete core/Databricks scopes and dependent checks.

| Test scope | Passed | Skipped | Failures/errors |
| --- | ---: | ---: | ---: |
| `sqlapp-core` | 2304 | 1 | 0 |
| `sqlapp-core-databricks` | 129 | 0 | 0 |
| `sqlapp-core-phoenix` | 163 | 0 | 0 |
| `sqlapp-core-duckdb` | 102 | 3 | 0 |
| `sqlapp-core-mysql` | 431 | 4 | 0 |
| `sqlapp-core-h2` | 356 | 0 | 0 |
| `sqlapp-command` | 4 | 0 | 0 |
| Databricks live regression scenarios | 3 | 0 | 0 |

The command scope selects `GenerateDiffSqlRenameRegressionTest` and
`GenerateSqlDialectOptionsTest`; the other listed module scopes use their regular
full `test` tasks. The core skip requires an unavailable JavaScript engine.
DuckDB skips the opt-in extension and alternate-version cases, and MySQL skips
its opt-in external integration cases. No external Phoenix/MySQL database was
used; DuckDB and H2 execution was embedded and disposable.

Commands run (with the temporary init script/project-cache arguments above):

- `:sqlapp-core:test --tests '*ColumnDifferenceOwnershipTest'`
- `:sqlapp-core-databricks:test --tests '*DatabricksReviewRegressionTest' --tests '*DatabricksMetadataTest'`
- `:sqlapp-command:test --tests '*GenerateDiffSqlRenameRegressionTest'`
- `:sqlapp-core:test :sqlapp-core-databricks:test`
- `:sqlapp-core-databricks:integrationTest --tests '*DatabricksReviewFixIntegrationTest' -PdatabricksAllowDdl=true`
- `:sqlapp-core-h2:test --tests '*H2NativeAlterTest'`
- `:sqlapp-core-phoenix:test :sqlapp-core-duckdb:test :sqlapp-core-mysql:test :sqlapp-core-h2:test`
- `:sqlapp-command:test --tests '*GenerateDiffSqlRenameRegressionTest' --tests '*GenerateSqlDialectOptionsTest'`
- `:sqlapp-core-databricks:jar :sqlapp-core-databricks:javadoc`

All final commands passed. Early live validation exposed the middle-column case,
which was added to core regressions and corrected; its disposable schema was
cleaned up. A command-test fixture initially lacked the explicit registry needed
for a standalone table and was corrected. H2's two old rejection assertions were
replaced by native execution/data-preservation assertions after the shared fix.

The final live run on the configured SQL Warehouse 2026.46 / JDBC 3.3.3 verifies:

- Default decimal loss is rejected through JDBC, Bulk Insert and literal-row SQL;
  the table remains empty after invalid inputs and accepts the exact upper bound.
- A table containing `(` in its name is read through metadata, renamed in the
  middle with comment/nullability changes in both directions, and retains value
  7. All three `MiXeD`/`mixed`/`MIXED` filters return the original column spelling.
  Full definitions survive Schema XML.
- Integral MAP key minima/maxima, NULL values, nested VARIANT and TIME values
  survive Bulk Insert, literal INSERT, INSERT_ROWS, MERGE, fresh metadata reads,
  Schema XML and DROP/CREATE/bulk recreation.

The three live scenarios passed without skips; all six dedicated schemas across
initial and final fix-validation runs were removed. Existing Javadoc comment
warnings and the JDBC/DuckDB driver native-access warnings remain. No generated
files are included in source changes, and the temporary init script was removed.
Old Runtime verification remains excluded at the user's request. Other external
DB integrations, the complete command/Gradle-plugin suites and site checks were
not run; no command/task configuration or website content changed.


### Exact nested DECIMAL transport (2026-12-04)

Read-only probes on SQL Warehouse 2026.46 with JDBC 3.3.3 reproduced silent
`1.25 -> 1.3` rounding in ARRAY, MAP values and STRUCT fields declared as
DECIMAL(3,1), and `1.25 -> 1` for `ARRAY<DECIMAL>`. Nested JSON preparation now
reuses the scalar DECIMAL exact-value handler before JDBC binding, Bulk Insert
or literal rendering. DECIMAL and NUMERIC defaults, precision/scale bounds,
NULLs and arbitrarily nested supported containers share this validation.
The existing SQL bridge and single-parameter expressions are unchanged.

Validation used Java 25, the Gradle Wrapper, `--offline`, and an isolated build
and project-cache directory:

- `:sqlapp-core-databricks:test --tests '*DatabricksNestedDecimalTest'`:
  five tests passed, covering rounding, overflow, defaults, 38-digit precision,
  malformed/non-numeric JSON, invalid parameters, nested TIME/integral-key
  conversions, early binding/literal failures and unchanged native SQL shape.
- `:sqlapp-core-databricks:test`: all 134 tests passed, with no skips.
- `:sqlapp-core-databricks:integrationTest --tests '*DatabricksReviewFixIntegrationTest' -PdatabricksAllowDdl=true`:
  the three existing live scenarios passed. The new scenario initially failed
  because Jackson 3 DecimalNode equality distinguishes `1.20` from `1.2`.
  Its comparison now uses exact BigDecimal numeric equality, without conversion
  through floating point. An initial test-source generic XML type inference
  compilation error was also corrected.
- Rerunning `integrationTest` with
  `--tests '*DatabricksReviewFixIntegrationTest.preservesNestedDecimalsAndRejectsImplicitRounding'`
  and the same explicit DDL opt-in passed. Six native declarations, including
  default DECIMAL, DECIMAL(38,12), nested TIME and integral MAP keys, are tested.
  Invalid values never reach the table; valid values survive JDBC INSERT,
  Bulk Insert, literal INSERT, INSERT_ROWS, MERGE, fresh metadata reads and
  Schema XML/DROP/CREATE/bulk restoration.
- `:sqlapp-core-databricks:jar :sqlapp-core-databricks:javadoc` passed.
  Existing Javadoc missing-comment and JDBC Unsafe warnings remain.

All five disposable `workspace.sqlapp_verify_*` schemas from these live runs
were removed, including the failed comparison run. The initial SELECT-only
probe created no database objects. Temporary probe sources, logs and init
configuration were removed from the source tree after verification (evidence
is retained under the isolated build directory). Only this Dialect module and
its README changed in this follow-up; public APIs and Schema XML formats are
unchanged. Nested numeric strings and values requiring rounding now fail
explicitly. Old Runtime live verification remains excluded by request; other
external database and site checks were not run for this module-only change.


### Prevent JSON STRUCT field loss (2026-12-04)

SELECT-only probes on SQL Warehouse 2026.46 / JDBC 3.3.3 confirmed that native
`from_json` silently discards unrecognized STRUCT fields, including case
mismatches: `{"Amount":7}` for `STRUCT<amount:INT>` produced a NULL field, and
an extra field beside a valid DECIMAL was dropped. The same occurred for
STRUCTs nested inside ARRAY and MAP values. FAILFAST does not prevent this loss.

JSON preparation now walks every supported container and checks STRUCT keys
against their exact declared names before JDBC, Bulk Insert or literal writes.
It also checks plain container shapes and duplicate JSON keys. Omitted fields
and NULLs remain supported, valid ordinary JSON formatting is retained, and
dynamic MAP keys and typed VARIANT object members retain their existing behavior.
The change uses the existing nested validator in this module; no public APIs,
Schema XML formats, metadata queries, dependencies or version resolution changed.
This validation applies across supported profiles; live verification used the
modern SQL Warehouse profile only. Old Runtime live checks remain excluded.

Commands used Java 25, the Gradle Wrapper, `--offline`, and isolated build/cache
directories:

- `:sqlapp-core-databricks:test --tests '*DatabricksJsonFieldsTest'`: five passed.
- `:sqlapp-core-databricks:test`: all 139 passed, no skips. The initial full run
  exposed an old fixture constructed without a Dialect, which uppercased its
  native STRUCT field names before rendering. It now constructs the column
  through `dialect.setDbType`, preserving its declared case, and passes.
- `:sqlapp-core-databricks:integrationTest -PdatabricksAllowDdl=true`, filtered to
  `DatabricksReviewFixIntegrationTest.rejectsUnknownStructFieldsWithoutLosingValidNestedData`,
  `DatabricksReviewFixIntegrationTest.preservesNestedDecimalsAndRejectsImplicitRounding`,
  `DatabricksReviewFixIntegrationTest.transfersIntegralMapKeysAcrossBatchMergeAndRecreation`,
  `DatabricksIntegrationTest.preservesNestedTimesThroughJsonBatchMergeAndRecreation`,
  and `DatabricksIntegrationTest.preservesSqlNestedVariantsAcrossBatchMergeAndRecreation`:
  all five passed without skips. The new scenario verifies rejected writes leave
  no rows, and valid JDBC/Bulk/literal/INSERT_ROWS/MERGE data survives fresh
  metadata reads and XML/DROP/CREATE/bulk restoration, including absent nullable
  fields, NULL array elements, dynamic keys and typed VARIANT objects.

`:sqlapp-core-databricks:jar` also passed. Existing driver Unsafe warnings remain.

All five new disposable `workspace.sqlapp_verify_*` schemas were removed, with
five successful cleanup markers in test reports. The initial read-only probes
created no database objects. Temporary verification files were removed from the
source tree; probe evidence is retained in the isolated build directory.
No other modules or external databases were changed by this follow-up. Wider
shared-module/dependent suites and site checks were not run for this Dialect-only
change; no website content or staged generated files changed.


### External-review correctness fixes (2026-12-04)

The independently reproduced correctness issues from the external review were
fixed within this module:

- Connection-profile equality/hashing no longer collapses versions with different
  capabilities, or Runtime and SQL Warehouse profiles. Databricks comparison is
  consistent with equality and numerically orders versions within each engine
  family. Bare profiles retain a distinct unspecified server identity.
- The splitter preserves dollar-quoted Python bodies and full compound scripts.
  Nested BEGIN blocks, IF/WHILE/FOR/REPEAT/LOOP END suffixes, CASE expressions and
  statements, labels and comments are retained together. Keywords inside quoted
  text, ordinary identifiers or VARIANT paths do not open/close blocks. Unclosed
  quoted bodies and BEGIN/END blocks fail before a partial result is returned.
- Catalog-only relation names now fail explicitly rather than being interpreted
  as schema-qualified references. Explicit schema/object and short object names
  retain their existing behavior, and fully specified FK references are unchanged.
- The Runtime 10.4 baseline rejects SELECT_FOR_APP paging before execution instead
  of producing unsupported OFFSET syntax. SELECT/SELECT_TABLE remains available;
  native LIMIT/OFFSET paging remains available on the 11.3+ profile.

Validation used Java 25 and the repository Wrapper with `--offline`, an isolated
init script and project cache/build directories:

- `:sqlapp-core-databricks:test --tests '*DatabricksExternalReviewFixTest'`:
  all seven tests passed. These cover HashMap/HashSet/TreeSet identities, equal
  canonical version spellings, pairwise comparison and transitivity, ambiguous
  FK/table namespaces, paging boundaries and lexical script boundaries. An
  initial ordinary-SELECT fixture had no required matching key; the test now
  uses SELECT_TABLE for its intended full-table query and passes.
- `:sqlapp-core-databricks:test`: all 146 tests passed, no skips/failures/errors.
- `:sqlapp-core-databricks:integrationTest --tests '*DatabricksReviewFixIntegrationTest.executesDollarQuotedFunctionsAndCompoundScriptsThroughSplitter' -PdatabricksAllowDdl=true`:
  passed both before and after the final identifier/path-boundary additions.
  On SQL Warehouse 2026.46 / JDBC 3.3.3, parsed WHILE/IF/nested/CASE scripts insert
  three rows with sum 3; a parsed dollar-quoted Python UDF containing an internal
  semicolon creates successfully and returns 5 for input 4. Fresh connection
  resolution and Schema XML recreation retain equal Dialect identity.
- `:sqlapp-core-databricks:jar :sqlapp-core-databricks:javadoc`: passed. Existing
  missing-comment and driver Unsafe warnings remain.

Both dedicated `workspace.sqlapp_verify_*` schemas from the live runs were
removed, including their test table and Python function. No existing schema/data,
credentials, dependencies or local settings changed. Temporary init/log files
were removed from source paths; verification logs are retained under the isolated
build directory. There are no new public API signatures or Schema XML changes;
identity/comparison semantics and the explicit rejection cases above are the
intentional compatibility changes. Shared core sources were not modified by
this follow-up. No generated files are included in source changes.

Environment relocation of complete native DDL and cross-database namespace case
normalization remain separate unsupported migration features. Native-only DDL
changes are still not silently ignored. The strict metadata-read policy, exact
DECIMAL behavior and dedicated MV/streaming Reader guard remain unchanged.
Bulk/large-array performance benchmarks, old Runtime live verification, other
external databases, wider command/plugin suites and site checks were not run.


## Deployment preparation and bounded native transport

`DatabricksDeployment.prepare` is an additive, offline entry point for preparing
an independent Schema for another catalog/schema. It clones the source, retains
its resolved Databricks capability profile and validates the result using the
existing CREATE factories; it neither connects nor executes SQL.

```java
import com.sqlapp.data.db.dialect.databricks.util.DatabricksDeployment;

Schema prepared = DatabricksDeployment.prepare(source, "prod_catalog", "app");
var operations = prepared.getDialect().createSqlFactoryRegistry()
    .createSql(prepared, SqlType.CREATE);
```

The overload `prepare(source, targetDialect, catalog, schema, locationMappings)`
selects explicit target capabilities and exact old-to-new LOCATION URI mappings.
Unmapped external locations and unused mappings fail. Model-only foreign tables
can use target-compatible modeled types; foreign native SQL, defaults, generated
expressions and checks require explicit translation first.

Catalog, schema, relation and routine names are normalized to lower case. Column
and nested field case is preserved. Case-fold collisions fail. CREATE headers,
known same-schema relation references and qualified routine calls are relocated;
literals and external namespaces are retained. Internal FKs are rebound to cloned
target columns; external FKs retain their original targets. The input Schema is
unchanged, and the prepared model retains its profile through XML.

This is bounded rewriting rather than a general SQL translator. Missing local
dependencies, ambiguous aliases, unqualified calls matching owned routines,
dynamic IDENTIFIER expressions, nested WITH scopes, LATERAL VIEW, non-SQL or
dollar-quoted routine bodies, CLONE and native OPTIONS fail for manual review.
Supported STREAM/TABLE relation wrappers preserve their input references.
Shared creation order remains tables, functions, views, MVs; arbitrary query
dependency ordering is not inferred. This API does not compare or execute against
the destination. Merely changing names on an object with `definition` still does
not relocate its native DDL: use this preparation entry point explicitly.

Clustering model differences now emit `ALTER TABLE ... CLUSTER BY (keys)`,
`AUTO` or `NONE` for ordinary managed/external Delta tables. Explicit keys require
Runtime 13.3+, AUTO requires 15.4+ or the supported Warehouse profile. No OPTIMIZE,
feature enablement or data rewrite is added. Combined column/clustering changes
require separate reviewed steps. Native definition changes are accepted only
when the clustering clause is the sole native difference, or when appended or
deleted modeled columns can be certified against unchanged common column specs,
order, constraints and table options. Opaque/type/property differences still fail.

AUTO/NATIVE Bulk Insert chunks are bounded by the requested batch size, 256 rows
and 512 bind parameters. These are conservative client limits. AUTO falls back to
JDBC_BATCH for more than 512 writable columns; explicit NATIVE rejects such rows.
Generated, hidden and default-skipped identity columns follow shared selection
rules. Source values, including explicit nulls, audit timestamps and version
counters, are bound without applying SQL-generation conventions. Source columns
and rows are unchanged. Exact decimal/JSON/temporal/VARIANT handlers are reused;
JDBC warnings and affected-count mismatches fail explicitly. Source iterators
close on success/failure, retaining cleanup failures as suppressed. Caller-owned
value streams are not closed by the parameter collection. A failure in a later
chunk can leave earlier chunks committed. The owned staging load in Bulk Upsert
uses this provider too; MERGE planning, validation and cleanup remain shared.

Large JSON validation caches type validation work within each document, avoiding
per-element type/Column construction while retaining exact decimal checks.
Extreme decimal exponents are rejected before costly scale expansion. There is
no global cache or precision-policy change.

### Performance measurement

`DatabricksPerformanceIntegrationTest` is opt-in via
`SQLAPP_DATABRICKS_PERFORMANCE=true` plus the usual authorized integration-test
credentials and `-PdatabricksAllowDdl=true`. It creates/removes a dedicated
`sqlapp_verify_*` schema. `SQLAPP_DATABRICKS_BENCHMARK_ROWS` defaults to 200 and is
bounded to 1..2000. The default measures NATIVE, INSERT_ROWS and staged upsert;
`SQLAPP_DATABRICKS_BENCHMARK_JDBC=true` also runs the much slower baseline.
JSON cases use 10k/100k/500k elements, two warmups and three samples, reporting
median elapsed time and per-thread allocated bytes, with no speed assertions.
Every database case verifies row count and integer/decimal sums.

Exploratory measurements on the same Java 25 host (512 MiB heap for the standalone
JSON probe), before and after the per-document cache:

| 500k-element input | Before median | After median | Before allocated | After allocated |
| --- | ---: | ---: | ---: | ---: |
| ARRAY&lt;INT&gt; | 1537.971 ms | 23.038 ms | 4,000,495,080 B | 38,505,824 B |
| ARRAY&lt;DECIMAL(10,0)&gt; | 2553.834 ms | 97.557 ms | 5,052,414,888 B | 148,425,680 B |

Allocated bytes are total thread allocation, not peak/live heap. Measurements are
exploratory and sensitive to warmup and concurrent host load.

On SQL Warehouse 2026.46 / JDBC 3.3.3, 200 rows containing INT, DECIMAL(12,2) and
ARRAY&lt;DECIMAL(8,2)&gt; took 172.312 s / 158.858 s with JDBC_BATCH sizes 25 / 100;
a single existing INSERT_ROWS took 1.098 s. The old JDBC-loaded staged upsert took
189.956 s / 185.783 s. Each is one ordered sample, not an isolated statistical
benchmark. The tested JDBC JSON INSERT used the driver's individual-statement
batch path; these numbers do not describe all JDBC batches or workloads.


With bounded native transport, the same 200-row cases measured 7.711 s / 2.191 s
for NATIVE sizes 25 / 100, and 13.687 s / 8.458 s for staged upsert sizes 25 / 100.
The direct INSERT_ROWS reference was 1.179 s in that run. Batch-size-100 results
therefore improved from 158.858 s to 2.191 s for insertion and from 185.783 s to
8.458 s for upsert on this workload. These remain single samples; they are not
performance guarantees.

Final verification (2026-12-05): Java 25 / repository Gradle Wrapper, offline
`:sqlapp-core-databricks:test` (170 passed, none skipped), `jar` and `javadoc`
succeeded. Javadoc reports existing documentation warnings. Authorized
`integrationTest -PdatabricksAllowDdl=true` selected deployment, clustering,
performance, nested decimal, integral map keys, nested TIME and typed scalar
VARIANT cases: eight tests passed, none skipped. All eight owned temporary
schemas in the final run were dropped; the earlier baseline run also removed its
four owned schemas. No existing schema/data was modified. Runtime boundaries are
offline-tested; old Runtime live testing remains excluded. The changes are
confined to this module, add preparation APIs and change AUTO Bulk transport;
existing explicit JDBC_BATCH and configuration/XML formats remain available.
