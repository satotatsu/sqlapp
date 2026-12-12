# ロギングと診断 {#logging-and-diagnostics}

sqlapp は、2 つの別個のチャネルを通じてアクティビティを報告します。

- コマンドコンソール出力は`ConsoleOutputLevel`によって制御されます。そして
- Log4j 2 コア、JDBC、メタデータ、Dialect、およびコマンド クラスによって使用されるログ。

Gradle は、それらのチャネルの周りに独自のライフサイクル ロギングとスタック トレースを追加します。すべてのデバッグ オプションを一度に有効にするのではなく、目的に合わせて各レイヤーを構成します。

## コマンドコンソールの出力 {#command-console-output}

`AbstractCommand` のデフォルトは `INFO` です。サポートされるレベルは、コマンド出力の最小値から最大値の順に、`ERROR`、`INFO`、および `DEBUG` です。

```java
import com.sqlapp.data.db.command.ConsoleOutputLevel;
import com.sqlapp.data.db.command.ExportSchemaXmlCommand;

ExportSchemaXmlCommand command = new ExportSchemaXmlCommand();
command.setConsoleOutputLevel(ConsoleOutputLevel.DEBUG);
```

文字列セッターも使用できます。

```java
command.setConsoleOutputLevel("DEBUG");
```

レベル名では大文字と小文字が区別されません。現在、認識されない文字列は `INFO` にフォールバックします。コマンドに渡す前に外部設定を検証して、スペル ミスが通常の情報出力として自動的に処理されないようにします。

コマンド出力のデフォルトは `System.out` および `System.err` です。アプリケーションは、アプリケーション ログとは別に人間が判読できる進行状況をキャプチャする必要がある場合、コマンド セッターを使用してこれらのストリームをリダイレクトできます。ストリームは呼び出し元が所有するものであり、必要に応じて呼び出し元によって閉じられる必要があります。

## Gradle タスクの出力 {#gradle-task-output}

すべての sqlapp タスクは `consoleOutputLevel` を公開します。

```groovy
tasks.named('exportSchemaXml') {
    consoleOutputLevel = 'DEBUG'
}
```

コトリン DSL:

```kotlin
tasks.named<ExportSchemaXmlTask>("exportSchemaXml") {
    consoleOutputLevel.set("DEBUG")
}
```

このプロパティは、基になる sqlapp コマンドによって発行されるメッセージを制御します。 Gradle 自体のログ レベルは変更されません。

Gradle オプションを個別に使用します。

 | オプション | 目的 | 
|---|---|
 | `--stacktrace` | 失敗したタスクの例外チェーンを表示する | 
 | `--info` | Gradle タスクの選択、入力、依存関係の解決、および追加のライフサイクルの詳細を表示します。 | 
 | `--debug` | 非常に詳細な Gradle 内部を表示します。環境または接続の詳細が公開される可能性があります | 
 | `--scan` | ビルドの Gradle/Develocity 構成および組織ポリシーに従ってビルド スキャンを公開します。 | 

`--stacktrace --info` から始めます。ログにパスワード、トークン、JDBC プロパティ、または運用データがキャプチャされないことを確認した後、制御された環境でのみ `--debug` を使用してください。

## Log4j 2 構成 {#log4j-2-configuration}

sqlapp クラスは Log4j 2 API を使用します。アプリケーションは、Log4j 構成を通じてアペンダー、形式、宛先、保持、およびロガー レベルを制御します。最小限の `src/main/resources/log4j2.xml` は次のとおりです。

```xml
<?xml version="1.0" encoding="UTF-8"?>
<Configuration status="WARN">
  <Appenders>
    <Console name="Console" target="SYSTEM_ERR">
      <PatternLayout pattern="%d{ISO8601} %-5level %logger{36} - %msg%n"/>
    </Console>
  </Appenders>
  <Loggers>
    <Logger name="com.sqlapp" level="info"/>
    <Root level="warn">
      <AppenderRef ref="Console"/>
    </Root>
  </Loggers>
</Configuration>
```

Dialect解決、メタデータ選択、ファイル処理、または SQL 生成を診断するときに、一時的に `com.sqlapp` を `debug` に上げます。診断後、より低いレベルに戻します。冗長 JDBC および SQL ログは大きくなる可能性があり、スキーマ名、SQL リテラル、またはデータ値が含まれる場合があります。

ライブラリの利用者は、アプリケーション内に 1 つの一貫した Log4j 構成を保持する必要があります。 sqlapp を冗長にするためだけに、2 番目のデフォルト構成を再利用可能なライブラリにパッケージ化しないでください。

## よくある失敗について何を把握するか {#what-to-capture-for-common-failures}

 | 失敗 | 有用な証拠 | 
|---|---|
 | タスクがありません | `./gradlew tasks --all`、適用されたプラグインのバージョン、所有するプロジェクト | 
 | ドライバーが行方不明です | `runtimeClasspath` 依存関係レポートと最初のクラス読み込み例外 | 
 | Dialect は予期せぬものです | JDBC 製品名/バージョン、Dialect成果物、解決されたDialectクラス | 
 | メタデータの選択が空です | ターゲット カタログ/スキーマ、包含/除外設定、JDBC で報告される名前 | 
 | ファイルがありません | 絶対解決パス、プロデューサータスク、タスクの依存関係の順序 | 
 | SQL の実行が失敗する | データベース製品/バージョン、SQL タイプ、トランザクション境界、ベンダー エラー コード/SQLState | 
 | 移行の再開が失敗する | 計画/レポート識別子、フィンガープリント、チェックポイント/リース状態、失敗したフェーズ | 

最初の関連原因とベンダーのエラー コードを保存します。最終的な Gradle `TaskExecutionException` だけでは、根本的な問題を診断するのに十分であることはほとんどありません。

## 資格情報と機密データ {#credentials-and-sensitive-data}

ログを共有したり、問題にログを添付したりする前に、以下を削除してください。

- ユーザー名、パスワード、トークン、およびシークレットプロバイダーの出力。
- JDBC 資格情報またはプライベート ホスト名を含む URL。
- SQL リテラル、または個人データまたは運用データを含むバインド値。
- 生殖に関係のない環境変数。
- Schema XML `dumpRows = true` で生成された行データ。そして
- 組織が機密として扱う内部識別子を含む移行レポートまたはチェックポイント。

使い捨てのデータベースよりも最小限の複製を好みます。データベースの製品/バージョン、JDBC ドライバーのバージョン、Dialect成果物、SQLState、およびサニタイズされたスタック トレースは、Dialectとドライバーの動作を再現するために必要なため、保存しておきます。

## 進捗状況と検証を区別する {#distinguish-progress-from-verification}

コンソールおよび Log4j メッセージは実行について説明します。それらは永続的な成功記録ではありません。出力が操作に適切であることを確認します。

- 生成された Schema XML を解析します。
- 生成された SQL またはドキュメント ファイルを検査します。
- 移行の成功/失敗レポートとフィンガープリントを確認します。
- データ操作後にターゲット データベースをクエリします。そして
- ワークフローがサポートしている場合、レビュー済みの承認成果物を保持します。

Gradle 固有の診断については、[Gradle プラグインのトラブルシューティング](gradle-plugin/troubleshooting.md) に進みます。直接コマンドの動作と例外処理については、[コマンド API の開始](getting-started/command-api.md) を参照してください。
