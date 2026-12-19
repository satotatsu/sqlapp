# sqlapp-jdbc specification

[Development index](README.md) · [Design principles](design-principles.md)

Status: stages 1 to 5 are implemented as an experimental client. Updated:
2026-12-19. The [user guide](../data/sqlapp-jdbc.md) describes the current
behavior; this page keeps the original proposal and its acceptance criteria, so
"proposed" below does not mean missing.

**Write SQL freely. Automate routine CRUD.**

Keep business-specific queries as ordinary SQL, while requesting routine INSERT,
UPDATE, DELETE and UPSERT through object operations. For applications that
currently handwrite these operations with Spring JDBC or MyBatis, sqlapp-jdbc
aims to remove repeated SQL, column-to-parameter wiring and composite-key WHERE
conditions. Register Schema and Java mappings once; reuse them for generated
operations instead of maintaining a separate statement for each routine write.

**A simple API with database-aware execution.** Dialect capabilities let shared
executors select supported batching, key retrieval and sequence strategies while
application code stays the same. This is a differentiation goal alongside CRUD
convenience: improve shared execution once, then make those improvements available
through the same client API. Existing strategies and new integration work are
separated in [Dialect-based performance optimization](#dialect-based-performance-optimization).

This specification turns the SQL-first persistence discussion into a reusable
runtime facade and a connected development workflow. Existing implementation
below means source code and tests were located, not that tests were executed for
this specification or that every database supports the capability. The proposed
API examples are illustrative and do not describe currently available classes.

## Purpose

| Application task | What becomes easier with sqlapp-jdbc |
|---|---|
| Business-specific searches and bulk SQL | Keep SQL and database-specific expressions directly readable; use comment conditions, parameter binding and DTO mapping through one client. |
| Routine object writes | Insert, update and delete generate SQL from Schema and Java mappings; merge performs UPSERT using the supported dialect strategy. Composite-key predicates and bind ordering are derived from the same metadata. |
| Repeated writes and parent/child inserts | Batch operations and insertTree delegate batching, dependency ordering and generated-key propagation to existing executors, reducing application-side JDBC orchestration. |

This is a proposed convenience layer for those workflows, not a claim that every
Spring JDBC or MyBatis application uses XML or lacks extension libraries. Explicit
mappings and operation support are still required; business-specific SQL and
update column selection remain under application control. Adding a mapped column
can change generated SQL without editing every routine statement, but applying
the corresponding database schema change is a separate reviewed workflow.

sqlapp-jdbc lets applications write ordinary SQL, map results to Java objects,
and explicitly request CRUD, batch and hierarchical writes. The same canonical
Schema model connects execution to DDL generation, migration, test data, HTML
documentation and ER diagrams. AI and humans write business logic and SQL;
shared deterministic components handle database mechanics.

The common case needs one client, SQL, parameters and a result class. Mapper
interfaces, annotation processing, a query DSL, persistence contexts, dirty
checking and lazy loading are not required. Advanced mappings and execution
controls are optional. The name is sqlapp-jdbc; promotional wording such as
“Kill MyBatis. Keep SQL.” does not define compatibility or feature requirements.

## Existing implementation and reuse boundary

| Capability | Existing evidence | What sqlapp-jdbc must add |
|---|---|---|
| Canonical metadata and XML | [Schema model](../schema/model.md), [Table](../../sqlapp-core/src/main/java/com/sqlapp/data/schemas/Table.java), [Row](../../sqlapp-core/src/main/java/com/sqlapp/data/schemas/Row.java) | Object bindings to the existing model; no parallel schema model |
| Comment SQL, conditions, loops and bindings | [SqlParser](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/SqlParser.java), [template guide](../data/jdbc-sql.md), [parser tests](../../sqlapp-core/src/test/java/com/sqlapp/jdbc/sql/SqlParserTest.java) | Concise text/resource entry points, validation and diagnostics; no second parser |
| SQL resources and includes | [SqlRegistry](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/SqlRegistry.java), [ClassPathSqlRegistry](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/ClassPathSqlRegistry.java), [FileSqlRegistry](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/FileSqlRegistry.java) | Explicit resource selection and client-scoped cache configuration |
| Query and statement execution | [JdbcQueryHandler](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/JdbcQueryHandler.java), [JdbcHandler](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/JdbcHandler.java) | Typed result mapping, cardinality contracts and resource ownership; new stream cursor lifecycle adapter, because existing callbacks close results before returning |
| Reusable queries and result counts | Existing template evaluation, bindings and scalar JDBC reads | New reusable query definition, count API and structural COUNT conversion with dialect hooks; explicit COUNT text/resource override. Reuse execution plumbing without assuming general COUNT conversion already exists. |
| Fixed and dynamic JDBC batches | [JdbcBatchUpdateHandler](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/JdbcBatchUpdateHandler.java), [batch guide](../data/jdbc-sql.md), [safety tests](../../sqlapp-core/src/test/java/com/sqlapp/jdbc/sql/JdbcBatchUpdateSafetyTest.java) | Object inputs and detailed results; retain fixed/dynamic evaluation rules |
| Dialect DML and DDL generation | [SqlFactoryRegistry](../../sqlapp-core/src/main/java/com/sqlapp/data/db/sql/SqlFactoryRegistry.java), [SqlType](../../sqlapp-core/src/main/java/com/sqlapp/data/db/sql/SqlType.java) | Mapping-driven operation selection; validate actual factory/version support |
| Hierarchical read/write, ordering and keys | [JdbcTreeDataSession](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/JdbcTreeDataSession.java), [tree guide](../data/jdbc-tree-data-session.md), [H2 tests](../../sqlapp-core-h2/src/test/java/com/sqlapp/data/db/dialect/h2/H2JdbcTreeDataSessionTest.java) | Java object-to-row adapter and returned object/key associations; no duplicate tree executor |
| Participation in caller transactions | [executeInTransaction tests](../../sqlapp-core/src/test/java/com/sqlapp/jdbc/sql/JdbcTreeDataSessionBorrowedTransactionTest.java), [transaction contract](../data/jdbc-tree-data-session.md#running-on-the-callers-transaction) | Client connection policy and Spring adapter; preserve pending transaction status |
| Value conversion and property access | [Converters](../../sqlapp-core/src/main/java/com/sqlapp/data/converter/Converters.java), [SimpleBeanWrapper](../../sqlapp-core/src/main/java/com/sqlapp/util/SimpleBeanWrapper.java) | ResultSet/constructor/property mapping contract; property access alone is not a complete record mapper |
| Metadata export and schema diff | [ExportSchemaXmlCommand](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/ExportSchemaXmlCommand.java), [GenerateDiffSqlCommand](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/GenerateDiffSqlCommand.java), [task guide](../gradle-plugin/schema-sql-and-html.md) | Java mapping-to-Schema generation, ownership scope and workflow wiring |
| Migration history and reviewed plans | [MigrationPlanCommand](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/migration/schema/MigrationPlanCommand.java), [versioned migration guide](../gradle-plugin/versioned-migrations.md) | Consume generated, reviewed artifacts through existing migration commands |
| Test data generation | [GenerateDataConfigAndInsertCommand](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/generator/GenerateDataConfigAndInsertCommand.java), [reproducibility guide](../data/generator-reproducibility.md) | Feed resolved Schema into existing tooling; business-valid fixtures still need rules |
| HTML and ER diagrams | [GenerateHtmlDocsCommand](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/html/GenerateHtmlDocsCommand.java), [HTML guide](../schema/html-documentation.md), [ELK renderer module](../../sqlapp-elk-svg/README.md) | Feed the same resolved Schema into existing commands/rendering |

Existing tree processing includes explicit update and delete operations as well
as inserts. It is not a ready-made arbitrary object graph mapper. Its current
model is one rooted table tree with one selected parent relationship per child
table. Generated keys and sequences use dialect-dependent strategies; JDBC
batching is not guaranteed for every key-generation combination.

## Dialect-based performance optimization

The facade composes existing Schema-based SQL factories and executors. Strategy
selection considers the resolved database product/version, driver capabilities,
operation, SQL shape, key requirements and configured batch size. Dialect support
is capability information, not proof of the fastest execution on every workload.
Do not duplicate strategy branches in sqlapp-jdbc or put vendor SQL in the facade.

### Existing optimization and new integration

| Optimization | Existing implementation and scope | New work for sqlapp-jdbc |
|---|---|---|
| Fixed-shape statement reuse and dynamic batching | [JdbcBatchUpdateHandler](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/JdbcBatchUpdateHandler.java) and [batch safety tests](../../sqlapp-core/src/test/java/com/sqlapp/jdbc/sql/JdbcBatchUpdateSafetyTest.java): fixed SQL reuses evaluated shape; explicitly dynamic batches flush on SQL changes without reordering inputs. This is shared execution, not itself a vendor-specific optimization. | Route Java object batches to the appropriate existing path; retain column selection, input order and error attribution. |
| Generated-key-aware insertion | [JdbcTreeDataSession](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/JdbcTreeDataSession.java) selects JDBC batching, dialect-specific batch key capture or multi-row INSERT with a returned result set when the capability and operation permit. [Dialect hooks](../../sqlapp-core/src/main/java/com/sqlapp/data/db/dialect/Dialect.java) declare support. | Connect single-object/batch/tree adapters to applicable shared execution; expose generated values and chosen strategy. A plain template batch handler does not automatically inherit the tree session's key strategy selection. |
| Sequence preallocation and multi-row insertion | The tree session uses [SequenceGenerator](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/SequenceGenerator.java) to obtain needed values together when the column/sequence association and dialect support it, then uses the multi-row insert path. [HSQLDB tests](../../sqlapp-core-hsql/src/test/java/com/sqlapp/data/db/dialect/hsql/HsqlJdbcTreeDataSessionTest.java) cover sequence behavior and its version boundary. | Preserve sequence metadata in Java bindings and reuse allocation/key propagation. Reject missing required metadata and unsupported combinations; do not assume every identity column permits preallocation. |
| Safe execution-size splitting | The tree session applies dialect limits for generated-key batch size and statement parameter count in the relevant insert paths; an unsupported key mapping or a row exceeding the parameter limit fails. | Carry mapped column counts and effective limits through each operation; test its actual executor path rather than claim all batch APIs already share those limits. Surface split reasons and resulting sizes. |
| Grouped tree execution | Existing tree processing groups child reads for root batches, orders writes by dependencies and propagates parent keys. [H2 tests](../../sqlapp-core-h2/src/test/java/com/sqlapp/data/db/dialect/h2/H2JdbcTreeDataSessionTest.java) assert batch key propagation and prepared-statement reuse. | Adapt declared object trees without per-parent child queries or a second executor; preserve the existing rooted-tree restrictions and transaction contract. |

These are source/test references, not new benchmark results or test passes.
Existing native UPSERT SQL generation and fetch controls are also reused, but
neither SQL syntax support nor a fetch-size hint alone establishes a throughput
improvement. The streaming section identifies driver configuration still needed.

### Selection, diagnostics and acceptance

Use the existing supported strategy by default; batch size and explicit column/key
mapping remain optional user controls rather than mandatory planner configuration.
Do not add a universal cost-based optimizer or runtime benchmark/autotuning step
to the initial product. If a new shared capability is actually needed for the
object-batch path, add the smallest reusable hook/executor change in core with
vendor behavior in its dialect. Driver properties such as batch rewriting require
explicit integration and verification; do not assume the client enables them.
Native bulk-load protocols are not silently substituted for ordinary CRUD.

New execution diagnostics must expose the selected strategy, selection reason,
resolved dialect/version, effective batch/chunk size, applicable limits and any
documented reduced-batching path. Keep unavailable driver information explicit.
Report actual statement executions and known affected counts in results; preparation
can report only decisions known before execution. Preserve the existing detailed
tree result as underlying evidence; unified selection reasons/counters across all
new APIs are additional work, not an already implemented reporting feature.

Optimization must retain key/input correspondence, order guarantees, defaults/null
semantics, failure visibility and transaction boundaries. A dialect limit may
require smaller batches, including size one; report it. Never weaken atomicity,
guess generated keys, silently emulate UPSERT or change commits for performance.
User-written SQL is not automatically rewritten into a different business query.

Stages 2 and 3 must test selected strategies, statement reuse, sequence-query and
batch-execution counts, limit boundaries and generated-key mapping on representative
object batches/trees. Compare against expected structural counts before optional
timing benchmarks; record workload, schema/indexes, driver/server versions, batch
size and transaction conditions for any performance claim. External-engine runs
still require authorization. Throughput depends on those conditions: no promise
of universally fastest SQL or a fixed speedup is made.

## Modules and dependencies

| Module | Responsibility | Dependency rule |
|---|---|---|
| sqlapp-jdbc (new) | Client, Java mappings, result mapping, CRUD/batch/tree adapters and execution reports | Depends on sqlapp-core; no mandatory Spring, command or renderer dependency |
| sqlapp-jdbc-spring (new) | Spring-managed connection acquisition/release, transaction participation and exception translation | Depends on sqlapp-jdbc and Spring JDBC; does not fork SQL generation or execution semantics |
| sqlapp-jdbc-spring-boot-starter (new) | Optional client auto-configuration and mapping registration | Depends on Spring integration and the selected Boot auto-configuration facilities |
| sqlapp-command (existing) | Mapping-to-Schema command integration and artifact/file workflows | May depend on sqlapp-jdbc for mapping compilation; sqlapp-jdbc never depends on command |
| sqlapp-gradle-plugin (existing) | Exposes mapping inputs and invokes commands | No mapping, diff or execution algorithms in task classes |
| sqlapp-core and dialect modules (existing) | Shared schema, conversion, SQL templates, factories and executors | Shared fixes remain here; vendor behavior stays in its dialect |
| sqlapp-elk-svg (existing) | ER layout/rendering | Remains a documentation dependency, not a runtime client dependency |

The new core dependency reuses existing execution rather than copying it. The
optional dependency from command to sqlapp-jdbc permits build-time use of the same mapping
compiler. No new standalone template engine or mandatory mapper module is
needed initially. Select dialect modules explicitly, as today. Supported database
versions follow the [compatibility matrix](../compatibility.md); sqlapp-jdbc support
must additionally be verified per operation, driver and generated-key strategy.

## High-level API

All class and method names in this block are proposals. No implicit metadata
SELECT or DDL occurs at client creation. Object operations need registered Schema
and mappings; SQL queries to DTOs do not need a complete Schema snapshot. A live
metadata import is an explicit setup/build step.

```java
// Proposed API; not implemented.
var jdbc = SqlappJdbcClient.builder(dataSource).build();
var query = jdbc.sql("""
    SELECT employee_id, employee_name
    FROM employee
    WHERE 1 = 1
    /*if departmentId != null*/
      AND department_id = /*departmentId*/0
    /*end*/
    ORDER BY employee_id
    """)
    .param("departmentId", departmentId)
    .query(EmployeeSummary.class);
var employees = query.list();
long count = query.count();

// Proposed API; close even after findFirst(), limit() or a consumer exception.
try (var rows = jdbc.sqlResource("employee/search.sql")
        .param("departmentId", departmentId)
        .fetchSize(500)
        .query(EmployeeSummary.class)
        .stream()) {
    rows.forEach(this::process);
}

var mapped = SqlappJdbcClient.builder(dataSource)
    .schema(catalog)
    .register(Employee.class)
    .register(Order.class)
    .register(OrderDetail.class)
    .build();
var inserted = mapped.insert(employee);
var batch = mapped.batchInsert(employeesToInsert);
var upserted = mapped.merge(employee); // UPSERT
var upsertBatch = mapped.batchMerge(employeesToUpsert); // Batch UPSERT
var tree = mapped.insertTree(order);
var prepared = mapped.sqlResource("employee/search.sql")
    .param("departmentId", departmentId)
    .prepare();
```

The client is reusable across threads after configuration. Statement builders,
parameters, evaluated templates, results with open cursors and underlying mutable
handlers are execution-local and must not be shared concurrently. Mapping/cache
keys include Java type, Schema identity/fingerprint, dialect/version and options.
Cache only reusable metadata/templates, never request values or live statements.

## SQL and result mapping contract

1. Retain existing comment syntax. Do not add the discussion's percent-prefixed
   directives or named-colon binding as a second default syntax. Text blocks and
   explicitly selected SQL resources use the same parser and evaluator.
2. Scalar user values use JDBC binds. Identifier/SQL replacement is an explicit
   advanced operation for trusted structure; it is never inferred from a value.
   Existing expression/directive capabilities are not a sandbox for untrusted SQL.
3. Missing required parameters, malformed directives and unsupported mappings
   produce actionable errors with resource identity and source location where
   available. Verify existing parser behavior and add missing diagnostics in core
   rather than silently changing legacy evaluation through the facade.
4. Map column labels to record components or POJO properties by exact name first,
   then unambiguous snake_case-to-camelCase convention. Explicit mappings win.
   Duplicate labels or convention collisions fail; use SQL aliases to resolve them.
5. Construct records through their canonical constructor; support POJOs with a
   supported constructor/property path. Cache reflection metadata and offer a
   custom mapper escape hatch. Do not require compiler-generated metamodels.
6. Every target record component/mapped property must have a result column unless
   explicitly excluded by a custom mapping. Extra columns may be ignored. SQL NULL
   to a Java primitive fails rather than silently becoming zero or false. Reuse
   the agreed converter policy, including permitted numeric truncation; sqlapp-jdbc
   does not introduce a global stricter converter policy.
7. List returns an empty list for no rows. Optional permits zero or one row; single
   requires exactly one. Excess rows fail for both cardinality-limited forms.
   Lists close JDBC resources before returning. Streaming is an initial feature
   with the cursor lifetime and transaction contract below.
8. Preparation exposes evaluated SQL, ordered bind names/types and mapping
   diagnostics without executing SQL. Values are redacted by default. Preparation
   does not claim server syntax/type validation and does not consume input streams.
   Stream parameters require execution-time binding or an explicit reusable supplier.

## Reusable query definitions and counts

The query step freezes a reusable definition containing SQL/resource identity,
parameter bindings, result type, fetch options and optional explicit count SQL.
List, count and stream create fresh execution state on every call; none consumes
the definition, caches rows/counts or changes later calls. Count does not invoke
the DTO mapper or depend on fetching its projection. A list call never implicitly
executes count, and count never retrieves the full result or calls Stream.count.
Sequential reuse within one execution context is supported; concurrent use remains
outside the initial contract. Close an open stream before another call on the
same borrowed connection.

Snapshot parameter names and ordinary scalar values when the definition is built;
later changes to the builder or source parameter map do not alter it. Mutable
values/collections must be copied under the supported binding contract or supplied
as explicitly documented execution-time suppliers. A consumed InputStream/Reader
is not replayable: require a fresh supplier for repeated execution. Evaluate each
template once per terminal call using that call's local context. Supplier values,
volatile SQL functions and database contents may differ between calls. List and
count are separate statements; consistent results require an explicit transaction
and database isolation/snapshot semantics that provide the required consistency.
The facade does not change isolation or open a hidden transaction spanning calls.

### Count semantics and explicit SQL

Count returns a nonnegative Java long representing the number of rows in the
evaluated search result. DISTINCT counts distinct result rows; GROUP BY/HAVING
counts result groups; joins and UNION/UNION ALL retain their duplicate semantics.
An aggregate query returning one row has a count of one, even when its aggregate
value is zero. An empty search returns zero. Preserve explicit LIMIT, OFFSET, TOP
and FETCH clauses, including their binds: count describes the SQL as written,
not an inferred unpaged total. The initial API adds no separate implicit paging
layer. For an unpaged total, use an unpaged definition or explicit count SQL.

An optional explicit override returns a new definition and takes precedence over
automatic conversion. It is a complete count query, not an inner search to wrap:

```java
// Proposed API; the caller supplies count semantics explicitly.
var countedQuery = query.countSql("""
    SELECT COUNT(*)
    FROM employee
    WHERE 1 = 1
    /*if departmentId != null*/
      AND department_id = /*departmentId*/0
    /*end*/
    """);
var employees = countedQuery.list();
long count = countedQuery.count();

var resourceCountedQuery = query.countSqlResource("employee/search-count.sql");
long resourceCount = resourceCountedQuery.count();
```

Both overrides use the same registered template engine, resource registry and
frozen named bindings as the data query. Unused shared parameters are allowed;
missing parameters fail. Evaluate only the count template for an explicit count
call; do not execute/evaluate the data query as a preliminary step. List and stream
keep the original search SQL. The caller is responsible for filter/cardinality
equivalence, or for documenting an intentionally different unpaged count. The
library does not claim to prove arbitrary SQL equivalence.

Require exactly one row and one non-null integral count column within long range;
reject negative, fractional, overflow, zero-row or multi-row count results. Use
exact count validation without changing the general converter policy. Apply the
same connection ownership, exception translation and resource cleanup as other
non-streaming reads; no count result leaves JDBC resources open.

### Dialect-aware COUNT conversion

Automatic conversion is new development. Reuse existing template evaluation and
bind metadata, then structurally analyze the evaluated single read query. The
existing comment-template parser is not evidence of a complete SQL grammar or
an existing general COUNT rewriter. Put the smallest reusable structural converter
and its result/unsupported diagnostics in core; vendor syntax and version rules
belong in the owning dialect. sqlapp-jdbc orchestrates these components. No new
parser dependency is selected by this specification.

The baseline transformation wraps the search in a derived table and applies an
outer count. It preserves projection, DISTINCT, grouping, HAVING and set operations
instead of blindly replacing the select list with COUNT. Remove only an outer
ORDER BY proven irrelevant to cardinality; retain ordering needed by row limiting,
window expressions and ordered aggregates. Account for parentheses, comments,
quoted identifiers and dialect string literals; never strip clauses with regexes.
Remove only a recognized final statement terminator. Rebuild ordered bindings for
the transformed SQL, excluding removed order-only binds and retaining all others.

| Dialect family | Proposed conversion responsibility |
|---|---|
| PostgreSQL, MySQL, H2 and HSQLDB | Emit a supported derived-table alias and outer COUNT(*); preserve supported row limiting and set-operation boundaries. Qualify capability by product/version and SQL form, not product name alone. |
| Oracle | Emit a version-compatible inline-view wrapper, alias and numeric count result; preserve row-limiting/ROWNUM semantics. Use an explicit override when a structure cannot be preserved safely. |
| SQL Server | Use COUNT_BIG(*) for a long-sized count. Handle derived-table restrictions on ORDER BY; preserve TOP and OFFSET/FETCH-dependent ordering. Lift a supported CTE to a legal statement position rather than wrapping it blindly; otherwise require explicit SQL. See [COUNT_BIG](https://learn.microsoft.com/en-us/sql/t-sql/functions/count-big-transact-sql) and [ORDER BY restrictions](https://learn.microsoft.com/en-us/sql/t-sql/queries/select-order-by-clause-transact-sql?view=sql-server-ver17). |
| Other dialects | Add tested support for the wrapper/count type or return an unsupported-conversion diagnostic. The explicit count override remains available. |

Start with ordinary single SELECTs, removable outer ordering and structurally
supported DISTINCT, GROUP BY/HAVING and set-operation queries. CTEs, nested paging,
duplicate/unnamed derived columns, locking clauses, hints, output clauses and other
vendor syntax need explicit capability tests before automatic support. Preserve
cardinality or refuse conversion; never silently remove a limit, lock or hint.
Reject multi-statement and known side-effecting inputs rather than deriving a
count from them; arbitrary user-defined functions are not certified side-effect free.

On unsupported conversion, fail before executing count SQL with the query identity,
resolved dialect/version, unsupported structure and instructions for countSql or
countSqlResource. Never fall back to materializing rows, estimating counts or
retrying a failed server statement with a different semantic query. Server errors
from either converted or explicit SQL remain visible. Add prepareCount to the
query definition so callers can inspect converted/explicit SQL, ordered binds,
conversion strategy and diagnostics without running the query; values remain
redacted by default.

## Streaming reads

Stream returns a sequential, ordered Java Stream using the same DTO mapper as
list. Opening the stream acquires the connection, prepares and executes one
query; row advancement and mapping are lazy. Empty results produce an empty
stream. Do not build an intermediate list, count all rows first or repeatedly
issue pagination queries. Initial streaming is for single read queries, not DML
RETURNING, stored-procedure result sequences or implicit object-tree loading.

Use a forward-only, read-only ResultSet. The proposed fetchSize option defaults
to 500 for streaming and accepts positive row counts; it is a driver fetch hint,
not a limit, byte bound or commit interval. Negative driver sentinels belong to
an explicit vendor mode, not the ordinary fetchSize option. A stream does not
support parallel traversal, cross-thread use or cursor splitting. Client/mapper
buffers do not grow with total row count; driver buffers, large individual values,
server-side sorting/materialization and caller operations such as sorted or
collect can still consume significant memory.

### Database retrieval conditions

These are documented driver conditions, not recorded sqlapp-jdbc integration-test
passes. Apply settings before execution; diagnose missing known prerequisites
instead of silently choosing all-row buffering. Do not rewrite a shared DataSource
or JDBC URL. Driver/version-specific configuration stays in its owning dialect
or integration adapter and is exposed in the selected-strategy diagnostics.

| Database/driver | Required retrieval setup and limits |
|---|---|
| Oracle JDBC | Forward-only result plus positive fetch size uses cursor fetches. Avoid scrollable results, which cache rows on the client. See [Oracle Result Set](https://docs.oracle.com/en/database/oracle/oracle-database/26/jjdbc/resultset.html). |
| PostgreSQL pgJDBC | Disable auto-commit, use a forward-only ResultSet, a positive fetch size and one SQL statement. Keep the transaction open through consumption; default fetch size zero collects all rows. See [pgJDBC cursor fetching](https://jdbc.postgresql.org/documentation/query/). |
| Microsoft SQL Server JDBC | Use forward-only/read-only results and adaptive response buffering; full buffering is unsuitable. Adaptive buffering does not require a server cursor, and fetch size is not a universal packet/memory bound. Avoid another statement on the same connection while consuming, as remaining results can be buffered. Closing early may read and discard remaining packets and take time. See [adaptive buffering](https://learn.microsoft.com/en-us/sql/connect/jdbc/using-adaptive-buffering?view=sql-server-ver17). |
| MySQL Connector/J | Prefer cursor fetch with useCursorFetch=true and positive fetch size; the driver enables server-prepared statements for that mode. An explicit vendor alternative is forward-only/read-only with Integer.MIN_VALUE as the driver's fetch-size sentinel for row-by-row retrieval. In that alternative, finish or close the result before another query on the same connection. Default behavior buffers the full result. See [cursor properties](https://dev.mysql.com/doc/connector-j/en/connector-j-connp-props-performance-extensions.html) and [streaming implementation notes](https://dev.mysql.com/doc/connector-j/en/connector-j-reference-implementation-notes.html). |
| Other supported dialects/drivers | Reuse existing fetch controls where applicable, but record and test the actual retrieval mode before claiming bounded driver buffering. Java-level lazy mapping alone does not certify database streaming. |

MySQL is included in the initial streaming scope when its connection is correctly
configured. Validate known settings through supported driver facilities without
introducing metadata SELECTs per query. If required settings cannot be established,
fail with the needed configuration; do not silently fall back. Report an unverified
driver mode honestly rather than promising a universal memory bound.

### Close and transaction ownership

Always use try-with-resources. A terminal operation does not invoke Java Stream
close; findFirst, limit, a downstream exception or abandoning traversal does not
guarantee exhaustion. Explicit close is idempotent and attempts to release the
ResultSet, Statement, evaluated bind resources and the owned connection lease,
even if an earlier cleanup step fails. EOF and driver/mapping failure also release
cursor resources automatically; explicit close remains required for all paths.
Opening/prepare/execute failure releases partially acquired resources before
throwing. Preserve the primary failure and attach cleanup failures as suppressed;
surface close failures when no earlier failure exists. Wrap JDBC read failures in
the sqlapp-jdbc unchecked exception contract (Spring translation in its adapter),
retaining SQL cause and diagnostics. Close is not a promise of immediate server
cancellation and has no successful-business-processing implication.

| Entry path | Stream lifetime and transaction contract |
|---|---|
| Standalone DataSource client | Own a dedicated connection and read-query transaction with auto-commit disabled for the cursor lifetime. On EOF, close or read/mapping failure, close cursor resources, end this read-only scope with rollback and release the connection, restoring changed settings for pool reuse. Never commit application writes on stream close. This API is for reads; transactional side effects require an explicit caller transaction. |
| Explicit caller connection | Borrow the connection and existing transaction until the stream closes. Require auto-commit disabled when the selected driver mode needs it; fail before query execution if absent. Never commit, roll back, close the connection or change its transaction settings. Closing only releases stream resources; the caller determines transaction completion, including rollback after failure. |
| Spring-managed connection | Require an active transaction spanning stream creation, traversal and close. Participate in Spring connection acquisition/release without physical close of its transaction-bound connection and without internal commit/rollback or transaction-setting changes. Consume and close inside the transactional method; never return a live stream beyond its transaction boundary. A translated read failure must escape to the transaction boundary, or the caller must mark rollback-only if it is caught. |

Do not interleave another query/write on the stream's connection through the
initial API. Use a separate connection for independent work, or explicitly manage
a later driver-specific supported mode. Closing a borrowed stream does not commit
or roll back other work. Do not keep streams/cursors in client caches. Column LOB
streams must be consumed within their row/cursor lifetime; detached LOB lifetime
and reactive/nonblocking APIs are outside this initial contract.

## Java mappings and generated operations

Query DTOs need no persistence annotations. Persistence mappings resolve Java
properties to canonical tables/columns, through conventions with optional
annotations or a programmatic override. These are proposed contracts, not existing
annotations. For example, a table mapping, column override, key marker, generated
value marker and relationship declaration cover the initial needs. Annotation and
programmatic forms compile to one binding model and one validator.

Use the fully resolved catalog/schema/table identity. A short name is accepted
only if unique. Respect quoted names and dialect case rules. Existing Schema
primary/foreign keys are authoritative; redundant Java declarations must agree.
Composite keys are ordered column tuples from Schema, not concatenated strings
or a mandatory special key class. Query projections remain separate from complete
persistence mappings. Do not infer Java relationships merely from matching names.

Insert includes mapped insertable columns and excludes database-generated values
unless the caller explicitly requests their preservation and the selected dialect
supports it. A non-null generated property alone is not permission to override
database generation: reject it by default rather than silently discard or insert it.
An insert value omitted for
a database default differs from explicit SQL NULL; provide an optional column
selection/default marker rather than treating every null as omission. Update
writes selected non-key, writable columns, including explicit nulls, and matches
all primary-key columns. Delete matches all primary-key columns. Missing/null key
components or an empty generated predicate fail before DML. Primary-key mutation
is outside the initial convenience API. Raw SQL remains available for explicit
set-based updates/deletes.

Client update(entity) is an explicit full-state write of its selected mapped
columns, including nulls, not a patch inferred from non-null values. Reject known
partial projections or incomplete persistence mappings unless explicit update
columns cover only available values. Provide updateColumns(entity, propertyNames)
for partial changes, validating names through the binding and rejecting keys,
unknown properties and an empty selection before SQL. Query DTOs do not become
writable entities implicitly. An arbitrary detached POJO populated by copying a
DTO has no reliable loaded-column provenance: the library cannot infer omitted
versus deliberately null values. Such callers must use explicit columns or supply
complete state when invoking update(entity); document this full-state obligation
at that entry point rather than claiming automatic protection for unknown objects.

UPSERT is exposed as merge and batchMerge for single-object and batch operations.
Merge reuses the selected dialect factory and reports the
match key and strategy. Unsupported versions fail; no silent SELECT-then-INSERT
emulation or weaker concurrency guarantee. An explicitly configured non-primary
match key must resolve to a supported unique constraint. Optimistic locking is
deferred until version predicates, batch conflict reporting and dialect behavior
have a common tested contract; ordinary updates do not claim lost-update detection.

Every selected merge match-key component must be present and non-null, including
identity primary keys. A null identity key fails before DML; use insert for a new
identity-based entity, or explicitly select a complete non-null unique match key.
Do not allocate a key or switch to INSERT simply because merge received null.
Nullable unique constraints do not define null-safe matching automatically.
insert-if-absent is not an initial public API; existing factories/executors for it
are internal reuse candidates only and do not add implicit merge fallback.

Public merge/batchMerge use supported native MERGE/UPSERT factories and execution
paths (the applicable SqlType.MERGE family), never JdbcTreeDataSession's MERGE
mode. Its existing handleMerge performs UPDATE then INSERT for zero-count rows;
that behavior is not atomic native UPSERT and can race with concurrent inserts.
Neither SELECT-then-INSERT nor UPDATE-then-INSERT is an allowed hidden substitute.
Inspect each factory's actual SQL/transaction behavior rather than trusting its
name; refuse unsupported strategies and report remaining native concurrency
requirements. The initial entity session does not expose a merge mark or mode.

### Explicit generated-value insertion

Offer an optional operation/table-scoped preserve-generated-values setting for
inserting supplied identity values. Default stays database generation; explicit
preservation must also pass dialect/version, column and permission requirements.
Validate supplied values, split incompatible generated/explicit shapes, retain
explicit parent-key/FK correspondence and reject unsupported combinations before
DML. Do not automatically reseed sequences or change schema.

SQL Server already has [IDENTITY_ON](../../sqlapp-core-sqlserver/src/main/java/com/sqlapp/data/db/dialect/sqlserver/sql/SqlServerIdentityOnFactory.java)
and [IDENTITY_OFF](../../sqlapp-core-sqlserver/src/main/java/com/sqlapp/data/db/dialect/sqlserver/sql/SqlServerIdentityOffFactory.java)
SQL factories. Reusing them in the client requires new scoped lifecycle handling:
enable only for the target table on the execution connection, insert, then disable
in finally before another table or connection release. Only one table per SQL
Server session can have it enabled; see [IDENTITY_INSERT](https://learn.microsoft.com/en-us/sql/t-sql/statements/set-identity-insert-transact-sql?view=sql-server-ver17).
Borrowed connections need an explicitly declared clean initial session state;
reject unknown/conflicting ownership instead of overwriting caller settings.
Rollback alone does not establish that session settings were restored. Preserve
primary/suppressed failures; if cleanup fails, report uncertain session state and
invalidate an owned pooled connection through supported integration, or require
the owner of a borrowed connection to reconcile/discard it. Do not return a known
dirty connection as healthy. Other dialects need their own tested override rules.

### Generated-value results

Return generated values in the operation result, associated with input identity,
ordinal and resolved column identity. For mutable entities, automatically write
generated keys and propagated foreign keys to mapped writable properties. This
applies to insert, batchInsert, insertTree and the session API below, and to generated
values actually returned by a supported merge strategy. Do not promise generated
values for a merge strategy that cannot report them reliably. Validate writable
key destinations before SQL; write-back errors are execution failures, not warnings.
Records are not mutated or reflectively modified: obtain generated values from
the result using the original record identity. Results also retain generated values
for mutable entities. Rebuilt records are a possible later convenience, not required
for key propagation. Unknown/ambiguous driver key order must fail or use a documented
supported strategy before dependent children execute. Key availability is distinct
from transaction commit; see the timing contract below.

## Batching and hierarchical persistence

Fixed templates reuse the existing fixed-shape path. Dynamic templates explicitly
select per-row evaluation and flush when SQL shape changes or a size limit is
reached, retaining input order. Do not regroup nonconsecutive SQL shapes, silently
discard rows or replace batches with individual writes without reporting the
selected strategy. Batch size never implies a commit interval.

Tree insertion compiles a declared Java relationship tree to existing tables,
rows and the tree session. Require one selected parent relationship for each
child table; reject cycles, multiple candidate parents and unsupported repeated
table paths before DML. Explicit relationships disambiguate multiple foreign keys
and ordered composite key correspondence. Do not interpret a null or absent child
collection as a request to delete persisted children. Shared object instances or
duplicate explicit keys are rejected initially rather than inserted twice.

Propagate generated parent keys in execution-local rows and mapped mutable child
properties before child execution; preserve record inputs and return their key
associations. Inserts run parent
first; explicitly requested deletes use the existing child-first behavior.
The initial entity session also supports typed traversal and explicitly marked
updates/deletes below. Existing Row-based operations remain available through the
advanced path. Object tree merge, reconciliation, orphan removal and a convenience
API that deletes an entire supplied graph are deferred; explicit session deletes
do not imply arbitrary Hibernate-style graph persistence.

Root batch size bounds root buffering, not total descendant memory. Report this
limit and dialect/driver batch splits. Performance acceptance checks query counts,
statement reuse and batching on representative trees; no universal speedup or
“all generated keys are batched” claim is permitted.

### Incremental entity session API

In addition to insertTree for an existing graph, provide execute with an active
session for procedural construction. Both entry points compile to the same Row
bindings and JdbcTreeDataSession executor, with the same root batching, dependency
ordering, dialect strategies and transaction ownership. No new persistence context,
general dirty checking or implicit queries are introduced. The following is a
proposed API; required types and relationships must already be registered.

Existing execution assigns keys to Rows. Entity registration, root snapshots,
Row-to-entity write-back at key availability and identity-based result lookup are
new adapter work. If existing callbacks cannot expose the required timing, add a
minimal shared notification hook in core instead of duplicating key execution.

```java
// Proposed API; newEntity registers an insertion, not an immediate INSERT.
var result = mapped.execute(session -> {
    for (int i = 0; i < 10; i++) {
        Order order = session.newEntity(Order::new);
        order.setCustomerId(customerId);
        for (int j = 0; j < 10; j++) {
            OrderDetail detail = session.newEntity(order, OrderDetail::new);
            detail.setProductId(productId);
            detail.setQuantity(1);
        }
    }
});

// Proposed API; immutable input stays unchanged.
var recordResult = mapped.insert(orderRecord);
var generatedValues = recordResult.generatedValues(orderRecord);
```

The root overload calls the supplier once and registers the returned entity as a
new root. The parent overload registers a child against that exact session-owned
parent identity; it does not infer a parent from whichever object was created last.
Resolve the relationship through Schema and declared Java bindings. Reject a null
supplier result, reused entity identity, foreign-session parent, ambiguous foreign
key or invalid rooted-tree mapping before executing its SQL. Multiple eligible
relationships require explicit registration selecting one; no new mandatory
relationship identifier is added to the common overload.

The creation path registers insertions; selected rows use the explicit read/update/
delete contract below. Application code may fill the
current root and its descendants after newEntity returns. Starting the next root
seals the previous root: snapshot its mapped values, and disallow adding children
to it thereafter. Previously sealed entities must not be changed; later mutation
is not tracked or persisted. Normal callback completion seals the final root and
flushes remaining work. Buffering must not flush an unfinished current root merely
because newEntity returned. Integrate root sealing/snapshotting with existing batch
boundaries so the final root of each batch is fully populated before SQL executes.
Records can be supplied fully constructed via the same supplier overloads; pending
foreign keys live in execution-local rows and do not require modifying records.
The callback-scoped session cannot escape, run concurrently or execute reentrantly.

### Typed hierarchical traversal and explicit writes

#### Root cursor and same-connection execution

Typed traversal is not the public Stream API: the existing tree executor keeps
its root cursor open while it issues child SELECTs and writes on that same
transactional connection. Its forward-only/read-only cursor and positive root
fetch size alone do not prove that interleaving is safe or memory-bounded.
The limits are specific to a few products:

| Driver | Same-connection tree traversal | Rule |
|---|---|---|
| MySQL Connector/J | A MySQL connection cannot run another statement until an ordinary result is read completely. The driver therefore holds the full root result in memory by default; row-by-row retrieval (`Integer.MIN_VALUE`) fails on the first child read | Require `useCursorFetch=true`, which reads blocks from a server cursor. Otherwise fail with `UNSUPPORTED` before the root query runs. Row-by-row mode is never used |
| SQL Server | With a forward-only result, the driver reads all remaining root rows into memory before it executes the next statement | Read the root query alone through a static server cursor (`TYPE_SCROLL_INSENSITIVE`), selected by `Dialect.getTreeRootResultSetType()`. No setting is needed |
| MariaDB Connector/J | The driver loads all remaining root rows before it executes the next statement, and does not support `useCursorFetch` | Allowed; root memory is not bounded. The result diagnostics say so |
| Others | No known restriction, or not verified | Allowed; the profile is reported in the result diagnostics |

Only the root query keeps a cursor open. The rows of every lower level are read
completely for each root batch and their results are closed, so they need no server
cursor. The SQL Server cursor is static because updates made during the traversal
must not change which roots are returned: with the driver's
`TYPE_SS_SERVER_CURSOR_FORWARD_ONLY`, updating an ORDER BY column returned the same
rows again. A static cursor copies the root result to tempdb when it opens, and each
root batch costs one more round trip.

PostgreSQL fetches root rows in blocks because traversal always runs with
auto-commit disabled and a positive fetch size. Do not refuse a driver only because
it is unlisted. Do not secretly use a second connection, altered isolation or
periodic commits to bypass a limit. Chunked/keyset traversal would require a
separately specified query/consistency contract, not an automatic fallback.

Implementation status: typed traversal is available on every driver that
JdbcTreeDataSession supports, not only on the embedded H2 and HSQLDB first targeted
by stage 3. The [user guide](../data/sqlapp-jdbc.md#tree-session) lists the databases
it is tested with; H2 and HSQLDB run in the ordinary build and the others in opt-in
Docker tests. These tests do not certify every driver version or connection setting.

Expose typed select, next and getEntity operations over the registered Schema
tree, following JdbcTreeDataSession rather than reconstructing a graph with one
query per parent. The initial class-based API requires each selected Java type to
resolve to one table/path and one selected parent relation. Ambiguous/repeated
table paths remain unsupported. These are proposed methods, not existing APIs:

```java
// Proposed API; every write is explicitly marked.
var processing = mapped.execute(session -> {
    session.select(Order.class, """
        SELECT order_id, customer_id, status
        FROM orders
        WHERE status = /*status*/'READY'
        ORDER BY order_id
        """, Map.of("status", "READY"));
    session.select(OrderDetail.class);

    while (session.next(Order.class)) {
        Order order = session.getEntity(Order.class);
        boolean cancelled = shouldCancel(order);
        while (session.next(OrderDetail.class)) {
            OrderDetail detail = session.getEntity(OrderDetail.class);
            if (cancelled) {
                session.delete(detail);
            } else {
                detail.setQuantity(calculateQuantity(detail));
                session.update(detail);
            }
        }
        if (cancelled) {
            session.delete(order);
        } else {
            order.setStatus("DONE");
            session.update(order);
        }
    }
});
```

Select registers the requested reads explicitly. The root accepts comment SQL
and a parameter snapshot; the no-SQL form selects through the existing Schema
factory. A child no-SQL select loads rows restricted to the current root batch,
then associates them with parents using the original key tuples. A custom child
query must supply relationship columns and its own root-batch restriction, using
the existing child-query contract; it is not automatically repaired by the facade.
Register all participating selections before first traversal or creation; freeze
the tree configuration for that execution. Missing selection before next is an
actionable error. Select does not automatically request a count or a write.

Next advances only that type's cursor. A child cursor enumerates children of its
current parent; require an active parent before child traversal. Moving to another
parent discards unread descendant cursors and starts its children afresh, including
an empty child set. Unread rows are not implicitly updated/deleted. Group child
reads per root batch using the existing executor; no additional SELECT is issued
merely by getEntity or by visiting a child. Repeated getEntity calls for the current
row return the same object instance; before a successful next or after exhaustion,
getEntity fails rather than returning the previous entity. This identity is local
to the active traversal, not an application-wide persistence context/cache.

Selected rows start explicitly UNCHANGED, regardless of the underlying executor's
default table operation mode. Merely changing a mutable entity performs no write.
Update marks the associated row for UPDATE; it does not execute SQL immediately
or imply column-level dirty checking. Use mapped writable non-key columns, or
explicit configured column selection. A partial custom projection must contain
all columns required for its chosen write mapping, primary keys and relationship
keys; fail instead of overwriting unselected columns with null/default values.
Read-only projections can be traversed but cannot be marked for writes.

Delete marks that row only and captures its original resolved primary-key tuple.
Run marked child deletes before marked parent deletes using existing execution
ordering, irrespective of their marking order. No implicit child traversal,
cascade, collection-diff deletion or orphan removal is added. A non-cascading FK
can therefore reject parent deletion if the caller has not explicitly marked all
required children; preserve that SQL failure. Database-declared cascade behavior
remains database behavior and is not expanded into fictitious child row counts.

Update/delete accept only entities owned by this execution and still active on
the current root/parent path. Reject foreign-session, detached or sealed entities;
the separate client CRUD API remains available for detached objects. For selected
row writes, match using
the complete original primary key, reject missing/null keys and changes to keys
or parent relationship columns, and never generate an empty predicate. No implicit
optimistic locking or lost-update detection is introduced. Repeated update marking
is idempotent; delete supersedes a pending update, and an update after delete is
an error. Update of a newly registered insertion retains INSERT semantics; deletion
of an unexecuted new entity is initially rejected with guidance to omit its creation,
rather than issuing DELETE with an unassigned key.

Records use the same typed traversal and explicit delete. For immutable updates,
provide update(originalRecord, replacementRecord): require the same mapped type,
unchanged complete primary key and parent identity, and use replacement non-key
values for the original row slot. Both records remain unchanged. Repeated replacement
before sealing replaces that slot's pending values; results remain associated with
the original selected identity. A replacement is not a separately attached entity.

### Value capture and execution boundaries

| Boundary | Values and permitted operations |
|---|---|
| select/next/getEntity | Preserve original key/relationship values separately and materialize an entity for the current row. There is no write until update/delete or newEntity registration. |
| update(mutableEntity) | Mark UPDATE; final writable values are captured at sealing, so further edits before sealing are included. No property-by-property tracking occurs. |
| update(originalRecord, replacementRecord) | Record the immutable replacement for the same active row; capture its values when marked, with the original key used for matching. |
| delete(entity) | Mark DELETE using the original key; non-key edits do not become an UPDATE. Validate identity/key constraints before DML. |
| next of the same type, or advancement of an ancestor | Before moving, seal the entity being left and all active descendants. Snapshot marked mutable write values; leave unmarked rows unchanged. Already sealed entities cannot be marked or changed through the session. |
| Successful callback completion | Seal remaining active entities and new roots, then flush all pending operations. Early loop termination does not mark unread rows; already marked work still executes. |
| Batch execution | Bind sealed snapshots, not later mutable object state. Keys may be allocated/written back at this point; batch size changes execution timing, not which user edits are persisted. |

A parent remains editable while its children are traversed, allowing totals or
status to be updated after the child loop. Advancing to the next root seals that
parent and all its descendants. The creation-only root boundary described above
uses the same sealing rule. New children can be registered against an active
selected parent; do not mix new-root creation with an open root-selection cursor
in the initial API. No live cursor or entity slot is re-opened implicitly.
Mutation after sealing is not persisted and must not be relied on; key write-back
by the executor is the explicit exception. Callback/SQL/mapping failures follow
the existing owning/borrowed transaction contract and release resources; pending
unflushed edits are discarded on failure, not flushed during close.

### Generated-key availability and failure

| Moment | Key and object state |
|---|---|
| Immediately after newEntity | Registered for insertion; a database-generated key is not guaranteed. Explicitly supplied keys remain available. Use the parent association instead of reading an unassigned parent ID into the child. |
| Supported sequence allocation | A key may become available before INSERT; this does not mean the row exists or has committed. |
| Parent INSERT/key retrieval during batch execution | Assign the confirmed key to its Row and mutable parent, then propagate it to child Rows and writable mutable child foreign keys before child INSERT. Immutable parents/children retain original component values. |
| Successful execute return | All buffered insertions have executed; supported generated keys have been written to mutable entities and are available in the returned result for both entity kinds. A borrowed/Spring transaction is still pending; only an owning transaction's confirmed commit establishes durability. |

Do not guarantee that a key is available inside the callback before the executor
has allocated/retrieved it. Batch-boundary flushes may expose earlier keys, but
application correctness must not depend on batch size or driver timing. The initial
session API does not add an implicit per-entity flush just to make a getter work.

SQL, key correlation, conversion or setter failure marks execution failed; release
resources and follow the existing owning/borrowed rollback contract. A callback
must not turn a failed flush/write-back into success by catching its exception.
Already written Java fields and allocated sequence values are not rolled back or
restored automatically: an assigned key is not evidence of a persisted row after
failure or rollback. Reports retain known generated values and transaction outcome,
including pending or uncertain commit. Discard/reconcile affected mutable entities
before retry; do not automatically reinsert objects with stale generated keys.
Record inputs remain unchanged even on failure; their result/failure evidence
associates generated values with the original identity and execution status.

## Transactions, errors and observable results

| Entry path | Transaction owner | Required behavior |
|---|---|---|
| Client with DataSource, no external transaction | sqlapp-jdbc | Acquire a dedicated connection; run each write operation atomically with auto-commit disabled; commit on success, rollback on failure, release connection |
| Explicit caller connection | Caller | Require auto-commit disabled for writes; never commit, rollback, close or change transaction settings; caller must roll back on failure |
| Spring-managed operation | Spring | Use Spring connection lifecycle and existing tree transaction participation; no internal commits; require an active transaction for writes or report how to supply one |

For execute(session -> ...), one operation means the entire callback, including
root/child reads, every buffered write batch and final flush, on one connection
and one transaction. An owning DataSource execution commits once after all work
and cleanup needed for success; any failure rolls back its uncommitted work.
Borrowed/Spring executions participate in the caller's single transaction and
return pending evidence without commit/rollback. No nested per-batch or per-entity
transactions are introduced; batch size never changes that atomicity boundary.

Standalone tree work can use the existing transaction-owning entry point. Caller
and Spring trees must use the existing transaction-participating entry point.
Periodic commits/restarts/checkpoints are advanced job functionality, excluded
from the initial sqlapp-jdbc convenience API. Never activate them inside a borrowed
transaction. Spring exceptions must participate in its normal rollback rules and
retain the original SQL exception and detailed evidence.

Write results expose operation identity, input ordinals, table identity, selected
strategy, affected counts, generated values and transaction outcome. JDBC unknown
counts remain unknown; executed does not mean committed. Caller-managed results
stay pending when the method returns. Preserve existing tree execution reports
and suppressed failure evidence instead of replacing them with a success boolean.
When exact per-input attribution is unavailable, report the known batch/range and
uncertainty; do not invent row identities. Commit uncertainty remains explicit.
No automatic retry of non-idempotent work is enabled.

### Update/delete affected-count policy

Apply the same default to client update/delete, batches and marked session writes:
zero affected rows is a completed zero-count outcome, reported per input when
known, not an exception or an automatic INSERT. Do not label it definitely
"not found": a driver's changed-row versus matched-row semantics may make an
unchanged UPDATE report zero. Expose that known count interpretation in diagnostics
without changing connection properties. More than one affected row for a
primary-key-matched single-entity write is an unexpected-count failure; retain
the actual evidence and apply the owning/borrowed failure contract.

JDBC SUCCESS_NO_INFO means successful execution with unknown affected count, not
zero or one. Preserve unknown entry counts separately from exact totals; never
trigger an existence query or retry to manufacture exactness. EXECUTE_FAILED or
a batch exception is a failure, preserving partial counts and input uncertainty.
An optional expected-one policy requires exactly one known affected row: zero,
more than one or SUCCESS_NO_INFO fails the policy and invokes normal rollback
handling. It is an affected-count assertion, not optimistic locking, and depends
on the driver's documented count interpretation. The default remains reporting
zero/unknown so ordinary use needs no strict-count configuration.

## Schema development workflow

There are two explicit starting modes, both producing the same Schema model:

| Starting mode | Canonical inputs | Required addition |
|---|---|---|
| Existing database/Schema XML | Imported Schema plus Java runtime bindings | Validate bindings without turning a partial Java mapping into the desired database schema |
| Java declaration | Java schema declarations plus optional supplemental Schema XML | Compile an explicit managed scope to Schema, resolving SQL types and required DDL details |

A query DTO or ordinary runtime binding is not automatically a complete DDL
declaration. Java String/BigDecimal types alone cannot safely determine length,
precision, scale, defaults, identity strategy or vendor options. Require missing
DDL information with a targeted diagnostic; reuse Schema types and dialect
resolution rather than guessing. Initial Java declarations cover tables, columns,
primary/unique/foreign keys and indexes. Vendor objects, partitioning and triggers
remain expressible through supplemental Schema. Conflicting overlapping
declarations fail; supplementation fills omitted metadata, not silent overrides.

Schema comparison requires an explicit baseline and desired managed scope.
For a partial declaration, clone the baseline and overlay declared objects while
preserving unowned objects/columns/constraints. Ownership must persist separately
from the current Java class list, so class removal does not silently lose scope.
Removal requires an explicit drop declaration or an explicitly complete managed
scope. Rename detection follows the existing default of no inference and supports
existing explicit rename declarations. Removing a Java property alone never
authorizes dropping its database column.

The workflow is: resolve mappings/declarations, validate the candidate Schema,
generate Schema XML and diff/DDL artifacts, review diagnostics, then invoke the
existing versioned migration path explicitly. Never run startup ALTER. Retain
baseline/candidate/configuration fingerprints, resolved identities, dialect/version,
ownership scope and SQL in reproducible artifacts. Drift checking and reviewed-plan
execution reuse existing validators; new mapping/ownership metadata needs an
adapter and must not bypass them. No guarantee of transactional or lossless DDL is
added when the database or migration cannot provide it.

HTML, ER diagrams and test-data tooling consume the resolved Schema. Test data
must expose existing seed/time/rule inputs; constraints alone cannot encode
business-valid scenarios. Schema-to-Java source generation needs a separate
template/naming/overwrite contract and is deferred; metadata export is not
evidence that Java entity generation already exists.

## Delivery and acceptance

| Stage | Deliverable | Acceptance evidence required |
|---|---|---|
| 1 | SQL facade, reusable query definitions, list/count/stream reads, automatic/explicit COUNT SQL, preparation and resource lookup | Existing parser regressions; records/POJOs, aliases/collisions, nulls/conversions, cardinality and diagnostics; lazy advancement without full materialization; empty/EOF, short circuit, consumer/mapping/JDBC failures, repeated close and partial-open cleanup; standalone read-transaction and borrowed-connection ownership; driver prerequisites and selected mode; COUNT acceptance below |
| 2 | Schema-backed CRUD, UPSERT (merge/batchMerge), composite keys, batches and Spring integration | Generated SQL and H2/HSQLDB execution; UPSERT insert/update branches, composite primary and explicit unique match keys, and generated values; null/default distinction; fixed/dynamic shape; rollback and pending status; connection lifecycle; Spring stream consumption/close inside the active transaction, missing transaction errors and rollback rules; unsupported UPSERT versions/strategies fail without SELECT-then-INSERT fallback |
| 3 | Java insert-tree adapter, incremental execute/newEntity session, typed hierarchical select/next/getEntity and explicit update/delete | Parent/key propagation including composite keys; mutable key/FK write-back and immutable record result lookup; key timing before/after allocation, batch execution and execute return; root sealing and complete snapshots at batch boundaries; object identity association, bounded-root buffering, query/batch counts, rollback with assigned fields retained, setter failures and rejected graph/session cases; traversal/write acceptance below |
| 4 | Java schema declarations and development-tool integration | Explicit ownership/removal/rename cases, supplemental metadata conflicts, deterministic artifacts, existing migration validators, generated HTML/ER and reproducible fixture integration |
| 5 | Optional Boot starter and further adapters | Backoff with user-defined clients, multiple DataSources/ambiguous configuration, no startup DDL or network metadata discovery |

All stages have an implementation. For changes, start with changed test classes,
then affected modules and direct dependents using Java 25 and the Gradle Wrapper.
Existing evidence anchors include [SQL evaluation tests](../../sqlapp-core/src/test/java/com/sqlapp/jdbc/sql/JdbcSqlEvaluationOrderTest.java),
[borrowed transaction tests](../../sqlapp-core/src/test/java/com/sqlapp/jdbc/sql/JdbcTreeDataSessionBorrowedTransactionTest.java)
and [order processing example](../../sqlapp-core-h2/src/test/java/com/sqlapp/data/db/dialect/h2/examples/JdbcTreeDataSessionOrderExampleTest.java).
They are starting points, not substitutes for new sqlapp-jdbc-specific tests.
External database tests require an explicitly authorized target and credentials;
record product/version, driver and tested operations separately. Existing dialect
support does not automatically certify the new facade.

Stage 1 COUNT tests must cover list-count-list/count-first reuse without mutation,
parameter snapshots, null/non-null template branches and exact transformed bind
order; explicit text/resource precedence and missing parameters; zero rows,
DISTINCT, grouped results/HAVING, joins, UNION versus UNION ALL and scalar aggregates;
ordering, row limits and comments/literals containing SQL keywords; exact long
validation including counts above int range; unsupported structures and explicit
override recovery; and connection/resource cleanup without full-result reads.
Assert SQL Server COUNT_BIG and legal CTE/order handling, Oracle wrapper syntax,
and H2/HSQLDB execution. External-database equivalence tests remain authorized,
opt-in work; record unverified dialect/query forms separately.

Streaming acceptance additionally needs opt-in Oracle, PostgreSQL, SQL Server and
MySQL driver tests for the documented fetch/transaction modes, early close and
large-result retrieval without client-wide materialization. Test SQL Server early
close latency/draining and MySQL's configured cursor mode separately; do not infer
their behavior from H2/HSQLDB or mocked ResultSets. Record unexecuted engine tests
as pending evidence rather than removing streaming from the initial API scope.

Stage 2 tests must cover zero/one/unexpected counts and SUCCESS_NO_INFO under
both default and expected-one policies, mixed batch outcomes and rollback; null
merge keys and complete alternative unique keys; absence of tree-MERGE/non-native
fallback; partial projection rejection and explicit update columns; generated-value
preservation opt-in, permission/setup/cleanup failures and SQL Server table switching.
Verify execute callback-wide rollback across earlier flushed batches and borrowed
transaction ownership. Stage 3 additionally gates same-connection root/child/write
profiles, including rejection of MySQL Connector/J without `useCursorFetch=true`.

Stage 3 traversal tests must include multiple roots with empty/nonempty children,
partial child loops and parent advancement, repeated getEntity identity and invalid
cursor states, no per-parent SELECTs, unmarked mutable edits producing no writes,
update marking with later edits before sealing, ignored edits after sealing and
rejection of late marks. Verify original composite keys, key/FK mutation rejection,
partial-projection write rejection, immutable replacement updates, explicit child-first
deletes independent of mark order, missing-child FK failure, operation conflicts,
new child insertion under a selected parent and rollback after earlier executed
batches. Reuse the existing Row-based order-processing example as semantic evidence;
typed mapping, selection registration, operation marks and sealing bridges are new
adapter work. Add minimal core hooks only where existing boundaries cannot expose
the needed snapshots/notifications; do not duplicate the tree executor.

## Compatibility and decisions still to finalize

This proposal changes no current API, XML format, dependency or database. New
facades should preserve existing semantics by composition; required shared fixes
must update affected callers/tests and report incompatible changes under the
pre-1.0 policy. Do not rewrite Schema XML to carry application-only mappings.

Before implementation, finalize public type/package and annotation names, the
programmatic binding representation, Java schema ownership artifact format,
result/exception types and supported Spring/Boot version ranges. These are bounded
API choices; a new query DSL, state tracker or migration executor is not required.
Full SQL static validation, exhaustive dynamic-branch verification, arbitrary
object graphs, optimistic locking and reverse Java generation remain
explicit follow-up work rather than initial product promises.
