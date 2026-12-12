# Oracle DialectとPostgreSQL Dialectの比較 {#oracle-dialect-compared-with-the-postgresql-dialect}

確認日: 2026-10-15。比較対象はDB固有のSQL構文の数ではなく、共有Schemaモデル、メタデータ読取、DDL再生成、バージョン分離、テストの実装状況。
ソースコード・単体テストと各節に記載したDocker実DBによる確認であり、全Oracleバージョンの実DB互換性は未検証。

日付別の「残件」「未検証」は記録時点の状態であり、後続の実装・Docker検証結果は
[履歴](oracle-dialect-parity-history.md)の2026-10-18／2026-10-19の各節に記載する。基本比較とOracle固有の高度な拡張は区別する。

## 比較結果 {#comparison-results}

### 現在も残る主な制限（2026-10-19） {#main-limitations-that-remain-2026-10-19}

下記は現在の実装で明示的に制限しているOracle固有の拡張であり、後続の日付節で実装済みの
一般的な複合SPLIT／MERGE、圧縮保守や単純IOTまで未対応という意味ではない。
過去の日付節の「未対応」は、その時点の状態として読む。

- 複合HASH親のADD。子HASHのADD／COALESCEとは別の経路。
- 複数のRANGE／LIST子キーを持つ親SPLIT／MERGEのルーティング復元と、有限末尾の子を持つ親MERGE。
  複数列RANGEのADD・単純／IOT SPLIT／MERGEとは別の制限。
- 保守中の任意の個別物理属性編集、親SPLIT／MERGEの混在圧縮、複雑なIOT全体MOVE。
  対応済みの圧縮モード・PCTFREE・表領域変更の範囲は各節とREADMEに記載する。
- 完全DDLとして保存するオブジェクト内部の任意の構造化編集と、custom indextype／Text preference等の
  前提オブジェクトの自動再生成。
- 複数DDLを使う保守計画全体のONLINE保証、自動ロールバック・再開。

実DB検証は各節に明示した所有DockerのOracle23／固定26aiのケースに限定する。
全Oracle版・全オプションの互換性、並行DML負荷・ロック待ち時間を一括して確認したものではない。

### 2026-10-17時点の完了判定と残件の区分 {#completion-criteria-and-classification-of-remaining-work-as-of-2026-10-17}

比較の完了条件は、共有Schemaで扱う基本オブジェクトについて読取・再CREATE・基本ALTER・
版境界・取得権限不足時の挙動を確認し、確認された欠落を修正すること。
Oracle固有構文をすべて構造化して編集可能にすることを、PostgreSQLとの基本比較の
完了条件に追加し続けない。過去の「残件」はOracle固有の高度な拡張も含んでいる。

- 基本経路の確定不具合: 今回、通常CREATE TABLEのpartition生成呼出し欠落、
  LISTのVALUES IN、空のsubpartition括弧、HASH子個数の欠落を修正した。
- 高度な拡張として未対応: 複合HASH親ADD、複合SPLIT/MERGE、高度な物理属性編集、
  複雑なIOT MOVE、opaque DDL内部の構造化編集、LISTの複数キー・式の差分保守。
- 前提モデルの設計が必要: custom indextype/Text preference等の自動再生成。
  INDEXTYPE等の共通表現・依存順・共有前提の重複処理を含むため、通常の索引DDL再生成とは区別する。
- 検証上の残件: 実Oracleでの取得→CREATE/ALTER往復。外部DB接続は未承認であり実施していない。

単体テスト成功だけで全体同等性を認定しない。追加する構文数ではなく、基本経路の
確認結果と具体的な未対応範囲を完了報告の基準とする。

| 領域 | Oracleの実装状況と今回の確認 |
| --- | --- |
| バージョン解決 | `OracleDialectResolver`に旧版～26aiの分岐がある。26aiの`23.26`境界は既存実装を維持。 |
| テーブル・列・制約・索引 | 専用ReaderとSQL Factoryがある。11g/12c/23aiの差分Reader、索引・パーティションの一括補完処理を確認。存在確認であり全オプションの同等性を認定するものではない。 |
| ビュー・マテリアライズドビュー | 23ai/26aiのduality view補完、MviewのCREATE／REFRESHと基本設定、10g以降の完全DDL保持に対応。高度な設定の構造化編集と実DB検証は残る。 |
| シーケンス | 共通Schemaモデルを使用し、18c以降のscale/session用クエリを分離。既存単体テストあり。 |
| 関数・プロシージャ | PostgreSQLと同様に再生成情報を保持すべき経路で、Oracleの引数既定値・ヘッダーが失われる問題を修正。 |
| トリガー | PostgreSQLは所有スキーマと定義を保持。Oracleのスキーマ欠落、ヘッダー消失、不正な文レベルトリガーSQL、条件欠落、無効状態の欠落を修正。 |
| Oracle固有オブジェクト | package/type/synonym/db link/dimension等の既存Reader/Factoryあり。PACKAGE／TYPEと各BODYは完全ソースDDLを保持し、ヘッダー・名前付きENDの欠落とCREATEの二重付与を修正。PostgreSQL固有のextension/publication等との件数比較は機能不足の判定に使わない。 |
| bulk処理 | 既存のinsert/upsert/set-based snapshot providerと単体テストあり。今回変更なし。 |
| Domain | 23ai/26aiの単一列・複数列、26aiのFlexible関連付け、完全DDL保持、CREATE／ALTER／DROPの依存順に対応。構造化ALTERはDISPLAY／ORDER・object注釈に限定し、型・制約・完全definitionの変更は明示的に拒否する。 |

## 修正した再生成経路 {#fixed-regeneration-paths}

`OracleFunctionReader`と`OracleProcedureReader`は、既存の一括`ALL_SOURCE`取得結果を
完全な`CREATE OR REPLACE` DDLとして`definition`へ保存する。
`ALL_ARGUMENTS.DEFAULTED`から既定式を復元することはできないため、引数の既定値を
`NULL`と推測しない。代わりに引数の`specifics.DEFAULTED=true`を保持し、正確な式は
ルーチン全体の定義から再生成する。`AUTHID`、SQL macro、名前付きEND等もソースに残る。
ソースが取得できなければ対象名を含む例外で失敗する。

Function/ProcedureのCREATE Factoryは完全なDDLを受け付けるとともに、従来の
`FUNCTION ...` / `PROCEDURE ...`で始まるユーザー定義も引き続き受け付ける。
公開メソッド、モジュール依存、設定形式の変更はない。読み出したSchema XMLでは
これらのルーチンの主な再生成情報が`statement`から`definition`へ移る。
定義内の識別子や引数を変更する場合は定義自体も更新する必要がある。

`OracleTriggerReader`は`OWNER`を設定し、`DESCRIPTION`、`WHEN_CLAUSE`と`TRIGGER_BODY`から完全な
CREATE DDLを保持する。これにより`UPDATE OF`、`REFERENCING`、`WHEN`、複合トリガーや
DBイベントのヘッダーを汎用モデルへ無理に分解せず保存する。定義の取得失敗を明示する。
CREATE Factoryはこの定義を使用し、無効トリガーには後続の`ALTER TRIGGER ... DISABLE`を生成する。
モデルから生成する文レベルトリガーでは`FOR EACH STATEMENT`を生成せず、行レベルの条件は`WHEN`で生成する。
名前変更と有効状態変更はOracle構文に合わせて別々のALTER操作として返す。

すべてOracleの基本Dialectから継承する範囲の変更であり、新しいカタログ列やバージョン固有SQLは追加していない。
オブジェクトごとの追加SELECTもない。

## 検証 {#verification}

- `OracleRoutineRecreationTest`: 基本Dialect、11gR2、19c、21c、23ai、26aiで既定式・AUTHID・名前付きENDの再生成、Schema XML往復、従来形式の定義、ソース欠落。
- `OracleTriggerRecreationTest`: 所有者・ヘッダー・本体・無効状態の保持、Schema XML往復、モデルからの行/文トリガー生成。
- `OracleTriggerFactoryTest`: 既存CREATEと、名前変更→無効化の2操作。
- Java 21、repository Gradle WrapperでOracleモジュール全体の単体テストを実行。
- PostgreSQLモジュールのtestタスクは成功（UP-TO-DATE）。実DBテストは今回実行していない。
- CommandのOracle移行評価関連テストとGradleプラグインのOracle関連テストも成功。

実行コマンド（`--gradle-user-home .gradle-user-home`を各コマンドに指定）:

```powershell
.\gradlew.bat :sqlapp-core-oracle:test
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-core-postgres:test
.\gradlew.bat :sqlapp-command:test --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*'
```

初回のWrapper取得はネットワーク制約で失敗し、許可された再実行で取得した。
追加テストの初回コンパイルでFactory取得メソッド名を修正し、再実行で成功。
利用側テストの短い`*Oracle*`フィルタはWindowsでディレクトリ名へ展開されタスク選択に失敗したため、
完全修飾クラス名のフィルタで再実行して成功した。

高度なdata use case domainのモデル化、duality viewの詳細、権限差による挙動、実DBでのDDL実行を含む
全体の同等性は、この単体テスト結果だけでは確認できない。既存の
`sqlapp-core-dialect-test/src/dockerTest`を使う実DB検証は別途必要。

## 変更履歴 {#change-history}

日付付きの実装・検証の記録は[Oracle DialectとPostgreSQL Dialectの比較: 履歴](oracle-dialect-parity-history.md)に移しました。
各項目は記録した時点の状態で、後の項目で置き換えられている場合があります。

## 過去のOracle仕様参照 {#earlier-oracle-specification-references}

- [ALL_ARGUMENTS](https://docs.oracle.com/en/database/oracle/oracle-database/26/refrn/ALL_ARGUMENTS.html): DEFAULTEDは有無のみ、DEFAULT_VALUEは将来用。
- [ALL_TRIGGERS](https://docs.oracle.com/en/database/oracle/oracle-database/18/refrn/ALL_TRIGGERS.html): DESCRIPTIONは作成文の再構築用、TRIGGER_BODYは本体。
- [ALTER TRIGGER構文](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/img_text/alter_trigger.html): RENAMEとENABLE/DISABLEは別の選択肢。
