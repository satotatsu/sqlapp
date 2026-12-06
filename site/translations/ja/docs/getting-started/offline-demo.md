# DBなしでデータベースドキュメントを試す {#try-database-documentation-without-a-database}

[ドキュメント一覧](../README.md) · [はじめに](README.md)

このリポジトリのデモは、小さな架空の顧客・注文モデルから閲覧可能なHTMLリファレンスを生成します。
認証情報、稼働中のDB、行データを必要とせず、共通モデル、テーブルDDL、リレーション図を確認できます。

## デモを実行する {#run-the-demo}

Java 21とリポジトリのGradle Wrapperを使用し、リポジトリのルートから実行します。

```shell
./gradlew --init-script docs/examples/offline-html/demo.init.gradle demoDatabaseDocumentation
```

Windows PowerShellの場合：

```powershell
.\gradlew.bat --init-script docs/examples/offline-html/demo.init.gradle demoDatabaseDocumentation
```

初回のビルドではGradleとJavaライブラリの依存関係をダウンロードする場合があります。
キャッシュ済みの場合は`--offline`を付けると依存関係のダウンロードを防げます。どちらの場合もDBサーバーやJDBC接続は使用しません。

任意で適用するinitスクリプトは、その実行に限ってコンパイル・実行タスクを登録します。通常のビルドにタスクや依存関係を追加しません。
チェックアウトしたcommand、レンダラー、HSQL Dialectのモジュールを使用します。
DialectはモデルからテーブルDDLを生成するために使い、HSQL DBを開くことはありません。

## 結果を確認する {#inspect-the-result}

ブラウザで`build/docs/offline-demo/index.html`を開き、次の操作を試します。

1. テーブル一覧から`CUSTOMER`と`CUSTOMER_ORDER`を確認します。
2. 詳細ページで列、主キー、生成したDDLを確認します。
3. `relationships.html`で顧客・注文の外部キーを確認します。
4. SVG内のテーブル見出しから詳細ページへ移動します。
5. 図のページからMermaidソースをダウンロードし、別のツールでも再利用します。

出力は静的サイトです。ページと図が相対リンクを使用するため、共有するときはディレクトリ構成を保ってください。

## 出力の元になるもの {#see-what-drives-the-output}

- [catalog.xml](../examples/offline-html/catalog.xml)：2テーブル、5列、2主キー、1外部キーからなる架空のSchemaモデルです。
- [GenerateDemo.java](../examples/offline-html/GenerateDemo.java)：XMLと出力先を渡して既存の`GenerateHtmlDocsCommand`を実行します。
- [demo.init.gradle](../examples/offline-html/demo.init.gradle)：リポジトリのランタイムクラスパスを設定し、本番ソースセットとは別にサンプルをコンパイルしてJava 21で起動します。

モデルを試すには、サンプルXMLの列名や長さを変更し、タスクを再実行してください。テーブルページとDDLは同じ入力から生成されます。
キーの参照を含め、サンプル内の整合性を保ってください。

## スキーマ変更を確認する {#review-a-schema-change}

2つ目のデモは同じ顧客・注文モデルを使い、`CUSTOMER`にNULLを許す`EMAIL VARCHAR(254)`列を1つ追加します。
両スナップショットとも架空のもので、行データを含みません。

リポジトリのルートから実行します。

```shell
./gradlew --init-script docs/examples/offline-html/demo.init.gradle demoSchemaChangeReview
```

Windows PowerShellの場合：

```powershell
.\gradlew.bat --init-script docs/examples/offline-html/demo.init.gradle demoSchemaChangeReview
```

最初のデモと同様、依存関係がキャッシュ済みの場合は`--offline`を使用します。次の確認用成果物が生成されます。

| 成果物 | 確認する内容 |
|---|---|
| `build/docs/offline-change/before/index.html` | 元の顧客・注文モデル |
| `build/docs/offline-change/after/index.html` | `CUSTOMER.EMAIL`を追加したモデル |
| `build/docs/offline-change/change.sql` | 追加に対応するHSQL Dialectの差分SQL |

両サイトの`CUSTOMER`詳細ページを開き、列一覧とDDLを比較します。
続いて`change.sql`を確認します。顧客・注文テーブルを削除せず、NULLを許すメールアドレス列を追加するSQLが生成されます。
既存の主キーと顧客・注文の外部キーは両方のモデルに残ります。

入力は[変更前のスナップショット](../examples/offline-html/catalog.xml)と[変更後のスナップショット](../examples/offline-html/catalog-after.xml)です。
[GenerateSchemaChangeDemo.java](../examples/offline-html/GenerateSchemaChangeDemo.java)は、`SchemaUtils`で両方を読み込み、
`GenerateDiffSqlCommand`でSQL操作を生成して、最初のデモと同じドキュメントAPIで両方のHTMLサイトを生成します。
DB接続は作成せず、SQLを適用することもありません。

SQLはスナップショットに記載したHSQL Dialect向けです。他製品にもそのまま使える移行スクリプトではありません。
生成しただけでは、バージョン管理された移行の追加、アップグレードの実行、既存データが新しい制約を満たすことの証明、ロールバック保証の確立は行われません。
実際のデプロイに応用するときは、[SQL生成ガイド](../gradle-plugin/schema-sql-and-html.md#generate-change-sql)と[バージョン管理された移行ガイド](../gradle-plugin/versioned-migrations.md)を参照してください。

## 自分のDBで続ける {#continue-with-your-own-database}

[Gradle入門](../gradle-plugin/getting-started.md)に従って自分のDBから出力したメタデータで、架空のスナップショットを置き換えます。
構造だけのドキュメントが必要な場合は`dumpRows = false`を使用してください。

このサンプルはドキュメント生成を示すものです。DB固有のメタデータ取得範囲やSQL動作には、対応するDialectが必要です。
このサンプルの実行だけで利用するサーバーとの互換性が確立するわけではありません。
[Compatibility Matrix](../compatibility.md)と[HTMLドキュメントガイド](../schema/html-documentation.md)を参照してください。
