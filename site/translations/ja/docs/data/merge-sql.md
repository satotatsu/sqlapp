# MERGE SQLの生成 {#generated-merge-sql}

`SqlType.MERGE` は、1行を挿入または更新するネイティブな文を1つ生成します。行の照合には主キー、
または設定したマージキー列を使います。エミュレーションはしません。該当する文がないデータベースでは、
SQLの生成時に `UnsupportedOperationException` を送出します。

```java
var sql = dialect.createSqlFactoryRegistry().createSql(table, SqlType.MERGE);
```

## データベースごとの文 {#statements-per-database}

| データベース | 文 | 確認に使った環境 |
|---|---|---|
| Oracle | `MERGE` | Oracle 23ai |
| SQL Server 2008以降 | `MERGE ... WITH (HOLDLOCK)` | SQL Server 2022 |
| PostgreSQL 15以降 | `MERGE` | PostgreSQL 15、17、18 |
| PostgreSQL 9.5～14 | `INSERT ... ON CONFLICT` | PostgreSQL 9.6、14 |
| CockroachDB、YugabyteDB | `INSERT ... ON CONFLICT`、使える場合は `MERGE` | CockroachDB、YugabyteDBの11互換と15互換 |
| MySQL、MariaDB | `INSERT ... ON DUPLICATE KEY UPDATE`（[詳細](mysql-merge.md)） | MySQL 8.4、MariaDB 10.5、11.8 |
| Db2 | `MERGE` | Db2 11.5、12.1（LUW） |
| Firebird 2.1以降 | `MERGE` | Firebird 2.5、3.0、5.0 |
| Informix | `MERGE` | Informix 12.10、14.10、15.0 |
| SAP ASE | `MERGE` | ASE 16 |
| SAP HANA | `MERGE` | SAP HANA express |
| Vertica | `MERGE` | Vertica 25.1 |
| Spanner | `INSERT OR UPDATE` | Spannerエミュレーター |
| H2 2.x、HSQLDB 2.x、DuckDB 1.4以降 | `MERGE` | このリポジトリのバージョン |
| SQLite | `INSERT ... ON CONFLICT` | このリポジトリのバージョン |
| Databricks | `MERGE` | SQL文のみ |
| ClickHouse、Dr.Sum、Firebird 2.0など、ネイティブな文がないデータベース | 失敗します | SQL文のみ |

「確認に使った環境」は、生成した文で行の挿入と更新（NULL値を含む）ができることを、任意実行のDockerテスト
（`sqlapp-core-dialect-test` の `MergeServerTest` と `jdbcclient` のテスト）で、実際のサーバーに対して確認したものです。

## データベースによる違い {#database-differences}

- テーブルの別名は `target_` と `source_` です。マージの条件や値に独自の `TableOptions` の式を使う場合は、
  この名前を使う必要があります。
- PostgreSQL 15以降、Db2、Firebird、Informix、SAP ASE、Verticaではバインド値に型が必要なため、列の型にキャストします。
- 列より長い値は、切り詰めずに拒否します。ただし、ANSI準拠でないInformixデータベースと、
  `string_rtruncation` を有効にしていないSAP ASEは例外です。この場合は `INSERT` と同じくサーバーが切り詰めます。
- Spannerは主キーだけで照合し、挿入時と更新時に同じ値を書き込みます。そのため、別のマージキー、
  作成日時、または楽観ロックの列があるテーブルは拒否します。
