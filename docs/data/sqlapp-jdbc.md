# sqlapp-jdbc SQL client

[Data processing](README.md) · [Specification](../development/sqlapp-jdbc-spec.md)

Status: experimental. Stage 1 of the [specification](../development/sqlapp-jdbc-spec.md#delivery-and-acceptance)
is implemented: SQL text and resources, typed reads, counts, streaming and
preparation. Schema-backed CRUD, UPSERT, batches, tree adapters and Spring
integration (stages 2 to 5) are not implemented yet. Class and method names
may change before 1.0.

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

## Failures

All failures are unchecked `SqlappJdbcException` subclasses that name the SQL
source (`text` or `resource:<path>`). JDBC failures keep the `SQLException` as
the cause. Cleanup failures are suppressed on the primary failure, or thrown by
`close()` when there is none.
