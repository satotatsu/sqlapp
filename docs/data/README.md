# Data processing

[Documentation index](../README.md)

| Goal | Guide |
|---|---|
| Generate large test datasets from Excel rules | [Test-data generation](test-data-generation.md) |
| Convert Java and JDBC values | [Value converters](converters.md) |
| Read and write CSV, TSV and fixed-byte records | [Text file I/O](text-file-io.md) |
| Insert or upsert Schema table rows | [Bulk insert and upsert](bulk-insert.md) |
| Execute JDBC SQL templates and batch updates | [JDBC SQL templates](jdbc-sql.md) |
| Query SQL into records with counts and streaming (experimental) | [sqlapp-jdbc SQL client](sqlapp-jdbc.md) |
| Compare `sqlapp-jdbc` with MyBatis (batching, parent/child trees, 2-way SQL) | [Why sqlapp-jdbc instead of MyBatis](sqlapp-jdbc-vs-mybatis.md) |
| Process related rows as a hierarchy | [JDBC tree data sessions](jdbc-tree-data-session.md) |
| Port hierarchical COBOL processing to Java | [COBOL migration example](jdbc-tree-data-cobol-migration-example.md) |
| Export or convert saved data files with Gradle | [Custom tasks](../gradle-plugin/custom-tasks-and-migrations.md) |
| Check the generated MERGE or upsert statement of each database | [MERGE SQL](merge-sql.md) |
| Generate MySQL MERGE (`ON DUPLICATE KEY UPDATE`) SQL | [MySQL MERGE](mysql-merge.md) |
| Check MySQL TEXT type capacities | [MySQL TEXT types](mysql-text-types.md) |
| Map MySQL DATETIME and TIMESTAMP precision | [MySQL TIMESTAMP](mysql-timestamp.md) |

For resumable transfers, migration jobs, verification, repair, and snapshots,
see [data movement and migration](../migration/README.md).
Real-engine JDBC tree test evidence is in the
[verification guide](../development/jdbc-tree-data-real-db-verification.md).
