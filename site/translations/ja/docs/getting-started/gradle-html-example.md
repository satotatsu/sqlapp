# 生成されたビジネス データベース リファレンスを探索する {#explore-a-generated-business-database-reference}

[はじめに](README.md)

この保存された出力は、公開ドキュメント用に提供された `sqlapp-gradle-example` プロジェクトからのものです。これには、顧客、注文、出荷、請求書、支払い、在庫に関する 20 テーブル ページが含まれています。生成された概要では、HSQL データベース エンジン 2.7.4 と 2026-10-11 17:39:23 の生成時間を識別します。

## データベース全体から始める {#start-with-the-whole-database}

[HTMLの概要](../examples/gradle-html/index.html) を開き、次に [テーブルリスト](../examples/gradle-html/tables.html) を開きます。 [全体スキーマ ER 図](../examples/gradle-html/diagrams/PUBLIC.svg) を使用して、ビジネス領域全体の関係を追跡します。 [論理名図](../examples/gradle-html/diagrams/PUBLIC_logical.svg) も含まれています。表示される論理名は辞書の適用範囲によって異なります。

値は接続された参照です。個別のインベントリを維持するのではなく、リレーションシップからテーブルの列、キー、生成された DDL に移動します。

## 注文に関するディスカッションに焦点を当てる {#focus-a-discussion-on-orders}

[順序視点図](../examples/gradle-html/diagrams/viewpoint-order.svg) を開いて、選択した注文関連のテーブルを調べます。ビューポイントは、同じスキーマの名前付きサブセットを提示するため、完全なデータベース参照を保持しながら、議論の焦点を絞ることができます。

[生成されたMermaidソース](../examples/gradle-html/diagrams/viewpoint-order.mmd) は、Mermaid をサポートするツールで再利用できるように、SVG とともに含まれています。独自のサブセットの定義については、[視点構成](../schema/html-documentation.md#viewpoints-and-dictionaries) を参照してください。

以下の 4 つのテーブルのビューポイントは、テーブル識別子や関係を変更せずにコピーされた、生成された Mermaid 出力です。

```mermaid
erDiagram
    t0["PUBLIC.PUBLIC.PRODUCTS"]
    t0 {
        BIGINT PRODUCT_ID PK "NOT NULL"
        VARCHAR PRODUCT_CODE UK "NOT NULL"
        VARCHAR PRODUCT_NAME "NOT NULL"
        BIGINT CATEGORY_ID
        BOOLEAN ACTIVE
    }
    t1["PUBLIC.PUBLIC.CUSTOMERS"]
    t1 {
        BIGINT CUSTOMER_ID PK "NOT NULL"
        VARCHAR CUSTOMER_CODE UK "NOT NULL"
        VARCHAR CUSTOMER_NAME "NOT NULL"
        INT CLOSING_DAY
        TIMESTAMP CREATED_AT "NOT NULL"
    }
    t2["PUBLIC.PUBLIC.ORDERS"]
    t2 {
        BIGINT ORDER_ID PK "NOT NULL"
        VARCHAR ORDER_NO UK "NOT NULL"
        BIGINT CUSTOMER_ID FK "NOT NULL"
        DATE ORDER_DATE "NOT NULL"
        VARCHAR ORDER_STATUS "NOT NULL"
    }
    t3["PUBLIC.PUBLIC.ORDER_DETAILS"]
    t3 {
        BIGINT ORDER_DETAIL_ID PK "NOT NULL"
        BIGINT ORDER_ID FK, UK "NOT NULL"
        INT LINE_NO UK "NOT NULL"
        BIGINT PRODUCT_ID FK "NOT NULL"
        DECIMAL QUANTITY "NOT NULL"
        DECIMAL UNIT_PRICE "NOT NULL"
        DECIMAL AMOUNT "NOT NULL"
    }
    t1 ||..o{ t2 : "FK_ORDERS_CUSTOMER"
    t2 ||..o{ t3 : "FK_ORDER_DETAILS_ORDER"
    t0 ||..o{ t3 : "FK_ORDER_DETAILS_PRODUCT"
```

顧客から注文に至るまで、詳細を読んでください。各注文は顧客を参照します。各詳細は、その注文と製品を参照します。これにより、レビュー担当者は「どのテーブルが注文を説明しているか?」に答えることができます。在庫追跡と請求書発行を同時に行う必要はありません。ビューポイントはテーブルを選択します。データベース ビューの作成やソース スキーマの変更は行いません。

## コンクリートテーブルを検査する {#inspect-a-concrete-table}

[ORDERS](../examples/gradle-html/tables/PUBLIC_ORDERS.html) を開いて、[ORDER_DETAILS](../examples/gradle-html/tables/PUBLIC_ORDER_DETAILS.html) と [CUSTOMERS](../examples/gradle-html/tables/PUBLIC_CUSTOMERS.html) を比較します。列のタイプ、キー、関係、および DDL を調べて、図が実装の詳細にどのように接続されているかを確認します。

この短いチュートリアルを使用して、ビジネス上の質問をスキーマの詳細に結び付けます。

 | 質問 | どこを見るべきか | 保存されたスキーマが示すもの | 
|---|---|---|
 | 誰が注文したの？ | ORDERS → CUSTOMERS | `CUSTOMER_ID` は顧客テーブルを参照します | 
 | どの商品が注文されましたか? | ORDER_DETAILS → PRODUCTS | `PRODUCT_ID` は各詳細を製品にリンクします | 
 | 注文内の明細はどのように識別されますか? | ORDER_DETAILS キー | `ORDER_DETAIL_ID` は主キーです。 `ORDER_ID` と `LINE_NO` を含む一意のキーを検査します | 
 | 注文明細行を表す値は何ですか? | ORDER_DETAILS列 | 数量、単価、金額は個別にモデル化されます | 

これらは、保存された出力からの構造観察です。金額の計算方法や注文を削除できるかどうかなどの適用ルールは定められていません。

## この例を再現して保守します {#reproduce-and-maintain-this-example}

ソース プロジェクトは、`schemas/baseline` の下に保存された Schema XML、`src/main/dictionaries` の下に辞書、`src/main/viewpoint/viewpoint.yaml` にビューポイント、および `src/main/foreignkey` の下に外部キー定義を使用して `generateHtmlDocs` を構成します。出力ディレクトリは `html/` です。

そのサンプル プロジェクトのルートから、入力ファイルと依存関係が存在する場合:

```shell
./gradlew generateHtmlDocs
```

Windows では、`.\gradlew.bat` を使用します。このコマンドは、提供されたビルド構成から文書化されています。このスナップショットをコピーするときに再実行されませんでした。独自のプロジェクトでセットアップするには、[Gradle クイック スタート](../gradle-plugin/getting-started.md) に従ってください。 [小規模なオフラインデモ](offline-demo.md) はこのリポジトリで引き続き使用できます。

`docs/examples/gradle-html` の下のファイルは、完全な 45 ファイル出力の意図的なコピーであり、HTML ページと図の間の相対的なナビゲーションを維持します。ソースプロジェクトで再生成し、更新時にスナップショットも一緒に置き換えます。生成された個々のページを編集しないでください。元のプロジェクトは変更されません。

コピーした `index.html` をローカルで開くか、このディレクトリを静的ファイルとして提供して参照します。リポジトリ ファイル ビューでは、レンダリングの代わりに HTML ソースが表示される場合があります。一部の並べ替えリソースと構文強調表示リソースは外部 CDN からロードされるため、これらの機能強化はネットワーク アクセスに依存します。ローカル ファイル ターゲットがチェックされました。このスナップショットでは、ブラウザーの外観と CDN の可用性は検証されていません。
