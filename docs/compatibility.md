# Compatibility and database verification matrix

This page separates three facts that are easy to confuse:

1. A dialect artifact exists for a database family.
2. The resolver contains version-specific implementations for that family.
3. A particular server version has real-engine integration-test coverage.

A version-specific class shows intentional compatibility behavior in the code;
it does not prove that every feature was executed against every server release
in that range. Conversely, a real-engine test covers the scenarios in that
test suite, not the database product's complete feature set.

This matrix was audited from the repository source and test configuration on
2026-09-19. The test images listed below were not rerun as part of this
documentation change. Rows for Db2 for i, Db2 for z/OS, Dr.Sum, HiRDB,
CockroachDB and AlloyDB were added on 2026-12-11 from their module READMEs;
no tests were rerun for that update.

## Java and Gradle

| Component | Current baseline | Compatibility statement |
|---|---|---|
| Published Java artifacts | Java 25 | Sources are compiled with a Java 25 toolchain. Consumers should use a Java 25 or later runtime compatible with the published bytecode. |
| Repository build | Gradle Wrapper 9.9.3 | This is the checked-in, supported build path for release verification. |
| Gradle plugin | Java 25; repository wrapper: Gradle 9.9.3 | A lower or upper Gradle compatibility range has not yet been established. Do not infer one from Gradle API compilation alone. |
| Companion example | Java 25; Gradle Wrapper 9.8.1 | `examples/gradle/` is an independent build with its own checked-in wrapper. |

Before publishing, the release build should run with the checked-in wrapper.
If compatibility with older Gradle releases is promised, add a TestKit matrix
and record the oldest and newest verified versions here.

## Coverage labels

| Label | Meaning |
|---|---|
| Real-engine | A repository integration suite is configured for, or the continuation record documents execution against, the named server or emulator version. |
| Module | Dialect unit/module tests and SQL or resolver tests exist, but this table does not identify a current real-server run. |
| Environment-dependent | Verification needs proprietary software, a cloud service, or another environment not supplied by the routine test suite. |

“Configured” is deliberately weaker than “passed for this release.” The
release checklist must record which integration suites were actually run.

## Database dialect matrix

| Database family | Artifact | Version-aware implementation in source | Current real-engine evidence | Current confidence boundary |
|---|---|---|---|---|
| ClickHouse | `sqlapp-core-clickhouse` | 24.8 LTS baseline; later versions resolve to it; older versions rejected | Opt-in `:sqlapp-core-dialect-test:clickhouseCompatibilityTest` on disposable 24.8.14.39 and 25.8.33.6 servers with JDBC 0.9.8: metadata/DDL, exact native transfer in both directions, VIEW/TABLE/INCREMENTAL model publication, initial-load/model/verified-publish pipeline and resume | Model publication requires Atomic databases and is independent per model; no run-wide rollback. LOAD supports empty-target initial copies and verified per-table TABLE_REPLACE. See [scope](../sqlapp-core-clickhouse/README.md). |
| IBM Db2 | `sqlapp-core-db2` | 9.5, 9.7, 9.8, 10.1, 10.5, 11.1, 11.5, 12.1.0, 12.1.2, 12.1.5 | Db2 Community 11.5.8.0 and 12.1.5.0 test images | Older resolver branches are retained but are not all represented by current container runs. |
| IBM Db2 for i (experimental) | `sqlapp-core-db2-i` | 7.4, 7.5 and 7.6 (7.4 without native BOOLEAN); other releases rejected | None; unit tests only | No real Db2 for i server has been used. See [scope and limits](../sqlapp-core-db2-i/README.md). |
| IBM Db2 for z/OS (experimental) | `sqlapp-core-db2-zos` | Db2 12 and 13; other releases rejected | None; unit tests only | No real Db2 for z/OS subsystem has been used. Function-level features still require that level on the subsystem. See [scope and limits](../sqlapp-core-db2-zos/README.md). |
| Databricks | `sqlapp-core-databricks` | Runtime 10.4, 11.3, 13.3 and 14.1 capability profiles; SQL Warehouse versions resolved separately | Opt-in `:sqlapp-core-databricks:integrationTest` against Free Edition SQL Warehouse 2026.46 with JDBC 3.3.3: metadata/XML/DDL recreation, SQL scalar/table functions, View/Function ALTER, typed transfer, CRUD, paging, constraints and bulk/table MERGE | Unity Catalog only; older Runtime boundaries use fixtures. No multi-statement transaction guarantee, automatic cross-catalog FK recreation or non-SQL routine support. See [scope](../sqlapp-core-databricks/README.md). |
| DuckDB | `sqlapp-core-duckdb` | 1.0 (resolution only), 1.1, 1.2, 1.4 (also 1.5 / 2.x) | `duckdbCompatibilityTest` (in-process, no container): metadata round trip with DuckDB JDBC 1.1.3, 1.2.2.0, 1.4.4.0, 1.5.6.0 and 2.0.0.1; 1.0.0 fails clearly as designed | Constraint metadata requires 1.1+; DuckDB does not keep constraint names, index order or named ENUM types. See [scope and limits](../sqlapp-core-duckdb/README.md). |
| Dr.Sum (experimental) | `sqlapp-core-drsum` | Dr.Sum Server 5.x, built from the 5.7 manuals | None; tests use an in-memory fake JDBC connection | Not run against a Dr.Sum server. Foreign keys, CHECK constraints and other unsupported features are rejected rather than approximated. See [scope and limits](../sqlapp-core-drsum/README.md). |
| Firebird | `sqlapp-core-firebird` | 2.0, 2.1, 2.5, 3.0, 5.0 | Firebird 3.0 and 5.0 test images | Firebird 2.x compatibility is code-level/module coverage in the current suite. |
| H2 | `sqlapp-core-h2` | Pre-2.x and 2.x split | Module-level H2 tests | The 1.x reader is preserved; current real-engine version evidence is not recorded here. |
| HSQLDB | `sqlapp-core-hsql` | 2.0.0, 2.1.0, 2.2.0, 2.3.0, 2.3.4, 2.4.0 | Module/in-process tests; JDBC dependency 2.7.4 | Version branches older than the current driver remain compatibility code. HSQLDB 1.x is not supported: the resolver rejects it with an explicit error. Transform VIEW/TABLE/INCREMENTAL requires 2.7+ and is verified in-process with 2.7.4; DDL is nontransactional and rows/lineage publish per model. See the [Transform guide](../sqlapp-core-hsql/README.md#sqlapp-transform). |
| HiRDB (experimental) | `sqlapp-core-hirdb` | HiRDB Version 10 only; Version 9 and later major versions are not selected | None; built from the Version 10 manuals without a server or JDBC driver | Supply the JDBC driver from a licensed HiRDB installation. See [scope and limits](../sqlapp-core-hirdb/README.md). |
| Informix | `sqlapp-core-informix` | Generic Informix resolver | Informix Developer Database 14.10.FC9W1DE image | Older server-version boundaries are not expressed as separate dialect classes. |
| Microsoft Access / MDB | `sqlapp-core-mdb` | Generic Access/MDB resolver through UCanAccess 5.4.0 | Access 2000/2010 database creation and metadata tests are documented | Japanese index collation in the supplied sample is read-only with the current Jackcess path. |
| MariaDB | `sqlapp-core-mariadb` | 10.0, 10.0.5, 10.2.0, 10.2.5, 10.2.7, 10.3.0, 10.5.0, 11.4.0, 11.5.0, 11.8.0, 12.1.0 | MariaDB 10.5, 11.4, and 11.8 test images | MariaDB inherits compatible MySQL behavior and overrides version-specific differences. |
| MySQL | `sqlapp-core-mysql` | 5.6.4, 5.6.5, 5.7, 8.0, 8.0.1, 8.4, 9.0 | MySQL 5.7, 8.0, and 8.4 test images | MySQL 9.0 is resolver/module coverage without a current listed container run. |
| Oracle Database | `sqlapp-core-oracle` | 10g, 11g, 11g R2, 12c, 18c, 19c, 21c, 23ai, 26ai | Oracle Database Free 23ai image; optional pinned 26ai image | Oracle 26ai reports product version `23.26.x`; older branches are not all container-tested. Dialect support does not imply that the current test JDBC driver is certified for every server version; verify the exact driver/JDK/database combination for legacy sources. |
| Apache Phoenix | `sqlapp-core-phoenix` | Generic resolver plus a 5.3.1 feature boundary | Module SQL, resolver, and sequence-block tests | Phoenix 5.3.1 multi-row UPSERT still requires verification against a real cluster. |
| YugabyteDB YSQL | `sqlapp-core-yugabyte` | PostgreSQL engine 11 and 15 baselines | Module tests and local containers 2024.2.11.0-b36 / 2026.1.2.0-b137 | Supported relational compatibility scope: schema recreation, COPY/upsert, checkpoint/resume and conflict handling verified on both baselines. Physical/distributed extensions and multi-node failover excluded; see [scope and limits](../sqlapp-core-yugabyte/README.md). |
| CockroachDB | `sqlapp-core-cockroach` | 24.3 baseline; later releases resolve to it; unrecognized versions fail | Single-node v24.3.0 and v25.4.0 containers, 31 real-engine tests per image | Later releases need separate qualification. See [verified scope and limits](../sqlapp-core-cockroach/README.md). |
| AlloyDB / AlloyDB Omni | `sqlapp-core-alloydb` | PostgreSQL engine 15, 16 and 17 | Official `google/alloydbomni` 15.17.0, 16.8.0 and 17.9.0 containers | Managed Google Cloud AlloyDB is unverified; engines 14 and earlier and 18 and later are outside the baseline. See [usage and verification scope](../sqlapp-core-alloydb/README.md). |
| EDB Postgres Advanced Server | `sqlapp-core-edb-oracle` | EPAS 14–18 | Module tests; upstream PostgreSQL 14–18 controls passed, no EPAS execution | Experimental PostgreSQL baseline for the Oracle-compatible product. EPAS and Oracle-specific objects unverified. See [scope](../sqlapp-core-edb-oracle/README.md). |
| Aurora PostgreSQL | `sqlapp-core-aurora-postgres` | PostgreSQL engine 14, 15, 16 and 17 | Upstream PostgreSQL compatibility matrix; no Aurora execution | Experimental; actual Aurora roles/extensions/service behavior remain unverified. See [scope and tests](../sqlapp-core-aurora-postgres/README.md). |
| Aurora MySQL | `sqlapp-core-aurora-mysql` | Aurora 3.x (MySQL 8.0) and 8.4 | Upstream MySQL 8.0.46 / 8.4.11 containers; no Aurora execution | Experimental; [scope and tests](../sqlapp-core-aurora-mysql/README.md). |
| PostgreSQL | `sqlapp-core-postgres` | Explicit branches from 8.2 through 18 | PostgreSQL 14 and 18.4 test images | Historical branches are preserved, but current containers do not rerun every major release. |
| SAP HANA | `sqlapp-core-saphana` | Platform and HANA Cloud split | SAP HANA Express 2.0 (`2.00.088`) image | HANA Cloud vector-index and fuzzy-search catalog behavior requires a HANA Cloud tenant. |
| Google Cloud Spanner | `sqlapp-core-spanner` | Generic Cloud Spanner resolver | Cloud Spanner emulator | Search/vector index, locality/storage, and some service-only metadata require a real service environment. |
| SQLite | `sqlapp-core-sqlite` | Generic SQLite resolver | File/in-process tests with Xerial SQLite JDBC | Behavior depends on the bundled/native SQLite version in the selected driver. Transform VIEW/TABLE/INCREMENTAL requires 3.37+ (STRICT ANY) and is verified with 3.53.1; DDL, rows and lineage roll back together. See the [Transform guide](../sqlapp-core-sqlite/README.md#sqlapp-transform). |
| Microsoft SQL Server | `sqlapp-core-sqlserver` | 2000, 2005, 2008/R2, 2012, 2014, 2016/SP1, 2017, 2019, 2022 | SQL Server 2017, 2019, 2022, and 2025 test images | SQL Server 2025 currently resolves through the latest compatible implemented dialect unless a newer boundary is added. Transform VIEW/TABLE/INCREMENTAL supports 2016+ with optional rowstore/columnstore; native Transform verification: 2022 CU20 (16.0.4205.1). See [SQL Server models](gradle-plugin/migration-models.md#sql-server-models). |
| Sybase ASE | `sqlapp-core-sybase` | Generic Sybase resolver | SAP ASE 16 image | Generated-key propagation for IDENTITY is intentionally rejected on the tested jTDS batch path. |
| Vertica | `sqlapp-core-vertica` | 7.2, 8.0, 9.0, 11.1.1, 12.0.4 | Vertica CE 25.1.0-0 image | Modern servers use the latest compatible dialect; projection, segmentation, KSAFE, flex-table, and external-table work remains deferred. |


## YSQL completion scope

The ordinary relational metadata/recreation and COPY/UPSERT migration scope is
implemented and verified on the two fixed YSQL 11/15 baselines. Use the
[consolidated YSQL guide](../sqlapp-core-yugabyte/README.md) for a minimal Java
entry point, a version-specific behavior table, transaction ownership and limits;
use the [integration guide](../sqlapp-core-dialect-test/README.md#yugabytedb-ysql-compatibility)
for reproducible engine-specific commands.

The latest full implementation run passed 2,738 ordinary tests (one optional
external YSQL skip), 62 cases on each YSQL baseline and Yugabyte assembly.
The [whole-schema acceptance record](compatibility-history.md#whole-schema-and-data-acceptance-on-ysql)
contains its exact command and checks. The sections below retain historical
batch evidence; their older counts do not replace this final scope.
The subsequent documentation consolidation passed the offline checker (654 local
links and 59 reachable pages), its four unit tests, and 11 additional local links
in the two module READMEs. The YSQL README Java example compiled with Java 21
against the existing core/PostgreSQL/Yugabyte classes. Unchanged database tests
were not repeated; no production or external database was accessed.

This completion claim excludes YCQL, arbitrary cyclic dependency reconstruction,
automatic owner/ACL replay, sequence live-position migration, multi-node failover and performance qualification. Placement metadata/CREATE
was added subsequently; see [its scope](compatibility-history.md#ysql-placement-metadata-and-create-ddl). Those
would require separately scoped work and evidence. It does not mean every
PostgreSQL feature or every YugabyteDB release is supported.

## JDBC versions in the current verification build

These are test or implementation dependencies in the current checkout. They
are not a declaration that applications must use exactly these versions.

| Database | JDBC dependency used by current build/test configuration |
|---|---|
| ClickHouse | `com.clickhouse:clickhouse-jdbc:0.9.8:all` for opt-in integration tests only; applications supply their driver |
| Databricks | `com.databricks:databricks-jdbc:3.3.3` for opt-in integration tests only; applications supply their driver |
| DuckDB | `org.duckdb:duckdb_jdbc:2.0.0.1` |
| Firebird | Jaybird `6.0.5` in dialect integration tests; dialect artifact currently uses `5.0.6.java11` |
| HSQLDB | `org.hsqldb:hsqldb:2.7.4` |
| Informix | `com.ibm.informix:jdbc:15.0.1.2` |
| Db2 | `com.ibm.db2:jcc:12.1.4.0` |
| MariaDB | `org.mariadb.jdbc:mariadb-java-client:3.5.9` |
| MySQL | `com.mysql:mysql-connector-j:9.7.0` |
| Oracle | `com.oracle.database.jdbc:ojdbc11:23.26.2.0.0` |
| Aurora PostgreSQL | `sqlapp-core-aurora-postgres` | PostgreSQL engine 14, 15, 16 and 17 | Upstream PostgreSQL compatibility matrix; no Aurora execution | Experimental; actual Aurora roles/extensions/service behavior remain unverified. See [scope and tests](../sqlapp-core-aurora-postgres/README.md). |
| Aurora MySQL | `sqlapp-core-aurora-mysql` | Aurora 3.x (MySQL 8.0) and 8.4 | Upstream MySQL 8.0.46 / 8.4.11 containers; no Aurora execution | Experimental; [scope and tests](../sqlapp-core-aurora-mysql/README.md). |
| PostgreSQL | `org.postgresql:postgresql:42.7.11` |
| SAP HANA | `com.sap.cloud.db.jdbc:ngdbc:2.29.7` |
| Cloud Spanner | `com.google.cloud:google-cloud-spanner-jdbc:2.41.0` |
| SQLite | `org.xerial:sqlite-jdbc:3.53.1.0` |
| SQL Server | Microsoft JDBC `13.4.0.jre11` in integration tests; dialect artifact currently uses `13.5.0.jre11-preview` |
| Sybase ASE | jTDS `1.3.1` in integration tests |
| Vertica | `com.vertica.jdbc:vertica-jdbc:25.3.0-0` |

Drivers absent from this table must be supplied from the database vendor or an
appropriate compatible distribution. See
[Published artifacts and dependency selection](artifacts.md) for dependency
scope guidance.

## Feature-specific compatibility

The database matrix does not mean that every sqlapp feature has the same
coverage. Consult these focused references before using advanced operations:

- [Bulk insert and migration provider matrix](data/bulk-insert.md)
- [Dialect enhancement verification and limitations](development/dialect-enhancement-continuation.md)
- [Schema viewpoints](schema/viewpoints.md)
- [Gradle plugin task guide](gradle-plugin/README.md)

Generated-key handling, set-based migration, metadata catalogs, temporary
tables, UPSERT syntax, and lease storage each have narrower compatibility
boundaries than basic dialect resolution.

## Release verification expectations

For each published release:

1. Run unit tests for every changed dialect module.
2. Run the real-engine integration suites for changed databases when the
   required environment is available.
3. Record every tested server image and JDBC driver in the release notes.
4. Identify configured suites that were not run.
5. Do not broaden a supported-version claim solely because a newer server
   falls back to the latest known dialect.

Production users should validate metadata export and generated DDL against a
non-production instance matching the exact server and JDBC driver versions
used in production.

## Symfoware transition

The legacy `sqlapp-core-symfoware` artifact and public Java packages have been
removed. Native-interface databases are no longer supported. This is a breaking
change for consumers of the old artifact or classes.

Symfoware Server (Postgres) uses `sqlapp-core-postgres` through a compatible JDBC
connection reporting `PostgreSQL` and the actual PostgreSQL engine major/minor
version in `DatabaseMetaData`. It reuses PostgreSQL resolution, metadata readers
and SQL factories. Do not substitute the Symfoware product release (V12.x, etc.)
for the PostgreSQL engine version. Bare `Symfoware` is not a PostgreSQL alias,
because it cannot safely distinguish Native and Postgres interfaces.

Vendor driver identification, extensions, permissions, schema recreatability and
migration operations remain unverified against Symfoware. No real Symfoware
server was used for this transition. Verify the target server/driver combination
before use; PostgreSQL unit tests do not establish vendor compatibility.

## Removed Derby dialect

`sqlapp-core-derby`, including its public Java packages, is no longer built or
published. This is a breaking change for applications using that artifact or
its classes. Derby is no longer a supported source or target, including as a
migration source. Use an earlier sqlapp release if Derby is required.

HiRDB was removed in the same change and has since returned as the experimental
`sqlapp-core-hirdb` module for HiRDB Version 10 only. It has not been run
against a HiRDB server; see the matrix above and the
[HiRDB dialect](../sqlapp-core-hirdb/README.md) page.

The general resolver fallback for unknown products is unchanged. Receiving a
generic dialect does not establish support for a removed database. Do not use
that fallback to generate or execute database-specific migration SQL.

## Change history

Dated implementation and verification records are kept in [Compatibility and database verification history](compatibility-history.md).
Each entry describes the state when it was recorded; later entries can
supersede earlier ones.
