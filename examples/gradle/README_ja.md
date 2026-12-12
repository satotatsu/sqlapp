# sqlapp Gradle サンプル

Java 25 と Gradle 9.8.1 を使う独立したビルドです。本体のサブプロジェクトには
含まれず、このディレクトリだけコピーして利用できます。
`build.gradle.kts` と `settings.gradle.kts` でKotlin DSLを使用します。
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

スキーマ変更のリスク診断は `diagnoseDdlRisk` で試せます。DBに接続せず、架空の
`src/main/ddl-risk/before.xml` と `after.xml` を比較し、
`build/reports/ddl-risk/` に JSON と Markdown のレポートを出力します。
`policy.yaml` では意図した2件の削除を理由付きで許可しているため、残りの警告では
ビルドは失敗しません。このタスクは sqlapp 0.94.0 以降で使えます。それより古い
`sqlappVersion` では設定ブロックは何もしません。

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

## コード整形

このディレクトリから次を実行します。

```shell
./gradlew spotlessApply
./gradlew spotlessCheck
```

Spotless 8.12.0とktfmt 0.64を固定し、Kotlin言語スタイル・UTF-8・LF改行で整形します。
対象は `build.gradle.kts` と `settings.gradle.kts` のみです。Java、Groovy、生成物、
本体のビルドは対象に含みません。`check` と `build` は整形チェックも実行し、
CIでは `spotlessCheck` を明示的に実行します。チェックは差分を報告し、
`spotlessApply` で修正できます。初回実行時は整形ツールの依存を取得します。

詳細は [英語README](README.md) と
[タスクガイド](../../docs/gradle-plugin/README.md) を参照してください。

新しいTableOptionsメソッドを含むプラグインとcoreを組み合わせる場合、既存の
`importData` ブロックのテーブルオプションは次のようにも書けます。以前の公開版では
このサンプルと同様に既存setterを使用してください。

```kotlin
tableOptions {
    commitPerTable(true)
    dmlBatchSize(500)
    optimisticLockColumn { column -> column.name == "lock_version" || column.name == "version_no" }
}
```
