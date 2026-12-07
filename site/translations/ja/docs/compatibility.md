# 互換性とデータベース検証マトリックス {#compatibility-and-database-verification-matrix}

このページでは、混同しやすい 3 つの事実を分けて説明します。

1. データベース ファミリにはDialect成果物が存在します。
2. リゾルバーには、そのファミリーのバージョン固有の実装が含まれています。
3. 特定のサーバー バージョンには、実際のエンジン統合テストが適用されます。

バージョン固有のクラスは、コード内で意図的な互換性動作を示します。すべての機能がその範囲内のすべてのサーバー リリースに対して実行されたことを証明するものではありません。逆に、実エンジン テストは、データベース製品の完全な機能セットではなく、そのテスト スイートのシナリオをカバーします。

このマトリックスは、2026-09-19 のリポジトリ ソースとテスト構成から監査されました。以下にリストされているテスト イメージは、このドキュメント変更の一部として再実行されませんでした。

## Java および Gradle {#java-and-gradle}

 | コンポーネント | 現在のベースライン | 互換性に関する声明 | 
|---|---|---|
 | 公開された Java 成果物 | Java 25 | ソースは Java 25 ツールチェーンを使用してコンパイルされます。コンシューマは、公開されたバイトコードと互換性のある Java 25 以降のランタイムを使用する必要があります。 | 
 | リポジトリのビルド | Gradle ラッパー 9.8.1 | これは、リリース検証用にチェックインされ、サポートされているビルド パスです。 | 
 | Gradleプラグイン | Java 25; Gradle 9.8.1 を使用してこのリポジトリでテスト済み | Gradle の互換性範囲の下位または上位はまだ確立されていません。 Gradle API コンパイルだけから推測しないでください。 | 
 | コンパニオンの例 | Java 25; Gradle ラッパー 9.8.1 | `examples/gradle/` は同じ現在のベースラインを使う独立したビルドです。 |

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
| Databricks | `sqlapp-core-databricks` | Runtime 10.4、11.3、13.3、14.1の機能プロファイル。SQL Warehouseのバージョンは別に解決 | 明示実行の`:sqlapp-core-databricks:integrationTest`をFree Edition SQL Warehouse 2026.46とJDBC 3.3.3で実施。メタデータ・XML・DDLの再作成、SQLスカラー／テーブル関数、View／FunctionのALTER、型付き転送、CRUD、ページング、制約、一括／テーブル間MERGEを検証 | Unity Catalogのみ。旧Runtimeの境界はテスト用データで確認。複数SQLのトランザクション保証、カタログをまたぐFKの自動再作成、SQL以外のルーチンは未対応。[対応範囲](../sqlapp-core-databricks/README.md)を参照。 |
 | DuckDB | `sqlapp-core-duckdb` | 1.0 (解像度のみ)、1.1、1.2、1.4 (1.5 / 2.x も) | `duckdbCompatibilityTest` (インプロセス、コンテナなし): DuckDB JDBC 1.1.3、1.2.2.0、1.4.4.0、1.5.6.0、および 2.0.0.1 とのメタデータ ラウンド トリップ。 1.0.0 は明らかに設計どおりに失敗します | 制約メタデータには 1.1+ が必要です。 DuckDB は、制約名、インデックス順序、または名前付き ENUM タイプを保持しません。 [範囲と制限](../sqlapp-core-duckdb/README.md)を参照してください。 | 
 | Firebird | `sqlapp-core-firebird` | 2.0, 2.1, 2.5, 3.0, 5.0 | Firebird 3.0 および 5.0 テスト イメージ | Firebird 2.x の互換性は、現在のスイートのコードレベル/モジュールの範囲です。 | 
 | H2 | `sqlapp-core-h2` | 2.x と 2.x の分割以前 | モジュールレベルのH2テスト | 1.x リーダーは保存されます。現在の実エンジン バージョンの証拠はここには記録されません。 | 
 | HSQLDB | `sqlapp-core-hsql` | 2.0.0, 2.1.0, 2.2.0, 2.3.0, 2.3.4, 2.4.0 | モジュール/プロセス内テスト。 JDBC 依存関係 2.7.4 | 現在のドライバーよりも古いバージョン ブランチは互換性コードのままです。 HSQLDB 1.x はサポートされていません。リゾルバーは明示的なエラーで拒否します。 | 
 | インフォミックス | `sqlapp-core-informix` | 汎用 Informix リゾルバー | Informix 開発者データベース 14.10.FC9W1DE イメージ | 古いサーバー バージョンの境界は、個別のDialectクラスとして表現されません。 | 
 | Microsoft Access / MDB | `sqlapp-core-mdb` | UCanAccess 5.3.0 を介した汎用アクセス/MDB リゾルバー | Access 2000/2010 データベースの作成とメタデータのテストが文書化されています | 提供されたサンプルの日本語インデックス照合は、現在の Jackcess パスでは読み取り専用です。 |
 | MariaDB | `sqlapp-core-mariadb` | 10.0, 10.0.5, 10.2.0, 10.2.5, 10.2.7, 10.3.0, 10.5.0, 11.4.0, 11.5.0, 11.8.0, 12.1.0 | MariaDB 10.5、11.4、および 11.8 テスト イメージ | MariaDB は、互換性のある MySQL の動作を継承し、バージョン固有の違いをオーバーライドします。 | 
 | MySQL | `sqlapp-core-mysql` | 5.6.4, 5.6.5, 5.7, 8.0, 8.0.1, 8.4, 9.0 | MySQL 5.7、8.0、および 8.4 テスト イメージ | MySQL 9.0 は、現在リストされているコンテナーが実行されていないリゾルバー/モジュール カバレッジです。 | 
 | Oracle データベース | `sqlapp-core-oracle` | 10g, 11g, 11g R2, 12c, 18c, 19c, 21c, 23ai, 26ai | Oracle データベース Free 23ai 画像;オプションの固定された 26ai 画像 | Oracle 26ai は製品バージョン `23.26.x` を報告します。古いブランチはすべてコンテナーでテストされているわけではありません。 Dialect のサポートは、現在のテスト JDBC ドライバーがすべてのサーバー バージョンに対して認定されていることを意味するものではありません。従来のソースのドライバー/JDK/データベースの正確な組み合わせを確認してください。 | 
 | アパッチフェニックス | `sqlapp-core-phoenix` | 汎用リゾルバーと 5.3.1 フィーチャ境界 | モジュール SQL、リゾルバ、およびシーケンス ブロックのテスト | Phoenix 5.3.1 複数行 UPSERT では、依然として実際のクラスターに対する検証が必要です。 | 
 | YugabyteDB YSQL | `sqlapp-core-yugabyte` | PostgreSQL エンジン 11 および 15 ベースライン | モジュールテストとローカルコンテナ 2024.2.11.0-b36 / 2026.1.2.0-b137 | サポートされているリレーショナル互換性の範囲: スキーマの再作成、COPY/upsert、チェックポイント/再開、および競合処理が両方のベースラインで検証されています。物理/分散拡張機能およびマルチノード フェイルオーバーは除外されます。 [範囲と制限](../sqlapp-core-yugabyte/README.md)を参照してください。 | 
 | EDB Postgres アドバンスト サーバー | `sqlapp-core-edb-oracle` | EPAS 14–18 | モジュールテスト。アップストリーム PostgreSQL 14 ～ 18 コントロールは渡されましたが、EPAS は実行されませんでした | Oracle 互換製品の実験用 PostgreSQL ベースライン。 EPAS および Oracle 固有のオブジェクトは未検証です。 [範囲](../sqlapp-core-edb-oracle/README.md)を参照してください。 | 
 | Aurora PostgreSQL | `sqlapp-core-aurora-postgres` | PostgreSQL エンジン 14、15、16、17 | アップストリーム PostgreSQL 互換性マトリックス。 Aurora は実行されません | 実験的;実際の Aurora のロール/拡張機能/サービスの動作は未検証のままです。 [範囲とテスト](../sqlapp-core-aurora-postgres/README.md)を参照してください。 | 
 | Aurora MySQL | `sqlapp-core-aurora-mysql` | Aurora 3.x (MySQL 8.0) および 8.4 | 上流 MySQL 8.0.46 / 8.4.11 コンテナ。 Aurora は実行されません | 実験的; [範囲とテスト](../sqlapp-core-aurora-mysql/README.md)。 | 
 | PostgreSQL | `sqlapp-core-postgres` | 8.2 から 18 までの明示的な分岐 | PostgreSQL 14 および 18.4 テスト イメージ | 履歴ブランチは保存されますが、現在のコンテナーはメジャー リリースごとに再実行されるわけではありません。 | 
 | SAP HANA | `sqlapp-core-saphana` | プラットフォームとHANAクラウドの分割 | SAP HANA エクスプレス 2.0 (`2.00.088`) 画像 | HANA クラウド ベクトル インデックスおよびファジー検索カタログの動作には、HANA クラウド テナントが必要です。 | 
 | Google Cloud Spanner | `sqlapp-core-spanner` | 汎用 Cloud Spanner リゾルバ | Cloud Spannerエミュレータ | 検索/ベクトル インデックス、ローカリティ/ストレージ、および一部のサービス専用メタデータには、実際のサービス環境が必要です。 | 
 | SQLite | `sqlapp-core-sqlite` | 汎用 SQLite リゾルバ | Xerial SQLite JDBC を使用したファイル/インプロセス テスト | サーバーのバージョンは適用されません。動作は、選択したドライバーにバンドルされている/ネイティブの SQLite バージョンにも依存します。 | 
 | マイクロソフト SQL Server | `sqlapp-core-sqlserver` | 2000, 2005, 2008/R2, 2012, 2014, 2016/SP1, 2017, 2019, 2022 | SQL Server 2017、2019、2022、および 2025 テスト イメージ | SQL Server 2025 は現在、新しい境界が追加されない限り、互換性のある実装された最新のDialectを通じて解決されます。 | 
 | サイベース ASE | `sqlapp-core-sybase` | 汎用 Sybase リゾルバー | SAP ASE 16 画像 | IDENTITY の生成されたキーの伝播は、テストされた jTDS バッチ パスで意図的に拒否されます。 | 
 | Vertica | `sqlapp-core-virtica` | 7.2, 8.0, 9.0, 11.1.1, 12.0.4 | Vertica CE 25.1.0-0 画像 | 最新のサーバーは、互換性のある最新のDialectを使用します。プロジェクション、セグメンテーション、KSAFE、フレックステーブル、および外部テーブルの作業は延期されたままです。 | 

成果物名 `sqlapp-core-virtica` は、歴史的な綴りを保持しています。

## YSQL 完了スコープ {#ysql-completion-scope}

通常のリレーショナル メタデータ/再作成および COPY/UPSERT 移行スコープは、2 つの固定 YSQL 11/15 ベースラインで実装および検証されます。最小限の Java エントリ ポイント、バージョン固有の動作テーブル、トランザクションの所有権と制限には、[統合YSQLガイド](../sqlapp-core-yugabyte/README.md) を使用します。再現可能なエンジン固有のコマンドには [統合ガイド](../sqlapp-core-dialect-test/README.md#yugabytedb-ysql-compatibility) を使用します。

最新の完全な実装実行は、2,738 の通常テスト (オプションの外部 YSQL スキップ 1 つ)、各 YSQL ベースラインの 62 ケース、および Yugabyte アセンブリに合格しました。 [スキーマ全体の受け入れ記録](#whole-schema-and-data-acceptance-on-ysql) には、その正確なコマンドとチェックが含まれています。以下のセクションには、過去のバッチ証拠が保存されています。古いカウントは、この最終スコープに置き換わることはありません。その後のドキュメントの統合は、オフライン チェッカー (654 ローカル リンクと 59 到達可能ページ)、その 4 つの単体テスト、および 2 つのモジュール README 内の 11 追加ローカル リンクに合格しました。 YSQL README Java サンプルは、既存の core/PostgreSQL/Yugabyte クラスに対して Java 21 でコンパイルされました。変更されていないデータベースのテストは繰り返されませんでした。本番データベースや外部データベースにはアクセスしませんでした。

この完了要求には、YCQL、任意の循環依存関係の再構築、自動オーナー/ACL リプレイ、シーケンスのライブ ポジション マイグレーション、マルチノード フェイルオーバー、およびパフォーマンス認定は含まれません。その後、プレースメント メタデータ/CREATE が追加されました。 [その範囲](#ysql-placement-metadata-and-create-ddl)を参照してください。これらには、個別に範囲を定めた作業と証拠が必要になります。すべての PostgreSQL 機能またはすべての YugabyteDB リリースがサポートされるという意味ではありません。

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

## Derby および HiRDB Dialectを削除 {#removed-derby-and-hirdb-dialects}

`sqlapp-core-derby` および `sqlapp-core-hirdb` (パブリック Java パッケージを含む) は、ビルドまたは公開されなくなりました。これは、これらの成果物またはクラスを使用するアプリケーションに対する重大な変更です。 Derby と HiRDB は、移行ソースを含め、ソースまたはターゲットとしてサポートされなくなりました。削除されたDialectが必要な場合は、以前の sqlapp リリースを使用してください。

不明な製品に対する一般的なリゾルバー フォールバックは変更されていません。一般的なDialectを受け取っても、削除されたデータベースのサポートは確立されません。データベース固有の移行 SQL を生成または実行するためにそのフォールバックを使用しないでください。

## 幾何学的タイプと空間値 {#geometric-types-and-spatial-values}

### 3D 幾何学的タイプを削除しました {#removed-3d-geometric-types}

`Point3D`、`Box3D`、`Lseg3D`、`Line3D`、`Path3D`、`Polygon3D`、`Circle3D`、および `ToUpperDimensionType` / `ToLowerDimensionType` インターフェイスは、2D タイプの `toUpperDimension()` とともに `com.sqlapp.data.geometry` から削除されました。これは、これらのクラスを使用するコードに対する重大な変更です。一致する列タイプを持つデータベースはありません。 PostgreSQL 組み込みの幾何学的タイプはすべて 2 次元です。 3D 座標を `GEOMETRY` 列 (`POINT Z`、`LINESTRING Z`、...) に保存します。 2D コンバータは、削除された 3D 値を受け入れなくなりました。

### 行動の変化 {#behavior-changes}

- EMPTY 値が空のコレクション メンバーを含む座標次元を失う場合、ジオメトリ テキスト出力には Z/ZM マーカーが明示的に含まれます。 GeometryCollection ディメンション宣言は再帰的にチェックされます。競合する子の宣言と座標カウントは拒否されます。ライン係数入力では、安定した軸と点間隔が選択され、2 つの有限点として安全に表現できない非有限係数または値が拒否されます。
- `GEOMETRY` / `GEOGRAPHY` 列は、テキストをあらゆるファイル形式 (CSV、JSON、YAML、Excel) の Geolatte ジオメトリに変換するようになりました。テキストは PostGIS EWKT と書かれ、WKT、EWKT、または 16 進数の EWKB と読み取られます。末尾データを含む不正な入力では、`IllegalArgumentException` が発生します。以前は、値は `String` のままで、挿入は `ClassCastException` で失敗しました。
- PostgreSQL 組み込みジオメトリ タイプは、`{A,B,C}` としての `line`、`[...]` としての `lseg`、およびオープン `path` 値を含む、PostgreSQL 入力形式で厳密に解析されます。間違った座標またはポイント数は切り捨てられずに拒否されます。
- `SpatialGeometryConversions` は、組み込みタイプと空間ジオメトリの間で変換を行います。閉じた `path` はリング `LINESTRING` になり、`circle` は 64 側の `POLYGON` になります。 `line` には同等のものがないため、拒否されます。空間ジオメトリを組み込みタイプに変換すると、その SRID が削除されます。
- データベースに保存できない値は、サイレントに変更されるのではなく、拒否されます。 MySQL および MariaDB は、Z/M 座標と `GEOMETRYCOLLECTION EMPTY` 以外の空のジオメトリを拒否します。 Oracle は空のジオメトリを拒否します。 PostGIS は、`GEOMETRYCOLLECTION EMPTY` ではなく、`POINT EMPTY` をポイントとして保存します。
- MySQL/MariaDB `LOAD DATA` は、値をエンコードできない場合でも接続を使用可能な状態に保ちます。ステートメントは (トランザクション テーブルに) 行を保存せずに失敗し、値の例外が原因です。これには、MySQL 5.7 以降が必要です。古いサーバーは以前の動作を保持します。
- 実エンジン統合テストは、`SQLAPP_TEST_POSTGIS_*`、`SQLAPP_TEST_MYSQL_*`、`SQLAPP_TEST_MARIADB_*`、`SQLAPP_TEST_SQLSERVER_*`、または `SQLAPP_TEST_ORACLE_*` (`_URL`、`_USER`、`_PASSWORD`) が設定されている場合にのみ実行されます。それらは、使い捨て容器内の PostgreSQL 16 + PostGIS 3.4、MySQL 8.4、MariaDB 11.4、SQL Server 2022 および Oracle 23 Free に対して実行されました。

## インデックススキーマの認定 {#index-schema-qualification}

`decorateSchemaName` が有効な場合、インデックスとテーブルが同じスキーマを持っている場合でも、生成された CREATE INDEX ステートメントがターゲット テーブルを修飾するようになりました。以前は、そのパスはオプションを無視し、セッション検索パスに依存していました。このオプションを無効にすると、同じスキーマのオブジェクトの非修飾名が保持されます。パブリック API と Schema XML 形式は変更されません。

PostgreSQL 10 ～ 12 テーブル メタデータ クエリは、PostgreSQL ～ 13 のみの挿入トリガーの自動バキューム設定を参照しなくなりました。 PostgreSQL 13+ は、これらのフィールドを別のバージョン固有のクエリに保持します。 Schema XML および SQL 世代の API は変更されていません。

## 外部キー SQL の生成 {#foreign-key-sql-generation}

`decorateSchemaName` を有効にすると、外部キー参照が同じスキーマ内のテーブルを修飾するようになり、テーブル/インデックス名の装飾が一致し、セッション検索パスへの依存が回避されます。このオプションを無効にすると、同じスキーマの参照は修飾されないままになります。これは、共有外部キー ファクトリを使用するDialectに影響します。 PostgreSQL SQL ファクトリー (YSQL 継承を含む) は、無効な `NONE` 構文ではなく、削除と更新の両方で `CascadeRule.None` を `NO ACTION` としてレンダリングするようになりました。パブリック API と Schema XML 形式は変更されません。

## PostgreSQL 内部トリガー {#postgresql-internal-triggers}

PostgreSQL 9.0+ メタデータリーダー (YSQL 11/15 ベースラインでも使用される) は、`pg_trigger.tgisinternal` 実装トリガーを除外するようになりました。外部キーは Schema 制約モデルに残ります。内部トリガーは、スキーマの再作成中に追加のユーザー作成の CREATE TRIGGER ステートメントとして発行されてはなりません。ユーザー定義のトリガーは引き続き使用できます。 9.0 より前のクエリは、これらのカタログがこのフラグを公開していないため、変更されません。パブリック API と Schema XML 形式は変更されていません。エクスポートされたトリガー コレクションに含まれる実装オブジェクトが少なくなる場合があります。

Catalog 境界: [PostgreSQL 9.0](https://www.postgresql.org/docs/9.0/catalog-pg-trigger.html) および [PostgreSQL 8.4](https://www.postgresql.org/docs/8.4/catalog-pg-trigger.html)。

## PostgreSQL/YSQL 更新/挿入および COPY 配列境界 {#postgresqlysql-upsert-and-copy-array-boundaries}

YSQL 11/15 によっても使用される PostgreSQL 9.5–14 ON CONFLICT SQL ファクトリは、非キー列を更新できない場合に `DO NOTHING` を発行するようになりました。したがって、競合キーのみを含むテーブルは、空の `DO UPDATE` を生成せずに繰り返し挿入できます。更新可能な列を持つテーブルは、更新パスを保持します。

共有 PostgreSQL COPY リーダーは、ネストされた Java 配列の次元を保持するようになりました。これは、数値配列値として使用されるプリミティブ バイト配列を、バイナリ配列列内のスカラー `bytea` 要素から区別します。既存のスカラー バイナリ COPY および null/空文字列の処理は保持されます。 YSQL テストは、整数行列とテキスト行列、プリミティブ バイトの smallint 配列と bytea 配列を、COPY、ステージング UPSERT、および JDBC リードバックを通じて検証します。パブリック API と構成形式は変更されません。

## PostgreSQL/YSQL トリガー発火状態 {#postgresqlysql-trigger-firing-state}

PostgreSQL 9.0+ トリガー リーダーと SQL ファクトリーは、YSQL 11/15 に継承され、再作成中に無効なトリガーと `ALWAYS`/`REPLICA` 発射モードを保持します。 CREATE の後には、必須の ALTER TABLE ステートメントが続きます。通常の有効なトリガーは、既存の単一の CREATE ステートメントを保持します。

オプションの既存の `Trigger.specifics` マップ エントリ `TRIGGER_FIRING_MODE` は、`ALWAYS` または `REPLICA` を受け入れます。 `enable=false` は無効な状態を復元します。無効な値は明示的に失敗し、特別な状態を復元するにはモデル化されたテーブル名が必要です。パブリック ファクトリ定数 `Postgres90CreateTriggerFactory.FIRING_MODE` は加算的な API です。 Schema XML は、既存のオプションのベンダー属性形式を使用します。 9.0 より前のリーダーとファクトリーは変更されていません。

TRUNCATE はイベント メタデータに保持されるようになりました。完全なトリガー定義は、WHEN 条件および行/ステートメント トリガーを再作成する権限を保持します。起動状態の構文: [PostgreSQL 9.0 ALTER TABLE](https://www.postgresql.org/docs/9.0/sql-altertable.html)。

## 部分インデックスをカバーする PostgreSQL/YSQL {#postgresqlysql-covering-partial-indexes}

CREATE INDEX は、PostgreSQL の句の順序に従って、ストレージ オプションの前に INCLUDE を発行し、WHERE を発行するようになりました。これにより、部分的なカバーインデックスの再作成が修正されました。 INCLUDE のないインデックスは、既存の順序を保持します。所有する PostgreSQL ファクトリ フックは引き続き使用可能であり、キー列の直後に実行されるようになりました。

PostgreSQL 11+ インデックス クエリは、YSQL 11/15 に継承され、B ツリー/LSM インデックスのカタログから `pg_get_expr(indpred, indrelid)` およびキー ASC/DESC フラグを含む部分述語を読み取ります。完全な CREATE INDEX ステートメントの正規表現からこれらのフィールドを推論することはなくなりました。 11 より前のメタデータ クエリと解析パスは変更されません。パブリック API、構成、または Schema XML 形式の変更は必要ありません。物理 YugabyteDB インデックス レイアウトはサポート範囲外のままです。

条項の順序: [PostgreSQL 11 CREATE INDEX](https://www.postgresql.org/docs/11/sql-createindex.html)。

## NULL 順序付けおよび PostgreSQL/YSQL 式インデックス キー {#null-ordering-and-postgresqlysql-expression-index-keys}

共有 `NullsOrder.NullsLast` 列挙型は、間違った `NULLS FIRST` ではなく `NULLS LAST` をレンダリングするようになりました。 Enum 名、パブリック API、および Schema XML 構造は変更されていません。既存の FIRST/LAST XML 往復はコア テストでカバーされます。モデル化された LAST 注文に対して生成された SQL は、意図的に正しい値に変更されます。

PostgreSQL 11+ B ツリー/LSM インデックス リーダーは、YSQL 11/15 によっても使用され、カタログ NULL 順序フラグを保持します。他のアクセス方法と 11 より前のリーダーは、既存の動作を保持します。 PostgreSQL インデックス ファクトリは、NULL 順序がモデル化されるときに明示的に ASC を発行するため、YSQL は省略された最初のキー順序を HASH として再解釈できません。 YugabyteDB の物理ハッシュ/範囲の配置はまだ互換性の範囲外です。生成されたインデックスは、モデル化された論理的な並べ替え順序を表します。

`IndexType.Function` インデックス内の未解決のキーは、引用符で囲まれた識別子名ではなく、括弧で囲まれた SQL 式として生成されます。解決されたテーブル列は、通常の識別子の引用符を保持します。テストでは `lower(label)` インデックスを再作成し、その UNIQUE の動作を検証します。カスタム照合順序と演算子クラスはこの検証の対象外です。

YSQL のデフォルト: [CREATE INDEX](https://docs.yugabyte.com/stable/api/ysql/the-sql-language/statements/ddl_create_index/)。

## PostgreSQL 15+/YSQL 15 NULLS NOT DISTINCT インデックス {#postgresql-15ysql-15-nulls-not-distinct-indexes}

PostgreSQL 15+ CREATE INDEX ファクトリは、キー/INCLUDE 句の後、ストレージ オプションと WHERE の前に `NULLS NOT DISTINCT` を発行するようになりました。以前は、UNIQUE と INDEX の間に出現し、無効な構文が生成されていました。 YSQL 15 は修正されたファクトリを継承し、そのリーダーは既存の `nullsNotDistinct` ベンダー属性の `indnullsnotdistinct` を保持します。

要求された互換性ポリシーに従って、15 より前のDialectはこの属性を無視し、通常の UNIQUE セマンティクスを維持します (複数の NULL 値が許可されます)。大文字と小文字を区別しない `true` 以外の、一意でないインデックスと値も、既存の無視動作を保持します。この修正により、新しい構成エラーやパブリック API/XML 形式の変更は発生しません。

検証では、部分的な UNIQUE インデックスをカバーします。 YSQL 15 は、再作成後に述語内の重複する NULL キーを拒否しますが、除外された行は依然として NULL を繰り返す可能性があります。 YSQL 11 はオプションを無視し、NULL キーの繰り返しを許可します。どちらのエンジンも、述語内で繰り返される非 NULL キーを拒否します。

条項の順序: [PostgreSQL 15 CREATE INDEX](https://www.postgresql.org/docs/15/sql-createindex.html)。

## PostgreSQL/YSQL INSTEAD OF トリガー メタデータ {#postgresqlysql-instead-of-trigger-metadata}

PostgreSQL 9.0+ トリガー クエリは、INSTEAD タイミング ビットを AFTER から区別するようになりました。これにより、INSTEAD OF がサポートされている PostgreSQL 9.1+ および YSQL 11/15 のビュー トリガーのメタデータが修正されます。既存の列およびビット操作は、そのようなトリガーがない 9.0 では引き続き有効です。 BEFORE/AFTER の動作と 9.0 以前のクエリは変更されません。

完全な実行可能トリガー定義は、再作成に対する権限を維持します。修正された `actionTiming` により、Schema メタデータも DDL と一致します。パブリック API、構成、または XML 形式の変更は必要ありません。検証では、自動的に更新できない UNION ALL ビューを使用し、その INSTEAD OF トリガーを再作成し、ビューを通じて INSERT、UPDATE、および DELETE をチェックします。

バージョン境界: [PostgreSQL 9.1 CREATE TRIGGER](https://www.postgresql.org/docs/9.1/sql-createtrigger.html)。

## PostgreSQL/YSQL トリガーのコメント {#postgresqlysql-trigger-comments}

従来のクエリと 9.0+ PostgreSQL トリガー クエリの両方で `obj_description(trigger_oid, 'pg_trigger')` が使用されるようになりました。 2 番目の引数は、現在のデータベースではなく、含まれているカタログを識別します。前のデータベース名引数はコメントを失う可能性があります。他のトリガーのバージョン境界は変更されません。

YSQL 11/15 によって継承された PostgreSQL CREATE TRIGGER ファクトリは、作成および起動状態の復元後に別の COMMENT ON TRIGGER ステートメントを使用してモデル化された `remarks` を復元するようになりました。トリガー名は修飾されていません。ターゲットのテーブルまたはビューは、既存のスキーマ装飾オプションに従います。識別子と SQL リテラル引用符はDialectビルダーを使用します。コメントのないオブジェクトは、既存の操作数を保持します。コメントの復元には、CREATE が完全な定義として指定されている場合を含め、モデル化されたターゲット テーブル/ビュー名が必要です。読者はすでにその名前を提供しています。パブリック API と Schema XML 形式は変更されません。

検証では、通常、無効、ALWAYS および REPLICA 状態にわたるテーブル トリガー コメントに加え、再作成された INSTEAD OF ビュー トリガーの日本語テキストとアポストロフィも対象となります。コメント検索: [PostgreSQL システム情報関数](https://www.postgresql.org/docs/15/functions-info.html)。コメント構文: [PostgreSQL COMMENT](https://www.postgresql.org/docs/15/sql-comment.html)。

## YSQL シーケンスのコメント {#ysql-sequence-comments}

YugabyteDB YSQL 11/15 シーケンス リーダーは、既存の `pg_sequence` 設定フィールドとともに `pg_catalog.obj_description(sequence_oid, 'pg_class')` を含むコメントを取得するようになりました。継承された PostgreSQL シーケンス ファクトリは、モデル化されたリマークに対してすでに COMMENT ON SEQUENCE を出力しているため、SQL 世代の変更は必要ありません。 API および Schema XML 形式は変更されません。完全なメタデータのエクスポートでは、コメントが存在する場合に追加の既存のコメント フィールドが保持されるようになりました。

実際のエンジンのラウンドトリップでは、日本語/アポストロフィのコメント、開始値と増分値、および結果の nextval 値がチェックされます。ライブ シーケンスの位置と所有権は、サポートされる再現範囲外のままです。通常の PostgreSQL シーケンス リーダーは変更されません。

## 型付き YSQL シーケンス {#typed-ysql-sequences}

YSQL 11/15 リーダーは、既存の Schema モデルの `pg_sequence.seqtypid` の `smallint`、`integer`、または `bigint` シーケンス タイプを保持します。 PostgreSQL 10+ CREATE SEQUENCE ファクトリは、Dialectによって解決された型名のエイリアスを含む、これらの型の `AS` を生成します。以前の PostgreSQL バージョンとサポートされていない型では、type 句を省略する以前の動作が維持されます。指定されていないタイプも、既存の既定の動作を保持します。

添加剤 `Postgres100CreateSequenceFactory` は、PostgreSQL 10 以降に登録されます。既存の公開署名と Schema XML 形式は変更されません。通常の PostgreSQL メタデータリーダーは変更されません。ローカルの YSQL マトリックスは、再作成後の昇順および降順の増分、境界、キャッシュ構成、nextval の結果を使用して 3 つのタイプすべてをチェックします。現在の位置と所有権は、このサポート範囲外のままです。

## YSQL シーケンスの境界と循環 {#ysql-sequence-bounds-and-cycling}

ローカルの YSQL 11/15 統合行列は、さらに、CYCLE の有無にかかわらず、完全な符号付き整数境界を使用して両方向で 3 つのシーケンス タイプすべてを再作成します。 64 ビット境界、サイクル フラグの保存、境界での nextval 動作を通じて正確なメタデータ値を検証します。サイクルは反対側の境界にラップして継続します。非サイクリングレポート SQLSTATE 2200H。これらは、CACHE 100 を使用した単一セッション チェックです。接続またはノード全体で連続した値をアサートしません。このカバレッジには、製品コード、パブリック API または Schema XML の変更は必要ありませんでした。

## PostgreSQL/YSQL スキーマ忠実度バッチ {#postgresqlysql-schema-fidelity-batch}

共有 PostgreSQL リーダーは、YSQL 11/15 および通常の PostgreSQL の次のメタデータを保存するようになりました。

- Enum ラベルは、PostgreSQL 9.1+ で `pg_enum.enumsortorder` を使用します。これには、ALTER TYPE BEFORE/AFTER で挿入された値も含まれます。 PostgreSQL 8.3 ～ 9.0 は、OID 順序を使用し、新しい列を参照しません。 enum リーダーは型コメントも保持します。
- 複数の CHECK 制約を持つドメインは 1 つの Domain オブジェクトを生成します。各式は括弧で囲まれて AND と結合され、既存の単一の `check` プロパティでの受け入れ動作と拒否動作が維持されます。この表現では、個別のドメイン制約名は保持されません。
- ドメイン/タイプのコメントは `pg_type` カタログを使用します。インデックス コメントは、3 つのインデックス クエリ生成すべてで `pg_class` を使用します。この修正には、新しいカタログ列は必要ありません。

モデル化されたドメインおよび列挙型の CREATE DOMAIN/TYPE は、注釈が存在する場合に COMMENT ON を追加するようになりました。スタンドアロン CREATE INDEX にもコメントが追加されます。テーブルの再作成は、既存のインデックス コメント パスを使用して続行されます。コメントはDialectビルダーを通じて引用されます。コメントのないオブジェクトは、以前の操作数を保持します。既存の API と Schema XML 形式は変更されません。コメント化されたオブジェクトは追加の SET_COMMENT 操作を返せるようになりました。

実際の YSQL 11/15 テストは、BEFORE/AFTER 以降の非アルファベット列挙順序、Unicode/アポストロフィのラベルとコメント、1 つのチェック内の OR による複数のドメイン チェック、数値の精度/スケール、デフォルト、および NOT NULL をカバーします。再作成されたオブジェクトを実行し、拒否されたドメイン値、NULL、重複したインデックス キーがないか SQLSTATE 23514/23502/23505 をチェックします。スタンドアロンおよびテーブルベースのインデックスの再作成では、どちらもコメントと一意性が保持されます。複合タイプの再作成は、以下の別のバッチでカバーされます。

COPY/upsert マトリックスはさらに、1 次元の UUID、数値、ブール、日付およびタイムスタンプの配列をカバーし、SQL NULL、空の配列、および NULL 要素を区別します。数値スケール、うるう日の日付、およびタイムスタンプのマイクロ秒は、COPY および実際の更新/挿入更新後にチェックされます。他の配列要素タイプと、これらの追加されたタイプの多次元バリアントは未検証のままです。

Catalog 参照: [PostgreSQL 9.1 pg_enum](https://www.postgresql.org/docs/9.1/catalog-pg-enum.html)、[PostgreSQL オブジェクト記述関数](https://www.postgresql.org/docs/15/functions-info.html#FUNCTIONS-INFO-COMMENT-TABLE)。

## 複合タイプ、ビュー、およびテーブル制約 {#composite-types-views-and-table-constraints}

PostgreSQL 複合タイプのメタデータは、完全な実行可能ファイル CREATE TYPE を `definition` に保存するようになり、pg_get_ruledef の誤った使用をタイプ OID に置き換えます。属性の順序、typmod、配列の次元、およびスキーマ修飾されたユーザー定義型参照は、pg_attribute/pg_type から読み取られます。削除された属性はクエリによって除外されます。 PostgreSQL 9.1+ は、別のクエリを使用して属性の照合順序を保持します。古いバージョンでは attcollation や pg_collation を参照することはありません。補足のモデル化された列には属性コメントが保持されます。この定義は CREATE に対して権威があります。モデル化された属性は、その内容の必須の複製ではありません。

添加剤 PostgresCreateTypeFactory は、通常の SQL 工場レジストリを通じて登録されます。利用可能な場合は `definition` を使用し、モデル化された列から単純な複合タイプを生成することもできます。タイプと属性のコメントは個別に出力されます。ビューの再作成では、既存のビュー コメントに加えて列コメントも同様に保存されます。ビューのコメントは、オブジェクト OID と pg_class カタログ ID の両方を使用して結合されます。

テーブル制約のメタデータと再作成では、CHECK、PK/UNIQUE、および FK のコメントが保存されるようになりました。 COMMENT ON CONSTRAINT は、制約名を修飾しないままにし、その所有テーブルを修飾します。列参照のない定数 CHECK 式は保持されます。外部キーはスキーマ、所有テーブル、および制約名ごとにグループ化されるため、異なるテーブル上の同じ名前がマージされません。 FK キーの位置は保持されます。 PK/UNIQUE メタデータは、物理的な列の順序ではなくコンキーの位置に従います。 PostgreSQL 8.4+ は、generate_subscripts を使用します。古いブランチは、以下で説明するgenerate_series フォールバックを使用するようになりました。

YSQL 11/15 行列は、数値の精度/位取り、2 次元テキスト配列、列挙/ドメイン参照、および列挙配列を含む引用符で囲まれた複合型を、型と属性に関する明示的な C 照合順序および Unicode/アポストロフィ コメントとともに再作成します。読み取りと再作成の間で search_path を変更し、その後複合値を評価し、完全に再作成された定義を比較し、再読み取りモデルで配列の次元をチェックします。個別のケースでは、引用符で囲まれたビュー/列のコメントとビューの結果を検証し、等しい FK 名、逆のキー位置、定数チェック、および制約コメントを持つ 2 つの親/子のペアを再作成します。拒否された挿入は、SQLSTATE 23503、23514、および 23505 をアサートします。

YSQL 11 は、サポートされていない機能エラーにより、テスト準備中に ALTER TYPE DROP ATTRIBUTE を拒否しました。その操作と実際にドロップされた属性メタデータは、この検証済みの範囲外です。クエリの除外はユニット チェックによってカバーされます。複合 ALTER、拡張機能固有の属性タイプ、および任意の複合タイプのグラフのオブジェクト間の依存関係計画は未検証のままです。既存の API、XML 形式、依存関係は変更されません。コメント付きのオブジェクトでは、追加の SET_COMMENT 操作が発生する可能性があります。変更された checkConstraints.sql リソースは、従来の CP932 テキスト エンコーディングから UTF-8 に変換されました。


## 遅延可能な外部キー {#deferrable-foreign-keys}

PostgreSQL 外部キー SQL の生成では、CREATE TABLE とスタンドアロン ALTER TABLE ADD CONSTRAINT の両方に対する Schema モデルの既存の遅延設定が保持されます。 InitiallyDeferred および InitiallyImmediate は、初期モードに続く DEFERRABLE を出力します。 NotDeferrable および設定が存在しない場合は、句を追加せずに、通常の遅延不可能なデフォルトが保持されます。 PostgreSQL 18 一時外部キー ファクトリは同じ動作を使用します。パブリック API、XML 形式、およびモジュールの依存関係は変更されていません。

この変更は外部キーに関するものです。 YugabyteDB は、遅延可能な主キーまたは UNIQUE 制約をサポートしません。それらに対するサポートは暗黙的に含まれません。セキュリティの表示/チェック オプションについては以下で説明します。 NOT VALID 制約の保持については、以下で説明します。

統合の場合は、参照された親を含む完全な Schema を読み取り、両方の初期モードを再作成し、即時チェックに戻るときに子から親への挿入、SET CONSTRAINTS DEFERRED、および SQLSTATE 23503 による拒否をチェックします。当面のケースでは、スタンドアロンの ALTER TABLE 世代を通じて FK をドロップして再作成します。スタンドアロンの TableReader を使用した最初のテスト試行では、別の参照解決の問題が明らかになりました。生成された FK が子テーブルを参照していました。以下で説明する共有リーダーの修正により、そのスタンドアロン パスもカバーされるようになりました。外部キーのみの遅延サポートについては、YugabyteDB の [ALTER TABLE リファレンス](https://docs.yugabyte.com/stable/api/ysql/the-sql-language/statements/ddl_alter_table/) を参照してください。

検証: 焦点を当てた PostgreSQL FK テスト クラスは両方のテストに合格しました。完全な PostgreSQL/YSQL/コマンド回帰は、その後、758 単体テストに合格し (オプションの外部テストが 1 つ省略されました)、81 の変更されていないプラグイン テストが再利用されました。両方のローカル YSQL 互換性タスクは、前のバッチからの複合配列修正を含め、それぞれすべての 33 ケース (合計 66) に合格しました。 Yugabyte パッケージングは合格しました。生成されたファイルは意図的に編集されず、外部/運用データベースにはアクセスされませんでした。最初の集中的な統合の試みは、上記のスタンドアロン TableReader 参照解像度の制限により失敗しました。最終的な完全な Schema テストと完全なマトリックスに合格しました。


## スタンドアロンの外部キー参照の所有権 {#standalone-foreign-key-reference-ownership}

共有 ForeignKeyConstraintReader は参照されるテーブルを構築しましたが、参照される列は切り離されたままです。カタログ/スキーマ/テーブル識別子は正しく読み取られました。 Schema を含むテーブルで使用可能な親テーブルがない場合、ReferenceColumnCollection.getTable() は所有する子テーブルにフォールバックしました。 SQL 生成では、その間違って解決されたテーブルが使用されました。これはカタログ読み取り後のモデルの所有権の問題であり、YSQL の遅延制限や SQL ファクトリの REFERENCES 句の欠落ではありません。

ヘルパーは、既に構築されている参照テーブルに参照列をアタッチします。スタンドアロン読み取りでは、正しい ID を持つ所有者が保持されます。完全な Schema が利用可能な場合、getRelatedTable() は引き続きそこから解決された正規テーブルを優先します。ヘルパーは PostgreSQL、DB2、MySQL、Oracle、H2、SQL Server およびその他のリーダーによって共有されるため、修正は PostgreSQL のみの SQL 世代の回避策ではなく、sqlapp コアに属します。パブリックの API、XML 形式、依存関係、またはベンダー バージョン境界の変更はありません。

コア回帰では、修正前の誤った親が再現され、同じ名前の子列、カタログ/スキーマ ID、複合列の順序、完全な Schema 解決および自己参照がチェックされます。ローカル YSQL 11/15 テストは、TableReader を通じて子のみを読み取り、引用符付きクロススキーマ コンポジット FK から CREATE TABLE およびスタンドアロン ADD CONSTRAINT を再作成し、それを読み戻して、SQLSTATE 23503 で孤立した挿入を拒否します。保持される参照テーブルには、参照される列のみが含まれます。これは完全な親テーブルのメタデータ スナップショットではありません。他のデータベース エンジンでは、この修正に対する新しい実際のデータベースの検証ではなく、ユニットの回帰が発生します。

2026-10-08 の最終検証: 重点的なコア リーダー テストは 2/2 に合格しました。焦点を当てたスタンドアロン TableReader ケースは、両方のローカル YSQL エンジンに渡されました。広範囲の Gradle 実行では、:sqlapp-core:test、settings.gradle に保持されているすべてのDialectモジュールの :test、:sqlapp-command:test、および :sqlapp-gradle-plugin:test が実行されました。2,677 は合格し、オプションの外部テスト 1 つがスキップされました。 :sqlapp-core-dialect-test:yugabyte11CompatibilityTest と :sqlapp-core-dialect-test:yugabyte15CompatibilityTest はそれぞれ、34 件 (合計 68) に合格しました。 :sqlapp-core-yugabyte:assemble は最新でした。最初の新しい単体テストでは、まずコンパイルに API/type の修正が必要で、実装修正の前に所有権のエラーが再現されました。すべての最終チェックに合格しました。外部データベースや運用データベースにはアクセスしておらず、生成された出力は意図的に編集されていません。


## チェックとセキュリティのオプションを表示する {#view-check-and-security-options}

PostgreSQL ビューのメタデータは、既存の Schema 詳細マップの pg_class.reloptions からの security_barrier、check_option、security_invoker を保持するようになりました。データベースから読み取られたビューは、再生成時にこれらの設定を保持するための追加の構成を必要としません。 PostgreSQL 9.2+ は reloptions を読み取ります。古いクエリでは、そのカタログ列を参照せずに、型指定された NULL プレースホルダーが保持されます。バージョン固有のファクトリーにより、9.2 の security_barrier、9.4 の check_option、および 15 の security_invoker が有効になります。 Yugabyte YSQL 11/15 は、共有コードでのベンダー チェックなしで、一致する PostgreSQL ファクトリを継承します。

サポートされているオプションが指定されていない場合、通常のステートメントのみの CREATE VIEW パスは変更されません。上級の呼び出し元は、加法定数 PostgresCreateViewFactory.SECURITY_BARRIER、CHECK_OPTION、および SECURITY_INVOKER を仕様キーとして使用できます。 Boolean 値は、大文字と外側の空白を無視して、true/false を受け入れます。 check_option はローカル/カスケードを受け入れます。無効な値と、サポートされていないターゲット バージョンに構成された既知のオプションにより、実用的な IllegalArgumentException がスローされます。セキュリティ セマンティクスは黙って破棄されるわけではありません。完全な定義 DDL は依然として権威を持っています。個別にモデル化されたオプションは追加されません。パブリック XML 形式と依存関係は変更されません。

ローカルの YSQL マトリックスは、security_barrier=true および CHECK OPTION モードの両方を使用して、ネストされた更新可能なビューを読み取り、ドロップし、再作成し、再読み取りオプションを比較し、SQLSTATE 44000 で拒否された書き込みを検証します。別のケースでは、NOLOGIN テスト ロールを作成し、YSQL で再作成された security_invoker ビューを検証します。 15 は、ベーステーブル権限 (42501) のないアクセスを拒否し、SELECT 付与後に許可します。 YSQL 11 は、通常の所有者ベースのアクセスを保持します。ロールとスキーマは独自の使い捨てテスト フィクスチャであり、後で削除されます。これらのケースでは、ロールや GRANT は移行されず、RLS ポリシーと非リークプルーフ述語評価の保証も確立されません。 NOT VALID 制約の保持については、以下で説明します。オプションと権限のセマンティクスについては、[PostgreSQL CREATE VIEW リファレンス](https://www.postgresql.org/docs/15/sql-createview.html) を参照してください。

2026-10-08 での検証: フォーカスされたビュー/クエリ単体テストは 5/5 に合格し、両方の新しい統合ケースは各 YSQL エンジンで合格しました。 :sqlapp-core-postgres:test、:sqlapp-core-yugabyte:test、:sqlapp-command:test、および:sqlapp-gradle-plugin:test の完全な実行は、842 テストに合格し、オプションの外部 YSQL テストを 1 つスキップしました。 yugabyte11CompatibilityTest と yugabyte15CompatibilityTest は両方とも、すべての 36 ケース (合計 72) に合格しました。 :sqlapp-core-yugabyte:アセンブルが成功しました。最初のユニット実行には、生成された SQL テキストではなく、定義リストを比較する 1 つのテスト アサーションがありました。その主張は修正され、最終的なスイートは可決されました。外部データベースや運用データベースにはアクセスしておらず、生成された出力は意図的に編集されていません。


## NOT VALID CHECK と外部キー制約 {#not-valid-check-and-foreign-key-constraints}

既存のメタデータリーダーは、追加公開キー PostgresConstraintOptions.NOT_VALID ("notValid") を使用して、制約仕様の pg_get_constraintdef の終端 NOT VALID 句を保持するようになりました。テキスト「NOT VALID」を含む CHECK 式は、未検証の制約として扱われません。新しいカタログ列は必要ありません。読み取りモデルはこの状態を自動的に保存します。

PostgreSQL 9.1+ 外部キーおよび 9.2+ CHECK ファクトリーはフラグをサポートします。 PostgreSQL 18 ファクトリ バリアントは、既存の強制動作を保持します。高度なオーサリングされたモデルの場合、true は NOT VALID を要求し、false は通常のデフォルトを保持します。無効なブール値とサポートされていないターゲット バージョンは、検証セマンティクスを黙って変更するのではなく、明らかに失敗します。既存の API と XML 形式は引き続き互換性があります。定数とバージョン固有のファクトリーは追加的なものであり、依存関係は変更されません。

NOT VALID は、ALTER TABLE ADD CONSTRAINT のオプションです。したがって、CREATE TABLE 生成では、マークされた CHECK/FK 制約がインライン リストから除外され、登録された制約ファクトリーが構成されて、個別の ALTER TABLE 操作が発行されます。制約コメントはこれらの操作の後に続きます。 Schema モデルは変更されず、通常の制約は前の世代のパスを保持します。未検証の制約を持つテーブルの操作リストは意図的に長くなります。

ローカルの YSQL 11/15 検証は、両方の制約に違反する行から開始され、スタンドアロン TableReader を通じて状態を読み取り、古い違反をスキャンすることなく両方の制約を削除して再生成し、新しい無効な書き込みが依然として 23514/23503 で失敗することを確認します。 VALIDATE CONSTRAINT は古い行で失敗し、その行が修復された後に成功します。再読み取りによって制約 NOT VALID がマークされなくなりました。元のモデルから空のテーブルを再作成すると、未検証の状態と Unicode/アポストロフィ制約コメントが保持されますが、新しい違反は引き続き拒否されます。 NOT VALID では、新しく制約されたテーブルに無効な行をロードすることはできません。レガシーの違反データの移行には、別個のデータ/制約実行計画が必要です。 SQL 生成では、自動検証、制約の無効化、データ修復は実行されません。

ドメインおよびパーティション固有の検証ルール、同時検証ロック、および PostgreSQL 18 の組み合わせ NOT ENFORCED/NOT VALID の実行は、このバッチによって実際のエンジンでは検証されません。 PostgreSQL 18 工場にはユニットがカバーされています。実際のエンジンのスコープは 2 つの YSQL ベースラインです。検証セマンティクスについては [PostgreSQL ALTER TABLE リファレンス](https://www.postgresql.org/docs/18/sql-altertable.html) を、CHECK サポート境界については [9.2 リリースノート](https://www.postgresql.org/docs/9.2/release-9-2.html) を参照してください。

2026-10-08 での検証: 焦点を絞った NOT VALID および制約メタデータ単体テストは 7/7 に合格し、焦点を当てた統合ケースは各ローカル YSQL エンジンに合格しました。最後の Gradle 実行は、:sqlapp-core-postgres:test、:sqlapp-core-yugabyte:test、および:sqlapp-command:test を実行しました。764 は合格しましたが、オプションの 1 つの外部 YSQL テストはスキップされました。 :sqlapp-gradle-plugin:test は、81 の合格結果を再利用しました。 yugabyte11CompatibilityTest と yugabyte15CompatibilityTest は両方とも、すべての 37 ケース (合計 74) に合格しました。 :sqlapp-core-yugabyte:assemble は最新でした。最初の統合テスト挿入スクリプトはテストを作成する前に失敗したため、最初の呼び出しでは一致するテストが見つかりませんでした。挿入は修正され、集中した最終実行は合格しました。外部/運用データベースにはアクセスしておらず、生成された出力は意図的に編集されていません。


## 外部キーアクションと履歴制約クエリ {#foreign-key-actions-and-historical-constraint-queries}

PostgreSQL 18 は、ON DELETE/ON UPDATE 句の NONE として Schema 列挙型 None を出力する別の FK ファクトリを使用しました。通常の PostgreSQL ファクトリは、その列挙型をすでに NO ACTION に変換しています。両方のファクトリーは同じ PostgreSQL ローカル アクション レンダラーを構成し、CASCADE、RESTRICT、SET、NULL、SET DEFAULT を保持し、有効な NO ACTION を生成します。パブリックの API、XML 形式やモジュールの依存関係の変更はありません。カタログ クエリのスペル RISTRICT も RESTRICT に修正されます。既存の寛容な enum パーサーは以前の r 接頭辞付きのスペルをすでに認識していたので、タイプミスだけでモデル化されたアクションが失われることはありませんでした。

FK クエリは、generate_subscripts (8.4 で導入) を無条件に使用し、FK クエリと 8.4+ 一意キー クエリの両方が、テーブル関数から先行する FROM 項目を参照しました。これには、9.3 の暗黙的な LATERAL 動作が必要です。どちらのクエリも、代わりに派生 SELECT リストで conkey を展開するようになりました。バージョン 8.4+ は、generate_subscripts を使用します。古いブランチは、array_ lower および array_upper を指定したgenerate_series を使用します。どちらも conkey の順序を保持し、FK 列は confkey 内の同じ位置とペアになります。古い PK/UNIQUE pg_depend の順序は、8.4 よりも前であっても順序キー順序を優先して削除されます。 OID は PostgreSQL 12 の前のシステム列であり、SELECT * には存在しないため、派生クエリは source.oid ASconstraint_oid を明示的に投影します。名前空間 OID は、通常のカタログ参照を保持します。バージョン固有の列や LATERAL 依存関係は古いブランチには追加されません。

単体テストでは、リゾルバーの 8.x デフォルトから現在のブランチまでの履歴クエリ選択 (8.4 関数境界を含む)、および PostgreSQL 18 までの 5 つの参照アクションすべてをカバーします。ローカル YSQL 11/15 ケースは、NULL/既定のターゲット値と 23503 の拒否を含む、すべての ON UPDATE/ON DELETE アクションを再作成して実行します。 RESTRICT による親の削除は、FK が延期と宣言されていてもすぐに拒否されます。 NO ACTION では、1 つのトランザクション内で子よりも先に親を削除し、両方の削除後にコミットすることができます。

別のローカル ケースでは、現在の各 YSQL カタログに対して 8.3、8.4、9.2、および 15 クエリ選択を強制し、逆のコンポジット PK、UNIQUE、および FK 列の順序を検証します。これにより、過去の PostgreSQL サーバーに対する実際の実行ではなく、これら 2 つのエンジン上でクエリの実行とキー ペアリングのセマンティクスが確立されます。従来のサーバーの互換性には、依然として独自のエンジン マトリックスが必要です。 PostgreSQL 18 アクション レンダリングには、新しい PostgreSQL 18 実エンジン検証ではなく、このバッチのユニット カバレッジがあります。プライマリ バージョン参照: [PostgreSQL 8.4 リリースノート](https://www.postgresql.org/docs/9.2/release-8-4.html) および [PostgreSQL 9.3 リリースノート](https://www.postgresql.org/docs/9.3/release-9-3.html)。


2026-10-08 での検証: 完全な PostgreSQL/YSQL/コマンド回帰が実行され、766 ケースに合格しましたが、オプションの 1 つの外部 YSQL テストはスキップされました。 Gradle はプラグインの結果を再利用しました (81 はケースを渡しました)。 Yugabyte アセンブルは最新でした。両方のローカル互換性タスクは、それぞれすべての 39 ケース (78 実エンジン ケース) に合格しました。初期の焦点を絞った障害により、12 以前のシステム OID プロジェクションの欠落、書き換え中に導入された不正な名前空間エイリアス、およびダイレクトリーダー テスト設定のオプションの欠落が明らかになりました。集中して完全な実行が成功する前に、すべて修正されました。外部データベースや運用データベースにはアクセスせず、生成されたファイルも手動で変更しませんでした。


## PostgreSQL 18 外部キー MATCH の生成 {#postgresql-18-foreign-key-match-generation}

PostgreSQL 18 固有の外部キー ファクトリは、古い PostgreSQL ファクトリと同様に、Schema モデルの MATCH オプションを保持するようになりました。以前は、その抽象ベース フックは MATCH 句を発行せず、MATCH FULL をデータベースのデフォルトにサイレントに変更していました。スタンドアロン ALTER TABLE およびインライン CREATE TABLE パスは、未設定のオプションを含め、PostgreSQL 8、11、15、および 18 全体でカバーされます。変更は PostgreSQL 18 SQL 世代に限定されます。メタデータリーダー、パブリック API、XML、および依存関係は変更されていません。 MATCH PARTIAL は、モデルの要求に応じて、古い工場と一貫して保持されます。 SQL レンダリング カバレッジは、そのオプションのデータベース サポートを確立しません。


2026-10-08 での検証: 新しいテストであいまいな null セッター呼び出しを修正した後、フォーカスされた外部キー ファクトリ クラスが 4 つのケースすべてに合格しました。完全な PostgreSQL、Yugabyte、コマンドおよびプラグインのリグレッションは正常に完了しました: PostgreSQL 220、Yugabyte 4 (オプションの外部テスト 1 つがスキップされました)、およびコマンド 543 のケースは合格しました。変更されていないプラグインの結果 (81 の場合) が再利用されました。この PostgreSQL 18 のみの世代変更に対して実際のデータベース テストは再実行されず、PostgreSQL 18 サーバーの実行はこのバッチでは未検証のままです。


## 制約の再作成とキーワード認識 {#constraint-recreation-and-keyword-recognition}

PostgreSQL PRIMARY KEY および UNIQUE SQL ファクトリーは、スタンドアロン ALTER TABLE およびインライン CREATE の両方で、Schema モデルの DEFERRABLE および INITIALLY IMMEDIATE/DEFERRED を保持するようになりました。 TABLE世代。 PostgreSQL 9.0 ファクトリは、この構文を古い 8.x ブランチから分離し、世代は変更されません。 PostgreSQL 18 一時ファクトリーでも設定が保存されます。 FK と一意の制約は、同じ遅延レンダラーを共有します。既存のパブリック API、XML 形式や依存関係の変更は必要ありません。 9.0 ファクトリーは付加的です。バージョン参照: [PostgreSQL 9.0 CREATE TABLE](https://www.postgresql.org/docs/9.0/sql-createtable.html)。

YSQL は、遅延 PRIMARY KEY または UNIQUE 制約ではなく、遅延外部キーを引き続きサポートします。生成された SQL は、リクエストのタイミングをサイレントに変更するのではなく、リクエストを保存します。ローカルの YSQL マトリックスは、後者の制約のサポートを主張するのではなく、データベースの 0A000 拒否を明示的にチェックします。 [YSQL CREATE TABLE](https://docs.yugabyte.com/stable/api/ysql/the-sql-language/statements/ddl_create_table/)を参照してください。

メタデータ認識では、PERIOD、WITHOUT OVERLAPS、ターミナル NOT ENFORCED 構文を検索する前に、引用符で囲まれた識別子と文字列リテラルをマスクするようになりました。 「NOT ENFORCED」を含む period_id や CHECK 式などの名前は、PostgreSQL 18 専用フラグを取得しなくなります。引用符で囲まれたピリオド列名を含む実際の時間構文は、単位範囲を保持します。ローカル YSQL 11/15 では、新しい複合 FK ケースは、テーブル パスとスタンドアロン パスの両方を介して MATCH FULL および MATCH SIMPLE を読み取り、再作成し、部分 NULL の拒否/受け入れをチェックし、CHECK リテラルがまだ適用されていることを確認します。偽のフラグなしで。 PostgreSQL 18 一時実行サーバーと履歴 PostgreSQL サーバーは、この実際のエンジン マトリックスの外に残ります。 MATCH セマンティクス参照: [PostgreSQL 18 CREATE TABLE](https://www.postgresql.org/docs/18/sql-createtable.html)。


2026-10-08 の検証: 11 に焦点を当てたユニット ケースと、各 YSQL ベースラインの 2 つの新しい実エンジン ケースが合格しました。その後の完全な回帰では、PostgreSQL 222、Yugabyte 4 およびコマンド 543 のケース (769 の実行パス) に合格しましたが、オプションの 1 つの外部 YSQL テストはスキップされました。プラグインの 81 パスケースと Yugabyte アセンブルは最新でした。両方の完全なローカル互換性タスクは、明示的にサポートされていない制約チェックを含め、それぞれ 41 ケース (82 実エンジン ケース) に合格しました。コマンド: :sqlapp-core-postgres:test、:sqlapp-core-yugabyte:test、:sqlapp-command:test、:sqlapp-gradle-plugin:test、:sqlapp-core-yugabyte:assemble、リポジトリ Gradle ラッパーを介した:sqlapp-core-dialect-test:yugabyte11CompatibilityTest および :sqlapp-core-dialect-test:yugabyte15CompatibilityTest。外部/運用データベースにはアクセスせず、生成されたファイルも手動で変更しませんでした。


## 制約、NULL の一意性、および Schema XML をカバーする {#covering-constraints-null-uniqueness-and-schema-xml}

PostgreSQL 11+ 制約メタデータは、pg_index.indnkeyatts を使用してキー位置と INCLUDE ペイロード位置を区別するようになりました。 PostgreSQL 15+ は、UNIQUE NULLS NOT DISTINCT と区別できない indnull を読み取ります。専用の 11 および 15 クエリにより、これらのカタログ フィールドが以前のブランチから除外されます。同じバージョン境界がスタンドアロンとインライン制約の生成に適用され、INCLUDE は DEFERRABLE よりも前であり、NULLS NOT DISTINCT は、PRIMARY KEY ではなく、UNIQUE に制限されます。 PostgreSQL 18 のテンポラル ファクトリは同じオプションを構成します。以前のブランチでは、既存のインデックス生成と一貫して、表現できないオプションの以前の省略が保持されます。 [PostgreSQL 15 CREATE TABLE](https://www.postgresql.org/docs/15/sql-createtable.html)を参照してください。

正規の Schema モデルは、ペイロード列をバッキング インデックスに保存します。 UniqueConstraint は、そのコレクションの既存の IncludeColumnsProperty/getIncludes ビューを公開し、スタンドアロン制約 XML およびテーブル PRIMARY KEY XML 内の既存のオプションの include 要素を永続化するようになりました。ペイロード列は、キー列から分離されたままで、等価、クローン、および差分の処理に参加します。インクルードのない既存の XML は変更されずに受け入れられます。古いバイナリは、新しく永続化された制約ペイロード メタデータを保持する保証はありません。依存関係の変更やベンダー固有のフィールドはコアに追加されませんでした。

ローカルの YSQL テストは、引用符で囲まれたペイロード名を持つ逆複合キーを読み取り、Schema XML をラウンドトリップし、PRIMARY KEY/UNIQUE テーブルとスタンドアロン UNIQUE 制約を再作成し、異なるペイロードがキーの一意性をバイパスできないことを検証します。 YSQL 11 および NULLS NOT DISTINCT での通常の NULL 特有の動作、YSQL 15 での動作をチェックします。過去の PostgreSQL エンジンと PostgreSQL 18 の時間的な組み合わせは、この実際のエンジン マトリックスの外に残ります。

別の共有修正は SchemaUtils.readXml(Reader) に対処します。最初のルート プローブは、オブジェクトの読み込み用にマークおよびリセットされた同じ BufferedReader を読み取るようになりました。以前は、基礎となる Reader を直接消費していたため、後続のロードで入力の終わりが確認される可能性がありました。集中テストでは、Unicode によるテーブル/Catalog の自動検出と通常の Schema の同等性がカバーされます。このリーダー API の XML 形式と呼び出し元の所有権の動作は変更されていません。


2026-10-09 の検証: 新しいテスト セットアップの API タイプを修正した後、焦点を当てた共通モデル/リーダー テストと PostgreSQL クエリ/ジェネレーター テストに合格しました。最初の実エンジン テストでは、Reader の自動消費バグとシリアル化を含む制約の欠落の両方が明らかになりました。現在は両方とも修正されており、焦点が当てられたケースは両方の YSQL ベースラインを通過します。次に、完全なコア/すべて保持されたDialect/コマンド/プラグイン回帰が、オプションの外部 YSQL ケース 1 つをスキップして、2,692 ケースを通過させて実行されました。プラグインの 81 ケースが実行され、Yugabyte アセンブルは最新でした。両方の完全なローカル互換性タスクは、それぞれ 42 ケース (実際のエンジンのケース 84) に合格しました。生成されたファイルは手動で変更されず、外部/運用データベースにはアクセスされませんでした。

実行されたリポジトリ Gradle ラッパー タスク: :sqlapp-core:test および含まれるすべての :sqlapp-core-{db}:test、:sqlapp-core-test:test (ソースなし)、:sqlapp-command:test、:sqlapp-gradle-plugin:test、 :sqlapp-core-yugabyte:assemble、:sqlapp-core-dialect-test:yugabyte11CompatibilityTest、および:sqlapp-core-dialect-test:yugabyte15CompatibilityTest。スコープの選択では、settings.gradle に保持されているモジュール リストを使用し、一般的な外部データベース統合タスクを除外しました。


## CHECK 継承、スタンドアロン制約コメント、および FK XML アイデンティティ {#check-inheritance-standalone-constraint-comments-and-fk-xml-identity}

PostgreSQL CHECK メタデータは、引用符で囲まれた識別子/リテラル内のテキストと一致せずに、Specifics.noInherit の端末 NO INHERIT オプションを保持するようになりました。 PostgreSQL 9.2+ 通常および PostgreSQL 18 ファクトリーは、強制および検証オプションの前にこれを保持します。以前のファクトリーでは使用できない構文が省略されていますが、不正な形式のブール値は明らかに失敗します。古いリーダーでは、新しいカタログ列の依存関係は導入されません。ローカルの YSQL ケースでは、再作成後に connoinherit と統合が検証され、無効な新しい行が引き続き失敗するかどうかがチェックされます。 YSQL で子テーブルの継承サポートを確立したり、実際の PostgreSQL サーバーでその動作をテストしたりすることはありません。参照: [PostgreSQL の継承](https://www.postgresql.org/docs/11/ddl-inherit.html)。

スタンドアロン CHECK、FK、および PRIMARY KEY/UNIQUE 生成は、注釈が存在する場合、CREATE に続いて SET_COMMENT 操作を返すようになりました。 UNIQUE/PRIMARY KEY の生成では、バッキングインデックスのコメントも復元され、XML のロード後に必要に応じてテーブルの正規インデックスからのコメントが解決されます。 ADD CONSTRAINT 列リストによって作成された新しいインデックスは制約名を使用します。異なるソースインデックス名は、存在しない宛先コメントターゲットとして使用されません。 Schema 修飾名と Unicode/アポストロフィは、SQL ビルダーによってエスケープされます。コメントを保持するには、呼び出し元は返されたすべての操作を実行する必要があります。インライン テーブルの作成では、既存のコメント フェーズが維持され、個別に追加された NOT VALID 制約のスタンドアロン コメント操作がフィルタリングされ、重複が回避されます。

統合テストでは、独立した共有 XML のバグも明らかになりました。スタンドアロン テーブルの読み取り時に、分離された FK 参照列が同じ名前のローカル列に解決される可能性があり、生成された SQL が子自体を参照し、それ以外の場合は無効な外部キー値を許可します。 XML リーダーは、参照されるテーブルが所有する参照される列を保持し、スキーマの ID と列の順序を維持しながらそれらを一緒に追加するようになりました。自己参照は正規のローカル列を再利用します。集中テストでは、同じ名前の列、逆の複合位置、引用符で囲まれたクロススキーマ名、スタンドアロンの自己参照、正規の Schema 親/自己関係がカバーされます。パブリック API と XML 形式は変更されていません。これにより、既存の XML の誤って復元された参照所有権が変更されます。ローカルの YSQL ケースは、テーブルを XML までラウンドトリップし、制約を再作成してからテーブルを再作成し、制約/インデックスのコメントを検証して、SQLSTATE 23514/23503/23505 までの CHECK/FK/ UNIQUE 違反をチェックします。

2026-10-09 の検証: 重点的な PostgreSQL 制約/メタデータ テストと共有 FK XML テストに合格しました。重点的な使い捨て YSQL 11/15 テストは、FK 違反アサーションによって明らかになった XML 所有権の欠陥を修正した後、合格しました。完全な Gradle コア/すべて保持されたDialect/コマンド/プラグインのテスト実行、Yugabyte アセンブル、および `yugabyte11CompatibilityTest` / `yugabyte15CompatibilityTest` は BUILD SUCCESSFUL で完了しました。 2,697 の通常のケースは合格し、オプションの外部 YSQL ケースは 1 つスキップされました。両方の実エンジン マトリックスはそれぞれ 43 件を通過しました (合計 86)。プラグインの 81 ケースが実行されました。アセンブルは最新でした。外部データベースや運用データベースにはアクセスせず、生成されたファイルを手動で編集することもありませんでした。 PostgreSQL の履歴/18 の動作は、実エンジンの検証ではなく単体テストでカバーされます。子テーブルの継承は、YSQL 互換性の範囲外のままです。


## 配列要素の型修飾子と小数日時精度 {#array-element-type-modifiers-and-fractional-datetime-precision}

PostgreSQL 列メタデータ クエリは、`attndims > 0` の場合に配列要素 OID を使用して、長さ、数値精度/スケール、日時/間隔精度をデコードするようになりました。スカラー列は、元のタイプ OID を引き続き使用します。既存のベース、10/11、12-17、および 18 クエリ バリアントは、バージョン固有のカタログ フィールドを保持します。新しいカタログ列、モジュールの依存関係、リゾルバー ブランチ、またはパブリック API は導入されませんでした。基本クエリは複合タイプの属性にも使用されます。これにより、ソース `numeric(12,3)[][]` の `numeric(0,0)[][]` などの無効な再生成や、`varchar(n)` 配列要素の長さの損失が修正されます。

共有 PostgreSQL 列マッパーは、タイプ ジェネレーターが期待する Schema モデルの `length` に小数日時と間隔の精度を格納するようになりました。 `scale` は数値スケールを保持します。明示的な日時精度ゼロは保持されます。これは通常の列と配列列に影響します。 XML は既存の形式のままですが、新しく読み取られたメタデータには修正された長さ/精度が含まれるようになりました。

使い捨ての YSQL 11/15 ケースは、テーブルを読み取り、Schema XML を往復し、テーブルを再生成して、配列の次元、数値の精度/位取り、varchar の長さ、およびタイムスタンプの精度をチェックします。 COPY とステージング UPSERT は、2 次元の UUID、数値、ブール値、日付、タイムスタンプ、bytea、varchar 値、SQL NULL、空の配列、および NULL 要素を移動します。 2 番目のフェーズでは、既存の行間で NULL/空/空でない値を交換し、更新と挿入をチェックします。バイナリ要素には、ゼロ、0xff、引用符、バックスラッシュ、空のバイトが含まれます。文字列には、Unicode、アポストロフィ、引用符、バックスラッシュが含まれます。単体テストでは、スカラー/配列の日時精度 0/3/6、数値のゼロ/ゼロ以外のスケール、文字長、および間隔の精度をカバーします。ドメイン メタデータと間隔フィールド修飾子は別のパスであり、この変更によって拡張されません。他の要素タイプ、任意の次元、およびデフォルト以外の配列の下限は、検証された範囲外のままです。

Catalog 参照: [pg_type 要素の OID](https://www.postgresql.org/docs/11/catalog-pg-type.html) および [pg_attribute 型修飾子/ディメンション](https://www.postgresql.org/docs/11/catalog-pg-attribute.html)。

2026-10-09 の検証: 追加されたケースでは、無効な数値配列 DDL と日付時刻精度の欠落が最初に明らかになりました。両方の欠陥は、集中テストが成功する前に修正されました。最後の Gradle 実行では、`:sqlapp-core-postgres:test`、`:sqlapp-core-yugabyte:test`、`:sqlapp-command:test`、`:sqlapp-core-yugabyte:assemble`、および両方の完全な YSQL 互換性タスクが実行されました。 BUILD SUCCESSFUL: PostgreSQL 230、Yugabyte 4 およびコマンド 543 ケースは合格 (777)、オプションの外部 YSQL ケース 1 つはスキップされました。両方の使い捨て実エンジン マトリックスは、それぞれ 44 件に合格しました (合計 88)。アセンブルは最新でした。変更されていないコア/その他のDialect/プラグイン スイートは、このバッチでは再実行されませんでした。外部データベースや運用データベースにはアクセスせず、生成されたファイルを手動で編集することもありませんでした。ベース/18 の列クエリのバリアントと間隔の精度は、歴史的な/18 の実際のエンジンでは検証されていません。互換性の制限は上記のとおりです。


## 配列ドメイン、小数精度、および引用符で囲まれた基本型 {#array-domains-fractional-precision-and-quoted-base-types}

PostgreSQL ドメイン メタデータは、基本配列の要素 OID の数値精度/位取り、文字長、日時/間隔精度を解決するようになりました。組み込み要素の名前は `format_type` から来ています。ユーザー定義名は、search_path とは関係なく、カタログ識別子を引用符で囲んで常にスキーマ修飾されます。配列サフィックスは、ドメインの配列次元内にのみ存在します。スカラー ドメインは、元の基本タイプを引き続き使用します。列リーダーとドメイン リーダーは、モデル `length` でゼロの小数精度を保持するローカル精度セレクターを共有します。数値 `scale` は分離されたままになります。既存のカタログ/バージョンの境界とDialectの解決は変更されません。

PostgreSQL ドメイン ファクトリは、組み込み型フォーマッタを介して渡すのではなく、修飾され引用符で囲まれた OTHER 基本型名を保持します。ドメイン リーダーは、`USER-DEFINED` の代わりに実際のユーザー定義の基本タイプも保持します。これは、ドメインが再作成されたときに基本型が使用可能なままであるスカラー ドメインと配列ドメインに適用されます。任意のドメイン/タイプ グラフの依存関係の順序付けは追加されません。

重点的なカバレッジには、XML ラウンド トリップと、再作成された numeric(12,3)[][]、varchar(7)[][]、timestamp(3)[][]、および timestamp(0) ドメインが含まれます。デフォルト、CHECK、NOT NULL、コメント、NULL 要素、タイムスタンプの丸め、実際の 23502/23514 の拒否がチェックされます。別のケースでは、引用符で囲まれたスキーマ内の列挙型に対してスカラー/配列ドメインが再作成され、そのスキーマが search_path 上にある間に読み取られ、引用符で囲まれた型名にドット、ラベルにアポストロフィが含まれ、デフォルト、カーディナリティ チェック、および無効な列挙型 SQLSTATE 22P02 を使用して削除後に再作成されます。ユニット SQL の生成は、既存の PostgreSQL 8.3/11/15/18 レジストリ境界と、モデル化された次元ごとに 1 つの配列サフィックスを正確にカバーします。

これらのテストでは、別の共通の問題が明らかになりました。型名の正規化により、修飾名から外側の引用符が削除され、引用符で囲まれた識別子の内容が変更されました。 `SchemaUtils.normalizeDataType` および Dialect の型一致では、エスケープされた引用符や繰り返しのスペースを含む、引用符で囲まれた修飾名が保持されるようになりました。引用符で囲まれた CHAR や列挙リテラルなどの既存の組み込み正規化は引き続きカバーされます。追加の `SchemaUtils.isQuotedQualifiedTypeName(String)` ユーティリティは、両方のパス間で引用符認識検出を共有します。既存の署名、XML 形式、構成、モジュールの依存関係は変更されません。この共有修正は、列型セッターにも適用されます。これは、PostgreSQL のみの条件ではありません。単一の非修飾引用符で囲まれた型名は、以前の正規化動作を保持します。

参照: [ドメインカタログ表現](https://www.postgresql.org/docs/11/catalog-pg-type.html) および [CREATE DOMAIN](https://www.postgresql.org/docs/11/sql-createdomain.html)。

2026-10-09 での検証: 共通の SchemaUtils/Dialect、PostgreSQL ドメイン SQL/列精度に焦点を当て、両方の使い捨て YSQL ドメイン テストに合格しました。拡張された search_path アサーションにより、修飾されていない基本タイプのメタデータが公開されました。常に修飾されたカタログ名によって問題が修正され、両方のフォーカスされたエンジンの実行が成功しました。最後の Gradle 呼び出しでは、コア/すべて保持されたDialect `test` タスク、コマンドとプラグインのテスト、Yugabyte アセンブル、および YSQL の両方の完全な互換性タスク (BUILD SUCCESSFUL) が選択されました。このバッチの最初の実行と最後の再実行を通じて、2,703 の通常のケースは合格し、オプションの 1 つの外部 YSQL ケースはスキップされました。最後の実行では、変更されていないコア/プラグインの結果が UP-TO-DATE として再利用されました。 PostgreSQL/Yugabyte/command と両方のエンジン マトリックスは、最終カタログ SQL の変更後に再度実行されました。両方の行列はそれぞれ 46 ケース (実際のエンジンのケース 92) に合格しました。アセンブルは最新でした。外部データベースや運用データベースにはアクセスせず、生成されたファイルを手動で編集することもありませんでした。過去の PostgreSQL および PostgreSQL 18 の実エンジン、任意のドメイン依存関係グラフ、間隔フィールド修飾子、および単一の非修飾引用符で囲まれた型名の正規化は、この検証済みの範囲外のままです。


## 制約のない数値と varchar、および PostgreSQL 15 数値スケール {#unconstrained-numeric-and-varchar-and-postgresql-15-numeric-scale}

PostgreSQL メタデータと SQL の生成では、配列やドメインを含む、省略された数値精度と varchar の長さが保持されるようになりました。カタログ クエリでは、-5 または人為的な 1 GiB 制限ではなく、制約のない varchar の長さ NULL が維持されます。ドメイン リーダーは、オプションの精度フィールドとして SQL NULL をゼロとして扱うのではなく保持します。 SQL 生成では、修飾子が存在しない場合、ベアの NUMERIC、DECIMAL、および VARCHAR が生成され、サーバーの制約のないセマンティクスが維持されます。

数値カタログ修飾子は、スケールを符号付き 11 ビット値としてデコードします。このデコードでは、従来の非負のスケールも保持され、新しいカタログ列は使用されません。 PostgreSQL 15 以降では、負のスケールと精度を超えるスケールが受け入れられます。タイプ名マッチングでは、15 の負のスケール NUMERIC/DECIMAL 配列も受け入れます。生成では、精度 1..1000 とスケール -1000..1000 が検証され、丸めセマンティクスを変更するのではなく、15 以前のDialectでの拡張スケールが拒否されます。明示的なゼロ以外のスケールには精度が必要です。既存のパブリック API、XML、および依存関係は変更されません。 SQL の変更は、4 つの PostgreSQL 列クエリ バージョンすべてと共有ドメイン クエリをカバーします。 PostgreSQL 互換のDialectはこれらの修正を継承します。

実際のエンジンの回帰では、Schema XML を通じてスカラー/配列の列とドメインが再作成され、その後、バルク挿入によって 1,501 桁の整数と小数点以下の桁と 40,000 文字の Unicode 文字列が格納されます。正確な値、NULL 配列要素、および制約のないカタログ修飾子をチェックします。 15 ベースラインは、数値 (2、-3) の丸め、数値 (3,5) の小数丸め、ドメインのデフォルト、およびオーバーフロー SQLSTATE 22003 もチェックします。 11 ベースラインは、負のスケールの拒否をチェックします。

参照: [PostgreSQL 15 数値型](https://www.postgresql.org/docs/15/datatype-numeric.html) および [数値型 typmod の実装](https://github.com/postgres/postgres/blob/REL_15_STABLE/src/backend/utils/adt/numeric.c)。


2026-10-09 での検証: 焦点を当てた境界ケースでは、無効な varchar 修飾子と符号付き数値スケールの損失が最初に再現されました。焦点を絞ったすべてのケースは修正後に合格しました。最後の呼び出しでは、PostgreSQL、Yugabyte およびコマンド `test` タスク、Yugabyte `assemble`、および両方の完全な YSQL 互換タスク (BUILD SUCCESSFUL) が 7 分 7 秒で実行されました。 PostgreSQL は 234 のケースに合格し、Yugabyte はオプションの外部テストを 1 つスキップして 4 に合格し、コマンドは 543 (781 の通常のパス) に合格しました。両方のエンジンはそれぞれ、すべての 48 ケースに合格しました (96 の実エンジンは合格)。パブリック API、構成、XML 形式、およびモジュールの依存関係は変更されていません。無効な数値修飾子はクリップされるのではなく、明示的に失敗するようになりました。使い捨てのローカルコンテナのみが使用されました。外部/運用データベースにはアクセスせず、生成されたファイルは手動で編集されませんでした。過去の PostgreSQL および PostgreSQL 18 の実際のエンジンは未検証のままです。 SQL/type の境界は単体テストでカバーされます。


## ビット文字列と間隔フィールドの制限 {#bit-strings-and-interval-field-restrictions}

PostgreSQL 列クエリ (サポートされているすべてのクエリ バリアント) とドメイン クエリは、-1 ではなく、省略された可変長ビット NULL を保持するようになりました。 SQL 生成は、制約なしタイプのベア VARBIT を出力します。明示的な BIT/VARBIT の長さは変更されません。タイプ マッチングでは、長さ修飾子や配列を含む、カタログのスペル BIT VARYING が認識されます。長さのない BIT は、カタログ メタデータから BIT(1) として解決されます。 Bytea の動作は変わりません。

PostgreSQL 12+ 列クエリは、すべての修飾された間隔を無制限の INTERVAL としてレポートするのではなく、間隔フィールド マスクをデコードするようになりました。歴史的な列リーダーとドメインは、これらのマスクをすでにデコードしています。 SQL 世代は、YEAR、YEAR TO MONTH、DAY TO HOUR、DAY TO MINUTE、DAY TO SECOND、を保持します。 HOUR TO MINUTE、HOUR TO SECOND、MINUTE TO SECOND および単一フィールドの制限。 YEAR のスペルが修正されました。ネイティブ PostgreSQL 間隔マッチングでは、フィールド句の後に小数精度が使用され、SQL 標準の先行精度のデフォルトはありません。明示的な小数精度 0..6 は、配列を含む INTERVAL および SECOND で終わる句に対して保持されます。

Schema の一般的な問題は他のDialectにも影響を及ぼしました。AbstractColumn は XML から間隔修飾子を省略し、オブジェクトを比較するときに間隔の長さを無視しました。列、ドメイン、TypeColumn および NamedArgument は、XML を通じて既存の長さ/スケール属性を保持するようになり、精度の変更は等価性に影響します。これは既存の XML 属性と API を使用します。修飾子のない古い XML は、値が存在しなくても読み取り可能なままです。ベンダー固有の条件はコアに追加されませんでした。 PostgreSQL の場合、長さは小数精度を表します。他のDialectでは、モデルの長さ/スケールの既存の解釈が維持されます。この修正により、これまで移行比較から省略されていた実際の間隔精度の違いが明らかになる可能性があります。

集中的なエンジン テストは、無制限の制限された固定ビット文字列、スカラーと配列の列、ドメイン、42,000 ビット値、NULL と空の配列要素、および長さの不一致エラーをカバーします。間隔カバレッジは、20 フィールド/精度宣言、スカラー/配列列、スカラー/配列ドメイン、およびデフォルト (精度のゼロと小数丸めを含む) について、Schema XML 再作成の前後の値を比較します。これらのテストでは、使い捨てのローカル YSQL 11 および 15 コンテナーを使用します。

参照: [ビット文字列型](https://www.postgresql.org/docs/15/datatype-bit.html) および [間隔フィールドと精度](https://www.postgresql.org/docs/15/datatype-datetime.html)。


2026-10-09 の検証: 再現された重点テスト - 1 ビットの可変長と間隔の損失 YEAR フィールド制限と精度ゼロ丸め。最初の共通テストでは、誤って TypeColumn をスタンドアロン XML ルートとして扱いました。型属性と引数について、型/プロシージャの所有者をラウンドトリップするように修正されました。最終的に焦点を当てた共通 XML/同等性テストと PostgreSQL ネイティブ タイプ マッチング/生成テストは合格し、両方の焦点を絞ったエンジンの実行も合格しました。最終回帰では、コアと保持されているすべてのDialect `test` タスク、コマンド/プラグイン テスト、Yugabyte アセンブル、および YSQL の完全な互換性タスク (BUILD SUCCESSFUL) が 9 分 51 秒で選択されました。結果は、スキップされたオプションの外部 YSQL ケースを 1 つ含む 2,711 の通常パスの合計であり、各エンジンでの 50 パス (100 実エンジン パス) は失敗やエラーはありませんでした。外部/運用データベースへのアクセス、モジュールの依存関係/バージョン/構成の変更、生成されたファイルの手動編集は行われませんでした。歴史的な PostgreSQL および PostgreSQL 18 は、実際のエンジンでは未検証のままです。単体テストでは、型の生成とそれらの境界でのマッチングがカバーされます。


## ルーチンの OID 分離と配列型の識別 {#routine-oid-isolation-and-array-type-identity}

PostgreSQL ルーチン タイプ ルックアップは、OID のみをキーとするプロセス全体のキャッシュを介して、可変 NamedArgument インスタンスを共有しなくなりました。各ルックアップは指定された接続を読み取り、新しい型オブジェクトを返すようになりました。そのため、引数名、方向、デフォルト、データベースローカル OID、および名前変更された型がルックアップ間でリークすることはありません。これは、キャッシュ ヒットを意図的に交換して、正しい接続/DDL の可視性を確保します。メタデータ検索のパフォーマンスはベンチマークされていません。 OID パラメーターは、JDBC ロング バインディングを通じて符号なしの 32 ビット範囲を受け入れ、OID が欠落している/範囲外である場合は、OID を含む明示的な未チェック エラーが生成されます。

typeById クエリは、要素タイプと true 配列タイプの別の配列次元を読み取ります。組み込み名は format_type を使用します。カスタム名では常に、個別に引用符で囲まれたスキーマ/型識別子を使用します。新しいバージョンのカタログ列は導入されません。配列関数の戻り値は、Schema モデルおよび XML の次元を保持するようになりました。 PostgreSQL SQL の生成では、ルーチンの引数、戻り値、およびその他の AbstractColumn/型プロパティのエントリ ポイントの配列次元が保持されます。 CREATE FUNCTION は、既存の decorateSchemaName オプションを尊重します。ルーチン ID 文字列には、最新および従来の関数、関数ファミリー、特権リーダーの配列サフィックスが含まれており、モデルが dataTypeName を省略した場合でも組み込みのフォールバックが保持されます。パブリック署名、構成、XML 属性および依存関係は変更されません。

実際のエンジンのテストでは、最初の検索を変更し、別の接続でそれを繰り返し、引用符で囲まれた列挙型の名前を変更し、再度読み取り、同じ整数 OID を持つ独立したレガシー引数を検証します。また、最大の符号なし OID を欠落型として実行します。 UUID-array および quote-enum-array の戻り値は、search_path 上のカスタム スキーマを使用して読み取られ、XML を介してラウンドトリップされ、search_path をリセットした後に再作成されます。スカラー f(uuid) および配列 f(uuid[]) オーバーロードは、個別のモデル ID を保持し、XML の再作成後に元の動作を呼び出します。

このバッチは、ルーチンの OID 型検索とネイティブ配列署名の保存をカバーします。複雑な引用符付き/デフォルト引数のトークン化、TABLE 戻り値の解析、およびプロシージャの再作成は拡張されませんでした。過去の PostgreSQL サーバーと PostgreSQL 18 は実際のエンジンに対して実行されませんでした。生成単体テストは 8.3/11/15/18 をカバーします。

参照: [pg_type](https://www.postgresql.org/docs/11/catalog-pg-type.html) および [OID 表現](https://www.postgresql.org/docs/11/datatype-oid.html)。


2026-10-09 の検証: 焦点を絞ったテストにより、可変 OID ルックアップ リーク、配列戻り/引数損失、およびスカラー/配列オーバーロード衝突が再現されました。修正された集中単体テストと 3 つの実際のエンジン ケースは両方のエンジンで合格しました。最後の回帰では、PostgreSQL/Yugabyte 単体テスト、コマンド/プラグイン テスト、Yugabyte アセンブル、および両方の完全な YSQL 互換性タスク (BUILD SUCCESSFUL) が 7 分 36 秒で実行されました。結果は、867 が通常パス、オプションの外部データベース テストが 1 つスキップされ、各ローカル YSQL エンジンで 53 がパス (106 実エンジン パス) で、失敗/エラーはゼロでした。外部データベースまたは運用データベースにはアクセスしませんでした。パブリック API、構成形式、XML 属性、または依存関係のバージョンは変更されていません。生成されたファイルは手動で編集されていません。過去の PostgreSQL および PostgreSQL 18 の実際のエンジンと、キャッシュされていないタイプ ルックアップのパフォーマンスへの影響は未検証のままです。


## 日常的なカタログ引数と実行可能ファイルの再作成 {#routine-catalog-arguments-and-executable-recreation}

PostgreSQL 8.4+ 関数リーダーは、pg_get_function_arguments をカンマで分割するのではなく、pg_proc 配列から引数の型 OID、名前、およびモードを取得するようになりました。これにより、スペース/カンマを含む引用符で囲まれた名前、名前のない引数、OUT、INOUT、VARIADIC、TABLE 出力列、およびスキーマ修飾されたカスタム配列型が保持されます。 input/INOUT/variadic 型のみがオーバーロード ID に寄与します。ゼロ入力関数は引き続き OUT および TABLE 引数を読み取ります。既定のリストは pg_get_expr で逆解析され、括弧、配列括弧、SQL 引用符、エスケープされた E 文字列、ドル引用符を考慮しながら最上位のカンマで分割されます。デフォルトは最後の N 個の入力引数に適用され、Schema 値には DEFAULT キーワードが除外されます。

PostgreSQL SQL 生成では、引数名を引用符で囲み、方向を 1 回出力し、VARIADIC と DEFAULT を保存し、RETURNS TABLE と RETURNS SETOF を再作成します。ボディドル引用符タグは有効な識別子を使用し、以前の非増分区切り文字ループを回避して衝突を越えて進みます。実行可能ファイルの定義はステートメントの生成よりも優先されます。ローカル SET 句と外部ライブラリ バインディングは、共有モデルで表現できないため、定義を通じて保持されます。既存の関数リーダーによって返される PostgreSQL 11+ プロシージャも、定義に CREATE PROCEDURE を保持します。新しいプロシージャ コレクション/API は導入されません。プロカインドに依存するブランチは、PostgreSQL 11 リーダーに残ります。

共有ルーチン モデルは、シグネチャの修飾型名のピリオドをスキーマ区切り文字として扱わなくなりました。引用符で囲まれたルーチン名の内側のドットや、既知のルーチン名が接頭辞として付けられたシグネチャも保持されます。既存のスキーマ修飾された特定の名前と null フォールバックは引き続きサポートされます。関数 XML およびプロシージャの同一性テストは、この共有修正をカバーします。パブリック署名、XML 属性、構成形式、依存関係のバージョン、またはモジュールの依存関係は変更されません。 PostgreSQL 11+ プロシージャ メタデータは、既存のベンダー固有プロパティ内に ROUTINE_KIND=PROCEDURE を追加するため、コメントと DROP 生成では XML 全体でオブジェクトの種類が保持されます。

定期的なコメントは obj_description を通じて読み取られるようになりました。 PostgreSQL 関数 DROP および COMMENT の ID は、配列や引用符で囲まれたカスタム型を含む、モデル化された入力/INOUT/可変個引数型から生成されます。 OUT 引数は除外されます。レジストリは、PostgreSQL 固有の DROP ファクトリを選択します。プロシージャメタデータは、COMMENT ON PROCEDURE および DROP PROCEDURE を使用します。古い関数コメント フィクスチャは必要な入力署名を省略していたので修正されました。引数リストの間隔は、既存の CREATE フィクスチャとの互換性を維持します。

実際のエンジンのマトリックスは 9 つの元の関数をドロップし、XML を介してモデルをラウンドトリップし、それらを再作成して、デフォルト、OUT のみ/INOUT、可変長引数、TABLE/SETOF、カスタム配列引数、およびボディドルタグが衝突するドットで囲まれた関数名を呼び出します。別のケースでは、ローカルの search_path 設定を使用してプロシージャと関数を削除して再作成し、使い捨てテーブルに対するそれらの効果を検証します。最後の拡張ケースでは、生成された DROP 操作を使用し、プロシージャー コメントを含む、XML 再作成後のルーチン コメントを検証します。すべてのオブジェクトは、finally ブロックで削除された UUID という名前のローカル コンテナー スキーマに存在します。

制限事項: 過去の PostgreSQL および PostgreSQL 18 は実際のエンジンでは検証されていません。外部 C ライブラリのロードはテストされていません。逆解析されたデフォルト式およびルーチン本体内の検索パスに依存する名前は書き換えられません。呼び出し元は解決コンテキストを保存する必要があります。集約/ウィンドウ関数の再生成、ルーチン許可、および ALTER PROCEDURE の生成は、このバッチの範囲外です。定義ベースのプロシージャは、引き続き既存の関数リーダーによって表されます。

Catalog フィールド/モード/既定のアライメントは [PostgreSQL 11 pg_proc](https://www.postgresql.org/docs/11/catalog-pg-proc.html) に従い、生成は [CREATE FUNCTION](https://www.postgresql.org/docs/11/sql-createfunction.html) に従います。


2026-10-09 での検証: TABLE タイプのレンダリングと共有修飾署名の処理を修正した後、集中したケースがローカル YSQL 11/15 に渡されました。拡張ケースでは、生成された DROP、関数/プロシージャのコメント、SET の設定と呼び出しが検証されました。最初のワイドランでは、既存のフィクスチャ内で CREATE 引数リストの空白のみが見つかりました。これは修正され、コメント フィクスチャには必要な入力署名が含まれるようになりました。後で焦点を当てたコンパイル エラーは、拡張実行が成功する前に修正されました。その後、完全な回帰がコア、保持されているすべてのDialectテスト タスク、コマンド/プラグイン テスト、Yugabyte アセンブル、および両方の完全な YSQL タスクを実行しました。7 分 48 秒で BUILD SUCCESSFUL、オプションの外部ケースが 1 つスキップされた 2,720 の通常パス、および各エンジンでの 55 パス (110 実エンジン パス)、失敗はゼロでした。

最終的なレビューでは、共有コレクションが合成 $N 名を名前のない引数に割り当てることが特定されました。 PostgreSQL メタデータは、既存のベンダー固有のプロパティに UNNAMED_ARGUMENT=true を保持するようになり、生成ではその合成名が省略されます。最後の境界ケースは、デフォルトを持つ名前のない引数、インターリーブされた OUT 引数後のデフォルト、および INOUT デフォルトをカバーします。これは、上記の完全な回帰を補足します。最終的な境界の再検証は以下に記録されます。


最終的な境界の再検証: 両方のエンジンに渡される、名前なし/インターリーブ/INOUT 既定のケース。最後の PostgreSQL ローカル変更の後、すべての通常のコア、保持されたDialect、コマンドおよびプラグイン テスト タスクに加えて Yugabyte アセンブルが再び選択され、3 つのルーチン マトリックス ケースすべてが両方のエンジンで実行されました: BUILD SUCCESSFUL は 1 分 59 秒でした。結果は、2,721 の通常パス、1 つのオプションの外部データベース ケースのスキップ、および 6 つの実エンジン マトリックス パスで、失敗/エラーはありませんでした。前述の完全な YSQL 回帰では、110 のケースがカバーされています。最後の名前のない引数ブランチは、関連性のない完全な YSQL スイートを再度繰り返すことによってではなく、焦点を当てた 6 ケースの行列で再チェックされました。外部/運用データベースにはアクセスしませんでした。生成されたファイルは手動で編集されていません。ドキュメントと意図的な関数コメント SQL フィクスチャが更新されました。パブリック署名、構成形式、XML 属性、および依存関係は変更されません。


## 通常の EXECUTE 特典往復 {#routine-execute-privilege-round-trip}

PostgreSQL ルーチン特権リーダーは、ゼロ入力関数の f() を含む完全な入力署名を常に保持するようになりました。既存の ROUTINE_KIND ベンダー プロパティの FUNCTION/PROCEDURE 種類を保持します。名前空間結合は、pg_proc オブジェクトを information_schema ルーチン スキーマに結び付けます。 PostgreSQL 11 カタログ リーダーは、prokind のバージョン固有の特権リーダー/クエリを選択します。従来のクエリにはプロカインド依存関係がありません。入力型 OID は既存の型リゾルバーを引き続き使用するため、配列およびスキーマ修飾されたカスタム型署名は正確なままです。

PostgreSQL レジストリは、SqlType.GRANT および SqlType.REVOKE とともに RoutinePrivilege をサポートするようになりました。これらの操作は、正確な署名で EXECUTE を付与/取り消し、付与時に WITH GRANT OPTION を保持します。省略された特権は、唯一のルーチン特権である EXECUTE を意味します。明示的にサポートされていない権限、DENY/競合状態、署名/権限付与の欠落、不明な種類、11 以前のプロシージャ、および PUBLIC 付与オプションは、対処可能なエラーで失敗します。名前は二重引用符をエスケープして埋め込んで引用します。 PUBLIC は SQL 受信者キーワードのままです。汎用階層フラグには PostgreSQL ルーチンの意味はなく、これらの操作には影響しません。 REVOKE は EXECUTE を削除し、PostgreSQL の既定の RESTRICT 動作を使用し、サイレントに CASCADE を追加したり、grantable をグラント オプションのみのアクションに変更したりすることはありません。

共通のエントリ ポイントは、既存のリーダーと SQL レジストリのままです。

```java
var reader = dialect.getCatalogReader().getRoutinePrivilegeReader();
var context = new com.sqlapp.data.parameter.ParametersContext();
context.put("schemaName", "app");
var privileges = reader.getAllFull(connection, context);
var registry = dialect.createSqlFactoryRegistry();
registry.getOptions().setDecorateSchemaName(true);
for (var privilege : privileges) {
    var grantOperations = registry.createSql(privilege, SqlType.GRANT);
    // Review or execute operation.getSqlText() in the intended grantor context.
}
```

これは明示的な特権操作パスです。 CREATE FUNCTION/CREATE SCHEMA は、ACL を自動的にリセットまたは再実行しません。既定の PUBLIC EXECUTE、スキーマ/タイプ USAGE、ロール メンバーシップおよび既存の付与は、引き続き有効なアクセスに影響します。メタデータには、information_schema の可視性ルールが保持されます。現在有効なロールに関係する許可のみが表示されます。これは、すべての ACL の特権ダンプではありません。付与者名はモデル/XML に保持されますが、生成された操作は呼び出し元として実行され、ロールを切り替えたり、元の付与者になりすましたりすることはありません。したがって、特定の許可チェーンを復元するには、正しい実行の役割と順序が必要です。テストでは、元の所有セッションを使用します。クロスグランター/デリゲーションチェーンの復元は未検証です。

ローカル YSQL マトリックスは、3 つのオーバーロードされたドット名関数 (ゼロ入力、uuid[]、および引用符で囲まれたカスタム enum[] と OUT)、プロシージャ、引用符で囲まれた NOLOGIN ロール、PUBLIC、および付与オプションをカバーします。 Catalog XML ラウンドトリップでは、署名、オブジェクトの種類、付与者/被付与者、付与可能性が保持されます。生成された REVOKE は、選択されたすべての許可を削除します。ロールスイッチによる実行は、SQLSTATE 42501 で拒否されます。生成された GRANT は ACL を復元し、3 つの関数すべてとプロシージャをそのロールとして実行できるようにします。別のスキーマ USAGE 許可は名前検索をサポートします。これは EXECUTE から推測されたものではありません。すべてのオブジェクトと一時的な役割は、finally ブロックで削除されます。単体テストでは、埋め込み識別子の引用符と PostgreSQL 8.3/10/11/15/18 境界もカバーします。

パブリック署名、構成形式、XML 属性および依存関係は変更されません。新しいレジストリ サポートとファクトリーは追加的であり、PostgreSQL モジュールに対してローカルです。 Yugabyte は、既存の 11/15 Dialectを通じてそれらを継承します。過去の PostgreSQL および PostgreSQL 18 の実エンジンは未検証です。 ALTER ルーチン操作と自動カタログ ACL 再生は、このバッチの外に残ります。

参照: [PostgreSQL 11 GRANT](https://www.postgresql.org/docs/11/sql-grant.html) および [REVOKE](https://www.postgresql.org/docs/11/sql-revoke.html)。メタデータの可視性は [ルーチン特権](https://www.postgresql.org/docs/15/infoschema-routine-privileges.html) に従います。


2026-10-09 での検証: 最初の集中テストにより、テスト設定の前提条件が明らかになりました (カタログレベルのリーダーは ParametersContext を使用し、汎用階層のデフォルトはルーチンにとって意味がなく、引用アサーションはスキーマ装飾オプションを明示的に設定する必要があります)。これらは最終検証前に修正されました。 4 つの焦点を当てた単体テストと特権ラウンドトリップ/実行マトリックスが両方のエンジンに渡されました。最後の回帰は、:sqlapp-core-postgres:test、:sqlapp-core-yugabyte:test、:sqlapp-command:test、:sqlapp-gradle-plugin:test、:sqlapp-core-yugabyte:assemble を実行し、両方とも完了しましたyugabyte11CompatibilityTest/yugabyte15CompatibilityTest タスク: BUILD SUCCESSFUL 7 分 50 秒。結果は、876 が通常パス、オプションの外部 YSQL テストが 1 つスキップされ、各エンジンで 57 がパス (114 実エンジン パス) で、障害/エラーはゼロでした。使い捨てのローカル YSQL コンテナのみがアクセスされました。一時スキーマ/NOLOGIN ロール オブジェクトが削除されました。外部/運用データベース、依存関係/バージョン、パブリック API 署名、構成形式は変更されず、生成されたファイルは手動で編集されませんでした。新しいルーチン特権ファクトリー/リーダーのサポートは追加的です。過去の PostgreSQL および PostgreSQL 18 の実際のエンジンとクロスグランター委任チェーンの復元は未検証のままです。


## 引数モデルのない明示的な PostgreSQL ルーチン ID {#explicit-postgresql-routine-identities-without-argument-models}

PostgreSQL および YSQL DROP および COMMENT のアイデンティティ生成では、引数コレクションが空の場合、`f(uuid[])` などの明示的な `Function.specificName` が保持されます。これにより、引数ゼロのオーバーロードを誤ってターゲットにすることなく、アイデンティティのみのモデルとその Schema XML ラウンドトリップがサポートされます。特定の名前は、モデルの関数名で始まり、その後に `(` が続き、`)` で終わる必要があります。引用符で囲まれていないモデル名と括弧内の SQL タイプの式を使用します。 Schema の装飾は、既存の SQL 工場オプションを引き続き踏襲しています。引数がモデル化される場合、OUT 引数を除き、モデル化された入力、INOUT および可変個引数型は引き続き権限を持ちます。パブリック API と Schema XML 形式は変更されません。

ユニットカバレッジ演習 PostgreSQL 8.3、11、15、18 SQL 世代。使い捨てのローカル YSQL 11 および 15 カバレッジは、引数のない 3 つのオーバーロード (UUID 配列とスキーマ修飾されたカスタム enum 配列) を作成し、XML 復元された ID のみのモデルから 2 つの配列オーバーロードを削除し、引数ゼロの関数が引き続き実行されることを確認します。この変更により、ルーチン ALTER または自動 ACL リプレイは追加されません。


## PostgreSQL および YSQL ルーチン属性の違い {#postgresql-and-ysql-routine-attribute-differences}

既存の SQL レジストリは、ルーチン属性変更の関数モデルの違いを受け入れるようになりました。

```java
Function target = original.clone()
    .setDeterministic(null).setStable(true)
    .setOnNullCall(OnNullCall.ReturnsNullOnNullInput)
    .setSqlSecurity(SqlSecurity.Invoker)
    .setRemarks(null);
List<SqlOperation> operations = registry.createSql(original.diff(target));
```

関数の違いは、ボラティリティ (IMMUTABLE、STABLE、VOLATILE)、null 入力動作、SECURITY INVOKER/DEFINER、および備考をサポートします。 null リマーク値は、`IS NULL` を使用して既存のコメントを明示的にクリアします。 null 入力またはセキュリティ属性をクリアすると、PostgreSQL デフォルト (CALLED ON NULL INPUT、SECURITY INVOKER) が選択されます。ボラティリティは既存の CREATE ジェネレーターに従います。非 null 決定フラグは IMMUTABLE または VOLATILE を選択します。それ以外の場合は、stable=true は STABLE を選択し、残りの場合は VOLATILE を選択します。 STABLEを選択すると明確な決定性が得られます。

PostgreSQL 11+ および PostgreSQL 15 ベースの YSQL プロシージャは、セキュリティとコメントの違いをサポートします。テストされた PostgreSQL 11 ベースの YSQL エンジンは ALTER PROCEDURE を拒否するため、そのDialectは SQL を返す前にセキュリティ変更を拒否します。プロシージャのコメントの相違点は引き続きサポートされます。プロシージャの変動性と null 入力属性が無効です。古い PostgreSQL Dialectはプロシージャの変更を拒否します。集計の変更には明示的な移行が必要です。

ALTER は、元のルーチンの入力 ID と既存のスキーマ装飾オプションを使用します。属性のみの変更では、実行可能定義の再生、本体の置換、ルーチンの削除、または ACL の復元は行われません。本文の変更には、以下で説明する別の検証済み置換パスが使用されます。したがって、定義ベースのルーチンは、ローカルの SET オプションや外部言語設定をリセットすることなく、これらの属性を変更できます。変更を適用した後にメタデータを再読み取り、保存されている実行可能ファイルの定義を更新します。

この属性セット以外の変更 (実行可能ファイルの定義、引数、戻り値の型、名前、スキーマ、言語、所有者およびベンダーの詳細を含む) は、操作が返される前に失敗します。ターゲット モデルのみを指定した直接 ALTER リクエストも、original.diff(ターゲット) を指定するガイダンスで失敗します。このような場合は、明示的な移行が必要です。本体の変更は、以下の検証済みのカタログ置換パスによってのみサポートされます。これは一般的な日常的な交換プランナーではありません。既存の CREATE/DROP の動作と Schema XML 形式は変更されません。新しく登録された ALTER パスは、PostgreSQL 固有の実装なしで関数の変更を残すのではなく、サポートされていない変更を明示的にします。

使い捨てのローカル YSQL 11 および 15 テストは、関数属性の変更と反転を行い、依存ビューと null 入力を実行します。これらは、OID、所有者、ACL、本体、ローカル SET オプション、およびカスタム COST の保存を主張します。手順のセキュリティは YSQL 15 でテストされています。 YSQL 11 は、機能境界とコメントの変更を検証します。ユニットカバレッジは、PostgreSQL 8.3/11/15/18 の生成、コメントの削除、変更の反転、および署名/本文の変更の拒否をチェックします。また、共有ルーチン モデルは、明示的な入力署名なしで ID を複製するときにドット付きルーチン名を保持し、差分作成時に作成されたスキーマ修飾を回避します。

属性操作については、PostgreSQL の [ALTER FUNCTION](https://www.postgresql.org/docs/11/sql-alterfunction.html) および [ALTER PROCEDURE](https://www.postgresql.org/docs/11/sql-alterprocedure.html) のリファレンスを参照してください。これらのテストでは、外部データベースや運用データベースは使用されません。


このバッチの最終回帰は、共有コア、保持されたDialect、コマンド、および Gradle プラグイン モジュールにわたる 2,731 の通常のテストに合格しました。オプションの外部データベース テストが 1 つスキップされました。両方のローカル YSQL 互換性タスクはそれぞれすべての 59 ケースに合格し (118 実エンジンは合格)、Yugabyte アセンブリは成功しました。最初にフォーカスされた YSQL 11 の実行により、サポートされていない ALTER PROCEDURE 操作が公開されました。最終バージョン固有のファクトリとテストはその境界を考慮します。運用データベースや外部データベースにはアクセスしておらず、生成されたファイルも意図的に編集されていません。


## PostgreSQL および YSQL の日常的な本体交換を確認 {#verified-postgresql-and-ysql-routine-body-replacement}

メタデータ読み取り SQL または PLpgSQL ルーチンは、既存の差分エントリ ポイントを通じてステートメントを変更できるようになりました。

```java
Function target = original.clone().setStatement("SELECT value + 10");
List<SqlOperation> operations = registry.createSql(original.diff(target));
```

PostgreSQL 8.4+ リーダーは、`pg_get_functiondef` を `POSTGRES_ROUTINE_DDL_BASE64` の下の補足ベンダー メタデータとして保持します。この値は、UTF-8 DDL をエンコードして、既存の Schema XML 固有の表現を通じて改行を保持します。 XML 形式や設定の変更は必要ありません。履歴モデルは、完全な実行可能ファイル定義をフォールバックとして使用できます。適切なカタログ定義がない PostgreSQL 8.3 モデルには、明示的な移行が必要です。

ジェネレーターは、一致するスキーマ修飾された CREATE OR REPLACE ID、SQL/PLpgSQL 言語、および元のステートメントと一致するドル引用符で囲まれた本文を検証します。終了本体区切り文字の後には、空白またはターミネータのみが許可されます。ボディの外側の空白は比較のために無視されます。内部テキストは正確なままです。本体とその区切り文字のみが置き換えられます。衝突のないドルタグがターゲットボディとして選択されます。 COST、ROWS、PARALLEL、LEAKPROOF、ローカル SET、およびカタログ DDL に存在するその他の句は、不完全なモデルから再生成されるのではなく、保持されます。ターゲットのボラティリティ、null 入力、およびセキュリティ属性は、差分が変更されていない場合も含めて、ALTER を使用して再適用されます。これにより、以前の属性のみのモデル編集が保存されたカタログ テンプレートによってリセットされるのを防ぎます。コメントの違いは、既存の別の操作を使用します。

代替の DDL は、実行可能ファイルの定義と同様に、スキーマ装飾が無効になっている場合でも、カタログの明示的なスキーマを使用します。元のモデルは、目的のターゲット データベースの新しい未変更のスナップショットである必要があります。クローンを作成してターゲットを作成します。元の本文は保存されているテンプレートと一致する必要があるため、別の本文を変更する前、または本文の変更を元に戻す前にメタデータを再読み取りします。呼び出し元の既存のトランザクション/エラー処理を使用して、返された操作を実行します。生成では、トランザクション保証やターゲット ルーチン本体の検証は行われません。

PostgreSQL 11+ およびテスト済みの PostgreSQL 15 ベースの YSQL プロシージャもこのパスを使用します。 PostgreSQL 11 ベースの YSQL プロシージャは、このパスにはサポートされていない ALTER PROCEDURE 属性ステップが必要であるため、SQL を返す前に拒否されます。外部言語バインディング、ドル引用符で囲まれた本文のない SQL 標準の解析済み本文、不一致または古いテンプレート、および ID/署名/戻り値/言語の変更には、明示的な移行が必要です。独立したカタログ スナップショットには、以下で説明するように、同じヘッダーとモデル化された本体の変更を記述することが検証された場合にのみ、定義の変更が含まれる場合があります。その他の完全な定義変更は引き続きサポートされません。補足的なテンプレートのみの違いでは、SQL は生成されません。他のベンダー固有の変更は依然として失敗します。これは、ACL、所有者、または COST 移行プランナーではありません。

使い捨てのローカル YSQL 11 および 15 テストは、Schema XML ラウンドトリップ後に SQL 関数本体を置き換え、既存の依存ビューを通じて変更された結果を検証し、本体を再読み取りして反転し、OID/owner/ACL/ローカル SET/カスタム COST の保存をアサートします。また、ドルタグの衝突を伴う複数行の PLpgSQL 本体の変更も実行されます。 YSQL 15 はさらにプロシージャ本体を置き換えて呼び出します。 YSQL 11 は機能境界をアサートします。古い PostgreSQL 実エンジンは未検証です。

保存アプローチは、PostgreSQL の [CREATE FUNCTION ルール](https://www.postgresql.org/docs/11/sql-createfunction.html) および [CREATE PROCEDURE ルール](https://www.postgresql.org/docs/15/sql-createprocedure.html) に従います。置換では、所有権と付与が保存され、他の属性は指定された定義に従います。したがって、共有ルーチン モデルが独立して表現しない属性を保持するには、保持カタログ DDL が必要です。


最終的な本体置換リグレッション: PostgreSQL、Yugabyte、コマンド、および Gradle プラグイン ユニット スイートは、オプションの外部データベース ケースを 1 つスキップして、884 テストに合格しました。両方のローカル YSQL 11/15 互換性タスクは、それぞれすべての 60 ケースに合格し (120 実エンジンは合格)、失敗やエラーはありませんでした。 Yugabyte のアセンブリも成功しました。初期の焦点を当てた障害により、ステートメント/定義のリスト表現と XML 固有の改行正規化が明らかになりました。最終的な実装と XML 回帰カバレッジは両方を考慮しています。外部/運用データベースにはアクセスしておらず、生成されたファイルも意図的に編集されていません。


## ボディの違いに対する独立したルーチンのスナップショット {#independent-routine-snapshots-for-body-differences}

ボディ差分パスは、Schema XML スナップショットを含む、オリジナルとターゲットのルーチン モデルを個別に読み取ることができるようになりました。本体の変更によって実行可能ファイル定義または補足カタログ DDL も変更される場合、両方のスナップショットで、独自のモデル化された本体を独自のカタログ定義に対して検証する必要があります。ヘッダーは、本体とそのドルタグを共通のマーカーに置き換えた後、比較されます。ターゲット実行可能ファイルの定義は、その補足カタログ DDL が両方とも存在する場合、それらとも一致する必要があります。

これらのチェックが成功すると、定義の変更は本文の変更の一部として扱われ、既存の置換ジェネレーターは元のヘッダーを保持します。これは、別途保存された実行可能定義の有無にかかわらず、SQL 関数と PLpgSQL 関数、およびサポートされる PostgreSQL/YSQL 15 プロシージャをサポートします。既知の検証済みの前後スナップショットのペアは、順方向と逆方向の両方の本体操作を、それらの操作間で再読み取りすることなく生成できます。実際のターゲットは、選択した方向の元のスナップショットと一致する必要があります。ライブドリフト検出やトランザクション実行の保証はありません。

ヘッダーの比較は、本文/タグの置換と外側の空白の正規化後に意図的に正確になります。 COST、SET、署名、言語、および本文の変更に混合されたその他のヘッダーの変更は、SQL が返される前に失敗します。カタログ ヘッダーを変更するモデル化された属性の変更であっても、独立したスナップショットを使用する場合は個別に移行する必要があります。このパスは、任意の CREATE DDL を解釈したり、無関係な定義編集をマージしたりしません。既存のクローンと編集による本文の変更では、変更されていない元のカタログ テンプレートが引き続き使用されます。

ローカルの YSQL 11/15 は、SQL/PLpgSQL 関数の状態の前後で個別に読み取りと XML ラウンドトリップをテストし、順方向および逆方向の SQL を生成し、結果のルーチンを呼び出して、OID/owner/ACL/SET/COST の保存を検証します。 YSQL 15 も、両方向の後にプロシージャを呼び出します。 YSQL 11 はそのプロシージャ境界をアサートします。本体の変更と COST または search_path の変更が混在する実際のカタログ スナップショットは拒否されます。さらに、単体テストでは、補足的な DDL と矛盾するターゲット定義が拒否され、個別の定義のない本体がカバーされます。パブリック API、構成、および Schema XML 形式は変更されていません。実装の変更は、PostgreSQL Dialectモジュールと共有ローカル YSQL テストに限定されます。


最終的なスナップショット差分回帰は、885 の通常テスト (オプションの外部データベース ケースが 1 つスキップ) およびローカル YSQL エンジンごとのすべての 61 互換性ケース (122 実エンジン パス) に合格し、失敗/エラーはありませんでした。 Yugabyte のアセンブリも成功しました。最初の実エンジンの障害は、UUID スキーマ名の数字を置き換えるテスト フィクスチャでしたが、最終的な回帰の前に修正されました。外部データベースや運用データベースにはアクセスしておらず、生成されたファイルも意図的に編集されていません。

実行された最終コマンド:

```powershell
.\gradlew.bat :sqlapp-core-postgres:test :sqlapp-core-yugabyte:test :sqlapp-command:test :sqlapp-gradle-plugin:test :sqlapp-core-yugabyte:assemble :sqlapp-core-dialect-test:yugabyte11CompatibilityTest :sqlapp-core-dialect-test:yugabyte15CompatibilityTest --continue --console=plain
```


## YSQL でのスキーマ全体とデータの受け入れ {#whole-schema-and-data-acceptance-on-ysql}

標準の Schema CREATE レジストリは、メタデータ読み取り、行を含む Schema XML シリアル化、スキーマ ドロップ、再作成、親優先 COPY および UPSERT を通じて、ローカル YSQL 11 および 15 の両方で実行されます。このフィクスチャは、非パブリック スキーマの列挙型とドメイン、シーケンス、主キー/外部キー、SQL とトリガー関数、依存ビュー、トリガー、テーブル/列のコメントを組み合わせます。データ アサーションは、Unicode とカンマ、正確な 10 進数、バイナリ データ、null 要素を含む配列、空の配列、および null 値をカバーします。再作成されたトリガー、外部キー、ドメイン チェックが実行され、復元後にメタデータが再度読み取られます。

この承認パスにより、次の 3 つの欠陥が明らかになり、修正されました。

- Schema CREATE は、宣言されたコレクション順序を保持し、各ファクトリのオプションの順序拡張を分離するようになりました。タイプとドメインは関数に先行し、次にテーブル、ビュー、トリガーに先行します。これは一般的な依存関係グラフ ソルバーではありません。
- PostgreSQL 列メタデータは、カスタム タイプ OID を修飾名に解決し、検索パス外の列挙型/ドメイン列を再作成できるようにします。既存のバージョン固有のカタログ クエリは変更されません。これは YSQL にも利益をもたらします。
- 制約列解決では、参照を解決する前に入力リストがコピーされます。以前は、XML 制約解析によりテーブル列の序数が上書きされ、暗黙のうちに行の値が失われる可能性がありました。この修正により、すべてのDialectに対して、提供されたテーブル列の自己割り当てと所有権も保持されます。

パブリック API、構成、および Schema XML 形式は変更されません。影響を受ける実装モジュールは sqlapp-core および sqlapp-core-postgres で、受け入れ範囲は sqlapp-core-dialect-test です。実機検証はYSQL 11/15を対象としています。 PostgreSQL は共有メタデータ実装を使用しますが、このバッチでは実際の PostgreSQL サーバーで個別に検証されていません。

このフィクスチャは、子行の前に親行を意図的にコピーします。任意の循環オブジェクトの依存関係、自動オーナー/ACL リプレイ、シーケンス高水位回復、YCQL、分散トポロジ、およびパフォーマンス認定は、この承認要求の対象外です。テストでは、使い捨てのローカル コンテナーと UUID スキーマのみを使用します。外部データベースや運用データベースにはアクセスしません。

最終的な受け入れ回帰は、2,738 の通常テスト (オプションの外部ケースが 1 つスキップ) および各ローカル YSQL エンジンの 62 ケース (124 の実エンジンはパス) に合格し、失敗/エラーはありませんでした。 Yugabyte のアセンブリは成功しました。集中的なテストでは、最初に CREATE 順序、カスタム列タイプ、制約 XML 行損失の修正を再現し、検証しました。生成されたファイルは意図的に編集されていません。

実行された最終コマンド:

```powershell
.\gradlew.bat :sqlapp-core:test :sqlapp-core-db2:test :sqlapp-core-firebird:test :sqlapp-core-h2:test :sqlapp-core-hsql:test :sqlapp-core-informix:test :sqlapp-core-mariadb:test :sqlapp-core-mdb:test :sqlapp-core-mysql:test :sqlapp-core-oracle:test :sqlapp-core-phoenix:test :sqlapp-core-postgres:test :sqlapp-core-yugabyte:test :sqlapp-core-saphana:test :sqlapp-core-spanner:test :sqlapp-core-sqlite:test :sqlapp-core-sqlserver:test :sqlapp-core-sybase:test :sqlapp-core-virtica:test :sqlapp-command:test :sqlapp-gradle-plugin:test :sqlapp-core-yugabyte:assemble :sqlapp-core-dialect-test:yugabyte11CompatibilityTest :sqlapp-core-dialect-test:yugabyte15CompatibilityTest --continue --console=plain
```


## YSQL プレースメント メタデータと CREATE DDL {#ysql-placement-metadata-and-create-ddl}

Yugabyte モジュールは、YSQL 11/15 の配置メタデータリーダーと CREATE ファクトリーを所有するようになりました。 TableSpace レプリカ配置 JSON と所有者、テーブル/インデックス テーブルスペース参照、明示的なコロケーション、グループ化されたハッシュ キーとレンジ キー、読み取り時のタブレット数と範囲境界は、XML および実行可能ファイル CREATE 以降も存続します。共有 Schema モデル、PostgreSQL 実装、パブリック構成エントリ ポイント、および XML 形式は変更されていません。新しい `YSQL_*` の仕様は追加的なものです。 [キー参照とターゲットのオーバーライド](../sqlapp-core-yugabyte/README.md#placement-metadata-and-create-ddl)を参照してください。

テーブル/インデックスのプロパティは `yb_table_properties` から取得されます。範囲境界は `yb_get_range_split_clause` から取得されます。 TableSpace オプションは、JSON 内のカンマで分割されるのではなく、JDBC 配列として読み取られます。主キー インデックスはテーブル ストレージを共有するため、その物理設定は仮想インデックス リレーションではなくテーブルから取得されます。配置スナップショットを含む UNIQUE 制約は、配置された一意のインデックスとそれに続く `ALTER TABLE ... UNIQUE USING INDEX` によって作成されます。これにより、独立した分割ポリシーと通常の制約のアイデンティティが保持されます。外部キーは、自己参照を含め、UNIQUE 添付ファイルの後に続きます。生成によってソース モデルが変更されることはありません。 PostgreSQL ファクトリー登録は変更されず、YSQL バージョン固有のファクトリーは、最も近い PostgreSQL 対応物を継承して、INCLUDE/NULLS NOT DISTINCT の動作を保持します。

生成された併置テーブルのパスにより、ターゲット データベースが併置されているかどうかがチェックされます。互換性のないターゲットでは明示的に失敗します。ユーザー表領域の作成には、JSON を配置する必要があります。無効な/相互に排他的な設定は、SQL を返す前に失敗します。ターゲットのリージョン/ゾーン、所有者、およびテーブルスペースが必要に応じて存在する必要があります。呼び出し元は、生成前に既存のモデル参照/仕様を編集できます。クラスターのプロビジョニングやトポロジー名の自動変換はありません。

分割数と境界は読み取り時のレイアウトを反映しており、必ずしも元の作成設定を反映しているわけではありません。ランタイム ノード/タブレット ID および個別のカスタム テーブルグループは再生されません。 SQL でパーティション化された親には DocDB ストレージがないため、これらの配置読み取りから除外されます。パーティション階層の再作成と配置は、この新しい対象範囲外のままです。自動 ALTER/移動、マルチノード配置/フェイルオーバー、およびパフォーマンスは実装の一部ではありません。

公式構文リファレンス: [CREATE TABLE](https://docs.yugabyte.com/stable/api/ysql/the-sql-language/statements/ddl_create_table/)、[CREATE INDEX](https://docs.yugabyte.com/stable/api/ysql/the-sql-language/statements/ddl_create_index/)、[CREATE TABLESPACE](https://docs.yugabyte.com/stable/api/ysql/the-sql-language/statements/ddl_create_tablespace/)。ローカル テストでは、所有されている使い捨てコンテナー、UUID スキーマ/テーブルスペース、および UUID 併置データベースのみを使用します。外部/運用データベースにはアクセスしません。

2026-10-10 での検証: YSQL 11 および 15 はそれぞれ、すべての 64 実エンジン ケースに合格しました (128 は合計で合格)。追加された 2 つのケースは、配置 XML/CREATE の再読み取り、レプリカ ポリシー、キー/分割/インデックス ストレージ、自己参照外部キーを使用した UNIQUE アタッチメント、互換性のないコロケーション ターゲット、および明示的なコロケーション オプトアウトをカバーします。 Yugabyte モジュールは、オプションの外部テストを 1 つスキップして、10 テストに合格しました。 PostgreSQL (256)、コマンド (543)、および Gradle プラグイン (81) のテスト タスクは最新でした。保持される結果には失敗/エラーはありません。組み立ては成功しました。最初のフォーカスされた実行では、この最後の実行の前に、プライマリ インデックス ストレージ、TABLESPACE OWNER 構文、範囲 ASC のデフォルト、および UNIQUE バッキング インデックス作成の問題が公開され、解決されました。

```powershell
.\gradlew.bat :sqlapp-core-postgres:test :sqlapp-core-yugabyte:test :sqlapp-command:test :sqlapp-gradle-plugin:test :sqlapp-core-yugabyte:assemble :sqlapp-core-dialect-test:yugabyte11CompatibilityTest :sqlapp-core-dialect-test:yugabyte15CompatibilityTest --continue --console=plain
```

## YSQL フォローアップ バックログ {#ysql-follow-up-backlog}

2026-10-10に記録されました。合意された YSQL 11/15 の実装範囲は完了しました。以下は将来の個別の作業であり、その範囲のブロッカーをリリースするものではありません。検証されたベースラインは、文書化された 2 つの単一ノード コンテナー ビルドのままです。

- マルチノード認定: リージョン/ゾーンのレプリカとリーダーの配置、ノードの損失/フェイルオーバー、トランザクションの再試行、および持続的な COPY/UPSERT ワークロードを検証します。分散パフォーマンスや可用性の保証を主張する前に、トポロジ、ビルド バージョン、障害シナリオ、測定結果を記録します。
- ターゲット配置マッピング: オプションで、ソース クラウド/リージョン/ゾーン、テーブルスペース、および所有者名を明示的なターゲット ポリシーにマッピングします。既存の直接の Schema/Specifics 編集パスを保持し、あいまいなマッピングを拒否します。
- 既存のオブジェクトの配置変更: サポートされているバージョン境界、運用への影響、障害回復、および変更後の検証を含め、CREATE とは別に ALTER/再パーティションまたはデータ移動を計画します。
- 高度なストレージ再作成: SQL パーティション階層/配置およびカスタム テーブルグループ/コロケーション グループを調査します。ランタイム ノード/タブレット ID は、移植可能なスキーマ設定になってはなりません。
- より広範な互換性認定: 必要に応じて、固定された YSQL 11/15 ビルドを超えてリリース範囲を拡大します。自動 ACL/所有者リプレイおよびトランザクション DDL 保証には、独自の設計と検証が必要です。

個別に選択した範囲と受け入れ基準を使用して再開します。このバックログには、外部データベースまたは運用データベースへのアクセスは含まれません。

## CockroachDB専用のDialect {#cockroachdb-dedicated-dialect}

`sqlapp-core-cockroach`、サービスおよび JPMS の登録、パブリケーションの集約、および CockroachDB 24.3+ の専用リリース解決を追加しました。 PostgreSQL JDBC 製品ラベルは、リリース バナーを使用して曖昧さを解消します。共有コアの実装や Schema XML 形式の変更は必要ありません。

専用リーダーは、完全な CREATE 定義と補足モデルのメタデータを保存します。テーブル、制約、インデックス、ビュー、シーケンス、列挙型、および SQL/PLpgSQL 関数は、標準の Schema XML/CREATE パスを往復します。関数オーバーロード ID は、ランタイム OID ではなく引数のシグネチャを使用します。再作成では、両方の認定リリースでこれらの ID が保持されます。 COPY は、所有トランザクションのロールバックを使用して PostgreSQL ストリーミングを再利用します。 UPSERT は、共有キー プランニングと ON CONFLICT による JDBC バッチ処理を使用し、サポートされていない PostgreSQL CTAS WITH NO DATA ステージング パスを回避します。 SQLSTATE 40001 は、消費された入力ストリームを再生せずに表示されたままになります。

実施された資格:

```shell
./gradlew :sqlapp-core-cockroach:test :sqlapp-core-cockroach:assemble :sqlapp-core-cockroach:generatePomFileForMavenJavaPublication :sqlapp-core-dialect-test:cockroachCompatibilityTest --continue --console=plain
```

結果: 所有するローカル `cockroachdb/cockroach:v24.3.0` および `cockroachdb/cockroach:v25.4.0` コンテナー上の **ベースラインごとの 7 モジュール テストと 16 実エンジン テスト (32 実エンジン パス)**。対象範囲には、型付き Unicode、UUID、バイナリ、10 進数、JSON、組み込み配列 COPY/UPSERT が含まれます。隠しキー、ハッシュ シャーディング/ファミリー、列挙型エスケープ、関数のオーバーロード、アトミック エラー、呼び出し元のロールバック、シリアル化の失敗、チェックポイント/再開、チャンク ロード。外部データベースまたは運用データベースにはアクセスしませんでした。アセンブリと公開 POM の生成が成功しました。成果物の座標、必要な出版メタデータ、コア/PostgreSQL の依存関係がチェックされました。ドキュメントの検証では、659 のローカル リンクと 59 の到達可能なページに加え、4 つのチェッカー テストに合格しました。

回帰コマンド:

```shell
./gradlew :sqlapp-core-cockroach:assemble :sqlapp-core-cockroach:test :sqlapp-core-postgres:test :sqlapp-core-yugabyte:test :sqlapp-command:test :sqlapp-gradle-plugin:test :sqlapp-core-dialect-test:yugabyteCompatibilityTest --continue --console=plain
```

結果: YSQL 11/15 はそれぞれ、再び 64 の実エンジン ケースに合格しました (**128 がパスします**)。 PostgreSQL (256)、Yugabyte (10 とオプションの外部スキップ 1 つ)、コマンド (543)、および Gradle プラグイン (81) モジュールの結果は、最新のタスクを通じて引き続き成功しました。ゴキブリ モジュール テストは 7 つのケースに合格しました。関数のアイデンティティを引数のシグネチャに切り替えた後、アセンブリと完全な Cockroach 行列が正常に再実行されました (各画像の 16 のケース)。外部データベースのテストは実行されませんでした。この認定によってステージングされた生成された成果物はありません。

### CockroachDB フォローアップ バックログ {#cockroachdb-follow-up-backlog}

- マルチノードのフェイルオーバー、競合、トランザクション全体の再試行、およびパフォーマンス。
- クロストポロジリージョンマッピング、任意のゾーン構成、およびマルチリージョンランタイム認定。
- ACL/オーナーリプレイ、プロシージャ/トリガー/ドメイン/マテリアライズドビュー、およびより広範なカタログカバレッジ。 high-water と enum 以外の型の配列をシーケンスします。
- 高度な ALTER/diff およびクロスオブジェクト依存関係計画、周期的な外部キー再作成、およびトランザクション DDL 保証。現在サポートされている通常のモデル化された変更については、次の ALTER/DROP 認定を参照してください。
- 2 つの固定された単一ノード イメージを超える追加のリリース資格。

[モジュールの使用法と境界](../sqlapp-core-cockroach/README.md)を参照してください。

## CockroachDB ALTER、DROP、Schema の違い {#cockroachdb-alter-drop-and-schema-differences}

専用の 24.3+ レジストリは、変更された Schema、テーブル、インデックス、関数、ビュー、列挙型およびシーケンス オブジェクトを専用の ALTER ファクトリーにマップするようになりました。パブリック エントリ ポイントと Schema XML は変更されません。 CREATE は依然として完全なカタログ定義を好みます。テーブル ALTER はモデル化されたコンポーネントを消費しますが、関数とビューの置換は完全なターゲット定義を消費します。

修飾された変更: 通常の列の追加/ドロップ/型/デフォルト/NULL 可能性と引用符で囲まれた名前の変更、テーブルの名前変更、CHECK/UNIQUE/FK 制約、テーブル スコープのインデックスの置換/ドロップ/STORING、テーブル/列/インデックスのコメントとコメントのクリア、正確な関数のオーバーロードの置換/ドロップ、依存ビューの置換、順序付き列挙型の追加とラベルの名前変更、再起動なしのシーケンス構成、および全体 Schemaメタデータ/データ チェックを使用した追加/依存関係順の削除。リーダーは列コメントとシーケンス設定フィールドを保持するようになりました。

UNIQUE の削除は、所有テーブルで DROP INDEX を使用します。暗黙的な CASCADE は追加されません。サポートされていない主キー/ストレージ/ローカリティ/スキーマの移動、不正な形式またはサポートされていない列挙型変換、古いインデックス定義、シーケンスの再起動/CYCLE は、黙って無視されるのではなく拒否されます。任意の依存関係サイクルとキー/参照の同時変更は制限の対象外のままです。 DDL は部分的に適用できます。再試行を計画する前に、実行エラーが表面化し、Schema を再読み取る必要があります。

共有 PostgreSQL テーブル ALTER コメント処理も修正されました。プロパティの違いは、所有する列/インデックス/制約を参照し、コメントのクリアは IS NULL を 1 回発行し、コメントのみの変更は不要な列 ALTER やインデックス/制約の削除/再作成なしでコメントを生成します。リグレッションでは、4 種類のコメントすべてとその削除がカバーされます。共有コアや依存関係のバージョン変更は必要ありませんでした。

実行されたフォーカス/マトリックス コマンド:

```shell
./gradlew :sqlapp-core-postgres:test --tests '*PostgresAlterTableSqlFactoryTest' :sqlapp-core-cockroach:test :sqlapp-core-dialect-test:cockroachCompatibilityTest --continue --console=plain
```

結果: **12 ゴキブリモジュールのテスト**、**9 PostgreSQL ALTER テーブル テスト**、および **固定された各 CockroachDB イメージ上の 27 実エンジン ケース (54 パス)** は成功しました。完全なマトリックスには、前述の CREATE/COPY/UPSERT/チェックポイント テストが含まれています。以前のコンパイル/テストの失敗は修正されました。重複する呼び出しがテスト結果ファイルで競合した後、最後のマトリックス実行では 1 つの Gradle 呼び出しが使用されました。エンジン チェックでは、所有する使い捨てのローカル コンテナのみを使用しました。

最終回帰コマンド:

```shell
./gradlew :sqlapp-core-postgres:test :sqlapp-core-cockroach:assemble :sqlapp-core-yugabyte:test :sqlapp-command:test :sqlapp-gradle-plugin:test :sqlapp-core-dialect-test:yugabyteCompatibilityTest --continue --console=plain
```

BUILD SUCCESSFUL。 PostgreSQL: 257 はパスします。 Yugabyte モジュール: 10 はパスし、オプションの外部データベース テストが 1 つスキップされました。コマンド: 543 がパスします。 Gradle プラグイン: 81 は合格します。 Yugabyte 実エンジンの互換性: 64 は各ベースラインに合格します (合計 128)。ゴキブリの組み立てに成功しました。所有されているローカル コンテナーのみが使用されました。

最後の名前変更セーフガードは、同じテーブル ID を持つ Schema 削除/追加ペアを拒否します。 `originalTable.diff(targetTable)` を通じて意図的に名前を変更します。安定した ID がない場合は、名前ベースの Schema 削除/追加計画を明示的に確認してください。追加された回帰により、Cockroach モジュール スイートは 13 テストに合格します。

最終的な安全対策の検証:

```shell
./gradlew :sqlapp-core-cockroach:test :sqlapp-core-dialect-test:cockroachCompatibilityTest --console=plain
```

BUILD SUCCESSFUL: 24.3.0 および 25.4.0 のそれぞれでの 13 モジュール テストと 27 実エンジン ケース (54 パス)。ドキュメント検証に合格しました: 659 ローカル リンク、59 の到達可能なページ、クローズド コード フェンス、および 4 つのバリデータ単体テスト。生成された Cockroach ビルド 成果物は、結果の記録後に復元されました。

## CockroachDB 列挙型配列 {#cockroachdb-enum-arrays}

24.3+ 列リーダーは、`pg_type.typelem` および名前空間結合を通じて列挙型スカラーと配列要素の ID を解決します。完全に引用符で囲まれたスキーマ修飾型名とモデル列挙要素を OTHER として保持し、`text` などの組み込み型名がユーザー定義の列挙型をオーバーライドするのを防ぎます。組み込み配列は、既存の型マッピングを保持します。これにより、列ごとにクエリが追加されるのではなく、列リーダー呼び出しごとに 1 つのカタログ クエリが追加されます。

パブリック API、依存関係、および Schema XML 形式は変更されません。コードの変更は、所有する Cockroach DialectとオプトインDialectテスト モジュールのみです。 2 つの新しい実エンジン ケースは以下をカバーします。

- search_path、完全な Schema XML および保存された定義の再作成、さらにモデルのみのテーブル CREATE の外側にある、引用符またはアンダースコアでプレフィックスが付けられた列挙名。
- COPY および UPSERT は、カンマ、引用符、Unicode、空およびリテラルの NULL ラベル、SQL NULL 配列、空の配列、および NULL 要素を使用して更新されます。
- 組み込み型のように名前が付けられた Schema 修飾列挙型、同じ列挙型名を含む 2 つのスキーマ、および通常の TEXT 配列からの分離。
- 無効な列挙型配列データにより SQLExceptions、COPY および UPSERT のエグゼキューター所有のロールバックと自動コミット復元が発生します。

他のユーザー定義型ファミリーと多次元配列は、引き続き修飾対象外となります。 CockroachDB の [24.3 ARRAY リファレンス](https://www.cockroachlabs.com/docs/v24.3/array) は 1 次元配列を記述し、ネストされた配列を明示的に除外します。

実施された資格:

```shell
./gradlew :sqlapp-core-dialect-test:cockroach24CompatibilityTest --tests '*recreatesAndBulkLoadsQuotedEnumArraysOutsideSearchPath' --console=plain
./gradlew :sqlapp-core-dialect-test:cockroach24CompatibilityTest --tests '*distinguishesEnumTypesWithBuiltinNamesAndRejectsInvalidArrayData' --console=plain
./gradlew :sqlapp-core-cockroach:test :sqlapp-core-dialect-test:cockroachCompatibilityTest --continue --console=plain
```

両方の集中テストに合格し、続いて完全なスイートの BUILD SUCCESSFUL: 固定されたエンジンごとに 13 モジュール パスと 29 パス (58 実エンジン パス)。失敗したテストやスキップされたテストはありませんでした。テストでは、所有する使い捨てローカル コンテナーと UUID スキーマのみを使用しました。外部データベースにはアクセスしませんでした。このバッチでは新しい共有コードの変更は行われなかったため、上記の PostgreSQL/YSQL/コマンド/プラグインの回帰結果は再実行されませんでした。生成された Cockroach ビルドの変更が復元されました。前の ALTER/DROP バッチからのソースの変更は保持されました。

ソース/ドキュメントの空白チェックと同様に、ドキュメントの検証に合格しました (659 ローカル リンク、59 の到達可能なページ、クローズド コード フェンス、および 4 つのバリデータ単体テスト)。

## CockroachDB 配置条件と完了境界 {#cockroachdb-placement-qualification-and-completion-boundary}

24.3+ Dialectは、テーブル `COCKROACH_LOCALITY` および Catalog のプライマリ、追加/セカンダリ領域、および生存目標の詳細を読み取るようになりました。共有 Schema XML は、形式を変更せずにそれらを保持します。テーブル CREATE は、保存された LOCALITY のみに対して明示的な局所性を尊重し、本文/コメントを保持します。モデル化された CREATE は、locality 句を追加します。 Catalog CREATE は、コンテンツを作成する前に、選択した既存のデータベースを構成します。データベースの作成/選択、または既存のリージョンの削除は行いません。地域名は引用符で囲まれています。不完全または無効な構成は、対処可能なエラーで失敗します。 [詳細参照](../sqlapp-core-cockroach/README.md#placement-specifics)を参照してください。

エンジンが所有するパブリック領域列挙型は、重複した CREATE TYPE ではなく、PRIMARY REGION を通じて再作成されます。非地域ユーザー タイプは引き続き表示されます。 Cockroach Schema CREATE は共有 createIfNotExists オプションを尊重するようになり、厳密モードを維持しながら Catalog コンテンツがパブリックを再利用できるようになります。共有モジュール、依存関係のバージョン、既存のパブリック メソッドは変更されませんでした。

要求されたベースライン CockroachDB 作業は、この配置バッチの後に完了します。残りの作業は意図的に分離されています: マルチノードのフェイルオーバー、競合/再試行/パフォーマンス、クロストポロジ変換、任意のゾーン構成、追加/セカンダリ リージョンと REGION 障害目標のマルチリージョン実行、ACL/オーナー リプレイ、より広範なオブジェクト ファミリ、シーケンス高水位スナップショット、高度な依存関係/ALTER 計画、および一般的なトランザクション DDL 保証。これらは、限定された CREATE/ALTER/DROP、メタデータ/XML、およびバルク/チェックポイント スコープ内での通常の使用を妨げるものではありません。

実行された配置資格:

```shell
./gradlew :sqlapp-core-cockroach:test :sqlapp-core-dialect-test:cockroach24CompatibilityTest --tests '*CockroachDialectTest' --tests '*preservesDatabaseAndTablePlacement' --tests '*preservesOrdinaryCatalogAndUserTypeWithoutPlacement' --continue --console=plain
./gradlew :sqlapp-core-cockroach:test :sqlapp-core-cockroach:assemble :sqlapp-core-dialect-test:cockroachCompatibilityTest --continue --console=plain
```

集中的な実行では、16 モジュール テストと、配置/通常のデータベース エンジンの両方のケースに合格しました。最後のフル実行は BUILD SUCCESSFUL: **16モジュールパス**、**固定された各 24.3.0 および 25.4.0 イメージ上の 31 実エンジン パス (合計 62)** で、組み立ては成功しました。最終的な失敗やスキップはありません。すべてのデータベース変更は、所有する使い捨てコンテナー、UUID データベース/スキーマ、および宣言された単一のリージョン/ゾーンに限定されていました。外部データベースにはアクセスしませんでした。

初期の定義リストのコンパイルの不一致、JDBC setCatalog テスト セットアップ、およびエンジン所有の領域タイプの重複再生が修正されました。 1 つの中間コンテナーの実行が、一時的なウォールクロック オフセット エラーにより失敗しました。クリーンな焦点を当てた再実行と最終マトリックスは、クロックの安全性設定を変更することなく合格しました。追加リージョン/セカンダリ/SURVIVE REGION SQL および無効な構成は単体テストされています。複数地域での実行は請求されていません。このバッチでは Cockroach Dialectとそのオプトイン エンジン テストのみが変更されるため、共有 PostgreSQL、YSQL、コマンドおよびプラグインのテストは再実行されませんでした。

合格したドキュメント チェック: 660 ローカル リンク、59 の到達可能なページ、クローズド コード フェンス、および 4 つのバリデータ単体テスト。ソース/ドキュメントの空白チェックに合格しました。追跡された生成された Cockroach ビルド ファイルは、結果を記録した後に復元されました。以前のソースの変更はそのまま残ります。 CockroachDB ベースライン作業は、ユーザーが要求した完了境界で完了し、上記のバックログは保持されます。

## Aurora PostgreSQL 実装境界 {#aurora-postgresql-implementation-boundary}

Aurora Dialectは、接続固有の AWS マーカー/関数識別と専用の一括プロバイダー登録を備えた、PostgreSQL エンジン 14 ～ 17 リーダーとファクトリーを使用します。既存の PostgreSQL、YSQL、および Cockroach のアイデンティティは保持されます。既存のパブリック API や構成形式は変更されません。新しい成果物は、実装の重複を避けるために PostgreSQL に依存しています。

ローカル マトリックスは、上流の PostgreSQL SQL および JDBC の動作のみをチェックし、Aurora はチェックしません。オプションの `auroraExternalTest` は、すべてのデフォルト/Docker タスクおよびマトリックス タスクから除外され、明示的な破壊テストのオプトインが必要であり、実行されませんでした。外部データベースまたは AWS リソースにはアクセスされませんでした。残りの認定作業については、[Auroraガイド](../sqlapp-core-aurora-postgres/README.md) を参照してください。

実行された Aurora Dialect検証 (2026-10-10、Java 21 / リポジトリ ラッパー):

```shell
./gradlew :sqlapp-core-aurora-postgres:test --tests '*AuroraDialectTest' --console=plain
./gradlew :sqlapp-core-dialect-test:auroraPostgresCompatibilityTest --continue --console=plain
./gradlew :sqlapp-core-aurora-postgres:test :sqlapp-core-aurora-postgres:assemble :sqlapp-core-postgres:test --continue --console=plain
./gradlew :sqlapp-core-postgres:test --rerun :sqlapp-core-dialect-test:compileDockerTestJava --console=plain
```

最終結果: **7 Aurora モジュールが合格**、**4 のアップストリーム互換性は、各 PostgreSQL 14.22/15.17/16.13/17.9 イメージ (合計 16) に渡されます。**、成功した Aurora JAR/sources/Javadoc アセンブリ、**257 PostgreSQL 回帰パス** を明示的に再実行し、オプションの外部テスト フィクスチャのコンパイルに成功しました。最終的な失敗やスキップはありません。最初のマトリックスの試みでは、Gradle タスク クロージャ エラーとテスト フィクスチャのチェック例外の問題が明らかになりました。両方とも完全なマトリックスが成功する前に修正されました。最終的な外部プリフライトは、スキーマの書き込み前に Aurora ID の検証を追加した後にコンパイルされました。外部の Aurora 実行は要求されません。新しい Javadoc はコメント不足の警告を報告します。既存の Gradle 非推奨の警告は残ります。

この変更により、`sqlapp-core-aurora-postgres`、統合テストのスキャフォールディング、設定/パブリケーションの集約、およびドキュメントが追加されます。既存の共有実稼働コード、JDBC 依存関係のバージョン、構成形式は変更されません。ローカルの PostgreSQL テスト容器は使い捨てでした。結果を記録した後にコンパイル依存関係が復元されると、追跡された Cockroach ビルド出力が再生成されました。以前の Cockroach および PostgreSQL ソースの変更は保持されました。

ローカルの POM および Gradle モジュールのメタデータ生成も成功しました。

```shell
./gradlew :sqlapp-core-aurora-postgres:generatePomFileForMavenJavaPublication :sqlapp-core-aurora-postgres:generateMetadataFileForMavenJavaPublication --console=plain
```

POM は、既存のプロジェクト バージョンでコアと PostgreSQL の依存関係を公開します。公開やアップロードは行われませんでした。 4 つのドキュメント検証単体テストとともに、ドキュメント検証に合格しました (665 ローカル リンク、59 到達可能なページ、クローズド コード フェンス)。ソース/ドキュメントの空白チェックに合格しました。生成されたビルド出力は変更に意図的に含まれません。

AlloyDB 検証コマンドは、Java 21 および Windows 上のリポジトリ ラッパーを使用して実行されました (コマンドはポータブル ラッパー名で表示されます)。

```shell
./gradlew :sqlapp-core-alloydb:test --tests '*AlloyDBDialectTest' --console=plain
./gradlew :sqlapp-core-alloydb:test :sqlapp-core-dialect-test:alloydb16CompatibilityTest --continue --console=plain
./gradlew :sqlapp-core-postgres:test --tests '*PostgresDropTableRegistrationTest' :sqlapp-core-dialect-test:alloydb16CompatibilityTest --tests '*generatedAlterAndDropExecute' --tests '*metadataAndGeneratedDdlRecreateTable' --continue --console=plain
./gradlew :sqlapp-core-postgres:test :sqlapp-core-alloydb:test :sqlapp-core-aurora-postgres:test :sqlapp-core-yugabyte:test :sqlapp-core-cockroach:test :sqlapp-command:test :sqlapp-gradle-plugin:test :sqlapp-core-alloydb:assemble :sqlapp-core-alloydb:generatePomFileForMavenJavaPublication :sqlapp-core-alloydb:generateMetadataFileForMavenJavaPublication :sqlapp-core-dialect-test:alloydbCompatibilityTest --continue --console=plain
```

数値配列テストの API の使用法を修正した後、広範な実行が繰り返されました。成功したオムニ マトリックスと最終確認の間で実装は変わりませんでした。外部 AlloyDB または Aurora テストは実行されませんでした。ローカル プローブ コンテナーとその匿名ボリュームが削除されました。新しいモジュールは、生成された出力を無視します。依存関係のコンパイル/テストによって再生成された追跡済みの Cockroach ビルド出力は、テスト数を記録した後に復元されます。既存のステージング済み/ステージングされていないソース作業は保持されます。パブリケーション/アップロード、コミット、依存関係のバージョン、またはローカル設定の変更は実行されません。

最終的な AlloyDB 確認は **BUILD SUCCESSFUL** (2026-10-10) でした。

 | 検証 | 合格 | スキップされました | 失敗 | 
|---|---:|---:|---:|
 | AlloyDBユニット/モジュール | 7 | 0 | 0 | 
 | 公式オムニ 15.17.0 | 8 | 0 | 0 | 
 | 公式オムニ 16.8.0 | 8 | 0 | 0 | 
 | 公式オムニ 17.9.0 | 8 | 0 | 0 | 
 | 上流 PostgreSQL 17.9 制御 | 8 | 0 | 0 | 
 | PostgreSQL モジュールのリグレッション | 259 | 0 | 0 | 
 | Aurora モジュールのリグレッション | 7 | 0 | 0 | 
 | YSQL モジュールのリグレッション | 10 | 1 | 0 | 
 | ゴキブリモジュールの回帰 | 16 | 0 | 0 | 
 | コマンドの回帰 | 543 | 0 | 0 | 
 | Gradle プラグインの回帰 | 81 | 0 | 0 | 

既存の YSQL スキップの 1 つは `YugabyteMetadataRoundTripTest.readsAndRecreatesTableFromSchemaModel` です。 YSQL および Cockroach の実エンジン マトリックスは、このバッチでは再実行されませんでした。最終的な広範な確認では、該当する場合、成功した Gradle タスクの結果を変更せずに再利用します。最終ビルドでは、Omni/ordinary-PostgreSQL テストも正常に再実行されました。 Aurora/マネージド AlloyDB の実際のサービスの実行は未検証のままです。

AlloyDB アセンブリ、JAR/ソース/Javadoc 添付ファイル、ローカル パブリケーション POM および Gradle モジュールのメタデータ生成が成功しました。 JAR には 4 つの SPI 記述子が含まれており、遅延 PostgreSQL 18 クラスは含まれません。 POM は、既存のプロジェクト バージョンでコアと PostgreSQL を公開します。ドキュメントのリンク/到達可能性/フェンスのチェックと 4 つの検証単体テストに合格しました。ソース/ドキュメントの空白チェックに合格しました。既存の Gradle 非推奨の警告は残ります。この変更には、生成されたビルド出力は意図的に含まれていません。

修正された生産モジュールは、`sqlapp-core-alloydb` (新規) および `sqlapp-core-postgres` (1 つの DROP 工場登録) です。その他の変更点は、統合テストのスキャフォールディング、設定/パブリケーションの集約、およびガイドです。既存のパブリック API と構成形式は維持されます。残りのクラウド/カラムナ/ベクター/スナップショット実行/パフォーマンス/フェイルオーバーの制限は、AlloyDB ガイドに保持されています。


### AlloyDB オムニ SCD2 フォローアップ (2026-10-10) {#alloydb-omni-scd2-follow-up-2026-10-10}

継承されたセットベースのスナップショット エグゼキューターは、公式のオムニ 15.17.0、16.8.0、17.9.0 に対して実行されるようになり、さらにコントロールとして PostgreSQL 17.9 に対しても実行されます。新しい共有ケースは、Schema モデルと CREATE ファクトリを通じて履歴テーブルを作成し、挿入、変更/欠落行の有効期限、変更されていない行、履歴タイムスタンプ、および現在のフラグを検証します。呼び出し元のロールバック、コミット時のガードの失敗、および重複ソースの拒否の後に、再試行が成功します。ランタイム実装やパブリック API の変更は必要ありません。

Java 21 とリポジトリ ラッパーを使用して実行:

```shell
./gradlew :sqlapp-core-dialect-test:alloydb16CompatibilityTest --tests '*snapshotHistoryAndFailureRespectTransactionBoundaries' --console=plain
./gradlew :sqlapp-core-alloydb:test :sqlapp-core-dialect-test:alloydbCompatibilityTest --console=plain
```

最終的な集計は BUILD SUCCESSFUL でした。各オムニ イメージのすべての 9 ケース (合計 27)、すべての 9 PostgreSQL コントロール ケース、および 7 AlloyDB モジュール テストです。最初の試行では、停止したローカル Docker デーモンを見つけることができませんでした。 Rancher Desktop が起動され、テストが再実行されました。 LONGVARCHAR 長が指定されていない初期フィクスチャにより、無効な varchar(0) が生成されました。明示的な VARCHAR(100) を使用すると、このスナップショット テストが別の PostgreSQL ジェネレーターのフォローアップから独立して維持されます。マネージド AlloyDB/外部データベース テストは実行されませんでした。 Columnar/ScaNN の動作およびその他のベンダー固有のスコープは、[AlloyDBガイド](../sqlapp-core-alloydb/README.md) では延期されたままです。


### PostgreSQL 無制限文字 DDL フォローアップ (2026-10-10) {#postgresql-unbounded-character-ddl-follow-up-2026-10-10}

PostgreSQL SQL ビルダーは、既存の無制限 `VARCHAR` パスと同様に無制限の `LONGVARCHAR` を処理し、長さのない `VARCHAR` を生成するようになりました。どちらのタイプでも明示的な `text` 名を指定すると、配列を含む `TEXT` が生成されます。明示的な VARCHAR の長さは以前の動作を保持します。この修正は PostgreSQL Dialectにあり、互換性のあるファミリに継承されています。リゾルバー、リーダー、パブリック API、または構成フォーマットは変更されていません。ユニット ケースは、PostgreSQL 8/11/15/18 の生成、長さ、TEXT、配列、およびパブリック CREATE ファクトリをカバーします。 [PostgreSQL 文字型指定](https://www.postgresql.org/docs/current/datatype-character.html)を参照してください。

SCD2 器具は、元の長さのない LONGVARCHAR モデルに復元されました。新しい共有統合ケースは、生成された CREATE を実行し、60,000 文字の日本語値、空/null 要素を持つ無制限の VARCHAR 配列、および Omni 15.17.0/16.8.0/17.9.0 および PostgreSQL 17.9 上の明示的な TEXT を保存/読み取ります。以前の varchar(0) のフォローアップは、これらのモデル タイプに対して解決されました。

検証コマンド (Java 21、リポジトリ ラッパー):

```shell
./gradlew :sqlapp-core-postgres:test --tests '*PostgresCharacterTypeTest' --console=plain
./gradlew :sqlapp-core-postgres:test :sqlapp-core-alloydb:test :sqlapp-core-aurora-postgres:test :sqlapp-core-yugabyte:test :sqlapp-core-cockroach:test :sqlapp-command:test :sqlapp-gradle-plugin:test :sqlapp-core-dialect-test:alloydbCompatibilityTest --continue --console=plain
python docs/development/check_documentation.py
```

対象のクラスは両方のケースに合格しました。実エンジン マトリックスは、オムニ イメージごとのすべての 10 ケース (合計 30) とすべての 10 PostgreSQL コントロールを通過しました。モジュールの結果: PostgreSQL 261 合格、AlloyDB 7、Aurora PostgreSQL 7、YSQL 10 (既存のスキップされたケースが 1 つある)、CockroachDB 16、コマンド 543、およびGradleプラグイン
81. 合計は 4 分 21 秒で BUILD SUCCESSFUL でした。ドキュメントの検証により、668 のローカル リンクと 59 の到達可能なページが合格しました。外部/クラウド データベース テストや実際の YSQL/CockroachDB エンジン マトリックスは実行されませんでした。 Columnar/ScaNN の作業は延期されたままです。これはキャラクター DDL の修正です。


### AlloyDB ScaNN テーブル インデックスとセットベースのメタデータ (2026-10-10) {#alloydb-scann-table-indexes-and-set-based-metadata-2026-10-10}

`sqlapp-core-alloydb` は、バージョン互換のカタログ/スキーマ/テーブル リーダー パスと、エンジン 15/16/17 のインデックス CREATE ファクトリを提供するようになりました。 ScaNN キー、スキーマ修飾された演算子クラス、および作成オプションは、インデックスの詳細と Schema XML のまま存続します。共有 IndexType.Vector および vectorDistanceType が設定されます。新しいベクトル インデックスに必要なのは、列とサポートされている距離だけです。 SQL の仕様は、オプションの高度なオーバーライドです。通常のインデックスは、PostgreSQL ファクトリーを通じて継続されます。既存の API や構成は削除されず、PostgreSQL リーダー/リゾルバーも変更されませんでした。新しいリーダー/ファクトリー クラスは追加エクスポートです。

最初の補足リーダーはインデックスごとの SELECT を実行しました。これは、完了前に、ベース リーダーと同じスキーマ/テーブル/インデックス フィルターをスコープとする 1 つのセットベースのベンダー カタログ クエリに置き換えられました。実際の JDBC ステートメント数テストでは、1 つと 6 つのインデックスに対して 2 つの SELECT をチェックし、通常の B ツリーのみの選択に対して 1 つの SELECT をチェックします。 AGENTS.md では、すべてのDialectメタデータリーダーが N+1 SELECT を回避する必要があります。ただし、例外的に例外が記載されているのは、例外的に困難な場合または使用できない場合のみです。これにより、リポジトリ全体のルールが追加されます。既存のすべてのDialectリーダーの完全な監査/リファクタリングを主張するものではありません。

公式の使い捨て Omni フィクスチャは、vector/alloydb_scann をローカルにインストールし、cosine/L2/dot-product インデックス、FLAT 量子化による型付き式/部分インデックス、および共有モデルから生成されたインデックスを作成します。メタデータを読み込み、XMLをラウンドトリップし、生成されたDROP/CREATEを実行し、前後のpg_get_indexdefを比較します。通常の B ツリー メタデータはコントロールです。ランタイム リーダーと SQL ファクトリは、拡張機能をインストールしたり、サーバー フラグを変更したりしません。詳細と制限については、[AlloyDBガイド](../sqlapp-core-alloydb/README.md) を参照してください。

ターゲットを絞った ScaNN ユニットとオムニ 16 テストは、完全なマトリックスの前に実行されました。最初のテスト ハーネスのコンパイル エラー (コレクション/リーダー API) とスタンドアロン テスト リーダーでの ReaderOptions の欠落は、再実行前に修正されました。失敗は黙って無視されました。

最終検証コマンド (Java 21、リポジトリ Gradle ラッパー):

```shell
./gradlew :sqlapp-core-alloydb:test :sqlapp-core-alloydb:assemble :sqlapp-core-dialect-test:alloydbCompatibilityTest :sqlapp-command:test :sqlapp-gradle-plugin:test --continue --console=plain
python docs/development/check_documentation.py
```

マネージド AlloyDB、外部データベース、マテリアライズド ビュー ScaNN メタデータ、名前付きテーブルスペースの実行、ベクター パフォーマンス/リコール、および列指向構成は、このバッチでは認定されませんでした。手動で開始された ScaNN プローブ コンテナーは使い捨て可能であり、検証後に匿名ボリュームとともに削除されます。


最終確認は、2 分 10 秒で BUILD SUCCESSFUL でした。すべての 10 AlloyDB モジュール ケース、3 つのオムニ イメージのそれぞれのすべての 11 ケース (合計 33)、およびすべての 10 PostgreSQL コントロール ケースが失敗/スキップなしで合格しました。 AlloyDB アセンブリ、ソース/Javadoc、およびパッケージ化された scannIndexes.sql が検証されました。コマンドおよび Gradle プラグイン回帰タスクは UP-TO-DATE でした (以前の結果は 543 のままで、81 は合格しました)。このバッチでは再実行されませんでした。ドキュメント検証では、669 ローカル リンク、59 の到達可能なページ、および閉じられたコード フェンスに合格しました。

最初の最終行列の試行では、オムニ 15 では、既定の ScaNN オプションを使用した新しいモデルのインデックスに 10,000 以上の行が必要であることがわかりました。 200列の治具が不十分でした。フィクスチャは 10,000 行に増加し、エンジンのデフォルトはそのまま残され、完全なマトリックスが正常に再実行されました。この境界はガイドに記録されます。明示的な num_leaves=1 テスト インデックスは、より小さな母集団でも機能します。サーバー エラーは抑制されず、サイレント フォールバックに変換されません。


### AlloyDB オムニ永続カラムナ ターゲット構成 (2026-10-10) {#alloydb-omni-persistent-columnar-target-configuration-2026-10-10}

`AlloyDBColumnarConfiguration` は、正規の Catalog/テーブル モデルを使用して、永続的な google_columnar_engine.relations 設定の読み取り、編集、計画を行います。 AlloyDB 15/16/17 カタログ リーダーは、既存のバッチ読み取り Catalog.settings からテーブルの詳細を強化します。これにより、SELECT は追加されず、テーブルごとのメタデータ クエリも追加されません。エンジン有効化、メモリ、および自動列化フラグは、継承された設定モデル/XML に残ります。実行時の列ストア キャッシュの内容は構成としてエクスポートされません。パブリック API の追加では、既存の API/構成は削除されず、PostgreSQL 自体に依存関係や変更が導入されることはありません。

テーブルの詳細 alloydb.columnar.columns は名前付き列を格納します。すべての列には「*」、明示的に削除するには「-」を使用します。既存の Schema XML では空の詳細値が省略されているため、空ではない削除マーカーが必要です。キーが存在しない場合は、元のインスタンスの選択が保持されます。計画には、キャプチャされたインスタンス全体のベースラインが必要で、モデル化されていないテーブル/他のスキーマ/データベースを保持しながらモデル化された変更をマージし、元の/目的のリレーションと明示的な SQL 操作を返します。通常の CREATE TABLE はインスタンス設定を適用しません。生成では、SQL が実行されたり、インスタンスが有効化/再起動されたりすることはありません。使用法と境界については、[AlloyDBガイド](../sqlapp-core-alloydb/README.md) を参照してください。

SQL アプリケーション パスは、明示的に管理される Omni シングル サーバーをターゲットとしています。関係フラグと pg_reload_conf の ALTER SYSTEM、外部トランザクション。マネージド クラウド フラグ管理、オーケストレーター プロビジョニング、自動構成実行は実装されていません。適用前にベースラインをもう一度読んでください。生成された SQL はオプティミスティック同時実行ロックではありません。テストされたフラグ文法は、大文字と小文字を区別する ASCII 文字/数字/アンダースコアを受け入れますが、SQL 引用符と句読点は拒否します。使い捨ての Omni 16 プローブは、引用符で囲まれたフラグが保存されているものの、バックグラウンドの人口パーサーによって拒否されることを実証しました。このライブラリは、そのようなサポートされていない名前を出力する代わりに、明らかに失敗します。

専用の統合フィクスチャにより、所有する使い捨てコンテナ内でのみ 128 MiB メモリを使用した列指向の処理が可能になり、フィルタリングされた Catalog を読み取り、未読のテーブルを保持し、XML をラウンドトリップし、生成された設定 SQL を実行します。そのコンテナを再起動し、両方のテーブルにわたって選択された 3 つの列を検証します。 Docker/テストコンテナの検査メタデータは、動的に公開されたポートが変更される可能性があるため、再起動後に更新されます。最初のキャッシュされたポートのテスト試行は、列が設定されていたにもかかわらず再接続に失敗し、マトリックスが再実行される前にフィクスチャが修正されました。

新しい行列は、古い ScaNN テストの前提条件も明らかにしました。つまり、近似検索では異なる最初の行が返される可能性があります。インデックス DDL の同等性は、5 つのすべての ScaNN バリアントに対してチェックされたままになります。正確最近傍結果コントロールは、ANN インデックスからの正確なリコールをアサートする代わりに、インデックス/ビットマップ スキャンを無効にするようになりました。

検証コマンド (Java 21、リポジトリ ラッパー):

```shell
./gradlew :sqlapp-core-alloydb:test --tests '*AlloyDBColumnarConfigurationTest' --console=plain
./gradlew :sqlapp-core-dialect-test:alloydb16CompatibilityTest --tests '*persistentColumnarSelectionSurvivesXmlAndRestart' --console=plain
./gradlew :sqlapp-core-alloydb:test :sqlapp-core-alloydb:assemble :sqlapp-core-dialect-test:alloydbCompatibilityTest :sqlapp-command:test :sqlapp-gradle-plugin:test --continue --console=plain
python docs/development/check_documentation.py
```

外部データベースまたは管理データベースにはアクセスしませんでした。ホスト設定、プロダクション構成、依存関係バージョン、または通常の Omni フィクスチャ フラグは変更されませんでした。マテリアライズド ビュー ターゲットの強化、任意の引用符/Unicode 識別子、キャッシュの削除/リフレッシュ動作、サポートされていないタイプの修飾、パフォーマンスおよびマネージド クラウドの実行は、修飾された範囲外のままです。

最終検証: 集計ビルドは 3 分 5 秒で成功しました。 AlloyDB モジュール テストは 16/16 に合格しました。公式オムニ 15.17.0、16.8.0、17.9.0 はそれぞれ 12/12 (36 コンテナ テスト) に合格しました。 PostgreSQL コントロールは、失敗やスキップもなく、10/10 を通過しました。この実行では、コマンドおよび Gradle プラグイン テスト タスクは UP-TO-DATE でした。対象となる列指向ユニット クラスは、XML クリア マーカー修正後に 6/6 を渡しました。空の詳細値は XML によって省略されるため、明示的な削除には `-` が使用されます。ドキュメントの検証に合格しました: 670 ローカル リンクと 59 現在のページ。使い捨てのローカル データベースのみが使用され、所有されているプローブは削除されました。

### PostgreSQL ファミリのメタデータ監査の修正 (2026-10-11) {#postgresql-family-metadata-audit-fixes-2026-10-11}

監査修正は `sqlapp-core-postgres`、`sqlapp-core-yugabyte`、`sqlapp-core-cockroach` に残ります。回帰テストは、直接継承する Aurora PostgreSQL および AlloyDB Dialectもカバーします。共有 Schema API、XML 形式、依存関係、および製品リゾルバー範囲は変更されていません。

PostgreSQL 10+ シーケンス構成は、整数型、境界、増分、キャッシュ、サイクル、コメント、NULL 許容の最後の値を含む 1 つのフィルター処理されたクエリで `pg_catalog.pg_sequences` から読み取られるようになりました。以前に使用されていなかった `sequences100.sql` には `pg.sequences` が含まれていました。 10 境界で修正され、選択されます。 YSQL 11/15 は、シーケンスごとの詳細クエリの代わりにこの共通クエリを使用します。 PostgreSQL 10 より前では、構成は個々のシーケンス リレーション内に残ります。リストに 1 つの UNION を加えた ALL クエリで引用符で囲まれたリレーション識別子を使用すると、要求されたすべてのシーケンスが読み取られ、N+1 ラウンド トリップなしで古いカタログ表現が保持されます。現在の接続によってデータベースが選択されます。スキーマ識別子とシーケンス識別子は個別に引用されます。利用できない最後の値は推論されず、検証された移行の最高水準点として使用されません。 [PostgreSQL 10 シーケンス カタログの変更](https://www.postgresql.org/docs/10/release-10.html) および [pg_sequences セマンティクス](https://www.postgresql.org/docs/17/view-pg-sequences.html) を参照してください。

PostgreSQL 9.3-9.6 列リーダーが誤って 10+ アイデンティティ SQL を選択しました。 10 以前のクエリが選択されるようになりました。従来のシリアル ルックアップも、search_path に依存する代わりに、スキーマとテーブルの両方を修飾して引用します。共通の PostgreSQL 識別子クォーターは、実際の `unique` インデックス再作成回帰を含む、予約済み/識別子に依存する文法単語と先頭の数字を処理するようになりました。

インデックス メタデータは、既存の単一カタログ クエリ内のテーブル スペース、アクセス方法、逆解析されたキー式、演算子クラス、照合順序、キー順序付け/null 順序付け、およびリレーション オプションを保持するようになりました。照合カタログは 9.1+ に分離されます。 INCLUDE は 11+ のまま、NULLS NOT DISTINCT は 15+ のままです。ベンダー オプションは Schema XML まで存続します。 `postgres.index.keys` および `postgres.index.method` は、正確に再現された信頼できるカタログ SQL フラグメントです。 `postgres.index.options` は、すべてのカタログ オプションを SQL として保持します。モデル化されたキーまたは個々のオプションの詳細を変更するアプリケーションは、最初に対応する生のフラグメントを削除/更新する必要があります。通常の新しく作成されたインデックスには、これらのキーは必要ありません。テーブル ID、インデックス名、インクルード、一意性、述語、テーブルスペース、コメントは個別のモデル化されたフィールドのままです。 YSQL 複数列 HASH グループ化では、配置を認識したキー ジェネレーターが引き続き使用され、テーブルスペースは 1 回だけ発行されます。 ScaNN は、既存のベンダー固有のキー/オプションの生成を保持します。

CockroachDB インデックス定義は、元のカタログ クエリの定義を再利用し、クエリを追加しません。 ENUM ラベルはタイプ クエリに結合されます。テーブル/ビュー/シーケンス CREATE 定義は、オブジェクトごとに SHOW CREATE を発行するのではなく、要求されたオブジェクトの種類ごとに `crdb_internal.create_statements` から 1 回読み取られ、現在のデータベースと要求されたスキーマ/名前セットにフィルターされます。完全な実行可能定義では、ベンダー DDL とローカリティが引き続き維持されます。 YSQL 配置は、テーブル プロパティ、テーブルスペース、条件付き範囲分割の逆解析を含め、要求された非パーティション テーブル OID とそのインデックスを 1 つのクエリでバッチ処理するようになりました。主キーのストレージの継承は保持されます。パブリック単一テーブル配置リーダーは、追加された `readAll` メソッドに委任します。オブジェクトクエリごとの例外は導入されませんでした。

回帰カバレッジでは、XML/再作成後の完全なインデックス定義 (パターン演算子クラス、式/照合順序、GIN オプション、INCLUDE、一意のインデックス、および実際のテーブルスペース) を比較します。引用符で囲まれたシーケンス名とコメント、構成、および PostgreSQL 9.6/10 境界をテストします。実行された SQL カウンターは、オブジェクト セットが大きくなっても、シーケンス、CockroachDB 定義/ENUM/インデックス、および YSQL 配置クエリのカウントが一定であることを検証します。所有されているローカルの使い捨てコンテナのみが使用されます。クラウド/外部データベースのタスクは実行されないままになります。

完全な実エンジン/依存モジュールのビルドは 21 分 23 秒で完了しました。

 | タスク | テスト | 
| --- | ---: |
 | `dockerTest` | 7 | 
 | `yugabyte11CompatibilityTest` | 65 | 
 | `yugabyte15CompatibilityTest` | 65 | 
 | `cockroach24CompatibilityTest` | 32 | 
 | `cockroach25CompatibilityTest` | 32 | 
 | `auroraPostgres14CompatibilityTest` | 5 | 
 | `auroraPostgres15CompatibilityTest` | 5 | 
 | `auroraPostgres16CompatibilityTest` | 5 | 
 | `auroraPostgres17CompatibilityTest` | 5 | 
 | `alloydb15CompatibilityTest` | 13 | 
 | `alloydb16CompatibilityTest` | 13 | 
 | `alloydb17CompatibilityTest` | 13 | 
 | `alloydbPostgresControlTest` | 11 | 

リストされたすべてのコンテナ ケースはスキップなしで合格しました。 Aurora 行は、継承された互換性のために、AWS Aurora ではなく、通常の PostgreSQL コンテナーを使用します。 Omni 行は、マネージド Google Cloud AlloyDB ではなく、公式の Omni エンジンを使用します。

フル マトリックス コマンド:

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest --tests 'com.sqlapp.data.db.dialect.test.postgres.*Metadata*' :sqlapp-core-dialect-test:yugabyteCompatibilityTest :sqlapp-core-dialect-test:cockroachCompatibilityTest :sqlapp-core-dialect-test:auroraPostgresCompatibilityTest :sqlapp-core-dialect-test:alloydbCompatibilityTest :sqlapp-command:test :sqlapp-gradle-plugin:test --continue --console=plain
```

最後のアサーション強化実行は 4 分 40 秒で合格しました。17 に焦点を当てたコンテナー ケースが同じバージョン マトリックス全体で渡されました。これらはさらに、再作成されたすべてのシーケンス構成フィールドを比較し、焦点を当てた PostgreSQL シーケンス/CockroachDB インデックス リーダーで実行されたすべてのステートメントをカウントします (プリペアド ステートメントだけでなく通常のステートメントを含む)。 YSQL シーケンス カウンターは、単一の pg_sequence 詳細クエリもキャッチします。上記の完全なマトリックスには、271 の合格ケースが含まれています。焦点を絞った再チェックは対象範囲が重複しています。

最終ユニット/依存結果:

 | モジュール | 合格 | スキップされました | 
| --- | ---: | ---: |
 | `sqlapp-core-postgres` | 265 | 0 | 
 | `sqlapp-core-yugabyte` | 10 | 1 | 
 | `sqlapp-core-cockroach` | 16 | 0 | 
 | `sqlapp-core-aurora-postgres` | 7 | 0 | 
 | `sqlapp-core-alloydb` | 16 | 0 | 
 | `sqlapp-command` | 543 | 0 | 
 | `sqlapp-gradle-plugin` | 81 | 0 | 

Dialect/コマンドの結果には、857 の合格ケースが含まれます。 Gradle プラグインの結果は、最終実行のプラグイン タスク UP-TO-DATE とともに、81 の合格ケースを保持します。これらは、81 が新たに実行したテストとしては主張されません。スキップされた 1 つのケースは、既存の明示的にオプトインされた外部 YSQL ラウンドトリップ テストです。外部データベースにはアクセスしませんでした。 Java 21 とリポジトリ ラッパーが使用されました。最終的な実行には、5 つのDialectモジュール テスト タスクとコマンド/プラグイン テストが含まれていました。焦点を当てたコンテナ フィルターは、上記のマトリックス タスクにおける `preservesSequenceAndAdvancedIndexMetadata`、`preservesExplicitIndexTablespace`、`PostgresLegacyMetadataRegressionTest`、`metadataPlacementAndSequenceQueriesAreSetBased`、および `metadataQueryCountsDoNotGrowWithObjects` でした。ドキュメントの検証に合格し (670 のローカル リンク、59 の到達可能な現在のページ)、差分の空白チェックに合格しました。以前の探索的な試みでは、10 以前の列リーダーの不一致とキーワード引用の問題が明らかになり、マトリックスが成功する前に修復されました。ベア `postgres:10.23` タグは利用できませんでした。認定されたレガシー テストでは、検証済みの公式 `postgres:10.23-bullseye` が使用されます。依存関係のバージョン、運用設定、外部データベース構成は変更されませんでした。検証によって再生成された追跡された CockroachDB ビルド出力は、既存のインデックス状態に復元されます。生成されたファイルの変更は意図されていません。


### Oracle および SQL Server メタデータ監査 (2026-10-11) {#oracle-and-sql-server-metadata-audit-2026-10-11}

監査は PostgreSQL ファミリーの作業に従います。要求されたオブジェクト セットが増加してもメタデータ クエリ数は一定である必要があり、読み取られたメタデータは Schema XML シリアル化および実行可能ファイル DDL の再作成後も存続する必要があります。変更は `sqlapp-core-oracle`、`sqlapp-core-sqlserver`、および共有 Docker テスト モジュールに対してローカルです。パブリック エントリ ポイント、依存関係、および Schema XML 形式は変更されません。

Oracle の変更は、ベクトル カタログ アクセスが 23ai/26ai に分離され、既存の 10g 以降のリーダー階層に適用されます。

- テーブルとインデックスのパーティションの詳細、順序付けされたパーティション/サブパーティションのキー、およびサブパーティションのストレージがバッチでフェッチされます。結果は所有者とオブジェクト名によってルーティングされます。他の所有者/名前の組み合わせの行は無視されます。
- ベクターおよびハイブリッド ベクターの補足メタデータは、インデックスごとに 1 回ではなく、オブジェクトの種類ごとに 1 回読み取られます。既存の欠落カタログ/権限診断は保持されます。他の SQL エラーは依然として伝播します。ハイブリッド メタデータは、接続されているユーザーの `CTX_USER_INDEX_OBJECTS` 表示に制限されたままになります。
- `DEFERRABLE` と `DEFERRED` は別々に解釈されます。一意、チェック、および外部キー制約の有効状態は、`INVALID` フラグではなく、`STATUS` から取得されます。
- マテリアライズド ビューのコメントはカタログから取得されます。 LONG クエリは、Oracle JDBC ストリーム クローズ エラーを回避するために、後の結果列の前に消費されます。
- Oracle インデックス SQL は、無効な汎用 BTREE トークンを省略し、Oracle 文法位置で BITMAP を発行し、ローカル/グローバル パーティションの配置、ローカル パーティション/サブパーティションの名前と表領域、および通常のインデックスの表領域と圧縮を保持します。地域性はオプションの `oracle.index.locality` 詳細に保存されます。通常のビットマップ インデックスは `oracle.index.bitmap` を使用します。

SQL Server の変更は、2005 以降のインデックスとパーティション リーダー、および 2008 以降のテーブル SQL の生成に適用されます。 SQL Server 2000 ブランチは変更されていません。

- インデックス ID には、カタログ、スキーマ、**テーブル**、インデックス名が含まれます。異なるテーブル上の同じ名前のインデックスはマージされなくなりました。
- インデックス パーティション スキームとパーティション列は、既存のパーティション モデルを使用します。暗黙的な非キー パーティション列はインデックス キーとして出力されません。パーティション スキームが存在しない場合、通常のインデックス ファイル グループの配置が生成されます。
- テーブル パーティション統計は、存在しない列を読み取ったり重複したパーティション キー列を追加したりする代わりに、Partition オブジェクトにデータを取り込みます。ヒープ/クラスター化行ストアのみが寄与します。 LOB および行ストア割り当てユニットは、それぞれの `partition_id`/`hobt_id` 結合を使用します。空のパーティションは表示されたままになります。
- `LOCK_ESCALATION` および有効な変更追跡では、CREATE の後に個別の ALTER TABLE 操作が生成されます。列の追跡は保持されます。カタログは、フラグとして解析できないオブジェクト ID を保存するのではなく、ブール値として存在の追跡を投影します。大きな値と従来の text-in-row ストレージ オプションでは、別の `sp_tableoption` 操作が使用されます。既定のカタログ フラグは、無効な CREATE TABLE オプションとして出力されません。無効な LOCK_ESCALATION 値は明示的に失敗します。
- ON/OFF オプションの解析では、オプション名ではなく設定された値が使用されます。
- SQL Server 10 進数/数値シーケンスは、無効な小数部のデフォルトを継承する代わりに、整数スケール 0 を保持します。ゼロ以外のシーケンス スケールは明らかに失敗します。
- SQL Server NO CACHE シーケンスは、XML/DDL/再読み込み後に NO CACHE を保持します。 Oracle NOCACHE シーケンスは、無効な CACHE 0 の代わりに NOCACHE を発行します。 ORDER は保持されます。元の Oracle シーケンス開始値と移行高水位保証は、ALL_SEQUENCES からは推測できず、これらのチェックでは要求されません。
- 2016 より前のテーブル クエリは `sys.indexes.compression_delay` を参照しません。リゾルバーの境界とその後のクエリは保持されます。

回帰カバレッジには、1 対多のパーティション クエリ数の比較、Oracle 複合ローカル インデックス XML/DDL/reread、および SQL Server パーティション テーブルと既存の Docker ベースラインでのフィルタリングされた INCLUDE/DESC インデックス XML/DDL/reread が含まれます。バージョン境界単体テストは、古い Oracle/SQL Server インストールを認定しません。この作業は、すべてのベンダーの機能や展開を包括的に認定するものではありません。 DB リンク資格情報の抽出、任意のドメイン インデックス、および高度なメモリ最適化/グラフ/時間/台帳 DDL には、別の集中的なカバレッジが必要です。外部データベースはこの監査では使用されません。

Catalog 参照: [Oracle パーティション キー](https://docs.oracle.com/en/database/oracle/oracle-database/18/refrn/ALL_PART_KEY_COLUMNS.html)、[Oracle インデックス サブパーティション](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/ALL_IND_SUBPARTITIONS.html)、[SQL Server アロケーションユニット](https://learn.microsoft.com/ja-jp/sql/relational-databases/system-catalog-views/sys-allocation-units-transact-sql?view=sql-server-ver17)、および [SQL Server 変更追跡](https://learn.microsoft.com/en-us/sql/relational-databases/track-changes/enable-and-disable-change-tracking-sql-server)。


検証コマンド (Java 21、リポジトリ Gradle ラッパー、所有する使い捨てローカル テストコンテナのみ):

```powershell
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-core-sqlserver:test :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OracleMetadataReaderTest*' --tests '*sqlserver.*MetadataReaderTest*' :sqlapp-command:test :sqlapp-gradle-plugin:test --continue --console=plain
```

開発実行では、LONG ストリームの順序付け、一般的な Oracle インデックス構文、SQL Server テーブル オプション、引用符で囲まれていない PRIMARY ファイル グループ、および上記の 10 進シーケンス スケールの問題が露呈して失敗しました。それらの発見は修正されました。 1 つの重複する Gradle テスト呼び出しも、生成された結果ファイルをめぐって競合しました。最終検証では、重複した呼び出しが終了した後にシリアル実行を使用します。


最終検証: **BUILD SUCCESSFUL** (3 分 38 秒)。すべての 843 テスト ケースに合格しました。失敗やスキップはありません:

 | 範囲 | テストに合格する | 
| --- | ---: |
 | Oracle 単体テスト | 108 | 
 | SQL Server 単体テスト | 101 | 
 | Oracle 23ai + SQL Server 2017/2019/2022/2025 メタデータ Docker テスト | 10 | 
 | コマンドテスト | 543 | 
 | Gradle プラグインのテスト | 81 | 

10 コンテナーのケースには、1 対多のクエリ数、Schema XML/DDL 再作成、有効化/無効化された Oracle 制約、ローカル インデックス パーティション名とストレージ、Oracle シーケンス キャッシュ/順序、SQL Server 10 進数およびキャッシュされていないシーケンス、フィルターされた INCLUDE/DESC インデックス、列追跡による変更追跡を有効にしました。使い捨てローカルコンテナ内の所有された一時スキーマ/テーブルとデータベースのみが変更されました。外部データベースまたは運用データベースにはアクセスしませんでした。生成されたビルド 成果物はソース diff に意図的に保持されません。


### Db2、SQLite、および SAP HANA メタデータ監査 (2026-10-11) {#db2-sqlite-and-sap-hana-metadata-audit-2026-10-11}

この監査は、パブリック API、依存関係、構成形式、または Schema XML 形式を変更することなく、既存のDialectを強化します。変更は `sqlapp-core-db2`、`sqlapp-core-sqlite`、および `sqlapp-core-saphana` によって所有されます。ローカル統合の範囲は `sqlapp-core-dialect-test` です。

- **Db2 LUW:** シーケンス メタデータは、カタログ `CACHE=1` を `NO CACHE` として認識します。生成では、`ORDER` が保持され、無効なキャッシュとカタログ センチネル値に対して、無効な `CACHE 0`/`CACHE 1` の代わりに `NO CACHE` が発行されます。 10 進シーケンス型はスケール 0 の精度を保持します。ゼロ以外のスケールは拒否されます。バルク パーティション リーダーは、正確に選択されたスキーマ/テーブルのペアの外側の行をスキップし、空の選択をスキップします。リゾルバーとサポートされている古いカタログ ブランチは変更されていません。これは LUW の補償範囲であり、z/OS または IBM i の Db2 に関する請求ではありません。
- 3.16 以降の **SQLite:**、テーブル値 PRAGMA は、選択したテーブル全体で列、インデックス、主キー、UNIQUE、CHECK、および外部キーのメタデータをバッチ処理します。テーブルオプションはまとめてフェッチされます。テーブルの詳細には、1 つまたは 8 つのテーブルに対して 6 つのステートメントが必要ですが、インデックスまたは列ごとに追加の SELECT はありません。テーブルの列挙は別のものです。 `table_xinfo` は 3.26 から使用されます。以前のバージョンでは `table_info` が保持されます。ビューは列の読み取りに引き続き適格です。 Schema パラメータは、接続されたデータベースを分離した状態に保ちます。インデックス生成では部分的な述語が保持され、SQLite のインデックス スキーマ / 修飾されていないテーブル構文が使用され、添付されたスキーマが自動的に修飾されるようになりました。オプションの `sqlite.index.keys` の詳細では、COLLATE、式、ソート順序を含む完全なキー SQL が保持されます。これはモデル化されたキー列よりも優先されます。これらの列を編集する呼び出し元は、それを更新または削除する必要があります。 SQLite で作成された自動インデックスは、独立した CREATE INDEX ステートメントとして出力されません。式インデックスのソート順序と部分的な述語は保持され、引用符で囲まれた識別子、式文字列、またはコメント内の `WHERE` が述語と誤認されることはありません。 3.16 より前では、従来のオブジェクトごとの PRAGMA/JDBC パスが残ります。これらのリリースにはテーブル値 PRAGMA がないため、列/インデックス/FK 詳細に同等のカタログ結合はありません。
- **SAP HANA:** シーケンス読み取りでは、Java `long` を超える 10 進数の開始番号、キャッシュ サイズ/状態、作成時間を保持します。ローカルで検証された `CACHE_SIZE=1` 表現はキャッシュなしとして扱われます。生成では、`NO CACHE` と既存のオプションの `RESET_BY_QUERY` 仕様が `RESET BY <query>` として保持されます。パーティション読み取りでは、空の選択と、要求されたスキーマ/テーブルのペアの外側の行がスキップされます。ハッシュ サブパーティションのサイズでは、第 1 レベルのカウントを繰り返すのではなく、第 2 レベルのカウントが使用されます。既存の HANA プラットフォームと HANA クラウド リゾルバーの境界は変更されません。

テストでは、SQLite インメモリ データベース、定数クエリ数、アタッチされたスキーマ、生成された列、ROWID キーがカバーされます。モック化されたメタデータ チェックは、大規模なシーケンスの開始、パーティション ルーティング、および空の選択をカバーします。ローカルの使い捨てデータベース テストは、Db2 11.5.8 / 12.1.5 および SAP HANA Express 2.00.088 をカバーし、シーケンス XML → DDL → 再読み込みを含みます。外部データベースや運用データベースは使用されません。 Schema 再作成テストは、ライブ シーケンス移行の最高水準点ではなく、構成を検証します。古い Db2/HANA インスタンスとマネージド HANA クラウドは、これらのローカル テストによって認定されません。特殊なストレージ、セキュリティ、高度な DDL 機能には、引き続き重点的な対応が必要です。

検証では、Java 21 とリポジトリ ラッパーを使用します。

```powershell
.\gradlew.bat :sqlapp-core-db2:test :sqlapp-core-sqlite:test :sqlapp-core-saphana:test --continue --console=plain
.\gradlew.bat :sqlapp-core-db2:test :sqlapp-core-sqlite:test :sqlapp-core-saphana:test :sqlapp-core-dialect-test:dockerTest --tests '*db2.*MetadataReaderTest' --tests '*saphana.SapHanaMetadataReaderTest' --tests '*sqlite.SqliteMetadataReaderTest' :sqlapp-command:test :sqlapp-gradle-plugin:test --continue --console=plain
```

最後の集中モジュールの実行は、失敗、エラー、スキップもなく、**128 テスト** (Db2 40、SQLite 61、HANA 27) に合格しました。ローカル データベース/依存モジュール マトリックスは **BUILD SUCCESSFUL** (10 分 15 秒)、最後の SQLite デフォルト スキーマ修正後の最終モジュール/依存モジュール検証は **BUILD SUCCESSFUL** (48 秒) でした。結合された最終結果は **758 テストに合格** で、失敗、エラー、スキップはありません。

 | 範囲 | テスト | 
| --- | ---: |
 | Db2ユニット | 40 | 
 | SQLiteユニット/インメモリ統合 | 61 | 
 | HANAユニット | 27 | 
 | Db2 11.5 / 12.1、HANA Express、SQLite メタデータ統合 | 6 | 
 | コマンド | 543 | 
 | Gradleプラグイン | 81 | 

最後の依存性検証コマンドは次のとおりです。

```powershell
.\gradlew.bat :sqlapp-core-db2:test :sqlapp-core-sqlite:test :sqlapp-core-saphana:test :sqlapp-command:test :sqlapp-gradle-plugin:test --continue --console=plain
```

ドキュメントリンク/フェンスの検証も合格しました。生成されたファイルは意図的に保持されません。この監査の一時ログと追跡されたビルド出力の変更のみがクリーンアップされました。開発実行により、カタログのキャッシュなしセンチネルと、Schema 数値型とリーダーの親子関係に関するテスト フィクスチャの仮定が捕捉され、修正されました。失敗した開発実行は、成功した検証としてカウントされません。

主な参照: [SQLite PRAGMA の機能](https://www.sqlite.org/pragma.html#pragfunc)、[SQLite 3.26 table_xinfo 境界](https://sqlite.org/releaselog/3_26_0.html)、[Db2 LUW CREATE SEQUENCE](https://www.ibm.com/docs/en/db2/11.1.0?topic=statements-create-sequence)、[HANA SEQUENCES カタログ](https://help.sap.com/docs/SAP_HANA_PLATFORM/4fe29514fd584807ac9f2a04f6754767/20cf0e79751910149462bf9e7d571ab8.html)、および [HANA RESET BY / キャッシュ構文](https://help.sap.com/docs/hana-cloud-database/sap-hana-cloud-sap-hana-database-sql-reference-guide/alter-sequence-statement-data-definition)。


## 残りのDialectメタデータとシーケンス監査 (2026-10) {#remaining-dialect-metadata-and-sequence-audit-2026-10}

このバッチは、MySQL (および継承された MariaDB)、Firebird、H2、HSQLDB、Informix、SAP ASE (`sqlapp-core-sybase`) および Vertica (`sqlapp-core-virtica`) を変更します。パブリック API、Schema XML 形式と依存関係のバージョンは変更されません。 MDB は引き続き移行可能です。 Phoenix と Spanner はモジュール回帰スコープに含まれています。これは、新しいサーバー/クラスターの適用範囲を意味するものではありません。

- MySQL/MariaDB インデックスは、カタログ、スキーマ、**テーブルとインデックス** ごとにグループ化されています。テーブルは、列をマージせずに同じインデックス名を使用できます。インデックスのコメントは、内部の `COMMENT` ステータスではなく、`INDEX_COMMENT` から取得されます。セットベースの取得は保持されます。統合テストは、複数テーブルの読み取りに対して 1 つの統計 SELECT をアサートします。この修正は、サポートされている MySQL/MariaDB リーダーによって共有されます。
- HSQLDB シーケンスは、`Y` との互換性を維持しながら、カタログの `YES` サイクル フラグを認識します。インメモリ テストでは、循環シーケンスと非循環シーケンスの両方が再作成され、開始、増分、および境界が比較されます。
- H2 2.x シーケンス CREATE DDL は、MINVALUE、MAXVALUE、および CYCLE を保持します。そのリーダーは、宣言されたデータ型と数値メタデータも保持します。 H2 1.x は、既存の句選択とカタログ クエリを保持します。キャッシュ サイズ 0/1 または明示的に無効化されたキャッシュは NO CACHE を生成します。負のサイズは明らかに失敗します。インメモリ再作成は、INTEGER のタイプ、境界、サイクル、およびキャッシュなしの動作をチェックします。
- Firebird 3.0+ シーケンス CREATE DDL は、START WITH および INCREMENT BY を保持します。 Firebird 2.x の工場出荷時の動作は変更されていません。 START WITH はカタログ メタデータとして保存されます。 Firebird 3 の最初に生成された値は、サーバー セマンティクスに従って、開始 + インクリメントのままになります。パッケージ CREATE の登録では、`java.lang.Package` ではなく Schema パッケージ クラスが使用されるようになりました。単体テストでは、2.5/3.0/5.0 の選択がカバーされます。
- Informix には、Dialectが所有するシーケンス CREATE ファクトリがあります。サポートされていない AS 型構文を省略し、無効/ゼロ キャッシュの場合は NOCACHE を発行し、ネガティブまたは有効なサイズ 1 キャッシュを拒否します (Informix では少なくとも 2 つのキャッシュ値が必要です)。シーケンス リーダーは、カタログ キャッシュが有効かどうかを反映します。 JDBC シーケンスの事前割り当ては、Informix リクエストを最大 100 値のクエリに分割します。生成された `SEQUENCE_NEXT_VALUES` SQL を直接実行する呼び出し元は、`Dialect.getSequenceQueryBatchSize()` を尊重する必要があります。
- Vertica シーケンス CREATE/ALTER は無効化されたキャッシュを尊重し、0/1 を NO CACHE としてサイズ設定します。負のサイズは明らかに失敗します。そのリーダーはキャッシュの有効化を反映します。シーケンス カタログには元の START 値がありません。CURRENT_VALUE は配布状態であり、元の開始または安全な移行の最高水準点として扱われません。
- ASE 通常および一意のインデックス リーダーには、行をグループ化するときにテーブル ID も含まれます。合成カタログ テストは、別個のテーブル上の同じ名前のインデックスを対象とします。

このバッチのローカルの使い捨て統合カバレッジ: MySQL 5.7/8.0/8.4、MariaDB 10.5/11.4/11.8、Firebird 3.0、Informix 14.10 および Vertica CE 25.1。埋め込みカバレッジは、リポジトリの H2 ドライバーと HSQLDB ドライバーを使用します。外部サービスと運用データベースにはアクセスしません。古いサーバー リリース、Firebird 5 ライブ シーケンス再作成、ASE ライブ同名メタデータ、および Phoenix クラスターは、このバッチの実サーバー検証の対象外のままです。 Vertica の投影、セグメンテーション、および KSAFE は別個の作業のままです。

参照: [H2 シーケンス文法](https://h2database.github.io/html/grammar.html)、[HSQLDB シーケンス](https://hsqldb.org/doc/guide/databaseobjects-chapt.html)、[Firebird 3 シーケンス セマンティクス](https://www.firebirdsql.org/file/documentation/chunk/en/refdocs/fblangref30/fblangref30-ddl-sequence.html)、[Informix キャッシュ ルール](https://www.ibm.com/docs/en/informix-servers/12.10.0?topic=css-cache-nocache-option)、[Vertica シーケンス構文](https://docs.vertica.com/11.1.x/en/sql-reference/statements/create-statements/create-sequence/)、および [Vertica シーケンスカタログ](https://docs.vertica.com/11.1.x/en/sql-reference/system-tables/v-catalog-schema/sequences/)。


この監査の検証コマンド (Java 21、リポジトリ ラッパー):

```powershell
.\gradlew.bat :sqlapp-core-mysql:test :sqlapp-core-mariadb:test :sqlapp-core-firebird:test :sqlapp-core-h2:test :sqlapp-core-hsql:test :sqlapp-core-informix:test :sqlapp-core-sybase:test :sqlapp-core-virtica:test :sqlapp-core-mdb:test :sqlapp-core-phoenix:test :sqlapp-core-spanner:test :sqlapp-command:test :sqlapp-gradle-plugin:test --continue --console=plain
.\gradlew.bat :sqlapp-core-dialect-test:dockerTest --tests '*mysql.*MetadataReaderTest' --tests '*mariadb.*MetadataReaderTest' --tests '*firebird.Firebird30MetadataReaderTest' --tests '*informix.InformixBulkInsertTest.recreatesUncachedSequence' --tests '*virtica.VirticaBulkInsertTest.recreatesUncachedSequence' --console=plain
```

開発検証では 2 つのテスト コンパイル エラー (保護されたリーダー アクセサーと制約フルエント セッターの戻り値の型) が検出されました。どちらも修正されました。これらの中間で失敗した実行は、検証に合格したものとしてカウントされません。キャッシュの無効化はサイズなしでも機能します (`cache=false`、`cacheSize` なし)。これは SQL 工場回帰テストでカバーされます。既定のキャッシュは変更されません。


最終検証: **1,017 テストに合格**、失敗、エラー、スキップはありません。最後のモジュール/依存コマンドは 18 秒で成功しました (前回の完全な実行と増分最終チェック)。使い捨てデータベース マトリックスは 3 分 05 秒で成功しました。

 | 範囲 | テスト | 
| --- | ---: |
 | `sqlapp-core-mysql` | 78 | 
 | `sqlapp-core-mariadb` | 34 | 
 | `sqlapp-core-firebird` | 13 | 
 | `sqlapp-core-h2` | 48 | 
 | `sqlapp-core-hsql` | 46 | 
 | `sqlapp-core-informix` | 9 | 
 | `sqlapp-core-sybase` | 30 | 
 | `sqlapp-core-virtica` | 30 | 
 | `sqlapp-core-mdb` | 42 | 
 | `sqlapp-core-phoenix` | 7 | 
 | `sqlapp-core-spanner` | 40 | 
 | `sqlapp-command` | 543 | 
 | `sqlapp-gradle-plugin` | 81 | 
 | 使い捨てデータベースマトリックス | 16 | 

ドキュメントの検証に合格しました (670 ローカル リンク、59 に到達可能な現在のページ、閉じられたコード フェンス)。生成されたファイルは意図的に保持されません。


## EDB Oracle 互換製品Dialect (2026-10-13) {#edb-oracle-compatible-product-dialect-2026-10-13}

EDB Postgres Advanced Server 14 ～ 18 に `sqlapp-core-edb-oracle` を追加しました。この名前は、EPAS を EDB の PostgreSQL のみのディストリビューションと区別します。初期バージョンは、一致する PostgreSQL メタデータ/SQL の動作を継承し、独自のDialectと一括プロバイダーを登録します。既存の API と Schema XML 形式は変更されません。 `sqlapp-core-postgres` への依存関係は、ドライバーを追加せずに、既存の実装と PostgreSQL JDBC 依存関係を再利用します。設定、パブリケーションの集約、およびオプトイン統合テストの接続には、新しいモジュールが含まれています。コマンドと Gradle タスク API は変更されません。

Oracle 固有の SPL/パッケージ/タイプ/カタログは、この初期ベースラインでは実装されていません。製品の検出では、データベースの初期化モードは確立されません。現在、COPY には `org.postgresql` BaseConnection が必要です。 EDB `com.edb` COPY のサポートは要求されていません。検出、サポートされているエイリアス、コマンド、および残りの認定作業については、[モジュールガイド](../sqlapp-core-edb-oracle/README.md) を参照してください。

集中モジュールのテストに合格しました (6)。 PostgreSQL コントロール テストはコンパイルされましたが、Docker が使用できなかったため、データベースの起動前に失敗しました。外部サーバーまたは EPAS サーバーには接続されませんでした。この追加に関してデータベースの検証は要求されていません。


最終的な Java 21 検証は成功しました:

```powershell
.\gradlew.bat :sqlapp-core-edb-oracle:test :sqlapp-core-edb-oracle:assemble :sqlapp-core-postgres:test --continue --console=plain
```

**271 テストに合格**: EDB 6、PostgreSQL 265;失敗/エラー/スキップはゼロです。新しいモジュールの組み立てに成功しました。ドキュメント検証に合格しました (704 ローカル リンク、62 に到達可能な現在のページ、閉じられたコード フェンス)。上記の Docker 環境の障害は未解決のままです。コンパイルからデータベース テストの成功が推測されることはありません。生成されたファイルは意図的に保持されません。


### EPAS スタンドアロン SPL およびタイプ認識のフォローアップ {#epas-standalone-spl-and-type-recognition-follow-up}

EPAS 14–18 には、最も近い PostgreSQL バージョンの動作を維持し、関数リーダー フックのみを置き換えるDialectローカルのカタログ/スキーマ リーダー サブクラスが追加されました。スタンドアロンの `edbspl` 関数/プロシージャは、実行可能ファイル CREATE DDL を `definition` に保存し、オーバーロードされた ID を保持し、ルーチン/引数タイプごとの検索 SELECT を回避します。 1 つのセットベースの pg_catalog クエリは、要求されたセットを読み取ります。完全な DDL は、Schema XML および SQL の世代を通じて自己完結型のままになります。要求された DDL が見つからない場合は失敗します。

VARCHAR2/NVARCHAR2、NUMBER (負のスケールを含む) および RAW は、PostgreSQL の優先タイプを変更せずに、既存の Schema タイプを通じて認識されます。生のバイトは BLOB/BYTEA セマンティクスを使用します。 EPAS Redwood DATE はタイムスタンプとして保存され、プレーン PostgreSQL DATE は日付のみのままでなければならないため、DATE はグローバルに再マッピングされません。既存の API、依存関係のバージョン、Schema XML 形式は変更されません。

これらの追加には合成/ユニットの範囲が含まれます。 EPAS の実行はまだ検証されていません。 Docker は再チェックされましたが、引き続き利用できないため、新しい実データベース パスは要求されません。パッケージの仕様/本体、同義語、およびデータベース リンクは保留中のままです。 [更新された範囲と参照](../sqlapp-core-edb-oracle/README.md)を参照してください。


フォローアップ検証 (Java 21 / リポジトリ ラッパー):

```powershell
.\gradlew.bat :sqlapp-core-edb-oracle:test :sqlapp-core-edb-oracle:assemble :sqlapp-core-postgres:test :sqlapp-core-dialect-test:compileDockerTestJava --continue --console=plain
```

**275 テストに合格しました** (EDB 10、PostgreSQL 265; 失敗/エラー/スキップなし)。モジュールのアセンブリと統合テストのコンパイルは成功しました。 Docker 名前付きパイプが使用できなかったため、このフォローアップではデータベース テストは実行されませんでした。中間のテストフィクスチャエラーとエイリアス精度の損失は、最終検証の前に修正されました。 NUMBER は明示的な RegexColumnTypeMatcher を使用します。既存の DbDataType.addPetternColumnTypeMatcher オーバーロードは現在、提供された MatcherColumn コールバックを無視します。この個別の共有メソッドの欠陥は、このDialectローカル パッチによって変更されないため、共通の修正の前に呼び出し元の監査を行う価値があります。


### EPASパッケージ仕様・本体フォローアップ {#epas-package-specificationbody-follow-up}

パッケージと PackageBody リーダー/ファクトリは、EPAS 14 ～ 18 に配線されています。文書化された ALL_SOURCE カタログは sys/pg_catalog で検出され、リーダーごとに 1 つのセットベースのクエリで読み取られます。ソース行は順序付け/改行境界を保持します。フィルターはバインドされています。ソースが欠落している場合や宣言が認識されない場合は失敗します。完全な、スキーマ修飾された CREATE OR REPLACE 定義は、Schema XML および DDL 出力にも残ります。 DROP PACKAGE および DROP PACKAGE BODY ファクトリは、一致する PostgreSQL ファクトリ ベースラインを保持します。

合成カバレッジは、制限された SELECT カウント、フィルター、欠落カタログ、障害伝播、仕様/本文ヘッダー、スキーマ引用、XML および CREATE/DROP をチェックします。実際の EPAS の実行は要求されません。 Docker がチェックされましたが、利用できないままです。互換性カタログが存在しない場合、パッケージは返されません。権限フィルタリング、ラップされたソース、ヘッダーの前のコメント、および実際のサーバー DDL には、EPAS 検証が必要です。シノニム、データベース リンク、および残りの Oracle 固有のタイプはまだ保留中です。参照については、[モジュールガイド](../sqlapp-core-edb-oracle/README.md) を参照してください。


最終パッケージのフォローアップ検証: **280 テストに合格しました** (EDB 15 + PostgreSQL 265)、失敗/エラー/スキップはありません。モジュールのアセンブリと統合テストのコンパイルは成功しました。 Java 21 コマンド:


```powershell
.\gradlew.bat :sqlapp-core-edb-oracle:test :sqlapp-core-edb-oracle:assemble :sqlapp-core-postgres:test :sqlapp-core-dialect-test:compileDockerTestJava --continue --console=plain
```

実際のデータベース テストは実行されませんでした。 pg_proc とのパッケージ メンバーの対話、ソース カタログの可視性、および EPAS の実行には、引き続きサーバー資格が必要です。


### EDB Docker マトリックスとシノニム/データベースリンクのフォローアップ (2026-10-13) {#edb-docker-matrix-and-synonymdatabase-link-follow-up-2026-10-13}

このフォローアップには Docker が利用可能でした。 EDB Dialectには、プライベート/PUBLIC シノニムとデータベース リンク リーダーが追加され、リーダーごとに 2 つのセットベースの SELECT、バインドされたフィルター、および限定された互換性カタログの検出が追加されました。シノニム ターゲットは、table_owner ではなく table_schema_name を使用し、所有者とスキーマの区別を維持します。 CREATE/DROP ファクトリは、ローカル/リモートの同義語と両方のリンク可視性タイプを処理します。

データベース リンク メタデータはパスワードやユーザー マッピングを選択したり、リモート ターゲットに接続したりすることはありません。リンクを再作成するには、発信者が指定したユーザー/パスワード、完全な接続文字列、および edb.dbLink.transport (postgres_fdw、oci、またはレガシー) が必要です。リモート カタログ タイプは個別に保持され、トランスポートを意味しません。認証情報が暗号化されているか欠落している場合、およびサポートされていないトランスポート値は失敗します。 SQL リテラルは引用符/バックスラッシュを保持します。プライベート リンクは、既存の所有者キー付き DbLink モデル表現を使用します。所有者/スキーマの添付ファイルの制限が文書化されています。

EPAS ルーチン クエリは、オプションの nspparent メタデータを通じてパッケージ メンバーの子名前空間を除外します (JSON ルックアップは、通常の PostgreSQL との互換性を維持します)。ネイティブ PostgreSQL ルーチン メタデータ/DDL の再作成がコントロール マトリックスで検証されました。オプションのベンダーフィールドとパッケージ/SPLメタデータ/DDLを修飾するには、実際のEPASサーバーがまだ必要です。サポートされていない EDB カタログ列は直接クエリされません。

最後に実行されたコマンド (Java 21 / リポジトリ ラッパー):

```powershell
.\gradlew.bat :sqlapp-core-edb-oracle:test :sqlapp-core-edb-oracle:assemble :sqlapp-core-postgres:test :sqlapp-core-dialect-test:edbOracleCompatibilityTest --continue --console=plain
.\gradlew.bat :sqlapp-core-dialect-test:edbOracleCompatibilityTest --continue --console=plain
```

**309 テストに合格**、障害/エラー/スキップなし: EDB ユニット 19、PostgreSQL ユニット 265、および 5 の各 PostgreSQL 14.22/15.17/16.13/17.9/18.4 (25) の制御テスト。モジュールの組み立てに成功しました。制御テストでは、通常の PostgreSQL 検出、呼び出し元トランザクションの保存、COPY/upsert ロールバック、シーケンス/インデックスとルーチンの再作成、およびシミュレートされた ALL_SOURCE/ALL_SYNONYMS/ALL_DB_LINKS クエリが実行されます。シミュレートされたビューは、Oracle 文法や EPAS 動作ではなく、クエリの実行とマッピングを検証します。

中間開発では、リモート同義語の空白アサーションと、独自のタスクをキャプチャする Gradle タスク順序クロージャをキャッチしました。どちらも最終的な検証が成功する前に修正されました。生成された出力は意図的に保持されません。

EPAS イメージがローカル インベントリに存在しませんでした。実際の EPAS Oracle モード、カタログ名前空間/可視性/PUBLIC マーカー、パッケージ メンバー フィルター、ネイティブ Oracle DDL/types/empty-string の動作、および com.edb ドライバー COPY は未検証のままです。レジストリ資格情報/ライセンス、外部データベース、またはリモート リンク ターゲットにはアクセスされませんでした。既存のパブリック API/Schema XML/依存関係のバージョンは変更されません。使用法、資格の境界、公式リファレンスについては、[現在のEDBガイド](../sqlapp-core-edb-oracle/README.md) を参照してください。

## Aurora MySQL 実装境界 {#aurora-mysql-implementation-boundary}

`sqlapp-core-aurora-mysql` は、継承された MySQL リーダーおよびファクトリーを通じて、Aurora 3.x / MySQL 8.0 および Aurora 8.4 / MySQL 8.4 をサポートします。実際のAuroraの実行は未検証です。 [使用法、検出、制限事項](../sqlapp-core-aurora-mysql/README.md)を参照してください。

Aurora MySQL 2026-11-03 でのアップストリーム検証 (Java 25 / リポジトリ ラッパー):

```powershell
.\gradlew.bat :sqlapp-core-dialect-test:auroraMySqlCompatibilityTest :sqlapp-core-aurora-mysql:test --console=plain
```

MySQL 8.0.46 および 8.4.11 はそれぞれ、6 つの統合テストすべて (合計 12) に合格し、失敗、エラー、スキップはありませんでした。対象範囲には、ネイティブ/ポータブル タイプのメタデータと DDL の再作成、テーブルの主キーの適用とビューの再作成、バルク テキスト/バイナリの保存、呼び出し元所有の INSERT/UPSERT ロールバック、所有の UPSERT コミットの可視性、およびトランザクション変更を伴わない通常の MySQL 検出が含まれます。 Aurora 単体テスト タスクは、以前の 21 テストの成功した実行からの UP-TO-DATE でした。実際の AWS Aurora はアクセスされませんでした。 AWS の陽性識別は模擬テストのままです。この検証ステップでは、運用 API、構成形式、または依存関係のバージョンは変更されません。画像ダイジェストおよび残りの Aurora 固有の資格については、[検証記録](../sqlapp-core-aurora-mysql/README.md) を参照してください。ビルド出力は無視されます。
