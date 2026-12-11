# オーロラ PostgreSQL のダイアレクト(実験) {#aurora-postgresql-dialect-experimental}

`sqlapp-core-aurora-postgres`はオーロラPostgreSQLエンジンベースライン* 14、15、16および17 **を追加します。 これは、`sqlapp-core-postgres`に依存して、その規範的なSchemaモデル、バージョン固有のメタデータリーダー、SQL工場、バルクエクセクターを再利用します。 JDBC依存性バージョンまたは特別なドライバの要件はありません。

**Aurora の実エンジンの実行は 未検証 です。** 上流 PostgreSQL コンテナは、継承された SQL の動作を検証します。オーロラのストレージ、ロール、拡張機能、またはサービスの動作をエミュレートしません。 このモジュールは、オプションのスイートが明示的に許可されている Aurora ターゲットで実行されるまで実験的ままです。

Java パッケージは `com.sqlapp.data.db.dialect.aurora.postgres` で、JPMS モジュール名は `com.sqlapp.core.aurora.postgres` です。この名前は将来の Aurora MySQL サポートからPostgreSQL のダイアレクトを区別します。

## 利用条件 {#use}

他の sqlapp のアーティファクトと同じバージョンで `com.sqlapp:sqlapp-core-aurora-postgres` を追加します。通常のエントリ ポイントは変更されません。

```java
Dialect dialect = DialectResolver.getInstance().getDialect(connection);
```

PostgreSQL JDBC 接続では、自動識別は AWS `rds.extensions`/`aurora_stat_utils` マーカーの `pg_catalog.pg_settings` を最初にチェックします。そのマーカーが存在した後にのみ、`pg_catalog` または `public` でゼロ引数 `aurora_version()` を見つけ、呼び出します。この関数は、検索パスのシャドーイングを避ける資格があります。通常の PostgreSQL または RDS PostgreSQL サーバーは、不在な機能を呼び出すことなく正常な PostgreSQL 解像度に戻ります。YSQL と Cockroach バージョン バナーはこれらのクエリを迂回します。

解決者は、読み取り専用 SELECTを実行し、自動コミット、コミット、ロールバック、または保存ポイントを作成しません。 失敗は、その原因を割り当てます。失敗したプローブの後にサイレントフォールバックはありません。 検出はAWSマーカーと機能の可視性を必要とします。 隠されているマーカーは、オーロラのアイデンティティを確立し、通常のPostgreSQLに戻りません。 エンドポイント名推計はありません。 このアーティファクトを追加すると、通常のPostgreSQL接続ダイヤルにカタログを追加する必要はありません。

オフライン生成、または明示的に選択したオーロラのアイデンティティ:

```java
Dialect dialect = DialectResolver.getInstance()
    .getDialect("Aurora PostgreSQL", 16, 0, null);
```

Aliases は `Aurora PostgreSQL`、`Amazon Aurora PostgreSQL` および `aurora-postgresql` です。関連のない製品リリース番号ではなく、**PostgreSQL エンジンメジャーを供給します。サポートされていないメジャーは明確に失敗します。13 以前と 18 以降はこのモジュールの宣言されたベースラインの外にあります。Aurora MySQL と Aurora DSQL は別々の製品であり、これらのエイリアスには一致しません。

AWS は、PostgreSQL とオーロラのバージョン間の区別を [Amazon Auroraバージョンアップ](https://docs.aws.amazon.com/AmazonRDS/latest/AuroraUserGuide/Aurora.VersionPolicy.Versioning.html) と [aurora_version は、](https://docs.aws.amazon.com/AmazonRDS/latest/AuroraUserGuide/aurora_version.html) で文書化します。マーカービューの機能は、AWS が所有する [pg-コレクタ](https://github.com/awslabs/pg-collector/blob/main/pg_collector.sql) のアプローチに従います。

## 実装スコープ {#implemented-scope}

PostgreSQL 14 - 17ベースラインは、識別子/引用、タイプ、メタデータおよびCREATE/ALTER/DROP工場を供給しています。専用のServiceLoaderプロバイダは、PostgreSQL `COPY FROM STDIN`、スタジテーブルUPSERTおよびセットベースの移行スナップショット実行器を再利用しながら、オーロラ製品IDを保持します。別のAurora SQLビルダーや重複したトランザクションの実装はありません。既存のオプション検証とエラー処理は強制的に残ります。

AWS クラスターリソース、エンドポイント、IAM認証、failover/retryポリシー、Serverless振る舞い、物理ストレージの配置、パラメータグループおよびAWS拡張のプロビジョニングはSchemaのダイアレクトスコープ外にあります。PostgreSQLの構文継承は、オーロラが特権操作、ロール/所有者リプレイ、任意の拡張機能またはテーブルスペース/ファイルシステム動作を保証しません。これらはオーロラの制限と発信者の特権の対象となります。

## 認証情報 {#verification}

```shell
./gradlew :sqlapp-core-aurora-postgres:test :sqlapp-core-aurora-postgres:assemble
./gradlew :sqlapp-core-dialect-test:auroraPostgresCompatibilityTest
```

行列は、`postgres:14.22`、`postgres:15.17`、`postgres:16.13`および`postgres:17.9`にピン留めされた破棄可能な **上流PostgreSQL**コンテナを所有しています。 これは、テーブル/インデックス/シーケンス/ビュー/機能のメタデータをチェックし、生成されたDDLレクリエーション、引用符付き識別子、COPYテキスト/null/empty/binary/array値、ステージングUPSERTと呼び出し元が所有するロールバック、およびトランザクション内の安全な普通PostgreSQLの識別を確認します。 反復ユニットは、これらのテストをシミュレートしていません。

### 任意オーロラの実行 {#optional-aurora-execution}

`auroraExternalTest` タスクは、ユニットテスト、ドッカースイート、およびすべての互換性の集約から分離されます。** 実装中に実行されません。** 破棄可能な 書き込み可能なオーロラ PostgreSQL データベースの明示的な認可後のみを実行します。 UUID の名前付き スキーマ を作成し、これらの スキーマ をクリーンアップし、 INSERT/UPDATE とトランザクションロールバックをテストします。中断されたプロセスは、`sqlapp_aurora_...` スキーマ を後ろに残すことができます。

ビルドファイル、コマンド引数、またはログに秘密を置かずにこれらの環境変数を供給します。

- `SQLAPP_AURORA_JDBC_URL` : `jdbc:postgresql://.../disposable_database`
- `SQLAPP_AURORA_USER`と`SQLAPP_AURORA_PASSWORD`
- `SQLAPP_AURORA_ALLOW_DESTRUCTIVE_TESTS=true` : 明示的なテスト明示的な指定が必要な

接続リクエスト `sslmode=verify-full` ; ドライバーの通常の信頼設定で信頼できる AWS CA をインストールします。 ライターエンドポイントを使用してください。 このテストでは、自動オーロラ識別を成功させ、通常の PostgreSQL に失敗します。 AWS リソースはタスクによって作成または削除されません。

```shell
./gradlew :sqlapp-core-dialect-test:auroraExternalTest
```

実験的なステータス、レコードエンジンおよびオーロラパッチバージョン、ロール/パーミッション設定、識別、メタデータ /recreationおよび各メジャーバージョンの実際のオーロラターゲットに関するバルク結果を削除する前に修飾されています。 また、管理されたルールと拡張の違いを調査し、使用している場合はAWSドライバ/wrapper互換性を検証します。 パフォーマンスやフェイルオーバー保証はありません。
