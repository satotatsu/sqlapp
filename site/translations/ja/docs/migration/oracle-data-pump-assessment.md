# Oracle データポンプと文字セットの評価 {#oracle-data-pump-and-character-set-assessment}

[移行ワークフロー](README.md) · [Oracle 評価タスク](../gradle-plugin/oracle-migration-assessment.md)

## ソースが不明な AL32UTF8 への Data Pump の移行 {#data-pump-migration-to-al32utf8-with-an-unknown-source}

計画的なデータ・ポンプ移行の場合は、メソッドと既知のターゲットのみを構成します。

```groovy
tasks.named('assessMigration') {
    migrationMethod = MigrationAssessment.Method.LOGICAL_MIGRATION
    targetCharacterSet = 'AL32UTF8'
}
```

完全な 2 フェーズ構成では、実行が承認されるまで完全なデータ スキャンを無効にしておくことができます。ビルド用に承認された Oracle JDBC ドライバーのバージョンを指定します。

```groovy
import com.sqlapp.data.schemas.migration.assessment.MigrationAssessment

dependencies {
    runtimeOnly 'com.sqlapp:sqlapp-core-oracle:<sqlapp-version>'
    runtimeOnly 'com.oracle.database.jdbc:ojdbc11:<approved-driver-version>'
}

tasks.named('assessMigration') {
    schemaFile = layout.projectDirectory.file('schemas/oracle10g-source.xml')
    outputFile = layout.buildDirectory.file('reports/migration/oracle-al32utf8.json')
    targetVersion = '26ai'
    migrationMethod = MigrationAssessment.Method.LOGICAL_MIGRATION
    targetCharacterSet = 'AL32UTF8'

    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_JDBC_USER')
        password = providers.environmentVariable('SQLAPP_JDBC_PASSWORD')
    }

    scanCharacterData = providers.gradleProperty('scanCharacterData')
        .map { it.toBoolean() }.orElse(false)
    scanQueryTimeoutSeconds = providers.gradleProperty('scanQueryTimeoutSeconds')
        .map { it.toInteger() }.orElse(300)
}
```

メタデータのみのオンライン評価では、最初に `gradlew.bat assessMigration` を実行します。ソースのロードと診断ウィンドウを承認した後、次の方法でスキャン証拠の集合体を収集します。

```text
gradlew.bat assessMigration -PscanCharacterData=true -PscanQueryTimeoutSeconds=600
```

資格情報は、Gradle ファイルやコマンドライン プロパティではなく、環境変数または既存のシークレット プロバイダーに保持します。

### オンラインメタデータ収集 {#online-metadata-collection}

ソース Oracle データベースから欠落しているファクトを読み取るには、通常の `dataSource` 構成を追加します。その存在により、オンライン評価が可能になります。これを省略すると、タスクは完全にオフラインのままになります。接続はクエリの前に読み取り専用としてマークされます。

```groovy
tasks.named('assessMigration') {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_JDBC_USER')
        password = providers.environmentVariable('SQLAPP_JDBC_PASSWORD')
    }
}
```

オンライン評価では、`NLS_DATABASE_PARAMETERS` から `NLS_CHARACTERSET`、`NLS_NCHAR_CHARACTERSET`、`NLS_LENGTH_SEMANTICS` を読み取り、さらに、レビュー済みの Schema XML に存在する所有者の `ALL_TAB_COLUMNS` を読み取ります。レポートには、データベースから得られた証拠が Schema 証拠とは別に、JDBC データベースの製品名とバージョンとともに記録されます。このレポートには、オンライン評価とデータ スキャンが有効になっているかどうか、およびスキャン時のステートメントごとのクエリ タイムアウトも記録されます。資格情報、接続文字列、および行の値がレポートに書き込まれることはありません。接続されている JDBC 製品は Oracle である必要があり、すべての Schema には所有者名が必要です。必要な `SELECT` 権限に制限されたソース アカウントを使用します。JDBC 読み取り専用モードはドライバーのヒントであり、データベース承認境界ではありません。

オンライン証拠には `SYS_CONTEXT('USERENV','DB_NAME')` が `oracle.source.database-identity` として含まれているため、承認された Data Pump エクスポート ソースと比較できます。値を読み取れない場合、レポートは ID チェックを黙って省略するのではなく、`oracle.source.database-identity-unavailable` を保持します。 JDBC データベースのメジャー バージョン、および Schema でキャプチャされたときのマイナー バージョンは、ソース スナップショットと比較されます。違いにより `oracle.source.version-mismatch` が生成されます。これは通常、古い Schema スナップショットまたは間違ったソース DataSource を示します。

レポートには、`DatabaseMetaData.getDriverName()` および `getDriverVersion()` が `oracle.source.jdbc-driver` として記録されます。接続だけではベンダー認定のドライバー/JDK/データベースの組み合わせを証明できないため、Oracle 10g 接続では `oracle.source.jdbc-driver-compatibility` も生成されます。リポジトリの Docker テストでは `ojdbc11:23.26.2.0.0` を使用します。 Oracle には、10g ではなく、サポートされている 19c、21c および 23/26ai データベース用の現在の 23/26ai JDBC ドライバーが文書化されています。レガシー環境用に承認された正確なドライバーを使用し、正常な接続リハーサルを維持してください。 [Oracle JDBC のダウンロードとサポートされているデータベースのバージョン](https://www.oracle.com/database/technologies/appdev/jdbc-downloads.html)を参照してください。

`NLS_LENGTH_SEMANTICS` はデータベースのデフォルトとして記録されますが、既存の列のセマンティクスを推測するために使用されることはありません。既存の列は `ALL_TAB_COLUMNS.CHAR_USED` から評価されます。レビュー対象の DDL には、BYTE または CHAR を明示的に記載する必要があります。

### インデックスとカラムのカバレッジ {#index-and-column-coverage}

オンライン査定でも`ALL_IND_COLUMNS`となります。インデックスで使用される BYTE セマンティクス `CHAR` または `VARCHAR2` 列は、`oracle.charset.indexed-byte-column` を生成します。これは、ターゲット列定義自体が有効な場合でも、AL32UTF8 拡張がインデックス キーの制限を超える可能性があるためです。インデックス メタデータを読み取れない場合、レポートはインデックス カバレッジを主張するのではなく、`oracle.charset.index-metadata-unavailable` を出力します。評価には `ALL_INDEXES.INDEX_TYPE` も表示されます。 `ALL_IND_COLUMNS` によって公開される内部列は式導出キーを 1 つのソース列に安全に帰属させることができないため、`FUNCTION-BASED%` インデックスを持つ選択されたテーブルは `oracle.charset.function-based-index` を生成します。 `ALL_IND_EXPRESSIONS` を通じてその式を確認し、ターゲット インデックスの作成をリハーサルします。このインベントリの読み取りに失敗すると、`oracle.charset.function-index-metadata-unavailable` が生成されます。これらのビューと関数ベースのインデックスのメタデータは、[Oracle データベース 10g リリース 2 ALL_INDEXES](https://docs.oracle.com/cd/B19306_01/server.102/b14237/statviews_1069.htm) および [10g インデックス管理ビュー](https://docs.oracle.com/cd/B19306_01/server.102/b14231/indexes.htm#i1006714) について文書化されているため、このインベントリ クエリには 10g 以降のディクショナリ列は必要ありません。

各所有者は、選択されたテーブル、一致したテーブル、欠落しているテーブル、モデル化された列とデータベース文字列、欠落または曖昧な列、スキャン候補、成功したスキャン、および失敗したスキャンの数を含む `oracle.charset.online-coverage` 結果も受け取ります。選択したテーブルが `ALL_TABLES` に表示されない場合は、`oracle.charset.source-table-missing` 警告が生成されます。識別子の正確なスペルが推奨されます。それ以外の場合は、引用符で囲まれていない通常の Oracle 名に対して、大文字と小文字を区別しない一意の一致が受け入れられます。大文字と小文字を区別して複数の一致を行うと、`oracle.charset.source-table-ambiguous` が生成され、スキャンされません。これらの結果を使用して、レポートが意図した Schema XML 範囲をカバーしていることを確認します。コマンドが成功しただけでは、すべてのデータ列がスキャンされたことを意味しません。

接続された文字列メタデータにないモデル化された文字列は、`oracle.charset.source-column-missing` を生成します。これは、ライブ タイプが文字タイプではなくなった列もキャッチします。大文字と小文字を区別しない一意でない一致では、`oracle.charset.source-column-ambiguous` が生成されます。モデル化された BYTE/CHAR セマンティクスがライブ `CHAR_USED` と一致しない場合、レポートには `oracle.charset.source-semantics-mismatch` が追加され、オンライン カバレッジの不一致数が含まれます。モデル化された `length`/`octetLength` とライブ `CHAR_LENGTH`/`DATA_LENGTH` の違いにより、`oracle.charset.source-length-mismatch` が生成されます。欠落しているモデル値は、不一致ではなく不明として扱われます。データベース文字タイプと各国語文字タイプ、または境界付きタイプと LOB/LONG タイプの間の違いにより、適用される文字セットまたは移行処理が変わるため、`oracle.charset.source-character-type-mismatch` が生成されます。

Schema XML またはキャプチャされた Catalog 設定で、接続されたデータベースの `NLS_CHARACTERSET` とは異なるソース文字セットが指定されている場合、レポートには `oracle.charset.source-mismatch` 警告が追加されます。ソース ID が確認されるまで、これを古いスナップショットまたは間違った DataSource として扱ってください。

### オプションの文字データスキャン {#optional-character-data-scans}

`scanCharacterData` のデフォルトは `false` です。承認された診断ウィンドウの場合のみ、`true` に設定します。 Oracle `CONVERT` および `LENGTHB` を使用して、BYTE セマンティクス `CHAR`/`VARCHAR2` 列ごとに 1 つの集約フルテーブル クエリを実行し、変換された最大バイト長とオーバーフロー行数のみを記録します。引用符で囲まれた識別子は保持されます。失敗した列スキャンは、Oracle エラー コードと SQLState を含む警告として保持されます。スキャンが成功したとは決して報告されません。このスキャンはコストがかかる可能性があり、無効バイト チェックを Oracle DMU に置き換えません。各集計ステートメントは `scanQueryTimeoutSeconds` (既定では 300 秒) を使用します。タイムアウトは `oracle.charset.data-scan-timeout` として個別に記録されます。ソース負荷と診断ウィンドウを確認した後でのみ、この値を増やしてください。他の SQL 障害は `oracle.charset.data-scan-failed` のままです。

### メタデータの調査結果と制限 {#metadata-findings-and-limits}

ソース文字セットと長さのセマンティクスは、推測的に提供されるものではありません。 `JA16SJIS`容疑者は事実として記録されていない。ソース文字セットは、継承を含む Schema モデル、またはキャプチャされた Catalog `NLS_CHARACTERSET` 設定から読み取られます。矛盾する宣言は明らかに失敗します。

 | メタデータの証拠 | 見つける | 
|---|---|
 | ソース文字セットがありません | `oracle.charset.source-unknown`: 捕まえてください。エンコーディングは推測されません | 
 | CHAR/VARCHAR2 セマンティクスがありません | `oracle.charset.semantics-unknown`: `CHAR_USED` を検査します。文字長とバイト長が等しいとセマンティクスが確立されない | 
 | BYTE セマンティクスとソースが AL32UTF8 ではないか、不明です | `oracle.charset.byte-expansion`: バイト宣言が変更されていない場合、オーバーフローの可能性があります。測定されたオーバーフローは主張されていません | 
 | CHAR セマンティクス | `oracle.charset.char-byte-limit`: ターゲット タイプのバイト制限と `MAX_STRING_SIZE` を確認します。 CHARは安全性の証明ではありません | 
 | ソースがすでに AL32UTF8 である BYTE セマンティクス | `oracle.charset.same-encoding`: 有効なデータにはエンコード拡張は期待されませんが、ターゲット DDL と値はまだ検証が必要です | 
 | NCHAR/NVARCHAR2/NCLOB | `oracle.charset.national-character-set`: `NLS_NCHAR_CHARACTERSET` を個別に評価する | 
 | CLOB/LONG およびその他の文字タイプ | `oracle.charset.large-character-data`: 変換と LOB の処理を個別に確認します。 | 

列の検出結果では、カタログ、スキーマ、テーブル、列が個別の ID フィールドとして保持されます。モデルのセマンティクスは親メタデータから継承される場合があります。修正する前に、実際の列 `CHAR_USED` と照合して DDL をインポートしてください。継承された NLS デフォルトは、既存の列がどのように作成されたかを証明するものではありません。 Oracle `UTF8` は、`AL32UTF8` のエイリアスとして扱われません。

これらはメタデータのチェックです。行や元のバイトのスキャン、置換文字の検出、固定拡張乗数の計算、オーバーフロー数や必要な幅の報告は行いません。ソース `octetLength` は宛先制限であるとは想定されません。インデックス キーの長さ、バイト指向の SQL/PLSQL、クライアント バッファー、および無効なソース バイトは、明示的な検証項目のままです。 DDL または Schema データは変換されません。

### ソースクエリと権限 {#source-queries-and-privileges}

`dataSource` が構成されている場合、評価は次の読み取り専用メタデータ クエリを実行します。 `:owner` は、正確な Oracle スキーマ名です。

```sql
SELECT parameter, value
FROM nls_database_parameters
WHERE parameter IN ('NLS_CHARACTERSET', 'NLS_NCHAR_CHARACTERSET',
                    'NLS_LENGTH_SEMANTICS');

SELECT SYS_CONTEXT('USERENV', 'DB_NAME')
FROM dual;

SELECT table_name
FROM all_tables
WHERE owner = :owner;

SELECT table_name, column_name, index_name
FROM all_ind_columns
WHERE table_owner = :owner
ORDER BY table_name, column_name, index_name;

SELECT table_name, index_name
FROM all_indexes
WHERE table_owner = :owner
  AND index_type LIKE 'FUNCTION-BASED%'
ORDER BY table_name, index_name;

SELECT table_name, column_name, data_type, char_used, char_length, data_length
FROM all_tab_columns
WHERE owner = :owner
  AND data_type IN ('CHAR', 'VARCHAR2', 'NCHAR', 'NVARCHAR2', 'CLOB', 'NCLOB', 'LONG')
ORDER BY table_name, column_id;
```

`scanCharacterData=true` では、選択された各 BYTE セマンティクス境界文字列がさらに次のような形状の集計を実行します。識別子は解決されたカタログ メタデータから引用され、ソース文字セットは `NLS_DATABASE_PARAMETERS` から取得されます。

```sql
SELECT MAX(LENGTHB(CONVERT("COLUMN", 'AL32UTF8', 'SOURCE_CHARSET'))),
       SUM(CASE
             WHEN LENGTHB(CONVERT("COLUMN", 'AL32UTF8', 'SOURCE_CHARSET'))
                    > :source_data_length
             THEN 1 ELSE 0
           END)
FROM "OWNER"."TABLE";
```

データベース アカウントは、接続してこれらの `SELECT` ステートメントを実行し、`ALL_TABLES`、`ALL_TAB_COLUMNS`、`ALL_IND_COLUMNS`、および `ALL_INDEXES` を通じてレビュー済みの所有者の行を表示できる必要があります。カタログの可視性の欠落は、範囲の欠落またはインデックスの証拠の欠落として報告されます。承認されたソーススキーマに必要なアクセスのみを許可します。タスクは DDL または DML を発行しません。

別の評価アカウントの場合は、スコープ内のテーブルのみに対して `CREATE SESSION` およびオブジェクト レベルの `SELECT` 許可から開始します。 Oracle は、`ALL_*` ビューを通じてアクセス可能なオブジェクトのメタデータを公開するため、評価 SQL では広範な辞書ロールは必要ありません。 Docker 統合テストでは、Oracle Free 23 でこの配置を検証します。許可、シノニム、およびローカル セキュリティ ポリシーが異なる可能性があるため、Oracle 10g ソースで同じ可視性を確認します。

```sql
GRANT CREATE SESSION TO migration_assessor;
GRANT SELECT ON app_owner.example_table TO migration_assessor;
```

アカウントをプロビジョニングした直後に、メタデータのみの評価を実行します。 `CREATE SESSION` を持つがオブジェクト許可がないアカウントでも接続してレポートを作成できますが、レポートには `oracle.charset.source-table-missing` と `matched tables=0; missing tables=1` などのカバレッジが含まれます。どちらの結果も不完全な評価として扱い、データ スキャンを有効にする前にオブジェクト許可を修正してください。

### 長さのセマンティクスとレポートの互換性 {#length-semantics-and-report-compatibility}

`CHAR_USED` は、該当する場合、B (BYTE) または C (CHAR) を識別します。ターゲット `NLS_LENGTH_SEMANTICS` を変更するだけでは、BYTE 修飾された DDL は明示的にオーバーライドされません。 [Oracle 長さのセマンティクス](https://docs.oracle.com/en/database/oracle/oracle-database/26/refrn/NLS_LENGTH_SEMANTICS.html) および [Unicode の移行に関する考慮事項](https://docs.oracle.com/en/database/oracle/dmu/23.1/dumag/ch1_overview.html) を参照してください。

集約 AL32UTF8 スキャンは、ライブ `CHAR_USED` 値が `B` である、制限された `CHAR` 列と `VARCHAR2` 列に制限されます。 `CHAR_USED=C` 列はメタデータ検出結果に残りますが、変更されていない BYTE 宣言としてソース `DATA_LENGTH` と比較されません。 `NCHAR`、`NVARCHAR2`、`NCLOB`、LOB、および LONG 列には、個別に報告される各国文字セットまたは型固有のレビューが必要です。 Oracle Docker テストは、BYTE `VARCHAR2`、CHAR `VARCHAR2`、および `NVARCHAR2` を一緒に実行し、BYTE 列のみがスキャン候補になることを検証します。

レポート形式バージョン 1 は、`targetCharacterSet`、データベース製品 ID、オンライン/スキャン フラグ、スキャン タイムアウト、および構造化テーブル ID の追加フィールドを使用します。既存の Java コンストラクターとプロバイダー エントリ ポイントは引き続き使用できます。文字セット オプションを省略すると、以前のオフライン チェックが保持されます。文字セット評価を実装していないプロバイダーは、明示的なオプションを黙って無視するのではなく、拒否します。既存の Schema XML は変更されません。
