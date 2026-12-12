# データベース移行の評価 {#database-migration-assessment}

[タスクガイド](README.md) · [タスクリファレンス](task-reference.md)

`assessDatabaseMigration` は、オフライン移行診断の共通のエントリ ポイントです。ソース ファイルと明示的なターゲット データベースとバージョンを指定します。ソース インベントリとターゲット互換性ルールは、ランタイム クラスパスから ServiceLoader を通じて検出されます。最小構成では、評価レポートのみが書き込まれます。レビュー済みのマッピングでは、オプションで DDL プレビュー ファイルを生成できますが、タスクは DDL または DML を実行することはなく、ターゲット データベースに接続することもありません。

## サポートされているターゲット {#supported-targets}

現在のソースは MDB/ACCDB にアクセスします。サポートされているターゲットの組み合わせは次のとおりです。

 | `targetDatabase` | `targetVersion` | ランタイムモジュール | 
|---|---|---|
 | `oracle` | `19c`, `21c`, `23ai`, `26ai` | `sqlapp-core-oracle` | 
 | `sqlserver` | `2016`, `2017`, `2019`, `2022` | `sqlapp-core-sqlserver` | 

ターゲット データベース名は大文字と小文字が区別されません。 SQL を生成するDialectの機能により、**そうではない** は移行評価サポートを確立します。他のソース、ターゲット、およびバージョンは、一致する評価プロバイダーがインストールされるまで明示的に失敗します。

## Oracleへのアクセス {#access-to-oracle}

`java` および `com.sqlapp.db` を適用し、Java 25 を使用するビルドでは、次のようになります。

```groovy
dependencies {
    runtimeOnly 'com.sqlapp:sqlapp-core-oracle:<sqlapp-version>'
}

tasks.named('assessDatabaseMigration') {
    inputFile = layout.projectDirectory.file('input/customer.accdb')
    targetDatabase = 'oracle'
    targetVersion = '19c'
    outputFile = layout.buildDirectory.file('reports/migration.json')
    htmlOutputFile = layout.buildDirectory.file('reports/migration.html')
}
```

一致する sqlapp バージョンを使用してください。 `./gradlew assessDatabaseMigration` または Windows 上で `gradlew.bat assessDatabaseMigration` を実行します。プラグインには、Access ファイル エクスポート用の MDB モジュールがすでに含まれています。ターゲットの Oracle モジュールをランタイム クラスパスに追加する必要があります。 Oracle JDBC ドライバーまたはデータベースのインストールは必要ありません。 `java` を使用しないビルドについては、[ランタイムセットアップ](getting-started.md) を参照してください。

SQL Server の場合は、ランタイム プロバイダーで同じタスクを使用します。

```groovy
dependencies {
    runtimeOnly 'com.sqlapp:sqlapp-core-sqlserver:<sqlapp-version>'
}

tasks.named('assessDatabaseMigration') {
    inputFile = layout.projectDirectory.file('input/customer.accdb')
    targetDatabase = 'sqlserver'
    targetVersion = '2022'
    outputFile = layout.buildDirectory.file('reports/migration.json')
}
```

SQL Server モジュールは既存の JDBC 依存関係を保持しますが、この評価では接続が開かれることはありません。 SQL Server 2025、古いリリース、および Azure SQL は、このプロバイダーでは受け入れられません。 [SQL Server 診断範囲](access-sqlserver-migration-assessment.md)を参照してください。

 | プロパティ | 種類 | 要件/デフォルト | 
|---|---|---|
 | `inputFile` | `RegularFileProperty` | 1 つのインベントリ プロバイダーによってサポートされる必須の既存のソース ファイル | 
 | `targetDatabase` | `Property<String>` | 必須: `oracle` または `sqlserver` (大文字と小文字は区別されません) | 
 | `targetVersion` | `Property<String>` | 必須: サポートされているターゲット テーブルからの明示的なバージョン。 Oracle バージョン名では大文字と小文字が区別されません | 
 | `outputFile` | `RegularFileProperty` | 入力とは異なる必要な JSON パス | 
 | `htmlOutputFile` | `RegularFileProperty` | 入力および JSON 出力とは別の、オプションのスタンドアロン HTML レビュー レポート | 
 | `mappingFile` | `RegularFileProperty` | オプションのバージョン 1 ターゲット マッピング YAML、ソース フィンガープリントと要求されたターゲットにバインド | 
 | `mappingTemplateFile` | `RegularFileProperty` | すべてのローカル テーブル/列およびターゲット固有の推奨タイプを含む、オプションで生成された YAML スケルトン | 
 | `ddlOutputFile` | `RegularFileProperty` | オプションのレビュー専用ターゲット `CREATE TABLE` SQL; `mappingFile`が必要です | 
 | `ddlPhaseOutputDirectory` | `DirectoryProperty` | `phase-1.sql` から `phase-4.sql`、`appendix.sql`、`manifest.sha256` を含むオプションのファイルごとのアトミック出力。 `mappingFile`が必要です | 
 | `failOnBlockers` | `Property<Boolean>` | デフォルトは `true` です。ブロッカーはレポートの公開後にタスクに失敗します | 
 | `scanData` | `Property<Boolean>` | デフォルトは `false` です。ローカルのスカラー データ プロファイリングにオプトインする | 

プロバイダーが欠落しているか曖昧な場合、サポートされていない組み合わせ、および無効な入力があると、代替レポートが公開されずに失敗します。古いレポートが残る可能性があるため、失敗した呼び出しを新しい証拠として扱ってはなりません。タスクは常に失敗ポリシーを再実行します。 `failOnBlockers=false` は、インベントリ収集の完了を許可しながら、すべてのブロッカーを保持します。実行エラーは抑制されません。

バージョン 1 JSON レポートには、ソース フィンガープリント、解決されたソースおよびターゲット製品名、正規化されたターゲット バージョン、論理移行方法、カバレッジ フラグ、インベントリ、および両方のプロバイダーからの結果が保存されます。ソース ブロッカーをターゲット評価で隠すことはできません。結果は `BLOCKED` または `REVIEW_REQUIRED` となり、準備完了認定にはなりません。ターゲットは推測されません。

Access インベントリは、保存されたすべてのクエリをレポートし、非表示でパラメータ化されていない SELECT/UNION ビュー候補を手動移植が必要なクエリから分離します。 また、非表示のパラメータ化されたクエリやアクションまたは特殊なクエリもカウントされます。 これらのカテゴリ数は重複する可能性があります。 クエリ SQL と接続の詳細は評価レポートにコピーされません。 同じソース インベントリでは、すべての Access セカンダリ インデックス、一意インデックス、および Access `IgnoreNulls` を使用するインデックスがカウントされます。 ターゲット固有の結果は、影響を受ける各インデックスに必要な Oracle または SQL Server の一意性、NULL、および照合レビューを説明します。 `access.file-format` の検出結果は、MDB/ACCDB 拡張子から推測するのではなく、ファイルから認識された実際の Jet/ACE 形式を記録します。 これを使用して、ドライバーのビット数、展開サポート、および保持されている Access フロントエンドを確認します。 `AllowZeroLength=true` のアクセス テキスト列は、Schema 詳細に保持され、`accessAllowZeroLengthColumns` としてカウントされ、`access.allow-zero-length` として個別にレポートされます。 これにより、Oracle 変換またはクライアント検証が設計される前に、NULL と空の文字列の間の Access の区別が明示的に行われます。 マップされた列には `migration.mapping.allow-zero-length` と同じ問題が残り、生成された DDL レビュー コメントにはターゲット検証が未指定のままであると記載されています。 マップされたアクセスの計算フィールドは `migration.mapping.calculated-expression` を生成します。 DDL レビューは、Access 式を記録し、生成されたターゲット列が具体化されていることを示し、構成された負荷変換を表示するため、レビュー担当者は再計算するかロードされた値を保持するかを選択する必要があります。 アクセステーブルとフィールドの検証ルールにより、`migration.mapping.table-validation-expression` と `migration.mapping.column-validation-expression` が生成されます。 これらは、翻訳レビューのために DDL 付録にリストされています。マッピングによって明示的に提供されるターゲット `checkExpressions` のみが、CHECK 制約として出力されます。 レビュー コメント内のソース式は改行と制御文字をエスケープするため、追加の実行可能な SQL 行を作成できません。 マップされた列がこれらの Access 機能を使用する場合、フェーズ 2 完了ゲートは、フェーズ 3 がキーとインデックスを作成する前に、計算値の動作と代表的な検証、空の文字列、挿入および更新のテストに対する特定のチェックを追加します。 Access インベントリでは、AutoNumber 列、既定の列、計算列、フィールド検証ルール、テーブル検証ルールもカウントされます。 これらの重複カウントにより、行の値を読み取ることなく、マッピングと回帰テストの作業を早期に見積もることができます。 関係インベントリでは、収集されたすべてのアクセス関係、カスケード更新関係、およびカスケード削除関係が個別にカウントされます。 リンクされたテーブルが存在するためにリレーションシップの収集が意図的にスキップされた場合、カスケード数が重複してゼロのままになることがあります。 マップされたカスケード関係は `migration.mapping.relationship-action` を生成します。 DDL の付録には、Access の更新/削除アクションがリストされており、ターゲット カスケード句が省略されていることを確認します。これには、フェーズ 4 が外部キーを適用する前に、Oracle または SQL Server 固有の設計が必要です。 マップされた関係でカスケード アクションが使用される場合、フェーズ 4 スクリプトは、外部キー ステートメントの直前にこの承認要件を繰り返します。

`htmlOutputFile` が設定されている場合、タスクは自己完結型の UTF-8 HTML レビュー レポートも作成します。ステータスと証拠の数を要約し、警告やレビュー項目の前にブロッカーを注文し、存在する場合は在庫、列の集計、整合性チェックを表示します。外部の CSS、JavaScript、またはネットワーク依存性はなく、すべてのソース派生テキストは HTML エスケープされます。 JSON レポートは機械可読な証拠のままであり、HTML には追加のソース値は含まれません。どちらのファイルも個別のファイルとしてアトミックに置き換えられます。 JSON パブリケーション後にオプションの HTML パブリケーションが失敗した場合、コマンドは失敗しますが、新しい JSON レポートと `getReport()` は引き続き使用できます。ペアを一致する成果物として扱う前に、HTML を再生成します。

## ターゲットテーブルとカラムのマッピング {#target-table-and-column-mapping}

[移行評価マッピング](../migration/assessment-mapping.md#target-table-and-column-mapping)を参照してください。

## 初期データロードジョブを生成する {#generate-an-initial-data-load-job}

[初期アクセスデータロード](../migration/access-initial-load.md#generate-an-initial-data-load-job)を参照してください。

## オプションのデータプリフライト {#optional-data-preflight}

`scanData = true` を上記のいずれかのタスク構成に追加するか、Java の `run()` の前に `command.setScanData(true)` を呼び出します。これにより、サンプリングなしでローカル テーブルのプロファイリングが行われ、`dataProfile` および `dataScanned=true` を含むバージョン 2 レポートが生成されます。デフォルトは、`dataProfile` のないバージョン 1 のままです。

プロファイルには行数と NULL 数が含まれます。 Unicode コードポイント、UTF-16 単位、UTF-8 バイトでの空の文字列の数と最大テキスト長。有限の数値の最小値/最大値および正規化された整数桁/スケールの要件。ローカルの日付/時間の最小値/最大値と小数精度。 UTF-8 の長さは参考測定値であり、ターゲットの文字セットに関する主張ではありません。すべての null および空の列には、捏造されたゼロ値ではなく、null の極値/長さの最大値があります。 Boolean 列には、NULL カウントのみが含まれます。非有限の数値には、個別のカウントと警告が表示されます。

必須列で観察された NULL はブロッカーです。 Oracle はさらに、観察された空の短いテキスト値を報告します (必須列のブロッカー、そうでない場合は警告)。 SQL Server は、レガシー `datetime` を考慮する場合、1753 より前の観測された日付について警告します。これは `datetime2` を禁止するものではありません。

バイナリ、OLE、複雑な未知の列は除外され、明示的に `UNSUPPORTED` とマークされます。それらの NULL カウントは不明です。リンクは決してたどられません。主要なチェックには、以下の独自の範囲があります。ターゲットのサイジング/マッピングの検証と調整は、引き続き手動でチェックされます。 `dataScanned=true` はプロファイリングを意味し、完全な検証ではありません。ファイルは行ごとにストリーミングされ、行サンプルやテキスト コンテンツはレポートに保持されません。数値/日付の極値は実際の集計値であり、機密性が高い場合があります。入力の安定したコピーを使用します。読み取り失敗またはフィンガープリントの変更は、以前のレポートを置き換えることなく失敗します。大きなファイルのフル スキャンには時間がかかる場合があります。

### 重複キーと孤立行 {#duplicate-keys-and-orphan-rows}

同じ `scanData=true` 設定は、宣言された主キー、一意のキー/インデックス、および収集されたローカル関係もチェックします。正規の Schema によって列の順序と親の ID が決まります。ビジネス キーや未宣言の関係は推論されません。各キー チェックはインデックスの内容とは関係なくローカル行を直接読み取り、別のテーブル スキャンが必要になる場合があります。親キーの値は、1 回の関係チェックの間のみ保持されます。レポートに追加されることはありません。

`dataProfile.integrityChecks` は、加算バージョンの 2 フィールドです。各エントリには、キー ID、順序付けされた列名、外部キーに関連するテーブル/列、カバレッジ、および説明が含まれます。このフィールドのない古いバージョンの 2 レポートは引き続き読み取り可能であり、既存の Java プロファイル コンストラクターも引き続き使用できます。

 | フィールド | 意味 | 
|---|---|
 | `kind` | `PRIMARY_KEY`, `UNIQUE_KEY` or `FOREIGN_KEY` | 
 | `coverage` | `CHECKED`, `UNSUPPORTED` or `LIMIT_EXCEEDED` | 
 | `checkedRows` | すべての主要コンポーネントが NULL 以外の行。外部キーの子行 | 
 | `nullRows` | 少なくとも 1 つの NULL キー コンポーネントを持つ行（比較から除外） | 
 | `violationRows` | 最初に出現した行以降の重複行、または親のない子行 | 

完了したチェックでは、違反が見つからなかった場合はゼロが報告されます。サポートされていないまたは制限されたチェックでは、**null カウント** がレポートされ、レビュー結果は `access.data.integrity-not-checked` になります。不完全な結果がゼロ違反として表示されることはありません。空のチェックリストは、利用可能なチェックがなかったことを意味し、完全性の証明ではありません。リンクによって関係の収集がスキップされる場合、孤立チェックも省略され、`relationshipsCollected=false` は明示的なままになります。

サポートされている比較は、正確な数値タイプ (バイト、Integer、Long、大きい数値、通貨、および 10 進数)、ローカル日付/時刻、拡張日付/時刻、GUID、および Yes/No をカバーします。複合キーと自己参照がサポートされています。数値スケールは正規化されています。 unsigned Byte 値と GUID の大文字と小文字は正規化されます。親/子コンポーネントには互換性のあるタイプ ファミリが必要です。テキスト、単一/Double 浮動小数点、バイナリ、複合キー、不明なキー、または未解決のキーはチェックされません。テキストの照合と浮動小数点の変換には、明示的な比較ルールが必要です。

チェックごとに最大 100,000 個の個別キーが保持され、キーごとに最大 32 コンポーネントが保持されます。キー数を超えるとチェックが停止し、`LIMIT_EXCEEDED` が報告されます。他のチェックとスカラー プロファイリングは続行されます。幅の広いキーは `UNSUPPORTED` です。制限に達する前にすでに観察された違反は依然としてブロッカーであり、その数は調査結果の下限として明示的に記載されています。完全な構造化カウントは null のままです。これらの境界はこのリリースで修正されています。大きなキーのチェックには別の検証プロセスが必要です。キーを含む一時ファイルは作成されません。

観察された重複、孤立行、主キー NULL は、Oracle と SQL Server の両方に対してソース ブロッカー (`access.data.duplicate-key`、`access.data.orphan-key`、`access.data.primary-key-null`) を生成します。既存の失敗前レポート ポリシーを使用します。 NULL を含む一意/外部キーは個別にカウントされます。ターゲットの NULL の一意性、ターゲットの照合順序、変換、およびロード後の制約はまだ検証されていません。データは自動的には修復されません。

## Java エントリ ポイントと互換性 {#java-entry-point-and-compatibility}

```java
var command = new AssessDatabaseMigrationCommand();
command.setInputFile(new File("input/customer.accdb"));
command.setTargetDatabase("oracle");
command.setTargetVersion("19c");
command.setOutputFile(new File("reports/migration.json"));
command.setHtmlOutputFile(new File("reports/migration.html")); // optional
command.setMappingFile(new File("migration/access-target.yaml")); // optional
command.setMappingTemplateFile(new File("reports/access-target-template.yaml")); // optional
command.run();
var report = command.getReport();
```

`com.sqlapp.data.db.command.migration.assessment` および `java.io.File` からコマンドをインポートします。スタンドアロン Java アプリケーションには、実行時に `sqlapp-core-mdb` と選択したターゲット モジュール (`sqlapp-core-oracle` または `sqlapp-core-sqlserver`) が含まれている必要があります。 `sqlapp-command` には、これらのDialectに対する実行時の依存関係はありません。 `getReport()` は各実行の開始時にクリアされ、その後ブロッカー ゲートが失敗した場合を含め、公開後に使用可能になります。

`assessAccessOracleMigration` と `AssessAccessOracleMigrationCommand` は、Oracle プリセットと同じ実装を使用する互換性エントリ ポイントのままです。汎用エントリ ポイントを使用して、別のターゲットを選択します。 Oracle から Oracle への評価の既存の `assessMigration` タスクは変更されません。

## 診断サポートの追加 {#adding-diagnostic-support}

共通のコントラクトは、`com.sqlapp.data.schemas.migration.assessment` の下の `sqlapp-core` に存在します。

- `MigrationAssessmentSourceProvider` はファイルを認識し、`MigrationAssessmentSource` を返します: 正規スキーマ、コレクション証拠、および明示的なカバレッジ。ソース固有の詳細は、ターゲット ルールで必要な場合、Schema 詳細に属します。実装はデータベースに接続したり、外部リンクをたどったりしてはなりません。省略された資産とスキャンされていないデータを報告する必要があります。オプションの `load(path, true)` は、共有 `MigrationDataProfile` を返します。既定の実装ではスキャンが拒否されるため、既存のプロバイダーがそれを黙って無視することはできません。既存のコンストラクターとメタデータのみの読み込みは引き続き利用できます。 Schema XML は変更ありません。
- `DatabaseMigrationAssessmentProvider` は、正確なソース製品、ターゲット データベース、ターゲット バージョンのサポートを宣言し、ソースを変更したり外部リソースに接続したりすることなく評価します。ターゲットの結果のみを返します。コマンドはそれらをソース証拠と組み合わせます。ターゲット製品の名前付けとオプションのバージョンの正規化は、このプロバイダーによって提供されます。

対応するインターフェイスにちなんで名付けられた、所有モジュールの `META-INF/services` ファイルに実装を登録します。 MDB プロバイダーは Access インベントリを所有します。 Oracle プロバイダーと SQL Server プロバイダーは、`access.sourceType` に保持されるネイティブ タイプ ID の解釈を含む、それぞれのターゲット セマンティクスを所有します。ソースDialectとターゲットDialectは相互に依存しません。このコマンドは共有コントラクトのみに依存し、ファイルの検証、フィンガープリント、レポートの発行、およびブロッカー ポリシーを処理します。

複数の一致するプロバイダーはエラーであり、最初に一致する優先順位ではありません。サポートされている別のターゲットをアドバタイズする前に、ペア固有のルールとテストを追加します。
