# Why sqlapp-jdbc instead of MyBatis

[sqlapp-jdbc SQL client](sqlapp-jdbc.md) · [Data processing](README.md) · [Specification](../development/sqlapp-jdbc-spec.md)

> **Status:** `sqlapp-jdbc` is experimental (all five stages of the
> specification are implemented, including Java schema declarations and a
> Spring Boot starter; class and method names may change before 1.0). This page
> explains the concrete pain points in everyday MyBatis development that
> motivated `sqlapp-jdbc`, how `sqlapp-jdbc` solves them today, and where
> MyBatis remains the better choice.

MyBatis is a proven SQL-first library, but in high-throughput batch jobs,
legacy parent/child business processing, and modern Java 25 codebases, five
structural limitations repeatedly force boilerplate and performance workarounds.

## Summary at a glance

| Pain point | MyBatis | `sqlapp-jdbc` (experimental) |
|---|---|---|
| 1. JDBC batch execution | Requires separate `ExecutorType.BATCH` `SqlSession` / `SqlSessionTemplate`; flushes whenever SQL switches; generated keys are deferred until `flushStatements()` | First-class `batchInsert`, `batchUpdate`, `batchDelete`, `batchMerge` on the same `SqlappJdbcClient` with explicit `batchSize` and structured `WriteResult` |
| 2. Parent/child hierarchical inserts & batching | Switching `parent` ↔ `child` breaks `BatchExecutor` batching; getting batch speed forces rewriting business logic into manual 2-pass buffering code | `insertTree()`, `batchInsertTree()`, and `execute()` tree sessions keep clean parent → child loops while batching by table and propagating generated parent keys automatically |
| 3. CRUD & UPSERT boilerplate | Requires mapper methods and SQL for every `INSERT`, `UPDATE`, `DELETE`, and vendor-specific UPSERT (unless adding external code generators) | Schema-backed `insert`, `update`, `updateColumns`, `delete`, `merge`, and `batchMerge` driven directly by the shared Schema model—including native single-statement UPSERT |
| 4. XML vs Java 15+ text blocks | Dynamic SQL (`<if>`, `<where>`, `<foreach>`) lives in `.xml` mappers or `<script>` XML strings inside annotations, requiring `&lt;` / `&gt;` escaping | Plain Java text blocks (`jdbc.sql(""" ... """)`) or `.sql` resource files—zero XML, zero `<script>` wrappers, zero entity escaping |
| 5. Running SQL directly in a SQL client | `#{param}`, `${var}`, and `<if>` tags are not valid SQL; queries must be manually stripped before running in DBeaver / psql / SQL*Plus | **2-way SQL comment templates** (`/*if ...*/`, `/*param*/0`) execute as-is in any SQL editor with their sample literals |
| 6. Pagination counts, streaming & dry-run | Separate `COUNT` SQL query that drifts from search SQL; manual cursor/streaming setup | `list()`, `count()`, `stream()` (with driver-prerequisite checks), and `prepare()` all derive from one `SqlQuery` |
| 7. Mapping validation & failure evidence | Column mismatches often surface late at runtime or leave fields silently `null` | Entity-to-Schema mappings are validated eagerly at `build()` time; write failures attach `WriteResult` / `TreeWriteResult` with transaction outcome |

---

## 1. JDBC batch execution friction

In Java, JDBC batching (`addBatch` / `executeBatch`) is essential for
throughput when inserting or updating thousands of rows. MyBatis *does* provide
`ExecutorType.BATCH`, but using it safely in real applications has sharp edges:

- **Separate session lifecycle and transaction clash:** You cannot simply call
  a batch method on the default `SIMPLE` `SqlSessionTemplate`; you must register
  a second `ExecutorType.BATCH` `SqlSessionTemplate` (or open a dedicated
  `SqlSession`). In MyBatis-Spring, if a `SIMPLE` mapper has already executed in
  the same `@Transactional` method, calling a `BATCH` `SqlSessionTemplate`
  throws `MyBatisSystemException` (`Cannot change the ExecutorType when there is an existing transaction`).
- **Silent batch-break on SQL switches:** MyBatis's `BatchExecutor` only
  accumulates *consecutive* calls to the exact same `MappedStatement` and SQL
  string. The moment another SQL statement runs in between, `BatchExecutor`
  flushes immediately, silently degrading to 1-row-per-round-trip.
- **Deferred generated keys and placeholder counts:** Under
  `ExecutorType.BATCH`, `useGeneratedKeys` does not populate parent IDs until
  `flushStatements()` or `commit()`, and mapper methods return
  `BatchExecutor.BATCH_UPDATE_RETURN_VALUE` (`-2147482646`) instead of real row
  counts.

### Concrete MyBatis + Spring example showing all four defects

```java
@Configuration
class MyBatisBatchConfig {
    @Bean("batchSqlSessionTemplate")
    SqlSessionTemplate batchSqlSessionTemplate(SqlSessionFactory factory) {
        return new SqlSessionTemplate(factory, ExecutorType.BATCH);
    }
}

@Service
class OrderImportService {
    private final CustomerMapper customerMapper;          // default SIMPLE SqlSessionTemplate
    private final SqlSessionTemplate batchSqlSession;     // separate BATCH SqlSessionTemplate

    OrderImportService(CustomerMapper customerMapper,
            @Qualifier("batchSqlSessionTemplate") SqlSessionTemplate batchSqlSession) {
        this.customerMapper = customerMapper;
        this.batchSqlSession = batchSqlSession;
    }

    @Transactional
    public void importOrders(List<OrderInput> inputs) {
        // Defect 1: Running a normal SIMPLE mapper in the same @Transactional binds
        // ExecutorType.SIMPLE to the transaction. Calling batchSqlSession below then throws:
        // MyBatisSystemException: Cannot change the ExecutorType when there is an existing transaction
        Customer customer = customerMapper.findByCode(inputs.getFirst().customerCode());

        OrderMapper orderMapper = batchSqlSession.getMapper(OrderMapper.class);
        OrderDetailMapper detailMapper = batchSqlSession.getMapper(OrderDetailMapper.class);

        for (OrderInput input : inputs) {
            Order order = new Order(null, customer.getId());
            int count = orderMapper.insert(order);
            // Defect 2: count is BatchExecutor.BATCH_UPDATE_RETURN_VALUE (-2147482646), not 1.
            // Defect 3: order.getId() is STILL null until batchSqlSession.flushStatements()!

            for (LineInput line : input.lines()) {
                // Defect 4: Switching ORDER -> ORDER_DETAIL -> ORDER flushes BatchExecutor
                // on every switch, silently losing JDBC batching.
                detailMapper.insert(new OrderDetail(order.getId(), line.product(), line.qty()));
            }
        }
    }
}
```

### How `sqlapp-jdbc` solves it

Batch operations (`batchInsert`, `batchUpdate`, `batchDelete`, `batchMerge`)
and ordinary queries are regular methods on the same `SqlappJdbcClient`
configured via `SqlappJdbcSpring`, sharing the active Spring `@Transactional`
connection—no separate `ExecutorType.BATCH` template and no executor-type
conflict:

```java
@Service
class OrderImportService {
    private final SqlappJdbcClient jdbc; // SqlappJdbcSpring.builder(dataSource).schema(catalog)...build()

    @Transactional
    public void importOrders(List<OrderInput> inputs) {
        // Ordinary SELECT and batched writes share the exact same @Transactional connection.
        Customer customer = jdbc.sql("""
                SELECT customer_id, customer_code FROM customer
                WHERE customer_code = /*code*/'C001'
                """)
            .param("code", inputs.getFirst().customerCode())
            .query(Customer.class)
            .single();

        // Single-table JDBC batch: explicit batchSize, real per-input counts in WriteResult.
        WriteResult<Employee> result = jdbc.batchInsert(
            employees,
            WriteOptions.defaults().batchSize(500)
        );
    }
}
```

`WriteResult` reports the execution strategy, statement execution count,
per-input affected counts, and diagnostics directly. When `defaultWhenNull`
changes the SQL shape between inputs, `sqlapp-jdbc` flushes deterministically
at shape boundaries and records that in the result.

---

## 2. Parent/child hierarchical inserts without polluting business logic

Enterprise and legacy-modernization jobs (such as order headers + order lines,
invoices + details, or ported COBOL hierarchy jobs) naturally process one
parent and its children together.

In MyBatis, writing the natural loop **cannot** be batched effectively because
each `ORDER` → `ORDER_DETAIL` switch breaks `BatchExecutor` and the generated
`order_id` is not available until flush:

```mermaid
flowchart TB
    subgraph MB["MyBatis: BatchExecutor breaks on parent/child loops"]
        direction TB
        M1["Insert ORDER #1"] -->|"SQL switches → immediate flush"| M2["Insert DETAIL #1a, #1b"]
        M2 -->|"SQL switches → immediate flush"| M3["Insert ORDER #2"]
        M3 -->|"SQL switches → immediate flush"| M4["Insert DETAIL #2a, #2b"]
    end
    subgraph SJ["sqlapp-jdbc: batchInsertTree / EntitySession"]
        direction TB
        S1["Buffer N roots (batchSize)"] --> S2["Batch INSERT all N ORDER rows"]
        S2 -->|"Propagate generated order_id"| S3["Batch INSERT all ORDER_DETAIL rows"]
    end
```

To recover batch performance in MyBatis, developers are forced to rewrite
straightforward business logic into **two-pass manual buffering code** (collect
N parents → flush batch → read back generated IDs → patch child FKs → collect
children → flush batch → repeat), burying domain rules under JDBC tuning code:

```mermaid
flowchart LR
    subgraph MBCode["MyBatis tuned for batch speed"]
        B1["Business loop"] --> B2["Manual parent buffer"]
        B2 --> B3["Explicit flushStatements()"]
        B3 --> B4["Copy generated keys to children"]
        B4 --> B5["Manual child buffer & flush"]
    end
    subgraph SJCode["sqlapp-jdbc"]
        A1["Clean parent → child loop"] --> A2["insertTree() / EntitySession handles buffering, key propagation & table-ordered batching"]
    end
```

### How `sqlapp-jdbc` solves it

With `insertTree` / `batchInsertTree` or `execute(rootType, session -> ...)`,
application code expresses only the business domain while `sqlapp-jdbc` handles
parent-first batching, generated identity-key propagation, and child-first
deletes:

```java
// Natural parent/child construction: no manual batch buffers or key-copy plumbing
jdbc.execute(Order.class, session -> {
    for (OrderInput input : inputs) {
        Order order = session.newEntity(Order::new);
        order.setCustomer(input.customer());
        for (LineInput line : input.lines()) {
            OrderDetail detail = session.newEntity(order, OrderDetail::new);
            detail.setProduct(line.product());
            detail.setQty(line.qty());
        }
    }
});
```

> **Current boundaries:** Tree writes currently support identity columns for
> generated parent keys. For read-modify-write typed traversal
> (`session.select(...)`), keeping the root cursor open alongside child queries
> requires a verified driver profile (currently embedded H2 and in-process
> HSQLDB in this repository; see [Tree session](sqlapp-jdbc.md#tree-session)).

---

## 3. CRUD and native UPSERT without per-table Mapper XML

In plain MyBatis, even routine single-table `INSERT`, `UPDATE`, `DELETE`, and
UPSERT operations require declaring mapper interface methods and maintaining
SQL per table (and per database dialect when targeting more than one RDB).
Ecosystem tools such as MyBatis Generator or MyBatis Dynamic SQL reduce
hand-typing, but they add generated Java/XML artifacts or duplicate table
definitions in Java code and rarely cover dialect-native single-statement
UPSERT cleanly.

### How `sqlapp-jdbc` solves it

`sqlapp-jdbc` reuses the canonical sqlapp **Schema model** (tables, columns,
primary keys, unique constraints, and identity/generated columns) directly.
Register your entity classes once and call typed write methods with zero CRUD
SQL to maintain:

```java
var jdbc = SqlappJdbcClient.builder(dataSource)
    .schema(catalog)
    .register(Employee.class)
    .build();

jdbc.insert(employee);                     // reads generated keys automatically
jdbc.updateColumns(employee, "name");      // targeted update by primary key
jdbc.merge(employee);                      // dialect-native single-statement UPSERT
jdbc.batchMerge(employees);                // batched native UPSERT
```

`merge()` / `batchMerge()` generates the native single-statement UPSERT for the
active dialect (`MERGE` on PostgreSQL 15+, Oracle 10g+, SQL Server 2008+, H2
2.x, HSQLDB 2.x; `INSERT ... ON CONFLICT ... DO UPDATE` on PostgreSQL 9.5–14;
`INSERT ... ON DUPLICATE KEY UPDATE` on MySQL), rather than falling back to
racy `SELECT`-then-`INSERT` logic.

---

## 4. Java 15+ text blocks instead of XML mappers

MyBatis predates Java 15 text blocks (`"""..."""`), so dynamic SQL was designed
around XML files (`<if>`, `<where>`, `<foreach>`). While MyBatis supports
`@Select` / `@Insert` annotations with Java text blocks, any dynamic condition
forces wrapping XML inside `<script>...</script>` inside a Java string—keeping
XML escaping (`&lt;`, `&gt;`, `&amp;`) while losing XML schema validation.

### How `sqlapp-jdbc` solves it

`sqlapp-jdbc` works cleanly with **either** inline Java text blocks or external
`.sql` files (`jdbc.sqlResource("employee/search.sql")`), with no XML tags, no
`<script>` wrappers, and no `&lt;` / `&gt;` escaping:

```java
var query = jdbc.sql("""
    SELECT employee_id, employee_name, salary
    FROM employee
    WHERE salary >= /*minSalary*/500000
    /*if departmentId != null*/
      AND department_id = /*departmentId*/10
    /*end*/
    ORDER BY employee_id
    """)
    .param("minSalary", minSalary)
    .param("departmentId", departmentId)
    .query(EmployeeSummary.class);
```

---

## 5. SQL that runs as-is in any SQL client (2-way SQL)

MyBatis templates contain `#{param}`, `${var}`, and `<if test="...">` XML
elements. None of these are valid SQL: before running a query in DBeaver,
DataGrip, `psql`, or SQL*Plus to check an execution plan or tune an index, a
developer must strip XML tags and replace every parameter placeholder by hand.

```mermaid
flowchart LR
    subgraph MB["MyBatis XML template"]
        MX["XML with &lt;if&gt; and #{param}"] -->|"Not valid SQL"| MR["Manual edit to strip tags & bind literals"]
        MR --> MDB["Run in SQL client / EXPLAIN"]
    end
    subgraph SJ["sqlapp-jdbc 2-way SQL"]
        SX["SQL with /*if*/ and /*param*/0"] -->|"Valid SQL as-is"| SDB["Run directly in SQL client / EXPLAIN"]
        SX -->|"Same text/file"| SJAVA["Execute in Java with typed binds"]
    end
```

### How `sqlapp-jdbc` solves it

`sqlapp-jdbc` uses **2-way SQL comment templates** (`/*if ...*/`, `/*end*/`,
`/*param*/defaultLiteral`). Because every directive sits inside a standard SQL
comment right next to a realistic sample literal, the exact same SQL runs
directly in your SQL editor for `EXPLAIN` and tuning, and runs in Java with
real JDBC bind parameters.

---

## 6. Additional advantages beyond the five points

- **One query for `list()`, `count()`, `stream()`, and `prepare()`:** In
  MyBatis, paginated screens usually maintain a separate `countBy...` query
  that easily drifts out of sync when a `WHERE` condition changes. In
  `sqlapp-jdbc`, `query.count()` derives the count query automatically (or lets
  you override with `countSql(...)` for CTEs/hints while reusing the same
  bound parameters), `query.stream()` validates driver streaming prerequisites
  before execution, and `query.prepare()` lets unit tests assert the evaluated
  SQL and bind list without touching a database.
- **Fail-fast mapping checks and structured failure evidence:** MyBatis often
  silently leaves unmapped fields `null` at runtime. `sqlapp-jdbc` validates
  entity-to-Schema mappings eagerly in `build()`, requires every `record`
  component to match a result column, and attaches `WriteResult` /
  `TreeWriteResult` (including transaction outcome `COMMITTED`, `PENDING`, or
  `UNKNOWN`) to `WriteException` / `TreeWriteException`.

---

## When MyBatis is still the better choice

Being honest about trade-offs helps choose the right tool:

- **Production maturity today:** `sqlapp-jdbc` is experimental (pre-1.0) and
  class/method names may still change before 1.0.
- **Complex join `resultMap` graphs & L2 cache:** If your application relies on
  MyBatis's nested `<association>` / `<collection>` mapping for arbitrary
  multi-table joins, mapper interface proxies, or second-level caching, MyBatis
  is designed for that and `sqlapp-jdbc` does not aim to replicate it.

## Next steps

- Full API reference and examples: [sqlapp-jdbc SQL client](sqlapp-jdbc.md)
- Copy-pasteable Java snippet: [Practical recipes (Cookbook)](../getting-started/cookbook.md#4-query-upsert-and-write-parentchild-trees-from-java-sqlapp-jdbc)
- Hierarchical batch processing & COBOL migration: [JDBC tree data sessions](jdbc-tree-data-session.md)
