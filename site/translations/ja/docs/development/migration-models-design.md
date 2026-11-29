# 移行モデル: 設計ノート {#migration-models-design-notes}

[開発指標](README.md) · [ユーザーガイド](../gradle-plugin/migration-models.md)

更新: 2026-11-23 (増分モデル)。この文書では、実装される内容と計画される内容が区別されます。計画された項目は約束ではありません。

## 目標 {#goal}

dbt スタイルの変換を sqlapp 移行に追加します: 明示的な参照を使用した SELECT 定義モデル、依存関係順のビルド、単体テスト、および選択的リビルド。 sqlapp には、周囲の部分 (SCD2 スナップショット、データ テスト、鮮度チェック、変換テスト、ノード マニフェスト) がすでにありました。欠けている部分はモデルそのものでした。

## 決定 {#decisions}

 | トピック | 決定 | 理由 | 
|---|---|---|
 | 実行エンジン | 最初はDuckDB。ターゲット データベースは後で 2 番目のエンジンとして使用されます | ソース製品とターゲット製品に関係なく、モデル SQL に対して 1 つの SQL Dialect。 CSV/Parquet をその場で読み取ります。単体テストとプレビューにはサーバーは必要ありません | 
 | テンプレート言語 | Jinja ではなく、既存の sqlapp コメント テンプレート | ユーザーがすでに知っているパーサー、パラメーター、規則を再利用します。モデル ファイルは実行可能のままです SQL | 
 | 依存関係 | `/*$ref('name')*/placeholder`からのみ | sqlapp には完全な SQL パーサーがありません。明示的な参照はDialect間で明確です | 
 | 基準解像度 | テンプレートパーサーの前に渡されるテキスト | 互換性重視の共有テンプレート パーサーに変更はありません | 
 | Dialect SQL | `MigrationModelExecutor` `sqlapp-core` の SPI、Dialectごとに実装 | CREATE/REPLACE セマンティクスとファイル リーダーは製品によって異なり、Dialectモジュールに属します。 | 
 | 状態の選択 | `MigrationNodeManifest` と `MigrationNodeStateSelector` を再利用します | バルク移行タスクと同じ成果物とセマンティクス | 
 | 単体テスト | `MigrationTransformationTest` に解決され、既存のランナーによって実行されます | すべての変換テストに対する 1 つの比較ルール | 
 | 取引 | モデルごとに 1 つのコミット。障害の下流はスキップされます | フルリフレッシュ テーブルは他のテーブルから独立しています。部分的な進行状況は引き続き検査可能 | 
 | DBTの互換性 | なし: Jinja なし、dbt プロジェクト ファイルなし、パッケージなし | コストが高く、Schemaモデル中心の設計が異なる | 

## 実装済み {#implemented}

 | レイヤー | 種類 | 
|---|---|
 | `sqlapp-core`, `com.sqlapp.data.schemas.migration` | `MigrationModel`, `MigrationModelSource`, `MigrationModelReferences`, `MigrationModelPlan`, `MigrationModelUnitTest` | 
 | `sqlapp-core`, `com.sqlapp.jdbc.bulk` | `MigrationModelExecutor`, `AbstractMigrationModelExecutor`, `MigrationModelExecutorProvider`, `MigrationModelExecutorResolver` | 
 | `sqlapp-core-duckdb` | `DuckDbMigrationModelExecutor` とそのプロバイダー | 
 | `sqlapp-command`, `...command.migration.model` | `MigrationModelConfiguration`, `MigrationModelConfigurationResolver`, `MigrationModelRunner`, `ExecuteMigrationModelsCommand` | 
 | `sqlapp-command`, `...command.migration.pipeline` | `MigrationPipelineConfiguration`, `MigrationPipelineReport`, `RunMigrationPipelineCommand` | 
 | `sqlapp-gradle-plugin` | `ExecuteMigrationModelsTask` および `RunMigrationPipelineTask`、`executeMigrationModels` および `runMigrationPipeline` として登録 | 

`sqlapp-command` は、`sqlapp-core-duckdb` および DuckDB JDBC ドライバーを **テスト** 依存関係としてのみ取得します。実行時にエグゼキュータは `ServiceLoader` を通じて検出されるため、コンシューマは DuckDB モジュールとドライバを自分で追加します。

検証: `sqlapp-core` の単体テスト、`sqlapp-core-duckdb` の埋め込み DuckDB に対するエグゼキュータ テスト、および `sqlapp-command` の埋め込み DuckDB ファイルに対するコマンド テスト。外部データベースは関係しません。

## 計画済み {#planned}

1. **ソースの取り込みとターゲットの負荷。** 2026-11-16に、既存の`transferDatabase`コマンドを使って検証しました（HSQLDBからDuckDBへの転送、モデルの処理、DuckDBからHSQLDBへの転送。`MigrationModelPipelineTest`）。修正が2点必要でした。接続ごとの指定をDuckDBが拒否するため、転送フェーズでは`setReadOnly(true)`をJDBCのヒントとして扱います。また、DuckDBのDDLには参照アクション`NONE`を書き込まないようにしました。DuckDBへのバルクINSERTにはAppenderを使用します。
   - DuckDB への検証 (2026-11-17 と決定): `Dialect` は、REPEATABLE READ がスナップショット分離であるかどうかを宣言します。 DuckDBは可能ですが、SERIALIZABLEが提供されていない場合は転送検証が可能です。
   - ターゲット タイプ (2026-11-17 に決定): テーブル モデルは出力列と主キーを宣言します。 DuckDB はそれらと長さ CHECK を使用してテーブルを作成し、DuckDB は文字列の長さを保持しないため、`targetMappingFile` は宣言された型を転送に渡します。無制限の文字列をターゲットごとの最大値に変換することは拒否されました。行サイズ制限 (MySQL、Firebird) と LOB 制限 (Oracle CLOB、SQL Server MAX) により安全ではありません。
   - ロスレス宣言型 (2026-11-20 と決定): `columns` は、すべての列のオプションの契約です。宣言された型は値を変更しません。クエリ結果は一時テーブルに一度ステージングされ、すべての値は宣言された型へのキャストとその逆のキャスト後も存続する必要があり、同じステージングされた行が挿入されます。丸め、切り捨て、オーバーフロー、失敗した変換は、カウントは報告されますが値は報告されないエラーです。変換はモデル SQL に属します。この機能は丸められてリリースされていないため、寛容モードはありません。
   - パブリッシュ条件 (決定された 2026-11-20、実装された 2026-11-22): 既存のターゲット テーブルは、宣言されたデータ (型、ターゲットの単位の長さ、精度と位取り、NOT NULL、主キー全体) を変更せずに受け入れる必要があります。そうでない場合、ロードは開始する前に停止します。宣言どおりに新しいテーブルが作成されます。バイト長のオーバーフローはロードに委ねられるため、ロードは失敗し、パブリッシュされたデータは変更されないままになる必要があります。切り捨てられた値は決して公開されません。データのロールバックと、新しく作成されたテーブルが残っているかどうかは個別に検証されます。実装: モデル マッピングはテーブル `contract: true` をマークします。 `TransferTargetContract` は、レビュー中に、予測された契約テーブルとターゲット メタデータを比較します。一意のキーは、宣言されたキーが含まれている場合に合格します。これは、キー上で一意の行もそのキー上で一意であるためです。 `MigrationModelPublishTest` は、`STAGED_REPLACE` でのチェックとバイト長の拒否をカバーします (パブリッシュされた行は保持され、新しいテーブルは空のままになります)。このパスには、最終検証中に DuckDB ソースの決定 1A のスナップショット分離も必要でした。
   - 単一ジョブ (2026-11-22 実装): `RunMigrationPipelineCommand` および `runMigrationPipeline` タスク。 1 つの承認されたフィンガープリントは、パイプライン ファイル、両方の転送ジョブ、モデル YAML およびモデル プランのフィンガープリントをカバーします。各ステップで独自の定義が再チェックされます。成功したモデル実行の宣言された列はコントラクト マッピングとして実行ディレクトリに書き込まれ、派生パブリッシュ ジョブはそれをポイントするため、以前のマッピングをパブリッシュすることはできません。各実行には独自のディレクトリがあり、各ステップの後にレポートが書き換えられます。再開はありません。ステップを再開するには、エンジンがまだ記録していない、この実行で読み込まれたデータとモデルを正確に保持していることを証明する必要があります。
   - データ テスト (2026-11-22 実装): ルール notNull、一意、acceptedValues、関係、式、rowCount、SQL を使用したモデル上の `dataTests`。各ルールは失敗行クエリにコンパイルされ、宣言された型チェックの値なしルールに従って、カウントのみがレポートされます。 NULL の処理は dbt および SQL 制約に従います。一意の場合は NULL、acceptedValues を持つキーを無視し、関係は NULL を無視し、式は NULL を失敗として扱います。 `severity: warn` は失敗せずにレポートします。ドライバー メッセージは値を引用できるため、実行できないクエリは常に失敗し、エラー カテゴリのみで報告されます。すべてのテストは `modifiedOnly` でも実行されるため、変更されたテストがスキップされることはありません。パイプラインは、これらを MODELS と PUBLISH の間の DATA_TESTS ステップとして実行します。
   - コミット ルール (2026-11-23 で決定): 実行では、選択したモデルが依存関係の順序で構築され、同じトランザクション内の同じ接続ですべてのデータ テストが実行されます。すべてのモデルが構築され、ERROR テストが失敗しなかった場合にのみコミットされます。テストは、テストされたモデル (関係、SQL) の後に構築されたモデルを読み取る可能性があり、モデルごとのコミットが最初の実行で間違ってしまい、後で前のテーブルに対して誤った判断をしてしまう可能性があります。パイプライン MODELS ステップは同じトランザクションを使用し、そこから DATA_TESTS をレポートします。テスト クエリが失敗すると、DuckDB トランザクションが中止される可能性があるため、その後のテストは NOT_RUN になります。
   - 増分モデル (2026-11-23 と決定され、dbt に 2 つの追加が続く): `materialized: incremental` は、宣言された主キー (`INSERT ... ON CONFLICT DO UPDATE`) によってステージングされた行をマージします。 SQL は `/*if isIncremental*/` 内の行を選択し、自己参照を通じて独自のテーブルを読み取ります。 dbt への追加: (A) モデル、すべての上流モデル、およびすべての参照ソース定義のリネージ フィンガープリント。ビルド トランザクションでバージョン管理されたテーブル コメントとして記録されます。フィンガープリントが見つからない、読み取れない、または異なる場合は、`fullRefresh` まで実行が停止するため、古い定義によって計算された古い行がサイレントに混合されることはなく、完全な再構築が自動的に行われることはありません (ソースに存在しない行が削除される可能性があります)。コメントにはテンプレート ディレクティブが含まれるため、SQL は正規化されません。 (C) NULL と新しい行の重複キーは、同じステージングされた行でマージ前に失敗します。未採用: 宣言的ルックバック (SQL として文書化)、完全な再構築との比較 (高価でノイズが多い)、削除、マイクロバッチ、増分読み込み。パブリッシュではモデル テーブルの完全な STAGED_REPLACE が維持されるため、パブリッシュが失敗する前にマージされた行は次回の実行でパブリッシュされます。
   - パブリッシュ失敗後のステージングの保持 (2026-11-27 と決定): dbt は、次の実行の開始時に独自の一時的な関係を削除し、証拠を保持しません。 sqlapp は、未確認のコミットのためにそれらを保持します。妥協: パイプラインは、記録された状態が解決された場合 (開始、ロールバック、失敗したクリーンアップでコミットされていない場合) にのみ、最後に失敗したパブリッシュのステージを削除します。名前は記録されたジョブのフィンガープリントから取得され、接続は記録されたデータベースに到達します。 COMMIT_UNCERTAINとROLLBACK_FAILEDはまだ点検のため止まっています。 `TransferStagedReplacement.releaseSettledStage` として実装されます。
2. **種類。** 宣言された列は、テーブル モデルのターゲット タイプをカバーします。まだオープンです: バイト長ターゲット (長さは文字単位でチェックされます)、CHAR パディング、タイム ゾーン、およびビューの宣言された列。
3. **構成内のテスト。** モデル YAML 内の既存の `MigrationDataTest` (null ではない、一意、関係、許容値、カスタム SQL) と `MigrationFreshnessCheck` を公開し、ビルド後に実行します。
4. **増分具体化。** DuckDB でデルタを生成し、それを既存の UPSERT パスに適用します。次に、残りの `BulkMigrationIncrementalStrategy` 値、DELETE_INSERT および FULL_REPLACE を最初に実装します。
5. **ターゲットエンジン。** モデルごとに選択された、ターゲット データベース内で実行されるモデルの 2 番目の `MigrationModelExecutor`。
6. **ドキュメントとGUI。** HTML ドキュメントのモデル系統。 sqlapp-swing でのモデル リスト、依存関係ビュー、およびプレビューの実行。

## オープンポイント {#open-points}

- DuckDB の作業ファイルの場所、メモリ制限、および一時ディレクトリの設定は、現時点では JDBC URL および DuckDB の設定に任せられています。
- 実行レポートの成果物 (モデルごとのステータス、タイミング、フィンガープリント) はまだ書き込まれません。結果はコマンド オブジェクトとタスク ログから取得できます。
- モデルごとの余分なスキャンを避けるために、行数は収集されません。
