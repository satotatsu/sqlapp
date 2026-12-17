# sqlapp のアップグレード {#upgrading-sqlapp}

すべての sqlapp モジュールを 1 つのテスト済みユニットとしてアップグレードします。 Schema モデル、メタデータリーダー、Dialect、コマンド レイヤー、または Gradle タスクの変更は、アプリケーション ソースがコンパイル可能な場合でも、生成された XML および SQL に影響を与える可能性があります。

このガイドでは、消費者側の検証について説明します。稼働中の運用データベースは必要なく、データベース ベンダーのアップグレード ガイダンスに代わるものでもありません。


## TOMLのルート値 {#toml-root-values}

Jackson 3.3 は、TOML出力時のルート配列を、無効なTOMLとして出力する代わりに拒否します。
`TomlConverter.toJsonString` を呼び出す場合は、`Map.of("items", rows)` のように、
リストを名前付きキーの下に配置してください。コマンドの行エクスポート形式は既に
オブジェクトをルートに使うため、設定変更は不要です。

## Apache POI 6 {#apache-poi-6}

`sqlapp-core` と `sqlapp-command` が公開する Apache POI を 5.5.1 から 6.0.1 へ更新しました。
POI 6 は非推奨 API を削除し、Java 17 以降を必要とします。sqlapp は既に Java 25 を必要としています。
sqlapp が公開する POI の型を使う連携コードは再コンパイルし、削除された POI API の呼び出しを修正してください。
sqlapp の Excel 数式読み取りは、セルのキャッシュ値に依存せず、引き続き数式を評価します。
sqlapp の設定や Schema XML の変更はありません。

## オフラインHTMLのアセット {#offline-html-assets}

生成HTMLは、表の操作に標準JavaScriptを使い、構文強調ライブラリを同梱します。Javaの `RenderOptions` とGradleの `RenderOptionExtension` の設定から `cdnScheme` と `withJquery` を削除してください。これらのプロパティとアクセサーは削除されました。代わりの設定は不要です。`HighlightMethod.getJs()`、`getCss()`、`getCommonPath()` はCDNのURLではなくローカルの `assets/` パスを返します。独自テンプレートではページからの相対パスを使ってください（詳細ページは `../`）。公開・コピーの際は、生成された `assets/` ディレクトリと、その中の `NOTICE.txt`、両方の `LICENSE`、`SOURCES.sha256` を保持してください。

## Transformの置換方式の既定値 {#transform-replacement-defaults}

`MigrationModelExecutionSettings.DEFAULT`、モデルのコマンド、Gradleタスクの既定値を、
明示的な`TRUNCATE`から`Replacement.AUTO`へ変更しました。PostgreSQL、Aurora PostgreSQL、
AlloyDBではAUTOをTRUNCATEへ、YugabyteDBとCockroachDBではDELETEへ解決します。
実行結果には解決後の方式を記録します。後者の2製品では明示的なTRUNCATEを拒否します。
モデルYAMLの変更は不要です。`Replacement`の網羅的なswitch、既定値を検査するテスト、
設定を直接参照する独自Executorは更新してください。`isDefault()`は、AUTOかつ
ロック待機時間が既定の場合を表し、明示的な置換方式は上書き設定として扱います。

## Transformの公開結果 {#transform-publication-outcomes}

MySQLとMariaDBのTransform公開例外は、
`com.sqlapp.jdbc.bulk.MigrationModelPublicationException.Outcome`を共有するようになりました。
MySQL固有の例外クラスと`outcome()`／`target()`の意味は維持しますが、enumのバイナリ名と
`outcome()`の戻り値型は`MySqlModelPublicationException.Outcome`から共通型へ移動しました。
明示的なimportを共通enumへ変更し、更新したsqlappモジュールと一緒に再コンパイルしてください。
既存のモデルYAMLとMySQLの所有権／lineageマーカーは変更しません。MariaDBは専用の所有権名前空間を使います。

## Schema の差分 {#schema-diff}

スキーマ差分は列の rename を推測しなくなりました。列が1つ消えて同じ位置に別の列が
現れた場合、差分は DROP と ADD として報告し、`generateDiffSql` も `RENAME COLUMN`
ではなく DROP と ADD を生成します。以前は推測を誤ると、意味の違う列に古い値が残って
いました。いまは DROP が見えるようになり、`diagnoseDdlRisk` は `DDL002` として
報告します。多くの DB はテーブルの途中に列を追加できないため、位置は rename の
根拠として弱いものでした。

以前の動作を維持するには、equals handler の rename 検出を `INFER` にします。

```groovy
generateDiffSql {
    equalsHandler {
        setColumnRenameDetection(com.sqlapp.data.schemas.ColumnRenameDetection.INFER)
    }
}
```

Java では `new DefaultSchemaEqualsHandler().setColumnRenameDetection(ColumnRenameDetection.INFER)` を使います。
`NONE` では、Firebird と H2 の ALTER の factory は、削除された列と追加された列の
両方を含むテーブルの差分を拒否しなくなりました。`INFER` では、以前のあいまいさの
検査がそのまま適用されます。

推測せずに列の名前を変えるには、rename を YAML ファイルで宣言し、
`generateDiffSql`、`diffSchemaXml`、`diagnoseDdlRisk` で `columnRenameDetection` を
`EXPLICIT` にして `columnRenamesFile` を指定します。宣言した組だけが rename に
なります。[列の rename の宣言](gradle-plugin/column-renames.md)を参照してください。

差分は、DECIMAL や NUMERIC のように scale を持つ型の scale も比較するように
なりました。以前は scale だけの変更が無視されていましたが、いまは差分として
SQL を生成します。

## SQL世代 {#sql-generation}

汎用 JDBC 列リーダーは、式を保存できない場合に生成された列を拒否するようになりました。生成式または完全なテーブル DDL を読み取るベンダー メタデータリーダーを使用します。派生リーダーは、`createColumn` または `completeColumn` に `Column.formula` を設定できます。後者は検証前に実行され、Access メタデータがネイティブ ファイルから計算列式を提供できるようになります。メタデータを一括で強化するリーダーは、`validateGeneratedColumn` をオーバーライドして、強化後に検証できます。

標準の JDBC TIME および TIMESTAMP 宣言の場合、列およびルーチン引数の表示幅は小数秒の精度に変換されます。認識できない幅は、無効な精度を生成するのではなく、対処可能なエラーで失敗します。ベンダー固有の日時宣言は、引き続きメタデータリーダーの責任となります。

引用符で囲まれたユーザー タイプ名は、Schema XML および SQL の生成を通じて、引用符、大文字と小文字、および内部の空白を保持します。 SQL 行コメントは、CR、LF、および CRLF 行末を認識しますが、リテラル値は元の文字を保持します。

式または未解決のキー コンポーネントを含む一意のインデックスは、解決された列のみを使用するのではなく、行キーの選択から除外されます。明示的な `NOT_NULL_UNIQUE_INDEX` 選択は、使用可能なインデックスが存在しない場合に `MissingWhereClauseKeyException` をスローするようになり、無条件の UPDATE または DELETE を防ぎます。テーブル名の変更に伴う制約の削除では、名前が変更された所有者が使用されます。

条件ベースの `UPDATE_TABLE`、`UPDATE_FOR_APP`、および `DELETE_FOR_APP` の生成では、使用可能なキーのないテーブルもサポートされます。使用可能なキーは UPDATE 割り当てから除外されたままになります。通常のキー付き UPDATE および DELETE では、引き続き使用可能なキーが必要です。ルート行 DELETE の生成では、ルート行述語を含む複数の祖先レベルにわたって個別の親エイリアスが使用されるようになりました。

部分的な一意のインデックスは、共有 SQL ファクトリによって無条件の行キーとして使用されなくなりました。キー付き UPDATE、DELETE、MERGE、または INSERT SELECT NOT EXISTS ステートメントを生成するときに、主キーまたは完全なテーブルの一意のキーを指定します。 UPDATE 生成では、更新可能な非キー列が残っていない場合、空の SET 句を含む SQL を返すのではなく、`IllegalArgumentException` をスローするようになりました。テーブルの違いは、作成と削除の外部キーの依存関係の順序に従います。列の名前変更と定義の変更を組み合わせると、最初に列の名前が変更されます。パブリック メソッドのシグネチャと Schema XML 形式は変更されません。

## JDBC SQL テンプレートの実行 {#jdbc-sql-template-execution}

`JdbcBatchUpdateHandler` は、最初の行の SQL 構造を後の行に再利用するのではなく、既定の高速バッチ パスで動的テンプレートを拒否するようになりました。 SQL が `reEval()` を使用し続ける問題を修正しました。条件、ループ、可変長バインド リスト、SQL 置換/出力、インクルード、カスタム ノード、またはパラメーター演算子のオーバーライドを使用する場合は、`evaluateSqlPerRow` から `setEvaluateSqlPerRow(true)` を設定します。例とトランザクション境界については、[JDBC SQL テンプレート](data/jdbc-sql.md) を参照してください。バッチ サイズ 1 以下では、すでにすべての行が独立して評価されています。

ハンドラー コンストラクターで提供される生成キー コールバックは、通常のコンテキストベースの実行で実行されるようになりました。 SQL レジストリの単一文字列登録、キャッシュ ロード、インクルード拡張、条件分岐、混合 JDBC 結果、および INOUT バインディングの動作も修正されました。コレクション クローンには独立したバインド パラメーター コンテナーが含まれるようになりました。それらの値とストリーム参照は共有されたままになります。パブリック メソッドのシグネチャと Schema XML 形式は保持されます。

## 従来の Graphviz レンダラーの削除 {#legacy-graphviz-renderer-removal}

レガシー `sqlapp-graphviz` モジュールはこのソース ツリーから削除され、ビルドまたは公開されなくなります。 `com.sqlapp.graphviz` をインポートするアプリケーションは、レンダリング コードを `sqlapp-elk-svg` に移行する必要があります。 ELK API はドロップイン交換品ではありません。現在の HTML ドキュメントと ER ダイアグラム コマンドはすでに ELK を使用しており、レンダラー構成を変更する必要はありません。以前に公開された Graphviz 成果物は、この変更によって削除されません。

## 1。現在の入力を記録する {#1-record-the-current-inputs}

バージョンを変更する前に、次のことを記録してください。

- 現在の sqlapp プラグインとモジュールのバージョン。
- Java および Gradle または Maven バージョン。
- データベース製品と正確なサーバーのバージョン。
- JDBC ドライバーの座標と解決されたバージョン。
- 解決された sqlapp Dialectクラス。
- 関連するタスクまたはコマンドの構成。そして
- 現在のバージョンのレビュー済み Schema XML スナップショット。

資格情報と行データをレコードに含めないでください。メタデータのみのベースラインの場合は、`dumpRows = false` を使用してエクスポートします。 Schema スナップショットは、宣言された依存関係だけでなく、現在のメタデータリーダーが理解した内容をキャプチャします。

## 2。すべての sqlapp バージョンを揃える {#2-align-every-sqlapp-version}

Gradle プラグイン、コア、コマンド、レンダラー、テスト サポート、およびDialect成果物には 1 つのバージョンを使用します。

```groovy
plugins {
    id 'com.sqlapp.db' version '<sqlapp-version>'
}

def sqlappVersion = '<sqlapp-version>'

dependencies {
    implementation "com.sqlapp:sqlapp-core:${sqlappVersion}"
    runtimeOnly "com.sqlapp:sqlapp-core-postgres:${sqlappVersion}"
}
```

Gradle の `plugins` ブロックには、リテラルまたは設定で提供されるプラグイン バージョンが必要なので、依存関係プロパティと視覚的に一致するようにしてください。

```xml
<properties>
  <sqlapp.version>YOUR_SQLAPP_VERSION</sqlapp.version>
</properties>
```

すべての Maven sqlapp 依存関係に `${sqlapp.version}` を使用します。 sqlapp は現在 BOM を提供していないため、共有プロパティにより、古いDialectまたはコマンド JAR がランタイム クラスパスに残ることが防止されます。

## 3。 JDBC ドライバーの決定を明示的に保つ {#3-keep-the-jdbc-driver-decision-explicit}

Dialectの現在の推移的な依存関係に黙ってドライバーを選択させるのではなく、ドライバーを直接宣言します。同じ変更でドライバーをアップグレードするかどうかを決定します。

機密性の高いデータベースの場合は、個別に検証することを検討してください。

1. 新しい sqlapp と既存のドライバー。
2. 既存の sqlapp と新しいドライバー。そして
3. 最終的な結合バージョン。

[互換性マトリックス](compatibility.md) は、リポジトリ テストで使用されるバージョンを記録します。これは証拠であり、別の環境に対する自動的な保証ではありません。

## 4。依存関係の解決を検査する {#4-inspect-dependency-resolution}

Gradle:

```shell
./gradlew dependencies --configuration runtimeClasspath
./gradlew dependencyInsight --dependency sqlapp-core --configuration runtimeClasspath
```

Maven:

```shell
./mvnw dependency:tree "-Dincludes=com.sqlapp:*"
```

sqlapp バージョンが 1 つ選択されていること、および目的のDialectとドライバーが存在することを確認します。パッケージ化されたアプリケーションとコンパイル クラスパスを確認してください。Dialectは、サービス記述子を通じて実行時に検出されます。

## 5。データを変更せずに検証する {#5-verify-without-changing-data}

読み取り専用またはファイル専用の操作から始めます。

1. ビルド構成をコンパイルし、依存関係を解決します。
2. 使い捨てデータベースまたは認可された非実稼働データベースに接続します。
3. 解決されたDialectを確認します。
4. `dumpRows = false` を使用してメタデータをエクスポートします。そして
5. 実行せずに、保存したXMLからHTMLまたはSQLを生成します。

移行、SQL の実行、インポート、修復、または一括ロードのタスクから検証を開始しないでください。

## 6。 Schema XML を比較 {#6-compare-schema-xml}

同一のフィルターを使用して、古いバージョンと新しいバージョンの同じデータベースをエクスポートします。 `verification/old/Catalog.xml` と `verification/new/Catalog.xml` など、出力を別々にしておきます。

以下の変更を確認します。

- カタログ、スキーマ、テーブル、および列の ID。
- 型、長さ、精度、スケール、および NULL 可能性。
- 主制約、一意制約、外部キー制約、およびチェック制約。
- インデックス、シーケンス、デフォルト、生成された値。
- ビュー、ルーチン、Dialect固有のオブジェクト。そして
- オフラインのDialect選択に使用される製品メタデータ。

書式設定や順序付けにより、大きなテキストの差分が作成される可能性があります。スキーマ比較またはターゲット オブジェクト検査を使用して、セマンティックな変更をシリアル化順序から分離します。メタデータの改善により、表現が合法的に変更される可能性があります。新しいモデルが意図したオブジェクトを正しく文書化または再作成できることを確認します。

## 7。生成された SQL を確認する {#7-review-generated-sql}

新しい空のディレクトリに SQL を生成します。メインテーブル DDL の前後のステートメントを含め、すべての `SqlOperation` を比較します。

識別子の引用、型マッピング、デフォルト、生成された値、アイデンティティ/シーケンスの動作、制約、インデックス、ベンダー句、トランザクション操作、およびDialectにファクトリがないためにステートメントが存在しないことを確認します。

最初に結果を使い捨てデータベースにのみ適用し、次にそのメタデータを読み取って、目的のモデルと比較します。

## 8。データベース変更ワークフローの検証 {#8-verify-database-changing-workflows}

移行、インポート、同期、ローダー、および一括操作については、成功と強制失敗の両方をテストします。確認します:

- トランザクション境界と部分的なコミット。
- 動作を再試行して再開します。
- チェックポイント、リース、フィンガープリント、および承認の検証。
- ロールバックまたは復元動作。
- 意図的な再実行のべき等性。そして
- 成功後と失敗後のレポート。

互換性がテストで証明されることを目的としている場合を除き、古いチェックポイントや承認を新しいバージョンのテストにコピーしないでください。

## 9。レビュー済みのベースラインを意図的に更新する {#9-update-reviewed-baselines-deliberately}

コミットされた Schema XML、生成された SQL、または承認成果物は、セマンティックな変更が理解された後にのみ置き換えてください。レビューのために古い成果物をソース履歴に保存します。

新しいメタデータのエクスポートを運用移行に自動的にフィードしないでください。新しいメタデータ、レビュー済みの望ましい状態、生成された計画、および実行の承認を別の段階として保持します。

## ロールバック計画 {#rollback-plan}

以前に固定された座標、レビュー済みの XML および SQL、アプリケーション 成果物、移行レポート、データベースのバックアップ/復元手順を保持します。アプリケーションの依存関係をロールバックしても、DDL や移行されたデータは元に戻りません。データベースのロールバックは個別に設計および検証する必要があります。

## アップグレードのチェックリスト {#upgrade-checklist}

- [ ] Java およびビルドツールのバージョンは、新しいベースラインを満たしています。
- [ ] すべての sqlapp 成果物は 1 つのバージョンに解決されます。
- [ ] JDBC ドライバーのバージョンは明示的です。
- [ ] 予期されるDialectは、ターゲット サーバーのメタデータから解決されます。
- [ ] 新旧Schema XMLを比較してみました。
- [ ] 生成された SQL は使い捨てデータベースでレビューされました。
- [ ] 出力は別のディレクトリに書き込まれました。
- [ ] 成功、失敗、および再実行の動作がテストされました。
- [ ] 認証情報と実稼働行データが成果物に存在しません。
- [ ] アプリケーションとデータベースのロールバック手順の準備が完了しました。

サポートの詳細については、[公開された成果物](artifacts.md)、[互換性](compatibility.md)、および [ロギングと診断](logging-and-diagnostics.md) を参照してください。
