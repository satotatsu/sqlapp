# バージョン付きの SQL 移行 {#versioned-sql-migrations}

[タスクガイド](README.md) · [タスクリファレンス](task-reference.md) · [カスタムタスク](custom-tasks-and-migrations.md)

## バージョン管理された移行 {#versioned-migrations}

`migration` は、登録されたタスク名とプロジェクト拡張の名前の両方です。拡張機能をタスク構成と区別するために明示的に構成します。

```groovy
import com.sqlapp.gradle.plugins.extension.MigrationExtension

extensions.configure(MigrationExtension) {
    sqlDirectory = layout.projectDirectory.dir('migration/up')
    encoding = 'UTF-8'
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
}
```

`0000000010_create_customer.sql` や `0000000020_add_customer_status.sql` などの数値変更プレフィックスを使用して、レビュー済みの SQL ファイルを `migration/up` に配置します。 `./gradlew migration` は、構成されたデータベースと移行履歴を使用して、バージョン管理された変更を適用します。

 | 拡張プロパティ | 種類 | 目的 | 
|---|---|---|
 | `sqlDirectory` | `DirectoryProperty` | 上への移行 SQL ディレクトリ | 
 | `downSqlDirectory` | `DirectoryProperty` | オプションのダウンマイグレーション SQL ディレクトリ | 
 | `setupSqlDirectory` | `DirectoryProperty` | バージョンアップ処理前のオプションのSQL | 
 | `finalizeSqlDirectory` | `DirectoryProperty` | バージョンアップ処理後のオプションのSQL | 
 | `lastChangeNumber` | `Property<String>` | オプションの上位変更番号、`Long` に変換 | 
 | `showVersionOnly` | `Property<Boolean>` | 通常の移行処理の代わりにバージョン表示を要求する | 
 | `checksumValidation` | `Property<Boolean>` | 既定の`false`。 SQL チェックサムを記録し、完了した移行を実行前に検証します。 | 
 | `rejectOutOfOrder` | `Property<Boolean>` | 既定の`false`。最新の完成バージョンよりも古い保留中のバージョンを拒否する | 
 | `rejectNonTransactional` | `Property<Boolean>` | 既定の`false`。トランザクションをバイパスする選択された移行を拒否します | 
 | `requireDownMigration` | `Property<Boolean>` | 既定の`false`。選択した移行ごとに SQL のロールバックが必要です | 
 | `repeatableMigrations` | `Property<Boolean>` | 既定の`false`。コンテンツのチェックサムが変更された後に再実行される `R__name.sql` ファイルを有効にする | 
 | `expectedPlanFile` | `RegularFileProperty` | 実行と一致する必要がある、レビュー済みのオプションの計画 JSON | 
 | `expectedPlanMaxAgeSeconds` | `Property<Long>` | レビュー済みのプランのオプションの最大有効期間。既定では制限なし | 
 | `expectedPlanFingerprint` | `Property<String>` | 計画成果物が一致する必要がある、オプションの承認済み `sha256:...` 値 | 
 | `lockTimeoutSeconds` | `Property<Integer>` | 移行履歴ロックの取得中のオプションの JDBC タイムアウト | 
 | `executionReportFile` | `RegularFileProperty` | 移行実行のためのオプションのアトミック JSON 監査レポート | 
 | `preMigrationSchemaFile` | `RegularFileProperty` | オプションの予期されるライブ Schema XML は移行 SQL が実行される前にチェックされます | 
 | `withSeriesNumber` | `Property<Boolean>` | オプションのシリーズ番号の動作 | 
 | `changeTable` | ネストされた構成 | 移行履歴テーブルの設定 | 
 | `dataSource` | ネストされた構成 | ターゲットデータベース接続 | 

ワークフローの一部として存在するオプションのディレクトリのみを構成します。ロールバック ディレクトリの名前は、`sqlDownDirectory` ではなく、`downSqlDirectory` です。移行拡張機能の `lastChangeNumber` は文字列です。 SQL 生成タスクの同様の名前のプロパティには、異なる型付けと番号付けのセマンティクスがあります。

バージョン番号が単調増加する必要がある場合は、`rejectOutOfOrder = true` を設定します。これにより、セットアップまたはバージョン SQL が実行される前に、バージョン 30 がすでに完了しているときに、バージョン 20 などの新しく追加された移行が捕捉されます。デフォルトは、既存の sqlapp プロジェクトとの互換性を考慮して許容されたままです。 `migrationPlan` は常に最新のバージョンを報告します。 `rejectOutOfOrder` が有効な場合、これらはブロッカーになります。

選択したすべての移行をトランザクションで実行する必要がある場合は、`rejectNonTransactional = true` を設定します。既存の非トランザクション ファイル名フィルターによって選択されたファイルは、セットアップ SQL が実行される前に拒否されます。一部のデータベース DDL はトランザクション的に実行できないため、デフォルトは `false` のままです。このポリシーが有効な場合、`migrationPlan` はそのようなエントリをブロッカーとしてマークします。

選択したすべてのアップ移行にロールバック パスが必要な場合は、`requireDownMigration = true` を設定します。 `downSqlDirectory` または埋め込まれた `//@UNDO` セクション内の一致するファイルはポリシーを満たします。不足しているロールバック SQL は、セットアップ SQL が実行される前に拒否されます。 `migrationPlan` は、保留中のバージョンごとに `rollbackAvailable` を公開します。

通常の `sqlDirectory` で反復可能な SQL を有効にするには、`repeatableMigrations = true` を設定します。ファイルに `R__description.sql` という名前を付けます。保留中の反復可能ファイルは、保留中のバージョン管理された移行後、SQL をファイナライズする前に、ファイル名の順序で実行されます。 SHA-256 履歴は `<change-table>_repeatable` に追加されます。未変更のファイルはスキップされ、以前の実行は引き続き監査に利用できます。反復可能なスクリプトは、たとえば `CREATE OR REPLACE` または冪等のデータ更新を使用して、安全に再実行できる必要があります。

`migrationInsert` と `migrationRepair` は履歴操作用に個別に登録されます。これらは、レビュー済みのスキーマ変更を適用する代わりにはなりません。ロールバック タスク クラスには明示的な登録が必要です。

```groovy
import com.sqlapp.gradle.plugins.MigrationDownTask

tasks.register('rollbackMigration', MigrationDownTask)
```

このタスクは同じ `migration` 拡張機能を使用しますが、実行前に `lastChangeToApply` をクリアします。このロールバック タスクをバインドするために拡張機能の `lastChangeNumber` を使用しないでください。実行する前に、ダウンした SQL を設定して確認します。生成されたリバース DDL は、削除されたビジネス データを回復できることを証明するものではありません。

`./gradlew migrationPlan` を実行して、データベースを変更せずに次の呼び出しを検査します。これは履歴テーブルが存在せず、履歴テーブルの作成やアップグレード、セットアップ/バージョン/ファイナライズ SQL の実行、移行ロックの取得、またはチェックサムの書き込みを行わない場合に機能します。返された `MigrationPlan` には、現在のバージョンとターゲット バージョン、セットアップ/ファイナライズ ステートメントの数、順序付けされた保留中のファイル、ステートメントの数、トランザクションの分類、新しいチェックサムが記録されるかどうか、失敗/進行中の履歴エントリ、および以前に記録されたチェックサムの検証状態が含まれます。 `lastChangeNumber`、エンコーディング、再帰、履歴テーブル名、および非トランザクション ファイル フィルターは、`migration` と同じ構成を使用します。

`hasBlockers()` は既知の失敗/進行中の履歴とチェックサムの不一致を報告しますが、この計画は観察的なものです。バージョンの予約、SQL の成功の証明、最終的な SQL テキストの展開と公開、データベース固有の暗黙的なコミットの予測は行いません。データベースの状態は計画後に変更される可能性があります。 Java 呼び出し元は `MigrationPlanCommand.getPlan()` を使用します。 null の結果は、計画が完了しなかったことを意味します。

バージョン管理された SQL 移行は、YAML 主導のバルク移行および SCD2 スナップショット タスクとは別のものです。ソース/ターゲット接続、チェックポイント、リース、検証については、[バルク移行タスクガイド](bulk-migration.md#executebulkmigrationjob) を参照してください。

### 同時移行実行 {#concurrent-migration-execution}

選択したバージョンごとに、移行では、そのバージョンが存在するかどうかを再確認する前に、Dialectの履歴テーブル ロックを取得します。ルックアップにより、接続のトランザクション分離が維持されます。別の呼び出しによって履歴が変更され、選択したバージョンを開始できなくなった場合、コマンドは完了したかのように返されず、`DbConcurrencyException` で失敗します。競合する呼び出しを停止し、現在の履歴を検査し、結果の状態から再実行します。この呼び出しによってコミットされた以前のバージョンは引き続き適用されます。

これは、既存のバージョンごとのロックとコミット境界を使用します。構成列や履歴列は追加されません。これはコマンド全体の分散ロックではありません。SQL のセットアップ/ファイナライズ、履歴テーブルの作成/アップグレード、および暗黙的にコミットする DDL は、完全な呼び出しに対しては保護されません。非トランザクション SQL は別の接続で実行されますが、履歴接続のロックはデータベースのトランザクション セマンティクスに従います。コマンド全体の除外が必要な場合は、デプロイメントを外部でシリアル化します。ロックのサポートと待機動作はDialect/ドライバーに依存します。これらのチェックでは、リース、自動再試行、またはタイムアウトは発生しません。

### 故障診断と復旧 {#failure-diagnosis-and-recovery}

移行の実行が失敗すると、`MigrationExecutionFailure` の概要と回復ガイダンスが自動的に記録されます。追加の構成は必要ありません。 Java 呼び出し元は、元の例外をキャッチした後に `command.getExecutionFailure()` を検査できます。結果は呼び出しごとにリセットされ、次のものが含まれます。

- 実行フェーズ: セットアップ、事前チェック、移行 SQL、履歴の完了、バージョンのコミット、ファイナライズ、または最終コミット。
- バージョン付き SQL のバージョンとソース ファイル、または SQL のセットアップ/ファイナライズ用のバージョンのないソース ディレクトリ。
- 最近試行された 1 から始まるステートメント インデックス (試行前は 0)、このフェーズ/バージョンで正常に返されたステートメントの数、および別の非トランザクション接続が使用されたかどうか。
- この呼び出しの早い段階でコミット呼び出しが正常に返されたバージョン。失敗したコミットのバージョンは、結果が不確実である可能性があるため除外されます。
- SQLState/ベンダー エラー コード (利用可能な場合)、およびロールバックおよび履歴回復呼び出しの結果 (`NOT_ATTEMPTED`、`RETURNED`、または `FAILED`)。

結果は、永続的な再起動チェックポイントではなく、メモリ内/ログ診断です。変更実行時の失敗もカバーします。この結果が得られる前に、初期接続、ファイル検出、検証、および履歴の準備の失敗が発生する可能性があります。 SQL のテキストとパラメータ値は診断レコードには含まれません。

ステートメントの完了はデータがコミットされたことを証明するものではなく、返されたロールバックは DDL または非トランザクション効果が取り消されたことを証明するものではありません。リカバリ方法を決定する前に、実際のスキーマ/データと履歴を検査してください。コミット中に接続エラーが発生すると、コミットの結果が不明なままになる可能性があります。

チェックされた SQL 例外と実行時例外の両方が障害処理に入ります。ロールバックまたは履歴リカバリの失敗は、元の原因に対する抑制された例外として付加されます。ロールバックが失敗した後は、履歴の回復は試行されません。上への移行中に SQL が試行された場合、ロールバックによって最初の `Started` エントリが削除された場合を含め、失敗処理により可能であれば `Errored` エントリが保存されます。すでに完了したエントリは上書きされません。ダウン障害では、以前に適用された履歴が保持されます。新しい履歴列は必要ありません。

`migrationRepair` は、失敗した履歴エントリを削除します。 SQL を元に戻したり、データを復元したりすることはありません。最初にデータベースの部分的な変更を解決し、失敗した履歴を検査してから、SQL が結果の状態に適切な場合にのみ修復を使用して再実行します。失敗したトランザクションが正常にロールバックされた場合でも、この明示的な履歴修復を必要とするエラー マーカーが保持される可能性があります。

### オプションのチェックサム検証 {#optional-checksum-validation}

既定の移行ワークフローではチェックサムの記録や検証は行われないため、追加の構成は必要ありません。不変に適用される SQL が必要なプロジェクトの場合:

```groovy
extensions.configure(MigrationExtension) {
    checksumValidation = true
}
```

次の `./gradlew migration` は、必要に応じて、Null 許容の `checksum` 列を構成された履歴テーブルに追加します。セットアップ、バージョン管理、または SQL のファイナライズを実行する前に、すでにチェックサムを持つ完了したエントリを検証し、新しく実行されたアップ移行のチェックサムを記録します。既存のエントリは、今日の SQL からバックフィルされることはありません。これらは `UNVERIFIED` のままであり、移行をブロックしません。履歴のみの `migrationInsert` も、SQL を実行しないため、チェックサム null が残ります。後でこのオプションを無効にすると、既存のチェックサムが保持されます。後続の移行は、自動検証や新しいチェックサムの記録なしで実行されます。

CI を含め、明示的なチェックが役立つ場合は必ず `./gradlew migrationValidate` を実行します。このコマンドは、`checksumValidation` が false の場合でも、記録されたチェックサムを検証します。既存の `sqlDirectory` が必要で、完了した履歴エントリを読み取ります。履歴テーブルの作成/アップグレード、SQL スクリプトやフックの実行、チェックサムの書き換えは行いません。履歴テーブルのないデータベースには、検証するエントリがありません。検証では、`lastChangeNumber` および `showVersionOnly` とは関係なく、完了したすべてのエントリがチェックされます。

 | 結果 | 意味 | 
|---|---|
 | `VERIFIED` | 現在の SQL ソースは記録されたチェックサムと一致します | 
 | `UNVERIFIED` | 過去のチェックサムは利用できません。これは失敗でも一致の証明でもありません | 
 | `MISSING` | チェックサム付き移行には、一致する SQL ファイルがなくなりました | 
 | `CHANGED` | 現在のソースが記録されたチェックサムと一致しません | 

`MISSING` および `CHANGED` はコマンドに失敗します。適用されたソースを復元するか、不一致を調査します。検証も修復も、新しいチェックサムを黙って受け入れません。このチェックでは、データベース構造の検証や不完全な移行の診断は行われません。

チェックサムは、`encoding` でデコードされたアップ ファイル テキストに対して SHA-256 を使用し、SQL 解析と同じ行末正規化で読み取られ、ハッシュ用に UTF-8 としてエンコードされます。コメント、空白、インライン `-- //@UNDO` コンテンツが含まれます。ファイル名、個別のダウンファイル、セットアップ/ファイナライズファイル、および展開されたプレースホルダー値は含まれません。チェックサムは、実行のために解析されたソース スナップショットを使用します。

Java 呼び出し元は、オプトイン ワークフローには `MigrationCommand.setChecksumValidation(true)` を、読み取り専用チェックには `MigrationValidateCommand` を使用します。検証後、`getValidationResult().entries()` は、バージョン、状態、予期されるチェックサム、および実際のチェックサム (不一致によりコマンドがスローされた場合を含む) を提供します。 null の結果は、検証が実行されなかったことを意味します。空の結果は、チェックする完了したエントリがなかったことを意味します。コア Schema XML フォーマットの変更は必要ありません。

### 移行前にライブスキーマを確認する {#check-the-live-schema-before-migration}

移行で特定の開始スキーマが想定され、データベースがそのスキーマからずれた場合に停止する必要がある場合は、`preMigrationSchemaFile` を設定します。

```groovy
extensions.configure(MigrationExtension) {
    preMigrationSchemaFile = layout.projectDirectory.file('schema/before-migration.xml')
}
```

このファイルには、保留中の SQL が適用される直前に予期されるスキーマが記述されています。移行後は望ましいスキーマではありません。チェックは既定では無効になっています。有効にすると、`migration` は、移行履歴を作成または更新する前、および SQL をセットアップする前に、共有 Schema モデルを通じてリストされたテーブルを読み取ります。致命的な違いがあると実行が停止します。互換性または条件の違いは、`MigrationCommand.getSchemaDriftReport()` で引き続き利用できます。

`migrationPlan` は、データベースを変更せずに同じメタデータ比較を実行します。その `schemaDrift` レポートは `hasBlockers()` に貢献するため、この計画は展開ゲートとして使用できます。比較はテーブル指向であり、既存のスキーマ互換性アナライザーによって表されるオブジェクトに限定されます。予期されるファイルから省略されたテーブルは、このチェックの対象外です。

計画は、CI レビュー用にバージョン付き JSON として保持することもできます。

```groovy
tasks.named('migrationPlan') {
    outputFile = layout.buildDirectory.file('reports/migration-plan.json')
    dryRunOutputFile = layout.buildDirectory.file('reports/migration-plan.sql')
    failOnBlockers = true
}
```

フォーマット バージョン 8 成果物には、保留中のファイル、ソース SHA-256 値とステートメント数、トランザクション モード、履歴とチェックサムの問題、およびオプションのスキーマ ドリフト レポートが含まれています。また、順序が正しくないバージョンと、構成されたポリシーがそれらを拒否するかどうかも記録します。ファイルはアトミックに置き換えられます。 `outputFile` を省略すると、コンソールのみの動作が維持されます。 `failOnBlockers` のデフォルトは `false` です。有効にすると、タスクは最初に成果物を書き込み、計画に履歴の問題、チェックサムの失敗、スキーマ ドリフトの破壊、または拒否された順序外の移行が含まれている場合は失敗します。拒否された非トランザクションエントリと必要なダウン SQL の欠落もブロッカーです。レポートは引き続き診断に利用できます。

選択したセットアップ、バージョン管理およびファイナライズ ステートメントを UTF-8 SQL として実行順序で書き込むには、`migrationPlan.dryRunOutputFile` を設定します。このファイルはアトミックなレビュー専用成果物であり、`migrationPlan` がそれを実行することはありません。

成果物には、ポータブル プラン コンテンツ上の SHA-256 である `planFingerprint` も含まれています。絶対ソース パスは除外されます。誤って編集または部分的に置き換えられた成果物の読み取りは、`expectedPlanFile` として使用する前に失敗します。また、データベース製品、JDBC URL の SHA-256、カタログ、スキーマも保存されます。生の接続 URL と資格情報は書き込まれません。これにより、承認されたプランが、それが作成されたデータベースの場所にバインドされます。

実行をレビュー済みの計画にバインドするには、`migrationPlan` によって作成された JSON を `expectedPlanFile` にポイントします。セットアップ SQL が実行される前に、`migration` は現在のバージョン、ターゲット、セットアップ/ファイナライズ ステートメント数、保留中の注文、ソース SHA-256、トランザクション モード、ロールバックの可用性、およびデータベース ID を比較します。 SQL ファイルまたはデータベースの状態が変更されると、実行が停止します。移行ロックを取得した後、データベース履歴の比較が繰り返され、初期計画のチェックと SQL のセットアップの間の競合が解消されます。ブロッカーを含む成果物は拒否されます。導入ポリシーで最近生成されレビュー済みの計画が必要な場合は、`expectedPlanMaxAgeSeconds` を設定します。これはオプションです。これを省略すると、カジュアルな計画と適用のワークフローが維持されます。既存のフォーマット バージョン 7 プランは、最大有効期間が設定されていない場合でも引き続き読み取り可能です。年齢チェックを有効にする前に、バージョン 8 プランを生成してください。 CI 承認ワークフローの場合、成果物の `planFingerprint` を `expectedPlanFingerprint` にコピーします。その後、正確にレビュー済みのフィンガープリントがない限り、構造的に有効な代替計画であっても、実行は拒否されます。競合する移行が制限時間内に失敗する必要がある場合は、CI に `lockTimeoutSeconds` を設定します。これは、移行ロック ステートメントの場合にのみ JDBC に渡されます。これを省略すると、ドライバーの既存の待機動作が保持されます。選択およびコミットされたバージョン、タイムスタンプ、データベース ID、レビュー済みの計画のフィンガープリント、および構造化された障害の詳細を保持するように `executionReportFile` を設定します。失敗した移行は、レポートの書き込みも失敗した場合でも、元の移行例外をマスクせずにレポートの書き込みを試行します。レポートには独自の SHA-256 フィンガープリントがあり、記録された実行の詳細が後で編集されると拒否されます。

後でデータベースにアクセスせずにレポートを検証します。

```groovy
tasks.named('verifyMigrationExecutionReport') {
    reportFile = layout.buildDirectory.file('reports/migration-execution.json')
    expectedReportFingerprint = providers.environmentVariable('APPROVED_MIGRATION_REPORT_SHA256')
    expectedPlanFingerprint = providers.environmentVariable('APPROVED_MIGRATION_PLAN_SHA256')
    expectedDatabaseConnectionFingerprint = providers.environmentVariable('EXPECTED_DATABASE_SHA256')
    maxReportAgeSeconds = 3600
    requireSuccessful = true
    requireAllSelectedCommitted = true
}
```

`expectedReportFingerprint` はオプションです。これを指定すると、外部の CI または監査システムが保持する正確なフィンガープリントに検証がバインドされます。 `expectedPlanFingerprint` は、実行された計画が以前に承認された計画であることを検証します。 `expectedDatabaseConnectionFingerprint` は、レポートに記録されたサニタイズされた接続 ID を検証し、CI が別のターゲット データベースからのレポートを拒否できるようにします。どちらもオプションの小文字の `sha256:` 値です。 `maxReportAgeSeconds` は、記録された完了時間が古すぎると、有効なレポートをオプションで拒否し、古い結果の再利用を防ぎます。有効にすると、将来の完了時間も拒否されます。実行ホストと検証ホストのクロックを同期します。鮮度チェックを無効にするには、これを省略します。 `requireAllSelectedCommitted` はさらに、コミットされたシーケンスが選択されたシーケンスと異なる場合、`showVersionOnly` レポートと部分的な実行を拒否します。実行レポートは形式バージョン 3 を使用し、コマンドの成功とは別に SQL 実行が要求されたかどうかを記録し、選択およびコミットされた反復可能な移行名を保持します。

## 環境間の移行状態を比較する {#compare-migration-state-across-environments}

共有 `migration` 構成を通じて各環境をキャプチャします。キャプチャ タスクは、反復可能な移行ごとにバージョン管理された履歴と最新のチェックサムを読み取ります。 SQL ファイルを実行したり、履歴テーブルを変更したりすることはありません。

```groovy
tasks.named('migrationEnvironmentSnapshot') {
    environmentId = 'staging'
    outputFile = layout.buildDirectory.file('migration-state/staging.json')
}
```

各ターゲット データベースに対してキャプチャを実行し、生成されたファイルを CI 成果物として保持し、データベースにアクセスせずにそれらを比較します。

```groovy
tasks.named('compareMigrationEnvironments') {
    snapshotFiles.from(
        layout.projectDirectory.file('approved/production.json'),
        layout.buildDirectory.file('migration-state/staging.json')
    )
    baselineEnvironmentId = 'production'
    outputFile = layout.buildDirectory.file('reports/migration-environments.json')
    failOnDifferences = true
}
```

各スナップショットには、その環境 ID に対する SHA-256 フィンガープリント、キャプチャ時間、サニタイズされたデータベース ID、バージョン管理された履歴、および反復可能な履歴があります。 JSON を編集すると無効になります。比較すると、移行エントリの欠落、追加、または変更、およびデータベースの製品/バージョンの違いがレポートされます。データベース接続のフィンガープリントは監査用にスナップショットに残りますが、比較されないため、同等の移行状態を持つ別の環境が一致する可能性があります。


## 実装とテストのリファレンス {#implementation-and-test-references}

- [MigrationExtension](../../sqlapp-gradle-plugin/src/main/java/com/sqlapp/gradle/plugins/extension/MigrationExtension.java)
- [MigrationTaskTest](../../sqlapp-gradle-plugin/src/test/groovy/com/sqlapp/gradle/plugins/MigrationTaskTest.groovy)
