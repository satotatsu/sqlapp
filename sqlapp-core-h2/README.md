# H2 dialect

## Explicit checkpoints

For H2 1.x and 2.x, generate a checkpoint of the connected database with
`dialect.createSqlFactoryRegistry().createSqlRequired(SqlType.CHECKPOINT)`.
The single returned operation is tagged `CHECKPOINT` and contains plain
`CHECKPOINT`. Catalog and Table targets are unsupported: the operation does
not switch databases or infer a database from a model name.

The factory generates SQL only. The caller owns execution, permissions,
connections and transactions. Native checkpoint semantics apply; the generator
adds no transaction, shutdown or compaction statements. Advanced variants
(`SYNC`, `DEFRAG` or a duration) are not selected automatically.
See the [H2 checkpoint documentation](https://h2database.github.io/html/commands.html#checkpoint).

A disposable file-database test with H2 2.3.232 verifies that caller changes
can still be rolled back after CHECKPOINT.
