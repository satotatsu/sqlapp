# Gradle プラグインのトラブルシューティング {#gradle-plugin-troubleshooting}

このガイドは、sqlapp タスクが見つからない場合、ドライバーまたはDialectをロードできない場合、DataSource 設定が表示されない場合、間違ったファイルを読み取った場合、または予期しない結果が生じた場合に使用してください。コマンドはプロジェクト Gradle ラッパーを使用します。

## 失敗の証拠から始める {#start-with-the-failure-evidence}

スタック トレースと Gradle 情報のログを使用して、失敗したタスクを実行します。

```shell
./gradlew <task> --stacktrace --info
```

On Windows PowerShell:

```powershell
.\gradlew.bat <task> --stacktrace --info
```

通常、最初の sqlapp 例外または JDBC 例外により、有用な原因が特定されます。その後の Gradle ラッパー例外では、多くの場合、タスクの実行が失敗したことのみが報告されます。ログに接続プロパティまたは資格情報が含まれる可能性がある場合は、`--debug` を追加しないでください。

## タスクがリストされていない {#the-task-is-not-listed}

通常のグループ外のタスクを含むすべてのタスクを検査します。

```shell
./gradlew tasks --all
```

コマンドを実行しているプロジェクトに`com.sqlapp.db`が適用されていることを確認してください。マルチプロジェクト ビルドでは、プロジェクトとタスクを修飾します (例: `./gradlew :database:exportSchemaXml`)。

プラグインは、[タスクリファレンス](task-reference.md) にリストされている固定タスクを登録します。データのインポート/エクスポート、変換、生成、SQL の実行、および一部の移行操作は、使用するビルドが独自の名前で登録する必要があるパブリック タスク タイプです。

## JDBC ドライバーをロードできません {#a-jdbc-driver-cannot-be-loaded}

タスクは、JDBC とその `runtimeClasspath` からのDialect実装をロードします。その構成を検査します。

```shell
./gradlew dependencies --configuration runtimeClasspath
```

マルチプロジェクト ビルドの場合は、プロジェクトを修飾します。

```shell
./gradlew :database:dependencies --configuration runtimeClasspath
```

出力に選択した JDBC ドライバーが含まれていることを確認します。関連のないカスタム構成内の依存関係、またはビルドスクリプトのクラスパス内のみの依存関係は、sqlapp タスクには自動的に表示されません。

Java プラグインを適用すると、`runtimeClasspath` が作成されます。それを使用しない場合は、[はじめに](getting-started.md#1-apply-the-plugin-and-supply-the-database-runtime) に示すように、明示的な解決可能な構成を作成し、それをすべての sqlapp タスクに追加します。複数のドライバー バージョンが存在する場合は、Gradle の依存関係の洞察を使用します。

```shell
./gradlew dependencyInsight --dependency postgresql --configuration runtimeClasspath
```

`postgresql` を調査中のドライバー モジュールに置き換えます。

## 間違ったまたは一般的なDialectが選択されています {#the-wrong-or-generic-dialect-is-selected}

JDBC ドライバーが接続を確立します。 `sqlapp-core-{db}` 成果物は、データベース固有のメタデータと SQL 動作を提供します。両方がタスク ランタイム クラスパス上に存在する必要があります。Dialectのバージョンを Gradle プラグインのバージョンと一致させてください。

次の項目を順番に確認してください。

1. 一致するDialect成果物が `runtimeClasspath` に表示されます。
2. JDBC URL は、目的のデータベース インスタンスに到達します。
3. JDBC によって報告されたサーバーの製品名とバージョンは、[互換性マトリックス](../compatibility.md) でサポートされているリゾルバー境界と一致します。
4. 保存された Schema 接続なしで使用される XML には、予期される製品メタデータが含まれています。

sqlapp は、Java `ServiceLoader` を使用してDialectリゾルバーを検出します。一致する製品リゾルバーがない場合、`DialectResolver` は汎用のデフォルト言語を返します。そのフォールバックは不完全または一般的な動作を生成する可能性があるため、DDL または移行タスクを実行する前に、予期しないDialectを構成エラーとして扱ってください。

## DataSource設定は適用されません {#datasource-settings-are-not-applied}

JDBC URL のプロパティ名は、`url` ではなく、`jdbcUrl` です。直接的なタスクの設定は次のとおりです。

```groovy
tasks.named('exportSchemaXml') {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
}
```

ファイルから設定をロードするときは、タスクを含む Gradle プロジェクトに関連する解決されたパスを確認します。

```groovy
dataSource {
    properties layout.projectDirectory.file('config/dataSource.properties')
}
```

サポートされているファイル接尾辞は、`.properties`、Java プロパティ `.xml`、`.json`、`.yaml`、および `.yml` です。ローダーは、ディレクトリ、そこに到達する存在しないパス、およびその他のサフィックスを持つファイルを無視します。サポートされていないサフィックスは構成エラーとして報告されません。スペルと大文字小文字を確認し、`--info` を使用して Gradle の解決されたタスク入力を検査します。

ファイルは指定された順序でマージされます。明示的な `dataSource` 値はファイル値の後に適用されるため、それらの値はオーバーライドされます。プール サイズのデフォルトは、ファイルのロード後にも適用されます。別の値が必要な場合は、拡張子に `maximumPoolSize` または `minimumIdle` を直接設定します。完全なマージ ルールとファイルの例は [ファイルから DataSource を構成する](task-reference.md#configure-a-data-source-from-a-file) にあります。

## 入力ファイルが見つからないか、古いです {#an-input-file-is-missing-or-stale}

Gradle タスクの順序は明示的です。あるタスクの出力名を別のタスクの入力名と一致させても、依存関係は作成されません。

```groovy
tasks.named('generateHtmlDocs') {
    dependsOn(tasks.named('exportSchemaXml'))
    targetFile = layout.buildDirectory.file('schema/Catalog.xml')
}
```

`./gradlew <task> --dry-run` を使用してタスクの順序を検査します。ドライランでは、ファイルの内容を開いたり検証したりしません。特にプロジェクト間で `projectDirectory` が異なるマルチプロジェクト ビルドでは、例外で報告される実際のパスを確認してください。

レビュー済みのオフライン スナップショットの場合は、生成タスクの依存関係を削除し、コミットされた XML を `targetFile` に明示的に指定します。そうしないと、ドキュメントまたは SQL タスクが最初にデータベースに接続してスナップショットを更新する可能性があります。

## 出力が空であるか、間違った場所に表示される {#output-is-empty-or-appears-in-the-wrong-place}

タスクの `outputDirectory`、`outputFileName`、および [タスクリファレンス](task-reference.md) の入力選択プロパティを確認します。相対的な `File` 値は通常、所有する Gradle プロジェクトのディレクトリから解決されますが、`layout.buildDirectory` はそのプロジェクトのビルド ディレクトリで解決されます。

メタデータのエクスポートの場合、`includeSchemas` はスキーマ名でフィルターします。接続の既定のスキーマは設定されません。したがって、空の選択は、フィルターが JDBC によって返される名前と一致しないことを意味する可能性があります。 `--info` を有効にし、接続されている製品と選択したスキーマを検査し、最初に `dumpRows = false` を使用して最小の安全なメタデータのみのエクスポートを試行します。

出力ディレクトリが設定されていない場合、SQL 世代がコンソールに書き込む可能性があります。ファイル成果物が必要な場合は、`outputDirectory` を設定します。

## タスクが再度実行されるか、データベースの状態が反映されない {#a-task-runs-again-or-does-not-reflect-database-state}

sqlapp タスク クラスは、データベース状態およびその他の外部状態がタスク入力によって完全には表現されないため、デフォルトで Gradle ビルド キャッシュを無効にします。一部のタスクでは、間接入力の最新の再利用を明示的に無効にします。 Gradle の `UP-TO-DATE` の結果を、ターゲット データベースが変更されていないことの証拠として使用しないでください。

ローカルのタスク状態の動作を診断する場合は、`--rerun-tasks` を 1 回実行します。

```shell
./gradlew <task> --rerun-tasks --info
```

これは、Gradle タスクの再利用のみを変更します。データベース操作を安全に繰り返すことができるわけではありません。実行タスクまたは移行タスクを再実行する前に、[タスクリファレンス](task-reference.md) でタスクのデータベース効果と冪等性を確認してください。

## 接続と許可の失敗 {#connection-and-permission-failures}

障害を次の段階に分けます。

 | ステージ | 典型的な証拠 | チェックする | 
|---|---|---|
 | 依存関係の解決 | Gradle はモジュールをダウンロードできません | リポジトリ、座標、プロキシ、オフライン モード | 
 | ドライバーのロード | ドライバー クラスまたは JDBC スキームが不明です | `runtimeClasspath` 上の JDBC ドライバー | 
 | 接続 | タイムアウト、認証、TLS、またはネットワーク例外 | URL、資格情報、ネットワーク パス、証明書 | 
 | メタデータの読み取り | 許可またはカタログクエリの例外 | メタデータの権限とサポートされているサーバーのバージョン | 
 | SQLの実行 | ベンダー SQL、トランザクション、またはオブジェクト エラー | 解決されたDialect、生成された SQL、ターゲット状態 | 

使い捨てデータベースまたは明示的に許可されたデータベースに対してテストします。実稼働環境での例や移行タスクを指定して構成を診断しないでください。

## バグレポートに含める情報 {#information-to-include-in-a-bug-report}

含める:

- sqlapp プラグインとDialectのバージョン。
- `./gradlew --version` の Java および Gradle バージョン。
- データベースの製品/バージョンと JDBC ドライバーのバージョン。
- タスク名と、シークレットが削除された最小の関連構成。
- 最初の関連例外とその `--stacktrace` 原因。
- タスクがライブ接続を使用するか、保存された Schema XML を使用するか。
- 一致する `runtimeClasspath` 依存関係行。

パスワード、トークン、認証情報を含む完全な JDBC URL、または運用データは含めないでください。

コマンド出力レベル、Log4j 構成、Gradle ログ オプション、およびサニタイズ チェックリストについては、「[ロギングと診断](../logging-and-diagnostics.md)」を参照してください。
