# sqlapp-jdbc SQL client

[Data processing](README.md) · [Specification](../development/sqlapp-jdbc-spec.md)

Status: experimental. All five stages of the [specification](../development/sqlapp-jdbc-spec.md#delivery-and-acceptance)
are implemented: SQL text and resources, typed reads, counts, streaming and
preparation, Schema-backed CRUD, native UPSERT, batches and Spring
integration, object-tree inserts and a tree session with typed traversal,
[Java schema declarations](../gradle-plugin/java-schema.md) and a
[Spring Boot starter](#spring-boot). Class and method names may change before 1.0.

`sqlapp-jdbc` runs ordinary SQL written in the existing
[comment-template syntax](jdbc-sql.md) and maps rows to records, classes with a
no-argument constructor or single-column scalar values. It depends only on
`sqlapp-core` and the dialect module of your database.

## Compared with MyBatis

`sqlapp-jdbc` is still experimental and pre-1.0, so it is not a drop-in
replacement for a mature mapper like MyBatis. Where it aims to feel simpler and
safer for SQL-first Java teams:

| Area | Typical MyBatis workflow | `sqlapp-jdbc` (experimental) |
|---|---|---|
| Dynamic SQL | XML mapper tags (`<if>`, `<where>`, `<foreach>`) or Java SQL builders that cannot be run directly in a SQL client | **2-way SQL comment templates** (`/*if ...*/`, `/*param*/0`) that stay directly executable in any SQL editor with their sample values |
| Count, streaming & dry-run | Separate `COUNT` query, custom `ResultHandler`, and external logging to inspect bound SQL | **`count()`, `stream()`, and `prepare()`** on the same `SqlQuery`, with driver-prerequisite checks before streaming |
| Mapping & boilerplate | Mapper interfaces plus XML `resultMap` or code generators for CRUD | Automatic mapping to Java `record`s and classes, validated at `build()` time for object writes |
| CRUD & native UPSERT | Hand-written `<insert>` / `<update>` / `<delete>` / vendor-specific `MERGE` SQL per table | **Schema-backed CRUD and native single-statement `merge()` / `batchMerge()`** (`MERGE`, `ON CONFLICT`, `ON DUPLICATE KEY UPDATE`) driven by the shared Schema model |
| Parent/child writes | Manual parent insert, key copy, and child loop (or N+1 child reads) | **`insertTree()` and `execute()` tree sessions** propagate generated parent keys automatically and traverse/update hierarchies in memory-bounded root batches |

What MyBatis offers that `sqlapp-jdbc` intentionally does not: mapper interface
proxies, second-level caching, and arbitrary multi-table join
`<association>` / `<collection>` `resultMap` nesting.

For diagrams and a detailed breakdown of JDBC batching, parent/child tree
inserts, XML vs text blocks, and runnable 2-way SQL, see
[Why sqlapp-jdbc instead of MyBatis](sqlapp-jdbc-vs-mybatis.md).

## Reading rows

```java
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
List<EmployeeSummary> employees = query.list();
long count = query.count();
```

Creating the client performs no SQL or metadata access. The dialect is resolved
from driver metadata on first use; set `Builder.dialect(...)` to skip that.
The client is thread-safe. `SqlStatement` builders are execution-local, and
`query(...)` freezes them into an immutable `SqlQuery`.

| Call | Result |
|---|---|
| `list()` | All rows; an empty list for no rows |
| `optional()` | Zero or one row; more rows fail with `IncorrectResultSizeException` |
| `single()` | Exactly one row |
| `stream()` | A lazily advancing stream that must be closed |
| `count()` | One count statement; see [Counts](#counts) |
| `prepare()` / `prepareCount()` | Evaluated SQL and ordered binds without executing SQL |

Each call evaluates the template once with the parameters frozen by `query(...)`.
List, count and stream are separate statements. Use an explicit transaction and
database isolation when their results must be consistent.

## Parameters

- Every referenced parameter must be supplied, including parameters used only in
  `/*if*/` conditions. `null` is a supplied value. Missing names fail with
  `SqlTemplateException#getMissingParameters()`; unused parameters are allowed.
- Lists, sets, maps and arrays are copied when the query is defined.
- `InputStream` and `Reader` values are rejected by `param`, because they can be
  read only once. Use `paramSupplier(name, supplier)` to create a fresh value for
  each call. A closeable value from a supplier is closed after the call, even
  when the template does not use it.
- Scalar values are JDBC binds. Identifier or SQL replacement keeps its existing
  template meaning and is only for trusted SQL structure.

## Result mapping

Column labels map to record components or properties in this order: explicit
`mapColumn(label, property)`, exact name, snake_case-to-camelCase
(`employee_id` to `employeeId`), then a unique case-insensitive match.

- Every record component and writable property needs a column. Use SQL aliases,
  `mapColumn` or, for class properties, `excludeProperty(name)`.
- Extra columns are ignored. Duplicate labels and two columns that map to one
  property fail; use aliases.
- SQL `NULL` for a primitive target fails. Values are converted with the shared
  [value converters](converters.md); `java.time` targets first use the driver's
  typed `getObject`.
- A scalar target such as `String.class` or `Long.class` requires exactly one
  column and accepts no `mapColumn` or `excludeProperty`. Supply a `RowMapper`
  for any other construction path.

## SQL resources

```java
var jdbc = SqlappJdbcClient.builder(dataSource).resourceRoot("sql").build();
var query = jdbc.sqlResource("employee/search.sql")
    .param("departmentId", departmentId)
    .query(EmployeeSummary.class);
```

The path is used exactly on the client's class loader below `resourceRoot`; no
extension or dialect variant is inferred. Parsed resources are cached per client
and dialect; disable with `cacheSqlResources(false)` during development. Use
`includeRegistry(...)` to resolve `include` directives.

## Counts

`count()` returns the number of rows of the evaluated search as a `long`.
DISTINCT, GROUP BY/HAVING, joins and UNION/UNION ALL keep their semantics, an
aggregate query returning one row counts as one, and explicit `LIMIT`, `OFFSET`,
`TOP` and `FETCH` clauses are preserved. The row mapper is not invoked and no
search rows are read.

Without an explicit count query the evaluated SQL is wrapped in a derived table
(`SELECT COUNT(*) FROM (...) sqlapp_count`). An outer `ORDER BY` without bind
parameters and without row limiting is removed; otherwise it is retained. The
bind list is unchanged.

| Dialect | Wrapper |
|---|---|
| PostgreSQL, MySQL, MariaDB, CockroachDB, YugabyteDB, H2, HSQLDB, SQLite, DuckDB, Firebird, Informix, SAP HANA | `COUNT(*)` with a derived-table alias |
| Oracle | `COUNT(*)` with an inline-view alias (no `AS`) |
| SQL Server | `COUNT_BIG(*)`; refuses retained `ORDER BY` without `TOP`/`OFFSET` and unnamed columns |
| Db2 | `COUNT_BIG(*)` with a derived-table alias |
| Others | Unsupported: use an explicit count query |

Execution is tested with H2, HSQLDB, SQLite, DuckDB, PostgreSQL 17, MySQL 8.4,
MariaDB 11.8, CockroachDB 25.4, YugabyteDB, Oracle 23ai, SQL Server 2022,
Db2 11.5, Firebird 5.0, Informix 14.10 and SAP HANA 2.0.

Automatic conversion is refused, before any SQL runs, for CTEs, multiple
statements, `SELECT ... INTO`, locking and `FOR` clauses, optimizer hints,
duplicate projection names and unbalanced SQL. `CountQueryException#getStructure()`
names the reason. Supply a complete count query instead; it takes precedence and
uses the same parameters, while `list()` and `stream()` keep the search SQL:

```java
var counted = query.countSql("""
    SELECT COUNT(*) FROM employee
    WHERE 1 = 1
    /*if departmentId != null*/
      AND department_id = /*departmentId*/0
    /*end*/
    """);
long total = counted.count();
long fromResource = query.countSqlResource("employee/search-count.sql").count();
```

The count result must be exactly one row with one non-null, integral and
non-negative value within `long` range; anything else fails.

## Streaming

```java
try (Stream<EmployeeSummary> rows = jdbc.sqlResource("employee/search.sql")
        .param("departmentId", departmentId)
        .fetchSize(500)
        .query(EmployeeSummary.class)
        .stream()) {
    rows.forEach(this::process);
}
```

- Always use try-with-resources. Terminal operations, `findFirst()`, `limit()` and
  exceptions do not close a Java stream. `close()` is idempotent; EOF and read or
  mapping failures also release resources.
- The result is forward-only and read-only. `fetchSize` defaults to 500 and is a
  driver hint, not a row limit. The stream is sequential and must be consumed
  on the thread that opened it.
- A data-source client holds a dedicated connection with auto-commit disabled
  for the stream lifetime, ends the read scope with rollback and restores
  auto-commit before releasing the connection. Nothing is committed.
- A borrowed connection (`SqlappJdbcClient.builder(connection)`) is never
  committed, rolled back, closed or changed. Run no other statement on it until
  the stream is closed.

Known driver prerequisites are checked before execution, without SQL. Use
`client.streamingProfile()` to see the selected mode.

| Driver | Mode and prerequisite |
|---|---|
| PostgreSQL pgJDBC | Cursor fetch; a borrowed connection must have auto-commit disabled |
| MySQL Connector/J | `useCursorFetch=true` is required, or select `StreamingMode.MYSQL_ROW_BY_ROW` |
| SQL Server | Adaptive response buffering; `responseBuffering=full` is refused |
| Oracle | Forward-only fetch |
| H2, HSQLDB, others | Lazy mapping; bounded driver buffering is not certified |

These modes follow driver documentation. Streamed results are tested with H2,
HSQLDB, PostgreSQL 17, MySQL 8.4 (cursor fetch), Oracle 23ai and SQL Server 2022;
the driver's memory use is not measured.

## Writing objects

Object writes need the Schema model of the tables and a registered mapping for
each Java type. The client never reads metadata or runs DDL on its own: load
the Schema explicitly, for example from Schema XML or an export, and pass it to
the builder. Mappings are compiled and validated by `build()`.

```java
var jdbc = SqlappJdbcClient.builder(dataSource)
    .schema(catalog)
    .register(Employee.class, OrderLine.class)
    .build();
```

A type maps to the table named by `@DbTable`, or by its simple name in
snake_case (`OrderLine` to `order_line`). Each field maps to the column of the
same name or its snake_case form; `@DbColumn("employee_name")` overrides it and
`@DbTransient` excludes it. Names match exactly first, then by a unique
case-insensitive match; an ambiguous or missing table or column fails at
`build()`. The Schema primary key is authoritative: `@DbId` is optional and
must name exactly its columns, and a mapping must cover every key column.
Identity columns are database-generated; `@DbGenerated` marks other generated
columns. `EntityMapping.of(Employee.class).table("staff").column("name",
"staff_name")` is the programmatic equivalent, and overrides annotations.

### Insert and generated values

```java
var employee = new Employee(null, "E1", "Alice");
WriteResult<Employee> result = jdbc.insert(employee);
Long id = employee.getId();
```

Generated properties must be null (use wrapper types). Their values are read
with JDBC generated keys, written back to mutable entities and kept in the
result. Records are never modified: read the values with
`result.generatedValuesOf(record)`. A supplied value for a generated property
is rejected unless `WriteOptions.defaults().preserveGeneratedValues()` is set.

A column with `Column.setSequenceName` is also generated. `insert`,
`batchInsert` and tree inserts fetch its values from the sequence before the
INSERT, so the table needs no default for the column. This is tested on PostgreSQL 17,
CockroachDB, YugabyteDB, Oracle, SQL Server 2022, Db2, Informix, SAP HANA, H2,
HSQLDB and DuckDB. The sequence name is used as the stored name, including its
case. Where the dialect does not support this, for example MariaDB and Firebird,
the column needs a database default that uses the sequence, and tree inserts
cannot fill it.

On SQL Server, an explicit identity value needs `SET IDENTITY_INSERT`. The client
turns it on only around the statements that need it and off again, also after a
failure. A session can have it on for one table only, and the client cannot see
that state. On a connection that it does not own (`builder(connection)` or
Spring) the write is therefore refused, unless you state with
`identityInsertInitiallyOff()` that your session has not turned it on. When the
setting cannot be turned off again, the write fails with `SESSION_STATE`; an
owned connection is then discarded, and a borrowed one must be discarded by you.

A null property inserts SQL NULL. To let the column default apply instead, use
`useDatabaseDefault("note")` (omit the column for every input) or
`defaultWhenNull("note")` (omit it only for inputs whose value is null).

### Update and delete

`update(entity)` writes the full state of every mapped non-key column,
including nulls, and matches every primary-key column. It is not a patch, and
it is refused when some writable table column is not mapped. Use
`updateColumns(entity, "name")` to write only named properties. `delete(entity)`
matches the primary key. Null key components fail before any SQL runs.
Changing a primary key and optimistic locking are not supported; use SQL for
set-based updates and deletes.

Affected counts are reported per input. Zero is a completed result, not an
error and not proof that the row is missing: drivers that report changed rather
than matched rows return zero for an unchanged row. A JDBC `SUCCESS_NO_INFO`
count stays unknown. More than one row for a key write fails. Set
`WriteOptions.defaults().expectOne()` to require exactly one known affected row
per input.

### Merge (UPSERT)

`merge(entity)` and `batchMerge(entities)` insert or update with the dialect's
native single-statement UPSERT on the primary key, or on
`matchKey("code")`, which must name the columns of a unique constraint. Every
match-key value must be non-null; use `insert` for new rows with generated
keys.

| Database | Strategy |
|---|---|
| H2 2.x, HSQLDB 2.x, DuckDB 1.4+ | `MERGE` |
| PostgreSQL 9.5 to 14, CockroachDB, YugabyteDB | `INSERT ... ON CONFLICT ON CONSTRAINT ... DO UPDATE` |
| PostgreSQL 15+ | `MERGE` |
| SQLite 3.24+ | `INSERT ... ON CONFLICT (columns) DO UPDATE` |
| MySQL, MariaDB | `INSERT ... ON DUPLICATE KEY UPDATE` |
| Oracle 10g+ | `MERGE` |
| SQL Server 2008+ | `MERGE ... WITH (HOLDLOCK)` |
| Db2, Firebird 2.1+, Informix, SAP HANA | `MERGE` |

Other dialects and older versions are refused. There is no
SELECT-then-INSERT or UPDATE-then-INSERT fallback. `MERGE` can raise a unique
violation when a concurrent transaction inserts the same key, and the client
does not retry. MySQL and MariaDB match any unique key of the table, so merge is refused
there when the table has more than one. Merge does not report generated
values. Execution is tested with H2 and HSQLDB in the ordinary build, and with
SQLite, DuckDB, PostgreSQL 17, MySQL 8.4, MariaDB 11.8, CockroachDB 25.4,
YugabyteDB, Oracle 23ai, SQL Server 2022, Db2 11.5, Firebird 5.0,
Informix 14.10 and SAP HANA 2.0 in the opt-in Docker tests (`:sqlapp-core-dialect-test:dockerTest`).

### Batches

`batchInsert`, `batchUpdate`, `batchDelete` and `batchMerge` run JDBC batches
of `batchSize` inputs (500 by default) in input order, in one transaction.
Batch size never sets a commit interval. With `defaultWhenNull`, the SQL shape
can change per input, and the batch is flushed whenever it does. When a dialect
cannot map batched generated keys to inputs, such inputs run one statement each,
and the result says so. The result reports the strategy, statement executions,
per-input counts and diagnostics.

### Transactions

| Client | Behavior |
|---|---|
| `builder(dataSource)` | Each call runs in its own transaction on a dedicated connection: commit on success, roll back on failure. The result outcome is `COMMITTED` |
| `builder(connection)` | The caller's connection must have auto-commit disabled. The client never commits or rolls back, and the outcome is `PENDING`; after a failure the caller must roll back |
| `SqlappJdbcSpring.builder(dataSource)` | Writes must run inside an active read-write Spring transaction of the same data source and stay `PENDING` until Spring ends it |

A failure raises `WriteException`. Its `getReason()` says why the write failed
and its `getResult()` holds the entries executed before the failure and the
transaction outcome.

When the client owns the connection and cannot confirm how its transaction
ended (a failed rollback or commit, outcome `UNKNOWN`), it does not restore
auto-commit, which would commit pending work; it aborts the connection with
`Connection.abort`, so a pool evicts it, and releases it. It does the same when
restoring auto-commit fails. A failure while
restoring or releasing the connection after a completed write raises
`CLEANUP_FAILED`, and `getResult()` keeps the outcome, for example
`COMMITTED`.

### Spring

The `sqlapp-jdbc-spring` module (tested with Spring Framework 7.1.1) obtains
connections through `DataSourceUtils`, so the client shares the connection and
transaction of `@Transactional` methods, `TransactionTemplate` and
`JdbcTemplate`. Streams opened inside a transaction must be closed inside it.
Failures caused by a `SQLException` are translated to Spring's
`DataAccessException`, so Spring's default rollback rules apply; the original
sqlapp-jdbc exception, with its result, is attached as a suppressed exception.

```java
var jdbc = SqlappJdbcSpring.builder(dataSource)
    .schema(catalog)
    .register(Employee.class)
    .build();
```

### Spring Boot

With `sqlapp-jdbc-spring-boot-starter` (tested with Spring Boot 4.2.1), inject a
`SqlappJdbcClient` that takes part in Spring transactions. SQL needs no settings.
Object writes need the Schema and the entity types:

```properties
sqlapp.jdbc.schema-locations=classpath:schema.xml
sqlapp.jdbc.entities=com.example.Employee,com.example.OrderLine
```

| Optional setting | Meaning |
|---|---|
| `sqlapp.jdbc.resource-root` | Class path prefix of SQL resource paths |
| `sqlapp.jdbc.enabled` | `false` turns the client off |
| `SqlappJdbcClientCustomizer` beans | Change the client builder, for example to add converters |

The starter backs off when you define your own `SqlappJdbcClient`, and when there
are several DataSources and none is primary; define the clients with
`SqlappJdbcSpring.builder(dataSource)` then. Starting the application opens no
connection for the client, reads no metadata and runs no DDL.

## Object trees

A tree is a root type and the child types below it, each child linked to its
parent by exactly one foreign key of the Schema model. Declare the children on
the parent with a `@DbChildren` collection, or with
`EntityMapping.of(Order.class).child(OrderNote.class)` when the parent has no
collection. When a child table has several foreign keys to the parent, name
one with `@DbChildren(foreignKey = "fk_line_order")`. Each table may appear
once in a tree, and every child type must be registered. Tree writes insert
every column, so each tree type must map every writable column of its table
except the foreign-key columns supplied by the parent. Identity columns and
sequence-backed columns (`Column.setSequenceName`) are supported as generated
values.

### Inserting a tree

```java
var order = new Order("alice", new OrderDetail("pen", 2), new OrderDetail("ink", 1));
TreeWriteResult result = jdbc.insertTree(order);
Long orderId = order.getOrderId();
```

`insertTree(root)` and `batchInsertTree(roots)` insert parents before their
children. Generated parent keys are propagated to the child rows and written
back to mutable entities whose property is null; records stay unchanged, so
read their values with `result.generatedValuesOf(record)`. Leave generated
keys and foreign keys null: a supplied foreign key must equal the parent key.
A null child collection inserts no children. The same instance may appear only
once. `WriteOptions.defaults().batchSize(n)` sets how many roots are buffered
and executed together; it never sets a commit interval.

### Tree session

`execute(rootType, session -> ...)` runs a callback with an `EntitySession`
for one tree and then executes everything it registered, in one transaction.
`newEntity(supplier)` registers a new root and `newEntity(parent, supplier)` a
child; the entity can be filled after `newEntity` returns. Starting the next
root seals the previous one: its values are captured, and later changes are
not written. Do not rely on a generated key inside the callback, and do not use
the session inside a supplier.

```java
jdbc.execute(Order.class, session -> {
    Order order = session.newEntity(Order::new);
    order.setCustomer("alice");
    OrderDetail detail = session.newEntity(order, OrderDetail::new);
    detail.setProduct("pen");
});
```

The session can also traverse existing rows. `select(Order.class, sql,
parameters)` registers the root query, and `select(OrderDetail.class)` reads
the children of each root batch through the Schema model; without SQL, the
root query reads the whole table in primary-key order. Register every select
before the first `next` or `newEntity`, and select every ancestor of a
selected type.

```java
jdbc.execute(Order.class, session -> {
    session.select(Order.class, """
        SELECT order_id, customer, status FROM orders
        WHERE status = /*status*/'READY' ORDER BY order_id
        """, Map.of("status", "READY"));
    session.select(OrderDetail.class);
    while (session.next(Order.class)) {
        Order order = session.getEntity(Order.class);
        while (session.next(OrderDetail.class)) {
            OrderDetail detail = session.getEntity(OrderDetail.class);
            detail.setQty(detail.getQty() * 2);
            session.update(detail);
        }
        order.setStatus("DONE");
        session.update(order);
    }
});
```

`next(type)` advances that type's cursor; a child cursor enumerates the
children of its parent's current row. `getEntity(type)` returns the same
instance until the cursor moves, and fails when no row is current. Selected
rows are written only when marked:

| Call | Effect |
|---|---|
| `update(entity)` | UPDATE of the mapped non-key columns, with the values the entity has when it is sealed |
| `update(original, replacement)` | For records: UPDATE with the replacement's non-key values, captured now |
| `delete(entity)` | DELETE by the original primary key |
| `newEntity(parent, supplier)` | INSERT of a new child below a selected row |

Advancing a cursor seals the entity being left and its descendants, so a
parent stays editable while its children are traversed. Sealed entities can no
longer be marked, and the session forgets them once their root batch has
executed, so memory follows the root batch size rather than the number of
rows. A created instance that the application still holds is nevertheless
recognized and rejected when it is registered again. Primary keys and parent relationship columns cannot be
changed. Child deletes run before parent deletes, whatever the marking order;
children are never deleted implicitly, so a foreign key can reject a parent
delete, and that SQL failure is reported. Nothing below an entity marked for
delete can be updated or added. A query that leaves out a column
gives read-only rows: they can be traversed but not updated. New roots cannot
be created while the root type is selected.

Typed traversal delegates root/child queries and batched writes on the same
transactional connection to `JdbcTreeDataSession`. It is tested with H2 and
HSQLDB in the ordinary build, and with SQLite, DuckDB, PostgreSQL 17, MySQL 8.4,
MariaDB 11.8, CockroachDB 25.4, YugabyteDB, Oracle 23ai, SQL Server 2022,
Db2 11.5, Firebird 5.0, Informix 14.10 and SAP HANA 2.0 in the opt-in Docker
tests. The resolved driver profile is listed in `result.getDiagnostics()`.

With MySQL Connector/J, traversal requires `useCursorFetch=true` on the connection
and otherwise fails with `UNSUPPORTED` before any query runs, because the driver
would hold every root row in memory. The MariaDB driver loads the remaining root
rows into memory at the first child read or write; for very large root sets,
restrict the root query and run several `execute` calls.

On SQL Server, the root query alone uses a static server cursor, without any
setting. It keeps the remaining root rows out of memory, but copies the root result
to tempdb when it opens. On every database, all descendants of one root batch are
held in memory; lower `batchSize` when roots have many descendants.

Transactions follow the table in [Transactions](#transactions): a borrowed
connection or Spring transaction stays `PENDING`. A failure raises
`TreeWriteException` with the execution evidence in `getResult()`; an
exception thrown by the callback itself propagates unchanged after the owned
transaction is rolled back.

## Failures

All failures are unchecked `SqlappJdbcException` subclasses that name the SQL
source (`text` or `resource:<path>`). JDBC failures keep the `SQLException` as
the cause. Cleanup failures are suppressed on the primary failure, or thrown by
`close()` when there is none. Invalid mappings raise `MappingException`, and
object writes raise `WriteException` and tree writes `TreeWriteException`. `Builder.exceptionTranslator(...)`
converts failures before they are thrown.
