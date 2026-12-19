# sqlapp-jdbc仕様 {#sqlapp-jdbc-specification}

[開発一覧](README.md) · [設計方針](design-principles.md)

状態: 第1〜5段階を試験的なクライアントとして実装済み。更新日: 2026-12-19。
現在の動作は[利用ガイド](../data/sqlapp-jdbc.md)にあります。このページは当初の提案と受け入れ条件を残したもので、
以下の「提案」は未実装という意味ではありません。

**SQLは自由に。定型CRUDは自動で。**

業務固有の検索は通常のSQLで記述し、定型のINSERT・UPDATE・DELETE・UPSERTはオブジェクト操作で要求します。
Spring JDBCやMyBatisでこれらを手書きしているアプリケーションでは、繰り返すSQL、列とパラメータの対応付け、
複合主キーのWHERE条件を省けることがsqlapp-jdbcの導入メリットです。
SchemaとJavaマッピングを一度登録すれば生成操作で再利用でき、定型書き込みごとにSQLを保守する手間を減らせます。

**APIはシンプルに、実行はDBに合わせて最適化。** Dialectの対応能力に基づき、共通実行器がバッチ、
キー取得、シーケンスの対応方式を選び、アプリケーションコードは同じ形で利用できます。
CRUDの便利さに加え、共通実行処理を一度改善すれば同じクライアントAPIを通じて改善を届けられる点を差別化要因とします。
既存方式と新規の接続作業は、[Dialectによる性能最適化](#dialect-based-performance-optimization)で分けて説明します。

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
| 検索定義の再利用と結果件数 | 既存のテンプレート評価、バインド、JDBCスカラー取得 | 再利用可能な検索定義、count API、Dialectフック付き構造的COUNT変換、明示的なCOUNTテキスト・リソース指定を新規追加。汎用COUNT変換が既に存在するとはみなさず、実行基盤を再利用します。 |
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

## Dialectによる性能最適化 {#dialect-based-performance-optimization}

ファサードは既存のSchemaベースSQLファクトリーと実行器を組み合わせます。
方式選択では、解決済みのDB製品・バージョン、ドライバーの対応能力、操作、SQL形状、キー要件、バッチサイズを考慮します。
Dialectの対応情報は機能の対応能力であり、すべての負荷で最速であることの証明ではありません。
sqlapp-jdbcに方式の分岐を複製したり、ファサードへDB固有SQLを置いたりしません。

### 既存の最適化と新規の接続作業 {#existing-optimization-and-new-integration}

| 最適化 | 既存実装と適用範囲 | sqlapp-jdbcで新規対応する部分 |
|---|---|---|
| 固定形状ステートメント再利用と動的バッチ | [JdbcBatchUpdateHandler](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/JdbcBatchUpdateHandler.java)と[バッチ安全性テスト](../../sqlapp-core/src/test/java/com/sqlapp/jdbc/sql/JdbcBatchUpdateSafetyTest.java)。固定SQLは評価済み形状を再利用し、明示的な動的バッチは入力順を変えずSQL変更時に実行します。これは共通実行処理であり、それ自体がDB固有の最適化ではありません。 | Javaオブジェクトのバッチを適切な既存経路へ接続し、列選択・入力順・エラー対応付けを維持します。 |
| 生成キーを考慮した挿入 | [JdbcTreeDataSession](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/JdbcTreeDataSession.java)は、機能と操作が許す場合にJDBCバッチ、Dialect固有のバッチキー回収、結果セットを返す複数行INSERTを選択します。[Dialectフック](../../sqlapp-core/src/main/java/com/sqlapp/data/db/dialect/Dialect.java)が対応能力を宣言します。 | 単一・バッチ・階層オブジェクトのアダプターを適用可能な共通実行へ接続し、生成値と選択方式を公開します。単純なテンプレート用バッチハンドラーが階層セッションのキー方式選択を自動的に継承するわけではありません。 |
| シーケンス事前割り当てと複数行挿入 | 階層セッションは列とシーケンスの関連・Dialectが対応する場合に[SequenceGenerator](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/SequenceGenerator.java)で必要値をまとめて取得し、複数行挿入経路を使います。[HSQLDBテスト](../../sqlapp-core-hsql/src/test/java/com/sqlapp/data/db/dialect/hsql/HsqlJdbcTreeDataSessionTest.java)にシーケンス動作とバージョン境界の検証があります。 | Javaバインディングにシーケンス情報を保持し、割り当て・キー伝播を再利用します。必須情報不足や非対応の組み合わせを拒否し、すべてのidentity列で事前割り当て可能とは仮定しません。 |
| 安全な実行単位の分割 | 階層セッションは該当する挿入経路で、Dialectの生成キーバッチ上限とステートメントのパラメータ数上限を適用します。非対応のキー対応付けや、1行で上限を超える場合は失敗します。 | マッピング列数と実効上限を各操作へ引き継ぎ、すべてのバッチAPIが既に共通対応しているとはせず、実際の実行経路を検証します。分割理由と実際のサイズを公開します。 |
| 階層処理のまとめ実行 | 既存階層処理はルートのバッチ単位で子をまとめて読み、依存順で書き込み、親キーを伝播します。[H2テスト](../../sqlapp-core-h2/src/test/java/com/sqlapp/data/db/dialect/h2/H2JdbcTreeDataSessionTest.java)はバッチキー伝播とPreparedStatement再利用を検証します。 | 宣言されたオブジェクトツリーを、親ごとの子SELECTや別実行器を追加せず接続し、既存の単一ルートツリー制約・トランザクション契約を維持します。 |

これらはソース・テストへの参照であり、新しいベンチマーク結果やテスト成功の報告ではありません。
既存のネイティブUPSERT SQL生成とfetch制御も再利用しますが、SQL構文への対応やfetch-sizeヒントだけでは
スループット改善を立証できません。必要なドライバー設定はストリーミングの節でも区別します。

### 方式選択・診断・受け入れ {#selection-diagnostics-and-acceptance}

標準では既存の対応方式を使います。バッチサイズや明示的な列・キー指定は任意の利用者設定とし、
内部プランナーの設定を必須にしません。当初の製品に汎用コストベース最適化器や実行時ベンチマーク・自動調整を追加しません。
オブジェクトバッチ経路で本当に新しい共通機能が必要な場合は、coreへ最小限の再利用可能なフック・実行器変更を追加し、
DB固有動作はDialectに置きます。バッチ書き換えなどのドライバープロパティは明示的な連携・検証を必要とし、
クライアントが自動的に有効化するとは仮定しません。通常のCRUDをネイティブのバルクロードへ黙って置き換えません。

新しい実行診断では、選択方式、選択理由、解決済みDialect・バージョン、実効バッチ・分割サイズ、適用上限、
文書化されたバッチ縮小経路を公開します。取得できないドライバー情報は不明と明示します。
結果では実際のステートメント実行回数と既知の影響件数を報告し、実行準備では実行前に分かる判断だけを報告します。
既存の詳細な階層実行結果を根拠として保持しますが、全新規APIを通じた選択理由・カウンターの統一は追加作業であり、
既に実装済みのレポート機能とはみなしません。

最適化でも、キーと入力の対応、順序保証、デフォルト・nullの意味、失敗の可視性、トランザクション境界を維持します。
Dialectの制限でサイズ1を含む小さなバッチが必要なら報告します。性能のために原子性を弱めたり、生成キーを推測したり、
UPSERTを黙って代替したり、コミットを変更したりしません。利用者が記述したSQLを別の業務クエリへ自動変換しません。

段階2・3では代表的なオブジェクトバッチ・階層について、選択方式、ステートメント再利用、シーケンスクエリ・バッチ実行回数、
上限境界、生成キー対応を検証します。任意の時間計測より先に期待する構造上の回数と比較します。
性能を主張する場合は、負荷、スキーマ・索引、ドライバー・サーバーバージョン、バッチサイズ、トランザクション条件を記録します。
外部DB実行には引き続き許可が必要です。スループットはこれらの条件に依存し、常に最速のSQLや一定倍率の高速化は保証しません。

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

coreへの依存は既存実行処理の再利用のためです。commandからsqlapp-jdbcへの任意（optional）の依存により、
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
var employees = query.list();
long count = query.count();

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
    .register(OrderDetail.class)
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
6. 対象のrecordコンポーネント・マッピング済みプロパティには、カスタム指定で明示的に除外しない限り対応列が必要です。余分な列は無視できます。SQL NULLからプリミティブ型への変換はゼロ・falseにせず失敗させます。許容された数値の切り捨てを含む合意済みの変換方針を再利用し、全体の変換規則を厳格化しません。
7. リストは0件なら空リスト、Optional相当は0〜1件、単一結果は厳密に1件とします。後二者は複数件なら失敗します。リスト取得は返却前にJDBCリソースを閉じます。ストリーミングは初期機能とし、以下のカーソル寿命・トランザクション契約に従います。
8. 実行準備ではSQLを実行せず、評価済みSQL、順序付きバインド名・型、マッピング診断を取得できます。値は標準で伏せます。サーバー側の構文・型検証は保証せず、入力ストリームも消費しません。ストリーム値は実行時にバインドするか、明示的な再生成用supplierを必要とします。

## 検索定義の再利用と件数取得 {#reusable-query-definitions-and-counts}

queryの段階で、SQL・リソース識別子、パラメータバインド、結果型、fetch設定、任意の明示COUNT SQLを含む
再利用可能な定義を確定します。list・count・streamは呼び出すたびに新しい実行状態を作り、定義を消費せず、
行や件数をキャッシュせず、後続呼び出しを変更しません。countはDTOマッパーを呼ばず、DTO射影の取得に依存しません。
listからcountを暗黙実行せず、countで全件取得やStream.countを実行しません。
一つの実行コンテキスト内での順次再利用に対応し、並行利用は当初の契約外です。
同じ借用接続で次を呼ぶ前に、開いたStreamをcloseします。

定義作成時にパラメータ名と通常のスカラー値をスナップショット化し、後からビルダーや入力Mapを変更しても反映しません。
可変値・コレクションは対応するバインド契約に従いコピーするか、明示的に文書化した実行時supplierで提供します。
消費済みInputStream・Readerは再利用できないため、繰り返し実行には新しい値を返すsupplierを要求します。
終端呼び出しごとにローカルコンテキストでテンプレートを一度評価します。supplier値、非決定的なSQL関数、DB内容は呼び出し間で変わり得ます。
listとcountは別ステートメントであり、結果の整合には必要な一貫性を提供する明示トランザクションとDBの分離・スナップショット特性が必要です。
ファサードは分離レベルを変更せず、呼び出しをまたぐ隠れたトランザクションも作りません。

### COUNTの意味と明示SQL {#count-semantics-and-explicit-sql}

countは、評価済み検索結果の行数を非負のJava longとして返します。
DISTINCTは重複排除後の行、GROUP BY・HAVINGは結果グループを数え、JOINとUNION・UNION ALLの重複の意味を保持します。
集約値が0でも1行を返す集約クエリのcountは1であり、空の検索結果は0です。
明示的なLIMIT・OFFSET・TOP・FETCHとバインドを保持します。countは記述されたSQLの件数であり、
推測したページング前の総件数ではありません。当初のAPIは別の暗黙ページング層を追加しません。
ページング前の総件数には、ページングなしの検索定義か、明示的なCOUNT SQLを使います。

任意の明示指定は新しい定義を返し、自動変換より優先します。ラップ対象の内部検索ではなく、完成したCOUNTクエリを指定します。

```java
// Proposed API; the caller supplies count semantics explicitly.
var countedQuery = query.countSql("""
    SELECT COUNT(*)
    FROM employee
    WHERE 1 = 1
    /*if departmentId != null*/
      AND department_id = /*departmentId*/0
    /*end*/
    """);
var employees = countedQuery.list();
long count = countedQuery.count();

var resourceCountedQuery = query.countSqlResource("employee/search-count.sql");
long resourceCount = resourceCountedQuery.count();
```

両方とも検索側と同じ登録済みテンプレートエンジン、リソースレジストリー、確定済み名前付きバインドを使います。
共通パラメータの未使用は許容し、必須パラメータ不足は失敗します。明示countではCOUNTテンプレートだけを評価し、
前段の処理として元検索を実行・評価しません。listとstreamは元の検索SQLを保持します。
フィルター・結果件数の等価性、または意図的にページング前を数える違いの文書化は呼び出し元の責任とし、
ライブラリは任意SQLの等価性の証明を保証しません。

COUNT結果は厳密に1行・1列の非null整数でlong範囲内とし、負数、小数、範囲外、0行、複数行を拒否します。
一般の変換方針を変更せず、件数の厳密な検証を行います。他の非ストリーミング読み取りと同じ接続所有権、
例外変換、後処理を適用し、COUNT結果に開いたJDBC資源を残しません。

### Dialect別COUNT変換 {#dialect-aware-count-conversion}

自動変換は新規開発です。既存のテンプレート評価・バインド情報を再利用した後、評価済みの単一読み取りクエリを構造解析します。
既存のコメントテンプレートパーサーが完全なSQL文法や汎用COUNT変換器を提供するとはみなしません。
最小限の再利用可能な構造変換器と変換結果・非対応診断はcoreへ置き、DB固有構文・バージョン規則は各Dialectへ置きます。
sqlapp-jdbcはそれらを組み合わせます。本仕様で新しいパーサー依存は選定しません。

基本変換は検索を派生テーブルで囲み、外側で件数を数えます。SELECTリストを単純にCOUNTへ置換せず、
射影、DISTINCT、グループ化、HAVING、集合演算を保持します。
件数に無関係と証明できる外側のORDER BYだけを除去し、行制限、ウィンドウ式、順序付き集約に必要な順序は維持します。
括弧、コメント、引用識別子、Dialect別文字列リテラルを考慮し、正規表現で句を削除しません。
認識できた末尾の文終端記号だけを除去します。変換SQLのバインド順を再構築し、除去した並び替え専用バインドを除き、他は保持します。

| Dialect系統 | 提案する変換責務 |
|---|---|
| PostgreSQL・MySQL・H2・HSQLDB | 対応する派生テーブル別名と外側のCOUNT(*)を生成し、対応する行制限・集合演算境界を保持します。製品名だけでなく製品・バージョン・SQL形式で対応を区別します。 |
| Oracle | バージョンに適合するインラインビューのラップ、別名、数値COUNT結果を生成し、行制限・ROWNUMの意味を保持します。構造を安全に維持できなければ明示指定を要求します。 |
| SQL Server | long相当の件数にCOUNT_BIG(*)を使います。派生テーブルのORDER BY制約を処理し、TOP・OFFSET/FETCHに必要な順序は保持します。対応するCTEは単純に囲まず、合法な文位置へ移動し、非対応なら明示SQLを要求します。[COUNT_BIG](https://learn.microsoft.com/en-us/sql/t-sql/functions/count-big-transact-sql)と[ORDER BY制約](https://learn.microsoft.com/en-us/sql/t-sql/queries/select-order-by-clause-transact-sql?view=sql-server-ver17)を参照。 |
| その他のDialect | ラップ・COUNT型へのテスト済み対応を追加するか、非対応変換の診断を返します。明示COUNT指定は利用できます。 |

通常の単一SELECT、除去可能な外側の並び替え、構造的に対応できるDISTINCT・GROUP BY/HAVING・集合演算から開始します。
CTE、入れ子ページング、派生列の重複名・名前なし列、ロック句、ヒント、出力句などのDB固有構文は、
明示的な対応テストを追加するまで自動対応しません。件数を維持できなければ変換を拒否し、制限・ロック・ヒントを黙って除去しません。
複数文・副作用があると分かる入力はCOUNTを導出せず拒否します。任意のユーザー定義関数に副作用がないことは保証しません。

非対応時はCOUNT SQLを実行する前に、検索識別子、解決済みDialect・バージョン、非対応構造、
countSql・countSqlResourceの指定方法を含むエラーを返します。
全行実体化、推定件数、サーバーで失敗した文を意味の異なるクエリで再試行する代替はしません。
変換後・明示SQLのどちらでもサーバーエラーを隠しません。
検索定義にprepareCountを追加し、実行せずに変換後・明示SQL、順序付きバインド、変換方式、診断を確認できるようにします。
値は標準で伏せます。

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

挿入ではマッピング済みの挿入可能列を使用し、利用者が生成値の保持を明示要求し、Dialectも対応する場合以外はDB生成値を除外します。
生成プロパティが非nullなだけでは生成方式の上書きを許可せず、既定では黙って捨てたり挿入したりせず拒否します。
DBデフォルトを使う列の省略と明示的なSQL NULLを区別し、任意の列選択・デフォルト指定を設けます。
すべてのnullを省略とは解釈しません。更新では選択された非キーの書き込み可能列を明示的nullも含めて書き込み、主キー全列で照合します。
削除も主キー全列で照合します。キーの不足・null、空の生成述語はDML前に失敗させます。
主キー変更は当初の簡易APIの対象外です。明示的な集合更新・削除には直接SQLを使えます。

クライアントのupdate(entity)は、選択したマッピング列のnullも含む全状態を書き込む明示操作であり、非null値から推測するパッチではありません。
既知の部分射影・不完全な永続化マッピングは、取得済み値だけを指定する明示的な更新列がなければ拒否します。
部分変更にはupdateColumns(entity, propertyNames)を提供し、バインディングで名前を検証してキー・未知のプロパティ・空の選択をSQL前に拒否します。
検索DTOを暗黙の書き込みEntityにはしません。DTOを任意の切り離されたPOJOへコピーした場合には、取得列の信頼できる情報がなく、
未設定と意図的なnullは推測できません。その呼び出し元は明示列を使うか、update(entity)へ完全な状態を渡す必要があります。
この全状態更新の責任を入口で文書化し、未知のオブジェクトを自動保護できるとは主張しません。

UPSERTは単一オブジェクト用のmergeとバッチ用のbatchMergeとして公開します。
MergeはDialectファクトリーを再利用し、照合キーと実行方式を報告します。
非対応バージョンでは失敗し、SELECT後INSERTへの暗黙の代替や同時実行保証の低下を行いません。
明示的な非主キー照合は、対応する一意制約に解決できる必要があります。
楽観ロックはバージョン述語、バッチ競合報告、Dialect動作の共通契約をテストできるまで延期し、通常の更新に更新喪失検知を保証しません。

選択したmerge照合キーはidentity主キーも含め全構成列が存在し、非nullであることを要求します。
identityキーがnullならDML前に失敗し、新しいEntityにはinsertを使うか、完全な非nullの一意キーを明示選択します。
mergeへnullが渡っただけでキーを割り当てたりINSERTへ切り替えたりしません。null許容の一意制約からnull安全な照合を自動定義しません。
insert-if-absentは初期公開APIに含めません。既存の対応ファクトリー・実行器は内部の再利用候補に限り、mergeの暗黙代替にはしません。

公開merge・batchMergeは対応するネイティブMERGE・UPSERTのファクトリーと実行経路（該当するSqlType.MERGE系統）を使い、
JdbcTreeDataSessionのMERGEモードを経由しません。既存handleMergeはUPDATE後に0件の行をINSERTするため、
原子的なネイティブUPSERTではなく、同時挿入と競合し得ます。SELECT後INSERTもUPDATE後INSERTも暗黙の代替として許可しません。
名前だけでなく各ファクトリーのSQL・トランザクション動作を確認し、非対応方式を拒否してネイティブ方式にも残る同時実行上の条件を報告します。
初期Entityセッションにはmerge指定・モードを公開しません。

### 生成値の明示挿入 {#explicit-generated-value-insertion}

任意の操作・テーブル単位の生成値保持設定を提供し、指定されたidentity値を挿入できます。
既定はDB生成のままとし、明示保持でもDialect・バージョン・列・権限の条件を満たす必要があります。
値を検証し、生成・明示で両立しないSQL形状を分割し、明示親キーと外部キーの対応を維持して非対応の組み合わせをDML前に拒否します。
シーケンスの自動再設定やSchema変更は行いません。

SQL Serverには既に[IDENTITY_ON](../../sqlapp-core-sqlserver/src/main/java/com/sqlapp/data/db/dialect/sqlserver/sql/SqlServerIdentityOnFactory.java)と
[IDENTITY_OFF](../../sqlapp-core-sqlserver/src/main/java/com/sqlapp/data/db/dialect/sqlserver/sql/SqlServerIdentityOffFactory.java)のSQLファクトリーがあります。
クライアントでの再利用には新しいスコープ付き寿命管理が必要です。実行接続上で対象テーブルだけを有効化し、挿入後はfinallyで無効化してから別テーブル処理・接続解放へ進みます。
SQL Serverでは同一セッションで有効にできるのは一つのテーブルだけです。[IDENTITY_INSERT](https://learn.microsoft.com/en-us/sql/t-sql/statements/set-identity-insert-transact-sql?view=sql-server-ver17)を参照。
借用接続では、初期状態がクリーンであるという明示契約を要求し、所有権不明・競合時は利用者設定を上書きせず拒否します。
rollbackだけでセッション設定が復元したとはみなしません。主例外・suppressed例外を保持し、後処理失敗ではセッション状態不明を報告します。
所有するプール接続は対応する連携機能で無効化し、借用接続は所有者へ整合確認・破棄を要求します。
汚れたと分かる接続を正常として返しません。他Dialectは個別にテストした上書き規則が必要です。

### 生成値の結果 {#generated-value-results}

生成値は入力オブジェクトの同一性・順序番号・解決済み列識別子と対応付けて結果に返します。
可変Entityでは生成キーと伝播した外部キーを、対応する書き込み可能なプロパティへ自動設定します。
insert、batchInsert、insertTree、以下のセッションAPI、および対応するmerge方式が実際に返す生成値に適用します。
生成値を確実に報告できないmerge方式で取得を保証しません。書き戻し先はSQL前に検証し、書き戻し失敗を警告で済ませず実行失敗にします。
recordは変更せず、リフレクションで書き換えることもせず、元recordの同一性を使って結果から生成値を取得します。
可変Entityの生成値も結果に保持します。再構築済みrecordの簡易返却は後続の任意機能であり、キー伝播には不要です。
ドライバーのキー順序が不明・曖昧な場合は失敗させるか、文書化した対応方式を使い、子を実行する前に対応を確定します。
キーの取得とcommitは区別し、確定タイミングは以下の契約に従います。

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

生成された親キーは実行単位のRowと対応する可変子Entityのプロパティへ、子の実行前に伝播させます。
record入力は維持し、キーの対応情報を結果に返します。
挿入は親から、明示的に要求された削除は既存の子から親の順序を使います。
初期Entityセッションでも、以下の型付き走査と明示的な更新・削除に対応します。
既存のRow操作は高度な経路で引き続き利用できます。オブジェクトツリーのMerge、DBとの照合、孤児削除、
渡されたグラフ全体を削除する簡易APIは延期し、明示的なセッション削除を任意のHibernate的グラフ永続化とはみなしません。

ルートバッチサイズが制限するのはルートのバッファーであり、子孫全体のメモリではありません。
この制限とDialect・ドライバーによるバッチ分割を報告します。性能の受け入れでは代表的な階層のクエリ数・
ステートメント再利用・バッチ化を確認し、普遍的な高速化やすべての生成キーのバッチ化を保証しません。

### 逐次作成型EntityセッションAPI {#incremental-entity-session-api}

既存グラフ用のinsertTreeに加え、executeと有効なセッションによる手続き的な作成を提供します。
両方の入口は同じRowバインディングとJdbcTreeDataSession実行器へ変換し、ルートのバッチ化、依存順、
Dialect方式、トランザクション所有権を共有します。新しい永続化コンテキスト、汎用的な変更検知、暗黙クエリは導入しません。
以下は提案APIであり、必要な型と関連は事前登録済みとします。

既存実行器がキーを設定する対象はRowです。Entity登録、ルートのスナップショット、キー取得時のRowからEntityへの書き戻し、
同一性による結果取得は新しいアダプターの責務です。既存コールバックで必要なタイミングを公開できなければ、
キー実行を複製せずcoreに最小限の共通通知フックを追加します。

```java
// Proposed API; newEntity registers an insertion, not an immediate INSERT.
var result = mapped.execute(session -> {
    for (int i = 0; i < 10; i++) {
        Order order = session.newEntity(Order::new);
        order.setCustomerId(customerId);
        for (int j = 0; j < 10; j++) {
            OrderDetail detail = session.newEntity(order, OrderDetail::new);
            detail.setProductId(productId);
            detail.setQuantity(1);
        }
    }
});

// Proposed API; immutable input stays unchanged.
var recordResult = mapped.insert(orderRecord);
var generatedValues = recordResult.generatedValues(orderRecord);
```

ルート用のオーバーロードはsupplierを一度呼び、返されたEntityを新しいルートとして登録します。
親付きのオーバーロードは、そのセッションが所有する明示された親の同一性に対して子を登録します。
最後に作ったオブジェクトから親を推測しません。Schemaと宣言済みJavaバインディングから関連を解決します。
supplierがnullを返す場合、同じEntityの再登録、別セッションの親、曖昧な外部キー、不正なルートツリーは該当SQL前に拒否します。
候補の関連が複数ある場合は登録時に一つ選択し、通常のオーバーロードに新しい関連識別子を必須としません。

作成経路は挿入を登録し、選択した行には以下の明示的な読み取り・更新・削除契約を適用します。
newEntityの返却後、現在のルートと子孫の値を業務コードで設定できます。
次のルート作成時に前のルートを確定し、対応する値をスナップショット化して、それ以降の子追加を禁止します。
確定済みEntityは変更せず、後からの変更は追跡・永続化しません。コールバック正常終了時に最後のルートを確定し、残りを実行します。
newEntityから戻っただけで未完成の現在ルートをflushしません。
ルート確定・スナップショットを既存バッチ境界へ接続し、各バッチの最後のルートも値設定が完了してからSQLを実行します。
recordも同じsupplierオーバーロードに完成済みの値を返して登録できます。
未確定の外部キーは実行単位のRowに保持し、recordの変更を必要としません。
コールバック内だけで有効なセッションを外へ持ち出したり、並行利用・再入実行したりしません。

### 型付き階層走査と明示的な書き込み {#typed-hierarchical-traversal-and-explicit-writes}

#### ルートカーソルと同一接続での実行 {#root-cursor-and-same-connection-execution}

型付き走査は公開Stream APIとは異なり、既存の階層実行器はルートカーソルを開いたまま、
同じトランザクション接続で子SELECT・書き込みを実行します。前方専用・読み取り専用と正のルートfetch sizeだけでは、
交互実行の安全性やメモリ上限は証明できません。制約があるのは、次の一部の製品です。

| ドライバー | 同一接続での階層走査 | 規則 |
|---|---|---|
| MySQL Connector/J | MySQLの接続は、通常の結果を最後まで読み終えるまで別のステートメントを実行できない。そのためドライバーは既定でルート結果を全件メモリに保持し、行単位取得（`Integer.MIN_VALUE`）では最初の子読み取りで失敗する | サーバーカーソルから分割して読む `useCursorFetch=true` を必須とする。なければルートクエリの実行前に `UNSUPPORTED` で失敗する。行単位取得は使用しない |
| SQL Server | 前方専用の結果では、ドライバーが次のステートメントの実行前に、残りのルート行をすべてメモリに読み込む | ルートクエリだけを静的サーバーカーソル（`TYPE_SCROLL_INSENSITIVE`）で読む。`Dialect.getTreeRootResultSetType()` が選択し、設定は不要 |
| MariaDB Connector/J | ドライバーが次のステートメントの実行前に、残りのルート行をすべて読み込む。`useCursorFetch` には対応していない | 許可する。ルート行のメモリ上限は保証せず、結果の診断情報で知らせる |
| その他 | 既知の制約なし、または未検証 | 許可する。プロファイルを結果の診断情報に報告する |

カーソルを開いたままにするのはルートクエリだけです。下位の各階層は、ルートのバッチごとに全行を読み切って結果を閉じるため、サーバーカーソルは不要です。
SQL Serverで静的カーソルを使うのは、走査中の更新によって、返されるルートが変わってはならないためです。
ドライバー固有の `TYPE_SS_SERVER_CURSOR_FORWARD_ONLY` では、ORDER BY列を更新すると同じ行が再び返されました。
静的カーソルは、開くときにルートの結果をtempdbへコピーし、ルートのバッチごとに往復が1回増えます。

PostgreSQLは、走査が常に自動コミット無効・正のfetch sizeで動くため、ルート行を分割して取得します。
一覧にないという理由だけでドライバーを拒否しません。別接続、分離レベル変更、定期commitで黙って制約を回避しません。
チャンク・キーセット走査には別途クエリと整合性の契約が必要であり、自動代替にはしません。

実装状況：型付き走査は、段階3で最初の対象とした組み込みH2・HSQLDBに限らず、JdbcTreeDataSessionが対応するすべてのドライバーで利用できます。
テスト済みのデータベースは[利用ガイド](../data/sqlapp-jdbc.md#tree-session)に記載しています。H2・HSQLDBは通常のビルドで、その他は任意実行のDockerテストで検証します。
これらのテストは、すべてのドライバーバージョンや接続設定での動作を保証するものではありません。

登録済みSchemaツリーに対し、型付きのselect、next、getEntityを提供します。
JdbcTreeDataSessionに従い、親ごとのクエリでグラフを再構築しません。
初期のクラス指定APIでは、選択したJava型がテーブル・経路一つ、選択した親関連一つに解決できる必要があります。
曖昧な経路・同一テーブルの再出現は引き続き非対応です。以下は既存APIではなく提案メソッドです。

```java
// Proposed API; every write is explicitly marked.
var processing = mapped.execute(session -> {
    session.select(Order.class, """
        SELECT order_id, customer_id, status
        FROM orders
        WHERE status = /*status*/'READY'
        ORDER BY order_id
        """, Map.of("status", "READY"));
    session.select(OrderDetail.class);

    while (session.next(Order.class)) {
        Order order = session.getEntity(Order.class);
        boolean cancelled = shouldCancel(order);
        while (session.next(OrderDetail.class)) {
            OrderDetail detail = session.getEntity(OrderDetail.class);
            if (cancelled) {
                session.delete(detail);
            } else {
                detail.setQuantity(calculateQuantity(detail));
                session.update(detail);
            }
        }
        if (cancelled) {
            session.delete(order);
        } else {
            order.setStatus("DONE");
            session.update(order);
        }
    }
});
```

selectは要求した読み取りを明示登録します。ルートはコメントSQLとパラメータスナップショットを受け付け、
SQLなしの形式は既存Schemaファクトリーで選択します。子のSQLなしselectは現在のルートバッチに限定して行を読み、
元のキータプルで親と対応付けます。カスタム子クエリでは、既存の子クエリ契約に従い関連列とルートバッチの絞り込みを指定します。
ファサードが自動補修するわけではありません。参加するselectは最初の走査・作成より前にすべて登録し、その実行中はツリー構成を固定します。
selectなしのnextは対処可能なエラーです。selectからCOUNTや書き込みを自動要求しません。

nextは指定型のカーソルだけを進めます。子カーソルは現在の親の子を列挙し、子の走査には有効な親が必要です。
別の親へ進むと未読の子孫カーソルを破棄し、子0件の場合も含め新しい親の子を開始します。
未読行は暗黙更新・削除しません。既存実行器で子の読み取りをルートバッチ単位にまとめ、
getEntityや子の訪問だけで追加SELECTを発行しません。同じ現在行へのgetEntityは同じオブジェクトを返します。
next成功前や走査終了後は、前のEntityを返さず失敗します。この同一性は有効な走査内に限定し、
アプリケーション全体の永続化コンテキスト・キャッシュではありません。

選択した行は内部実行器のテーブル既定操作にかかわらず、明示的にUNCHANGEDで開始します。
可変Entityを編集するだけでは書き込みません。updateは対応行をUPDATEとして指定し、即時SQL実行や列ごとの変更検知を意味しません。
対応する書き込み可能な非キー列、または明示設定した列選択を使います。
部分的なカスタム射影では、選んだ書き込みマッピングに必要な全列、主キー、関連キーが必要です。
未選択列をnull・既定値で上書きせず失敗させます。読み取り専用射影は走査できますが書き込み指定できません。

deleteはその行だけを対象とし、元の解決済み主キータプルを保持します。
指定順にかかわらず既存の実行順序で、削除指定した子を先に、親を後に実行します。
暗黙の子走査、カスケード、コレクション差分削除、孤児削除は追加しません。
そのため必要な子をすべて明示削除していなければ、非カスケード外部キーによる親削除失敗が起こり得ます。そのSQL失敗は保持します。
DB定義のカスケードはDBの動作として扱い、架空の子行件数へ展開しません。

update・deleteは、この実行が所有し、現在のルート・親経路でまだ有効なEntityだけを受け付けます。
別セッション、切り離されたEntity、確定済みEntityは拒否し、切り離されたオブジェクトにはクライアント単体のCRUD APIを使えます。
選択済み行の書き込みは完全な元の主キーで照合し、キー不足・null、キー・親関連列の変更を拒否して、空述語を生成しません。
暗黙の楽観ロック・更新喪失検知は導入しません。updateの重複指定は冪等とし、deleteは保留中のupdateより優先します。
delete後のupdateはエラーです。新規登録した挿入にupdateしてもINSERTを維持します。
未実行の新規Entityのdeleteは、未設定キーでDELETEせず、作成自体を省くよう案内して当初は拒否します。

recordも同じ型付き走査と明示削除を使います。不変オブジェクトの更新にはupdate(originalRecord, replacementRecord)を提供し、
同じマッピング型、変更されていない完全な主キーと親の同一性を要求し、置換recordの非キー値を元の行スロットへ適用します。
どちらのrecordも変更しません。確定前の再指定はそのスロットの保留値を置き換え、結果は元の選択済み同一性に対応付けます。
置換recordを別のEntityとして接続するわけではありません。

### 値の確定と実行境界 {#value-capture-and-execution-boundaries}

| 境界 | 値と許可する操作 |
|---|---|
| select・next・getEntity | 元のキー・関連値を別途保持し、現在行のEntityを生成します。update・deleteまたはnewEntityによる登録までは書き込みません。 |
| update(mutableEntity) | UPDATE対象を指定し、書き込み値は確定境界で取得するため、それまでの追加編集も反映します。プロパティごとの変更追跡はしません。 |
| update(originalRecord, replacementRecord) | 同じ有効行の不変な置換値を指定時に取得し、照合は元のキーを使います。 |
| delete(entity) | 元のキーでDELETE対象に指定します。非キー編集はUPDATEにしません。同一性・キー制約はDML前に検証します。 |
| 同じ型のnext、または祖先の前進 | 移動前に、離れるEntityと有効な子孫を確定します。指定済みの可変書き込み値をスナップショット化し、未指定行は変更しません。確定後のEntityはセッションで操作指定・変更できません。 |
| コールバック正常終了 | 残る有効Entityと新規ルートを確定し、保留操作をすべて実行します。ループの途中終了で未読行を指定せず、既に指定した操作は実行します。 |
| バッチ実行 | 後からの可変オブジェクト状態ではなく確定済みスナップショットをバインドします。キーの割り当て・書き戻しはこの時点で起こり得ます。バッチサイズは実行時点を変えても、どの業務編集を永続化するかは変えません。 |

親は子の走査中も編集でき、子ループ後に合計・状態を更新できます。
次のルートへの前進でその親と子孫を確定し、前述の作成専用ルート境界も同じ確定規則を使います。
有効な選択済み親に対して新しい子を登録できますが、初期APIでは開いたルート選択カーソルと新規ルート作成を混在させません。
カーソル・行スロットを暗黙に再開しません。確定後の変更は永続化されず、依存してはいけません。
実行器によるキー書き戻しは明示的な例外です。コールバック・SQL・マッピング失敗では既存の所有型・借用型トランザクション契約に従って解放します。
未実行の保留編集は失敗時に破棄し、close中に実行しません。

### 生成キーの確定タイミングと失敗 {#generated-key-availability-and-failure}

| 時点 | キーとオブジェクトの状態 |
|---|---|
| newEntity直後 | 挿入対象として登録された段階であり、DB生成キーの取得は保証しません。明示キーは利用できます。未設定の親IDを子へコピーせず、親との関連指定を使います。 |
| 対応するシーケンスの割り当て時 | INSERT前にキーが利用可能になる場合がありますが、行の存在やcommitを意味しません。 |
| バッチ実行中の親INSERT・キー取得後 | 確認できたキーをRowと可変親Entityへ設定し、子INSERT前に子Rowと書き込み可能な可変子Entityの外部キーへ伝播します。不変の親・子は元のコンポーネント値を維持します。 |
| execute正常返却時 | バッファーした挿入は実行済みで、対応する生成キーは可変Entityへ書き戻し済み、両種類のEntityとも結果から取得可能です。借用・Spring管理トランザクションは未コミットであり、所有型でも確認できたcommitだけが永続化を確定します。 |

実行器がキーを割り当て・取得する前に、コールバック内でキーを利用できるとは保証しません。
バッチ境界のflushで先行キーが見える場合はありますが、業務処理の正しさをバッチサイズやドライバーのタイミングに依存させません。
初期セッションAPIは、getterでキーを取得するためだけの暗黙のEntity単位flushを追加しません。

SQL、キー対応付け、変換、setterの失敗は実行失敗とし、資源を解放して既存の所有型・借用型rollback契約に従います。
コールバックがflush・書き戻し例外を捕捉しても、失敗を成功へ変えられません。
書き戻し済みJavaフィールドと割り当て済みシーケンス値は自動rollback・復元しません。
失敗・rollback後は、キーが設定されていてもDB行が存在する証拠にはなりません。
レポートには既知の生成値と、未コミット・commit結果不明を含むトランザクション状態を保持します。
再試行前に対象の可変Entityを破棄・整合させ、古い生成キーを持つオブジェクトを自動再挿入しません。
record入力は失敗時も変更せず、結果・失敗証跡で元の同一性と生成値・実行状態を対応付けます。

## トランザクション・エラー・観測可能な結果 {#transactions-errors-and-observable-results}

| 呼び出し経路 | トランザクション所有者 | 必須動作 |
|---|---|---|
| DataSourceクライアント、外部トランザクションなし | sqlapp-jdbc | 専用接続を取得し、各書き込み操作をauto-commit無効で原子的に実行。成功時commit、失敗時rollback、接続解放 |
| 明示的な呼び出し元Connection | 呼び出し元 | 書き込みはauto-commit無効を要求。commit・rollback・close・トランザクション設定変更をしない。失敗時は呼び出し元がrollback |
| Spring管理の操作 | Spring | Springの接続ライフサイクルと既存の階層トランザクション参加を利用。内部commitなし。書き込みには有効なトランザクションを要求し、不足時は設定方法を案内 |

execute(session -> ...)の一操作は、ルート・子読み取り、すべての書き込みバッチ、最終flushを含むコールバック全体です。
一つの接続・一つのトランザクションを使います。所有型DataSource実行はすべての処理と成功に必要な後処理の後に一度だけcommitし、
失敗時には未コミット処理をrollbackします。借用・Spring管理は呼び出し元の一つのトランザクションに参加し、
commit・rollbackせず未コミットの証跡を返します。バッチ・Entity単位の入れ子トランザクションは追加せず、バッチサイズで原子性境界を変えません。

単独の階層処理は既存のトランザクション所有型入口を使用できます。呼び出し元・Spring管理の階層処理は、
既存のトランザクション参加型入口を使用します。定期commit・再開・チェックポイントは高度なジョブ機能として、
当初の簡易APIから除外します。借用トランザクション内では有効にしません。
Springへの例外変換は通常のrollback規則に従い、元のSQL例外と詳細な証跡を保持します。

書き込み結果は操作識別子、入力順序番号、テーブル識別子、選択した実行方式、影響件数、生成値、トランザクション結果を公開します。
JDBCの不明件数は不明のまま扱い、実行済みとcommit済みを区別します。呼び出し元管理では返却時点の結果は未コミットです。
既存の階層実行レポートとsuppressedされた失敗証跡を保持し、成功booleanに置き換えません。
入力単位の特定ができない場合は、既知のバッチ・範囲と不確実性を報告し、行識別を捏造しません。
commit結果不明も明示し、非冪等な処理の自動再試行は有効にしません。

### 更新・削除の影響件数方針 {#updatedelete-affected-count-policy}

クライアントupdate・delete、バッチ、セッションで指定した書き込みに同じ既定値を適用します。
影響0件は例外・自動INSERTにせず、判明していれば入力ごとの0件結果として報告します。
「対象なし」と断定しません。ドライバーの変更行数・一致行数の意味により、変更のないUPDATEが0件になる場合があるためです。
既知の件数解釈を診断へ出し、接続設定は変更しません。主キーで照合する単一Entity操作で複数行に影響した場合は、
予期しない件数として失敗させ、実際の証跡を保持して所有型・借用型の失敗契約に従います。

JDBCのSUCCESS_NO_INFOは実行成功・影響件数不明であり、0・1に置き換えません。
不明なエントリー数は厳密な件数合計と分け、正確な数を捏造する存在確認・再試行をしません。
EXECUTE_FAILED・バッチ例外は失敗とし、部分件数と入力対応の不確実性を保持します。
任意の「1件必須」方針では、既知の厳密な1件を要求し、0・複数・SUCCESS_NO_INFOは方針違反として通常のrollback処理へ進みます。
これは影響件数の検証であって楽観ロックではなく、ドライバーの文書化された件数解釈に依存します。
標準では0・不明を報告するだけとし、通常利用に厳密件数設定を必須にしません。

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
| 1 | SQLファサード、再利用可能な検索定義、DTOマッピング、list・count・stream読み取り、自動・明示COUNT SQL、実行準備、リソース解決 | 既存パーサー回帰、record・POJO、別名・衝突、null・変換、件数契約、診断、全件実体化しない遅延走査、0件・EOF、短絡終了、利用側・マッピング・JDBC例外、重複close、部分的なオープン失敗の解放、単独読み取りトランザクション・借用接続の所有権、ドライバー必須条件と選択方式、以下のCOUNT受け入れ条件 |
| 2 | SchemaベースCRUD、UPSERT（merge/batchMerge）、複合キー、バッチ、Spring連携 | 生成SQLとH2・HSQLDB実行、UPSERTの挿入・更新分岐、複合主キー・明示的な一意照合キー、生成値、省略・nullの区別、固定・動的形状、rollbackと未コミット状態、接続寿命、Springの有効なトランザクション内でのStream消費・close、トランザクション不足エラーとrollback規則、非対応のUPSERTバージョン・方式ではSELECT後INSERTに代替せず失敗 |
| 3 | Java階層挿入アダプター、逐次execute/newEntityセッション、型付き階層select/next/getEntity、明示update/delete | 複合キーを含む親キー伝播、可変Entityのキー・外部キー書き戻し、recordの結果取得、割り当て・バッチ実行・execute返却前後の確定タイミング、ルート確定とバッチ境界での完全なスナップショット、入力とキーの対応、ルートバッファー上限、クエリ・バッチ数、設定済みフィールドを残すrollback、setter失敗、非対応グラフ・セッション利用の拒否、以下の走査・書き込み受け入れ条件 |
| 4 | Javaスキーマ宣言と開発ツール連携 | 管理範囲・削除・リネーム、補足情報の矛盾、成果物の決定性、既存移行検証器、HTML・ER生成、再現可能なテストデータ連携 |
| 5 | 任意のBoot starterと追加アダプター | 利用者定義クライアントの優先、複数DataSource・曖昧な設定、起動時DDL・ネットワーク経由のメタデータ探索なし |

すべての段階を実装済みです。変更するときは、Java 25とGradle Wrapperを使い、
変更テストクラス、対象モジュール、直接依存モジュールの順に検証します。
既存の出発点には[SQL評価テスト](../../sqlapp-core/src/test/java/com/sqlapp/jdbc/sql/JdbcSqlEvaluationOrderTest.java)、
[借用トランザクションテスト](../../sqlapp-core/src/test/java/com/sqlapp/jdbc/sql/JdbcTreeDataSessionBorrowedTransactionTest.java)、
[受注処理例](../../sqlapp-core-h2/src/test/java/com/sqlapp/data/db/dialect/h2/examples/JdbcTreeDataSessionOrderExampleTest.java)があります。
これらはsqlapp-jdbc専用の新規テストの代わりにはなりません。
外部DBテストには明示的に許可された接続先と認証情報が必要です。
製品・バージョン、ドライバー、検証した操作を分けて記録し、既存Dialect対応を新ファサードの検証済みとはみなしません。

段階1のCOUNTテストには、list-count-list・count先行の非破壊再利用、パラメータスナップショット、
null・非nullのテンプレート分岐、変換後の正しいバインド順、明示テキスト・リソース優先とパラメータ不足を含めます。
0件、DISTINCT、グループ結果・HAVING、JOIN、UNIONとUNION ALL、スカラー集約、
並び替え、行制限、SQLキーワードを含むコメント・リテラル、intを超える件数を含む厳密なlong検証、
非対応構造と明示指定による解決、全件読み取りを行わない接続・リソース解放を検証します。
SQL ServerのCOUNT_BIGと合法なCTE・並び替え処理、Oracleのラップ構文、H2・HSQLDBでの実行を確認します。
外部DBでの等価性テストは許可に基づく任意実行とし、未検証のDialect・SQL形式を分けて記録します。

ストリーミングの受け入れには、Oracle、PostgreSQL、SQL Server、MySQLの任意実行ドライバーテストも必要です。
文書化したfetch・トランザクション方式、途中close、クライアント側の全件実体化を避けた大量結果取得を検証します。
SQL Serverの途中close時の時間・読み捨て、MySQLの構成済みカーソル方式は個別に検証し、H2・HSQLDBやモックResultSetから推定しません。
未実行の実DBテストは未確認の証跡として記録し、ストリーミングを初期APIの対象から除外する理由にはしません。

段階2では、既定・1件必須方針の0件・1件・予期しない件数・SUCCESS_NO_INFO、混在バッチ結果とrollback、
nullのmergeキーと完全な代替一意キー、階層MERGE・非ネイティブ代替を使わないこと、部分射影拒否と明示更新列を検証します。
生成値保持の明示指定、権限・設定・後処理失敗、SQL Serverの対象テーブル切り替えも確認します。
先にflushしたバッチを含むコールバック全体のrollbackと借用トランザクション所有権を検証します。
段階3では同一接続でのルート・子・書き込みプロファイルも受け入れ条件とし、`useCursorFetch=true` のないMySQL Connector/Jの拒否を含めます。

段階3の走査テストには、子0件・子ありの複数ルート、子ループの途中終了と親の前進、
getEntityの同一性と不正なカーソル状態、親ごとのSELECTがないこと、未指定の可変編集で書き込まれないこと、
update指定後から確定前の追加編集、確定後の編集が反映されないことと遅い操作指定の拒否を含めます。
元の複合キー、キー・外部キー変更拒否、部分射影の書き込み拒否、record置換更新、指定順に依存しない明示的な子優先削除、
子削除不足による外部キー失敗、操作競合、選択済み親への子挿入、先行バッチ実行後のrollbackを検証します。
既存のRowによる受注処理例を意味論の根拠として再利用しますが、型付きマッピング、select登録、操作指定、確定境界の接続は新規アダプターの責務です。
既存境界で必要なスナップショット・通知を公開できない場合に限ってcoreに最小限のフックを追加し、階層実行器を複製しません。

## 互換性と実装前に確定する事項 {#compatibility-and-decisions-still-to-finalize}

この提案は現在のAPI、XML形式、依存関係、DBを変更しません。新ファサードは既存の意味論を組み合わせて使い、
必要な共通修正は呼び出し元・テストをまとめて更新し、1.0前の方針に従って非互換変更を報告します。
アプリケーション固有のマッピングを保持するためにSchema XMLを書き換えません。

実装前に、公開型・パッケージ・アノテーション名、プログラム指定の対応表現、Javaスキーマ管理情報の成果物形式、
結果・例外型、Spring・Bootの対応バージョン範囲を確定します。
これらは限定されたAPI設計事項であり、新しいクエリDSL、状態追跡器、移行実行器の開発は不要です。
完全なSQL静的検証、動的分岐の網羅検証、任意グラフ、楽観ロック、Javaへの逆生成は、
初期製品の約束に含めず、明示的な後続作業として扱います。
