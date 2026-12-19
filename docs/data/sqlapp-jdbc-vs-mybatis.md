# Why sqlapp-jdbc instead of MyBatis

[sqlapp-jdbc SQL client](sqlapp-jdbc.md) · [Data processing](README.md) · [Specification](../development/sqlapp-jdbc-spec.md)

> **Status:** `sqlapp-jdbc` is experimental (all five stages of the
> specification are implemented, including Java schema declarations and a
> Spring Boot starter; class and method names may change before 1.0). This page
> explains the concrete pain points in everyday MyBatis development that
> motivated `sqlapp-jdbc`, how `sqlapp-jdbc` solves them today, and where
> MyBatis remains the better choice.

MyBatis is a proven SQL-first library, but in high-throughput batch jobs,
legacy parent/child business processing, and modern Java 25 codebases, its
structural limitations repeatedly force boilerplate and performance workarounds.

> **Migrating a legacy system?** MyBatis is a poor fit for hierarchical record
> processing (COBOL, PL/SQL cursor loops, header/detail batches). A direct port
> runs one statement per record, and a fast one needs paging, grouping,
> buffering and flush code that neither the source program nor the business
> rules contain. See
> [Legacy migration](#legacy-migration-mybatis-adds-code-the-source-never-had).

## Summary at a glance

| Pain point | MyBatis | `sqlapp-jdbc` (experimental) |
|---|---|---|
| 1. JDBC batch execution | Requires separate `ExecutorType.BATCH` `SqlSession` / `SqlSessionTemplate`; every SQL switch starts another batch; generated keys are deferred until `flushStatements()` | First-class `batchInsert`, `batchUpdate`, `batchDelete`, `batchMerge` on the same `SqlappJdbcClient` with explicit `batchSize` and structured `WriteResult` |
| 2. Parent/child hierarchical inserts & batching | Switching `parent` ↔ `child` breaks `BatchExecutor` batching; getting batch speed forces rewriting business logic into manual 2-pass buffering code | `insertTree()`, `batchInsertTree()`, and `execute()` tree sessions keep clean parent → child loops while batching by table and propagating generated parent keys automatically |
| 3. CRUD & UPSERT boilerplate | Requires mapper methods and SQL for every `INSERT`, `UPDATE`, `DELETE`, and vendor-specific UPSERT (unless adding a code generator or an extension such as MyBatis-Plus) | Schema-backed `insert`, `update`, `updateColumns`, `delete`, `merge`, and `batchMerge` driven directly by the shared Schema model—including native single-statement UPSERT |
| 4. XML vs Java 15+ text blocks | Dynamic SQL (`<if>`, `<where>`, `<foreach>`) lives in `.xml` mappers or `<script>` XML strings inside annotations, requiring `&lt;` / `&amp;` escaping or CDATA | Plain Java text blocks (`jdbc.sql(""" ... """)`) or `.sql` resource files—zero XML, zero `<script>` wrappers, zero entity escaping |
| 5. Running SQL directly in a SQL client | `#{param}`, `${var}`, and `<if>` tags are not valid SQL; queries must be manually stripped before running in DBeaver / psql / SQL*Plus | **2-way SQL comment templates** (`/*if ...*/`, `/*param*/0`) execute as-is in any SQL editor with their sample literals |
| 6. Pagination counts, streaming & dry-run | Separate `COUNT` SQL query that drifts from search SQL (unless adding a plugin such as PageHelper); manual cursor/streaming setup | `list()`, `count()`, `stream()` (with driver-prerequisite checks), and `prepare()` all derive from one `SqlQuery` |
| 7. Mapping validation & failure evidence | By default, unmapped columns are ignored and fields stay silently `null` | Write mappings are validated against the Schema at `build()` time; a query with a missing column fails instead of returning `null`; write failures attach `WriteResult` / `TreeWriteResult` with transaction outcome |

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
  throws `TransientDataAccessResourceException` (`Cannot change the ExecutorType when there is an existing transaction`).
- **Silent batch fragmentation on SQL switches:** MyBatis's `BatchExecutor` only
  groups *consecutive* calls to the exact same `MappedStatement` and SQL
  string. Each time another write comes in between, it prepares a new
  `PreparedStatement` and starts another batch. Alternating writes therefore
  become many tiny batches, down to one row per round trip, and every one of
  those statements stays open until `flushStatements()`. A `SELECT` on the same
  session flushes the pending writes.
- **Deferred generated keys and placeholder counts:** Under
  `ExecutorType.BATCH`, `useGeneratedKeys` does not populate parent IDs until
  `flushStatements()` or `commit()`, and mapper methods return
  `BatchExecutor.BATCH_UPDATE_RETURN_VALUE` (`-2147482646`) instead of real row
  counts.

A common workaround is one multi-row `INSERT` built with `<foreach>` and
`useGeneratedKeys`. It works well for a single table where the database and
driver support it, but the application must split the input to respect the
statement parameter limit, and parent/child key copying stays manual.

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
        // TransientDataAccessResourceException: Cannot change the ExecutorType when there is an existing transaction
        Long customerId = customerMapper.findIdByCode(inputs.getFirst().customerCode());

        // Even if every mapper is moved to the BATCH template, defects 2 to 4 remain:
        OrderMapper orderMapper = batchSqlSession.getMapper(OrderMapper.class);
        OrderDetailMapper detailMapper = batchSqlSession.getMapper(OrderDetailMapper.class);

        for (OrderInput input : inputs) {
            Order order = new Order(null, customerId);
            int count = orderMapper.insert(order);
            // Defect 2: count is BatchExecutor.BATCH_UPDATE_RETURN_VALUE (-2147482646), not 1.
            // Defect 3: order.getId() is STILL null until batchSqlSession.flushStatements()!

            for (LineInput line : input.lines()) {
                // Defect 4: Switching ORDER -> ORDER_DETAIL -> ORDER starts a new batch
                // on every switch. Worse, order.getId() is null here, so the foreign key is lost.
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

    OrderImportService(SqlappJdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public void importOrders(List<OrderInput> inputs) {
        // Ordinary SELECT and batched writes share the exact same @Transactional connection.
        Long customerId = jdbc.sql("""
                SELECT customer_id FROM customer
                WHERE customer_code = /*code*/'C001'
                """)
            .param("code", inputs.getFirst().customerCode())
            .query(Long.class)
            .single();

        List<Order> orders = new ArrayList<>();
        for (OrderInput input : inputs) {
            Order order = new Order(null, customerId);
            for (LineInput line : input.lines()) {
                // The order ID is left null; sqlapp-jdbc supplies the generated parent key.
                order.getDetails().add(new OrderDetail(null, line.product(), line.qty()));
            }
            orders.add(order);
        }
        // 500 orders at a time: all ORDER rows, then all their ORDER_DETAIL rows.
        TreeWriteResult result = jdbc.batchInsertTree(
            orders,
            WriteOptions.defaults().batchSize(500)
        );
    }
}
```

`Order.details` is declared with `@DbChildren`. For a single table, use
`batchInsert`, `batchUpdate`, `batchDelete` or `batchMerge`; their `WriteResult`
reports the execution strategy, statement execution count, per-input affected
counts, and diagnostics directly. When `defaultWhenNull` changes the SQL shape
between inputs, `sqlapp-jdbc` flushes deterministically at shape boundaries and
records that in the result.

> **Current boundary:** `batchInsert` on a table whose generated keys must be
> read back uses a JDBC batch only where the dialect can map batched keys to
> inputs (currently H2, HSQLDB, MySQL, MariaDB and Informix) or can allocate
> them from an associated sequence beforehand. Elsewhere it runs one statement
> per input and reports `PER_ROW_GENERATED_KEYS` in the result, so it is correct
> but not faster. Tree writes use a separate path with their own generated-key
> handling, such as multi-row `INSERT ... RETURNING` on PostgreSQL.

---

## 2. Parent/child hierarchical inserts without polluting business logic

Enterprise and legacy-modernization jobs (such as order headers + order lines,
invoices + details, or ported COBOL hierarchy jobs) naturally process one
parent and its children together.

In MyBatis, writing the natural loop **cannot** be batched effectively because
each `ORDER` → `ORDER_DETAIL` switch starts another batch and the generated
`order_id` is not available until flush:

```mermaid
flowchart TB
    subgraph MB["MyBatis: parent/child loops fragment the batch"]
        direction TB
        M1["Insert ORDER #1"] -->|"SQL switches → another small batch"| M2["Insert DETAIL #1a, #1b"]
        M2 -->|"SQL switches → another small batch"| M3["Insert ORDER #2"]
        M3 -->|"SQL switches → another small batch"| M4["Insert DETAIL #2a, #2b"]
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
        order.setCustomerId(customerId);
        for (LineInput line : input.lines()) {
            OrderDetail detail = session.newEntity(order, OrderDetail::new);
            detail.setProduct(line.product());
            detail.setQty(line.qty());
        }
    }
});
```

> **Current boundaries:** Tree writes support identity and sequence-backed
> columns for generated parent keys. Read-modify-write typed traversal
> (`session.select(...)`) runs the root cursor, child queries and writes on one
> connection; see [Tree session](sqlapp-jdbc.md#tree-session) for the databases
> it is tested with.

---

## Legacy migration: MyBatis adds code the source never had

Sections 1 and 2 matter most when porting a legacy system. Hierarchical COBOL
programs and PL/SQL cursor loops read a parent, read its children, compute, and
update the records in place. A faithful migration keeps that structure, so that
the new program can be reviewed against the old one. MyBatis forces a choice
between two bad ports:

| MyBatis port | What happens |
|---|---|
| Keep the source loop | One `SELECT` per parent and one `UPDATE` per record. The network round trips of a large batch can break its time window |
| Make it fast | The loop is rebuilt around paging, grouping by parent key, write buffers and flushes |

This is the fast version for a batch that prices READY orders. Lines marked
`extra` exist only because of MyBatis and JDBC; none of them has a counterpart
in the source program. The mapper SQL for the four statements is still to be
written on top of this:

```java
// Every mapper here must come from the BATCH SqlSessionTemplate (see section 1).
@Transactional
public void priceOrders() {
    long lastOrderId = 0;                                                        // extra
    List<SalesOrder> chunk;                                                      // extra
    while (!(chunk = orderMapper.selectReadyAfter(lastOrderId, 500)).isEmpty()) { // extra: paging
        List<Long> orderIds = chunk.stream().map(SalesOrder::getOrderId).toList(); // extra
        Map<Long, List<SalesLine>> linesByOrder = lineMapper.selectByOrderIds(orderIds)
            .stream().collect(Collectors.groupingBy(SalesLine::getOrderId));     // extra: avoid N+1
        List<SalesLine> changedLines = new ArrayList<>();                        // extra: write buffer

        for (SalesOrder order : chunk) {
            BigDecimal total = BigDecimal.ZERO;
            for (SalesLine line : linesByOrder.getOrDefault(order.getOrderId(), List.of())) {
                line.setAmount(line.getUnitPrice().multiply(line.getQty()));
                total = total.add(line.getAmount());
                changedLines.add(line);                                          // extra
            }
            order.setTotalAmount(total);
            order.setStatus("PRICED");
        }

        changedLines.forEach(lineMapper::updateAmount);                          // extra: one table at a time
        chunk.forEach(orderMapper::updateTotal);                                 // extra
        batchSqlSession.flushStatements();                                       // extra
        lastOrderId = chunk.getLast().getOrderId();                              // extra
    }
}
```

That extra code is a migration risk, not just a matter of style:

- **It cannot be traced to the source.** A reviewer comparing the programs finds
  paging, grouping and buffering that no specification describes.
- **It brings its own defects.** A wrong paging key, a missing flush or a lost
  buffer entry changes the results although every business rule was ported
  correctly.
- **It is repeated.** Each hierarchical program needs its own variant, and a third
  level adds another round of grouping and buffering.

The same batch in `sqlapp-jdbc` keeps the loops of the source program, shown as
comments. Child reads and writes are still grouped per batch of parents:

```java
jdbc.execute(SalesOrder.class, session -> {
    session.select(SalesOrder.class, """
        SELECT order_id, status, total_amount FROM sales_order
        WHERE status = /*status*/'READY' ORDER BY order_id
        """, Map.of("status", "READY"));
    session.select(SalesLine.class);

    while (session.next(SalesOrder.class)) {                // PERFORM UNTIL END-ORDER
        SalesOrder order = session.getEntity(SalesOrder.class);
        BigDecimal total = BigDecimal.ZERO;                 // MOVE ZERO TO ORDER-AMOUNT
        while (session.next(SalesLine.class)) {             // PERFORM UNTIL END-LINE
            SalesLine line = session.getEntity(SalesLine.class);
            line.setAmount(line.getUnitPrice().multiply(line.getQty()));
            total = total.add(line.getAmount());            // ADD LINE-AMOUNT TO ORDER-AMOUNT
            session.update(line);                           // PERFORM UPDATE-LINE
        }
        order.setTotalAmount(total);
        order.setStatus("PRICED");
        session.update(order);                              // PERFORM UPDATE-ORDER
    }
});
```

**For hierarchical legacy migration, we therefore do not recommend MyBatis as the
target.** The code to port should be the business rules, not a hand-written
batching layer. [Porting hierarchical COBOL processing to Java](jdbc-tree-data-cobol-migration-example.md)
shows a tested three-level example with the source program next to its Java
mapping.

This conclusion is about record-by-record hierarchical processing. Where a legacy
step is already a set-based SQL statement, or can safely become one, a single
`INSERT ... SELECT` or `UPDATE` is the better port with either library.

---

## 3. CRUD and native UPSERT without per-table Mapper XML

In plain MyBatis, even routine single-table `INSERT`, `UPDATE`, `DELETE`, and
UPSERT operations require declaring mapper interface methods and maintaining
SQL per table (and per database dialect when targeting more than one RDB).
Ecosystem tools such as MyBatis Generator or MyBatis Dynamic SQL reduce
hand-typing, but they add generated Java/XML artifacts or duplicate table
definitions in Java code. MyBatis-Plus adds generic single-table CRUD as a
third-party extension. None of them derives each database's native
single-statement UPSERT from one shared Schema definition.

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
XML escaping (`&lt;`, `&amp;`, or CDATA) while losing the editor's XML validation.

### How `sqlapp-jdbc` solves it

`sqlapp-jdbc` works cleanly with **either** inline Java text blocks or external
`.sql` files (`jdbc.sqlResource("employee/search.sql")`), with no XML tags, no
`<script>` wrappers, and no `&lt;` / `&amp;` escaping:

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
  that easily drifts out of sync when a `WHERE` condition changes, or add a
  plugin such as PageHelper. In
  `sqlapp-jdbc`, `query.count()` derives the count query automatically (or lets
  you override with `countSql(...)` for CTEs/hints while reusing the same
  bound parameters), `query.stream()` validates driver streaming prerequisites
  before execution, and `query.prepare()` lets unit tests assert the evaluated
  SQL and bind list without executing SQL. Set `Builder.dialect(...)` to run it
  without any database connection.
- **Fail-fast mapping checks and structured failure evidence:** By default,
  MyBatis leaves unmapped fields `null` at runtime; detecting them requires
  setting `autoMappingUnknownColumnBehavior` to `WARNING` or `FAILING`.
  `sqlapp-jdbc` validates entity-to-Schema write mappings eagerly in `build()`.
  When a query runs, every `record` component and writable property must match a
  result column, or the query fails. Write failures attach `WriteResult` /
  `TreeWriteResult` (including transaction outcome `ROLLED_BACK`, `PENDING`, or
  `UNKNOWN`) to `WriteException` / `TreeWriteException`. With
  `SqlappJdbcSpring`, failures caused by a `SQLException` are translated to
  Spring's `DataAccessException`, and the original exception with its result is
  attached as a suppressed exception.

---

## When MyBatis is still the better choice

Being honest about trade-offs helps choose the right tool:

- **Production maturity today:** `sqlapp-jdbc` is experimental (pre-1.0) and
  class/method names may still change before 1.0.
- **Complex join `resultMap` graphs & L2 cache:** If your application relies on
  MyBatis's nested `<association>` / `<collection>` mapping for arbitrary
  multi-table joins, mapper interface proxies, or second-level caching, MyBatis
  is designed for that and `sqlapp-jdbc` does not aim to replicate it.
- **An existing, stable MyBatis application:** If it mostly runs queries and
  single-row writes, the limitations above rarely hurt enough to justify a
  rewrite. This does not extend to choosing MyBatis as the target of a
  [hierarchical legacy migration](#legacy-migration-mybatis-adds-code-the-source-never-had).

## Next steps

- Full API reference and examples: [sqlapp-jdbc SQL client](sqlapp-jdbc.md)
- Copy-pasteable Java snippet: [Practical recipes (Cookbook)](../getting-started/cookbook.md#4-query-upsert-and-write-parentchild-trees-from-java-sqlapp-jdbc)
- Hierarchical batch processing & COBOL migration: [JDBC tree data sessions](jdbc-tree-data-session.md)
