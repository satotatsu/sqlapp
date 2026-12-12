# Dialect強化継続 {#dialect-enhancement-continuation}

[ドキュメント一覧](../README.md) · [セクション一覧](README.md)

このメモには、完了した H2、SAP HANA、Cloud Spanner、および Vertica の拡張作業と、残りの環境依存の境界が記録されます。 `docs/development/roadmap.md` の `Less-covered database dialects` セクションと合わせてお読みください。

## 就業規則 {#working-rules}

- 意味を失わずにデータベースの概念を表す場合は、既存の共有 Schema プロパティを優先します。
- オブジェクトの ID や関係に影響を与えない場合は、ベンダー専用 SQL スイッチをDialect `specifics` のままにしておきます。
- 共有 Schema オブジェクトは、他のデータベース内の同等の概念を比較した後にのみ追加してください。
- サポートされていない汎用オプションを黙って無視します。選択したDialectに特有の矛盾するオプションまたは無効なオプションのみを拒否します。
- 機能に実際のサーバーのバージョンの境界がある場合は、バージョン固有の Dialect を追加します。
- 無関係な作業ツリーの変更を保持します。特に、このタスクの一部として `gradle.properties`、`sqlapp-core/memo.txt`、または `sqlapp-core/.../migration/JobTable.java` を変更しないでください。

## 完了した範囲 {#completed-scope}

### H2 {#h2}

- H2 2.x Dialect 分割型および最新のスカラー型。
- JSON、ENUM、existence 句、および最新の現在値関数。
- 共有 `Domain` モデルを使用するドメイン CREATE/DROP DDL。
- H2 2.x メタデータ ラウンドトリップ カバレッジは、ドメイン、定数、シーケンス、テーブル、列、ビュー、インデックス、UniqueConstraint、CheckConstraint、ForeignKey、関数/引数、トリガー、およびリンク テーブル オブジェクトを対象とします。
- バージョン固有の H2 2.x メタデータ SQL (ドメイン、列、テーブル、設定、定数、シーケンス、インデックス、UniqueConstraint、CheckConstraint、ForeignKey、関数/引数、トリガー、および TableLink リーダー)。
- H2 1.x メタデータ SQL は、2.x より前のサーバーに対して選択されたままになります。

### SAP HANA {#sap-hana}

2026-10-22 メタデータ、列 DDL、ID、識別子、インデックス、シノニムの拡張機能とその検証制限については、「[SAP HANADialect](saphana-dialect.md)」を参照してください。

- BOOLEAN、JSON、REAL_VECTORタイプ。
- HANA クラウドバージョンの分割。
- ベクトル関数と HNSW ベクトルインデックス DDL。
- プラットフォームの全文インデックスとクラウドのあいまい検索インデックス。
- HANA インデックス タイプ、距離タイプ、ビルド/検索構成のリカバリを備えたクラウド `VECTOR_INDEXES` メタデータリーダー。
- `INDEXES` からの一意の圧縮されたインデックス タイプのリカバリを修正しました。

### Cloud Spanner {#cloud-spanner}

- 一意のインデックスとしての主キー サフィックス DDL および UNIQUE 制約。
- NULL_FILTERED、STORING、検索、およびベクトル インデックス。
- タイムスタンプ、生成された列、および ON UPDATE 式をコミットします。
- 列とビット反転された正のシーケンスを識別します。
- シーケンス CREATE/読み取り/次の値のサポート。
- INVOKER/DEFINER セキュリティ動作を使用して CREATE/read/drop を表示します。
- テーブル、列、およびインデックスのストレージ/局所性オプション。
- 検索/ベクトルインデックスタイプとインデックスオプションのリーダーリカバリ。
- コミット タイムスタンプ、ベクトルの長さ、ID、生成された列、テーブル/列の局所性、列指向ポリシー、およびフルテキスト ディクショナリ オプションのリーダー リカバリ。
- 無効なインデックス メタデータ SQL および列フィルター/親 ID の処理を修正しました。
- サポートされていない汎用オプションは無視されます。

### Vertica {#vertica}

- 最新の UUID タイプとバージョンが分割されました。
- テーブル/ビューの存在句と `CREATE OR REPLACE VIEW`。
- シーケンス CREATE/ALTER/DROP および複数値 NEXTVAL の生成。
- Vertica IDENTITY 構文 (開始、増分、キャッシュを含む)。
- `V_CATALOG.SEQUENCES` からの IDENTITY メタデータの回復。
- 列のメタデータ結合と列名フィルターを修正しました。
- 現在の `V_CATALOG` テーブル、ビュー、ViewColumn、UniqueConstraint、および ForeignKey クエリとオブジェクト リカバリを修正しました。
- テーブル/ビューのコメント、ID、タイムスタンプ、一時/継承プロパティ、および制約コメント/有効状態は、公開された場所に保持されます。

### 共有バグ修正 {#shared-bug-fix}

`AbstractColumn.setIdentityCacheSize(int)` が ID 開始値を誤って書き込みました。 `TableTest` で回帰テストを行い、キャッシュ サイズを書き込むようになりました。

## データベースの検証が完了しました {#database-verification-completed}

### SAP HANA プラットフォーム {#sap-hana-platform}

SAP HANA Express 2.0 統合テストは、プラットフォーム メタデータリーダー、シーケンス ベースの生成キーの伝播、プリペアド ステートメントの再利用、セット ベースの移行、リース、修復、チェックポイント、および LOB パスを実行します。明示的に関連付けられたシーケンスのないネイティブ IDENTITY は、JDBC ドライバーがバッチの順序付きキー セットを返すことができないため、意図的な実行前エラーのままになります。

### Cloud Spannerエミュレータ {#cloud-spanner-emulator}

エミュレータ統合テストでは、生成された ID の調整、プリペアド ステートメントの再利用、メタデータの読み込み、チェックポイントの読み取り専用動作、およびリースの処理を実行します。エミュレータでは利用できないサービス機能を必要とする検索/ベクトル インデックスと局所性/ストレージ メタデータには、依然として Cloud Spanner サービス環境が必要です。共有設計が合意されるまでは、インターリーブのモデル化、ストリームの変更、プロパティ グラフの変更を行わないでください。

### Vertica {#vertica-1}

Vertica CE 25.1 統合テストでは、修正されたメタデータリーダー、シーケンス ベースの生成キーの伝播、JDBC 生成キー機能プローブ、COPY、MERGE を使用した COPY ステージング、リース、修復、およびチェックポイント パスを実行します。プロジェクション、セグメンテーション、KSAFE、フレックス テーブル、および外部テーブルの作業は、共有 Schema 設計が必要なため、延期されたままです。

## 残りの環境依存検証 {#remaining-environment-dependent-verification}

- HANA クラウド専用 `VECTOR_INDEXES` とあいまい検索メタデータを HANA クラウド テナントに対して検証します。 HANA Express はプラットフォーム パスをカバーしますが、クラウドのみのカタログ ビューはカバーしません。
- Cloud Spanner サービス専用の検索/ベクトル インデックス、ローカリティ/ストレージ、シーケンス、生成列、コミット タイムスタンプ、およびビュー セキュリティのラウンド トリップを確認します。
- 実際の Phoenix クラスターに対して Phoenix 5.3.1 複数行 UPSERT およびシーケンス ブロック パスを実行します。 Apache プロジェクトは公式のすぐに実行できる Docker イメージを公開していないため、現在の対象範囲はモジュール レベルの SQL 生成、バージョン解決、およびシーケンス ブロック拡張です。
- JDBC ドライバーがアップグレードされたときに、サポートされているデータベース統合スイートを再実行します。生成されたキーの制限はドライバーの機能であり、サーバーの SQL サポートとは関係なく変更される可能性があります。

## 検証コマンド {#verification-commands}

編集中に焦点を絞ったテストを実行してから、モジュール スイートを実行します。

```bat
.\gradlew.bat :sqlapp-core:test --tests com.sqlapp.data.schemas.TableTest
.\gradlew.bat :sqlapp-core-h2:test
.\gradlew.bat :sqlapp-core-saphana:test
.\gradlew.bat :sqlapp-core-spanner:test
.\gradlew.bat :sqlapp-core-virtica:test
.\gradlew.bat :sqlapp-core-phoenix:test
```

メモリの使用を制限するために、`sqlapp-core-dialect-test` から使い捨ての実エンジン統合スイートを一度に 1 つのデータベース パッケージで実行します。

```bat
.\gradlew.bat :sqlapp-core-dialect-test:dockerTest --tests "com.sqlapp.data.db.dialect.test.db2.*"
.\gradlew.bat :sqlapp-core-dialect-test:dockerTest --tests "com.sqlapp.data.db.dialect.test.oracle.*"
.\gradlew.bat :sqlapp-core-dialect-test:dockerTest --tests "com.sqlapp.data.db.dialect.test.saphana.*"
.\gradlew.bat :sqlapp-core-dialect-test:dockerTest --tests "com.sqlapp.data.db.dialect.test.virtica.*"
.\gradlew.bat :sqlapp-core-dialect-test:dockerTest --tests "com.sqlapp.data.db.dialect.test.sybase.*"
.\gradlew.bat :sqlapp-core-dialect-test:dockerTest --tests "com.sqlapp.data.db.dialect.test.informix.*"
.\gradlew.bat :sqlapp-core-dialect-test:dockerTest --tests "com.sqlapp.data.db.dialect.test.spanner.*"
```

Oracle 26ai は、`23.26.x` 製品バージョンを使用します。固定された 26ai イメージと明示的なリゾルバー期待値を使用して、同じ Oracle スイートを実行します。

```bat
.\gradlew.bat -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai :sqlapp-core-dialect-test:dockerTest --tests "com.sqlapp.data.db.dialect.test.oracle.*"
```

Codex が Gradle を実行する場合は、リポジトリ ローカルの `.gradle-user-home` キャッシュを使用します。対話型ユーザーは、通常の Gradle キャッシュを使用してコマンドを実行できます。

## 既知の制限事項 {#known-limitations}

### 生成されたキーの伝播 {#generated-key-propagation}

`JdbcTreeDataSession` は、セットベースの INSERT/UPSERT の実行と PreparedStatement の再利用を優先します。 JDBC ドライバーが生成されたすべてのキーを入力順序で返すことができない場合、行ごとに 1 つのステートメントには戻りません。

- SAP HANA ネイティブ IDENTITY は、Schema `Column` が事前割り当て可能な明示的なシーケンスにも関連付けられている場合にのみ使用できます。現在の JDBC パスは、バッチ内の関連付けられていないネイティブ IDENTITY によって生成されたすべての値を安全に回復して整列させることができず、HANA はその列の明確なバッキング シーケンスを公開しません。このような挿入は、明示的なシーケンスを関連付ける命令を実行する前に失敗します。サポートされている HANA JDBC API または SQL 結果セット フォームが、生成されたすべての値を入力順に返すことができる場合は、これを再検討することができます。
- 生成されたキーの伝播を必要とする Sybase ASE IDENTITY 挿入は拒否されます。テストされた jTDS パスでは、`RETURN_GENERATED_KEYS` と `executeBatch` を組み合わせることができませんが、サポートされている ASE バージョンには、適切な複数行 VALUES/RETURNING 結果セットも、事前割り当て用の名前付きシーケンスもありません。明示的なキー値は引き続きサポートされます。サポートされているドライバーが順序付けされたバッチ生成キーを提供する場合、または ASE が使用可能なセットベースのリターン パスを取得する場合は、これを再確認してください。
- 生成されたキーの伝播を必要とする Vertica IDENTITY 挿入は拒否されます。現在の公式 Vertica JDBC ドライバーは、`prepareStatement(..., RETURN_GENERATED_KEYS)` に対して `SQLFeatureNotSupportedException` をスローし、IDENTITY 値を明示的に指定することはできません。明示的な名前付きシーケンスに関連付けられた非 ID キー列を使用します。 sqlapp は 1 回の操作で事前割り当てを行い、複数行の INSERT を実行します。 JDBC ドライバーが順序付けされた複数行生成キーのサポートを追加する場合は、ネイティブ IDENTITY を再確認してください。
- Apache Phoenix には、一般的な IDENTITY に相当するものはありません。明示的な Phoenix シーケンスに関連付けられたキー列を使用します。 sqlapp は、`NEXT n VALUES FOR` でブロックを予約し、フェニックス 5.3.1 以降で複数行 UPSERT を使用します。 Apache プロジェクトは公式のすぐに実行できる Docker イメージを公開していないため、ここでは Phoenix 5.3.1 は実際のサーバーに対して実行されませんでした。モジュール カバレッジがあるのは、SQL 生成、バージョン解決、およびシーケンス ブロック拡張のみです。
- HiRDB と Symfoware は、意図的にこの生成キー パスの外側にあります。
- MDB/Access は、削除された JDBC-ODBC ブリッジの代わりに UCanAccess 5.1.6 を使用するようになりました。 UCanAccess メタデータは、Access のスキーマレス カタログと、テーブルごとにインデックスとキーのメタデータを読み取るというカタログの要件に適合しています。 AutoNumber キーの取得は、新しく作成された Access 2010 データベースに対してカバーされます。提供されている `AccessSample.accdb` はメタデータの読み取りテストが行われていますが、日本語のインデックス照合順序は現在の Jackcess バージョンでは読み取り専用です。

- H2 2.x は、`INFORMATION_SCHEMA.TABLES` を通じてリンク テーブル ID を公開しますが、その接続定義は公開しません。リーダーは TableLink オブジェクトを回復します。ドライバー、URL、資格情報、およびリモート テーブル名は使用できないままです。
- SAP HANA 2.0、Cloud Spanner エミュレータ、および Vertica CE 25.1 メタデータ クエリは、モジュール カバレッジに加えて、データベース エンジンに対して実行されました。
- SAP HANA 2.0、DB2 12.1.5、Oracle データベースFree 23ai、Vertica CE 25.1、SAP ASE 16、および Informix 14.10 のセットベースの SCD2 プロバイダー実エンジン統合をカバーしています。 `SetBasedMigrationSnapshotResolver.find` は、サポートされていないDialectとバージョンの組み合わせに対して空の結果を返すため、呼び出し元は準備済みステートメントのストリーミング フォールバックを保持できます。プロバイダー マトリックスと一時テーブルの制限については、`docs/data/bulk-insert.md` を参照してください。
- Vertica は、値が生成された後は元の IDENTITY 開始値を公開しません。現在の分散値のみが利用可能です。
- 新しい共有オブジェクトを必要とする機能は `docs/development/roadmap.md` にリストされており、DDL を出力するためだけに無関係な文字列として表すべきではありません。

MDB/Access は UCanAccess 5.3.0 に更新しました（Jackcess と HSQLDB は変更なし）。作成失敗、または 5.3.0 以降の読み取り不能データにより SQL ミラーから除外されたテーブルも、省略せず `access.unresolved` を付けて JDBC メタデータに追加します。壊れたリンクテーブルでもメタデータ読み取り全体を中止しません。`sqlapp-core-mdb/README.md` の「UCanAccess 5.3.0」を参照してください。

MDB/Access は UCanAccess 5.4.0 に移行しました（Jackcess と HSQLDB は変更なし）。MDB Dialect はダミー表を持たないため FROM なしの SELECT を生成しますが、これが動作するようになりました。JDBC メタデータはカタログを null、製品バージョンを Access のファイル形式として返します。`sqlapp-core-mdb/README.md` の「UCanAccess 5.4.0」を参照してください。
