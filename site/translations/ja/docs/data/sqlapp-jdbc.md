# sqlapp-jdbc SQLクライアント {#sqlapp-jdbc-sql-client}

[データ処理](README.md) · [仕様書](../development/sqlapp-jdbc-spec.md)

状態：試験的。[仕様書](../development/sqlapp-jdbc-spec.md#delivery-and-acceptance)の第1段階
（SQLテキストとリソース、型付き読み取り、件数取得、ストリーミング、事前評価）を実装済みです。
Schemaに基づくCRUD、UPSERT、バッチ、ツリーアダプター、Spring連携（第2〜5段階）は
まだ実装していません。クラス名とメソッド名は1.0までに変わる可能性があります。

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

## 失敗時の扱い {#failures}

失敗はすべて非チェック例外 `SqlappJdbcException` のサブクラスで、SQLの出所
（`text` または `resource:<path>`）を示します。JDBCの失敗は `SQLException` を原因として保持します。
後始末の失敗は元の失敗に抑制例外として付き、元の失敗がない場合は `close()` が送出します。
