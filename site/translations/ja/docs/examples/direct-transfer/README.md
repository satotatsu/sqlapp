# 直接転送の例 {#direct-transfer-example}

プラグインでサポートされている Java 25 および Gradle バージョンを使用してください。構成されたリポジトリで利用可能な sqlapp Dialect座標と JDBC ドライバー座標に一致する、`transferDatabase` を含むプラグイン ビルドを提供します。ここでは、公開されたリリースまたはドライバーのバージョンは想定されていません。 `build.gradle` によって参照される SOURCE/TARGET JDBC URL、USER、および PASSWORD 環境変数を設定します。 `transfer.yaml` を認定された使い捨てテーブルに合わせて調整します。例の REQUIRE_EXISTING モードでは、既存の空のターゲットが必要です。選択されていないテーブルを準備するには、確認する前に `schemaMode: CREATE_MISSING` を設定し、生成された Schema プランを検査し、実行に新しいジョブ フィンガープリントを使用します。ターゲット スキーマの名前空間が存在する必要があります。

スキーマのみの転送の場合は、`schema-only.yaml` を編集してテーブルを選択し、以下のレビュー コマンドと実行コマンドの両方で `-PtransferJob=schema-only.yaml` を使用します。これは、移行先のDialectを使用するさまざまなソース/ターゲット製品をサポートし、主キーを必要とせず、行をコピーせずに欠落しているテーブル、制約、インデックスを作成します。既存のテーブルは警告とともにスキップされ、その定義と行は保持されます。ターゲット スキーマはすでに存在している必要があります。ビュー、独立したシーケンス、ルーチン、トリガーはコピーされません。スコープ/ベンダーの警告と生成された DDL を確認してください。 DDL の完了をデータベースの完全な同等性として解釈しないでください。

オプションの既存テーブルの変更の場合は、レビュー コマンドと実行コマンドの両方で `-PtransferJob=schema-differences.yaml` を使用します。このジョブは `schemaMode: APPLY_DIFFERENCES` を使用します。 CREATE/ALTER/DROP SQL と警告を調べます。削除、タイプ/絞り込みの変更、制約/インデックスの置換、および生成されたターゲット データの準備には、`allowDestructiveSchemaChanges: true` が必要です。実行する前に保存して再度確認し、新しいピンを取得します。ソース行は転送されません。障害発生後も部分的な変更が残る場合があり、自動リセット、ロールバック、またはデータ復元は行われません。サポートされていない変更は、手動作業が必要な未解決の警告です。

スキーマのみの名前変更の場合は、キャプチャされたソース識別子に合わせて `schema-only-mapped.yaml` と `name-mapping.yaml` を調整し、両方のコマンドで `-PtransferJob=schema-only-mapped.yaml` を使用します。 PK/FK/index 参照は、マップされた名前の後に続きます。ソースの SQL 式はそのまま残りますが、警告が表示されます。生成された SQL を確認します。両方のファイルを一緒に保管してください。マッピング パスは元のジョブ フォルダーから解決されます。同じ名前マッピングで直接コピーするには、両方のコマンドで `-PtransferJob=direct-mapped.yaml` を使用します。使用可能な NOT NULL 主キーはキー付きパスを選択します。他のダイレクトテーブルはフルスキャン INSERT を使用します。マップされたターゲットは空で互換性がある (または CREATE_MISSING と存在しない) 必要があり、コピーされたデータはデフォルトで検証されます。 CSV 名前マッピングは引き続きサポートされません。

オプションの新しいターゲット専用 ID PK を備えたキーレス INSERT の場合、`keyless-insert.yaml` を調整し、両方のコマンドで `-PtransferJob=keyless-insert.yaml` を使用します。重複行/NULL は保持され、検証ではハッシュ マルチセットが比較されます。 MERGE、再開およびキーベースの修復は利用できません。追加の列なしでキーレス ターゲットを作成するには、代わりに `CREATE_MISSING` を選択します。

レビューのみ:

```text
gradle transferDatabase -PsqlappVersion=<version> -PsourceDialect=<dialect-coordinates> -PsourceDriver=<driver-coordinates>
```

異なるエンドポイントの場合は、`-PtargetDialect=<coordinates>` と `-PtargetDriver=<coordinates>` を追加します。 `transfer-review.json`、警告、および解決されたターゲットを検査します。その `review.prepared.job.fingerprint` はコンフィギュレーション ピンです。同じジョブバイトを保持し、明示的に実行します。

```text
gradle transferDatabase -PsqlappVersion=<version> -PsourceDialect=<dialect-coordinates> -PsourceDriver=<driver-coordinates> -Pexecute=true -PconfigurationFingerprint=<sha256:...>
```

実行すると、保存されたレポートを再生するのではなく、新しいライブ レビューが実行されます。構成ピンは、個別のタスク呼び出しにわたるマッピング ファイルのバイトではなく、ジョブのバイトを対象とします。いずれかのファイルを編集した後、新しいレビューを検査します。各レビュー/実行操作内で、元のマッピング フィンガープリントとキャプチャされたマッピング フィンガープリントがチェックされ、変更がそのレビューを無効にします。故障時も含め、`transfer-result.json` を検査してください。以前にコミットされた行と作成されたオブジェクトが残る場合があります。自動リセットや再生は実行されません。資格情報とドライバーは両方とも実行時の入力です。ソース/ターゲット DataSources はデフォルトでコマンド所有です。スタンドアロン Java 呼び出し元は、共有プールに `closeDataSource=false` を設定できます。

TestKit フィクスチャは、埋め込まれた HSQL ファイル データベースに対して同等のタスク ワイヤリングを別の実行でテストします。この環境ベースの例は、外部データベースに対して実行されていません。プロパティ、互換性ポリシー、現在の境界、およびコンパニオン プロジェクトの統合に関する注意事項については、[タスクガイド](../../gradle-plugin/direct-transfer.md) を参照してください。
