# Oracle 評価検証 {#oracle-assessment-verification}

[開発指標](README.md) · [Oracleの評価](../gradle-plugin/oracle-migration-assessment.md)

## Oracle 10g ソース検証ランブック {#oracle-10g-source-validation-runbook}

承認されたソース スキーマに必要なカタログおよびテーブル `SELECT` アクセスのみを持つ専用アカウントを使用します。実行する前に、予想される DB 名、Oracle バージョン、エクスポート所有者リスト、メンテナンス期間、およびレポートの宛先を変更レコードに記録します。 Schema XML が同じデータベースから生成され、レビュー後に編集されていないことを確認します。

最初にメタデータのみのオンライン評価を実行します。

```text
gradlew.bat assessMigration
```

レポートが次のチェックをすべて満たすまでは、データ スキャンに進まないでください。

1. `oracle.source.database-identity` は、承認されたデータ ポンプ ソースの名前を指定します。
2. `oracle.source.jdbc-driver` は、承認され接続テストされたドライバーを記録します。 `oracle.source.jdbc-driver-compatibility` 警告はすべて解決されます。
3. `oracle.source.version-mismatch` または `oracle.charset.source-mismatch` は存在しません。
4. 意図したすべてのテーブルが一致します。欠落しているテーブルまたはあいまいなテーブルの数はゼロです。
5. モデル化された文字列には、原因不明の欠落、あいまいさ、タイプ、セマンティクス、または長さの不一致はありません。
6. `NLS_CHARACTERSET`、`NLS_NCHAR_CHARACTERSET`、および `NLS_LENGTH_SEMANTICS` が変更証拠にコピーされました。
7. `oracle.charset.indexed-byte-column` の検出結果には、ターゲット インデックス キーの検証のために所有者が指定されています。
8. カタログ表示に関する警告は未解決のままです。

バージョンと文字セットの比較は独立した保護手段です。たとえば、Oracle 10.2 および `JA16SJIS` を記録する Schema XML を Oracle 23 `AL32UTF8` DataSource に対して使用すると、`oracle.source.version-mismatch` と `oracle.charset.source-mismatch` の両方が生成されます。どちらの結果も、スナップショットまたは DataSource が間違った Data Pump ソースを表している可能性があるという証拠として扱います。一致する所有者名のみに基づいて続行しないでください。

データベース所有者が予想されるテーブル全体の読み取り負荷を承認した後、合意されたウィンドウで集約文字スキャンを実行します。

```text
gradlew.bat assessMigration -PscanCharacterData=true -PscanQueryTimeoutSeconds=600
```

選択した境界付き BYTE 列のスキャン証拠は、`scan candidates = successful scans`、`failed scans = 0` の場合にのみ完了し、`oracle.charset.data-scan-timeout` または `oracle.charset.data-scan-failed` の結果が存在しない場合にのみ完了します。すべての `oracle.charset.data-overflow` の検出には、ターゲット列の変更をレビューするか、データ クレンジングの決定を行ってから別のスキャンを行う必要があります。インデックス付き BYTE 列では、個々のデータ スキャンでオーバーフローが報告されない場合でも、ターゲット インデックスの作成リハーサルが必要です。

JSON レポートには、合計の最大変換バイト長とオーバーフロー行数が記録されます。スキャンされた列の値や DataSource 資格情報は記録されません。これにはデータベース ID、スキーマとオブジェクト名、バージョン情報、構造的発見が含まれるため、システム メタデータに適したアクセス権を備えた移行証拠として保存します。

正確な Schema XML および JSON レポートを一緒にアーカイブします。次に、分離されたAL32UTF8ターゲットに対してデータ・ポンプのエクスポート/インポート・リハーサルを実行し、インポート・ログ、無効なオブジェクト、行数、制約、索引、アプリケーション・クエリ、Access/JDBC/ODBCクライアント、および代表的な日本のデータを検証します。この評価は飛行前の証拠であり、リハーサルに代わるものではありません。

## Dockerの検証範囲 {#docker-verification-scope}

Oracle 統合テストは、次のようにして Oracle Free 23 に対して繰り返すことができます。

```text
gradlew.bat :sqlapp-core-dialect-test:dockerTest \
  --tests com.sqlapp.data.db.dialect.test.oracle.OracleMigrationAssessmentDockerTest
```

テストでは、評価対象のテーブルで `CREATE SESSION` および `SELECT` のみが付与された別のアカウントに Hikari `DataSource` を使用します。ライブ NLS およびカタログ メタデータを読み取り、BYTE セマンティクス インデックス付き列を検出し、日本語データをスキャンして、評価レポートを書き込みます。また、Oracle に `日本語` を `JA16SJIS` から `AL32UTF8` に変換するよう要求し、6 バイトから 9 バイトへの拡張を検証します。このテストでは、評価アカウントがソース テーブルを更新できないこと、およびその行数と日本語の値が評価後も変更されないことが確認されます。また、JSON には予期される集約スキャン証拠のみが含まれており、日本語のソース値、評価ログイン名、またはパスワードが含まれていないことも検証されます。テーブル権限を持たない 2 回目のログインでは、可視性の欠如が完全なカバレッジとして受け入れられるのではなく、一致するテーブルがゼロの `oracle.charset.source-table-missing` として報告されることを確認します。不一致の Oracle 10.2/`JA16SJIS` スナップショットは、Oracle 23/`AL32UTF8` 接続がバージョンと文字セットの不一致結果の両方によって識別されることを検証します。このフィクスチャは、BYTE 列と CHAR 列に対する Oracle のライブ `CHAR_USED` の区別も検証し、`NVARCHAR2` をデータベース文字セットのバイト スキャンの範囲外に保ちます。その `UPPER(TEXT_VALUE)` 関数ベースのインデックスは、個別のインデックス式のレビュー結果を検証します。

Oracle Free自体は`AL32UTF8`を使用します。したがって、このテストは現在の Oracle JDBC、SQL およびレポート パスを検証しますが、Oracle 10g データベース キャラクタ セットを再現したり、10g ディクショナリ ビューとの互換性を証明したりするものではありません。文字セット、長さのセマンティクス、またはカタログの可視性を既知の事実として扱う前に、承認された 10g ソースに対してメタデータのみの評価を実行します。
