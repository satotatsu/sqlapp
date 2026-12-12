# デフォルト値移行：設計提案 {#default-value-migration-design-proposal}

更新日: 2026-11-22。この文書は計画された動作を指定します。実装された機能や完成した Java/YAML API については説明しません。

## 目標とデフォルト {#goal-and-defaults}

ターゲットDialectの推奨デフォルト表現 (近似翻訳を含む) を自動的に選択し、セマンティクスの違いを報告することで、データベース製品間の移行を実用化します。完全な同等性はオプションの要件であり、通常の移行の前提条件ではありません。

- デフォルトで警告と推奨されるおおよその変換が続行されます。
- 最初の式で分析を停止するのではなく、サポートされていない式をすべて収集します。影響を受ける列と利用可能な解決策をまとめて説明します。
- 省略された場合に転送の続行を許可する サポートされていないデフォルトはその転送に影響を与えません。カットオーバーの前に残っている問題を確認します。
- 正確な変換を必要とするユーザーには厳密モードを提供します。分析はまだ完了しています。厳密モードでは、影響を受けるプランを適用できません。
- 省略されたデフォルトを非表示にしたり、未知の式を既知の関数またはリテラルとして暗黙的に扱ったりしないでください。

## 既存の実装と影響を受けるモジュール {#existing-implementation-and-affected-modules}

既存の実装は開始点を提供します。

- `sqlapp-core`: `Column.defaultValue` は SQL テキストを保存します。 `Catalog` は製品名とバージョンをシリアル化できます。 `ColumnMigration` はターゲットDialectへの変換を委任し、狭いネイティブ TIMESTAMP 変換ヘルパーを備えています。現在の `Result` には文字列の問題があり、`requireComplete()` はすべての問題を拒否します。
- MySQL リーダーはすでにリテラルを引用し、生成された既定の式を区別します。解析では、生の JDBC カタログ値を再解釈するのではなく、リーダーによって生成された Schema 表現を使用する必要があります。
- `SchemaCompatibilityAnalyzer` は現在、既定の文字列を比較します。
- Assessment の `MigrationTargetDdlGenerator` は現在、マッピングによって明示的に指定されたターゲットの既定のみを出力します。自動移行は、偶然に動作を変更するのではなく、このパスと意図的に統合する必要があります。
- PostgreSQL の `PostgresUtils` は、シリアル列の `nextval(...)` のデフォルトを保持するだけでなく、`identity` および `sequence` を設定できます。これらのフィールドを一緒に使用します。 SQL に `nextval` が含まれているという理由だけで、すでにモデル化されたジェネレーターを無関係の不明なデフォルトとして分類しないでください。

共有の変換概念とオーケストレーションは `sqlapp-core` に属します。製品固有の認識、レンダリング、機能チェックは、対応する `sqlapp-core-{db}` モジュールに属します。設定ファイル、レポート、転送/カットオーバー統合は `sqlapp-command` に属します。 Gradle タスクはプロパティを公開し、コマンドを呼び出します。オプションの UI フィルタリングを使用すると、後でレポートを使用できます。これは最初の実装の依存関係ではありません。

ここではモジュールの依存関係は提案されていません。並列型/デフォルト変換パイプラインを導入するよりも、既存の列移行パスを拡張することを優先します。

## Schema の保存と変換の流れ {#schema-preservation-and-conversion-flow}

ソース式を既存の `Column.defaultValue` に保持します。ソース Schema/XML を保存します。既存のモデルの複製と所有権の規則を使用して、別のターゲット Schema を作成します。シリアル化された共通式フィールドまたは `${...}` 表記を追加しないでください。既存のリーダーはすでにソース SQL を正規化している可能性があります。ソースを保存するということは、元の DDL バイトではなく、その Schema 表現を保存することを意味します。

```text
Source Schema/XML + source dialect + target dialect + optional overrides
  -> target column type conversion
  -> preserve or translate defaults
  -> target Schema + structured conversion report
  -> existing SQL factories / transfer planning / cutover checks
```

利用可能な製品/バージョンのメタデータから移行元のDialectを解決します。メタデータが欠落している場合、明示的なソースDialectを許可します。解決できない場合は、推測ではなく、影響を受けるデフォルトを未解決として報告してください。その解像度を必要としない基本的な操作は続行できます。

同じ製品の場合、元の表現を維持することを好みます。可能な場合は、ターゲット バージョンの機能、名前変更された参照、および利用可能な依存関係を確認してください。実行が検証されたと主張せずに、不明な依存関係を保存および報告します。識別された互換性のない式は、変換パスまたはサポートされていない式パスの後に続きます。製品ファミリの互換性はDialectで決定されるものであり、製品名やバージョンの増加によるショートカットではありません。

## 内部表現モデル {#internal-expression-model}

基本リテラルおよび認識される現在の日付/時刻式には、変換ローカルの共通表現を使用します。新規の Schema XML 契約ではありません。認識されない式および診断のために生の SQL を保持します。

現在の時間セマンティクスは以下を区別します。

- 評価ポイント: トランザクションの開始、ステートメントの開始、実際の呼び出し時間、または未知/製品固有の動作。
- 時間ベース: セッション ゾーン、データベース サーバー OS 時間、UTC、または不明。関連する環境要件がわかっている場合は保持します。
- 結果の種類: 日付、時刻、日時、およびそれらに適用されるタイムゾーンのバリアント。
- 小数部精度: 明示的な精度、既知の製品のデフォルト、または不明。

型変換を行わずに、製品間で SQL 型名を同一視しないでください。たとえば、時刻を含むソース値をターゲットの日付のみの列に格納すると、時刻が失われる可能性があります。関数の変換とターゲット列の強制を別のステップとしてモデル化し、両方をレポートします。

必要な括弧、引用符、既知のキャストなど、トークン パターンの制限されたセットを認識します。意味のあるキャストを保持します。 `'Y'` などの任意の文字列から BOOLEAN を推測しないでください。デフォルトなし、SQL NULL、および `NULL` を含む文字列リテラルを区別します。解析ではソース式を実行してはなりません。

## 候補の選択とオプションの構成 {#candidate-selection-and-optional-configuration}

まず、ターゲット列およびターゲット バージョンのデフォルトとして有効な式に候補をフィルタリングします。製品/バージョンの制限をDialectモジュール内に保持します。次に、Dialectでオーバーライドできる共通の決定論的な優先順位を使用して自動的に選択します。

1. 結果の種類を保持します。
2. 時間ベースを維持します。
3. 評価点を保持します。
4. 精度を維持し、精度の損失がないようにします。

可能な場合は常に完全一致を優先します。順序付けは既定のヒューリスティックであり、同等性の証明ではありません。Dialectは、安定したタイブレークと推奨される代替案を定義します。未知のセマンティクスを正確なものとして分類してはなりません。

`Dialect.getCurrentDateFunction()`、`getCurrentTimestampFunction()`、および関連する既存の定義を、セマンティクスが適合する候補ソースとして再利用します。 `DbDataType.defaultValueLiteral` コンシューマーを同じDialect定義と一貫性を保ちます。独立して維持される重複関数テーブルを作成したり、これらの便利なメソッドだけですべての時間的セマンティクスを説明すると仮定したりしないでください。既存のメソッドの動作を維持しながら、より豊富な候補メタデータを導入します。

通常の使用には列ごとの承認は必要ありません。オプションのコントロールには次のものが含まれます。

- アプリケーション時に近似変換または未解決の変換を拒否する厳密モード。
- 警告処理と厳密モードの例外に関する相違点固有のポリシー。
- 関数マッピング。たとえば、特定のユーザー関数を、設定された意味が記録された指定された共通の表現として扱います。
- 列固有のターゲット SQL の置換または明示的な削除。

列のオーバーライド、明示的な関数マッピング、標準のDialect変換が優先されます。ポリシーは、結果として生じる差異を評価します。彼らはそれらを消去しません。実用的な診断を使用して、あいまいなオーバーライドまたは矛盾するオーバーライドを拒否します。空白文字列をオーバーロードすることなく、不指定、置換、および明示的な削除を区別します。これらのセマンティクスと互換性がある場合は、評価の列のデフォルト オーバーライドを再利用します。

## 報告および決定記録 {#report-and-decision-records}

該当する各デフォルトを、保存、正確に変換、ほぼ変換、またはアクションが必要として報告します。サポートされていない省略や既定の欠落と混同されないように、明示的なユーザーの削除をアクションとして個別に記録します。

解決されたソース/ターゲット列 ID、元/ターゲット式、製品とバージョン、セマンティックの違い、選択理由、適用されたルール ID、依存関係チェック、転送の影響が含まれます。最初の配信では、永続的な意思決定ストアを必要とせずに、構造化されたレポートでこれらのファクトが出力されます。後のカットオーバー フェーズでは、設定と計画のフィンガープリントを保持して、入力が変更されたときに保存された決定を再現して無効にできるようにします。既存の成果物 フィンガープリントの要件は引き続き適用されます。この機能では、第 1 フェーズの意思決定永続サブシステムは追加されません。

次の寸法を別々に保管してください。

 | 次元 | 価値観・意味 | 
|---|---|
 | 診断の重症度 | INFO、WARNING、UNRESOLVED;評価点と時間ベースの差はデフォルトで WARNING になります。精度の低下が報告されています | 
 | 実行決定 | ポリシーおよび転送要件に基づいて、関連するフェーズを続行またはブロックします。 | 
 | 解決策 (後のカットオーバーフェーズ) | オープン、修正、またはアクター、タイムスタンプ、および理由を明示的に承認 | 
 | 検証 | 未チェック、静的にチェック、または個別の証拠を使用して特定のデータベースに対してチェック | 

警告は通常の実行をブロックしません。未解決のデフォルトは、影響を受けない転送をブロックする必要はありません。 `requireComplete()` は、指定された目的のために、使用可能な候補とブロックされている問題をチェックする必要があります。警告を自動的に拒否してはなりません。既存の未分類の問題は、最初はレビューされるまで未解決のままです。

静的検証は、ターゲット Schema で解決される参照と、外部または不明のままになる参照を記録します。データベース検証は、DDL アプリケーション、リードバック比較、および値/時間チェックを個別に記録します。 DDL が成功しただけでは、同等の値が証明されるわけではありません。成功した INSERT は、実際にテストされた条件の証拠のみです。後のカットオーバー フェーズで、関連するフィンガープリントが変更されたときに、保存された解像度を再度開きます。

## シリアルカラムと既存のジェネレーター {#serial-columns-and-existing-generators}

最初の配信には、狭い PostgreSQL シリアルからターゲット ID へのパスを含めます。 SQL テキストから再構築するよりも、既存の Schema アイデンティティ/シーケンス メタデータを優先します。関連付けられた `nextval` をそのジェネレーターの一部として認識し、ID と別個の未解決の DEFAULT の両方の発行を回避します。

自動変換には、明確な列所有シーケンス、既知の共有コンシューマまたは外部コンシューマ、および必要なジェネレータ動作のターゲット サポートが必要です。シーケンス名または `nextval` パターンだけでは所有権は確立されません。十分な場合は既存のメタデータを使用します。追加の所有権情報が必要な場合は、列ごとのクエリを行わずに、PostgreSQL リーダーで一括して取得します。ジェネレーターのオプションまたは明示的な値の挿入動作の違いを記録します。

既存の次の値の規則を再利用します。`Sequence.lastValue` と対応するアイデンティティ状態は、返される最後に値ではなく、次に発行する値を表します。既存のジェネレーター モデルを通じて開始、増分、および関連する境界を実行します。状態を検出するためにソース ジェネレーターを進めないでください。明示的な値のロードでは、ターゲット ジェネレーターが前進しない可能性があります。次の値を作成するのではなく、既存の機能を使用して転送後の復元/再シードを計画し、欠落状態、衝突、またはサポートされていない復元を報告します。キャプチャ/復元のタイミングはソースの書き込みを考慮する必要があります。古いメタデータ スナップショットはカットオーバーを保証するものではありません。

この狭い変換を確立できない場合は、問題を未解決のままにして、安定したジェネレータの理由とサポートされている解決策ごとにグループ化し、影響を受ける列をまとめてリストします。バッチオーバーライドは利用可能な状態にしておく必要があります。一般的な共有シーケンスの変換は、列ごとの ID にサイレントに変換されるのではなく、延期されます。同一製品の保存パスが引き続き優先されます。

## サポートされていないデフォルト、転送およびカットオーバー {#unsupported-defaults-transfer-and-cutover}

通常モードでは、生成された移行 DDL は、サポートされていない DEFAULT を省略し、人間が読めるコメントを含めることができますが、構造化レポートでは元の表現と省略が維持されます。 SQL コメント内のソース テキストを安全にエスケープします。ターゲット Schema に対して既存の SQL ファクトリーを使用します。

解決された列マッピングと、生成/アイデンティティ列、変換、省略された列、DEFAULT トークン、行ごとの省略動作などの実際の実行セマンティクスから転送の影響を判断します。 SQL NULL のバインドは、DEFAULT のリクエストと同等ではありません。マッピング エントリだけでは、すべての行に値が指定されていることが証明されません。

- 省略されたデフォルトとは無関係であることが証明されています。転送を許可し、カットオーバーの問題を未解決のままにします。
- デフォルトが必要です。値、式、またはその他の有効な解決策が提供されるまで、影響を受ける転送をブロックします。
- 独立性を判断できません。影響を受ける転送を実行する前に、不確実性を報告し、具体的な決定を要求してください。

カットオーバーの問題を受け入れても、無効な転送が実行可能になることはありません。分析と影響を受けない作業は続行できます。カットオーバーは未解決の問題をチェックし、修正または明示的な承認を必要とするため、発信者は詳細にアクセスできるようになります。自動カットオーバー決定の永続化は後のフェーズです。最初の配信では、これらの残りの義務がレポートに記載されており、カットオーバーの準備が整っているとは主張されず、新しい受け入れストアが影響を受けずに転送を実行する必要もありません。

## DIFFと検証 {#diff-and-verification}

DIFF はDialect翻訳を実行しません。アプリケーションの検証と再実行計画のために、変換されたターゲット Schema を実際のターゲット データベースと比較します。

サポートされている式については、意味のあるキャストや精度など、同じターゲットDialectと環境の仮定を使用してそのセマンティクスを比較します。これは、製品間で許容可能な近似翻訳を選択することとは別のものです。未知の式の場合は、保守的な文字列比較を保持し、不確実な差異を報告します。リテラルまたは引用符で囲まれた識別子の内部を無差別に正規化しないでください。受け入れられた近似によって 2 つの異なる式が等しいと仮定しないでください。

## 範囲、互換性、および納期 {#scope-compatibility-and-delivery}

最初の配信では、Oracle、SQL Server、PostgreSQL、MySQL/MariaDB、SQLite の基本的なリテラルと現在の日付/時刻関数がカバーされており、実装テストによって確立された明示的なサポート対象製品/バージョン マトリックスに加えて、上記の狭い所有シリアル ジェネレーター パスが含まれています。変換、構造化されたレポート、および転送の影響に関する決定を最初に提供します。永続的な修正/受諾記録、意思決定のフィンガープリントと無効化、および自動化されたカットオーバー チェックが次のフェーズを形成します。これらは最初の配信の前提条件ではありません。

他の式は、保存または未解決として表示されたままになります。後の作業では、他のDialect、UUID/ユーザー/一般シーケンス関数、より広範なシーケンスからアイデンティティへの変換、および CHECK 制約または計算列の再利用を追加できます。一般的なセマンティック DIFF 正規化と UI サポートはフォローアップです。それらの不在は検証結果に表示されたままでなければなりません。

MySQL `ON UPDATE CURRENT_TIMESTAMP` は、DEFAULT 変換とは別のものです。最初の配信では、ターゲットがそのセマンティクスをサポートする場所に保存されます。それ以外の場合は、アクションが必要であるとして報告し、可能な解決策としてトリガーまたはアプリケーションの変更を行います。トリガーを自動的に生成したり、既存の問題をサイレントに破棄したりしないでください。

Schema XML および既存の `Column` API は変更されません。新しいパブリック変換エントリ ポイントと構成名は、ここでは最終決定されません。この未使用の移行 API については、`ColumnMigration.Result` の再設計が許可されていますが、すべてのリポジトリ呼び出し元を更新し、ソースの互換性への影響を文書化します。他のパブリック API と構成形式は互換性を維持します。

## 必要なテスト {#required-tests}

- コア: ソースの不変性、リテラルの区別、セマンティクスの違い、決定論的なランキング、オーバーライド、未知のセマンティクス、警告/厳密な動作、有効な候補、および構造化されたレポート。決定フィンガープリントと解像度の無効化は、後のカットオーバー フェーズでテストされます。
- Dialect: 実際のリーダー表現、サポートされている式、引用符、意味のあるキャスト、列タイプごとの有効なデフォルト、バージョン境界、および保持された式の依存関係。ローカル ルールを所有するモジュールでテストします。
- コマンド: 明示的な値と省略/DEFAULT/NULL、生成列とアイデンティティ列、行依存の供給、サポートされていない省略、転送の決定、および残りのカットオーバー義務。既存の評価統合を実行します。修正/受け入れ持続性テストは後のフェーズに属します。
- ジェネレーター: モデル化されたシリアル ID と `nextval` は 1 回処理されます。ソース値を消費せずに、所有シーケンスと共有/曖昧シーケンス、引用名、非単位増分、不明な次の状態、明示的な値の転送、およびロード後の復元をテストします。サポートされていないターゲット オプションとグループ化された未解決のレポートをテストします。
- ON UPDATE: サポートされている動作を保持し、サポートされていない動作を DEFAULT の結果とは別に報告します。
- Dialect間のテスト: `sqlapp-core-dialect-test` の変換行列、選択した SQL、相違点、および SQL 構文のみではなくターゲット Schema をチェックします。
- 認可されたデータベーステスト: DDL の生成、適用、読み取り、比較。 INSERT を実行し、関連する列を省略し、値、タイムゾーン、精度を確認します。 1 つのトランザクション内で個別のステートメントを使用して、トランザクションとステートメントの時間を区別します。評価遅延を制御して、1 つのステートメント内のステートメントと呼び出し時間を区別します。偶然同じタイムスタンプに依存することは避けてください。
- SQLite: 省略された列のデフォルトによって生成された値を、リポジトリの ISO-8601 ストレージ ポリシーに基づいて sqlapp の日付/時刻コンバータによって書き込まれた値と比較します。組み込みの現在のタイムスタンプ式が必要な形式を使用していると仮定するのではなく、UTC/オフセット処理、区切り文字、小数精度、およびリードバックを確認してください。

変更されたテストを最初に実行し、次に影響を受けるモジュールと直接の依存関係を実行します。実際のデータベース テストを分離し、ターゲット、資格情報、および破壊的な動作に対して明示的な承認を必要とします。この設計文書には外部データベースへのアクセスは含まれていません。

## 実施状況 {#implementation-status}

更新日: 2026-11-27。コア基盤と SQL Server から PostgreSQL へのパス。

実装済み:

- `com.sqlapp.data.db.dialect.defaultvalue`: 変換ローカル表現モデル (`DefaultExpression`、`TemporalSemantics`)、制限付きトークナイザー、`StandardDefaultExpressionSupport` および `DefaultValueMigration` を使用した `DefaultExpressionSupport` Dialect拡張ポイント (同一製品の保存、リテラルと現在の日付/時刻の変換、時間ベースによる候補のランキング、評価ポイントと精度、列強制レポート、厳密モード、列オーバーライド)。
- `ColumnMigration.Result` には、`MigrationDiagnostic` (INFO、WARNING、UNRESOLVED) と既定の結果が含まれます。 `requireComplete()` は、UNRESOLVED の結果または欠落している候補に対してのみブロックします。既存のルールによる String の問題は UNRESOLVED のままです。新しい `ColumnMigration.convert(source, sourceDialect, target)` は、ターゲットのルールが存在する場合はそのルールで型を変換し、その後はデフォルトになります。既存の 2 つの引数 `convert` は変更されません。
- `Dialect.getDefaultExpressionSupport()`、SQL Server (`SqlServerDefaultExpressionSupport`) および PostgreSQL (`PostgresDefaultExpressionSupport`) 用に実装され、リーダーが返すフォームを使用します。 PostgreSQL シリアル `nextval` のデフォルトはジェネレーターのデフォルトとして認識され、ジェネレーターの変換が存在するまでアクションが必要であると報告されます。

検証済み: コア、SQL Server および PostgreSQL モジュール、および `SqlServerToPostgresDefaultMigrationTest` (dockerTest) での単体テスト: SQL Server 2022 から読み取られたデフォルトが変換され、テーブルが PostgreSQL 17 に作成され、挿入された値がチェックされ、1 つのトランザクション内でステートメント開始評価がチェックされ、保存された PostgreSQL のデフォルトが再認識されます。

デフォルトを超えて再利用: トークンはソースの位置を保持し、コメントはスキップされ、`DefaultExpressionTokens.replace` は認識された範囲のみを書き換え、`DefaultExpressionSupport.recognize` は列のないトークン範囲を受け入れ、`TemporalTranslator` は列なしで予期される種類 (またはソースの種類) によってターゲット式を選択します。これらは、CHECK 制約、計算列、および AI 支援ロジック移行、ルーチンおよびトリガー本体の拡張ポイントです。長い式内の呼び出しの検索や、引数の書き換えを伴う非テンポラル関数のマッピングは実装されていません。

転送統合 (2026-11-28): `TransferSchemaPreparation` は、ターゲット SQL を生成する前に、Schema 製品メタデータから解決された移行元のDialectを使用して、作成または変更するテーブルのデフォルトを変換します。ソース Schema はその式を保持します。 `Plan.defaults()` は、列 (結果、式、差異、検証、転送の影響、診断) ごとに `TransferDefaultConversion` を保持します。警告には同じ結果が含まれ、接頭辞 `[SCHEMA_DEFAULT_CONVERTED]` または `[SCHEMA_DEFAULT_UNRESOLVED]` が付けられ、`TransferSchemaChangeChecks.openDefaultCount` は開いている警告をカウントします。一括コピーでは、すべての列が 1 対 1 にマップされ、すべての値がバインドされるため、転送の影響は、コピーされたテーブルの場合は INDEPENDENT、スキーマのみの準備の場合は NOT_APPLICABLE になります。オープン デフォルトはターゲット SQL から省略され、カットオーバー義務が残ります。 APPLY_DIFFERENCES は、認識された意味が計画された意味と等しい既存のターゲット DEFAULT を保持するため、正規化されたスペルは変更として報告されません。列がアイデンティティのままである PostgreSQL シリアル `nextval` デフォルトは、GENERATOR としてレポートされます (アイデンティティによって処理されます)。次の値の復元では、既存の生成キー チェックが使用されます。

転送ジョブ設定 (2026-11-28): 転送ジョブ YAML (`TransferJobConfiguration.DefaultConversion`) のオプションの `defaultConversion` セクションは、明示的なソース製品とメジャー バージョン (Schema メタデータより優先)、`strict`、および名前マッピング後のターゲット テーブルと列名による列ごとの `replace`/`remove: true` の決定を設定します。選択された列に一致しないエントリは拒否されます。厳密モードでは、すべての DEFAULT を分析し、すべての未解決の結果の準備を停止します。構成 (パイプライン、ファイル エクスポート、段階的置換、GUI 設定) のコピーには、このセクションが含まれます。

Dialect は (2026-11-28) をサポートします: MySQL (`MySqlDefaultExpressionSupport`; CURRENT_TIMESTAMP 候補は列の小数精度を使用し、他の式のデフォルトは 8.0.19 Dialect経由の 8.0.13 から)、MariaDB (10.2 から)、SQLite (ホスト クロック`'localtime'` または UTC、候補者は `YYYY-MM-DD HH:MM:SS[.SSS]` テキスト sqlapp ストア）および Oracle（サーバー クロックでは `SYSDATE`/ `SYSTIMESTAMP`、セッション ゾーンでは `CURRENT_*`/`LOCALTIMESTAMP`、午前 0 時の日付として `TRUNC(...)`）を書き込みます。ビット文字列リテラル (`b'1'`、`B'1'::"bit"`) はモデルの一部です。 `DefaultExpressionSupport.storedKind` を使用すると、MySQL `TIMESTAMP` (インスタント) など、共有タイプではできない製品タイプをDialectで記述することができます。日付/時刻列の日付のみの DEFAULT は、現在の時刻として変換されるのではなく、アクションが必要であると報告されます。 Docker テストで検証済み: MySQL 8.4 から PostgreSQL 17、SQL Server 定義から MySQL 8.4 および Oracle、MariaDB 11.8 から SQLite、Oracle 26ai FreePostgreSQL 17まで。

途中で修正: MySQL リーダーは、BIT の既定の引用を 2 倍にしました (`b'1'` は `b'b''1'''` として読み取られました)。ソースDialectを使用する `ColumnMigration.convert` は、ソース テーブルから切り離されたコピーにターゲット型ルールを適用するようになりました。そのため、型名はソースDialectでは解決されません。

GUI（2026-11-28）：sqlapp-swingは、直接転送・ファイル転送のレビューと直接転送の結果で、`Plan.defaults()`を読み取り専用の**Column defaults**タブに表示します（`TransferDefaultConversionTabs`）。各行はOpen（実行を妨げる未解決の検出事項）、Review（近似・上書き・差分あり）、OKのいずれかです。移行元と移行先のテキスト、差分、転送への影響、検出事項を表示し、状態で絞り込めます。警告では2種類のコード付き接頭辞を分類して次の対応を示し、要約には件数を表示します（`TransferDefaultConversionNotice`）。ファイルインポートの結果にはコード付きの警告だけが含まれるため、分類と件数は表示しますが、表は表示しません。

生成されるUUID（2026-11-29）：`DefaultExpression.GeneratedUuid`は、`UuidSemantics`としてバージョン（RANDOM、TIME_BASED、TIME_ORDERED、PRODUCT_SPECIFIC）、表現形式（NATIVE、TEXT、HEX、BINARY）、テキスト表現の大文字・小文字を保持します。生成関数は各Dialectが定義します。`UuidExpressions`は、すべてのDialectで表現形式のラッパー（LOWER/UPPER、REPLACE(x,'-','')、HEX/RAWTOHEX、UNHEX/HEXTORAW、スワップフラグ付きUUID_TO_BIN、UUID_SEND、CAST、CONVERT、`::type`）を認識します。それ以外の組み立て方の式は、Dialect自身が提供する候補とトークン単位で照合して認識します。

- 保存形式は`storedUuidForm(Column)`で決まります。共通のUUID型はNATIVEですが、MySQL/MariaDB（BINARY(16)）、Oracle（RAW(16)）、SQLite（BLOB）はBINARYとして保存します。文字列の列は36文字以上ならTEXT、32～35文字ならHEX、バイナリの列は16バイト以上ならBINARYです。
- ネイティブ値を文字列の列に保存するときは、移行元製品の大文字・小文字の形式を使用します（SQL Serverは大文字、それ以外は小文字）。幅の広い文字列の列に保存された16進数のテキストは、移行先でも16進数のまま保持します。
- 候補は生成方式、大文字・小文字、リストの順の優先順位で評価します。異なる製品の製品固有レイアウト同士が一致することはありません。差分はUUID_VERSION（WARNING）、UUID_TEXT_CASE（INFO）、UUID_TEXT_FORMAT（WARNING。移行先の幅の制約により32桁が必要な場合のみ）です。複合式ではFUNCTION_SEMANTICS（WARNING）が加わります。実装状況を参照してください。
- 候補：SQL Serverの`newid()`/`newsequentialid()`とCONVERT形式。PostgreSQL 13以降の`gen_random_uuid()`、18以降の`uuidv7()`と、`::text`、`replace`、`uuid_send`。MySQL 8.0.13以降の`uuid()`（バージョン1）と`uuid_to_bin(uuid()[,1])`。MariaDB 10.2以降の`uuid()`と`unhex(replace(...))`、11.8以降の`uuid_v4()`/`uuid_v7()`。Oracleの`SYS_GUID()`、`RAWTOHEX`、REGEXP_REPLACEを使うテキスト形式。SQLiteの`randomblob(16)`、`hex`、バージョン4のテキスト式。
- 候補がない場合（PostgreSQL 13より前、MySQL 8.0.13より前、UUIDを格納できない列）は、DEFAULT_NO_CANDIDATEまたはDEFAULT_TARGET_TYPEでDEFAULTを未解決のままにします。
- 実DBでの検証（dockerTest）：SQL ServerからPostgreSQL、MySQL、MariaDB、SQLite、PostgreSQLからSQL Server、OracleからPostgreSQL、およびSQL Serverの定義からOracleへの変換を確認しています。挿入した値の形式、大文字・小文字、バージョンを示す桁を検査します。

マッピング（2026-11-29）：`DefaultValueMigration.Options` は `Mapping` エントリを保持します。`Mapping.Expression(source, target)` はトークン単位で一致する DEFAULT 全体を置換します（`DefaultExpressionTokens.sameTokens`）。`Mapping.Function(source, target)` は単一の呼び出しの名前を変更し、修飾名の末尾部分で照合して引数をコピーします。優先順位は、列の `Override`、同一製品での保持、マッピング（最初の一致）、自動変換の順です。移行元のDialectが不明でもマッピングを適用します。結果は `MAPPED`、検証は `UNCHECKED`、検出事項は INFO の `DEFAULT_MAPPED` となるため、厳密モードでも受け入れます。転送ジョブでは `defaultConversion.expressions` と `defaultConversion.functions`（`TransferJobConfiguration.DefaultMapping`）から読み取ります。無効な移行元や重複する移行元はジョブの読み取り時に拒否し、一致しないマッピングは無視します。GUIでは、マッピングしたデフォルトをReview状態で表示します。

差分ポリシー（2026-11-29）：`Options.severities` は `Difference` を重大度に対応付け、`strict` と既定の重大度より優先されます（`Options.severity(Difference)`）。変換結果に厳密モードまたはポリシーによる未解決の検出事項があると、`DefaultValueMigration.convert` は移行先の式を採用しません。結果はREQUIRES_ACTIONとなり、差分を保持したまま、UNRESOLVEDの `DEFAULT_CANDIDATE_WITHHELD` に候補を記録します。以前の厳密モードは未解決と報告しながら候補のテキストを保持していましたが、この変更により「未解決」は一貫して「移行先SQLに含まれない」ことを意味します。転送ジョブでは `defaultConversion.differences` を読み取り、空のマップは未指定と同じです。

GUIでの判断（2026-11-29）：`Result.candidateExpression` と `TransferDefaultConversion.candidateExpression` は採用を保留した変換候補を保持します。Column defaultsタブで候補を表示し、直接転送のレビューでは、選択した列に対する **Use candidate**、**Replace…**、**Remove DEFAULT** を `TransferJobConfiguration.withColumnDefault` 経由で保存します。同じ列の既存の判断を置き換え、ほかの設定は保持します。保存ではジョブのフィンガープリントを使用し、同時変更を上書きせず拒否します。ファイルインポートではパッケージを編集できないため、レビューは読み取り専用のままです。

シーケンス（2026-11-29）：`DefaultExpression.SequenceNextValue(schema, name)` はSQL Server/MariaDB（`NEXT VALUE FOR`）、PostgreSQL（`nextval('...'::regclass)`）、Oracle（`[schema.]name.NEXTVAL`）、MariaDB（`nextval(...)`）で認識されます。引用符のない名前は製品の規則に従って大文字・小文字を正規化します。移行先では `DefaultExpressionSupport.sequenceNextValue` で出力します（SQL Server 2012以降、Oracle 12c以降、MariaDB 10.3以降、PostgreSQL）。それ以外ではnullを返し、DEFAULTはDEFAULT_SEQUENCE_UNSUPPORTEDとなります。`Options.sequenceSchema` は参照先を移行先スキーマに変更します。スキーマが変わる場合は同一製品での保持を行いません。変換結果はCONVERTED_EXACT、検証はUNCHECKED、検出事項はINFOのDEFAULT_SEQUENCEです。

転送では、`TransferSequences` が選択したテーブルのDEFAULTから参照される移行元スキーマ内のシーケンスだけを読み取り、取得したSchemaに格納します。移行先スキーマに存在するかを確認し、テーブルのステートメントより前に `CREATE SEQUENCE` を計画します（開始値はリーダーの `lastValue` から得た移行元の次の値）。別の場所への参照はDEFAULT_SEQUENCE_UNAVAILABLEとなります。`Plan.sequences()`（`TransferSequence`）はアクション、増分、移行元の次の値、使用する列を記録します。既存の移行先シーケンスは `[SCHEMA_SEQUENCE_EXISTING]` の警告とし、`TransferSequences.differences` は増分、進行方向の上限または下限（BIGINTの範囲に制限）、CYCLEを移行元と比較します（2026-11-30）。コピー後に `TransferGeneratedKeySynchronization` が `GeneratedKeyCounters.synchronizeSequence` を呼び出し、`GeneratedKeyCounterProvider.sequenceNext`/`restartSequence` を通じて、移行元の次の値とコピー済みキーの最大値に増分を加えた値のうち、先に進んだ方までシーケンスを進めます。後退させることはありません（PostgreSQLのsetval、SQL Server/MariaDBの `ALTER SEQUENCE ... RESTART WITH`、Oracle 18c以降の `RESTART START WITH`）。実DBでの検証済み範囲は、SQL Server → PostgreSQL、PostgreSQL → SQL Server、SQL Server → MariaDBの一連の転送（DEFAULTがあってもコピーしたNULLがNULLのままであることを含む）、シーケンスDEFAULTを未解決とするSQL Server → MySQL、Oracleでの作成・DEFAULT・再開始です。

GUIと関連する修正（2026-11-29）：読み取り専用の **Sequences** タブ（`TransferSequenceTabs`）が `Plan.sequences()` と同期結果を結合し、Summaryに作成予定のシーケンスを表示します。異なる製品間の `APPLY_DIFFERENCES` は制約インデックスを再作成せず（`AbstractAlterTableFactory.isConstraintIndexOnly`）、移行先に固有の詳細（ベンダーオプション、ID、表領域、インデックス型、NOT DEFERRABLE、自然なNULLS順序）を保持するため、変更のないキーを削除・再追加しません。`Dialect.supportsIndexNullsOrder()` を持たない移行先ではNULLS FIRST/LASTを除外します（以前はPostgreSQL → MySQLのCREATE TABLEが失敗していました）。MySQL/MariaDBの `insertMethod: AUTO` は `LOAD DATA LOCAL INFILE` が拒否されるとJDBCバッチに切り替えます。NATIVEでは `LOCAL_FILE_LOAD_DISABLED` を報告します。

複合式、第1段階（2026-11-30）：単一の規則で認識できないDEFAULTは、`DefaultExpressionTokens` に対する再帰下降パーサーである `DefaultExpressionRewriter` に渡します（`+ - ||`、次に `* / %`、単項符号、`::` キャスト、基本式）。各部分を移行先SQLに変換し、変換できない場合はDEFAULT_UNRECOGNIZEDに該当部分を記録して停止します（例：「no translation for dateadd()」）。

- オペランドは種類（TEXT、NUMBER、UNKNOWN）、NULLになり得るか、整数かを保持します。`+ - * / %` は両辺にNUMBERを必要とし、`||` とSQL Serverの文字列 `+` はTEXTを必要とします。括弧なしで混在させると変換を停止します。
- 製品の特性は `DefaultExpressionSupport` のメソッドです。`currentUser`、`concatenate(operands, ignoreNull)`（移行先が実際にNULLを無視するかを返す）、`pipesConcatenate`、`pipesIgnoreNull`、`plusConcatenatesText`、`concatFunctionIgnoresNull`、`emptyStringIsNull`、`characterLengthFunction`、`lengthCountsBytes`、`substringFunction`、`ceilingFunction`、`roundNeedsDigits`、`modulo`、`integerDivisionTruncates`、`expressionDefault`（MySQLとSQLiteでは式を括弧で囲む）。
- 関数カタログ：現在のユーザー（`suser_sname`、`current_user`、`user`など）、UPPER、LOWER、TRIM、LTRIM、RTRIM、REPLACE、SUBSTRING/SUBSTR、LEN/LENGTH/CHAR_LENGTH、COALESCE（ISNULL、IFNULL、NVL）、ABS、FLOOR、CEILING/CEIL、ROUND、MOD、CONCAT。ジョブの関数マッピングは式のどの位置でも呼び出しの名前を変更し、結果をMAPPED（UNCHECKED）にします。
- 動作の差分は新しい種類FUNCTION_SEMANTICS（WARNING、変換）で報告します。対象はユーザー名、連結のNULLオペランド、LENの末尾空白、MySQL LENGTHのバイト数、整数除算、ISNULLの結果型、Oracleの `''` です。差分がなければCONVERTED_EXACT、あればCONVERTED_APPROXIMATEとなり、`strict` と `differences` はほかと同様に適用します。
- MySQL 8のCOLUMN_DEFAULTは式のデフォルト内の引用符とバックスラッシュをエスケープします。`MySqlColumn800Reader` はそれを解除するようになり、同一製品のDDLも有効になります。`_utf8mb4'…'` の導入子は文字列リテラルとして読み取ります。

第2段階、日付演算（2026-12-01）：

- カタログ関数やキーワードではない項は `sourceSupport.parse` に渡します。CurrentTimeは列全体のDEFAULTと同じ `temporal()` で対象列向けに変換し、その差分と診断を複合式の結果に加えます。候補がなければ、時間変換の検出メッセージで変換を停止します。
- 新しいオペランドの種類はTEMPORAL（対象列のTemporalKind）とINTERVAL（単位と量の組のリスト）です。読み取り対象は `DATEADD(unit, n, t)`（DATEADDの `m` は月、intervalテキストでは分）、`INTERVAL '30 days'`、`INTERVAL '30' DAY(3)`、`INTERVAL 30 DAY`、PostgreSQLの `'1 day 02:30:00'::interval`、`DATE_ADD`/`DATE_SUB`/`ADDDATE`/`SUBDATE`、`ADD_MONTHS`、および `numberAddsDays()` が真の場合の `t ± n`（SQL Server、PostgreSQL、Oracle。MySQLの `now() + 1` は数値演算なので停止）です。四半期は3か月、週は7日とします。ミリ秒とMySQLの複合単位は停止します。
- 出力には各部分で `DefaultExpressionSupport.dateAdd(sql, kind, unit, amount)` を使います。既定は `t ± INTERVAL 'n' UNIT`、SQL Serverは `DATEADD`、PostgreSQLのDATEに対する整数日は数値、それ以外の単位はdateにキャストし直します。MySQLは `INTERVAL n UNIT`、Oracleは桁数以上のpを持つ `INTERVAL 'n' UNIT(p)` と月・年に対する `ADD_MONTHS` を使います。SQLiteには候補がありません。
- Oracleの `addMonthsKeepsMonthEnd()` と移行元のADD_MONTHSの違いはFUNCTION_SEMANTICSとして記録します。
- 実DBで検証済み：SQL Server → PostgreSQL、MySQL → PostgreSQL、Oracle → PostgreSQL、SQL Serverの定義 → MySQL 8.4およびOracle 23。

未対応（DATEDIFF とキャストは 2026-12-06 に追加）：日・月・年以外の DATEDIFF 単位、PostgreSQL の日付以外の日付・時刻同士の差、結果型の異なる CASE、および現在の日付を日時列に保存する日付演算（項に DEFAULT_DATE_IN_DATETIME を適用）。

CHECK 条件（2026-12-04）：異種製品間の CREATE_MISSING は条件をそのままコピーしていたため、SQL Server → PostgreSQL/MySQL（`len()`）、PostgreSQL → SQL Server（`= ANY (ARRAY[...])`、`~~`、`::bpchar`）はレビュー指摘なしに CREATE TABLE で失敗していました。

- `DefaultExpressionRewriter.rewriteCondition` は式文法に条件文法を追加します。OR、AND、NOT、比較（`= <> != < > <= >=`）、IS [NOT] NULL、[NOT] IN、[NOT] BETWEEN、[NOT] LIKE [ESCAPE]、PostgreSQL の `~~` / `!~~`、`= ANY` / `<> ALL (ARRAY[...])` を扱います。配列は一つの角括弧トークンとして再トークン化し、括弧は条件として解析します。列を移行先の列に解決して `Dialect.quote` で引用し、型から種類を取得します。リテラルは VARCHAR 列を使います。boolean と 0/1・TRUE/FALSE の比較は `booleanLiteral` を使い、AND/OR の裸の boolean 列は `column = TRUE` にします。
- 差分の記録：条件ごとのテキスト照合、SQL Server の LIKE `[...]`（`likeCharacterClasses()`）、および式の差分。
- `CheckConditionMigration.convert` は同一製品なら変更しません。`equivalent` は IN をソート済み OR 等価比較、BETWEEN を二つの比較、OR 項をソートした比較形にし、括弧・空白・大文字小文字を除去します。
- transfer は DEFAULT 変換後、再マッピングしたテーブルの表・列 CHECK に `TransferCheckConversions.apply` を適用します。未解決は DDL から除去して `[SCHEMA_CHECK_UNRESOLVED]`、動作差は `[SCHEMA_CHECK_CONVERTED]` とし、互換性ポリシーに従います。異種製品の APPLY_DIFFERENCES は `keepEquivalentChecks` を呼び、再レビューで変更を計画しません。
- 実 DB 検証：SQL Server → PostgreSQL と MySQL 8.4（違反行を制約が拒否）、PostgreSQL → SQL Server、2回目の APPLY_DIFFERENCES で CHECK 文なし。

トリガー（2026-12-06）：変換しません。`TransferDependentObjects.describe` はタイミング・イベント、行単位か文単位か（SQL Server の表トリガーは文単位。下記修正前の Schema ファイルは ROW の可能性あり）、PostgreSQL が呼ぶ関数、本体の書き込み先テーブル（INSERT INTO、UPDATE、DELETE FROM、MERGE INTO。転送対象外も明示）、異種製品間での SQL Server の inserted/deleted 使用と MySQL に文単位トリガーがないことを記述します。

SQL Server トリガー（2026-12-06）：`SqlServer2005TriggerReader` は表トリガーを ROW としていたため STATEMENT に修正しました。`SqlServer2005CreateTriggerFactory` は SQL Server が拒否する `FOR EACH ROW` を出力し、本体の前の `AS` がなかったため `AS` を出力します。`SqlServerUtils
.getTriggerStatement` は最後の `CREATE` の後や名前（`trg_ascii`）中の `AS` から本体を始めていたため、`CREATE
... TRIGGER` 後の最初の `AS` 単語を使います。SQL Server 2022 の `SqlServer2022MetadataReaderTest
.triggerRoundTrip` で読み取り・削除・生成 SQL による再作成と2行の INSERT を検証しました。`TriggerRoundTripTest` は PostgreSQL 17、MySQL 8.4、MariaDB 11.8、SQL Server 2022、Oracle 23 で、行・文単位、BEFORE/AFTER/INSTEAD OF、INSERT/UPDATE/DELETE、複数文の本体と WHEN 条件を同様に検証します。他製品の変更は不要でした。

ビューの集合演算とサブクエリ（2026-12-11）：`ViewQueryMigration` は UNION/INTERSECT/EXCEPT/MINUS の各分岐を個別に変換し、句の中の各 `(SELECT ...)` を、書き換え処理が値・IN リスト・`EXISTS (...)` として読むプレースホルダに置き換えます。その後、外側の名前を見える状態でサブクエリを変換し（相関サブクエリ）、元の位置に戻します。単独の被演算子だった場合は括弧で囲みます。式に名前が必要なのはビュー自身の選択リストだけです。`cond IS [NOT] TRUE/FALSE`（MySQL は NOT EXISTS をこの形で保存します）は、移行先が対応していれば（`supportsBooleanTests`：PostgreSQL、MySQL）そのまま残し、それ以外では条件または NOT として書きます。条件が EXISTS でなければその旨を記録します。実データベースで検証済み：UNION ALL、スカラーサブクエリ、相関 EXISTS を含む SQL Server のビューを PostgreSQL 17 に作成。同じことを PostgreSQL から MySQL 8.4 へ、さらに MySQL が保存した定義から PostgreSQL へ戻す方向でも確認しました。

OracleのCLOBバインドとパーティションのクエリ数（2026-12-12）：共通のCLOB／NCLOBハンドラーは文字列を`setObject(value, Types.CLOB)`でバインドしていましたが、Oracle 23.26ドライバーはORA-17004で拒否します。`OracleTextLobHandler`は文字ストリームをバインドし、`OracleBulkUpsertTest.sustainsChunkedLobAndDuplicateLoad`が再び成功するようになりました。`OracleMetadataAuditAssertions`では期待値9件に対して10件のクエリを数えていました。表のクエリがパーティション圧縮の取得にALL_PART_TABLESを結合するようになったためです。表が1件でも複数でもクエリ数は変わらず、期待値だけを変更しました。

Oracleを移行先にする転送（2026-12-12）：Oracle接続はカタログを返さないため、データジョブの`targetTable`は`SCHEMA.table`になっていました。`BulkMigrationJobConfigurationResolver`がこれを移行元表のカタログ（PostgreSQLのデータベース名）で補完した結果、移行先表が見つからず、Oracleへの転送はすべてコピー時に失敗していました。現在はカタログのない移行先を`.SCHEMA.table`として書き、Resolverはカタログなしと解釈します。`BulkMigrationTargetValidator`は`getIndexInfo`に正確な統計を要求していましたが、Oracleドライバーが引用しない名前でANALYZEを実行し、小文字の名前では失敗し、統計も書き換えていました。現在は概算統計を要求します。`TransferEmptyStrings`は、移行先の`emptyStringIsNull`が有効で移行元では無効の場合、データジョブの書き出し時に可変長文字列列ごとの`''`を数えます。SQL Serverでは`DATALENGTH`、PostgreSQL／MySQLでは`CHAR_LENGTH`を使い、`[DATA_EMPTY_STRING]`で報告します。空文字列を含むNULL可の列には`value == '' ? null : value`という列変換を付けます。コピーはNULLを書き込み、変換後の移行元を比較する検証では、その列だけ`''`とNULLを等しいものとして扱います。NOT NULL列、主キー列、既に変換がある列は互換性ポリシーに従って報告します。実DB検証（`OracleSemanticsTransferTest`）では、PostgreSQLからOracle 23への転送と検証が完了し、NOT NULL列の`''`は報告どおりコピーに失敗すること、NULL可の列ではNULLとしてコピーされ転送・検証が完了することを確認しました。SQL Serverの`N''`は数えますが`N'  '`は数えず、Oracleの時刻付き`DATE`からPostgreSQLへは時刻を保持してタイムスタンプとして転送します。

定義が変わったトリガー・ビュー・ルーチン（2026-12-12）：変更された`Trigger`、`View`、`Function`、`Procedure`にALTERが登録されていない場合、`SimpleSqlFactoryRegistry`は空のFactoryを返していました。そのためSQL Server、MySQL、H2などでは、`generateDiffSql`とコレクション／スキーマ差分が、定義の変更に対して何も出力しませんでした。現在の`replacedOnChange`は、CREATEとDROPが登録されていれば`ReplaceDefinitionSqlFactory`（元のオブジェクトのDROPと移行先のCREATE）を返します。`SqlServerReplaceDefinitionSqlFactory`は2016 SP1以降で単一の`CREATE OR ALTER`を出力します。独自のALTERを持つDialect（Oracle、DB2、Firebird、PostgreSQLのルーチン）は変更していません。PostgreSQLのDROP TRIGGERは、サーバーが拒否する`DROP TRIGGER schema.name`になっていたため、`PostgresDropTriggerFactory`が`DROP TRIGGER name ON schema.table`を出力するようにしました。`ChangedDefinitionTest`でSQL Server 2022（ビュー、トリガー、関数、プロシージャをCREATE OR ALTER）、MySQL 8.4（4種類をDROPとCREATE）、PostgreSQL 17（ビューとトリガー）を検証しました。変更前後のオブジェクトを読み、元の状態に戻してから生成SQLを実行し、新しい動作を確認しています。古いSchema XMLでROWと記録されたSQL Serverトリガーは、そのまま保持します（まだ利用されていません）。

SQL Server の列照合順序（2026-12-11）：`columns2008.sql`、`columns2016.sql`、`columns2025.sql` は `collation_name AS collation` と別名を付けていましたが、`SqlServer2000ColumnReader` は `collation_name` を読むため、SQL Server 2008 以降の列の照合順序が読まれていませんでした（2005 と型の列は正しく読まれていました）。現在は読み取ります。異種製品間では `TransferCheckConversions.collations` が計画した表から列と表の照合順序・文字セットを除き（除かないと MySQL に `COLLATE Japanese_CI_AS` が渡りエラー 1273 で失敗します）、`[SCHEMA_COLLATION]` を報告します。最も多い照合順序と異なる列を名前で示します（`compatibility` なので、ERROR ポリシーではそれらで停止します）。`keepTargetDetails` は、計画が空のままにした既存の移行先の照合順序を保持します。SQL Server 2022 で検証済み：テンポラル表の `varchar COLLATE Japanese_CI_AS
NOT NULL` 列を生成した ALTER で拡張し、別の列を NULL 許可に変更。現行表と履歴表の照合順序と NULL 可否は保たれ、バージョン管理も有効のままでした。`SqlServerSqlBuilder.collateDefinition` は、CREATE TABLE と ALTER COLUMN で文字列列の `COLLATE` を書くようになりました（書かないと SQL Server は列をデータベース既定に戻します）。既知のカタログのデータベース既定と同じ照合順序は省きます。転送元スキーマのようにカタログがない場合はすべての照合順序を書くため、SQL Server 同士では元の照合順序をそのまま保ちます。生成した CREATE で表を削除・再作成して SQL Server 2022 で検証しました。

依存ルーチン（2026-12-11）：`TransferDependentObjects` は元のプロシージャと関数も読み取り（本体のため `getAllFull`）、文または定義が転送対象表を参照するものを `[SCHEMA_DEPENDENT_OBJECT]` として列挙します。使用する表、言語、書き込み先の表（トリガーの `WRITES` パターン。転送対象外は明示）、それを `EXECUTE FUNCTION|PROCEDURE` するトリガーを示します。ルーチンは変換しません。検証済み：SQL Server のプロシージャと関数、PostgreSQL の plpgsql 関数。転送対象表を参照しないルーチンは列挙されません。

ビューのクエリ（2026-12-06）：

- `ViewQueryMigration.convert` は SELECT を句と FROM 参照に分割し、`DefaultExpressionRewriter.rewriteQueryPart` で式・条件を変換します。`alias.column` と `schema.table.column`（スキーマは除去）、クエリ専用の COUNT/SUM/AVG/MIN/MAX（整数 AVG は差分を記録）を扱います。`::type` は既知の複数語型名だけを読むため `'big'::text ELSE` を解析できます。
- `TransferDependentObjects` は各 `[SCHEMA_DEPENDENT_OBJECT]` ビューに提案を追加します。列付きで読む（`getAllFull`）ため、ビューを読むビューも変換できます。
- `ReaderUtils.getViewStatement`（SQL Server、Sybase）は最後の `AS` で切っていたため `COUNT(*) AS n` や `FROM t AS a` のクエリを失っていました。ビュー名後の最初の `AS` で切るようにしました。
- 実 DB 検証：SQL Server の WHERE、ISNULL と CASE を含む GROUP BY、ビューを読むビューを PostgreSQL 17 に作成。PostgreSQL → MySQL 8.4 と MySQL → PostgreSQL でも移行元と同じ結果を確認。Oracle 23 の `OracleExpressionMigrationTest` では SQL Server の ISNULL、CASE、LEN、GROUP BY/HAVING を Oracle に、Oracle から読んだ NVL、DECODE、NVL2 を PostgreSQL に作成しました。SQL Server の小文字名は Oracle で、Oracle の大文字名は PostgreSQL で引用し、転送の名前の大文字小文字を保持します。

NULL 関数（2026-12-06）：

- `nullif` は保持し、Oracle の `nvl2` と `decode` は CASE にします。`decode` の NULL 検索は `IS NULL` にします。列または NULL になり得る検索値は、DECODE が NULL 同士を一致させるため未対応です。COALESCE/ISNULL/IFNULL/NVL は CASE と `resultType` を共有し、異種の引数は未対応、整数と日時の種類は保持します。
- 実 DB の `NullFunctionMigrationTest`：Oracle の NVL2、DECODE、NULLIF を PostgreSQL 17、MySQL 8.4、SQL Server 2022 に、SQL Server の ISNULL、COALESCE、NULLIF を PostgreSQL と MySQL に変換。

CASE と IIF（2026-12-06）：

- `DefaultExpressionRewriter.caseExpression` は検索・単純 `CASE` を読みます。単純形式は `compare` 経由の検索条件にして boolean 比較も変換します。`iif` は `CASE WHEN c THEN a ELSE b END` にします。`caseNode` は共通の結果の種類を使い、NULL と型なし以外で異なる種類は未対応です。
- 実 DB：SQL Server の `CASE`/`IIF` を含む計算列と CHECK を PostgreSQL 17 と MySQL 8.4 に、SQL Server の `DATEDIFF`、`CASE`、`IIF` を含む仮想列・CHECK・DEFAULT を Oracle 23 に変換（`OracleExpressionMigrationTest`）。

日付差とキャスト（2026-12-06）：

- `DefaultExpressionRewriter.datediff` は SQL Server の `DATEDIFF(unit, start,
  end)`（日・月・年）と MySQL の `DATEDIFF(end, start)` を読みます。PostgreSQL の `date - date`（`subtractsDatesToDays`）は日差です。移行先では `DefaultExpressionSupport.dateDiff` で境界数を出力し、未対応なら未解決のままです。ISO 文字列オペランドは `dateLiteral`（SQL Server は `CAST('...' AS date)`、他は `DATE '...'`）にし、`DATE '...'` は日付として読みます。
- 日時から `date` へのキャスト（`::date`、`CAST`/`CONVERT`）は `castToDate`（Oracle は `TRUNC`）にします。現在日時のキャストは引き続き一つの日時項（`CONVERT(date, GETDATE())`）として読み、2026-12-05 のキャスト対応による不具合を解消しました。
- DEFAULT のキャストは移行先の型名（`CheckConditionMigration.typeWriter`）を使います。日時以外の列の DEFAULT 内にある現在日時（int 列の `DATEDIFF(day, '2000-01-01', GETDATE())`）も独立した種類の値として変換します。
- 実 DB：SQL Server の `DATEDIFF` を含む計算列・CHECK・DEFAULT を PostgreSQL 17 と MySQL 8.4 に、PostgreSQL の `date - date` を SQL Server に変換。

異種製品間の計算列（2026-12-05）：

- `DefaultExpressionRewriter` の値モード `rewriteValue`（`CheckConditionMigration.convertValue` が使用）は `CAST(x AS type)`、SQL Server の `CONVERT(type, x)`（style 引数は未対応）、MySQL の `CONVERT(x, type)`（`USING` は未対応）、`::` キャストを読みます。`DefaultExpressionSupport.castType`（MySQL は `CHAR(n)`、`DECIMAL(p, s)`、`SIGNED`）または移行先の型定義で出力します。長さなしの文字列キャストは移行元の `defaultCastLength`（SQL Server は30）を使います。
- `TransferCheckConversions.apply` は計算式を変換します。変換不能なら式を除去して通常列（`[SCHEMA_COMPUTED_UNRESOLVED]`）にし、`TransferJobPreparationService` / `TransferFileImportService` がバルクタスクの `writeComputedColumns` に列挙して値をコピー・検証します。以前はコピーをスキップして NULL にしていました。`Dialect.supportsVirtualGeneratedColumns()`（PostgreSQL 18 未満は false）は仮想列を STORED にします。
- `unboundedDecimals` は精度未指定の DECIMAL/NUMERIC に、固定の既定値（MySQL の `NUMERIC(0,0)`、SQL Server の `(18,0)`）を出力する移行先の最大精度（MySQL 65,30、SQL Server 38,19）を与え、`[SCHEMA_NUMERIC_PRECISION]` を記録します。`Dialect.declaresComputedColumnType()`（SQL Server は false）は式から型が決まる計算列の型を出力しません。SQL Server のバルクコピーは拒否される精度0でなく、精度38・スケール19を送ります。
- 実 DB：SQL Server → PostgreSQL 17 と MySQL 8.4、PostgreSQL → SQL Server と MySQL で、コピー行と新規 INSERT 行を確認。


未実装：トリガーなど、ほかのオブジェクト内の式と、列を省略する経路のREQUIRES_DEFAULT影響判定です（現在の転送にはその経路はありません）。PostgreSQLのDATE候補には、意味が同じである既存の `getCurrentDateFunction()` のテキストではなく、`CURRENT_DATE` を使用します。

マッピングされた列名と索引述語（2026-12-05）：

- `ExpressionIdentifiers.rename(sql, renames, quote)` は名前変更された列の識別子を置換します（`(` または `.` の前は除外）。ほかは保持し、解析不能なら `null` を返します。`TransferNameMappingProjection` は表・列 CHECK、計算式、索引 WHERE に移行元の引用方式を適用します。
- `CheckConditionMigration.convertIndexPredicate` は索引述語を変換します。呼び出し・演算・現在ユーザー/時刻で立つ `computed` フラグにより、`indexPredicateAllowsExpressions()` が false の移行先（SQL Server）では失敗します。
- `Dialect.supportsPartialIndexes()`（PostgreSQL、SQL Server 2008+、バージョン別 SQLite）が false なら、`TransferCheckConversions` は一意索引を除外（`[SCHEMA_INDEX_PREDICATE_UNRESOLVED]`）、非一意索引の述語を除去（`[SCHEMA_INDEX_PREDICATE_DROPPED]`）します。以前は MySQL などで黙って述語なしに作成していました。

異種製品間の APPLY_DIFFERENCES、両方向（2026-12-05）：

- `keepEquivalentChecks` は計画と `equivalent` な既存索引述語も保持します。以前は SQL Server と PostgreSQL で毎回 DROP INDEX / CREATE INDEX になっていました。
- `keepTargetDetails` は報告された既定値（NOT DEFERRABLE、ASC NULLS LAST / DESC NULLS FIRST）の移行元を PostgreSQL とだけ見なしていました。PostgreSQL が移行先で移行元が別製品でも既存値を保持し、キー・CHECK・索引の再作成を防ぎます（マッピング付き SQL Server → PostgreSQL で検証）。
