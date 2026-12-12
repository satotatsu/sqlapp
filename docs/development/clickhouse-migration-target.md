# Schema conversion with ClickHouse as migration target and source

Status: implemented; PostgreSQL 17.9 source integration verified against ClickHouse 24.8 and 25.8. Drafted: 2026-12-05. Revised: 2026-12-05.

This is a specification written for review. The type names, setting names and ruleIds described here
were proposed as new API; they do not indicate that an existing API exists.

## 1. Purpose and principles

Make it possible to handle ordinary tables with PKs, constraints, indexes and partitions
when migrating from a different database to ClickHouse. Also make it possible to choose how
`String` columns are handled when ClickHouse is the migration source.

- **Do not confuse proceeding with approximations or omissions with guaranteeing equivalence.**
  Report what was converted or omitted, which guarantees are lost, and what needs a decision by the user, separately.
- **Ordinary CREATE stays strict.** `ClickHouseCreateTableFactory` continues to reject
  constraints other than CHECK, indexes without `clickhouse.type`, and `partitioning`.
  Conversion happens only at the boundary where candidate Schemas for heterogeneous migration are built.
- **Keep the original Schema.** The original Schema is not rewritten; the converted candidate Schema and
  the diagnostics are kept separately, so both can be reviewed.
- Follow the approach of the existing `compatibilityPolicy` (WARN / ERROR) and of default value migration
  ([Default value migration](default-value-migration.md)).

## 2. Scope and insertion point

The scope is a migration whose source product is not ClickHouse and whose target is ClickHouse.
A migration from ClickHouse to ClickHouse keeps using the complete definitions that were read, as before,
and does not apply the conversions in this specification.

`TransferSchemaPreparation.plan` currently copies the source tables to build `remapped`,
re-targets FKs, converts default values (`TransferDefaultConversions`) and converts CHECKs
(`TransferCheckConversions`), and then generates CREATE with the SQL factories of the target Dialect.
The conversion in this specification goes after CHECK conversion and before SQL generation.

```text
Original Schema (unchanged)
  -> copy, rename, re-target FKs
  -> default value conversion -> CHECK conversion
  -> target table conversion (this specification)   ... candidate Schema + structured diagnostics
  -> existing SQL Factory (strict CREATE)
```

The target Dialect is responsible for per-table conversion. As proposed,
a per-table hook that does nothing by default is added to `Dialect`, and ClickHouse
overrides it (the same idea as the existing per-column hook `convertColumnForMigration`).
Product-specific decisions live in `sqlapp-core-clickhouse`, while configuration files, reports and
integration into transfer live in `sqlapp-command`. No new module dependency is added.

The first release covers candidate Schema preparation for transfer (CREATE_MISSING).
`MigrationTargetDdlGenerator` in assessment and heterogeneous diffs in APPLY_DIFFERENCES
come later (§7).

## 3. Default conversions

| Original definition | Default handling | Diagnostic category |
|---|---|---|
| PK (all columns NOT NULL) | Converted to `ORDER BY` in PK column order. ClickHouse `PRIMARY KEY` is not stated explicitly | Conversion + lost guarantee (uniqueness) |
| PK (includes a nullable column) | Not silently changed to NOT NULL. Uses `ORDER BY tuple()` and reports the reason | Decision required + lost guarantee |
| UNIQUE constraint, unique index | Not generated | Lost guarantee (uniqueness) |
| FK | Not generated | Lost guarantee (referential integrity) |
| Other constraints (EXCLUDE and so on) | Not generated | Lost guarantee |
| CHECK | Uses the result of the existing CHECK conversion (ClickHouse evaluates it on INSERT) | Diagnostics of the existing CHECK conversion |
| Ordinary non-unique index | Not generated. Conversion to a secondary index is optional (§4) | Conversion (omitted) |
| Partitioning | Not generated. Monthly or daily partitioning is not guessed from the original bounds | Decision required |
| Identity and auto-increment columns | The column is kept and the identity attribute is removed from the candidate. Existing values are copied | Lost guarantee (later auto numbering) |
| Engine | `MergeTree` | No diagnostic (the explicit default can be seen in the candidate Schema's specifics) |

Notes:

- The result of the PK conversion goes into `clickhouse.order_by` of the candidate table, and the PK constraint is removed from the candidate table.
  This keeps the candidate table in a shape that passes the strict checks when it is given to ordinary CREATE.
- Nullable PK columns can occur with sources that allow NULL in PK columns, such as SQLite and Access.
  `allow_nullable_key` is not enabled automatically. The report shows the remedies: make the column
  NOT NULL explicitly in the column mapping, or specify ORDER BY explicitly.
- A table without a PK gets `ORDER BY tuple()` (the same as the current CREATE default).
- Nullable columns that are not PK columns become `Nullable(T)` as before. This keeps their meaning, and
  this specification does not change it.
- A source identity column becomes an ordinary column in the candidate (its type is the result of column conversion) with the identity attribute removed.
  The current `ClickHouseSqlBuilder` rejects identity, so CREATE fails unless it is removed.
  Existing values are copied as they are, but the report says that values of INSERTs after migration are not guaranteed to be numbered automatically.
  The numbering counter is not synchronized because ClickHouse has nothing to synchronize it with, and the same report says so.
- Defaults that refer to a sequence (such as `nextval(...)` of serial) are handled on the path of the existing
  default value conversion. So that the same fact as the removed identity attribute is not reported twice, diagnostics for the same
  column are linked by a conversion ID.
- `SchemaMode.CREATE_MISSING_WITH_IDENTITY` is a configuration error when the target is ClickHouse, because ClickHouse
  has no identity columns.

### Resume and retry

Because the target no longer enforces uniqueness, the database does not reject duplicate rows when a chunk is loaded again.
The current transfer disables automatic chunk resume and retry for non-transactional targets
(`NON_TRANSACTIONAL_TARGET` in `TransferJobPreparationService`).
This specification keeps that restriction and does not take the approach of allowing resume with a warning.
How to prevent duplicates is left to a later specification (§7).

## 4. Optional conversions

These are not done by default, only when configured. Both are approximations and are recorded in the report
as "conversion". The reports of lost guarantees are not withdrawn.

### Conversion to secondary indexes (skip index)

Only non-unique indexes made up of columns alone are converted to skip indexes of the given type.
Unique indexes are never converted, whatever the setting, and are always omitted (`CHMIG004`).

```yaml
targetConversion:
  clickhouse:
    indexes:
      mode: SKIP_INDEX        # OMIT (default) | SKIP_INDEX
      type: minmax            # e.g. minmax, bloom_filter, set(100)
      granularity: 1
```

- Expression indexes, partial indexes and indexes with INCLUDE are not converted and are reported as omitted.
- Applying the index to existing parts (`MATERIALIZE INDEX`) is not done. A table at CREATE time
  has no existing parts, so this has no effect on the first CREATE.

### Explicit partition expressions

For each table, the partition expression written by the user is used as it is. sqlapp does not guess.

```yaml
targetConversion:
  clickhouse:
    tables:
      orders:
        partitionBy: toYYYYMM(order_date)
        orderBy: (customer_id, order_id)   # optional; takes precedence over the PK conversion
```

The syntax accepted in the first release and the scope of the static checks are as follows.

| Setting | Form accepted in the first release | Static check |
|---|---|---|
| `orderBy` | Only a list of column names (one column name, or the form `(a, b)`) | Checks that each column exists in the candidate table. A configuration error if not |
| `partitionBy` | Any expression (a single statement without a separator, which the existing SQL splitter treats as one statement) | Whether the referenced columns exist cannot be decided and is recorded as INDETERMINATE |

- Arbitrary expressions are not parsed. Whether `partitionBy` is valid is first checked when CREATE is applied
  to the database. The diagnostic records "cannot be decided statically" and "result of applying to the database" separately,
  and the static check is not treated as a substitute for validation by the database.
- The meaning of the expression (whether it matches the original partition bounds) is not verified.
- Support for writing expressions in `orderBy` comes later.

## 5. Diagnostics

### Categories and default severity

Each diagnostic has exactly one of the following categories. One original definition may produce several diagnostics
(for example, PK to ORDER BY produces two: "conversion" and "lost guarantee").
Diagnostics from the same original definition are linked by a common conversion ID.

| Category | Meaning | WARN | ERROR (strict) |
|---|---|---|---|
| `CONVERSION` | What was converted or omitted | Continue | Continue |
| `LOST_GUARANTEE` | A property that is no longer guaranteed in the target | Continue | Analyze to the end, then make the plan non-applicable |
| `DECISION_REQUIRED` | Something that needs a decision by the user | Continue | Same as above |

As with default value migration, analysis does not stop at the first problem found; all findings are collected.

**Limited scope.** The behavior "analyze everything, then make the plan non-applicable" is an additional rule that applies only to the
`CHMIG` diagnostics of this specification. The behavior of the existing `compatibilityPolicy`
(where `TransferSchemaPreparation.compatibility` throws `ValidationException` immediately under ERROR)
is not changed across the board. So under ERROR, existing checks that run before the conversion in this specification
(such as the partitioned table check by `ordinary`) may throw first, and the `CHMIG` analysis may not be reached.

### ruleIds of the first release

ruleIds are not changed or reused after the first release is published.

| ruleId | Condition | Category |
|---|---|---|
| `CHMIG001` | PK converted to ORDER BY | CONVERSION |
| `CHMIG002` | PK uniqueness is not guaranteed | LOST_GUARANTEE |
| `CHMIG003` | Fell back to ORDER BY tuple() because of a nullable PK column | DECISION_REQUIRED |
| `CHMIG004` | UNIQUE constraint or unique index omitted | LOST_GUARANTEE |
| `CHMIG005` | FK omitted | LOST_GUARANTEE |
| `CHMIG006` | Other constraint omitted | LOST_GUARANTEE |
| `CHMIG007` | Non-unique index omitted | CONVERSION |
| `CHMIG008` | Index converted to a skip index (optional) | CONVERSION |
| `CHMIG009` | Partitioning omitted | DECISION_REQUIRED |
| `CHMIG010` | Partition expression or ORDER BY applied as explicitly specified (with the result of the static check) | CONVERSION |
| `CHMIG011` | Identity attribute removed (existing values are copied; later auto numbering is not guaranteed) | LOST_GUARANTEE |

Each diagnostic carries the structured IDs of the original and candidate tables, the name and columns of the original definition, how the candidate handles it,
the reason and the recommended action.

### Relation to existing diagnostics

The transfer `Plan` currently has string `warnings` and the structured results of default value conversion
(the list of `TransferDefaultConversion`). As with default value conversion, the diagnostics of this specification are added to
`Plan` as a structured list, and strings with the same content are also kept in `warnings`
(for compatibility with existing displays and reports).

When the approved but not yet implemented shared diagnostics contract ([DDL risk diagnostics](ddl-risk-diagnostics-design.md),
`com.sqlapp.data.diagnostics`) is implemented, an adapter will convert to it.
Its implementation is not brought forward for this specification.

## 6. Reading ClickHouse String as text (source setting)

This is a source-side setting, independent of the target conversion settings.

- **The Reader default does not change.** `String` / `FixedString` are read as VARBINARY as before,
  keeping the bytes exactly.
- When the source is ClickHouse, the transfer settings can choose text handling.

```yaml
sourceOptions:
  clickhouse:
    stringType: TEXT          # BINARY (default) | TEXT
```

- The scope is `String`, `Nullable(String)`, `LowCardinality(String)` and
  `LowCardinality(Nullable(String))`. `FixedString` is out of scope in the first release (§8).
  String nested inside types such as `Array(String)` is handled as the native type and reported as out of scope.
- The type in the candidate Schema is the string type of the target Dialect without a length limit.
  The length is not guessed from the data.
- **Values are transferred as hexadecimal and decoded strictly as UTF-8 in Java.**
  The driver's string retrieval may replace invalid bytes, so it is not used.
  Decoding behaves like `CodingErrorAction.REPORT`: invalid UTF-8 is neither replaced nor truncated but
  is an error (the same policy as the byte[] decoding of the existing `ClickHouseScalarConverter`).
- By default the error shows the table and column, and a row position that contains no values (such as the row number in read order).
  Key values can also be confidential data, so key values and the values themselves are not output by default.
  Outputting key values is not required.
- This setting is included in the plan fingerprint.
- Verification (verify) compares the decoded text with the target value.

## 7. Out of scope (later)

- ReplicatedMergeTree, `ON CLUSTER`, and making engines other than MergeTree the default
- Heterogeneous diffs in APPLY_DIFFERENCES and integration into assessment DDL generation
- Type adjustments for performance, such as reducing Nullable columns
- How to prevent duplicates when chunks are resumed or retried (deleting the target range, `insert_deduplication_token`
  and so on). As described in "Resume and retry" in §3, the first release does not allow resume or retry
- Carrying DateTime64 precision over to the target (review comment 5) and
  the interpretation of values without a time zone (comment 6) are handled as separate changes

## 8. Open questions

1. **Text handling of FixedString.** Whether to strip trailing NUL padding amounts to converting values.
   Some targets also reject strings that contain NUL. Out of scope in the first release, to be decided separately.

## 9. Required tests

Unit tests (`sqlapp-core-clickhouse` and `sqlapp-command`):

- The conversion and diagnostics (category, ruleId, linking) of each row in §3
- The fallback for nullable PK columns, and that `allow_nullable_key` is not enabled
- WARN continues, and ERROR completes the analysis and then makes the plan non-applicable
- The original Schema is not changed, and the candidate Schema round-trips through XML
- Ordinary CREATE still rejects constraints, indexes and partitioning
- `CREATE_MISSING_WITH_IDENTITY` is a configuration error
- The identity attribute is removed from source identity columns and `CHMIG011` is reported
- Automatic chunk resume and retry stay disabled when the target is ClickHouse
- Under ERROR, `CHMIG` diagnostics make the plan non-applicable after all are collected, while existing checks still throw immediately as before
- Optional skip indexes (unique indexes are not converted)
- A list of column names in `orderBy`, the configuration error for a column that does not exist, and rejection of an `orderBy` written as an expression
- The static check of `partitionBy` is recorded as INDETERMINATE and kept separate from the result of applying to the database
- Strict decoding with `stringType: TEXT` and the error for invalid UTF-8 (key values and values are not output)

Docker tests (`sqlapp-core-dialect-test`, 24.8 / 25.8):

- PostgreSQL to ClickHouse: CREATE_MISSING, transfer and verification of tables with PK, UNIQUE, FK, indexes, partitioning and identity columns
- SQLite to ClickHouse: the fallback for nullable PK columns
- ClickHouse to PostgreSQL: transfer with `stringType: TEXT`, and the error for rows that
  contain invalid UTF-8
