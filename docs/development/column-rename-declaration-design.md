# Explicit column rename declarations

Status: implemented. Approved and implemented: 2026-12-12.

This is the approved specification. Section 11 lists where the implementation
differs from it. It builds on the rule in the [design principles](design-principles.md)
that "the schema diff does not infer column renames by default", and on the
[DDL risk diagnostics design](ddl-risk-diagnostics-design.md).

## 1. Purpose

Making `ColumnRenameDetection.NONE` the default removed the problem of an
unintended rename leaving old values in a column with a different meaning. In
exchange, there was no way to express a rename that is really intended. The only
option was `INFER` (a guess by position), which brings back the problem whenever the
guess is wrong.

This specification adds `ColumnRenameDetection.EXPLICIT`: the user declares renames,
and only the declared pairs are treated as renames. It has three goals:

- Keep a rename as a reviewable declaration instead of a guess.
- Make generated SQL, DDL risk diagnostics and the displayed diff agree when they
  use the same declarations.
- Report a declaration that is out of date or does not match the schemas, instead of
  ignoring it silently.

## 2. Where declarations live (decided)

There were two candidates.

| Option | Content | Advantages | Disadvantages |
|---|---|---|---|
| A. External declaration file | Write "which column of which table becomes which name" in a file such as `renames.yaml` and pass it as an input of the diff | Works when both Schema XML files are `exportSchemaXml` output. The XML format does not change | A file to manage separately from the Schema XML |
| B. Column attribute in the Schema XML | Write `renamedFrom="OLD_NAME"` on the column of the changed XML | Kept together with the target schema | Not present in XML exported from a database (the database does not remember the old name). Lost on re-export. Needs an XML format change |

The typical sqlapp workflow is "export a baseline, change the development database,
export again and compare", so both XML files being compared come from a database.
Option B cannot be used in that case.

**Decision (2026-12-12): option A (external declaration file).** Rename declarations
are not put in the Schema XML (option B is not adopted).

## 3. Declaration file format (proposal)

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

- `table` is compared part by part with exact matching, as for the target of DDL
  risk diagnostics. `null` or an omitted part means "not set"; it is not a wildcard.
- `from` and `to` match exactly, letter case included. Short names are not resolved
  ambiguously.
- `note` is optional and is copied into the report.
- Unknown keys are errors. `tables:` (table renames) is reserved for the future and
  is an error in the first version.
- The Java API takes the same content as `ColumnRenameDeclarations` (an immutable
  list). Reading the YAML belongs to the command module, the same split as for DDL
  risk diagnostics.

## 4. Treatment in the diff

With `ColumnRenameDetection.EXPLICIT`, the column diff is decided in this order:

1. Pair the declared columns first. When `from` exists before the change and not
   after it, and `to` exists after the change and not before it, the pair becomes a
   Modified (name change) from `from` to `to`. Other changes, such as the type or
   nullability, are part of the same pair's difference.
2. Treat the remaining columns as with `NONE`: columns with the same name are paired,
   and everything else is a DROP and an ADD. Nothing is guessed by position.

A declaration is judged against the inputs as follows.

| Situation | Treatment |
|---|---|
| `from` exists before and `to` exists after (the conditions above hold) | Applied as a rename |
| `from` is not in the schema before the change, and `to` is on both sides | Treated as already applied; warning `RENAME_ALREADY_APPLIED` |
| The table is not found, or neither `from` nor `to` is found | Warning `RENAME_UNUSED` (the table or column may have been renamed) |
| `from` still exists after the change, or `to` already exists before it | Error (contradicts the rename) |
| The same `from` or the same `to` appears more than once | Error |
| Chained declarations in the same diff (a→b and b→c) or a swap (a↔b) | Error in the first version |

**Decision (2026-12-12):** only the declared pairs become renames, and everything else
is treated as with `NONE`. Already-applied and unused declarations are warnings and do
not change the generated SQL, because forgetting to clean up the declaration file
after the change is applied is common. Contradictions, duplicates, chains and swaps
are errors. For stricter use, the failure condition of DDL risk diagnostics (the
severity threshold) can make the warnings fail.

**Decision (2026-12-12):** declarations given while the mode is `NONE` or `INFER`
are a configuration error. Declarations alone do not switch the mode to `EXPLICIT`.
Ignoring them silently would turn the intended rename into a DROP and an ADD, and
switching automatically would make it impossible to tell from the configuration
whether the mode or the declarations are in effect.

`EXPLICIT` and `INFER` are exclusive and are not combined in the first version.
Declarations are used to avoid relying on a guess, so combining them would bring back
the problem of a wrong guess.

## 5. SQL generation

A pair joined by a declaration is the same `Modified` (name change) as a pair found by
`INFER` today, so the existing `addRenameOrAlterColumn` and each dialect's rename
generation are used unchanged. Dialect-specific constraints on a name change combined
with a type change (such as rejecting an unsafe combination) apply as they do today.

The Firebird and H2 check that "rejects a DROP and an ADD in the same change because
they may be a rename" does not run with `EXPLICIT`, as with `NONE`, because a pair
without a declaration is an intended DROP and ADD.

## 6. DDL risk diagnostics

- A change paired by a declaration is recorded as `RENAME_COLUMN`, with a note saying
  that the rename is declared and the declaration's `note`. It is distinguished from a
  rename guessed by `INFER` (for example `renameSource: DECLARED / INFERRED`).
- A name change by itself loses no data, so it produces no DDL002. When the type or
  nullability changes too, DDL003 and DDL004 are evaluated for the same pair.
- `RENAME_ALREADY_APPLIED` and `RENAME_UNUSED` are reported as configuration
  diagnostics, like unused suppressions, and cannot be suppressed.
- The declaration file is an input: its path and SHA-256 are recorded in the report.

## 7. Entry points

The same declaration file can be given to every entry point that uses the diff, so
that generated SQL and the diagnostics cannot use different declarations.

| Entry point | Added settings (proposal) |
|---|---|
| `generateDiffSql` / `GenerateDiffSqlCommand` | `columnRenameDetection`, `columnRenamesFile` |
| `diffSchemaXml` / `DiffCommand` | Same as above |
| `diagnoseDdlRisk` / `DiagnoseDdlRiskCommand` | Same as above (keys in the configuration file too) |
| `synchronizeSchema` / `SynchronizeSchemaCommand` | Same as above (see section 11) |

In the Java API, the proposal is to hold the declarations in
`DefaultSchemaEqualsHandler` and set them together with
`setColumnRenameDetection(EXPLICIT)`. The diff is decided by the equals handler as
it is today, so generated SQL and the diagnostics give the same result.

## 8. Out of scope

- Rename declarations for tables, indexes and constraints (only the format is
  reserved).
- The `renamedFrom` attribute in the Schema XML (option B). Decided against.
- Changing a column's position (independent of renames; many databases cannot change
  it).
- Suggesting renames automatically (writing the pairs guessed by `INFER` as a draft
  declaration file would be a useful follow-up).

## 9. Acceptance criteria (proposal)

- A declared column becomes a rename wherever it is. An undeclared name change is a
  DROP and an ADD.
- For a declaration combined with a type change, each dialect's rename and type
  change SQL is the same as with `INFER` today.
- Already-applied, unused, contradicting, duplicate, chained and swapped declarations
  each give a warning or an error.
- Declarations given with a mode other than `EXPLICIT` are an error.
- With the same declarations, `generateDiffSql` and `diagnoseDdlRisk` list the same
  changes.
- Letter case of identifiers, names that need quotes and names containing a dot are
  verified.

## 10. Decisions

1. ~~Where declarations live~~: an external file (option A).
2. ~~Already-applied and unused declarations~~: warnings. Contradictions, duplicates,
   chains and swaps are errors.
3. ~~The mode when declarations are given~~: `EXPLICIT` must be set explicitly; the
   mode does not switch automatically.
4. ~~Combining `INFER` with declarations~~: not combined in the first version
   (exclusive).

## 11. Implementation notes (2026-12-12)

- core: `ColumnRenameDetection.EXPLICIT`, `ColumnRenameDeclaration` (one
  declaration), `ColumnRenameDeclarations` (an immutable list that rejects duplicates,
  chains and swaps when it is created, and decides applied, warning and error with
  `check(before, after)`) and `ColumnRenameDeclarationException`. The column diff
  first builds the DROPs and ADDs as with `NONE`, then replaces each declared pair by
  one Modified at the position of its DROP.
- Unlike the proposal in section 7, the declarations are held by the base
  `EqualsHandler`, not by `DefaultSchemaEqualsHandler`
  (`getColumnRenameDeclarations` / `setColumnRenameDeclarations`). They sit next to
  the mode, and the diff only receives an `EqualsHandler`. Declarations with a mode
  other than `EXPLICIT` are also an error when the diff runs.
- The case missing from the table in section 4, "`from` exists only before the change
  and `to` is not in the changed table", is an error, because the intended rename
  would silently become a DROP.
- The configuration diagnostic codes of DDL risk diagnostics are
  `CONFIG_RENAME_ALREADY_APPLIED` and `CONFIG_RENAME_UNUSED`, matching the existing
  `CONFIG_UNUSED_SUPPRESSION`. `SchemaChange` gains `renameSource` (`DECLARED` /
  `INFERRED`), and the JSON report records the path and SHA-256 of
  `columnRenamesFile` under `inputs`. The SHA-256 of the declaration file is added to
  `configurationFingerprint` only when a file is given, so runs without declarations
  keep their values.
- command: `ColumnRenamesFile` reads the YAML and applies it to a copy of the equals
  handler. `GenerateDiffSqlCommand`, `DiffCommand` and `DiagnoseDdlRiskCommand` gain
  `columnRenameDetection` and `columnRenamesFile`. A shared equals handler is never
  changed.
- `withVersionDown` of `generateDiffSql` produced the same SQL as the forward
  direction, because `beforeRun` read the Schema XML in the original direction even
  after `swap()` (an existing bug). Reading now follows the swapped direction, and the
  declarations are applied in reverse.
- `synchronizeSchema` (`SynchronizeSchemaCommand`) gained `columnRenameDetection` and
  `columnRenamesFile` too (2026-12-12). The schema before the change is the one read
  from the database, and the schema after it is the Schema XML. The declarations are
  checked together with `check` after the diffs of all the objects of the run are
  built and before any SQL runs. A contradiction fails without changing the database,
  and warnings are logged. To check several objects at once,
  `ColumnRenameDeclarations.checkAll` (taking an `Iterable`) was added.
  `AbstractSynchronizeCommand` decides the equals handler of a run once, with
  `diffEqualsHandler()`, and passes it to the diff of every object.
- The user guide is [column rename declarations](../gradle-plugin/column-renames.md).
