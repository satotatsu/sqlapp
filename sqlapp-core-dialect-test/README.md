# sqlapp-core-dialect-test

This project contains opt-in integration tests that run sqlapp dialects
against real database engines provided by Testcontainers.

## MySQL and MariaDB Transform

MariaDB uses the same staging/publication assertions with engine-specific
container setup and additional DEFAULT, FLOAT and system-versioning cases:

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*Mariadb*TransformIntegrationTest'
```

This creates/removes disposable 10.5/11.4/11.8 MariaDB containers, including an
11.4 case-folding run. It uses no existing database or external credentials.
See the [MariaDB guide](../sqlapp-core-mariadb/README.md).

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest --tests 'com.sqlapp.data.db.dialect.test.mysql.*TransformIntegrationTest'
```

Starts disposable `mysql:8.0` and `mysql:8.4` containers; the latter is also run
with `lower_case_table_names=1`. Covers VIEW/TABLE/INCREMENTAL, conversion
validation, publication failures, YAML commands and pipeline PUBLISH to embedded
HSQLDB. No pre-existing database is used. See the [MySQL guide](../sqlapp-core-mysql/README.md)
for session requirements and transaction limits.

## Aurora MySQL Transform: upstream compatibility only

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*AuroraMySql*TransformIntegrationTest'
```

Runs the shared Transform contract on disposable local MySQL 8.0/8.4 containers
with test-only Aurora JDBC identity, including an 8.4 case-folding run. Covers
VIEW/TABLE/INCREMENTAL, YAML commands and PUBLISH, ownership separation and
reader rejection after cached preflight. It does not connect to AWS or emulate
Aurora service behavior. See the [Aurora MySQL guide](../sqlapp-core-aurora-mysql/README.md).

## Aurora PostgreSQL Transform: upstream compatibility only

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*AuroraPostgres*TransformIntegrationTest'
./gradlew :sqlapp-core-dialect-test:dockerTest --tests 'com.sqlapp.data.db.dialect.test.postgres.Postgres17TransformIntegrationTest'
```

Uses disposable PostgreSQL 14.22/15.17/16.13/17.9 containers and a test-only JDBC
identity wrapper. Native SQL, transactions, roles, output locks and command/
pipeline publication are checked against the shared PostgreSQL contract. Test
schemas and the privilege-test role are created/deleted only inside each owned
container. Neither command contacts AWS or existing databases, and no Aurora
service behavior is emulated. See the [Aurora PostgreSQL guide](../sqlapp-core-aurora-postgres/README.md).

## AlloyDB Transform: official Omni engines

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*AlloyDB*TransformIntegrationTest'
```

Creates/removes official `google/alloydbomni:15.17.0`, `16.8.0` and `17.9.0`
containers with 256 MiB shared memory, private schemas and a temporary test role.
Uses actual automatic AlloyDB identification and the shared PostgreSQL Transform
contract, including command/PUBLISH, locks, transaction status and rollback.
It does not contact managed Google Cloud AlloyDB or existing databases. See the
[AlloyDB guide](../sqlapp-core-alloydb/README.md) for boundaries and prerequisites.

## Test separation

Docker tests use the `dockerTest` source set and task. They are intentionally
not dependencies of `test`, `check`, or `build`, so a normal repository build
does not start Docker or pull database images.

Compile the Docker tests without starting containers:

```shell
./gradlew :sqlapp-core-dialect-test:compileDockerTestJava
```

ClickHouse metadata/XML/DDL, native transfer and migration-model tests run here,
using fixed disposable 24.8.14.39 and 25.8.33.6 images:

```shell
./gradlew :sqlapp-core-dialect-test:clickhouseCompatibilityTest
```

Select `clickhouse248CompatibilityTest` or `clickhouse258CompatibilityTest` for
one baseline. Each baseline automatically starts the other version for native
cross-version transfer, so the complete matrix verifies both directions.
The containers are stopped after each class, including on failure; tests also
check that their random test databases were dropped. No external JDBC URL,
credentials or host volume is accepted. No connection environment variables or
manual container startup are needed. ClickHouse-only tests can also be selected
from `dockerTest` with `--tests 'com.sqlapp.data.db.dialect.test.clickhouse.*'`;
that path defaults to the 25.8 baseline. Unit tests remain in sqlapp-core-clickhouse.
Pipeline cases use embedded HSQLDB sources/targets to verify initial LOAD,
declared text/decimal publication, per-model failure evidence, failed data tests,
partial-load retry refusal and explicit recovery, resume, incremental models
without LOAD, and transactional staged target replacement. TABLE_REPLACE tests
also cover repeated LOAD refreshes, native index/projection cloning, dependency
and row-policy rejection, UUID drift/cleanup guards, copy failure preserving old
rows, and a lost exchange response after partial multi-table publication. State
journals retain per-table evidence and uncertain exchanges retain old stages.
Structured-type cases create Array/Map/named Tuple columns from the shared model,
read and preserve them through XML, clear native type names, regenerate the table
and check copied values on both fixed ClickHouse baselines.
Nested ALTER cases also widen Array/Map/named Tuple element types through native
and structure-only model differences, then check both metadata and existing rows.
INSERT_ROWS cases execute one typed SELECT/UNION ALL insertion for multiple rows
and compare complete native RowBinary values, including Variant/Dynamic tags,
aggregate states, NULL/empty values, invalid UTF-8, padding, nanoseconds and generated
columns. A mismatched type header in the last row is rejected before execution.
Scalar-only INSERT_ROWS is also executed against both pinned servers.
Model-publication fault injection covers lost EXCHANGE/RENAME responses (TABLE,
VIEW and incremental models), failures before exchange, confirmed-publication
cleanup failures, unacknowledged stage creation, target UUID/DDL drift and cleanup
refusal after stage ownership changes. Old data and safe UUID evidence survive;
fresh runs do not remove recovery stages from earlier attempts.
Model-publication preflight also rejects dependent materialized views and row
policies before any selected model changes, and rechecks after staging. Dedicated
cases verify late changes, unaffected existing rows/policies/triggers, exact
database/table matching and a constant catalog-query count for larger selections.

The MariaDB metadata/XML/DDL round-trip tests use Testcontainers like the other
Docker tests. `dockerTest` runs them on MariaDB 11.8. Run the fixed
10.5/11.4/11.8 matrix with:

```shell
./gradlew :sqlapp-core-dialect-test:mariadbIntegrationTest
```

To run one baseline, select `mariadb105CompatibilityTest`,
`mariadb114CompatibilityTest`, or `mariadb118CompatibilityTest` in this module.
The matrix always uses disposable containers. No connection environment
variables or PowerShell scripts are needed. See
[MariaDB integration tests](../sqlapp-core-mariadb/INTEGRATION_TESTS.md) for
scenarios and cleanup details.

Run all Testcontainers tests explicitly:

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest
```

Run only the SQL Server JDBC tree session test:

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest \
  --tests com.sqlapp.data.db.dialect.test.sqlserver.SqlServerJdbcTreeDataSessionTest
```

Run only the PostgreSQL JDBC tree session test:

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest \
  --tests com.sqlapp.data.db.dialect.test.postgres.PostgresJdbcTreeDataSessionTest
```

Run only the PostgreSQL partition round trip (read, XML, `CREATE ... PARTITION OF`
in another schema, read again, INSERT routing and DROP order, and the comparison
with XML whose partition bounds changed: an error listing every change, no change
for the same instants written with another offset, and `skipPartitionChanges`
warnings) on PostgreSQL 10.23, 11.22 and 18.4 (Debian bullseye images for 10 and 11):

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest \
  --tests com.sqlapp.data.db.dialect.test.postgres.PostgresPartitionOfRoundTripTest
```

Run only the Oracle JDBC tree session test:

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest \
  --tests com.sqlapp.data.db.dialect.test.oracle.OracleJdbcTreeDataSessionTest
```

Run only the MySQL JDBC tree session test:

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest \
  --tests com.sqlapp.data.db.dialect.test.mysql.MySqlJdbcTreeDataSessionTest
```

Run only the MariaDB JDBC tree session test:

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest \
  --tests com.sqlapp.data.db.dialect.test.mariadb.MariadbJdbcTreeDataSessionTest
```

Docker must be available to the Gradle process. The first execution downloads
the pinned database image and therefore takes longer.

When using Rancher Desktop on native Windows, select `moby (dockerd)` as the
container engine. The `dockerTest` task supplies Rancher Desktop's documented
`DOCKER_HOST=npipe:////./pipe/docker_engine` default when `DOCKER_HOST` is not
already set. Confirm the engine is ready before running Gradle:

```powershell
docker info
```

If `docker info` cannot display the server section, restart Rancher Desktop and
wait until the engine is ready. A Testcontainers `Bad chunk header` error at
environment discovery time indicates this Docker API connection problem; it
occurs before any sqlapp test or SQL Server container is started.

## Coverage order

Targeted type regression tests execute generated DDL, round-trip floating and
integer boundary values, read column metadata and recreate the resulting model:

```powershell
.\gradlew.bat :sqlapp-core-dialect-test:dockerTest --tests '*verifiesDataTypeServerRoundTrips' --tests '*FirebirdSchemaRoundTripTest.dataTypeServerRoundTrips' --console=plain
```

See [data type validation](../docs/development/dialect-data-types.md) for the
qualified engines, corrections, commands and remaining version limitations.

The planned order is SQL Server, PostgreSQL, Oracle, MySQL, and then other
supported databases. H2 and HSQLDB are included only when an actual
version-dependent behavior needs an additional integration test.

The first test category exercises `JdbcTreeDataSession`, including generated
keys, parent-key propagation, and executing hierarchical inserts while a
SELECT cursor remains open on the same JDBC connection. Dialect-specific
metadata and SQL gaps form the second category.

PostgreSQL coverage also verifies multiple generated keys across root batch
boundaries, uneven child counts (including a parent without children), and the
configured intermediate-commit visibility from a separate JDBC connection.
It also verifies the final partial-batch commit performed when a session
closes, explicit values for `GENERATED BY DEFAULT` identity columns, rejection
of explicit values for `GENERATED ALWAYS`, and rejection of mixed generated
and explicit identity values within one SQL signature.

Oracle coverage uses Oracle Database Free 23 and verifies Oracle's named-column
generated-key retrieval, parent-key propagation, explicit `BY DEFAULT`
identity values, rejection of explicit `ALWAYS` identity values, multiple root
batches, uneven child counts, and an open SELECT cursor during hierarchical
inserts. It also covers intermediate commit visibility and the final partial
batch committed when the session closes.

Run the Oracle metadata and recreation acceptance cases with:

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest \
  --tests 'com.sqlapp.data.db.dialect.test.oracle.OracleMetadataReaderTest'
```

The suite reads representative schema objects, checks constant partition query
counts and recreates local indexes. It also creates modeled routines with quoted
argument names, defaults and OUT/IN OUT parameters, reads them through metadata
and Schema XML, recreates them and verifies their results by invoking them.
IOT coverage recreates an overflow segment and a named READ ONLY view restriction
through metadata and XML. These tests create and drop objects only in the owned
Testcontainers database; container reuse is disabled by default.
The materialized-view permission case creates disposable SYSTEM-owned fixtures
inside that container, grants SELECT to the test user and verifies the warning
fallback without SELECT_CATALOG_ROLE. It then temporarily grants that role on a
new connection to verify full DDL retrieval, revokes it and drops the fixtures.

Run the same metadata cases against the Oracle 26ai compatibility baseline:

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest \
  --tests 'com.sqlapp.data.db.dialect.test.oracle.OracleMetadataReaderTest' \
  -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart \
  -PoracleExpectedDialect=26ai
```

This explicitly checks that JDBC product metadata resolves to the expected
Oracle dialect as well as running the metadata and recreation assertions.

Partition maintenance has a separate acceptance test:

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest \
  --tests 'com.sqlapp.data.db.dialect.test.oracle.OraclePartitionMaintenanceTest'
```

It reads heap and index-organized RANGE tables from the real catalog, generates
ADD, DROP, SPLIT and MERGE operations from model differences and executes them.
It verifies the original rows, requested local index partition names and USABLE states after
each operation. The IOT case also executes the generated PL/SQL name-resolution,
rename and rebuild block. ADD/DROP cases insert a row into the new partition,
drop that partition and verify that the original rows remain while that row is
deleted; global indexes must also retain valid states. The same Oracle image/dialect
properties shown above select the 26ai baseline. Full DBMS_METADATA retrieval for partitioned IOTs may
take several minutes in a fresh container. These cases do not cover partition
MOVE, composite partition changes or recovery after partial DDL failure.

MOVE has separate acceptance cases:

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest \
  --tests 'com.sqlapp.data.db.dialect.test.oracle.OracleTableMoveTest'
```

These cases create a disposable 128 MB tablespace in the container's database
data-file directory and grant the test user a quota there. They move heap and
index-organized tables, or one RANGE partition, through the standard table diff
factory. They verify the actual target tablespace, unchanged rows and index
locations, valid/usable indexes, and preservation of IOT prefix compression.
The tablespace and its data file are dropped before the container is stopped.
The same image/dialect properties select the 26ai baseline.

Composite partition acceptance cases run separately:

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest \
  --tests 'com.sqlapp.data.db.dialect.test.oracle.OracleCompositePartitionTest'
```

They exercise RANGE-HASH parent ADD/DROP, RANGE-LIST child ADD/DROP and HASH
child COALESCE using metadata-derived model diffs. They verify local index
segment names and usable states, global index validity, and the exact rows
removed by DROP. COALESCE starts with a populated removed bucket and must retain
all 33 rows. Each maintenance case reads the resulting complete CREATE DDL,
round-trips Schema XML, drops and recreates the table and indexes, reinserts
the expected rows, and verifies child storage attributes and tablespaces.
Complete DDL uses the existing guarded table-definition representation;
changed models cannot replay stale CREATE SQL. The LIST case checks that catalog
COMPRESSION=NONE is read as uncompressed. Another case reads a SYSTEM-owned
composite table with SELECT alone, then with SELECT_CATALOG_ROLE: denied complete
DDL must retain catalog metadata, and the role must enable complete DDL retrieval.
The role and test table are removed afterwards.
Use the same image/dialect properties for 26ai. These tests use
owned disposable containers with reuse disabled by default and drop their tables;
they do not qualify composite SPLIT/MERGE/MOVE or HASH parent ADD.

The metadata query-count case also checks that complete table DDL uses one
batched SELECT for either one or multiple composite tables. Its partition-related
count is now nine SELECTs (eight catalog queries plus one complete-DDL query).
Oracle 10g and later use this optional DDL retrieval; older dialects keep catalog
reading. Without DBMS_METADATA access a warning is logged and catalog metadata
remains available, but unsupported child storage attributes still prevent
structured CREATE rather than being silently discarded.

Composite SPLIT/MERGE and MOVE have a separate acceptance suite:

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest \
  --tests 'com.sqlapp.data.db.dialect.test.oracle.OracleCompositeAlterTest'
```

It covers RANGE and LIST child SPLIT/MERGE, RANGE/LIST/HASH child MOVE,
including moving children of one or multiple parents and returning them to their original
tablespaces while retaining index placement and usable states,
simple HASH partition MOVE, and RANGE/LIST parents with HASH/RANGE/LIST children.
The routing cases require a single child key and matching child layouts.
Parent SPLIT also preserves finite terminal child bounds; parent MERGE requires
a terminal MAXVALUE/DEFAULT child. Model diffs come
from actual metadata. Parent cases cover table defaults smaller and larger than
the requested HASH child count, exercising both ADD and COALESCE restoration.
SPLIT cases gather parent/child/index statistics before reading and merging.
Each operation verifies exact rows, named table and Local
index segments, target and unaffected tablespaces, root index placement, and
valid/usable Global and Local indexes. Moved segments contain rows. Parent
splitting/merging restores the requested HASH child count with row-preserving
ADD/COALESCE when Oracle uses table defaults, then restores Oracle-assigned child
names. Two bulk catalog queries cover HASH parent counts and child names, with
preflight name/count checks and two-phase renames. This is a sequence of
committing DDL statements; recovery after a partial failure is not automatic.

The suite creates a disposable 128 MB tablespace and quota in its owned Oracle
container, drops tables, then drops the tablespace and data file before stopping
the container. Use the same image/dialect properties for 26ai. Current planners
support isolated changes with inherited physical defaults, ordinary indexes, and explicitly usable
affected Local segments. RANGE/LIST parent SPLIT uses one additional set-based
catalog query to check inherited bounds; MERGE uses two to read children and
validate the actual terminal bound before restoring routing.
Compression cases exercise BASIC/OLTP MOVE, decompression, multiple parents,
and BASIC child SPLIT/MERGE with explicit ONLINE opt-in on Oracle18c+.
Explicit child compression clauses require Oracle11gR2+ in this dialect model.
Compression changes must specify PCT_FREE=0 for BASIC or retain the source value for OLTP/NOCOMPRESS
when that attribute is present in the model; incompatible values fail before DDL.
Parent compression cases cover BASIC/ADVANCED defaults inherited by HASH/RANGE/LIST
children of RANGE/LIST parents, with both uncompressed and BASIC/ADVANCED table
defaults. Table defaults must remain unchanged.
Local compression cases cover prefix compression and ADVANCED LOW/HIGH inherited
by all affected index segments, for parent SPLIT/MERGE, child SPLIT/MERGE and
HASH/RANGE/LIST child MOVE. They also cover table compression and finite parent
SPLIT in combination with compressed Local indexes. Root compression and prefix
length remain unchanged; per-parent/per-child index compression overrides are
rejected during parent SPLIT/MERGE. ADD also supports inherited Local compression
for RANGE/LIST parents and supported child shapes; newly requested compression
overrides are rejected. ADD/DROP and HASH child COALESCE cases verify all rows,
index compression and prefix length, and complete recreation through Schema XML.
Existing advanced-compression version guards
remain in effect (LOW: 12c; HIGH: 18c).
Table/parent BASIC and ADVANCED defaults are also covered by parent and child ADD.
New table segment compression follows the requested model: compressed segments
emit explicit compression clauses, while compression=false under a compressed
default emits NOCOMPRESS. BASIC ADD accepts an explicit PCT_FREE=0 because its
compression clause establishes that value, without emitting a PCTFREE override.
Other new PCTFREE/storage overrides remain rejected.
These cases cover Local compression coexistence and full XML recreation; existing
segment compression and known PCTFREE values must remain unchanged.
Child RANGE/LIST SPLIT/MERGE also covers BASIC/ADVANCED table or parent defaults,
including explicitly uncompressed children and prefix-compressed Local indexes.
Requested modes are emitted explicitly when a compressed default could change
the result. Known non-BASIC PCTFREE must match the parent default; arbitrary
physical overrides remain rejected.
Mixed parent/child compression during parent SPLIT/MERGE, arbitrary child physical
overrides, finite terminal child routing during parent MERGE, LOB-specific placement
and automatic failure recovery are outside this suite.
Multi-step parent restoration cannot request whole-plan ONLINE.
Composite parent/child ADD and DROP also cover names differing only by case,
with corresponding Local index segments and XML recreation. Duplicate checks
follow the same explicit quoting and builder quoting policy as generated SQL.
Quoted-name coverage also includes parent RANGE-HASH/RANGE-RANGE/RANGE-LIST
SPLIT/MERGE under BASIC table compression and child RANGE/LIST SPLIT/MERGE under
ADVANCED table compression, with prefix-compressed Local indexes. Both phases
compare case-sensitive names, routing, rows, compression, PCTFREE and index state.
The same quoted-name combinations extend to LIST-HASH/LIST-RANGE/LIST-LIST
parents and ONLINE RANGE/LIST child SPLIT/MERGE. ONLINE coverage checks generated
clauses and post-operation state; it does not measure concurrent DML or lock waits.
Finite RANGE text boundaries containing MAXVALUE also cover simple table ADD,
composite parent ADD and child ADD. The tests retain the literal boundary,
insert that exact value plus a later value after ADD, and compare all rows and
the resulting catalog boundaries. Actual unbounded markers remain rejected.
IOT text-boundary coverage includes ADD/DROP after a finite 'MAXVALUE' boundary
and SPLIT/MERGE at that literal value. Each phase checks all rows and values,
catalog bounds, Local secondary index names/status, IOT identity, enabled primary
key and usable root indexes. DROP intentionally removes only the added rows.
Multicolumn RANGE coverage also uses a finite first key followed by MAXVALUE
for simple/composite ADD and IOT ADD/DROP/SPLIT/MERGE. Rows equal to the finite
prefix stay in the existing partition; dropping the added partition preserves
those rows even when inserted after ADD. Leading MAXVALUE remains unbounded.
Version guards retain RANGE-LIST at 10g, RANGE-RANGE/LIST-* at 11g,
and HASH-* at 18c because the shared 12c dialect also represents 12.1.

MySQL coverage uses MySQL 8.4 and verifies generic one-column generated-key
result sets from Connector/J, parent-key propagation across multiple root
batches, uneven child counts, explicit AUTO_INCREMENT values, and rejection of
mixed generated and explicit values within one SQL signature. It also covers
an open SELECT result set, intermediate commit visibility, the final partial
batch committed on close, and schema loading through the dialect catalog
reader because MySQL's JDBC catalog name differs from INFORMATION_SCHEMA's
catalog name.

MariaDB coverage uses MariaDB 11.8 with Connector/J 3.5 and verifies the same
generated-key alignment, AUTO_INCREMENT signature, cursor, and transaction
boundaries as the MySQL coverage.

SQL Server uses the image documented by Testcontainers:
`mcr.microsoft.com/mssql/server:2022-CU20-ubuntu-22.04`. The container EULA is
accepted explicitly in the test code.

## YugabyteDB YSQL compatibility

Run both fixed baselines with:

```shell
./gradlew :sqlapp-core-dialect-test:yugabyteCompatibilityTest
```

| Task | Disposable image | Expected PostgreSQL engine major |
|---|---|---|
| `yugabyte11CompatibilityTest` | `yugabytedb/yugabyte:2024.2.11.0-b36` | 11 |
| `yugabyte15CompatibilityTest` | `yugabytedb/yugabyte:2026.1.2.0-b137` | 15 |

These opt-in tasks are separate from default unit tests. They assert the actual
JDBC engine major and use fresh single-node containers with reuse disabled.
They create tables, checkpoint/lease state and local test roles in the owned
container, drop their random schemas and stop the container after the suite.
No external JDBC environment variables or host data volumes are used. The
configured PostgreSQL JDBC driver is `42.7.11`.

Run one acceptance case on one fixed baseline:

```shell
./gradlew :sqlapp-core-dialect-test:yugabyte11CompatibilityTest --tests '*YugabyteMetadataReaderTest.roundTripsWholeSchemaAndDataThroughStandardCreateAndBulkPaths'
```

Substitute `yugabyte15CompatibilityTest` for the PostgreSQL 15 baseline. To
investigate another explicitly chosen image, use the general docker task:

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*YugabyteMetadataReaderTest' -PyugabyteTestImage=yugabytedb/yugabyte:2024.2.11.0-b36
```

The complete suite covers metadata/XML/DDL recreation, custom and array types,
constraints/indexes/comments, routine identity/recreation/differences/EXECUTE
privileges, views/triggers, COPY/UPSERT, transactions, generated parent/child
keys, checkpoint/resume, verification/repair and lease fencing. The whole-schema
acceptance test combines metadata and row XML, standard Schema CREATE,
parent-first COPY, UPSERT and actual dependency/constraint checks. Placement
coverage also recreates replica-placement Tablespaces, grouped Hash/Range keys,
table/index splits, independently placed UNIQUE indexes, self-referencing foreign
keys, colocated tables and explicit Colocation opt-out through XML.

The placement regression passed **64 cases per baseline** (128 real-engine
passes), plus 10 Yugabyte module passes and one optional external skip.
PostgreSQL, command and Gradle plugin checks retained 880 passes through
up-to-date tasks; Yugabyte assembly succeeded. See the
[placement command and evidence](../docs/compatibility-history.md#ysql-placement-metadata-and-create-ddl),
[current support and version boundaries](../sqlapp-core-yugabyte/README.md),
and the preceding [broader regression](../docs/compatibility-history.md#whole-schema-and-data-acceptance-on-ysql).

The matrix qualifies these single-node builds and scenarios. It does not
establish historical PostgreSQL, arbitrary YugabyteDB releases, multi-node
failover, performance, automatic topology translation, automatic ACL/owner replay
or transactional-DDL compatibility. Deferred PRIMARY KEY/UNIQUE tests assert
unsupported SQLSTATE 0A000; deferred foreign keys are covered. The optional
external test in `sqlapp-core-yugabyte` is separate and must only run against an
explicitly authorized disposable target.

## CockroachDB compatibility matrix

```shell
./gradlew :sqlapp-core-dialect-test:cockroachCompatibilityTest
./gradlew :sqlapp-core-dialect-test:cockroach24CompatibilityTest
./gradlew :sqlapp-core-dialect-test:cockroach25CompatibilityTest
```

The tasks use owned disposable single-node containers for
`cockroachdb/cockroach:v24.3.0` and `cockroachdb/cockroach:v25.4.0`.
Each baseline passes 31 cases: product resolution, Schema/XML/DDL recreation,
constraints, STORING/predicate indexes, sharded keys, families, hidden/generated
columns, enums and quoted identifiers, overloaded SQL/PLpgSQL functions, typed
COPY/UPSERT, caller rollback and atomic failure, serialization SQLSTATE,
checkpoint/resume and sustained chunked loads. Twelve module tests cover
resolution, SQL generation, provider selection and one-attempt retry propagation.
See the [scope and limits](../sqlapp-core-cockroach/README.md).
External databases and distributed performance are outside this matrix.

The ALTER/DROP expansion also covers column/table renames with retained values,
type/default/nullability changes, constraint/index changes, comments and comment
clearing, exact function overload replacement/drop, enum additions/rename,
sequence configuration without restart, view replacement with dependents, and
whole-Schema addition/dependency-ordered deletion followed by metadata checks.
The PostgreSQL comment regression checks that comment-only changes neither
recreate objects nor mistake property values for their owners.

Cockroach enum-array coverage includes quoted and built-in-colliding type
names, references outside search_path, Schema XML, definition-backed and
modeled table CREATE, COPY, UPSERT updates, empty/NULL arrays and elements,
and rollback after invalid enum values.

Cockroach placement coverage uses the same owned single-node images with
`region=sqlapp-region,zone=sqlapp-zone`. It verifies Catalog region/survival
specifics, GLOBAL / REGIONAL BY TABLE / REGIONAL BY ROW (including a quoted
custom region column), XML and Catalog/Table DDL recreation, specificity
override and ordinary database behavior. Additional regions, secondary-region
execution and regional survival require separate multi-region
qualification; generation tests cover their SQL and validation.

## Aurora PostgreSQL: upstream compatibility and optional external tests

```shell
./gradlew :sqlapp-core-dialect-test:auroraPostgresCompatibilityTest
```

This runs the Aurora dialect against disposable upstream PostgreSQL 14.22,
15.17, 16.13 and 17.9 containers. These are **not Aurora images** and do not
establish Aurora service compatibility. Individual tasks are named
`auroraPostgres14CompatibilityTest` through `auroraPostgres17CompatibilityTest`.

`auroraExternalTest` is a separate opt-in task for an explicitly authorized,
disposable Aurora database. It is excluded from `dockerTest` and compatibility
aggregates. It requires target/credential environment variables plus
`SQLAPP_AURORA_ALLOW_DESTRUCTIVE_TESTS=true`, writes rows, and creates/drops
UUID schemas with CASCADE. See the [Aurora guide](../sqlapp-core-aurora-postgres/README.md)
for connection requirements, cleanup and unverified behavior. No external
Aurora test was run as part of adding this module.

## AlloyDB Omni and managed-service qualification

```shell
./gradlew :sqlapp-core-dialect-test:alloydbCompatibilityTest
```

The aggregate runs official `google/alloydbomni:15.17.0`, `16.8.0`, `17.9.0`
images and an ordinary PostgreSQL 17.9 control. Individual tasks are
`alloydb15CompatibilityTest`, `alloydb16CompatibilityTest`,
`alloydb17CompatibilityTest` and `alloydbPostgresControlTest`.
These exercise local Omni engines; managed Google Cloud AlloyDB is not part
of this matrix. No columnar engine activation or cloud credentials are needed.

`alloydbExternalTest` is explicitly opt-in, excluded from `dockerTest` and all
compatibility aggregates, and was not executed. It requires an authorized
disposable writable target, credential environment variables and
`SQLAPP_ALLOYDB_ALLOW_DESTRUCTIVE_TESTS=true`. It creates/drops UUID schemas
with CASCADE and writes test rows/checkpoints. See the
[AlloyDB guide](../sqlapp-core-alloydb/README.md) for prerequisites and remaining
cloud qualification work.

## Aurora MySQL: upstream compatibility only

```shell
./gradlew :sqlapp-core-dialect-test:auroraMySqlCompatibilityTest
```

Runs `AuroraMySqlCompatibilityTest` separately on disposable local `mysql:8.0`
and `mysql:8.4` containers with local-infile enabled. Individual tasks are
`auroraMySql80CompatibilityTest` and `auroraMySql84CompatibilityTest`.
The Aurora dialect is selected explicitly for metadata/DDL and bulk execution;
ordinary connection-based detection must still resolve MySQL and preserve the
caller's transaction. Coverage includes type metadata and DDL round trips,
table/view recreation, escaped text/Unicode/NULL/empty/binary bulk values,
and INSERT/UPSERT rollback, plus owned UPSERT commit visibility and autocommit
restoration. Executed on 2026-11-03: MySQL 8.0.46 and 8.4.11 each passed six
tests with no failures/errors/skips. The tests do not contact or emulate Aurora.
See [scope and limitations](../sqlapp-core-aurora-mysql/README.md).

The PostgreSQL source-conversion case is opt-in and starts a separate disposable
`postgres:17.9` container with test-only credentials and its own random database.
After authorizing that target and its cleanup, add `-PclickhousePostgresSource=true`
to either ClickHouse compatibility task. The default is false: no PostgreSQL
server is started. Other conversion tests use embedded HSQLDB/SQLite and the
owned ClickHouse containers.

## YugabyteDB and CockroachDB Transform

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*YugabyteTransformIntegrationTest' --tests '*Cockroach*TransformIntegrationTest'
```

Uses disposable YSQL 2026.1.2.0 (PG15, transactional DDL explicitly enabled) and
CockroachDB 24.3/25.4 single-node containers. Shared assertions cover all three
materializations, inferred/declared contracts, lineage, identity preservation,
constraint failures, competing runs and whole-run commit/rollback. Product tests
cover transaction-local CockroachDB settings. No existing database is used.
See the [YSQL guide](../sqlapp-core-yugabyte/README.md#sqlapp-transform) and
[CockroachDB guide](../sqlapp-core-cockroach/README.md#sqlapp-transform) for
capability requirements and distributed transaction limitations.

Verified on 2026-12-12: 82 native Transform tests passed, with zero failures or
skips: YSQL 2026.1.2.0 (11), CockroachDB 24.3 (14), CockroachDB 25.4 (14),
PostgreSQL 17 (12), Aurora PostgreSQL 17 upstream compatibility (15) and AlloyDB
Omni 17 (16). Related unit/embedded tests passed 822 cases; 28 existing opt-in or
disabled cases were skipped. The new adapters were exercised with AUTO defaults,
explicit TRUNCATE rejection, and default resolution recorded as DELETE.

Additional regression task selections used with the repository Gradle wrapper:

```shell
./gradlew :sqlapp-core:test --tests '*MigrationModel*Test' :sqlapp-command:test --tests '*migration.model.*Test' --tests '*RunMigrationPipeline*Test' :sqlapp-gradle-plugin:test --tests '*MigrationModelReplacementTaskTest'
./gradlew :sqlapp-core-postgres:test :sqlapp-core-yugabyte:test :sqlapp-core-cockroach:test :sqlapp-core-h2:test --tests '*MigrationModel*Test' :sqlapp-core-mysql:test --tests '*MySqlMigrationModelExecutorTest'
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*YugabyteTransformIntegrationTest' --tests '*Cockroach*TransformIntegrationTest' --tests 'com.sqlapp.data.db.dialect.test.postgres.Postgres17TransformIntegrationTest' --tests '*AuroraPostgres17TransformIntegrationTest' --tests '*AlloyDB17TransformIntegrationTest'
```

Execution used task-local build directories and a task-local Gradle project cache
to avoid concurrent checkout builds. Earlier runs exposed VIEW comment syntax,
stage name reuse, ownership-store type and advisory-lock timeout differences;
these were corrected before the passing matrix. Every test database was a newly
created disposable local container. No cloud or pre-existing database was used.

Documentation follow-up (2026-12-12): the three pending translation issues
were resolved, and full Japanese README translations for YugabyteDB and
CockroachDB were added. Reviewed hashes were updated only for the affected
pages. The strict translation report now has zero missing guides and zero
stale/invalid translations; other optional module pages remain English fallbacks.
All six site-script tests passed. The offline HSQLDB/DuckDB demos and the complete
Node.js 22 site build passed, including 55,314 local HTML/SVG asset and page
references. The existing large-bundle warning remains informational. Only the
ignored build/docs demo outputs and site/.generated staging/build artifacts were
generated; nothing was published. The standalone Gradle example build was not run.
This follow-up changes documentation only, with no Java/API or external database
changes.
