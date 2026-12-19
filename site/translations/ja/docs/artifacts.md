# 公開された成果物と依存関係の選択 {#published-artifacts-and-dependency-selection}

sqlapp は、Maven グループ `com.sqlapp` で、用途ごとに分かれた成果物として公開されます。必要な API とデータベースの動作を提供する最小の組み合わせを使用します。サポートされる別の組み合わせがリリース ノートに明示的に記載されていない限り、すべての sqlapp 成果物を同じバージョンに保持してください。

バージョンを変更する場合は、レビュー済みのベースラインを更新する前に、[sqlapp のアップグレード](upgrading.md) に従って、解決された依存関係グラフ、Schema XML、生成された SQL、およびデータベース変更ワークフローを確認してください。

このページの例では`<sqlapp-version>`プレースホルダー(Maven XMLでは`YOUR_SQLAPP_VERSION`)を使っています。公開済みのバージョンに置き換えてください。

## ユースケースで選ぶ {#choose-by-use-case}

 | ユースケース | これらの成果物を追加します | 
|---|---|
 | Schema モデルおよび共有ユーティリティでのみ動作します | `sqlapp-core` | 
 | メタデータを読み取るか、データベースの SQL を生成します | `sqlapp-core` と 1 つの `sqlapp-core-{db}` Dialectおよび JDBC ドライバー | 
 | Java からファイル、HTML、データ、または移行コマンドを呼び出します | `sqlapp-command` と必要なDialectおよび JDBC ドライバー | 
 | Java から SQL とオブジェクトの書き込みを実行します (実験的) | `sqlapp-jdbc` と必要なDialectおよび JDBC ドライバー | 
 | Spring または Spring Boot アプリケーションで同じことを行います | `sqlapp-jdbc-spring` または `sqlapp-jdbc-spring-boot-starter` | 
 | Gradle タスクを使用する | `com.sqlapp.db` を適用し、必要なDialectと JDBC ドライバーをタスク ランタイム クラスパスに追加します。 | 
 | 現在の ELK ベースの ER 図を直接生成します | `sqlapp-elk-svg` | 
 | sqlapp テスト ヘルパーを再利用する | `sqlapp-core-test` テスト構成のみ | 

`sqlapp-command` は、`sqlapp-core`、`sqlapp-jdbc`、`sqlapp-elk-svg` を推移的に公開します。 Gradle プラグインは `sqlapp-command` を公開し、実装の依存関係として Access/MDB、SQLite、DuckDB、ClickHouse のDialectを含みます。他のターゲット データベース言語は、使用するビルドで選択する必要があります。

## モジュール用に公開されたファイル {#files-published-for-a-module}

リポジトリの Maven 公開規則を使用する各モジュールは、Java コンポーネントから構築され、同じ `com.sqlapp` グループとプロジェクト バージョンを公開します。リリースには次の内容が含まれます。

 | ファイル | 目的 | 
|---|---|
 | `<artifact>-<version>.jar` | コンパイルされたクラスとランタイム リソース (サービス記述子を含む) | 
 | `<artifact>-<version>.pom` | Maven 座標、メタデータ、ライセンス、SCM 情報、および推移的な依存関係 | 
 | `<artifact>-<version>-sources.jar` | IDE ナビゲーションおよびデバッグ用の Java/Groovy ソース添付ファイル | 
 | `<artifact>-<version>-javadoc.jar` | 生成されたAPIドキュメント添付ファイル | 
 | Gradle モジュールのメタデータ | パブリケーションで生成された Gradle バリアントと依存関係情報 | 
 | 署名とリポジトリのチェックサム | ターゲット Maven リポジトリに必要な整合性マテリアル | 

ソースと Javadoc アーカイブは添付ファイルであり、実行時に必要な依存関係ではありません。 IDE は通常、オンデマンドでそれらをダウンロードします。通常の JAR は、Dialectとプロバイダーの検出に使用される `META-INF/services` リソースを保持します。

リポジトリのセントラル ポータルの集約には、コア、コマンド、`sqlapp-jdbc` とその Spring モジュール、テスト サポート、データベース Dialect、レンダラー、および `sqlapp-gradle-plugin` が含まれます。内部の `sqlapp-core-dialect-test` 統合プロジェクトは意図的に除外されています。

### Gradle プラグインの公開 {#gradle-plugin-publication}

通常のコンシューマ エントリ ポイントはプラグイン ID です。

```groovy
plugins {
    id 'com.sqlapp.db' version '<sqlapp-version>'
}
```

プラグイン プロジェクトは、ID とその実装クラスを定義し、Maven パブリケーションもあります。 Gradle `plugins` ブロックを介して ID を適用すると、Gradle はプラグイン マーカーと実装を解決できます。プラグイン自体を開発または埋め込む場合を除き、これを `sqlapp-gradle-plugin` に対する通常のアプリケーションの依存関係に置き換えないでください。

プラグイン実装成果物には、すべてのデータベース言語が含まれているわけではありません。以下に示すように、選択したDialectと JDBC ドライバーを使用側プロジェクトのタスク ランタイムに追加します。

### ダウンロードしたコンテンツを確認する {#verify-downloaded-contents}

構成されたリポジトリでバージョンが利用可能になった後、Maven ユーザーは `dependency:tree` を使用してその依存関係グラフを検査できます。 Gradle ユーザーは、`dependencies` および `dependencyInsight` を使用して `runtimeClasspath` を検査できます。サービスの検出またはパッケージ化を診断するには、ダウンロードしたDialect JAR に `META-INF/services` エントリが含まれていることも確認します。

ソースまたは Javadoc アーカイブの存在を互換性の証拠として使用しないでください。データベース バージョンのサポートと実エンジンの検証は、[互換性マトリックス](compatibility.md) で追跡されます。

## 一般的な Gradle の組み合わせ {#common-gradle-combinations}

### Schemaモデル JDBCなし {#schema-model-without-jdbc}

```groovy
dependencies {
    implementation 'com.sqlapp:sqlapp-core:<sqlapp-version>'
}
```

これは、データベースに接続したり、データベース固有の SQL を要求したりせずに、共有 Schema モデルを構築、変換、比較、またはシリアル化するコードには十分です。

### Java API と PostgreSQL {#java-api-with-postgresql}

```groovy
dependencies {
    implementation 'com.sqlapp:sqlapp-core:<sqlapp-version>'
    runtimeOnly 'com.sqlapp:sqlapp-core-postgres:<sqlapp-version>'
    runtimeOnly 'org.postgresql:postgresql:<jdbc-driver-version>'
}
```

ソース コードがDialect固有のクラスを直接インポートする場合は、Dialectに `runtimeOnly` の代わりに `implementation` を使用します。現在、Dialectが推移的にドライバーをもたらす場合でも、JDBC ドライバーを明示的に保ちます。これにより、ドライバーのアップグレードとセキュリティのメンテナンスが使用側のビルドで表示されるようになります。

### データベースDialectを使用したコマンド API {#command-apis-with-a-database-dialect}

```groovy
dependencies {
    implementation 'com.sqlapp:sqlapp-command:<sqlapp-version>'
    runtimeOnly 'com.sqlapp:sqlapp-core-postgres:<sqlapp-version>'
    runtimeOnly 'org.postgresql:postgresql:<jdbc-driver-version>'
}
```

`sqlapp-command` は、コア モデルと ELK レンダラーをすでに公開しています。ビルドで意図的に依存関係を個別に文書化または制約する場合を除き、直接 `sqlapp-core` 宣言は必要ありません。

### Gradleプラグイン {#gradle-plugin}

```groovy
plugins {
    id 'java'
    id 'com.sqlapp.db' version '<sqlapp-version>'
}

dependencies {
    runtimeOnly 'com.sqlapp:sqlapp-core-postgres:<sqlapp-version>'
    runtimeOnly 'org.postgresql:postgresql:<jdbc-driver-version>'
}
```

sqlapp タスクは、Java プロジェクトの `runtimeClasspath` を使用します。 Java プラグインのないプロジェクトの場合は、[Gradle プラグイン スタートガイド](gradle-plugin/getting-started.md) の説明に従って明示的なタスク ランタイムを構成します。

### テストヘルパー {#test-helpers}

```groovy
dependencies {
    testImplementation 'com.sqlapp:sqlapp-core-test:<sqlapp-version>'
}
```

`sqlapp-core-test` は、`sqlapp-core` をテストに公開します。アプリケーションのランタイム クラスパスには置かないでください。

## コアおよび統合成果物 {#core-and-integration-artifacts}

 | 成果物 | 目的 | 重要な推移的な sqlapp 依存関係 | 
|---|---|---|
 | `sqlapp-core` | Schema モデル、共通コンバータ、JDBC および SQL 基盤 | なし | 
 | `sqlapp-command` | ファイル処理、HTML、データ、生成、同期、移行コマンド | `sqlapp-core`, `sqlapp-jdbc`, `sqlapp-elk-svg` | 
 | `sqlapp-jdbc` | [SQLクライアント](data/sqlapp-jdbc.md)と Java による Schema 宣言 (実験的) | `sqlapp-core` | 
 | `sqlapp-jdbc-spring` | `sqlapp-jdbc` 用の Spring トランザクションと例外変換 | `sqlapp-jdbc` | 
 | `sqlapp-jdbc-spring-boot-starter` | クライアントの Spring Boot 自動構成 | `sqlapp-jdbc-spring` | 
 | `sqlapp-gradle-plugin` | ID `com.sqlapp.db` のプラグイン実装 | `sqlapp-command`; MDB、SQLite、DuckDB、ClickHouse Dialectも含まれます | 
 | `sqlapp-elk-svg` | 現在の ELK ベースの SVG ER レンダラー | `sqlapp-core` | 
 | `sqlapp-core-test` | 共有テストフィクスチャとユーティリティ | `sqlapp-core` | 

Gradle プラグインは通常、`plugins` ブロックとともに適用する必要があります。 `com.sqlapp:sqlapp-gradle-plugin` への直接の依存関係は、通常のビルド構成ではなく、プラグイン開発または高度な埋め込みを目的としています。

## データベースDialect成果物 {#database-dialect-artifacts}

各Dialect成果物は、そのデータベース ファミリのメタデータ、タイプ、識別子、バージョン解決、および SQL 動作を提供します。 `sqlapp-core` を置き換えるものではありません。

最後の列には、ビルドの現在の実行時の依存関係の動作が記録されます。 「なし」は、使用するアプリケーションが適切な JDBC ドライバーを提供する必要があることを意味します。ドライバーがリストされている場合でも、アプリケーションが選択したドライバーを明示的に宣言することをお勧めします。

 | データベースファミリー | 成果物 | 現在バンドルされている JDBC 実装の依存関係 | 
|---|---|---|
| ClickHouse | `sqlapp-core-clickhouse` | なし。アプリケーション側でClickHouse JDBCドライバーを用意。[対応範囲](../sqlapp-core-clickhouse/README.md)を参照 |
 | IBM Db2 | `sqlapp-core-db2` | なし | 
| IBM Db2 for i(実験的) | `sqlapp-core-db2-i` | なし。`sqlapp-core-db2`にも依存。[実サーバーでは未検証](../sqlapp-core-db2-i/README.md) |
| IBM Db2 for z/OS(実験的) | `sqlapp-core-db2-zos` | なし。`sqlapp-core-db2`にも依存。[実サーバーでは未検証](../sqlapp-core-db2-zos/README.md) |
| Databricks | `sqlapp-core-databricks` | なし。アプリケーション側でDatabricks JDBCを用意。[対応範囲と制限](../sqlapp-core-databricks/README.md)を参照 |
| Dr.Sum(実験的) | `sqlapp-core-drsum` | なし。Dr.Sum Development Kitの`dwodsjd4.jar`を用意。[サーバーでは未検証](../sqlapp-core-drsum/README.md) |
 | DuckDB | `sqlapp-core-duckdb` | なし。アプリケーション側でDuckDB JDBC (`org.duckdb:duckdb_jdbc`)を用意。[範囲と制限](../sqlapp-core-duckdb/README.md)を参照 | 
 | Firebird | `sqlapp-core-firebird` | Jaybird | 
 | H2 | `sqlapp-core-h2` | なし | 
 | HSQLDB | `sqlapp-core-hsql` | HSQLDB JDBC ドライバー | 
| HiRDB(実験的) | `sqlapp-core-hirdb` | なし。ライセンスを持つHiRDB環境のドライバーを用意。[サーバーでは未検証](../sqlapp-core-hirdb/README.md) |
 | インフォミックス | `sqlapp-core-informix` | なし | 
 | Microsoft Access / MDB | `sqlapp-core-mdb` | UCanAccess | 
 | MariaDB | `sqlapp-core-mariadb` | MariaDB コネクタ/J; MySQL Dialectにも依存します | 
 | MySQL | `sqlapp-core-mysql` | MySQLコネクタ/J | 
 | Oracle データベース | `sqlapp-core-oracle` | なし | 
 | アパッチフェニックス | `sqlapp-core-phoenix` | なし | 
 | AlloyDB / AlloyDB オムニ | `sqlapp-core-alloydb` | `sqlapp-core-postgres` を再利用します。追加のドライバーは必要ありません。 [マネージドサービスの検証が保留中](../sqlapp-core-alloydb/README.md) | 
 | Aurora PostgreSQL (実験的) | `sqlapp-core-aurora-postgres` | `sqlapp-core-postgres` を再利用します。追加のドライバーは必要ありません。 [Aurora の実行は未検証です](../sqlapp-core-aurora-postgres/README.md) | 
 | Aurora MySQL (実験的) | `sqlapp-core-aurora-mysql` | `sqlapp-core-mysql` を再利用します。追加のドライバーは必要ありません。 [Aurora の実行は未検証です](../sqlapp-core-aurora-mysql/README.md) | 
 | YugabyteDB YSQL | `sqlapp-core-yugabyte` | `sqlapp-core-postgres` を再利用します。追加のドライバーはありません | 
 | CockroachDB | `sqlapp-core-cockroach` | `sqlapp-core-postgres` を再利用します。追加のドライバーはありません | 
 | PostgreSQL | `sqlapp-core-postgres` | PostgreSQL JDBC ドライバー | 
 | SAP HANA | `sqlapp-core-saphana` | なし | 
 | Google Cloud Spanner | `sqlapp-core-spanner` | なし | 
 | SQLite | `sqlapp-core-sqlite` | Xerial SQLite JDBC | 
 | マイクロソフト SQL Server | `sqlapp-core-sqlserver` | Microsoft JDBC ドライバー;現在プレビュードライバーの座標 | 
 | サイベース ASE | `sqlapp-core-sybase` | なし | 
 | Symfowareサーバ(Postgres) | `sqlapp-core-postgres` | PostgreSQL JDBC 識別。ベンダーの動作は未確認 | 
 | Vertica | `sqlapp-core-vertica` | Vertica JDBC ドライバー | 

`sqlapp-core-dialect-test` は内部統合テスト プロジェクトです。これは Maven Central 集約の一部ではないため、アプリケーションの依存関係として使用しないでください。

## 依存関係スコープのガイダンス {#dependency-scope-guidance}

- アプリケーション ソースが成果物からクラスをインポートする場合は、`implementation` を使用します。
- 実行時に検出されたDialectとその JDBC ドライバーには、`runtimeOnly` を使用します。
- `sqlapp-core-test` およびテストでのみ使用されるデータベース ドライバーには、`testImplementation` を使用します。
- リリースされたビルドでは、`+` などのバージョン範囲を避けてください。再現可能なスキーマと移行出力のために、sqlapp バージョンと JDBC ドライバー バージョンを固定します。
- 実際にすべてのデータベース ファミリに接続する場合を除き、すべてのDialect成果物を 1 つのアプリケーションに追加しないでください。ランタイムが短くなるとドライバーの競合が減り、Dialectの選択が診断しやすくなります。

## Mavenの例 {#maven-example}

Maven での同じ PostgreSQL Java API セットアップは次のとおりです。

```xml
<dependencies>
  <dependency>
    <groupId>com.sqlapp</groupId>
    <artifactId>sqlapp-core</artifactId>
    <version>YOUR_SQLAPP_VERSION</version>
  </dependency>
  <dependency>
    <groupId>com.sqlapp</groupId>
    <artifactId>sqlapp-core-postgres</artifactId>
    <version>YOUR_SQLAPP_VERSION</version>
    <scope>runtime</scope>
  </dependency>
  <dependency>
    <groupId>org.postgresql</groupId>
    <artifactId>postgresql</artifactId>
    <version>YOUR_JDBC_DRIVER_VERSION</version>
    <scope>runtime</scope>
  </dependency>
</dependencies>
```

Maven ランタイム スコープは、アプリケーション ソースがDialectまたはドライバー クラスを直接インポートしない場合にのみ適切です。

完全な Java 25 POM、コマンド API の選択、依存関係ツリーのチェック、およびパッケージ化されたアプリケーションのサービス検出に関する考慮事項については、[Maven はじめます](getting-started/maven.md) を参照してください。

## バージョンと互換性の境界 {#version-and-compatibility-boundaries}

成果物の存在はパッケージ化を表しており、すべての機能がすべてのデータベース リリースで利用可能であることを保証するものではありません。メタデータ カタログ、SQL 構文、バルク API、および JDBC の動作は、製品バージョンによって異なります。本番展開の前にデータベース固有のリリース ノートとテストを参照し、生成された DDL をターゲット データベース バージョンの非本番インスタンスに対して検証します。

[互換性と検証マトリックス](compatibility.md) は、バージョン対応の実装境界を、リポジトリの現在の統合テスト スイートによって実行されるサーバー バージョンから区別します。
