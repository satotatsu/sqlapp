# インメモリDBで検証付きデータ移行を試す {#try-verified-data-migration-with-in-memory-databases}

[ドキュメント一覧](../README.md) · [はじめに](README.md)

このリポジトリ内のデモでは、独立した2つのHSQLメモリDB間で架空データ5行を転送し、結果を検証して、意図的に変更した移行先の値を検出します。
[ドキュメントデモ](offline-demo.md)と同じ顧客・注文のSchema XMLを使用します。

サーバー、既存DBの認証情報、接続設定は不要です。コードが実行ごとに一意な名前の`jdbc:hsqldb:mem:` DBを作成します。
DBのURLを入力として受け付けず、外部DBには接続しません。両方のDBはデモのプロセス終了時に消えます。

## デモを実行する {#run-the-demo}

Java 25とリポジトリのGradle Wrapperを使用し、リポジトリのルートから実行します。

```shell
./gradlew --init-script docs/examples/offline-html/demo.init.gradle demoVerifiedDataMigration
```

Windows PowerShellの場合：

```powershell
.\gradlew.bat --init-script docs/examples/offline-html/demo.init.gradle demoVerifiedDataMigration
```

ビルドの依存関係がキャッシュ済みなら`--offline`を指定できます。指定しない場合、Gradleが依存関係をダウンロードすることがあります。
データ転送自体はプロセス内で完結します。任意で適用するinitスクリプトは、通常のビルドを変更しません。

## 期待する結果 {#what-to-expect}

| 段階 | 移行元 | 移行先 | 検証 |
|---|---|---|---|
| 準備 | 顧客2行と注文3行 | 顧客・注文の空テーブル | 未実行 |
| 移行 | 5行 | 転送した5行 | MATCH |
| 移行先を意図的に変更 | 元の5行 | 行数は同じ5行、顧客名を1件変更 | CUSTOMERでMISMATCH |

外部キーで`CUSTOMER_ORDER.CUSTOMER_ID`と`CUSTOMER.CUSTOMER_ID`を関連付けています。
Facadeは親から子の順に計画し、UPSERTの後に検証します。2回目の検証は読み取り専用で、変更した値を検出し、そのまま確認できるよう残します。
移行の再実行や移行先の修復は行いません。

期待する要約は次のとおりです。

```text
Initial migration: MATCH; 2 tables; 5 source rows; 5 target rows
After changing CUSTOMER name: MISMATCH; 1 table; 5 source rows; 5 target rows
Detection uses ordered row hashes as well as counts. No repair was executed.
```

確認すべき違いは、変更後も行数は一致する一方、順序付きのチャンクハッシュがデータの不一致を検出することです。

## 成果物を確認する {#inspect-the-artifacts}

| `build/docs/offline-migration/`以下のファイル | 内容 |
|---|---|
| `summary.txt` | 上記の2つの結果 |
| `execution.json` | コミット済みの移行結果と計画の識別情報 |
| `verification-match.json` | 転送後の成功した検証 |
| `verification-mismatch.json` | 移行先だけの値を変更した後の検証 |

これらは既存の移行Facadeが書き込む実際のレポートであり、手作りのJSON例ではありません。
デモでは行数と不一致のテーブルを検証し、想定外の結果ならタスクが失敗します。
再実行すると新しいメモリDBを作成し、レポートを置き換えます。前回の処理を再開するものではありません。

## 仕組みと次に読む資料 {#how-it-works-and-where-to-go-next}

[MigrateDemo.java](../examples/offline-migration/MigrateDemo.java)は共通のXMLモデルを読み込み、インメモリのモデルから架空のカタログ名を除きます。
これにより、SQLは接続のカタログと明示した`PUBLIC`スキーマを使用します。
DialectのSQLファクトリーでテーブルを作成し、共通のバルク挿入APIで架空データを投入します。
通常の転送・検証には`BulkMigration.run()`を呼び出し、Builderで実行・検証レポートの出力先を指定します。
その後、共通UPSERTで移行先の名前を1件変更し、`verify()`で、不一致を例外として送出しない独立した比較を実行します。

この小さなデータセットは、結果の可視性と値レベルの検証を示すものです。性能ベンチマークや、本番のトランザクション保証を証明するものではありません。
クラッシュ復旧、再開、リース、移行元への同時書き込み、修復の承認は示していません。
これらが必要な場合は[移行の入口とオプション](../migration/verification-and-recovery.md)および[移行ワークフロー索引](../migration/README.md)を参照してください。
複数テーブルのジョブは単一の原子的トランザクションではなく、独立したDB間で共通の時点のスナップショットが自動的に得られるわけでもありません。
