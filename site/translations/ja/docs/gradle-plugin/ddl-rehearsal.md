# DDL リハーサル {#ddl-rehearsal}

[ドキュメント一覧](../README.md) · [タスクリファレンス](task-reference.md)

`rehearseDdl` は、スキーマの変更を共有のデータベースに適用する前に、空の使い捨ての
データベースで実行してみるタスクです。変更前のスキーマを作り、移行の文を1文ずつ実行し、
データベースを読み戻して変更後のスキーマと比較します。最後に、作ったものを削除します。

リハーサルで見つかるのは、製品やバージョンが受け付けない文、誤った順序（参照先テーブルより
先に外部キーを作る、など）、意図したスキーマにならない手書きの SQL です。ロック時間、性能の
問題、既存の行に依存する失敗は見つかりません。テーブルが空だからです。それらには
[実データ検査](ddl-risk-diagnostics.md#live-data-checks) を使います。

## リハーサルの実行 {#running-a-rehearsal}

```groovy
rehearseDdl {
    beforeSchemaFile = file("schema/before.xml")
    afterSchemaFile = file("schema/after.xml")
    rehearsalEnabled = true
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_REHEARSAL_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_REHEARSAL_USER')
        password = providers.environmentVariable('SQLAPP_REHEARSAL_PASSWORD')
    }
    reportFile = layout.buildDirectory.file("reports/ddl-rehearsal.json")
    markdownReportFile = layout.buildDirectory.file("reports/ddl-rehearsal.md")
}
```

既定では、接続先データベースの製品とバージョン向けに `generateDiffSql` が生成するのと
同じ文を実行します。代わりに手書きの移行ファイルをリハーサルするには、順に指定します。

```groovy
rehearseDdl {
    sqlFiles.from("src/main/resources/db/migration/V2__add_email.sql")
}
```

ファイルは接続先データベースの Dialect で文に分割します。各文は `file#n` として記録します。

## リハーサル用のデータベース {#the-rehearsal-database}

データソースは、空の使い捨てのデータベースを指す必要があります。`sqlapp-docker` の
compose ファイル、CI のコンテナ、そのほか捨ててよいインスタンスで起動してください。

- `rehearsalEnabled = true` がないと、タスクは設定エラーで止まります。
- 2つの Schema XML が名前を挙げるすべてのスキーマが、空か存在しないことが必要です。
  テーブル、ビュー、シーケンス、ルーチン、トリガー、型、ドメイン、シノニムが見つかると、
  何も実行せずにタスクを止め、見つかったオブジェクトを列挙します。sqlapp は自分が
  作っていないオブジェクトを削除しません。
- 存在しないスキーマは作成し、最後に削除します。
- 接続先の製品は Schema XML の製品と一致する必要があります。メジャーバージョンが
  異なる場合はレポートの警告になります。

リハーサルの後、作ったものはすべて削除します。失敗した後でも同じです。調査のために
オブジェクトを残すには `keepObjects = true` を指定します。

## 結果 {#result}

| 状態 | 意味 | タスク |
|---|---|---|
| `PASSED` | すべての文が実行でき、データベースが変更後のスキーマと一致する | 成功 |
| `FAILED` | 文が失敗した（残りは `NOT_RUN`）、またはデータベースが一致しない | レポートを書いた後で失敗 |
| `INDETERMINATE` | 変更前のスキーマを作れず、移行を試せなかった | `failOnIndeterminate = true` でなければ成功 |

比較には [スキーマドリフトの一致検査](schema-drift.md) のルールとポリシー（`policyFile`）を
使います。期待する Schema XML が設定していないプロパティはデータベースの既定値とみなして
比較せず、期待する主キーや一意制約と同じ名前でそれを支えるインデックスは、余分なものとして
報告しません。

JSON レポート（`artifactType: sqlapp.ddl-rehearsal-report`、`formatVersion: 1`）には、
接続先の製品とバージョン、各文の出どころ・結果・SQLState・メッセージ・時間、比較結果、
作成したスキーマ、後片付けの結果を残します。JDBC URL や認証情報は残しません。Markdown
レポートには最初に失敗した文と比較結果を示します。

`normalizedSchemaFile` を指定すると、移行後に読み戻したスキーマを Schema XML として
書き出します。変更後のスキーマを、データベース自身がどう表記するかがわかります。

## 確認したデータベース {#verified-databases}

| データベース | バージョン | 補足 |
|---|---|---|
| PostgreSQL | 16 | |
| MySQL | 8.0、8.4、9.7 | スキーマはデータベースです。リハーサルは Schema XML にあるデータベースを作成・削除するので、ユーザーにはそれらに対する `CREATE` と `DROP` の権限が必要です |
| MariaDB | 10.11、11.8 | MySQL と同じ |
| HSQLDB | インメモリ | 自動テストで使用 |

実データベースでのテストは、接続先を設定したときだけ実行されます。
`SQLAPP_TEST_POSTGRES_REHEARSAL_URL`、`SQLAPP_TEST_MYSQL_REHEARSAL_URL`、
`SQLAPP_TEST_MARIADB_REHEARSAL_URL` と、それぞれの `_USER`、`_PASSWORD` です。
その他のデータベースはまだ確認していません。

## オプション {#options}

| プロパティ | 既定値 | 意味 |
|---|---|---|
| `beforeSchemaFile`, `afterSchemaFile` | 必須 | 変更前と変更後の Schema XML |
| `rehearsalEnabled` | `false` | データソースが使い捨てのデータベースであることの確認 |
| `sqlFiles` | なし | 生成した差分の代わりにリハーサルする手書きの文 |
| `keepObjects` | `false` | 作成したオブジェクトを残す |
| `failOnIndeterminate` | `false` | 変更前のスキーマを作れないときに失敗させる |
| `statementTimeoutSeconds` | なし | 各文のタイムアウト |
| `policyFile` | 既定のポリシー | 比較のポリシー。`checkSchemaDrift` と同じ |
| `reportFile`, `markdownReportFile` | なし | レポート |
| `normalizedSchemaFile` | なし | 移行後のデータベースの Schema XML |

このタスクの判断の背景は [DDL リハーサルの設計](../development/ddl-rehearsal-design.md) を
参照してください。
