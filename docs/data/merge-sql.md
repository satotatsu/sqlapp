# Generated MERGE SQL

`SqlType.MERGE` generates one native statement that inserts or updates one row,
matching it by the primary key or the configured merge key columns. Nothing is
emulated: a database without such a statement raises
`UnsupportedOperationException` when the SQL is generated.

```java
var sql = dialect.createSqlFactoryRegistry().createSql(table, SqlType.MERGE);
```

## Statements per database

| Database | Statement | Checked with |
|---|---|---|
| Oracle | `MERGE` | Oracle 23ai |
| SQL Server 2008+ | `MERGE ... WITH (HOLDLOCK)` | SQL Server 2022 |
| PostgreSQL 15+ | `MERGE` | PostgreSQL 15, 17, 18 |
| PostgreSQL 9.5 to 14 | `INSERT ... ON CONFLICT` | PostgreSQL 9.6, 14 |
| CockroachDB, YugabyteDB | `INSERT ... ON CONFLICT` or, where available, `MERGE` | CockroachDB, YugabyteDB 11 and 15 compatibility |
| MySQL, MariaDB | `INSERT ... ON DUPLICATE KEY UPDATE` ([details](mysql-merge.md)) | MySQL 8.4, MariaDB 10.5, 11.8 |
| Db2 | `MERGE` | Db2 11.5, 12.1 for LUW |
| Firebird 2.1+ | `MERGE` | Firebird 2.5, 3.0, 5.0 |
| Informix | `MERGE` | Informix 12.10, 14.10, 15.0 |
| SAP ASE | `MERGE` | ASE 16 |
| SAP HANA | `MERGE` | SAP HANA express |
| Vertica | `MERGE` | Vertica 25.1 |
| Spanner | `INSERT OR UPDATE` | Spanner emulator |
| H2 2.x, HSQLDB 2.x, DuckDB 1.4+ | `MERGE` | The versions of this repository |
| SQLite | `INSERT ... ON CONFLICT` | The version of this repository |
| Databricks | `MERGE` | SQL text only |
| ClickHouse, Dr.Sum, Firebird 2.0 and other databases without a native statement | Fails | SQL text only |

"Checked with" means that the generated statement inserted and updated a row,
null values included, on a real server in the opt-in Docker tests
(`MergeServerTest` and the `jdbcclient` tests in `sqlapp-core-dialect-test`).

## Database differences

- The table aliases are `target_` and `source_`. A custom `TableOptions`
  expression for a merge condition or value must use these names.
- PostgreSQL 15+, Db2, Firebird, Informix, SAP ASE and Vertica need a type for
  a bound value, so the statement casts it to the column type.
- A value longer than its column is rejected, not cut, except on Informix
  databases that are not ANSI compliant and on SAP ASE without
  `string_rtruncation`. There the server cuts it, as in an `INSERT`.
- Spanner matches the primary key only and writes the same values on insert and
  update. A table with another merge key, a creation timestamp or an optimistic
  lock column is therefore rejected.
