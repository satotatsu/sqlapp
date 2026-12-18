---
layout: home
title: 危険なスキーマ変更を見つける。データを検証付きで移す。
description: sqlappはデータベースを一度だけ読み取って共通のSchemaモデルにし、ドキュメント、変更SQL、スキーマ変更のリスク確認、データ移行と検証に使います。30のDialectに対応します。
hero:
  name: sqlapp
  text: 危険なスキーマ変更を見つける。データを検証付きで移す。
  tagline: ドキュメント、変更の確認、移行、検証をひとつのSchemaモデルで。30のDialectに対応し、GradleまたはJavaで使えます。
  actions:
    - theme: brand
      text: Gradleではじめる
      link: /ja/start
    - theme: alt
      text: 実際の生成物を見る
      link: /ja/demos
    - theme: alt
      text: sqlappを選ぶ理由
      link: /ja/docs/getting-started/why-sqlapp
features:
  - title: 変更を出す前に確かめる
    details: データが失われる変更や既存の行で失敗しうる変更を報告し、使い捨てDBでリハーサルし、ドリフトを検知して、結果をSARIFでプルリクエストに表示します。
    link: /ja/docs/gradle-plugin/ddl-risk-diagnostics
  - title: データを検証付きで移行
    details: 関連するテーブルを依存順に移し、行数と順序付きの行ハッシュで移行元と移行先を比べます。計画、チェックポイント、修復計画は確認できる形で残ります。
    link: /ja/docs/migration/README
  - title: Schema Modernization with Staged Migration
    details: 作業用DBにレガシーデータを取り込み、Transformのモデルで新しいスキーマを構築・テストしてから移行先へ公開します。
    link: /ja/docs/gradle-plugin/migration-models#staged-migration
  - title: どんなDBもドキュメントに
    details: 保存したSchema XMLから、HTML、テーブルと列の詳細、DDL、クリック可能なSVG ER図を生成。大きなスキーマには論理名と観点(viewpoint)を使えます。
    link: /ja/docs/schema/html-documentation
  - title: 30のDialect
    details: PostgreSQL、Oracle、SQL Serverからクラウド・分散DBまで。HiRDB、Dr.Sum、Db2 for i、Accessのように対応ツールの少ない製品も扱えます。
    link: /ja/docs/compatibility#database-dialect-matrix
  - title: ビルドの中で動く
    details: すべてのワークフローはGradleタスクかJava API。Schema XML、生成SQL、レポートはファイルなので、プルリクエストで確認し、CIで再生成できます。
    link: /ja/docs/gradle-plugin/README
---

## DBサーバーなしで見る

[生成したHTML、ER図、差分SQL、移行検証レポートを見る](/ja/demos)。
顧客・注文のサンプルは架空データを使用し、外部DBは不要です。

## そのほかの機能

[バージョン管理されたSQL移行](/ja/docs/gradle-plugin/versioned-migrations)、
[パーティション保守](/ja/docs/gradle-plugin/partition-maintenance)、
[データのImport/Export](/ja/docs/gradle-plugin/file-transfer)、
[リレーショナルなテストデータ生成](/ja/docs/data/test-data-generation)、
[DuckDB上のSQLモデルとユニットテスト・データテスト](/ja/docs/gradle-plugin/migration-models)、
[デスクトップの移行支援ツール](/ja/sqlapp-swing/README)もあります。

## 今使っているツールとの関係

sqlappは移行ツール、ドキュメント生成ツール、ETLツールと併用できます。
[それらとの関係と、sqlappが向かない用途](/ja/docs/getting-started/why-sqlapp)を参照してください。

## 選ぶ前に

各Dialectのテスト済みバージョンと検証の根拠は[Compatibility Matrix](/ja/docs/compatibility#database-dialect-matrix)に記録しています。30のモジュールのうち7つは実験的です。
リポジトリの開発環境はJava 25です。公開済みリリースの要件は異なる場合があるため、使用するリリースの資料を確認してください。
sqlappは[ライセンス](/ja/LICENSE)に従って利用できるOSSです。
