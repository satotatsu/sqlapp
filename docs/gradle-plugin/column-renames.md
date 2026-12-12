# Column rename declarations

The schema diff never guesses a column rename by default. When a column name
disappears and a new one appears, the diff reports a DROP and an ADD, and
`generateDiffSql` drops the old values. To keep the values, declare the rename in a
YAML file and set `columnRenameDetection` to `EXPLICIT`. Only the declared pairs
become renames; every other new name is still a DROP and an ADD.

| `columnRenameDetection` | Renamed columns |
|---|---|
| `NONE` (default) | None. A new name is a DROP and an ADD |
| `INFER` | One removed and one added column at the same position. Two changes in the same place are rejected as ambiguous |
| `EXPLICIT` | Only the pairs in `columnRenamesFile`, wherever the columns are |

`EXPLICIT` and `INFER` cannot be combined. Declarations given with `NONE` or
`INFER` are an error, because the intended rename would silently become a DROP and
an ADD.

## Declaration file

```yaml
formatVersion: 1
columns:
  - table:
      catalog: null
      schema: PUBLIC
      name: CUSTOMERS
    from: FAX_NUMBER
    to: FAX
    note: Shortened while the fax screen was redesigned
```

- Each part of `table` is compared exactly. `null` or a missing part means "not
  set" and matches only a table without that part; it is never "any". Use the
  names that the Schema XML records, for example the catalog of an
  `exportSchemaXml` file.
- `from` and `to` are compared exactly, letter case and spaces included. A name
  that needs quotes or contains a dot is written as it is.
- `note` is optional and is copied into the DDL risk report.
- Unknown keys are errors. `tables:` is reserved for table renames and is an error
  in this version.

## How declarations are checked

Every declaration is compared with the schema before and after the change.

| Situation | Result |
|---|---|
| `from` only before, `to` only after | Renamed. Other changes of the column, such as its type, are part of the same change |
| `from` is gone and `to` is on both sides | Warning `RENAME_ALREADY_APPLIED`: remove the declaration |
| The table, or both columns, are not found | Warning `RENAME_UNUSED`: check the names |
| `from` still exists after the change, or `to` already exists before it | Error |
| `from` is removed but `to` is not in the changed table | Error, because the rename would become a DROP |
| Two declarations for the same `from` or the same `to` of a table | Error |
| A chain such as `A -> B` and `B -> C`, or a swap such as `A -> B` and `B -> A` | Error. Declare the final name, or swap through a temporary name in a separate change |

Warnings do not change the generated SQL; a declaration file left over after the
change is applied is common. `diagnoseDdlRisk` reports them as the configuration
diagnostics `CONFIG_RENAME_ALREADY_APPLIED` and `CONFIG_RENAME_UNUSED`, so a policy
with `failOnSeverity: WARNING` fails on them. The other tasks log them.

## Settings

Use the same mode and file for every task that compares the schemas, so that the
generated SQL and the diagnosed changes are the same.

```groovy
generateDiffSql {
    columnRenameDetection = "EXPLICIT"
    columnRenamesFile = file("schema/renames.yaml")
}
diffSchemaXml {
    columnRenameDetection = "EXPLICIT"
    columnRenamesFile = file("schema/renames.yaml")
}
diagnoseDdlRisk {
    columnRenameDetection = "EXPLICIT"
    columnRenamesFile = file("schema/renames.yaml")
}
```

A `diagnoseDdlRisk` configuration file takes the keys `columnRenameDetection` and
`columnRenamesFile`; a relative path is resolved against the configuration file.
The DDL risk report records the declaration file with its SHA-256 under `inputs`,
and every renamed column as a `RENAME_COLUMN` change with `renameSource`
`DECLARED` (or `INFERRED` with `INFER`). A declared rename does not produce
`DDL002`; a type or NOT NULL change of the same column is still checked by `DDL003`
and `DDL004`.

With `withVersionDown`, `generateDiffSql` applies the declarations in the other
direction to the version-down SQL, so that it renames the columns back.

## Schema synchronization

`synchronizeSchema` compares the database with the Schema XML files, so the
database is the schema before the change. It takes the same two settings:

```groovy
synchronizeSchema {
    columnRenameDetection = "EXPLICIT"
    columnRenamesFile = file("schema/renames.yaml")
}
```

- Write `table` with the names that the database reports, for example the
  catalog and schema that `exportSchemaXml` records for the same database.
- Every declaration is checked against all the objects of the run before any SQL
  runs. An error stops the task without changing the database; warnings are
  logged.
- Once the rename has run, the declaration is reported as `RENAME_ALREADY_APPLIED`
  on the next run. The SQL is not changed by it, so the same file can stay in place
  until it is removed.

## Java API

```java
EqualsHandler handler = new DefaultSchemaEqualsHandler()
        .setColumnRenameDetection(ColumnRenameDetection.EXPLICIT)
        .setColumnRenameDeclarations(ColumnRenameDeclarations.of(List.of(
                new ColumnRenameDeclaration(null, "PUBLIC", "CUSTOMERS", "FAX_NUMBER", "FAX", null))));
ColumnRenameDeclarations.Check check = handler.getColumnRenameDeclarations().check(before, after);
DbObjectDifference difference = before.diff(after, handler);
```

`check` returns the applied declarations and the warnings, and throws
`ColumnRenameDeclarationException` for an error. The diff itself also rejects a
declaration that contradicts a table. `ColumnRenamesFile.read(file)` in
`sqlapp-command` reads the YAML file.

The decisions behind this feature are in the
[column rename declaration design](../development/column-rename-declaration-design.md).
