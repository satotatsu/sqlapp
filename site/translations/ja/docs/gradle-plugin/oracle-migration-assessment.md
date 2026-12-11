# Oracle 移行評価 {#oracle-migration-assessment}

[タスクガイド](README.md) · [タスクリファレンス](task-reference.md)

`assessMigration` は、既存の sqlapp Schema または Catalog XML スナップショットを読み取り、UTF-8 JSON プリフライト レポートを書き込みます。既定ではオフラインです。オプションの DataSource は、読み取り専用のソース チェックを追加します。ソース XML を変更したり、移行 SQL を生成したり、アップグレードを実行したりすることはありません。

最初の Oracle プロバイダーは、明示的に選択された **26ai** ターゲットを使用して、Oracle 10g、11g、12c、18c、19c、21c、23ai、および 26ai スナップショットを評価します。他のターゲットは、推測された互換性ルールを使用して評価されるのではなく、拒否されます。既存のDialect解決、メタデータリーダー、および SQL ジェネレーターは変更されていません。

## 最小限の Gradle 構成 {#minimal-gradle-configuration}

Java 25 と、この機能を含む sqlapp プラグインおよび Oracle モジュールの対応するバージョンを使用します。 `java` および `com.sqlapp.db` を適用するビルドの場合:

```groovy
import com.sqlapp.data.schemas.migration.assessment.MigrationAssessment

dependencies {
    runtimeOnly 'com.sqlapp:sqlapp-core-oracle:<sqlapp-version>'
}

tasks.named('assessMigration') {
    schemaFile = layout.projectDirectory.file('schemas/oracle-source.xml')
    targetVersion = '26ai'
    migrationMethod = MigrationAssessment.Method.DIRECT_UPGRADE
    targetCharacterSet = 'AL32UTF8'
    outputFile = layout.buildDirectory.file('reports/migration/oracle-assessment.json')
}
```

`./gradlew assessMigration` (Windows: `gradlew.bat assessMigration`) を実行します。既存のタスク ランタイム クラスローダーは、`runtimeClasspath` から Oracle プロバイダーを検出します。 JDBC ドライバーと資格情報はオフライン評価には不要ですが、`dataSource` が構成されている場合に必要です。 Java プラグインを使用しないビルドについては、[ランタイムセットアップ](getting-started.md) を参照してください。

`DIRECT_UPGRADE` を使用した Oracle 10g スナップショットは `BLOCKED` レポートを生成し、タスク **レポートを書いた後** は失敗します。新しいデータベースへのデータ/オブジェクトのコピーを別途計画する場合は、`MigrationAssessment.Method.LOGICAL_MIGRATION` を選択します。これにより、評価方法が変更されます。その移行を実行または認証するものではありません。ブロック出口を使用しないインベントリ収集の場合は、オプションで `failOnBlockers = false` を設定します。レポートには、`BLOCKED` とすべての調査結果がまだ保持されています。

 | プロパティ | Gradle型 | 要件/デフォルト | 
|---|---|---|
 | `schemaFile` | `RegularFileProperty` | 既存の Schema/Catalog XML が必要です。入力パスは重要ではありません | 
 | `targetVersion` | `Property<String>` | 必須。最初のプロバイダーは、大文字と小文字を区別せずに `26ai` を受け入れます | 
 | `targetCharacterSet` | `Property<String>` | オプション、デフォルトなし。 `AL32UTF8` は列の文字セット チェックを有効にします (大文字と小文字は区別されません)。他の値は失敗します | 
 | `migrationMethod` | `Property<MigrationAssessment.Method>` | 必須: `DIRECT_UPGRADE` または `LOGICAL_MIGRATION`。推論されたメソッドがありません | 
 | `outputFile` | `RegularFileProperty` | 必須の JSON 宛先。入力とは異なります。親ディレクトリが作成される | 
 | `failOnBlockers` | `Property<Boolean>` | デフォルトは `true` です。警告/レビューはタスクに失敗しません | 
 | `dataSource` | `DataSourceExtension` | オプション。構成すると、SELECT ステートメントを使用してソース Oracle データベースを読み取ります | 
 | `scanCharacterData` | `Property<Boolean>` | デフォルトは `false` です。 BYTE `CHAR`/`VARCHAR2` 列の集約フル スキャンを有効にし、`dataSource` を必要とします | 
 | `scanQueryTimeoutSeconds` | `Property<Integer>` | デフォルトは `300` です。各文字データ集約スキャンに適用される正の JDBC クエリ タイムアウト | 

タスクは常に再実行されるため、既存のレポートが失敗ポリシーをバイパスすることはできません。 XML は、各スタンドアロン Schema または Catalog から継承された、Oracle 製品名とサポートされているメジャー バージョンを保持する必要があります。不明または欠落しているメタデータ、空のカタログ、混合製品、およびサポートされていないターゲットは明らかに失敗します。メタデータのみのエクスポートを優先します。行データは評価されず、メモリ消費量が不必要に増加します。既定の Oracle バージョンは推測されません。

## レポートを読む {#reading-the-report}

形式バージョン 1 には、入力ファイルの SHA-256 フィンガープリント、ターゲット バージョン、選択されたメソッド、解決されたソース カタログ/スキーマ ID とバージョン フィールド、スキーマ/オブジェクト コレクション別のインベントリ、および安定したルール ID を含む検出結果が含まれます。各所見には、重大度、証拠カテゴリ、該当する場合は構造化オブジェクトのアイデンティティ、理由、推奨されるアクション、およびオプションの参照 URL が含まれます。生の SQL、DB リンクの接続文字列と資格情報はレポートにコピーされません。

* `BLOCKER` / `DOCUMENTED_RULE`: 選択したメソッドの既知の非互換性。 19c より前のリリースから 26ai への直接アップグレードは、[Oracle アップグレードガイド](https://docs.oracle.com/en/database/oracle/oracle-database/26/upgrd/oracle-database-releases-that-support-direct-upgrade.html) (2026-09-25 で確認) に従って拒否されます。このルールは論理移行をブロックしません。
* `WARNING` / `SCHEMA`: スキーマレベルのオブジェクトが無効とマークされているか、SQL を使用したビュー/マテリアライズド ビュー/プロシージャ/関数/パッケージ/パッケージ本体/トリガーのスナップショットに空白以外の `definition` テキストも `statement` テキストもありません。どちらの表現もキャプチャされたテキストとして受け入れられます。実行可能性は認証されていません。
* `REVIEW` / `MANUAL_CHECK`: ターゲットのコンパイルと依存関係のチェック、DB リンク認証、シノニム解決、シーケンスの次の値、マテリアライズド ビューのリフレッシュ、およびその他のオブジェクト固有のチェックは実行されないままになります。

環境レビューでは常に、抽出の完全性、文字セット/NLS、JDBC/ODBC、およびアクセス クライアントの互換性、認証、付与/ロール、ジョブ、外部リソース、ビジネス SQL/パフォーマンスの回帰、およびカットオーバー リハーサルがカバーされます。これらは不足している証拠のチェックリストであり、実際の環境の比較ではありません。 19c/21c の直接アップグレード候補および 23ai/26ai リリース更新のケースでも、正確なパッチ、プラットフォーム、および Oracle の前提条件の手動レビューが保持されます。

全体的なステータスは、ブロッカーが存在する場合は `BLOCKED`、それ以外の場合は `REVIEW_REQUIRED` です。意図的に成功/準備完了の認定はありません。在庫数がゼロであっても、実際のデータベースに存在しないことは証明されません。エクスポートがフィルタされているか、権限が不足している可能性があります。 Schema 子コレクションがインベントリされます。ネストされたパッケージ メンバー、テーブル インデックス、カタログ全体の許可、およびスケジューラー カタログは、この初期プロバイダーによって個別に診断されません。 SQL は、非推奨の構文については解析されません。このレポートは、Oracle AutoUpgrade チェック、ターゲット コンパイル、データ検証、クライアント テスト、またはカットオーバー リハーサルに代わるものではありません。

ソース フィンガープリントは入力バイトを識別するものであり、信頼性をレポートするものではありません。サポートされている場合、レポートはアトミックに置き換えられます。レビューしたスナップショットとレポートを一緒に保存します。評価中の入力への変更は失敗の原因となります。

## ソースが不明な AL32UTF8 への Data Pump の移行 {#data-pump-migration-to-al32utf8-with-an-unknown-source}

[Oracle データポンプと文字セットの評価](../migration/oracle-data-pump-assessment.md#data-pump-migration-to-al32utf8-with-an-unknown-source)を参照してください。

## Java エントリーポイントとエクステンション境界 {#java-entry-point-and-extension-boundary}

```java
var command = new AssessMigrationCommand();
command.setSchemaFile(new File("schemas/oracle-source.xml"));
command.setTargetVersion("26ai");
command.setMigrationMethod(MigrationAssessment.Method.LOGICAL_MIGRATION);
command.setTargetCharacterSet("AL32UTF8");
command.setOutputFile(new File("reports/oracle-assessment.json"));
command.run();
var report = command.getReport();
```

インポートは `com.sqlapp.data.db.command.migration.assessment.AssessMigrationCommand`、`com.sqlapp.data.schemas.migration.assessment.MigrationAssessment`、`java.io.File` です。 `sqlapp-core-oracle` をランタイム クラスパス上に保持します。 `getReport()` は、ブロッカー ポリシー例外後の検出結果も保持します。

共通の不変所見とプロバイダー SPI は `sqlapp-core` に存在します。 Oracle ルールは `sqlapp-core-oracle` に存在します。 XML/ファイルの処理とレポートは `sqlapp-command` で実行されます。 Gradle はプロパティのみをマップします。これにより、運用モジュールの依存関係は追加されず、既存の Schema シリアル化に変更は加えられません。テスト専用の Oracle ランタイム依存関係は、Gradle プラグインでプロバイダー検出を実行します。

[Gradleサンプル](../../examples/gradle/README.md)にOracleワークフローを追加する際は、上記の最小限のタスク構成を使用してください。

## Oracle 10g ソース検証ランブック {#oracle-10g-source-validation-runbook}

[Oracle 評価検証](../development/oracle-assessment-verification.md#oracle-10g-source-validation-runbook)を参照してください。

## Dockerの検証範囲 {#docker-verification-scope}

[Oracle 評価検証](../development/oracle-assessment-verification.md#docker-verification-scope)を参照してください。
