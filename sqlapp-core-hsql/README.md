# HSQLDB dialect

## Explicit checkpoints

For HSQLDB 2.x, generate a checkpoint of the connected database with
`dialect.createSqlFactoryRegistry().createSqlRequired(SqlType.CHECKPOINT)`.
The single returned operation is tagged `CHECKPOINT` and contains plain
`CHECKPOINT`. Catalog and Table targets are unsupported: the operation does
not switch databases or infer a database from a model name.

The factory generates SQL only. The caller owns execution, permissions,
connections and transactions. Native checkpoint semantics apply; the generator
adds no transaction, shutdown or compaction statements. Advanced variants
(`SYNC`, `DEFRAG` or a duration) are not selected automatically.
See the [HSQLDB checkpoint documentation](https://www.hsqldb.org/doc/2.0/guide/management-chapt.html).

HSQLDB CHECKPOINT commits the executing session's current transaction. Do not
execute it inside work that must remain rollbackable. It can wait for other
sessions to commit or roll back. A disposable file-database test verifies the
commit behavior with HSQLDB 2.7.4.
