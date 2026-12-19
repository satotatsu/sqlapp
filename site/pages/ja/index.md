---
layout: home
title: どんなDBも深く文書化。リレーション付き大量テストデータ生成。検証付きデータ移行。
description: sqlappはデータベースを一度だけ読み取って共通のSchemaモデルにし、パーティションやRDB固有オブジェクトまで網羅するHTML/ER図生成、リレーションを考慮した大量テストデータ生成、ハッシュ検証付きデータ移行、適用前のスキーマ変更チェックまで30のDialectで実現します。
hero:
  name: sqlapp
  text: ひとつのSchemaモデルで、深いER図・大量テストデータ生成・検証付き移行まで。
  tagline: RDB固有オブジェクトやパーティションまで押さえたクリック可能なER図、Excelルールからのリレーション付き大量テストデータ生成、行数・行ハッシュ検証付きデータ移行を30のDialectで。
  actions:
    - theme: brand
      text: 2タスクではじめる
      link: /ja/start
    - theme: alt
      text: 実際の生成物を見る
      link: /ja/demos
    - theme: alt
      text: sqlappを選ぶ理由
      link: /ja/docs/getting-started/why-sqlapp
features:
  - title: RDB固有機能まで押さえたHTML・ER図
    details: テーブルとFKだけに留まりません。パーティション、継承、表領域、シーケンス、ビュー、トリガー、DDLまでオフラインHTMLに収録。ER図のテーブル見出しから定義詳細へ直接移動でき、論理名切替や観点(viewpoint)にも対応します。
    link: /ja/docs/schema/html-documentation
  - title: リレーションを考慮した大量テストデータ生成
    details: DBメタデータからExcelのルールテンプレートを自動生成。SQL・ファイルルックアップで親子・参照整合性を保ちながら、JDBCバッチやネイティブバルク挿入（COPY、LOAD DATA、bulk copy）で数百万件規模のデータ投入を設計できます。
    link: /ja/docs/data/test-data-generation
  - title: 検証付きデータ移行とStaged Migration
    details: 関連テーブルを依存順に転送し、行数と順序付き行ハッシュで移行結果を証明。作業用DBでSQLモデルとテストを使って新スキーマを組み立ててから公開するStaged Migrationにも対応します。
    link: /ja/docs/migration/README
  - title: 30のDialectをひとつのモデルで
    details: PostgreSQL・Oracle・SQL Server・MySQL・MariaDB・Db2・DuckDB・ClickHouseやクラウドDBに加え、HiRDB、Dr.Sum、Db2 for i、Db2 for z/OS、Microsoft Accessなど対応ツールの少ない製品もカバーします。
    link: /ja/docs/compatibility#database-dialect-matrix
  - title: デスクトップGUIとJavaライブラリ
    details: YAMLを書かずに直接JDBC転送やCSV/Access移行ができるSwing製デスクトップアプリを提供。Javaアプリ向けにはSchemaモデルAPIや、2-way SQL・オブジェクトツリー書き込み対応のsqlapp-jdbc（実験的）も利用できます。
    link: /ja/sqlapp-swing/README
  - title: CI向けスキーマ変更リスク診断・ドリフト検知
    details: 差分SQLの生成に加え、データ消失や既存行での失敗リスクを適用前に検出。使い捨てDBでのリハーサル、本番構成とのドリフト検知、プルリクエスト向けSARIF出力まで自動化できます。
    link: /ja/docs/gradle-plugin/ddl-risk-diagnostics
---

## ひとつのSchema XMLから生まれる成果物

データベースを一度だけSchema XMLに読み出せば、あとはDB接続なしでも同じモデルからHTMLリファレンス、ER図、DDL、変更差分、移行計画を再利用できます。

```mermaid
erDiagram
    CUSTOMER ||--o{ CUSTOMER_ORDER : "FK_ORDER_CUSTOMER"
    CUSTOMER {
        BIGINT CUSTOMER_ID PK "NOT NULL"
        VARCHAR CUSTOMER_NAME "NOT NULL"
    }
    CUSTOMER_ORDER {
        BIGINT ORDER_ID PK "NOT NULL"
        BIGINT CUSTOMER_ID FK "NOT NULL"
        DATE ORDER_DATE "NOT NULL"
    }
```

生成されるHTMLサイトでは、SVG ER図のテーブル見出しをクリックするとそのテーブルの詳細ページ（列・制約・パーティション・表領域・Dialect固有の`CREATE` DDL）へ直接遷移し、ブラウザの「戻る」でズーム倍率・パン位置・検索・選択状態まで復元されます。

- **ブラウザで実際の生成物を今すぐ見る**：[クリック可能なER図](/sqlapp/demos/offline-demo/relationships.html) · [20テーブルの業務DBリファレンス](/sqlapp/docs/examples/gradle-html/index.html) · [Live Demo一覧](/ja/demos)
- **自分のDBで2タスクから試す**：[コピペで動くGradleクイックスタート](/ja/start) · [実践レシピ集（Cookbook）](/ja/docs/getting-started/cookbook)

## 目的から選ぶ最短ルート

| やりたいこと | 最初に読むページ |
|---|---|
| 既存DBのHTMLリファレンス・クリック可能なER図を生成する（パーティション・観点・DDL対応） | [HTMLデータベースドキュメント](/ja/docs/schema/html-documentation) |
| Excelルールからリレーション整合性のある大量テストデータを生成する | [Excelテンプレートからのテストデータ生成](/ja/docs/data/test-data-generation) |
| 関連テーブルを検証付きで移行する・レガシーDBを段階的に刷新する | [データ移動と移行](/ja/docs/migration/README) · [Staged Migration](/ja/docs/gradle-plugin/migration-models#staged-migration) |
| YAMLを書かずにGUIで転送・スキーマ比較・計画確認を行う | [デスクトップGUI（sqlapp-swing）](/ja/sqlapp-swing/README) |
| Javaから2-way SQL・Schema連携UPSERT・親子ツリー書き込みを行う（開発中） | [sqlapp-jdbc SQLクライアント](/ja/docs/data/sqlapp-jdbc) · [Java API入門](/ja/docs/getting-started/java-api) |
| PRやCIで危険なDDL変更・スキーマドリフトを自動チェックする | [DDLリスク診断](/ja/docs/gradle-plugin/ddl-risk-diagnostics) · [スキーマドリフト検知](/ja/docs/gradle-plugin/schema-drift) |

## 他ツールとの違い

sqlappは、ドキュメント生成ツール（SchemaSpy、tbls）、移行ツール（Flyway、Liquibase）、SQL変換ツール（dbt）、Java SQLマッパー（MyBatis）と併用でき、それぞれを補完します。比較と向かない用途は[sqlappを選ぶ理由](/ja/docs/getting-started/why-sqlapp)を参照してください。

## 選ぶ前に

30のDialectモジュール（うち7つは実験的）ごとのテスト済みバージョンと実機検証の根拠は[Compatibility Matrix](/ja/docs/compatibility#database-dialect-matrix)に記録しています。リポジトリのターゲットはJava 25です。公開済みリリースは仕様が異なる場合があるため、利用するバージョンに合う資料を確認してください。sqlappは[GNU LGPL v3以降](/ja/LICENSE)のOSSです。
