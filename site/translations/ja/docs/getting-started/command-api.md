# コマンド API の開始 {#command-api-getting-started}

[ドキュメント一覧](../README.md) · [セクション一覧](README.md)

`sqlapp-command` は、メタデータのエクスポート、HTML ドキュメント、ファイル変換、データ生成、SQL の実行、正規化、および移行のための Java コマンド クラスを提供します。これらは、Gradle プラグインによって呼び出されるコマンド実装と同じです。

アプリケーションまたは別のビルド ツールで明示的な Java 制御が必要な場合は、コマンド クラスを使用します。通常の Gradle ビルドの場合、`com.sqlapp.db` タスクは、これらのコマンドに関する型指定された入力、タスクの順序付け、および出力宣言を提供します。

## 依存関係を追加する {#add-the-dependency}

Gradle:

```groovy
dependencies {
    implementation 'com.sqlapp:sqlapp-command:<sqlapp-version>'
    runtimeOnly 'com.sqlapp:sqlapp-core-postgres:<sqlapp-version>'
    runtimeOnly 'org.postgresql:postgresql:<jdbc-driver-version>'
}
```

Maven:

```xml
<dependency>
  <groupId>com.sqlapp</groupId>
  <artifactId>sqlapp-command</artifactId>
  <version>YOUR_SQLAPP_VERSION</version>
</dependency>
```

データベースに接続するコマンドの実行時に、一致するDialectと JDBC ドライバーを追加します。 `sqlapp-command` は、コア Schema モデルと ELK レンダラーを推移的に公開します。完全な依存関係の例については、[Maven はじめます](maven.md) または [公開された成果物](../artifacts.md) を参照してください。

## 移行パッケージ {#migration-packages}

移行コマンドは、`com.sqlapp.data.db.command.migration` の下で重点を置いたサブパッケージを使用します。

- `migration.schema` は、バージョン管理され反復可能なスキーマの移行、計画、検証、履歴、および実行レポート用です。
- `migration.environment` 移行環境のキャプチャと比較用。
- `migration.bulk` 一括データ移行の場合。
- `migration.snapshot` タイプ 2 スナップショット実行の場合。
- `migration.legacy`: 従来の階層、マッピング、ローダー生成用。
- オフラインのソース評価、ターゲット マッピング、および DDL 成果物検証用の `migration.assessment`。そして
- データ、変換、およびカットオーバーのチェックには `migration.verification`。

`migration.internal` には共有実装ヘルパーが含まれており、サポートされているアプリケーション API ではありません。

## データベースなしで移行 DDL を検証する {#verify-migration-ddl-without-a-database}

`VerifyDatabaseMigrationDdlPhasesCommand` は、最も単純な整合性チェックのために評価コマンドによって生成されたディレクトリのみを必要とします。

```java
import java.io.File;

import com.sqlapp.data.db.command.migration.assessment.VerifyDatabaseMigrationDdlPhasesCommand;

VerifyDatabaseMigrationDdlPhasesCommand command =
        new VerifyDatabaseMigrationDdlPhasesCommand();
command.setDirectory(new File("build/reports/access-target-phases"));
command.run();

var evidence = command.getVerificationReport();
```

これにより、マニフェスト、5 つの DDL チェックサム、フェーズ マーカー、および共通の出所が検証されます。データベースは開きません。評価レポート、予期されるフィンガープリント、および準備ポリシーはオプションの設定ツールです。導入の場合、`setRequireDeploymentReady(true)` は、評価レポートと 2 つの承認されたフィンガープリントを設定した後、高レベルのゲートを提供します。完全な 2 パス承認フローについては、[データベース移行の評価](../gradle-plugin/database-migration-assessment.md) を参照してください。

## データベースのメタデータを Schema XML にエクスポート {#export-database-metadata-to-schema-xml}

アプリケーションで作成した `DataSource` を指定し、メタデータを選択し、出力を構成して、`run()` を呼び出します。

```java
import java.io.File;
import javax.sql.DataSource;

import com.sqlapp.data.db.command.ExportSchemaXmlCommand;

DataSource dataSource = createApplicationDataSource();

ExportSchemaXmlCommand command = new ExportSchemaXmlCommand();
command.setDataSource(dataSource);
command.setCloseDataSource(false);
command.setTarget("catalog");
command.setIncludeSchemas("public");
command.setOnlyCurrentSchema(false);
command.setDumpRows(false);
command.setOutputDirectory(new File("build/schema"));
command.setOutputFileName("Catalog.xml");
command.run();
```

これにより、UTF-8 Schema XML が `build/schema/Catalog.xml` に書き込まれます。親ディレクトリは必要に応じて作成されます。

`target` は、`catalog`、`schema`、`table` などのメタデータ ルートを識別します。ワークフローで予期される単数形または複数形を使用します。 `includeSchemas` および `includeObjects` はメタデータ名をフィルターします。 `onlyCurrentCatalog` のデフォルトは true で、`onlyCurrentSchema` のデフォルトは false です。

[メタデータターゲットリファレンス](../gradle-plugin/schema-sql-and-html.md#choose-the-metadata-target) には、一般的なカタログ、スキーマ、テーブル、および制約レベルのリーダーがリストされています。同じ目標値が Java コマンドと Gradle タスクに適用されます。

コマンドの `dumpRows` のデフォルトは true です。メタデータのみのスナップショットの場合は、明示的に false に設定します。これを有効にすると、XML が書き込まれるときにテーブル行が読み取られ、出力が大きくなったり、データベースに残すべきではないデータが公開されたりする可能性があります。

## データベース接続なしで HTML を生成する {#generate-html-without-a-database-connection}

`GenerateHtmlDocsCommand` は保存された Schema XML を読み取るため、`DataSource` は必要ありません。

```java
import java.io.File;

import com.sqlapp.data.db.command.html.GenerateHtmlDocsCommand;

GenerateHtmlDocsCommand command = new GenerateHtmlDocsCommand();
command.setTargetFile(new File("build/schema/Catalog.xml"));
command.setOutputDirectory(new File("build/docs/database"));
command.setMultiThread(true);
command.run();
```

Java で構築されたモデルの場合は、それを XML として保存し、同じパブリック ファイル エントリ ポイントを使用します。

```java
File snapshot = new File("build/schema/Catalog.xml");
java.nio.file.Files.createDirectories(snapshot.toPath().getParent());
catalog.writeXml(snapshot);
command.setTargetFile(snapshot);
command.setOutputDirectory(new File("build/docs/database"));
command.setMultiThread(false);
command.run();
```

`setCatalog` は保護されており、直接のパブリック コマンド エントリ ポイントではありません。保存された XML は、レビューと再生成のための再現可能な入力も提供します。

辞書ファイル、論理関係、ビューポイント、データ ファイル ディレクトリ、およびレンダリング オプションはオプションです。それらの Gradle プロパティ名は、対応するコマンド セッターに厳密にマップされます。 [Schema XML、SQL、および HTML タスク](../gradle-plugin/schema-sql-and-html.md)を参照してください。

## DataSource と接続の所有権 {#datasource-and-connection-ownership}

`AbstractDataSourceCommand` は、指定された `DataSource` から接続を取得し、コマンド アクションの後に接続を解放します。そのトランザクション実行パスのデフォルトは `closeDataSource` から true で、閉じることができる DataSource を閉じることもできます。

アプリケーションがプールを所有する場合、または DataSource を再利用する場合は、常に次のように設定します。

```java
command.setCloseDataSource(false);
```

次に、具体的な型が `AutoCloseable` または `Closeable` を実装している場合は、アプリケーション境界で DataSource を一度閉じます。すべての `javax.sql.DataSource` に `close()` メソッドがあると想定しないでください。

現在、メタデータ エクスポートでは非トランザクションの接続解放パスが使用され、DataSource を閉じずに借用した接続が閉じられます。 `closeDataSource(false)` を設定しても、呼び出し元の所有権が明示的になり、トランザクション動作を持つ別のコマンドに切り替えるときにコードが保護されます。

コマンドは、他の場所でキャプチャされた接続ではなく、プール自体を受信する必要があります。コマンドの実行中は、借用した接続を閉じたり返したりしないでください。

## トランザクションと失敗 {#transactions-and-failures}

トランザクション コマンドは、借用した接続での自動コミット、正常な作業後のコミット、例外後のロールバックを無効にします。メタデータおよびファイルのみのコマンドは、代わりに非トランザクション パスを使用する場合があります。 1 つのトランザクションで操作全体がカバーされると想定する前に、特定のコマンドを確認してください。バルクおよび移行ワークフローでは、チャンク、テーブル、またはフェーズの境界を定義できます。

`AbstractCommand` は例外ハンドラーを使用します。既定のハンドラーは失敗を実行時例外に変換するため、`run()` は呼び出し元に失敗を報告します。コマンドは Log4j を通じてログを記録し、設定された出力ストリームに進行状況を書き込む場合もあります。ログ出力を成功シグナルとして扱わないでください。例外が伝播し、予想される出力またはレポート成果物を検証できるようにします。

コマンドは変更可能な構成オブジェクトです。独立した実行ごとに新しいインスタンスを構成します。複数のスレッドから 1 つのコマンドを同時に変更したり実行したりしないでください。

## 環境とコンテキストの値 {#environment-and-context-values}

実行前に、`AbstractCommand` は環境変数と JVM システム プロパティを使用してコンテキストを初期化します。明示的なコマンド コンテキスト パラメーターは、プレースホルダーまたは式をサポートするコマンドで使用できます。

生成されたファイル、ログ、または例外メッセージに資格情報を含めないでください。アプリケーションの DataSource 構成またはそのシークレット プロバイダーを介してそれらを渡します。コマンド API は、Gradle プラグインの DataSource プロパティ ファイルをロードしません。ファイル読み込みの利便性は Gradle `DataSourceExtension` に属します。

## 安全にコマンドを選択してください {#choose-the-command-safely}

 | 操作 | コマンド例 | データベース効果 | 
|---|---|---|
 | メタデータのエクスポート | `ExportSchemaXmlCommand` | メタデータを読み取ります。 `dumpRows` が true の場合も行を読み取ります | 
 | HTMLを生成する | `GenerateHtmlDocsCommand` | Schema XML またはインメモリ Catalog を使用する場合はファイルのみ | 
 | ファイルを変換する | `ConvertDataCommand` | ファイルの読み取りと書き込みを行います。構成時にオリジナルが削除される場合があります | 
 | SQL ファイルを実行する | `SqlExecuteCommand` | SQL を実行し、データベースの状態を変更する可能性があります | 
 | バージョン管理された移行 | `MigrationCommand` | 移行 SQL を実行し、移行履歴を更新します | 
 | 移行の検証 DDL | `VerifyDatabaseMigrationDdlPhasesCommand` | オプションの評価および承認ポリシーを使用したファイルのみの整合性チェック | 
 | 正規化 Schema XML | 正規化コマンドクラス | 変換された XML、プラン、およびオプションのマッピングを書き込みます | 
 | バルク移行 | 一括/移行コマンド クラス | データベースのデータと動作状態を読み取り、変更します。 | 

データベース変更コマンドを呼び出す前に、必要なプロパティ、トランザクション境界、再起動動作、および破壊的なオプションを確認してください。 [Gradle タスクリファレンス](../gradle-plugin/task-reference.md) は、タスク名からコマンド クラスおよびデータベース効果までのコンパクトなマップを提供します。詳細な一括動作については、[データの移動と移行](../migration/README.md) に記載されています。

## テストコマンドの統合 {#test-command-integrations}

### ファイルのインポートとバルク移行 {#file-import-and-bulk-migration}

`com.sqlapp.data.db.command.export.ImportDataCommand` は、引き続きファイルからデータベースへの軽量のエントリ ポイントです。 `TableFileReader`: CSV/TSV、Excel、XML、JSON、JSONL/NDJSON、YAML、TOML とフォーマット デコードを共有します。 JSONL は 1 行に 1 つのオブジェクトとして読み取られます。 TOML は `[[items]]` 配列を使用します。既存のインポート プロパティ、SQL タイプ、値コンバーター、およびコミット設定は保持されます。

式を評価するかどうかは、形式のデコードとは別に、呼び出し元が決定します。例えば、プレースホルダーを有効にして`fileDirectory`を設定すると、`${readFileAsBytes('aaa.png')}`または`${new File('aaa.png')}`で相対パスのファイルをバイナリデータとして読み込めます。式の結果が`File`の場合は`fileDirectory`を基準に解決してバイト配列に読み込みます。絶対パスは維持し、ファイルがない場合はインポートが失敗します。プレースホルダーは既定では無効です。Import独自の値変換も引き続き使用でき、ファイルの値は一度だけ評価されます。Importと`TableFileReader`は同じ値評価パイプラインを使用し、Importの独自コンバーターは式の評価より前に実行されます。ファイル読み取りの失敗時には、元ファイル、列、元の入力値を診断情報に保持します。独自のプレースホルダー区切り文字やバイナリファイルの基準ディレクトリを含め、式の設定は両リーダーで共有されます。Importは通常の処理と行バッチ処理のSQLで同じディレクトリ展開を使用します。読み取れないディレクトリを空の入力として扱うことはなく、そのパスを示して失敗します。

Excel の場合、インポートと `TableFileReader` の両方で `excelSkipHeaderRowsSize` (デフォルトは `1`) が公開されます。 `1` の場合、最初の行には列名が含まれます。 `0` では、すべての行がデータです。値が `1` より大きい場合、その多くの先頭のワークシート行がスキップされます。これらの位置モードでは Schema 列が必要であり、その順序が使用されます。負の値は拒否されます。以前は、Excel リーダーはこの設定を無視し、常に 1 つのヘッダー行を消費していました。

`TableFileReader` は、インポートと同様に、JSON および YAML コンバータ設定とともに、`setTomlConverter(...)` も受け入れます。既定の TOML リーダーは、設定なしで引き続き使用できます。提供されたコンバータは、共有デコード パスを通じて各入力ファイルに使用されます。

共有行反復子は、オープン、ヘッダー解析、先読み、または値変換が失敗したときに、部分的に初期化されたリソースも解放します。元の失敗は保持されます。クリーンアップによってスローされた例外は、抑制された例外としてアタッチされます。一度閉じられると、反復子は別の `hasNext()` 呼び出しで入力を再度開くことはありません。

結合された入力は、ファイルの境界を超えて同じライフサイクルを使用します。現在の反復子は 1 回プローブされ、使い果たされた入力は次に進む前に閉じられ、読み取り失敗により残りのすべての反復子が閉じられます。クリーンアップの失敗は抑制された例外として保持され、枯渇後の `next()` はイテレーター コントラクトの要求に応じて `NoSuchElementException` をスローします。後のファイル反復子の作成に失敗した場合、作成失敗が返される前に、以前のファイル用にすでに作成された反復子も閉じられます。

Dialectでサポートされている場合、`INSERT_ROWS` と `MERGE_ROWS` は、パラメーター化された行バッチを生成する前に同じ変換を適用します。完全なバッチと最後の部分バッチは同じ実行パスを使用します。構成された最終コミット コールバックは、行数がバッチ サイズの正確な倍数である場合にも実行されます。失敗しても最終コールバックはトリガーされません。Dialectが行バッチ SQL を生成できない場合、インポートは、未実行の行をインポート済みとして報告するのではなく、入力を読み取る前にエラーを報告します。

CSV インポートは行末を検出し、Schema 列タイプを保持します。スタンドアロン `CsvRowIteratorHandler` は、既存の文字列列のデフォルトを保持します。呼び出し元は、`setPreserveColumnTypes(true)` を使用して、指定された型を保持することを選択できます。

インポートとジェネレーターは MVEL 変数解決を共有します。インポートされたクラスとコンストラクター メソッド呼び出しは `ParametersContext` で機能しますが、省略された SQL パラメーターは引き続き null に解決されます。ジェネレーター ファイルのデータ ソース式は、ロードごとに 1 回評価されます。

チェックポイント、再開、検証、修復が必要な場合は、`com.sqlapp.data.db.command.migration.bulk.BulkMigration` を使用します。ファイルのインポートには移行ジョブの構成は必要ありません。 2 つのエントリ ポイントは、独自のトランザクションと実行ポリシーを保持します。 JDBC パラメータ バインディングは、移植可能なバッチ挿入パスの `JdbcParameterBinder` を通じて共有されます。ベンダーネイティブのバルクローダーは独自の実装を保持します。

### 統合チェック {#integration-checks}

一時的な入力ディレクトリと出力ディレクトリを使用してファイルのみのコマンドをテストします。使い捨てデータベースと、アプリケーションで使用されているのと同じデータベース製品/バージョンを使用して、JDBC コマンドをテストします。少なくとも次のことを確認してください。

- 解決されたDialect。
- 選択されたカタログ、スキーマ、テーブル、およびオブジェクト。
- 生成または変更されたファイル。
- 強制失敗時のコミットおよびロールバック動作。そして
- DataSource アプリケーションの所有権に応じて再利用または閉鎖。

コマンド統合テストを本番環境に向けないでください。リポジトリの寄稿者は、[sqlapp のビルドとテスト](../development/build-and-test.md) で説明されているように、関連するコマンド テスト クラスとモジュールから始める必要があります。
