# 実践レシピ集（Cookbook） {#practical-recipes-cookbook}

[ドキュメント一覧](../README.md) · [はじめに](README.md) · [ユースケースと出力例](use-cases.md)

チームが sqlapp を現場に導入する際によく使われる5つの実践レシピを、コピペできる形でまとめました。
どのレシピも同じ共通 Schema モデルを土台にしており、単独で導入できます。目の前の課題に一番近いレシピから始めてください。

すべての例は Java 25 を前提とし、`<sqlapp-version>` と `<jdbc-driver-version>` は公開済みのバージョンへ置き換えて使用します。
Windows PowerShell では `./gradlew` の代わりに `.\gradlew.bat` を使用します。

## このページの内容 {#on-this-page}

- [1. オフラインHTMLとクリック可能なER図をCIで自動更新する](#1-auto-publish-offline-html-and-clickable-er-diagrams-in-ci)
- [2. Excelルールから数百万件規模のリレーション付きテストデータを生成する](#2-generate-million-row-relational-test-data-from-excel-rules)
- [3. 関連テーブルを行ハッシュ検証付きで移行する（またはレガシーDBを刷新する）](#3-migrate-related-tables-with-row-hash-proof-or-modernize-a-legacy-schema)
- [4. Javaから2-way SQL・ネイティブUPSERT・親子オブジェクトツリーを扱う（`sqlapp-jdbc`）](#4-query-upsert-and-write-parentchild-trees-from-java-sqlapp-jdbc)
- [5. プルリクエストで危険なDDL変更とスキーマドリフトを自動検知する](#5-block-risky-ddl-changes-and-schema-drift-on-pull-requests)

---

## 1. オフラインHTMLとクリック可能なER図をCIで自動更新する {#1-auto-publish-offline-html-and-clickable-er-diagrams-in-ci}

**ゴール：** パーティション、表領域、シーケンス、ビュー、トリガー、`CREATE` DDL、論理名、仮想外部キー、業務ドメインごとの観点（viewpoint）付きER図を含む、CDN不要の最新データベースリファレンスを、保存済み Schema XML スナップショットから自動生成する。

### 手順1：メタデータを書き出し、観点（viewpoint）を定義する {#step-1-export-metadata-once-and-enrich-with-viewpoints}

`viewpoints.yaml` を使うと、元の Schema XML を変更せずに大規模スキーマを分かりやすい業務領域タブへ分割できます。

```yaml
format: sqlapp-schema-viewpoints
version: 1
viewpoints:
  - id: order-flow
    name: Order flow
    description: Core customer and order tables
    color: "#dbeafe"
    tables:
      - public.customer
      - public.customer_order
      - public.order_line
```

`build.gradle` を設定します。

```groovy
plugins {
    id 'java'
    id 'com.sqlapp.db' version '<sqlapp-version>'
}

repositories {
    mavenCentral()
}

dependencies {
    runtimeOnly 'com.sqlapp:sqlapp-core-postgres:<sqlapp-version>'
    runtimeOnly 'org.postgresql:postgresql:<jdbc-driver-version>'
}

tasks.named('exportSchemaXml') {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    includeSchemas.add('public')
    target = 'catalog'
    dumpRows = false
    outputDirectory = layout.projectDirectory.dir('schemas')
    outputFileName = 'Catalog.xml'
}

tasks.named('generateHtmlDocs') {
    targetFile = layout.projectDirectory.file('schemas/Catalog.xml')
    outputDirectory = layout.buildDirectory.dir('docs/database')
    // Optional: add logical names, virtual FKs, and viewpoint tabs
    dictionaryFileDirectory = layout.projectDirectory.dir('docs-config/dictionaries')
    foreignKeyDefinitionDirectory = layout.projectDirectory.dir('docs-config/foreign-keys')
    viewpointsFile = layout.projectDirectory.file('docs-config/viewpoints.yaml')
}
```

### 手順2：CIでは実DBに接続せずHTMLだけ再生成する {#step-2-regenerate-in-ci-without-touching-the-live-database}

`schemas/Catalog.xml` と `docs-config/` を Git にコミットしておけば、CI では DB 認証情報なしで `./gradlew generateHtmlDocs` を実行して静的サイトを公開できます。

```yaml
- name: Generate database HTML reference
  run: ./gradlew generateHtmlDocs
- name: Upload static reference
  uses: actions/upload-artifact@v4
  with:
    name: database-docs
    path: build/docs/database
```

`build/docs/database/relationships.html` を開き、SVG ER図のテーブル見出しをクリックすると詳細・DDLページへ直接遷移します。ブラウザの「戻る」でズーム倍率・パン位置・検索・選択状態も復元されます。

- 詳細ガイド：[HTMLデータベースドキュメント](../schema/html-documentation.md) · [Schemaの観点(viewpoint)](../schema/viewpoints.md)

---

## 2. Excelルールから数百万件規模のリレーション付きテストデータを生成する {#2-generate-million-row-relational-test-data-from-excel-rules}

**ゴール：** Excelに数百万行を並べることなく、使い捨ての開発・結合・負荷テスト用DBへ、外部キー整合性を保った大量テストデータを繰り返し投入する。

### 手順1：2つのタスクを分けて登録する {#step-1-register-the-two-separate-tasks}

編集済みのルールが上書きされないよう、テンプレート生成（`GenerateDataConfigTask`）とデータ投入（`GenerateDataTask`）を別タスクとして登録します。

```groovy
tasks.register('generateDataConfig', com.sqlapp.gradle.plugins.GenerateDataConfigTask) {
    dataSource {
        properties file('config/test-datasource.properties')
    }
    outputDirectory = file('src/main/generator')
    fileType = 'EXCEL'
    sqlType = 'INSERT'
    overwriteMode = 'SKIP'
    onlyCurrentSchema = true
}

tasks.register('generateData', com.sqlapp.gradle.plugins.GenerateDataTask) {
    dataSource {
        properties file('config/test-datasource.properties')
    }
    directory = file('src/main/generator')
    includes.add('**/*.xlsx')
    onlyCurrentSchema = true
    dmlBatchSize = 1000
    insertMethod = 'AUTO'
}
```

### 手順2：テンプレート生成 → ルール編集 → 段階的にスケールアップ {#step-2-generate-templates-edit-rules-then-scale-up}

1. `./gradlew generateDataConfig` を実行し、DBメタデータからテーブルごとの `.xlsx` ルールブックを自動生成します。
2. 生成されたワークブックを編集します。
   - **`Table` シート：** `dataSourceExpression` を設定します（まず `iterator(1000)` で確認し、検証後に `iterator(1000000)` へ拡張。`startValueSql` が返す開始行ごとに反復回数が掛け合わされる点に注意）。
   - **`Column` シート：** `minValue`、`maxValue`、MVEL の `nextValue` / `formatExpression`、候補値 `values` を定義します。
   - **`Query` / `File` シート：** ルックアップグループを定義し、子テーブル列が同じ親レコードから整合性のあるキーと関連属性を引くように設定します。
3. まずは小規模件数で `./gradlew generateData` を実行して件数・外部キーを確認してからスケールアップします。`insertMethod = 'AUTO'` を指定すると、条件を満たす場合にネイティブバルク挿入（PostgreSQL `COPY`、MySQL `LOAD DATA`、SQL Server bulk copy）が使われ、それ以外はJDBCバッチへ自動フォールバックします。

- 詳細ガイド：[テストデータ生成](../data/test-data-generation.md) · [生成の再現性](../data/generator-reproducibility.md)

---

## 3. 関連テーブルを行ハッシュ検証付きで移行する（またはレガシーDBを刷新する） {#3-migrate-related-tables-with-row-hash-proof-or-modernize-a-legacy-schema}

**ゴール：** 関連テーブルを依存順に転送し、行数が一致していても値の変化を行ハッシュで検証する。あるいはレガシーなスキーマを段階的に新スキーマへ刷新する。

### 選択肢A：YAMLを書かずにGUIで転送する（`sqlapp-swing`） {#option-a-zero-yaml-visual-transfer-sqlapp-swing}

接続確認、移行計画のプレビュー、Access（`MDB` / `ACCDB`）や CSV/TSV/JSONL パッケージ転送をYAMLなしで進めたい場合はデスクトップGUIを起動します。

```shell
./gradlew :sqlapp-swing:run
```

直接JDBC転送、MavenからのJDBCドライバー取得、保存済み検証レポートの確認手順は [sqlapp Swingデスクトップガイド](../../sqlapp-swing/README.md) を参照してください。

### 選択肢B：Javaから検証付き複数テーブル移行を実行する（`BulkMigration`） {#option-b-verified-multi-table-migration-in-java-bulkmigration}

```java
import com.sqlapp.data.db.command.migration.bulk.BulkMigration;

BulkMigration migration = BulkMigration.of(sourceDataSource, targetDataSource, schema);
BulkMigration.Execution execution = migration.run();
```

`BulkMigration` は親テーブルから子テーブルの順で転送し、行数と順序付き行ハッシュの両方で移行元と移行先を比較します。値の不一致があると、詳細な実行結果と検証結果を保持したまま `run()` が失敗するため、再実行前に修復計画を確認できます。

### 選択肢C：Staged Migrationでレガシーなスキーマを刷新する {#option-c-modernize-a-legacy-schema-with-staged-migration}

レガシーデータを作業用DB（DuckDB、PostgreSQL、SQL Serverなど）に取り込み、新しいテーブルをSQLモデルと単体・データテストで構築してから移行先DBへ公開します。

```groovy
dependencies {
    runtimeOnly 'com.sqlapp:sqlapp-core-duckdb:<sqlapp-version>'
    runtimeOnly 'org.duckdb:duckdb_jdbc:<duckdb-version>'
}

executeMigrationModels {
    configurationFile = file('migration/models.yaml')
    dataSource { jdbcUrl = 'jdbc:duckdb:build/migration/work.duckdb' }
}
```

- 詳細ガイド：[データ移動と移行](../migration/README.md) · [Staged MigrationとSQLモデル](../gradle-plugin/migration-models.md#staged-migration)

---

## 4. Javaから2-way SQL・ネイティブUPSERT・親子オブジェクトツリーを扱う（`sqlapp-jdbc`） {#4-query-upsert-and-write-parentchild-trees-from-java-sqlapp-jdbc}

**ゴール：** SQLクライアントでそのまま実行できるSQLを書き、クエリを重複させずに `count()` や `stream()` を使い、XMLマッパーなしでSchema連携のネイティブUPSERTや親子ツリーの挿入を行う。

> **状態：** `sqlapp-jdbc` は試験的（1.0までにAPIが変わる可能性があります）。強みと現在の範囲は [MyBatisとの比較](../data/sqlapp-jdbc.md#compared-with-mybatis) を参照してください。

```java
var jdbc = SqlappJdbcClient.builder(dataSource)
    .schema(catalog)
    .register(Employee.class, Order.class, OrderDetail.class)
    .build();

// 1. 2-way SQL comment template: runnable as-is in any SQL editor
var query = jdbc.sql("""
    SELECT employee_id, employee_name
    FROM employee
    WHERE 1 = 1
    /*if departmentId != null*/
      AND department_id = /*departmentId*/0
    /*end*/
    ORDER BY employee_id
    """)
    .param("departmentId", departmentId)
    .query(EmployeeSummary.class);

List<EmployeeSummary> employees = query.list();
long total = query.count();

// 2. Schema-backed native single-statement UPSERT (MERGE / ON CONFLICT / ON DUPLICATE KEY UPDATE)
jdbc.merge(employee);

// 3. Parent/child object tree: inserts parent first and propagates generated order_id to details
var order = new Order("alice", new OrderDetail("pen", 2), new OrderDetail("ink", 1));
TreeWriteResult treeResult = jdbc.insertTree(order);
```

- 詳細ガイド：[sqlapp-jdbc SQLクライアント](../data/sqlapp-jdbc.md) · [階層JDBCツリーセッション](../data/jdbc-tree-data-session.md)

---

## 5. プルリクエストで危険なDDL変更とスキーマドリフトを自動検知する {#5-block-risky-ddl-changes-and-schema-drift-on-pull-requests}

**ゴール：** データ消失や既存行での失敗を招くスキーマ変更（`DDL001`〜`DDL010`）や、想定外のDB構成ドリフト（`DRIFT001`〜`DRIFT010`）をCIで自動検出し、SARIFとしてプルリクエストの差分上に表示する。

### 手順1：`build.gradle` に `diagnoseDdlRisk` を設定する {#step-1-configure-diagnoseddlrisk-in-buildgradle}

```groovy
diagnoseDdlRisk {
    beforeSchemaFile = file('schemas/before.xml')
    afterSchemaFile = file('schemas/after.xml')
    policyFile = file('config/ddl-risk-policy.yaml')
    reportFile = layout.buildDirectory.file('reports/ddl-risk.json')
    markdownReportFile = layout.buildDirectory.file('reports/ddl-risk.md')
    sarifReportFile = layout.buildDirectory.file('reports/ddl-risk.sarif')
}
```

### 手順2：意図した削除は `ddl-risk-policy.yaml` で理由付き承認する {#step-2-accept-intentional-drops-explicitly-in-ddl-risk-policyyaml}

Markdown レポートの未抑止 finding ごとにそのまま貼れる抑止ブロックが出力されるため、`reason` に承認理由を記入します。

```yaml
failOnSeverity: ERROR
failOnIndeterminate: false
suppressions:
  - id: remove-fax-number
    ruleId: DDL002
    target:
      catalog: shop
      schema: sales
      type: COLUMN
      parent: customer
      name: fax_number
    reason: Approved removal after customer export archive
```

### 手順3：ポリシー失敗時も GitHub Actions で SARIF をアップロードする {#step-3-upload-sarif-in-github-actions-even-when-the-policy-fails}

```yaml
- name: Diagnose DDL risks
  run: ./gradlew diagnoseDdlRisk
- name: Upload SARIF
  if: always()
  uses: github/codeql-action/upload-sarif@v4
  with:
    sarif_file: build/reports/ddl-risk.sarif
```

- 詳細ガイド：[DDLリスク診断](../gradle-plugin/ddl-risk-diagnostics.md) · [スキーマドリフトの一致検査](../gradle-plugin/schema-drift.md) · [CI向けSARIFレポート](../gradle-plugin/ci-sarif.md)
