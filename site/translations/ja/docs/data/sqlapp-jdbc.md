# sqlapp-jdbc SQLクライアント {#sqlapp-jdbc-sql-client}

[データ処理](README.md) · [仕様書](../development/sqlapp-jdbc-spec.md)

状態：試験的。[仕様書](../development/sqlapp-jdbc-spec.md#delivery-and-acceptance)の第1段階と第2段階
（SQLテキストとリソース、型付き読み取り、件数取得、ストリーミング、事前評価に加え、
Schemaに基づくCRUD、ネイティブUPSERT、バッチ、Spring連携）を実装済みです。
ツリーアダプター、JavaによるSchema宣言、Bootスターター（第3〜5段階）はまだ実装していません。
クラス名とメソッド名は1.0までに変わる可能性があります。

`sqlapp-jdbc` は、既存の[コメントテンプレート構文](jdbc-sql.md)で書いた通常のSQLを実行し、
行をレコード、引数なしコンストラクターを持つクラス、または1列のスカラー値にマッピングします。
依存するのは `sqlapp-core` と、使用するデータベースのダイアレクトモジュールだけです。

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
- `String.class` や `Long.class` のようなスカラー型はちょうど1列が必要です。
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
| PostgreSQL、MySQL、H2、HSQLDB | 導出表の別名付きで `COUNT(*)` |
| Oracle | インラインビューの別名付き（`AS` なし）で `COUNT(*)` |
| SQL Server | `COUNT_BIG(*)`。`TOP`/`OFFSET` なしで残る `ORDER BY` と名前のない列は拒否 |
| その他 | 未対応。明示的な件数SQLを使う |

PostgreSQL系・MySQL系の派生ダイアレクトは元のダイアレクトの宣言を継承します。テストで実行を
確認しているのはH2とHSQLDBだけです。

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

これらのモードはドライバーのドキュメントに従っています。このリポジトリでテスト実行しているのは
H2とHSQLDBだけで、PostgreSQL、MySQL、SQL Server、Oracleの実サーバーでのストリーミング試験は未実施です。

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
`WriteOptions.defaults().preserveGeneratedValues()` を設定しない限り拒否します。`IDENTITY_INSERT` が必要な
SQL Serverでは、現時点では指定値の挿入を拒否します。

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
| H2 2.x、HSQLDB 2.x | `MERGE` |
| PostgreSQL 9.5〜14 | `INSERT ... ON CONFLICT ON CONSTRAINT ... DO UPDATE` |
| PostgreSQL 15以降 | `MERGE` |
| MySQL | `INSERT ... ON DUPLICATE KEY UPDATE` |
| Oracle 10g以降 | `MERGE` |
| SQL Server 2008以降 | `MERGE ... WITH (HOLDLOCK)` |

それ以外のダイアレクトや古いバージョンは拒否します。SELECTしてからINSERTする方式や、UPDATEしてから
INSERTする方式への代替はありません。`MERGE` は、別のトランザクションが同じキーを同時に挿入すると
一意制約違反になることがあり、クライアントは再試行しません。MySQLはテーブルのいずれかの一意キーで
照合するため、一意キーが複数あるテーブルではマージを拒否します。マージは生成値を報告しません。
このリポジトリで実行テストしているのはH2とHSQLDBだけで、他の製品はSQLテキストを確認しています。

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
| `SqlappJdbcSpring.builder(dataSource)` | 書き込みは有効な読み書き可能なSpringトランザクション内で実行する必要があり、Springがトランザクションを終えるまで `PENDING` です |

失敗すると `WriteException` を送出します。`getReason()` は失敗の理由を、`getResult()` は失敗までに
実行したエントリとトランザクションの結果を返します。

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

## 失敗時の扱い {#failures}

失敗はすべて非チェック例外 `SqlappJdbcException` のサブクラスで、SQLの出所
（`text` または `resource:<path>`）を示します。JDBCの失敗は `SQLException` を原因として保持します。
後始末の失敗は元の失敗に抑制例外として付き、元の失敗がない場合は `close()` が送出します。
不正なマッピングは `MappingException`、オブジェクトの書き込みの失敗は `WriteException` です。
`Builder.exceptionTranslator(...)` を使うと、送出する前に失敗を変換できます。
