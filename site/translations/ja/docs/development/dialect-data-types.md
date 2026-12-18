# Dialect データ型回帰チェック {#dialect-data-type-regression-checks}

MySQL、Oracle、SQL Server、SAP HANA、Db2、H2、および HSQLDB モジュールには、ネイティブ タイプの解決、正確なタイプの SQL、およびパブリック CREATE TABLE 生成の `*DataTypeMatrixTest` テストがあります。また、ソース ネイティブ型名を持たず、ソース DOUBLE/DOUBLE PRECISION 名が保持されているポータブル `DataType.DOUBLE` もチェックします。 H2 および HSQLDB は、ローカルのインメモリ データベースで生成されたテーブル DDL を実行します。これらのチェックは外部データベースには接続しません。

代表的なリゾルバーのバージョンは、MySQL 5.7/8.0/8.4/9.0、Oracle 11.2/19/23、SQL Server 2005/2008/2022、SAP HANA 1/2 およびクラウド (メジャー 4)、Db2 LUW 10.5/11.5/12.1、H2 です。 1.4/2.2 および HSQLDB 2.1/2.7。 SQL Server DATE は、SQL Server 2008 より前に使用不可として明示的にチェックされます。

## 修正されたマッピング {#corrected-mappings}

 | Dialect | 行動 | 
| --- | --- |
 | MySQL | 指定されていない FLOAT 精度は 24 を使用します。 REAL は、既定の SQL モードでは DOUBLE に解決されます。明示的な FLOAT 精度は引き続き利用可能です。 | 
 | Oracle | FLOAT のデフォルトは精度 126 です。 XMLType は長さを指定せずに出力されます。 | 
 | SQL Server | FLOAT のデフォルトは、ポータブル DOUBLE フォールバックを含む精度 53 です。 XML は、SQL Server 2005 から長さなしで出力されます。 | 
 | SAP HANA | TIME は小数精度なしで出力されます。ネイティブ SMALLINT は SMALLINT のままです。ポータブル署名付き TINYINT は依然として SMALLINT を出力します。 | 
 | Db2 | TIME には精度修飾子がありません。ネイティブ XML およびレガシー XMLVARCHAR/XMLCLOB モデルのスペルは SQLXML に解決され、XML を生成します。 | 
 | H2 | BIT と BOOL は BOOLEAN に解決され、BLOB は独自のマッチャーを保持します。 | 
 | HSQLDB | テストされた宣言には運用上の変更は必要ありませんでした。 | 

修正は、所有するDialectモジュールに残ります。パブリック Java API、構成形式、メタデータ クエリ、およびリゾルバーのバージョン境界は変更されていません。誤って分類された既存の保存モデルは書き換えられません。必要に応じてメタデータを再読み取りします。 MySQL REAL_AS_FLOAT モードは、これらのオフライン チェックでは推論されません。

## 検証 {#validation}

共通型マッチングでは、マッチャーによって提供される明示的なネイティブ型名が保持されます。それ以外の場合は、登録された型名が使用されます。どちらの正規表現マッチャーコンビニエンス メソッドも、提供されたコールバックを実行します。したがって、PostgreSQL 範囲宣言と複数範囲宣言は、Schema 列に具体的な名前を保持します。 ENUM/SET リストは、引用符で囲まれた値の外側のカンマでのみ分割され、既存の引用符で囲まれた表現とエスケープが保持されます。終了していない引用符で囲まれた値はエラーを引き起こします。明示的な文字長は最大値が設定されていない場合でも適用されますが、設定されたデフォルトと最大長は既存の動作を維持します。プレフィックス/ミドル/サフィックス精度マッチャーには、名前付きタイプ グループは必要ありません。

これらの一般的な変更に焦点を当てた回帰コマンド:

```powershell
.\gradlew.bat :sqlapp-core:test --tests 'com.sqlapp.data.db.datatype.*' --offline
.\gradlew.bat :sqlapp-core-postgres:test --tests '*PostgresTest' --tests '*PostgresModernSchemaSqlTest' --tests '*PostgresDataTypeMatrixTest' --offline
.\gradlew.bat :sqlapp-core-mysql:test --tests '*MysqlDataTypeMatrixTest' --offline
.\gradlew.bat :sqlapp-command:test --tests '*ConfigFileTypeTest' --tests '*GeneratorSettingFileTypeTest' --offline
```

リポジトリ ラッパーと Java 25 を使用して最小のスコープを実行します。次に例を示します。

```powershell
.\gradlew.bat :sqlapp-core-mysql:test --tests '*DataTypeMatrixTest'
```

`oracle`、`sqlserver`、`saphana`、`db2`、`h2`、および `hsql` についても繰り返し、テスト フィルターを使用せずに 7 つのモジュール テスト タスクを実行します。フィルタリングされたタスクを結合する場合は、各タスクの後に `--tests` を個別に指定します。

これらのテストは、既存のメタデータ、精度、ベンダー固有、およびバージョン境界のテストを補完します。オフライン マトリックスに合格するということは、すべてのデータベース バージョン、SQL モード、拡張タイプ、または JDBC 変換がサーバー上でテストされていることを保証するものではありません。

4 つの既存の H2 テスト クラスも、さまざまな再帰的 Schema ジェネリック型をマージする式の代わりにステートメント分岐を使用します。これにより、同じテスト入力とアサーションを保持しながら、過度の Java 25 コンパイラー作業が回避されます。

### レビュー結果 (2026-11-01) {#review-results-2026-11-01}

7 つのモジュール スイート、MariaDB (MySQL の依存Dialect) およびコマンド テストは、Java 25 およびラッパーを使用して実行されました。

```powershell
.\gradlew.bat :sqlapp-core-mysql:test :sqlapp-core-oracle:test :sqlapp-core-sqlserver:test :sqlapp-core-saphana:test :sqlapp-core-db2:test :sqlapp-core-h2:test :sqlapp-core-hsql:test :sqlapp-core-mariadb:test :sqlapp-command:test --continue --max-workers=2 --console=plain
```

Db2 スイートは、古い XMLVARCHAR/XMLCLOB の期待値を修正された XML 登録に更新した後、再実行されました。これらのスイート全体で、2,840 のパスと 5 つの失敗があり、スキップされたテストはありませんでした。残りのエラーは、別の出力ディレクトリにコンパイルされた MySQL/H2 タイプ登録の HEAD バージョンでも再現されます。この比較では、作業中のソース ファイルは元に戻されませんでした。

- MySQL `MySqlAlterTableFactoryTest2`: `testGetDdlDropIndex1`、`testGetDdlDropIndex3`、`testGetAddConstraint` は、制約/インデックスの変更とは関係のない追加の DATETIME 列 MODIFY を予期します。
- H2 `H2CatalogCoverageTest.recreatesFiltersAndDropsQualifiedSynonyms`: 両方のスキーマ バリアントはフル スイートでは失敗しますが、単独では成功します。削除されたシノニムは、スイート全体の実行で引き続きクエリできます。

これらは、以下で説明するフォローアップ修正前の結果です。新しい H2 BOOL/BIT/BLOB 回帰ケースは、古い登録では失敗し、修正された登録では成功します。外部データベースのテストは実行されず、追跡された生成ファイルは意図的に変更されませんでした。

7 つすべての `*DataTypeMatrixTest` クラスの最終的なフィルター処理された実行は、保持されたソース DOUBLE/DOUBLE PRECISION 名を含む、すべての 101 ケースに合格しました。各ネイティブ ケースでは、上記の代表的なリゾルバー バージョンが実行されます。

## サーバー認定とスイートの修正 (2026-11-02) {#server-qualification-and-suite-fixes-2026-11-02}

3 つの MySQL インデックス/制約テストは、要求されたインデックスまたは制約の変更のみを期待するようになりました。変更されていない NULL 可能 DATETIME 列には、MODIFY は必要ありません。個別の主キー テストでも、実際の null 可能性の変更をチェックします。

H2 の障害により、共有メタデータ機能のキャッシュの欠陥が明らかになりました。同じカタログ リーダー クラスは H2 1.x および 2.x を提供しますが、その子リーダーはDialectのバージョンによって異なります。リーダー クラスによってのみキー設定されたキャッシュは、1.x を使用した後に 2.x シノニムを非表示にし、DROP ファクトリーを残さない可能性があります。キャッシュにはDialectクラスも含まれ、同時マップが使用されるようになりました。 H2 テストでは、バージョン順序、サポートされているタイプ、生成された DROP 操作、および実際の同義語の削除の両方をチェックします。パブリック API、依存関係、およびシリアル化されたモデル形式は変更されません。

追跡範囲とサーバーのテストでも、次のマッピングが修正されました。

- Oracle ポータブル TINYINT は NUMBER(3,0) を使用し、INT は NUMBER(10,0) を使用するため、符号付きの最小値と最大値は一致します。ネイティブ NUMBER 宣言は、NUMBER(3,0)、NUMBER(10,0)、および NUMBER(19,0) を含む、DECIMAL のままです。より広い 10 進ドメインは、より狭い Java 整数ドメインを暗示してはなりません。 Oracle 11g 以降の XMLType ストレージ プロジェクションは、式なしで仮想として報告され、通常の XML 列として読み取られます。実際の仮想列には依然として式が必要です。
- SQL Server ネイティブ TINYINT は UTINYINT (0..255) に解決されます。ポータブル署名付き TINYINT は SMALLINT を発行します。これは、バージョン境界を変更することなく、SQL Server 2000 登録を継承するすべてのリゾルバー バージョンに適用されます。
- Db2 LUW ポータブル署名付き TINYINT は SMALLINT を発行します。 LUW にはスカラー TINYINT がありません。ネイティブ SMALLINT は引き続き SMALLINT に解決されます。 VECTOR INT8 は別個のままです。
- SAP ASE カタログ名 USMALLINT、UINT、および UBIGINT は、対応する符号なし型に解決され、UNSIGNED SMALLINT/INT/BIGINT を出力します。これにより、カタログ読み取り後の再作成が修正されました。 SQL 宣言自体はすでに認識されています。

保存されている既存のモデルは書き換えられません。メタデータを再読み取りして、修正されたネイティブ分類を取得します。 Oracle 整数 CREATE/ALTER SQL は、より広い精度を使用するようになりました。 SQL Server ネイティブ TINYINT コンシューマは、127 を超える値を受け取ることができます。

`DataTypeServerAssertions` は、オプトインで生成された DDL 受け入れテストを既存の所有コンテナー スイートに追加します。各宣言は解決され、サーバー上で作成され、Dialect列リーダーを通じて読み取られ、そのモデルから再作成されます。フローティング タイプはさらに 1.25 を往復します。符号付き整数はネイティブの最小値と最大値を使用し、符号なし整数型は最大値を使用し、文字長がチェックされます。ポータブル DOUBLE は、ソース名なしで、DOUBLE および DOUBLE PRECISION 名を保持してテストされます。これらは対象を絞った回帰宣言であり、すべてのベンダー タイプとバージョンを網羅的に認定するものではありません。

```powershell
.\gradlew.bat :sqlapp-core-dialect-test:dockerTest --tests '*verifiesDataTypeServerRoundTrips' --tests '*FirebirdSchemaRoundTripTest.dataTypeServerRoundTrips' --console=plain
```

このタスクでは、使い捨てのローカル データベース コンテナーとそのテスト資格情報を使用します。これらのコンテナ内のテスト オブジェクトのみを作成および削除し、コンテナの再利用はデフォルトで無効になっています。既存の外部サーバーには接続しません。 H2、HSQLDB、および SQLite は、ローカル データベース実行テストを保持します。

Informix のネイティブ SMALLINT/INTEGER/BIGINT 最小値は、Java の対応する符号付き最小値に 1 を加えたものです。サーバー テストでは、Java の全範囲が表現可能であると主張するのではなく、文書化されたネイティブ制限を使用します。 [IBM の整数の範囲](https://www.ibm.com/docs/en/informix-servers/14.10.0?topic=types-integer-data)を参照してください。 Oracle XMLType の論理列は、エンコードされたストレージ上で仮想としてレポートできます。回帰では、内部の非表示列を除いて、表示されている XML 列が再作成されます。 [Oracle XMLType ストレージ](https://www.oracle.com/technical-resources/articles/quinlan-xml.html)を参照してください。

### フォローアップユニットの結果 {#follow-up-unit-results}

Java 25 とラッパーは、コア (1,258)、MySQL (306)、H2 (305)、MariaDB (62)、PostgreSQL (383) にわたって失敗やスキップなしで 5,864 テストを完了しました。 Oracle (534)、SQL Server (178)、Db2 (387)、HANA (127)、HSQLDB (180)、Firebird (282)、Informix (107)、 SQLite (827)、ASE (108)、EDB (19)、およびコマンド (801)。

広範な検証およびフォローアップ コマンドは次のとおりです。

```powershell
.\gradlew.bat :sqlapp-core:test :sqlapp-core-mysql:test :sqlapp-core-h2:test :sqlapp-core-mariadb:test :sqlapp-core-postgres:test :sqlapp-core-oracle:test :sqlapp-core-sqlserver:test :sqlapp-core-db2:test :sqlapp-core-saphana:test :sqlapp-core-hsql:test :sqlapp-core-firebird:test :sqlapp-core-informix:test :sqlapp-core-sqlite:test :sqlapp-core-sybase:test :sqlapp-command:test --continue --max-workers=2 --console=plain
.\gradlew.bat :sqlapp-core-hsql:test --rerun-tasks --console=plain
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-core-sqlserver:test :sqlapp-core-db2:test :sqlapp-core-sybase:test :sqlapp-core-edb-oracle:test :sqlapp-command:test --continue --max-workers=2 --console=plain
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-core-edb-oracle:test --continue --console=plain
.\gradlew.bat :sqlapp-command:test --console=plain
```

集中的なキャッシュ、ファクトリ、タイプ マトリックス、および Oracle メタデータ テストがモジュール スイートの前に実行されました。最初の実行により、4 つの新しい整数出力アサーションと上記の実サーバー エラーが明らかになりました。これらは修正されて再実行されました。同時ビルドでは、テストの実行中にプロジェクト JAR も置き換えられ、HSQLDB およびサーバーの実行で ClassNotFound/NoClassDefFound エラーが発生しました。影響を受けたチェックは、プロジェクト ランタイム 成果物の一時コピーを使用して再実行されました。この検証のみのセットアップでは、リポジトリのビルド設定や依存関係は追加されません。追跡対象の生成ファイルは意図的に変更されていません。

### フォローアップサーバーの結果 {#follow-up-server-results}

最終的に結合された結果は、14 エンジン ケースと 213 ネイティブ/ポータブル列宣言が合格し、残りの失敗やスキップはありません。テストされたエンジンは次のとおりです。

 | 製品 | 実際のサーバーのバージョン | 
| --- | --- |
 | PostgreSQL | 18.4 | 
 | MySQL | 5.7.44, 8.0.46, 8.4.11 | 
 | Oracle | 26ai、製品バージョン 23.26.2.0.0 | 
 | SQL Server | 2025、製品バージョン 17.00.4065 | 
 | SAP HANA | 2.00.088.00.1760424921 | 
 | Db2 LUW | 12.1.5 (SQL120150) | 
 | Firebird | 2.5.9, 3.0.10, 4.0.2, 5.0.0 | 
 | インフォミックス | 14.10.FC9W1DE | 
 | SAP ASE | JDBC 製品バージョン 16.3 | 

集計実行は、12 がエンジン ケースを通過し、2 つのテスト フィクスチャが失敗したことで終了しました。Oracle の内部 XML ストレージ列が除外されず、PostgreSQL 整数配列のケースがスカラー境界挿入を誤って試行しました。このフィクスチャは、非表示の列を明示的に除外し、スカラー整数の挿入をスカラー列に制限するようになりました。修正された Oracle および PostgreSQL ケースは両方とも、別のターゲット実行で合格しました。

```powershell
.\gradlew.bat :sqlapp-core-dialect-test:dockerTest --tests '*OracleMetadataReaderTest.verifiesDataTypeServerRoundTrips' --tests '*PostgresMetadataReaderTest.verifiesDataTypeServerRoundTrips' --console=plain
```

上記の合計は、12 合格集計ケースとこれら 2 つの合格再実行を組み合わせたものです。集約の呼び出し自体はグリーン ビルドではありませんでした。 XML 結果ファイルは編集されていません。分離された再実行では、別の結果ディレクトリ (`dockerTest-oracle-postgres`) と一時的な実行時スナップショットが使用され、両方ともこの検証専用に構成されました。 Testcontainers は、所有するデータベース コンテナーを停止しました。既存の外部/運用データベースには接続されませんでした。他のベンダーのバージョン、SQL モード、文字セット、ページ サイズ、およびリストされていないタイプは、これらのサーバー テストの対象外のままです。通常のより広範なメタデータ/一括統合スイートは、この対象を絞ったデータ型チェックの一部として実行されませんでした。

## PostgreSQL由来のDialectフォローアップ（2026-11-02） {#postgresql-derived-dialect-follow-up-2026-11-02}

Aurora PostgreSQL、AlloyDB、YugabyteDB YSQL、CockroachDB、および EDB は、修正された PostgreSQL DOUBLE PRECISION の登録を継承します。なしは、DOUBLE または FLOAT を無効な DOUBLE 宣言にオーバーライドします。 EDB は、`EdbOracleTypes` を通じて Oracle スタイルの入力エイリアスを追加します。上で説明した Oracle データベースの整数登録は継承されません。

専用の `*DataTypeMatrixTest` クラスは、すべての 16 の代表的なリゾルバー選択を実行するようになりました: Aurora 14/15/16/17、AlloyDB 15/16/17、YSQL 11/15、CockroachDB 24.3/25.4、および EDB 14/15/16/17/18。 85 JUnit ケースでは、ネイティブ解像度、正確な SQL およびパブリック CREATE DOUBLE/FLOAT エイリアスと精度境界の TABLE 生成、REAL、NUMERIC、文字/時間型、UUID、BYTEA、およびJSONB (1 次元配列を含む)。ポータブル DOUBLE は、ソース名 DOUBLE および DOUBLE PRECISION のない正しい出力も保持します。

5 つのモジュール スイート全体が 153 テストに合格しましたが、既存のサーバー接続が構成されていなかったため、オプションの外部 YSQL テストが 1 つスキップされました。

```powershell
.\gradlew.bat :sqlapp-core-aurora-postgres:test :sqlapp-core-alloydb:test :sqlapp-core-yugabyte:test :sqlapp-core-cockroach:test :sqlapp-core-edb-oracle:test --continue --max-workers=2 --console=plain
```

新しいサーバー ケースは、アップストリーム コントロールに明示的に指定された、要求されたDialectを使用して実行されます。誤って Aurora や EDB の代わりに通常の PostgreSQL Dialectをテストすることはありません。また、カタログ配列の次元を検証し、作成された列を明示的に要求し、通常のメタデータ読み取りで CockroachDB の暗黙的な非表示 ROWID を保持します。最初の Cockroach テスト フィクスチャでは、そのフィルターなしで 1 つの列が想定されていました。修正されたフィクスチャが再実行されました。このフォローアップでは、運用実装、パブリック API、構成形式、依存関係、またはリゾルバー境界は変更されません。変更はテストとドキュメントです。

```powershell
.\gradlew.bat :sqlapp-core-dialect-test:dockerTest --tests '*verifiesPostgresFamilyDataTypes' --tests '*PostgresMetadataReaderTest.verifiesDataTypeServerRoundTrips' --console=plain
```

このコマンドは、6 つのエンジン ケース (106 列宣言) をすべて失敗したりスキップしたりすることなく合格しました。派生Dialectの 5 つのケースはそれぞれ、18 宣言をチェックします。 PostgreSQL 18.4 コントロールは、16 宣言をチェックし、元の接続解決テスト ヘルパー パスが引き続き機能することを確認します。

 | Dialect | このフォローアップにおけるサーバーの証拠 | 現品残数制限 | 
| --- | --- | --- |
 | Aurora PostgreSQL | Aurora 上流の 17 Dialect PostgreSQL 17.9 | AWS Aurora サービス接続がありません | 
 | AlloyDB | 実際の AlloyDB オムニ 16.8 | マネージド Google Cloud AlloyDB はテストされていません | 
 | YugabyteDB YSQL | 実際の YugabyteDB 2026.1.2、YSQL 15.12 | YSQL 11 はこのフォローアップでユニットをカバーしています | 
 | CockroachDB | 実際の CockroachDB 25.4.0 | 24.3 はこのフォローアップでユニットをカバーしています | 
 | EDB Postgres アドバンスト サーバー | EDB 上流の 17 Dialect PostgreSQL 17.9 | EPAS 製品接続または Oracle 互換性の実行はありません | 

すべてのチェックでは、同時ビルドの干渉を避けるためにランタイム 成果物が一時的にコピーされた所有の使い捨てコンテナーが使用されました。マネージド サービスの資格情報、既存の外部データベース、運用データ、ビルド設定、依存関係は変更されませんでした。他の派生製品バージョンおよびベンダー専用タイプは、ここに記録された実際のエンジンの証拠の範囲外にあります。最初の集中テストでは、テストのみの Aurora 単純名の期待値 (`aurora-postgresql`) も修正されました。

## 文字長の単位 {#character-length-units}

`CHAR` や `VARCHAR` の長さは、製品によって文字数を数えるものとバイト数を数えるものがあります。Oracle の `VARCHAR2(10 CHAR)` は 10 文字を保持しますが、SQL Server の `VARCHAR(10)` は 10 バイトなので、日本語 10 文字は入りません。Schema モデルは単位を列の `characterSemantics`（`Char` または `Byte`）として記録するか、テーブル・スキーマ・カタログから継承します。Db2 は `stringUnits`（`OCTETS`、`CODEUNITS16`、`CODEUNITS32`）を記録します。

`Dialect.getCharacterLengthSupport(DataType)` は、文字数を数える長さを各移行先がどう保つかを示し、`CharacterLengths` が別製品向けに列を出力するときにそれを適用します。

| 対応 | 製品 | `VARCHAR(10 CHAR)` の変換結果 |
| --- | --- | --- |
| `CHARACTERS` | PostgreSQL とその派生製品（AlloyDB、Aurora PostgreSQL、CockroachDB、YugabyteDB、EDB）、MySQL、MariaDB、Aurora MySQL、H2、HSQLDB、Firebird、Spanner、Databricks、DuckDB、SQLite、Access | `VARCHAR(10)`（変更なし） |
| `DECLARED_UNIT` | Oracle、Db2 LUW 10.5 以降 | `VARCHAR2(10 CHAR)`、`VARCHAR(10 CODEUNITS32)` |
| `NATIONAL_TYPES` | SQL Server、SAP ASE、SAP HANA | `NVARCHAR(10)`。`CHAR` は `NCHAR` になり、各国語型の上限を超える長さは SQL Server の `NVARCHAR(MAX)` のような各国語の可変長型になります |
| `BYTES` | Db2 10.5 より前、Db2 for i、Db2 for z/OS、Informix、Vertica、Apache Phoenix、HiRDB、ClickHouse の `FixedString`（`CHAR`） | `VARCHAR(10)`（変更せず報告） |
| `UNKNOWN` | Dr.Sum や TimesTen などその他の Dialect | `VARCHAR(10)`（変更せず報告） |

規則は次のとおりです。

- 長さが文字数を数える列だけを変更します。バイト数の長さは保持します。同じ文字数なら必ず収まるためです。
- 単位は、列、そのテーブル・スキーマ・カタログ、Db2 の `stringUnits`、最後に移行元 Dialect の既定（`Dialect.getDefaultCharacterSemantics`）の順に決まります。このため PostgreSQL の `varchar(10)` は Oracle では `VARCHAR2(10 CHAR)`、SQL Server では `NVARCHAR(10)` になります。単位が分からない列は変更しません。
- 同じ製品の移行元は変更しません。
- SQL ビルダーは出力する列にこの規則を適用するため、Oracle の Schema XML から SQL Server 向けに生成した SQL はすでに `NVARCHAR` を使います。ファイルから読んだ Schema の移行元製品は、その Dialect から判断します。
- RDB 転送は計画した移行先テーブルを変換し、各国語型への変換とバイト単位の移行先を `[SCHEMA_CHARACTER_LENGTH]` として報告します。明示的な列移行（`ColumnMigration.convert`）は同じ内容を `CHARACTER_LENGTH_NATIONAL_TYPE` と `CHARACTER_LENGTH_BYTES` の警告として報告します。
- バイト単位の移行先では長さを保持します。UTF-8 は 1 文字に最大 4 バイト必要なため、コピーの前に長さを広げるか別の型を選んでください。移行先データベースの文字セットが分からないため、長さは自動では広げません。

Db2 の `CODEUNITS32` には Unicode データベースが必要です。SQL Server の各国語型は、ほとんどの文字で 1 文字 2 バイトを使います。

## ベンダーのリファレンス {#vendor-references}

- [MySQL 数値型](https://dev.mysql.com/doc/refman/8.4/en/numeric-types.html)
- [Oracle データ型](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/Data-Types.html)
- [SQL Server データ型](https://learn.microsoft.com/en-us/sql/t-sql/data-types/data-types-transact-sql)
- [SAP HANA データ型](https://help.sap.com/docs/hana-cloud-database/sap-hana-cloud-sap-hana-database-sql-reference-guide/data-types)
- [Db2 XML](https://www.ibm.com/docs/en/db2/11.5.x?topic=overview-xml-data-type)
- [H2 データ型](https://h2database.com/html/datatypes.html)
- [HSQLDB データ型](https://hsqldb.org/doc/2.0/guide/sqlgeneral-chapt.html)
- [SQL Server の nchar と nvarchar](https://learn.microsoft.com/en-us/sql/t-sql/data-types/nchar-and-nvarchar-transact-sql)
