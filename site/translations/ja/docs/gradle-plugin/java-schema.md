# JavaによるSchema宣言 {#java-schema-declarations}

[Gradle Plugin](README.md) · [タスクリファレンス](task-reference.md) · [sqlapp-jdbc](../data/sqlapp-jdbc.md)

状態：試験的。`generateJavaSchema` は、アノテーションを付けたJavaクラスから、Schema XMLと、
現在のスキーマをその状態に変えるSQLを作ります。データベースには接続せず、何も実行しません。
出力を確認してから、SQLを[バージョン付きマイグレーション](versioned-migrations.md)として適用してください。

## テーブルを宣言する {#declare-the-tables}

[`sqlapp-jdbc`](../data/sqlapp-jdbc.md#writing-objects)が読み書きするクラスをそのまま使い、命名規則も同じです。
DDLの詳細は、アノテーションの任意の要素で指定します。

```java
@DbTable(value = "EMP", remarks = "Employees")
@DbUnique(name = "UK_EMP_CODE", properties = "code")
@DbForeignKey(name = "FK_EMP_DEPT", properties = "deptId", references = Department.class)
public class Employee {
    @DbId
    @DbGenerated(identity = true)
    private Long id;
    @DbColumn(length = 10, nullable = DbNullability.NOT_NULL)
    private String code;
    @DbColumn(length = 10, scale = 2)
    private BigDecimal salary;
    @DbColumn(scale = 6)
    private LocalDateTime hiredAt;
    private Integer deptId;
}
```

導けない情報は推測せず、エラーにします。新しい `String` の列には `length`、`BigDecimal` の列には `length` と `scale` が
必要です。時刻と日時の列には、小数秒の桁数を示す `scale` が必要です。既定の桁数がデータベースによって異なるためです。
問題はまとめて報告します。索引には `@DbIndex`、`jsonb` などのデータベース固有の型には `typeName` を使います。

## タスクを実行する {#run-the-task}

```groovy
plugins {
    id 'java'
    id 'com.sqlapp.db' version '<sqlapp-version>'
}

dependencies {
    implementation 'com.sqlapp:sqlapp-jdbc:<sqlapp-version>'
}

generateJavaSchema {
    classNames = ['com.example.Department', 'com.example.Employee']
    baselineFile = file('schema/current.xml')
    managedScopeFile = file('schema/managed-scope.yaml')
}
```

ベースラインは `exportSchemaXml` で出力します。ベースラインがない場合は新しいデータベースの宣言とみなすので、
製品を指定してください。

```groovy
generateJavaSchema {
    classNames = ['com.example.Department', 'com.example.Employee']
    databaseProduct = 'PostgreSQL'
    databaseVersion = '17'
    defaultSchema = 'public'
}
```

| `build/java-schema` の出力 | 内容 |
|---|---|
| `candidate-schema.xml` | 目標のスキーマ。`generateHtmlDocs`、`diagnoseDdlRisk` など、Schema XMLを使うタスクにそのまま渡せます |
| `schema-changes.sql` | ベースラインから目標へのSQL。差分がなければ空です |
| `managed-scope.yaml` | Javaが管理するオブジェクト。確認後にコミットし、次回の実行に渡します |
| `java-schema-report.json` | フィンガープリント、解決したテーブル名と列名、注意事項 |

同じ入力からは、バイト単位で同じ出力ができます。入力ファイルを上書きすることはありません。

## 変わるものと変わらないもの {#what-changes-and-what-does-not}

- ベースラインにあってJavaが宣言していないテーブル、列、その他のオブジェクトは残します。
- Javaで指定していない項目は、ベースラインの値のままです。Javaの型から別の定義が考えられる箇所は、レポートに書きます。
- プロパティやクラスを消しても、何も削除しません。削除は `dropsFile` で指定します。`completeScope = true` にすると、
  前回の `managedScopeFile` にあって宣言されなくなったオブジェクトをすべて削除します。
- 名前の変更は推測しません。`columnRenamesFile` で指定します。`generateDiffSql` と同じ
  [列のリネーム宣言](column-renames.md)を使います。

```yaml
formatVersion: 1
drops:
  - kind: COLUMN      # TABLE, COLUMN, CONSTRAINT or INDEX
    schema: public    # optional when the table name is unique
    table: emp
    name: status      # not for TABLE
```

## Javaで書けないものを補う {#add-what-java-cannot-state}

`supplementFiles` には、チェック制約、パーティション、シーケンス、ビュー、列の追加情報などを書いたSchema XMLを指定します。
同じ項目の値がJavaと食い違う場合はエラーです。

## 任意の設定 {#optional-settings}

| プロパティ | 意味 |
|---|---|
| `defaultSchema` | スキーマを指定していないテーブルのスキーマ。ベースラインのスキーマが1つなら不要です。ベースラインがない場合、このスキーマは既存とみなし、ほかのスキーマは作成します |
| `nameCase` | 命名規則から作る新しい名前の大文字・小文字。`LOWER`（既定）または `UPPER` |
| `databaseProduct`, `databaseVersion` | ベースラインに製品の情報がない場合の対象データベース |
| `runtimeClasspath` | クラスの読み込み元。`main` ソースセットの出力を含みます |
| `outputDirectory` | 既定は `build/java-schema` |

## Java API {#java-api}

`sqlapp-command` の `GenerateJavaSchemaCommand` は、Gradleなしで同じ処理を行います。
`sqlapp-jdbc` の `SchemaDeclaration` は、Schemaモデルへの変換だけを行います。

```java
SchemaDeclarationResult result = SchemaDeclaration.builder()
    .declare(Department.class, Employee.class)
    .build()
    .compile(baseline, previousScope);
```
