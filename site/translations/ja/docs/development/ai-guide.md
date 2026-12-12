# AI向けの読む順番と実装対応表 {#ai-reading-guide-and-implementation-map}

[ドキュメント一覧](../README.md) · [開発の一覧](README.md)

利用コードの生成、動作調査、リポジトリの変更に必要な情報を絞るための案内です。
対応表は調査の起点であり、APIの完全な一覧や、記載したテストの合格を示すものではありません。

## 読む順番 {#reading-order}

1. リポジトリを変更する場合は、ルートの[AGENTS.md](https://github.com/satotatsu/sqlapp/blob/main/AGENTS.md)と
   対象モジュールに最も近い指示を先に読み、続けて合意済みの決定と1.0までの互換性方針を
   [設計方針](design-principles.md)で確認します。ライブラリを利用する場合は
   [用途](../getting-started/use-cases.md)から始め、[ドキュメント一覧](../README.md)で
   Java、コマンド、Gradleの経路を選びます。
2. 下の対応表から機能ガイドを読みます。低水準のプランナー、ストア、DB固有フックを
   選ぶ前に、高水準の入口を確認します。
3. 変更時は[アーキテクチャ](architecture.md)を確認し、対応する実装と代表テストを
   一緒に読みます。共通APIを変える前に呼び出し元と類似実装を探します。
   コマンドの変更ではGradleタスクへの公開も確認します。
4. [ビルドとテスト](build-and-test.md)を読み、最小限の関連チェックから実行します。
   共通動作の変更ではモジュール、依存先へ検証を広げます。
   外部DBへのアクセスには明示的な許可が必要です。
5. 実行したチェック、失敗、未実行のチェック、DBアクセスを区別して報告します。
   文書の変更では[サイトの保守手順](../../site/README.md)も読みます。

## 情報が食い違う場合 {#resolving-conflicting-information}

リポジトリのビルド前提は、チェックインされた
[Java共通設定](../../build-logic/src/main/groovy/com.sqlapp.java-base-conventions.gradle)と
[ルートのWrapper](../../gradle/wrapper/gradle-wrapper.properties)で確認します。
現在はJava 25とGradle 9.9.3です。
[独立したサンプルのWrapper](../../examples/gradle/gradle/wrapper/gradle-wrapper.properties)は
現在Gradle 9.8.1を選択します。古い説明を解消するために依存関係やWrapperを変更しないでください。

英語ガイドが正本で、日本語ページはその翻訳です。現在のリポジトリの動作を公開済み成果物へ
当てはめる前に対象リリースを確認します。説明とコードが食い違う場合は、実装、呼び出し元、
テストを調べ、不一致を明示して動作を検証します。黙って一方を選ばないでください。

設計案やロードマップだけではAPIの利用可否は判断できません。提案された名前を使う前に
実装状況と追記を確認します。日付付きの検証記録は、その実行環境と範囲の証拠です。
過去のJava 21という記述は現在の前提ではありません。
[互換性表](../compatibility.md)は実装、設定済みテスト、記録された実機検証を区別します。

## 現在の案内ではないファイル {#files-that-are-not-current-guidance}

- 転送用のスタブ: `docs/`にある、本文が「This guide has moved to」で始まるページは、
  古いGitHubのリンクを切らないためだけに残しています。リンク先のガイドを読んでください。
  ルートの`.ignore`ファイルで、日本語版も含めてripgrepを使う検索の対象から外しています。
- `memo.txt`: メンテナーの日付付きの作業メモ(備忘録)です。ガイドより新しい内容も、
  すでに置き換えられた内容も含みます。手がかりとして使い、コード・テスト・ガイドで
  確認してください。仕様として扱わないでください。
- [移行TODO](TODO.md): 「Updated」の日付が付いた未完了項目の一覧です。完了していても
  チェックが付いていない項目があり得るので、着手する前にコードで状況を確認してください。
- `*-history.md`: 長いページから移した、日付付きの実装・検証の記録です。各項目は記録した
  時点の状態です。元のページから読み始め、特定の変更の経緯を調べるときだけ履歴を読んでください。
- ルートの`.tmp-*`ファイルは古い一時的なコピーです。情報源として使わないでください。

## 主要機能の実装・テスト対応表 {#feature-implementation-and-test-map}

代表的な実装とテストへのリンクです。実行前にテストの準備処理を確認してください。
ファイルの存在は全ケースの網羅や現在の実行成功を意味しません。
DB固有DDLやメタデータの変更では、対象Dialectのresolver、バージョン別reader・factory、
境界テストが必要です。PostgreSQLの行は一例であり、全DBの共通実装ではありません。

| 機能ガイド | 実装・入口 | 代表テスト | モジュール |
|---|---|---|---|
| [SchemaモデルとXML](../schema/model.md) | [Schema.java](../../sqlapp-core/src/main/java/com/sqlapp/data/schemas/Schema.java) | [SchemaTest.java](../../sqlapp-core/src/test/java/com/sqlapp/data/schemas/SchemaTest.java) | `sqlapp-core` |
| [Viewpointの名前解決](../schema/viewpoints.md) | [SchemaViewpointResolver.java](../../sqlapp-core/src/main/java/com/sqlapp/data/schemas/viewpoint/SchemaViewpointResolver.java) | [SchemaViewpointResolverTest.java](../../sqlapp-core/src/test/java/com/sqlapp/data/schemas/viewpoint/SchemaViewpointResolverTest.java) | `sqlapp-core` |
| [Dialectの選択](../schema/jdbc-metadata.md) | [DialectResolver.java](../../sqlapp-core/src/main/java/com/sqlapp/data/db/dialect/DialectResolver.java) | [DialectResolverTest.java](../../sqlapp-core/src/test/java/com/sqlapp/data/db/dialect/DialectResolverTest.java) | `sqlapp-core` |
| [DB固有DDL（PostgreSQLの例）](../schema/README.md) | [PostgresCreateTableFactory.java](../../sqlapp-core-postgres/src/main/java/com/sqlapp/data/db/dialect/postgres/sql/PostgresCreateTableFactory.java) | [PostgresCreateTableSqlFactoryTest.java](../../sqlapp-core-postgres/src/test/java/com/sqlapp/data/db/dialect/postgres/sql/PostgresCreateTableSqlFactoryTest.java) | `sqlapp-core-postgres` |
| [メタデータのエクスポート](../schema/jdbc-metadata.md) | [ExportSchemaXmlCommand.java](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/ExportSchemaXmlCommand.java) | [ExportXmlCommandTest.java](../../sqlapp-command/src/test/java/com/sqlapp/data/db/command/ExportXmlCommandTest.java) | `sqlapp-command` |
| [HTMLドキュメント](../schema/html-documentation.md) | [GenerateHtmlDocsCommand.java](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/html/GenerateHtmlDocsCommand.java) | [GenerateHtmlDocsCommandTest.java](../../sqlapp-command/src/test/java/com/sqlapp/data/db/command/html/GenerateHtmlDocsCommandTest.java) | `sqlapp-command` |
| [ER図の描画](../../sqlapp-elk-svg/README.md) | [TableSvgCreator.java](../../sqlapp-elk-svg/src/main/java/com/sqlapp/elk/TableSvgCreator.java) | [TableSvgRenderingTest.java](../../sqlapp-elk-svg/src/test/java/com/sqlapp/elk/TableSvgRenderingTest.java) | `sqlapp-elk-svg` |
| [値の変換](../data/converters.md) | [Converters.java](../../sqlapp-core/src/main/java/com/sqlapp/data/converter/Converters.java) | [ConvertersTest.java](../../sqlapp-core/src/test/java/com/sqlapp/data/converter/ConvertersTest.java) | `sqlapp-core` |
| [汎用バッチINSERT](../data/bulk-insert.md) | [JdbcBatchBulkInsertExecutor.java](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/bulk/JdbcBatchBulkInsertExecutor.java) | [JdbcBatchBulkInsertExecutorTest.java](../../sqlapp-core/src/test/java/com/sqlapp/jdbc/bulk/JdbcBatchBulkInsertExecutorTest.java) | `sqlapp-core` |
| [移行の高水準API](../migration/verification-and-recovery.md) | [BulkMigration.java](../../sqlapp-command/src/main/java/com/sqlapp/data/db/command/migration/bulk/BulkMigration.java) | [BulkMigrationTest.java](../../sqlapp-command/src/test/java/com/sqlapp/data/db/command/migration/bulk/BulkMigrationTest.java) | `sqlapp-command` |
| [複数テーブルのジョブ実行](../migration/jobs.md) | [BulkMigrationJobExecutor.java](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/bulk/BulkMigrationJobExecutor.java) | [BulkMigrationJobExecutorTest.java](../../sqlapp-core/src/test/java/com/sqlapp/jdbc/bulk/BulkMigrationJobExecutorTest.java) | `sqlapp-core` |
| [SELECTモデルの計画](../gradle-plugin/migration-models.md) | [MigrationModelPlan.java](../../sqlapp-core/src/main/java/com/sqlapp/data/schemas/migration/MigrationModelPlan.java) | [MigrationModelPlanTest.java](../../sqlapp-core/src/test/java/com/sqlapp/data/schemas/migration/MigrationModelPlanTest.java) | `sqlapp-core` |
| [階層JDBCデータ処理](../data/jdbc-tree-data-session.md) | [JdbcTreeDataSession.java](../../sqlapp-core/src/main/java/com/sqlapp/jdbc/sql/JdbcTreeDataSession.java) | [JdbcTreeDataSessionRestartTest.java](../../sqlapp-core/src/test/java/com/sqlapp/jdbc/sql/JdbcTreeDataSessionRestartTest.java) | `sqlapp-core` |
| [Gradleタスクの登録](../gradle-plugin/task-reference.md) | [DbPlugin.java](../../sqlapp-gradle-plugin/src/main/java/com/sqlapp/gradle/plugins/DbPlugin.java) | [DbPluginTest.groovy](../../sqlapp-gradle-plugin/src/test/groovy/com/sqlapp/gradle/plugins/DbPluginTest.groovy) | `sqlapp-gradle-plugin` |

## 対応表の保守 {#keeping-the-map-current}

入口の移動や動作変更では、ガイド、実装リンク、代表テストを一緒に更新します。
全クラスを列挙せず、新しい主要ワークフローを行として追加します。
設計案と過去の証拠は明確に区別します。
[文書チェック](build-and-test.md#documentation-checks)を実行し、
日本語訳をレビューしてからソースハッシュを更新します。
