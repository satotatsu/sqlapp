# CSV転送例 {#csv-transfer-example}

プラグインでサポートされている Java 25 および Gradle ディストリビューションを使用します。呼び出しごとに、`-PsqlappVersion=<build-containing-transfer-tasks>`、`-PjdbcDriver=<group:artifact:version>`、および `-PsqlappDialect=com.sqlapp:sqlapp-core-<db>:<sqlapp-version>` を指定します。Dialectとプラグインのバージョンを一致させてください。必要なプラグインのビルドとドライバーは、構成されたリポジトリで利用できる必要があります。ここでは、リリースやドライバーのバージョンは想定されていません。この用途別サンプルは[一般的なGradleサンプル](../../../examples/gradle/README.md)を補完します。

同じ製品と一致する数値 NOT NULL キーを使用して、使い捨て/認可されたソース テーブルとターゲット テーブルを準備します。実際のスキーマ名とテーブル名に合わせて `transfer.yaml` を調整します。環境に `SOURCE_JDBC_URL`、`SOURCE_JDBC_USER`、および `SOURCE_JDBC_PASSWORD` を設定し、次を実行します。

```text
gradle exportTransferFile -PsqlappVersion=<version> -PsqlappDialect=<dialect-coordinates> -PjdbcDriver=<driver-coordinates>
```

報告されたマニフェスト パスとフィンガープリントを保存します。パッケージは別の環境に転送できます。インポート側にはパッケージと `TARGET_JDBC_URL`、`TARGET_JDBC_USER`、`TARGET_JDBC_PASSWORD` のみが必要です。

```text
gradle importTransferFile -PsqlappVersion=<version> -PsqlappDialect=<dialect-coordinates> -PjdbcDriver=<driver-coordinates> -PmanifestFile=<package/manifest.json> -PmanifestFingerprint=<sha256:...> -PallowImport=true
```

`allowImport=true` を設定する前に、パッケージとターゲットを確認してください。データベースへの書き込みを許可します。インポート中にソースには接続されません。ターゲット テーブルはすでに存在しており、例の `REQUIRE_EXISTING` ポリシーでは空である必要があります。不足している通常のテーブルを準備するには、エクスポート前に `schemaMode` を `CREATE_MISSING` に変更し、生成された DDL を GUI または Java レビュー API で確認し、パッケージのフィンガープリントを保持します。ターゲット スキーマの名前空間はすでに存在している必要があります。自動クリア、再開、またはクロスプロダクト変換は行われません。報告された監査 JSON と検証結果 (コミットされたチャンク後にタスクが失敗した場合を含む) を検査します。

正確なプロパティ、障害動作、現在のタイプ制限については、[タスクガイド](../../gradle-plugin/file-transfer.md) を参照してください。自動化された TestKit カバレッジは、使い捨ての HSQL ファイル データベースに対して別の Gradle 実行で同等のエクスポート/インポート タスク ワイヤリングを実行します。これらの環境ベースの例は、リポジトリ テストによって外部データベースに対して実行されません。

## オプションのターゲット名 {#optional-target-names}

ID 列を持つ ITEMS ソースの場合、含まれている names.yaml はターゲット テーブルを ITEMS_COPY にマップし、ID を ITEM_ID にマップし、他のフィールドはすべて変更されません。新たにエクスポートする前に、次の設定を transfer.yaml に追加します。

```yaml
schemaMode: CREATE_MISSING
mappingFile: names.yaml
```

重複した YAML キーを追加するのではなく、既存の schemaMode エントリを置き換えます。ターゲットスキーマが存在する必要があります。インポートを承認する前に、生成された DDL を確認してください。代わりに、既存のターゲットにはマップされた名前と空のテーブル形状が必要です。エクスポートは、パッケージ内のマッピングをキャプチャ/固定し、ソース データ フィールド名を保持します。インポートのためにパッケージ全体を移動します。オリジナルの names.yaml とソース接続は必要ありません。元のマッピングを変更するには、新しいエクスポートが必要です。上記と同じタスク呼び出しが適用されます。このオプションの例では、タスク プロパティや外部データベース テストの実行は追加されません。
