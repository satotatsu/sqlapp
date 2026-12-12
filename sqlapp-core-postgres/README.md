# PostgreSQL dialect

## Explicit maintenance, validation and stream transfer

The shared `SqlType` now includes `CHECKPOINT`, `VALIDATE_CONSTRAINT`,
`COPY_FROM` and `COPY_TO`. Existing enum constants retain their ordinal positions;
no Schema XML format changes. Use `createSqlRequired` to fail clearly for an
unsupported target/version rather than accepting the historical empty result.
Existing `createSql` behavior remains unchanged.

```java
var registry = dialect.createSqlFactoryRegistry();
var checkpoint = registry.createSqlRequired(SqlType.CHECKPOINT);
var validation = registry.createSqlRequired(checkConstraint, SqlType.VALIDATE_CONSTRAINT);
var inputSql = registry.createSqlRequired(table, SqlType.COPY_FROM);

// The Reader/Writer and Connection stay under the caller's ownership.
var result = dialect.getCopyExecutor().copyFrom(connection, table, reader);
long rows = result.rowCount();
var notices = result.warnings();
dialect.getCopyExecutor().copyTo(connection, table, writer);
```

PostgreSQL CHECKPOINT is server-wide, not scoped to a Catalog or Table.
It generates only `CHECKPOINT`; execution requires the server's checkpoint
privilege and is always explicit. SQL generation never commits a transaction.

Constraint validation is registered for foreign keys on PostgreSQL 9.1+,
CHECK constraints on 9.2+, and named NOT NULL constraints on 18+.
The constraint must belong to a named Schema table. Validation does not recreate
the constraint, enable enforcement, or change the in-memory validation state.
Database errors, including rows violating the constraint, propagate to callers.

The COPY factories generate text-format `STDIN`/`STDOUT` operations using the
modeled non-generated columns in order. A table without modeled columns uses
the server's implicit column list. Partitioned COPY TO requires PostgreSQL 19+.
Stream operations must be executed through `getCopyExecutor()` (or pgjdbc's
native COPY API), not as a regular JDBC update/query.

Advanced options compose the existing builders with the same executor:

```java
var sql = new PostgresCopyFromBuilder(dialect, "public", "events")
    .format("csv").header(2).onError("set_null").build();
var operation = new SqlOperation(sql, SqlType.COPY_FROM);
var result = dialect.getCopyExecutor().copyFrom(connection, operation, reader);
```

The executor accepts one correctly directed stream COPY statement, returns
the server's row count and newly issued warnings, and leaves existing warnings
on the connection. The count is not proof that no rows were changed or ignored:
inspect warnings when using permissive error options. SQL and I/O failures
propagate. Streams/connections are never closed and transactions are never
committed or rolled back by this API. A caller-owned transaction is required
when the caller needs rollback after a transfer failure. Other dialects without
a native stream implementation throw `UnsupportedOperationException`.
The Reader/Writer API rejects binary format; use pgjdbc's byte-stream API for
binary COPY instead of routing binary data through character conversion.

EXPLAIN remains on dialect builders; follow-up notes are in the root `memo.txt`.

## PostgreSQL 19

PostgreSQL 19 resolves to `Postgres190` (`DialectHolder.postgreSQL190`).
It inherits PostgreSQL 18 metadata and SQL factories, with version checks for
the additions below. PostgreSQL 18 and earlier keep their existing resolution.
No shared Schema XML format or dependency versions change.

* `oid8` maps to `DataType.UBIGINT` / `BigInteger`, retaining the full range
  `0` through `18446744073709551615`. Its converter and typed JDBC handler
  reject fractional and out-of-range input. Native SQL parameters use the
  PostgreSQL type instead of a signed JDBC `long`.
* `regdatabase` maps to `VARCHAR` with native `dataTypeName="regdatabase"`;
  DDL retains the native type, and column-aware JDBC binding sends a typed
  parameter. Ordinary VARCHAR columns retain their previous behavior.
  Both new native types support array declarations and column-aware array
  binding/readback. For typed binding, pass the resolved Schema `Column` to
  `JdbcParameterBinder.bindColumn`.
* Publication definitions retain `ALL SEQUENCES` and `ALL TABLES EXCEPT`.
  Subscription definitions retain foreign `SERVER` references,
  `retain_dead_tuples`, `max_retention_duration`, and `wal_receiver_timeout`.
  Metadata is fetched for the object set, without additional per-object queries.
  Connection strings remain external placeholders. Recreated subscriptions
  remain disconnected and disabled, with slot creation and initial copying
  disabled, as in earlier versions.

The existing SQL builders expose the additional options:

```java
Dialect pg19 = DialectHolder.postgreSQL190;

String input = new PostgresCopyFromBuilder(pg19, "public", "events")
    .format("csv").header(2).onError("set_null").logVerbosity("verbose").build();
String output = new PostgresCopyToBuilder(pg19, "public", "events")
    .partitionedTable(true).format("json").forceArray(true).build();
String publication = new PostgresPublicationBuilder(pg19, "changes")
    .allTables().exceptTable("public", "private_events", true).allSequences().create();
String subscription = new PostgresSubscriptionBuilder(pg19, "changes_sub")
    .server("publisher_server").publication("changes")
    .maxRetentionDuration(1000).walReceiverTimeout("10s").buildCreate();
```

`COPY` still stops on conversion errors by default. `set_null` is explicit;
it replaces invalid fields and can therefore change imported values. Execute
the returned SQL with pgjdbc's `CopyManager` and inspect connection warnings
for the server's notices. `REJECT_LIMIT` applies only to `ignore`, not
`set_null`. JSON is output-only and cannot be combined with text/CSV options.

Publication differences can replace exclusion lists and switch between
all-table/all-sequence modes on PostgreSQL 19. Transitions between those modes
and individual-table/empty publications require an explicit migration, except
that an empty publication can be changed to an all-object mode. Subscription
differences use `ALTER ... SERVER` and `ALTER ... SET`; changing
`retain_dead_tuples` requires a disabled target subscription. Refreshing a
subscriber is never implicit: `PostgresSubscriptionBuilder.refreshSequences()`
generates the explicit sequence synchronization command. It contacts the
publisher when executed and does not change the subscribed sequence set.

Run unit coverage with `gradlew :sqlapp-core-postgres:test`. The opt-in
`gradlew :sqlapp-core-dialect-test:dockerTest --tests '*Postgres19RoundTripTest'`
uses a disposable `postgres:19.0` container with random credentials and a
loopback-only port. It checks native values, XML/DDL recreation, COPY and
replication definitions without contacting an external publisher.

References: [object identifiers](https://www.postgresql.org/docs/19/datatype-oid.html),
[COPY](https://www.postgresql.org/docs/19/sql-copy.html),
[publications](https://www.postgresql.org/docs/19/sql-createpublication.html),
[subscriptions](https://www.postgresql.org/docs/19/sql-createsubscription.html).

## Materialized view ownership

PostgreSQL 9.3+ reads `pg_matviews.matviewowner` into the shared
`Mview.ownerName` property. Schema XML writes an optional `ownerName`
attribute, and cloning and differences retain it.

CREATE generates the view followed by `ALTER MATERIALIZED VIEW … OWNER TO`
when an owner is specified. An ownership-only view diff generates the same
ALTER statement. The owner role must already exist. Removing the owner from
a diff requires an explicit replacement role.
For a modeled query, CREATE emits visible column names as an explicit column
list, preserving aliases through XML recreation. A full `definition` takes
precedence over the query and columns.
Materialized view comments are read into `remarks` with the same catalog
query and restored with `COMMENT ON MATERIALIZED VIEW` before ownership
is transferred.
Comment differences also generate `COMMENT ON MATERIALIZED VIEW`; a null
target comment generates `IS NULL`. When both the comment and owner change,
the comment is applied before transferring ownership.
CREATE also restores the modeled tablespace, indexes and column comments.
Index and column comments preserve literal quote characters. Column-comment
differences and index additions, removals and comment changes are supported
alongside view comments, tablespace changes and ownership changes.
`SET TABLESPACE` requires an explicit existing tablespace, and is applied
before ownership is transferred. Structural changes to existing indexes or
to view columns require an explicit migration.

The disposable `PostgresMviewRoundTripTest` covers PostgreSQL 9.3.25 and 18.4.
It recreates the view through XML, verifies comments and indexes, applies
differences and refreshes the result. It uses UUID schemas, a dedicated role,
random test credentials and a loopback-only published port.
HTML documentation displays the escaped owner name.
The standard registry also supports `SqlType.DROP` and `SqlType.REFRESH`
for materialized views on PostgreSQL 9.3+. DROP uses the default dependency
checks. REFRESH performs an ordinary refresh.
Schema differences place materialized view drops before source table drops
and create them after table prerequisites. Arbitrary dependencies among views
require explicit ordering.
See the PostgreSQL 9.3 references for
[catalog ownership](https://www.postgresql.org/docs/9.3/view-pg-matviews.html)
and [ownership changes](https://www.postgresql.org/docs/9.3/sql-altermaterializedview.html).

## Floating-point SQL generation

The canonical `DataType.DOUBLE` model emits `DOUBLE PRECISION`, including array
declarations. This applies to all PostgreSQL versions selected by the existing
resolver (legacy 8.x through 18); it does not introduce a version-specific catalog
query or change the resolver. Input type aliases `DOUBLE`, `DOUBLE PRECISION` and
`FLOAT8` remain recognized, including arrays.

This corrects invalid `DOUBLE DEFAULT ...` DDL when migrating Access or other
source products through the shared Schema. Source model identifiers, native type
names, defaults and primary keys are retained; the target dialect supplies the
executable type spelling. No shared core API or configuration format changes.

Regression tests cover scalar/array resolution and DDL across representative old
and current dialect versions. Live PostgreSQL execution requires separately
authorized database tests.

## Data type regression coverage

`PostgresDataTypeMatrixTest` checks built-in numeric, character, binary,
date/time, UUID, XML, network and geometric types through type resolution,
CREATE TABLE generation and resolution of the generated type. It includes
aliases, precision/scale and zero, one and two array dimensions across every
resolver branch from 8.x through 18. Character, numeric and interval boundary
tests provide additional coverage.

Type registration recognizes REAL, FLOAT (including the 24/25 precision
boundary), CHARACTER VARYING, TIME WITH TIME ZONE, TIMESTAMPTZ and explicit
WITHOUT TIME ZONE spellings. XML emits XML without a length modifier.
Shared type definitions now distinguish LINE from CIRCLE and classify MACADDR
as MACADDR rather than MCHAR. Existing stored models with the old incorrect
classification are not automatically rewritten; re-read their metadata.

From PostgreSQL 12, SMALLDATETIME emits TIMESTAMP(0) WITH TIME ZONE because
abstime was removed. PostgreSQL 11 and older retain the existing abstime output.
The resolver, metadata queries, public APIs and configuration formats are unchanged.

References: [PostgreSQL types](https://www.postgresql.org/docs/18/datatype.html),
[floating-point precision](https://www.postgresql.org/docs/18/datatype-numeric.html),
[date/time declarations](https://www.postgresql.org/docs/18/datatype-datetime.html),
[PostgreSQL 12 removals](https://www.postgresql.org/docs/release/12.0/).

COPY version checks use the inherited PostgreSQL version baseline for derived
products (Aurora PostgreSQL, AlloyDB, EDB, YugabyteDB and CockroachDB).
PostgreSQL 17/18/19 COPY options are rejected on earlier compatibility baselines,
even when the dialect belongs to another product family. This is a syntax
baseline check, not a guarantee that every managed service permits the operation.
