# sqlapp のビルドとテスト {#building-and-testing-sqlapp}

[ドキュメント一覧](../README.md) · [セクション一覧](README.md)

このページでは、sqlapp リポジトリの開発検証について説明します。認証情報の発行やリリースの展開については説明しません。

## 前提条件 {#prerequisites}

- Java 25
- チェックインされた Gradle ラッパー
- UTF-8 ソースと生成されたテキスト
- `sqlapp-core-dialect-test:dockerTest` を明示的に実行する場合のみ Docker

ビルドの失敗を診断する前に、アクティブなツールを確認してください。

```shell
java -version
./gradlew --version
```

Windows PowerShell では、`./gradlew` を `.\gradlew.bat` に置き換えます。ラッパーは現在、Gradle 9.9.3 を選択し、Java 25 ツールチェーンを構成します。

## リポジトリのビルド {#repository-build}

リポジトリ ルートから通常のマルチプロジェクト ビルドを実行します。

```shell
./gradlew build
```

共有 Java 規約は、Java と Groovy を UTF-8 としてコンパイルし、ソースと Javadoc 成果物を作成し、JUnit プラットフォーム テストを実行し、その規約を使用したビルドを JaCoCo レポートに依存させます。通常のビルドでは、オプションの Docker データベース スイートは実行されません。

Java 25、Java コンパイル、Javadoc、JUnit、Eclipse の既定設定は、`build-logic` の
`com.sqlapp.java-base-conventions` を通じてルートと各モジュールで共有します。
モジュール用の規約が Groovy、Lombok、配布設定を追加します。
通常のテスト出力には失敗とスキップを表示します。成功したテストと標準出力・標準エラーを
確認するには `--info` を追加してください。`sqlapp-command:test` の最大ヒープは
1 GB で、`org.gradle.jvmargs` とは独立した設定です。

ビルドではソースのライセンスヘッダーを生成・検査しません。既存のヘッダーは保持します。
配布物の検査では引き続きリポジトリのライセンス文書の存在と、バイナリ・ソース・Javadoc の
各 JAR に同じ内容が同梱されていることを確認します。
Databricks Dialect も Maven Central 公開の集約対象に含まれます。

Javadoc は Java 25 の `--no-fonts` オプションを使用し、各モジュールの Javadoc JAR に
同じ Web フォントが重複して入ることを防ぎます。ブラウザーはシステムフォントを使用し、
API ドキュメント、検索、ソース成果物、バイナリ成果物は維持します。公開上限は組織の
月間使用量に適用されるため、複数回のリリースに必要な余裕も確保してください。

`clean` は、古いビルド出力が調査対象の問題に関連する場合にのみ使用します。

```shell
./gradlew clean build
```

ビルド出力は各モジュールの `build/` ディレクトリに属しており、コミットしないでください。

## 重点的な検証 {#focused-verification}

変更を証明する最小のテスト範囲から始めます。

パブリケーションの変更については、ローカルで POM を生成し、アップロードしたり署名資格情報を要求したりせずに、セントラル メタデータとプラグイン マーカーの依存関係を確認します。

```shell
./gradlew :sqlapp-gradle-plugin:generatePomFileForPluginMavenPublication :sqlapp-gradle-plugin:generatePomFileForSqlappPluginPluginMarkerMavenPublication :sqlapp-core:generatePomFileForMavenJavaPublication :sqlapp-core-databricks:generatePomFileForMavenJavaPublication
python -m unittest discover -s docs/development -p test_publication_poms.py
./gradlew :sqlapp-gradle-plugin:publishAllPublicationsToNmcpRepository --dry-run
```

プラグインは、`pluginMaven` と `sqlappPluginPluginMarkerMaven` のみを公開し、両方のタスクに署名する必要があります。ライブラリは `mavenJava` を保持します。共有規約は、中央の POM メタデータと署名をすべてのパブリケーションに適用します。 `com.sqlapp.maven-deploy` の前に `java-gradle-plugin` を適用すると、規則により重複したライブラリ パブリケーションが作成されずにプラグイン パブリケーションが選択されます。 Python チェックは生成されたファイルを読み取るため、常に最初に POM を再生成してください。

1 つのテスト クラスを実行します。

```shell
./gradlew :sqlapp-core:test --tests com.sqlapp.data.schemas.TableTest
```

1 つのモジュールのテストを実行します。

```shell
./gradlew :sqlapp-core-postgres:test
```

コンパイル、テスト、Javadoc/ソース成果物、および通常の検証タスクを含むモジュールのビルドを実行します。

```shell
./gradlew :sqlapp-gradle-plugin:build
```

共有コアの変更の場合は、次の順序で検証を展開します。

1. 変更されたテストクラス。
2. 変更されたモジュール。
3. コマンド、プラグイン、レンダラー、またはDialectモジュールに直接影響を与える。
4. リポジトリのビルド。

焦点を絞った障害を理解する必要がある場合は、完全なビルドを繰り返し実行しないでください。

## テストカテゴリー {#test-categories}

 | カテゴリ | 場所・任務 | 外部データベース | 
|---|---|---|
 | 単体テストとモジュールテスト | 各モジュールの `src/test`; `<module>:test` | 通常、実稼働サービスはありません。一部のモジュールは組み込み/ファイル データベースを使用します | 
 | Gradle プラグインのテスト | `sqlapp-gradle-plugin:test` | テストの必要に応じて、プロジェクト フィクスチャ、HSQLDB、Access/UCanAccess、および Gradle テスト サポートを使用します。 | 
 | Dialect リゾルバおよび SQL テスト | 各`sqlapp-core-{db}:test` | 通常、外部サーバーはありません | 
 | 実エンジン統合テスト | `sqlapp-core-dialect-test:dockerTest` | 使い捨ての Testcontainers データベースまたはエミュレーター | 
 | 独自/サービスのみの検証 | 手動、環境固有 | 明示的に提供されたライセンス付きデータベースまたはクラウド サービス | 

`sqlapp-core-dialect-test:test` は無効になっています。そのオプトイン統合ソース セットは `dockerTest` を通じて実行されるため、通常の `build` が成功しても、実際のデータベース コンテナーが実行されたという証拠にはなりません。

## Docker Dialectテスト {#docker-dialect-tests}

Docker テストは、データベース コンテナーを開始し、スキーマを初期化し、それらの使い捨てコンテナーに対して DDL/DML を実行することがあります。実行する前に、Docker が目的のローカル/コンテナ環境を指していることを確認してください。これらのテストを外部データベースまたは運用データベースにリダイレクトしないでください。

一度に 1 つのデータベース パッケージを実行します。

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest \
  --tests "com.sqlapp.data.db.dialect.test.postgres.*"
```

パッケージの例には、`db2`、`firebird`、`informix`、`mariadb`、`mysql`、`oracle`、`postgres`、`saphana`、`spanner`、`sqlite`、`sqlserver`、`sybase`、`virtica`などがあります。正確な画像と報道内容は [互換性マトリックス](../compatibility.md) に記録されます。

テストコンテナの再利用は既定ではオフになっています。コンテナーを意図的に保持する場合は、ローカルの反復作業に対してのみ有効にします。

```shell
./gradlew -PtestcontainersReuse=true \
  :sqlapp-core-dialect-test:dockerTest \
  --tests "com.sqlapp.data.db.dialect.test.postgres.*"
```

Oracle 26ai は、`23.26.x` として報告される製品バージョン境界を使用します。このスイートは、明示的なイメージと予期されるDialectをサポートしています。

```shell
./gradlew \
  -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart \
  -PoracleExpectedDialect=26ai \
  :sqlapp-core-dialect-test:dockerTest \
  --tests "com.sqlapp.data.db.dialect.test.oracle.*"
```

一部のスイートには、大きなイメージ、追加のメモリ、またはライセンス/サービス環境が必要です。利用できない環境は、テストが実行されていないことを意味し、合格ではありません。

## テストとカバレッジの出力 {#test-and-coverage-output}

Gradle は、通常のテスト レポートを次の場所に書き込みます。

```text
<module>/build/reports/tests/test/
```

JaCoCo レポートは、対応するモジュールの `build/reports/jacoco/` ツリーの下にあります。 Docker テスト レポートでは、`sqlapp-core-dialect-test/build/reports/tests/` の下の `dockerTest` タスク名が使用されます。

検証を報告する場合は、次のことを含めてください。

- 正確なコマンド。
- 合格したスコープと失敗したスコープ。
- テストは意図的に実行されません。
- 使用されるすべての外部データベース、イメージ、またはエミュレーター。
- 生成されたフィクスチャは意図的に変更されました。

モジュールまたはテスト クラスのみが実行された場合、完全なビルドが成功したとは述べないでください。

## 依存関係とツールチェーンのトラブルシューティング {#dependency-and-toolchain-troubleshooting}

バージョンを変更する前に依存関係の洞察を使用します。

```shell
./gradlew :sqlapp-gradle-plugin:dependencies --configuration runtimeClasspath
```

有用な診断には次のものがあります。

```shell
./gradlew projects
./gradlew tasks --all
./gradlew :sqlapp-core-postgres:test --stacktrace
```

依存関係のダウンロードが失敗した場合は、ネットワーク/リポジトリの失敗とコンパイルまたはテストの失敗を区別してください。一時的なリポジトリの問題を回避するためだけに依存関係のバージョンを更新しないでください。

自動化を再現するには、専用の Gradle ユーザー ホームを使用し、実行環境で分離が必要な場合は `--no-daemon` を使用します。

```shell
./gradlew --gradle-user-home .gradle-user-home build --no-daemon
```

ローカル キャッシュ ディレクトリはコミットされないままにしておく必要があります。

## 書類のチェック {#documentation-checks}

ドキュメントのみの変更の場合は、リポジトリ ルートからオフライン チェッカーを実行します。このオプションのコントリビューター ツールは、Python 3.8 以降と標準ライブラリを使用します。 Java ビルドとアプリケーション ユーザーには Python は必要ありません。

```shell
python -B docs/development/check_documentation.py
```

チェッカーは、見出しフラグメント、重複した見出しサフィックス、閉じられたフェンスで囲まれたコード ブロックを含む、`README.md`、`CONTRIBUTING.md`、および `docs/**/*.md` のローカル インライン Markdown リンクと画像を検証します。また、`docs/README.md` からのリンクを通じて、現在のすべてのドキュメント ページにアクセスできることもチェックします。既存の `This guide has moved to` 通知を含むページは到達可能性要件から除外されますが、そのリンクは引き続きチェックされます。失敗すると、診断とゼロ以外の終了コードが生成されます。チェッカーはファイルのみを読み取り、外部 URL やデータベースにはアクセスしません。

これはリポジトリの現在の Markdown 規則のチェックであり、完全な Markdown レンダラーではありません。参照スタイルのリンク、生の HTML リンク/アンカー、および複雑なネストされたリンク先は検証されません。追加された場合は手動で確認してください。外部ページの主張を検証したり、ドキュメントの例を実行したりすることはありません。

チェッカーを変更するときは、そのネガティブ フィクスチャと境界フィクスチャを実行します。

```shell
python -B -m unittest discover -s docs/development -p test_check_documentation.py -v
```

## README デモ プレビューを更新する {#refresh-readme-demo-previews}

README には、実際に生成された Mermaid、変更 SQL、および移行概要テキストが埋め込まれます。デモを変更した後、完全なツアーを正常に実行し、オプションの Python コントリビューター ツールを使用して保存されたプレビューを更新します。

```shell
./gradlew --init-script docs/examples/offline-html/demo.init.gradle demoSqlapp
python -B docs/development/refresh_demo_previews.py
python -B -m unittest discover -s docs/development -p test_refresh_demo_previews.py -v
python -B docs/development/check_documentation.py
```

Windows では、`./gradlew` を `.\gradlew.bat` に置き換えます。更新スクリプトは `build/docs` を読み取り、`docs/examples/previews` の下にある 3 つのマークされた README ブロックとテキスト ファイルを更新します。検証レポートに、同じ計画に対する予想される一致と意図的な不一致が含まれていることを確認します。入力が欠落している場合や無効なマーカーがある場合は、プレビューを書き込む前に失敗します。デモを実行したり、スクリーンショットをキャプチャしたりすることはありません。生成されたドキュメントをブラウザで個別に確認してください。

## 保存された Gradle HTML の例を確認します {#check-the-saved-gradle-html-example}

承認されたサンプルを再生成した後、`diagrams`、`schemas`、および `tables` ディレクトリを含む、`docs/examples/gradle-html` の下の完全なスナップショットを置き換えます。 [チュートリアルの例](../getting-started/gradle-html-example.md) には、順序視点の Mermaid ソースが埋め込まれています。生成されたソースが変更されたときに、そのフェンスされたブロックを `diagrams/viewpoint-order.mmd` から更新します。ウォークスルーのテーブル数、生成時間、および新しい出力に対する観察結果も確認します。

このリポジトリ ルートからオフライン チェックを実行します。

```shell
python -B docs/development/check_generated_html.py
python -B -m unittest discover -s docs/development -p test_check_generated_html.py -v
python -B docs/development/check_documentation.py
```

生成された出力チェッカーは `index.html` を必要とし、SVG XML を解析し、埋め込み XHTML を含む HTML および SVG 内のローカル `href` および `src` ファイル ターゲットをチェックします。ターゲットの欠落と、ゼロ以外の終了ステータスを持つ無効な SVG が報告されます。フラグメント、CSS リソース、JavaScript の動作、または外部 CDN の可用性は検証されません。 HTML の概要、スキーマ全体の図、順序ビューポイント、および ORDERS テーブルをブラウザーで個別に開き、外観とナビゲーションを確認します。
