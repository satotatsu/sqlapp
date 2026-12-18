# 互換性とデータベース検証マトリックス {#compatibility-and-database-verification-matrix}

このページでは、混同しやすい 3 つの事実を分けて説明します。

1. データベース ファミリにはDialect成果物が存在します。
2. リゾルバーには、そのファミリーのバージョン固有の実装が含まれています。
3. 特定のサーバー バージョンには、実際のエンジン統合テストが適用されます。

バージョン固有のクラスは、コード内で意図的な互換性動作を示します。すべての機能がその範囲内のすべてのサーバー リリースに対して実行されたことを証明するものではありません。逆に、実エンジン テストは、データベース製品の完全な機能セットではなく、そのテスト スイートのシナリオをカバーします。

このマトリックスは、2026-09-19 のリポジトリ ソースとテスト構成から監査されました。以下にリストされているテスト イメージは、このドキュメント変更の一部として再実行されませんでした。Db2 for i、Db2 for z/OS、Dr.Sum、HiRDB、CockroachDB、AlloyDBの行は、2026-12-11に各モジュールのREADMEから追加しました。この追加ではテストを再実行していません。

## Java および Gradle {#java-and-gradle}

 | コンポーネント | 現在のベースライン | 互換性に関する声明 | 
|---|---|---|
 | 公開された Java 成果物 | Java 25 | ソースは Java 25 ツールチェーンを使用してコンパイルされます。コンシューマは、公開されたバイトコードと互換性のある Java 25 以降のランタイムを使用する必要があります。 | 
 | リポジトリのビルド | Gradle ラッパー 9.9.3 | これは、リリース検証用にチェックインされ、サポートされているビルド パスです。 |
 | Gradleプラグイン | Java 25; Gradle 9.9.3 がリポジトリのWrapper | Gradle の互換性範囲の下位または上位はまだ確立されていません。 Gradle API コンパイルだけから推測しないでください。 |
 | コンパニオンの例 | Java 25; Gradle ラッパー 9.8.1 | `examples/gradle/` は独自のWrapperを持つ独立したビルドです。 |

公開する前に、チェックインされたラッパーを使用してリリース ビルドを実行する必要があります。古い Gradle リリースとの互換性が保証されている場合は、TestKit マトリックスを追加し、最も古い検証済みバージョンと最新の検証済みバージョンをここに記録します。

## 対象ラベル {#coverage-labels}

 | ラベル | 意味 | 
|---|---|
 | 実エンジン | リポジトリ統合スイートは、指定されたサーバーまたはエミュレータのバージョン用に構成されているか、継続レコードがそのバージョンに対する実行を文書化します。 | 
 | モジュール | Dialect ユニット/モジュール テストと SQL またはリゾルバー テストが存在しますが、このテーブルは現在の実サーバーの実行を識別しません。 | 
 | 環境依存 | 検証には、独自のソフトウェア、クラウド サービス、または日常のテスト スイートでは提供されない別の環境が必要です。 | 

「構成済み」は「このリリースに合格」よりも意図的に弱くなります。リリース チェックリストには、どの統合スイートが実際に実行されたかを記録する必要があります。

## データベースDialectマトリックス {#database-dialect-matrix}

 | データベースファミリー | 成果物 | ソースでのバージョンを意識した実装 | 現在の実エンジンの証拠 | 現在の信頼境界 | 
|---|---|---|---|---|
| ClickHouse | `sqlapp-core-clickhouse` | 24.8 LTSを基準とし、後続バージョンは同じ実装へ解決。古いバージョンは拒否 | 明示実行の`:sqlapp-core-dialect-test:clickhouseCompatibilityTest`を使い捨て24.8.14.39／25.8.33.6サーバーとJDBC 0.9.8で実施。メタデータ・DDL・ネイティブ値の双方向転送・VIEW／TABLE／INCREMENTALモデル公開、初回LOAD→モデル→照合付きPUBLISHと再開を検証 | モデル公開にはAtomicデータベースが必要で、モデルごとに独立する。実行全体のロールバックは未対応。LOADは空ターゲットへの初回コピーと照合後のテーブル単位TABLE_REPLACEに対応。[対応範囲](../sqlapp-core-clickhouse/README.md)を参照。 |
 | IBM Db2 | `sqlapp-core-db2` | 9.5, 9.7, 9.8, 10.1, 10.5, 11.1, 11.5, 12.1.0, 12.1.2, 12.1.5 | Db2 コミュニティ 11.5.8.0 および 12.1.5.0 テスト イメージ | 古いリゾルバー ブランチは保持されますが、現在のコンテナーの実行ですべてが表現されるわけではありません。 | 
| IBM Db2 for i(実験的) | `sqlapp-core-db2-i` | 7.4、7.5、7.6(7.4はネイティブBOOLEANなし)。それ以外のリリースは拒否 | なし。単体テストのみ | 実際のDb2 for iサーバーでは未検証。[対応範囲と制限](../sqlapp-core-db2-i/README.md)を参照。 |
| IBM Db2 for z/OS(実験的) | `sqlapp-core-db2-zos` | Db2 12、13。それ以外のリリースは拒否 | なし。単体テストのみ | 実際のDb2 for z/OSサブシステムでは未検証。機能レベルに依存する機能は、サブシステム側にそのレベルが必要。[対応範囲と制限](../sqlapp-core-db2-zos/README.md)を参照。 |
| Databricks | `sqlapp-core-databricks` | Runtime 10.4、11.3、13.3、14.1の機能プロファイル。SQL Warehouseのバージョンは別に解決 | 明示実行の`:sqlapp-core-databricks:integrationTest`をFree Edition SQL Warehouse 2026.46とJDBC 3.3.3で実施。メタデータ・XML・DDLの再作成、SQLスカラー／テーブル関数、View／FunctionのALTER、型付き転送、CRUD、ページング、制約、一括／テーブル間MERGEを検証 | Unity Catalogのみ。旧Runtimeの境界はテスト用データで確認。複数SQLのトランザクション保証、カタログをまたぐFKの自動再作成、SQL以外のルーチンは未対応。[対応範囲](../sqlapp-core-databricks/README.md)を参照。 |
 | DuckDB | `sqlapp-core-duckdb` | 1.0 (解像度のみ)、1.1、1.2、1.4 (1.5 / 2.x も) | `duckdbCompatibilityTest` (インプロセス、コンテナなし): DuckDB JDBC 1.1.3、1.2.2.0、1.4.4.0、1.5.6.0、および 2.0.0.1 とのメタデータ ラウンド トリップ。 1.0.0 は明らかに設計どおりに失敗します | 制約メタデータには 1.1+ が必要です。 DuckDB は、制約名、インデックス順序、または名前付き ENUM タイプを保持しません。 [範囲と制限](../sqlapp-core-duckdb/README.md)を参照してください。 | 
| Dr.Sum(実験的) | `sqlapp-core-drsum` | Dr.Sum Server 5.x(5.7のマニュアルから作成) | なし。テストはメモリ上の疑似JDBC接続 | Dr.Sumサーバーでは未実行。外部キー、CHECK制約など未対応の機能は近似せず拒否。[対応範囲と制限](../sqlapp-core-drsum/README.md)を参照。 |
 | Firebird | `sqlapp-core-firebird` | 2.0, 2.1, 2.5, 3.0, 5.0 | Firebird 3.0 および 5.0 テスト イメージ | Firebird 2.x の互換性は、現在のスイートのコードレベル/モジュールの範囲です。 | 
 | H2 | `sqlapp-core-h2` | 2.x と 2.x の分割以前 | モジュールレベルのH2テスト | 1.x リーダーは保存されます。現在の実エンジン バージョンの証拠はここには記録されません。 | 
 | HSQLDB | `sqlapp-core-hsql` | 2.0.0, 2.1.0, 2.2.0, 2.3.0, 2.3.4, 2.4.0 | モジュール/プロセス内テスト。 JDBC 依存関係 2.7.4 | 現在のドライバーよりも古いバージョン ブランチは互換性コードのままです。 HSQLDB 1.x はサポートされていません。リゾルバーは明示的なエラーで拒否します。 TransformのVIEW／TABLE／INCREMENTALは2.7以降が対象で、2.7.4のプロセス内実行で検証しています。DDLは非トランザクションで、行とリネージはモデルごとに公開します。[Transformガイド](../sqlapp-core-hsql/README.md#sqlapp-transform)を参照してください。 |
| HiRDB(実験的) | `sqlapp-core-hirdb` | HiRDB Version 10のみ。Version 9や今後のメジャーバージョンは選択しない | なし。サーバーやJDBCドライバーを使わず、Version 10のマニュアルから作成 | JDBCドライバーはライセンスを持つHiRDB環境から用意する。[対応範囲と制限](../sqlapp-core-hirdb/README.md)を参照。 |
 | インフォミックス | `sqlapp-core-informix` | 汎用 Informix リゾルバー | Informix 開発者データベース 14.10.FC9W1DE イメージ | 古いサーバー バージョンの境界は、個別のDialectクラスとして表現されません。 | 
 | Microsoft Access / MDB | `sqlapp-core-mdb` | UCanAccess 5.3.0 を介した汎用アクセス/MDB リゾルバー | Access 2000/2010 データベースの作成とメタデータのテストが文書化されています | 提供されたサンプルの日本語インデックス照合は、現在の Jackcess パスでは読み取り専用です。 |
 | MariaDB | `sqlapp-core-mariadb` | 10.0, 10.0.5, 10.2.0, 10.2.5, 10.2.7, 10.3.0, 10.5.0, 11.4.0, 11.5.0, 11.8.0, 12.1.0 | MariaDB 10.5、11.4、および 11.8 テスト イメージ | MariaDB は、互換性のある MySQL の動作を継承し、バージョン固有の違いをオーバーライドします。 | 
 | MySQL | `sqlapp-core-mysql` | 5.6.4, 5.6.5, 5.7, 8.0, 8.0.1, 8.4, 9.0 | MySQL 5.7、8.0、および 8.4 テスト イメージ | MySQL 9.0 は、現在リストされているコンテナーが実行されていないリゾルバー/モジュール カバレッジです。 | 
 | Oracle データベース | `sqlapp-core-oracle` | 10g, 11g, 11g R2, 12c, 18c, 19c, 21c, 23ai, 26ai | Oracle データベース Free 23ai 画像;オプションの固定された 26ai 画像 | Oracle 26ai は製品バージョン `23.26.x` を報告します。古いブランチはすべてコンテナーでテストされているわけではありません。 Dialect のサポートは、現在のテスト JDBC ドライバーがすべてのサーバー バージョンに対して認定されていることを意味するものではありません。従来のソースのドライバー/JDK/データベースの正確な組み合わせを確認してください。 | 
 | アパッチフェニックス | `sqlapp-core-phoenix` | 汎用リゾルバーと 5.3.1 フィーチャ境界 | モジュール SQL、リゾルバ、およびシーケンス ブロックのテスト | Phoenix 5.3.1 複数行 UPSERT では、依然として実際のクラスターに対する検証が必要です。 | 
 | YugabyteDB YSQL | `sqlapp-core-yugabyte` | PostgreSQL エンジン 11 および 15 ベースライン | モジュールテストとローカルコンテナ 2024.2.11.0-b36 / 2026.1.2.0-b137 | サポートされているリレーショナル互換性の範囲: スキーマの再作成、COPY/upsert、チェックポイント/再開、および競合処理が両方のベースラインで検証されています。物理/分散拡張機能およびマルチノード フェイルオーバーは除外されます。 [範囲と制限](../sqlapp-core-yugabyte/README.md)を参照してください。 | 
| CockroachDB | `sqlapp-core-cockroach` | 24.3を基準。以降のリリースは同じ基準に解決し、認識できないバージョンはエラー | シングルノードのv24.3.0とv25.4.0のコンテナで、各31件の実エンジンテスト | 以降のリリースは個別の検証が必要。[検証範囲と制限](../sqlapp-core-cockroach/README.md)を参照。 |
| AlloyDB / AlloyDB Omni | `sqlapp-core-alloydb` | PostgreSQLエンジン15、16、17 | 公式`google/alloydbomni`の15.17.0、16.8.0、17.9.0コンテナ | マネージドのGoogle Cloud AlloyDBは未検証。エンジン14以前と18以降は対象外。[使い方と検証範囲](../sqlapp-core-alloydb/README.md)を参照。 |
 | EDB Postgres アドバンスト サーバー | `sqlapp-core-edb-oracle` | EPAS 14–18 | モジュールテスト。アップストリーム PostgreSQL 14 ～ 18 コントロールは渡されましたが、EPAS は実行されませんでした | Oracle 互換製品の実験用 PostgreSQL ベースライン。 EPAS および Oracle 固有のオブジェクトは未検証です。 [範囲](../sqlapp-core-edb-oracle/README.md)を参照してください。 | 
 | Aurora PostgreSQL | `sqlapp-core-aurora-postgres` | PostgreSQL エンジン 14、15、16、17 | アップストリーム PostgreSQL 互換性マトリックス。 Aurora は実行されません | 実験的;実際の Aurora のロール/拡張機能/サービスの動作は未検証のままです。 [範囲とテスト](../sqlapp-core-aurora-postgres/README.md)を参照してください。 | 
 | Aurora MySQL | `sqlapp-core-aurora-mysql` | Aurora 3.x (MySQL 8.0) および 8.4 | 上流 MySQL 8.0.46 / 8.4.11 コンテナ。 Aurora は実行されません | 実験的; [範囲とテスト](../sqlapp-core-aurora-mysql/README.md)。 | 
 | PostgreSQL | `sqlapp-core-postgres` | 8.2 から 18 までの明示的な分岐 | PostgreSQL 14 および 18.4 テスト イメージ | 履歴ブランチは保存されますが、現在のコンテナーはメジャー リリースごとに再実行されるわけではありません。 | 
 | SAP HANA | `sqlapp-core-saphana` | プラットフォームとHANAクラウドの分割 | SAP HANA エクスプレス 2.0 (`2.00.088`) 画像 | HANA クラウド ベクトル インデックスおよびファジー検索カタログの動作には、HANA クラウド テナントが必要です。 | 
 | Google Cloud Spanner | `sqlapp-core-spanner` | 汎用 Cloud Spanner リゾルバ | Cloud Spannerエミュレータ | 検索/ベクトル インデックス、ローカリティ/ストレージ、および一部のサービス専用メタデータには、実際のサービス環境が必要です。 | 
 | SQLite | `sqlapp-core-sqlite` | 汎用 SQLite リゾルバ | Xerial SQLite JDBC を使用したファイル/インプロセス テスト | 動作は選択したドライバーに同梱された／ネイティブのSQLiteバージョンに依存します。TransformのVIEW／TABLE／INCREMENTALは3.37以降（STRICT ANY）が必要で、3.53.1で検証しています。DDL、行、リネージはまとめてロールバックします。[Transformガイド](../sqlapp-core-sqlite/README.md#sqlapp-transform)を参照してください。 |
 | マイクロソフト SQL Server | `sqlapp-core-sqlserver` | 2000, 2005, 2008/R2, 2012, 2014, 2016/SP1, 2017, 2019, 2022 | SQL Server 2017、2019、2022、および 2025 テスト イメージ | SQL Server 2025 は現在、新しい境界が追加されない限り、互換性のある実装された最新のDialectを通じて解決されます。 Transform VIEW／TABLE／INCREMENTALは2016以降に対応し、rowstore／columnstoreを選択できます。Transform実機検証は2022 CU20（16.0.4205.1）です。[SQL Serverモデル](gradle-plugin/migration-models.md#sql-server-models)を参照してください。 |
 | サイベース ASE | `sqlapp-core-sybase` | 汎用 Sybase リゾルバー | SAP ASE 16 画像 | IDENTITY の生成されたキーの伝播は、テストされた jTDS バッチ パスで意図的に拒否されます。 | 
 | Vertica | `sqlapp-core-vertica` | 7.2, 8.0, 9.0, 11.1.1, 12.0.4 | Vertica CE 25.1.0-0 画像 | 最新のサーバーは、互換性のある最新のDialectを使用します。プロジェクション、セグメンテーション、KSAFE、フレックステーブル、および外部テーブルの作業は延期されたままです。 | 


## YSQL 完了スコープ {#ysql-completion-scope}

通常のリレーショナル メタデータ/再作成および COPY/UPSERT 移行スコープは、2 つの固定 YSQL 11/15 ベースラインで実装および検証されます。最小限の Java エントリ ポイント、バージョン固有の動作テーブル、トランザクションの所有権と制限には、[統合YSQLガイド](../sqlapp-core-yugabyte/README.md) を使用します。再現可能なエンジン固有のコマンドには [統合ガイド](../sqlapp-core-dialect-test/README.md#yugabytedb-ysql-compatibility) を使用します。

最新の完全な実装実行は、2,738 の通常テスト (オプションの外部 YSQL スキップ 1 つ)、各 YSQL ベースラインの 62 ケース、および Yugabyte アセンブリに合格しました。 [スキーマ全体の受け入れ記録](compatibility-history.md#whole-schema-and-data-acceptance-on-ysql) には、その正確なコマンドとチェックが含まれています。以下のセクションには、過去のバッチ証拠が保存されています。古いカウントは、この最終スコープに置き換わることはありません。その後のドキュメントの統合は、オフライン チェッカー (654 ローカル リンクと 59 到達可能ページ)、その 4 つの単体テスト、および 2 つのモジュール README 内の 11 追加ローカル リンクに合格しました。 YSQL README Java サンプルは、既存の core/PostgreSQL/Yugabyte クラスに対して Java 21 でコンパイルされました。変更されていないデータベースのテストは繰り返されませんでした。本番データベースや外部データベースにはアクセスしませんでした。

この完了要求には、YCQL、任意の循環依存関係の再構築、自動オーナー/ACL リプレイ、シーケンスのライブ ポジション マイグレーション、マルチノード フェイルオーバー、およびパフォーマンス認定は含まれません。その後、プレースメント メタデータ/CREATE が追加されました。 [その範囲](compatibility-history.md#ysql-placement-metadata-and-create-ddl)を参照してください。これらには、個別に範囲を定めた作業と証拠が必要になります。すべての PostgreSQL 機能またはすべての YugabyteDB リリースがサポートされるという意味ではありません。

## 現在の検証ビルドの JDBC バージョン {#jdbc-versions-in-the-current-verification-build}

これらは、現在のチェックアウトにおけるテストまたは実装の依存関係です。これらは、アプリケーションがこれらのバージョンを正確に使用しなければならないという宣言ではありません。

 | データベース | 現在のビルド/テスト構成で使用される JDBC 依存関係 | 
|---|---|
| ClickHouse | `com.clickhouse:clickhouse-jdbc:0.9.8:all`を明示実行の統合テストだけで使用。アプリケーションはドライバーを用意する |
| Databricks | `com.databricks:databricks-jdbc:3.3.3`を明示実行の統合テストだけで使用。アプリケーションはドライバーを用意する |
 | DuckDB | `org.duckdb:duckdb_jdbc:2.0.0.1` | 
 | Firebird | Dialect統合テストにおける Jaybird `6.0.5`。Dialect成果物は現在 `5.0.6.java11` を使用しています | 
 | HSQLDB | `org.hsqldb:hsqldb:2.7.4` | 
 | インフォミックス | `com.ibm.informix:jdbc:15.0.1.2` | 
 | Db2 | `com.ibm.db2:jcc:12.1.4.0` | 
 | MariaDB | `org.mariadb.jdbc:mariadb-java-client:3.5.9` | 
 | MySQL | `com.mysql:mysql-connector-j:9.7.0` | 
 | Oracle | `com.oracle.database.jdbc:ojdbc11:23.26.2.0.0` | 
 | Aurora PostgreSQL | `sqlapp-core-aurora-postgres` | PostgreSQL エンジン 14、15、16、17 | アップストリーム PostgreSQL 互換性マトリックス。 Aurora は実行されません | 実験的;実際の Aurora のロール/拡張機能/サービスの動作は未検証のままです。 [範囲とテスト](../sqlapp-core-aurora-postgres/README.md)を参照してください。 | 
 | Aurora MySQL | `sqlapp-core-aurora-mysql` | Aurora 3.x (MySQL 8.0) および 8.4 | 上流 MySQL 8.0.46 / 8.4.11 コンテナ。 Aurora は実行されません | 実験的; [範囲とテスト](../sqlapp-core-aurora-mysql/README.md)。 | 
 | PostgreSQL | `org.postgresql:postgresql:42.7.11` | 
 | SAP HANA | `com.sap.cloud.db.jdbc:ngdbc:2.29.7` | 
 | Cloud Spanner | `com.google.cloud:google-cloud-spanner-jdbc:2.41.0` | 
 | SQLite | `org.xerial:sqlite-jdbc:3.53.1.0` | 
 | SQL Server | 統合テストでは Microsoft JDBC `13.4.0.jre11`。Dialect成果物は現在 `13.5.0.jre11-preview` を使用しています | 
 | サイベース ASE | 統合テストでの jTDS `1.3.1` | 
 | Vertica | `com.vertica.jdbc:vertica-jdbc:25.3.0-0` | 

この表にないドライバーは、データベース ベンダーまたは適切な互換性のあるディストリビューションから提供される必要があります。依存関係範囲のガイダンスについては、[公開された成果物と依存関係の選択](artifacts.md) を参照してください。

## 機能固有の互換性 {#feature-specific-compatibility}

データベース マトリックスは、すべての sqlapp 機能が同じ範囲をカバーすることを意味するものではありません。高度な操作を使用する前に、次の重点的な参考資料を参照してください。

- [バルク挿入および移行プロバイダーのマトリックス](data/bulk-insert.md)
- [Dialect 拡張機能の検証と制限事項](development/dialect-enhancement-continuation.md)
- [Schemaの視点](schema/viewpoints.md)
- [Gradle プラグイン タスク ガイド](gradle-plugin/README.md)

生成されたキーの処理、セットベースの移行、メタデータ カタログ、一時テーブル、UPSERT 構文、およびリース ストレージの互換性境界は、基本的なDialect解決よりも狭いです。

## リリース検証の期待 {#release-verification-expectations}

公開された各リリースについて:

1. 変更されたDialectモジュールごとに単体テストを実行します。
2. 必要な環境が利用可能な場合は、変更されたデータベースに対して実エンジン統合スイートを実行します。
3. テストされたすべてのサーバー イメージと JDBC ドライバーをリリース ノートに記録します。
4. 実行されなかった構成済みのスイートを特定します。
5. 新しいサーバーが最新の既知のDialectにフォールバックするという理由だけで、サポートされているバージョンの主張を拡大しないでください。

実稼働ユーザーは、実稼働で使用されているサーバーおよび JDBC ドライバーのバージョンと正確に一致する非実稼働インスタンスに対して、メタデータのエクスポートと生成された DDL を検証する必要があります。

## Symfowareの移行 {#symfoware-transition}

レガシー `sqlapp-core-symfoware` 成果物とパブリック Java パッケージは削除されました。ネイティブ インターフェイス データベースはサポートされなくなりました。これは、古い成果物またはクラスの利用者にとって重大な変更です。

Symfoware Server (Postgres) は、`PostgreSQL` を報告する互換性のある JDBC 接続を通じて `sqlapp-core-postgres` を使用し、`DatabaseMetaData` で実際の PostgreSQL エンジンのメジャー/マイナー バージョンを報告します。 PostgreSQL 解像度、メタデータリーダー、および SQL ファクトリーを再利用します。 PostgreSQL エンジンのバージョンを Symfoware 製品リリース (V12.x など) に置き換えないでください。ベア `Symfoware` は、ネイティブ インターフェイスと Postgres インターフェイスを安全に区別できないため、PostgreSQL エイリアスではありません。

ベンダー ドライバの識別、拡張機能、権限、スキーマの再作成可能性、および移行操作は、Symfoware に対して未検証のままです。この移行には実際の Symfoware サーバーは使用されませんでした。使用する前に、ターゲット サーバーとドライバーの組み合わせを確認してください。 PostgreSQL 単体テストでは、ベンダー互換性は確立されません。

## Derby Dialectを削除 {#removed-derby-dialect}

`sqlapp-core-derby`(パブリック Java パッケージを含む)は、ビルドも公開もされなくなりました。この成果物やクラスを使うアプリケーションにとっては互換性のない変更です。Derby は、移行元を含め、ソースとしてもターゲットとしてもサポートしません。Derby が必要な場合は、以前の sqlapp リリースを使用してください。

HiRDB も同じ変更で削除しましたが、その後、HiRDB Version 10 だけを対象とする実験的な `sqlapp-core-hirdb` モジュールとして復活しました。HiRDB サーバーでは未検証です。上の表と [HiRDB Dialect](../sqlapp-core-hirdb/README.md) を参照してください。

不明な製品に対する一般的なリゾルバー フォールバックは変更されていません。一般的なDialectを受け取っても、削除されたデータベースのサポートは確立されません。データベース固有の移行 SQL を生成または実行するためにそのフォールバックを使用しないでください。

## 変更履歴 {#change-history}

日付付きの実装・検証の記録は[互換性とデータベース検証の履歴](compatibility-history.md)に移しました。
各項目は記録した時点の状態で、後の項目で置き換えられている場合があります。
