# sqlapp Gradle サンプル

Java 25 と Gradle 9.8.1 を使う独立したビルドです。本体のサブプロジェクトには
含まれず、このディレクトリだけコピーして利用できます。
旧 `sqlapp-gradle-example` から必要な入力ファイルを取り込みました。
ローカル設定・DB・生成物・エクスポート済みデータは含みません。

まず `.\gradlew.bat tasks --all` でタスクを確認してください。
公開プラグインとDialectは `gradle.properties` の `sqlappVersion` に統一しています。

DBタスクはこのディレクトリから実行してください。接続設定例のJDBC URLは
プロセスの作業ディレクトリからの相対パスなので、別の場所から `-p` を指定して
実行するとローカルDBの配置先が変わります。

同梱の架空の受注管理SQLを試すには、接続設定例
`src/main/config/dataSource.properties.example` を
`src/main/config/local/dataSource.properties` にコピーし、
`.\gradlew.bat mkdirTest migration` を実行します。ローカルHSQLDBが作成されます。
次に `exportSchemaXml` で出力したXMLを確認し、
`schemas/baseline/catalog.xml` にコピーしてから `generateHtmlDocs` を実行します。

`migrationDown` はテーブルを削除し、`mvSchemaXml` はベースラインを置換します。
入力を確認して必要なタスクだけ実行してください。変換タスクは元ファイルを保持します。

ローカル開発版を試す場合は、プラグイン・マーカー・依存ライブラリをMavenローカルへ
公開した後、`-PuseLocalSqlapp=true -PsqlappVersion=0.90.0` を指定します。
バージョンは実際に公開したものに合わせてください。

`copyLib` は依存ライブラリを `libs/` に同期し、古いファイルを除去します。
`deploy` はそのタスクを実行し、`cleanLib` はディレクトリを明示的に削除します。
`generateData` は同梱Java拡張をコンパイルして読み込みます。データ変換の
TOML出力は非対応です。

`generateData` が読む設定は既定で `xlsx` のみです。変換タスクは元ファイルを
保持します。変換後のYAMLを使うには `-PgeneratorFormat=yaml` を指定します。
指定可能な値は `xlsx`、`yaml`、`json`、`toml`（データ出力ではなく生成設定）です。
同じ設定が複数形式で存在しても、選択した形式だけを実行します。不正な形式や
対象ファイルがない場合は、DBに接続する前にエラーになります。

DBに接続せずに確認するには、次を実行してください。

```shell
./gradlew --init-script gradle/verify-example.init.gradle copyLib deploy verifyExample
```

詳細は [英語README](README.md) と
[タスクガイド](../../docs/gradle-plugin/README.md) を参照してください。
