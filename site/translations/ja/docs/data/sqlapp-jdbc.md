# sqlapp-jdbc SQLクライアント {#sqlapp-jdbc-sql-client}

[データ処理](README.md) · [仕様書](../development/sqlapp-jdbc-spec.md)

状態：試験的。[仕様書](../development/sqlapp-jdbc-spec.md#delivery-and-acceptance)の全5段階
（SQLテキストとリソース、型付き読み取り、件数取得、ストリーミング、事前評価、
Schemaに基づくCRUD、ネイティブUPSERT、バッチ、Spring連携、オブジェクトツリーの挿入と
型付き走査を備えたツリーセッション、[JavaによるSchema宣言](../gradle-plugin/java-schema.md)、
[Spring Bootスターター](#spring-boot)）を実装済みです。
クラス名とメソッド名は1.0までに変わる可能性があります。

`sqlapp-jdbc` は、既存の[コメントテンプレート構文](jdbc-sql.md)で書いた通常のSQLを実行し、
行をレコード、引数なしコンストラクターを持つクラス、または1列のスカラー値にマッピングします。
依存するのは `sqlapp-core` と、使用するデータベースのダイアレクトモジュールだけです。

## MyBatisとの比較 {#compared-with-mybatis}

`sqlapp-jdbc` は現在も試験的・1.0未満のため、成熟したマッパーであるMyBatisをそのまま置き換えるものではありません。
一方で、SQLファーストなJava開発チームにとってより簡潔で安全に扱えるよう次の点を重視しています。

| 観点 | 一般的なMyBatisのワークフロー | `sqlapp-jdbc`（試験的） |
|---|---|---|
| 動的SQL | XMLマッパーのタグ（`<if>`、`<where>`、`<foreach>`）やJava SQLビルダー。SQLクライアントでそのまま実行できない | **2-way SQLコメントテンプレート**（`/*if ...*/`、`/*param*/0`）。サンプル値付きのままSQLエディターで直接実行できる |
| 件数取得・ストリーミング・事前確認 | 別立ての`COUNT`クエリ、独自の`ResultHandler`、バインド済みSQL確認のための外部ログ設定 | 同じ`SqlQuery`から**`count()`、`stream()`、`prepare()`**を呼び出せ、ストリーミング前にドライバー前提条件を検査する |
| マッピングと定型コード | マッパーインターフェースに加え、XMLの`resultMap`やCRUD向けコード生成 | Javaの`record`やクラスへ自動マッピングし、オブジェクト書き込みは`build()`時に検証する |
| CRUDとネイティブUPSERT | テーブルごとに`<insert>` / `<update>` / `<delete>`やDB固有の`MERGE` SQLを手書き | 共有Schemaモデルに基づく**Schema連携CRUDとネイティブ単文の`merge()` / `batchMerge()`**（`MERGE`、`ON CONFLICT`、`ON DUPLICATE KEY UPDATE`） |
| 親子テーブルへの書き込み | 親のINSERT、生成キーの詰め替え、子のループ（またはN+1の子クエリ）を手動実装 | **`insertTree()`と`execute()`ツリーセッション**が親の生成キーを子へ自動伝播し、メモリ使用量を抑えたルート単位バッチで階層を走査・更新する |

MyBatisが備えていて `sqlapp-jdbc` が意図的に持たない機能として、
マッパーインターフェースのプロキシ、2次キャッシュ、任意の多表JOINに対する`<association>` / `<collection>`の`resultMap`ネストがあります。

JDBCバッチ、親子ツリーのINSERT、XMLとテキストブロックの比較、2-way SQLの図解付き詳細解説は
[MyBatisの課題と sqlapp-jdbc の優位点](sqlapp-jdbc-vs-mybatis.md)を参照してください。

## 行の読み取り {#reading-rows}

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

クライアントの作成時にはSQLもメタデータアクセスも行いません。ダイアレクトは初回使用時に
ドライバーのメタデータから解決します。省略したい場合は `Builder.dialect(...)` を指定します。
クライアントはスレッドセーフです。`SqlStatement` ビルダーは実行ごとのローカルな値で、
`query(...)` で不変の `SqlQuery` に固定されます。

| 呼び出し | 結果 |
|---|---|
| `list()` | すべての行。0行なら空のリスト |
| `optional()` | 0行または1行。それより多いと `IncorrectResultSizeException` |
| `single()` | ちょうど1行 |
| `stream()` | 遅延して進むストリーム。必ずクローズする |
| `count()` | 1つの件数SQL。[件数取得](#counts)を参照 |
| `prepare()` / `prepareCount()` | SQLを実行せずに、評価後のSQLと順序付きバインドを返す |

各呼び出しは、`query(...)` で固定したパラメーターでテンプレートを1回評価します。
list、count、streamはそれぞれ別のSQLです。結果の一貫性が必要な場合は、明示的な
トランザクションとデータベースの分離レベルを使用してください。

## パラメーター {#parameters}

- 参照されるパラメーターはすべて指定する必要があります。`/*if*/` 条件だけで使うものも含みます。
  `null` も指定された値として扱います。指定がない名前は失敗し、
  `SqlTemplateException#getMissingParameters()` で確認できます。使われないパラメーターは許可されます。
- List、Set、Map、配列はクエリー定義時にコピーされます。
- `InputStream` と `Reader` は1回しか読めないため `param` では拒否されます。
  呼び出しごとに新しい値を作るには `paramSupplier(name, supplier)` を使います。
  サプライヤーが返したクローズ可能な値は、テンプレートで使われなくても、呼び出しの後に閉じます。
- スカラー値はJDBCバインドになります。識別子やSQLの置換は既存テンプレートの意味のままで、
  信頼できるSQL構造にだけ使ってください。

## 結果のマッピング {#result-mapping}

列ラベルは、次の順でレコードのコンポーネントまたはプロパティにマッピングされます：
明示的な `mapColumn(label, property)`、完全一致、snake_caseからcamelCaseへの変換
（`employee_id` から `employeeId`）、最後に一意な大文字小文字無視の一致。

- すべてのレコードコンポーネントと書き込み可能なプロパティに列が必要です。SQLの別名、
  `mapColumn`、またはクラスのプロパティなら `excludeProperty(name)` を使います。
- 余分な列は無視されます。重複したラベルや、2つの列が1つのプロパティに対応する場合は失敗します。
  別名で解消してください。
- プリミティブ型への SQL `NULL` は失敗します。値は共通の[値コンバーター](converters.md)で変換し、
  `java.time` 型はまずドライバーの型指定 `getObject` を使います。
- `String.class` や `Long.class` のようなスカラー型はちょうど1列が必要で、
  `mapColumn` と `excludeProperty` は指定できません。
  それ以外の生成方法には `RowMapper` を指定します。

## SQLリソース {#sql-resources}

```java
var jdbc = SqlappJdbcClient.builder(dataSource).resourceRoot("sql").build();
var query = jdbc.sqlResource("employee/search.sql")
    .param("departmentId", departmentId)
    .query(EmployeeSummary.class);
```

パスはクライアントのクラスローダー上で `resourceRoot` の下にそのまま使われます。拡張子や
ダイアレクト別のファイルは推測しません。解析済みリソースはクライアントとダイアレクトごとに
キャッシュされます。開発中は `cacheSqlResources(false)` で無効にできます。`include` 指示の
解決には `includeRegistry(...)` を使います。

## 件数取得 {#counts}

`count()` は、評価後の検索結果の行数を `long` で返します。DISTINCT、GROUP BY/HAVING、結合、
UNION/UNION ALL の意味は保たれ、1行を返す集約クエリーは1件と数えます。明示的な `LIMIT`、
`OFFSET`、`TOP`、`FETCH` 句は保持されます。行マッパーは呼ばれず、検索結果の行も読みません。

明示的な件数SQLがない場合は、評価後のSQLを導出表で包みます
（`SELECT COUNT(*) FROM (...) sqlapp_count`）。バインドパラメーターも行数制限もない外側の
`ORDER BY` は削除し、それ以外は残します。バインドの並びは変わりません。

| ダイアレクト | 包み方 |
|---|---|
| PostgreSQL、MySQL、MariaDB、CockroachDB、YugabyteDB、H2、HSQLDB、SQLite、DuckDB、Firebird、Informix、SAP HANA | 導出表の別名付きで `COUNT(*)` |
| Oracle | インラインビューの別名付き（`AS` なし）で `COUNT(*)` |
| SQL Server | `COUNT_BIG(*)`。`TOP`/`OFFSET` なしで残る `ORDER BY` と名前のない列は拒否 |
| Db2 | 導出表の別名付きで `COUNT_BIG(*)` |
| その他 | 未対応。明示的な件数SQLを使う |

実行テストの対象は H2、HSQLDB、SQLite、DuckDB、PostgreSQL 17、MySQL 8.4、MariaDB 11.8、
CockroachDB 25.4、YugabyteDB、Oracle 23ai、SQL Server 2022、Db2 11.5、Firebird 5.0、
Informix 14.10、SAP HANA 2.0 です。

CTE、複数文、`SELECT ... INTO`、ロックや `FOR` 句、オプティマイザーヒント、射影の名前の重複、
括弧などの不整合があるSQLは、SQLを実行する前に自動変換を拒否します。理由は
`CountQueryException#getStructure()` で分かります。その場合は完全な件数SQLを指定します。
指定した件数SQLが優先され、同じパラメーターを使います。`list()` と `stream()` は検索SQLのままです。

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

件数の結果は、ちょうど1行・1列で、NULLでない整数の非負値かつ `long` の範囲内でなければ失敗します。

## ストリーミング {#streaming}

```java
try (Stream<EmployeeSummary> rows = jdbc.sqlResource("employee/search.sql")
        .param("departmentId", departmentId)
        .fetchSize(500)
        .query(EmployeeSummary.class)
        .stream()) {
    rows.forEach(this::process);
}
```

- 必ず try-with-resources を使います。終端操作、`findFirst()`、`limit()`、例外ではJavaの
  ストリームはクローズされません。`close()` は何度呼んでも安全です。EOFや読み取り・マッピングの
  失敗でもリソースは解放されます。
- 結果は前方専用・読み取り専用です。`fetchSize` の既定値は500で、行数の上限ではなく
  ドライバーへのヒントです。ストリームは逐次処理専用で、開いたスレッドで消費する必要があります。
- データソースから作ったクライアントは、ストリームの間、自動コミットを無効にした専用接続を保持し、
  読み取り範囲をロールバックで終えて自動コミットを元に戻してから接続を返します。何もコミットしません。
- 借用した接続（`SqlappJdbcClient.builder(connection)`）は、コミット・ロールバック・クローズ・
  設定変更を一切しません。ストリームをクローズするまで、その接続で他のSQLを実行しないでください。

既知のドライバーの前提条件は、SQLを実行せずに実行前に確認します。選ばれたモードは
`client.streamingProfile()` で確認できます。

| ドライバー | モードと前提条件 |
|---|---|
| PostgreSQL pgJDBC | カーソルフェッチ。借用した接続は自動コミットを無効にしておく |
| MySQL Connector/J | `useCursorFetch=true` が必要。または `StreamingMode.MYSQL_ROW_BY_ROW` を選ぶ |
| SQL Server | アダプティブ応答バッファリング。`responseBuffering=full` は拒否 |
| Oracle | 前方専用フェッチ |
| H2、HSQLDB、その他 | 遅延マッピング。ドライバー側のバッファ量の上限は保証しない |

これらのモードはドライバーのドキュメントに従っています。ストリーミングの結果は、H2、HSQLDB、PostgreSQL 17、
MySQL 8.4（カーソルフェッチ）、Oracle 23ai、SQL Server 2022でテストしています。ドライバーのメモリ使用量は測定していません。

## オブジェクトの書き込み {#writing-objects}

オブジェクトの書き込みには、テーブルのSchemaモデルと、Java型ごとに登録したマッピングが必要です。
クライアントが自分でメタデータを読んだりDDLを実行したりすることはありません。Schema XMLや
エクスポートなどからSchemaを明示的に読み込み、ビルダーに渡してください。マッピングは `build()` で
コンパイルと検証を行います。

```java
var jdbc = SqlappJdbcClient.builder(dataSource)
    .schema(catalog)
    .register(Employee.class, OrderLine.class)
    .build();
```

型は `@DbTable` で指定したテーブル、または単純名をスネークケースにした名前のテーブル
（`OrderLine` なら `order_line`）に対応します。各フィールドは同名の列またはスネークケースにした名前の列に
対応し、`@DbColumn("employee_name")` で上書き、`@DbTransient` で除外できます。名前はまず完全一致で探し、
次に大文字小文字を区別しない一意な一致で探します。テーブルや列が曖昧または見つからない場合は
`build()` で失敗します。主キーはSchemaの定義が正です。`@DbId` は省略でき、指定する場合はその列と
完全に一致する必要があります。マッピングはすべてのキー列を含む必要があります。identity列はデータベースが
生成する値として扱い、それ以外の生成列は `@DbGenerated` で示します。プログラムで指定する場合は
`EntityMapping.of(Employee.class).table("staff").column("name",
"staff_name")` を使い、アノテーションより優先されます。

### 挿入と生成値 {#insert-and-generated-values}

```java
var employee = new Employee(null, "E1", "Alice");
WriteResult<Employee> result = jdbc.insert(employee);
Long id = employee.getId();
```

生成されるプロパティはnullにしておきます（ラッパー型を使ってください）。値はJDBCの生成キーで読み取り、
変更可能なエンティティに書き戻し、結果にも保持します。レコードは変更しないので、
`result.generatedValuesOf(record)` で値を取得します。生成されるプロパティに値を指定した場合は、
`WriteOptions.defaults().preserveGeneratedValues()` を設定しない限り拒否します。

`Column.setSequenceName` を設定した列も、生成される列として扱います。`insert`、`batchInsert`、ツリーの挿入は、
INSERTの前にシーケンスから値を取得するので、テーブル側にその列の既定値は要りません。テスト済みのデータベースは、PostgreSQL 17、
CockroachDB、YugabyteDB、Oracle、SQL Server 2022、Db2、Informix、SAP HANA、H2、HSQLDB、DuckDBです。
シーケンス名は、大文字と小文字も含めて、データベースに保存されている名前として扱います。MariaDBやFirebirdなど、
ダイアレクトがこの機能に対応していない場合は、シーケンスを使う既定値が列に必要で、ツリーの挿入ではこの列に値を設定できません。

SQL Serverで識別列の値を指定するには `SET IDENTITY_INSERT` が必要です。クライアントは、必要な文の前後だけでこれをONにし、
失敗した場合も含めてOFFに戻します。1つのセッションでONにできるテーブルは1つだけで、クライアントからはその状態が見えません。
そのため、クライアントが所有しない接続（`builder(connection)` やSpring）では書き込みを拒否します。セッションでONにしていないことを
`identityInsertInitiallyOff()` で宣言すれば書き込めます。OFFに戻せなかった場合は `SESSION_STATE` で失敗します。
このとき、所有する接続は破棄しますが、借りた接続は呼び出し側で破棄してください。

nullのプロパティはSQLのNULLを挿入します。代わりに列のデフォルト値を使うには、
`useDatabaseDefault("note")`（すべての入力でその列を省略）または
`defaultWhenNull("note")`（値がnullの入力だけ省略）を使います。

### 更新と削除 {#update-and-delete}

`update(entity)` は、マッピングしたキー以外のすべての列をnullも含めて書き込む全状態の更新で、
主キーのすべての列で行を特定します。差分更新ではなく、マッピングしていない書き込み可能な列がある場合は
拒否します。指定したプロパティだけを書き込むには `updateColumns(entity, "name")` を使います。
`delete(entity)` は主キーで行を特定します。キーの一部がnullの場合は、SQLを実行する前に失敗します。
主キーの変更と楽観的ロックはサポートしません。集合に対する更新や削除にはSQLを使ってください。

影響行数は入力ごとに報告します。0件は正常に完了した結果で、エラーではなく、行が存在しないことの
証明でもありません。一致した行ではなく変更された行を数えるドライバーは、値が変わらない行に0を返します。
JDBCの `SUCCESS_NO_INFO` は不明のまま扱います。キーによる書き込みで2行以上に影響した場合は失敗します。
入力ごとに影響行数がちょうど1行であることを求めるには `WriteOptions.defaults().expectOne()` を設定します。

### マージ（UPSERT） {#merge-upsert}

`merge(entity)` と `batchMerge(entities)` は、ダイアレクトのネイティブな単一文UPSERTで、主キー
または `matchKey("code")` によって挿入または更新します。指定する照合キーは一意制約の列と一致する必要が
あります。照合キーの値はすべて非nullでなければなりません。生成キーを持つ新しい行には `insert` を使ってください。

| データベース | 方式 |
|---|---|
| H2 2.x、HSQLDB 2.x、DuckDB 1.4以降 | `MERGE` |
| PostgreSQL 9.5〜14、CockroachDB、YugabyteDB | `INSERT ... ON CONFLICT ON CONSTRAINT ... DO UPDATE` |
| PostgreSQL 15以降 | `MERGE` |
| SQLite 3.24以降 | `INSERT ... ON CONFLICT (columns) DO UPDATE` |
| MySQL、MariaDB | `INSERT ... ON DUPLICATE KEY UPDATE` |
| Oracle 10g以降 | `MERGE` |
| SQL Server 2008以降 | `MERGE ... WITH (HOLDLOCK)` |
| Db2、Firebird 2.1以降、Informix、SAP HANA | `MERGE` |

それ以外のダイアレクトや古いバージョンは拒否します。SELECTしてからINSERTする方式や、UPDATEしてから
INSERTする方式への代替はありません。`MERGE` は、別のトランザクションが同じキーを同時に挿入すると
一意制約違反になることがあり、クライアントは再試行しません。MySQLとMariaDBはテーブルのいずれかの一意キーで
照合するため、一意キーが複数あるテーブルではマージを拒否します。マージは生成値を報告しません。
通常のビルドではH2とHSQLDB、任意実行のDockerテスト（`:sqlapp-core-dialect-test:dockerTest`）では
SQLite、DuckDB、PostgreSQL 17、MySQL 8.4、MariaDB 11.8、CockroachDB 25.4、YugabyteDB、
Oracle 23ai、SQL Server 2022、Db2 11.5、Firebird 5.0、Informix 14.10、SAP HANA 2.0 で実行をテストしています。

### バッチ {#batches}

`batchInsert`、`batchUpdate`、`batchDelete`、`batchMerge` は、`batchSize` 件（既定は500件）ずつの
JDBCバッチを入力順に、1つのトランザクションで実行します。バッチサイズがコミット間隔になることは
ありません。`defaultWhenNull` を使うと入力ごとにSQLの形が変わることがあり、変わるたびにバッチを
送信します。ダイアレクトがバッチの生成キーを入力に対応付けられない場合、その入力は1件ずつ実行し、
結果にその旨を記録します。結果には方式、文の実行回数、入力ごとの件数、診断情報が含まれます。

### トランザクション {#transactions}

| クライアント | 動作 |
|---|---|
| `builder(dataSource)` | 呼び出しごとに専用の接続で独自のトランザクションを実行します。成功時はコミット、失敗時はロールバックし、結果は `COMMITTED` です |
| `builder(connection)` | 呼び出し元の接続は自動コミットを無効にしておく必要があります。クライアントはコミットもロールバックもせず、結果は `PENDING` です。失敗した場合は呼び出し元がロールバックします |
| `SqlappJdbcSpring.builder(dataSource)` | 書き込みは、同じデータソースの有効な読み書き可能なSpringトランザクション内で実行する必要があり、Springがトランザクションを終えるまで `PENDING` です |

失敗すると `WriteException` を送出します。`getReason()` は失敗の理由を、`getResult()` は失敗までに
実行したエントリとトランザクションの結果を返します。

クライアントが所有する接続で、トランザクションの終わり方を確認できない場合（ロールバックまたは
コミットが失敗し、結果が `UNKNOWN` の場合）、auto-commit は戻しません。戻すと保留中の書き込みが
コミットされるためです。代わりに `Connection.abort` で接続を破棄し（プールからも除外されます）、
解放します。自動コミットの復元に失敗した場合も同じです。書き込みの完了後に接続の復元や解放が失敗した場合は `CLEANUP_FAILED` となり、
`getResult()` には `COMMITTED` などの結果が残ります。

### Spring {#spring}

`sqlapp-jdbc-spring` モジュール（Spring Framework 7.1.1でテスト）は `DataSourceUtils` で接続を取得するので、
クライアントは `@Transactional` メソッド、`TransactionTemplate`、`JdbcTemplate` と同じ接続とトランザクションを
共有します。トランザクション内で開いたストリームは、そのトランザクション内で閉じてください。
`SQLException` が原因の失敗はSpringの `DataAccessException` に変換するので、Springの既定のロールバック規則が
適用されます。元のsqlapp-jdbcの例外は、結果を含めて抑制例外として付きます。

```java
var jdbc = SqlappJdbcSpring.builder(dataSource)
    .schema(catalog)
    .register(Employee.class)
    .build();
```

### Spring Boot {#spring-boot}

`sqlapp-jdbc-spring-boot-starter`（Spring Boot 4.2.1でテスト）を使うと、Springのトランザクションに参加する
`SqlappJdbcClient` を注入できます。SQLの実行だけなら設定は不要です。オブジェクトの書き込みには、Schemaとエンティティの型を指定します。

```properties
sqlapp.jdbc.schema-locations=classpath:schema.xml
sqlapp.jdbc.entities=com.example.Employee,com.example.OrderLine
```

| 任意の設定 | 意味 |
|---|---|
| `sqlapp.jdbc.resource-root` | SQLリソースのパスに付けるクラスパス上の接頭辞 |
| `sqlapp.jdbc.enabled` | `false` にするとクライアントを作りません |
| `SqlappJdbcClientCustomizer` のBean | コンバーターの追加など、クライアントのビルダーを変更します |

独自の `SqlappJdbcClient` を定義した場合と、DataSourceが複数あってprimaryがない場合、スターターはクライアントを作りません。
後者では `SqlappJdbcSpring.builder(dataSource)` でクライアントを定義してください。アプリケーションの起動時に、
クライアントのために接続を開くこと、メタデータを読むこと、DDLを実行することはありません。

## オブジェクトツリー {#object-trees}

ツリーは、ルートの型とその下にある子の型からなります。各子は、Schemaモデルの外部キーの
ちょうど1つで親とつながります。子は、親の `@DbChildren` コレクションで宣言します。
親にコレクションがない場合は `EntityMapping.of(Order.class).child(OrderNote.class)` で宣言します。
子テーブルから親への外部キーが複数ある場合は、`@DbChildren(foreignKey = "fk_line_order")` で
1つを指定します。1つのテーブルはツリーに1回だけ現れることができ、子の型はすべて登録が必要です。
ツリーの書き込みは全列を挿入するため、ツリーの各型は、親から補われる外部キー列を除く
書き込み可能な全列をマッピングする必要があります。生成値として扱えるのは、IDENTITY列と、
シーケンスを使う列（`Column.setSequenceName`）です。

### ツリーの挿入 {#inserting-a-tree}

```java
var order = new Order("alice", new OrderDetail("pen", 2), new OrderDetail("ink", 1));
TreeWriteResult result = jdbc.insertTree(order);
Long orderId = order.getOrderId();
```

`insertTree(root)` と `batchInsertTree(roots)` は、親を子より先に挿入します。
生成された親のキーは子の行に伝播し、プロパティがnullの可変エンティティに書き戻されます。
レコードは変更されないため、値は `result.generatedValuesOf(record)` で読み取ります。
生成キーと外部キーはnullのままにしてください。値を指定した外部キーは親のキーと一致する必要があります。
子コレクションがnullなら子は挿入されません。同じインスタンスは1回しか現れることができません。
`WriteOptions.defaults().batchSize(n)` は、まとめてバッファーし実行するルートの数を決めます。
コミット間隔を決めるものではありません。

### ツリーセッション {#tree-session}

`execute(rootType, session -> ...)` は、1つのツリーを対象とする `EntitySession` を渡して
コールバックを実行し、その後、登録された内容をすべて1つのトランザクションで実行します。
`newEntity(supplier)` は新しいルートを、`newEntity(parent, supplier)` は子を登録します。
エンティティには `newEntity` が戻った後で値を設定できます。次のルートを始めると前のルートは
封印されます。その時点の値が取り込まれ、それ以降の変更は書き込まれません。
コールバックの中で生成キーが使えることを前提にしないでください。また、サプライヤーの中で
セッションを使わないでください。

```java
jdbc.execute(Order.class, session -> {
    Order order = session.newEntity(Order::new);
    order.setCustomer("alice");
    OrderDetail detail = session.newEntity(order, OrderDetail::new);
    detail.setProduct("pen");
});
```

セッションは既存の行を走査することもできます。`select(Order.class, sql,
parameters)` はルートのクエリーを登録し、`select(OrderDetail.class)` はSchemaモデルを使って
ルートのバッチごとに子を読み取ります。SQLを指定しない場合、ルートのクエリーはテーブル全体を
主キーの順に読み取ります。select はすべて最初の `next` または `newEntity` より前に登録し、
選択した型の祖先もすべて選択してください。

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

`next(type)` はその型のカーソルを進めます。子のカーソルは、親の現在行の子を列挙します。
`getEntity(type)` はカーソルが動くまで同じインスタンスを返し、現在行がない場合は失敗します。
選択した行は、マークした場合にだけ書き込まれます。

| 呼び出し | 効果 |
|---|---|
| `update(entity)` | マッピングされたキー以外の列をUPDATEします。値は封印時点のエンティティの値です |
| `update(original, replacement)` | レコード用です。置き換え後のキー以外の値でUPDATEします。値は呼び出した時点で取り込みます |
| `delete(entity)` | 元の主キーでDELETEします |
| `newEntity(parent, supplier)` | 選択した行の下に新しい子をINSERTします |

カーソルを進めると、離れるエンティティとその子孫が封印されます。そのため、子を走査している間も
親は編集できます。封印されたエンティティにはマークできません。また、ルートのバッチを実行し終えると
セッションはそのエンティティを保持しなくなるため、メモリはルートのバッチサイズに比例し、行数には
比例しません。それでも、アプリケーションがまだ保持している作成済みのインスタンスは、再び登録すると
検出して拒否します。主キーと親との関係を表す列は
変更できません。子のDELETEは、マークの順序に関係なく親のDELETEより先に実行されます。
子が暗黙に削除されることはないため、外部キーが親の削除を拒否することがあり、そのSQLの失敗は
そのまま報告されます。削除のマークが付いたエンティティの下では、更新も追加もできません。列を省いたクエリーの行は読み取り専用で、走査はできますが更新はできません。
ルートの型を選択している間は、新しいルートを作れません。

型付き走査は、同一トランザクション接続での親子クエリーとバッチ書き込みを
`JdbcTreeDataSession` に委譲します。通常のビルドではH2とHSQLDBで、任意実行のDockerテストでは
SQLite、DuckDB、PostgreSQL 17、MySQL 8.4、MariaDB 11.8、CockroachDB 25.4、YugabyteDB、
Oracle 23ai、SQL Server 2022、Db2 11.5、Firebird 5.0、Informix 14.10、SAP HANA 2.0 で検証しています。検出されたドライバープロファイルは
`result.getDiagnostics()` に記録されます。

MySQL Connector/Jでの走査には、接続の `useCursorFetch=true` が必須です。ない場合はドライバーがルート行を全件メモリに保持してしまうため、
クエリの実行前に `UNSUPPORTED` で失敗します。MariaDBのドライバーは、最初の子読み取りまたは書き込みの時点で残りのルート行をメモリに読み込みます。
ルートの件数が非常に多い場合は、ルートクエリの範囲を絞り、`execute` を複数回に分けてください。

SQL Serverでは、ルートクエリだけが静的サーバーカーソルを使います。設定は不要です。残りのルート行はメモリに載りませんが、開くときにルートの結果をtempdbへコピーします。
どのデータベースでも、ルート1バッチ分の子孫はすべてメモリに保持します。1件のルートに子孫が多い場合は、`batchSize` を小さくしてください。

トランザクションは[トランザクション](#transactions)の表に従います。借りた接続やSpringの
トランザクションでは `PENDING` のままです。失敗すると `TreeWriteException` が送出され、
`getResult()` に実行の証跡が入ります。コールバック自身が送出した例外は、所有している
トランザクションをロールバックした後、そのまま伝播します。

## 失敗時の扱い {#failures}

失敗はすべて非チェック例外 `SqlappJdbcException` のサブクラスで、SQLの出所
（`text` または `resource:<path>`）を示します。JDBCの失敗は `SQLException` を原因として保持します。
後始末の失敗は元の失敗に抑制例外として付き、元の失敗がない場合は `close()` が送出します。
不正なマッピングは `MappingException`、オブジェクトの書き込みの失敗は `WriteException`、ツリーの書き込みの失敗は `TreeWriteException` です。
`Builder.exceptionTranslator(...)` を使うと、送出する前に失敗を変換できます。
