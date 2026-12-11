# Maven はじめます {#maven-getting-started}

[ドキュメント一覧](../README.md) · [セクション一覧](README.md)

Maven アプリケーションは、sqlapp を Java ライブラリとして使用します。 `com.sqlapp.db` プラグインは Gradle プラグインであり、Maven 目標を登録しません。 Maven ビルドでは、アプリケーション コードまたはプロジェクト固有の Java エントリ ポイントから、Schema、SQL、またはコマンド API を呼び出します。

sqlapp には Java 25 が必要です。例ではバージョンに`YOUR_SQLAPP_VERSION`プレースホルダーを使っています。成果物リポジトリで利用できるバージョンに置き換え、すべての sqlapp モジュールを同じバージョンに揃えてください。

## Schema モデルと PostgreSQL ランタイム {#schema-model-and-postgresql-runtime}

この最小限の `pom.xml` には、パブリック コア API、PostgreSQL Dialect、およびアプリケーションで選択された JDBC ドライバーが追加されます。

```xml
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0
                             https://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>

  <groupId>com.example</groupId>
  <artifactId>database-tooling</artifactId>
  <version>1.0.0-SNAPSHOT</version>

  <properties>
    <maven.compiler.release>25</maven.compiler.release>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
    <sqlapp.version>YOUR_SQLAPP_VERSION</sqlapp.version>
    <postgresql.version>YOUR_JDBC_DRIVER_VERSION</postgresql.version>
  </properties>

  <dependencies>
    <dependency>
      <groupId>com.sqlapp</groupId>
      <artifactId>sqlapp-core</artifactId>
      <version>${sqlapp.version}</version>
    </dependency>

    <dependency>
      <groupId>com.sqlapp</groupId>
      <artifactId>sqlapp-core-postgres</artifactId>
      <version>${sqlapp.version}</version>
      <scope>runtime</scope>
    </dependency>

    <dependency>
      <groupId>org.postgresql</groupId>
      <artifactId>postgresql</artifactId>
      <version>${postgresql.version}</version>
      <scope>runtime</scope>
    </dependency>
  </dependencies>
</project>
```

ビルドする前にドライバーのプレースホルダーを置き換えます。このDialectは、sqlapp のデータベース固有のメタデータと SQL の動作を提供します。 JDBC ドライバーが接続を提供します。ライブ JDBC ワークフローには両方が必要です。

Maven Central は、Maven の既定のリポジトリ設定によって検索されます。リリースが別のリポジトリに保存されている場合は、そのリポジトリ ポリシーに従って、組織の Maven 設定またはプロジェクトでそのリポジトリを構成します。 sqlapp 座標は `com.sqlapp:<artifact>:<version>` のままです。

## API 成果物を選択します {#choose-the-api-artifact}

 | Java コードは使用します | 依存関係をコンパイルする | 追加のランタイム依存関係 | 
|---|---|---|
 | Schemaモデル、XML、共有SQL API | `sqlapp-core` | データベース固有またはライブ JDBC 作業用の Dialect および JDBC ドライバー | 
 | エクスポート、HTML、変換、生成、または移行コマンド | `sqlapp-command` | コマンドがデータベースに接続するときのDialectと JDBC ドライバーの一致 | 
 | ELK 図の直接レンダリング | `sqlapp-elk-svg` | その成果物によってもたらされる依存関係 | 
 | 共有テストユーティリティ | `sqlapp-core-test` と `test` スコープ | テストで必要なドライバー/Dialect | 

`sqlapp-command` は、コア モデルと ELK レンダラーを推移的に公開します。コマンド クラスを使用するアプリケーションは、その依存関係を意図的に文書化または制限する場合を除き、`sqlapp-core` を繰り返す必要はありません。

たとえば、コマンド クラスに対してコンパイルする場合は、上記の `sqlapp-core` 依存関係を置き換えます。

```xml
<dependency>
  <groupId>com.sqlapp</groupId>
  <artifactId>sqlapp-command</artifactId>
  <version>${sqlapp.version}</version>
</dependency>
```

すべてのデータベース 成果物とその現在の JDBC 依存関係の動作については、「[公開された成果物と依存関係の選択](../artifacts.md)」を参照してください。

## コンパイル スコープまたはランタイム スコープ {#compile-scope-or-runtime-scope}

アプリケーション ソースが成果物からクラスをインポートする場合は、既定のコンパイル スコープを使用します。成果物が実行中にのみ検出またはロードされる場合は、`runtime` を使用します。

前の例では、アプリケーションがベンダー固有のクラスをインポートせずに、JDBC メタデータおよび Java `ServiceLoader` を通じてそれらを解決できるため、実行時にDialectとドライバーを宣言します。ソース コードがDialect実装または JDBC ドライバー クラスを直接インポートする場合は、`<scope>runtime</scope>` を削除します。

選択したDialectが現在推移的にドライバーをもたらす場合でも、JDBC ドライバーを明示的に宣言します。明示的なバージョンでは、ドライバーのアップグレード、セキュリティのメンテナンス、互換性の決定が使用側プロジェクトに表示されます。

sqlapp は現在、BOM または Maven 依存関係管理成果物を公開していません。 `${sqlapp.version}` プロパティを 1 つ定義し、それをすべての sqlapp 依存関係に使用することで、バージョンが誤って変動することがなくなります。

## Java API を使用してください {#use-the-java-api}

依存関係を追加した後、[Java API 始めましょう](java-api.md) に従って次の完全な例を確認してください。

- 正規の Schema モデルを構築します。
- Schema XML の書き込みと読み取り。
- JDBC 接続からのDialectを解決します。
- データベース固有の SQL を生成します。そして
- 接続と DataSource の所有権を管理します。

`com.sqlapp.data.schemas.*` および共有 API パッケージのみをインポートするソース ファイルは、`sqlapp-core` に対してコンパイルされます。 Dialect 検出は実行時に行われるため、パッケージ化されたアプリケーションと Maven コンパイルをテストします。

## 解決された依存関係グラフを確認する {#verify-the-resolved-dependency-graph}

sqlapp および JDBC の依存関係を表示します。

```shell
./mvnw dependency:tree "-Dincludes=com.sqlapp:*,org.postgresql:postgresql"
```

プロジェクトに Maven ラッパーがある場合は、Windows で `mvnw.cmd` を使用します。ラッパーを使用しない場合は、開発環境によってインストールされた同等の `mvn` コマンドを使用します。

次のことを確認してください。

1. すべての `com.sqlapp` 成果物には意図したバージョンがあります。
2. 必要なデータベース言語が正確に存在します。
3. 選択した JDBC ドライバーのバージョンが競合を解決します。そして
4. テスト専用のユーティリティとドライバーは、アプリケーションのランタイムに漏洩しません。

診断ツリーを広くするには、`-Dincludes` を省略します。 Maven の最近接定義競合解決では、アプリケーションが予期するバージョンとは異なる推移的なバージョンが選択される可能性があります。アプリケーション所有の JDBC ドライバーを直接固定します。

## パッケージとサービスの検出 {#package-and-service-discovery}

Dialect リゾルバーは `META-INF/services` の下に登録され、Java `ServiceLoader` で検出されます。通常の Maven JAR およびクラスパスのパッケージ化では、これらのリソースが保存されます。アプリケーションが uber JAR をビルドする場合は、そのシェーディングまたはアセンブリ構成が、依存関係の記述子を 1 つだけ保持するのではなく、サービス記述子ファイルをマージしていることを確認してください。

パッケージ化後、非運用接続チェックを実行し、`DialectResolver.getInstance().getDialect(connection)` が予期したDialectクラスを返すことを確認します。 JDBC 接続が成功しただけでは、sqlapp Dialectがパッケージ化されたことは証明されません。

## よくあるMavenの問題 {#common-maven-problems}

 | 症状 | チェックする | 
|---|---|
 | `UnsupportedClassVersionError` | Maven とアプリケーションを Java 25 以降で実行します。 |
 | sqlapp 成果物を解決できません | バージョン、リポジトリの可用性、ミラー、プロキシ、オフライン モード | 
 | JDBC URL には適切なドライバーがありません | JDBC ドライバーはアプリケーションの実行時に存在します | 
 | 一般的なDialectが返されます | 一致する `sqlapp-core-{db}` JAR および保存された `META-INF/services` ファイル | 
 | 実行時のメソッドまたはクラスの不一致 | すべての sqlapp 成果物は 1 つのバージョンに解決されます | 
 | コードはDialect/ドライバークラスをインポートできません | その依存関係をランタイム スコープからコンパイル スコープに移動します。 | 

[互換性マトリックス](../compatibility.md) には、実装されたデータベースのバージョン境界と現在の実際のエンジン テストの証拠がリストされています。運用環境で使用する前に、同じデータベース製品およびバージョンの使い捨てインスタンスに対してメタデータと生成された SQL を検証します。
