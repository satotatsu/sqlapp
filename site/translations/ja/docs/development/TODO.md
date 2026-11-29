# 移行 TODO {#migration-todo}

更新日: 2026-10-26。

## セッションクォートポリシー {#session-quoting-policy}

検証: 17 モジュール全体にわたる 129 の選択されたテストが、失敗、エラー、スキップなしで合格しました。 2 つの実行スコープについては、[検証記録](sql-splitter-review.md#session-policy-verification-2026-10-25) を参照してください。後の DB2 フォローアップでも、完全なテストソース コンパイルとすべての 257 モジュール テストに合格しました。以前のコンパイルの停止は再発しませんでした。

- [x] PostgreSQL: 明示的な初期 `standardConformingStrings` ポリシーを提供します。既存の最新のデフォルト (`true`) を維持し、検出可能な SET/RESET、DISCARD ALL、および関連するまたは不定の set_config 呼び出しを実用的な構成ガイダンスとともに拒否します。
- [x] MySQL / MariaDB: 明示的な初期 `noBackslashEscapes` および `ansiQuotes` フラグを提供します。式の結果やセッション状態を推測する代わりに、実行可能コメントを含む sql_mode の割り当てを拒否します。
- [x] 解析ごとに設定を固定し、スプリッターが再利用されるときに同じポリシーを保持します。共有コールバックには、データベース固有の設定ルールは含まれません。

このスプリッターのレビューでは、未解決の実装項目は残りません。オフライン分割は、SQL 実行エンジンではありません。トランザクション状態を再構築したり、ルーチンまたは動的 SQL に隠されたセッション効果を推測したりしません。呼び出し元は、各固定モード セグメントに対して実際の初期引用ポリシーを提供する必要があります。コマンド/GUI プレビューでは、文書化されたデフォルトが使用されます。高度な初期ポリシーはDialectスプリッターで利用できます。 [方針と事例](sql-splitter-review.md#fixed-session-quoting-policy)を参照してください。

すべての 17 レビュー済みモジュールの完全なスイートが合格しました: 前回の DB2 実行を含む 5,245 テストで、失敗、エラー、スキップはありません。 [フルスイート検証記録](sql-splitter-review.md#full-module-suite-verification-2026-10-26)を参照してください。外部データベース検証は実行されないままであり、そのターゲットと動作に対して明示的な承認が必要です。

## SQLスプリッター工事完了 {#completed-sql-splitter-work}

最終フォローアップ検証: 17 モジュール全体にわたる 122 の選択されたテストが、失敗、エラー、スキップなしで合格しました。正確な範囲、中間障害、残りの制限については、[検証記録](sql-splitter-review.md#additional-dialect-verification-2026-10-25) を参照してください。

- [x] 共有トークナイザー内のインライン コメントと二重引用符で囲まれたトークンを保護します。
- [x] SQL Server / Sybase: 文字列、引用符で囲まれた識別子、ネストされたコメント内の GO を無視します。 GO の繰り返しを保持し、スプリッターが再利用されるときに状態をリセットします。
- [x] MySQL / MariaDB: バッククォート識別子、デフォルト モードのエスケープ文字列、および DELIMITER ディレクティブを保護します。
- [x] HSQLDB: 共有トークナイザーを通じて引用符で囲まれた識別子とインライン コメントを保護します。
- [x] Oracle: 匿名ブロック リテラル内のスラッシュ行を含む、q/Q および nq/NQ の代替引用符を保護し、終了区切り文字の欠落を報告します。
- [x] H2: 通常の SQL および ALIAS ボディ内のドルで囲まれたリテラルを保護します。
- [x] SAP HANA: パラメーター、ネストされた BEGIN、IF、WHILE、FOR、および CASE 構造、引用符、コメントを含む、匿名の DO ブロックをまとめて保持します。欠落しているブロックの端を拒否します。


- [x] SQL ステートメントが隣接している場合 (複数文字の区切り文字を含む)、区切り文字の後の最初の文字を消費する共有トークナイザーを修正しました。
- [x] コア、MySQL、DB2、Firebird、H2 に隣接ステートメント回帰テストを追加します。
- [x] 他のDialect境界戦略を確認し、選択したスプリッター、PostgreSQL リゾルバー、コマンド インスペクション、および Swing プレビュー テストを実行します。54 は初期検証に合格しました。
- [x] Swing README を更新し、互換性境界、検証コマンド、および残りの制限を [レビュー記録](sql-splitter-review.md) に記録します。

## PostgreSQL 匿名 DO ブロック分割 {#postgresql-anonymous-do-block-splitting}

- [x] 共有 PostgreSQL SQL スプリッター内の匿名 `DO` ブロックを修正します。

複製、現在 [`MigrationSqlInspectionTest`](../../sqlapp-command/src/test/java/com/sqlapp/data/db/command/migration/schema/MigrationSqlInspectionTest.java) によってチェックされています:

```sql
DO $$ BEGIN PERFORM 1; PERFORM 2; END $$;
SELECT 3;
```

固定スプリッターは 2 つの SQL 部分、つまり 1 つの完全な `DO` ブロックとそれに続く `SELECT 3` を返します。これは、オフライン エディターの境界プレビューと、同じDialectスプリッターを使用するコマンド/プランニング パスに影響します。現在、プレビューではその出力が公開されています。検証や実行の承認ではありません。

実装場所：[`PostgresSqlSplitter`](../../sqlapp-core-postgres/src/main/java/com/sqlapp/data/db/dialect/postgres/util/PostgresSqlSplitter.java)。共有Dialectの実装では、特殊なケースの CREATE FUNCTION ではなく、ドル引用符を含む引用符で囲まれたトークンが認識されるようになりました。バージョン境界およびその他のDialectについては、[スプリッターのレビュー](sql-splitter-review.md) を参照してください。

回帰カバレッジ:

- `$$` とタグ付けされた `$body$` 本体、オプションの言語句、および隣接する SQL。
- 内部セミコロン、ネストされたブロック、引用符で囲まれた文字列およびコメント。
- 通常の文字列/コメント内のドルのようなテキスト、および終了タグの欠落。
- 既存の `CREATE FUNCTION` の動作とサポートされている古いDialectの解決。
- コマンド検査テストでは、修正された境界カウントがアサートされます。廃止された Swing README の制限は削除されました。
- パーサーのみの回帰テストは、実際のデータベースを必要とするテストとは分離されたままになります。

初期検証: すべての 54 で選択されたパーサー、リゾルバー、コマンド、およびプレビュー テストに合格しました。コマンドと未実行のスコープについては、[レビュー記録](sql-splitter-review.md#initial-verification-2026-10-25) を参照してください。外部データベースは使用されませんでした。

## 複雑な列にアクセスする {#access-complex-columns}

- [ ] Access の複雑な列 (添付ファイル、複数値、バージョン履歴) を子テーブルに展開します。名前変更の動作を確認するために、Microsoft Access サンプル ファイルをブロックしました。 [複雑な列にアクセスする](access-complex-columns.md)を参照してください。
