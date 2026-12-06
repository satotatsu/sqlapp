# 階層型 COBOL 処理を Java に移植 {#porting-hierarchical-cobol-processing-to-java}

[ドキュメント一覧](../README.md) · [セクション一覧](README.md)

この架空の注文価格バッチは移行を示しています。これは既存の実稼働プログラムの移植ではありません。 Java 実装は [JdbcTreeDataSessionCobolMigrationExampleTest](../../sqlapp-core-h2/src/test/java/com/sqlapp/data/db/dialect/h2/examples/JdbcTreeDataSessionCobolMigrationExampleTest.java) にあり、埋め込まれた H2 に対して実行されます。ビジネス ロジックは `priceOrders`、DDL にあり、入力データは `database` にあり、テスト メソッドは結果を検証します。

## ビジネスルールと階層構造 {#business-rules-and-hierarchy}

```text
SALES_ORDER (order)
  └─ SALES_LINE (order line, linked to its parent by ORDER_ID)
       └─ SHIPMENT_ALLOCATION (shipment allocation, linked by LINE_ID)
```

SQL は READY 注文のみを選択します。各割り当て金額は、その数量に明細の単価を乗算したものです。割り当て金額は明細金額に累積され、明細金額は注文合計に累積されます。完了した注文はPRICEDになります。割り当て数量の合計が注文数量と一致しない場合、または数量または価格が無効な場合、処理は失敗します。通貨には小数点以下 2 桁があり、数量は整数です。 Java の計算には `BigDecimal` が使用されます。税金、割引、四捨五入調整はこの例の範囲外です。

 | 注文 | 入力 | 結果 | 
| --- | --- | --- |
 | 1 | ライン 11: 価格 100、割り当て 1+2 単位。ライン 12: 価格 25、割り当て 1+1 ユニット | 300+50 = 350.00 | 
 | 2 | ライン 21: 価格 10、割り当て 1+2 単位 | 30.00 | 
 | 3 | ライン 31: 価格 15、1 ユニットの割り当て | 15.00 | 
 | 4 | HOLD、ラインと割り当てあり | すべてのレベルは変更されません | 

## 想定ソースプログラム {#assumed-source-program}

以下は COBOL スタイルの疑似コードであり、コンパイル可能な COBOL ソースではありません。ファイル宣言、SQL ホスト変数、READ、UPDATE の実装、エラー処理は省略されています。 READ-NEXT-LINE および READ-NEXT-ALLOCATION は、現在の親キーに属するレコードのみを返すとみなされ、親が変更されるたびに終了フラグと読み取り位置がリセットされます。

```cobol
PERFORM READ-NEXT-READY-ORDER
PERFORM UNTIL END-ORDER
    MOVE ZERO TO ORDER-AMOUNT
    PERFORM READ-NEXT-LINE
    PERFORM UNTIL END-LINE
        PERFORM VALIDATE-PRICE-AND-ORDERED-QTY
        MOVE ZERO TO LINE-AMOUNT ALLOCATED-TOTAL
        PERFORM READ-NEXT-ALLOCATION
        PERFORM UNTIL END-ALLOCATION
            PERFORM VALIDATE-ALLOCATION-QTY
            COMPUTE ALLOCATION-AMOUNT = ALLOCATED-QTY * UNIT-PRICE
            ADD ALLOCATED-QTY TO ALLOCATED-TOTAL
            ADD ALLOCATION-AMOUNT TO LINE-AMOUNT
            PERFORM UPDATE-ALLOCATION
            PERFORM READ-NEXT-ALLOCATION
        END-PERFORM
        IF ALLOCATED-TOTAL NOT = ORDERED-QTY
            PERFORM ABORT-BATCH
        END-IF
        PERFORM UPDATE-LINE
        ADD LINE-AMOUNT TO ORDER-AMOUNT
        PERFORM READ-NEXT-LINE
    END-PERFORM
    MOVE 'PRICED' TO ORDER-STATUS
    PERFORM UPDATE-ORDER
    PERFORM READ-NEXT-READY-ORDER
END-PERFORM
PERFORM COMMIT-BATCH
```

## Java へのマッピング {#mapping-to-java}

 | 出所責任 | Javaの実装 | 
| --- | --- |
 | READY の注文を読む | パラメータ化された`session.select(orders, sql, context)` | 
 | 親キーによる行と割り当ての読み取り | Schema 外部キーおよび `select(lines)` / `select(allocations)` | 
 | 3 つのネストされた PERFORM およびレコード領域 | 3 つのネストされた `while (session.next(table))` ループと `getRow(table)` | 
 | WORKING～STORAGEのアキュムレータ | 各注文と明細をスコープとするローカル変数 | 
 | COMPUTE / ADD | `BigDecimal.multiply` / `add` | 
 | 記録を更新する | `row.put(...)` および `row.update()` | 
 | 処理の中止 | オーダーとラインを識別する例外をスローします。 | 
 | COMMIT / ROLLBACK | `execute` の成功と失敗の境界 | 

子カーソルは現在の親に属する行のみを公開するため、ビジネス コードは親キーを比較したり、読み取り位置を管理したりしません。行と割り当ての読み取りと書き込みはルート バッチごとにグループ化されます。各レコード ループ内の個別の SELECT または UPDATE は不要です。 `TableOperationMode.NONE` は、明示的に `update()` とマークされた行のみを書き込みます。

`rootBatchSize = 2` を使用すると、この例では、最後の 1 つの注文を含む 3 つの注文を 2 つのバッチで処理します。定期的なコミットは無効になっているため、成功すると実行全体が 1 回コミットされます。自動コミットを無効にした専用接続を使用します。失敗テストでは、最後の注文に無効な割り当て数量が導入され、注文 1 および 2 に対してすでに実行された更新を含む、3 つのレベルすべてでロールバックが検証されます。障害レポートでは、実行されたカウントとコミットされたカウントが区別されます。

```powershell
.\gradlew.bat :sqlapp-core-h2:test --tests '*JdbcTreeDataSessionCobolMigrationExampleTest' --console=plain
```

実際の移行では、ソース プログラムの丸め規則、NULL およびブランクの処理、レコードの順序付け、同時実行制御、およびコミット単位も保持する必要があります。この例の累積はレコードの順序に依存しません。明細行のない注文の価格は合計ゼロになります。
