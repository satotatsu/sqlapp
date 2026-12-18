# sqlapp

**危険なスキーマ変更を適用前に見つけ、データを検証付きで移し、すべてをひとつのSchemaモデルで文書化する。**

sqlappはデータベースを一度だけ読み取って共通のSchemaモデルにし、そのモデルをドキュメントとER図、差分SQL、変更リスクの確認、データ移行、移行結果の検証のすべてに使います。
30のDialectに対応し、`com.sqlapp.db` Gradle Plugin、Javaライブラリ、[Swingの移行支援GUI](sqlapp-swing/README.md)から使えます。

[English](README.md) · [公式ドキュメント（日本語）](https://sqlapp.github.io/sqlapp/ja/) ·
[Live Demo](https://sqlapp.github.io/sqlapp/ja/demos.html) · [sqlappを選ぶ理由](docs/getting-started/why-sqlapp.md) · [対応DB・検証の根拠](docs/compatibility.md)

## sqlappを選ぶ理由

- **スキーマ変更の危険を適用前に見つける。** DDLリスク診断が、データが失われる変更や既存の行で失敗しうる変更を報告します。使い捨てのDBでのリハーサル、DBがSchema XMLと一致しているかのドリフト検知もでき、結果はSARIFでプルリクエストに表示できます。
- **データを移し、結果を証明する。** 関連するテーブルを依存順に転送し、行数と順序付きの行ハッシュで移行元と移行先を比較します。件数が同じでも値の変化を検出します。
- **レガシーなスキーマを段階的にモダナイズする。** **Schema Modernization with Staged Migration**：作業用DBにレガシーデータを取り込み、Transformのモデルで新しいスキーマを構築・テストしてから移行先へ公開します。
- **ひとつのモデルで多くの製品を扱う。** 主要なOSS・商用DB、クラウド・分散DBに加え、HiRDB、Dr.Sum、Db2 for i、Db2 for z/OS、Microsoft Accessのように対応ツールの少ない製品も扱えます。
- **ビルドの中で動く。** Schema XML、生成したSQL、レポートはファイルなので、プルリクエストで確認し、CIで再生成できます。

Flyway、Liquibase、SchemaSpy、dbt、ETLツールとの関係と、sqlappが向かない用途は[sqlappを選ぶ理由](docs/getting-started/why-sqlapp.md)にまとめています。

## できること

| 目的 | 得られるもの・ガイド |
|---|---|
| DB構造を理解・共有する | Schema XML、HTMLリファレンス、クリック可能なSVG ER図、DDL。[ガイド](docs/schema/html-documentation.md) |
| スキーマ変更を確認・管理する | 差分SQL、バージョン管理されたSQL移行。[ガイド](docs/gradle-plugin/versioned-migrations.md) |
| 変更を共有DBに出す前に確かめる | データ消失・失敗リスクの報告、実データの行数確認、使い捨てDBでのリハーサル、ドリフト検知、CI向けSARIF。[ガイド](docs/gradle-plugin/ddl-risk-diagnostics.md) |
| 関連するデータを移行する | 依存順の転送、明示設定による再開、行数・ハッシュ検証、修復計画。[ガイド](docs/migration/README.md) |
| レガシーなスキーマをモダナイズする | Schema Modernization with Staged Migration：作業用DBでTransformのモデルにより新しいスキーマを構築・テストしてから移行先へ公開。[ガイド](docs/gradle-plugin/migration-models.md#staged-migration) |
| データを加工・受け渡しする | Import/Export、形式変換、DuckDBのSQLモデルとテスト。[ガイド](docs/gradle-plugin/migration-models.md) |
| 日付パーティションを先回りして作る | YAMLのポリシー、読み取りだけの計画、不足パーティションの作成。[ガイド](docs/gradle-plugin/partition-maintenance.md) |
| テストデータを生成する | Excelルール、ルックアップ、JDBCバッチ挿入。[ガイド](docs/data/test-data-generation.md) |
| GradleでDB操作を自動化する | コマンドを実行するタスク。[タスクリファレンス](docs/gradle-plugin/task-reference.md) |

Dialectの実装と、特定バージョンでの実機検証は異なります。[Compatibility Matrix](docs/compatibility.md)で制約と検証状況を確認してください。

## 外部DBなしで試す

このリポジトリでJava 25とGradle Wrapperを使用します。

```shell
./gradlew --init-script docs/examples/offline-html/demo.init.gradle demoSqlapp
```

Windows PowerShellでは次のコマンドです。

```powershell
.\gradlew.bat --init-script docs/examples/offline-html/demo.init.gradle demoSqlapp
```

`build/docs/demo/index.html`を開くと、顧客・注文のHTML、ER図、変更前後のスキーマ、差分SQL、移行検証結果を確認できます。
架空データ5行を独立したHSQLDB間で転送し、移行先の値だけを変更して不一致検出も確認します。
生成した差分SQLと修復は実行しません。[デモツアー](docs/getting-started/demo-tour.md)に詳細があります。

## 自分のプロジェクトでGradle Pluginを使う

リリースは[Plugin Portal](https://plugins.gradle.org/plugin/com.sqlapp.db)で確認してください。
このドキュメントは現在のソース(0.94.0)に合わせているため、Plugin Portalの最新リリースより新しい場合があります。
現在のタスクAPIが旧リリースにもあると仮定せず、使用するリリースの資料を確認してください。
以下は現在のソースに対応する設定例で、バージョンを実際に利用できる組み合わせへ置換する必要があります。

```groovy
plugins {
    id 'java'
    id 'com.sqlapp.db' version '<sqlapp-version>'
}
repositories { mavenCentral() }
dependencies {
    runtimeOnly 'com.sqlapp:sqlapp-core-postgres:<sqlapp-version>'
    runtimeOnly 'org.postgresql:postgresql:<jdbc-driver-version>'
}
```

DialectとJDBCドライバーは役割が異なり、JDBCワークフローでは両方が必要です。
接続情報には環境変数を使用し、メタデータだけを出力する場合は`dumpRows = false`を指定します。
入力を生成するタスクとの`dependsOn`も明示してください。
[Gradle入門](docs/gradle-plugin/getting-started.md)にXML出力からHTML生成までの設定があります。

## ドキュメント・配布・開発

- [ドキュメント一覧](docs/README.md)：用途別のガイド。
- [Java API](docs/getting-started/java-api.md)：Schema、XML、SQL生成。
- [成果物と依存関係](docs/artifacts.md)：ライブラリの選択と配布形式。
- [Swing配布物の作成](sqlapp-swing/README.md)：Windows用ポータブルZIPとインストーラー。公開済みバイナリの存在はこの手順だけでは保証しません。
- [開発・テスト](docs/development/build-and-test.md)：Java 25とリポジトリのWrapperで`./gradlew build`を実行します。
- [サイトのメンテナンス](site/README.md)：Node.js、翻訳、デモ、Pages公開。
- [CONTRIBUTING](CONTRIBUTING.md)：貢献と検証のルール。

ライセンスは[GNU LGPL version 3以降](LICENSE.md)です。Copyright © 2007–2026 Tatsuo Satoh.
