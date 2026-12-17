# sqlapp-jdbc仕様 {#sqlapp-jdbc-specification}

[開発一覧](README.md) · [設計方針](design-principles.md)

Status: proposed。製品としては未承認・未実装。更新日: 2026-12-17。

**SQLは自由に。定型CRUDは自動で。**

業務固有の検索は通常のSQLで記述し、定型のINSERT・UPDATE・DELETE・UPSERTはオブジェクト操作で要求します。
Spring JDBCやMyBatisでこれらを手書きしているアプリケーションでは、繰り返すSQL、列とパラメータの対応付け、
複合主キーのWHERE条件を省けることがsqlapp-jdbcの導入メリットです。
SchemaとJavaマッピングを一度登録すれば生成操作で再利用でき、定型書き込みごとにSQLを保守する手間を減らせます。

SQLファーストな永続化の検討を、既存機能を再利用する実行時ファサードと開発ワークフローの仕様にまとめます。
以下の「既存実装」はソースとテストを確認したという意味です。この仕様作成時にテストを実行した、
すべてのDBがその機能に対応する、という意味ではありません。提案API例のクラスは現時点では存在しません。

## 目的 {#purpose}

| アプリケーションの処理 | sqlapp-jdbcで楽になる部分 |
|---|---|
| 業務固有の検索・集合処理SQL | SQLとDB固有の式を直接読める形で維持し、一つのクライアントからコメント条件・パラメータバインド・DTOマッピングを利用できます。 |
| 定型的なオブジェクト書き込み | Insert・update・deleteはSchemaとJavaマッピングからSQLを生成し、mergeは対応するDialectの方式でUPSERTを行います。複合キーの述語とバインド順も同じメタデータから導きます。 |
| 繰り返す書き込み・親子登録 | バッチ操作とinsertTreeがバッチ化、依存順序、生成キー伝播を既存実行器へ委譲し、アプリケーション側のJDBC制御コードを減らします。 |

これは上記の開発を簡単にする提案であり、すべてのSpring JDBC・MyBatisアプリケーションがXMLを使う、
拡張ライブラリがない、という主張ではありません。明示的なマッピングと操作への対応は引き続き必要であり、
業務固有のSQLや更新対象列の選択はアプリケーションで制御します。
マッピング済みの列を追加すると、個々の定型SQLを書き換えずに生成SQLへ反映できますが、
対応するDBスキーマ変更の適用は、別途レビューするワークフローです。

sqlapp-jdbcは、通常のSQLの記述、Javaオブジェクトへの結果マッピング、明示的なCRUD・バッチ・階層登録を提供します。
実行とDDL生成、マイグレーション、テストデータ、HTML設計書、ER図を、同じ正規のSchemaモデルでつなぎます。
人間とAIが業務ロジックとSQLを記述し、DB操作の機械的な処理は決定論的な共通部品が担当します。

一般的な検索は、クライアント、SQL、パラメータ、結果クラスだけで利用できます。
Mapperインターフェース、アノテーション処理、独自クエリDSL、永続化コンテキスト、変更検知、遅延ロードを必須にしません。
高度なマッピングと実行制御は任意です。名称はsqlapp-jdbcとし、
「Kill MyBatis. Keep SQL.」などの宣伝文句は互換性や機能要件を規定しません。

## 実装済みの機能と再利用の境界 {#existing-implementation-and-reuse-boundary}

| 機能 | 既存実装の根拠 | sqlapp-jdbcで追加する部分 |
|---|---|---|
| 正規メタデータとXML | [Schemaモデル](../schema/model.md)、[Table](../../sqlapp-core/src/main/java/com/sqlapp/data/schemas/Table.java)、[Row](../../sqlapp-core/src/main/java/com/sqlapp/data/schemas/Row.java) | 既存モデルへのオブジェクト対応付け。別のスキーマモデルは作らない |
| コメントSQL、条件、ループ、バインド | [SqlParser](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/SqlParser.java)、[テンプレートガイド](../data/jdbc-sql.md)、[パーサーテスト](../../sqlapp-core/src/test/java/com/sqlapp/jdbc/sql/SqlParserTest.java) | テキストとリソースの簡潔な入口、検証と診断。別のパーサーは作らない |
| SQLリソースとインクルード | [SqlRegistry](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/SqlRegistry.java)、[ClassPathSqlRegistry](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/ClassPathSqlRegistry.java)、[FileSqlRegistry](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/FileSqlRegistry.java) | 明示的なリソース選択、クライアント単位のキャッシュ設定 |
| 検索とステートメント実行 | [JdbcQueryHandler](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/JdbcQueryHandler.java)、[JdbcHandler](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/JdbcHandler.java) | 型付き結果マッピング、結果件数の契約、リソース所有権。既存コールバックは返却前に結果を閉じるため、Stream用カーソル寿命アダプターを新規追加 |
| 固定SQLと動的SQLのJDBCバッチ | [JdbcBatchUpdateHandler](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/JdbcBatchUpdateHandler.java)、[バッチガイド](../data/jdbc-sql.md)、[安全性テスト](../../sqlapp-core/src/test/java/com/sqlapp/jdbc/sql/JdbcBatchUpdateSafetyTest.java) | オブジェクト入力と詳細結果。固定・動的SQLの評価規則を維持する |
| DialectによるDML・DDL生成 | [SqlFactoryRegistry](../../sqlapp-core/src/main/java/com/sqlapp/data/db/sql/SqlFactoryRegistry.java)、[SqlType](../../sqlapp-core/src/main/java/com/sqlapp/data/db/sql/SqlType.java) | マッピングに基づく操作選択、実際のファクトリーとバージョンの対応確認 |
| 階層読み書き、順序制御、キー | [JdbcTreeDataSession](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/JdbcTreeDataSession.java)、[階層処理ガイド](../data/jdbc-tree-data-session.md)、[H2テスト](../../sqlapp-core-h2/src/test/java/com/sqlapp/data/db/dialect/h2/H2JdbcTreeDataSessionTest.java) | JavaオブジェクトとRowのアダプター、結果オブジェクトとキーの対応。実行器は複製しない |
| 呼び出し元トランザクションへの参加 | [executeInTransactionテスト](../../sqlapp-core/src/test/java/com/sqlapp/jdbc/sql/JdbcTreeDataSessionBorrowedTransactionTest.java)、[トランザクション契約](../data/jdbc-tree-data-session.md#running-on-the-callers-transaction) | クライアントの接続方針、Springアダプター。未コミット状態を保持する |
| 値変換とプロパティアクセス | [Converters](../../sqlapp-core/src/main/java/com/sqlapp/data/converter/Converters.java)、[SimpleBeanWrapper](../../sqlapp-core/src/main/java/com/sqlapp/util/SimpleBeanWrapper.java) | ResultSet・コンストラクター・プロパティの対応契約。プロパティアクセスだけではrecordマッパーは完成しない |
| メタデータ出力とSchema差分 | [ExportSchemaXmlCommand](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/ExportSchemaXmlCommand.java)、[GenerateDiffSqlCommand](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/GenerateDiffSqlCommand.java)、[タスクガイド](../gradle-plugin/schema-sql-and-html.md) | JavaマッピングからSchemaへの生成、管理対象範囲、ワークフロー接続 |
| マイグレーション履歴とレビュー済み計画 | [MigrationPlanCommand](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/migration/schema/MigrationPlanCommand.java)、[バージョン管理ガイド](../gradle-plugin/versioned-migrations.md) | 生成・レビューした成果物を既存コマンドで実行する接続 |
| テストデータ生成 | [GenerateDataConfigAndInsertCommand](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/generator/GenerateDataConfigAndInsertCommand.java)、[再現性ガイド](../data/generator-reproducibility.md) | 解決済みSchemaを既存ツールへ渡す。業務上有効なデータにはルールが必要 |
| HTMLとER図 | [GenerateHtmlDocsCommand](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/html/GenerateHtmlDocsCommand.java)、[HTMLガイド](../schema/html-documentation.md)、[ELK描画モジュール](../../sqlapp-elk-svg/README.md) | 同じ解決済みSchemaを既存コマンド・描画処理へ渡す |

既存の階層処理は挿入だけでなく明示的な更新・削除も備えますが、任意のオブジェクトグラフのマッパーではありません。
現在は、子テーブルごとに親関係を一つ選んだ、単一ルートのテーブルツリーを扱います。
生成キーとシーケンスの実行方式はDialect依存であり、すべてのキー生成方式でJDBCバッチを保証するものではありません。

## モジュールと依存関係 {#modules-and-dependencies}

| モジュール | 責務 | 依存関係の規則 |
|---|---|---|
| sqlapp-jdbc（新規） | クライアント、Javaマッピング、結果マッピング、CRUD・バッチ・階層処理アダプター、実行結果 | sqlapp-coreに依存。Spring、command、描画処理を必須にしない |
| sqlapp-jdbc-spring（新規） | Spring管理の接続取得・解放、トランザクション参加、例外変換 | sqlapp-jdbcとSpring JDBCに依存。SQL生成・実行の意味論を分岐させない |
| sqlapp-jdbc-spring-boot-starter（新規） | 任意の自動構成とマッピング登録 | Spring連携と、選定するBoot自動構成機能に依存 |
| sqlapp-command（既存） | マッピングからSchemaへのコマンド連携、成果物とファイル処理 | マッピングコンパイルのためsqlapp-jdbcへの依存を許容。sqlapp-jdbcからcommandへは依存しない |
| sqlapp-gradle-plugin（既存） | マッピング入力を公開しコマンドを呼び出す | タスククラスにマッピング・差分・実行アルゴリズムを置かない |
| sqlapp-coreとDialectモジュール（既存） | Schema、変換、SQLテンプレート、ファクトリー、実行器 | 共通修正はcore、DB固有処理は各Dialectに配置 |
| sqlapp-elk-svg（既存） | ERレイアウトと描画 | 設計書生成側の依存に留め、実行時クライアントの依存にしない |

coreへの依存は既存実行処理の再利用のためです。任意のcommandからsqlapp-jdbcへの依存により、
ビルド時にも同じマッピングコンパイラーを使えます。当初は独立したテンプレートエンジンや必須のmapperモジュールを追加しません。
Dialectモジュールは従来どおり明示的に選びます。対応DBバージョンは[互換性表](../compatibility.md)に従いますが、
sqlapp-jdbcとしては操作・ドライバー・生成キー方式ごとの追加検証が必要です。

## 高水準API {#high-level-api}

以下のクラス名・メソッド名はすべて提案です。クライアント生成時にメタデータSELECTやDDLを暗黙実行しません。
オブジェクト操作にはSchemaとマッピングの登録が必要ですが、DTOへのSQL検索には完全なSchemaスナップショットは不要です。
実DBからのメタデータ取り込みは明示的なセットアップ・ビルド処理です。

```java
// Proposed API; not implemented.
var jdbc = SqlappJdbcClient.builder(dataSource).build();
var employees = jdbc.sql("""
    SELECT employee_id, employee_name
    FROM employee
    WHERE 1 = 1
    /*if departmentId != null*/
      AND department_id = /*departmentId*/0
    /*end*/
    ORDER BY employee_id
    """)
    .param("departmentId", departmentId)
    .query(EmployeeSummary.class)
    .list();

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
    .register(OrderLine.class)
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

クライアントは構成後にスレッド間で再利用できます。ステートメントビルダー、パラメータ、評価済みテンプレート、
開いたカーソルを持つ結果、内部の可変ハンドラーは実行単位で保持し、並行共有しません。
マッピング・キャッシュのキーにはJava型、Schemaの識別子・フィンガープリント、Dialect・バージョン、設定を含めます。
再利用可能なメタデータとテンプレートだけをキャッシュし、リクエスト値や開いたステートメントを保持しません。

## SQLと結果マッピングの契約 {#sql-and-result-mapping-contract}

1. 既存コメント構文を維持します。検討中のパーセント付きディレクティブや名前付きコロンバインドを、第二の標準構文として追加しません。テキストブロックと明示的なSQLリソースで同じパーサー・評価器を使います。
2. 利用者のスカラー値はJDBCバインドにします。識別子・SQL置換は信頼できる構造に対する明示的な高度機能とし、値から推測しません。既存の式・ディレクティブは、信頼できないSQLを実行するサンドボックスではありません。
3. 必須パラメータの不足、不正なディレクティブ、非対応マッピングは、リソース識別子と取得可能なソース位置を含む対処可能なエラーにします。既存動作を確認し、不足する診断はcoreで追加します。ファサードだけで従来の評価を黙って変えません。
4. 列ラベルとrecordコンポーネント・POJOプロパティは完全一致を優先し、一意なsnake_caseからcamelCaseの規則を次に適用します。明示的な指定が最優先です。重複ラベルや規則の衝突はエラーとし、SQLの別名で解決できます。
5. recordは正規コンストラクターで構築します。POJOは対応するコンストラクター・プロパティ経路を使います。リフレクション情報をキャッシュし、カスタムマッパーも提供します。コンパイラー生成のメタモデルを必須にしません。
6. 対象のrecordコンポーネント・マッピング済みプロパティには、カスタム指定で明示的に除外しない限り対応列が必要です。余分な列は無視できます。SQL NULLからプリミティブ型への変換はゼロ・falseにせず失敗させます。許容された小数切り捨てを含む既存の変換方針を再利用し、全体の変換規則を厳格化しません。
7. リストは0件なら空リスト、Optional相当は0〜1件、単一結果は厳密に1件とします。後二者は複数件なら失敗します。リスト取得は返却前にJDBCリソースを閉じます。ストリーミングは初期機能とし、以下のカーソル寿命・トランザクション契約に従います。
8. 実行準備ではSQLを実行せず、評価済みSQL、順序付きバインド名・型、マッピング診断を取得できます。値は標準で伏せます。サーバー側の構文・型検証は保証せず、入力ストリームも消費しません。ストリーム値は実行時にバインドするか、明示的な再生成用supplierを必要とします。

## ストリーミング読み取り {#streaming-reads}

Streamはlistと同じDTOマッパーを使い、逐次・順序付きのJava Streamを返します。
Streamを開く際に接続取得・ステートメント準備・単一クエリ実行を行い、行の前進とマッピングを遅延実行します。
0件なら空Streamを返します。中間リストの作成、先行する全件カウント、ページングSQLの反復実行は行いません。
当初は単一の読み取りクエリを対象とし、DML RETURNING、ストアドプロシージャーの複数結果、暗黙のオブジェクトツリー読み込みは対象外です。

前方専用・読み取り専用ResultSetを使います。提案するfetchSize設定はストリーミングでは500を既定値とし、正の行数を受け付けます。
ドライバーへの取得ヒントであり、結果件数上限、バイト数上限、コミット間隔ではありません。
負のドライバー専用値は通常のfetchSizeではなく、明示的なベンダーモードに隔離します。
並列走査、スレッドをまたいだ利用、カーソル分割には対応しません。
クライアント・マッパーのバッファーは総行数に比例して増やしませんが、ドライバーバッファー、巨大な単一値、
サーバー側のソート・実体化、呼び出し側のsorted・collectなどは大きなメモリを使う可能性があります。

### DBごとの取得条件 {#database-retrieval-conditions}

以下はドライバーの文書化された条件であり、sqlapp-jdbcの結合テスト実行済みという意味ではありません。
実行前に設定を適用し、既知の必須条件が不足する場合は黙って全件バッファーに切り替えず診断します。
共有DataSource・JDBC URLを書き換えません。ドライバー・バージョン固有設定は担当Dialectまたは連携アダプターに置き、
選択した実行方式の診断情報に公開します。

| DB・ドライバー | 必要な取得設定と制限 |
|---|---|
| Oracle JDBC | 前方専用ResultSetと正のfetch sizeでカーソルから分割取得します。スクロール可能ResultSetはクライアント側に行をキャッシュするため使いません。[Oracle Result Set](https://docs.oracle.com/en/database/oracle/oracle-database/26/jjdbc/resultset.html)を参照。 |
| PostgreSQL pgJDBC | auto-commit無効、前方専用ResultSet、正のfetch size、単一SQL文を使います。消費完了までトランザクションを維持します。既定のfetch size 0では全件を保持します。[pgJDBCカーソル取得](https://jdbc.postgresql.org/documentation/query/)を参照。 |
| Microsoft SQL Server JDBC | 前方専用・読み取り専用ResultSetとadaptive response bufferingを使います。full bufferingは不適切です。adaptive bufferingにはサーバーカーソルは不要で、fetch sizeは普遍的なパケット・メモリ上限ではありません。消費中に同じ接続で別ステートメントを実行すると残りがバッファーされ得るため避けます。途中closeでは残りのパケットの読み捨てに時間がかかる場合があります。[adaptive buffering](https://learn.microsoft.com/en-us/sql/connect/jdbc/using-adaptive-buffering?view=sql-server-ver17)を参照。 |
| MySQL Connector/J | useCursorFetch=trueと正のfetch sizeによるカーソル取得を優先します。このモードではドライバーがサーバーPreparedStatementを有効化します。明示的なベンダー別の代替は、前方専用・読み取り専用とInteger.MIN_VALUEのfetch-size専用値による行単位取得です。この代替方式では同じ接続で別クエリを実行する前に読み切るかcloseが必要です。既定動作は全件バッファーです。[カーソル設定](https://dev.mysql.com/doc/connector-j/en/connector-j-connp-props-performance-extensions.html)と[ストリーミング実装上の注意](https://dev.mysql.com/doc/connector-j/en/connector-j-reference-implementation-notes.html)を参照。 |
| その他の対応Dialect・ドライバー | 適用できる既存のfetch制御を再利用しますが、ドライバーバッファーの上限を保証する前に実際の取得方式を記録・検証します。Java側の遅延マッピングだけではDBからのストリーミングを検証したことにはなりません。 |

MySQLも接続が正しく構成されていれば、初期ストリーミングの対象に含めます。
対応するドライバー機能で既知の設定を確認し、クエリごとのメタデータSELECTを追加しません。
必須条件を確立できなければ必要な設定を案内して失敗し、黙って代替しません。
未検証のドライバーモードは未検証と報告し、普遍的なメモリ上限を保証しません。

### closeとトランザクション所有権 {#close-and-transaction-ownership}

常にtry-with-resourcesを使います。終端操作はJava Streamのcloseを呼びません。
findFirst、limit、下流処理の例外、走査の放棄では、最後まで読み切るとは限りません。
明示的なcloseは冪等とし、ResultSet、Statement、評価済みバインドリソース、所有する接続リースを解放します。
途中の解放が失敗しても後続の解放を試みます。EOFおよびドライバー・マッピング失敗時にもカーソル資源を自動解放しますが、
すべての経路で明示的なcloseを必要とします。接続取得・準備・実行の失敗では取得途中の資源を解放してから例外を返します。
主例外を維持し、後処理失敗はsuppressedとして付加します。先行する失敗がなければclose失敗を表に出します。
JDBC読み取り失敗はsqlapp-jdbcの非チェック例外契約に変換し、SpringアダプターではSpringの例外変換を使い、SQL原因と診断を保持します。
closeはサーバー処理の即時キャンセルや業務処理の成功を意味しません。

| 呼び出し経路 | Streamの寿命とトランザクション契約 |
|---|---|
| 単独DataSourceクライアント | 専用接続と、カーソル寿命にわたるauto-commit無効の読み取りクエリ用トランザクションを所有します。EOF・close・読み取り／マッピング失敗時にカーソル資源を閉じ、読み取り専用の範囲をrollbackで終了し、変更した設定をプール再利用用に復元して接続を解放します。Streamのcloseでアプリケーションの書き込みをcommitしません。このAPIは読み取り用であり、トランザクション上の副作用を必要とする処理は明示的な呼び出し元トランザクションで行います。 |
| 明示的な呼び出し元Connection | Streamのcloseまで接続と既存トランザクションを借用します。選択した取得方式がauto-commit無効を要求する場合は、満たさなければクエリ前に失敗します。commit・rollback・接続close・トランザクション設定変更はしません。closeはStream資源だけを解放し、失敗後のrollbackを含むトランザクション終了は呼び出し元が決めます。 |
| Spring管理の接続 | Stream生成・走査・close全体を覆う有効なトランザクションを要求します。Springの接続取得・解放に参加し、トランザクションに紐づく接続の物理close、内部commit・rollback、トランザクション設定変更を行いません。トランザクション付きメソッド内で消費・closeし、境界の外へ生きたStreamを返しません。変換された読み取り例外はトランザクション境界まで伝播させ、捕捉した場合は呼び出し元がrollback-onlyを指定します。 |

初期APIではStreamの接続で別のクエリ・書き込みを交互実行しません。
独立した処理には別接続を使うか、後続のドライバー固有対応モードを明示管理します。
借用Streamのcloseは他の処理をcommit・rollbackしません。Stream・カーソルをクライアントキャッシュに保持しません。
列のLOBストリームは行・カーソルの寿命内に消費します。切り離したLOBの寿命管理、リアクティブ・非ブロッキングAPIは当初の対象外です。

## Javaマッピングと生成操作 {#java-mappings-and-generated-operations}

検索DTOに永続化アノテーションは不要です。永続化マッピングでは命名規則を基本とし、
任意のアノテーション・プログラム指定で、Javaプロパティを正規のテーブル・列に対応付けます。
これは提案契約であり、既存アノテーションの説明ではありません。当初はテーブル、列上書き、キー、生成値、関連の宣言で対応します。
アノテーションとプログラム指定は、同じ対応モデルと検証器にコンパイルします。

解決済みのcatalog・schema・table識別子を使い、短い名前は一意な場合に限って受け付けます。
引用名とDialectの大文字小文字規則を尊重します。既存Schemaの主キー・外部キーを正とし、Java側の重複宣言は一致させます。
複合キーはSchemaの列順による組として扱い、文字列連結や専用キークラスを必須にしません。
検索射影は完全な永続化マッピングと分離し、名前の一致だけからJavaの関連を推測しません。

挿入ではマッピング済みの挿入可能列を使用し、Dialectが明示的に許可する場合以外はDB生成値を除外します。
DBデフォルトを使う列の省略と明示的なSQL NULLを区別し、任意の列選択・デフォルト指定を設けます。
すべてのnullを省略とは解釈しません。更新では選択された非キーの書き込み可能列を明示的nullも含めて書き込み、主キー全列で照合します。
削除も主キー全列で照合します。キーの不足・null、空の生成述語はDML前に失敗させます。
主キー変更は当初の簡易APIの対象外です。明示的な集合更新・削除には直接SQLを使えます。

UPSERTは単一オブジェクト用のmergeとバッチ用のbatchMergeとして公開します。
Mergeと存在しない場合の挿入はDialectファクトリーを再利用し、照合キーと実行方式を報告します。
非対応バージョンでは失敗し、SELECT後INSERTへの暗黙の代替や同時実行保証の低下を行いません。
明示的な非主キー照合は、対応する一意制約に解決できる必要があります。
楽観ロックはバージョン述語、バッチ競合報告、Dialect動作の共通契約をテストできるまで延期し、通常の更新に更新喪失検知を保証しません。

生成値は入力順序番号・解決済み列識別子と対応付けて結果に返します。当初は可変POJOも含め入力オブジェクトを変更しません。
recordも結果から生成キーを受け取り、再構築済みオブジェクトの簡易返却は後から追加できます。
ドライバーのキー順序が不明・曖昧な場合は失敗させるか、文書化した対応方式を使い、子を実行する前に対応を確定します。

## バッチと階層永続化 {#batching-and-hierarchical-persistence}

固定テンプレートは既存の固定形状経路を再利用します。動的テンプレートは行ごとの評価を明示的に選び、
SQL形状の変更・サイズ上限でバッチを実行して入力順を保持します。
非連続の形状を再編成したり、行を破棄したり、報告なしに逐次書き込みへ置き換えたりしません。
バッチサイズはコミット間隔を意味しません。

階層挿入は、宣言されたJava関連ツリーを既存のTable・Row・階層セッションへ変換します。
子テーブルごとに選択された親関係を一つ要求し、循環、複数の親候補、非対応の同一テーブル再出現経路をDML前に拒否します。
複数外部キーや複合キーの列順の対応は、明示的な関連指定で解決します。
null・未指定の子コレクションを、DBにある子の削除要求と解釈しません。
同一オブジェクトの共有や明示キーの重複は、当初は二重挿入せず拒否します。

生成された親キーは実行単位のRow上で子の実行前に伝播させ、入力グラフを変更せず対応情報を返します。
挿入は親から、明示的に要求された削除は既存の子から親の順序を使います。
最初のオブジェクトアダプターは階層挿入のみ対応します。既存のRowによる更新・削除は高度な経路で引き続き利用できます。
オブジェクトツリーのMerge、DBとの照合、孤児削除、階層削除の簡易APIは延期し、任意のHibernate的グラフ対応を暗示しません。

ルートバッチサイズが制限するのはルートのバッファーであり、子孫全体のメモリではありません。
この制限とDialect・ドライバーによるバッチ分割を報告します。性能の受け入れでは代表的な階層のクエリ数・
ステートメント再利用・バッチ化を確認し、普遍的な高速化やすべての生成キーのバッチ化を保証しません。

## トランザクション・エラー・観測可能な結果 {#transactions-errors-and-observable-results}

| 呼び出し経路 | トランザクション所有者 | 必須動作 |
|---|---|---|
| DataSourceクライアント、外部トランザクションなし | sqlapp-jdbc | 専用接続を取得し、各書き込み操作をauto-commit無効で原子的に実行。成功時commit、失敗時rollback、接続解放 |
| 明示的な呼び出し元Connection | 呼び出し元 | 書き込みはauto-commit無効を要求。commit・rollback・close・トランザクション設定変更をしない。失敗時は呼び出し元がrollback |
| Spring管理の操作 | Spring | Springの接続ライフサイクルと既存の階層トランザクション参加を利用。内部commitなし。書き込みには有効なトランザクションを要求し、不足時は設定方法を案内 |

単独の階層処理は既存のトランザクション所有型入口を使用できます。呼び出し元・Spring管理の階層処理は、
既存のトランザクション参加型入口を使用します。定期commit・再開・チェックポイントは高度なジョブ機能として、
当初の簡易APIから除外します。借用トランザクション内では有効にしません。
Springへの例外変換は通常のrollback規則に従い、元のSQL例外と詳細な証跡を保持します。

書き込み結果は操作識別子、入力順序番号、テーブル識別子、選択した実行方式、影響件数、生成値、トランザクション結果を公開します。
JDBCの不明件数は不明のまま扱い、実行済みとcommit済みを区別します。呼び出し元管理では返却時点の結果は未コミットです。
既存の階層実行レポートとsuppressedされた失敗証跡を保持し、成功booleanに置き換えません。
入力単位の特定ができない場合は、既知のバッチ・範囲と不確実性を報告し、行識別を捏造しません。
commit結果不明も明示し、非冪等な処理の自動再試行は有効にしません。

## スキーマ開発ワークフロー {#schema-development-workflow}

開始方法を二つに明示し、どちらも同じSchemaモデルを生成します。

| 開始方法 | 正規入力 | 追加が必要な部分 |
|---|---|---|
| 既存DB・Schema XML | 取り込んだSchemaとJava実行時バインディング | 部分的なJavaマッピングをDBの完成形とせず、対応を検証する |
| Java宣言 | Javaのスキーマ宣言と任意の補足Schema XML | 明示的な管理範囲をSchemaに変換し、SQL型とDDL必須情報を解決する |

検索DTOや通常の実行時バインディングを、自動的に完全なDDL宣言とはみなしません。
JavaのString・BigDecimal型だけでは、長さ、精度、スケール、デフォルト、identity方式、DB固有設定を安全に決定できません。
不足するDDL情報は具体的な診断とともに要求し、Schemaの型・Dialect解決を再利用して推測しません。
当初のJava宣言はテーブル、列、主キー・一意・外部キー、索引を対象にします。
DB固有オブジェクト、パーティション、トリガーは補足Schemaで表現します。
重複宣言の矛盾は失敗させ、補足は欠けた情報を埋める用途に限り、黙って上書きしません。

差分には明示的なベースラインと目標管理範囲が必要です。
部分宣言ではベースラインを複製して宣言対象を重ね、管理対象外のオブジェクト・列・制約を保持します。
クラス削除で管理範囲まで消えないよう、管理情報は現在のJavaクラス一覧と別に永続化します。
削除には明示的な削除宣言、または完全な管理範囲という明示が必要です。
リネーム検出は既存の推測しない既定値と明示的なリネーム宣言に従います。
Javaプロパティを除いただけでDB列削除を許可しません。

マッピング・宣言の解決、候補Schema検証、Schema XMLと差分DDL成果物の生成、診断レビュー、
既存バージョン管理マイグレーションの明示実行、の順序にします。起動時ALTERは行いません。
再現可能な成果物にはベースライン・候補・設定のフィンガープリント、解決済み識別子、Dialect・バージョン、
管理範囲、SQLを保持します。ドリフト検査とレビュー済み計画実行は既存検証器を再利用し、
新しいマッピング・管理情報のアダプターで検証を迂回しません。
DBや移行方式が提供しないDDLのトランザクション性・無損失性を追加保証しません。

HTML、ER図、テストデータ生成は解決済みSchemaを消費します。テストデータでは既存のseed・基準時刻・ルールを公開します。
制約だけから業務上有効なシナリオは導けません。SchemaからJavaソース生成には、テンプレート、命名、
上書きの別契約が必要なため延期します。メタデータ出力があることを、Entity生成の実装根拠にはしません。

## 実装段階と受け入れ条件 {#delivery-and-acceptance}

| 段階 | 成果物 | 必要な受け入れ証跡 |
|---|---|---|
| 1 | SQLファサード、DTOマッピング、list・stream読み取り、実行準備、リソース解決 | 既存パーサー回帰、record・POJO、別名・衝突、null・変換、件数契約、診断、全件実体化しない遅延走査、0件・EOF、短絡終了、利用側・マッピング・JDBC例外、重複close、部分的なオープン失敗の解放、単独読み取りトランザクション・借用接続の所有権、ドライバー必須条件と選択方式 |
| 2 | SchemaベースCRUD、UPSERT（merge/batchMerge）、複合キー、バッチ、Spring連携 | 生成SQLとH2・HSQLDB実行、UPSERTの挿入・更新分岐、複合主キー・明示的な一意照合キー、生成値、省略・nullの区別、固定・動的形状、rollbackと未コミット状態、接続寿命、Springの有効なトランザクション内でのStream消費・close、トランザクション不足エラーとrollback規則、非対応のUPSERTバージョン・方式ではSELECT後INSERTに代替せず失敗 |
| 3 | Java階層挿入アダプター | 複合キーを含む親キー伝播、入力とキーの対応、ルートバッファー上限、クエリ・バッチ数、後半失敗のrollback、入力不変性、非対応グラフ拒否 |
| 4 | Javaスキーマ宣言と開発ツール連携 | 管理範囲・削除・リネーム、補足情報の矛盾、成果物の決定性、既存移行検証器、HTML・ER生成、再現可能なテストデータ連携 |
| 5 | 任意のBoot starterと追加アダプター | 利用者定義クライアントの優先、複数DataSource・曖昧な設定、起動時DDL・ネットワーク経由のメタデータ探索なし |

この文書の追加によって各段階が実装済みになるわけではありません。Java 25とGradle Wrapperを使い、
変更テストクラス、対象モジュール、直接依存モジュールの順に検証します。
既存の出発点には[SQL評価テスト](../../sqlapp-core/src/test/java/com/sqlapp/jdbc/sql/JdbcSqlEvaluationOrderTest.java)、
[借用トランザクションテスト](../../sqlapp-core/src/test/java/com/sqlapp/jdbc/sql/JdbcTreeDataSessionBorrowedTransactionTest.java)、
[受注処理例](../../sqlapp-core-h2/src/test/java/com/sqlapp/data/db/dialect/h2/examples/JdbcTreeDataSessionOrderExampleTest.java)があります。
これらはsqlapp-jdbc専用の新規テストの代わりにはなりません。
外部DBテストには明示的に許可された接続先と認証情報が必要です。
製品・バージョン、ドライバー、検証した操作を分けて記録し、既存Dialect対応を新ファサードの検証済みとはみなしません。

ストリーミングの受け入れには、Oracle、PostgreSQL、SQL Server、MySQLの任意実行ドライバーテストも必要です。
文書化したfetch・トランザクション方式、途中close、クライアント側の全件実体化を避けた大量結果取得を検証します。
SQL Serverの途中close時の時間・読み捨て、MySQLの構成済みカーソル方式は個別に検証し、H2・HSQLDBやモックResultSetから推定しません。
未実行の実DBテストは未確認の証跡として記録し、ストリーミングを初期APIの対象から除外する理由にはしません。

## 互換性と実装前に確定する事項 {#compatibility-and-decisions-still-to-finalize}

この提案は現在のAPI、XML形式、依存関係、DBを変更しません。新ファサードは既存の意味論を組み合わせて使い、
必要な共通修正は呼び出し元・テストをまとめて更新し、1.0前の方針に従って非互換変更を報告します。
アプリケーション固有のマッピングを保持するためにSchema XMLを書き換えません。

実装前に、公開型・パッケージ・アノテーション名、プログラム指定の対応表現、Javaスキーマ管理情報の成果物形式、
結果・例外型、Spring・Bootの対応バージョン範囲を確定します。
これらは限定されたAPI設計事項であり、新しいクエリDSL、状態追跡器、移行実行器の開発は不要です。
完全なSQL静的検証、動的分岐の網羅検証、任意グラフ、楽観ロック、Javaへの逆生成は、
初期製品の約束に含めず、明示的な後続作業として扱います。
