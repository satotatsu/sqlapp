# オーロラ MySQL のダイアレクト (実験) {#aurora-mysql-dialect-experimental}

`sqlapp-core-aurora-mysql` は Aurora MySQL 3.x (MySQL 8.0 互換) と Aurora MySQL 8.4. Aurora 1.x/2.x などの互換性バージョンが除外されます。実際の AWS オーロラの実行は 未検証 です。 上流 MySQL テストではサービスの互換性を確立しません。

## 利用条件 {#use}

他のsqlappアーティファクトと同じバージョンで`com.sqlapp:sqlapp-core-aurora-mysql`を追加します。 `sqlapp-core-mysql`の依存性は、新しいドライバ要件なしでSchemaモデル、メタデータリーダー、SQL工場およびバルク実行子を再使用します。

```java
Dialect dialect = DialectResolver.getInstance().getDialect(connection);
// Offline: supply the MySQL compatibility version, not the Aurora 3.x release.
Dialect offline = DialectResolver.getInstance().getDialect("Aurora MySQL", 8, 0, null);
Dialect lts = DialectResolver.getInstance().getDialect("aurora-mysql", 8, 4, null);
```

エイリアス:`Aurora MySQL`、`Amazon Aurora MySQL`、`aurora-mysql`。 このモジュールをインストールすると、JDBC製品`MySQL`の接続ベースの解像度に1つの読み取り専用 `SHOW VARIABLES WHERE Variable_name = 'aurora_version'`プローブを追加します。 Absent変数は、MySQLに戻ります。 空白、未対応または矛盾するリリースは、SQLエラーとして明確に失敗します。 トランザクションの設定、コミット、ロールバック、エンドポイントのヒューリスティックが使用されていません。 明示的な製品名解像度はクエリを実行しません。 関係しない製品-MySQLは、特定のキャッシュを変更していません。

MySQL 8.0は既存のMySql801ベースラインを使用しています。8.4はMySql840を使用します。新しいメタデータクエリやDDL生成オーバーライドが導入されていません。スナップショットの実行では、継承されたMySQLプロバイダを使用しており、専用のインサート/ UPSERTプロバイダーはオーロラIDを保持しています。 MySQL構文継承は、特権オブジェクト、ユーザー、助成金、プラグインまたはストレージオプションをオーロラで再生する権限を確立していません。 AWSリソース管理、IAM認証、フェイルオーバー/リトライ、サーバーレス動作、およびパラメトリックは、この範囲外です。

## バリデーション {#validation}

```shell
./gradlew :sqlapp-core-aurora-mysql:test :sqlapp-core-aurora-mysql:assemble :sqlapp-core-mysql:test
```

明示的な指定が必要な 上流互換の行列は、破棄可能なローカルMySQL 8.0と8.4コンテナを使用しており、AWSエンドポイントはありません。

```shell
./gradlew :sqlapp-core-dialect-test:auroraMySqlCompatibilityTest
# Individual baselines:
./gradlew :sqlapp-core-dialect-test:auroraMySql80CompatibilityTest
./gradlew :sqlapp-core-dialect-test:auroraMySql84CompatibilityTest
```

これらのテストは、継承された実行中にオーロラのダイアレクトを明示的に選択しますSQL通常の MySQL では、ネイティブ/ポータブルタイプを列からカバーします。メタデータ再生と再生DDL、テーブルの主キーおよび眺めのレクリエーション、エスケープ/Unicode/NULL/empty/binaryの価値の記録されたデータ保存および内部のINSERT/UPSERTのロールバック呼び出し元が所有するトランザクション。 独自のトランザクションUPSERTは、復元されたオートコミットと2番目の接続から見えるコミットされた変更もチェックされます。 実際のJDBC通常のMySQLの識別は、コミット、ロールバックまたは自動コミットを変更することなく、MySQLに戻って落ちる必要があります。`sqlapp-core-dialect-test`依存性はテストインフラストラクチャのみです。オーロラモジュールに生産の依存関係はありません。

### 上流検証(2026-11-03)を実行 {#executed-upstream-validation-2026-11-03}

Java 25/リポジトリ Gradle Wrapper:

```powershell
.\gradlew.bat :sqlapp-core-dialect-test:auroraMySql80CompatibilityTest --console=plain
.\gradlew.bat :sqlapp-core-dialect-test:auroraMySqlCompatibilityTest :sqlapp-core-aurora-mysql:test --console=plain
```

| コンテナタグ | 観測サーバー | 試験結果 | 失敗/エラー/スキップ |
| --- | --- | ---: | --- |
| `mysql:8.0`の特長 | 8.0.46 | 6 | 0 / 0 / 0 |
| `mysql:8.4`の特長 | 8.4.11 | 6 | 0 / 0 / 0 |

最初のベースラインは5つのテストを通過しました。 上記の最終行列には、追加の所有トランザクションUPSERTテストとより強力なレクリエーションアサーションが含まれます。 最終的なビルドが成功しました。 21オーロラユニットのテストは、以前の成功した実行からUP-TO-DATEでした。 再実行されていない。 この検証のために生産コードや依存バージョンが変更されていません。 生成されたビルド出力は無視されます。

この実行のために観察された画像の消化器(タグは移動することがあります):

- MySQLの8.0: `sha256:7dcddc01f13bab2f15cde676d44d01f61fc9f99fe7785e86196dfc07d358ae2b`
- MySQLの8.4: `sha256:b3b90af2a6552ae30c266fdb7d5dd55f3afb72404bb78d37fe8a23eb857fd3fb`

### 残り適合性検証 {#remaining-qualification}

外部データベースはユニットテストで使われません。オーロラ適合性検証は、オーロラ固有のカタログの違い、許可、特権オブジェクト、助成金およびサービスの制限のために必要です。ポジティブオーロラの識別はモックJDBC単位のテストで覆われています。上流コンテナはAWS変数自体を検証できません。実際のサービス互換性はありません。

AWSバージョンリファレンス: https://docs.aws.amazon.com/AmazonRDS/latest/AuroraUserGuide/AuroraMySQL.Updates.Versions.html
