# 建築 {#architecture}

[ドキュメント一覧](../README.md) · [セクション一覧](README.md)

sqlapp は、Java 25 および Gradle 9.9.3 マルチプロジェクト データベース ユーティリティです。その中心的な設計上の決定は、共有 Schema モデルがデータベース構造を表すということです。メタデータリーダーはそのモデルにデータを入力し、コマンドはそれを変換または消費し、Dialectはそこからデータベース固有の SQL を生成します。

## モジュールの関係 {#module-relationships}

```mermaid
flowchart TD
    APP[Java application] --> CORE[sqlapp-core]
    APP --> COMMAND[sqlapp-command]
    BUILD[Gradle build] --> PLUGIN[sqlapp-gradle-plugin]

    PLUGIN --> COMMAND
    COMMAND --> CORE
    COMMAND --> ELK[sqlapp-elk-svg]
    ELK --> CORE

    DIALECT[sqlapp-core-db modules] --> CORE
    CORE -. ServiceLoader .-> DIALECT

    TEST[sqlapp-core-test] --> CORE
    DIALECT_TEST[sqlapp-core-dialect-test] --> CORE
    DIALECT_TEST --> COMMAND
    DIALECT_TEST --> DIALECT
```

矢印は、成果物の公開範囲ではなく、コンパイル/実行時の使用を示しています。コンシューマの正確な依存関係については、[公開された成果物と依存関係の選択](../artifacts.md) を参照してください。

## `sqlapp-core` {#sqlapp-core}

`sqlapp-core` は、共有の概念と拡張ポイントを所有しています。

- `Catalog`、`Schema`、テーブル、列、制約、ルーチン、シーケンス、およびその他のデータベース オブジェクト モデル。
- Schema XML 読み取りと書き込み。
- オブジェクトの比較、フィルタリング、名前付け、変換。
- 共通の JDBC メタデータリーダーの抽象化。
- SQL オペレーション、ビルダー、ファクトリー、レジストリ。
- Dialect解決契約。
- データベース全体で意味のあるバルク INSERT/UPSERT、チェックポイント、リース、検証、スナップショット プランニングの抽象化。

コア モジュールはデータベース固有のモジュールに依存してはなりません。クロスデータベース機能がここに属するのは、共通のモデルが重要な意味を破棄することなくそれらを表現できる場合に限られます。

## データベースDialectモジュール {#database-dialect-modules}

各 `sqlapp-core-{db}` モジュールは、1 つのデータベース ファミリに固有の動作を所有します。

- 製品名とバージョンの解決。
- ベンダーのメタデータ カタログとリーダー。
- データ型、識別子の規則、引用符、および大文字と小文字の区別の動作。
- SQL ビルダーと運営工場。
- バージョン固有の構文境界。
- サポートされている場合、最適化された一括またはセットベースの移行プロバイダー。

Dialect モジュールは、Java `ServiceLoader` リソースを通じて実装を登録します。 `DialectResolver` は、JDBC データベース メタデータを使用して製品リゾルバーを選択しますが、バルクおよびセットベースのリゾルバーは、それぞれのサービス インターフェイスを通じてプロバイダーの実装を検出します。

新しいサーバー バージョンは通常、最も近い互換性のある実装を継承し、変更されたメタデータまたは SQL 動作のみをオーバーライドします。最新の既知のDialectへのフォールバックは、それ自体では完全な互換性を証明するものではありません。 [互換性マトリックス](../compatibility.md)を参照してください。

## `sqlapp-command` {#sqlapp-command}

`sqlapp-command` には、ユーザー ワークフローとファイル/構成の処理が含まれています。以下のコマンドを所有しています。

- スキーマのエクスポート、比較、同期、および SQL の生成。
- HTML のドキュメントと辞書。
- データのインポート、エクスポート、変換、およびテストデータの生成。
- バージョン付き SQL 移行。
- バルク移行ジョブの構成、実行、レポート、検証、および修復計画。
- type-2 スナップショット構成、承認、実行、および監査レポート。
- 正規化とレガシー システム移行の成果物。

コマンドは、Schema モデルとコア プランナー/エグゼキューターを構成します。Dialectモジュールに属するデータベース固有の SQL を複製してはなりません。コマンドは、共有モデルに属さない YAML、JSON、ファイル パス、エンコーディング、およびアトミック 成果物の動作も所有します。

## `sqlapp-gradle-plugin` {#sqlapp-gradle-plugin}

プラグイン ID `com.sqlapp.db` は、コマンドを Gradle タスクとして公開します。タスククラス:

- Gradle 遅延プロパティと正確な入出力アノテーションを宣言します。
- タスクのプロパティをコマンド オブジェクトにマップします。
- Dialectおよび JDBC 検出用のタスク ランタイム クラスパスを指定します。
- コマンドの動作を再実装せずに呼び出します。

一部のコマンドには、`DbPlugin` によって登録された固定タスク名があります。他のパブリック タスク タイプは、使用するビルドによってプロジェクト固有の名前で登録されます。タスク名とプロパティは、ユーザー向けの互換性サーフェイスを形成します。 [Gradle プラグイン タスク ガイド](../gradle-plugin/README.md)を参照してください。

## ダイアグラムのレンダリング {#diagram-rendering}

`sqlapp-elk-svg` は、コマンドおよびドキュメントのワークフローで使用される現在の SVG ER ダイアグラム実装です。レイアウトと SVG レンダリングはこのモジュールに属しますが、レンダリングされるテーブルとリレーションシップは Schema モデル オブジェクトのままです。

## テストモジュール {#test-modules}

`sqlapp-core-test` は再利用可能なテスト サポートを提供し、共有コア モデルに依存します。これは、アプリケーションのランタイムではなく、テスト構成を目的としています。

`sqlapp-core-dialect-test` は、実エンジン検証用のDialect、JDBC ドライバー、コマンド、および Testcontainers ベースのスイートをアセンブルします。通常の `test` タスクは無効になります。統合範囲は、`dockerTest` を通じてオプトインされます。

## 主なデータの流れ {#main-data-flows}

### メタデータ、ドキュメント、および SQL {#metadata-documentation-and-sql}

```mermaid
flowchart LR
    DB[(Database)] --> JDBC[JDBC metadata]
    JDBC --> READER[Dialect metadata readers]
    READER --> MODEL[Schema model]
    MODEL --> XML[Schema XML]
    XML --> DIFF[Schema comparison]
    XML --> HTML[HTML and ER diagrams]
    XML --> SQL[Dialect SQL factories]
```

Schema XML は、ライブ メタデータ アクセスとオフライン ドキュメントまたは SQL 生成の間の永続的なハンドオフです。生成された SQL がデータベースを変更する可能性がある場合、レビュー済みのベースラインは新しいエクスポートとは区別される必要があります。

### Gradle タスクの実行 {#gradle-task-execution}

```mermaid
sequenceDiagram
    participant Build as Gradle build
    participant Task as sqlapp task
    participant Command as command
    participant Core as core/dialect services
    participant Target as file or database

    Build->>Task: configure lazy properties
    Task->>Command: map resolved properties
    Command->>Core: validate, plan, resolve dialect
    Core->>Target: read or execute
    Command-->>Build: result or failure
```

検証エラーと実行エラーは Gradle ビルドに伝播します。タスクは、部分的なデータベース作業を黙って成功として扱ってはなりません。

### バルク移行 {#bulk-migration}

```mermaid
flowchart LR
    CONFIG[Programmatic plan or YAML] --> RESOLVE[Resolve and validate]
    RESOLVE --> PLAN[Immutable job plan]
    PLAN --> EXECUTE[Job/chunk executor]
    EXECUTE --> CHECKPOINT[Checkpoint store]
    EXECUTE --> LEASE[Lease store]
    EXECUTE --> REPORT[Operational report]
    EXECUTE --> VERIFY[Source/target verification]
    VERIFY --> REPAIR[Review-only repair plan]
```

高レベルのファサードが共通の入口ポイントです。オプションのストア、リスナー、プロバイダー、ライフサイクル フェーズは、プランの安全性チェックを変更することなく高度な操作をサポートします。共有 Schema モデルは、解決されたテーブルと列の ID を提供します。

## 構成の所有権 {#configuration-ownership}

 | 懸念 | モジュールの所有 | 
|---|---|
 | 共有データベース表現 | `sqlapp-core` | 
 | 汎用 SQL と移行の抽象化 | `sqlapp-core` | 
 | ベンダーメタデータとSQL | 一致する`sqlapp-core-{db}` | 
 | YAML/JSON/fileコマンド構成 | `sqlapp-command` | 
 | Gradle のプロパティとタスクの登録 | `sqlapp-gradle-plugin` | 
 | ELK レイアウトと SVG 出力 | `sqlapp-elk-svg` | 
 | 再利用可能なテストユーティリティ | `sqlapp-core-test` | 
 | 実エンジン統合スイート | `sqlapp-core-dialect-test` | 

この所有権により、Java API、コマンド レイヤー、および Gradle プラグインが同じ検証パスと実行パスに保持されます。

## 互換性の影響を受ける表面 {#compatibility-sensitive-surfaces}

以下の変更には、明示的な互換性レビューとユーザー向けのドキュメントが必要です。

- パブリック Java API および Schema オブジェクト ID。
- Schema XML の表現とデフォルト。
- Dialectの解決とサーバーのバージョンの境界。
- 生成された SQL と識別子の動作。
- Gradle タスク名、プロパティ名、タイプ、および規則。
- YAML および JSON 構成。
- 永続的な計画、チェックポイント、承認、レポート。
- トランザクション、再試行、リース、および失敗のセマンティクス。

永続的な移行形式は明示的なバージョンを保持し、サポートされていないバージョンを拒否します。生成されたデータベース 成果物は、再現性と監査に必要な解決された識別子とフィンガープリントを保持する必要があります。

## 横断的な機能の追加 {#adding-a-cross-cutting-feature}

1. コンセプトにロスレスのクロスデータベース表現があるかどうかを決定します。
2. 共有 Schema モデルまたは拡張ポイントは、複数のDialectで一貫して使用できる場合にのみ追加します。
3. ベンダー カタログのクエリと構文を所有言語に置きます。
4. シン Gradle タスクを追加する前に、コマンドを通じてワークフローを公開します。
5. モデルの動作、SQL/メタデータ境界、コマンド検証、および関連する最小レイヤーでのタスク プロパティ マッピングをテストします。
6. ドキュメントの構成、互換性、生成される形式、および制限事項。

正直な共有モデルのない機能は、その ID、参照、XML ラウンド トリップ、および名前変更の動作が一貫して設計できるまで、Dialect固有のままです。
