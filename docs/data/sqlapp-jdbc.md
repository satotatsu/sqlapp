# sqlapp-jdbc SQL client

[Data processing](README.md) · [Specification](../development/sqlapp-jdbc-spec.md)

Status: experimental. Stages 1 and 2 of the [specification](../development/sqlapp-jdbc-spec.md#delivery-and-acceptance)
are implemented: SQL text and resources, typed reads, counts, streaming and
preparation, plus Schema-backed CRUD, native UPSERT, batches and Spring
integration. Tree adapters, Java schema declarations and a Boot starter
(stages 3 to 5) are not implemented yet. Class and method names may change
before 1.0.

`sqlapp-jdbc` runs ordinary SQL written in the existing
[comment-template syntax](jdbc-sql.md) and maps rows to records, classes with a
no-argument constructor or single-column scalar values. It depends only on
`sqlapp-core` and the dialect module of your database.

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
  each call.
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
  column. Supply a `RowMapper` for any other construction path.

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
| PostgreSQL, MySQL, H2, HSQLDB | `COUNT(*)` with a derived-table alias |
| Oracle | `COUNT(*)` with an inline-view alias (no `AS`) |
| SQL Server | `COUNT_BIG(*)`; refuses retained `ORDER BY` without `TOP`/`OFFSET` and unnamed columns |
| Others | Unsupported: use an explicit count query |

PostgreSQL- and MySQL-derived dialects inherit the declaration of their base
dialect; only H2 and HSQLDB execution is covered by tests.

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

These modes follow driver documentation. Only H2 and HSQLDB execution is tested
in this repository; PostgreSQL, MySQL, SQL Server and Oracle streaming tests
against real servers are pending.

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
is rejected unless `WriteOptions.defaults().preserveGeneratedValues()` is set;
SQL Server, which needs `IDENTITY_INSERT`, is refused for now.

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
| H2 2.x, HSQLDB 2.x | `MERGE` |
| PostgreSQL 9.5 to 14 | `INSERT ... ON CONFLICT ON CONSTRAINT ... DO UPDATE` |
| PostgreSQL 15+ | `MERGE` |
| MySQL | `INSERT ... ON DUPLICATE KEY UPDATE` |
| Oracle 10g+ | `MERGE` |
| SQL Server 2008+ | `MERGE ... WITH (HOLDLOCK)` |

Other dialects and older versions are refused. There is no
SELECT-then-INSERT or UPDATE-then-INSERT fallback. `MERGE` can raise a unique
violation when a concurrent transaction inserts the same key, and the client
does not retry. MySQL matches any unique key of the table, so merge is refused
there when the table has more than one. Merge does not report generated
values. Only H2 and HSQLDB execution is tested in this repository; the SQL of
the other products is checked as text.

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
| `SqlappJdbcSpring.builder(dataSource)` | Writes must run inside an active read-write Spring transaction and stay `PENDING` until Spring ends it |

A failure raises `WriteException`. Its `getReason()` says why the write failed
and its `getResult()` holds the entries executed before the failure and the
transaction outcome.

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

## Failures

All failures are unchecked `SqlappJdbcException` subclasses that name the SQL
source (`text` or `resource:<path>`). JDBC failures keep the `SQLException` as
the cause. Cleanup failures are suppressed on the primary failure, or thrown by
`close()` when there is none. Invalid mappings raise `MappingException`, and
object writes raise `WriteException`. `Builder.exceptionTranslator(...)`
converts failures before they are thrown.
