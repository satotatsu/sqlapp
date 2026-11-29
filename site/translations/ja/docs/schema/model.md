# Schemaモデル {#schema-model}

[ドキュメント一覧](../README.md) · [セクション一覧](README.md)

sqlappのSchemaモデルは、メタデータリーダー、XML、SQLファクトリー、ドキュメント生成、正規化、移行で共有する正規の表現です。
異なるDBのDialectにまたがる操作を実現するときは、このモデルを構築・変更します。

モデルは`com.sqlapp:sqlapp-core`が提供します。依存関係の設定は[Java API入門](../getting-started/java-api.md)、
JDBC接続やDB固有SQLのためのDialectも必要な場合は[配布成果物](../artifacts.md)を参照してください。

Schema XMLの属性値は、改行、復帰、タブを数値文字参照で保持します。
属性名やXML構造を変えずに、行コメントの境界を含む複数行のSQL式を保持できます。
これらの文字を失った状態で以前に書き込まれたXMLから、その文字を復元することはできません。
XMLのテキストとCDATAは、SQLビューの文に含まれる文字などの補助Unicode文字も、サロゲートペアを分割せず保持します。

## オブジェクトの階層 {#object-hierarchy}

DomainのXMLは、LOBサイズや10進浮動小数点精度を含め、元の`length`と`octetLength`を保持します。
配列Domainにも適用されるため、保存前にモデルを編集してもDDL生成に使う元のサイズを保持できます。

一般的なリレーショナルオブジェクトの階層は次のとおりです。

```text
Catalog
└── Schema
    ├── Table
    │   ├── Column
    │   ├── Constraint
    │   ├── Index
    │   └── Row data (when loaded)
    ├── View and materialized view
    ├── Projection (physical storage representation; separate from views/indexes)
    ├── Sequence
    ├── Routine
    ├── Function
    ├── Trigger
    └── other schema objects
```

ワークフローには必要十分な最小のルートを使用できます。単一スキーマのアプリケーションでは`Schema`からはじめ、
複数スキーマのメタデータスナップショットには通常`Catalog`を使用します。Schema XMLは選択したルートの型を保持します。

オブジェクトは、それを所有するコレクションに追加します。コレクションが設定する親子関係は、修飾名、制約の解決、XML、SQL生成で使用されます。

```java
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

Catalog catalog = new Catalog("application");
Schema schema = new Schema("public");
Table customer = new Table("customer");

catalog.getSchemas().add(schema);
schema.getTables().add(customer);
```

子を作成して内容を設定し、ひとつの所有者に追加してください。
同じ可変の子インスタンスを複数の親コレクションで共有しないでください。
2つのワークフローで別々の所有権が必要な場合は、独立したモデルを作成するか複製します。

## テーブルと列 {#tables-and-columns}

物理プロジェクションには独自のSchemaコレクション、XML、参照の意味付けがあります。[物理プロジェクション](projections.md)を参照してください。

sqlappがDialect間で表現できる型について、列はDBに依存しない`DataType`列挙型を使用します。
長さ、精度、スケール、NULL許容、Identity、既定値、説明、Dialect固有の詳細は別々のプロパティです。

```java
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;

Table orders = new Table("orders");

Column orderId = new Column("order_id")
        .setDataType(DataType.BIGINT)
        .setNotNull(true);
Column customerId = new Column("customer_id")
        .setDataType(DataType.BIGINT)
        .setNotNull(true);
Column description = new Column("description")
        .setDataType(DataType.VARCHAR)
        .setLength(500);

orders.getColumns().add(orderId);
orders.getColumns().add(customerId);
orders.getColumns().add(description);
```

列を参照する制約やインデックスよりも先に、列を追加してください。
参照を作成するときは`table.getColumns()`から取得した列インスタンスを再利用すると、名前と親子関係の整合性を保てます。

コレクションは反復処理と名前による検索に対応します。

```java
Column id = orders.getColumns().get("order_id");

for (Column column : orders.getColumns()) {
    System.out.println(column.getName());
}
```

識別子の大文字・小文字や引用のルールはDBごとに異なります。
既存DBの往復変換ではメタデータが報告する名前を保持し、SQL識別子の引用は選択したDialectに任せてください。

## 主キー制約と一意制約 {#primary-and-unique-constraints}

主キー制約を作成する最も簡単な方法は`Table.setPrimaryKey`です。

```java
orders.setPrimaryKey("pk_orders", orderId);
```

複合キーでは、キーの順序で列を渡します。

```java
orders.setPrimaryKey(
        "pk_orders",
        orders.getColumns().get("tenant_id"),
        orders.getColumns().get("order_id"));
```

別の一意制約には制約コレクションを使用します。

```java
orders.getConstraints().addUniqueConstraint(
        "uq_orders_external_id",
        orders.getColumns().get("external_id"));
```

参照する列は、事前にそのテーブルに所属している必要があります。
DBによっては制約名を省略できますが、安定した名前を明示すると生成差分とDDLを確認しやすくなります。

## 外部キー {#foreign-keys}

関係を追加する前に両方のテーブルと列を作成してください。子の列と参照先の親の列は対応する順序に揃えます。

```java
Table customer = schema.getTables().get("customer");
Table orderTable = schema.getTables().get("orders");

orderTable.getConstraints().addForeignKeyConstraint(
        "fk_orders_customer",
        orderTable.getColumns().get("customer_id"),
        customer.getColumns().get("customer_id"));
```

複合外部キーには配列を使用します。

```java
orderTable.getConstraints().addForeignKeyConstraint(
        "fk_orders_account",
        new Column[] {
                orderTable.getColumns().get("tenant_id"),
                orderTable.getColumns().get("account_id")
        },
        new Column[] {
                account.getColumns().get("tenant_id"),
                account.getColumns().get("account_id")
        });
```

スキーマをまたいで曖昧になる短いテーブル名に依存しないでください。
利用できる情報に応じて、sqlappはカタログ、スキーマ、テーブル、列の識別情報を使って関係を解決します。

## インデックス {#indexes}

すでにテーブルが所有する列への参照でインデックスを追加します。

```java
import com.sqlapp.data.schemas.Index;

orders.getIndexes().add(new Index(
        "idx_orders_customer",
        orders.getColumns().get("customer_id")));
```

インデックスと一意制約は別のモデルオブジェクトです。
リレーショナルな一意性のルールには一意制約を、アクセス経路やDB固有のインデックス動作にはインデックスを使用します。
Dialectが関連するDDLで実装する場合もありますが、意図したオブジェクト型を保つことでメタデータ比較を改善できます。

## 異なるルートからテーブルを検索する {#find-tables-from-different-roots}

ルートの型が分かっている場合は、直接所有するコレクションを使用します。

```java
Table table = schema.getTables().get("orders");
Schema publicSchema = catalog.getSchemas().get("public");
```

`Schema.getTable(name)`は、テーブル、マテリアライズドビュー、ビューの順に調べます。
物理テーブルを明確に必要とする呼び出し元では`getTables()`を使用してください。

複数のXMLルート型を受け付けるコードでは、テーブルのリストに正規化します。

```java
import com.sqlapp.data.schemas.DbCommonObject;
import com.sqlapp.data.schemas.SchemaUtils;

DbCommonObject<?> root = SchemaUtils.readXml("schema.xml");
for (Table table : SchemaUtils.toTables(root)) {
    System.out.println(table.getName());
}
```

`SchemaUtils.toTables`は`Catalog`、`SchemaCollection`、`Schema`、`TableCollection`、`Table`を扱います。
他のルート型からは空のリストを返します。

## XMLの往復変換 {#xml-round-trips}

すべての`DbCommonObject`は、ファイル、ストリーム、Writerに自身を書き込めます。

```java
import java.io.File;

File file = new File("schema.xml");
catalog.writeXml(file);

Catalog loaded = SchemaUtils.readXml(file);
```

リーダーはXMLのルートオブジェクト型を検出します。ファイルの契約が分かっていれば期待する型に代入し、
複数のルートを受け付けるツールでは`DbCommonObject<?>`として読み込み、型を確認してください。

XMLは多くのGradleタスクが使う交換形式です。新たにDBへ接続せずドキュメントやSQL生成を再現する必要がある場合は、
確認済みのXMLスナップショットを保持してください。[Schema XML・SQL・HTMLタスク](../gradle-plugin/schema-sql-and-html.md)も参照してください。

## DialectとSQL生成 {#dialects-and-sql-generation}

モデルはDBオブジェクトを表し、`Dialect`は製品・バージョンごとの動作を提供します。
移行先のJDBC接続からDialectを解決し、その`SqlFactoryRegistry`でSQLを生成します。

```java
Dialect dialect = DialectResolver.getInstance().getDialect(connection);
List<SqlOperation> operations = dialect.createSqlFactoryRegistry()
        .createSql(orders, SqlType.CREATE);
```

SQL生成は複数の操作を返すことがあり、それらを実行はしません。実行前にすべての操作を確認してください。
必要なimportと接続所有権のルールは[Java API入門](../getting-started/java-api.md#generate-database-specific-sql)にあります。

## 変更と並行処理 {#mutation-and-concurrency}

Schemaオブジェクトとそのコレクションは可変です。制御されたひとつのワークフロー内でモデルを構築・変換してください。
同じモデルを複数の書き込み元から同時に変更しないでください。2つの操作で独立した変更が必要な場合は、別々のモデルを作成するか、変更前に対象のオブジェクトを複製します。

既存テーブルを変更するときは、変更する列へのすべての参照を考慮します。対象には主キー・一意制約、外部キー、インデックス、パーティション、DB固有のプロパティが含まれます。
名前だけを個別に変更するよりも、関連オブジェクトを一緒に更新するコマンドやモデル変換APIを優先してください。

## 関連ドキュメント {#related-documentation}

- [Java API入門](../getting-started/java-api.md)
- [Schema Viewpoints](viewpoints.md)
- [GradleのSchema XML・SQL・HTMLワークフロー](../gradle-plugin/schema-sql-and-html.md)
- [アーキテクチャ](../development/architecture.md)
- [Compatibility Matrix](../compatibility.md)
