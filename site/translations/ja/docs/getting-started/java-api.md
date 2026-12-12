# Java API 始めましょう {#java-api-getting-started}

[ドキュメント一覧](../README.md) · [セクション一覧](README.md)

このガイドでは、最小の直接 Java API ワークフローを示します。つまり、Schema モデルを構築し、それを XML として保存してロードし、データベース言語を解決して、DDL を生成します。これは、Gradle タスクよりも細かい制御が必要なアプリケーションとビルド ツールを対象としています。

sqlapp には Java 25 が必要です。例では`<sqlapp-version>`プレースホルダーを使っています。公開済みのバージョンに置き換えてください。すべての sqlapp モジュールを同じバージョンに保ちます。

## 依存関係を追加する {#add-the-dependencies}

Schema モデルおよび XML 操作の場合のみ、`sqlapp-core` を追加します。

```groovy
dependencies {
    implementation 'com.sqlapp:sqlapp-core:<sqlapp-version>'
}
```

データベース メタデータまたはデータベース固有の SQL の場合は、一致するDialectと JDBC ドライバーも追加します。 PostgreSQLの場合:

```groovy
dependencies {
    implementation 'com.sqlapp:sqlapp-core:<sqlapp-version>'
    runtimeOnly 'com.sqlapp:sqlapp-core-postgres:<sqlapp-version>'
    runtimeOnly 'org.postgresql:postgresql:<jdbc-driver-version>'
}
```

Dialectモジュールと JDBC ドライバーは異なる目的を果たします。このDialectは、sqlapp のメタデータと SQL の動作を提供します。ドライバーは JDBC 接続を提供します。 Maven 座標と完全なDialectリストについては、[公開された成果物と依存関係の選択](../artifacts.md) を参照してください。

## Schema モデルを構築する {#build-a-schema-model}

`Schema` は、メタデータリーダー、SQL ファクトリー、ドキュメント ジェネレーター、および移行機能によって使用される共有表現です。コレクションは子をモデルに接続するため、テーブルに列を追加し、スキーマにテーブルを追加します。

カタログ、関係、制約、インデックス、ルックアップ、およびモデルの変更ルールについては、[Schema モデルガイド](../schema/model.md) を参照してください。

```java
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

Schema schema = new Schema("public");

Table customer = new Table("customer");
customer.getColumns().add(
        new Column("id").setDataType(DataType.BIGINT).setNotNull(true));
customer.getColumns().add(
        new Column("name").setDataType(DataType.VARCHAR).setLength(200));
customer.setPrimaryKey("pk_customer", customer.getColumns().get("id"));

schema.getTables().add(customer);
```

名前、タイプ、制約、インデックス、コメント、データベース固有の属性は、モデル上で引き続き使用できます。必要なオブジェクトが sqlapp で表現できる場合は、DDL 文字列を組み立てるよりもこのモデルを優先します。

## Schema XML の保存とロード {#save-and-load-schema-xml}

すべての `DbCommonObject` は、それ自体を XML として書き込むことができます。 `SchemaUtils.readXml` はルート オブジェクト タイプを検出し、その汎用戻りタイプを使用してそれを返します。

```java
import java.io.File;

import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.SchemaUtils;

File schemaFile = new File("schema.xml");
schema.writeXml(schemaFile);

Schema loaded = SchemaUtils.readXml(schemaFile);
System.out.println(loaded.getTables().get("customer").getColumns().size());
```

`writeXml` と `readXml` にもストリームベースのオーバーロードがあります。ストリームのオーバーロードは、呼び出し元がストレージを制御する場合に役立ちます。ファイル オーバーロードは、Gradle タスクとコマンド ライン ツールにとって最も簡単な選択です。

## JDBC 接続からのDialectを解決する {#resolve-a-dialect-from-a-jdbc-connection}

アプリケーションがすでに接続されている場合は、JDBC メタデータからDialectを解決します。これにより、検出されたデータベース製品とバージョンの実装が選択されます。

```java
import java.sql.Connection;
import javax.sql.DataSource;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;

DataSource dataSource = createApplicationDataSource();

try (Connection connection = dataSource.getConnection()) {
    Dialect dialect = DialectResolver.getInstance().getDialect(connection);
    System.out.println(dialect.getClass().getName());
}
```

一致する `sqlapp-core-{db}` モジュールはランタイム クラスパス上に存在する必要があります。 Dialect リゾルバーは、Java のサービス読み込みメカニズムを通じて検出されます。一致するリゾルバーが存在しない場合、sqlapp は一般的な既定のDialectを返します。したがって、ベンダー固有のメタデータまたは SQL に依存する前に、解決されたDialectを確認してください。

try-with-resources の例のように、呼び出し元は `Connection` を所有しているので、それを閉じる必要があります。呼び出し元は `DataSource` も所有しており、特定の実装で必要な場合はそれを閉じます。

## データベース固有の SQL を生成する {#generate-database-specific-sql}

解決されたDialectの `SqlFactoryRegistry` を使用します。データベース オブジェクトは複数の操作を生成できるため、1 つのテーブルであっても結果はリストになります。

```java
import java.sql.Connection;
import java.util.List;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;

List<SqlOperation> operations;
try (Connection connection = dataSource.getConnection()) {
    Dialect dialect = DialectResolver.getInstance().getDialect(connection);
    operations = dialect.createSqlFactoryRegistry()
            .createSql(customer, SqlType.CREATE);
}

for (SqlOperation operation : operations) {
    System.out.println(operation.getSqlText());
}
```

SQL を生成しても実行されません。 DDL または DML をデータベースに送信する前に、返された操作を確認し、アプリケーションのトランザクション、エラー処理、および承認ポリシーを使用します。空のリストは、選択したレジストリにそのオブジェクトおよび SQL タイプの SQL ファクトリがないことを意味します。その場合は明示的に処理してください。

## コマンドAPIを使用する {#use-command-apis}

Java からエクスポート、ドキュメント、変換、生成、または移行コマンドを呼び出す場合は、`com.sqlapp:sqlapp-command:<sqlapp-version>` を追加します。コマンド オブジェクトは、`setDataSource(...)` などの型付きセッターやファイル/出力設定を公開し、Gradle プラグインで使用されるのと同じコマンド実装を実行します。

コマンドの構成はワークフローによって大きく異なります。 [Gradle プラグイン タスク リファレンス](../gradle-plugin/task-reference.md) を使用して対応するコマンドとプロパティを特定し、そのコマンドの Java API を調べます。通常のビルドでは、Gradle プラグインが短いエントリ ポイントのままです。

完全なメタデータのエクスポートとオフラインの HTML の例、DataSource の所有権、トランザクションの動作、障害処理については、[コマンド API の開始](command-api.md) を参照してください。

## 製作チェックリスト {#production-checklist}

- sqlapp モジュールを 1 つのバージョンに保ち、JDBC ドライバーのバージョンを固定します。
- 一致するDialectモジュールをランタイム クラスパスに配置します。
- データベース固有の作業の前に、実際のターゲット接続からDialectを解決し、予期しない結果を拒否します。
- 呼び出し元が作成した接続、ストリーム、および閉じることが可能な DataSource 実装を閉じます。
- 生成された SQL をプランとして扱います。それを検査し、明示的なトランザクションおよび障害ポリシー内で実行します。
- 同時ライター間で可変 Schema モデルを共有しないでください。独立した変換が必要な場合は、モデルをコピーまたは再構築します。

実行可能なタスクベースの例については、[`sqlapp-gradle-example`](../../examples/gradle/README.md) プロジェクトと [Gradle プラグイン ガイド](../gradle-plugin/README.md) を参照してください。
