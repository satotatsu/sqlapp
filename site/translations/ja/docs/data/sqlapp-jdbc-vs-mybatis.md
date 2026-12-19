# MyBatisの課題と sqlapp-jdbc の優位点 {#why-sqlapp-jdbc-instead-of-mybatis}

[sqlapp-jdbc SQLクライアント](sqlapp-jdbc.md) · [データ処理](README.md) · [仕様書](../development/sqlapp-jdbc-spec.md)

> **状態：** `sqlapp-jdbc` は試験的（JavaによるSchema宣言とSpring Bootスターターを含む全5段階を実装済み、1.0までにクラス名・メソッド名が変わる可能性があります）。このページでは、`sqlapp-jdbc` の動機となった日々のMyBatis開発の構造的な課題と、`sqlapp-jdbc` がそれをどう改善するか、そしてMyBatisの方が適しているケースを整理します。

MyBatisは実績のあるSQLファーストなライブラリですが、高スループットなバッチ処理、レガシー移行で頻出する親子階層（ヘッダ・明細など）の業務処理、そしてJava 25のモダンなコードベースにおいては、その構造的な制約が定型コードやチューニング用の回避実装を生みやすいという課題があります。

> **レガシーシステムを移行する場合：** 階層レコード処理（COBOL、PL/SQLのカーソルループ、ヘッダ・明細バッチ）の移行先として、MyBatisは適していません。素直に移植するとレコードごとに1文ずつ実行され、速くしようとすると、移行元プログラムにも業務ルールにも存在しないページング・グループ化・バッファリング・フラッシュのコードが必要になります。[レガシー移行](#legacy-migration-mybatis-adds-code-the-source-never-had)を参照してください。

## ひと目でわかる比較 {#summary-at-a-glance}

| 課題 | MyBatis | `sqlapp-jdbc`（試験的） |
|---|---|---|
| 1. JDBCバッチの利用 | 通常のセッションとは別に `ExecutorType.BATCH` の `SqlSession` / `SqlSessionTemplate` が必要。SQLが切り替わるたびに別のバッチになり、生成キーも `flushStatements()` まで取得できない | 同じ `SqlappJdbcClient` 上で `batchInsert`、`batchUpdate`、`batchDelete`、`batchMerge` を直接呼び出せる。`batchSize` を明示でき、結果を `WriteResult` で取得 |
| 2. 親子階層のINSERTとバッチ化 | `parent` ↔ `child` の切り替えで `BatchExecutor` のバッチが分断される。バッチ性能を出すには業務処理を2パスの手動バッファリングへ書き換える必要がある | `insertTree()`、`batchInsertTree()`、`execute()` ツリーセッションにより、素直な親 → 子ループのままテーブル単位のバッチ実行と親の生成キー伝播を自動化 |
| 3. CRUD・UPSERTの定型コード | テーブルごとに `INSERT`、`UPDATE`、`DELETE` やDB固有UPSERTのマッパーメソッドとSQLが必要（コード生成ツールやMyBatis-Plusなどの拡張を追加しない限り） | 共有Schemaモデルに基づき、`insert`、`update`、`updateColumns`、`delete`、`merge`、`batchMerge` をSQL手書きなしで実行（ネイティブ単文UPSERT対応） |
| 4. XML vs Java 15+ テキストブロック | 動的SQL（`<if>`、`<where>`、`<foreach>`）は `.xml` マッパーかアノテーション内の `<script>` XML文字列になり、`&lt;` / `&amp;` のエスケープかCDATAが必要 | Javaのテキストブロック（`jdbc.sql(""" ... """)`）や `.sql` リソースファイルをそのまま利用可能。XML・`<script>`・実体参照エスケープは不要 |
| 5. SQLクライアントでの直接実行 | `#{param}`、`${var}`、`<if>` タグは正しいSQLではないため、DBeaver / psql / SQL*Plusで実行する前に手動で書き換える必要がある | **2-way SQLコメントテンプレート**（`/*if ...*/`、`/*param*/0`）により、サンプル値付きのまま任意のSQLエディターで直接実行できる |
| 6. ページング件数・ストリーミング・事前確認 | 検索SQLとは別に `COUNT` 用SQLを二重管理しがち（PageHelperなどのプラグインを追加しない限り）。ストリーミングもドライバー固有の設定が別途必要 | 1つの `SqlQuery` から `list()`、`count()`、`stream()`（ドライバー前提条件チェック付き）、`prepare()` をすべて利用できる |
| 7. マッピング検証と失敗時の証跡 | 既定では未マッピング列が無視され、項目が静かに `null` のままになる | 書き込み用マッピングは `build()` 時にSchemaと照合。検索結果に列が足りなければ `null` を返さず失敗。書き込み失敗時はトランザクション結果を含む `WriteResult` / `TreeWriteResult` を例外に添付 |

---

## 1. JDBCバッチ利用時の構造的な摩擦 {#1-jdbc-batch-execution-friction}

Javaで数千〜数百万件の登録・更新スループットを出すには、JDBCバッチ（`addBatch` / `executeBatch`）の活用が不可欠です。MyBatisにも `ExecutorType.BATCH` は用意されていますが、実務で安全に使うには以下の落とし穴があります。

- **セッションの分離とトランザクション衝突：** 既定の `SIMPLE` 用 `SqlSessionTemplate` のままバッチ実行はできず、別系統の `ExecutorType.BATCH` 用 `SqlSessionTemplate`（または別 `SqlSession`）を登録する必要があります。MyBatis-Springでは、同一の `@Transactional` メソッド内で先に `SIMPLE` マッパーを1回でも実行した後に `BATCH` の `SqlSessionTemplate` を呼ぶと、`TransientDataAccessResourceException`（`Cannot change the ExecutorType when there is an existing transaction`）が発生します。
- **SQL切り替えによる暗黙のバッチ分断：** MyBatisの `BatchExecutor` は、**連続する同一の `MappedStatement` と同一SQL文字列**だけを1つのバッチにまとめます。間に別の書き込みが挟まるたびに新しい `PreparedStatement` を準備し、別のバッチを始めます。そのため交互の書き込みは多数の小さなバッチに分かれ、最悪の場合は1行ごとの往復になります。しかも、それらのステートメントは `flushStatements()` まですべて開いたままです。同じセッションで `SELECT` を実行すると、溜まっている書き込みはフラッシュされます。
- **生成キーの遅延とダミー件数：** `ExecutorType.BATCH` では `useGeneratedKeys` の値が `flushStatements()` または `commit()` まで確定せず、各呼び出しの戻り値も実際の更新件数ではなく `BatchExecutor.BATCH_UPDATE_RETURN_VALUE`（`-2147482646`）になります。

よくある回避策は、`<foreach>` と `useGeneratedKeys` で組み立てる複数行 `INSERT` です。データベースとドライバーが対応していれば単表では有効ですが、ステートメントのパラメーター数上限に合わせた入力の分割はアプリ側の責任で、親子のキーの詰め替えも手作業のままです。

### 4つの欠陥がひと目で分かる MyBatis + Spring のサンプルコード {#concrete-mybatis-spring-example-showing-all-four-defects}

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

### `sqlapp-jdbc` での改善 {#how-sqlapp-jdbc-solves-it}

`batchInsert`、`batchUpdate`、`batchDelete`、`batchMerge` と通常の検索は、`SqlappJdbcSpring` で構成した同じ `SqlappJdbcClient` のメソッドとして提供され、有効な Spring `@Transactional` の接続をそのまま共有します。別系統の `ExecutorType.BATCH` テンプレートも、ExecutorTypeの衝突もありません。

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

`Order.details` には `@DbChildren` を宣言しておきます。単表の場合は `batchInsert`、`batchUpdate`、`batchDelete`、`batchMerge` を使います。戻り値の `WriteResult` から実行方式、ステートメント実行回数、入力ごとの件数、診断情報をそのまま取得できます。`defaultWhenNull` によって入力ごとにSQL形状が変わる場合も、`sqlapp-jdbc` は境界で決定的にフラッシュして結果に記録します。

> **現在の制約：** 生成キーの読み戻しが必要な表への `batchInsert` がJDBCバッチになるのは、バッチの生成キーを入力に対応付けられるDialect（現在はH2、HSQLDB、MySQL、MariaDB、Informix）か、関連付けたシーケンスから事前に採番できる場合だけです。それ以外では入力ごとに1文を実行し、結果に `PER_ROW_GENERATED_KEYS` と報告します。結果は正しいものの、速くはなりません。ツリー書き込みは別経路で、PostgreSQLの複数行 `INSERT ... RETURNING` など独自の生成キー処理を使います。

---

## 2. 親子階層のINSERTをバッチ化し、業務ロジックを汚さない {#2-parentchild-hierarchical-inserts-without-polluting-business-logic}

受注ヘッダ＋受注明細、請求＋明細、COBOLからの移行案件など、レガシー・基幹系では「親1件と紐づく子複数件」を単位とする処理が頻出します。

MyBatisで素直な親子ループを書くと、`ORDER` と `ORDER_DETAIL` が切り替わるたびに別のバッチになり、さらに親の自動採番 `order_id` もフラッシュ前には取得できないため、**素直なループのままJDBCバッチ化できません**。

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

MyBatisでバッチ性能を出そうとすると、本来書きたい業務処理を **2パスの手動バッファリングコード**（親をN件溜める → 明示フラッシュ → 生成IDを取り出して子に詰め替える → 子を溜めてフラッシュ → 繰り返し）へ書き換える必要があり、業務ロジックに大量のチューニングコードが混入します。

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

### `sqlapp-jdbc` での改善 {#how-sqlapp-jdbc-solves-it-1}

`insertTree` / `batchInsertTree` や `execute(rootType, session -> ...)` を使うと、アプリ側は本来の親子ループだけを書けばよく、親先行のバッチ投入・生成キーの子への自動伝播・子先行の削除を `sqlapp-jdbc` 側が引き受けます。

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

> **現在の制約：** ツリー書き込みの親の生成キーは、identity列とシーケンスに関連付けた列に対応しています。既存行を読みながら更新する型付き走査（`session.select(...)`）は、ルートカーソル、子クエリ、書き込みを1つの接続で実行します。テスト済みのデータベースは[ツリーセッション](sqlapp-jdbc.md#tree-session)を参照してください。

---

## レガシー移行：MyBatisは移行元にないコードを増やす {#legacy-migration-mybatis-adds-code-the-source-never-had}

1節と2節の問題が最も重く響くのは、レガシーシステムの移行です。階層型のCOBOLプログラムやPL/SQLのカーソルループは、親を読み、その子を読み、計算して、レコードをその場で更新します。忠実な移行ではこの構造を保ち、新旧のプログラムを突き合わせてレビューできるようにします。ところがMyBatisでは、次のどちらかの望ましくない移植を選ぶことになります。

| MyBatisでの移植 | 起きること |
|---|---|
| 移行元のループを保つ | 親ごとに `SELECT` が1回、レコードごとに `UPDATE` が1回。大量バッチではネットワーク往復だけで処理時間枠を超えかねない |
| 速くする | ページング、親キーでのグループ化、書き込みバッファ、フラッシュを中心にループを組み直す |

次は、READYの受注に金額を付けるバッチの「速い版」です。`extra` と付けた行はMyBatisとJDBCの都合だけで存在し、移行元プログラムに対応する処理はありません。これとは別に、4つのステートメントのマッパーSQLも書く必要があります。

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

この余計なコードは、見た目の問題ではなく移行リスクです。

- **移行元までたどれない：** 新旧を突き合わせるレビュー担当者は、どの仕様書にもないページング・グループ化・バッファリングに行き当たります。
- **独自の不具合を持ち込む：** ページングキーの誤り、フラッシュ漏れ、バッファへの追加漏れがあると、業務ルールをすべて正しく移植していても結果が変わります。
- **プログラムごとに繰り返される：** 階層処理のプログラムごとに少しずつ違う実装が必要で、3階層になればグループ化とバッファリングがもう一段増えます。

同じバッチを `sqlapp-jdbc` で書くと、コメントに示したとおり移行元プログラムのループがそのまま残ります。それでも子の読み込みと書き込みは、親のバッチ単位にまとめて実行されます。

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

**したがって、階層処理を含むレガシー移行の移行先として、MyBatisは推奨しません。** 移植すべきコードは業務ルールであり、手書きのバッチ制御層ではありません。[階層型 COBOL 処理を Java に移植](jdbc-tree-data-cobol-migration-example.md)では、テスト済みの3階層の例を、移行元プログラムとJavaの対応とあわせて示しています。

この結論は、レコード単位の階層処理についてのものです。移行元の処理がすでに集合ベースのSQLである場合や、安全にそう書き換えられる場合は、どちらのライブラリでも、1文の `INSERT ... SELECT` や `UPDATE` にするほうが適しています。

---

## 3. テーブルごとのマッパーとCRUD/UPSERT用SQLを不要にする {#3-crud-and-native-upsert-without-per-table-mapper-xml}

標準のMyBatisでは、定型的な単表の `INSERT`、`UPDATE`、`DELETE`、UPSERTであっても、テーブルごとにマッパーインターフェースのメソッドとSQLを用意し保守する必要があります（複数RDB対応時は方言ごとのSQLも増えます）。MyBatis Generator や MyBatis Dynamic SQL を使えば手書き量は減らせますが、生成されたJava/XMLや、Javaコード内で重複するテーブル定義の管理が増えます。MyBatis-Plusは、サードパーティーの拡張として汎用の単表CRUDを追加します。いずれも、1つの共有Schema定義から各DBのネイティブ単文UPSERTを導出するものではありません。

### `sqlapp-jdbc` での改善 {#how-sqlapp-jdbc-solves-it-2}

`sqlapp-jdbc` は sqlapp 共通の **Schemaモデル**（テーブル、列、主キー、一意制約、identity・生成列）をそのまま利用します。エンティティクラスを登録すれば、CRUD用SQLを手書きせずに型安全な書き込みとネイティブUPSERTを実行できます。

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

`merge()` / `batchMerge()` は、競合しやすい `SELECT` 後の `INSERT` フォールバックではなく、各Dialectのネイティブ単文UPSERT（PostgreSQL 15+・Oracle 10g+・SQL Server 2008+・H2 2.x・HSQLDB 2.x の `MERGE`、PostgreSQL 9.5–14 の `INSERT ... ON CONFLICT ... DO UPDATE`、MySQL の `INSERT ... ON DUPLICATE KEY UPDATE`）を実行します。

---

## 4. XMLではなくJava 15+のテキストブロックで書ける {#4-java-15-text-blocks-instead-of-xml-mappers}

MyBatisはJava 15のテキストブロック（`"""..."""`）より前に設計されたため、動的SQLはXML（`<if>`、`<where>`、`<foreach>`）が前提です。`@Select` / `@Insert` アノテーションにテキストブロックを書くこともできますが、動的SQLを含める場合はJava文字列の中に `<script>...</script>` でXMLを埋め込むことになり、エディターのXML検証を失ったまま `&lt;`・`&amp;` のエスケープ（またはCDATA）が残ります。

### `sqlapp-jdbc` での改善 {#how-sqlapp-jdbc-solves-it-3}

`sqlapp-jdbc` はJavaのテキストブロックでも外部の `.sql` ファイル（`jdbc.sqlResource("employee/search.sql")`）でも同じ記法で書け、XMLタグ・`<script>`・`&lt;` / `&amp;` エスケープは一切不要です。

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

## 5. SQLをそのまま実行できる（2-way SQL） {#5-sql-that-runs-as-is-in-any-sql-client-2-way-sql}

MyBatisのSQLテンプレートは `#{param}`、`${var}`、`<if test="...">` などのXML要素を含むため、そのままでは正しいSQLになりません。DBeaver、DataGrip、`psql`、SQL*Plus などで実行計画の確認やチューニングを行うたびに、XMLタグを外してパラメーターを手動で書き換える手間がかかります。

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

### `sqlapp-jdbc` での改善 {#how-sqlapp-jdbc-solves-it-4}

`sqlapp-jdbc` は **2-way SQLコメントテンプレート**（`/*if ...*/`、`/*end*/`、`/*param*/defaultLiteral`）を採用しています。条件分岐もパラメーター名もすべて標準SQLのコメント内に収まり、直後にサンプル値が置かれているため、同じSQLをそのままSQLクライアントで実行・`EXPLAIN` でき、Java実行時は安全なJDBCバインドとして評価されます。

---

## 6. 5点に加えたその他の優位点 {#6-additional-advantages-beyond-the-five-points}

- **1つのクエリから `list()`、`count()`、`stream()`、`prepare()` をそのまま利用：** MyBatisでは一覧画面のページング用に別立ての `countBy...` SQLを書き、`WHERE` 条件の変更時に検索SQLと乖離しがちです（避けるにはPageHelperなどのプラグインを追加します）。`sqlapp-jdbc` では `query.count()` が元のクエリから件数SQLを自動導出し（CTEやヒントがある場合は `countSql(...)` で同一パラメーターのまま上書き可能）、`query.stream()` は実行前にドライバーのストリーミング前提条件を検査し、`query.prepare()` によりSQLを実行せずに評価後SQLとバインド値を単体テストできます。`Builder.dialect(...)` を指定すれば、データベース接続も不要です。
- **事前マッピング検証と構造化された失敗証跡：** MyBatisの既定では、未マッピングのフィールドは実行時に `null` のままになり、検出するには `autoMappingUnknownColumnBehavior` を `WARNING` か `FAILING` に設定する必要があります。`sqlapp-jdbc` は、書き込み用のエンティティとSchemaの対応を `build()` 時に検証します。クエリの実行時には、`record` の全コンポーネントと書き込み可能な全プロパティに一致する結果列を要求し、足りなければ失敗します。書き込み失敗時は、`WriteException` / `TreeWriteException` にトランザクション結果（`ROLLED_BACK`、`PENDING`、`UNKNOWN`）を含む `WriteResult` / `TreeWriteResult` を添付します。`SqlappJdbcSpring` では、`SQLException` に起因する失敗はSpringの `DataAccessException` に変換され、結果を持つ元の例外はsuppressed例外として添付されます。

---

## MyBatisの方が適しているケース {#when-mybatis-is-still-the-better-choice}

トレードオフを明確にしたうえで選択することが重要です。

- **現時点での本番実績と安定性：** `sqlapp-jdbc` は試験的（1.0未満）であり、1.0までにクラス名・メソッド名が変わる可能性があります。
- **複雑な多表JOINの `resultMap` や2次キャッシュ：** 任意の多表JOINに対するネストした `<association>` / `<collection>` マッピング、マッパーインターフェースのプロキシ、2次キャッシュを重視する場合は、それを目的に設計されたMyBatisが適しています（`sqlapp-jdbc` はこれらを複製する方針ではありません）。
- **安定稼働中の既存MyBatisアプリケーション：** 検索と1件ずつの書き込みが中心なら、上記の制約が書き換えに見合うほど問題になることはまれです。ただし、[階層処理を含むレガシー移行](#legacy-migration-mybatis-adds-code-the-source-never-had)の移行先としてMyBatisを選ぶ理由にはなりません。

## 次に読むもの {#next-steps}

- APIリファレンスと詳細例：[sqlapp-jdbc SQLクライアント](sqlapp-jdbc.md)
- コピペ用の短いJavaレシピ：[実践レシピ集（Cookbook）](../getting-started/cookbook.md#4-query-upsert-and-write-parentchild-trees-from-java-sqlapp-jdbc)
- 階層バッチ処理とCOBOL移行例：[JDBCツリーデータセッション](jdbc-tree-data-session.md)
