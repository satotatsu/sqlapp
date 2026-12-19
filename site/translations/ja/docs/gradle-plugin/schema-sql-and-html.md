# Schema XML、SQL、および HTML タスク {#schema-xml-sql-and-html-tasks}

[タスクガイド](README.md) · [セットアップと接続構成](getting-started.md)

Schema XML は、これらのタスク間の共有表現です。 SQL の生成で適切なDialectを解決できるように、データベースの製品/バージョン情報を XML に保持します。以下の例では、セットアップ ガイドのプラグインとランタイムの依存関係がすでに構成されていることを前提としています。

関連する例では、新しいエクスポートに `schemas/latest` を使用し、レビュー済みのスナップショットに `schemas/baseline` を使用します。その `generateDiffSql` はこれらの場所を比較し、`generateSql` と `generateHtmlDocs` はベースラインを消費します。メタデータをエクスポートしても、ドキュメントや移行の生成に使用される入力が変更されることがないため、この分離は役立ちます。

## データベースメタデータのエクスポート {#export-database-metadata}

`exportSchemaXml` は、構成されたデータベースを読み取り、Schema XML に書き込みます。

```groovy
tasks.named('exportSchemaXml') {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    includeSchemas.add('public')
    excludeTables.add('temporary_work')
    target = 'catalog'
    dumpRows = false
    outputDirectory = layout.buildDirectory.dir('schema')
    outputFileName = 'Catalog.xml'
}
```

 | プロパティ | 種類 | 行動 | 
|---|---|---|
 | `dataSource` | ネストされた構成 | 検査するデータベース | 
 | `target` | `Property<String>` | メタデータのルート。コマンドのデフォルトは`catalog`です | 
 | `outputDirectory` | `DirectoryProperty` | XML 宛先ディレクトリ。予測可能な出力のために明示的に設定する | 
 | `outputFileName` | `Property<String>` | 出力ディレクトリ内のファイル名。別のタスクがファイルを使用するときに指定します | 
 | `includeSchemas`, `excludeSchemas` | `ListProperty<String>` | Schemaの選択 | 
 | `includeTables`, `excludeTables` | `ListProperty<String>` | テーブルの選択 | 
 | `dumpRows` | `Property<Boolean>` | コマンドのデフォルトは `true`。 `false` を使用してメタデータのみをエクスポートします | 
 | `includeRowDumpTables`, `excludeRowDumpTables` | `ListProperty<String>` | メタデータの選択とは別に、行ダンプのための追加の選択 | 

行ダンプの選択には、大文字・小文字を区別するテーブル名 (`CUSTOMER`) または
スキーマ修飾名 (`PUBLIC.CUSTOMER`) を指定できます。`*` は任意の文字列に一致し、
`CUSTOMER*`、`PUBLIC.*`、`APP*.CUSTOMER*` のように指定できます。
除外指定は包含指定より優先されます。タスクの包含リストが未設定または空の場合は
行ダンプを制限しません。行ダンプを無効にするには `dumpRows = false` を指定します。

### メタデータターゲットの選択 {#choose-the-metadata-target}

`target` は `MetadataReader` を選択します。これは任意の XML 要素名ではありません。デフォルトで最も安全な完全なスナップショットは `catalog` です。出力コントラクトに意図的にそのオブジェクト タイプのみが含まれる場合は、より狭いターゲットを使用します。

一般的なターゲットは次のとおりです。

 | 範囲 | 特異な例 | 収集例 | 
|---|---|---|
 | データベース階層 | `catalog`, `schema`, `table` | `catalogs`, `schemas`, `tables` | 
 | Schema オブジェクト | `view`, `mview`, `sequence`, `domain`, `type`, `synonym`, `function`, `procedure`, `trigger`, `externalTable` | 対応する複数名 (`views`、`sequences`、`procedures` など) | 
 | Catalog オブジェクト | `tableSpace`, `user`, `role`, `setting`, `objectPrivilege`, `routinePrivilege` | 対応する複数名 | 
 | テーブルの子 | `column`, `uniqueConstraint`, `checkConstraint`, `foreignKeyConstraint` | 対応する複数名 | 

追加のリーダーには、パッケージ、パッケージ本体、データベース リンク、パブリック シノニム、テーブル リンク、ルール、定数、XML スキーマ、演算子、ディメンション、イベント、マスク、パーティション関数/スキーム、アセンブリ、特権/メンバー オブジェクトが含まれます。利用できるかどうかは、選択したDialectとサーバーのバージョンによって異なります。解決されたDialectが要求されたリーダーを提供しない場合、ターゲットは失敗します。

単数形は返されたオブジェクトを直接書き込みます。選択とデータベース スコープが予期される単一のルート オブジェクトを保証する場合にのみ使用します。複数形はコレクション ルートを追加し、複数のオブジェクトが一致する場合に適しています。たとえば:

```groovy
tasks.named('exportSchemaXml') {
    target = 'tables'
    includeSchemas.add('public')
    includeTables.addAll('customer', 'orders')
    dumpRows = false
    outputDirectory = layout.buildDirectory.dir('schema')
    outputFileName = 'Tables.xml'
}
```

後で SQL、ドキュメント、関係、または移行作業で所有権と製品メタデータに関連する必要がある場合は、`catalog` または `schema` を優先します。テーブルのみまたは列のみのエクスポートは、集中的な検査には便利ですが、スキーマ間の関係を解決したり、オフラインでDialectを選択したりするために必要なコンテキストが省略される可能性があります。

`exportAccessSchemaXml` と `exportSqliteSchemaXml` は、この JDBC エクスポートの出力ディレクトリとファイル名の代わりに、`inputFile` と `outputFile` を受け取ります。構成と制限については、[ファイルエクスポートの例](README.md#export-an-access-file) を参照してください。

## 2 つのスキーマ スナップショットを比較する {#compare-two-schema-snapshots}

```groovy
tasks.named('diffSchemaXml') {
    originalFile = layout.projectDirectory.file('schemas/before.xml')
    targetFile = layout.projectDirectory.file('schemas/after.xml')
}
```

`./gradlew diffSchemaXml` を実行します。両方のプロパティは `RegularFileProperty` 入力です。`originalFile` は古いスキーマで、`targetFile` は目的のスキーマです。このタスクは、コマンド ログを通じて比較をレポートします。移行 SQL ファイルは書き込まれません。上級の呼び出し元は、`equalsHandler` を設定してスキーマの等価性をカスタマイズできます。対応する SQL を生成するときに同じ比較ルールを使用します。

シーケンスとアイデンティティの次の値 (`lastValue`、`identityLastValue`) は挿入のたびに進むため、既定では比較されません。移行を検証するか、`RESTART` ステートメントを生成するには、それらを明示的に比較します。 `diffSchemaXml`、`generateDiffSql`、および `synchronizeSchema` に同じ設定を使用します。

```groovy
tasks.named('generateDiffSql') {
    equalsHandler { compareSequenceValues = true }
}
```

変更された次の値は、PostgreSQL、H2、HSQLDB では `ALTER SEQUENCE ... RESTART WITH` になり、Oracle 18c 以降では `RESTART START WITH` になります。その場で再起動できないデータベース (18c より前の Oracle、DuckDB) および Db2 は、自動的には再起動されず、スキップするのではなくシーケンス名で失敗します。 CREATE は、既知の次の値でシーケンスを開始します。Oracle および DuckDB はそれを `START WITH` として使用します。 PostgreSQL、H2、および HSQLDB は、元の `START WITH` を保持し、再起動を追加します。 Firebird はジェネレーターを設定します。 Db2 CREATE は決して適用されません。

Schema 読み取りにより、データベースが値を消費せずに公開するこれらの次の値が埋められます。キャッシュのために実際のカウンタよりも前の値は許可されます。値がそれを下回ることがありません。

 | 読む | シーケンス | ID / 自動インクリメント | 
|---|---|---|
 | 次の値 | PostgreSQL (および YugabyteDB)、Oracle、Db2、H2、HSQLDB、DuckDB、Firebird、SQL Server、MariaDB (`next_not_cached_value`)、CockroachDB、SAP HANA (`M_SEQUENCES`) | PostgreSQL, Oracle 12c+, Db2, H2, HSQLDB, SQL Server, Firebird 3+, MySQL, SAP ASE (`next_identity`), SQLite `AUTOINCREMENT` (`sqlite_sequence`) | 
 | 不明のまま | Vertica (そのカタログはカウンターではなく、配布された値の数を報告します)、Phoenix (CREATE は代わりに明示的な `startValue` を受け取ります) | 挿入されたキーに続く、`AUTOINCREMENT` のない SQLite rowid キー | 

リーダーが認識できない次の値 (シーケンスに対する権限の欠落) は、読み取りに失敗するのではなく、不明のままになります。 MySQL 8.0.3+ は、読み取り用に `information_schema_stats_expiry` を 0 に設定して `AUTO_INCREMENT` を読み取るため、キャッシュされたテーブル統計によって最近の挿入が隠蔽されません。

パーティションはパーティションポリシーで保守するため（[パーティションの保守](partition-maintenance.md)）、比較は既定で、両側にあるパーティション分割された表のパーティションを外します。PostgreSQL のパーティション（`PARTITION OF` の表）と、ほかのデータベースのパーティションの一覧です。そうしないと、固定のスキーマとの比較が、保守で作ったパーティションを行ごと削除してしまいます。新しいパーティション分割された表はパーティションごと作成し、パーティション キーの変更は引き続き比較します。比較でパーティションを作成、変更、削除するには、次のように設定します。

```groovy
tasks.named('generateDiffSql') {
    equalsHandler { comparePartitions = true }
}
```

`comparePartitions` のとき、PostgreSQL でパーティションになった表は ATTACH します (`ALTER TABLE parent ATTACH PARTITION table FOR VALUES ...`。境界はスキーマのもので、ほかの変更の後に実行します)。パーティションでなくなった表は DETACH します (`ALTER TABLE parent DETACH PARTITION table`。ほかの変更の前に実行します)。そのほかのパーティションの変更 (パーティション キーの変更と、`comparePartitions` のときは子パーティションの境界や親表の変更) は、該当する変更をすべて並べたエラーで SQL の生成を止めます。新しい境界を DETACH と ATTACH で付け直すと、すべての行を検査し、デフォルトパーティションをロックするためです。境界は意味で比較するため、別のタイムゾーンで読んだ境界 (同じ時刻の `+09` と `+00`) は変更になりません。これらの変更を除いて残りの SQL を生成するには、次のように設定します。

```groovy
tasks.named('generateDiffSql') {
    equalsHandler { skipPartitionChanges = true }
}
```

除いた変更は、生成された SQL の先頭に `-- WARNING: not applied, ...` のコメント (`SqlType.COMMENT`) として書き出されます。

## CREATE SQL を生成 {#generate-create-sql}

```groovy
tasks.named('generateSql') {
    targetFile = layout.projectDirectory.file('schemas/after.xml')
    sqlType = 'CREATE'
    outputDirectory = layout.buildDirectory.dir('sql/create')
    outputAsMultiFiles = true
    encoding = 'UTF-8'
}
```

`./gradlew generateSql` を実行します。このワークフローには `targetFile` が必要です。 `sqlType` は、sqlapp の SQL 型にマップされた文字列です。コマンドのデフォルトは `CREATE` です。 `includeSchemas`、`excludeSchemas`、`includeTables`、および `excludeTables` は、生成された操作をフィルターできます。利用可能な操作は、オブジェクトとデータベースの言語によって異なります。

## 変更の生成 SQL {#generate-change-sql}

```groovy
tasks.named('generateDiffSql') {
    originalFile = layout.projectDirectory.file('schemas/before.xml')
    targetFile = layout.projectDirectory.file('schemas/after.xml')
    outputDirectory = layout.buildDirectory.dir('sql/diff')
    outputAsMultiFiles = true
    withVersionDown = false
    encoding = 'UTF-8'
}
```

`./gradlew generateDiffSql` を実行します。両方の XML 入力が必要です。 `withVersionDown` を明示的に設定します。これは、規則なしで非オプションのタスク入力として宣言されます。スキーマを変更しないと、SQL ファイルは生成されません。両方の SQL ジェネレーターは、SQL をファイルまたは標準出力に書き込みます。生成されたステートメントはデータベースに適用されません。移行で使用する前に、特に列を削除または変更する場合は、出力を確認してください。

定義が変わったトリガー・ビュー・関数・プロシージャは置き換えます。SQL Server 2016 SP1 以降は権限を保つ `CREATE OR ALTER` を使い、そのオブジェクト用の ALTER を持たない製品では DROP して作り直すため、付与した権限は付け直してください。以前は SQL Server・MySQL・H2 などでこの変更に SQL が出ず、移行先に古い定義が残っていました。

### SQL 出力オプション {#sql-output-options}

 | プロパティ | 種類 | 省略時の動作 | 
|---|---|---|
 | `outputDirectory` | `DirectoryProperty` | SQL は標準出力に送信されます | 
 | `outputAsMultiFiles` | `Property<Boolean>` | `true`: SQL 操作ごとに 1 つのファイル | 
 | `encoding` | `Property<String>` | 生成された SQL ファイルの場合は `UTF-8` | 
 | `changeNumberStep` | `Property<Object>` を数値に変換 | 生成された変更番号間の 10 | 
 | `numberOfDigits` | `Property<Object>` を数値に変換 | 19 の数字、ゼロで埋められます | 
 | `lastChangeNumber` | `Property<Object>` を数値に変換 | 出力ディレクトリ内の既存の最新の SQL バージョンを使用します。それ以外の場合は、タイムスタンプから派生した数値を使用します。 | 

既存の出力ディレクトリの SQL バージョンは、`lastChangeNumber` よりも優先されます。したがって、以前の出力を含むディレクトリに生成すると、後続の実行で新しい番号を割り当てることができます。決定的な単一ファイルの上書きとして扱うのではなく、レビュー済みの変更セットごとに専用のディレクトリを使用します。

`generateSql` は、操作を 1 つの番号付きファイルに結合するための `outputAsMultiFiles = false` をサポートしています。 `generateDiffSql` の場合は、上記の複数ファイルの例を推奨します。単一ファイルの実装では、既存のディレクトリと存在しないパスが区別されますが、Gradle ではプロパティが出力ディレクトリとして宣言されます。 `withVersionDown` は、その単一ファイル ブランチでのみ使用されます。マルチファイルモードでは効果がありません。これらは現在の実装上の制限です。

## HTML ドキュメントと ER 図を生成する {#generate-html-documentation-and-er-diagrams}

```groovy
tasks.named('generateHtmlDocs') {
    targetFile = layout.projectDirectory.file('schemas/after.xml')
    outputDirectory = layout.buildDirectory.dir('docs/database')
}
```

`./gradlew generateHtmlDocs` を実行し、HTML 出力ディレクトリを検査します。このタスクは保存されたメタデータを使用し、データベースとは独立して実行できます。生成されたサイトのページ、テーブルの詳細、ER ナビゲーション、および出力レイアウトについては、[HTML データベースのドキュメント](../schema/html-documentation.md) を参照してください。

出力には、構文強調用のローカル `assets/` と同梱ライブラリのライセンス表示を含みます。表の操作や閲覧にCDNへの接続は不要です。

 | プロパティ | 種類 | 目的 | 
|---|---|---|
 | `targetFile` | `RegularFileProperty` | 単一ファイルのワークフローの場合は、Schema XML を入力します。 | 
 | `outputDirectory` | `DirectoryProperty` | 生成されたドキュメントの保存先 | 
 | `dictionaryFileDirectory` | `DirectoryProperty` | ドキュメント用のオプションの辞書ファイル | 
 | `foreignKeyDefinitionDirectory` | `DirectoryProperty` | オプションの仮想外部キー定義 | 
 | `viewpointsFile` | `RegularFileProperty` | オプションの外部視点の定義 | 
 | `viewpointId` | `Property<String>` | 名前付きビューポイントを選択します | 
 | `multiThread` | `Property<Boolean>` | オプションのコマンドスレッドオーバーライド | 
 | `renderOptions` | `Property<RenderOptionExtension>` | 高度なレンダリング設定 | 

視点固有のドキュメントの場合は、タスクに以下を追加します。

```groovy
viewpointsFile = layout.projectDirectory.file('viewpoints.yaml')
viewpointId = 'sales'
```

YAML 形式、テーブル解決ルール、ローダー生成での再利用については、「[Schemaの視点](../schema/viewpoints.md)」を参照してください。ビューポイントには、基になる XML を変更せずに、共有 Schema モデルのテーブルを含めることができます。

### Mermaid ER 図のダウンロード {#downloading-mermaid-er-diagrams}

HTML 生成では、`diagrams/` のすべての SVG の隣に UTF-8 Mermaid ER ソース (`.mmd`) も書き込みます。 ER 図の上にある **Mermaid (.mmd)** ダウンロード リンクを使用して、ソースを取得します。これは、物理名/論理名、コンパクト/詳細列の選択を含む、カタログ、スキーマ、およびビューポイント図に適用されます。ファイルを生成するために追加の構成や Mermaid のインストールは必要ありません。関係ページとスキーマの詳細には、引き続き SVG が表示されます。テーブルの詳細ページには、関係図や視点図は埋め込まれません。

ER エンティティ エイリアスをサポートする Mermaid レンダラーを使用して、ダウンロードしたソースを開きます ([Mermaid ER 構文](https://mermaid.js.org/syntax/entityRelationshipDiagram) を参照)。リポジトリには、列、キー マーカー、外部キー、継承テーブル、パーティション テーブルを含む完全な [Mermaid出力サンプル](../examples/sqlapp-er-diagram.mmd) が含まれています。テーブルには生成された ID と修飾された表示ラベルがあるため、異なるスキーマ内で同じテーブル名は区別されます。 Mermaid 構文で許可されている場合、列名は変更されません。正規化された名前には、衝突する場合にのみ数値接尾辞が付けられます。コメントには、正規化および `NOT NULL` 中に失われた詳細のみが含まれ、表示される名前とタイプの繰り返しが回避されます。主キー、外部キー、一意キーがマークされます。外部キーは両方のテーブルが含まれている場合にのみ発行され、null 可能性と一意性によってカーディナリティが決まります。複合キーは、制約ごとに 1 つの関係を生成します。

`child }o..o{ parent : "inherits"` と `child }o..|| parent : "partition of"` を使用して両方のエンドポイントが選択された場合、継承とパーティション テーブルの関係も出力されます。これらのラベルは、外部キーではなくテーブル構造を表します。エンドポイント マーカーは、行のカーディナリティではなく、テーブル レベルの多重度を表します。継承では複数の親が許可されます。パーティション テーブルには、直接のパーティションの親が 1 つあります。生成されたソースには、この説明がコメントとして含まれます。同じ親が継承メタデータとパーティション メタデータの両方として記録される場合、`partition of` のみが出力されます。マルチレベル パーティションは、選択された各子/親ペアを出力します。個別の Schema テーブルとしてモデル化されていないパーティションは、エンティティとして合成されません。 SVG レイアウト/スタイル情報はエクスポートされません。

Java 呼び出し元の場合、`sqlapp-elk-svg` の `new TableMermaidCreator().generate(tables)` は Schema テーブルから直接ソースを生成します。論理名のコンストラクターに `NameMode.LOGICAL` を渡します。 `TableSvgCreator.generateMermaid(tables)` はさらに、SVG 作成者の列選択とテーブル オーバーライドを使用します。これらは追加的な API です。既存のタスクのプロパティと SVG 出力形式は変更されません。

### テーブル DDL {#table-ddl}

各テーブル詳細ページには、同じ Schema テーブルから生成されたエスケープされた SQL で強調表示された `CREATE` DDL を含む **DDL** タブがあります。ジェネレーターは、カタログ製品メタデータからデータベース言語を選択します。製品メタデータのない Schema XML は、sqlapp の既定のDialectを使用し、データベース接続なしでスタンドアロンのドキュメントを生成できます。 DDL の生成に失敗すると、空のタブや誤解を招くタブが生成されるのではなく、HTML コマンドが失敗します。

## 実装とテストのリファレンス {#implementation-and-test-references}

- [ExportSchemaXmlTask](../../sqlapp-gradle-plugin/src/main/java/com/sqlapp/gradle/plugins/ExportSchemaXmlTask.java) および [輸出テスト](../../sqlapp-gradle-plugin/src/test/groovy/com/sqlapp/gradle/plugins/ExportSchemaXmlTaskTest.groovy)
- [GenerateSqlTask](../../sqlapp-gradle-plugin/src/main/java/com/sqlapp/gradle/plugins/GenerateSqlTask.java) および [SQL 生成テスト](../../sqlapp-gradle-plugin/src/test/groovy/com/sqlapp/gradle/plugins/GenerateSqlTaskTest.groovy)
- [GenerateDiffSqlTask](../../sqlapp-gradle-plugin/src/main/java/com/sqlapp/gradle/plugins/GenerateDiffSqlTask.java)
- [GenerateHtmlDocsTask](../../sqlapp-gradle-plugin/src/main/java/com/sqlapp/gradle/plugins/GenerateHtmlDocsTask.java) および [HTML 生成テスト](../../sqlapp-gradle-plugin/src/test/groovy/com/sqlapp/gradle/plugins/GenerateHtmlDocsTaskTest.groovy)
