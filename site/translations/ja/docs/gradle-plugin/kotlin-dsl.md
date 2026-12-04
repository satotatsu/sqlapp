# Kotlin を使用した Gradle プラグイン DSL {#gradle-plugin-with-kotlin-dsl}

独立した[サンプルプロジェクト](../../examples/gradle/README.md)は `build.gradle.kts` でKotlin DSLを使用します。他のガイドではGroovyの例を維持します。このページでは、一般的な Schema、XML、HTML、および Access 移行検証ワークフローのKotlin DSL構文を示します。

sqlapp タスク プロパティは、Gradle の遅延 `Property`、`ListProperty`、`DirectoryProperty`、および `RegularFileProperty` API を使用します。 `build.gradle.kts` では、Groovy 割り当ての代わりに `set`、`add`、または `addAll` で設定します。

## プラグインを適用してデータベース ランタイムを追加する {#apply-the-plugin-and-add-the-database-runtime}

```kotlin
plugins {
    java
    id("com.sqlapp.db") version "<sqlapp-version>"
}

repositories {
    mavenCentral()
}

dependencies {
    runtimeOnly("com.sqlapp:sqlapp-core-postgres:<sqlapp-version>")
    runtimeOnly("org.postgresql:postgresql:<jdbc-driver-version>")
}
```

Java プラグインは、sqlapp タスクが JDBC ドライバーとDialect検出に使用する `runtimeClasspath` 構成を提供します。 sqlapp プラグインとDialectのバージョンを一致させて、JDBC ドライバーのバージョンを明示的に選択します。

## Schema XML をエクスポート {#export-schema-xml}

タスク タイプをインポートし、既存の登録済みタスクを構成します。

```kotlin
import com.sqlapp.gradle.plugins.ExportSchemaXmlTask

tasks.named<ExportSchemaXmlTask>("exportSchemaXml") {
    dataSource {
        jdbcUrl.set(providers.environmentVariable("SQLAPP_JDBC_URL"))
        username.set(providers.environmentVariable("SQLAPP_DB_USER"))
        password.set(providers.environmentVariable("SQLAPP_DB_PASSWORD"))
    }

    includeSchemas.add("public")
    target.set("catalog")
    dumpRows.set(false)
    outputDirectory.set(layout.buildDirectory.dir("schema"))
    outputFileName.set("Catalog.xml")
}
```

`./gradlew exportSchemaXml`、または Windows PowerShell の `.\gradlew.bat exportSchemaXml` を実行します。この例では、`build/schema/Catalog.xml` と書き込みます。

`dumpRows` が設定されていない場合、既定のコマンド動作になります。メタデータのみのエクスポートの場合は、明示的に `false` に設定します。

## DataSource 設定をファイルからロードする {#load-datasource-settings-from-a-file}

ネストされた DataSource 拡張機能のファイル コレクションを使用します。

```kotlin
tasks.named<ExportSchemaXmlTask>("exportSchemaXml") {
    dataSource {
        properties.from(
            layout.projectDirectory.file("config/dataSource.properties")
        )
        username.set(providers.environmentVariable("SQLAPP_DB_USER"))
        password.set(providers.environmentVariable("SQLAPP_DB_PASSWORD"))
        maximumPoolSize.set(2)
    }
}
```

プロパティ ファイルの例は次のとおりです。

```properties
jdbcUrl=jdbc:postgresql://localhost:5432/app
driverClassName=org.postgresql.Driver
```

ローダーは、Java プロパティ XML、JSON、YAML、および YML も受け入れます。追加の `properties.from(...)` 呼び出しを含む複数のファイル、または複数の引数を含む 1 つの呼び出しを指定します。ファイルは指定された順序でマージされます。拡張値を直接設定すると、ロードされた値がオーバーライドされます。完全な動作については、[ファイルから DataSource を構成する](task-reference.md#configure-a-data-source-from-a-file) を参照してください。

## エクスポート後に HTML を生成 {#generate-html-after-export}

`tasks.named` によって返されたタスク プロバイダーを保持し、それを依存関係として使用します。

```kotlin
import com.sqlapp.gradle.plugins.ExportSchemaXmlTask
import com.sqlapp.gradle.plugins.GenerateHtmlDocsTask

val exportSchemaXml = tasks.named<ExportSchemaXmlTask>("exportSchemaXml")

tasks.named<GenerateHtmlDocsTask>("generateHtmlDocs") {
    dependsOn(exportSchemaXml)
    targetFile.set(layout.buildDirectory.file("schema/Catalog.xml"))
    outputDirectory.set(layout.buildDirectory.dir("docs/database"))
}
```

Gradle は、一致するファイル パスからタスクの依存関係を推測しません。ドキュメントを生成する前に XML を更新する必要がある場合は、明示的な `dependsOn` を保持してください。オフラインでレビューされる XML の場合は、依存関係を省略し、`targetFile` がその保存されたファイルを指すようにします。

## Access の移行の確認 DDL {#verify-access-migration-ddl}

生成された Access 移行フェーズの最小 Kotlin DSL 構成では、ディレクトリのみが設定されます。

```kotlin
import com.sqlapp.gradle.plugins.VerifyDatabaseMigrationDdlPhasesTask

tasks.named<VerifyDatabaseMigrationDdlPhasesTask>("verifyDatabaseMigrationDdlPhases") {
    directory.set(layout.buildDirectory.dir("reports/access-target-phases"))
}
```

これにより、オフライン マニフェスト、チェックサム、マーカー、および来歴のチェックが実行されます。評価と承認の設定はオプションです。レビュー後、複合展開ゲートを有効にし、個別に記録された 2 つの承認フィンガープリントを指定します。

```kotlin
tasks.named<VerifyDatabaseMigrationDdlPhasesTask>("verifyDatabaseMigrationDdlPhases") {
    directory.set(layout.buildDirectory.dir("reports/access-target-phases"))
    assessmentReportFile.set(layout.buildDirectory.file("reports/migration.json"))
    expectedAssessmentReportFingerprint.set("sha256:...")
    expectedManifestFingerprint.set("sha256:...")
    requireDeploymentReady.set(true)
    verificationReportFile.set(layout.buildDirectory.file("reports/ddl-verification.json"))
}
```

Access-to-Oracle および Access-to-SQL Server の生成、レビュー、承認の手順については、[データベース移行の評価](database-migration-assessment.md) を参照してください。

初期読み込みジョブ ジェネレーターには、簡潔な Kotlin DSL エントリ ポイントもあります。

```kotlin
import com.sqlapp.gradle.plugins.GenerateAccessBulkMigrationJobConfigurationTask

tasks.named<GenerateAccessBulkMigrationJobConfigurationTask>(
    "generateAccessBulkMigrationJobConfiguration"
) {
    assessmentReportFile.set(layout.buildDirectory.file("reports/migration.json"))
    schemaFile.set(layout.buildDirectory.file("schema/access.xml"))
    outputFile.set(layout.buildDirectory.file("reports/access-load.yaml"))
}
```

承認制御の実行では、`ddlVerificationReportFile`、`expectedAssessmentReportFingerprint`、および `expectedDdlVerificationReportFingerprint` を追加で設定できます。単純なワークフローでは、3 つすべてがオプションのままです。

生成されたジョブを実行する前に、ライブ ターゲットに対して検証します。

```kotlin
import com.sqlapp.gradle.plugins.ValidateBulkMigrationTargetTask

tasks.named<ValidateBulkMigrationTargetTask>("validateBulkMigrationTarget") {
    configurationFile.set(layout.buildDirectory.file("reports/access-load.yaml"))
    sourceDataSource {
        jdbcUrl.set(providers.environmentVariable("ACCESS_JDBC_URL"))
    }
    dataSource {
        jdbcUrl.set(providers.environmentVariable("TARGET_JDBC_URL"))
        username.set(providers.environmentVariable("TARGET_DB_USER"))
        password.set(providers.environmentVariable("TARGET_DB_PASSWORD"))
    }
    expectedConfigurationFingerprint.set(
        providers.environmentVariable("APPROVED_JOB_SHA256")
    )
    assessmentReportFile.set(layout.buildDirectory.file("reports/migration.json"))
    ddlVerificationReportFile.set(layout.buildDirectory.file("reports/ddl-verification.json"))
    reportFile.set(layout.buildDirectory.file("reports/target-validation.json"))
    targetEnvironmentId.set("production-oracle")
}
```

このタスクは、ライブ ターゲット メタデータとオプションの空のターゲット条件を読み取りますが、行の移行や移行状態の作成は行いません。承認ファイルとアトミック JSON レポートは、単純なワークフローではオプションです。

承認制御の実行では、新しいレポートが必要になる場合があります。

```kotlin
import com.sqlapp.gradle.plugins.ExecuteBulkMigrationJobTask

tasks.named<ExecuteBulkMigrationJobTask>("executeBulkMigrationJob") {
    configurationFile.set(layout.buildDirectory.file("reports/access-load.yaml"))
    sourceDataSource { jdbcUrl.set(providers.environmentVariable("ACCESS_JDBC_URL")) }
    dataSource { jdbcUrl.set(providers.environmentVariable("TARGET_JDBC_URL")) }
    targetValidationReportFile.set(layout.buildDirectory.file("reports/target-validation.json"))
    expectedTargetValidationReportFingerprint.set(
        providers.environmentVariable("APPROVED_TARGET_VALIDATION_SHA256")
    )
    maxTargetValidationAgeSeconds.set(3600L)
    targetEnvironmentId.set("production-oracle")
}
```

レポートゲートを利用する場合は年齢が必要となります。実行では、記録されたすべてのジョブとターゲット データベース ID が比較され、行を書き込む前にライブ検証が繰り返されます。

ロード後の監査とその後のオフライン再検証は、型指定された Kotlin DSL タスクからも利用できます。

```kotlin
import com.sqlapp.gradle.plugins.VerifyBulkMigrationEvidenceReportTask
import com.sqlapp.gradle.plugins.VerifyBulkMigrationEvidenceTask

tasks.named<VerifyBulkMigrationEvidenceTask>("verifyBulkMigrationEvidence") {
    operationalReportFile.set(layout.buildDirectory.file("reports/access-load-operations.json"))
    verificationReportFile.set(layout.buildDirectory.file("reports/access-load-verification.json"))
    targetValidationReportFile.set(layout.buildDirectory.file("reports/target-validation.json"))
    expectedTargetEnvironmentId.set("production-oracle")
    outputFile.set(layout.buildDirectory.file("reports/access-load-evidence.json"))
}

tasks.named<VerifyBulkMigrationEvidenceReportTask>("verifyBulkMigrationEvidenceReport") {
    evidenceReportFile.set(layout.buildDirectory.file("reports/access-load-evidence.json"))
    operationalReportFile.set(layout.buildDirectory.file("reports/access-load-operations.json"))
    verificationReportFile.set(layout.buildDirectory.file("reports/access-load-verification.json"))
    targetValidationReportFile.set(layout.buildDirectory.file("reports/target-validation.json"))
    expectedTargetEnvironmentId.set("production-oracle")
    expectedEvidenceReportFingerprint.set(providers.environmentVariable("APPROVED_EVIDENCE_SHA256"))
}
```

アーカイブ チェックで完全な承認チェーンをカバーする必要がある場合は、オプションの構成ファイル、評価ファイル、DDL 検証ファイル、およびターゲット検証ファイルを追加します。 ID ゲートと鮮度ゲートの完全なセットについては、[データベース移行の評価](database-migration-assessment.md) を参照してください。

## リストとマップのプロパティを構成する {#configure-list-and-map-properties}

Gradle のコレクション プロパティ メソッドを使用します。

```kotlin
tasks.named<ExportSchemaXmlTask>("exportSchemaXml") {
    includeSchemas.addAll("public", "audit")
    excludeTables.add("temporary_work")
    parameters.put("environment", "development")
}
```

`set(listOf(...))` を呼び出すと、プロパティの完全な値が置き換えられます。 `add` および `addAll` は、規約または以前の構成によって提供された値を保持します。 `MapProperty` 値には `put` および `putAll` を使用します。

## タスクタイプを固定名なしで登録する {#register-a-task-type-without-a-fixed-name}

一部のパブリック タスク クラスは自動的に登録されません。それらを具体的なタイプで登録します。たとえば:

```kotlin
import com.sqlapp.gradle.plugins.ConvertDataTask

tasks.register<ConvertDataTask>("convertReferenceData") {
    directory.set(layout.projectDirectory.dir("src/main/data"))
    outputDirectory.set(layout.buildDirectory.dir("converted-data"))
    includes.add("**/*.csv")
    outputFileType.set("json")
    csvEncoding.set("UTF-8")
    recursive.set(false)
    removeOriginalFile.set(false)
}
```

この例をコピーする前に、[カスタムタスクとバージョン管理された移行](custom-tasks-and-migrations.md) および [タスクリファレンス](task-reference.md) でタスクの入力とファイル効果を確認してください。変換タスクは、元の入力ファイルを削除するように構成できます。削除を目的としない限り、このオプションは無効のままにしてください。

## 固定値または条件によるテーブルオプション {#table-options-with-fixed-values-or-rules}

新しいTableOptionsの簡易メソッドを含むビルドでは、KotlinとGroovyの両方で次の
構文を利用できます。対応するsqlappプラグインとcoreのビルドを組み合わせてください。
以前の公開版では既存setterを使用します。既存setter、getter、Groovyの
プロパティ代入も引き続き利用できます。

```kotlin
tableOptions {
    commitPerTable(true)
    dmlBatchSize(500)
    optimisticLockColumn("version_no")
}
```

テーブルやカラムごとの条件は、関数型インターフェースを明示せずラムダで指定できます。

```kotlin
tableOptions {
    commitPerTable { table -> table.name != "LARGE_TABLE" }
    dmlBatchSize { table -> if (table.name == "LARGE_TABLE") 100 else 500 }
    optimisticLockColumn { column -> column.name == "version_no" }
}
```

これらのメソッドは既存setterへ委譲します。固定のカラム名は引き続き大文字小文字を
区別せず比較し、述語を指定した場合はその条件に従います。既定のポリシーと
実行時の動作は変わりません。

## Groovy から Kotlin へのプロパティ マッピング {#groovy-to-kotlin-property-mapping}

 | グルーヴィーな DSL | コトリン DSL | 
|---|---|
 | `target = 'catalog'` | `target.set("catalog")` | 
 | `dumpRows = false` | `dumpRows.set(false)` | 
 | `includeSchemas.add('public')` | `includeSchemas.add("public")` | 
 | `outputDirectory = layout.buildDirectory.dir('schema')` | `outputDirectory.set(layout.buildDirectory.dir("schema"))` | 
 | `targetFile = file('schema.xml')` | `targetFile.set(layout.projectDirectory.file("schema.xml"))` | 
 | `properties file('config/db.properties')` | `properties.from(layout.projectDirectory.file("config/db.properties"))` | 

Kotlin がスクリプトのコンパイル時にタスク固有のプロパティを公開できるように、型付き `tasks.named<TaskType>(...)` および `tasks.register<TaskType>(...)` を使用します。文字列のみの `tasks.named("...")` プロバイダーは、構成ブロック内のベース Gradle `Task` API のみを公開します。

タスク名とすべてのプロパティについては、[Gradle プラグイン タスク ガイド](README.md) に進みます。実行時またはパスの問題については、[トラブルシューティング](troubleshooting.md) を参照してください。
