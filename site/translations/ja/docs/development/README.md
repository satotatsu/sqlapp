# 開発と検証 {#development-and-verification}

AIを使う場合は、[読む順番と実装・テスト対応表](ai-guide.md)から必要な情報を選んでください。

[ドキュメント一覧](../README.md)

 | 目標 | ガイド | 
|---|---|
 | モジュールと依存関係の方向を理解する | [建築](architecture.md) | 
| 合意済みの決定と1.0までの互換性方針を確認する | [設計方針](design-principles.md) |
 | Java 25 をセットアップし、重点的なチェックを実行する | [構築とテスト](build-and-test.md) |
 | ドキュメントのリンクとナビゲーションをオフラインで確認する | [書類のチェック](build-and-test.md#documentation-checks) | 
 | 生成された製品プレビューを更新する | [デモのプレビュー](build-and-test.md#refresh-readme-demo-previews) | 
 | コピーされた HTML および SVG ナビゲーションを確認します | [生成されたチェック例](build-and-test.md#check-the-saved-gradle-html-example) | 
 | 計画された作業を確認する | [ロードマップ](roadmap.md) | 
| SQLファーストな永続化の再利用と提案APIを確認する | [sqlapp-jdbc仕様](sqlapp-jdbc-spec.md) |
 | 移行 UX とマッピングの優先順位を確認する | [データ移行計画](data-migration-plan.md) | 
 | SELECT で定義されたモデル設計とフォローアップ作業のレビュー | [移行モデルの設計](migration-models-design.md) | 
| sqlapp Transformの要件と段階的な実装範囲を確認する | [sqlapp Transform仕様](sqlapp-transform-spec.md) |
 | Dialectの実装と検証を続ける | [Dialect強化継続](dialect-enhancement-continuation.md) | 
 | 共有 SQL 生成の修正と検証の制限を確認する | [SQL世代のレビュー](sql-generation-review.md) | 
 | データ型の解像度、範囲、および実際のエンジンの再現を検証する | [Dialect データ型](dialect-data-types.md) | 
 | タイムゾーン値の処理とZonedDateTimeメモを確認してください。 | [タイムゾーンの値](time-zone-values.md) | 
| 分析用DBの制約・入れ子型・ストレージのメタデータを理解する | [分析用Schemaメタデータ](analytical-schema.md) |
 | PostgreSQL 専用スキーマ オブジェクトの読み取りと再作成 | [PostgreSQL スキーマ オブジェクト](postgresql-schema-objects.md) | 
 | Firebird メタデータ、バージョン境界、および DDL の再作成を確認する | [Firebird Dialectのカバレッジ](firebird-dialect-parity.md) | 
 | MySQL メタデータ、DDL/DML カバレッジ、および残りのギャップを比較します。 | [MySQL Dialectの比較](mysql-dialect-parity.md) | 
 | ネイティブ MySQL/MariaDB DDL のスナップショットを作成し、保存されたコンテキストを使用して再作成します | [MySQL ネイティブ 再作成](mysql-native-recreation.md) | 
 | Oracle メタデータ、DDL の対象範囲、および残りの制限事項を確認する | [Oracle Dialectのカバレッジ](oracle-dialect-parity.md) | 
 | SQLite スキーマ オブジェクトの読み取りと再作成 | [SQLite スキーマ オブジェクト](sqlite-schema-objects.md) | 
 | H2 メタデータ、DDL/DML、およびネイティブ実行カバレッジを確認する | [H2 Dialectのカバレッジ](h2-dialect-parity.md) | 
 | HSQLDB メタデータと DDL の再作成を確認する | [HSQLDB Dialectのカバレッジ](hsqldb-dialect-parity.md) | 
 | ソース データベースに対して Oracle 評価を検証する | [Oracle 評価検証](oracle-assessment-verification.md) | 
 | JDBC ツリーの実エンジン テストを確認または再実行する | [JDBC ツリーの検証](jdbc-tree-data-real-db-verification.md) | 
 | 進行中の移行を追跡し、項目を確認する | [移行 TODO](TODO.md) |
| 切り離したパーティションの退避と削除を確認する | [パーティションの引退](partition-retirement.md) |
| デフォルトパーティションからの行の移動の提案を確認する | [デフォルトパーティションの行](partition-default-rows.md) | 
| 式 1 つの RANGE キーのパーティションの保守の提案を確認する | [パーティションの式のキー](partition-expression-keys.md) |
| HOUR と YEAR のパーティションの単位の提案を確認する | [パーティションの単位](partition-intervals.md) |
| MySQL でのパーティションの保守の提案を確認する | [MySQL でのパーティションの保守](partition-mysql.md) |
 | SQL スプリッターの引用とセッション ポリシーを確認する | [SQL スプリッターのレビュー](sql-splitter-review.md) | 
 | 共有ユーティリティの変更と変換ルールを確認する | [共有ユーティリティの動作](utilities.md) | 
 | デフォルト値の移行提案を確認する | [デフォルト値の移行](default-value-migration.md) | 
| ClickHouse 移行先変換の提案を確認 | [ClickHouse 移行先](clickhouse-migration-target.md) |
 | Access の複雑なカラム設計と保留中の検証を確認してください | [複雑な列にアクセスする](access-complex-columns.md) | 
 | Db2 LUW メタデータと DDL の再作成を確認します。 | [Db2 Dialectのカバレッジ](db2-dialect-parity.md) | 
 | Db2 Dialect完了ゲートを確認してください | [Db2 Dialectの完成](db2-dialect-completion.md) | 
 | Db2 / PostgreSQL パリティ監査を確認する | [Db2 / PostgreSQL 監査](db2-postgres-final-audit.md) | 
 | MySQL SQL 生成回帰修正を確認する | [MySQL SQL 生成の修正](mysql-independent-sql-fixes.md) および [ステージ 1 の修正](mysql-stage-one-fixes.md) | 
 | MySQL 一括 UPSERT 一致キーを確認する | [MySQL バルク UPSERT 一致キー](mysql-bulk-upsert-match-keys.md) | 
 | MySQL LOAD DATA 安全性のレビュー | [MySQL LOAD DATA 安全性](mysql-load-data-safety.md) | 

リポジトリ [寄付ルール](../../CONTRIBUTING.md) をフォローします。データベースのバージョン境界と実際のエンジンの証拠については、[互換性マトリックス](../compatibility.md) を参照してください。実際のデータベース テストには、明示的に承認されたターゲットと資格情報が必要です。
